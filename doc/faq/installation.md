# Installation

Please read [Getting Started with ANTLR 4](../getting-started.md), [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), and [Maven Artifacts and Quick Start](../../README.md#maven-artifacts-and-quick-start) first. Both Tool and Runtime in this fork target **Java 8+** (classfile major `52`, CI-verified across JDK 8, 11, 17, 21, and 25 with `0` `--add-opens`) under Maven group **`me.sunlan`** (latest release **`4.13.2.24`**). `org.antlr:antlr4:4.13.2`'s Tool requires **Java 11+** (classfile major `55`) and pulls `icu4j-72.1.jar` (`13.72 MiB`) at compile scope (`15.75 MiB` total tool classpath), whereas `me.sunlan:antlr4:4.13.2.24` has a **`2.71 MiB` 5-JAR** tool classpath (`3.52 MiB` / `3,685,835 B` on `4.13.2.25-SNAPSHOT`) with **Unicode 16.0** tables generated from build-time `icu4j:77.1` (`<scope>provided</scope>`).

| Artifact | Contains |
| --- | --- |
| `me.sunlan:antlr4-runtime:4.13.2.24` | Pure-Java, zero-dependency runtime library (`880.5 KiB`, `901,630 B`, `378` classes on `4.13.2.24`; `1,511.6 KiB` / `1.48 MiB`, `1,547,850 B`, `574` classes on `4.13.2.25-SNAPSHOT`; `0` HPPC/shaded classes; `Automatic-Module-Name: org.antlr.antlr4.runtime`; does **not** include `Tool` or `TestRig`). On `4.13.2.25-SNAPSHOT`, directly owns `@NotNull`, `@Nullable`, and `NullUsageProcessor` (zero duplicate classes, 100% `-sources.jar`/`-javadoc.jar` parity, OSGi Core R7/R8 `-noimport:=true` manifest, and Gradle incremental AP metadata). |
| `me.sunlan:antlr4:4.13.2.24` | ANTLR Tool (`org.antlr.v4.Tool`), `org.antlr.v4.gui.TestRig`, Unicode 16.0 property tables (`icu4j:77.1` `provided`), and `JavaTarget` (`1,456.7 KiB` / `1,491,677 B`, `447` classes on `4.13.2.24`; `1,647.4 KiB` / `1.61 MiB`, `1,686,911 B`, `705` classes on `4.13.2.25-SNAPSHOT`; Java 8+, `Automatic-Module-Name: org.antlr.antlr4`); on `4.13.2.25-SNAPSHOT`, adds the `ToolFileSystem` virtual filesystem SPI, `org.antlr.v4.gui.Interpreter`, direct `.g4` frontend (`DirectG4Parser` / `DirectG4ElementParser`), single-buffer `DirectUtf8FileWriter`, zero-reflection `ToolOptionDispatcher`, and bundled GraalVM `native-image` metadata (`-Pnative-image`). Maven Central publishes the modular JARs (recommended for library and build-tool dependencies) alongside the standalone zero-ICU CLI classified artifact `me.sunlan:antlr4:<version>:complete` (`2.72 MiB`, `2,853,678 B`, `1,088` classes on `4.13.2.24`; `3.54 MiB` / `3,621.6 KiB`, `3,708,566 B`, `1,542` classes on `4.13.2.25-SNAPSHOT`, `Automatic-Module-Name: org.antlr.antlr4.complete`, matching upstream `org.antlr:antlr4:<version>:complete`). |
| `me.sunlan:antlr4-maven-plugin:4.13.2.24` | Parallel-safe (`threadSafe = true`) Maven build plugin with SHA-256 incremental cache; on `4.13.2.25-SNAPSHOT`, adds `splitParser`, `flatCst`, `greenCst`, `staticLexerDfa`, `staticParserDfa`, `boundedLl2`, `perfLint`, `diagAmbiguity`, `compileErrorMessages`, `checkErrorMessages`, `requireFullCoverage`, `genAst`, `astSpec`, `preserveUnchangedOutputs`, pure-NIO `GrammarFileScanner`, SHA-256 `.messages`/`.ast` spec tracking, and automatic stale-output pruning (`StaleOutputPruner`). |
| `me.sunlan:antlr4-annotations:4.13.2.24` | On `4.13.2.24`, separate optional JAR providing `@NotNull` / `@Nullable` and `NullUsageProcessor`; on `4.13.2.25-SNAPSHOT`, converted to a Maven POM-only `<relocation>` pointing to `me.sunlan:antlr4-runtime` (zero duplicate classes). |

---

## Why can't ANTLR (`grun`) find my lexer or parser?

If `TestRig` prints `Can't load <Grammar> as lexer or parser` (for example, `Can't load Hello as lexer or parser`), `.` (the current directory containing your compiled `.class` files) is missing from `CLASSPATH` or `-cp`:

```bash
# Always use org.antlr.v4.gui.TestRig (org.antlr.v4.runtime.misc.TestRig is a @Deprecated proxy)
# Linux / macOS (assuming $HOME/.local/lib/antlr4 holds antlr4-4.13.2.24.jar and its runtime dependencies):
export ANTLR4_CP="$HOME/.local/lib/antlr4/*"
export CLASSPATH=".:$ANTLR4_CP${CLASSPATH:+:$CLASSPATH}"
alias antlr4='java -Xmx500M -cp "$ANTLR4_CP" org.antlr.v4.Tool'
alias grun='java -Xmx500M -cp ".:$ANTLR4_CP" org.antlr.v4.gui.TestRig'
```

On Windows:

```bat
SET ANTLR4_CP=C:\Javalib\antlr4\*
IF DEFINED CLASSPATH (SET CLASSPATH=.;%ANTLR4_CP%;%CLASSPATH%) ELSE (SET CLASSPATH=.;%ANTLR4_CP%)
```

**Notice the leading `.` in `CLASSPATH` and `grun`'s `-cp`**—it is required so the JVM can load your compiled recognizer classes from the current directory. If your grammar was generated into a Java package (e.g., `-package foo`), run `grun` from the package root with the fully qualified grammar name (`grun foo.Hello r`). See [getting-started.md](../getting-started.md#command-line-setup-organtlrv4tool-and-testrig).

---

## Why can't I run the ANTLR tool?

If you see `NoClassDefFoundError: org/antlr/v4/Tool` or `ClassNotFoundException: org.antlr.v4.Tool`:

```text
$ java org.antlr.v4.Tool Hello.g4
Exception in thread "main" java.lang.NoClassDefFoundError: org/antlr/v4/Tool
Caused by: java.lang.ClassNotFoundException: org.antlr.v4.Tool
    ...
```

Either `antlr4-4.13.2.24.jar` and its 4 runtime-scope dependencies (`antlr4-runtime`, `antlr-runtime:3.5.3`, `ST4:4.3.4`, `org.abego.treelayout.core:1.0.3`) are not on your `CLASSPATH`, or you put only `antlr4-runtime-4.13.2.24.jar` on the classpath (the runtime JAR does not contain `org.antlr.v4.Tool` or `org.antlr.v4.gui.TestRig`). If you see `UnsupportedClassVersionError` with **`major.minor version 55.0`** on JDK 8, you accidentally placed upstream `org.antlr:antlr4:4.13.2` (compiled for Java 11+) on the classpath instead of `me.sunlan:antlr4:4.13.2.24` (Java 8+); for `major.minor version 52.0`, upgrade your JVM to **Java 8 or higher**.

---

## Why doesn't my parser compile?

1. **Missing runtime JAR on compile classpath:** If `javac Hello*.java` fails with:
   ```text
   HelloBaseListener.java:3: error: package org.antlr.v4.runtime does not exist
   import org.antlr.v4.runtime.ParserRuleContext;
   ```
   add `antlr4-runtime-4.13.2.24.jar` (or `$ANTLR4_CP`) to your compile classpath (`javac -cp ...`).
2. **Migrating code written for upstream `org.antlr:4.13.2`:** `me.sunlan:4.13.2.24` bridges most mechanical upstream APIs (`CharStreams.fromPath`, `CharStreams.fromStream(is, charset, long)`, `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—all `@since 4.13.2.24`; full list in [optimized-fork.md](../optimized-fork.md#api-compatibility-and-subclass-contracts)). Remaining compile-time errors come from structural `com.tunnelvisionlabs`-lineage differences: attaching `BaseErrorListener` to a `Lexer` (it is parser-only here; see [Custom Parser vs. Lexer Error Listeners](error-handling.md#how-do-i-write-a-custom-error-listener-for-a-parser-vs-a-lexer-in-this-fork)), assigning covariant `List<? extends T>` context getters to invariant `List<T>`, parametrizing non-generic `TokenFactory`/`UnbufferedTokenStream`, calling 4-arg `ParserATNSimulator`, or referencing `LexerATNConfig` / `Predicate.test(T)`. See the complete [Migration Friction Matrix](../antlr4-three-way-comparison.md#52-migration-friction-matrix).

> **Version matching note:** Previously compiled parsers from earlier `4.13.2.x` releases remain binary-compatible with newer `me.sunlan:antlr4-runtime` releases. However, parsers regenerated with a newer `me.sunlan:antlr4` release call new `protected final` / `protected static` hooks on `Parser` (such as `_consumeVerified`, `_syncLa`, `_laAt`, `_inMask` in `4.13.2.21`, `_canDirectPrecSwitch`, `_setRecStop` in `4.13.2.24`, and `_kw`/`_matchKw` for contextual soft keywords on `4.13.2.25-SNAPSHOT`) and—when opt-in `4.13.2.25-SNAPSHOT` codegen flags are enabled—reference new runtime types (`FlatCst` / `FlatCstParserSupport` for `-flat-cst`, `GreenCstParserDriver` for `-green-cst`, `StaticLexerDfaSupport` / `StaticParserDfaSupport` for `-static-lexer-dfa` / `-static-parser-dfa`, or `ErrorMessageCatalog` / `ErrorMessageContext` for `-compile-error-messages`; `-gen-ast` / `-ast-spec` also emit `<Grammar>Ast` and `<Grammar>AstProjector` alongside the parser) and therefore require the matching (or newer) `me.sunlan:antlr4-runtime` version at compile time and runtime. See [building-antlr.md](../building-antlr.md) if building from source.
