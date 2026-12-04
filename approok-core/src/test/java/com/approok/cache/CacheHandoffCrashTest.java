package com.approok.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class CacheHandoffCrashTest {
    @TempDir Path root;
    private void crash(String mode, int exit) throws Exception {
        Path log = root.resolve(mode + ".log");
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                HandoffCrashProcess.class.getName(), mode, root.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(25, TimeUnit.SECONDS));
            assertEquals(exit, process.exitValue(), () -> { try { return Files.readString(log); } catch (Exception e) { return e.toString(); } });
        } finally { if (process.isAlive()) process.destroyForcibly().waitFor(); }
    }
    private void recover(boolean chain) { recover(chain, false); }
    private void recover(boolean chain, boolean localReplay) {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var backup = mesh.add("backup"); var replica = mesh.add("replica");
            var selected = chain ? mesh.add("third") : backup;
            List<Object> observed = new ArrayList<>(); replica.cache.addEntryUpdateListeners((event, key, before, after) -> observed.add(after));
            List<Object> local = new ArrayList<>(); selected.cache.addEntryUpdateListeners((event, key, before, after) -> local.add(after));
            mesh.drain(); assertTrue(selected.cache.primaryHandoff.state.ready);
            selected.cache.put("k", "after-restart"); mesh.drain();
            assertEquals(List.of("first", "last", "after-restart"), observed);
            assertEquals("after-restart", replica.cache.store().get("k"));
            assertTrue(old.cache.getRemoteQueue().isEmpty()); assertTrue(backup.cache.getRemoteQueue().isEmpty());
            assertTrue(selected.cache.getRemoteQueue().isEmpty()); assertTrue(selected.cache.primaryHandoff.state.cleanup.isEmpty());
            if (localReplay) assertEquals(List.of("last", "after-restart"), local);
        }
    }
    @Test void restartAfterImportBeforeSourceRetirementPreservesBothCopiesAndDeduplicates() throws Exception {
        crash("import", 41); recover(false);
    }
    @Test void restartAfterSourceRetirementBeforeReplyRepeatsOnlyTheCommitReceipt() throws Exception {
        crash("retire", 42); recover(false);
    }
    @Test void restartDuringSecondFailoverKeepsTheUnresolvedPredecessorChain() throws Exception {
        crash("chain", 43); recover(true);
    }
    @Test void promotedPrimaryCrashesAfterApplyingAnImportedOperationBeforeItsLocalAck() throws Exception {
        crash("self-import", 44); recover(false, true);
    }
}
