# ANTLR Tool Command-Line Options

Invoking `org.antlr.v4.Tool` without arguments prints the built-in usage summary. A JAR built from this tree prints `4.13.2.25-SNAPSHOT` (manifest `Implementation-Version`). Tag `4.13.2.24` prints `4.13.2.24`. When loaded outside a JAR (no manifest entry), `Tool.VERSION` falls back to `RuntimeMetaData.getRuntimeVersion()`.

```text
$ antlr4
ANTLR Parser Generator  Version 4.13.2.25-SNAPSHOT
 -o ___              specify output directory where all output is generated
 -lib ___            specify location of grammars, tokens files
 -atn                generate rule augmented transition network diagrams
 -encoding ___       specify grammar file encoding; e.g., euc-jp
 -message-format ___ specify output style for messages in antlr, gnu, vs2005
 -long-messages      show exception details when available for errors and warnings
 -listener           generate parse tree listener (default)
 -no-listener        don't generate parse tree listener
 -visitor            generate parse tree visitor
 -no-visitor         don't generate parse tree visitor (default)
 -split-parser       split generated parser into parser, contexts, and DFA files
 -flat-cst           generate opt-in flat-array CST parse entry for eligible pure grammars
 -static-lexer-dfa   generate opt-in AOT bounded static lexer DFA tables
 -static-parser-dfa  generate opt-in AOT bounded hybrid parser SLL DFA tables
 -perf-lint          emit performance optimization advisories for the grammar
 -package ___        specify a package/namespace for the generated code
 -depend             generate file dependencies
 -D<option>=value    set/override a grammar-level option
 -Werror             treat warnings as errors
 -XdbgST             launch StringTemplate visualizer on generated code
 -XdbgSTWait         wait for STViz to close before continuing
 -Xforce-atn         use the ATN simulator for all predictions
 -Xlog               dump lots of logging info to antlr-timestamp.log
 -Xexact-output-dir  all output goes into -o dir regardless of paths/package
```

---

## `-o outdir`

By default, ANTLR writes generated files next to the input grammar (or into the current directory). `-o` specifies the base output directory for generated parsers, lexers, listeners, visitors, `.tokens` files, and `.interp` files:

```text
$ antlr4 -o /tmp T.g4
$ ls /tmp/T*
/tmp/T.interp          /tmp/T.tokens          /tmp/TBaseListener.java
/tmp/TLexer.interp     /tmp/TLexer.java       /tmp/TLexer.tokens
/tmp/TListener.java    /tmp/TParser.java
```

See [`-Xexact-output-dir`](#-xexact-output-dir) below for how relative paths on grammar arguments interact with `-o`.

## `-lib libdir`

Specifies an explicit directory to search for imported grammars (`import`) and `.tokens` files referenced via `options { tokenVocab=...; }`. The path to the primary grammar argument itself must still be specified directly.

```antlr
// /tmp/B.g4
parser grammar B;
x : ID ;
```

```antlr
// A.g4
grammar A;
import B;
s : x ;
ID : [a-z]+ ;
```

```bash
antlr4 -lib /tmp A.g4
```

When resolving an imported grammar (`import`), `Tool.getImportedGrammarFile` searches for `<Name>.g4` before `<Name>.g` in the following order (note that `-o` is **never** searched for imported grammars):
1. `Tool.inputDirectory` if set programmatically, or the current working directory (`.`) on CLI invocations (where `inputDirectory` is `null`)
2. The directory containing the importing grammar file
3. The `-lib` directory (default `.`)

When resolving a `tokenVocab` `.tokens` file, `TokenVocabParser.getImportedVocabFile` searches in the following order (note that `libDirectory` defaults to `.`, so the current working directory is checked before `-o` when `-lib` is omitted):
1. The `-lib` directory (default `.`)
2. The `-o` output directory
3. The directory containing the importing grammar file

If no matching `.tokens` file is found, ANTLR reports `error(114): cannot find tokens file '<path>'` when `tokenVocab` is declared in the grammar, or `error(3): cannot find tokens file '<path>' given for '<grammar>'` when overriding a grammar-declared `tokenVocab` via `-DtokenVocab=...` (note: when the `.tokens` file is missing for a grammar that has no `tokenVocab` option in its `.g4` file, passing `-DtokenVocab=...` on the CLI currently throws an uncaught `NullPointerException` in `TokenVocabParser.load()` due to a null option AST node).

## `-atn`

Generates Graphviz DOT graph files representing the internal ATN (Augmented Transition Network) for each rule. Files are named `Grammar.rule.dot` (and `GrammarLexer.rule.dot` for lexer rules extracted from a combined grammar):

```antlr
// A.g4
grammar A;
s : b ;
b : ID ;
ID : [a-z]+ ;
```

```text
$ antlr4 -atn A.g4
$ ls *.dot
A.b.dot  A.s.dot  ALexer.ID.dot
```

## `-encoding encodingname`

Specifies the character encoding used both to **read** grammar / `.tokens` files and to **write** generated source files. When omitted, ANTLR uses the JVM's default charset (`Charset.defaultCharset()`, which is locale-dependent on Java 8–17 and UTF-8 by default on Java 18+). Pass `-encoding UTF-8` explicitly for reproducible cross-platform builds. This option affects only grammar/code-generation I/O, not the input encoding accepted by generated parsers at runtime (see [unicode.md](unicode.md)).

## `-message-format format`

Selects the StringTemplate message-formatting group from `tool/resources/org/antlr/v4/tool/templates/messages/formats/`. Built-in formats are `antlr` (default), `gnu` (Emacs-style), and `vs2005` (Visual Studio-style). To define a custom format `X`, place `org/antlr/v4/tool/templates/messages/formats/X.stg` on the classpath.

## `-long-messages`

Includes underlying exception details (when available) in formatted error and warning diagnostics.

## `-listener` / `-no-listener`

Controls parse-tree listener generation (`<Grammar>Listener.java` and `<Grammar>BaseListener.java`). `-listener` is enabled by default; pass `-no-listener` to suppress listener generation.

## `-visitor` / `-no-visitor`

Controls parse-tree visitor generation (`<Grammar>Visitor.java` and `<Grammar>BaseVisitor.java`). `-no-visitor` is the default; pass `-visitor` to enable visitor generation. Listeners and visitors are independent and may both be generated.

## `-split-parser`

*Opt-in fork flag (`@since 4.13.2.25`, gated by `Target.supportsSplitParser()`).* Splits a generated Java parser in a single pass into three source files—`<P>.java` (rule methods), `<P>Contexts.java` (nested `*Context` classes), and `<P>DFA.java` (serialized ATN, `_decisionToDFA`, and `_sharedContextCache`)—improving incremental `javac` compilation and IDE responsiveness on very large grammars without changing generated runtime semantics. Also supported directly in `me.sunlan:antlr4-maven-plugin` via `<splitParser>true</splitParser>` (`-Dantlr4.splitParser=true`).

## `-flat-cst`

*Opt-in fork flag (`@since 4.13.2.25`, gated by `Target.supportsFlatCst()`).* For statically verified eligible grammars (checked by `FlatCstEligibilityAnalyzer`: context-independent semantic predicates and context/label-free actions are allowed, whereas context-dependent predicates, actions referencing `$`/context/labels/`return`/reserved flat locals, `@init`/`@after`, `catch`/`finally`, rule args/returns/locals, custom `contextSuperClass`, `@leftfactor`, `> 65,536` rules / `> 16,383` alts, or `<name>Flat` rule-name collisions disqualify), generates a parallel data-oriented flat-array parse entry (`FlatCst` / `FlatCstBuilder` / `FlatCstCursor` / `FlatNodeView`) alongside the standard `ParserRuleContext` rule methods (`0`-byte diff on default builds when omitted). Pass `-perf-lint` together with `-flat-cst` to inspect `PL204` eligibility reasons if a grammar does not qualify.

## `-static-lexer-dfa`

*Opt-in fork flag (`@since 4.13.2.25`, gated by `Target.supportsStaticLexerDfa()`).* Precomputes bounded ASCII (`0..127`) lexer DFA tables at code-generation time (`StaticLexerDfaBuilder` + Hopcroft `StaticLexerDfaMinimizer`, factoring keywords via `LexerKeywordTable` before subset construction, capped at `4,096` states per mode and `128 KiB` encoded payload) and embeds 4-aligned `65,532`-char Base64 segments in a lazily initialized `StaticDfaHolder` (`DirectJavaStaticDfaEmitter`, byte-identical to `Java.stg`). At runtime, `StaticLexerDfaSupport` / `StaticLexerDfaDecoder` decodes the table once on first cold lexing directly into `FlatLexerTable` (`0%` overhead when disabled). Semantic predicates, recursive fragments, non-ASCII transitions, and budget overflows emit `EDGE_MISS (-1)` to fall back seamlessly to dynamic ATN/DFA execution. Decoded immutable AOT tables survive `ATN.clearDFA()` (released strictly on `ATN.invalidateClosureTables()`), and `dumpDFA()` shows only dynamically materialized escape states. Also supported in `me.sunlan:antlr4-maven-plugin` via `<staticLexerDfa>true</staticLexerDfa>` (`-Dantlr4.staticLexerDfa=true`).

## `-static-parser-dfa`

*Opt-in fork flag (`@since 4.13.2.25`, gated by `Target.supportsStaticParserDfa()`).* Precomputes bounded column-compressed SLL parser prediction tables and precedence cutoff-class tables at code-generation time (`StaticParserDfaBuilder` + `StaticPrecedenceDfaBuilder`, covering non-LL(1), non-predicated, greedy decisions up to `512` states—or falling back to a BFS-bounded hybrid prefix table with `depth <= 4`, `states <= 64`, and `>= 10%` start coverage—within a `128 KiB` encoded payload) and embeds lazy Base64 segments decoded on first cold prediction via `StaticParserDfaSupport` / `StaticParserDfaDecoder` directly into `FlatParserDfaTable` (`0%` overhead when disabled, compatible with `-split-parser` and `-flat-cst`). All error dead ends, `Token.EOF` lookahead edges, truncated BFS frontiers, and widening-tainted ambiguities encode `EDGE_BAIL (-1)` so `NoViableAltException.getDeadEndConfigs()`, `ProfilingATNSimulator`, `reportAmbiguities`, and `PredictionMode.LL_EXACT_AMBIG_DETECTION` preserve 100% parity. Decoded immutable AOT tables survive `ATN.clearDFA()`. Also supported in `me.sunlan:antlr4-maven-plugin` via `<staticParserDfa>true</staticParserDfa>` (`-Dantlr4.staticParserDfa=true`).

## `-perf-lint`

*Opt-in fork flag (`@since 4.13.2.25`).* Runs `GrammarPerfLinter` and emits structured performance advisories to standard output (`stdout`, via `ErrorManager.info` / `DefaultToolListener.info`) without failing `-Werror`:

* **`PL101`–`PL105`** (Lookahead & structural cliffs): non-LL(1) ambiguity/lookahead cliffs (`PL101`), right-recursive rules (`PL102`), ambiguous nested closures in parser rules (`PL103`), zero-token rule-call cycles (`PL104`), and context-dependent or un-allow-listed semantic predicates in multi-alternative decisions (`PL105`).
* **`PL201`–`PL204`** (Java fast-path & bytecode advisories via `JavaFastPathPerfLint` + `RuleBytecodeEstimator`): disqualifiers preventing direct precedence operator switches (`JavaPrecedenceSwitchOptimizer`, `PL201`) or deferred labeled-alt entry (`PL202`), estimated rule bytecode sizes approaching or exceeding HotSpot's `8,000 B` `DontCompileHugeMethods` limit (`>= 6,000 B` approaching / `>= 8,000 B` huge, `PL203`), and `-flat-cst` eligibility disqualifiers (`PL204`).
* **`PL301`–`PL304`** (Lexer fast-path & shadowing advisories): `FlatLexerTable` / leading-skip disqualifiers (`PL301`), redundant nested lexer quantifiers (`PL302`), unused lexer `fragment` rules (`PL303`), and sound minterm-DFA lexer rule shadowing (`PL304` via `LexerRuleShadowingAnalyzer`).

## `-package name`

Specifies the Java package (or target namespace) for generated files. Prefer `-package` (or Maven's automatic directory-to-package mapping in `antlr4-maven-plugin`) over embedding `package ...;` inside `@header { ... }`. If both `-package` and `@header { package ...; }` are used, the generated file will contain duplicate `package` statements.

## `-depend`

Prints make-style file dependency rules instead of generating code—useful for integrating ANTLR into custom build systems (here assuming `T.g4` declares `options { tokenVocab=A; }`; note that `-depend` lists `.java` and `.tokens` outputs and omits `.interp` files):

```text
$ antlr4 -depend T.g4
T.g4: A.tokens
TParser.java : T.g4
T.tokens : T.g4
TLexer.java : T.g4
TLexer.tokens : T.g4
TListener.java : T.g4
TBaseListener.java : T.g4
```

Paths respect both `-lib` (e.g., `T.g4: libdir/A.tokens`) and `-o` (e.g., `outdir/TParser.java : T.g4`).

## `-D<option>=value`

Sets or overrides a grammar-level option from the command line (see [options.md](options.md); note that in combined grammars, CLI `-D` overrides apply to both the parser and the implicit lexer—for example `-DcaseInsensitive=true` `@since 4.13.2.25`):

```text
$ antlr4 -Dlanguage=Java T.g4   # default
$ antlr4 -Dlanguage=C T.g4
error(31):  ANTLR cannot generate 'org.antlr.v4.codegen.target.CTarget' code as of version 4.13.2.25-SNAPSHOT
```

## `-Werror`

Treats all grammar warnings as errors, causing `org.antlr.v4.Tool` to exit with a non-zero status code when any warning is emitted (advisories emitted by `-perf-lint` are informational and do **not** trigger `-Werror`).

> **Fork note:** In this optimized fork, `-Werror` also enforces:
> * **Warnings `185` and `187`** (`@since 4.13.2.25`) — `caseInsensitive` mixed-case character-range warning (`RANGE_PROBABLY_CONTAINS_NOT_IMPLIED_CHARACTERS`) and redundant lexer-rule `caseInsensitive` override warning (`REDUNDANT_CASE_INSENSITIVE_LEXER_RULE_OPTION`).
> * **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`, via `PredicatePurityAnalyzer`) — flags semantic predicates that appear after token consumption, a non-nullable rule reference, or an embedded action inside a multi-alternative decision (where ALL(\*) prediction cannot consult them).
> * **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`, Java-only, via `UseDefAnalyzer`) — flags non-context-dependent parser semantic predicates (`isCtxDependent == false`) that reference raw Java context identifiers (`_ctx`, `_localctx`, `getContext`, `getRuleContext`, `getInvokingContext`) without ANTLR `$`-attribute syntax, or return `INCONCLUSIVE` from `JavaIdentifierScanner` (specifically: a raw backslash `\` outside literals/comments, `\u` inside `//` or `/* */` comments, delimiter-decoding or malformed `\u` escapes inside string/character literals, or Java 15+ text blocks `"""`).
>
> See [predicates.md](predicates.md) and [optimized-fork.md](optimized-fork.md#tool-static-analysis-and-java-code-generation) for details.

---

## Extended (`-X`) Options

### `-XdbgST`

Launches the StringTemplate inspector GUI (`STViz`) on generated code so target authors can inspect template bindings and generated output interactively.

### `-XdbgSTWait`

Used with `-XdbgST`; blocks the ANTLR tool until the `STViz` inspector window is closed before continuing.

### `-Xforce-atn`

Forces ANTLR to use adaptive ATN prediction (`adaptivePredict`) even for decisions where a single token of static LL(1) lookahead would normally emit a direct `switch` or `if` statement. In this optimized fork, `-Xforce-atn` (`Tool.force_atn`) also disables Java LL(1) and deferred-context code-generation rewrites so raw `adaptivePredict` loops and branches remain intact for debugging:

* Tier 2a/2b/2c labeled-alternative and deferred-context allocation (`JavaOutputModelOptimizer`) and left-recursive primary deferral (`OutputModelController`)
* Verified LL(1) consumes (`_consumeVerified` / `_consume`), deferred choice sync, 2-alt `if / else if` lowering, direct precedence operator switches (`supportsDirectPrecedenceSwitch` / `JavaPrecedenceSwitchOptimizer`, `@since 4.13.2.24`), and on `4.13.2.25-SNAPSHOT`: compact switch lowering (`CompactSwitchOptimizer`), bounded strong-SLL(2) dispatch (`BoundedLL2Optimizer`), and flat-CST LL(1) choice lowering (`FlatCstChoiceEmitter`)
* Single-token `*` / `?` helper lowering (`StarBlock` / `OptionalBlock`)

### `-Xlog`

Writes a detailed timestamped diagnostic log file (`antlr-yyyy-MM-dd-HH.mm.ss.log`) in the current directory—including rewritten left-recursive rules and LL(1) analysis traces.

### `-Xexact-output-dir`

Controls how `-o` combines with relative paths on input grammar arguments:

* **Default (without `-Xexact-output-dir`):** ANTLR appends the relative directory of the grammar argument under `-o`:
  ```text
  antlr4 -o /tmp/build src/pkg/A.g4  =>  /tmp/build/src/pkg/AParser.java, ...
  ```
* **With `-Xexact-output-dir`:** ANTLR writes all generated files directly into the `-o` directory regardless of the input grammar's relative path or `-package`:
  ```text
  antlr4 -Xexact-output-dir -package pkg -o /tmp/build src/pkg/A.g4  =>  /tmp/build/AParser.java, ...
  ```
  The generated `.java` files still contain `package pkg;` when `-package pkg` is supplied.

---

## Programmatic Virtual Filesystem SPI (`ToolFileSystem`, `@since 4.13.2.25`)

Embedded callers (language servers, IDEs, build tools, and in-memory test harnesses) can run `org.antlr.v4.Tool` without touching host disk by passing a [`ToolFileSystem`](../tool/src/org/antlr/v4/tool/ToolFileSystem.java) via `new Tool(args, fileSystem)` or `tool.setFileSystem(fileSystem)` (inspectable via `getFileSystem()` / `hasFileSystem()`; passing `null` keeps the zero-overhead default host-disk path without classloading `ToolIoSupport`):

* **`MemoryToolFileSystem`:** Thread-safe in-memory store with lock-free reads (`ConcurrentHashMap` + immutable `MemoryEntry`), configurable quotas (`64 MiB` total / `32 MiB` per file / `16,384` entries by default), optional case-insensitive root folding, zero-copy UTF-8 text staging, `snapshotText()` / `snapshotBytes()`, and `asReadOnlySnapshot()`.
* **`OverlayToolFileSystem`:** Copy-on-write layer pairing a writable `MemoryToolFileSystem` upper tier over any read-only `ToolFileSystem` lower tier with whiteout/opaque-directory tracking (`lower` is never mutated).
* **`NioToolFileSystem`:** `java.nio.file.FileSystem` adapter (`hostDefault()`, `of(...)`, `chrooted(...)`, `chrootedReadOnly(...)`, `openZipArchive(Path)`) rejecting path traversal, NUL bytes, Windows drive/UNC prefixes, and escaping/dangling symlinks, with optional temp-file atomic writes (`NioAtomicOutputStream`).
