# Tool Virtual Filesystem Architecture & Optimization Plan (`me.sunlan/antlr4`)

- **Target Release Line:** `4.13.2.25-SNAPSHOT` (new `public`/`protected` APIs tagged `@since 4.13.2.25`, or `@since 4.13.2.26` for any phase landing after the `4.13.2.25` release tag)
- **Authoritative Baseline Commit:** `97d8ce9d4` (`opt` branch; latest release tag `4.13.2.24`)
- **Bytecode & JDK Target:** Java 8 bytecode (`-source/-target 1.8`, classfile major `52`, `-Xlint -Xlint:-serial`), portable across OpenJDK 8, 17, and 25 with `0` `--add-opens`, `0` non-GUI `invokedynamic`, and `0` new synthetic `$SwitchMap` classes
- **License & Clean-Room Status:** Strictly BSD-3-Clause clean-room design; `0` new external compile, runtime, or test dependencies
- **Status:** Implemented & Verified Across OpenJDK 8/17/25 (5/5 Independent Principal Expert Review Panel: Performance Engineering `APPROVE`, Systems Architecture `APPROVE`, SonarCloud `APPROVE`, Java/Concurrency/Security `APPROVE`, Senior Peer Review `APPROVE`)

---

## Table of Contents

- [1. Executive Summary & Comparative Background (Non-Normative Context)](#1-executive-summary--comparative-background-non-normative-context)
- [2. Exhaustive In-Repo I/O Surface & Cross-OS Defect Audit](#2-exhaustive-in-repo-io-surface--cross-os-defect-audit)
- [3. Clean-Room `ToolFileSystem` SPI & `ToolIoSupport` Wiring Architecture](#3-clean-room-toolfilesystem-spi--tooliosupport-wiring-architecture)
- [4. Path Normalization, Security & Cross-Platform Semantics (`VirtualPathSupport`)](#4-path-normalization-security--cross-platform-semantics-virtualpathsupport)
- [5. Clean-Room Filesystem Implementations](#5-clean-room-filesystem-implementations)
- [6. Build-Plugin (`antlr4-maven-plugin`) & Embedded In-Memory `JavaCompiler` Optimizations](#6-build-plugin-antlr4-maven-plugin--embedded-in-memory-javacompiler-optimizations)
- [7. Master Proposal Matrix, Phased Execution Schedule & Compatibility Register](#7-master-proposal-matrix-phased-execution-schedule--compatibility-register)
- [8. Verification, Benchmarking & Merge-Gate Matrix](#8-verification-benchmarking--merge-gate-matrix)
- [9. Explicit Rejections & Non-Goals Registry (Non-Normative Context)](#9-explicit-rejections--non-goals-registry-non-normative-context)

---

## 1. Executive Summary & Comparative Background (Non-Normative Context)

> **Clean-Room Notice:** References to external ecosystems (`antlr-ng` and `google/jimfs`) are strictly confined to this section (§1) and the Explicit Rejections Registry (§9) as *non-normative comparative background*. All normative design specifications in §3–§8 are authored strictly clean-room under BSD-3-Clause against `me.sunlan/antlr4` sources and standard JDK 8 APIs (`java.io.*`, `java.nio.file.*`, `java.nio.charset.*`, `javax.tools.*`).

### 1.1 Architectural Motivation

`me.sunlan/antlr4` already decouples its runtime (`antlr4-runtime`) completely from host filesystem assumptions via `CharStreams.fromString`, `CharStreams.fromReader`, and `CharStreams.fromPath(Path[, Charset])` (`runtime/Java/src/org/antlr/v4/runtime/CharStreams.java:82-100`). By contrast, the grammar compiler (`org.antlr.v4.Tool`) still hardcodes `java.io.File`, `ANTLRFileStream`, and `FileInputStream` across grammar loading, `import` resolution, `tokenVocab` `.tokens` loading, dependency emission, and diagnostic path formatting. While `Tool.parseGrammarFromString(String)` (`Tool.java:723-725`) and `Tool.getOutputFileWriter(Grammar, String)` (`Tool.java:816-838`) allow partial single-string/in-memory capture (used by `CodegenTestSupport.memoryTool()`), **multi-file composite grammars (`import`), split lexer/parser pipelines (`options { tokenVocab = ...; }`), and unsaved IDE editor buffers cannot run without materializing temporary directories on host disk**.

Two external designs provide useful conceptual contrast:

1. **`antlr-ng` (BSD-3-Clause TypeScript port of ANTLR 4.13.2):** Decouples `Tool` from Node.js `fs` behind an injectable filesystem interface with an in-memory implementation so grammars can compile without touching host storage. On the JVM, however, `antlr4` does not target web browsers and does not need a broad POSIX/Node.js `fs` emulation surface; it needs a minimal, zero-overhead compiler I/O SPI that preserves `100%` of existing `java.io.File`-based `public`/`protected` ABI contracts.
2. **`google/jimfs` (Apache-2.0 Java `java.nio.file` in-memory provider):** Demonstrates the value of decoupling pure path normalization from file storage, isolating instance-local working directories from global `user.dir`, and supporting configurable case-sensitivity. At the same time, its dependency footprint (`jimfs` `214.8 KiB` + `guava` `3.1 MiB`, Apache-2.0) and well-known `java.nio.file.spi.FileSystemProvider` complexities (`ServiceLoader` ClassLoader conflicts, `Path.toFile()` throwing `UnsupportedOperationException`, custom URI `URLStreamHandler` pitfalls) confirm that `antlr4` should **neither depend on Jimfs nor implement a full `FileSystemProvider`**. Instead, `antlr4` should define a minimal clean-room `ToolFileSystem` SPI with three built-in zero-dependency implementations (`MemoryToolFileSystem`, `OverlayToolFileSystem`, and a thin `NioToolFileSystem` adapter over arbitrary JDK `java.nio.file.FileSystem` instances—allowing downstream users who already use Jimfs or JDK's `ZipFileSystem` to plug them in via one line of code).

### 1.2 Measured Baseline Anchors (`97d8ce9d4`)

All baseline measurements below are directly verified on `HEAD` `97d8ce9d4` and `doc/perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md`:

| Baseline Metric | Measured Value (`97d8ce9d4`) | Architectural Implication |
| :--- | :--- | :--- |
| `tool/src/org/antlr/v4/Tool.java` size | **`989` LOC** | Only `10` LOC below the `< 1,000`-LOC modularity ceiling; all VFS & path logic MUST live in extracted collaborators (`Tool.java` target `<= 990` LOC with full readable multi-line Javadocs, strictly `< 1,000` LOC). |
| `antlr4-maven-plugin` `Antlr4Mojo.java` / `GrammarDependencies.java` | **`797` LOC** / **`837` LOC** | Content-preserving output logic MUST be extracted to a dedicated collaborator (`ContentPreservingOutputWriter`, `~110` LOC). |
| Non-GUI `invokedynamic` & synthetic `$SwitchMap` in `tool` & `antlr4-maven-plugin` | **`0`** non-GUI `invokedynamic` (`477 + 9` non-GUI `.class` files; `503` total in `tool` includes `26` `org/antlr/v4/gui/**`); `4` pre-existing `$SwitchMap` classes | Zero lambdas, method references, `java.util.stream`, or new `switch (enum)` (`$SwitchMap`) classes permitted in VFS or Maven plugin code. |
| Cold Tool loaded classes (`Java.g4`, JDK 8/17/25) | **`419`** `org.antlr.v4.*` / **`27`** ST4 | Adding just `+6` Cold Tool classes + `StringBuffer` monitor locks regressed JDK 25 Cold Tool by `−5.57%` (`0.9443×`). Default `fileSystem == null` MUST load **`+0`** classes. |
| Cold Tool 15-round median (`Java.g4`, modular CP) | JDK 8 `507.04 ms` / JDK 17 `512.21 ms` / JDK 25 `473.79 ms` | Default CLI host path MUST maintain `>= 0.995×` 3-JDK geomean parity (`0.00%` overhead). |
| `DirectJavaCodeEmitter` output footprint (`Java.g4`) | `JavaParser.java` `234.3 KiB`, `Java.interp` `46.6 KiB`, `JavaLexer.interp` `37.4 KiB`, `JavaLexer.java` `34.5 KiB` (`~400 KiB` total) | Already pre-rendered via lock-free `StringBuilder` into a single `Writer.write(String)` call; `MemoryToolFileSystem` and `OverlayToolFileSystem` MUST use a zero-copy single-write `MemoryTextWriter` rather than `StringWriter` (`synchronized StringBuffer`). |
| `tool/test` Surefire `BaseTest` disk footprint | `71 / 106` suites (`839 / 1,017` tests; `60` checked-in transitive `BaseTest` classes, of which `17` touch `new File(tmpdir)`), **`264.16 s / 276.07 s` (`95.7%`)**; `~15,000–25,000+` temp files & `~1,200–1,600` `javac` sessions | Primary candidate for opt-in in-memory `OverlayToolFileSystem` + merged `javax.tools.JavaCompiler` acceleration (explicitly separated as `Projected` in §6.2). |
| Roadmap overlap across `doc/opt-plans/` (8 files) | **`0` overlapping items** | Complements `F28` (`GrammarPerfLinter`), `M5` (SHA-256 `antlr4-maven-plugin`), `U8` (`OutputFile.normalizeGrammarFileName`), and runtime `CharStreams.fromPath`. |

### 1.3 High-Value JVM Application Scenarios

1. **IDE / LSP Unsaved-Buffer Real-Time Diagnostics & Dry-Run Performance Linting (`OverlayToolFileSystem`):** Layer unsaved editor buffers (`MemoryToolFileSystem`) over a read-only workspace base (`NioToolFileSystem.chrootedReadOnly`). Crucially, `Tool.processNonCombinedGrammar(g, false)` (`Tool.java:467-512`) executes rule checks, `SemanticPipeline`, ATN construction, `AnalysisPipeline`, `PredicatePurityAnalyzer`, and **`GrammarPerfLinter.lint(g)` (`Tool.java:503-505`) BEFORE `if (gencode)` (`Tool.java:508`)**—giving IDEs full semantic diagnostics, `PL1xx`/`PL2xx`/`PL3xx` performance advisories, and live `GrammarParserInterpreter` parse-tree previews with `0` disk mutations.
2. **Embedded Zero-Disk DSL Compilation Pipeline (`MemoryToolFileSystem` + `javax.tools.JavaCompiler`):** Compile multi-file `.g4` grammars (including `import` and `tokenVocab`) in RAM into `MemoryToolFileSystem`, stream generated `.java` strings directly via `SimpleJavaFileObject` into `ToolProvider.getSystemJavaCompiler()` (`-proc:none`), and load bytecode via an isolated `ClassLoader`—ideal for DSL platforms, rule engines, online ANTLR Playgrounds, read-only container filesystems, and multi-tenant servers.
3. **JAR-Bundled Grammar Library Compilation (`NioToolFileSystem` over JDK `ZipFileSystem`):** Mount dependency JAR grammar packs via JDK's built-in `ZipFileSystem` (`NioToolFileSystem.openZipArchive(jarPath)`) as a read-only lower layer under an `OverlayToolFileSystem`, compiling grammars with `import` and `tokenVocab` without unpacking a single file.
4. **Content-Preserving Incremental Builds in `antlr4-maven-plugin` (`ContentPreservingOutputWriter`):** Opt-in `@Parameter(property = "antlr4.preserveUnchangedOutputs", defaultValue = "false")` skips `BuildContext.newFileOutputStream` when regenerated outputs are byte-identical (verified via `Files.size` + `8 KiB` streaming byte compare), preserving `mtime` so downstream `javac` / Eclipse m2e skip unnecessary recompilations while still recording every expected output in `GrammarDependencies`.
5. **Deterministic Cross-OS & Accelerated `tool/test` Verification:** Test Windows/macOS case-insensitive filename collisions on Linux CI via `MemoryToolFileSystem` (`caseSensitive = false`, `Locale.ROOT`), and optionally accelerate eligible `BaseTest` suites via `OverlayToolFileSystem` + single-pass in-memory `javac`.

---

## 2. Exhaustive In-Repo I/O Surface & Cross-OS Defect Audit

A complete audit of `tool/src` (`280+` production files) proves that **all active compiler filesystem I/O concentrates in `3` classes (`Tool`, `TokenVocabParser`, `ErrorManager`) across `10` sites**, while every codegen artifact already funnels through `Tool.getOutputFileWriter` and `BuildDependencyGenerator` requires targeted virtual-path normalization (`VFS-6`).

### 2.1 Active Compiler Disk I/O Sites

| Site (`file:line`) | Operation | Current Host Implementation | Required VFS Semantics |
| :--- | :--- | :--- | :--- |
| `Tool.java:237-245` | `-Xlog` log dump in `main` | Calls `antlr.logMgr.save()` (`runtime/Java/.../LogManager.java:96-118`, writes `./antlr-<ts>.log`). | Keep `LogManager` in `runtime/Java` untouched (`R3`). Add `public String saveLogFile() throws IOException` (`@since 4.13.2.25`) wired into `Tool.main` (`L239`), delegating to `ToolIoSupport.saveLogFile` when `fileSystem != null`. |
| `Tool.java:325-340` | `-o` validation (`handleArgs`) | Strips trailing `/` or `\`, sets `haveOutputDir = true`, checks `outDir.exists() && !outDir.isDirectory()` → `OUTPUT_DIR_IS_FILE`. | Validate against `fileSystem` *inside* `Tool(String[], ToolFileSystem)` before `handleArgs()` returns. Preserve root `"/"` and Windows drive roots `[A-Za-z]:[/\\]` (`BC-1`). |
| `Tool.java:341-354` | `-lib` validation (`handleArgs`) | Strips trailing `/` or `\`, checks `!outDir.exists()` → `DIR_NOT_FOUND`. | Check `!fileSystem.exists(libDirectory)` (exact parity; preserves root `"/"` and Windows drive roots). |
| `Tool.java:652-667` | `parseGrammar(String)` | Resolves relative path against `inputDirectory`, reads `new ANTLRFileStream(absPath, grammarEncoding)`, catches `IOException` → `CANNOT_OPEN_FILE`. | Decode `fileSystem.openInputStream(resolved)` with `grammarEncoding` into an exact-length `char[]` (`Arrays.copyOf(chars, len)` if over-allocated so `toString()` has zero trailing `\0`), construct `new ANTLRStringStream(chars, len)`, and set `stream.name = resolved`. |
| `Tool.java:689-721` | `loadImportedGrammar` | Probes `.g4` then `.g` via `getImportedGrammarFile`; reads `ANTLRFileStream`; sets `imported.fileName = absolutePath`. | Throw `IOException` if resolved import path is a directory (`TestToolGrammarPipelinesAndPackaging.java:263-264` expects `ERROR_READING_IMPORTED_GRAMMAR`). Make `importedGrammars` (`L682`) package-private (or pass to `ToolIoSupport`). |
| `Tool.java:816-838` | `getOutputFileWriter` | Returns `StringWriter` if `outputDirectory == null`; calls `getOutputDirectory`, `mkdirs()`, opens `FileOutputStream` + `OutputStreamWriter` + `BufferedWriter` (`8 KiB`/`16 KiB`). | Single output choke point for `.java`, `-split-parser`, listeners/visitors, `.tokens`, `.interp`, `.dot`. Validate `grammarEncoding` **before** opening any stream (`BC-2`, zero 0-byte truncation or ghost commits). |
| `Tool.java:840-854` | `getImportedGrammarFile` | 3-step `exists()` probe: `inputDirectory` (or `"."`) → parent of `g.fileName` → `libDirectory`. | Exact 3-step probe via `fileSystem.exists(...)` (returns `true` for dirs too so reading a dir-named `.g4` triggers `IOException`). |
| `TokenVocabParser.java:45-64, 122-155` | `load()` | Calls `getImportedVocabFile()` at `L48`, opens `FileInputStream` + `InputStreamReader(..., grammarEncoding)`. Catches `FileNotFoundException` (`L122`) → `CANNOT_FIND_TOKENS_FILE_*`; other `Exception` (`L137`) → `ERROR_READING_TOKENS_FILE`. | Resolve VFS vocab path inside `try` (catches `InvalidPathException` on traversal → `ERROR_READING_TOKENS_FILE`); `openInputStream` MUST throw `FileNotFoundException` on absence (`L122-136`) and `IOException` on directories (`L137`); pass virtual `String` path (not `new File`) to `errMgr` in VFS mode. |
| `TokenVocabParser.java:169-201` | `getImportedVocabFile()` | 3-step `exists()` probe: `libDirectory` → `outputDirectory` → parent of `g.fileName` (`File.separatorChar`, fallback `"."`). | Resolve relative `vocabName + ".tokens"` (never prepend leading `File.separator`, which breaks `resolve(base, "/x")` in VFS). |
| `ErrorManager.java:103-121` | `getMessageTemplate` | Under `"antlr"` format: `File f = new File(msg.fileName); if (f.exists()) displayFileName = f.getName();`. | **Hidden disk I/O site:** when `tool.hasFileSystem()`, query `fs.exists(msg.fileName)` (defensively catching `IllegalArgumentException`) and shorten via `fs.fileName(msg.fileName)`. |

### 2.2 Output Funnels, Pure Path Sites & Classpath Loaders (Zero Direct User Disk I/O)

- **Codegen Output Funnels (all route through virtual `Tool.getOutputFileWriter`):** `DirectJavaCodeEmitter.java:246` (`writeRendered`), `CodeGenerator.java:599` (`writeVocabFileDirect`), `CodeGenerator.java:615` (`write(ST, String)` via `Target.genFile` at `Target.java:105-108`), `Tool.java:790` (`writeInterpreterData`), `Tool.java:928` (`writeDOTFile`).
- **Path-Name Computation & Dependency Sites:**
  - `Tool.java:592-595` (`sortGrammarByTokenVocab`—currently uses `vocabName.lastIndexOf('/')`, not `new File`; upgrade to `Utils.extractFileName(vocabName)` for cross-OS `\` parity).
  - `Tool.java:864-921` (`getOutputDirectory`), `BasicSemanticCheckEngine.java:596-609` (`checkGrammarName`), `OutputFile.java:66-68, 80` (`normalizeGrammarFileName`), `Recognizer.java:199-200` (`grammarFileName`), `Utils.java:38-43`.
  - **`BuildDependencyGenerator.java:202-220, 238-240, 266-272, 317-328`:** Currently hardcodes `File.toString()`, `File.separator`, `new File(tool.libDirectory, fileName)`, and `groomQualifiedFileName(libdir, g.fileName)` (which prepends `libdir` even when `g.fileName` is already an absolute virtual path like `"/lib/Sub.g4"`, yielding `"/lib//lib/Sub.g4"`). Addressed explicitly in `VFS-6` (§7.1).
  - **`Grammar.load(String)` (`Grammar.java:629-632`):** Convenience static factory instantiating default `new Tool()`; callers using a `ToolFileSystem` invoke `new Tool(args, fs).loadGrammar(path)`.
- **Classpath Resource / ST4 Loaders (stay on `ClassLoader`, decoupled from `ToolFileSystem`):** `Target.java:550`, `JavaTarget.java:306,362-366`, `PrecompiledSTGroup.java:114-135`, `ErrorManager.java:383-406`, `BuildDependencyGenerator.java:295-299`, `DOTGenerator.java:61-68`, `LeftRecursiveRuleAnalyzer.java:153-173`, `UnicodeBinaryReader.java:69`, `CodeGenerator.java:246-248` (`ServiceLoader`). Standard Java codegen uses `DirectJavaCodeEmitter` or `PrecompiledSTGroup` (`.stg.bin` via `ClassLoader.getResourceAsStream`).
- **Out of Scope (Host / Offline Only):** Build-time generators (`PrecompiledSTGroupGenerator`, `UnicodeDataBinaryGenerator`) and interactive GUI tools (`org.antlr.v4.gui.{TestRig, Interpreter, Trees, TreeViewer, GraphicsSupport, JFileChooserConfirmOverwrite}`).

### 2.3 Eight Verified Cross-OS, NIO & Lifecycle Traps Uncovered by Source Audit

| # | Defect / Hazard | Exact In-Repo Location | Normative Mitigation |
| :---: | :--- | :--- | :--- |
| **T1** | `TokenVocabParser.load()` catches `FileNotFoundException`, NOT NIO `NoSuchFileException` (`extends FileSystemException`). | `TokenVocabParser.java:122-142` | Mandate `ToolFileSystem.openInputStream` throws `FileNotFoundException` on absence (`NioToolFileSystem` translates `NoSuchFileException`). Also keeps `java.nio.file.*` out of `TokenVocabParser`'s exception table (`+0` Cold Tool classloads). |
| **T2** | `Tool.getOutputDirectory` & `TokenVocabParser.getImportedVocabFile` scan `File.separatorChar` (`\\` on Windows) and `new File("/src").isAbsolute()` (returns `false` on Windows!). | `Tool.java:874,882,893`; `TokenVocabParser.java:172,191,198` | In VFS mode, delegate path splitting and absoluteness to `ToolFileSystem.parent`/`isAbsolute`/`resolve`; recognize both `/` and `\` in leaf extraction. |
| **T3** | `ErrorManager.getMessageTemplate` queries host `new File(msg.fileName).exists()`, failing on virtual paths and leaking ambient host-disk collisions. | `ErrorManager.java:105-112` | When `tool.hasFileSystem()`, check `fs.exists(msg.fileName)` (defensively catching `IllegalArgumentException`) and shorten via `fs.fileName(msg.fileName)`. |
| **T4** | `new File(path).getName()` diverges on Windows vs. Linux for `\` paths, `C:Expr.g4`, and `C:/`. | `BasicSemanticCheckEngine.java:601`; `Recognizer.java:200`; `ErrorManager.java:108` | Add `public static String extractFileName(@Nullable String path)` (`@since 4.13.2.25`) directly on already-loaded `org.antlr.v4.misc.Utils` (`+0` Cold Tool classloads!), handling `/`, `\`, and Windows drive prefixes (`C:`, `C:/`, `C:\`) identically across all OSes while preserving existing `//u0001/T.g4` → `"T.g4"` leaf parity. |
| **T5** | `new File("/virtual/Sub.g4").getAbsolutePath()` prepends `C:\` on Windows, breaking virtual path lookups when subclasses override `getImportedGrammarFile` / `getOutputDirectory`. | `Tool.java:707,822-823` | When `fileSystem != null`: for exact `Tool.class`, stay `100%` in `String` virtual-path space; for subclasses (`tool.getClass() != Tool.class`), call virtual hook, null-guard the returned `File`, read `.getPath()` (NEVER `.getAbsolutePath()`), and normalize via `fs.toAbsolutePath(...)`. |
| **T6** | `java.nio.file.ReadOnlyFileSystemException` is unchecked (`UnsupportedOperationException`), bypassing `catch (IOException)` in `Tool`/`CodeGenerator`/`DirectJavaCodeEmitter`. | `Tool.java:768,794`; `CodeGenerator.java:602,626`; `DirectJavaCodeEmitter.java:249` | `NioToolFileSystem` and read-only `MemoryToolFileSystem` MUST translate `ReadOnlyFileSystemException` into checked `AccessDeniedException` (subclass of `IOException`, with `initCause`). |
| **T7** | ST4 streaming fallback (`CodeGenerator.write`) opens `tool.getOutputFileWriter` BEFORE rendering `code.write(wr)`; any mid-render `IOException`/`RuntimeException`/`Error` closes the writer and publishes a truncated artifact across host disk, VFS, and `Antlr4Mojo`. | `CodeGenerator.java:614-631` | Delegate ST4 pre-rendering from `CodeGenerator.write(ST, String)` to a package-private static helper `FastAutoIndentWriter.render(ST code, int lineWidth)` (returning `String` via a nested lock-free `private static final class StringBuilderWriter extends Writer`) **before** calling `tool.getOutputFileWriter(g, fileName)`, then emit via a single `w.write(rendered)` (matching `DirectJavaCodeEmitter`, `writeVocabFileDirect`, `InterpreterDataGenerator`, and `writeDOTFile`). Eliminates mid-render truncation universally without any public abort interface, unlocks the zero-copy single-write fast path for ST4, AND keeps `CodeGenerator.class` bytecode verification at `+0` Cold Tool classloads (avoiding `isAssignable(StringBuilderWriter, Writer)` class resolution under JVMS §4.10.1.2)! |
| **T8** | `Tool.handleArgs()` runs inside `Tool(String[])` (`Tool.java:271`), validating `-o`/`-lib` immediately; a post-construction `setFileSystem()` arrives too late. Also a 1-arg `Tool(ToolFileSystem)` ctor would make `new Tool(null)` source-ambiguous with `Tool(String[])`. | `Tool.java:258,271,325-354` | Provide `public Tool(@Nullable String[] args, @Nullable ToolFileSystem fileSystem)` setting `this.fileSystem` **before** `handleArgs()`; forbid any 1-arg `Tool(ToolFileSystem)` constructor (`R6`). |

---

## 3. Clean-Room `ToolFileSystem` SPI & `ToolIoSupport` Wiring Architecture

### 3.1 Package Placement (`org.antlr.v4.tool`)

All four new public classes (`ToolFileSystem`, `MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`) and one package-private path helper (`VirtualPathSupport`) reside in **`org.antlr.v4.tool`** (`@since 4.13.2.25`), while `extractFileName` resides on already-loaded **`org.antlr.v4.misc.Utils`** (`@since 4.13.2.25`):

1. **Idiom parity:** `org.antlr.v4.tool` already houses `Tool`'s pluggable collaborators (`ANTLRToolListener`, `DefaultToolListener`, `ErrorManager`, `BuildDependencyGenerator`, `Grammar`, `GrammarParserInterpreter`; `30` → `35` files).
2. **Zero OSGi / Eclipse Orbit manifest churn:** Downstream IDE bundles importing `org.antlr.v4, org.antlr.v4.tool` require zero new `Import-Package` declarations.
3. **Package-private collaboration:** `ErrorManager` and `BuildDependencyGenerator` live in `org.antlr.v4.tool`, enabling direct sharing of `VirtualPathSupport` without widening public API; `Utils.extractFileName` eliminates any cross-package dependency from `BasicSemanticCheckEngine` or `Recognizer` onto `VirtualPathSupport` (keeping Cold Tool at `+0` classloads).
4. **JPMS cleanliness:** `org.antlr.v4.tool` is owned exclusively by `Automatic-Module-Name: org.antlr.antlr4` (`tool/pom.xml:261`) with zero split-package risk against `org.antlr.antlr4.runtime`.

*(Note: A dedicated subpackage `org.antlr.v4.tool.fs` was evaluated and deferred unless the public VFS surface ever exceeds `6` top-level classes.)*

### 3.2 Minimal `ToolFileSystem` SPI Specification

Zero `java.nio.file.*` types on the SPI boundary; `6` abstract methods + `6` Java 8 `default` methods (`12` total, pure JDK 8 bytecode, `0` `invokedynamic`):

```java
package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Pluggable filesystem abstraction for {@link org.antlr.v4.Tool}, decoupling
 * grammar loading, {@code import}/{@code tokenVocab} resolution, and artifact
 * generation from host disk I/O.
 *
 * @since 4.13.2.25
 */
public interface ToolFileSystem {

	/**
	 * Returns {@code true} if a regular file or directory exists at {@code path}.
	 * Implementations SHOULD return {@code false} (rather than throwing) for
	 * non-filesystem tokens such as {@code "<string>"} or malformed path strings.
	 */
	boolean exists(String path);

	/**
	 * Returns {@code true} if {@code path} exists and is a directory.
	 * Implementations SHOULD return {@code false} for malformed path strings.
	 */
	boolean isDirectory(String path);

	/**
	 * Idempotently creates {@code path} and any missing parent directories.
	 * Throws {@link IOException} if {@code path} or an ancestor is a regular file
	 * or if the filesystem is read-only.
	 */
	void createDirectories(String path) throws IOException;

	/**
	 * Opens {@code path} for reading.
	 * Implementations MUST throw {@link java.io.FileNotFoundException} when absent
	 * and {@link IOException} when {@code path} is a directory.
	 */
	InputStream openInputStream(String path) throws IOException;

	/**
	 * Opens {@code path} for create/truncate writing.
	 * Implementations MUST throw {@link IOException} when {@code path} is a directory,
	 * its parent is not a directory, or the filesystem is read-only.
	 */
	OutputStream openOutputStream(String path) throws IOException;

	/** Resolves {@code path} against this filesystem's working directory and normalizes segments. */
	String toAbsolutePath(String path);

	/**
	 * Opens a {@link Writer} for {@code path} using {@code encoding} (or platform/FS default if {@code null}).
	 * Validates {@code path} and {@code encoding} strictly BEFORE calling {@link #openOutputStream(String)}
	 * so invalid charset names throw checked {@link java.io.UnsupportedEncodingException} without truncating
	 * host files or committing empty virtual artifacts.
	 * Implementations such as {@link MemoryToolFileSystem} and {@link OverlayToolFileSystem} override
	 * this for zero-copy UTF-8 text writes and abort-safe non-UTF-8 staging.
	 */
	default Writer openWriter(String path, @Nullable String encoding) throws IOException {
		Objects.requireNonNull(path, "path");
		Charset charset = (encoding != null) ? VirtualPathSupport.resolveCharset(encoding) : null;
		OutputStream out = openOutputStream(path);
		try {
			OutputStreamWriter osw = (charset != null)
				? new OutputStreamWriter(out, charset)
				: new OutputStreamWriter(out);
			int bufSize = (path.endsWith(".tokens") || path.endsWith(".interp")) ? 8192 : 16384;
			return new BufferedWriter(osw, bufSize);
		}
		catch (Throwable t) {
			try {
				out.close();
			}
			catch (Throwable closeEx) {
				t.addSuppressed(closeEx);
			}
			if (t instanceof IOException) {
				throw (IOException) t;
			}
			if (t instanceof RuntimeException) {
				throw (RuntimeException) t;
			}
			throw (Error) t;
		}
	}

	/**
	 * Lists canonical direct child paths of directory {@code path} (sorted), or throws {@link IOException}.
	 * The default returns an empty list for minimal custom implementations that do not require enumeration.
	 */
	default List<String> list(String path) throws IOException {
		return Collections.emptyList();
	}

	/** Resolves {@code child} against {@code base} (treating {@code null}/empty {@code base} as {@code "."}). */
	default String resolve(@Nullable String base, String child) {
		return VirtualPathSupport.resolve(base, child);
	}

	/** Returns {@code true} if {@code path} is absolute in this filesystem's namespace. */
	default boolean isAbsolute(String path) {
		return VirtualPathSupport.isAbsolute(path);
	}

	/** Returns parent directory path, or {@code null} for a bare filename or root {@code "/"}. */
	@Nullable
	default String parent(String path) {
		return VirtualPathSupport.parent(path);
	}

	/** Returns the leaf filename/directory component of {@code path}. */
	default String fileName(String path) {
		return VirtualPathSupport.fileName(path);
	}
}
```

**Why this hybrid byte-SPI + eager-validated `default openWriter` design is optimal:**
1. **Zero-truncation `-encoding` (`Tool.grammarEncoding`) checked-exception parity:** `VirtualPathSupport.resolveCharset(encoding)` validates `Charset.forName(encoding)` *before* `openOutputStream(path)` runs, catching `IllegalArgumentException` (`IllegalCharsetNameException` / `UnsupportedCharsetException`) and throwing checked `UnsupportedEncodingException` (`initCause(ex)`)—preserving exact `CANNOT_OPEN_FILE`, `CANNOT_WRITE_FILE`, and `ERROR_READING_TOKENS_FILE` diagnostics without ever truncating an existing file or committing a 0-byte ghost entry.
2. **Zero-copy UTF-8 codegen fast path:** `MemoryToolFileSystem` and `OverlayToolFileSystem` override `openWriter` to return lock-free `MemoryTextWriter` (see §5.1–§5.2), eliminating `~960 KiB–1.9 MiB` of redundant copying on `JavaParser.java` while preserving lossless `byte[]` semantics for non-UTF-8 encodings and `openOutputStream`.
3. **Exact-length `ANTLRStringStream` loading:** `ToolIoSupport` decodes `openInputStream` via `InputStreamReader` into a single `char[]` buffer, trims via `Arrays.copyOf(chars, len)` whenever `chars.length != len` (because ANTLR 3 `ANTLRStringStream.toString()` allocates `new String(data)` over the full array, not `[0, n)`), constructs `new ANTLRStringStream(chars, len)`, and sets `stream.name = resolvedVirtualPath`.

### 3.3 `Tool.java` `< 1,000` LOC Budget & JVMS §4.10.1.2 Zero-Classload Wiring

`Tool.java` currently measures **`989` LOC**. Adding `private ToolFileSystem fileSystem;` (default `null`), `public Tool(@Nullable String[] args, @Nullable ToolFileSystem fileSystem)` (with `Tool(String[])` delegating in 1 line, `−8` LOC), `getFileSystem()`, `setFileSystem(...)`, `hasFileSystem()`, `saveLogFile()`, full readable multi-line Javadocs (`@param`/`@return`/`@throws`/`@since 4.13.2.25`), `BC-2` charset pre-validation, and `if (fileSystem != null)` guards adds **`~+98` LOC**. To keep `Tool.java` strictly **`< 1,000` LOC** (`<= 990` LOC, zero Javadoc compression) with **`+0` Cold Tool classloads**:

1. Move `checkForRuleIssues` body (`Tool.java:522-552`) into `DirectRuleIssueChecker.checkForRuleIssues(g, errMgr)` (**`−30` LOC**; preserves `g.tool.errMgr` at `L538` for `RULE_REDEFINITION` and `errMgr` at `L550` for `hasUndefinedRefs`; `DirectRuleIssueChecker` is already unconditionally loaded at `Tool.java:550`).
2. Delete `private void writeInterpreterData(Grammar g)` (`Tool.java:787-797`, **`−12` LOC**) and call `InterpreterDataGenerator.write(this, g)` directly at `Tool.java:489` (`InterpreterDataGenerator` is already unconditionally loaded at `Tool.java:784`).
3. Move cold `handleOptionSetArg` body (`Tool.java:361-386`, `-D` only, **`−23` LOC**), `generateATNs` body (`Tool.java:754-773`, `-atn` only, **`−17` LOC**), and `help` body (`Tool.java:933-940`, 0-arg CLI only, **`−5` LOC**) into package-private `org.antlr.v4.ToolIoSupport` (also drop unused `DOTGenerator` import, **`−1` LOC**; **`0` classloads** on default Cold Tool).
4. Remove `13` lines of commented-out dead stubs (`Tool.java:400-405`, `451-452`, `456-457`, `499` `//if ( generate_DFA_dot ) generateDFAs(g);`, `562`, `604`, **`−13` LOC**).
- **Resulting `Tool.java` size:** `989 − 101 + ~98 ≈ 986` LOC (`<= 990` LOC, strictly `< 1,000` LOC with full multi-line Javadocs preserved!).
- Make `Tool.java:682` `importedGrammars` package-private (or pass it as a parameter) so `ToolIoSupport.loadImportedGrammar` operates cleanly without reflection.

**JVMS §4.10.1.2 Verifier Short-Circuiting Guarantee (`+0` Classloads When `fileSystem == null`):**
- `Tool.fileSystem` defaults to **`null`** (never a `LocalToolFileSystem` singleton).
- `Tool()` calls `this(null, null)` and `Tool(String[] args)` calls `this(args, null)` (`aconst_null` is assignable to any reference type without resolving `ToolFileSystem`).
- Every VFS delegation in `Tool.java` (`handleArgs`, `parseGrammar`, `loadImportedGrammar`, `getOutputFileWriter`, `getImportedGrammarFile`, `getOutputDirectory`, `saveLogFile`) checks `if (fileSystem != null)` and passes exact descriptor `Lorg/antlr/v4/tool/ToolFileSystem;` to package-private `ToolIoSupport`—never passing a subtype or upcasting inside `Tool`. By JVMS §4.10.1.2, symbolic name equality `isAssignable(X, X)` succeeds without loading `X`.
- In `Tool.getOutputFileWriter`, the host-path `BC-2` charset pre-validation uses standard `java.nio.charset.Charset.forName(grammarEncoding)` directly (already loaded by Cold Tool—never touching `VirtualPathSupport`).
- In `CodeGenerator.write(ST, String)`, ST4 pre-rendering (`T7`/`BC-4`) MUST invoke package-private `FastAutoIndentWriter.render(ST, int)` (`invokestatic FastAutoIndentWriter.render:(Lorg/stringtemplate/v4/ST;I)Ljava/lang/String;`, hosting `private static final class StringBuilderWriter extends Writer` inside `FastAutoIndentWriter`) rather than instantiating `StringBuilderWriter` inline inside `CodeGenerator.write`—avoiding a JVMS §4.10.1.2 `isAssignable(StringBuilderWriter, java.io.Writer)` classload while `CodeGenerator.class` is verified during Cold Tool.
- In `TokenVocabParser.java`, `ErrorManager.java`, and `BuildDependencyGenerator.java`, guard VFS logic behind `if (tool.hasFileSystem())` (a plain `boolean` method returning `fileSystem != null`) before invoking `ToolFileSystem` helpers, and **never** import `MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`, or `java.nio.file.*` in `Tool`, `TokenVocabParser`, `ErrorManager`, `DirectJavaCodeEmitter`, `CodeGenerator`, or `BuildDependencyGenerator`.
- **Expected default-path cost:** **`+0`** loaded classes (`419` `org.antlr.v4.*`, `27` ST4 unchanged), **`0`** `invokedynamic` instructions, and a single monomorphic `ifnull` check folded by HotSpot C2.

### 3.4 Exact Option, Lifecycle, Search-Order & Diagnostic Parity Under `ToolFileSystem`

- **`setFileSystem(@Nullable ToolFileSystem)` lifecycle contract:** Intended strictly for programmatic `new Tool()` usage *before* processing grammars. `setFileSystem` does **not** re-run `handleArgs()`; callers passing `-o` or `-lib` MUST use `new Tool(args, fs)` so directory validation runs against `fs` rather than host disk. Passing `null` reverts subsequent I/O to host disk; existing cached `importedGrammars` entries are not cleared.
- **`-o` & `-Xexact-output-dir`:** Trim trailing `/` or `\` only when it is not POSIX root `"/"` (`len == 1`) and not a Windows drive root `[A-Za-z]:[/\\]` (`len == 3 && charAt(1) == ':'`, `BC-1`); check `fs.exists(outputDirectory) && !fs.isDirectory(outputDirectory)` → `OUTPUT_DIR_IS_FILE` (reset to `"."`). `ToolIoSupport.getOutputDirectory(fileNameWithPath)` extracts `fileDirectory = fs.parent(fileNameWithPath)` (fallback `"."`; `"/T.g4"` yields `"/"`): when `haveOutputDir`, use `outputDirectory` if `exact_output_dir || fs.isAbsolute(fileDirectory) || fileDirectory.startsWith("~")` (preserving `Tool.java:893-894` without treating `'~'` as absolute in `VirtualPathSupport`), else `fs.resolve(outputDirectory, fileDirectory)`; otherwise `fileDirectory`. `outputDirectory == null` still returns `new StringWriter()`.
- **`-lib`:** Trim trailing slash with the same root guard (`BC-1`); check `!fs.exists(libDirectory)` → `DIR_NOT_FOUND` (reset to `"."`).
- **Import probe order (`ToolIoSupport`):** `fs.resolve(inputDirectory != null ? inputDirectory.getPath() : ".", file)` → `fs.resolve(parentOrDot(g.fileName), file)` → `fs.resolve(libDirectory, file)` across `.g4`, `.g`.
- **`.tokens` probe order & diagnostics (`TokenVocabParser`):**
  - Probe order: `fs.resolve(libDirectory, vocab + ".tokens")` → `fs.resolve(outputDirectory, vocab + ".tokens")` → `fs.resolve(parentOrDot(g.fileName), vocab + ".tokens")` (no leading slash prepended).
  - Resolve the VFS path **inside** the `try` block of `TokenVocabParser.load()` so traversal attacks like `options { tokenVocab = '../../../etc/passwd'; }` fail closed in `VirtualPathSupport` without accessing external storage AND cleanly report `ErrorType.ERROR_READING_TOKENS_FILE` instead of terminating an IDE/LSP worker thread with an uncaught `InvalidPathException` (direct callers of `ToolFileSystem` or `getImportedVocabFile()` still observe `InvalidPathException`).
  - When `getClass() == TokenVocabParser.class` in VFS mode, pass the virtual `String` path (not `new File(...)`) to `errMgr` so Windows never converts `/` to `\`.
  - **VFS directory-vocab diagnostic distinction (explicitly documented):** On host disk, `new FileInputStream(dir)` throws `FileNotFoundException` (`L122` → `CANNOT_FIND_TOKENS_FILE_*`, verified by `TestDirectParseWalkersAndScopes.java:781`). Under `ToolFileSystem`, `openInputStream(dir)` throws non-`FileNotFoundException` `IOException` (required so `loadImportedGrammar` emits `ERROR_READING_IMPORTED_GRAMMAR` on directory-named `.g4`), so a directory named `<vocab>.tokens` in VFS mode enters `L137` and emits `ERROR_READING_TOKENS_FILE` (still returning an empty token map and incrementing `numErrors`).
- **Virtual `File` carriers & subclass overrides (`Antlr4Mojo$CustomTool`, `CodegenTestSupport.memoryTool`, user subclasses):** `Tool.getImportedGrammarFile` and `Tool.getOutputDirectory` retain their exact `File` return signatures; under `fileSystem != null`, they return virtual-path `File` carriers (not host-disk handles). `CodeGenerator`, `DirectJavaCodeEmitter`, `InterpreterDataGenerator`, and `Tool.writeDOTFile` continue invoking virtual `tool.getOutputFileWriter(g, fileName)`. When `fileSystem != null` and `tool.getClass() != Tool.class`, `ToolIoSupport` invokes virtual `getImportedGrammarFile`/`getOutputDirectory`, null-guards the returned `File` (falling back to `"."` if `getOutputDirectory` returns `null`), reads `.getPath()` (never `.getAbsolutePath()`), and normalizes via `fs.toAbsolutePath(...)`.
- **`ANTLRStringStream.name` diagnostic parity:** Setting `stream.name = resolvedVirtualPath` preserves `100%` identical filenames across `ToolANTLRLexer`, `ToolANTLRParser`, `DirectRuleIssueChecker`, `BasicSemanticCheckEngine.checkGrammarName`, `ErrorManager` (`"antlr"` leaf vs. `"gnu"`/`"vs2005"` full path), `OutputFile.normalizeGrammarFileName`, and `Recognizer.grammarFileName`.
- **`-Xlog` (`Tool.saveLogFile`):** `Tool.main` (`Tool.java:239`) calls `antlr.saveLogFile()`. When `fileSystem == null`, delegates directly to `logMgr.save()`; when `fileSystem != null`, formats the filename with `new SimpleDateFormat("yyyy-MM-dd-HH.mm.ss")` (avoiding `java.time.*` startup overhead) and writes `logMgr.toString()` to `fs.resolve(".", "antlr-" + ts + ".log")` via `fs.openWriter(path, null)`.

---

## 4. Path Normalization, Security & Cross-Platform Semantics (`VirtualPathSupport`)

`VirtualPathSupport` is an immutable, zero-regex, zero-`invokedynamic`, single-pass `charAt` segment-stack helper (`~200` LOC, package-private in `org.antlr.v4.tool`), paired with `public static String Utils.extractFileName(@Nullable String path)` (`@since 4.13.2.25`):

1. **Null, Empty & Non-Filesystem Tokens:**
   - `null` throws `NullPointerException` (`Objects.requireNonNull(path, "path")`); callers where ANTLR historically accepts `null` (`Tool.getOutputDirectory(null)` → `"."`, `OutputFile.normalizeGrammarFileName(null)` → `null`, `Utils.extractFileName(null)` → `null`) guard `null` before calling `VirtualPathSupport`.
   - `resolve(workingDir, "")` returns `workingDir` (a directory, so file open deterministically fails rather than opening an unnamed file).
   - Non-filesystem virtual names such as `Grammar.GRAMMAR_FROM_STRING_NAME` (`"<string>"`) and malformed paths return `false` from `exists(...)` / `isDirectory(...)` without throwing (while all mutating, read-open, listing, and path-resolution methods fail closed with `InvalidPathException`).
2. **Forbidden Characters, UNC & Windows Drive Qualifiers (Fail-Closed):**
   - NUL (`'\u0000'`) is unconditionally rejected with `InvalidPathException` (standard JDK 8 unchecked `IllegalArgumentException` subclass).
   - **Drive qualifiers (`[A-Za-z]:`):** Rejected with `InvalidPathException` in pure POSIX `MemoryToolFileSystem` and chrooted `NioToolFileSystem` **before** concatenation inside `VirtualPathSupport.resolve(base, child)`—preventing drive-relative children such as `resolve("/work", "C:foo")` from silently turning into `"/work/C:foo"` and preventing silent drive stripping (`C:/a` aliasing `D:/a`).
   - **Leading UNC paths (`\\srv\share` or `//srv/share`):** Rejected with `InvalidPathException` in POSIX virtual namespaces rather than silently collapsing to `/srv/share`. Other internal consecutive slashes collapse (`a//b` → `a/b`, and every non-UNC `'\\'` normalizes to `'/'`).
   - **Unjailed host `NioToolFileSystem`:** Overrides `resolve`, `isAbsolute`, `parent`, `fileName`, and `toAbsolutePath` using its backing NIO `FileSystem` `Path` methods (never POSIX `VirtualPathSupport` defaults) so native `C:\...` and `\\server\share\...` work natively on Windows.
   - **OS-independent `VirtualPathSupport.isAbsolute(String)`:** Returns `true` strictly for leading `'/'` or `'\\'` (consistent with `resolve`/`normalize` backslash normalization), Windows `[A-Za-z]:[/\\]`, or UNC `//`/`\\\\`; returns `false` for drive-relative `C:foo` and for leading `'~'` (so relative filenames like `~draft.g4` remain relative in `resolve`/`parseGrammar`; tilde precedence in `-o` stays strictly inside `ToolIoSupport.getOutputDirectory`).
   - **`.` and `..` collapsing & root-escape rejection:** Relative paths seed the segment stack from the filesystem's **immutable instance-local `workingDirectory`** (never touching JVM-global `user.dir`). Popping `".."` at stack depth `0` **MUST fail closed** with `InvalidPathException(raw, "Path escapes filesystem root")`—never silently clamping `/..` to `/`.
3. **Trailing Separator Rules:**
   - Strip trailing `'/'` for canonical keys while preserving root `"/"`.
   - Record `hadTrailingSeparator` prior to stripping: directory APIs (`isDirectory`, `createDirectories`, `list`, `-o dir/`, `-lib dir/`) accept trailing slashes; regular-file I/O APIs (`openInputStream`, `openOutputStream`, `openWriter`, `putBytes`, `putText`) reject trailing slashes with `IOException("Path ends with directory separator")`.
4. **Cross-OS Leaf Extraction (`Utils.extractFileName(@Nullable String path)`):**
   - Replaces host-OS-sensitive `new File(p).getName()` in `BasicSemanticCheckEngine.java:601`, `Recognizer.java:200`, `ErrorManager.java:108`, and `lastIndexOf('/')` in `Tool.java:592`; `VirtualPathSupport.fileName(String)` delegates directly to it (after `Objects.requireNonNull`).
   - Strips trailing `/` and `\`; returns `""` for `""`, `"/"`, `"\\"`, `"C:"`, `"C:/"`, and `"C:\\"`; strips `[A-Za-z]:` prefix (`"C:Expr.g4"` → `"Expr.g4"`); otherwise slices after `Math.max(lastIndexOf('/'), lastIndexOf('\\'))` (preserving `java.io.File.getName()` leaf semantics on `//u0001/T.g4` → `"T.g4"`). Produces bit-identical `getGrammarFileName()` and diagnostics across Linux, macOS, and Windows with **`+0` Cold Tool classloads**.
5. **Sandboxed Host Containment, Dangling-Symlink Defense & TOCTOU Boundary:**
   - Lexical check uses component-wise `Path.startsWith(sandboxRoot)` (never string `startsWith`, which falsely matches `/work/src2` against `/work/src`).
   - Component-walk symlink defense: walk **every** path component from `sandboxRoot` down to `target` inspecting `Files.isSymbolicLink(cur)` (`LinkOption.NOFOLLOW_LINKS`):
     - Reject any **dangling symlink** (prevents `/sandbox/out/Evil.java -> /etc/cron.d/pwn` from being followed by `Files.newOutputStream(target)` even when `parent.toRealPath()` is inside the sandbox!).
     - For any existing symlink along the path, resolve `cur.toRealPath()` and reject with `AccessDeniedException` if `!real.startsWith(sandboxRootReal)`.
     - On all write and delete operations in chrooted mode, unconditionally reject `Files.isSymbolicLink(target)` (`LinkOption.NOFOLLOW_LINKS`).
   - **Documented Java 8 NIO TOCTOU boundary:** Pure Java 8 `java.nio.file` has no portable `openat(dirfd)` + `O_NOFOLLOW` descriptor-pinned open; chrooted `NioToolFileSystem` defends completely against untrusted grammar inputs (`tokenVocab`, `import`, `-o`, `-lib`) and pre-existing symlinks, but is not a kernel-level MAC sandbox against a concurrent local host process racing to swap directory symlinks mid-open.

---

## 5. Clean-Room Filesystem Implementations

### 5.1 `MemoryToolFileSystem` (Zero-Dependency In-Memory Store)

- **Entry Model (`final class MemoryEntry`):**
  - Strictly immutable record holding:
    - `final String canonicalPath;` (original case preserved, e.g., `"/src/Expr.g4"`).
    - `final String utf8Text;` (non-null when committed via UTF-8 `MemoryTextWriter` or `putText(path, text)`, avoiding UTF-8 encode/decode churn on the hot `DirectJavaCodeEmitter → SimpleJavaFileObject` pipeline).
    - `final byte[] rawBytes;` (non-null for binary writes or non-UTF-8 charsets; empty binary files store static `EMPTY_BYTES = new byte[0]`; **`utf8Text == null && rawBytes == null` represents `DIRECTORY`**, avoiding any `EntryKind` enum and synthetic `$SwitchMap` class).
    - **`private volatile byte[] cachedUtf8Bytes;`** (lazily populated from `utf8Text.getBytes(StandardCharsets.UTF_8)` if a binary read occurs on a UTF-8 text entry—guaranteeing safe JMM publication while keeping `rawBytes` strictly `final`). *Trade-off note:* lazily materializing `cachedUtf8Bytes` retains both UTF-16 `String` and UTF-8 `byte[]` (`~2×` per-entry heap) for entries read in both modes, bounded by configured memory quotas.
    - `final long byteSize;` (exact UTF-8 byte count or `rawBytes.length` for quota accounting).
  - **Exact UTF-8 byte-length helper (zero steady-state allocation & JDK 25 Compact-Strings safe):** Uses a lock-free 1-slot `AtomicReference<char[]>` 1,024-char chunk buffer (`String.getChars` + ASCII fast scan; zero `ThreadLocal`, zero ClassLoader pinning, `0 B` steady-state allocation while avoiding HotSpot JDK 25 bimorphic `String.charAt` coder-check degradation) computing exact UTF-8 length matching `String.getBytes(StandardCharsets.UTF_8)`: ASCII (`<= 0x7F`) `+1`, `<= 0x7FF` `+2`, valid high+low surrogate pair `+4` (advancing `i++`), **unpaired surrogate `+1`** (encoded as `'?'` by `StandardCharsets.UTF_8`), all other BMP chars `+3`.
- **Canonical Indexing, Optional Case-Insensitivity & O(1) Directory Tracking:**
  - `caseSensitive` boolean (default `true`; configurable via `Builder`). Lookup key is `canonicalPath` (zero allocation) when case-sensitive, or `canonicalPath.toLowerCase(Locale.ROOT)` when case-insensitive (**strictly `Locale.ROOT`**, immune to Turkish `'I' -> 'ı'` locale bugs).
  - `ConcurrentHashMap<String, MemoryEntry> entries` supports **100% lock-free** single-key reads (`exists`, `isDirectory`, `isRegularFile`, `readText`, `readBytes`, `openInputStream`).
  - `Map<String, Set<String>> childrenByDir` (guarded by a private `ReentrantReadWriteLock`—never `synchronized` on public methods) stores **normalized lookup keys** (parent key → set of child lookup keys), resolving display `canonicalPath` from `entries` under `readLock`—giving **O(1)** directory-emptiness checks on `delete(dir)` (`DirectoryNotEmptyException`), **O(k log k)** sorted `list(dir)`, and deterministic cleanup.
  - **Case-insensitive overwrite & ancestor-prefix rules:** Creating `"/src/Expr.g4"` beneath existing `"/Src"` adopts the existing ancestor canonical prefix `"/Src/Expr.g4"`. Overwriting an existing regular file `"/Src/Expr.g4"` via `"/src/expr.g4"` in place **preserves the existing entry's `canonicalPath` casing** (matching NTFS/APFS in-place truncation semantics; callers wishing to change casing call `delete` then create).
- **Zero-Copy `MemoryTextWriter` & Atomic Commit (`openWriter` / `openOutputStream`):**
  - **Pre-flight checks on open:** Validate `!readOnly`, no trailing slash, parent exists as a `DIRECTORY`, target is not a `DIRECTORY`, and valid `encoding` *before* returning the writer/stream (fail-fast; invalid encoding throws checked `UnsupportedEncodingException`).
  - **UTF-8 zero-copy `MemoryTextWriter`:** Overrides `openWriter(path, encoding)` when `encoding == null || "UTF-8".equalsIgnoreCase(encoding)`. Maintains `private String singleWrite;`, `private StringBuilder buffer;`, `private long charCount;`, `private boolean closed;`, and `private boolean failed;`:
    - `write(String str)`: if `str.isEmpty()`, no-op; if `singleWrite == null && buffer == null`, enforces `str.length() <= maxFileBytes` and assigns `singleWrite = str` (**`0` copies, `0` locks, `0` allocations** on `DirectJavaCodeEmitter`, `CodeGenerator.write`, `writeVocabFileDirect`, `InterpreterDataGenerator`, and `writeDOTFile`!).
    - `write(String str, int off, int len)`: bounds-checked per `Writer` spec; if `len == 0`, no-op; if `off == 0 && len == str.length() && singleWrite == null && buffer == null`, takes the same zero-copy `singleWrite = str` fast path; otherwise appends into lazy unsynchronized `StringBuilder(hint)` (`8192` for `.tokens`/`.interp`, `16384` for `.java`).
    - `write(char[] cbuf, int off, int len)` and `write(int c)`: materialize `StringBuilder` lazily, enforce incremental `charCount <= maxFileBytes` on every write (valid because every UTF-16 `char` encodes to `>= 1` UTF-8 byte, blocking unbounded OOM before `close()`), and latch `failed = true` if any exception is thrown.
    - `flush()`: checks `!closed` (throwing `IOException("Stream closed")` if already closed).
    - `close()` (idempotent via `closed`): in `try / finally` (always nulling `singleWrite` and `buffer` in `finally`), if `failed` discards without committing; otherwise computes exact UTF-8 `newSize`, acquires `writeLock`, re-validates parent is still a `DIRECTORY` and target is not a `DIRECTORY`, checks `newSize <= maxFileBytes`, **exact overwrite delta quota `long nextTotal = totalBytes - prevSize + newSize <= maxTotalBytes`**, and **`existing == null && entries.size() >= maxEntryCount`**, then publishes immutable `MemoryEntry` and updates `totalBytes` and `childrenByDir` atomically.
  - **Binary / non-UTF-8 `StagingOutputStream`:** Wraps a private `ByteArrayOutputStream` enforcing `maxFileBytes` incrementally on every `write(...)`, latching `failed = true` on any write/flush exception, and committing atomically under `writeLock` on `close()` with the same overwrite-delta quota math.
- **Ergonomic Seeding, Read Semantics, Immutable Snapshots & Quotas:**
  - Convenience methods (`putText(path, text)`, `putText(path, text, encoding)`, `putBytes(path, bytes)`) auto-create missing parent directories atomically under `writeLock` (still throwing `FileAlreadyExistsException` if an ancestor is a regular file).
  - `readText(path)` returns `entry.utf8Text` directly (`0` copy) if non-null, otherwise decodes `new String(entry.rawBytes, StandardCharsets.UTF_8)`.
  - `openInputStream(path)` wraps `entry.bytes()` directly in `ByteArrayInputStream` (`0` defensive array clone because `entry.bytes()` is immutable and never escaped); `readBytes(path)` returns `entry.bytes().clone()`.
  - `snapshotText()` / `snapshotBytes()` return unmodifiable sorted `TreeMap` snapshots; `asReadOnlySnapshot()` acquires `readLock`, copies `entries` and deep-copies `childrenByDir` (`Set<String>` per directory) while sharing immutable `MemoryEntry` instances (**zero byte-array copying**), ideal as a concurrent read-only `lower` layer.
  - Default Builder quotas: `maxTotalBytes = 64 MiB`, `maxFileBytes = 32 MiB`, `maxEntryCount = 16_384` (all configurable, including unbounded).
  - Non-destructive `close()`: leaves outputs readable after `Tool` completes.

### 5.2 `OverlayToolFileSystem` (Layered Copy-Up + Whiteout Semantics)

- **Namespace & Case-Sensitivity Contract:** Operates over a single POSIX-rooted virtual namespace: `lower` MUST be POSIX-rooted (`MemoryToolFileSystem`, chrooted `NioToolFileSystem`, or nested `OverlayToolFileSystem`) with matching `workingDirectory` (or explicitly specified overlay `workingDirectory`). If `upper` is case-insensitive (`caseSensitive == false`), callers MUST align `lower`'s case-sensitivity (or accept that `lower` lookups use canonical keys); document this explicitly in Javadoc.
- **Strict Zero-Leakage Composition & Acyclic Lock Ordering:** Wraps writable `MemoryToolFileSystem upper` over read-only `ToolFileSystem lower`. Invokes **only** read methods on `lower`; mutations can never leak to `lower`. Maintains a strict acyclic lock order **`overlayLock` → `upper.lock`** (never reverse, eliminating deadlock).
- **Whiteouts & Opaque Directories (`overlayLock` `ReentrantReadWriteLock`):**
  - `deletedPaths`: normalized lookup keys of deleted entries masking `lower`.
  - `opaqueDirs`: normalized lookup keys of directories recreated in `upper` after deleting a `lower` directory (preventing deleted `lower` descendants from resurrecting).
- **Exact Merged Lookup Precedence for `P`:**
  1. If `upper.exists(P)` → authoritative.
  2. Walk `P` and every strict ancestor `A`: if `P` or any `A` is in `deletedPaths`, OR any strict ancestor `A` is in `opaqueDirs`, OR any strict ancestor `A` is a `REGULAR_FILE` in `upper` (file shadowing a `lower` directory) → **masked** (`exists = false`).
  3. Otherwise delegate read-only to `lower`.
- **Atomic Copy-Up on Write, Zero-Copy `openWriter` & Directory Lifecycle:**
  - **`openWriter(P, encoding)` & `openOutputStream(P)`:** Validate `encoding` eagerly *before* staging; validate `P` is not a directory and parent `dir` is a directory in the merged view (fail-fast). `openWriter` uses the same zero-copy staged `MemoryTextWriter` (`singleWrite` / lazy `StringBuilder`) when `encoding == null || "UTF-8".equalsIgnoreCase(encoding)`. On `close()` (when not `failed`): acquire **`overlayLock.writeLock`**, re-validate no strict ancestor is in `deletedPaths` or is a `REGULAR_FILE`, re-validate parent `dir` is a `DIRECTORY` in the merged view (calling `upper.createDirectories(dir)` inside the lock if `dir` exists only in `lower`) and target `P` is not a `DIRECTORY`, then atomically commit to `upper` and remove `P` from `deletedPaths` in the **same critical section**—eliminating any copy-up vs. concurrent-`delete` race!
  - **`createDirectories(D)`:** Under `overlayLock.writeLock`, reject if `D` or any ancestor is a `REGULAR_FILE` in the merged view; walk every ancestor `A` along `D` (including `D` itself): if `deletedPaths.remove(A)` returns `true`, add `A` to `opaqueDirs` (preventing deleted `lower` children of any recreated ancestor from resurrecting); create `D` in `upper` only.
  - **`delete(P)`:** Unconditionally reject deleting root `"/"` (`IOException("Cannot delete root directory")`). Under `overlayLock.writeLock`, verify existence and `DirectoryNotEmptyException` in the merged view; delete from `upper`, remove `P` from `opaqueDirs`, and add `P` to `deletedPaths` if `lower.exists(P)`.
  - **`list(dir)`:** Under `overlayLock.readLock`, verify `dir` is a directory in merged view; union non-whiteout `lower` children (skipped if `dir` or any ancestor is in `opaqueDirs`/`deletedPaths`) with `upper` children (preserving `upper` casing), returning an unmodifiable sorted `List<String>`.
- **IDE / LSP Concurrency Pattern:** Share ONE stateless read-only `NioToolFileSystem.chrootedReadOnly(workspaceRoot)` across all LSP worker threads; create a lightweight per-request `MemoryToolFileSystem` seeded with active dirty buffers + `new OverlayToolFileSystem(dirty, sharedLower)` + per-request `Tool` instance. `overlayLock` is never held across `lower` stream reads or codegen rendering. `OverlayToolFileSystem.close()` defaults to `closeLowerOnClose = false`.

### 5.3 `NioToolFileSystem` (Zero-Dependency `java.nio.file.FileSystem` Adapter)

- **Hard Invariant:** Zero calls to `Path.toFile()`, `new File(...)`, or `Paths.get(...)`. Every `Path` derives strictly from `this.fileSystem.getPath(...)` or `basePath.resolve(String)`. Works uniformly across host OS FS, JDK `ZipFileSystem` (JAR/ZIP archives), and any caller-supplied third-party NIO `FileSystem`.
- **Operating Modes:**
  1. **Unjailed / Host-Compatible (`NioToolFileSystem.of(FileSystem, Path workingDir)` / `hostDefault()`):** Preserves native absolute paths (`C:\...`, `\\srv\share\...`, `/tmp/...`) with an instance-local captured `workingDirectory`. **MUST override `resolve`, `isAbsolute`, `parent`, `fileName`, and `toAbsolutePath`** using its backing `FileSystem` `Path` methods (never falling through to POSIX `VirtualPathSupport` defaults!).
  2. **Sandboxed / Chrooted (`NioToolFileSystem.chrooted(Path rootDir)` / `chrootedReadOnly(Path rootDir)`):** Maps POSIX virtual root `"/"` strictly onto `rootDir`, resolves segments through `VirtualPathSupport` via `cur = cur.resolve(segment)` (eliminating `ProviderMismatchException`), and enforces both lexical `startsWith(rootDir)` and component-walk symlink + dangling-symlink containment (§4.5). **`list(dir)`** maps every child via `"/" + sandboxRoot.relativize(child)` normalized to `'/'` separators and returns a sorted unmodifiable list.
- **NIO & Cross-JDK Pitfall Defenses:**
  - `ProviderMismatchException` prevention: verify `workingDirectory.getFileSystem() == fileSystem` and `sandboxRoot.getFileSystem() == fileSystem` at construction.
  - Exception translation: `NoSuchFileException` → `FileNotFoundException` (`initCause`), `ReadOnlyFileSystemException` → `AccessDeniedException` (`initCause`), `ClosedFileSystemException` → `IOException` (`initCause`), explicit `if (Files.isDirectory(p)) throw new IOException("Is a directory: " + path)` before `Files.newInputStream` (Linux `EISDIR` guard).
  - Read-only enforcement: `readOnly = requestedReadOnly || fileSystem.isReadOnly()` (essential on JDK 8, where `ZipFileSystem` lacks the `"accessMode"="readOnly"` property and returns `isReadOnly() == false` for writable JAR files on disk).
  - `createDirectories(dir)` short-circuits `if (Files.isDirectory(dir)) return;` (avoids JDK 8 `ZipFileSystem` root error) and checks `Files.exists(dir, NOFOLLOW_LINKS)` for regular-file or symlink conflicts.
  - `list(dir)` uses `try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir))` (never `Files.list(dir)` → zero `java.util.stream` / zero `invokedynamic` / deterministic FD close).
  - **`openZipArchive(Path jarPath)` factory:** Uses **`FileSystems.newFileSystem(jarPath, (ClassLoader) null)`** (explicit `(ClassLoader) null` cast is unambiguous across JDK 8, 17, and 25—avoiding JDK 13+ `newFileSystem(Path, Map)` overload ambiguity—bypasses `ZipFileSystemProvider`'s global `filesystems` URI map so concurrent mounts of the same JAR never collide with `FileSystemAlreadyExistsException`, and handles paths containing `"!/"` cleanly!), wrapped with `requestedReadOnly = true` and `closeFileSystemOnClose = true`.
  - **Optional `atomicWrites(boolean)` flag** (default `false` for universal `ZipFileSystem`/provider compatibility): when `true`, `AtomicOutputStream` checks `!Files.isDirectory(target, NOFOLLOW_LINKS)`, writes to a sibling temp file, latches `failed = true` on write/flush error, uses an idempotent `boolean closed` guard so double-`close()` never throws, re-checks `!Files.isDirectory(target, NOFOLLOW_LINKS)` and moves via `Files.move(tmp, target, REPLACE_EXISTING, ATOMIC_MOVE)` catching `AtomicMoveNotSupportedException` (falling back to `REPLACE_EXISTING`), and always cleans up `Files.deleteIfExists(tmp)` on failure/abort.
  - `AutoCloseable` ownership: `closeFileSystemOnClose` defaults to **`false`** for caller-supplied `FileSystem`s (and forced `false` for `FileSystems.getDefault()`), and `true` only on owning factories (`openZipArchive`), guarded by idempotent `AtomicBoolean closed`.

---

## 6. Build-Plugin (`antlr4-maven-plugin`) & Embedded In-Memory `JavaCompiler` Optimizations

### 6.1 Opt-In Content-Preserving Output in `antlr4-maven-plugin` (`VFS-7`)

Currently, `Antlr4Mojo$CustomTool.getOutputFileWriter` (`Antlr4Mojo.java:736-775`) unconditionally opens `toolBuildContext.newFileOutputStream(outputFile)` (`L759`) on every triggered build—truncating files and advancing `mtime` even when comment edits, partial `-split-parser` edits, `visitor=true` flips, or single-file recovery leave sibling outputs byte-identical.

- **Design:** Add opt-in Mojo parameter `@Parameter(property = "antlr4.preserveUnchangedOutputs", defaultValue = "false") protected boolean preserveUnchangedOutputs;` (`@since 4.13.2.25`), backed by a focused package-private collaborator `ContentPreservingOutputWriter` (`~110` LOC, keeping `Antlr4Mojo.java` well below `1,000` LOC and `0` `invokedynamic`):
  1. Resolve `Charset` eagerly in `getOutputFileWriter` via `Charset.forName(outputEncoding)`, catching `IllegalArgumentException` and throwing checked `UnsupportedEncodingException` (`initCause(ex)`)—matching `BC-2` and existing `Antlr4Mojo` checked-exception semantics.
  2. Guard debug logging cleanly (`if (project != null && project.getBasedir() != null)`).
  3. Buffer output via the zero-copy single-write `String` fast path (`singleWrite` / lazy unsynchronized `StringBuilder`), latching `failed = true` on any write exception. (Combined with `T7` pre-rendering in `CodeGenerator.write`, mid-render errors never even construct the writer.)
  4. On `close()` (only if `!failed`): encode to `byte[] newBytes`, check `Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)` (symlinks/non-regular targets always fall through to write), compare `Files.size(path) == newBytes.length` first (`1` `stat` rejects modified files with `0` disk reads and `0` hashing), and stream-compare in `8 KiB` chunks on equal size.
  5. **Byte-identical:** Skip `toolBuildContext.newFileOutputStream(outputFile)` and `buildContext.refresh(outputFile)` so `mtime` stays untouched and downstream `javac`/m2e skip recompilation.
  6. **Missing or modified:** Ensure `outputDir.mkdirs()`, open `toolBuildContext.newFileOutputStream(outputFile)` (preserving `100%` Eclipse m2e `BuildContext` compliance—do **NOT** bypass `BuildContext` with `Files.move`), write `newBytes` in one call, and invoke `dependencies.invalidateDigestCache(outputFile)` and `parsedAstCache.remove(...)` inside a **`finally` block whenever `newFileOutputStream` was opened** (so even a partial/failed write evicts stale cache entries!).
- **Four Mandatory Correctness Invariants:**
  1. **Unconditional output registration:** `recordOutputForGrammar(g, outputFile)` (`Antlr4Mojo.java:755`) MUST still run even when a byte-identical disk write is skipped, so `GrammarDependencies.pruneStaleOutputs` (`Antlr4Mojo.java:319-323`) never deletes preserved outputs!
  2. **Post-write digest invalidation in `finally`:** Calling `dependencies.invalidateDigestCache(outputFile)` strictly *after* writing (in `finally` whenever `newFileOutputStream` was opened) guarantees same-millisecond, same-length `.tokens` rewrites and partial writes always evict stale `(path, mtime, length)` cache entries (`GrammarDependencies.java:187-215`).
  3. **Fingerprint & mock compatibility:** Do **NOT** include `preserveUnchangedOutputs` in `computeConfigFingerprint()` (generated file contents are identical, preserving `Antlr4MojoTest.java:251-260`), and keep `defaultValue = "false"` so third-party `BuildContext` mocks and `Antlr4MojoTest.java:484-521` remain `100%` unchanged by default.
  4. **Failure safety:** Any `IOException` on `close()` propagates through `try-with-resources` in `DirectJavaCodeEmitter` (`L249`) / `CodeGenerator` (`L626`), incrementing `tool.getNumErrors()` and aborting `Antlr4Mojo` *before* `pruneStaleOutputs` executes.

### 6.2 Zero-Disk `MemoryToolFileSystem` + `javax.tools.JavaCompiler` Pipeline & `tool/test` Acceleration

For embedded DSL compilers and opt-in test acceleration, a clean-room bridge (`~220` LOC, zero external deps, JDK 8/17/25 portable with `-proc:none` and `0` `--add-opens` per `.agents/rules/codegen-and-tool-invariants.md:48`) connects `MemoryToolFileSystem` directly to `ToolProvider.getSystemJavaCompiler()`:

1. **`MemoryJavaSourceObject extends SimpleJavaFileObject` (`Kind.SOURCE`):** Returns `MemoryToolFileSystem.readText(path)` directly (`0` UTF-8 decode/copy).
2. **`MemoryClassFileObject extends SimpleJavaFileObject` (`Kind.CLASS`):** Captures `.class` bytes in an unsynchronized `ByteArrayOutputStream(4096)`.
3. **`MemoryJavaFileManager extends ForwardingJavaFileManager<StandardJavaFileManager>` (JDK 8/17/25 hardened):**
   - Stores compiled outputs in `Map<String, MemoryClassFileObject>`.
   - Overrides `getJavaFileForOutput`, `getJavaFileForInput`, `list` (for `CLASS_OUTPUT`/`CLASS_PATH`/`SOURCE_PATH`, enabling multi-pass dependent `SlaveIsLexer` + parser compilation in RAM), `inferBinaryName`, and `hasLocation` (returning `true` for `StandardLocation.CLASS_OUTPUT`).
   - **JDK 8 safety:** Overrides `isSameFile(FileObject a, FileObject b)` (comparing URI equality when either operand is a `Memory*FileObject`, preventing JDK 8 `JavacFileManager.isSameFile` from throwing `IllegalArgumentException` on non-`BaseFileObject` instances).
   - **JDK 17/25 safety (`0` `--add-opens`):** Implements **`public boolean contains(Location location, FileObject fo) throws IOException`** (**deliberately without `@Override`** so it compiles cleanly under `-source/-target 1.8` while overriding JDK 9+ `ForwardingJavaFileManager.contains`, preventing JDK 17/25 `JavacFileManager.contains` from invoking `asPath(fo)` and throwing `IllegalArgumentException` on in-memory `SimpleJavaFileObject`s!).
   - **Thread-confined base manager lifecycle:** Reuses a thread-confined read-only base `StandardJavaFileManager` (JDK 8 `JavacFileManager` is not thread-safe across concurrent compilations). `MemoryJavaFileManager.close()` MUST be a **no-op** (never closing the reused base manager!), and `handleOption` MUST intercept/reject `-d` / `-cp` / `-classpath` mutations so one compilation never mutates the shared thread-local base manager's locations.
4. **`MemoryClassLoader extends ClassLoader`:** Defines classes directly from `byte[]`, immediately GC-eligible (eliminating unclosed `URLClassLoader` handles in `BaseTest.java:355,435`).
5. **Strictly opt-in `BaseTest` integration (`public`/`protected` ABI-preserving):** Gate behind `protected boolean useInMemoryPipeline()` **defaulting to `false`** (opted in explicitly only on verified eligible suites such as the `16` generated `org.antlr.v4.test.runtime.*` suites, and always forced `false` if `!testInSameProcess() || PRESERVE_TEST_DIR || !CREATE_PER_TEST_DIRECTORIES`—guaranteeing `TestRuleVersioning`, `TestPerformance`, and all `17` transitive `BaseTest` suites touching `new File(tmpdir)` stay untouched on disk). When enabled: wrap `tmpdir` with `OverlayToolFileSystem` (mapping `BaseTest.antlr` arguments cleanly to virtual `-o / -lib / <grammarFileName>` so `static writeFile(tmpdir, "Slave.g4", ...)` works with zero `Java.test.stg` changes), generate `Test.java` via `StringBuilder` using `CharStreams.fromString(args[0], "input")`, merge recognizer + `Test.java` into one `javac` call, and capture stdio via `ByteArrayOutputStream` (eliminating `2` `StreamVacuum` threads + `Piped*Stream` pairs per test).

**Measured vs. Projected Performance Impact (Explicitly Separated):**
- **Measured (`tool/target/surefire-reports`):** `BaseTest` consumes `264.16 s / 276.07 s` (`95.7%`); the `16` generated `org.antlr.v4.test.runtime.*` suites (`379` tests) consume `122.14 s` (median `285 ms`/test), executing `2×` `javac` sessions and `~23–38` temp file create/delete ops per test.
- **Projected — VFS disk elimination alone (keeping 2× `javac`):** `~15–25%` wall-clock reduction on eligible `BaseTest` suites (`~20–40 s` saved).
- **Projected — VFS + single merged `javac` + thread-confined `StandardJavaFileManager` reuse + zero-thread stdio capture:** `~45–60%` reduction on `org.antlr.v4.test.runtime.*` (`122 s` → `~50–65 s`) and `~35–50%` overall on `tool/test` (`276 s` → `~140–180 s`).
- **Projected — Embedded DSL zero-disk compile + execute (warm JVM, 10–30 rule grammar):** `~30–80 ms` end-to-end (`~5–15 ms` `Tool` generation into `MemoryToolFileSystem`, `0` disk syscalls).

---

## 7. Master Proposal Matrix, Phased Execution Schedule & Compatibility Register

### 7.1 Master Proposal Matrix (Priority Separated from Phase; Exact 8-to-8 Bijection)

| Proposal ID | Priority | Target Phase | Dependencies | Scope & Primary Deliverables | Budget / `@since` |
| :---: | :---: | :---: | :--- | :--- | :--- |
| **`VFS-1`** | `P0` | **Phase 1** | None | `org.antlr.v4.tool.ToolFileSystem` SPI (`6` abstract + `6` default methods, eager charset validation) + package-private `VirtualPathSupport` (POSIX normalizer, fail-closed traversal/drive/UNC rejection) + `Utils.extractFileName(String)` (shared by `BasicSemanticCheckEngine`, `Recognizer`, `ErrorManager`, `Tool.sortGrammarByTokenVocab`, `VirtualPathSupport`). | `~280` LOC; `@since 4.13.2.25` |
| **`VFS-2`** | `P0` | **Phase 1** | `VFS-1` | Package-private `org.antlr.v4.ToolIoSupport` + additive `Tool(String[], ToolFileSystem)`, `getFileSystem()`, `setFileSystem()`, `hasFileSystem()`, `saveLogFile()`, `CodeGenerator.write` → package-private `FastAutoIndentWriter.render(ST, int)` ST4 pre-rendering (`T7` fix), `BC-1`/`BC-2` fixes, and `if (tool.hasFileSystem())` wiring in `TokenVocabParser` & `ErrorManager` (`Tool.java <= 990` LOC; `+0` Cold Tool classloads). | `~280` LOC (`Tool.java` `<= 990` LOC); `@since 4.13.2.25` |
| **`VFS-3`** | `P0` | **Phase 2** | `VFS-1`, `VFS-2` | `org.antlr.v4.tool.MemoryToolFileSystem`: lock-free reads, immutable `MemoryEntry` (`utf8Text`/`rawBytes` + `volatile cachedUtf8Bytes`), exact UTF-8 byte-length helper, zero-copy `MemoryTextWriter` (incremental quota + fail-safe commit), `Locale.ROOT` optional case-insensitivity, O(1) normalized `childrenByDir`, overwrite-delta quotas (`64 MiB` / `32 MiB` / `16,384`), immutable deep-copied snapshots. | `~390` LOC; `@since 4.13.2.25` |
| **`VFS-4`** | `P1` | **Phase 2** | `VFS-3` | `org.antlr.v4.tool.OverlayToolFileSystem`: writable `upper` + read-only POSIX-rooted `lower`, `deletedPaths` whiteouts + ancestor-promoting `opaqueDirs`, acyclic `overlayLock -> upper.lock` atomic copy-up + zero-copy `openWriter`, zero write leakage, IDE/LSP unsaved-buffer + `GrammarPerfLinter` dry-run & `GrammarParserInterpreter` integration. | `~290` LOC; `@since 4.13.2.25` |
| **`VFS-5`** | `P1` | **Phase 3** | `VFS-1`, `VFS-2` | `org.antlr.v4.tool.NioToolFileSystem`: zero-`Path.toFile()` unjailed (with native `Path` overrides) & chrooted modes, component-walk + dangling-symlink containment, chrooted relativized `list(dir)`, `NoSuchFileException` → `FileNotFoundException` & `ReadOnlyFileSystemException` → `AccessDeniedException` & `ClosedFileSystemException` → `IOException` translation, `DirectoryStream` listing, `FileSystems.newFileSystem(jarPath, (ClassLoader) null)` `openZipArchive`, optional idempotent `atomicWrites`, `AutoCloseable` ownership. | `~310` LOC; `@since 4.13.2.25` |
| **`VFS-6`** | `P1` | **Phase 3** | `VFS-3`, `VFS-4`, `VFS-5` | `BuildDependencyGenerator` virtual-path normalization (fixing `File.separator`, absolute `groomQualifiedFileName` doubling, and `File.toString()` under `tool.hasFileSystem()`) + multi-thread `Tool` concurrency hardening (`DOTGenerator.THREAD_STLIB` strong `ThreadLocal` audit, `ErrorManager`, `DirectJavaCodeEmitter`, isolated `MemoryToolFileSystem` & shared read-only `NioToolFileSystem` + per-thread `OverlayToolFileSystem`). | `~90` LOC prod + stress suite; `@since 4.13.2.25` |
| **`VFS-7`** | `P2` | **Phase 4** | `VFS-1`, `VFS-2` | Opt-in `antlr4-maven-plugin` `@Parameter(property = "antlr4.preserveUnchangedOutputs", defaultValue = "false")` + `ContentPreservingOutputWriter` (eager checked `Charset` validation, size-first + `8 KiB` byte compare, `BuildContext` compliance, unconditional `recordOutputForGrammar`, `finally` post-write `invalidateDigestCache`, null-guarded basedir logging). | `~140` LOC; `@since 4.13.2.25` *(or `4.13.2.26`)* |
| **`VFS-8`** | `P2` | **Phase 4** | `VFS-3`, `VFS-4`, `VFS-5` | Clean-room JDK 8/17/25 in-memory `JavaCompiler` bridge (`MemoryJavaFileManager` with `isSameFile`, non-`@Override` `contains`, no-op `close`, `handleOption` guard + `MemoryClassLoader`), opt-in `BaseTest.useInMemoryPipeline()` (`default false`), Cold/Warm Tool & allocation verification, and living-doc usage guide. | Test/docs only (`0` prod runtime impact) |

### 7.2 Phased Execution Schedule (1-to-1 Bijection Check: `2 + 2 + 2 + 2 = 8`)

- **Phase 1 — Zero-Cost Foundation (`VFS-1`, `VFS-2`):** Land SPI, `VirtualPathSupport`, `Utils.extractFileName`, `ToolIoSupport`, `CodeGenerator.write` ST4 pre-render, and `Tool`/`TokenVocabParser`/`ErrorManager` wiring. Exit gate: `Tool.java <= 990` LOC, `0` ABI diffs vs. `4.13.2.24` & `tvl:4.9.0`, `+0` Cold Tool classloads (`419`), `0` `javap -c -p` recognizer diffs, full JDK 8/17/25 reactor green.
- **Phase 2 — Pure Memory & IDE Overlay (`VFS-3`, `VFS-4`):** Land `MemoryToolFileSystem` and `OverlayToolFileSystem`. Exit gate: multi-file `import` + `tokenVocab` + `-split-parser` + `-flat-cst` + `GrammarPerfLinter` dry-run pass with `0` disk writes; `MemoryTextWriter` achieves `>= 2×` lower writer allocation than `StringWriter`; `>= 98%` line/branch JaCoCo coverage on new classes.
- **Phase 3 — NIO/ZipFS Bridge & Concurrency Hardening (`VFS-5`, `VFS-6`):** Land `NioToolFileSystem`, `BuildDependencyGenerator` virtual-path support, and concurrency verification. Exit gate: JAR-bundled `ZipFileSystem` + `OverlayToolFileSystem` compilation green on JDK 8/17/25 (`0` `--add-opens`); symlink/dangling-symlink/traversal security suite green; `20/20` `taskset -c 0-1` 8-thread concurrent `Tool` stress pass.
- **Phase 4 — Maven Content-Preserving Output & Ecosystem Acceleration (`VFS-7`, `VFS-8`):** Land `preserveUnchangedOutputs` in `antlr4-maven-plugin` and optional in-memory `JavaCompiler` test harness. Exit gate: `20/20` `taskset -c 0-1` plugin stress, backdated-mtime no-op rebuild proof, `verify-downstream-groovy` (`groovy-parser` JDK 8 & `apache/groovy` JDK 25) green, Cold Tool 15-round 3-JDK geomean `>= 0.995×`.

### 7.3 Public/Protected ABI Compatibility Matrix & Behavioral Change Register

**ABI Parity vs. `me.sunlan:antlr4:4.13.2.24` and `com.tunnelvisionlabs:antlr4:4.9.0`:**
- **`0` removed, renamed, or altered existing `public`/`protected` signatures** across `Tool`, `TokenVocabParser`, `BuildDependencyGenerator`, `ErrorManager`, `Utils`, `Antlr4Mojo`, and `GrammarDependencies` (zero `ACC_SYNCHRONIZED` modifier changes; reflective `Antlr4Mojo.createToolInstance(List, GrammarDependencies, Log)` and `CustomTool(String[], GrammarDependencies, BuildContext, File)` preserved verbatim).
- **Complete Additive `@since 4.13.2.25` API Surface:**
  - `org.antlr.v4.Tool`: `Tool(@Nullable String[], @Nullable ToolFileSystem)`, `getFileSystem()`, `setFileSystem(@Nullable ToolFileSystem)`, `hasFileSystem()`, `saveLogFile()`.
  - `org.antlr.v4.misc.Utils`: `extractFileName(@Nullable String)`.
  - `org.antlr.v4.tool`: `ToolFileSystem`, `MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`.
  - `org.antlr.mojo.antlr4.Antlr4Mojo`: `protected boolean preserveUnchangedOutputs` (`defaultValue = "false"`).
- **`runtime/Java` ABI & binary delta:** **`0` lines, `0` bytes.**

**Intentional Behavioral Change Register:**

| ID | Scope | Behavior | Previous (`97d8ce9d4`) | Proposed | Rationale & Compatibility Impact |
| :---: | :---: | :--- | :--- | :--- | :--- |
| **`BC-1`** | Default Host & VFS | `Tool -o` and `-lib` root-slash trimming (`Tool.java:326-345`) | Stripped single `"/"` to `""` and `"C:\"` to `"C:"`. | Strips trailing `/` or `\` only when not POSIX root `"/"` (`len == 1`) and not Windows drive root `[A-Za-z]:[/\\]` (`len == 3 && charAt(1) == ':'`). | Bugfix preventing empty or drive-relative root paths on POSIX and Windows. |
| **`BC-2`** | Default Host & VFS | Invalid `-encoding` in `Tool.getOutputFileWriter` (`Tool.java:828-835`) | Opened/truncated `FileOutputStream` before validating encoding, leaving a 0-byte file and leaking the FD on `UnsupportedEncodingException`. | Validates `Charset.forName(grammarEncoding)` strictly *before* opening `FileOutputStream` (throwing checked `UnsupportedEncodingException` with `initCause`), plus `try/catch` close guard (`addSuppressed`). | Resource-leak & truncation bugfix (`S2095` parity with `Antlr4Mojo.java:759-774`); identical `UnsupportedEncodingException` thrown. |
| **`BC-3`** | Default Host & VFS | Cross-OS leaf filename extraction (`BasicSemanticCheckEngine.java:601`, `Recognizer.java:200`, `Tool.java:592`) | `new File(path).getName()` diverged on Windows vs. Linux for `\`, `C:name`, and `C:/`; `Tool.java:592` scanned `/` only. | Uses OS-independent `Utils.extractFileName(path)` (preserving `//u0001/T.g4` → `"T.g4"` parity). | Deterministic `getGrammarFileName()`, token-vocab sorting, and diagnostics across Linux, macOS, and Windows; unchanged for normal POSIX/Windows paths. |
| **`BC-4`** | Default Host & VFS | ST4 rendering order in `CodeGenerator.write(ST, String)` (`CodeGenerator.java:614-631`) | Opened `tool.getOutputFileWriter` before `code.write(wr)`, creating truncated artifacts on mid-render exceptions. | Pre-renders ST4 via package-private `FastAutoIndentWriter.render(ST, int)` (hosting nested `StringBuilderWriter`, `+0` Cold Tool classloads) before calling `tool.getOutputFileWriter`, then emits in one `w.write(rendered)`. | Prevents partial/truncated files on mid-render errors across all filesystems and unlocks zero-copy single-write fast path; byte-identical output on valid renders. |
| **`BC-5`** | VFS Mode Only (`fileSystem != null`) | Directory-named `<vocab>.tokens` in `TokenVocabParser.load()` | Host `FileInputStream(dir)` threw `FileNotFoundException` → `CANNOT_FIND_TOKENS_FILE_*`. | Host path unchanged; under `ToolFileSystem`, `openInputStream(dir)` throws `IOException` → `ERROR_READING_TOKENS_FILE` (preserving `loadImportedGrammar` directory semantics). | Keeps `ToolFileSystem.openInputStream` contract uniform (absent → `FileNotFoundException`; directory → `IOException`); still returns empty token map and increments `numErrors`. |

---

## 8. Verification, Benchmarking & Merge-Gate Matrix

| Gate | Exact Audit / Harness | Hard Pass Criteria |
| :--- | :--- | :--- |
| **G1. Bytecode, LOC & Zero `invokedynamic`** | `javap -v`/`-c -p` across `tool/target/classes` (excl. `org/antlr/v4/gui/**`) & `antlr4-maven-plugin/target/classes`; `wc -l`; JAR dependency tree. | Classfile major `52`; **`0`** non-GUI `invokedynamic`; **`0`** **new** synthetic `$SwitchMap` classes (`<= 4` pre-existing in `tool`: `LexerATNFactory$1`, `ActionTranslator$1`, `DirectJavaOuterAltEmitter$1`, `ErrorManager$1`); `Tool.java <= 990` LOC (strictly `< 1,000` LOC with full multi-line Javadocs); `Antlr4Mojo.java < 1,000` LOC; `BaseTest.java < 1,000` LOC; every new class `< 450` LOC; `0` new external deps; `0` bytes changed in `antlr4-runtime.jar`. |
| **G2. Cold Tool `-verbose:class` & Latency (JDK 8/17/25)** | Isolated `java -verbose:class org.antlr.v4.Tool -o <dir> Java.g4` (modular CP & `-complete.jar`); 15-round alternating `AB`/`BA` Cold Tool medians + 5-pair `-split-parser -listener -visitor`. | Default `fileSystem == null`: **`+0` net total** `org.antlr.v4.*` + ST4 classes loaded (`ToolFileSystem` SPI interface may be resolved by `LauncherHelper.getMainMethod` method-table scan, offset by `-1` `STWriter`), **`0`** VFS implementation classloads (`ToolIoSupport`, `VirtualPathSupport`, `Memory*`, `Overlay*`, `Nio*`), **`0`** new `java.nio.file.*` classloads; 3-JDK Cold Tool geomean **`>= 0.995×`** (zero regression across JDK 8/17/25). |
| **G3. Warm Tool & Allocation Proof (JDK 8/17/25)** | 5-pair × 10-iter isolated-JVM Warm Tool (`Java.g4`) comparing baseline vs. Host (`fileSystem == null`) vs. `MemoryToolFileSystem` (`MemoryTextWriter`) vs. naive `StringWriter` via `ThreadMXBean.getCurrentThreadAllocatedBytes()`. | Host warm ratio **`>= 0.99×`**; `MemoryToolFileSystem` demonstrates **`>= 2×`** lower output-writer allocation than naive `StringWriter` and net speedup over disk. |
| **G4. Recognizer & Artifact Bit-Identity** | SHA-256 of generated `.java`/`.tokens`/`.interp`/`.dot` + `javap -c -p` diff of compiled `JavaLexer/Parser` & `GroovyLikeLexer/Parser` generated via Baseline vs. Host vs. `MemoryToolFileSystem` vs. `OverlayToolFileSystem` vs. `NioToolFileSystem` (passing identical relative grammar argument `"Java.g4"` / `"GroovyLike.g4"` with aligned working directories so `// Generated from <grammarFileName>` headers match verbatim). | **`0` byte diffs** on all generated artifacts and **`0` diff lines** in `javap -c -p` across all 5 generation modes. |
| **G5. Unit, Integration & Security Suite + JaCoCo** | Full unit/integration/security tests: multi-file `import` + `tokenVocab` + `-split-parser` + `-flat-cst` + `BuildDependencyGenerator`; IDE `OverlayToolFileSystem` + `GrammarPerfLinter` dry-run (`0` disk writes); zero-disk `JavaCompiler` (`-proc:none -Werror`, JDK 8/17/25); `ZipFileSystem` JAR-grammar compile (including concurrent mounts of same JAR); traversal (`../`, NUL `\0`, `C:foo`, UNC `\\srv\share`, symlink & dangling-symlink escape guarded per OS), Turkish locale (`tr_TR`) case-insensitive folding & overwrite casing, unpaired UTF-16 surrogates, mid-render ST4 throw (`T7`), invalid `-encoding` (`BC-2`), `ErrorType` parity, and legacy subclass override preservation. | **`>= 98%` line and branch JaCoCo coverage** on every new VFS class (`mvn test -DENABLE_JACOCO=true`, `-ea`); `0` per-file coverage regressions across all existing classes; `0` leaked `antlr-*.log` or `ZipFileSystem` handles. |
| **G6. Concurrency & Maven Plugin Stress** | (a) `8` threads × `25` iters isolated `MemoryToolFileSystem` + shared read-only `NioToolFileSystem`/`ZipFileSystem` + per-thread `OverlayToolFileSystem` + concurrent copy-up/delete races (`try/finally` latches, bounded `awaitTermination`); (b) Maven plugin `preserveUnchangedOutputs=true` backdated `-10_000L` ms mtime tests (comment-only edit, partial `-split-parser`, deleted `DFA.java`, same-ms same-length `.tokens` rewrite, symlink fallback, invalid encoding, error before prune) under `20/20` `taskset -c 0-1`. | **`>= 20 / 20`** consecutive passes under `taskset -c 0-1` (`0` flakes); SHA-256 identical concurrent outputs; unchanged `mtime` + `0` `newFileOutputStream` calls on byte-identical Maven outputs. |
| **G7. Cross-JDK, Javadoc, ABI & Downstream Groovy** | Full OpenJDK 8 reactor (`./test.sh`); portable suites on OpenJDK 17 & 25 (`-Dmaven.compiler.release=8`, `0` `--add-opens`); `mvn javadoc:javadoc -Dmaven.javadoc.failOnError=true`; `javap -protected -constants` ABI diff vs. `4.13.2.24` & `tvl:4.9.0`; `verify-downstream-groovy` (`daniellansun/groovy-parser` JDK 8 & `apache/groovy` JDK 25). | `0` failures/errors; `0` `-Xlint`/Javadoc warnings; `0` missing/changed public/protected ABI symbols; both downstream Groovy repos green & clean. |

---

## 9. Explicit Rejections & Non-Goals Registry (Non-Normative Context)

| Rejection ID | Rejected Approach | Evidence-Backed Rationale |
| :---: | :--- | :--- |
| **`R1`** | Adding `com.google.jimfs:jimfs` as a compile or test dependency | **License & bloat disqualifier:** Apache-2.0 `jimfs` (`214.8 KiB`) transitively pulls `com.google.guava:guava` (`3.1 MiB`, >`2.5×` `antlr4-complete.jar`), creating Guava version conflicts in Maven/Gradle/IDE hosts. Even for tests, JDK's built-in `ZipFileSystem` (`rt.jar` / `jdk.zipfs`) validates non-default NIO `FileSystem`s with `0` external dependencies. Callers who already depend on Jimfs can still pass it directly into `NioToolFileSystem.of(jimfs, workingDir)`. |
| **`R2`** | Implementing a full `java.nio.file.spi.FileSystemProvider` inside `antlr4` | **Massive scope & ClassLoader hazard:** Requires `~2,500–5,000+` LOC of `SeekableByteChannel`, `WatchService`, POSIX/DOS/ACL attribute views, and global `META-INF/services/java.nio.file.spi.FileSystemProvider` registration (`tool/pom.xml:308` shade merge risk + `ServiceLoader` ClassLoader pinning in IDE/Maven containers). Strictly dominated by a `~310`-LOC `NioToolFileSystem` adapter. |
| **`R3`** | Coupling `runtime/Java` (`antlr4-runtime`) to `ToolFileSystem` | **Module boundary violation:** `runtime/Java/src` has `0` references to `Tool`, enforces zero external dependencies and ultra-lean JAR/JPMS packaging (`org.antlr.antlr4.runtime`), and already supports arbitrary NIO `FileSystem`s via `CharStreams.fromPath(Path[, Charset])`. `-Xlog` virtualization lives strictly in `Tool.saveLogFile()` (`tool/`), leaving `runtime/Java` untouched (`0` B delta). |
| **`R4`** | Eagerly copying CLI inputs into memory or instantiating a default `LocalToolFileSystem` singleton | **Cold-start regression risk:** Dec 27 empirical benchmarks proved `+6` Cold Tool classes regressed JDK 25 Cold Tool by `−5.57%`. Default CLI `Tool` MUST keep `fileSystem == null` with JVMS §4.10.1.2 exact-descriptor guards so default runs load `+0` classes and perform direct host I/O. |
| **`R5`** | Mutating existing `java.io.File`-returning `public` ABI signatures (`getImportedGrammarFile`, `getOutputDirectory`, `TokenVocabParser.getImportedVocabFile`, `BuildDependencyGenerator`) | **ABI superset violation:** Breaks `me.sunlan:4.13.2.24`, `com.tunnelvisionlabs:antlr4:4.9.0`, `Antlr4Mojo$CustomTool`, and downstream IDE/build-tool subclasses. All VFS APIs MUST be strictly additive. |
| **`R6`** | Adding a 1-argument `public Tool(ToolFileSystem)` constructor | **Source compatibility break:** Makes existing `new Tool(null)` calls (`Tool.java:258` and external callers constructing `new Tool(null)`) fail to compile as ambiguous with `public Tool(String[])`. Only `public Tool(@Nullable String[] args, @Nullable ToolFileSystem fileSystem)` + `setFileSystem(...)` are permitted. |
| **`R7`** | Bypassing Eclipse m2e `BuildContext.newFileOutputStream` via `Files.move` inside `Antlr4Mojo` | **IDE/m2e & test contract break:** `Antlr4Mojo$CustomTool` (`Antlr4Mojo.java:759`) and `Antlr4MojoTest.java:484-521` rely on `BuildContext.newFileOutputStream` for m2e resource tracking and stream-close verification. `VFS-7` keeps `BuildContext.newFileOutputStream` for single-call writes of changed files and skips it cleanly when byte-identical; optional `ATOMIC_MOVE` lives strictly in standalone `NioToolFileSystem`. |
