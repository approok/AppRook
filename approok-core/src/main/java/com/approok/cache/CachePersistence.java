package com.approok.cache;

import com.approok.core.Context;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import static java.nio.file.StandardOpenOption.*;

/**
 * Owns a node's durable cache directory and exclusive filesystem lock. The cluster
 * and logical node name determine the subdirectory. Keep those names and the root
 * stable across restarts to recover the same replication identity and journals.
 */
final class CachePersistence implements AutoCloseable {
    private final Path directory;
    private final FileChannel owner;
    private final FileLock lock;
    private final Set<String> legacyNames = ConcurrentHashMap.newKeySet();
    private final Set<String> partitionNames = ConcurrentHashMap.newKeySet();
    final String identity;

    /**
     * Locks the directory and loads or creates the persistent replication identity.
     * @param context startup context with an enabled persistence directory and node name
     * @throws IllegalStateException if the directory, identity or lock cannot be opened
     */
    CachePersistence(Context context) {
        FileChannel opened = null;
        FileLock acquired = null;
        try {
            String scope = context.getClusterName() + ":" + java.util.Objects.requireNonNull(context.getName(), "Node name is required for durable caching");
            directory = Path.of(context.getAppRookConfig().getCachePersistenceDirectory()).toAbsolutePath()
                    .resolve(fileName(scope));
            Files.createDirectories(directory);
            opened = FileChannel.open(directory.resolve("owner.lock"), CREATE, WRITE);
            acquired = opened.tryLock();
            if (acquired == null) throw new IOException("Cache persistence directory already owned: " + directory);
            // The directory lock makes this inventory stable until this node opens another journal.
            try (DirectoryStream<Path> journals = Files.newDirectoryStream(directory, "*.wal")) {
                for (Path journal : journals) {
                    String file = journal.getFileName().toString();
                    int suffix = file.indexOf('.');
                    if (suffix != 36) continue;
                    String name = file.substring(0, suffix);
                    if (file.equals(name + ".wal")) legacyNames.add(name);
                    else if (file.endsWith(".placement.wal") || file.endsWith(".partition.wal")) partitionNames.add(name);
                }
            }
            Path identityFile = directory.resolve("identity");
            if (Files.exists(identityFile)) identity = UUID.fromString(Files.readString(identityFile)).toString();
            else {
                identity = UUID.randomUUID().toString();
                Path next = directory.resolve("identity.next");
                try (FileChannel output = FileChannel.open(next, CREATE, TRUNCATE_EXISTING, WRITE)) {
                    ByteBuffer bytes = StandardCharsets.UTF_8.encode(identity);
                    while (bytes.hasRemaining()) output.write(bytes);
                    output.force(true);
                }
                Files.move(next, identityFile, StandardCopyOption.ATOMIC_MOVE);
            }
            owner = opened; lock = acquired;
            context.setCacheReplicationIdentity(identity);
        } catch (Exception error) {
            try { if (acquired != null) acquired.release(); } catch (IOException ignored) { }
            try { if (opened != null) opened.close(); } catch (IOException ignored) { }
            throw new IllegalStateException("Cannot open durable cache storage", error);
        }
    }

    static String fileName(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }
    /**
     * Opens or recovers the journal for the named cache.
     * @param cache cache whose name selects the journal
     * @param maxBytes per-cache journal capacity in bytes
     * @return opened journal, to be closed by the cache
     */
    CacheDurableStore open(CacheWrapper<?> cache, long maxBytes) {
        String name = fileName(cache.getName());
        Path path = directory.resolve(name + ".wal");
        try { return new CacheDurableStore(path, maxBytes); }
        finally { if (!Files.notExists(path)) legacyNames.add(name); }
    }

    boolean hasLegacyJournal(String name) { return legacyNames.contains(fileName(name)); }
    boolean ownsPartitionName(String name) { return partitionNames.contains(fileName(name)); }
    void rememberPartitionName(String name) { partitionNames.add(fileName(name)); }
    /** Opens the separate placement journal under the same node ownership lock. */
    CacheDurableStore openPartitionPlacement(String cacheName, long maxBytes, boolean create) {
        Path path = directory.resolve(fileName(cacheName) + ".placement.wal");
        if (!create && Files.notExists(path)) return null;
        return partitionJournal(cacheName, path, maxBytes);
    }

    /** Opens the journal for one shard under the node's exclusive persistence lock. */
    CacheDurableStore openPartition(PartitionPrimaryJournal.Scope scope, long maxBytes, boolean create) {
        String file = fileName(scope.cacheName()) + "." + fileName(scope.layoutAuthority())
                + "." + scope.partition() + ".partition.wal";
        Path path = directory.resolve(file);
        if (!create && Files.notExists(path)) return null;
        return partitionJournal(scope.cacheName(), path, maxBytes);
    }

    private CacheDurableStore partitionJournal(String name, Path path, long maxBytes) {
        try { return new CacheDurableStore(path, maxBytes); }
        finally {
            if (!Files.notExists(path)) {
                rememberPartitionName(name);
            }
        }
    }

    /**
     * Releases the filesystem lock and closes the owner channel.
     * @throws IllegalStateException if closing ownership fails
     */
    @Override public void close() {
        try { lock.release(); owner.close(); }
        catch (IOException error) { throw new IllegalStateException("Cannot close cache persistence", error); }
    }
}
