# Installation

Please read [Getting Started with ANTLR 4](../getting-started.md) and [Maven Artifacts and Quick Start](../../README.md#maven-artifacts-and-quick-start) first. This fork targets **Java 8+** (classfile major `52`) and publishes under Maven group **`me.sunlan`** (current release **`4.13.2.22`**):

| Artifact | Contains |
| --- | --- |
| `me.sunlan:antlr4-runtime:4.13.2.22` | Runtime library only (self-contained with shaded HPPC; does **not** include `Tool` or `TestRig`) |
| `me.sunlan:antlr4:4.13.2.22` | ANTLR Tool (`org.antlr.v4.Tool`), `org.antlr.v4.gui.TestRig`, and `JavaTarget` (published as a modular Maven artifact with its dependencies; no `:complete` uber-JAR is published) |
| `me.sunlan:antlr4-maven-plugin:4.13.2.22` | Maven build plugin |
| `me.sunlan:antlr4-annotations:4.13.2.22` | `@NotNull` / `@Nullable` annotations and `NullUsageProcessor` |

---

## Why can't ANTLR (`grun`) find my lexer or parser?

If `TestRig` prints `Can't load <Grammar> as lexer or parser` (for example, `Can't load Hello as lexer or parser`), `.` (the current directory containing your compiled `.class` files) is missing from `CLASSPATH` or `-cp`:

```bash
# Always use org.antlr.v4.gui.TestRig (org.antlr.v4.runtime.misc.TestRig is @Deprecated)
# Linux / macOS (assuming /usr/local/lib/antlr4 holds antlr4-4.13.2.22.jar and its Maven dependencies):
export ANTLR4_CP="/usr/local/lib/antlr4/*"
export CLASSPATH=".:$ANTLR4_CP:$CLASSPATH"
alias antlr4='java -Xmx500M -cp "$ANTLR4_CP:$CLASSPATH" org.antlr.v4.Tool'
alias grun='java -Xmx500M -cp ".:$ANTLR4_CP:$CLASSPATH" org.antlr.v4.gui.TestRig'
```

On Windows:

```bat
SET ANTLR4_CP=C:\Javalib\antlr4\*
SET CLASSPATH=.;%ANTLR4_CP%;%CLASSPATH%
```

**Notice the leading `.` in `CLASSPATH` and `grun`'s `-cp`**—it is required so the JVM can load your compiled recognizer classes from the current directory. See [getting-started.md](../getting-started.md#command-line-setup-organtlrv4tool-and-testrig).

---

## Why can't I run the ANTLR tool?

If you see `NoClassDefFoundError: org/antlr/v4/Tool` or `ClassNotFoundException: org.antlr.v4.Tool`:

```text
$ java org.antlr.v4.Tool Hello.g4
Exception in thread "main" java.lang.NoClassDefFoundError: org/antlr/v4/Tool
Caused by: java.lang.ClassNotFoundException: org.antlr.v4.Tool
    ...
```

Either `antlr4-4.13.2.22.jar` and its dependencies (`antlr4-runtime`, `antlr4-annotations`, `antlr-runtime:3.5.3`, `ST4:4.3.4`, `org.abego.treelayout.core:1.0.3`) are not on your `CLASSPATH`, or you put only `antlr4-runtime-4.13.2.22.jar` on the classpath (the runtime JAR does not contain `org.antlr.v4.Tool` or `org.antlr.v4.gui.TestRig`). If you see `UnsupportedClassVersionError`, upgrade to **Java 8 or higher**.

---

## Why doesn't my parser compile?

If `javac Hello*.java` fails with:

```text
HelloBaseListener.java:3: error: package org.antlr.v4.runtime does not exist
import org.antlr.v4.runtime.ParserRuleContext;
```

Add `antlr4-runtime-4.13.2.22.jar` (or `$ANTLR4_CP`) to your compile classpath (`javac -cp ...`).

> **Version matching note:** Previously compiled parsers from earlier `4.13.2.x` releases remain binary-compatible with newer `me.sunlan:antlr4-runtime` releases. However, parsers regenerated with `me.sunlan:antlr4:4.13.2.22` call new `protected final` / `protected static` hooks on `Parser` (`_consumeVerified`, `_syncLa`, `_laAt`, `_inMask`, etc.) and therefore require `me.sunlan:antlr4-runtime:4.13.2.22` or newer at compile time and runtime. See [building-antlr.md](../building-antlr.md) if building from source.
