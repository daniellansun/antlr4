# Integrating ANTLR into IDEs and Build Systems

This repository (`daniellansun/antlr4`, Maven group `me.sunlan`, release **`4.13.2.22`**, **Java 8+**) ships the optimized **Java** target (`runtime/Java`, `runtime/JavaAnnotations`, `tool`, and `antlr4-maven-plugin`).

* **Java Build Systems & IDEs:** See [Java Target, Maven, and Gradle Guide](java-target.md) for complete setup instructions covering:
  * **Maven** (`me.sunlan:antlr4-maven-plugin:4.13.2.22` + `me.sunlan:antlr4-runtime:4.13.2.22`)
  * **Gradle** (`plugins { id 'antlr' }` with `antlr "me.sunlan:antlr4:4.13.2.22"`)
  * **Nullability Validation** (`me.sunlan:antlr4-annotations:4.13.2.22` with `NullUsageProcessor`)
  * **IDEs** (IntelliJ IDEA ANTLR v4 plugin, Eclipse ANTLR 4 IDE, NetBeans / ANTLRWorks 2)
* **Instant Grammar Iteration Without `javac`:** Use `org.antlr.v4.gui.TestRig <Grammar.g4> <rule> -msll -tree -diagnostics` to test `.g4` grammars directly from the command line or IDE run configurations (see [interpreters.md](interpreters.md#msllparserinterpreter-and-testrig--msll)).
* **Other Targets & Ecosystem Plugins:** See [Runtime Libraries and Targets](targets.md) for independent optimized target repositories, and [antlr.org/tools.html](https://www.antlr.org/tools.html) for the broader ANTLR IDE plugin ecosystem.
