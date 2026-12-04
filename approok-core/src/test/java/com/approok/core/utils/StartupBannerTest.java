package com.approok.core.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class StartupBannerTest {

    private static final String POPPY = "\u001B[38;2;203;57;48m";
    private static final String RESET = "\u001B[0m";
    private static final String NODE = "01f1ebaf-4a38-1b2f-a508-83b83e82f293";
    private static final StartupBanner.Info INFO = StartupBanner.Info.of(
            "sharetheflow-local", "sharetheflow-container", NODE, "9.3.24");

    @Test
    void compactRookSpansTheWordmarkAndBothMetadataRows() {
        var rows = StartupBanner.render(INFO, "compact", true, true, true);
        assertEquals(13, rows.size());
        assertTrue(rows.get(2).contains(POPPY + "███  ██  ███" + RESET + "    ▄▄▄  ████▄ ████▄"));
        assertTrue(rows.get(10).contains(POPPY + " ██████████ " + RESET));
        assertTrue(rows.get(1).substring(1, rows.get(1).length() - 1).isBlank());
        assertTrue(rows.get(11).substring(1, rows.get(11).length() - 1).isBlank());
        int wordmarkColumn = uncolored(rows.get(3)).indexOf("██ ██ ██ ██");
        assertTrue(wordmarkColumn > 0);
        String identity = uncolored(rows.get(9));
        String node = uncolored(rows.get(10));
        assertEquals(wordmarkColumn, identity.indexOf("version"));
        assertEquals(wordmarkColumn, node.indexOf("nodeId"));
        assertTrue(identity.contains("version 9.3.24  ·  cluster sharetheflow-local  ·  service sharetheflow-container"));
        assertTrue(node.contains(NODE));
        assertAligned(rows);
        assertEquals(rows.stream().map(StartupBannerTest::uncolored).toList(),
                StartupBanner.render(INFO, "compact", false, true, true));
        assertEquals(rows, StartupBanner.render(INFO, "neo", true, true, true));
    }

    @Test
    void blockKeepsTheBigRookAndWordmarkAboveTheIdentityFields() {
        var rows = StartupBanner.render(INFO, "block", false, true, true);
        assertEquals(14, rows.size());
        assertTrue(rows.getFirst().startsWith("╔"));
        assertTrue(rows.get(2).contains("██ ██ ██     ███"));
        assertTrue(rows.get(9).contains("version  9.3.24"));
        assertTrue(rows.get(12).contains("nodeId   " + NODE));
        assertAligned(rows);
        var colored = StartupBanner.render(INFO, "block", true, true, true);
        assertTrue(colored.get(2).contains(POPPY + "██ ██ ██" + RESET + "     ███"));
        assertEquals(rows, colored.stream().map(StartupBannerTest::uncolored).toList());
    }

    @Test
    void asciiStyleWritesThreeUncoloredUnframedLines() {
        assertEquals(List.of("[ AppRook 9.3.24 ]",
                "cluster=sharetheflow-local   service=sharetheflow-container", "nodeId=" + NODE),
                StartupBanner.render(INFO, "ascii", true, true, true));
    }

    @Test
    void aTerminalWithoutUnicodeCanRenderTheCompactCardInBasicAnsi() {
        var rows = StartupBanner.render(INFO, "compact", true, false, false);
        assertTrue(rows.getFirst().startsWith("+"));
        assertTrue(rows.get(2).contains("\u001B[31m###  ##  ###" + RESET));
        assertTrue(uncolored(rows.get(9)).contains("  |  "));
        assertFalse(String.join("", rows).chars().anyMatch(ch -> ch > 127));
        assertAligned(rows);
    }

    private static void assertAligned(List<String> rows) {
        int width = rows.getFirst().length();
        assertTrue(rows.stream().map(StartupBannerTest::uncolored)
                .allMatch(row -> row.length() == width));
    }

    private static String uncolored(String row) {
        return row.replaceAll("\u001B\\[[0-9;]*m", "");
    }
}
