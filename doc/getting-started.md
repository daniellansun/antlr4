# Getting Started with ANTLR 4

Welcome to **ANTLR 4 (Optimized Fork)** (`daniellansun/antlr4`, Maven group `me.sunlan`, release **`4.13.2.24`**, **Java 8+**). For background on ANTLR 4's ALL(\*) parsing algorithm and why ANTLR 4 differs from ANTLR 3, see [Why do we need ANTLR 4?](faq/general.md#why-do-we-need-antlr-4), the [preface of *The Definitive ANTLR 4 Reference*](https://media.pragprog.com/titles/tpantlr2/preface.pdf), and [Optimized Fork Technical Reference](optimized-fork.md).

---

## Installation

ANTLR consists of two main pieces:

1. **The ANTLR Tool (`me.sunlan:antlr4`):** compiles `.g4` grammars into Java lexer/parser source files and provides `org.antlr.v4.gui.TestRig` (`grun`) for interactive testing (on `4.13.2.25-SNAPSHOT`, adds `org.antlr.v4.gui.Interpreter` and the `ToolFileSystem` virtual filesystem SPI).
2. **The Runtime Library (`me.sunlan:antlr4-runtime`):** pure-Java, zero-dependency runtime library (`880.5 KiB`, `901,630 B`, `378` classes on `4.13.2.24`; `1,511.6 KiB` / `1.48 MiB`, `1,547,850 B`, `574` classes on `4.13.2.25-SNAPSHOT`; `0` HPPC or shaded external classes) required at compile time and runtime by generated recognizers.

For Maven, Gradle, and IDE setup (IntelliJ IDEA, VS Code, plus legacy Eclipse / NetBeans), see [Java Target, Maven, and Gradle Guide](java-target.md) and [Integrating ANTLR into IDEs and Build Systems](IDEs.md).

### Recommended: Maven or Gradle

Most JVM projects consume ANTLR 4 directly from Maven Central (`me.sunlan`, Java 8+):

* **Maven:** add `me.sunlan:antlr4-runtime:4.13.2.24` as a dependency and `me.sunlan:antlr4-maven-plugin:4.13.2.24` under `<build><plugins>` (see [README.md](../README.md#maven) or [java-target.md](java-target.md#maven)).
* **Gradle:** apply the `antlr` plugin and declare both `antlr "me.sunlan:antlr4:4.13.2.24"` and `implementation "me.sunlan:antlr4-runtime:4.13.2.24"` (see [java-target.md](java-target.md#gradle)).

### Command-Line Setup (`org.antlr.v4.Tool` and `TestRig`)

Unlike `org.antlr:antlr4:4.13.2`—whose Tool JAR requires **JDK 11+** (classfile major `55`) and pulls `icu4j-72.1.jar` (`13.72 MiB`) at compile scope (`15.75 MiB` total tool classpath)—`me.sunlan:antlr4:4.13.2.24` runs natively on **Java 8+** with a **`2.71 MiB` 5-JAR** tool classpath (`antlr4`, `antlr4-runtime`, `antlr-runtime:3.5.3`, `ST4:4.3.4`, `org.abego.treelayout.core:1.0.3`; `3.52 MiB` / `3,685,835 B` on `4.13.2.25-SNAPSHOT`; `icu4j:77.1` / Unicode 16.0 is `provided`, and on `4.13.2.25-SNAPSHOT` `antlr4-annotations` is relocated into `antlr4-runtime` with zero duplicate classes). Maven Central publishes the modular JARs (recommended for library and build-tool dependencies) alongside the standalone zero-ICU CLI classified artifact `me.sunlan:antlr4:<version>:complete` (`2.72 MiB`, `2,853,678 B`, `1,088` classes on `4.13.2.24`; `3.54 MiB` / `3,621.6 KiB`, `3,708,566 B`, `1,542` classes on `4.13.2.25-SNAPSHOT`, `Automatic-Module-Name: org.antlr.antlr4.complete`, matching upstream `org.antlr:antlr4:<version>:complete`, with bundled BSD-3-Clause third-party notices and GraalVM `native-image` metadata under `META-INF/native-image/me.sunlan/antlr4/*` paired with `-Pnative-image` on `4.13.2.25-SNAPSHOT`). To run `org.antlr.v4.Tool` or `org.antlr.v4.gui.TestRig` directly from the shell using Maven Central artifacts, either download the classified `-complete.jar` or place the modular JARs in a local library directory—for example, using Maven's `dependency:copy-dependencies -DincludeScope=runtime` against a minimal POM declaring `me.sunlan:antlr4:4.13.2.24`—or invoke them via `mvn exec:java`.

#### Linux / macOS (Unix)

1. Install **Java 8 or higher** (`java -version`).
2. Populate a user-writable library directory (e.g., `$HOME/.local/lib/antlr4`) with `me.sunlan:antlr4:4.13.2.24` and its runtime-scope transitive JARs (for instance, with `mvn dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory="$HOME/.local/lib/antlr4"` from a directory whose `pom.xml` depends on `me.sunlan:antlr4:4.13.2.24`).
3. Add the library directory wildcard to your `CLASSPATH` (and persist the exports in `~/.bashrc` or `~/.zshrc`):
   ```bash
   export ANTLR4_CP="$HOME/.local/lib/antlr4/*"
   export CLASSPATH=".:$ANTLR4_CP${CLASSPATH:+:$CLASSPATH}"
   ```
4. Define shell aliases for the ANTLR Tool and `TestRig` (include leading `.:` in `grun`'s `-cp` so compiled grammars in the current directory are always found):
   ```bash
   alias antlr4='java -Xmx500M -cp "$ANTLR4_CP" org.antlr.v4.Tool'
   alias grun='java -Xmx500M -cp ".:$ANTLR4_CP" org.antlr.v4.gui.TestRig'
   ```

#### Windows

1. Install **Java 8 or higher** (`java -version`).
2. Populate a library folder (e.g., `C:\Javalib\antlr4`) with `me.sunlan:antlr4:4.13.2.24` and its runtime-scope transitive JARs (using `mvn dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=C:\Javalib\antlr4`).
3. Add `C:\Javalib\antlr4\*` to `CLASSPATH` (either via *System Properties → Environment Variables* or per shell session; if `CLASSPATH` is not already set, omit `;%CLASSPATH%`):
   ```bat
   SET ANTLR4_CP=C:\Javalib\antlr4\*
   IF DEFINED CLASSPATH (SET CLASSPATH=.;%ANTLR4_CP%;%CLASSPATH%) ELSE (SET CLASSPATH=.;%ANTLR4_CP%)
   ```
4. Create `antlr4.bat` and `grun.bat` in a directory on your `PATH`:
   ```bat
   @ECHO OFF
   java -Xmx500M -cp "%ANTLR4_CP%" org.antlr.v4.Tool %*
   ```
   ```bat
   @ECHO OFF
   java -Xmx500M -cp ".;%ANTLR4_CP%" org.antlr.v4.gui.TestRig %*
   ```
   Or define `doskey` macros:
   ```bat
   doskey antlr4=java -Xmx500M -cp "%ANTLR4_CP%" org.antlr.v4.Tool $*
   doskey grun=java -Xmx500M -cp ".;%ANTLR4_CP%" org.antlr.v4.gui.TestRig $*
   ```

### Verifying the Installation

Invoke `org.antlr.v4.Tool` directly:

```text
$ antlr4
ANTLR Parser Generator  Version 4.13.2.24
 -o ___              specify output directory where all output is generated
 -lib ___            specify location of grammars, tokens files
...
```

---

## A First Example

Create `Hello.g4` in a temporary directory:

```antlr
// Define a grammar called Hello
grammar Hello;
r  : 'hello' ID ;         // match keyword hello followed by an identifier
ID : [a-z]+ ;             // match lower-case identifiers
WS : [ \t\r\n]+ -> skip ; // skip spaces, tabs, newlines
```

### Generate, Compile, and Run

```bash
antlr4 Hello.g4
javac Hello*.java
```

Run `grun` (`org.antlr.v4.gui.TestRig`) with `-tree` to print the parse tree in LISP notation (press `Ctrl+D` on Linux/macOS, or `Ctrl+Z` followed by `Enter` on Windows, to signal EOF):

```text
$ grun Hello r -tree
hello parrt
^D
(r hello parrt)
```

Pass `-gui` to inspect the parse tree visually in a Swing dialog:

```text
$ grun Hello r -gui
hello parrt
^D
```

![Parse tree for hello parrt](images/hello-parrt.png)

### Instant Zero-Compile Testing (`TestRig -msll` and `Interpreter`)

This optimized fork supports instant grammar testing without running `antlr4` or `javac`:

* **`TestRig -msll`:** Pass a **combined `.g4` grammar** (or a standalone lexer `.g4` grammar with start rule `tokens`, without semantic predicates or embedded actions) to `TestRig` with `-msll` to invoke `MSLLParserInterpreter` and inspect ambiguities or failure traces:
  ```text
  $ grun Hello.g4 r -msll -tree -diagnostics
  hello parrt
  ^D
  (r hello parrt)
  MSLL: trees=1, forks=0, peakStacks=1, arenaEvents=4, success=true, truncated=false
  ```
  *(The `MSLL: ...` summary is printed to `stderr` when `-diagnostics` is passed.)*
* **`org.antlr.v4.gui.Interpreter` (`@since 4.13.2.25`):** On `4.13.2.25-SNAPSHOT`, you can also run a single-stack grammar interpreter directly over either a combined `.g4` file or a split `<Parser.g4> <Lexer.g4>` pair (auto-swapping when the first filename ends with `lexer.g4`) with `-tokens`, `-tree`, `-gui`, `-trace`, `-encoding`, and `-profile <file.csv>`.

See [Parser and Lexer Interpreters](interpreters.md) for supported flags and programmatic usage.

---

## Companion Resources

* **Book & source code:** [*The Definitive ANTLR 4 Reference*](https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/) ([download source code](https://pragprog.com/titles/tpantlr2/source_code))
* **Community grammars:** Large collection of ANTLR 4 grammars at [`antlr/grammars-v4`](https://github.com/antlr/grammars-v4)
* **Optimized fork deep dive & comparison:** [doc/antlr4-three-way-comparison.md](antlr4-three-way-comparison.md), [doc/optimized-fork.md](optimized-fork.md), and [doc/release-notes/4.13.2.24.md](release-notes/4.13.2.24.md)
