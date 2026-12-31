# Clouseau

*Pronounced kloo-ZOH.*

**A fast, modern desktop log viewer for engineers.**

Open logs of any size, merge the logs of several services into one timeline, filter in milliseconds, and hand your annotated findings to a colleague in one file. Free and open source, for Windows, macOS and Linux.

[![Latest release](https://img.shields.io/github/v/release/benlazaro/clouseau?include_prereleases&sort=semver&label=release)](https://github.com/benlazaro/clouseau/releases)
[![Downloads](https://img.shields.io/github/downloads/benlazaro/clouseau/total?label=downloads)](https://github.com/benlazaro/clouseau/releases)
[![Edge build](https://github.com/benlazaro/clouseau/actions/workflows/edge.yml/badge.svg?branch=main)](https://github.com/benlazaro/clouseau/actions/workflows/edge.yml)
[![Release build](https://github.com/benlazaro/clouseau/actions/workflows/release.yml/badge.svg)](https://github.com/benlazaro/clouseau/actions/workflows/release.yml)
[![Last commit](https://img.shields.io/github/last-commit/benlazaro/clouseau)](https://github.com/benlazaro/clouseau/commits/main)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Gradle 8.14](https://img.shields.io/badge/Gradle-8.14-02303A)
[![License MIT](https://img.shields.io/badge/License-MIT-green)](LICENSE)

**[⬇ Download](#download)** · **[User Guide](https://benlazaro.github.io/clouseau/guide/)** · **[For developers](https://benlazaro.github.io/clouseau/guide/developers.html)**

![Main view](site/screenshots/main-view.png)

*Level colors, row highlights with the bar for jumping between them, and the detail panel pretty-printing a JSON payload.*

### Why Clouseau

- **Big files are fine.** A million-line, 125 MB log opens in under 50 MB of memory, and level, logger and time filters answer in milliseconds.
- **One timeline across services.** Merge the logs of several services or servers, in different formats and timezones, and follow a request from one to the next.
- **Findings you can hand over.** Note lines as you investigate, then send the log and your notes to a colleague as one file.
- **Live logs, local or remote.** Follow a file like `tail -f`, or a server's log over SSH, without losing lines when it rotates.

---

## Screenshots

![Merged view](site/screenshots/merged-view.png)

*Three services' logs, in two formats, interleaved into one timeline. The **Source** column shows which file each line came from.*

![Main view in the Light theme](site/screenshots/main-view-light.png)

*The Light theme. Switch any time with **View → Theme**.*

---

## Features

- **Any file size** — every file is indexed on disk rather than loaded into memory, at about 29 bytes of heap per line, so a 1M-line, 125 MB log uses under 50 MB. Lines are never dropped from a file you open. [More](https://benlazaro.github.io/clouseau/guide/opening-files.html#large-files)
- **Multi-format parsing** — Log4j pattern, Spring Boot, JSON lines (Logback, ECS, Serilog, pino, zap and more) and syslog built in, auto-detected on open; add your own formats in the parser editor, without code. [More](https://benlazaro.github.io/clouseau/guide/parsers.html)
- **Merged views** — open several logs as one timeline, interleaved by timestamp: the rolled files of one app, or the logs of several services. Formats can be mixed, each file can have its own parser and timezone, and a file whose clock is off can be shifted into place. [More](https://benlazaro.github.io/clouseau/guide/merged-views.html)
- **Several windows** — move tabs into their own windows to watch logs on more than one monitor; a moved tab keeps following without reloading. [More](https://benlazaro.github.io/clouseau/guide/opening-files.html#several-windows)
- **Pick up where you left off** — Clouseau reopens your windows and tabs, with their filters, the next time it starts, and named sessions keep one set of logs per project to switch between. [More](https://benlazaro.github.io/clouseau/guide/opening-files.html#picking-up-where-you-left-off)
- **Compressed files** — open `.gz` and `.zip` files directly; for a zip with several logs, tick the ones you want, in separate tabs or merged. [More](https://benlazaro.github.io/clouseau/guide/opening-files.html#compressed-files)
- **Plain text fallback** — a file no parser recognizes opens as plain text, with an offer to create a parser for it. [More](https://benlazaro.github.io/clouseau/guide/opening-files.html#files-no-parser-recognizes)
- **Filtering and Find** — by level, logger, field, time range and text, combined; level, logger and time filters take milliseconds even on a million lines. `Ctrl+F` searches every column. [More](https://benlazaro.github.io/clouseau/guide/reading-and-filtering.html)
- **Highlights** — color-code rows for triage and jump between them by color, by hand or with auto-highlights that color every matching row in every log, live rows included. [More](https://benlazaro.github.io/clouseau/guide/reading-and-filtering.html#highlights)
- **Detail panel** — the full entry with its stack trace, with framework frames dimmed so your own code stands out, and JSON payloads and objects' `toString()` (Lombok, Kotlin data classes, records) pretty-printed and syntax-highlighted, with each object and list collapsible. [More](https://benlazaro.github.io/clouseau/guide/reading-and-filtering.html#the-detail-panel)
- **Jump to the code** — click a stack frame to open that file at that line in IntelliJ IDEA (or any JetBrains IDE), VS Code or Cursor. [More](https://benlazaro.github.io/clouseau/guide/reading-and-filtering.html#jumping-to-the-code)
- **Notes** — annotate lines while you investigate; notes are saved next to the log and come back whenever anyone opens it. [More](https://benlazaro.github.io/clouseau/guide/annotations-and-review.html)
- **Review bundles** — `File → Export for Review…` packs the log (or every file of a merged view) and its notes into one `.zip` for a colleague, who opens it like any log. [More](https://benlazaro.github.io/clouseau/guide/annotations-and-review.html#exporting-for-review)
- **Follow mode** — tail a live file like `tail -f`, locally or over SSH; survives log rotation without losing rows. Remote tabs show whether they are connected and reconnect with `Ctrl+R`. [More](https://benlazaro.github.io/clouseau/guide/following.html)
- **Receive logs over the network** — listen on a TCP or UDP port and watch the lines an app, a device or a container sends: plain text, JSON lines or syslog, from this computer only unless you choose otherwise. Text only, never Java-serialized events. [More](https://benlazaro.github.io/clouseau/guide/following.html#receiving-logs-over-the-network)
- **Columns and layouts** — hide, reorder and size columns, and save named layouts. [More](https://benlazaro.github.io/clouseau/guide/reading-and-filtering.html#columns)
- **Themes** — Dark and Light built in, plus any FlatLaf theme you install, switched live. [More](https://benlazaro.github.io/clouseau/guide/settings.html#themes)
- **Plugins** — add parsers, formatters, syntax highlighters or live log sources. Browse the published Clouseau plugins (or your company Nexus) and install or update one with a click, or drop in a JAR. [More](https://benlazaro.github.io/clouseau/guide/plugins.html)

---

## Download

| | |
|---|---|
| **Windows** | [Latest release](https://github.com/benlazaro/clouseau/releases/latest) → `clouseau-<version>-windows.zip` |
| **macOS** | [Latest release](https://github.com/benlazaro/clouseau/releases/latest) → `clouseau-<version>-macos.zip` |
| **Linux** | [Latest release](https://github.com/benlazaro/clouseau/releases/latest) → `clouseau-<version>-linux.zip` |
| **Edge** | [⬇ clouseau-edge.jar](https://github.com/benlazaro/clouseau/releases/download/edge/clouseau-edge.jar), built from the latest commit on `main` |

Each release's zip is portable and brings its own Java runtime: unzip it and run the
launcher (`Clouseau.exe` on Windows). Clouseau isn't signed with a paid certificate, so
Windows and macOS warn you the first time you start it:
[Installing](https://benlazaro.github.io/clouseau/guide/installing.html) shows how to allow it
once, and how to upgrade without losing your settings. Releases before 1.0 are
pre-releases; from 1.0 on, upgrades keep your settings, sessions and notes, and the files
Clouseau writes stay readable. The plugin API has its own version, still 0.x, and may change
before its own 1.0; each API release says what changed
([For developers](https://benlazaro.github.io/clouseau/guide/developers.html)). The Edge build is a single jar for trying the newest changes; run it with
`java -jar clouseau-edge.jar` on Java 21 or later. Clouseau tells you when a new release
is out; [Settings → Updates](https://benlazaro.github.io/clouseau/guide/settings.html#new-versions)
turns that off.

## Getting started

Download Clouseau as above, then open a log with `File → Open File…` (`Ctrl+O`) or drag it onto the window. The [User Guide](https://benlazaro.github.io/clouseau/guide/) covers everything else.

To build Clouseau yourself or write a plugin, see [For developers](https://benlazaro.github.io/clouseau/guide/developers.html).

---

## License

MIT
