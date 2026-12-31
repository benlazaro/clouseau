package com.droidenx.clouseau.ui;

import com.droidenx.clouseau.api.LogEntry;
import com.droidenx.clouseau.api.LogFormatter;
import com.droidenx.clouseau.api.LogParser;
import com.droidenx.clouseau.api.LogSyntaxHighlighter;
import com.droidenx.clouseau.core.AnnotationStore;
import com.droidenx.clouseau.core.MergeOrder;
import com.droidenx.clouseau.core.MergedEntries;
import com.droidenx.clouseau.core.MergedNotes;
import com.droidenx.clouseau.core.Notes;
import com.droidenx.clouseau.ui.theme.ClouseauColors;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import javax.swing.event.TableModelEvent;
import java.awt.*;
import java.text.MessageFormat;
import java.time.ZoneId;
import java.util.List;
import java.util.function.IntUnaryOperator;

/**
 * What every tab has, whatever it shows (D-21): the table and its model, the filter, find
 * and highlight bars, the detail pane, notes and the annotations dialog, follow mode, the
 * source timezone, the status bar and the center cards (rows, loading, plain text,
 * message); and the steps that touch several of them. One per {@link TabPanel}, shared by
 * every content the tab shows; contents reach it only through their own
 * {@link TabContext}. EDT only.
 */
final class SharedTabContext {

    /** What the shared parts need from the tab that owns them. */
    interface Host {
        /** What the tab shows, or null. */
        TabContent content();
        /** Follow turned on or off: the filter bar's toggle, or the user scrolling away from the newest row or back to it. */
        void setFollow(boolean on);
        /** The user changed a filter. */
        void filtersChanged();
        /** Whether a merged tab's files are read in more than one timezone. */
        boolean zonesDiffer();
        /** The timezone a merged tab's file {@code source} is read in. */
        java.time.ZoneId zoneOfSource(int source);
        /** The user clicked the status bar's timezone badge. */
        void showTimezoneDialog();
        void showTimeOffsetDialog(int source);
        void showSourceTimezoneDialog(int source);
        void showParserDialog(int source);
        /** Whether the row menu offers Reload: the tab shows a file. */
        boolean canReload();
        void reload();
        /** Whether the row menu offers Reconnect: the tab shows a live source. */
        boolean canReconnect();
        void reconnect();
    }

    private static final String CARD_ROWS = "content";
    private static final String CARD_LOADING = "loading";
    private static final String CARD_PLAIN = "plain";
    private static final String CARD_MESSAGE = "message";
    /** In {@link #tableCards}: the table's scroll pane. */
    private static final String CARD_TABLE = "table";
    /** Above the detail pane: the table, or the message card in its place. */
    private final JPanel tableCards = new JPanel(new CardLayout());

    private final JComponent tab;
    private final Host host;
    /** Replaced by {@link #setParsers} after the user creates a parser. */
    private List<LogParser> parsers;
    private final LogTableModel model = new LogTableModel();
    private final FilterBar filterBar;
    private final LogTableView tableView;
    private final JTable table;
    private final DetailPanel detailPanel;
    /** The table's right-click menu; Edit → Add Note… opens its note dialog. */
    private final RowMenu[] rowMenu = new RowMenu[1];
    private final FindBar findBar;
    private final HighlightNavBar highlightNavBar;
    private final JPanel centerCards = new JPanel(new CardLayout());
    private final TabStatusBar statusBar;

    private boolean follow = AppPrefs.isFollowByDefault();
    private ZoneId timezone = ZoneId.systemDefault();
    /** One file's {@link AnnotationStore}, or a merged view's {@link MergedNotes} (D-17). */
    private Notes notes = AnnotationStore.inMemory();
    /** True once this tab has told the user its annotations couldn't be saved. */
    private boolean annotationSaveWarned;
    private JDialog annotationsDialog;
    /** The key {@link AppPrefs#getWindowSize} keeps the Notes window's last size under. */
    private static final String NOTES_SIZE_KEY = "notes";
    private AnnotationsPanel annotationsPanel;
    /** True once a followed file was truncated in place, so older rows lost their text (D-16). */
    private boolean textLost;
    /** The running filter's progress while it reads text from the file, or -1. */
    private int filterPercent = -1;
    /** The bar over the rows, and their fade, while a filter or find reads the file. */
    private BusyIndicator busy;
    /** The plain-text view shown instead of the rows (UC-13), or null. Its content owns it. */
    private PlainTextView plainView;

    /** {@code formatters} and {@code highlighters} give the app's lists as they are now (see {@link DetailPanel}). */
    SharedTabContext(JComponent tab, Host host, List<LogParser> parsers,
                     java.util.function.Supplier<List<LogFormatter>> formatters,
                     java.util.function.Supplier<List<LogSyntaxHighlighter>> highlighters) {
        this.tab = tab;
        this.host = host;
        this.parsers = parsers;
        FilterBar[] fb = new FilterBar[1];
        fb[0] = new FilterBar(() -> {
            model.applyFilter(fb[0].buildFilter());
            host.filtersChanged();
        });
        filterBar = fb[0];
        filterBar.initFollow(follow, host::setFollow);
        StatusHolder status = new StatusHolder();
        model.setFilterProgressListener(percent -> {
            filterPercent = percent;
            if (busy != null) busy.filterProgress(percent);
            if (status.ready) updateStatusBar();
        });
        model.applyFilter(filterBar.buildFilter());

        // The find bar is built after the table, which it acts on; the renderer checks for null.
        FindBar[] find = new FindBar[1];
        RowMenu[] menu = rowMenu;
        tableView = new LogTableView(model, new LogTableView.Host() {
            @Override public Notes notes() { return notes; }
            @Override public boolean isFindMatch(int modelRow) { return find[0] != null && find[0].isMatch(modelRow); }
            @Override public String findQuery() { return find[0] != null ? find[0].markQuery() : null; }
            @Override public void showRowMenu(List<Integer> modelRows, int x, int y) { menu[0].show(modelRows, x, y); }
            @Override public void editNote(int modelRow) { if (menu[0] != null) menu[0].editNote(modelRow); }
        });
        table = tableView.table();
        // Follow is on while the view is at the newest row: scrolling up turns it off,
        // scrolling back to the end turns it on.
        tableView.onAtNewestChanged(this::atNewestChanged);
        if (!follow) tableView.stopAtNewest();
        HighlightNavBar[] nav = new HighlightNavBar[1];
        menu[0] = new RowMenu(model, table, new RowMenu.Host() {
            @Override public Notes notes() { return notes; }
            @Override public void notesSaved(boolean saved) { warnIfAnnotationsNotSaved(saved); }

            @Override public void highlightsChanged() {
                refreshDetail();
                nav[0].refresh();
            }

            @Override public void notesChanged() {
                table.repaint();
                refreshDetail();
                if (annotationsPanel != null && annotationsDialog != null && annotationsDialog.isVisible())
                    annotationsPanel.refresh();
            }

            @Override public void showFrom(java.time.Instant at) { filterBar.showFrom(at); }
            @Override public void showUpTo(java.time.Instant at) { filterBar.showUpTo(at); }
            @Override public MergedEntries mergedView() { return SharedTabContext.this.mergedView(); }
            @Override public void showTimeOffsetDialog(int source) { host.showTimeOffsetDialog(source); }
            @Override public void showSourceTimezoneDialog(int source) { host.showSourceTimezoneDialog(source); }
            @Override public void showParserDialog(int source) { host.showParserDialog(source); }
            @Override public void copyMessage() { SharedTabContext.this.copyMessage(); }
            @Override public void copyRaw() { SharedTabContext.this.copyRaw(); }
            @Override public void copyEntry() { SharedTabContext.this.copyEntry(); }
            @Override public FilterBar filterBar() { return filterBar; }
        });

        // The time popup's "Use selected row" reads the selected row's (corrected) time.
        filterBar.setSelectedTime(() -> {
            int viewRow = table.getSelectedRow();
            LogEntry e = viewRow < 0 ? null : model.getEntry(table.convertRowIndexToModel(viewRow));
            return e != null ? e.timestamp() : null;
        });

        detailPanel = new DetailPanel(formatters, highlighters, this::currentDetail);
        detailPanel.setSelection(this::selectedDetails);
        // The table's place above the detail pane: the rows, or a message instead of them
        // (a missing file, a source that couldn't connect), with the detail pane left empty.
        // Over the rows: the bar and fade that show a filter or find still reading the file.
        busy = new BusyIndicator(tableView.scrollPane());
        model.setFindProgressListener(busy::findProgress);
        tableCards.add(busy.component(), CARD_TABLE);
        JSplitPane split = new RememberedSplit(tableCards, detailPanel);
        // Ctrl+C copies the selected line's message, Ctrl+Alt+C its raw text, Ctrl+Shift+C the
        // whole entry, from the table or the detail pane alike; the pane flashes and confirms
        // what was copied. Ctrl+C is bound on the table itself, ahead of its row copy (tab-joined
        // cells), so the pane keeps its own Ctrl+C for selected text.
        table.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_C, Keys.MENU), "copyMessage");
        table.getActionMap().put("copyMessage", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { detailPanel.copyMessage(); }
        });
        InputMap keys = split.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        keys.put(DetailPanel.COPY_RAW_KEY, "copyRawLine");
        keys.put(DetailPanel.COPY_ENTRY_KEY, "copyEntry");
        split.getActionMap().put("copyRawLine", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { detailPanel.copyRaw(); }
        });
        split.getActionMap().put("copyEntry", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { detailPanel.copyEntry(); }
        });
        centerCards.add(split, CARD_ROWS);
        centerCards.add(buildLoadingPanel(), CARD_LOADING);

        statusBar = new TabStatusBar(host::showTimezoneDialog);
        status.ready = true;
        updateTimezoneBadge();
        findBar = find[0] = new FindBar(table, FindBar.searchIn(model));
        findBar.setHighlighter(new FindBar.Highlighter() {
            @Override public void highlight(java.util.List<Integer> modelRows, Integer slot) {
                if (rowMenu[0] != null) rowMenu[0].highlightRows(modelRows, slot);
            }
            @Override public Color highlightOf(int modelRow) { return model.getHighlight(modelRow); }
            @Override public boolean ruleColored(int modelRow) { return model.isRuleColored(modelRow); }
        });
        highlightNavBar = nav[0] = new HighlightNavBar(table, model);
        highlightNavBar.setOnClearAll(() -> { if (rowMenu[0] != null) rowMenu[0].clearAllHighlights(); });
        highlightNavBar.setOnClearColor(slot -> { if (rowMenu[0] != null) rowMenu[0].clearHighlightColor(slot); });
        highlightNavBar.setManualHighlights(this::hasHighlights);
        highlightNavBar.setOnEditRules(() -> HighlightRulesDialog.open(window(), null));
        // Rules apply to every tab (D-29); a background match repaints and refreshes the bar.
        model.setRuleHitsListener(() -> {
            highlightNavBar.refresh();
            refreshDetail();
        });
        model.setHighlightRules(HighlightRuleSet.compiled());
        ClouseauColors.onThemeChange(table, this::reapplyHighlightsForTheme);

        model.addTableModelListener(e -> {
            TabContent content = host.content();
            boolean loading = content != null && content.loading();
            if (follow && !loading && e.getType() == TableModelEvent.INSERT)
                SwingUtilities.invokeLater(tableView::followNewest);
            updateStatusBar();
            // Filtering, loading or trimming changes which highlighted rows show.
            if (e.getType() != TableModelEvent.UPDATE || e.getLastRow() == Integer.MAX_VALUE)
                highlightNavBar.refresh();
            // ...and moves rows, so the find's matches go stale; appending moves none.
            if (e.getType() == TableModelEvent.DELETE
                    || e.getType() == TableModelEvent.UPDATE && e.getLastRow() == Integer.MAX_VALUE)
                findBar.rowsChanged();
        });
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                detailPanel.selectionChanged();
                highlightNavBar.updatePosition();
            }
        });
    }

    /** Set once the status bar exists, so the filter's progress can show on it. */
    private static final class StatusHolder { boolean ready; }

    // ── Parts, for the tab's layout ──────────────────────────────────────────

    FilterBar filterBar() { return filterBar; }
    FindBar findBar() { return findBar; }
    HighlightNavBar highlightNavBar() { return highlightNavBar; }
    JComponent centerCards() { return centerCards; }
    TabStatusBar statusBar() { return statusBar; }
    LogTableModel model() { return model; }
    LogTableView tableView() { return tableView; }
    JTable table() { return table; }
    Notes notes() { return notes; }

    Window window() { return SwingUtilities.getWindowAncestor(tab); }

    // ── What the tab knows ───────────────────────────────────────────────────

    List<LogParser> parsers() { return parsers; }

    /** Takes the window's parsers after the user saved one. */
    void setParsers(List<LogParser> parsers) { this.parsers = parsers; }

    boolean follow() { return follow; }

    /**
     * Follow turned on or off (the toggle, the View menu, a restored session). Follow only
     * decides whether the view keeps the newest row in sight; new rows arrive either way.
     * On goes to the newest row, wherever the view was; off leaves the view where it is.
     */
    void setFollow(boolean on) {
        boolean was = follow;
        follow = on;
        filterBar.setFollowSelected(on);
        if (on && !was) SwingUtilities.invokeLater(tableView::scrollToNewest);
        else if (!on && was) tableView.stopAtNewest();
    }

    /**
     * The user scrolled away from the newest row, or back to it: Follow follows, as if
     * toggled, without moving the view.
     */
    private void atNewestChanged(boolean atNewest) {
        if (atNewest == follow) return;
        follow = atNewest;
        host.setFollow(atNewest);   // the toggle, the plain-text view and the menu catch up
    }

    ZoneId timezone() { return timezone; }

    /** Sets the source timezone and updates the status bar badge. Doesn't reload. */
    void setTimezone(ZoneId zone) {
        timezone = zone;
        updateTimezoneBadge();
    }

    void updateTimezoneBadge() {
        statusBar.setTimezone(timezone, host.zonesDiffer());
    }

    /** The merged view the table shows, or null. */
    MergedEntries mergedView() {
        return model.entryRows() instanceof MergedEntries m ? m : null;
    }

    /** True while a file is shown as plain text instead of rows (UC-13). */
    boolean isPlain() { return plainView != null; }

    // ── Steps ────────────────────────────────────────────────────────────────

    /**
     * Empties the tab for a content's load (D-21): plain-text mode, rows, notes, what an
     * earlier load left in the status bar, and, unless {@code keepFilters}, the logger
     * filter and column layout.
     */
    void reset(boolean keepFilters) {
        leavePlain();
        textLost = false;
        notes = AnnotationStore.inMemory();
        annotationSaveWarned = false;
        model.clear();
        if (!keepFilters) {
            filterBar.clearLoggers();
            tableView.resetColumns();
        }
    }

    void showLoading() { showCard(CARD_LOADING); }

    void showRows() { showMessageCard(false); }

    /**
     * Adds the message card a tab shows instead of rows (a restored tab, D-19, or a source
     * that couldn't connect). It takes the table's place; the detail pane stays, empty.
     */
    void addMessageCard(JComponent card) { tableCards.add(card, CARD_MESSAGE); }

    void showMessageCard(boolean show) {
        ((CardLayout) tableCards.getLayout()).show(tableCards, show ? CARD_MESSAGE : CARD_TABLE);
        detailPanel.setBlank(show);
        showCard(CARD_ROWS);
    }

    private void showCard(String name) {
        ((CardLayout) centerCards.getLayout()).show(centerCards, name);
    }

    /** Shows a file as plain text instead of rows: hides the bars that act on rows (UC-13). */
    void showPlain(PlainTextView view) {
        leavePlain();
        findBar.cancel();
        filterBar.setVisible(false);
        findBar.setVisible(false);
        highlightNavBar.setVisible(false);
        plainView = view;              // only now: the status bar asks it for its line count
        centerCards.add(view, CARD_PLAIN);
        showCard(CARD_PLAIN);
        updateStatusBar();
    }

    /** Back to the rows; the plain-text view's content stops it. */
    private void leavePlain() {
        if (plainView == null) return;
        centerCards.remove(plainView);
        plainView = null;
        filterBar.setVisible(true);
        highlightNavBar.refresh();
        showCard(CARD_ROWS);
    }

    // ── The window's Edit and View menus act on the active tab through these ──────────

    /** Sets what the first column counts, and its title: Line on a file, # otherwise. */
    void setNumbering(LogTableModel.Numbering n) {
        model.setNumbering(n);
        tableView.numberingChanged();
    }

    /**
     * Clear Table empties what a live source streamed, or hides what a file tab has shown so
     * far once it has loaded. Not on a merged view: clearing it would stop it following.
     */
    boolean canClearTable() {
        TabContent content = host.content();
        if (content instanceof LiveContent) return true;
        return content instanceof FileContent file && !file.isPlain() && !file.loading();
    }

    boolean hasEntry() { return plainView == null && detailPanel.hasEntry(); }

    void copyMessage() { detailPanel.copyMessage(); }
    void copyRaw()     { detailPanel.copyRaw(); }
    void copyEntry()   { detailPanel.copyEntry(); }

    /** What copying the selected rows takes. */
    String selectionText(DetailPanel.CopyKind kind) { return detailPanel.copyText(kind, selectedDetails()); }

    /** F3 / Shift+F3: the next or previous match, or the find bar when nothing is searched yet. */
    void findStep(int direction) {
        if (plainView == null && detailPanel.hasFocusInside()) detailPanel.findStep(direction);
        else if (plainView == null && findBar.hasQuery()) findBar.navigate(direction);
        else openFind();
    }

    /** The one selected row's model index, or -1 (none, several, or the plain-text view). */
    private int singleSelectedRow() {
        if (plainView != null || table.getSelectedRowCount() != 1) return -1;
        return table.convertRowIndexToModel(table.getSelectedRow());
    }

    boolean canEditNote() { return singleSelectedRow() >= 0; }

    /** Whether the selected row already has a note: the menu then says Edit Note…. */
    boolean selectedHasNote() {
        int row = singleSelectedRow();
        return row >= 0 && notes.at(model.ordinalAt(row)) != null;
    }

    void editNote() {
        int row = singleSelectedRow();
        if (row >= 0) rowMenu[0].editNote(row);
    }

    boolean hasNotes() { return notes.size() > 0; }

    /** Whether any row in the tab is highlighted, hidden by the filters or not. */
    boolean hasHighlights() { return model.hasHighlights() || !notes.highlights().isEmpty(); }

    /** Edit → Clear All Highlights…: the highlight bar's Clear All, asking first as it does. */
    void clearAllHighlights() { if (rowMenu[0] != null) rowMenu[0].clearAllHighlights(); }

    boolean wrapLines() { return detailPanel.wrapLines(); }
    void toggleWrap()   { detailPanel.toggleWrap(); }
    void changeTextSize(int step) { detailPanel.changeTextSize(step); }

    void clearFilters() { filterBar.clear(); }

    /**
     * Ctrl+F: the plain-text view's find; with focus in the detail pane, the pane's find (its
     * first query the table's); else the table's find bar.
     */
    void openFind() {
        if (plainView != null) plainView.openFind();
        else if (detailPanel.hasFocusInside()) detailPanel.openFind(findBar.hasQuery() ? findBar.query() : null);
        else findBar.open();
    }

    /** The rows are loaded with these notes (null: keep the empty ones): show them and their highlights. */
    void loaded(Notes loaded) {
        if (loaded != null) notes = loaded;
        applySavedHighlights();
    }

    /**
     * Shows rows whose order changed from {@code from} on ({@code before} still holds the
     * old one): re-filters, and keeps highlights, notes and the selection on their entries.
     */
    void reordered(MergeOrder before, MergeOrder after, int from) {
        IntUnaryOperator moved = o -> after.ordinalOf(before.source(o), before.row(o));
        int viewRow = table.getSelectedRow();
        int selected = viewRow >= 0 ? model.ordinalAt(table.convertRowIndexToModel(viewRow)) : -1;
        boolean done = model.reorderTail(from, moved, after.size());
        if (notes instanceof MergedNotes merged) merged.setOrder(after);
        findBar.clearMatches();
        Runnable restore = () -> {
            if (selected >= 0) {
                int row = model.rowOfOrdinal(selected >= from ? moved.applyAsInt(selected) : selected);
                int v = row >= 0 ? table.convertRowIndexToView(row) : -1;
                if (v >= 0) {
                    table.setRowSelectionInterval(v, v);
                    if (!follow) table.scrollRectToVisible(table.getCellRect(v, 0, true));
                }
            }
            if (follow) tableView.followNewest();
            refreshDetail();
        };
        if (done) restore.run();
        else model.whenFiltered(restore);
    }

    /** A followed file was truncated in place, so older rows lost their text (D-16). */
    void textLost() {
        textLost = true;
        table.repaint();
        refreshDetail();
        updateStatusBar();
    }

    /** Counts, notes or timezones changed: repaint the rows and update the status bar. */
    void statusChanged() {
        table.repaint();
        updateStatusBar();
        updateTimezoneBadge();
    }

    /**
     * Empties the table after asking. A file tab hides its rows so far and shows what is
     * written from here on: its rows stay in the index, so line numbers, notes and highlights
     * stay right, and Reload shows them again. Other content is emptied and follows on from
     * here (or stops showing what it loaded).
     */
    void clearTable() {
        if (!canClearTable()) return;
        if (!ManagerDialogs.confirm(window(), Messages.get("table.clear.confirm.title"),
                Messages.get("table.clear.confirm.message"), Messages.get("confirm.clear"))) return;
        TabContent content = host.content();
        if (content instanceof FileContent) {
            // Followed rows are appended on the EDT, so none slips in between.
            model.hideBefore(model.nextOrdinal());
        } else {
            if (content != null) content.setFollow(false);
            model.clear();
            textLost = false;
            if (content != null) content.cleared();
            if (follow && content != null) content.setFollow(true);
        }
        refreshDetail();
        findBar.clearMatches();
        updateStatusBar();
    }

    void updateStatusBar() {
        if (plainView != null) {
            statusBar.setPlainLines(plainView.lineCount());
            return;
        }
        TabContent content = host.content();
        String note = content != null ? content.statusNote() : "";
        if (textLost) note += Messages.get("status.rotated");
        if (filterPercent >= 0) note += MessageFormat.format(Messages.get("status.filtering"), filterPercent);
        statusBar.setRows(model.getRowCount(), model.lineCount(), model.getTrimmedCount(), note);
    }

    // ── Notes and the detail pane ────────────────────────────────────────────

    /**
     * Repaints highlighted rows in the new theme's palette. The model holds colors, but notes
     * store palette slots (DESIGN.md D-15), so the slots are applied again.
     */
    private void reapplyHighlightsForTheme() {
        model.refreshPalette();
        model.clearAllHighlights();
        applySavedHighlights();
    }

    /** Shows the highlights saved with the file on the rows they attached to. */
    private void applySavedHighlights() {
        Color[] palette = ClouseauColors.highlightColors();
        notes.highlights().forEach((ord, slot) -> {
            if (slot >= 0 && slot < palette.length) model.setHighlightAtOrdinal(ord, palette[slot]);
        });
        highlightNavBar.refresh();
    }

    /**
     * Tells the user, once per opened file, that annotations couldn't be saved next to
     * the log or in the data folder. They stay in memory until the tab closes.
     */
    void warnIfAnnotationsNotSaved(boolean saved) {
        if (saved || annotationSaveWarned) return;
        annotationSaveWarned = true;
        JOptionPane.showMessageDialog(window(),
                MessageFormat.format(Messages.get("annotation.save.failed.message"),
                        String.valueOf(notes.getSavePath())),
                Messages.get("annotation.save.failed.title"),
                JOptionPane.WARNING_MESSAGE);
    }

    /** Opens (or brings to front) the non-modal annotations panel dialog. */
    void showAnnotationsDialog() {
        Window owner = window();
        if (annotationsDialog == null || !annotationsDialog.isDisplayable()) {
            annotationsPanel = new AnnotationsPanel(
                    () -> notes, model, table,
                    () -> annotationsDialog.setVisible(false),
                    saved -> { warnIfAnnotationsNotSaved(saved); refreshDetail(); },
                    ordinal -> {
                        int row = model.rowOfOrdinal(ordinal);
                        if (row >= 0 && rowMenu[0] != null) rowMenu[0].editNote(row);
                    });
            annotationsDialog = new JDialog(owner, Messages.get("annotations.dialog.title"),
                    Dialog.ModalityType.MODELESS);
            annotationsDialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
            annotationsDialog.add(annotationsPanel);
            // Esc closes it, as the panel's Close does (an edit in the table takes Esc first).
            JDialog dialog = annotationsDialog;
            dialog.getRootPane().registerKeyboardAction(e -> dialog.setVisible(false),
                    KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
                    JComponent.WHEN_IN_FOCUSED_WINDOW);
            // Opens at the size it was left at, hidden or closed.
            dialog.addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override public void componentHidden(java.awt.event.ComponentEvent e) {
                    AppPrefs.setWindowSize(NOTES_SIZE_KEY, dialog.getSize());
                }
            });
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override public void windowClosing(java.awt.event.WindowEvent e) {
                    AppPrefs.setWindowSize(NOTES_SIZE_KEY, dialog.getSize());
                }
            });
            Dimension min = new Dimension(420, 220);
            Dimension saved = AppPrefs.getWindowSize(NOTES_SIZE_KEY);
            annotationsDialog.setSize(saved != null
                    ? new Dimension(Math.max(saved.width, min.width), Math.max(saved.height, min.height))
                    : new Dimension(880, 360));
            annotationsDialog.setMinimumSize(min);
            annotationsDialog.setLocationRelativeTo(owner);
        } else {
            annotationsPanel.refresh();
        }
        annotationsDialog.setVisible(true);
        annotationsDialog.toFront();
    }

    /** What the detail panel should show for the selected row, or null. */
    private DetailPanel.Content currentDetail() {
        int viewRow = table.getSelectedRow();
        return viewRow < 0 ? null : detailAt(table.convertRowIndexToModel(viewRow));
    }

    /**
     * The selected rows' entries in table order, up to {@link DetailPanel#MAX_COPIED}. A
     * continuation row whose entry is also selected is left out: it's already part of that entry.
     */
    private List<DetailPanel.Content> selectedDetails() {
        int[] rows = java.util.Arrays.stream(table.getSelectedRows()).map(table::convertRowIndexToModel).toArray();
        java.util.BitSet covered = new java.util.BitSet();
        for (int row : java.util.Arrays.stream(rows).boxed()
                .sorted(java.util.Comparator.comparingInt(model::ordinalAt)).toList()) {
            int ordinal = model.ordinalAt(row);
            if (ordinal < 0 || covered.get(ordinal)) continue;
            covered.set(ordinal + 1, ordinal + 1 + model.getContinuationLines(row).size());
        }
        return java.util.Arrays.stream(rows)
                .filter(row -> model.ordinalAt(row) >= 0 && !covered.get(model.ordinalAt(row)))
                .limit(DetailPanel.MAX_COPIED)
                .mapToObj(this::detailAt)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /** What the detail pane shows for a row, or null for a row with no entry. */
    private DetailPanel.Content detailAt(int modelRow) {
        LogEntry entry = modelRow >= 0 ? model.getEntry(modelRow) : null;
        if (entry == null) return null;
        int ordinal = model.ordinalAt(modelRow);
        MergedEntries merged = mergedView();
        long shift = merged != null && ordinal >= 0 && ordinal < merged.size()
                ? merged.offsetMillis(merged.sourceOf(ordinal)) : 0;
        java.time.ZoneId zone = merged != null && ordinal >= 0 && ordinal < merged.size()
                ? host.zoneOfSource(merged.sourceOf(ordinal)) : timezone;
        return new DetailPanel.Content(entry, model.getRowColor(modelRow),
                notes.at(ordinal), model.getContinuationLines(modelRow), shift, where(modelRow, ordinal, merged), zone);
    }

    /**
     * Where an entry is, said so it can't be taken for anything else: "file line 13" on a
     * file, "db.log, line 13" in a merged view (the file named, so just "line"), and
     * "#1042 since connecting" on a live source, which isn't a line of any file.
     */
    private String where(int modelRow, int ordinal, MergedEntries merged) {
        if (ordinal < 0) return null;
        String line = String.valueOf(model.lineNumber(modelRow));
        return switch (model.numbering()) {
            case FILE_LINES -> MessageFormat.format(Messages.get("detail.title.file.line"), line);
            case POSITION -> merged != null && ordinal < merged.size()
                    ? MessageFormat.format(Messages.get("detail.title.merged.line"),
                            merged.sources().get(merged.sourceOf(ordinal)).name(), line)
                    : null;
            case RECEIVED -> MessageFormat.format(Messages.get("detail.title.received"), String.valueOf(ordinal + 1));
        };
    }

    void refreshDetail() {
        detailPanel.refresh();
    }

    void applyWrapLines(boolean wrap) {
        detailPanel.setWrapLines(wrap);
    }

    /** Rebuilds timestamp formatters from the current preference and refreshes the table and detail panel. */
    void refreshTimezone() {
        model.refreshTimezone();
        detailPanel.refreshTimezone();
        filterBar.displayTimezoneChanged();
        updateTimezoneBadge();
    }

    /** The tab closed: release the model. Its content was disposed first. */
    void dispose() {
        model.dispose();
    }

    private static JPanel buildLoadingPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        ClouseauColors.themedBackground(panel, ClouseauColors::loadingBackground);

        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setBorderPainted(false);
        ClouseauColors.themedForeground(bar, ClouseauColors::progressForeground);
        ClouseauColors.themedBackground(bar, ClouseauColors::progressBackground);
        bar.setPreferredSize(new Dimension(280, 4));

        JLabel label = new JLabel(Messages.get("loading.message"), SwingConstants.CENTER);
        ClouseauColors.themedForeground(label, ClouseauColors::dimForeground);
        label.setFont(label.getFont().deriveFont(13f));

        JPanel inner = new JPanel(new MigLayout("insets 0", "[280!]", "[]10[]"));
        inner.setOpaque(false);
        inner.add(bar, "wrap, h 4!");
        inner.add(label, "growx");

        panel.add(inner, BorderLayout.CENTER);
        return panel;
    }

    /**
     * The table over the detail pane. A new tab opens at the ratio the user last dragged the
     * divider to, in any tab (kept in the settings, so it outlasts a restart), and keeps that
     * ratio as the window resizes.
     */
    static final class RememberedSplit extends JSplitPane {
        private final java.awt.event.MouseListener onRelease = new java.awt.event.MouseAdapter() {
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { remember(); }
        };

        RememberedSplit(Component top, Component bottom) {
            super(JSplitPane.VERTICAL_SPLIT, top, bottom);
            double ratio = AppPrefs.getDetailSplitRatio();
            setResizeWeight(ratio);
            addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override public void componentResized(java.awt.event.ComponentEvent e) {
                    if (getHeight() <= 0) return;
                    removeComponentListener(this);
                    setDividerLocation(ratio);
                }
            });
            hookDivider();
        }

        /** A theme switch installs a new UI, and with it a new divider to listen to. */
        @Override public void updateUI() {
            super.updateUI();
            hookDivider();
        }

        private void hookDivider() {
            if (onRelease != null && getUI() instanceof javax.swing.plaf.basic.BasicSplitPaneUI ui) {
                ui.getDivider().removeMouseListener(onRelease);
                ui.getDivider().addMouseListener(onRelease);
            }
        }

        /** The ratio the user just dragged to: for new tabs, and for this one as it resizes. */
        private void remember() {
            int space = getHeight() - getDividerSize();
            if (space <= 0) return;
            double ratio = AppPrefs.clampSplitRatio((double) getDividerLocation() / space);
            setResizeWeight(ratio);
            AppPrefs.setDetailSplitRatio(ratio);
        }
    }
}
