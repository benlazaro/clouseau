package com.droidenx.clouseau.ui;

import com.droidenx.clouseau.api.LogParser;
import com.droidenx.clouseau.core.RegexLogParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** The copy commands act on every selected row. */
class CopySelectionTest {

    private static final LogParser PARSER = new RegexLogParser("test",
            Pattern.compile("(?<timestamp>\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d) (?<level>[A-Z]+) (?<message>.*)"),
            "yyyy-MM-dd HH:mm:ss");

    private static final String FIRST = "2026-11-07 10:00:00 INFO first";
    private static final String BOOM = "2026-11-07 10:00:01 ERROR boom";
    private static final String FRAME = "    at com.example.Main.run(Main.java:1)";
    /** A level nothing knows: its own row, and part of the entry above it in the detail pane. */
    private static final String EXTRA = "2026-11-07 10:00:01 NOTE extra";
    private static final String LAST = "2026-11-07 10:00:02 INFO last";

    @TempDir Path dir;

    private static <T> T onEdt(Callable<T> c) throws Exception {
        AtomicReference<T> out = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try { out.set(c.call()); } catch (Exception e) { throw new RuntimeException(e); }
        });
        return out.get();
    }

    @Test
    void copiesEverySelectedRowInTableOrder() throws Exception {
        Path file = Files.writeString(dir.resolve("app.log"), String.join("\n", FIRST, BOOM, FRAME, EXTRA, LAST) + "\n");
        TabPanel panel = onEdt(() -> new TabPanel(List.of(PARSER), List.of(), List.of()));
        JTable table = panel.getLogTable();
        LogTableModel model = (LogTableModel) table.getModel();
        try {
            onEdt(() -> { panel.load(file, Optional.of(PARSER)); return null; });
            long end = System.currentTimeMillis() + 10_000;
            while (onEdt(model::getTotalCount) != 5 || onEdt(model::getRowCount) != 3) {
                if (System.currentTimeMillis() > end) throw new AssertionError("timed out");
                Thread.sleep(20);
            }
            SharedTabContext tab = panel.actions();
            // The frame and the unknown-level line are hidden rows, copied with their entry.
            onEdt(() -> { table.setRowSelectionInterval(0, 2); return null; });
            String raw = String.join("\n", FIRST, BOOM, FRAME, EXTRA, LAST);
            assertThat(onEdt(() -> tab.selectionText(DetailPanel.CopyKind.RAW))).isEqualTo(raw);
            assertThat(onEdt(() -> tab.selectionText(DetailPanel.CopyKind.MESSAGE)))
                    .isEqualTo(String.join("\n", "first", "boom", FRAME, EXTRA, "last"));
            String entries = onEdt(() -> tab.selectionText(DetailPanel.CopyKind.ENTRY));
            assertThat(entries.split("\n\n")).hasSize(3);
            assertThat(entries).contains("first", "boom", FRAME.strip(), "last", "Level:");

            // With UNKNOWN rows shown and selected too, each line is still copied once.
            onEdt(() -> { model.applyFilter(entry -> true); return null; });
            while (onEdt(model::getRowCount) != 5) {
                if (System.currentTimeMillis() > end) throw new AssertionError("timed out");
                Thread.sleep(20);
            }
            onEdt(() -> { table.setRowSelectionInterval(0, 4); return null; });
            assertThat(onEdt(() -> tab.selectionText(DetailPanel.CopyKind.RAW))).isEqualTo(raw);
        } finally {
            onEdt(() -> { panel.dispose(); return null; });
        }
    }
}
