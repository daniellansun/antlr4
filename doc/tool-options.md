# ANTLR Tool Command-Line Options

Invoking `org.antlr.v4.Tool` without arguments prints the built-in usage summary. A JAR built from this tree prints `4.13.2.24-SNAPSHOT` (manifest `Implementation-Version`). Tag `4.13.2.23` prints `4.13.2.23`. A class loaded without that manifest entry prints `4.x`.

```text
$ antlr4
ANTLR Parser Generator  Version 4.13.2.24-SNAPSHOT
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

Sets or overrides a grammar-level option from the command line (see [options.md](options.md); note that in combined grammars, CLI `-D` overrides apply to both the parser and the implicit lexer):

```text
$ antlr4 -Dlanguage=Java T.g4   # default
$ antlr4 -Dlanguage=C T.g4
error(31):  ANTLR cannot generate 'org.antlr.v4.codegen.target.CTarget' code as of version 4.13.2.24-SNAPSHOT
```

## `-Werror`

Treats all grammar warnings as errors, causing `org.antlr.v4.Tool` to exit with a non-zero status code when any warning is emitted.

> **Fork note:** In this optimized fork, `-Werror` also enforces two static predicate diagnostics:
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
* Verified LL(1) consumes (`_consumeVerified` / `_consume`), deferred choice sync, 2-alt `if / else if` lowering, and direct precedence operator switches (`supportsDirectPrecedenceSwitch` / `JavaPrecedenceSwitchOptimizer`, `@since 4.13.2.24`)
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
