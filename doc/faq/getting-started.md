# Getting Started

## How do I install and run a simple grammar?

See [Getting Started with ANTLR 4](../getting-started.md) and [Maven Artifacts and Quick Start](../../README.md#maven-artifacts-and-quick-start).

For JVM projects on **Java 8+**, add the `me.sunlan` Maven Central artifacts (`4.13.2.22`):

* **Maven:** `me.sunlan:antlr4-runtime:4.13.2.22` + `me.sunlan:antlr4-maven-plugin:4.13.2.22` (see [java-target.md](../java-target.md#maven))
* **Gradle:** `plugins { id 'antlr' }` with `antlr "me.sunlan:antlr4:4.13.2.22"` (see [java-target.md](../java-target.md#gradle))
* **Instant zero-compile testing (`TestRig -msll`):** Test any `.g4` file directly without running `antlr4` or `javac` (with `$ANTLR4_CP` set up per [getting-started.md](../getting-started.md#command-line-setup-organtlrv4tool-and-testrig)):
  ```bash
  java -cp "$ANTLR4_CP" \
    org.antlr.v4.gui.TestRig Hello.g4 r -msll -tree -diagnostics
  ```
  (See [interpreters.md](../interpreters.md#msllparserinterpreter-and-testrig--msll).)

## Why does my parser test program hang?

Your test program (or `org.antlr.v4.gui.TestRig` / `grun`) is usually waiting for standard input (`System.in`) to reach end-of-file. Type the EOF signal on a line by itself to finish input:

* **Linux / macOS:** `Ctrl+D`
* **Windows:** `Ctrl+Z` followed by `Enter`

See [Getting Started with ANTLR 4](../getting-started.md#a-first-example).