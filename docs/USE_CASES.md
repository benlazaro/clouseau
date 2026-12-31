# Clouseau Use Cases

> **Status:** Draft · **Last updated:** 2026-11-23
>
> This document describes *what Clouseau is for*: who uses it, what they are trying to
> accomplish, and what it deliberately does not do. It is the reference reviewers use to
> judge whether a contribution fits the project. If your change adds, removes, or alters
> a user-visible behavior, update the relevant use case in the same pull request.
>
> The companion document [`DESIGN.md`](DESIGN.md) describes *how* the system meets these
> use cases.

---

## 1. Vision

Production logs are hard to read. Clouseau is a desktop log viewer that makes them easy
to read: errors and warnings stand out at a glance, irrelevant noise can be filtered
away, and compressed archives open directly. It should stay stable when left running for
long periods.

Clouseau is also a **collaboration tool**. People in the field investigate a log, annotate
what they found, and hand the log plus their notes to the development team, who pick up
exactly where the field left off.

## 2. Personas

| Persona | Who they are | What they need |
|---|---|---|
| **Field engineer** | Support, operations, or on-site staff who first see a problem. May not know the codebase. | Open whatever log they were sent, quickly find errors, mark what looks suspicious, and pass it on. |
| **Developer** | Engineer on the product team who receives escalations or debugs locally. | Read logs from tickets, email, and their own machine; filter down to the components they own; see the field's notes in context. |
| **Plugin author** | Developer extending Clouseau for a log format, source, or formatter it doesn't ship with. | A small, stable API and a way to distribute plugins. |

## 3. Where logs come from

| Source | Typical form | How it reaches Clouseau |
|---|---|---|
| Support tickets | Attachments, often `.zip` or `.gz` | Downloaded to disk, then opened as a local file |
| Email | Attachments, often compressed | Saved to disk, then opened as a local file |
| Local development | Plain files written by the running app, still growing | Opened directly, optionally followed live |
| Remote hosts | Files on a server reachable over SSH | Streamed via SSH (`tail -F`) |
| Senders | An app, device, container or VM that sends its log as text (socket appender, syslog) | Received on a local TCP or UDP port while a tab is open (UC-20) |
| Log aggregators | Loki, CloudWatch, and similar services | Third-party source plugins only, opened from the File menu, "Open <name>…" (UC-11) |

Logs from tickets and email are **local files the user has already saved**. Opening them
should be as easy as possible (drag-and-drop, "Open with"), but Clouseau does not fetch
them from ticketing or mail systems itself.

---

## 4. Use cases

Each use case lists its current support status: ✅ supported · 🟡 partial · ❌ not yet.

### UC-1 · Open a log file ✅

**Actor:** Field engineer, Developer
**Goal:** View a log someone sent me, or one my app just wrote.

1. User opens a file with `File → Open File…` (`Ctrl+O`), by dragging it onto the window, or
   by choosing Clouseau from the operating system's "Open with" menu.
2. Clouseau detects the log format from the first lines, with no extra step.
3. To use a different parser, the user picks it in the open dialog's Parser list (it
   defaults to auto-detect).
4. Entries appear in a table with timestamp, level, thread, logger, and message columns.
   The columns fill the window (no horizontal scroll bar): Message takes the room the
   others leave, and gives or takes width as the user drags a column border. The table
   scrolls sideways only when Message would drop below 150px. The header's right-click
   menu has **Fit columns to content**: every column but Message fits the widest value in
   the rows in view. Double-clicking a column's border fits that column (on Message's
   border, all the others).

**Success:** The file is readable within seconds, and columns are parsed correctly
without manual configuration for common formats (Log4j, Logback/Spring Boot, JSON).

**Variations:**
- *Unknown format:* The file opens as plain text, with an offer to create a parser for
  it (UC-13).
- *Very large file:* Every line of a static file stays available, however large the file
  is (see [Scale](#5-quality-goals)). If a file cannot be fully loaded, Clouseau warns the
  user clearly instead of silently dropping lines.
- *Export bundle:* Opening a review bundle (UC-8) loads the log together with its
  annotations.

**Built-in formats:** Log4j Pattern and Spring Boot (regex definitions), then JSON Lines
(Logback/Log4j JSON layouts, ECS, Serilog, pino, bunyan, zap, structlog, Python, Docker's
`json-file`) and Syslog (RFC 5424 and RFC 3164 with their `<PRI>`), written in code. A
JSON line's other keys become field columns; a stack trace in its own key joins the
message; a record without a level is INFO, never a continuation line. The parser editor
lists only the regex ones.

**Current behavior:** Files dragged onto the window open anywhere they're dropped (table,
detail panel, filter bar, tab strip or welcome screen), each in its own tab with the
parser auto-detected, as with "Open with"; folders are ignored. The native installers
(Windows exe, macOS dmg, Linux deb) register `.log` files with Clouseau, so double-click
and "Open with" work; `.gz` and `.zip` aren't claimed, since they're general archives.
Releases publish only the portable zip, which registers nothing: there, "Open with" works
if the user picks the Clouseau launcher manually. Either way the file goes to an
already-running window if there is one, and that window comes to the front (restored if
it was minimized); launching Clouseau again with no file just brings it forward. Static files are never trimmed by the entry limit. Every static file is
indexed (D-16): the heap keeps about 29 bytes per line and text is read back from disk,
so a 1M-line, 125 MB log uses under 50 MB of heap. Lines followed after the file opens
(UC-6) are indexed the same way, so they are never dropped either. Compressed files are
indexed through an unpacked copy (UC-2). In the rare case the index itself fills the heap (tens of
millions of lines), Clouseau stops reading, warns the user with the number of lines
loaded and how to raise the memory limit, and marks the tab "partly loaded" in the
status bar.

### UC-2 · Open compressed logs directly ✅

**Actor:** Field engineer, Developer
**Goal:** Read a `.gz` or `.zip` attachment without extracting it first.

1. User opens a `.gz` or `.zip` file exactly like a plain log.
2. Clouseau decompresses it on the fly and continues as in UC-1.

**Success:** No manual extraction step or temp files the user has to clean up.

**Variation:** A `.zip` containing several logs lets the user choose which ones to open,
and opens them as a merged view (UC-12).

**Current behavior:** A `.zip` with one file opens it directly. With several, a picker
lets the user tick the files to open (with a filter box and Select all); with "Merge into
one view" they open as one merged view (UC-12), otherwise each in its own tab. A `.gz` or zipped file is
unpacked to a copy in the data folder's `cache/` while it's indexed (D-16), so it takes
no more heap than a plain file of the same size. The user never handles the copy: it's
deleted when the tab closes, and the folder is emptied at startup and exit. If the disk
fills while unpacking, Clouseau stops there, warns the user (naming the folder), and
marks the tab "partly loaded (disk full)". If a zip records a size the disk can't hold,
the file is loaded into memory instead, as before. A `.gz` inside a zip is unpacked
too. A zip that is a review bundle (UC-9) opens its log directly.

### UC-3 · Spot errors and warnings at a glance ✅

**Actor:** Field engineer, Developer
**Goal:** Find the problems in a wall of text without reading every line.

1. When a log opens, each row is color-coded by level (ERROR, WARN, INFO, DEBUG, TRACE).
2. User scans the table; errors and warnings are visually distinct.
3. User selects a row to see the full entry in the detail panel, with the stack trace
   and any structured payload (such as JSON) formatted and syntax-highlighted.
4. Optionally, the user applies their own highlight colors to rows and jumps between
   highlights of a given color. For what they always look for (an `OutOfMemoryError`, one
   service's logger, timeouts at WARN or above), they set up auto-highlights once, and
   every log colors its matching rows by itself, live rows included.
5. In a long entry (a pretty-printed JSON payload, an HL7 message), the user finds text in
   the detail panel itself, and keeps that search while moving from row to row.

**Success:** A user can find the first ERROR in a log much faster than in a text editor.

**Current behavior:** Step 4's auto-highlights (D-29; "highlight rules" in the code) are in
**Tools → Auto-Highlights…**, or start from a search with the find bar's **Highlight ⌄ →
New Auto-Highlight…**. One is text (plain or a regular expression, with match case) looked
for in any column or in the message, logger, thread or one field, an optional lowest level,
and a color; empty text matches on the level alone. They apply to every tab and are matched
as rows arrive, and every row is matched again in the background when one changes, so edits
show as they're typed. The first that matches wins; a matching stack-trace line colors
itself and its entry. Their colors show in the highlight bar and step like the user's own,
which always win over them; they aren't saved with notes or bundles, and Clear All leaves
them (turning one off removes its colors). The bar shows Clear All only while the user has
highlights of their own, and an **Auto-Highlights…** button while auto-highlights color any
rows.

In step 3, a JVM stack trace (Java, Kotlin, Scala, Groovy) is highlighted: each exception's
class and its `Caused by:` / `Suppressed:` chain stand out, while frames of the JDK and of
common frameworks and servers (Spring, Tomcat, Jetty, Netty, Hibernate, Jackson, test
runners, generated proxies…) are dimmed, and the application's own frames show their class and method in an accent
color, so they're easy to find. The list of framework packages is built in; it can't be changed yet. The header's
**Stack Trace** button turns it off. Frames aren't folded away (DESIGN.md section 10).

Objects logged with their `toString()` (Lombok `@ToString`, Kotlin data classes, records,
`Name{k=v}`, Apache's `ToStringBuilder`, maps and lists, nested) are colored too: class names,
keys, and values by kind (numbers, `null` and enum constants, text). One too wide for a line is
laid out one entry per line, indented by depth, where it stands in the message. The header's
**toString** button shows it as logged.

A JSON object or array, or an object's `toString()`, spread over several lines can be
collapsed: a chevron beside the line where it opens folds it into one line such as
`"user": { … 3 keys },`, and clicking the chevron or the placeholder opens it again. The
right-click menu has **Expand All** and **Collapse All** (`Ctrl+Shift+=` / `Ctrl+Shift+-`);
after Collapse All, opening a structure shows its parts still collapsed, to open level by
level. Collapsed parts stay so while the entry is shown (a live tail adding lines to it
included), and the next entry opens in full. Copying copies what's collapsed in full. Find
counts matches in collapsed parts too, and going to one (`Enter`, `F3`, or a new search's
first match) opens the parts around it, and only those. Plugin formats can't collapse yet
(DESIGN.md D-34).

With several rows selected, **Copy Message**, **Copy Raw Line** and **Copy Entry** copy all of
them in table order (up to 10,000 entries), to paste into a chat or a ticket.

Step 5 is the detail panel's own find strip, opened with `Ctrl+F` while
focus is in the panel or with its header's search button (`Ctrl+F` elsewhere opens the
table's find bar). It searches the entry as shown, so formatted JSON is searched formatted,
with **Aa** (match case) and **.\*** (regular expression) toggles. Every match gets Find's
light mark and the current one an amber box, scrolled into view; `Enter` / `Shift+Enter` and
`F3` / `Shift+F3` step through them, wrapping round with a brief "Back to the first match"
toast over the panel, clear of the match (the table's find bar shows the same toast over
the rows, clear of the selected row), and `Esc` closes it. In both bars a query that
matches nothing (or an invalid pattern) turns the field red, with one pulse as it turns, and
a step then toasts "No matches for “…”" (or the pattern error). The query stays as the selection moves:
each new entry is searched again and shown at its first match. Its first query is the
selected text, else the table's find query. It searches text only; it doesn't know JSON
paths or HL7 field numbers (`PID-5`).

### UC-4 · Focus on specific loggers ✅

**Actor:** Developer, Field engineer
**Goal:** See only the lines from the components I care about.

1. User opens the logger filter, a tree built from the logger names in the file.
2. User includes or excludes packages or individual classes with one click.
3. The table updates to show only the matching entries.

**Success:** Noise from unrelated components disappears without regex knowledge.

### UC-5 · Narrow down by level, time, and text ✅

**Actor:** Developer, Field engineer
**Goal:** Zero in on the window and kind of events around an incident.

1. User toggles which levels to show, and filters by a time range and/or free text.
2. Filters combine with the logger filter (UC-4).
3. User uses Find (`Ctrl+F`) to step through matches within the visible rows.

**Success:** The user can get from "something broke around 14:05" to the relevant lines
in a few interactions.

**Current behavior:** On an indexed file, level, logger, field and time filters are
decided from the index and take milliseconds even on a million lines. A text filter and
Find read the text of the rows the other filters keep, in the background: the status bar
shows "filtering n%" and the Find counter "Searching n%", and the window stays
responsive (about 1.6 s for 1M lines). When it takes longer than a quarter of a second, a
thin bar fills along the top of the rows and the rows fade until it's done. Times are compared to the millisecond. The text
filter matches the message, case-insensitively, as a regex (literal if it doesn't compile);
`&&` joins terms that must all match, so narrowing down needs no regex lookaheads.
In the Time popup, digits are formatted as they're typed or pasted (`20261123030700`
becomes `2026-11-23 03:07:00`), and a partial time is filled out dimmed and taken on Tab,
Enter or Apply: From with the first instant of what's typed, To with the last, so To
`2026-11-23` keeps the whole day (`23:59:59.999`). The range is read in the display
timezone, as the table shows times; changing that timezone filters again with the same text.

### UC-6 · Follow a live log for a long time ✅

**Actor:** Developer
**Goal:** Watch a running application's log, locally or on a remote host, for hours.

1. User opens a file (it opens at its newest line), or connects to a remote host over SSH.
2. New entries appear as they are written, in every tab, whatever Follow says. Follow
   keeps the newest row in view: scrolling up to read earlier rows turns it off and the
   view stays put; scrolling back to the end (or Ctrl+End, or clicking Follow) turns it on
   again. Clicking Follow off stops the view moving where it is. On a live source, rows
   dropped at the entry limit while the user reads earlier ones don't move the view.
   Sorted newest first (# or Timestamp descending), the newest end is the top: Follow
   holds the view there, scrolling down turns it off, and new rows then go in above the
   view without moving what the user is reading.
3. If the file is rotated, Clouseau keeps existing rows and continues with the new file.
4. Clouseau stays responsive and does not crash, however long it is left running.

**Success:** It can be left running overnight without running out of memory.

**Rotation (local files):** If the file is renamed (logrotate's default, log4j and
logback rolling), the existing rows stay readable from the old file and the new file is
followed. If it is truncated in place (logrotate's `copytruncate`), the existing rows keep
their time, level, logger and thread, their message reads "Text no longer in the file
(rotated)", and the status bar says the file was rotated.

**SSH tab names:** An SSH tab is titled with the file name and host (`app.log — 10.0.0.5`);
its tooltip shows user, host, full path, and the port when it isn't 22.

**Rotation and lost connections (SSH):** The server runs `tail -F`, which follows the file
by name, so a rotated or replaced log keeps streaming (the rows already shown stay). A
wrong path or an unreadable file is reported as an error instead of an empty tab. If the
connection dies without being closed (a router or VPN dropping it), Clouseau notices
within about 75 seconds and reports that the connection was lost, instead of silently
showing nothing new. Closing an SSH tab returns at once, even when the connection
has already gone quiet.

**Connection state and Reconnect (SSH and plugin sources):** A live-source tab shows a
dot next to its title: yellow while connecting, green once connected (signed in and
streaming, or at the first line for a plugin source that doesn't report it), gray once
the stream ended or failed, with the reason in its tooltip. **Reconnect** (the tab's
right-click menu, **File → Reconnect**, `Ctrl+R`) empties the tab and opens a new
connection with the same details, as if reopened: `tail -n N -F` sends its last lines
again, so keeping the old rows would duplicate them. The tab keeps its title, parser,
filters and column layout; notes on the old rows go with them. SSH signs in again with
the password or key passphrase entered in the dialog, without asking; a plugin source is
created again from the same setting values. A source that fails before sending a single
line (the server can't be reached, the file can't be read) doesn't leave an empty table:
the tab says it couldn't open the log and why, with a **Reconnect** button in the middle.
A source that fails after lines arrived keeps them and shows the error in a dialog.

**Signing in (SSH):** Password, private key (with or without a passphrase), or "None"
for accounts without a password, common on embedded devices. "None" works with
servers that let such accounts in by any of the usual methods (none, an empty password,
or keyboard-interactive).

**Checking the details first (SSH):** **Connect** signs in and checks the remote file
with `test` before it opens a tab, and closes the dialog only when that works. Otherwise it
stays open, says in the note above the buttons which step failed and why (unknown host,
nothing listening on the port, no answer, sign-in turned down, unusable key file, missing
file, unreadable file, a folder), and saves nothing. Each step gives up after 15 seconds,
and the connection is closed when the check ends, when a field changes, or when the dialog
closes. **Saved connections** (D-24) are sign-ins (user, host, port, and a password or
key, with an optional name) with the logs saved on each, listed as a tree, connection ›
folder › log. Picking a connection shows only its details, with **Save**; picking a log
shows only the log (its connection read-only), with **Connect**, which saves the log first;
**New** (bottom left, Ctrl+N) starts a new connection, kept only if **Save this connection**
is ticked, once its check passes. Two connections can't share user, host and port, or a name: Save says
which connection has them, and a new connection matching a saved one adds its log there and
offers to update the saved sign-in. With unsaved changes, picking something else, Cancel,
Esc or the close box asks Cancel · Don't Save · Save. **Browse…**
next to Remote path signs in the same way and lists the server's folders over SFTP,
starting in the typed path's folder, else `/var/log`, else home. It lists folders, then
the files the user can read (from the file's owner, group and mode against the user's
`id`), and counts the files it left out. A server without SFTP (it turns the subsystem
down, or ends its channel at once, e.g. Dropbear without `sftp-server`) is browsed through
its shell instead, with no change in the dialog: the same folders, files, sizes and dates.
Only if the shell can't list either does a note say the folders couldn't be shown and
suggest typing the path.

**Clear Table** (**Edit → Clear Table…**, `Ctrl+Shift+K`): Empties the table so only lines written from then on show. On a file the
rows are hidden, not dropped: new rows keep their line in the file, notes and highlights
stay, and Reload File shows everything again (it keeps the filters and column layout). On an SSH or plugin source the rows so far
are removed. Not offered on a merged view or a file shown as plain text.

**Memory limit:** A followed local file is indexed (UC-1, D-16), so its lines cost about
29 bytes of heap each and are never dropped. SSH and plugin sources hold their entries
in memory, at most a configurable number per tab (default 200,000); the oldest are
dropped when the limit is reached. This limit protects live sessions only; it never
applies to opening a static file (UC-1). If a local file couldn't be indexed and was
loaded into memory instead, following it uses the same limit, and a tab that loaded more
than the limit keeps as many entries as it loaded, dropping one old entry per new one.

### UC-7 · Annotate lines during an investigation ✅

**Actor:** Field engineer
**Goal:** Record what I noticed, right where I noticed it.

1. User selects a line and adds a note. The note records its author (defaulting to the
   operating-system user name) and the date.
2. Annotated lines are marked in the table, and all annotations are listed in a panel
   with their author and date.
3. Annotations are saved automatically: next to the log if that folder is writable,
   otherwise in Clouseau's data folder.
4. Each annotation stays attached to the line it was written on, even if the same text
   appears on other lines.

**Success:** Notes survive closing and reopening the file, and always point at the right
line.

**Current behavior:** Annotations are matched by line content only, so identical lines
(common in retry loops) share one annotation. If the log's folder is read-only, the
annotations cannot be saved.

### UC-8 · Hand off a log with annotations ✅

**Actor:** Field engineer → Developer
**Goal:** Send my findings to the dev team so they don't have to rediscover them.

1. Field engineer finishes annotating (UC-7).
2. Field engineer chooses `File → Export for review…`.
3. Clouseau writes a single `.zip` bundle containing the original log (still compressed
   if it was) and its annotations.
4. Field engineer attaches the bundle to a ticket or email.

**Success:** Sending takes one action and one file, and nothing gets lost along the way.

**Current behavior:** `File → Export for Review…` asks where to save, suggesting
`<log>-review.zip` next to the log, and writes the bundle in the background (D-10). The
bundle holds the log byte-for-byte (a `.gz` stays a `.gz`; a file opened from a zip is
copied out of it), every annotation and highlight of the tab, including ones that no
longer match a line, and a manifest. A tab opened from a bundle can be exported again,
with the reviewer's notes added. A merged view (UC-12) exports all its files in one
bundle, with each file's notes, timezone and time offset. SSH and plugin-source tabs
can't be exported, and a file can't be exported while it is still loading.

### UC-9 · Review a handed-off log ✅

**Actor:** Developer
**Goal:** Pick up where the field engineer left off.

1. Developer opens the review bundle (UC-8) like any other file.
2. The log and its annotations load together; each annotation is shown on its line
   with its author.
3. Developer clicks an annotation in the annotations panel to jump to its line.

**Success:** The developer sees exactly what the field engineer flagged, on the right
lines, and knows who flagged it.

**Current behavior:** A bundle opens like any `.zip` (File → Open File…, the recent files, the
command line or "Open with"): Clouseau recognizes it by its manifest, opens its log in
one tab without asking which file, and attaches each annotation and highlight to its
line (D-9), with its author. Notes the developer adds are saved next to the bundle in
`<bundle>.zip!<log>.clouseau`, never inside the bundle, and from then on that file is
what loads, so the received bundle stays as it was sent. A `.zip` without a Clouseau
manifest still opens as an ordinary compressed log (UC-2).

### UC-10 · Define a parser for a new format ✅

**Actor:** Developer, Field engineer
**Goal:** Teach Clouseau a log format it doesn't know, so those logs get columns,
colors, and filters.

1. User opens the parser editor and describes the line format with a simple template
   (for example `{date} [{thread}] {level} {logger} - {message}`), or pastes a
   Log4j/Logback pattern.
2. Clouseau shows the generated regex and tests it against a sample line.
3. User saves the parser; it is available from then on and in auto-detection.

**Success:** No Java code or regex expertise is required.

**Variation:** When started from a file no parser recognizes (UC-13), the editor is
pre-filled with a new parser and the file's first non-blank line as the sample. Saving
the parser reopens the file with it.

### UC-11 · Extend Clouseau with plugins ✅

**Actor:** Plugin author, Developer
**Goal:** Add a parser, formatter, syntax highlighter, or log source that Clouseau doesn't
ship with.

1. Plugin author implements an interface from `clouseau-api` and packages a JAR.
2. User installs it by dropping the JAR in the plugins folder, or from the Plugin Manager's
   Browse tab, which opens on the Clouseau plugins in the selected repository (Nexus or Maven
   Central) and offers Update when a newer version of an installed one is out.
3. The new capability is available without restarting.
4. For a log source, the user picks **Open <name>…** in the File menu, fills in the form
   Clouseau builds from the settings the plugin declares, and the lines stream into a new
   tab.

**Success:** Plugins depend only on `clouseau-api` and keep working across Clouseau
releases that don't change that API.

**Current behavior:** Parsers, formatters, syntax highlighters and log sources
(`LogSourceProvider`) can all come from plugins. A source's settings are remembered per
plugin, with passwords encrypted. Plugins can't add filters. The example plugin ships a
logfmt parser and a demo live source, is named as plugins should be (`logfmt-clouseau-plugin`),
and its folder builds on its own, so it can be copied as a template. `--check-plugin <jar>
[<sample.log>]` checks a plugin without a window (D-35): its JAR, whether it loads, and each
extension on the sample, as `OK`/`WARN`/`FAIL`/`NOTE` lines and an exit code; `llms.txt` (at
the site's root) is the whole contract on one page for coding assistants.
Browse opens on the Clouseau plugins the repository has: for Maven Central, the plugins in the
project's `plugins.json`, each at the latest version Central has; for Nexus, artifacts named
`<name>-clouseau-plugin` (or `clouseau-<name>-plugin`, the project's own). Typing filters them by
name, description or what they add (`source`); Enter searches the whole repository instead, and
clearing the field goes back to the plugins. An Installed column shows the version in the plugins
folder, and Install becomes Update when the repository has a newer one, which replaces it, or
Downgrade on an older one (a Nexus search lists every version), which asks first. The
list is empty until someone publishes a plugin. Search finds a Nexus plugin by any part of its group or
artifact name, and lists each result's version, date and size in resizable, sortable columns; the sort and the widths are remembered. A Nexus
repository is the server's address plus an optional repository name; the form says so.

**Scope note:** Sources that read from log aggregators (Loki, CloudWatch, and similar)
are welcome as plugins. The core application does not ship them.

### UC-12 · View related logs in one merged view ✅

**Actor:** Developer, Field engineer
**Goal:** Read several related logs as one timeline: the rolled files of one app
(`app.log`, `app.log.1`, `app.log.2.gz`), or the logs of several services or servers
involved in the same incident.

1. User chooses the logs to merge in any of these ways:
   - selecting several files in the open dialog;
   - opening a file pattern or folder, such as `app.log*`;
   - opening a `.zip` that contains several logs, and ticking the ones to include in a
     picker that lists its files, with a filter box and a parser preview for each;
   - dragging several files onto the window.
2. Clouseau parses each file with its own parser (detected or chosen per file), so a
   merged view can mix formats.
3. Entries from all files are interleaved by timestamp into one table. Each file's
   timestamps are read in that file's own source timezone.
4. A **Source** column shows which file each entry came from.
5. All filters, Find, highlighting, and the detail panel work across the merged view.
6. Every file that is still being written is followed (UC-6). Files that don't grow,
   such as rotated or compressed ones, simply stay as they are.

**Success:** The user can follow one request or incident across files and services
without switching tabs or lining up timestamps by hand.

**Rules:**
- **Shared columns:** Timestamp, level, logger, thread, and message line up for every
  format. Format-specific fields (for example `traceId` or `pid`) each get a column;
  cells stay empty for files without that field, and fields with the same name share
  one column.
- **Continuation lines** (such as stack traces) stay attached to their entry and are
  never separated from it by lines from another file.
- **Equal timestamps** keep each file's original line order.
- **Files without timestamps** can't be placed on a shared timeline. Clouseau says so
  and offers to open them in their own tab instead.
- **Fixed file set:** A merged view follows the files it opened. It never adds files
  that start matching the pattern later, because a newly rotated `app.log.1` would
  repeat lines already shown.
- **Annotations stay per file:** A note on an entry is saved with the file that entry
  came from (UC-7). Exporting a merged view for review (UC-8) bundles every file with
  its annotations.

**Variation: correcting a wrong clock.** A file's clock can be off, by milliseconds on a
server or by minutes or hours on a customer's device. The usual sign is effect before
cause: a request received before it was sent, or a reply logged before its request,
often visible through an ID that appears in both files.

1. User sets a time offset on one file (for example, shift `device.log` by +3 min 12 s).
2. That file's entries move to their corrected position in the merged view.
3. The table shows corrected timestamps and marks the file as shifted. The detail panel
   still shows the original line, so the correction is never mistaken for what the
   file says.
4. The offset is part of the review bundle (UC-8), so the developer sees the same
   corrected timeline the field engineer did.

The offset is applied after the file's source timezone: the timezone setting says how to
read the timestamps, and the offset corrects a clock that is simply wrong.

**Current behavior:** Choosing several files in the open dialog, dropping them, or
passing them on the command line asks whether to open them in one merged view or in
separate tabs; "Remember my choice" sets this, and Settings → "When opening several
files" changes it later. A merged view interleaves the files by timestamp, keeps stack
traces with their entry, keeps each file's order for equal timestamps, and shows a
**Source** column; plain and `.gz` files can be mixed. Fields with the same name share
one column. Filters, Find and the detail panel work across all files, and the filter
bar's **Sources** button hides whole files. Notes and highlights are saved with the file
each entry came from, so they show again when that file is opened alone, and the
annotations panel names each note's file. Files no parser recognizes, or whose lines
have no timestamps, are listed and offered in their own tabs. Every
plain file is followed (compressed ones stay as they are): new lines are held back for
up to a second so files written a moment apart still land in time order, and a line
that arrives later than that moves to its place, with the selection, highlights and
notes staying on their entries. Each file is read in its own source timezone (set it
from the row's right-click menu or the tab's **Sources** menu). A file's clock can be
corrected with **Set Time Offset for …**: its entries move to their corrected place,
the Source column shows the offset (`db.log (+3m 12s)`), the time filter uses the
corrected time, and the detail panel says what the file wrote. Every file uses the
tab's parser choice unless **Set Parser for …** gives it its own (a parser that doesn't
recognize the file is refused); with automatic detection each is read in its own format. Files
picked in the zip picker merge with "Merge into one view"; several picked in the open
dialog merge when its **Open as** says so, and a pattern such as `app.log*` typed in the open dialog opens
every matching file in that folder, merged. A merged view exports for review as one
bundle with every file, its notes, timezone, offset and parser, and opens again as the same
merged view.

### UC-13 · Read a file no parser recognizes ✅

**Actor:** Field engineer, Developer
**Goal:** Read any log, even one in a format Clouseau doesn't know yet, without
switching to a text editor.

1. User opens a file (UC-1) and no parser recognizes any of its first lines.
2. Clouseau opens the file anyway, as **read-only plain text**: every line as written,
   with no columns, level colors, or level/logger/time filters.
3. A banner above the text says no parser recognized the file and offers **Create a
   parser for this file**.
4. If the user accepts, the parser editor opens with the file's first lines as samples
   (UC-10). When the parser is saved, the tab reopens the file with it and switches to
   the normal table view.
5. If the user ignores the offer, they keep reading the plain text.

**Success:** Opening a log never leads to an empty screen or a disabled Open button.
The user can always read the file, and turning it into a fully parsed log is one click
away.

**Rules:**
- **Plain text still has the basics:** line numbers, Find (`Ctrl+F`), copying text, and
  follow mode for a file that's still growing (UC-6).
- **No annotations in plain text:** To keep this view simple, annotating lines (UC-7)
  needs a parser. Creating one is the path to annotating an unknown format.
- **A chosen parser that doesn't match:** If the user picks a parser in the open dialog
  that doesn't recognize the file, Clouseau warns and offers plain text, rather than
  showing an empty table.
- **Binary files:** If the file looks binary rather than text, Clouseau warns before
  showing it.
- **Merged views:** A file no parser recognizes has no timestamps to merge on, so it
  opens in its own plain-text tab (UC-12).

**Current behavior:** However the file is opened, Clouseau checks its first 50 lines
(the same sample the open dialog previews). If no parser recognizes any of them, or the
chosen parser doesn't, the tab shows plain text: line numbers, every line including blank
ones, tabs shown as spaces, Find (`Ctrl+F`), copy (the selected lines' text only) and a
Follow toggle in the banner. A rotated file is reloaded from the start. The open dialog
keeps Open enabled and says in amber that the file will open as plain text. A file that
looks binary (more than 5% control or undecodable characters) asks first, and closes its
tab if declined. **Create a Parser…** opens the parser editor on a new parser, with the
file's first non-blank line as the sample. After saving, the tab switches to the table
if a parser now recognizes the file, and otherwise says it still doesn't. A compressed
file in plain text isn't followed.

### UC-14 · Customize the app's appearance ✅

**Actor:** Field engineer, Developer
**Goal:** Make Clouseau comfortable to look at for hours, for example dark or light to
suit the room, or a theme that matches my other tools.

1. From the main window, the user picks a theme from a list of the built-in themes
   (Dark, Light) and any custom themes they've installed.
2. The theme applies immediately to the whole window and every open tab, with no
   restart.
3. Clouseau remembers the choice for next time.

**Success:** Switching themes takes a couple of clicks from where the user is working,
and logs stay just as readable in every theme.

**Variation: custom themes.**
1. User installs a FlatLaf theme file (`.properties`) through the theme manager.
2. The theme appears in the theme list alongside the built-in ones.
3. User can remove a custom theme they no longer want. If it was the active theme,
   Clouseau switches back to the default.

**Rules:**
- **Level colors stay readable:** Every built-in theme colors ERROR, WARN, and the other
  levels so they're easy to tell apart (UC-3). A custom theme can set its own level
  colors; if it doesn't, Clouseau's defaults are used.
- **Settings stays in sync:** The theme can also be picked in Settings, and both places
  always show the same current theme.

**Current behavior:** View → Theme lists the built-in and installed themes, with the
current one checked; picking one applies and saves it at once. The same submenu ends with
Manage Themes…, which opens the theme manager. Settings still offers the theme dropdown
(with a live preview, applied on OK); both read and save the same preference, so they
always agree.

### UC-15 · Work with several logs in tabs ✅

**Actor:** Developer, Field engineer
**Goal:** Keep several logs open at once and move between them easily, for example the
logs from a ticket alongside my local one.

1. Each file the user opens appears in its own tab. As in IntelliJ, the tabs stay on one
   row however many there are: tabs that don't fit scroll out of sight (the mouse wheel
   over the strip scrolls it, and selecting a tab scrolls it into view), and a ▾ button at
   the end of the strip lists the hidden tabs to pick from.
2. User switches between logs by clicking their tabs, or from the keyboard:
   - `Ctrl+Tab` / `Ctrl+Shift+Tab` go to the next / previous tab, wrapping around at
     the ends;
   - `Ctrl+PageDown` / `Ctrl+PageUp` do the same;
   - `Ctrl+1` to `Ctrl+8` jump to that tab, and `Ctrl+9` jumps to the last tab.
3. User rearranges tabs by dragging one to a new position. As in IntelliJ, once the mouse
   has moved a few pixels the tab lifts out: a copy of it slides along the tab strip and an
   empty slot shows where it will land. Its neighbours make way once the copy's edge passes
   their middle, so tabs of different widths don't flicker back and forth. Held at either
   end of the strip, the tab moves on past the tabs scrolled out of sight, one at a time,
   and the strip scrolls with it. Dragged away
   from the strip, the copy floats with the mouse (see UC-16). `Esc` cancels the drag and
   puts the tab back.
4. User closes a tab with its close button or `Ctrl+W`. Clouseau asks for confirmation
   first, unless the user has turned that off with "Don't ask again".
5. Right-clicking a tab offers per-tab actions, such as Reconnect, moving it to another
   window, and a merged tab's per-file settings. A tab's timezones are set from the
   status bar's timezone badge or View → Timezones….

**Success:** Juggling several logs never means losing track of which is which or
opening the same file twice.

**Rules:**
- **One tab per file:** Opening a file that's already open switches to its existing tab
  instead of opening a second copy.
- **Tabs are independent:** Each tab keeps its own filters, follow mode, highlights,
  column layout, and source timezone.
- **Shortcuts work anywhere in the window,** whether focus is in the table, the detail
  panel, or a filter field, and they're listed in Help → Keyboard Shortcuts.

**Current behavior:** All of the above works, including the keyboard shortcuts, which
apply wherever focus is in the main window (not in dialogs) and are listed in Help →
Keyboard Shortcuts. `Ctrl+1` to `Ctrl+8` past the last open tab do nothing. On
macOS the shortcuts use `Cmd` (the platform's shortcut key, `Keys.MENU`), except `Ctrl+Tab`
and `Ctrl+PageUp/PageDown`, and the app's text says `Cmd` where it says `Ctrl` elsewhere. The menu bar's menus and their
items have mnemonics (`Alt+F` opens File, then a letter picks an item), set in code by
`Mnemonics` rather than in `messages.properties`, since some labels are shared with menus
that have none.

### UC-16 · Spread logs across several windows ✅

**Actor:** Developer, Field engineer
**Goal:** Watch several logs at once on different monitors, for example the API's log on
one screen and the database's on the other while reproducing a problem.

1. User right-clicks a tab and chooses **Move to New Window**. The tab opens in a new
   window, with its table, filters, follow mode and notes exactly as they were.
2. User drags the new window to another monitor.
3. To move a tab later, the user right-clicks it and chooses **Move to ▸ Window N**, or
   drags it:
   - dropping it outside every Clouseau window opens a new window there;
   - dropping it on another window's tabs moves it into that window.
4. User works in any window as in the first one: every window has the full menu bar, its
   own tabs and the same keyboard shortcuts.
5. User closes a window with its close button. Its tabs close with it.

**Success:** The user can lay logs out across all their monitors and keep each one live,
without running a second copy of Clouseau.

**Rules:**
- **One application, several windows.** Every window belongs to the same running
  Clouseau, so settings, parsers, plugins, themes and recent files are shared, and a
  second launch still hands its files to the running one (UC-1). A launch of another
  version (a new release with the old one still running) doesn't: it says which version is
  running and to close it, so an upgrade never silently opens the old version.
- **Menus act on their own window.** Open, Close Tab, Export for Review and the other
  menu actions apply to the window whose menu was used.
- **New files open where you'd expect.** The open dialog and the recent files open in their
  own window, a dropped file in the window it was dropped on, and files sent by "Open
  with" or a second launch in the window used last.
- **One tab per file, across windows:** Opening a file that's already open in any window
  brings that window to the front and selects its tab (UC-15).
- **A moved tab keeps working.** Moving a tab never reloads it: following, loading and
  Find carry on, and merged views and SSH tabs move like any other tab.
- **Closing a window closes its tabs,** with the same confirmation as closing a tab
  (UC-15). Closing the last window quits Clouseau, without asking, as it always has. A
  window emptied by moving its last tab away closes by itself.
- **All windows are equal.** No window is the "main" one; any of them can be closed.
- **Shortcuts stay in their window.** `Ctrl+Tab`, `Ctrl+1` to `Ctrl+9` and `Ctrl+W` act on
  the tabs of the window in front. Switching windows is left to the operating system.
- **Each window is named by its selected tab.** The title bar shows the selected tab's
  name, then the named session in use if any, then "Clouseau" (`app.log — Payments —
  Clouseau`), so windows can be told apart in the taskbar and Alt+Tab. A window with no
  tabs shows just "Clouseau" (or `Payments — Clouseau`).

**Current behavior:** All of the above works. Besides **Move to New Window** and **Move
to ▸ Window N** on a tab's right-click menu and dragging tabs between windows, **File →
New Window** (`Ctrl+N`) opens an empty window. Move to New Window is greyed out for a
window's only tab, and Move to lists each other window by its number and selected tab.
A tab dragged out of every window opens a new window at the drop point, kept on screen.
A new window takes its size from the window it came from, offset down and right. Set
Source Timezone for All Tabs applies to the tabs of every window. Design: DESIGN.md D-18.

### UC-17 · Pick up where I left off ✅

**Actor:** Developer, Field engineer
**Goal:** Close Clouseau at the end of the day and find the same logs open, in the same
windows, the next morning, especially remote logs that take several steps to open.

1. User quits Clouseau with several windows and tabs open.
2. Next time it starts, Clouseau reopens every window where it was (position, size,
   monitor, maximized) with its tabs in the same order and the same tab selected.
3. Each tab opens as it was: the same file or files, parser, source timezone, time
   offsets, follow mode, column layout and filters.
4. Each tab whose filters were restored shows a strip saying so, for example *"Filters
   restored from your last session: levels, 3 loggers, time range"*, with **Clear
   filters** and a close button.

**Success:** Starting Clouseau puts the user straight back into their investigation,
with nothing to reopen or re-filter by hand.

**Variation: named sessions.** Keep one set of open logs per project or incident and
switch between them.
1. User opens the logs for a project and chooses **File → Sessions → Save Session As…**,
   naming it, for example, *Payments*.
2. The window titles show the session's name, before "Clouseau". **File → Sessions → Save Session** updates
   it later with what is open now.
3. Another day, the user picks *Payments* from **File → Sessions**. If logs are already
   open, Clouseau asks whether to **Close current windows** (the default), **Add to
   current**, or **Cancel**, then opens the session's windows and tabs.
4. **File → Sessions → Manage Sessions…** renames and deletes saved sessions.

**Rules:**
- **On by default, and optional.** Settings → **On startup** offers **Restore last
  session** (the default) and **Start empty**.
- **The last session is what was open when Clouseau quit.** If a named session was
  active, it is still active after the restart; if its tabs changed, quitting first asks
  whether to save them to it (Save · Don't Save · Cancel), and with Don't Save the next
  start reopens it as saved. **File → Exit** quits with every window;
  closing windows one at a time takes each out of the session, so only the last one is
  restored. Files passed at startup ("Open with", the command line) open alongside the
  restored session.
- **A named session is a snapshot.** It changes only when the user saves it; opening or
  closing tabs afterwards doesn't change it.
- **Passwords are never saved in a session.** An SSH or plugin source whose password is
  saved in Clouseau reconnects by itself. Otherwise its tab opens with a **Reconnect**
  button, so starting Clouseau never shows a pile of password prompts.
- **Nothing is silently dropped.** A file that no longer exists, or a source whose plugin
  is gone, opens as a tab that says so, with **Try Again**. The tab stays in the session
  until the user closes it, so a log on a drive that isn't connected yet comes back later.
- **Restored filters are announced.** The filter strip names what was restored. It calls
  out a time range that hides new lines of a followed log, and it goes away when the user
  closes it or changes a filter. A filter on a logger or field the file doesn't have
  (yet) is kept, so it applies again if that logger appears.
- **A missing monitor is handled.** A window saved on a monitor that isn't connected,
  for example a laptop away from its desk, opens on the main screen instead, offset so
  it doesn't hide another window. Its place on the missing monitor is remembered, so it
  goes back there the next time that monitor is connected at startup, unless the user
  moved the window in the meantime. A window whose title bar would be off every screen
  is moved the same way, so it can always be grabbed.
- **Large sessions start quickly.** Only the tab in front in each window loads at start;
  the others load when they are first selected.
- **Sessions stay on this machine.** They hold paths and host names that mean nothing
  elsewhere. To hand logs to someone, export them for review (UC-8).

**Current behavior:** All of the above works. Files, merged views, review bundles, SSH tabs and
plugin sources all come back, each with its parser, timezone, time offsets, follow mode,
column layout and filters. A time range comes back as it was typed. A tab that hasn't
been selected yet says *"Opens when you select this tab."* A file that has gone shows
its path and **Try Again**. An SSH tab connects by itself when it needs no password, or a
saved SSH connection to the same host, port and user has it; otherwise it offers
**Reconnect…**, which opens the SSH dialog filled in. A plugin source works the same way
with the provider's saved settings. Plain-text files are recognized again when they
open. If `session.json` can't be read, Clouseau starts empty, says so, and keeps the file
as `session.json.bad`.

In **File → Sessions**, Save Session names the session in use (*Save Session
"Payments"*) and is greyed out when there is none; Save Session As… asks before
replacing a different session of the same name; the saved sessions are listed with the
one in use ticked. When nothing is open, a session opens without asking. Adding a session
skips files that are already open, and a window left with nothing to add isn't opened.
A restored filter strip names the session (*"Filters restored from session "Payments":
…"*). Manage Sessions… opens, renames (in place: `F2`, `Enter` saves, `Esc` cancels, a taken
name is refused under the field) and deletes (after asking) sessions, and marks the one in
use; renaming or deleting it updates the window titles. Design: DESIGN.md D-19.

### UC-18 · Hear about new versions ✅

**Actor:** Developer, Field engineer
**Goal:** Know when a new Clouseau is out, without watching the releases page, and stop
being told if they'd rather not be.

1. User starts Clouseau. A few seconds later, if a newer version has been released, a
   small window says so: *"Clouseau 0.10.0-alpha is available"*, with the release's
   title and the version they have.
2. **Download** opens the release's page in the browser; **Later** closes the notice;
   **Skip This Version** closes it and doesn't mention that version again.
3. User can untick **Tell me about new versions** on the notice, or in Settings →
   **Updates**, to stop the notices.
4. **Help → Check for Updates…** checks at once, whatever the setting, and answers every
   outcome in a message box: already the latest version, could not check, or a newer
   version with **Download** · **Close**.

**Success:** Users hear about a release on the day it's published, and nobody who turned
the notices off sees one.

**Rules:**
- **On by default, and optional.** Settings → Updates → *Tell me when a new version is
  available*.
- **Never in the way.** The notice doesn't block the window, never appears while Clouseau
  is starting, and a check that fails (no network, a proxy) says nothing unless the user
  asked with Check for Updates….
- **At most once a day.** Clouseau checks at startup and again each day it stays open, but
  not more than once a day, however often it's restarted.
- **Only what fits.** Someone on a stable release isn't offered a pre-release; while
  Clouseau's releases are all pre-releases (alpha), they're offered the newest one.
  Development builds (the edge jar, running from source) never check by themselves.
- **Clouseau doesn't update itself.** It points to the release page; the user downloads and
  unzips the new version as they did the first.
- **Nothing about the user is sent.** The check is one request to GitHub's public releases
  list, carrying only Clouseau's version.

**Plugins, too.** Installed plugins are checked a few seconds after startup, then daily,
and each time the Plugin Manager opens (development builds included: a plugin's versions
don't depend on the build), against the repository Browse installed each from, or Maven
Central for a hand-installed plugin on the plugin list. A newer version shows as:
- one notice listing every plugin with an update (*logfmt 1.2.0 → 1.3.0*), with **Open
  Plugins** · **Later**, shown again only when a version newer than the ones it named comes
  out;
- a count on **Tools → Plugins…** and on the Plugin Manager's **Installed** tab;
- on the plugin's row in Installed, an arrow and the new version, and **Update to …** in its
  details, which replaces the installed version; a toast over the list then names the plugin
  and its new and old versions (also after Browse installs or updates one).
The same setting turns the plugin notice off. Plugins never update by themselves.

**Current behavior:** All of the above works. Design: DESIGN.md D-23, and D-33 for plugins.

### UC-19 · Jump from a log line to the code ✅

**Actor:** Developer
**Goal:** Go from a stack trace or a log line to the code that wrote it, without searching
the project by hand.

1. User selects an entry with a stack trace. Each frame that names its file and line
   (`at com.acme.OrderService.place(OrderService.java:42)`) shows `OrderService.java:42` as
   a link in the detail panel.
2. User clicks the link, or right-clicks it and chooses **Open OrderService.java:42 in IDE**.
3. The IDE comes to the front with `OrderService.java` open at line 42.
4. For an entry whose logger is named after its class (`com.acme.OrderService`), the
   right-click menus of the table and the detail panel offer **Open "OrderService" in IDE**.

**Success:** One click from a frame to its line, in the project the user already has open,
with nothing to configure for the usual setup.

**Rules:**
- **Clouseau finds the file.** A frame gives its class's package and file name
  (`com/acme/OrderService.java`), not a path on disk, so Clouseau finds it in the user's
  source folders: those listed in Settings, or by default the usual project folders in the
  home folder (`~/git`, `~/IdeaProjects`, …), and the editor opens that file. A user with
  dozens of projects under one folder sets nothing up, and the project needn't be open in
  the IDE. A file the folders don't have is looked for in the projects open in a JetBrains
  IDE, wherever they are.
- **Nothing is opened silently elsewhere.** If neither has the file (a JDK or library
  frame), a toast says it can't be opened, then why: it isn't in the user's projects. It
  leads with the outcome, so a toast that only gave the reason isn't read as a bug. If no
  IDE answers, or it can't open files, a message says what to do.
- **Clicking a link doesn't get in the way of selecting text.** A drag that selects text
  opens nothing.

**Current behavior:** All of the above works with JetBrains IDEs, VS Code and Cursor, chosen
in Settings → Source Code. Frames of Java, Kotlin, Scala, Groovy and Clojure files are
recognized, with Java 9+ module and class-loader prefixes (`java.base/`, `app//`). IntelliJ
2026.2 and later need JetBrains' IDE Remote Control plugin, which they no longer include;
Clouseau recognizes an IDE without it and says to install it. A file whose project isn't
open in the JetBrains IDE isn't opened: a message says which project to open there, since a
file outside its project gets none of the IDE's navigation, with Open File Anyway. A file
opened that way opens in the IDE's current window, without the IDE coming to the front, so
Clouseau brings it forward and a toast names the IDE; that works on Windows and macOS, and
on Linux with `wmctrl` or `xdotool` under X11, not under Wayland. Stack traces of other
languages (Python, .NET, JavaScript) aren't links yet. Design: DESIGN.md D-28.

### UC-20 · Receive logs sent over the network ✅

**Actor:** Developer, Field engineer
**Goal:** Watch the log of something that sends its log rather than writing a file Clouseau
can open: an app with a socket or syslog appender, a device on the desk or the bench, a
container or a VM.

1. User chooses **File → Open TCP/UDP Listener…**, picks TCP or UDP, a port (5140 by
   default) and who may send: **This computer only** (the default) or **Any computer on
   the network**, and clicks **Listen**.
2. A tab named after the port (`TCP :5140`) opens and says where it listens until the
   first line arrives.
3. The sender is pointed at that port; its lines appear as they arrive, parsed like any
   live source's (auto-detected, or the parser chosen in the form), from any number of
   senders at once.
4. Closing the tab stops listening and frees the port.

**Success:** A developer points an app's JSON or syslog appender at `localhost:5140` and
sees its entries, in columns, within a second, with nothing else to install.

**Rules:**
- **Text only.** Lines are read as UTF-8; nothing is ever deserialized. The binary
  events of Log4j's and Logback's socket appenders (Java serialization) are refused by
  design: reading them lets a sender run code on the user's computer. Users send JSON
  lines or syslog instead.
- **This computer only unless asked.** The default listens on 127.0.0.1 and ::1 only, so
  nothing on the network can reach it; listening on every interface is a choice in the
  form, and the tab's tooltip says which one is in force.
- **Only while the tab is open.** It's a tab, not a service: no listener outlives its tab
  or runs without a window (see the "not a server" non-goal).
- **A sender can't exhaust memory.** Received lines count against the per-tab entry limit
  like SSH lines; a line is cut at 1 MB, and at most 64 TCP senders are connected at once.

**Current behavior:** All of the above. TCP takes one message per line (LF or CRLF) and
also syslog's octet-counted frames (RFC 6587, `57 <34>1 …`); UDP one message per
datagram. A message of several lines is split into lines, the later ones continuation
lines as in a file. The built-in **JSON Lines** and **Syslog** parsers (UC-1) recognize
those formats by themselves. A port in use, or one the user may not bind (below 1024 on
Linux and macOS), is shown on the tab's message card with **Reconnect**. A session
reopens the tab and listens again. Not yet: TLS, filtering by sender, or a column for the
sender's address. Design: DESIGN.md D-30.

---

## 5. Quality goals

| Goal | Target |
|---|---|
| **Readability** | Level colors, formatting, and highlighting make problems obvious. This is Clouseau's main reason to exist. |
| **Modern UI** | A clean, consistent, themeable look (FlatLaf); no dated Swing feel. |
| **Stability** | Never crash or run out of memory, including during long follow sessions. Prefer degrading gracefully (for example, dropping the oldest entries) over failing. An unexpected error is logged and shown with details to report, never left as a window that silently stopped working. |
| **Scale** | File size is not capped by design. 2 GB is a current benchmark, not a ceiling. A static file never loses lines because of a memory limit. |
| **Responsiveness** | Opening, filtering, and scrolling must not freeze the UI; long work runs off the Event Dispatch Thread. |
| **Portability** | Runs on Windows, macOS, and Linux from a portable zip with a bundled JRE. |

## 6. Non-goals

Clouseau is a desktop viewer. It is **not**:

- **A server.** It doesn't run as a service or host a web UI, and it doesn't need any
  backend to work. Collaboration happens by passing files, not through a shared server.
  Receiving logs (UC-20) is a tab the user opens: it listens only while that tab is open,
  on this computer only unless the user chooses otherwise, and keeps nothing.
- **An alerting or monitoring tool.** It doesn't watch logs unattended or send
  notifications, and it has no dashboards or metrics.
- **A log aggregator.** It doesn't collect, ship, or store logs centrally from many
  machines (the job of ELK, Grafana Loki, Splunk, or Datadog). It reads logs that already
  exist. Reading *from* an aggregator through a plugin is fine (UC-11).
- **A ticketing or email client.** It doesn't fetch attachments from ticket systems or
  mailboxes. Users save the file and open it locally.
