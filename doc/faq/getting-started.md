# Getting Started

## How do I install and run a simple grammar?

See [Getting Started with ANTLR 4](../getting-started.md) and [Maven Artifacts and Quick Start](../../README.md#maven-artifacts-and-quick-start).

For JVM projects on **Java 8+** (CI-verified across JDK 8, 11, 17, 21, and 25 with `0` `--add-opens`), add the `me.sunlan` Maven Central modular artifacts (latest release **`4.13.2.24`**):

* **Maven:** `me.sunlan:antlr4-runtime:4.13.2.24` + `me.sunlan:antlr4-maven-plugin:4.13.2.24` (see [java-target.md](../java-target.md#maven))
* **Gradle:** `plugins { id 'antlr' }` with `antlr "me.sunlan:antlr4:4.13.2.24"` and `implementation "me.sunlan:antlr4-runtime:4.13.2.24"` (see [java-target.md](../java-target.md#gradle))
* **Instant zero-compile testing (`TestRig -msll` & `Interpreter`):** Test a **combined `.g4` grammar** (or a standalone lexer `.g4` grammar with start rule `tokens`)—without semantic predicates or embedded actions—directly without running `antlr4` or `javac` (with `$ANTLR4_CP` set up per [getting-started.md](../getting-started.md#command-line-setup-organtlrv4tool-and-testrig); pass an input filename or press `Ctrl+D` / `Ctrl+Z` + `Enter` to signal EOF on `stdin`):
  ```bash
  java -cp "$ANTLR4_CP" \
    org.antlr.v4.gui.TestRig Hello.g4 r -msll -tree -diagnostics input.txt
  ```
  *(On `4.13.2.25-SNAPSHOT`, `org.antlr.v4.gui.Interpreter` also supports single-stack zero-compile testing of combined or split `<Parser.g4> <Lexer.g4>` grammars [auto-swapping when the first filename ends with `lexer.g4`] with `-tokens`, `-tree`, `-gui`, `-trace`, `-encoding`, and `-profile <file.csv>`; for split grammars with `MSLLParserInterpreter`, see [interpreters.md](../interpreters.md).)*

## Why does my parser test program hang?

Your test program (or `org.antlr.v4.gui.TestRig` / `grun`) is usually waiting for standard input (`System.in`) to reach end-of-file. Type the EOF signal on a line by itself to finish input:

* **Linux / macOS:** `Ctrl+D`
* **Windows:** `Ctrl+Z` followed by `Enter`

See [Getting Started with ANTLR 4](../getting-started.md#a-first-example).