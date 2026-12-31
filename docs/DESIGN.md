# Clouseau Design

> **Status:** Draft · **Last updated:** 2026-11-25
>
> This document describes *how* Clouseau works and *why* it is built that way. It
> complements [`USE_CASES.md`](USE_CASES.md), which describes *what* Clouseau is for.
>
> **Look and feel:** the colors, type and component rules for Dark and Light, with live
> previews, are in the [Clouseau design system](https://claude.ai/artifact/8nUx714s2Jk1WsZHWgFJED) (a claude.ai
> artifact, private to its owner). It mirrors the theme files and section 6; a change to
> how the app looks updates both.
>
> **For contributors:** If your change alters a module boundary, an extension point, a
> threading rule, a file format, or anything listed under [Decisions](#9-decisions),
> update this document in the same pull request. If your change closes a
> [gap](#11-known-gaps), remove it from the list.
>
> **For reviewers:** Check the change against the rules in sections 3, 6, and 7. A change
> that breaks one of them needs a decision recorded here, not just a code comment.

---

## 1. Goals

Section 5 of the use cases ([Quality goals](USE_CASES.md#5-quality-goals)) lists the full
quality goals. The ones that shape the design most:

1. **Readability first.** Level colors, formatting, and highlighting are core features, not
   decoration.
2. **Never freeze, never crash.** All I/O and parsing happen off the Event Dispatch Thread
   (EDT). Memory use is bounded in live sessions.
3. **No size ceiling for static files.** Opening a file never drops lines.
4. **Pluggable.** Formats, sources, and presentation can be extended without changing
   the core, through a small API.
5. **Self-contained desktop app.** No server or backend. Collaboration happens by passing
   files.

## 2. System overview

```
clouseau-ui ─────────────┐   MainFrame, tabs, TabPanel, LogTableView, RowMenu,
   │                     │   LogTableModel, FilterBar,
   │                     │   DetailPanel, annotations, dialogs, SSH source,
   │                     │   parser loader, settings, themes
   │                     ▼
   │               clouseau-plugin   ClouseauPluginManager (PF4J wrapper)
   │                     │
   ▼                     │
clouseau-core ◀──────────┘   RegexLogParser, ParserList, LineParser, LogReaders,
                             LogFileReader, FileIndexer, IndexedFollow, FileFollower,
                             FileTail, FileChangeWatcher,
                             SshLogSource, SshRemote, NetworkLogSource, JsonLinesParser,
                             SyslogParser, SourceSettings, AnnotationStore, ZipLogs, …
   │
   ▼
clouseau-api                 LogEntry, LogParser, LogFormatter, LogSyntaxHighlighter,
   ▲                         LogSource, ConnectingLogSource, LogSourceProvider, SourceSetting
   │ compileOnly
third-party plugins
```

A log flows through the system like this:

**source** (file, `.gz`/`.zip`, SSH) → **lines** → **parser** → **`LogEntry`** →
**table model** (store, filter, highlight) → **table and detail panel** (format, highlight)

## 3. Modules and dependency rules

| Module | Responsibility | May depend on |
|---|---|---|
| `clouseau-api` | The plugin contract: data types and extension interfaces. No Swing, no implementation. | Nothing internal (PF4J `compileOnly`, for `ExtensionPoint`) |
| `clouseau-core` | UI-independent engine: parsing, sources, storage. | `clouseau-api` |
| `clouseau-plugin` | Plugin loading and lifecycle (wraps PF4J). | `clouseau-core` |
| `clouseau-ui` | The Swing application. | `clouseau-core`, `clouseau-plugin` |
| Plugins | Third-party extensions. | `clouseau-api` only, as `compileOnly` |
| `clouseau-example-plugin` | A complete plugin (a logfmt `LogParser`), as a template for plugin authors. Not shipped with the app. `clouseau-plugin`'s tests load its JAR through PF4J to check discovery end to end; since it is built against the released API, that also checks a plugin built for the released API still loads. | the released `clouseau-api` from Maven Central only, as `compileOnly` |

**Rules:**

1. `clouseau-api` is the only module plugins see. Changing it can break every plugin, so
   additions are fine but changes to existing signatures need a recorded decision.
2. Anything that doesn't need Swing belongs in `clouseau-core`, not `clouseau-ui`. This
   keeps the engine testable without a display.
3. Swing types never appear in `clouseau-api` or `clouseau-core`.

## 4. Data model

### 4.1 `LogEntry`

`LogEntry` (in `clouseau-api`) is an immutable final class, built with
`LogEntry.builder(rawLine)`. It was a record until API 0.3.0; a record can't gain a value
without changing its constructor, which every plugin parser calls. Now a new value gets a
builder method and a default, and the seven-value constructor (kept for plugins built for
0.2) never changes. `SourceSetting` and `LogSyntaxHighlighter.Span` changed the same way, for the same reason.

| Field | Meaning |
|---|---|
| `timestamp` | `Instant`; `null` if the line has none |
| `level` | `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR`, `FATAL`, or `UNKNOWN` |
| `logger`, `thread` | Optional; `null` if the format doesn't have them |
| `message` | The message text |
| `rawLine` | The original line exactly as read |
| `fields` | Extra named values (for example MDC fields or JSON properties), shown as custom columns |

### 4.2 Lines that don't parse

Every non-blank line becomes exactly one `LogEntry`. A line no parser accepts becomes an
`UNKNOWN` entry with a `null` timestamp. The most common case is a stack-trace line
following an error.

Such entries are **continuation lines**: they belong to the parsed entry before them. They
are hidden from the table by default (the `UNKNOWN` level toggle starts off), but the
detail panel and Find still include them with their parent entry (`LogTableModel`
collects the continuation lines after a row).

### 4.3 Timezones

Timestamps without a zone are interpreted in a per-tab **source timezone** (default: the
system zone), and the user can change the zone per tab. `LineParser` passes it to each
parser as `LogParser.parse(rawLine, writtenIn)` (API 0.3.0), so the parser reads a
timestamp without an offset in that zone and keeps the offset of one that has it.
`RegexLogParser` parses with `DateTimeFormatter.withZone(writtenIn)`, where a parsed
offset wins. The interface's default, for plugin parsers that only implement
`parse(rawLine)`, re-reads that method's system-zone wall time in `writtenIn`, as Clouseau
did for every parser before 0.3.0. That moved timestamps with an offset (an ISO time
ending in `Z`) whenever the source timezone wasn't the system's.

## 5. Extension points

| Interface | Purpose | Discovered from plugins? | Built-in implementations |
|---|---|---|---|
| `LogParser` | Turn a raw line into a `LogEntry` | Yes, after the built-in ones (section 5.1) | `RegexLogParser`, configured from JSON; `JsonLinesParser` and `SyslogParser`, written in Java |
| `LogFormatter` | Reformat a message for the detail panel (for example, pretty-print JSON) | Yes | `JsonMessageFormatter` (ui); `ToStringFormatter` (core), objects' `toString()` |
| `LogSyntaxHighlighter` | Mark spans of the detail panel's message with a role (key, string, keyword, muted, …) that the theme colors (D-26) | Yes; every one that applies is layered | `JsonSyntaxHighlighter` (ui); `StackTraceHighlighter` (core), JVM stack traces; `ToStringHighlighter` (core), objects' `toString()` |
| `LogSourceProvider` | Create a `LogSource` (live lines from somewhere) from settings the user fills in | Yes; listed in the File menu as "Open <name>…", after the built-in Open items (section 6.3) | `NetworkSourceProvider` (ui, not a PF4J extension), the log receiver (D-30). SSH has its own dialog and creates `SshLogSource` directly, so a session keeps SSH and plugin tabs as different kinds |

**Contract notes:**

- `LogParser.canParse` must be cheap: during auto-detection it is called on every line
  for every parser until one accepts.
- `LogParser.customFields()` lists the `fields` keys that should become columns.
- One `LogParser` instance serves every tab and is called from several background threads
  at once (loads, follows, merges), so it must be stateless or thread-safe. A plugin
  parser's exceptions or a `null` entry make the line unparsed (`ParserList.guard`).
- Forward compatibility: interfaces grow only by default methods; data types are final
  classes that grow by builder or `with…` methods, never records (a new record component
  changes the constructor plugins call); an optional capability is a sub-interface, as
  `ConnectingLogSource` is. Within an API version line, plugins built for an older version
  keep loading and running: 0.3.0 is binary-compatible with plugins built for 0.2.0.
  `checkApiCompatibility` (japicmp, part of `check`) compares the API jar with the last
  release on Maven Central (`apiBaseline` in `clouseau-api/build.gradle.kts`) and fails on
  any binary or source incompatibility: a removed or changed class, method or field, or a
  new abstract method in an interface, which is binary-compatible by the JLS but breaks
  every plugin implementing it. A deliberate break sets `allowBreakingChanges` for that
  release. The baseline jar is fetched by its Maven Central path under a made-up group:
  under its real coordinates Gradle resolves it to the project itself. As a second check,
  `ClouseauPluginManagerTest` loads the example plugin built against the released API and
  parses lines with it, and `PluginCheckCommandTest` runs `--check-plugin` (D-35) on it.
- The contract a plugin author (or a coding assistant) needs is written three times, kept
  in step: the API's Javadoc, `site/guide/developers.md`, and `site/llms.txt`,
  one plain page served at the site's root. An API change updates all three. The example
  plugin's folder builds on its own (its own `settings.gradle.kts`, repositories and
  versions), so it can be copied out as a template.
- `LogFormatter` and `LogSyntaxHighlighter` work on message text, so one implementation
  works for any log format.
- `LogSyntaxHighlighter.highlight` returns `Span`s that name a `Role`, never a color (D-26).
  A highlighter marks only what it recognizes; the detail panel layers every enabled one.
- `ClouseauApi.VERSION` is the API's own version (0.3.0), separate from the app's. PF4J
  checks a plugin's `Plugin-Requires` against it, and the Plugin Manager lists a plugin
  built for another API as Failed with the reason. While the API is 0.x, a change that
  breaks plugins bumps the minor version.
- The API is released on its own (D-27): `com.droidenx.clouseau:clouseau-api:<ClouseauApi.VERSION>`,
  on `api-v*` tags, only when it changes. Plugins depend on it `compileOnly` and never bundle
  it; Clouseau provides the classes at runtime.
- `LogSource.open(Consumer<String>)` **pushes** lines to the consumer. The source decides
  how to get them: a server-side `tail -F`, or a streaming API. `open` runs on a
  background thread and blocks until the stream ends or `close()` is called; `close()`
  comes from another thread, maybe more than once, maybe before `open` connects. This is
  what lets aggregator sources such as Loki or CloudWatch exist as plugins (UC-11, D-11).
- A source with a connecting phase implements `ConnectingLogSource`, a sub-interface of
  `LogSource` (D-20): it implements `open(Consumer<String>, Runnable onConnected)` and
  runs `onConnected` at most once, from the thread running `open`, once the stream is
  live (`SshLogSource` does, once `tail` has started), and not at all if connecting
  fails; its `open(Consumer<String>)` is a default calling that with a no-op. Clouseau
  calls the two-argument `open` on such a source and the plain `open` on any other,
  which then counts as connected at its first line. `LogSource` itself didn't change.
- `LogSourceProvider` is the discoverable part (D-14). PF4J shares one instance, so
  per-connection state lives in the `LogSource` it creates. `settings()` declares
  `SourceSetting`s (text, password, number, choice; required or optional; default);
  `create(values)` runs on the EDT, so it only checks values and builds the source, and
  throws `IllegalArgumentException` with a message for the user if a value is wrong.

### 5.1 Parsers as data

Built-in and user-defined parsers are not Java classes. They are entries in JSON
(`pattern`, `timestampFormat(s)`) that `UserParsersLoader` turns into `RegexLogParser`
instances, using regex named groups (`timestamp`, `level`, `logger`, `thread`, `message`,
plus any custom ones).

- Defaults ship in `default-parsers.json` on the classpath.
- User parsers live in `<data>/parsers.json` and replace defaults with the same name.
- The parser editor (UC-10) creates them from a template such as
  `{date} [{thread}] {level} {logger} - {message}` (`TemplatePatternConverter`) or a
  Logback/Log4j pattern (`LogbackPatternConverter`).

This lets anyone add a format without writing a plugin. Plugins are for formats regex
can't handle.

**Two exceptions, written in Java (core).** JSON lines and syslog can't be regex
definitions: a JSON object's keys come in any order and nesting, and syslog's level is a
number to decode (`<PRI>` mod 8). So `JsonLinesParser` and `SyslogParser` are classes,
built in after the JSON-defined parsers (`ParserList.withBuiltIn`), each replaced by a
JSON-defined parser of the same name. Both accept only lines no regex format would (a
whole JSON object with a time, level or message key; a valid priority), so their place in
detection order costs nothing. `JsonLinesParser` reads the usual key names of each library
case-insensitively (but only a lower-case `name`, Python's logger, since `Name` is an
ordinary property elsewhere), ECS-style nested or dotted keys, epoch times by magnitude
(seconds, ms, µs, ns), and pino's numeric levels; other top-level keys become fields,
nested values as compact JSON; a stack trace key is appended to the message so the detail
pane links its frames. A record without a level is INFO, not UNKNOWN (4.2): UNKNOWN means
continuation line, hidden by the default level filter. Neither is listed in the parser
editor, which edits only regex definitions.

**Combined list.** `WindowManager.reloadParsers` builds the list the open dialog, SSH dialog
and tabs use with `ParserList.combine` (core): JSON-defined parsers first, then the two
built in Java, then plugin `LogParser` extensions. Order matters because auto-detection takes the first parser
that accepts a line, so a plugin can't take over a format that already works. A plugin
parser whose name is already used, or that has no name, is skipped with a warning, so
`parsers.json` stays the way to override by name. Each plugin parser is wrapped so its
exceptions can't abort a load: a throwing `canParse` counts as no match, and a throwing
(or `null`-returning) `parse` yields an UNKNOWN entry; the first failure of each kind is
logged. The list is rebuilt at startup, when `parsers.json` is saved, and after a plugin
refresh; open tabs keep the list they were created with. A tab still holding a removed
plugin's parser gets `NoClassDefFoundError` from it, which the wrapper also catches: its
lines read as UNKNOWN.

## 6. Runtime behavior

### 6.1 Threading model

| Thread | Work |
|---|---|
| **EDT** | All Swing access. Table model mutations (`appendBatch`, `append`, clearing, highlights). |
| **Load worker** (`SwingWorker`, one per tab) | Read and parse the file; `publish` entries in chunks. |
| **Tail worker** (`SwingWorker` on a `clouseau-follow-N` thread, D-22; one per followed tab, per followed file of a merged view, and per followed plain-text view) | Wait for the file to change, then read new lines while following; on an indexed tab, add them to the index. Holds the tab's tail lock, so a cancelled worker finishes before the next one starts. |
| **Filter executor** (`clouseau-filter`, one per tab) | Re-run the active filter over all entries; a generation counter discards stale results. |
| **Rule executor** (`clouseau-rules`, one per tab) | Match every entry against the highlight rules when they change, a merged view loads or a tail re-merges (D-29); a generation counter discards stale results. Appends are matched on the EDT. |
| **Source worker** (`SwingWorker` on a `clouseau-follow-N` thread, D-22; one per live-source tab) | Run `LogSource.open` (SSH or a plugin source), which blocks while it pushes lines; parse and `publish` them. Marks the tab's `SourceConnection` connected; its changes reach the tab's dot through `invokeLater`. |
| **Source close** (`source-close`, a daemon thread per close) | Run `LogSource.close` when a live tab is closed or reloaded. Closing can wait on the network or a plugin, so it never runs on the EDT (issue #1). |
| **Log receiver** (`log-listener-<protocol>-<port>`, a daemon thread per bound address; `log-sender-<port>`, one per connected TCP sender, at most 64) | Accept connections or receive datagrams for a `NetworkLogSource` (D-30) and push their lines, one at a time, to the source worker, which stays blocked in `open` until the tab closes it. |

**Rules:**

1. Only the EDT touches Swing components or mutates `LogTableModel`.
2. Background work hands results to the EDT through `SwingWorker.process` or
   `SwingUtilities.invokeLater`.
3. Anything that can take longer than a few milliseconds (I/O, parsing, filtering a large
   set) runs off the EDT and must be cancellable. Opening a new file cancels the tab's
   previous load and tail workers. Network calls count, closing included: an SSH
   connection that went silent can take seconds to give up.
4. A worker that never ends by itself (a follow loop, a live source) starts with
   `FollowThreads.start`, never `SwingWorker.execute` (D-22). `execute` shares one pool of
   10 threads across the JVM, so ten followed files would hold every thread and the next
   load, preview, export or download would wait forever. One-shot work (loads, merges,
   previews, exports, downloads) keeps using `execute`.
5. An exception no code catches, on any thread, reaches `CrashHandler`, the default
   uncaught-exception handler (installed right after logging is configured). It logs the
   error with its thread and shows **Clouseau ran into a problem**: the details (`AppInfo`'s
   versions, Java and OS, then the thread and stack trace) with Copy Details, Open Log Folder and Report Issue…
   (the plain new-issue page; nothing about the error goes into the address, and nothing
   is sent). The EDT survives an exception (AWT starts a new one), so the app keeps
   running. One notice shows at a time, and an error whose type and top stack frames
   match one already shown this run is only logged, so a failure on every repaint can't
   stack up dialogs. This is a safety net: code that can expect a failure (I/O, a
   plugin, the network) still catches it and says what went wrong in place.

### 6.2 Opening a file (UC-1, UC-2)

0. **Zips:** `MainFrame` lists a `.zip`'s files with `ZipLogs` (core; names read as
   UTF-8, else CP437). One file opens directly; for several, `ZipPickerDialog` lets the
   user tick files (filter box, Select all), and each opens in its own tab as
   `load(zip, entry, …)`, or in one merged view when "Merge into one view" is ticked (D-17). The tab keys its annotations to `ZipLogs.entryKey`,
   `<zip>!<entry>` next to the zip. A zip that `ReviewBundle.read` recognizes as a
   review bundle (D-10) skips the picker and opens the log the manifest names. A zip
   entry ending in `.gz` is unpacked as well.
1. `TabPanel.load` clears the tab and starts a load worker. A plain file is indexed with
   `LineScanner` into an `EntryIndex` and read back through `IndexedEntries` (D-16). A
   `.gz` or a zip entry is indexed the same way, through a decompressed copy written to
   `<data>/cache/` during the same pass. Only if that copy can't be made (no room for a
   zip entry's recorded size, or the file can't be created) is it read with
   `LogFileReader` (core) and each entry held in memory.
2. `LogReaders.open` (core) picks the decoder from the file name: plain, `.gz` (`GZIPInputStream`),
   or one file of a `.zip` (`ZipLogs`, core). Bytes are decoded as UTF-8, with
   malformed input replaced rather than failing. A leading UTF-8 byte-order mark (written
   by PowerShell, Notepad and other Windows tools) is skipped with `Utf8Bom` (core), after
   decompression, so it doesn't break the first line.
3. For each non-blank line, `LineParser` (core) uses either the parser the user picked, or (with
   auto-detection) the first parser whose `canParse` accepts the line. Auto-detection
   happens **per line**, so a file mixing formats still parses.
4. Entries are published in chunks; on the EDT, `LogTableModel.appendBatch` stores them
   and `FilterBar` learns new logger names for the logger tree. `appendBatch` never
   trims: the entry limit doesn't apply to static loads (D-7).
5. Every 10,000 lines the worker asks `MemoryGuard` (core) whether the heap is nearly
   full (headroom below 10% of the maximum heap, at least 64 MiB, after one GC). If it
   is, loading stops, the user gets a warning with the line count and heap size, the
   status bar marks the tab as partly loaded, and follow mode isn't started, since new
   lines would follow a gap.
6. When loading finishes, Clouseau sizes columns, applies the default column layout,
   loads annotations, and starts following, whatever the Follow toggle says; with Follow
   on, the table opens at its newest row.

**The Follow toggle is the view, not the reading.** Every file, merged view and live source
reads new lines for as long as its tab is open (a partly loaded file excepted, above).
Follow says whether the view is held at the newest row: `NewestPin` (ui) watches the
vertical scroll bar, and `SharedTabContext` (and `PlainTextView` for plain text) turns
Follow off when the user scrolls away from the newest end and on when they scroll back to it.
The newest end is the bottom, or the top when the table is sorted newest first (# or
Timestamp descending, `LogRowSorter.newestFirst`); reversing the sort while following
jumps to the newest row at its new end, and Ctrl+Home / Ctrl+End stay first / last row.
Turning Follow on scrolls to the newest row and holds it there (`NewestPin.hold`, also
when the bar didn't move); turning it off lets go where the view is (`NewestPin.release`,
so a row arriving just after doesn't hold it again). While the view isn't held, nothing
the user is reading moves: rows a live tab drops at its entry limit move the view up with
them, and, newest first, rows added at the top move it down past them (not during a load,
`LogTableModel.isBatchLoading`). Stripes count those rows too, so each stays on its row.
The setting **Start at the newest line** (`AppPrefs.isFollowByDefault`) is the toggle's
starting state.

### 6.3 Following a log (UC-6)

- **Local files:** The tail worker runs `IndexedFollow` (core), which keeps the position
  between runs and adds each line to the file's index; it reads with `FileFollower` (core), which waits on a `FileChangeWatcher` (core). It uses the
  OS change notifications (`WatchService`) for the file's folder. When the file is written,
  created or replaced, it reads the new bytes from the last position with `FileTail`
  (core), through a channel it holds open on the file. If no notification comes within
  2 s it reads anyway, as a backstop for file systems that don't send them (some network
  drives); if the folder can't be watched at all, that 2 s read is all there is.
  Stopping follow interrupts the wait.
- Lines are split by `LineScanner`, exactly as the first pass splits them, and decoded
  as UTF-8 with malformed input replaced; a BOM is skipped when reading from offset 0.
  The tail only consumes complete lines: a line still being written is held back until
  its line ending arrives, so it never becomes two entries. Each line is reported with
  its byte offset and length, so on an indexed tab (D-16) the tail worker adds it to the
  `EntryIndex` and publishes the entry; `LogTableModel.appendFollowed` counts it in as an
  indexed row. Following starts where the first pass ended. Compressed files are never
  followed.
- **Rotation:** `FileFollower` tells the two kinds apart with the channel it holds. If
  the held file is shorter than the position, it was **truncated in place**
  (copytruncate). If the path is smaller than what was read, or (where the platform has
  file keys) names another file, it was **renamed** and a new file created: what was
  still written to the old file is read first, then the new one is followed from its
  start. Either way the tab keeps its rows. On an indexed tab, `IndexedEntries.rotated`
  starts a new segment for the rows that follow; a renamed file stays open, so its rows
  stay readable, and after a truncation the older rows read as their index columns with
  the message "Text no longer in the file (rotated)", and the status bar says the file was
  rotated. `IndexedEntries` decides whether text was lost from its own channel's size,
  so a rename while follow was off isn't mistaken for a truncation.
- **SSH:** `SshLogSource` runs `sh -c 'test -r "$1" || exit 66; exec tail -n <N> -F -- "$1"' sh '<path>'`
  on the server over sshj and receives lines as they're written. Nothing on the client
  polls. `-F` follows the file by name, so rotation or replacement doesn't stop the
  stream; the `test -r` comes first because `-F` would otherwise wait forever for a
  missing file, and exit 66 becomes `UnreadableFileException`. `sh -c` keeps this working
  under any login shell (csh, fish). The path is single-quoted, so spaces and shell
  metacharacters are taken literally; a leading `~/` is left unquoted so it still expands
  to the remote home. stderr is drained on its own thread (unread, it would eventually
  fill the channel window and stall stdout) and its last lines become the error if
  `tail` exits. sshj keepalives every 15 s fail the stream after 5 unanswered ones, so a
  connection that died silently ends with an error instead of hanging in `readLine`.
  `close` disconnects the transport without closing the channel first: a channel close
  waits up to 30 s for a reply that a silent connection never sends.
  "None" (`SshConfig` with neither a password nor a key file; "No password" before) tries the `none`
  method, then `password` with an empty password, then `keyboard-interactive` answering
  password prompts with an empty one; servers differ in which an account without a
  password is let in by. `SshLogSourceServerTest` runs the source against an embedded
  Apache MINA SSHD server (a test-only dependency). The source's TCP connect gives up
  after `SshRemote.TIMEOUT_SECONDS` (15 s) instead of the OS's own timeout.
- **Received logs (UC-20, D-30):** `NetworkLogSource` (core) is a `ConnectingLogSource`
  that binds a port in `open`, reports connected once bound, and pushes what senders send;
  `close` closes the port and every sender. It reaches the tab like any plugin source,
  through `LiveContent`, which also puts "listening on…" on the tab's message card until
  the first line.
- **Checking before Connect (formerly G-13, G-14):** `SshRemote` (core) is one sign-in for
  the SSH dialog, set up and signed in the same way as the source (`SshRemote.newClient`,
  `SshRemote.authenticate`, which `SshLogSource` calls). Each step is bounded by
  `TIMEOUT_SECONDS`: the TCP connect, the transport's replies, SFTP replies and the exit
  status of a command, with keepalives as for the source. `close` disconnects from any
  thread and ends a `connect` still running. A failure is a `SshRemote.Failure` with its
  `Step` (connect, sign in, file) and `Reason` (unknown host, refused, timed out, rejected,
  key file, missing, unreadable, folder, no SFTP, other); the key file is loaded before the server is
  asked, so a bad key or passphrase reads as `KEY_FILE`, not as a refused sign-in. The
  dialog turns those into its own sentences (`SshConnectionDialog.describe`).
  **Connect** first runs `connect` then `check`, which runs `test -e`, `test -d` and
  `test -r` under `sh -c` with the path quoted as for `tail` (exit 2, 4, 3), on a
  `SwingWorker`, closing the connection when done, and closes the dialog only when both
  pass (the tab then signs in again for `tail -F`). Any edit to the form, or closing the
  dialog, closes a check still running and drops its result. The hint line (`NoticeLabel`)
  shows a failed check as `ERROR` and **Save**'s result as `OK`, next to its usual `NOTE`
  for missing fields. **Browse…** (`RemoteFileDialog`) keeps one
  `SshRemote` open while it's shown, with every call on its own single thread and a
  request counter so a reply for a folder already left is dropped. It lists over SFTP
  (`SFTPClient.ls`, with links followed by `stat`), and decides readability from each
  file's uid, gid and mode against the user's `id -u` and `id -G`. A server that won't
  run `id` (SFTP only) gets every file listed. ACLs aren't read, so a file readable only
  through an ACL is left out. Host keys are trusted as for the source.
  **Without SFTP** (the subsystem is turned down, or its channel ends before SFTP's first
  reply, sshj's "EOF while reading packet", while the connection is up) `SshRemote` lists
  through the shell for the rest of the dialog, as WinSCP's SCP mode does:
  `folderCommand` (`cd`, `pwd`) and `listCommand`, which prints for each folder and regular
  file its type, `test -r`, and size and mtime from `stat -L -c` (GNU, BusyBox), else
  `stat -L -f` (BSD), else unknown. Output starts after a marker, so text a login script
  prints is skipped, and fields are NUL-separated, so any name survives. Readability here
  is `test -r`'s, so ACLs count. Only when the shell can't list either is it
  `Reason.NO_SFTP`. The fallback is logged, not shown: the dialog looks the same.
- **Plugin sources (D-14):** the File menu lists every `LogSourceProvider` as **Open <name>…**, after Open File…, Open via SSH… and Open TCP/UDP Listener…;
  put back each time the menu opens (`MainFrame.refreshSourceItems`). Plugins are found under Tools → Plugins…. Choosing one opens `SourceSettingsDialog`, a form
  with one field per `SourceSetting` plus the parser. On Open, `SourceSettings.check`
  (core) trims values, drops empty optional ones, and checks required values, numbers
  and choices; then `create` is called. The values are remembered per provider (keyed by
  its class name) in `settings.json`, with password values encrypted by
  `CredentialStore`. Exceptions from a plugin's `getName`, `settings` or `create` are
  logged and shown, never thrown into the UI.
- **Live tabs:** SSH and plugin sources share `TabPanel.loadSource`: a source worker
  calls `open`, parses each line with `LineParser` (chosen parser or auto-detection), and appends
  live entries. Columns are sized after the first batch arrives, and again when a later
  line brings a new field. Closing the tab (or loading something else) calls `close()`.
- **Connection state and Reconnect (D-20):** each run of a live source has a
  `SourceConnection` (core): `CONNECTING` → `CONNECTED` (a `ConnectingLogSource` calling `onConnected`, or any other
  source's first line) → `DISCONNECTED` (the worker's `done()`, with the error message it also
  shows in a dialog, or a cancel). Its listener is posted to the EDT and ignored once a
  newer run has replaced it. `MainFrame` puts a `SourceLed` in the tab header; it reads
  `ClouseauColors.statusWarn/statusOk/offColor` at each paint, so it follows a theme
  switch. `TabPanel.loadSource` takes a `Callable<LogSource>` that makes a fresh source
  (`new SshLogSource(config)`, or the provider's `create` with the values
  `SourceSettingsDialog` checked); `reconnect()` closes the old source, clears the
  rows and starts the new one, keeping the parser, the logger and field filters and the
  column layout.
- **Memory bound:** A followed file on an indexed tab is never trimmed (D-16). Live
  entries held in memory (SSH and plugin sources, and following a file that couldn't be
  indexed) go through `LogTableModel.appendLive`, which keeps the tab at most at its cap
  and evicts the oldest entries, along with their highlights. The cap is
  `max.entries.per.tab` (default 200,000, range 10,000–2,000,000), or the number of
  entries the static load added if that was larger, so following a big file doesn't cut
  it to the limit all at once. `clear()` resets the cap and the trimmed count. Clear
  Table on an indexed tab starts a new, empty index on the same file, so what is followed
  afterwards is still indexed.

### 6.4 Filtering (UC-4, UC-5)

`FilterBar` combines the per-level toggles, logger tree, field values, time range, and
text filters into one `CombinedFilter` (core, `buildFilter()`), an `EntryFilter`: a
`Predicate<LogEntry>` that can also be tested on an index row (D-16). `LogTableModel`
re-evaluates it on the filter executor and swaps in the visible rows on the EDT. New
entries arriving during a session are checked against the active filter as they are
appended. Find (`Ctrl+F`) searches the visible rows, including their continuation lines,
on its own executor (`LogTableModel.find`) and returns matching ordinals to the EDT.

The message filter's text is split on `&&` into terms that must all match the message (blank
terms dropped). Each term is compiled on its own as a case-insensitive regex, falling back to
literal text if it doesn't compile, so `|` is still "or" inside a term. Terms are trimmed, and
spaces around each `|` that means "or" are dropped before compiling (`CombinedFilter.tidyAlternatives`;
not an escaped `\|` or one inside `[...]`), so `a | b` reads as `a|b`. The split ignores regex
syntax: a character-class intersection such as `[a-z&&[^x]]` can't be typed into the bar.

The time range is the one filter not typed into the bar: the **Time** button opens a popup with
the From and To fields and applies them on **Apply** or `Enter`, so the most-used control, the
message filter, gets the bar's width. The range is kept as typed (`Session.Filters.from`/`to`)
and parsed in `buildFilter()`, as before.

### 6.5 Detail panel (UC-3)

When a row is selected, the detail panel shows the entry and its continuation lines. Each
`LogFormatter` whose `canFormat` accepts the message transforms it. Then every enabled
`LogSyntaxHighlighter` whose `canHighlight` accepts the result marks its spans with roles,
and `SyntaxLayers` (core) layers them: where spans overlap, the narrower wins, and among
equal widths the earlier highlighter. Each role's color is the theme's
`Clouseau.syntax.<role>` key (D-26). A highlighter that throws, or was built for an older
API, is skipped and logged once; so is a formatter that throws (in `canFormat` or `format`)
or returns null, and the text goes on unchanged. Formatters run on the EDT, one after another,
each on the previous one's output. The detail toolbar can turn individual formatters and
highlighters on or off.

The built-in **Stack Trace** highlighter (`StackTraceHighlighter`, core) reads the message
with `StackTrace` (core), which classifies each line of a JVM trace: the exception, each
`Caused by:` / `Suppressed:`, the application's frames, framework frames and `... N more`. An
exception line counts only when a trace line follows it, so a message that names a class
isn't one. Exception classes are ERROR and their prefixes KEYWORD; framework frames (a fixed
list of packages: the JDK, Kotlin and Scala runtimes, Spring, servlet containers, Netty,
Hibernate, Jackson, test runners…, plus generated `$$` and `$Proxy` classes) are MUTED as a
whole, and so are every `at` and jar suffix (`~[app.jar:1.0]`). The application's frames get
their `Class.method` as ACCENT: MUTED alone is too close to plain text in thin monospaced
type (and can't be darker, D-26's 4.5:1), so the app's frames are lifted rather than only the
rest dimmed. While it's on, a framework frame's Open in IDE link (UC-19) is
only underlined, keeping its dimmed color. `StackTrace` is kept apart from the highlighter so
a fold of framework frames can use the same lines (section 10).

The built-in **toString** formatter and highlighter (`ToStringFormatter`, `ToStringHighlighter`,
core) share `ToStringFormat` (core), which finds the `toString()` of objects in a message:
Lombok `@ToString` and Kotlin data classes `Name(k=v, …)`, records `Name[k=v]`, hand-written
and Guava `Name{k=v}`, Apache `Name@hash[k=v]`, maps `{k=v}` and lists `[a, b]`, nested. A
structure counts only when its simple name is capitalized (or it's a bare `{`), it closes, and
it holds a `key=value`, so `[main]`, `call(x)` and stack frames aren't one; text in double
quotes before it (a JSON string) is skipped. Values aren't quoted in these formats, so a comma
ends a text value only where `key=` follows (any comma, in a list), and brackets inside text
are balanced. Parsing has a step budget proportional to the message, so unclosed brackets
can't make it slow. The formatter lays out each structure wider than 72 columns one entry per
line, indented by depth, in place in the message, and keeps every other character as logged;
formatting its own output changes nothing. The highlighter marks class names ACCENT (bold; `@hash`
MUTED), keys KEY, `=` OPERATOR, brackets and commas PUNCTUATION, and values NUMBER, LITERAL
(`null`, booleans, enum constants) or STRING. Class names are ACCENT rather than KEYWORD
because the keyword lavender read too close to KEY's pink beside them, and in the text color the
outermost name was lost in the message around it.

**Collapsing (D-34).** A JSON object or array, or an object's `toString()`, that the formatters
spread over several lines can be collapsed. The built-in highlighters that know those formats
(`JsonSyntaxHighlighter`, `ToStringHighlighter`) also implement `Folds.Source` (core) and say
where each structure's brackets are; `Folds.merge` keeps those over more than one line, drops
any that cross another, and `Folds.hidden` picks the outermost collapsed ones. `DetailPanel`
writes the message without the text between a collapsed structure's brackets, putting a dim
`… 3 keys` (keys, fields or items) in a rounded outline there instead, and draws a chevron (▾
open, › collapsed) in the column just left of the message's text, on the line where each
structure opens (one per line, the outermost). Open chevrons are faint until the mouse is on
their line. Clicking a chevron or a placeholder toggles the structure; the right-click menu
has Expand All and Collapse All (`Ctrl+Shift+=` / `Ctrl+Shift+-`). What's collapsed is kept,
by each structure's opening bracket in the formatted message, while the same entry is drawn
again (a live tail's continuation lines, a note, a theme switch) and cleared for a new entry.
With several rows selected, the three copy commands take them all in table order, up to
10,000; a continuation row is left out when its entry is selected too.
Copying a selection over a placeholder, and Copy Entry, copy what it stands for; Copy Message
always copies the whole message. Find searches the whole text, collapsed parts included, through
`DetailFindBar.Folding`: the pane gives it the document's text with each placeholder replaced by
what it stands for, says where a match is in the document (or that it's collapsed), and opens
what's collapsed over a match. Every match counts in **2 / 5**; only those shown are marked.
Going to a match (the first of a new search, or a step) opens the structures over it and no
others; the same entry drawn again doesn't, so collapsing one while the strip is open sticks,
its matches still counted. The whole text doesn't change as structures open and close, so the
matches keep their places. Plugins can't report structures yet (D-34).

Text is drawn in `ClouseauFonts.mono`'s composite font, so characters JetBrains Mono lacks
(CJK, many symbols) come from the system's fallback fonts. Control characters other than
tab and line breaks (C0 and DEL) are drawn as dim Unicode control pictures (`␀`, `␛`, `␡`)
by the detail pane's view; the document keeps the real characters, so a selection copies
what was logged. A formatter that decodes binary data should still turn it into readable
text itself (for example, decode UTF-16 runs and show the other bytes as hex), since a NUL
after every character reads badly even as a picture.

**Find in the entry.** `DetailFindBar` (ui), under the panel's header, searches the panel's
document text, the formatted message and the field lines, with `TextMatches` (core: plain
or regex, optional case, no empty or overlapping matches, at most 10,000). One entry is
small, so it runs on the EDT with no worker. Its marks are the text component's own
highlights, painted under the text by a non-layered painter that draws one box per line
over the whole match (a layered painter would draw one per colored run, splitting a match
across JSON's colors). Other matches use Find's `Clouseau.findMarkBg`/`findMarkBorder`, the
current one `Clouseau.findCurrentBg`/`findCurrentBorder` (accent amber). The bar removes
only its own highlight tags, never the caret's selection or the copy flash. Each render
calls `textChanged(newEntry)`: a new entry goes to its first match, a redraw of the same
entry keeps the current match and the scroll. `Ctrl+F` and `F3` are window-wide (UC-15) and
routed by focus in `SharedTabContext`: focus inside the panel goes to its find, anywhere
else to the table's find bar.

**Open in IDE (UC-19, D-28).** After each render the pane runs `SourceRefs.frames` (core)
over the message as drawn and marks each frame's `File.java:42` as a link: underlined, in
`ClouseauColors.linkColor()` (`Clouseau.linkColor`: the accent blue in Dark, a darker blue in
Light, both 4.5:1 or more on the pane; FlatLaf's `Component.linkColor` in other themes), over any syntax color. The links' document spans are kept for the
mouse: the pointer is a hand over one, and a plain left click opens it, unless the press and
release were at different places (a drag selecting text). The right-click menu starts with
Open `File.java:42` in IDE for the link under the mouse and Open "Class" in IDE for a logger
named after its class (`SourceRefs.loggerClass`: the last part capitalized; `.java`, then
`.kt`). `SourceOpener` (ui) does the opening on a `SwingWorker`, with the editor from
`AppPrefs.getSourceEditor()`: a JetBrains IDE through `JetBrainsIde` (core), by the full path
`SourceFolders` (core) finds, or by the relative path when the folders don't have the file;
VS Code or Cursor by finding the file with `SourceFolders` and browsing to its
`vscode://file/<path>:<line>` or `cursor://…` link. The source folders are
`AppPrefs.getSourceFolders()`, or with none chosen the usual project folders in the home
folder (`SourceFolders.usualRoots`: `git`, `src`, `repos`, `IdeaProjects`, …). One
`SourceFolders` index is shared, built on a background thread the first time the pane shows
a frame (`SourceOpener.prepare`) and replaced when the folders change. VS Code and Cursor
come to the front, so their success says nothing; a JetBrains IDE is brought forward by
`Foreground` (core) and named in a toast ("Opened DataBits.java:7 in IntelliJ IDEA 2026.3"),
which is what's left to see where it can't be brought forward. A file no project has gets a
toast over the pane; no IDE,
a missing plugin or no source folders get a message saying what to do.

**Toasts.** `Toast` (ui) is the brief note in the middle of an area, on the window's popup
layer for 1.2 s ("Text size 14", "Message copied"), longer for a longer note, 70 ms a
character past 20, up to 6 s (`Toast.shownMs`), so a sentence can be read: a rounded chip with bold text in a 1px
frame, inverted against the window (light on Dark, dark on Light) so it never reads as a
find mark or a row. Its colors are the theme's `Clouseau.toast.background`, `.foreground`
and `.border`, read when shown and painted, so it follows a theme switch. Given a rectangle to keep
clear, it moves to the middle of the larger free part above or below it. Both find bars use
it when stepping wraps past the last or first match ("Back to the first match"): the table's
over the rows' viewport, clear of the selected row; the detail strip over the pane's text,
clear of the current match, shown after the match is scrolled into view. The detail pane's
own notes and its find share one `Toast`, so they replace rather than stack.

**No matches.** `NoMatchState` (ui) is the find fields' red look while a query matches
nothing (or, in the detail strip, is an invalid pattern): FlatLaf's `JComponent.outline =
"error"` plus a background tint of the theme's `Clouseau.status.error` over
`TextField.background`. Turning red pulses the tint once (about 0.4 s, Swing timer); staying
red never pulses again, and the tint is recomputed on a theme switch. Red is the "nothing
here" signal while typing; the words come only on a deliberate step: `Enter`/`F3` with no
matches toasts "No matches for “…”" (or the pattern error) over the rows or the pane, so a
user who types never gets a toast per keystroke. Both bars lay out like a browser's find bar:
the field has a set width (`FindBar.FIELD_WIDTH`, 320 px, down to 120 px when narrow) with its
controls beside it in one order: what acts on the matches (the detail strip's **Aa** and
**.\***, the table bar's **Highlight ⌄**), the ▲ ▼ arrows, then the count, and only the close
button at the far end, so the red field, its count and a toast stay together near where the
user types. The arrows are enabled only while there are matches to step through; they are
disabled, not hidden, so the count ("1 / 3", "0 matches") never moves as the query changes.
The count comes last, so its own changing width moves nothing.

### 6.6 Annotations (UC-7 to UC-9)

`AnnotationStore` (core) holds the annotations and row highlights for one file. Each records its note,
author (defaulting to the OS user name) and date, plus two anchors (D-9): the entry
number (the 1-based position of the entry in the file, blank lines not counted) and the
first 16 hex characters of the SHA-256 of the line's `rawLine`.

- **Ordinals:** `LogTableModel` gives every entry a 0-based ordinal, its position in the
  source, which doesn't change when old live entries are dropped. Visible rows are kept
  as a sorted list of ordinals, so row to ordinal and ordinal to row are cheap. The
  store is keyed by ordinal.
- **Loading:** The load worker reads the sidecar first. If it has annotations, the
  worker hashes each line as it reads it (only then) and attaches each annotation: to
  its own entry if the hash still matches there, otherwise to the nearest free entry
  with the same hash. Annotations that match nothing are kept as orphans, listed last
  in the annotations panel and written back on save, so they're never lost.
- **Saving:** After every change, through a temp file and a rename, to
  `<logfile>.clouseau` next to the log. If that fails, it saves to
  `<data>/annotations/<hash of the log's path>.clouseau` and stays there. When both
  exist, the newer one is read. If neither can be written, the tab warns once and keeps
  the notes in memory.
- **Highlights (D-15):** stored in the same sidecar under `highlights`, each with the
  same two anchors and a palette slot (0–7) rather than an RGB color. After a load, the
  attached ones are applied to the model; every highlight change saves the store.
- **Review bundles (D-10):** the load worker reads the store with
  `ReviewBundle.loadAnnotations`, which, for a bundle's log with no sidecar saved yet,
  adds the bundle's `annotations.json` as orphans before anchoring. Exporting reads
  `AnnotationStore.toJson()` on the EDT (the store is EDT-only once loaded) and writes
  the zip on a `SwingWorker`.
- SSH and plugin-source tabs have an in-memory store.

### 6.7 Plugin lifecycle (UC-11)

- At startup, `ClouseauApp` creates a `ClouseauPluginManager` over `<data>/plugins` and
  calls `loadAll()`.
- The Plugin Manager (Installed and Browse tabs) can install JARs from Nexus or Maven
  Central repositories, then calls `refresh()`, which reloads plugins without a restart.
  A Nexus repository is the server's base URL plus an optional repository name.
  `NexusPluginRepository` runs two asset searches and merges them by download URL: the
  keyword search (`q`, whole words) and `name=*text*` (part of a word). A server may refuse
  that leading wildcard (HTTP 400) without failing the search; then it asks `name=text*`
  (names that start with it). Then, for each `group:artifact` found (up to 20), it asks the
  exact `name=<artifact>`, which every server allows, and adds that group's versions: a
  keyword search can return only some versions of a plugin. It reads up to five pages of each,
  keeps unclassified JARs only, and takes each result's date from `lastModified` (or
  `blobCreated`); Maven Central's comes from `timestamp`.
- Browse opens on `PluginRepository.listPlugins()`, the repository's Clouseau plugins
  (D-32): for Maven Central, the entries of `plugins.json` (`PluginCatalog.CATALOG_URL`,
  or `-Dclouseau.pluginCatalog`), each resolved at once to its `maven-metadata.xml`
  version plus a `HEAD` on the JAR for size and date; for Nexus, the keyword search
  `clouseau` plus `name=*-clouseau-plugin` and `name=clouseau-*-plugin`, filtered by
  `PluginCatalog.isPluginName`, completed by the exact-name search above, and cut to the
  newest version of each. Each repository's
  list is kept while the window is open. Typing filters it in the table (a `RowFilter` on
  name, coordinates, description and kinds); Enter runs the whole-repository
  `search`, whose results are filtered by `PluginCatalog.isPluginName` too (Nexus before it
  asks for every version; Maven Central asks Solr for 200 rows, since most matches aren't
  plugins). The Installed column comes from the plugins folder's file names
  (`<artifact>-<version>.jar`, `PluginCatalog.installedVersions`).
- An install downloads into a temporary folder, so the folder watcher never sees half a
  JAR, and the Plugin Manager moves it in. An update first deletes the installed version
  through PF4J (stopped and unloaded, which releases the JAR on Windows; two versions of
  one ID would clash) and stops with a message if the old file is still there.
- Plugin updates (D-33): `PluginUpdates` (one per app, in `WindowManager`) asks each plugin's
  repository for its latest version, `PluginRepository.latest(group, artifact)`, and tells its
  listeners on the EDT: Tools → Plugins…, the Installed tab and its rows. `UpdateNotifier` runs it
  5 s after startup and daily; the Plugin Manager runs it when it opens, and every install, update
  or delete drops the updates that no longer apply (`folderChanged`) without asking again.
  While it's open it also calls `refresh()` when `folderStamp()` (the folder's names, sizes
  and times) changes, so a JAR dropped in or removed shows up without a Refresh button.
- `getPluginInfos()` lists the loaded plugins, then each JAR or ZIP in the folder that
  didn't load, as Failed with the reason (`whyNotLoaded`: not a JAR, no `Plugin-Id`, a
  duplicate ID). PF4J only logs these, so without this a dropped file just doesn't appear.
- After a refresh, `MainFrame.reloadExtensions()` fetches formatters and highlighters
  again. An open tab's detail pane reads those two lists each time it draws an entry, and
  makes its format toggles again when they changed, so a plugin removed or turned off is
  never called again: its classes are unloaded, and calling one throws
  `NoClassDefFoundError`. Parsers and live sources stay as the tab started with them.

### 6.8 Startup and single instance

`SingleInstanceManager` binds a localhost socket (port 41823, below Windows' dynamic range 49152–65535, where Hyper-V, WSL and Docker reserve blocks of ports at boot that no program can bind). If another Clouseau is
already running, a new launch forwards its file arguments to it and exits, so
double-clicking several files opens tabs in one window: the window used last, when there
are several (D-18). The check is the first thing startup does after logging, before the
theme, the splash and plugin loading, so a launch that hands its files over shows no
window of its own and finishes quickly.

- **Protocol:** one connection per launch. The running instance first writes
  `clouseau <version>` on one line; the launch then writes every path as an absolute path
  (the running instance has its own working directory), one per line in UTF-8, until the
  connection closes. The listener queues up to 50 connections, so many launches at once
  (selecting several files in Explorer and choosing "Open with") all get through. A
  connection with no paths is a launch without files; it only raises the window.
- **Another version running:** a launch hands over only to the same version. Otherwise
  the user would get the running version's window instead of the one they started: after
  an upgrade with the old one still running, even with no window left, the new exe would
  keep opening the old version. It writes `\0cancel` instead of paths (the running instance
  drops that launch), says which version is running and to close it, and exits. A running
  instance from before the greeting (0.11.2 and older) sends nothing; after
  `GREETING_TIMEOUT_MS` (2 s) the launch takes it for an older version, says so, and
  closes the connection empty, which raises that old window. These messages (and the one
  for a running instance that doesn't answer) are dialogs with no owner, so on Windows they
  have their own taskbar button and open in front; a `JOptionPane` with a null parent
  belongs to Swing's hidden shared frame, has no taskbar button and can open behind other
  windows, leaving the launch waiting unseen. The startup log line names
  the version, Java and OS, so a log shows which build ran.
- **Bringing the window forward:** after each launch the running instance restores the
  window used last if it's minimized (maximized again if it was) and raises it
  (`WindowActivator`). Windows doesn't let a background process take the foreground, so
  a plain `toFront()` only flashes the taskbar button; the window is made always-on-top
  for a moment instead, which moves it above Explorer without native code. Keyboard focus
  may still stay with Explorer, since that rule also covers focus. If the last file was
  already open in another window, that window is raised too (`WindowManager.handOver`).
- **Early arrivals:** paths that arrive before the main window is shown wait in the same
  list as macOS open-file events and open when it appears.
- **No answer:** the sender retries for about a second. If the running instance still
  doesn't accept the connection (it hangs, or another program holds the port), the new
  launch shows an error naming the files that didn't open, instead of exiting silently.
- **Nobody there:** if the port can't be bound but every connection is refused, nothing
  listens on it (on Windows, the port is in a reserved range: `netsh interface ipv4 show
  excludedportrange protocol=tcp`). The launch then starts as a normal window without
  single-instance support, so later launches open their own windows. It leaves the unpacked
  copies in `<data>/cache/` alone, since another such instance may be using them.
- **Exiting:** File → Exit or closing the last window saves the session and calls
  `System.exit`, which runs the shutdown hooks (plugins stop, `cache/` is emptied) after
  the windows are gone. A hook that hung would leave a process with no window that still
  holds the port, so every later launch would hand its files to it and show nothing. A
  daemon watchdog ends the process with `Runtime.halt` if exiting takes over 10 s
  (`WindowManager.EXIT_TIMEOUT_MS`).

### 6.8.1 Colors across theme switches

A live theme switch (`ThemeManager.updateUI`) calls FlatLaf's `updateUI`, which replaces
every `UIResource` color on a component with the look and feel's default. Theme colors
read from `UIManager` are `UIResource`s, so a component colored with a plain
`setForeground(ClouseauColors.x())` loses its color at the first switch. Components that
outlive a switch (anything in a tab or the main window) set colors with
`ClouseauColors.themedForeground`/`themedBackground`, which take a supplier;
`ThemeManager.updateUI` then calls `ClouseauColors.reapplyThemed` on every window. Dialogs
built each time they open, cell renderers and styled text built per selection don't need
it.

State that holds theme colors itself registers `ClouseauColors.onThemeChange(component,
action)`; `reapplyThemed` runs the action after that component's colors are back. Each tab
uses it on its table to repaint row highlights in the new theme's palette: the table model
holds colors, but the notes keep palette slots (D-15), so the tab clears the model's
highlights and applies the saved slots again.

The selected-row text and ring come from `Clouseau.selectionForeground` and
`Clouseau.selectionRing`; a theme that doesn't set them gets black text and a brighter
selection color, as before.

**Two kinds of selection.** The built-in themes don't set `Table.selectionBackground`, so
every `JTable` in a dialog (Choose a Log, the zip picker, Browse Plugins, the Open dialog's
details view) takes FlatLaf's list selection, derived from the neutral `@accentColor`, like
lists and trees. Only the reading views paint the blue `Clouseau.selectionBackground`
themselves, in their renderers: the log table, the plain-text view and the Notes window,
each with bold `Clouseau.selectionForeground` text and a 2px `Clouseau.selectionRing` that
switches to `Clouseau.selectionRingInactive` while the table doesn't have focus (each table
repaints on focus changes). A selected highlighted row blends the highlight 55% toward the
selection color and keeps the same ring.

**Selected rows: rounded in lists, square in tables.** A list or tree row is picked like a
menu item, so its selection is drawn like one; a table row is part of a grid, so it isn't.

| Where | Corners | Highlight's sides | Row text |
|---|---|---|---|
| Menu items (for reference) | 4px | 4px in from the popup's sides | the menu's own margins |
| A list in a box (manager dialogs, Plugins, the Open dialog's Files) | 4px | 4px in from the box's sides | 6px inside the highlight (10px from the box) |
| A drop-down's list | 4px | 4px in from the popup's sides: the popup is padded 4px all round, as a menu is, and the highlight fills the row inside that | 6px inside the highlight, as in the field |
| A sidebar list (Favorites, parsers; 6.13) | 4px | the row's full width | the list's own padding |
| A tree (SSH saved connections, Loggers, Fields) | 4px | the row's full width, from the left edge | indented by level |
| A table (the log views, Choose a Log, the zip picker, Browse Plugins, the Open dialog's details view) | square | the row's full width | the column's padding |

Several adjacent selected rows in a list join into one block with rounded outer corners.
Both themes set this, from the menus' values, so it changes with them: `List.selectionArc`,
`Tree.selectionArc` and `ComboBox.selectionArc` are `$MenuItem.selectionArc`;
`List.selectionInsets` is `$MenuItem.selectionInsets`, and `List.cellMargins = 1,10,1,10`
moves a standard row's text in with the highlight. A drop-down keeps its row text at the
field's padding, which an inset highlight would crowd, so it is padded instead
(`ComboBox.popupInsets = 4,4,4,4`) with a full-width highlight inside. A sidebar
list puts back a full-width selection with `ClouseauColors.SIDEBAR_LIST` as its
`FlatLaf.style`. FlatLaf rounds a list's selection by itself only for a
`DefaultListCellRenderer`; a renderer built from a panel extends `ListRowPanel`, which stays
transparent and fills the selection through `FlatListUI.paintCellSelection`, and pads its own
text 4px more on the inset side. FlatLaf rounds a tree's selection whatever the renderer, and
never a table's.

**Contrast: two bars.** Text needs 4.5:1 on what it sits on; what isn't text but must be seen
(control borders, the off-toggle outline, keyboard focus, the active tab's underline, the
selection ring) needs 3:1, as WCAG 1.4.3 and 1.4.11 ask. Fields, buttons, drop-downs, check
boxes and off toggles share one outline color per theme, the off label's gray (`#6B7079` in
Dark, `#8A9099` in Light, about 3:1 on the window); a hovered button's outline is a step
stronger. Purely decorative lines (separators, panel and popup hairlines, highlight swatch
edges) have no bar. `ThemeContrastTest` checks both themes' pairs with these bars, so a
color change that drops one below fails the build. The design system's Colors table checks
every pair at 4.5:1, so its notes for non-text colors say "against" a surface rather than
"on" it, which that check skips; the 3:1 check is the test's.

**No painted shadows; popups use the OS's.** Structure comes from hairlines: menus, popups and
menus and popups are edged by their `PopupMenu.borderColor` hairline. Tooltips stand out
more, since they appear over anything: their own surface, lighter than the menus in Dark
(#484B52) and white in Light, with a stronger edge (#7A808A, #8A909A) set as a line
`ToolTip.border`. FlatLaf's tooltip has an empty border and, in Dark, a fill darker than
the window, so it vanished over the table header; a line border's color is what FlatLaf
gives the native border on Windows 11. Popups are the one exception to
"no shadows": FlatLaf only rounds a popup's corners through the OS, and that path always comes
with the OS's own shadow, so both themes leave `Popup.dropShadowPainted` on. On Windows 11
(with FlatLaf's native library) and macOS a popup is a native window with 4px corners, the
hairline as its border, and the OS's soft shadow. On Windows 10 and Linux popups stay square,
and FlatLaf or the window manager adds its shadow.

**Tooltip timing.** A tooltip appears 300 ms after the mouse stops on a component (Swing
restarts the wait on every mouse move, so it feels longer than the number), the next one
along appears straight away within 250 ms of the last, and it stays up until the mouse leaves the component, clicks or
types. It never closes on a timer, so a long tooltip (the status bar's row counts or timezone
badge) can be read to the end. Swing's defaults are 750 ms, 500 ms and a 4 s timeout whatever
the length. `ClouseauApp.applyTooltipTimings` sets these once at startup on the shared
`ToolTipManager`, which isn't a UI default, so theme switches leave them alone.

**Corner radii.** FlatLaf's `arc` values are diameters. The design system's radius tokens
name what is drawn: tabs 5px (`TabbedPane.tabArc = 10`), fields, buttons and drop-downs 4px
(arc 8), menus 4px (the menu bar's highlight, `MenuBar.selectionArc = 8`; a popup's
highlighted item, `MenuItem.selectionArc = 8`, inset 4px from the popup's sides; popup corners,
`PopupMenu.borderCornerRadius = 4`, where the OS draws them), the selected row of a list,
tree or drop-down 4px (arc 8, from the menus; see Selected rows above), key badges 4px,
row-menu swatches 3px (the None swatch too), their hover fill 4px,
highlight-bar chips 2.5px and find marks 2px. Table rows are square.

### 6.9 Tab switching shortcuts (UC-15)

`TabShortcuts` is a `KeyEventDispatcher` registered with the `KeyboardFocusManager` by
each `MainFrame` (one per window, D-18), not a set of ordinary key bindings, because two
Swing behaviors would otherwise swallow the keys:

- `Ctrl+Tab` and `Ctrl+Shift+Tab` are default focus-traversal keys, consumed by the
  focus manager before any key binding runs (`JTable` also uses them to move focus).
- `JTable` binds `Ctrl+PageUp`/`Ctrl+PageDown` for horizontal scrolling, and a focused
  component's bindings are checked before window-level (`WHEN_IN_FOCUSED_WINDOW`) ones.

A dispatcher sees key events before both, so the shortcuts work wherever focus is. It
acts only while its own window is active, so dialogs keep their own keys, and it
consumes only the shortcuts it handles (a `Ctrl+digit` past the last tab is left alone).
Plain `Tab` and `Shift+Tab` still move focus. The index arithmetic is a static method,
unit-tested without a display.

### 6.10 Dropping files on the window (UC-1)

Swing delivers a drop to the deepest component under the cursor that has a drop target,
and every component with a `TransferHandler` has one: the log table, text fields and the
detail text area get one from their UI, and those reject a file list. So
`FileDropHandler.install` puts a handler on the frame (for empty areas such as the
welcome screen and tab strip) and wraps the existing handler of every component in the
window. It also wraps components added later, through one AWT container listener, which
covers new tabs and components rebuilt by a theme switch. A wrapped handler opens a
dropped file list and passes everything else (text drops, copy, paste, dragging out) to
the original. It hides the drop location, so a drop doesn't move the table's selection.
Dropped files open as `openFile(Path)` does for "Open with": auto-detected parser, one tab
per file, a picker for a zip with several logs. Folders are skipped, and files are opened
after the drop completes, so a dialog never holds up the drag source.

### 6.11 Plain-text view (UC-13)

- **Deciding:** The load worker first reads a sample with `LogSniffer.read` (core): up to
  50 lines or 64K characters, decoded as `LogReaders` decodes them, and flagged binary
  when more than 5% of the characters are control characters or U+FFFD.
  `LogSniffer.detect` is the open dialog's check as well, so the dialog and the tab agree.
  If the sample has a non-blank line and no parser (or not the chosen one) recognizes any
  of them, the worker skips indexing and `TabPanel` switches to the plain-text card. A
  binary sample asks first; declining closes the tab.
- **Storing:** `TextLines` (core) keeps each line's byte offset and length (12 bytes per
  line, in fixed 64K-line chunks that never move, so the EDT can read while the loader
  adds) and reads text back from disk. `line()` has a 4,000-line LRU cache for painting;
  `scan()` reads in 1 MiB blocks on its own channel, for Find. Lines come from
  `LineScanner.scanAllLines`, which unlike `scan` keeps blank lines so numbers match the
  file. A compressed log is unpacked to the tab's cache copy during the same pass, as in
  D-16, and isn't followed.
- **Following:** `FileFollower.follow(…, keepBlank = true)` feeds `TextLines.add`. With
  blank lines kept, `FileTail` skips the `\n` of a `\r\n` split across two reads, so it
  isn't counted as an empty line. On rotation the view reloads the file from the start,
  since its offsets point into the old content.
- **UI:** `PlainTextView` (ui) holds the banner (Create a Parser…, Follow), its own
  `FindBar` searching through `TextLines.scan` on a background thread, and a two-column
  table (line number, text) whose copy action copies only the text. The filter bar, the
  table's find bar and the highlight bar are hidden. **Create a Parser…** calls the hook
  `MainFrame` sets, which opens `ParserEditorDialog` with the samples. On save,
  `TabPanel.retryWithParsers` reloads with auto-detection if a parser now recognizes the
  sample, and otherwise updates the banner.

### 6.12 Dialog buttons

Two kinds of dialog, each with its own button row:

- **Dialogs with a body** (a form, a list, a preview: Settings, Open, SSH, the Parser
  Editor, the managers, the update notice) end with `DialogFooter`: a hairline in the
  border color across the top, extra controls (a check box, a list's actions) on the left,
  and the closing buttons on the right. The hairline marks where a large or scrolling body
  ends and its actions begin.
- **Message boxes** (`JOptionPane`: an icon, a sentence or two, and buttons, such as the
  Exit prompt or "Check for Updates…" answers) keep Swing's own button row, **without a
  hairline**. There is no body to separate from the buttons, and a line would make a
  quick question look like a form. IntelliJ's message dialogs and macOS alerts don't draw
  one either.

In both, the default button is on the right, with Cancel, No or Close before it. A dialog
with a footer binds Esc to its Cancel or Close through `DialogFooter.closeOnEscape`, which
closes an open right-click menu first: a window-wide Esc binding sees the key before the
menu does, so a plain one would close the whole dialog from a row's menu.
`ClouseauApp` sets `OptionPane.isYesLast`, which lays a message box's options out in
reverse, so **the default is listed first** in the options array and passed as the
initial value. Choose the default for what the user most likely wants next: a message box
that only informs (a development build can't check for updates) defaults to Close, with
the optional action (Open Releases Page) beside it. **Help → Check for Updates…** answers
every outcome this way, including an available update (Download · Close); only the daily
check uses the modeless notice.

**Help → About Clouseau** is a message box with three options, Licenses · Copy Details ·
Close. They are its own `JButton`s rather than strings, so Copy Details can copy `AppInfo`'s
lines (Clouseau and plugin API versions, Java, OS) and say so with a toast while the box
stays open; Close and Licenses close it by setting the pane's value.

The one exception: a confirmation that deletes, clears or overwrites something defaults to
**Cancel**, so a stray or habitual Enter never destroys anything. The action keeps its place
on the right (Cancel · Delete); only the default moves to Cancel. `ManagerDialogs.confirm` and
`confirmDelete` do this, so ask through them rather than building the option pane by hand
(`showConfirmDialog` defaults to Yes). The action's button says what it does: **Delete**,
**Clear**, **Replace** or **Forget**, never Yes or OK. A "Don't ask again" check box goes in
the message, after the question (deleting a note).

A confirmation's text is its question alone, or, when there's something to add (what else
it reaches, what stays as it is), the question in **bold**, read first, then each note on its
own line in `dimForeground`, read next (`ConfirmText`). A note is shown only when it applies:
"Rows colored by auto-highlights won't be affected." appears on Clear All, a color's Clear and
the find bar's None only when a rule colors rows they reach (D-29), and the plain question
stays plain. A note never repeats the question or names the button.

A message box holds a sentence, never a form. A small form (a file's time offset, a merged
file's timezone or parser) is a `PromptDialog`: a modal dialog with `DialogFooter`
(Cancel · OK, OK default, Esc cancels), whose problems show in place rather than in a box
after OK. The managers (plugins, plugin repositories, sessions, column layouts, themes)
share `ManagerDialogs`: a section title over the list, the list's actions on the footer's
left, Delete (asking first), a plain Close and a remembered size. Resizable windows set a
minimum size and remember their size with `AppPrefs.getWindowSize`/`setWindowSize`, by a
short key per window (`settings`, `notes`, `remote.browse`, `zip.picker`, the managers' ids).

### 6.13 Sidebar lists

A dialog's sidebar list (the Open dialog's Favorites, the SSH Connections dialog's saved
connections, the parser editor's parsers) follows the same rules, so they read as one design:

- **On the sidebar, not in a box.** The list, its scroll pane and viewport are not opaque;
  only the selected row is filled, with the theme's list selection and 4px corners across
  the row's full width: unlike a list in a box, nothing to inset it from (6.8, Selected rows;
  a list sets `ClouseauColors.SIDEBAR_LIST`, a tree is full width already). A section title
  (`SettingsDialog.sectionLabel`) or a filter field sits above it.
- **Never scrolls sideways.** The list tracks the viewport's width
  (`getScrollableTracksViewportWidth` returns true) and the scroll pane has
  `HORIZONTAL_SCROLLBAR_NEVER`. Text too long for its row ends in **…**: the renderer's
  labels get `wmin 0` in MigLayout so they shrink instead of pushing the row wider.
- **The secondary text gives way first.** A row has a primary text (a name, in the list's
  font, bold for a group such as a connection) and optional secondary text, dimmed
  (`ClouseauColors.dimForeground`): beside it (a connection's address) or on a second,
  11px line (a favorite's full path). When both share a line, the secondary column has the
  higher MigLayout `shrinkprio`, so it's cut to nothing before the name is cut. Something
  missing (a favorite whose folder is gone) is `mutedForeground`.
- **The full text in a tooltip,** since any row may be cut short.
- **A gutter for the row's tools.** Each tool takes a 24px hit area (`TOOL`) at the row's
  right edge, and **every row keeps that gutter free, hovered or not**, so text never runs
  under a tool and nothing shifts when the mouse moves. The tools are painted only on the
  row under the mouse; each has a tooltip, and pressing one acts at once and doesn't select
  the row. The trash can is always rightmost, with the other tool beside it:
  - **SSH saved connections:** a server or folder has **New Log** (add a log under it) and
    the trash can (forget the server, or every log in the folder); a log has **Duplicate**
    and the trash can (remove it). Icons are painted by `ToolIcons`.
  - **Parser editor:** your parsers have Duplicate and the trash can; built-in parsers have
    Duplicate only. **New Parser** and **Duplicate** (the selected parser) are on the footer's left (6.12),
    not in the form; the right-click menu has Duplicate, then Move Up, Move Down and Delete… on yours.
  - **Auto-Highlights:** Duplicate and the trash can, as on your parsers, with **New
    Auto-Highlight** and **Duplicate** on the footer's left; a row's check box (left edge)
    turns it on or off without selecting it.
  - **Favorites:** the trash can only.
  - **Plugin Manager, Installed:** the trash can, and on a plugin with an update (D-33) a
    green update arrow beside it. The arrow is the one tool **shown on every such row, not
    only under the mouse**, because it is also a status: it says an update is waiting before
    anyone hovers. It's `Clouseau.status.ok` (dimmed while an update runs), filled under the
    mouse; pressing it updates the plugin.
- **Tool colors light up on hover, selected or not.** The tool under the mouse must always
  look different from the idle ones:
  - *Unselected row:* idle tools are `dimForeground`, the hovered one `foreground`.
  - *Selected row:* the row's text is already the selection foreground, so `foreground`
    would barely differ from it. Idle tools are the selection foreground blended 60% with
    the selection background (dimmed toward the fill), and the hovered one is the full
    selection foreground.
  - *The trash can* under the mouse is the error color (`levelColor(ERROR)`) on any row.

  `ToolIcons.idleColor` and `ToolIcons.litColor` give these colors (pass `"List"` or
  `"Tree"` for the component's selection colors); every sidebar list uses them.
- **The same actions elsewhere.** A right-click menu offers the row's actions (Remove, Copy
  Path, Rename…), and Delete removes the selected row.
- **Empty:** a short italic hint in `mutedForeground` saying how to add the first entry.
- **Nothing selected:** the pane beside the list shows an empty state, as the detail pane
  does: what to do in `dimForeground`, then what you'll get in smaller `mutedForeground`
  text, centered. The parser editor opens this way (except from **Create a Parser…**,
  which opens on the new parser), so it never picks a parser for you. The Auto-Highlights
  dialog is the exception: it opens on the first auto-highlight (or the new one, from
  **New Auto-Highlight…**), since showing one changes nothing and its form explains the
  feature better than an empty state; it shows the empty state only when there are none.

A `JTree` sizes its rows from the renderer's preferred size and caches them, so a tree
(the SSH list) works the width out itself: the renderer's preferred width is the viewport's
width less the row's indent (`totalChildIndent` per level), and a resize of the viewport
drops the cached sizes (`BasicTreeUI.setLeftChildIndent` with its current value). A
`JList` (Favorites) gets this from tracking the viewport width alone.

### 6.14 Row menu

`RowMenu` builds the table's right-click menu each time it opens, for the selected
rows. Its contents and order are in the design system (Content fundamentals, "The row
menu"). It holds only what acts on those rows (D-25): actions on the whole tab (Reload
File or Reconnect, Clear Table…, All Notes…, Clear All Highlights…) are in the File and Edit
menus, and Clear All Highlights is also on the highlight bar. Show All Loggers sits in the
logger group with Hide Logger and Show Only Logger, as Show All Times does with the time
items: each group undoes what it filters. With one logger selected that is named after its
class, the group ends with Open "Class" in IDE (6.5, D-28), after Show All Loggers, its toast
over the rows' viewport.

The swatch row comes from `RowMenu.swatchRow(header, marked, pick)`, shared with the
find bar's Highlight popup so the two can't drift: a header label, then a
`RowMenu.Swatch` for None (`RowMenu.NONE`, −1) and slots 0–7, the one `markedSlot` returns
ringed in `ClouseauColors.highlightRing()` (`Clouseau.highlightRing`: white in Dark, the
text color in Light, where white vanishes on the pastels; `ThemeContrastTest` keeps it at
3:1 or more against every highlight and the menu). Each swatch is a 26×26 button around its 22×22 square, the 2px margin holding the
hover fill, with its color's name as a tooltip (`highlight.color.<slot>`,
`highlight.color.none`). The header and the first square start where the menu items start their text, so the row
lines up with them: `SwatchRow.alignToMenuText` takes it from a real item in the popup (its
inset, plus `MenuItem.minimumIconSize` for the icon column FlatLaf always keeps, plus the
icon-text gap), less the square's 2px margin. In the find bar's popup, which has no items,
the row keeps a compact 8px inset. The row itself is a `MenuElement`: Up and Down reach it as they
reach a menu item, and the `MenuSelectionManager` hands it Left, Right, Enter and Space,
which move along the row and apply the current swatch. The swatches aren't focusable, so
the keys never leave the menu. The current swatch (under the mouse, which also selects the
row in the menu, or reached with the keys) paints `MenuItem.selectionBackground` behind
itself, as a menu item does. Choosing None calls the same path Clear Highlight did
(`setHighlights(rows, null, null)`), without asking: the user just chose the rows. In the find bar it uncolors every match, as its Clear Highlight did, after
asking when that's 2 or more matches and `AppPrefs.isHighlightClearAllConfirm()` is on
(the count is of matches that have a highlight, not of all matches).

The Copy items call the same `SharedTabContext` actions as the Edit menu
(`copyMessage`, `copyRaw`, `copyEntry`) and show the same accelerators. **Edit → Clear
Table…** gets `Ctrl+Shift+K`, so it keeps a quick path after leaving the row menu.

### 6.15 Status bar

A tab's status bar (`TabStatusBar`) is read at a glance, so it stays quieter than the rows
above it: all its text is `dimForeground` at 11px. The timezone badge opens a popup, and
shows it the way the menu bar's items do, without a chevron: pointing at it paints a
rounded `MenuBar.hoverBackground` behind it and brightens its text to `foreground`. A
short hairline in `separatorColor`, as tall as the text, separates the badge from the row
counts.

### 6.16 Busy bar over the rows

A text filter or a Find on a big file can take seconds, and the status bar's "filtering n%"
and the find counter's "Searching n%" are easy to miss. So the rows show it too
(`BusyIndicator`, a `JLayer` over the table's scroll pane, and over the plain-text view's):

- A 3px bar along the top of the rows, under the column headers, fills from left to right
  with the run's percentage, in `progressForeground` over a `progressBackground` track (the
  loading bar's colors). With a filter and a Find running together, it follows the filter.
- The rows are faded, for a filter and a Find alike: the table's background is painted over
  them at 75% opacity. The bar alone was too easy to miss, and a fade is seen wherever the eye is.
- Both appear only once the run has gone on for 250 ms, so quick filters don't flicker.
- It only paints. The rows can still be scrolled, selected and read.

It is fed by the progress the model already reports: `LogTableModel`'s filter progress, and
its find progress (`setFindProgressListener`: 0 when a find starts, -1 when it ends or is
cancelled, `clear()` included, so the bar never outlives its find). `PlainTextView` feeds its
own from its line scan.

### 6.17 Sortable tables

**Rule:** every table whose rows sort by a header click goes round the same three steps:

1. The first click on a column's header sorts by it **ascending**.
2. The second click sorts it **descending**.
3. The third click **clears the sort**: the rows go back to the table's own order (file
   order in the log table, the repository's order in plugin search, archive order in the
   zip picker), and the header's arrow goes away.

A click on another column starts that one at ascending. A table sorts by one column at a
time. A column that doesn't sort ignores the click.

`SortCycle.next` is the rule, and every sorter uses it: `SortCycle.TableSorter` (Swing's
`TableRowSorter` with its header click replaced; plugin search, zip picker) and
`LogRowSorter`. A new sortable table uses `SortCycle.TableSorter`, never a bare
`TableRowSorter`, whose clicks only flip between ascending and descending, so there's no
way back to unsorted. A table that remembers its sort (plugin search, `plugins.browse.sort`)
forgets it when it's cleared.

## 7. Persistence

All state lives in a single **data folder** resolved by `AppDirs`:

1. `-Dclouseau.data.dir=<path>`, if set (the macOS and Linux packages set `~/.clouseau`).
2. Otherwise, in the Windows image, `<install>/data/` if that folder exists (portable),
   else `~/.clouseau` (D-31).
3. Otherwise (development), `./data/` in the working directory.

Settings → Data Folder shows the folder in use, read-only, with Open Folder; in the Windows
image a hint says how to switch.

| File | Contents |
|---|---|
| `settings.json` | Preferences (`AppPrefs`) |
| `parsers.json` | User-defined parsers |
| `highlight-rules.json` | Highlight rules (D-29, `HighlightRuleStore`): `{"version": 1, "rules": [{"enabled", "in" (any, message, logger, thread, field), "field", "text", "matchCase", "regex", "minLevel", "color"}]}`, in order. A file that can't be read is moved to `highlight-rules.json.bad`. |
| `plugins/` | Installed plugin JARs |
| `keystore.p12`, `machine-id` | Key material for encrypted credentials (`CredentialStore`, AES-256-GCM) |
| `themes/` | User-installed FlatLaf themes (`ThemeManager`). A theme sets level colors with `Clouseau.level.<LEVEL>` keys (for example `Clouseau.level.ERROR`) and highlighter colors with `Clouseau.syntax.<role>` keys (for example `Clouseau.syntax.keyword`); missing keys fall back to built-in defaults. |
| `settings.json` → `ssh.connections` | Saved SSH connections (D-24): each a sign-in (`name`, `host`, `port`, `user`, `authType`, encrypted `password` / `keyPassphrase`, `keyFilePath`) with its `logs` (`remotePath`, `parserName`). `ssh.favorites` and `ssh.hostNames` are the earlier format, read once to convert and then left alone. |
| `settings.json` → `update.*` | The new-version check (D-23): `update.check` (on/off), `update.skipped` (a version the user skipped), `update.last.check` (epoch milliseconds). |
| `settings.json` → `plugins.browse.sort` | The plugin search results' sort, `column:order` (`artifact`, `adds`, `version`, `installed`, `date` or `size`; `ascending` or `descending`); missing when unsorted. |
| `settings.json` → `plugins.browse.widths` | The plugin search results' column widths after the user last dragged one, `column:width,…` by the same column names; a column it doesn't name keeps its usual width. |
| `settings.json` → `plugins.browse.repository` | The repository Browse showed last, by name. Missing (or naming one since deleted or renamed), Browse opens on the Nexus repository added last, else Maven Central. A repository just added in Manage… is selected and saved here. |
| `settings.json` → `plugins.origins` | Where each plugin Browse installed came from, by artifact name: `{"repository": "<name in Browse>", "groupId": "…"}` (D-33). |
| `settings.json` → `plugins.update.notified` | The newest version of each plugin the plugin-update notice has named, by artifact name (D-33). |
| `session.json` | The last session (D-19, written by `SessionManager`): windows, tabs, and each tab's sources, layout and filters. Never passwords. |
| `sessions/` | Named sessions (D-19), one `<name>.json` each, in the `session.json` format. |
| `<logfile>.clouseau` | **Next to the log, not in the data folder.** Annotations for that file. |
| `annotations/` | Annotations for logs whose own folder is read-only, named after a hash of the log's path (D-9). |
| `cache/` | Decompressed copies of the compressed logs open in tabs (D-16), named `<hash of path and entry>-<unique>.log`. Not persistent: a copy is deleted when its tab closes, and the folder is emptied at startup (by the running instance only) and at exit. |

**Rules:**

1. Any new persistent file goes in the data folder, never in the user's home directory or
   the working directory.
2. Passwords and tokens are stored only through `CredentialStore`, never in plain text. With
   no key (a keystore that can't be made) a password isn't saved at all. A keystore this
   computer and account can't open (a portable folder moved, D-31) is moved to
   `keystore.p12.bad` and a new one made; passwords saved with the old one read as not saved
   (`null`), so the user enters them again.
3. File formats that leave the machine (annotations, review bundles) are **interchange
   formats**: other people's Clouseau versions read them, so keep them backward compatible.
4. **Upgrades never lose data.** A file a version can't read is kept, not overwritten: an
   unreadable `session.json`, `highlight-rules.json` or `settings.json` is moved to
   `<name>.bad` when it's loaded, and the Parser Editor copies a `parsers.json` it couldn't
   fully read to `parsers.json.bad` before saving over it. Unknown fields are ignored on read
   and, in `settings.json`, kept on write. A value of the wrong type reads as missing.
   `settings.json` and `parsers.json` are written through a temporary file moved into place
   (`JsonFiles`), and read as UTF-8 with a leading BOM skipped.
5. **Formats without a version field** (`settings.json`, `parsers.json`) are changed only
   compatibly: `settings.json` is flat keys, so a new setting is a new key, and a key whose
   meaning changes gets a new name (as `ssh.connections` replaced `ssh.favorites`).
   `parsers.json` is an array of parser objects; a format that can't be one would be a JSON
   object with a `version` field, which this version treats as unreadable and keeps.

### 7.1 Interchange formats

**Annotations sidecar** (`<log>.clouseau`, `annotations.json` in a bundle). UTF-8
JSON, written by `AnnotationStore`:

```json
{
  "version": 2,
  "annotations": [
    { "lineHash": "3f2a…16 hex", "line": 42, "logTimestamp": "…", "logPreview": "…",
      "note": "…", "author": "…", "createdAt": "…" }
  ],
  "highlights": [ { "lineHash": "…", "line": 57, "color": 3 } ]
}
```

`line` is the 1-based entry number and may be missing (version 1 sidecars); `lineHash`
is required (D-9). `highlights` is omitted when there are none; `color` is a palette slot
0–7 (D-15). Orphans are written like attached ones.

**Review bundle** (`*.zip`, D-10). A zip (entry names in UTF-8) with, at its root:

| Entry | Contents |
|---|---|
| `manifest.json` | UTF-8 JSON, below. Written first. |
| the log | The log's bytes as they were stored, under the name in `log` (normally the original file name; `log-<name>` if that name is `manifest.json` or `annotations.json`). A `.gz` stays a `.gz`. |
| `annotations.json` | The sidecar format above: every note and highlight of the tab, orphans included. |

```json
{
  "format": "clouseau-review-bundle",
  "formatVersion": 1,
  "clouseauVersion": "0.1.1",
  "originalFileName": "app.log.gz",
  "log": "app.log.gz",
  "annotations": "annotations.json",
  "exportedAt": "2026-11-04T09:30:00.123Z"
}
```

Reading rules (`ReviewBundle.read`): a zip is a bundle only if `manifest.json` exists,
parses, has `format` equal to `clouseau-review-bundle`, and the entry named by `log`
(else `originalFileName`) exists. Anything else is an ordinary zip. Unknown fields are
ignored, `annotations` defaults to `annotations.json`, and a newer `formatVersion` is
opened anyway (with a log warning), so new fields must stay optional. A later version
can add entries but must keep these meanings.

**Version 2** (D-17) bundles a merged view: a `sources` list gives each log's entry, its
annotations entry, original name, parser, timezone and offset, and the version 1 fields
describe the first log, so an older Clouseau opens the bundle as that log with its notes.
A bundle of one log is still written as version 1. If a source names an entry the zip
doesn't hold, the bundle opens as its first log only.

## 8. Packaging

Clouseau builds with Gradle 8.14.4 (Kotlin DSL) on Java 21 (see D-12). The `org.beryx.runtime` plugin
produces a jpackage image with a bundled JRE, published as a **portable zip**. The default
heap is `-Xmx2g`. Icons and the splash image are pre-rendered at build time, so the
runtime needs no SVG library.

**Licenses.** `THIRD-PARTY-NOTICES.txt` (in `clouseau-ui`'s resources, under `legal/`)
lists every library and font the app ships, by Maven coordinates, with its license,
copyright and website, followed by the full text of each license; the JRE's own notices
stay in the runtime's `legal` folder. The build copies the root `LICENSE` beside it as
`LICENSE.txt`, so both are in the jar for Help → About → Licenses (`LicensesDialog`) and in
the Edge jar. The dialog shows one tab per license family (Clouseau, then Apache 2.0, MIT, …,
most components first), each listing its components and then the license text or texts.
`LicenseNotices` splits the file by its layout, so keep it when editing: a component entry is
`Name (group:module, …)` at the margin, then indented lines `License name — copyright`, the
website, and any notes; each license text sits under a header between two 80-character `=`
rules, whose first line starts with the license name (`MIT License — SLF4J`). A component and a
text share a tab when `LicenseNotices.family` maps their license names to the same label; a new
family gets a tab named after its license. `LicensesDialogTest` fails if a module or a license
text doesn't reach a tab. If the file can't be split, the dialog shows it as one text. `stageLegal` puts both in a `legal` folder that jpackage adds with
`--app-content` (next to `Clouseau.exe` on Windows, `lib/legal` on Linux,
`Clouseau.app/Contents/legal` on macOS), before macOS signs the app, so the files don't
break its signature. `checkThirdPartyNotices`, part of `check`, fails the build when a
module on the runtime classpath isn't listed: adding or replacing a dependency means adding
its entry (and its license text, if it's a new license).

The native installers (`jpackage` task: exe, dmg, deb; local builds only for now) pass
`--file-associations packaging/file-associations/log.properties`, registering `.log`
only: `.gz` and `.zip` are general archives, and the Windows installer would make
Clouseau their default program. The OS starts Clouseau with the file as an argument, and
`SingleInstanceManager` forwards it to a running window. macOS instead sends an
open-files event, which `ClouseauApp` handles with `Desktop.setOpenFileHandler`.

## 9. Decisions

Short records of choices that shape the design. Status is **Adopted** (in the code),
**Accepted** (agreed, not built yet), **Proposed** (written up, waiting for review), or
**Superseded**.

### D-1 · Swing with FlatLaf · Adopted

A desktop UI that needs no server and runs anywhere Java does. FlatLaf, MigLayout, and
RSyntaxTextArea give it a modern look. JavaFX and web UIs were rejected: JavaFX adds a
second toolkit to bundle, and a web UI implies a server (a non-goal).

### D-2 · PF4J for plugins · Adopted

PF4J provides plugin isolation, `@Extension` discovery, and runtime reloading. Plugins
compile only against `clouseau-api`.

### D-3 · Sources push lines · Adopted

`LogSource` hands lines to a consumer instead of being polled through a file abstraction
like the Apache Commons VFS layer in OtrosLogViewer. Each source picks its own streaming
model, such as a real server-side `tail -F` over sshj for SSH. This avoids polling and the
unmaintained JSch dependency. Local follow is woken by the OS when the file changes, with a
slow read as a backstop for file systems that send no notifications (section 6.3).

### D-4 · Parsers as data · Adopted

Regex-based parsers are JSON configuration, not code, so users can add formats without
writing a plugin (section 5.1).

### D-5 · Annotations in a sidecar file · Adopted

Annotations are stored as JSON next to the log, never inside it. The original log is never
modified.

### D-6 · Collaboration through files, not a server · Adopted

Sharing findings means sending files (the log plus annotations). There is no account,
sync, or backend. See the non-goals in the use cases.

### D-7 · The entry limit applies to live sessions only · Adopted

The per-tab entry limit protects long follow sessions (UC-6). Opening a static file must
never drop lines (UC-1). Static loads are never trimmed, and neither is a followed file
on an indexed tab (D-16). Live entries held in memory are, down to the larger of the
limit and the static load's size (section 6.3). A file whose index fills the heap stops
loading with a warning (section 6.2).

### D-8 · Static files are indexed, not held in memory · Adopted

To have no size ceiling, a static file is read once to build a compact index (byte offset,
timestamp, level, and logger per entry). Text is read from disk on demand for visible
rows, the detail panel, and text filters. Compressed files are first decompressed to
a temporary file in the data folder. A followed local file extends its index. SSH and
plugin sources keep the in-memory model with its limit. A file that still can't be fully
loaded (its index fills the heap, or its unpacked copy fills the disk) produces a clear
warning (UC-1). The detailed design is D-16.

### D-9 · Annotations anchored by line number and content · Adopted

Each annotation stores both its line number and its line's content hash. On load, it
attaches to the line at that number if the hash matches there; otherwise it falls back to
the nearest line with a matching hash. This keeps each annotation on its own line among
identical lines (UC-7). Old sidecars without line numbers keep working through the
fallback.

If the log's folder is not writable, the sidecar goes in `<data>/annotations/`, named
after a hash of the log's absolute path.

The "line number" is the entry number: blank lines are skipped when reading, so they
aren't counted. (The # column and the detail pane show the file's own line number instead:
`EntryIndex` records where blank lines were skipped, and `lineNumber(row)` adds those
before the row. What the first column shows follows the tab, `LogTableModel.Numbering`:
file lines on a file, the merged timeline's position in a merged view (with `file:line` in
Source), entries received on a live source.) It is stable for an unchanged file, which is all the anchor needs. When
lines are inserted above a group of identical lines, a note can move to a different one
of them; the content still matches, so this is accepted. Details in section 6.6.

### D-10 · Review bundle · Adopted

`File → Export for review…` (UC-8) writes one `.zip` containing:

```
manifest.json          format version, Clouseau version, original file name, export date
<original file name>   the log, byte-for-byte (still .gz if it was)
annotations.json       the annotations and highlights, same format as the sidecar
```

When opening a `.zip`, Clouseau checks for `manifest.json`. If it's there, the file is a
bundle: it opens the log and loads its annotations. Otherwise it's an ordinary compressed
log (UC-2). The format is an interchange format (section 7, rule 3); section 7.1 has the
details. `ReviewBundle` (core) writes and reads it; `ReviewExporter` (ui) is the menu
action.

- **A bundle is recognized by its manifest's `format`, not just by `manifest.json`.**
  Other zips have a `manifest.json` too (browser extensions, for one), and those must
  still open as logs.
- **The reviewer's notes are saved next to the bundle, not in it.** The log is a zip
  entry, so its sidecar is the zip-entry one, `<bundle>.zip!<log>.clouseau` (section
  6.2, step 0). Until that file exists the store starts from the bundle's
  `annotations.json`; the first change writes the whole store, bundled notes included,
  and from then on the sidecar is what loads (so deleting a bundled note sticks). The
  bundle stays exactly as received, so it can be compared with or re-sent, and the
  reviewer passes their notes on by exporting again, which bundles the same log with
  everything in the store. Rejected: rewriting `annotations.json` inside the bundle
  (rewrites a possibly large zip on every keystroke-sized change and modifies a file the
  user received), and saving only in the data folder (the notes would not travel with the
  bundle's folder).
- **The log is copied as stored.** A `.gz` goes in as a `.gz` (stored, not deflated
  again); a log opened from an ordinary zip goes in as that entry's bytes, under its file
  name. Reading a bundle's `.gz` uses the compressed-file path (`LogReaders` unpacks a
  `.gz` zip entry, `LogCache` holds the copy), like any other zipped log.

### D-11 · Aggregator sources are plugins · Adopted

Readers for Loki, CloudWatch, and similar services are welcome, but only as plugins.
Plugins provide them through `LogSourceProvider` (D-14).

### D-12 · Java 21 · Adopted

The whole project, including `clouseau-api`, targets Java 21, and the release zips bundle
a Java 21 runtime. Plugin authors and contributors need JDK 21 or later.

Java 21 replaced Java 17 for a longer support window on the bundled runtime and access to
newer language features. Java 25 was benchmarked and rejected (7-run medians, 1M-line
log):

| Config | Main window | Load 1M lines | Heap |
|---|---|---|---|
| Java 17 | 3.03 s | 5.63 s | 118 MB |
| Java 25, defaults | 3.05 s | 5.68 s | 119 MB |
| Java 25 + compact object headers | 3.07 s | 5.68 s | 115 MB |
| Java 25 + AOT cache | 2.65 s | 4.95 s | 118 MB |

Java 25 alone made no difference. Compact headers saved only about 3% of heap, because
memory is mostly line text. The AOT cache saved about 12%, but it adds roughly 61 MB per
platform, is tied to the exact JVM build and paths, and was measured before Batik was
removed from startup (which already cut much of the class loading it speeds up). Gradle
8.14, the build's version, also can't run on JDK 25 (Gradle 9.1 and later can).

Revisit when Java 21 nears the end of its free updates, or if a Java 25 feature becomes
compelling. Re-measure first.

### D-13 · A tab shows one or more sources · Adopted

To support merged views (UC-12), a tab holds a list of **sources** instead of one file.
Each source has its own file (or zip entry), parser, source timezone, time offset, tail
worker, and `AnnotationStore`. A single-file tab is just a tab with one source.
Built as D-17 describes. A single-file tab shares the per-file loading and following
classes with a merged view's files rather than going through the merge itself (D-17,
question 4).

- **Entry origin:** The table model records which source each entry came from, so the
  Source column, annotations, and export can find it. This lives in the UI/core model,
  not in `LogEntry`, so `clouseau-api` and plugins are unaffected.
- **Merging:** Each source is read into groups of an entry plus its continuation lines.
  The groups are merged by timestamp (a k-way merge), keeping each source's order for
  equal timestamps.
- **Live entries:** Followed sources can deliver entries older than the newest row from
  another source, so live entries are inserted at their timestamp position, not
  appended. The view keeps scrolling to the bottom only if the user is already there.
- **Columns:** The standard `LogEntry` fields always line up. Custom columns are the
  union of every source's `customFields()`, matched by name.
- **Time offset:** Applied after the source timezone, to the timestamp used for sorting
  and display. `rawLine` is never changed, so the detail panel shows what the file
  actually says. Changing an offset re-sorts that source's entries into place.
- **Review bundles:** A bundle exported from a merged view (D-10) contains every source
  file and its annotations, and the manifest lists each file with its parser, source
  timezone, and time offset, so the view opens the same way on the other end.
- **Scale:** A merged view multiplies the data in one tab, so it relies on D-7 and D-8
  even more than a single file does.

The detailed design is D-17.

### D-14 · Plugin sources declare their settings; no plugin filters · Adopted

A `LogSource` needs settings for each connection (a URL, a query, a token), but PF4J
creates one instance of each extension, with no arguments. So the extension point is a
factory, `LogSourceProvider`, and the source itself stays a plain interface.

- **Settings are declared, not drawn.** A provider lists `SourceSetting`s, and Clouseau
  draws one generic form for all providers. This keeps Swing out of `clouseau-api`
  (section 3, rule 3), makes every source look and behave the same, and lets Clouseau
  own validation and credential storage. Rejected: a single location string such as
  `loki://…` (awkward for several values and secrets, and each plugin invents a syntax),
  and letting plugins show their own dialog (puts Swing in the API).
- **`LogFilter` was removed from `clouseau-api`.** It was never discoverable, so no
  plugin could have used it, and no use case asks for plugin filters. It can come back
  with a use case behind it.
- **SSH stays special.** Its dialog has auth modes, key files and saved connections, so
  it keeps its own form, but it streams through the same `TabPanel.loadSource` path.
  `SshLogSource` lives in `clouseau-core`.

### D-15 · Highlights are saved with annotations · Adopted

Row highlights are part of an investigation, like notes, so they're saved in the same
sidecar and anchored the same way (D-9). They come back when the file is reopened and go
into a review bundle (D-10) with the notes. Rejected: keeping them in memory only (lost
on close), and saving them only in the data folder (private, so they can't be shared).

A highlight stores its palette slot, not an RGB value: themes define the palette, so a
colleague with another theme sees the same slots in their own colors. A live theme switch
repaints highlighted rows in the new palette (6.8.1).

### D-16 · How static files are indexed · Adopted

The design for D-8, written to close G-5 (now closed). Accepted on 2026-11-04 with the
recommended answer to each question at the end, and built in the six steps below. Every
static file is indexed, compressed ones through a decompressed copy, and a followed
local file extends its index.

**Measured after step 2** (a 1M-line, 125 MB log in the sample format; heap after a full
GC, whole app): 478 MB without the index, **81 MB with it**.

**Measured after step 3** (the same log, about 1M lines, on a `TabPanel` off-screen): load
2 s, heap after GC 47 MB. A level filter took 31 ms. A text filter took 1.6 s, and so did
Find over every visible row; both showed progress, and the EDT never waited more than
9 ms.

**Measured after step 4** (a 1M-line `.gz`, 8 MB packed and 89 MB unpacked, on a
`TabPanel` off-screen): load 2.5 s, heap after GC 49 MB, EDT never waited more than
3 ms. Closing the tab deleted the copy.

**Why.** A loaded entry costs about 120 bytes of heap per line today (the D-12 benchmark:
118 MB for 1M lines), so the default 2 GB heap stops somewhere under 17M lines. That is a
few GB of log. An index keeps a few fixed-size numbers per entry and reads text from disk
only when it's needed.

**Scope.** Local static files and what follows them (UC-1, UC-2, UC-6 on a local file).
SSH and plugin sources keep the in-memory model and its entry limit (D-7).

**Pieces** (all in `clouseau-core` unless noted):

- **`LineScanner`** reads the file as **bytes**, not characters, and reports each line's
  byte offset and length. Lines end at `\n`, `\r\n` or a lone `\r`, exactly as
  `BufferedReader.readLine` splits them, so entry numbers match the in-memory loader;
  neither byte occurs inside a multi-byte UTF-8 character. It skips a leading BOM (the
  offsets still count it, so they are true file positions) and skips blank lines, as
  `LogFileReader` does. A `BufferedReader` can't be used, because it hides byte
  positions.
- **`EntryIndex`** holds one row per entry, in file order, as columns of primitives:

  | Column | Type | Bytes |
  |---|---|---|
  | offset | `long` | 8 |
  | length | `int` | 4 |
  | timestamp (epoch millis, `Long.MIN_VALUE` if none) | `long` | 8 |
  | level (`UNKNOWN` marks a continuation line) | `byte` | 1 |
  | logger id | `int` | 4 |
  | thread id | `int` | 4 |

  That's 29 bytes per entry, about a quarter of today's cost. Loggers and threads are
  stored once each in a dictionary, with ids in the columns. Custom fields are stored the
  same way, one id column per field the parser declares, up to 1,000 distinct values
  per field. A field with more values stops being indexed: the Fields filter doesn't
  offer it, and filtering on it reads text (as the text filter does below).
  Columns are kept in chunks of 1M rows, so no single array becomes huge and appending
  is cheap.
- **`IndexedEntries`** turns an index row back into a `LogEntry`: a positioned read of
  `length` bytes at `offset` (a `FileChannel` held open for the tab), UTF-8 decoding with
  malformed input replaced, then `LineParser` on the line. A cache of the last 10,000
  entries covers scrolling, the detail panel and the renderers, which ask for the same
  rows many times; it is used on the EDT only. `scan` reads a range of rows in order, in
  1 MB sequential reads, for the filter and find executors. It reads through an
  `AsynchronousFileChannel`, also held open: the executors are cancelled by interrupts,
  and interrupting a thread inside `FileChannel.read` closes that channel, but
  interrupting one that waits for an asynchronous read doesn't. (Opening a channel per
  scan, as step 3 did, can't work after a rename, which leaves the old file without its
  name.) Rows are kept in segments, one per file the followed path has named, each with
  its own pair of channels (see Rotation).
- **`LogTableModel`** (ui) holds an optional `IndexedEntries` (read through `EntryRows`
  since D-17 step 2) in front of its in-memory
  list: ordinals below the indexed count are read through it. Followed lines are added
  to the index (`appendFollowed`); the list after it stays empty on an indexed tab, which
  is never trimmed. Rows
  stay a sorted list of ordinals, and an ordinal is still the entry's position in the
  file. (The design first called for an `EntryStore` interface with two
  implementations; one optional prefix turned out simpler, with the same effect.)
- **Threads.** The load worker appends to the `EntryIndex` and publishes each entry, and
  after it the tail worker does (one at a time: each holds the tab's tail lock); the
  model, the filter executor and Find only read rows they have been handed through
  `publish`. A new segment is published the same way (a volatile list, replaced) before
  the first row in it. Columns are published safely (each column's chunk list is a volatile field
  that's replaced, never changed in place, when it grows). Dictionaries do the same with
  their value array and use a `ConcurrentHashMap` for lookups; a field that overflows is
  marked with a volatile flag rather than removed, so a reader never sees half of it.
- **Level `null`.** A plugin parser may give no level. The index stores that apart from
  `UNKNOWN`, so filters treat it the same way on the index as on the entry (it always
  shows).

**Loading.** One pass: `LineScanner` → `LineParser` → `EntryIndex`. The parsed
`LogEntry` is dropped after its columns are written. The table shows rows as chunks
finish, as it does now. Logger names reach `FilterBar` as they are first seen. If the
sidecar has annotations, the pass hashes each line and anchors them exactly as now
(section 6.6). Entry numbers don't change, so annotations, highlights and the sidecar
format (D-9, D-15) carry over unchanged. The `MemoryGuard` stop stays as a safety net
for the index itself.

**Compressed files.** A `.gz`, or a file inside a `.zip`, is decompressed during the same
pass to `<data>/cache/<hash of path and entry>-<unique>.log` (`LogCache`), and the index
points into that copy. The unique part keeps two tabs on the same log from sharing one.
`LogReaders.openBytes` gives the decompressed bytes as stored (the BOM is left for
`LineScanner`, so offsets match the copy), and `CopyingInputStream` writes every block to
the copy, unbuffered, before `LineScanner` sees it, so a row can be read back as soon as
it's indexed.

- **Free space.** Before starting, Clouseau checks the free space against the
  uncompressed size plus 256 MB when the size is known (`LogReaders.uncompressedSize`: a
  zip entry records it; a `.gz` keeps it only modulo 4 GiB, so it's never trusted). If
  there isn't room, the file is loaded into memory as before D-16.
- **Disk full mid-way.** `CopyingInputStream` ends the stream at the last block it
  wrote instead of throwing, so the index holds exactly what the copy holds. The tab
  stops with a partial-load warning that names the cache folder, and the status bar
  says "partly loaded (disk full)".
- **Cleanup.** The copy is deleted when the tab closes or reloads. The load worker may
  still be writing it then; Java opens files with delete sharing on Windows, so the
  delete succeeds and the file goes when the last handle closes. The running instance
  empties `cache/` at startup (a second launch, which only forwards its files, never
  does) and from a shutdown hook at exit, since the window closes with `EXIT_ON_CLOSE`.
- Compressed files are still never followed.

**Filtering.** `FilterBar` produces an `EntryFilter` (core): a `Predicate<LogEntry>` with
two more methods, so one object carries both parts:

- `testIndex(index, row)`, the **index filter** over the columns (level, logger, indexed
  fields, time range). It needs no I/O. It must never reject a row `test` would keep.
- `needsText(index)`: true when there is message text, or an excluded value on a field
  with too many values to index. Then the filter executor reads only the rows
  `testIndex` passed, in file order, in large sequential reads (`IndexedEntries.scan`
  with a row predicate), and gives each to `test`. It reports progress to the status bar
  and the busy bar over the rows (6.16), and is cancelled by the next filter change.

`CombinedFilter` is the filter bar's implementation; `CombinedFilterTest` checks that the
index and the entry decide alike. A plain lambda is also an `EntryFilter` whose rows are
all read, which the tests use. Time ranges are compared in whole milliseconds on both
paths, since that's what the index keeps.

If the load is still running, rows indexed during a text run are filtered by another
run rather than read on the EDT (only up to 2,000 are caught up on the EDT).

Find (`Ctrl+F`) runs on its own executor with the same scan. It reads the visible rows,
and the continuation lines that follow them (from the index's level and timestamp
columns), in one ordered pass: a continuation line that matches marks the visible
entries it belongs to. It returns ordinals; `TabPanel` maps them to model rows and
orders them by the view.

The generation counter and cancellation in section 6.1 are unchanged.

**Sorting.** Only # and Timestamp sort, either way; a third click goes back to file order (section 6.17). `LogRowSorter` (ui) replaces Swing's
`TableRowSorter`, which compared cell values on the EDT and so read the whole file (and,
in a merged view, froze the window for as long). It never reads an entry: # ascending is
the model's order and descending its reverse, with no arrays. For Timestamp, the rows'
times are taken from the index (`EntryRows.timestamp`, offsets included; entries held in
memory are copied on the EDT, at most the entry limit) and checked on one shared daemon
thread, `clouseau-sort`. In order (always in a merged view) the result is the same as #;
otherwise a stable natural merge sort of the row numbers gives the order, and the table shows
# order until it arrives. A continuation line takes the time of the row above, so it stays
under its entry. Followed rows that come at or after the latest time are placed on the EDT
without a sort; others start one. Trimmed rows are dropped from the order on the EDT.
`LogTableModel.rowsVersion()` tells a repaint ("all rows changed" with the same rows) from
a real change, so a highlight or timezone change keeps the order, and a background result
for rows that have since changed is dropped.

**Continuation lines.** They are rows with level `UNKNOWN`, as today. The detail panel and
find read the rows that follow an entry until the next row with a timestamp.

**Following.** `FileFollower` reports every line it reads with its byte offset and
length, split by `LineScanner` as in the first pass, so appended lines extend the index
the same way the first pass does (section 6.3). Following resumes where the first pass
ended. Followed rows are never trimmed: the D-7 entry limit was there to protect the
heap, and with an index an entry costs too little for that to matter.

**Rotation.** Index rows point into the file, so what happens to older rows depends on
how the file was rotated. `FileFollower` reports which it saw (section 6.3);
`IndexedEntries.rotated` starts a new segment for the rows that follow, on the file the
path names now, and checks its own channel to decide whether older text was lost:

- **Renamed** (logrotate's default, log4j/logback rolling): the tab keeps its open
  channels on the old file, so older rows stay readable. On Windows this needs the
  channels opened with delete sharing, or the writer can't rename the file.
  `FileChannel.open`, `Files.newByteChannel` and `AsynchronousFileChannel.open` share
  delete by default; `RandomAccessFile` doesn't, so it must not be used. Lines written to
  the old file before the rename are read before the new file. The new file is followed
  as new rows.
- **Truncated in place** (copytruncate): the old text is gone. Older rows keep what the
  index holds (time, level, logger, thread, indexed fields). The message reads "Text no
  longer in the file (rotated)", and the status bar says the file was rotated. The rows
  are kept, so annotations and highlights on them aren't lost (question 4).

**Size ceiling after this.** About 29 bytes of heap per entry plus dictionaries: about
70M entries in the default 2 GB heap, roughly 10 to 15 GB of typical log. Open question 1
removes that ceiling too.

**Order of work** (each step ships and is tested on its own):

1. ✅ `LineScanner` and `EntryIndex`, with tests against the current reader on the sample
   logs (same entries, same entry numbers).
2. ✅ `IndexedEntries` behind `LogTableModel`, at first behind a system property.
3. ✅ The two-part filter, and the text scan with progress (Find included). Plain static
   files are indexed by default; the property is gone. Until step 5, followed lines on an
   indexed tab were held in memory and trimmed to the entry limit.
4. ✅ Compressed files through `cache/`.
5. ✅ Follow and rotation on the index, with tests for appends, renaming and
   copytruncate (`FollowIndexTest`).
6. ✅ Update UC-1, close G-5, mark D-8 and D-16 Adopted.

**Questions settled at review** (each took the recommendation):

1. **Heap or memory-mapped columns?** In the heap is simpler and enough for about 70M
   entries. Writing the columns to a file in `cache/` and memory-mapping them removes
   the ceiling, costs about 29 bytes of disk per entry, and needs cleanup like the
   decompressed copies. *Recommendation:* heap first, with columns behind a small
   interface so mapping can be added later without touching anything else.
2. **Index every static file, or only big ones?** One path for every file is simpler to
   test. But a text filter on a small file becomes a file scan instead of a list scan
   (fast while the OS caches the file, slower than today on a network drive).
   *Recommendation:* index every static file, and measure the text filter on the 1M-line
   benchmark before step 3 ships.
3. **Keep the index between runs?** Reopening a big file would be instant. But it needs
   an invalidation rule (size, modified time, a hash of the first and last 64 KB) and
   disk space. *Recommendation:* not now. The first pass is needed anyway to anchor
   annotations.
4. **Rows lost to copytruncate:** show them with the placeholder text as above, or drop
   them from the tab? *Recommendation:* keep them, so annotations and highlights on them
   aren't lost.

### D-17 · How merged views work · Adopted

The design for D-13 and UC-12. Accepted on 2026-11-04 with the recommended answer to
each question at the end, and built in the eight steps below (all done on 2026-11-04).
What was built differently is noted in each step. Nothing is left: G-10 (a parser per
file, step 6) and G-11 (single-file tabs, question 4) were closed afterwards.

**Scope.** A merged view combines **local files**: plain files, `.gz` files and zip
entries, each indexed as in D-16. SSH and plugin sources stay one per tab. Merging them
would mean merging in-memory entries with an entry limit, a second path that's worth
building only when someone asks for it. A file that falls back to in-memory loading
(no room for its unpacked copy) can still be part of a merge, through the same
interface as an indexed one (see *Rows*).

**Sources.** A tab holds a list of `MergeSource`s (ui). Each has its path (and zip
entry), parser (chosen, or detected from its own sample), source timezone, time offset,
`IndexedEntries`, `AnnotationStore`, cache copy, and tail worker. A single-file tab is
a tab with one source, so there is one code path. Every source's lines are parsed by
its own `LineParser`, so formats can be mixed.

**Identity and position.** Today an ordinal is both an entry's position in the table
and its identity: the key for highlights and annotations, and its entry number in the
file. A merged view separates the two:

- **Position:** the merged ordinal, 0 to *N*−1 in timeline order. `rows` stays a
  sorted list of merged ordinals, so filtering, Find and row/ordinal mapping work as
  now.
- **Identity:** `(source, row)`, the source's index in the tab and the entry's row in
  that source's index. It never changes. Highlights in the model are keyed by it, and
  each source's `AnnotationStore` keeps its own entry numbers (D-9), so the sidecar
  format doesn't change.

**Merge order** (`MergeOrder`, core). Two arrays, in chunks as in `EntryIndex`:

- merged ordinal → source (`byte`) and source row (`int`): 5 bytes per entry;
- per source, source row → merged ordinal (`int`): 4 bytes per entry.

With the 29 bytes of D-16 that's 38 bytes per entry, so the default 2 GB heap still
holds about 50M entries across all of a tab's sources. With one source neither array
exists: position equals row, and a single-file tab costs exactly what it does now.

It's built by a k-way merge over **groups**: an entry and the continuation lines after
it. Only the index's timestamp and level columns are read, with no file I/O. A group's
key is its first row's timestamp plus that source's offset. Lines before a source's
first timestamp take that first timestamp, so they stay at the start of their file.
Equal keys are ordered by source (the order the files were listed), then row, which
keeps each file's own order (UC-12 rule). A group is never split, so continuation lines
stay with their entry. A merge of 1M entries across a few files should take well under
a second; it runs on the filter executor, with progress, and is swapped in on the EDT.

**Rows.** `LogTableModel` reads through a small interface, `EntryRows` (core), instead
of holding `IndexedEntries` directly: `count`, `get(ordinal)`, `isContinuation`,
`timestamp`, `testIndex(filter, ordinal)`, `needsText(filter)` and `scan`.
`IndexedEntries` is the one-source implementation (identity map). `MergedEntries` is the
merged one, built from the sources' `IndexedEntries` and a `MergeOrder`. D-16's step 2
chose a plain prefix over this interface; a second implementation is what makes the
interface pay off now.

- `get` maps the ordinal to `(source, row)` and reads from that source's file.
- `testIndex` tests against that source's `EntryIndex`. Logger, thread and field ids
  are per index, so `CombinedFilter` resolves names to ids once for each index it sees.
  The time filter compares the corrected time (timestamp plus offset), the time the
  table shows.
- `scan` (text filters and Find) reads **each source in file order**, one after the
  other, so reads stay sequential, and returns merged ordinals. The filter executor
  sorts them before swapping them in. Find's continuation-line rule (a matching
  continuation marks its entry) works per source, because a group is contiguous in
  both orders.

**Columns.** The standard columns line up for every format. A **Source** column is
shown when the tab has more than one source, holding the file name (or `zip!entry`),
with a mark such as `device.log (+3m 12s)` when the source has an offset. Custom fields
are the union of the sources' `customFields()`, matched by name; a source without a
field has an empty cell. The Source column is also a filter: the filter bar gains a
Sources list, like Loggers, for hiding whole files.

**Opening a merged view.**

- **Several files** chosen in the open dialog, or dropped on the window, ask once:
  "Open 3 files in one merged view, or each in its own tab?" The answer can be
  remembered (Settings). Today they always open in separate tabs.
- **The open dialog** has an **Open as** choice (one merged view or separate tabs), enabled
  once two logs are selected; there is no separate Open Merged menu item.
- **Zip picker:** with several entries ticked, a "Merge into one view" checkbox.
- **A pattern** typed in the dialog's file name field (`app.log*`) is expanded in its
  folder, sorted by name, and opened as a merged view. The file set is fixed once
  opened (UC-12 rule).
- **Sniffing:** each file is sniffed first (`LogSniffer`, as in 6.11). A file no parser
  recognizes, or whose sample has no timestamps, can't go on the timeline. Clouseau
  lists them ("2 files have no timestamps") and offers to open them in their own tabs;
  the rest are merged. One file left is just a normal tab.
- **Loading:** the sources are indexed **in parallel**, one load worker each (they're
  separate files). The table stays empty with a progress bar until all are indexed,
  then shows the merge. Showing rows while files load would mean re-merging and moving
  rows as each file arrives.

**Following.** Each source that can be followed (not compressed) has its own tail
worker, as now. Followed sources deliver lines at about the same wall time, but not in
order: one file can be written a second later than another, or its writer can buffer.

- **Hold back:** followed entries are put into a queue on the EDT and released when
  every followed source has delivered something at least as new, or after **1 s**,
  whichever comes first. Released entries are appended in key order. That covers
  ordinary write delays without moving rows.
- **Late entries:** an entry older than the last row already shown (a clock skew larger
  than the hold-back, or a writer that flushed late) triggers a **re-merge** of the
  tail of the order, debounced to one per second. Only rows after the late entry's
  position move. The selection and scroll position follow their entry, by identity.
- **Rotation** is per source, as in D-16; a renamed source keeps its old rows and
  continues in a new segment. New files that start matching a pattern are never added.
- **Scrolling:** the view keeps scrolling to the bottom only if the user is already
  there (D-13).

**Time offset.** Right-click a row or the Source cell → **Set Time Offset for
device.log…** (a dialog for ± hours, minutes, seconds and milliseconds), also in a
**Sources** menu that lists the tab's files. Setting it re-merges (the whole order,
since every entry of that source moves), keeps the selection by identity, and updates
the Source mark. The table and time filter use the corrected time; the detail panel
shows the original line and adds "Shifted +3m 12s; written as 10:02:04.120". The
source timezone stays per source and is applied first, as UC-12 says.

**Annotations and highlights.** Each source has its own store, loaded and anchored by
its own load worker exactly as now (6.6), and saved next to its own file. The
annotations panel lists all of them, with the source's name. Highlights are stored per
source too (D-15). The model maps between identity and position through `MergeOrder`.

**Review bundles.** Exporting a merged view writes every source's file and its notes.
`formatVersion` 2 adds a `sources` list; the version 1 fields stay and describe the
first source, so an older Clouseau opens the bundle as that one file (with its notes)
rather than failing:

```json
{
  "format": "clouseau-review-bundle",
  "formatVersion": 2,
  "log": "app.log", "annotations": "annotations.json", "originalFileName": "app.log",
  "sources": [
    { "log": "app.log", "annotations": "annotations.json",
      "parser": "Logback", "timezone": "Europe/Berlin", "offsetMillis": 0 },
    { "log": "device.log", "annotations": "device.log.annotations.json",
      "parser": "Android logcat", "timezone": "UTC", "offsetMillis": 192000 }
  ]
}
```

A parser the reviewer doesn't have falls back to the tab's choice (auto-detection unless
the open dialog chose one); the timezone and
offset come from the bundle, so the timeline matches.

**Not covered:** merging sources from different machines over SSH. To reopen a merged view's
file set later, save it in a named session (UC-17, D-19), which keeps each file's parser,
timezone and offset.

**Order of work** (each step ships and is tested on its own):

1. ✅ `MergeOrder` (core): groups, ties, leading lines, offsets, appending;
   `MergeOrderTest`. `EntryIndex` is its `Timeline`. **Measured:** 1M entries in four
   files (one row in five a continuation line), both interleaved and as four rotated
   files that don't overlap: the test's three merges and their setup take 0.2 s in all.
   The arrays cost 9 bytes per entry, as estimated.
2. ✅ `EntryRows` with `IndexedEntries` as its one-source implementation, behind
   `LogTableModel`; no change in behavior (the existing tests pass unchanged). `scan`
   takes a `Visitor` and reports ordinals in **runs** (one per source): the filter
   executor sorts what several runs found, and Find starts its continuation tracking
   again at each run. `EntryRowsRunsTest` checks both with a fake two-run source.
3. ✅ `MergedEntries`, and a static merged tab from the open dialog and drops: the prompt,
   sniffing and the no-timestamp offer, parallel loading, the Source column and filter,
   union columns, filters and Find across sources. As built:
   - `MergeLoad` (core) does the background work: `LogSniffer` on each file (a file is
     left out if no parser recognizes its sample, no sample line has a timestamp, or a
     compressed file can't be unpacked to `cache/`), then one indexing thread per file
     (up to the number of processors), then `MergeOrder`. Entries are handed to the
     filter bar as they're indexed, so it learns loggers and field values. Low memory or
     a full disk stops the whole load and merges nothing; a partial timeline would
     mislead. `MergeLoadTest`, `MergedEntriesTest`, `MergedViewTest`.
   - `TabPanel.loadMerged` shows it (as a `MergedContent`, D-21); `MergeListener` tells `MainFrame` which files were
     left out (offered in their own tabs), when fewer than two could be merged (the tab
     closes and the one file opens normally), and which files the view shows (the tab
     title, `app.log +2`). A reload merges only those.
   - **Opening:** several files from the open dialog, dropped, or given on the command
     line ask "merged view or separate tabs?", with "Remember my choice"; Settings →
     "When opening several files" (`open.several` in `settings.json`) changes it later.
     Zips open as before.
   - **Source column and filter:** the Source column is the first custom column, keyed
     `LogTableModel.SOURCE_COLUMN` (a name no parser can declare). The filter bar's
     **Sources** button hides whole files; `EntryFilter.testSource` carries that, and
     `MergedEntries.testIndex` checks it before the index columns. Because Source moves
     the field columns along by one, a saved column layout (`settings.json`) records each
     field column's name as well as its model index, and `LayoutColumns` finds the columns
     by name, so one layout fits single files and merged views. Layouts saved before names
     were kept are read by index, shifted past Source when they're one column short or over.
     The status bar's file list can shrink and ends in "…", so a long list can't widen the
     tab (issue #6: a tabbed pane gives every tab the widest tab's minimum size).
   - **Not yet (later steps):** single-file tabs keep their own loader (`TabPanel.load`; it now indexes through `FileIndexer`, question 4);
     only the model reads both through `EntryRows`. Every file uses the tab's parser
     choice (chosen, or per-line detection). A merged tab can't be exported for review
     (step 7). A compressed file that can't be unpacked is left out rather than loaded
     into memory.
4. ✅ Annotations and highlights per source, keyed by identity. As built: `Notes` (core)
   is what `TabPanel`, the annotations panel and the highlight menus use; one file's
   `AnnotationStore` implements it, and `MergedNotes` puts one store per source behind
   it, mapping merged ordinals to each store's own entry numbers through `MergeOrder`
   (`setOrder` takes a new order, for steps 5 and 6). `MergeLoad` loads and anchors each
   file's store on that file's indexing thread, so notes and highlights are saved in
   the file's own `.clouseau` sidecar (or `annotations/`) and show again when the
   file is opened alone. The annotations panel prefixes each preview with `[file]`.
   `MergedNotesTest`.
5. ✅ Following: hold-back, late entries, per-source rotation. As built:
   - `MergeLoad` returns where each plain file's index ends; `MergedTailer` (ui) runs a
     `FileFollower` from there for each of them (compressed files aren't followed), adding
     lines to that file's index as a single-file tab does, so rotation is per source.
   - `MergedFollow` (core, one thread) holds the rows back. A file counts towards the
     hold-back once it has written something while followed, so a rotated `app.log.1`
     that never grows doesn't hold anything up. Held rows go when every such file has
     delivered something at least as new, or after 1 s; a Swing timer checks every
     200 ms.
   - `MergeOrder.placeFrom` finds where new rows go: never before their own file's
     earlier rows, after equal keys from lower sources. If that is the end,
     `MergeOrder.extend` appends in place. Otherwise it returns a **new order** that
     shares the old one's full chunks below that point (copying only the partial chunk)
     and merges the rest again; `MergedEntries.setOrder` installs it, and readers take
     the order once per call, so a filter run in progress keeps a consistent view and is
     restarted. Re-merges happen at most once a second; rows wait meanwhile.
   - `LogTableModel.reorderTail` re-filters from the changed point (in the background
     if a long tail needs text), with highlights moved to their entry's new ordinal;
     `MergedNotes.setOrder` does the same for notes, and the selection stays on its
     entry. Find's matches are cleared. With Follow on the table scrolls to the newest row,
     as on a single-file tab, unless the user has scrolled away (`NewestPin`: the vertical
     bar is held at the newest end until the user moves it away; rows arriving don't count).
   - Clear on a merged tab stops following it; reload follows again.
   - `MergeOrderExtendTest` (including that extending in random steps gives the same
     order as one merge), `MergedFollowTest`, `MergedViewTest`.
   - **Since joined:** single-file tabs follow through `IndexedFollow` too (question 4);
     they keep their own tail worker, without the hold-back a single file doesn't need.
6. ✅ Time offsets: dialog, Sources menu, re-merge, the detail panel line. As built:
   - **Per-file setup:** `MergeLoad.run` takes a `PerFile` (source timezone and offset)
     for each file. A file's timezone is its own saved one (`source.timezones` in
     `settings.json`, as for a single file), else the tab's; the tab's "Set Source
     Timezone…" sets it for every file, and the status bar shows "per file" when they
     differ. Changing a file's timezone saves it and reloads the tab. Offsets are kept
     by the tab across reloads, not saved (the review bundle carries them, step 7).
     `MergedFileSettings` (ui) holds each file's offset, timezone and parser for its
     tab, with the dialogs that change them.
   - **Offsets** live in `MergedEntries`, swapped together with the order. `get` and
     `scan` return entries with the corrected timestamp (the raw line is untouched), and
     `testIndex` passes the offset to `EntryFilter.testIndex(index, row, offset)`, so
     `CombinedFilter`'s time range compares the corrected time. `sourceLabel` adds the
     mark, `device.log (+3m 12s)` (`TimeOffset.format`).
   - **Setting one** (`TimeOffsetDialog`: sign, hours, minutes, seconds, milliseconds,
     or "No Offset") rebuilds the whole order in the background; on the EDT, rows
     followed meanwhile are placed with `extend` before the new order is swapped in,
     so nothing is lost or counted twice. Only the latest change is shown.
     `LogTableModel.reorderTail(0, …)` re-filters: on the EDT for up to 100K rows from
     the index alone (2K if the filter needs text), otherwise in the background, with
     the selection restored once rows are in (`whenFiltered`).
   - **Where:** right-click a row → "Set Time Offset for app.log…" and "Set Source
     Timezone for app.log…"; the tab's context menu has a **Sources** submenu listing
     every file with both. The detail panel adds "Shifted: +3m 12s; written as …".
   - `TimeOffsetTest`, `MergedEntriesTest`, `MergeLoadTest`, `MergedViewTest`.
   - **Parser per file** (added later, closing G-10): right-click a row → "Set Parser for
     app.log…" (also in the **Sources** submenu) reads that file with one parser, or with
     "Same as the tab". It's `MergeLoad.PerFile.parser`, used for the file's sniff, index,
     reading back and following (`MergedTailer` takes one parser per file); the tab keeps
     it across reloads, not saved. A parser that doesn't recognize the file's first lines
     is refused, since the file would be left out of the merge. `MergeLoadTest`,
     `MergedViewTest`.
7. ✅ Zip picker merge, file patterns, Open Merged…, review bundle version 2. As built:
   - The zip picker has "Merge into one view" (on unless the "When opening several
     files" setting is Separate Tabs), enabled once two files are ticked.
   - **File → Open Merged…** opened the dialog in merged mode (since removed: the open
     dialog's **Open as** choice covers it). A pattern typed in the file name field (`app.log*`, `*` and `?` in
     one folder) is expanded by `FilePattern`, sorted by name, and opened merged; the
     set is fixed.
   - `ReviewBundle.writeMerged` writes version 2 (section 7, review bundle): log entries keep their
     names, with `2-app.log` for a name used twice; the first log's notes are
     `annotations.json`, the others `<log>.annotations.json`. `ReviewExporter` exports a
     merged tab through it (`TabPanel.reviewParts`). Opening a version 2 bundle opens a
     merged view of its logs with their timezones and offsets
     (`TabPanel.presetMerged`); a timezone changed there stays in that tab. Each file's
     parser is taken from the bundle by name (G-10); one this Clouseau doesn't have falls
     back to the tab's choice.
   - `FilePatternTest`, `ReviewBundleTest`, `MergedViewTest`.
8. ✅ Update UC-12 (✅), mark D-13 and D-17 Adopted; G-10 and G-11 (both since closed) record what was
   left out.

**Questions settled at review** (each took the recommendation):

1. **Several files chosen: ask, or always merge?** Asking costs a click every time, and
   always merging changes what multi-select does today. *Recommendation:* ask, with
   "Remember my choice".
2. **Show rows while loading?** Waiting for every file is simpler and nothing moves; the
   cost is a blank table for the few seconds of a big load. *Recommendation:* wait, with
   one progress bar for all sources.
3. **Late followed entries: re-merge, or append where they arrive?** Appending is
   simpler and nothing ever moves, but a late line then sits in the wrong place, which
   breaks the point of a merged view. *Recommendation:* re-merge the tail, with the
   1 s hold-back so it's rare.
4. **Single-file tabs on the same path?** One path (a tab with one source) means the
   merged code is exercised by every tab, but the refactor touches all of
   `TabPanel`'s loading. *Recommendation:* one path, with step 2 as a pure refactor so
   any regression shows up before merging exists.
   *As built (closing G-11):* single-file tabs share the **per-file** machinery with every
   file of a merged view: `FileIndexer` (core) indexes one file, unpacking a compressed
   one and anchoring its notes, and `IndexedFollow` (core) follows one file into its
   index, keeping the position and the one-reader lock. `MergeLoad`, `MergedTailer` and
   `TabPanel.load`/`startTailing` all go through them. A single-file tab doesn't go
   through `MergeLoad` itself, because it deliberately behaves differently: rows appear
   while it loads, a load cut short by low memory is kept (marked "partly loaded"), a
   file no parser recognizes opens as plain text (UC-13), a compressed file with no room
   for its copy is read into memory, and lines need no timestamps.
5. **Live sources (SSH, plugins) in a merge:** *Recommendation:* not now, as in *Scope*.

### D-18 · One process, several windows · Adopted

UC-16 puts logs on several monitors. Clouseau does this with **several windows in one
process**, not by allowing several instances.

**Rejected: several instances** (dropping or relaxing the single-instance rule, 6.8).
- Every instance carries its own heap, so two large logs need two heaps' worth of memory.
- Instances would share one data folder with no coordination: `settings.json`,
  `parsers.json`, `cache/` (emptied at startup, 7) and, worst, annotation sidecars. Two
  `AnnotationStore`s writing notes for the same file overwrite each other's work.
- "Open with" and double-click would have to pick an instance, and a later feature that
  links windows (section 10, ideas) would need a protocol between processes.

In one process, a tab is a `TabPanel` whichever window holds it, so moving it is a Swing
re-parent, not a reload, and everything shared stays shared.

**Shape** (as built, 2026-11-06).
- **`WindowManager` (ui)** owns the list of windows (in the order they were opened), the
  window used last (updated on `windowActivated`), and what all of them share: the parser,
  formatter, highlighter and source lists and the open dialog's last parser (moved out of
  `MainFrame`, so `reloadExtensions` serves every window), `findTab` behind "one tab per
  file", `allPanels`, and refreshing every window's recent files (listed in the File menu before Exit). `ClouseauApp`
  creates it and sends command-line files, macOS open-file events and files from
  `SingleInstanceManager` to the window used last. The single-instance protocol (6.8) is
  unchanged.
- **`MainFrame` is one window**: its tab strip, menu bar (built per window; macOS shows the
  front window's in the screen menu bar), welcome card and tab menus. Menu actions use
  their own window as the parent of dialogs and the target of new tabs. It uses
  `DO_NOTHING_ON_CLOSE`: closing the last window calls `WindowManager.exit` without asking,
  as closing Clouseau always has; closing any other asks the tab-close confirmation
  ("Close this window and its N tabs?", same "Don't ask again" preference), disposes its
  tabs and tells `WindowManager.closed`. **File → Exit** quits from any window. **File →
  New Window** (`Ctrl+N`; `Ctrl+Shift+N` is the notes list) opens an empty window.
- **Moving a tab** (`MainFrame.moveTabTo`) removes the `TabPanel` from one `JTabbedPane`
  and inserts it into another; the target builds a new tab header with the same title and
  tooltip. Workers, follow, Find and the selection carry on, and nothing is re-read. A
  window left with no tabs by a move closes. **Move to New Window** (greyed out for a
  window's only tab) and **Move to ▸ Window N: <selected tab>** are on the tab's
  right-click menu; N is the window's position in the list, so numbers close up when a
  window closes. The tab drag of UC-15 is a `TabDragHandler` on each tab header. Past
  the drag threshold it shows a copy of the tab in a `JWindow` and blanks the header (the
  `PLACEHOLDER` client property makes it skip its children), so the slot shows where the
  tab will land. Within a tab's height of the strip the copy slides along it, and
  `slotFor` moves the tab past a neighbour once the copy's edge crosses that neighbour's
  middle; the answer doesn't change after the swap, so unequal widths don't oscillate.
  The strip is one row (`SCROLL_TAB_LAYOUT`, FlatLaf's ▾ hidden-tabs list, no scroll
  arrows), so the copy is kept inside the visible part of it (the scroll viewport):
  hidden tabs are never passed by their off-screen middles. Pushed past either end, a
  Swing `Timer` moves the tab one place that way every 180 ms (after 300 ms), and
  selecting it scrolls the strip, bringing the next hidden tab into view. Esc (a `KeyEventDispatcher` held for the
  drag) puts it back. The drag ends in `dropTab`: released over its own window it
  stays where the drag put it; over another Clouseau window it moves there, at the tab
  under the cursor (else at the end); anywhere else it opens a new window with its tab
  strip under the cursor.
- **Callbacks follow the tab.** A tab's close, load-failure, merge and create-parser
  callbacks look up the window that holds the panel when they run
  (`WindowManager.windowOf`), not the window that created it, because the tab may have
  moved since.
- **Placement.** A new window copies the size of the window it came from (three quarters
  of it if that one is maximized), cascaded 30 px down and right; a dragged-out tab's
  window opens at the cursor. Either way `WindowManager.fitOnScreen` moves and shrinks it
  into the usable bounds of the screen holding its top-left corner, or the first screen.
- **Shortcuts:** each window registers its own `TabShortcuts` dispatcher (6.9), which acts
  only while that window is active. Menu accelerators and the `Ctrl+,` binding are per
  window too.
- **Drops:** `FileDropHandler` (6.10) is installed on every window. When a moved tab's
  components are added to the new window, the AWT container listener wraps them again with
  the new window's opener, replacing the old one around the same original handler, so a
  drop on a moved tab opens in the window it is in now.
- **Themes:** `ThemeManager.updateUI` already walks every window (6.8.1), so a theme
  switch reaches all of them.
- **Same for all open tabs** in the timezone popup applies to the tabs of every window.

**Unchanged:** a tab's own state (filters, follow, highlights, layout, timezone) is the
tab's, wherever it is. Several windows share one heap, as several tabs do, so the memory
rules (D-7, D-8) need nothing new.

**Questions settled in review (2026-11-06):** full menu bar in every window; new files go
to the window used last; closing a window closes its tabs; no main window; shortcuts act
on the front window; "one tab per file" counts every window; closing the last window quits
without asking; a window emptied by a move closes; File → New Window.

### D-19 · Sessions · Adopted

UC-17 reopens what was open: automatically at startup, and as named sessions.

**What a session holds.** Every window (its usual place: bounds in screen coordinates
and the screen's ID; maximized; selected tab) and its tabs in order. Each tab records what it shows and how:

- a **file** (`FILE`: path, zip entry if any), its parser by name or automatic
  detection, and source timezone. Plain text isn't recorded: the file is sniffed again
  when it opens (UC-13);
- a **merged view** (`MERGED`): each file with its parser, timezone and time offset (the
  same per-file facts as a version 2 review bundle, 7.1);
- a **review bundle** is a `FILE` or `MERGED` tab whose paths point into the zip, so it
  needs no kind of its own;
- an **SSH source** (`SSH`): host, port, user, authentication mode (`password`, `key`,
  `none`), key file, whether the key has a passphrase, and remote path; or a **plugin
  source** (`SOURCE`): the provider's class name, the tab's name and its settings;
- for every tab: follow on or off, column layout (order, widths, visibility), and filters
  (levels, excluded loggers, field filters, time range as typed, text, and a merged view's
  hidden sources).

The model is `Session` (core), plain records; `TabPanel.sessionTab()` and
`MainFrame.sessionWindow()` build it, and `MainFrame.restoreTab` turns a tab back into a
`TabPanel`.

**Never in a session:** passwords, passphrases or `SourceSetting`s of type `PASSWORD`
(section 7, rule 2). On restore a source looks for its secret where it does today (a
saved SSH connection, the provider's saved settings, both through `CredentialStore`); if
there is none, the tab is a placeholder with **Reconnect**, which opens the source's
dialog filled in. Annotations and highlights aren't in a session either: they live in
each file's sidecar (D-5, D-15) and come back with the file.

**Files.** `<data>/session.json` is the last session; `<data>/sessions/<name>.json` holds
one named session each (file name sanitized, the real name inside). Both use one format,
read and written by **`SessionStore` (core, new)** as plain records, so the model needs no
Swing; the UI turns windows into that model and back. The format is local, not an
interchange format (7, rule 3), but versioned like one so a newer Clouseau reads older
files:

```json
{
  "format": "clouseau-session",
  "formatVersion": 1,
  "clouseauVersion": "0.2.0",
  "savedAt": "2026-11-06T18:02:11.412Z",
  "activeSession": "Payments",
  "windows": [
    {
      "bounds": { "x": 1920, "y": 0, "width": 1600, "height": 1000 },
      "screen": "\\Display2", "maximized": true, "selectedTab": 0,
      "tabs": [
        { "kind": "FILE", "path": "C:/logs/api.log", "parser": "Log4j Pattern",
          "timezone": "UTC", "follow": true,
          "columns": { "columns": [ { "model": 0, "visible": true, "width": 56 } ] },
          "filters": { "levels": ["ERROR", "WARN"], "excludedLoggers": ["org.hibernate"],
                       "excludedFields": {}, "from": "2026-11-06 10:02", "to": "",
                       "text": "", "hiddenSources": [] } },
        { "kind": "SSH", "ssh": { "host": "db01", "port": 22, "user": "ops", "auth": "key",
          "keyFile": "C:/Users/me/.ssh/id_ed25519", "keyPassphrase": false,
          "remotePath": "/var/log/db.log" }, "follow": true }
      ]
    }
  ]
}
```

`activeSession` appears only in `session.json`. Reading rules: unknown fields are
ignored and a newer `formatVersion` is read anyway (logged), so new fields stay optional.
A file that doesn't parse is renamed `session.json.bad` and Clouseau starts empty, with a
message, rather than failing to start.

**When it is written.** `session.json` is kept current while Clouseau runs, not only
written at exit. A clean quit is the exception, not the rule: an overnight OS update, a
logoff with Clouseau open (the JVM isn't reliably given time to save), a killed process, a
crash or a power cut would otherwise restore an old session or none.

- **Triggers:** anything that may change what the session records. As built
  (`SessionManager`), that is every mouse or key release in Clouseau (an
  `AWTEventListener`, which covers filters, column changes, closing and moving tabs, and
  dialogs), plus a window moved, resized, maximized, restored or closed and a tab selected.
  The comparison below makes the many triggers that change nothing free. New lines in a
  followed log, load progress and other background work don't trigger a save. Notes and
  highlights are saved in their sidecars (D-5, D-15), not here.
- **Debounced:** each trigger restarts a timer of about 2 seconds, and the save runs when
  it fires, so a window drag (hundreds of move events) or typing a filter (an event per
  key) ends in one write. With no triggers, nothing runs: an idle Clouseau costs nothing.
- **Compared before writing:** when the timer fires, the snapshot is taken and serialized
  on the EDT (it reads components, a few dozen values per tab) and written off the EDT, on
  one writer thread. The JSON, without the header (`SessionStore.toJson`), is
  compared with the last JSON written, and if they're equal nothing is written. Building
  the JSON is needed either way; the comparison costs microseconds in memory, while a
  write costs several file-system calls and, on Windows, usually a virus scan of the new
  file. The serialized text is compared rather than a "dirty" flag, because a flag can't
  tell that a change was undone (a window moved and moved back) and can be lost if an
  event is missed.
- **Atomic:** a write goes to `session.json.tmp`, which is then moved over `session.json`
  in one step, so an interruption leaves the previous complete file. A move that fails
  (a scanner holding the file) is retried briefly; if it still fails, that save is skipped
  and logged, and the next trigger tries again.
- **Exit:** **File → Exit**, or closing the last window, first asks Save · Don't Save ·
  Cancel when a named session is active and the tabs differ from it (as Close Session
  does); Don't Save writes that session as saved to `session.json` in place of the
  windows, so the next start reopens it unchanged. Then it cancels a pending save, writes
  the snapshot of every window if it changed, waits up to 5 s for the writer, and quits
  without closing the windows one by one, so nothing can overwrite that snapshot with an
  empty session. Closing a window that isn't the last is an ordinary trigger: the next
  save leaves that window out (UC-17).
- **Start empty:** with Settings → **On startup** set to **Start empty**, `session.json`
  isn't written at all. Switching back to **Restore last session** starts saving again.
- **Named sessions** are written only by **Save Session** and **Save Session As…**
  (UC-17: a snapshot), never by these automatic saves. The automatic save does record
  which named session is active (`activeSession`).

Rejected: saving only at exit (fails in the cases above), and saving every N seconds
(loses up to N seconds, and writes when nothing has changed).

**Restoring.**
- At startup, if Settings → **On startup** (`startup.restore`, default on) is set and
  `session.json` exists, `WindowManager` builds its windows before files passed at
  startup open (those go to the window used last, as usual).
- **Window placement.** A window opens at its saved bounds if at least 100 × 20 px of its
  title bar (the top strip of the bounds) is on a connected screen, so it can always be
  grabbed; overlapping a screen by a few pixels doesn't count. Otherwise, typically
  because its monitor isn't connected, it is **placed**: on the primary screen at its
  saved size, shrunk to fit. Placed windows are cascaded, each about 30 px right and down
  from the last, starting near the top left, so no window hides another's title bar. A
  maximized window is maximized on the screen it's placed on, and un-maximizing it gives
  the cascaded bounds. A window whose title bar is reachable but which is larger than its
  screen is shrunk onto that screen. The rules are `WindowManager.placeRestored` and
  `isReachable`, unit-tested without a display.
- **A placed window keeps its usual place.** The saved bounds and screen stay in the
  session while the window is placed, so the next start with the monitor connected puts
  it back there. They are replaced only when the user moves or resizes the window while
  it isn't maximized, by more than a few pixels; that new place becomes the usual one.
  Maximizing doesn't change the usual place, and the window's own placement doesn't count.
- **Coordinates are Java's**, which on Windows with mixed scaling are per-monitor logical
  pixels, not device pixels. That is fine for restoring on the same machine, which is all
  sessions are for.
- **Monitors changing while running** aren't handled by this rule. The OS moves windows
  off a screen that disappears (and Windows 11 can move them back when it returns).
  Clouseau can't reliably tell those moves from the user's, so it records them like any
  move.
- Only each window's selected tab loads at once. The others are **pending tabs**: a
  `TabPanel` with its filters and layout set and its load held back
  (`TabPanel.deferLoad`), started by a hierarchy listener the first time the tab is
  shown. Windows are built before they are shown, so only the selected tabs start.
  Pending tabs count for "one tab per file" (their file is preset) and are saved exactly
  as they were restored.
- A tab that can't open (file gone, plugin not installed, parser no longer defined) is a
  placeholder that says why, with **Try Again**, and stays in the session until closed. A
  parser that no longer exists falls back to automatic detection, and the filter strip
  says so.
- Filters are applied when the tab opens, before its first rows are shown. A tab whose
  filters differ from "show everything" shows the **filter strip**: what was restored
  (levels, loggers, fields, time range, text, sources), whether a time range will hide a
  followed file's new lines, and **Clear filters** (the filter bar's Clear All Filters).
  The strip closes with its button or the first filter change. Excluded loggers, field
  values and hidden sources the tab hasn't seen yet are kept by the filter bar as
  **pending** exclusions: they are in the filter and in the saved state, and become
  ordinary exclusions when that logger, field or file appears. (Before this, the filter bar
  dropped excluded loggers it didn't know.) Clear filters drops them too. Reload File uses
  the same mechanism: `FilterBar.keepThroughReload` turns the current exclusions into pending
  ones before the load resets the filter bar, and `TabPanel.reload` also hands the current
  column layout to `LogTableView.restoreLayout`, so a reload keeps filters and columns.
- A tab that waits for a password (an SSH tab without a saved secret, a plugin source
  missing a required `PASSWORD` setting) keeps its saved state until the user reconnects. Its connection dot
  shows it disconnected, and Reconnect on the tab menu or `Ctrl+R` does the same as its
  button (D-20).
- **Opening a named session** while tabs are open asks *Close current windows* (default)
  / *Add to current* / *Cancel*. Closing them asks nothing more. Adding skips files that
  are already open (their tab stays where it is), and leaves the active session as it was.
  The active session's name is in every window's title.
- **As built:** `WindowManager.openNamedSession` reads the file first, so a session that
  can't be read changes nothing. Closing the current windows disposes them
  (`MainFrame.closeForSession`, which doesn't quit even for the last window) before the
  session's windows are built, so the same file is never loaded twice and memory is freed
  first. Adding skips `FILE` tabs whose file is open ("one tab per file"); merged, SSH and
  source tabs are always added. `SessionManager` holds the active name (`saveActive`,
  `saveAs`), and `ManageSessionsDialog` renames and deletes through `SessionStore`.

**Rejected:** saving sessions in `settings.json` (rewritten often; a damaged session
would cost the user their settings), live named sessions that save every change (easy to
change by accident), saving filters but not applying them (looks like a bug), and a
modal dialog announcing restored filters (one per tab).

**Questions settled in review (2026-11-06):** restore by default, configurable in
Settings; named sessions in the same feature; a named session is a snapshot; filters are
saved, reapplied and announced by a strip; sessions aren't shared between machines.

### D-20 · Live tabs show their connection and reconnect by reopening · Adopted

Issues #3 and #4: a remote tab that lost its connection looked like a quiet log, and
getting it back meant opening it again from the dialog.

- **Three states, one dot.** Connecting, connected, disconnected; a failure is
  disconnected with the reason in the tooltip (and the error dialog, as before). No
  automatic retry: a dropped connection often needs the user (VPN, expired password).
- **"Connected" is reported by sources that have a connecting phase.** Only the source
  knows when it's signed in, so the API gained `ConnectingLogSource extends LogSource`,
  named after the capability (not every remote source has a connecting phase). Its
  `open(Consumer<String>, Runnable onConnected)` takes the callback as an argument;
  other sources count as connected at their first line. `LogSource` is unchanged, so
  every existing plugin keeps compiling and running, and whether a source reports its
  connection is visible in its type. Rejected: a default `open(lines, onConnected)` on
  `LogSource` (every source would seem to offer it, while most would silently ignore the
  callback); an `onConnected(Runnable)` setter (makes calling it before `open` part of
  the contract); a listener interface or state enum (more surface than one callback
  needs); and guessing from the first line alone (a quiet SSH log would stay yellow for
  minutes).
- **Reconnect clears the tab and opens a new source.** Sources are used once, so the tab
  keeps a factory for a new one. `tail -n N -F` sends its last N lines again on
  connect, so keeping the old rows would show them twice, and there is no reliable way
  to tell where the old stream stopped. The tab keeps its title, parser, filters and
  layout. SSH reuses the `SshConfig` from the dialog, password included, so reconnecting
  doesn't prompt; nothing new is stored on disk.
- **A source that fails before its first line shows a message card, not a dialog.**
  `LiveContent` puts the reason and a **Reconnect** button on the tab's message card
  (`TabContext.showMessage`, the card restored tabs use), so the tab doesn't sit empty.
  Every message card takes only the table's place: the detail pane stays where it is,
  blank (no "Select a line" hint, since there are no lines), so the layout doesn't jump.
  Once lines have arrived, the rows stay and the error is a dialog, as before. The card
  doesn't freeze the session entry the way a restored tab's card does: the tab is saved
  with its current filters and layout.
- **Restored tabs (D-19)** reconnect the same way: a restored SSH or plugin tab that
  connected by itself keeps a factory like any other. One waiting for a password the
  session didn't keep is marked disconnected, with the reason in the dot's tooltip, and
  the tab menu's Reconnect and `Ctrl+R` run its **Reconnect…** button (`TabPanel.waitForReconnect`),
  which asks for the password in the filled-in dialog. After that it reconnects without
  asking, as a tab opened from the dialog does.

### D-21 · A tab holds one content object per kind of source · Adopted

Written to close G-9 (closed by step 6). `TabPanel` (called `LogPanel` until step 1) was
one tab, but it also told apart the three kinds of content a tab can show, all in one class: a **file** (indexing, unpacking, following,
rotation, low-memory stop, falling back to plain text), a **merged view** (`MergeLoad`,
`MergedTailer`, re-merging, per-file settings) and a **live source** (start, connection
state, Reconnect). Their state sat side by side in about 25 fields (`currentFile`,
`cacheCopy`, `fileFollow`, `mergedFiles`, `mergedCopies`, `mergedTailer`, `liveSource`,
`sourceFactory`, `connection`, …). Every load reset all of them, and methods such as
`reload`, `startTailing`, `clearTable`, `applySourceTimezone`, `sessionTab` and
`cancelLoad` branched on which ones were set. Each feature that touches every kind (sessions,
Reconnect, timezones) added one branch per kind, so splitting off leaf features didn't
make the class smaller for long.

**The decision.** A tab is three things, each its own type in `clouseau-ui`:

```
TabPanel (JPanel)          the tab's component: layout, public methods, swaps contents
 ├── SharedTabContext      package-private: owns the shared parts and state, does the steps
 └── TabContent (sealed)   FileContent | MergedContent | LiveContent, or none
        └── TabContext     interface: all a content sees; withdrawn when it's replaced
```

- **`TabPanel`** was `LogPanel` (renamed in step 1): once the contents are split out it is no
  longer "the log's panel" but the tab's component. It lays out the parts, keeps its
  public methods (so `MainFrame`, `WindowManager`, `RowMenu`, `ReviewExporter` and the
  tests don't change), and holds one content at a time, or none (a restored tab that
  hasn't loaded yet).
- **`SharedTabContext`** owns what every tab has, whatever it shows: the table and its
  model, the filter, find and highlight bars, the detail pane, notes and the annotations
  dialog, follow mode, the source timezone, and the cards (loading, rows, message). One
  per `TabPanel`, for the tab's whole life; every content of the tab shares it. Nothing
  outside the tab's package code names it.
- **`TabContent`** is what the tab shows, the log itself:

  ```java
  sealed interface TabContent permits FileContent, MergedContent, LiveContent {
      void start();                        // load the file(s) or open the source
      void setFollow(boolean on);
      void cleared();                      // the user cleared the table: follow on from here
      void dispose();                      // cancel workers, close the source, delete copies
      default boolean loading();           // the first load is still running
      String path();  String pathTooltip(); // the status bar's left side
      default String statusNote();         // " (partly loaded)" or ""
  }
  ```

  "Content" rather than "log": a merged view is several logs, a live source is a stream,
  and a file can end up as plain text.
- **`TabContext`** is the tab as a content sees it, and its only way in. Each content gets
  its own: a thin wrapper `TabPanel` makes around the `SharedTabContext`, which stops
  working once that content is replaced. The shared parts that already have clear
  contracts are handed out as they are; steps that touch several parts, or the tab's own
  state, are methods:

  ```java
  interface TabContext {
      LogTableModel model();  FilterBar filterBar();  LogTableView tableView();
      List<LogParser> parsers();  ZoneId timezone();  boolean follow();  Window window();
      void reset(boolean keepFilters);    // clear rows, find matches, notes; loggers and columns unless kept
      void showLoading();  void showRows();  void showPlain(PlainTextView view);
      void setFollow(boolean on);         // as the user would, e.g. from the plain-text view
      void createParser(List<String> samples);  // plain text's "Create a parser"
      void pathChanged();                 // show the content's path again
      void loaded(Notes notes);           // set notes, show their highlights, repaint, refresh detail
      void reordered(MergeOrder before, MergeOrder after, int from);  // re-filter, keep selection and highlights
      void textLost();  void statusChanged();
      void connectionChanged();           // live only: the window's dot
      void close();                       // e.g. the user declined to open a binary file
  }
  ```

  (Both sketches are as built; the steps below say where they differ from the first draft.)

  A content calls its `TabContext` only from the EDT (`process` and `done`, never
  `doInBackground`). It gets its `TabContext` and its own arguments (file, parser, source
  factory, merged settings) and nothing else; what the window must hear (a merged load's
  `MergeListener`, a live tab's connection) is a constructor argument or a `TabContext`
  method.

  In the terms used here, the *state* is the rows, filters, columns, notes, follow mode and
  timezone; the shared *parts* are the components that hold it; and the *context* in the
  narrow sense is what the tab gets from outside (parsers, the window, app settings). To a
  content all three are context, which is what the name says.
- **One object per load.** Loading, reloading, reconnecting and leaving plain text each
  create a new content and dispose the old one, instead of resetting fields. What must
  survive a reload is passed to the new object: a merged tab's `MergedFileSettings`, and
  on Reconnect the source factory and "keep the filters and columns".

**How the rules are enforced.**
- *By the compiler:* `TabPanel`'s and `SharedTabContext`'s fields are private and a
  content only has its `TabContext`, an interface, so it can't reach anything else (not
  even by casting: the wrapper isn't the `SharedTabContext`). `TabContent` is sealed, so a
  `switch` over the kinds must cover all three.
- *At run time, in each content's `TabContext`:* every call checks it is on the EDT (an
  `assert`; Gradle runs tests with assertions on). Once its content is replaced, the step
  methods do nothing and `model()`, `filterBar()` and `tableView()` throw
  `IllegalStateException`, so a late `process` or `done` from an old worker can't write
  into the new content's table, and fails loudly if it tries. This replaces today's
  `currentWorker == this`, `entryRows() == view`, `indexedEntries() != indexed` and
  `changed == connection` checks. Workers still stop early on `isCancelled()`, now only to
  save work.
- *By convention:* a content asks its `TabContext` for the shared parts each time and
  never keeps them in a field, which would get round the check. A test per kind reloads
  (or reconnects) during a load, lets the old worker finish, and checks that only the new
  content's rows, notes, status and connection state are shown.
- *Not enforced:* misusing a shared part while current (clearing the model during its
  own load). That's the price of handing out the parts rather than wrapping them all.

**Also:**
- **Kind-specific calls** (a merged tab's offset, timezone and parser dialogs; Reconnect;
  a file's path for "one tab per file"; review bundle parts) stay `TabPanel` methods for
  now, so callers don't change. Each becomes one line:
  `content instanceof MergedContent m ? m.parts() : null`. Later, callers can ask for the
  content directly and the delegates can go.
- **Plain text belongs to `FileContent`**, the only kind that falls back to it. It
  creates the `PlainTextView`, asks its `TabContext` to show it as a card, and handles
  follow and "retry with new parsers" while the tab is plain.
- **Restored tabs** (D-19) are split out at the same time: the message card, the deferred
  load and the "filters restored" notice go to a `RestoredTab` helper (about 220 lines),
  and the status bar (path, timezone badge, counts) to a `TabStatusBar` component. Neither
  depends on the kind of content.
- **Threading doesn't change** (6.1). A content's methods run on the EDT; its workers are
  the ones `TabPanel` runs today, moved as they are.

**What moves where** (approximate lines):

| From `TabPanel` | To | Lines |
|---|---|---|
| `load`, the file worker, `newCacheCopy`, `startTailing` for a file, `clearTable`'s re-index, plain text (`showPlainText`, `leavePlainMode`, `retryWithParsers`) | `FileContent` | ~380 |
| `loadMerged`, `mergedHost`, `placeFollowed`, `sizeColumnsWhenRowsArrive`, review parts | `MergedContent` | ~240 |
| `loadSource`, `startSource`, `reconnect`, `waitForReconnect`, connection state, `closeInBackground` | `LiveContent` | ~200 |
| the shared parts' wiring, `clearTable`, `showReordered` (as `reordered`), notes, follow mode, timezone, the cards | `SharedTabContext` | ~300 |
| message card, deferred load, notice strip, `describeRestored` | `RestoredTab` | ~220 |
| status bar, timezone badge | `TabStatusBar` | ~110 |

`TabPanel` should end near 300 lines (layout, public methods, swapping contents), and
each other class between 100 and 400. *As built:* `TabPanel` ended near 580 lines, most of
them one-line delegates the window calls, and `SharedTabContext` near 470; the rest are
between 90 and 400.

**Rejected.**
- *Keep splitting by feature* (as G-9 has so far): each split is small and safe, but the
  per-kind branching stays in `TabPanel`, and the next feature adds to it.
- *A subclass of `TabPanel` per kind*: a tab doesn't keep its kind (a file falls back to
  plain text; a restored tab has no kind until it loads), and `MainFrame` creates the
  panel before it knows how the load will go.
- *`TabPanel` itself as the context* (contents get the panel, or a `Host` it implements):
  a content could cast back to the panel and reach everything, and there would be no
  per-content object to withdraw when the content is replaced.
- *Moving the contents to `clouseau-core`*: their workers update Swing components, so
  they'd need a second layer of listeners. What is UI-independent is already in core
  (`FileIndexer`, `IndexedFollow`, `MergeLoad`, `MergedFollow`, `SourceConnection`).

**Steps**, each its own commit with the tests passing and no visible change:

1. ✅ Rename `LogPanel` to `TabPanel`, and nothing else (`git mv` and the references in
   `clouseau-ui`, its tests, the core tests' comments, this file, CLAUDE.md and
   `guide/developers.md`), so the file's history follows it and the diff is easy to read.
2. ✅ `TabStatusBar` and `RestoredTab`, which don't depend on the content.
3. ✅ `TabContent`, `TabContext`, and `LiveContent`, the most self-contained kind, with
   the reconnect-during-load test. As built:
   - **No `SharedTabContext` yet.** While file and merged tabs still use `TabPanel`'s
     fields, the shared steps stay `TabPanel` methods (`resetForContent`, the cards), and
     each content's revocable context is a private inner class (`ContentContext`) that
     forwards to them. `SharedTabContext` is pulled out in step 5, once those fields go.
   - **`TabContent` and `TabContext` hold only what live tabs use** (`start`, `dispose`,
     `path`; `reset`, `showLoading`, `showRows`, `connectionChanged` and the getters), and
     grow with each kind.
   - **A restored tab waiting for a password** (D-19) has no content yet, so it no longer
     makes a stand-in `SourceConnection`; the tab reports it disconnected, with the
     reason as the error.
   - **A failed Reconnect** (the factory throws) marks a source that was still up
     disconnected with that error, for the dot's tooltip; before, it was first marked
     disconnected without one, and the error was dropped. A source that had already
     dropped keeps its first state, as before.
   - The new test passes on the old code too: a worker cancelled on the EDT runs its
     `done()` at once, before the new run starts, so live tabs had no stale-worker bug.
     It stays as a guard, and file and merged loads, whose workers publish rows, are
     where the checks matter.
4. ✅ `MergedContent`, with `MergedTailer`'s host, and the reload-during-load test. As
   built:
   - **`MergedFileSettings` stays the tab's.** It must outlive a reload, so `TabPanel`
     owns it (and its host) and hands it to each new `MergedContent`.
   - **Shared, so kept in `TabPanel`:** `showReordered` (now also the context's
     `reordered(before, after, from)`, which takes the orders rather than a mapping, since
     the notes need the new order) and `mergedView()`, which the detail pane and row menu
     read from the model.
   - **`TabContent` gained `setFollow` and `cleared`; `TabContext` gained `pathChanged`
     (the path names only the files that could be merged once loaded), `loaded(notes)`,
     `reordered`, `textLost` and `statusChanged`.** Session and review-bundle data stay
     `TabPanel` methods that ask a `MergedContent` (`sessionFiles`, `reviewParts`) rather
     than a `TabContent.sessionTab`, until file tabs move too.
   - **`MergedContent.dispose`** stops the tailer, removes the one-shot column-sizing
     listener (before, a reload ahead of the first rows left it for the next load),
     clears the model if it still shows this view, then deletes the unpacked copies.
   - The test (reload during a load, then once more, then follow) passes on the old code
     too, for the same reason as step 3: the old worker is cancelled on the EDT, so its
     `done()` runs at once. The `currentWorker != this` and `entryRows() == view` checks
     are gone; the revocable context and the content's own `shown()` replace them.
5. ✅ `FileContent`, with plain text and the reload-during-load test (`FileTabTest`); the
   per-kind fields and branches leave `TabPanel`, and the shared parts and steps move to
   `SharedTabContext`. As built:
   - **`TabPanel` (about 580 lines)** lays out the parts, keeps the window's methods as
     delegates, swaps contents and makes their `ContentContext`s, and holds what isn't
     the shared parts' or a content's: the restored-tab helper, the merged-file settings,
     a live tab's connection listener and restored Reconnect, the session origin, and the
     file a restored tab will show before it loads (for "one tab per file").
   - **`SharedTabContext` (about 470 lines)** builds and owns the parts and does the
     steps; it reaches the tab through a `Host` (the content, the merged-file dialogs,
     reload, follow), like `LogTableView` and `RowMenu`.
   - **`FileContent` (about 390 lines)** owns a file's load, follower, unpacked copy,
     partial-load state and its own `PlainTextView`; the shared parts only show the view
     as a card and hide the row bars. A new view is made per load instead of one reused
     per tab.
   - **`TabContent` gained `loading()` and `statusNote()`** (defaults: false, ""), so
     the shared parts no longer track a load or a partial load themselves;
     **`TabContext` gained `timezone`, `showPlain`, `setFollow`, `createParser` and
     `close`.**
   - **Clearing the table** is a shared step: stop following, empty the model, then the
     content's `cleared()` (a file re-indexes from its end; a merged view stops showing
     and following), then follow again. *Since changed:* a file tab no longer empties the
     model. `LogTableModel.hideBefore` hides its rows so far and keeps them in the index, so
     line numbers, notes and highlights stay on their entries (a fresh index numbered the
     next line 1). Clear Table is offered on live sources and single files, not on merged
     views or plain text.
   - `currentWorker`, `tailWorker`, `currentFile`, `currentEntry`, `cacheCopy`,
     `fileFollow`, `currentParser` and the plain-text fields are gone from `TabPanel`.
6. ✅ Mark D-21 Adopted, close G-9, update CLAUDE.md's key classes.

The existing tab tests (`LiveSourceTabTest`, `MergedViewTest`, `IndexedLogTableModelTest`,
`NavBarsTest`, `PlainTextViewTest`) use the tab's public methods, which stay, so after the
rename they check every step without changes. The plan was to check in the app after
step 5: a file (plain, compressed, followed through rotation, opened as plain text), a
merged view (follow, offset, parser change), SSH and a plugin source (Reconnect), and a
restored session. *As checked:* a restored session with a plain file, a `.gz`, a file
shown as plain text and a merged view, and a line appended to a file followed by two
tabs, which each showed it once. Rotation, a merged view's offset and parser change, and
Reconnect were left to the tests.

### D-22 · Follow loops run on threads of their own · Adopted

Follow mode and live sources were `SwingWorker`s started with `execute()`, whose loops
end only when the tab cancels them. `execute()` runs workers on a JDK-wide pool capped at
10 threads, so a merged view of ten followed files (or ten followed tabs) held every
thread for good, and every later `SwingWorker` queued forever: a newly opened file stayed
on "Loading log file...", and file chooser previews, review export, plugin download and a
merged view's re-merge would never run.

**The decision.** `FollowThreads.start(worker)` (ui) runs a never-ending worker on an
unbounded cached pool of daemon threads named `clouseau-follow-N`. The worker is still a
`SwingWorker`, run through its own `run()`, so `publish`/`process`, `done()` and
`cancel(true)` (which interrupts whichever thread runs it) behave as before, and D-21's
cancel-on-replace is unchanged. It starts `FileContent`'s tail worker, each of
`MergedTailer`'s per-file workers, `PlainTextView`'s follower and `LiveContent`'s source
worker. `FollowThreadsTest` follows twelve files (six tabs and a six-file merged view)
and then loads another.

One-shot workers (a file's load, a merged load and re-merge, file chooser previews,
review export, plugin search and download) stay on `execute()`. They end by themselves,
so the worst case is a short wait for a free thread, and the shared pool keeps many of
them (a restored session opening twenty tabs) from all reading the disk at once.

### D-23 · New versions are found on GitHub's releases list · Adopted

UC-18 tells the user about new versions. Releases are already published on GitHub by the
Release workflow, so that list is the source of truth and nothing else needs publishing.

**The decision.**
- `UpdateCheck` (core) asks `https://api.github.com/repos/benlazaro/clouseau/releases`
  (unauthenticated, 10-second timeouts, `User-Agent: Clouseau/<version>`) and picks the
  newest release newer than the running one. Drafts are skipped, and so is the rolling
  `edge` pre-release, whose tag isn't a version. Versions compare as Semantic Versioning
  (`0.10.0-alpha` > `0.9.0-alpha`, `1.0.0` > `1.0.0-rc.1`). Pre-releases are offered only
  to a pre-release, so a stable user isn't offered an alpha. The list, not
  `/releases/latest`, is read because `latest` never returns a pre-release, and every
  release so far is one. A `-SNAPSHOT` or unversioned build is a development build and is
  never compared.
- `UpdateNotifier` (ui), owned by `WindowManager`, checks five seconds after the windows
  are shown and then on an hourly timer, but only when `update.last.check` in
  `settings.json` is a day old, so restarts don't add requests and sleep doesn't skip a
  day. The check is a one-shot `SwingWorker` (`execute()`, D-22). A newer release shows a
  modeless notice owned by the last active window; Skip This Version saves
  `update.skipped`, and later automatic checks ignore that version and anything older.
  Failures are logged at INFO and otherwise silent. Help → Check for Updates… runs the
  same check at once, ignoring the setting, the day limit and the skipped version, and
  answers every outcome.
- `update.check` (default true) turns the automatic check off.
- The jlink image needs `java.net.http` for `HttpClient`, which this adds to the
  runtime's module list. (Maven Central and Nexus plugin search used it already, and
  were missing it in release builds.)

**Rejected:**
- *Self-update* (download and replace the install): the portable zip can live anywhere,
  including a read-only folder, and replacing a running JRE's files is platform-specific.
  The release page is one click away.
- *A version file on the GitHub Pages site*: one more thing to keep current on each
  release, when the releases list already is.
- *Checking on every start*: a user who restarts often would hit GitHub's anonymous rate
  limit (60 requests an hour per IP, shared with everyone behind the same NAT).

*Considered:* virtual threads. Follow loops block in `WatchService`, file reads and, for
SSH and plugin sources, socket reads inside libraries that may hold monitors and pin a
carrier thread; there are few enough follow loops that platform threads cost nothing worth
saving. A bounded pool was rejected: any bound brings the hang back one file later.

### D-24 · Saved SSH connections are sign-ins with logs under them · Adopted

The SSH dialog used to save one entry per log, each carrying the whole sign-in (host, port,
user, method, password), with names kept per host. Changing a password meant changing every
log on the server, two accounts on one machine couldn't be told apart in the list, and the
form mixed a server's details with one log's.

**The decision.**
- `SshSaved` (core) is the model: a `Connection` is one sign-in (user, host, port, how to
  authenticate) with an optional name and its `Log`s (path, parser). A connection is
  identified by user + host (any case) + port (`key()`); the method is a setting of it.
  Names, when given, are unique. `toString` leaves secrets out.
- `AppPrefs` stores them under `ssh.connections`, logs nested in their connection, secrets
  encrypted by `CredentialStore`. The first read with no `ssh.connections` converts
  `ssh.favorites` and `ssh.hostNames` (`SshSaved.fromFavorites`): logs with the same user,
  host and port become one connection, signing in as the first did; a host's name goes to
  its first connection, and any other on that host gets "name (user)". The old keys are left
  as they were, so an older build still finds its own entries.
- The dialog (`SshConnectionDialog`) has three modes: a connection (its fields, **Save**), a
  log (its connection read-only, its fields, **Connect**, which saves the log first) and a
  new connection (both, **Save this connection**, **Connect**). Saving a connection into the
  user, host and port, or the name, of another is refused with the reason. A new connection
  whose user, host and port are saved already is that connection: its log is added, and a
  different sign-in is offered as an update.
- Folds are remembered by connection key (`ssh.savedCollapsed`: `c:<key>`, `f:<key>\n<folder>`).

**Rejected:**
- *A server as the host alone*, with user and credentials per log: the server form couldn't
  hold the sign-in, which is what you'd want to change in one place.
- *Offering to replace another connection on a clash*: it would delete that connection and
  its logs as a side effect of editing a username.

### D-25 · Right-click menus act on what they were opened on · Adopted

A right-click menu offers what acts on the thing under the mouse (rows, a tab, a
chip, a saved item) and nothing wider. The row menu used to repeat Reload File,
Clear Table…, All Notes… and Clear All Highlights…, which act on the whole tab; they now live only in the
menu bar, where every action can be found, each with a shortcut (Clear Table… gets
`Ctrl+Shift+K` for this). Rejected: keeping them for mouse users (the menu bar is one
click away and shows their shortcuts), and moving them to the filter bar (Clear Table
would sit beside Clear All Filters and read as a filter, which "a clear sits with what
it clears" rules out).

### D-26 · Highlighters name roles, and every one that applies is layered · Adopted

A `LogSyntaxHighlighter` used to return RGB colors, and the detail panel used the first one
that accepted the message. So a plugin's colors were the same in Dark and Light (a yellow
that reads on dark is lost on white), and two highlighters couldn't share a message: hex
bytes with an HL7 segment inside got one or the other, in PF4J's load order.

Now `highlight` returns `Span(start, end, Role)`, where `Role` is one of ten kinds of
text: KEY, STRING, NUMBER, LITERAL, KEYWORD, OPERATOR, PUNCTUATION, MUTED, ACCENT and
ERROR. Each theme colors every role (`Clouseau.syntax.<role>`), in hues no level or
detail label uses, at 4.5:1 or more on the detail pane. ACCENT is also drawn bold: it marks
what to find among the rest (the app's own frames, a `toString()`'s class names), and its
color alone was only just apart from the others around it. Every enabled highlighter that
accepts the message marks what it recognizes, and `SyntaxLayers` (core) layers them:
where spans overlap, the narrower wins, so a token inside a larger region keeps its role
whichever highlighter found it; among equal widths, the earlier highlighter wins.

The change broke the API on purpose (alpha): `ColorSpan` is gone, with no fallback for
old plugins. To make such breaks visible, the API has its own version,
`ClouseauApi.VERSION` (0.2.0), which PF4J checks a plugin's `Plugin-Requires` against.
Rejected: keeping RGB beside roles (the Dark/Light problem stays for every plugin that
uses it); an open set of role names (themes couldn't color names they don't know);
choosing between overlapping spans by load order (it isn't stable across installs);
letting a highlighter hand regions to others (more API than layering, and layering
already covers payloads that sit side by side).

### D-27 · The plugin API is released on its own, with its own version · Adopted

Plugins compile against `clouseau-api`, but releases published only the app, so a plugin
author had to build the API from this repository. Now the API module's version is
`ClouseauApi.VERSION` (its build script reads the constant, so code, jar and POM agree), and
the API Release workflow publishes `com.droidenx.clouseau:clouseau-api` on `api-v*` tags: the
jar, sources, Javadoc and POM, attached to a GitHub release that is never Latest (and a pre-release while the API is 0.x,
since GitHub otherwise shows the only full release as Latest even when told not to). It is
released only when the API changes, because a published version can't be replaced, and many
app releases can share one API version. The group is under `com.droidenx`, the domain the
packages already use, so Maven Central can verify it. The POM declares no dependencies (PF4J
is `compileOnly`, and the root build's SLF4J is left out), so a plugin gets nothing it
doesn't ask for. The jars are signed, and the workflow uploads them to Maven Central through the
Central Portal API before it creates the GitHub release, waiting for Central's checks so a
rejected bundle fails the run first. The deployment is user-managed: it waits in the Portal until
someone publishes it, the last chance to look before a version that can never be replaced.

Rejected: one version for the app and the API (every app release would be an API release,
and a plugin's `Plugin-Requires` would break on app releases that changed nothing it uses);
JitPack (it versions by Git tag, which can't follow a separate API version); GitHub
Packages (Gradle needs a token even to download from it).

### D-28 · Open in IDE through the IDE's own server, not a plugin of ours · Adopted

A stack frame names a class and a file (`com.acme.OrderService`, `OrderService.java:42`), not
a path on disk, and the log is often from another machine, so Clouseau can't know where the
file is. The IDE does: it has the project open. So a frame becomes a path relative to a
source root (`com/acme/OrderService.java`, the class's package as folders plus the file the
frame names, which also covers Kotlin's `FooKt` in `Foo.kt`), and the IDE looks it up.

- **JetBrains IDEs** run a built-in web server on `localhost`, port 63342 (the next free
  one, up to 63352, when several are open). Its `GET /api/file?file=<path>&line=<n>` finds
  a relative path under any open project's module source and content roots, opens it and
  answers 200, or 404 if no project has it. `JetBrainsIde` (core) tries every port, so
  whichever IDE has the project opens it. The request carries `Origin: http://localhost:<port>`:
  the IDE trusts localhost origins, and asks the user "allow?" on every request that has no
  origin at all. Since IntelliJ 2026.2 the service is JetBrains' IDE Remote Control plugin
  (`com.intellij.remoteControl`, on the Marketplace), no longer bundled. An IDE without it
  answers 404 to everything, so an IDE that answers 404 is asked again with no file: the
  service answers that with its own error (a missing parameter), the IDE alone with 404,
  and Clouseau then says to install the plugin. The same request also takes a full path,
  and opens it even when no open project has the file. The plugin, unlike the built-in
  service before it, answers 200 at once whether or not it finds a relative path (checked
  against IntelliJ 2026.3: a path no project has gets 200 and nothing opens), so a 200 to a
  relative path proves nothing and only the first IDE is asked. So the file is looked up in
  the source folders (below) first and sent by its full path, which opens reliably and
  needn't have its project open: a user with dozens of projects sets nothing up. A file the
  folders don't have is looked up in the folders of the IDE's open projects (from
  `recentProjects.xml`, below) that the source folders don't already cover, indexed the
  same way, so a project kept elsewhere is found too. A file neither has is JDK or library
  code: the IDE's `/api/file` searches only project source and content roots, never
  libraries or the JDK, so asking would get a 200 and open nothing. It isn't asked, and a
  toast says the file isn't in the user's projects (the IDE is asked with no file first, so
  a missing plugin still gets its message). Only when the open projects can't be read does
  a missed file go by its relative path, with a toast saying the IDE was asked, since
  Clouseau can't tell whether it found it.

  A file whose project isn't open in the IDE opens there as a loose file, with none of the
  IDE's navigation, search or highlighting: no better than a text editor. So before sending
  a full path, Clouseau checks that the file's project is open, and if it isn't, says which
  project to open (the IDE's recent project that holds the file, else the nearest folder
  with `.idea` or `.git`) and offers Open File Anyway. The IDE's server can't say which
  projects are open (it answers 200 to any file, and its static file server needs a token),
  so `JetBrainsProjects` (core) reads the IDE's own `options/recentProjects.xml`: each
  project's folder, with `opened="true"` on those open now. The IDE writes it as projects
  open, close and are activated. `opened` also stays set after the IDE exits (to reopen
  them), so only the running IDE's file counts: the config folder for the version its
  `/api/about` gives, and of those the one naming its build (`IU-263.7307.200`), else its
  product. A file that can't be found or read (a custom `idea.config.path`) means "can't
  tell", and the file is opened.

  The IDE comes to the front for a file in one of its open projects, but a file whose
  project isn't open (opened anyway) it opens in its last window without asking for the
  foreground (its taskbar button doesn't even flash). So after a 200 to a full path, `Foreground` (core)
  brings it forward: the IDE's process is the one listening on the port that answered
  (`netstat -ano` on Windows, `lsof` elsewhere), and a short helper process raises it,
  started by Clouseau, which is in front when the user clicks and so may pass the foreground
  on. Windows: PowerShell calling user32's `SetForegroundWindow` on the process's main window (about 0.7 s, most of it compiling the call; `WScript.Shell.AppActivate(<pid>)` finds no window for the IDE's process). macOS:
  `open -a <bundle>`, the `.app` the process runs from. Linux: `wmctrl`, else `xdotool`, if
  installed, on X11 or XWayland; Wayland desktops don't let one app raise another's window,
  so there the toast is all. The IDE's name for the toast is from its `/api/about`. Rejected:
  `jetbrains://…/navigate` links (the JetBrains Daemon that IntelliJ 2026.3 installs for them
  only forwards them to the Toolbox App, so they do nothing without it); the IDE's command
  line (`idea64 <project> --line N <file>`, which would also open the project in its own
  window, failed to reach the running IDE in testing); a native call
  (`AllowSetForegroundWindow`) needs JNA or Java 22's FFM.
- **VS Code and Cursor** take only a full path, through their `vscode://file/<path>:<line>`
  and `cursor://file/…` links (`Desktop.browse`, so no `code` on the PATH and no shell).
- **The source folders** are those listed in Settings → Source Code, or, when the list is
  empty, the usual places people keep projects that exist in the home folder (`~/git`,
  `~/src`, `~/repos`, `~/IdeaProjects`, …), so a typical setup needs nothing. `SourceFolders`
  (core) walks them once (skipping build output, dependencies and version control folders,
  at most 24 levels deep) into an index of source files by name, and a lookup takes the
  first file whose path ends with the relative path: an earlier folder first, then a main
  source before a test's, then the shallower. A miss, or a file deleted since, walks again,
  at most every 30 s, so new files are found without walking on every click for a JDK
  frame. The index is in memory only: a folder of a few dozen projects walks in well under
  a second.

Rejected: an IDE plugin of our own (one more thing to install and keep working across IDE
versions, when the IDE's own server does the job); the IDEs' command-line launchers
(`idea --line 42 <file>`: they need the full path and the launcher's location, which differ
by install, Toolbox or not); a command template for any editor (quoting and Windows `.cmd`
launchers make it fragile; easy to add later if asked); turning every `File.java:42` in a
message into a link (only frames say which package the file is in).

### D-29 · Auto-highlights (highlight rules) are global, derived, and matched as rows arrive · Adopted

UC-3 step 4: a user who always looks for the same things (an `OutOfMemoryError`, one
service's logger, timeouts at WARN or above) colors them once, as rules, instead of
searching and highlighting in every log. The app calls them **auto-highlights** (Tools → Auto-Highlights…), a name that says what they do; the code calls one a highlight rule.

- **Model.** A `HighlightRule` (core) is text (plain or a regular expression, match case
  or not), where to look (any column, the message, logger, thread, or one field), an
  optional lowest level and a palette slot (D-15), and can be turned off. Empty text matches
  on the level alone; a rule with neither, a bad pattern or a field with no name doesn't
  apply. `HighlightRules` (core) is the rules that apply, compiled; the first that matches an
  entry gives its slot. A continuation line is matched as text (Any or Message only) against
  its entry's level, colors itself, and colors its entry if no rule colored the entry
  itself, so the entry is found even when the filters hide its trace. `HighlightRules.Scan`
  applies this to entries in ordinal order, emitting hits in ascending order.
- **Global.** One list for the whole app, in `<data>/highlight-rules.json`
  (`HighlightRuleStore`, core; read and written by `HighlightRuleSet`, ui), like themes and
  parsers rather than notes: rules describe what the user looks for, not one file. A change
  goes to every tab through `WindowManager`, only when what matches changed (not for a rule
  still incomplete as it's typed).
- **Derived, not saved per file.** Rule hits live in the tab's `LogTableModel`: an ascending
  list of ordinals with each one's slot, 8 bytes a hit, beside the manual highlights' map.
  They aren't written to the notes sidecar or review bundles: a colleague has their own
  rules, and saving would freeze an old rule's result into the file. The painted color is
  the manual highlight, else the rule's (`getRowColor`); the row menu, the find bar's
  swatches and Clear act on manual highlights only (`getHighlight`), so Clear All doesn't
  remove what a rule would paint again.
- **Matched as rows arrive.** Every load, follow and live append already hands its entries
  to the model on the EDT, so the model feeds them to its `Scan` there (as cheap as the
  filter test it does on them already); a continuation line in a later batch repaints its
  entry. A whole-tab match runs in the background on the model's own `clouseau-rules`
  thread (reading an indexed file through `EntryRows.scan`, sequentially, like Find) when the
  rules change, when a merged view loads, and from the first entry a re-merged tail touches
  (D-17); rows keep their old rule colors until it installs. While it runs, appends wait for
  it; it then catches up on rows added meanwhile, on the EDT if few, else with another
  scan. Trimmed live entries take their hits with them.
- **The highlight bar** counts and steps through rule hits like manual ones, per color. The
  model caches its counts and the highlighted rows (an `int[]`, binary-searched for the
  position and the next row) until the rows or highlights change, since a rule can mark a
  large part of a big file. Clear All shows only while the tab has manual highlights (a
  disabled button with no reason in sight read as a bug), and **Auto-Highlights…** shows while rules
  color any rows, opening the Auto-Highlights window, as a chip's menu does (**Edit Auto-Highlights…**): turning a rule off is how
  its colors go. A chip's Clear item is disabled when the color is only a rule's.

Rejected: applying rules as ordinary saved highlights (they'd fill sidecars, travel in
bundles, and couldn't be turned off cleanly); painting at render time only (fast, but the
highlight bar couldn't count or step through rows not yet drawn); per-parser rules (more
UI, and a text rule rarely depends on the format; can be added as an optional condition);
reusing the filter bar's conditions as rules (a filter's conditions combine differently
from "the first rule wins", and most rules are one text).

### D-30 · Received logs are a built-in live source that reads text only · Adopted

UC-20: apps, devices and containers that send their log instead of writing a file.

- **A `LogSource`, not a new kind of tab.** `NetworkLogSource` (core) implements
  `ConnectingLogSource` (connected once the port is bound), and `NetworkSourceProvider`
  (ui) is a `LogSourceProvider` that isn't a PF4J extension. So the settings form
  (`SourceSettingsDialog`, given its own title, **Listen** button and a note), remembered
  values, the connection dot, Reconnect, the entry limit and sessions (`Kind.SOURCE` with
  the provider's class name; `MainFrame.sourceProvider` finds the built-in one first) all
  come from the plugin-source path (D-14, D-20), with no new session kind and no API
  change. It has its own item, File → Open TCP/UDP Listener…, after Open via SSH…, and isn't
  listed with plugin sources. Its tab is named after the source (`TCP :5140`), not the provider.
- **Text only, never Java serialization.** Log4j's `SocketAppender`/`SerializedLayout` and
  Logback's `SocketAppender` send serialized Java objects; deserializing untrusted bytes is
  a remote-code-execution hole (Log4j's own `SocketServer` was CVE-2017-5645), and
  filtering classes would be a lasting maintenance burden. The receiver reads UTF-8 text,
  bad bytes replaced, and leaves the format to the parsers; senders use a JSON or syslog
  layout.
- **Framing.** TCP: LF-ended lines (a CR before it dropped), and RFC 6587 octet counting,
  recognized only as a count without leading zeros, a space and a valid `<PRI>`, so an
  ordinary line beginning with a number isn't swallowed as a frame. UDP: one message per
  datagram. A message of several lines is passed line by line (later lines become
  continuations, as in a file), lines from several senders one at a time and each whole.
- **Bounded.** A line is cut at 1 MB, at most 64 TCP senders at once (more are closed on
  accept), and the tab's entry limit (D-7) bounds what's kept; nothing is written to disk.
- **This computer only by default.** `Listen.LOCAL` binds 127.0.0.1 and, if it can, ::1
  (Windows resolves `localhost` to ::1 first, so binding only 127.0.0.1 would miss senders
  that use the name; binding the wildcard and filtering by address would raise a firewall
  prompt and expose the port). `Listen.ALL` binds the wildcard address. The form stores the
  choice as its label; anything but the "any computer" label (or `ALL`) reads as local, so a
  damaged or reworded value fails safe.
- **Only while the tab is open**, which keeps it within the "not a server" non-goal: there's
  no background listener, and a restored session listens again only when its tab loads.
- **Errors.** A taken port is `PortInUseException`, which `LiveContent` words for the user;
  a refused bind (a port below 1024 without rights) keeps the system's message. Both reach
  the tab's message card with Reconnect, as any source failing before its first line.

Rejected: a dedicated receiver dialog and tab kind (duplicates D-20's machinery);
binding the wildcard by default (exposes the port and prompts the firewall for the common
local case); accepting serialized events behind an allow-list (see above); TLS and per-sender
columns (not needed for the local case; can come later as settings).

### D-31 · On Windows, a `data` folder next to the app makes it portable · Adopted

Until 0.18 the Windows zip always kept its data in `<install>/data/`, so an upgrade
(unzipping the new version elsewhere) lost settings unless the user copied the folder
across, and an install under `C:\Program Files` couldn't write at all. Now the Windows image
uses `~/.clouseau`, as macOS and Linux do, unless a `data` folder exists next to
`Clouseau.exe` (`AppDirs.resolve`). Existing installs already have that folder, so they stay
portable and nothing moves without the user doing it.

- **The folder is the switch, not a setting:** settings live in the data folder, so they
  can't say where it is. Settings → Data Folder only shows the folder in use and, in the
  Windows image, how to switch (create or empty the `data` folder, with Clouseau closed).
- **Windows only.** A `data` folder inside `Clouseau.app` would break the macOS signature,
  and the Linux image already gets `~/.clouseau` from its launcher option.
- **Credentials don't travel.** `CredentialStore`'s key comes from `machine-id` plus the OS
  user name and home folder, so a portable copy started elsewhere keeps everything but its
  saved passwords. Deliberate: a lost USB stick shouldn't give out working passwords.

Rejected for now: a Move action in Settings that copies the data at the next start (most
users never switch, and a safe move needs a pending-move flag outside both folders, a
restart and handling for a target that can't be written); `%LOCALAPPDATA%\Clouseau` (the
Windows convention, but `~/.clouseau` is the same on every platform and in the guide).

### D-32 · Plugins are found by name on Nexus and by a list on Maven Central · Adopted

Browse used to search the whole repository, so "logfmt" on Maven Central returned any Java
library and finding a plugin meant knowing its coordinates (formerly G-15). Now it opens on
the repository's Clouseau plugins.

- **Naming convention, as Maven's:** `clouseau-<name>-plugin` is kept for this project's
  plugins (group `com.droidenx.clouseau`); everyone else uses `<name>-clouseau-plugin` under
  their own group. The artifact name is also the `Plugin-Id`, and the example plugin follows
  it (`logfmt-clouseau-plugin`). `PluginCatalog` (core) holds the rule.
- **Nexus by name.** Nexus's search is current and takes wildcards, so in-house plugins list
  as soon as they're deployed, with nothing to register.
- **Maven Central by a list.** Central's Solr search (`search.maven.org`) can't do it: its
  index is far behind (in Nov 2026 it had PF4J at 3.13.0, from Nov 2024, and no
  `clouseau-api` at all) and it refuses a leading wildcard, so `a:*-clouseau-plugin` fails.
  The newer search on central.sonatype.com is an internal API behind Cloudflare, which
  turns away non-browser clients. So the project keeps `plugins.json` in the repository,
  authors add theirs by pull request (as Obsidian's community plugins are listed), and
  Browse reads it from `raw.githubusercontent.com` and asks repo1 for each plugin's
  `maven-metadata.xml`, which is always current, so a new release needs no new pull request.
  The list also says what each plugin adds, which gives Browse its Adds column and lets
  typing `source` find the sources.
- **Installed is read from file names** (`<artifact>-<version>.jar`, how Browse saves them),
  not from PF4J, because a plugin's ID needn't match its artifact; the convention asks that
  it does.

Rejected: checking each candidate's POM for a `clouseau-api` dependency (Gradle doesn't
write `compileOnly` dependencies to the POM, so a plugin built like the example would
fail it); a shared group for every plugin (authors publish under their own); reading every
candidate JAR's manifest (a download per result).

### D-33 · Plugin updates are found where each plugin came from, and offered, never applied · Adopted

UC-18 tells the user about a new Clouseau; plugins get the same, through the same setting.

- **Where to look.** A JAR doesn't say which repository it came from, so Browse records it on
  install: `plugins.origins` in the settings, by artifact name, with the repository's name
  and the group. A plugin put in the folder by hand is checked against Maven Central only if
  `plugins.json` names it; anything else isn't checked (a guess could offer someone else's
  artifact under the same name). The installed version is read from the file name, as Browse
  does (D-32).
- **When.** 5 s after startup and then daily (`UpdateNotifier`'s timers, but its own clock,
  kept in memory: a restart checks again, which costs one request per installed plugin), and
  whenever the Plugin Manager opens. Development builds check too, unlike Clouseau's own
  check, because a plugin's versions don't depend on the build. Off with UC-18's setting.
- **How it shows, quiet to loud.** The row in Installed: the new version and a green update
  arrow (`Clouseau.status.ok`, on a selected row too) left of the trash can's spot, centered on
  the row as the trash can is, drawn on every row with an update, not only under the mouse; clicking the arrow updates the
  plugin as **Update to …** in its details does (one update at a time); a count on Tools → Plugins… and on the Installed tab; and one
  notice for all plugins at once, shown only when a version is newer than the one the last
  notice named (`plugins.update.notified`), so Later means "until there's something new".
- **Never applied by itself.** A plugin is code running in Clouseau, and a new version may
  need a newer plugin API; the user always clicks Update, which swaps the JAR as Browse's
  Update does (the old one unloaded and deleted first).

Rejected: updating automatically (see above); a notice per plugin (several updates would stack
windows); saving the found updates between runs (a check at startup is cheap and can't go stale).

### D-34 · Formatted JSON and toString() collapse; the structures come from the highlighters · Adopted

A pretty-printed payload can run to hundreds of lines, most of them not what the user is
looking for. Section 6.5 describes the behavior; the choices behind it:

- **The highlighter says where the structures are**, not the formatter and not a scan for
  brackets in any text. Formatters run one after another, so offsets from an earlier one are
  wrong once a later one has changed the text; highlighters already read the final text and
  are layered. Only a format's own parser knows which brackets are structure (a `(` in a log
  line usually isn't), and turning a format's button off takes its chevrons with it.
- **Drawn without the hidden text**, rather than hidden inside the `JTextPane` (zero-width
  views): the document then holds what's on screen, so find marks, source links, selection and
  wrapping work unchanged, and only copying needs to put the hidden text back.
- **Chevrons painted in the label column**, not a row header beside the scroll pane: the
  message's hanging indent leaves that column empty on every line but the first, where the
  padded label leaves room, so nothing moves when a message can collapse.
- **Remembered by opening bracket, for the entry shown.** Carrying folds to the next row by
  path (`$.payload.items`) was considered and left out: rows of one stream usually differ in
  shape, and a new entry opening in full is predictable.
- **Find counts hidden matches and opens one when it goes to it**, as IDEs do. It searches the
  whole text, which stays the same as structures open and close, and maps a match to the
  document only to mark it. Opening every structure that holds a match when a search starts
  (the first version) opened far more than the user looks at; opening on every redraw would
  undo the user's own collapse.
- **Built in only, for now.** `Folds` (core) is internal; the plugin API gets it (section 10)
  once a release has shown the shape is right, since an API version on Maven Central is
  permanent.

Rejected: collapsing big messages by default (a log line is read once, and hiding part of it
by default would hide what someone came to see); a fold for every multi-line bracket in any
text (stack frames' `(Foo.java:42)` and prose would get chevrons).

### D-35 · A plugin is checked by the app itself, headless, against a sample log · Adopted

Writing a plugin meant building the JAR, dropping it in the plugins folder and looking at
the window, and the mistakes that matter most don't show there: a parser that isn't
thread-safe gives wrong rows only under load, one that moves times with an offset is off by
hours only for some users, a fat JAR's extensions are silently not found. A coding
assistant can't look at the window at all, and works best in a loop of build, check, fix.

- **`--check-plugin <jar> [<sample>]`, in the app.** Handled first in `ClouseauApp.main`,
  headless, before the single-instance check, so it runs alongside an open Clouseau and
  shows no window. `PluginCheckCommand` (ui) copies the JAR to a folder of its own and loads
  it through `ClouseauPluginManager`, so loading is exactly the app's (PF4J, the API version
  check, the plugin class loader); `PluginCheck` (core) checks the JAR and runs the
  extensions. The app rather than a test library for plugin authors: it needs no new
  published artifact, and what it checks is the real loading, not a copy of it.
- **What it checks** is the contract the API's Javadoc states, each rule one that a plugin
  can break without noticing: the manifest, the JAR's name, `extensions.idx`, bundled API or
  PF4J classes; for a parser, what it reads of the sample, exceptions and nulls, entries
  without times or levels, `parse(line, writtenIn)` (a time with an offset must not move
  between two zones; a zoneless one should), the same entries from 8 threads at once, the
  lines auto-detection gives a built-in first, and `canParse`'s speed; for a formatter or
  highlighter, exceptions, nulls, spans past the text, and calls slow for the EDT; for a
  source, its settings. A source is never created or opened: that may connect somewhere.
- **Against the bundled parsers only,** not the user's `parsers.json`, so two people get the
  same report for the same JAR.
- **Plain text,** each line `OK`, `WARN`, `FAIL` or `NOTE`, ending `Result: N problems, M
  warnings`; exit code 0 when nothing failed, 1 when something did, 2 for bad arguments. A
  person and an assistant read it alike, and a build can fail on it. Extensions are called
  unguarded, so every failure is reported rather than logged.
- **Windows launcher.** The release's `Clouseau.exe` is a GUI launcher with no console, so
  the check is documented with the Edge JAR (`java -jar clouseau-edge.jar --check-plugin …`).

Rejected: a `clouseau-plugin-test` library for plugin tests (another artifact to publish and
version, and it would test a copy of the loading); checking with the user's own parsers.

## 10. Planned features

Accepted in the use cases: none at the moment (UC-17, sessions, and UC-18, new-version
notices, are built).

**Ideas, not yet accepted.** Kept for later, until a user asks for one or the need shows
up in practice; each needs a use case before it is built.

- **Folding framework frames:** collapse a run of framework frames (with its `... N more`)
  into one line such as `› 37 framework frames`, opened with a click. JSON and `toString()`
  structures collapse already (D-34), so this is one more `Folds.Source`, from the runs of
  `FRAMEWORK_FRAME` lines `StackTrace.lines` (core) gives; but a fold of lines rather than of
  brackets, and what Open in IDE does with a hidden frame, need deciding first.
- **Folds for plugins:** a `LogSyntaxHighlighter.folds(String)` default method and a `Fold`
  class in the API (minor version bump, not breaking), so a plugin's format (an HL7 segment
  group, XML) can collapse too. Waits until D-34's shape has been used in a release.
- **Same file twice:** open one file in two tabs with different filters (for example
  errors only next to everything). Needs an exception to "one tab per file" (UC-15).
- **Synchronized selection:** selecting an entry in one tab moves other tabs to the same
  moment (corrected time, D-17), optionally scrolling them together.
- **Linked filters:** a filter change in one tab also applies to the tabs linked to it,
  per filter (for example a shared time range with separate levels).
- **Diff two logs:** a good run against a bad one. Normalize what always changes
  (timestamps, IDs, numbers) into message templates and show what only one side has, or
  has far more of.
- **Time range quick presets** (formerly G-12): the Time popup (6.4) takes typed times, a
  span from the other end (`+5m`) and a line's time, but has no presets. A Quick row
  could offer *Last 5 min*, *Last 15 min* and *Last hour*, counted back from the tab's last
  entry rather than the clock (a static log ends in the past), and *±1 min of selected
  row*, disabled with no selection. While following, "last" would move with the newest
  entry only when the preset is applied again; a range that slides by itself would need
  its own decision.

## 11. Known gaps

Places where the code differs from this design. Together they're the technical roadmap.
Remove an entry once it's fixed.

G-9 (one tab class doing everything) was closed by D-21; `MainFrame` (about 1,600 lines)
is now the biggest UI class.

G-15 (finding plugins, not any artifact) was closed by D-32. No other gaps are open.

