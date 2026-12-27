# Integrating ANTLR into IDEs and Build Systems

This repository (`daniellansun/antlr4`, Maven group `me.sunlan`, latest release **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**, **Java 8+**) ships the optimized **Java** target (`runtime/Java`, `runtime/JavaAnnotations`, `tool`, and `antlr4-maven-plugin`).

* **Java Build Systems & IDEs:** See [Java Target, Maven, and Gradle Guide](java-target.md) for complete setup instructions covering:
  * **Maven** (`me.sunlan:antlr4-maven-plugin:4.13.2.24` + `me.sunlan:antlr4-runtime:4.13.2.24`)
  * **Gradle** (`plugins { id 'antlr' }` with `antlr "me.sunlan:antlr4:4.13.2.24"` and `implementation "me.sunlan:antlr4-runtime:4.13.2.24"`)
  * **Nullability Validation** (`me.sunlan:antlr4-annotations:4.13.2.24` with `NullUsageProcessor`)
  * **IDEs** (IntelliJ IDEA ANTLR v4 plugin, VS Code ANTLR4 extension, plus legacy Eclipse / ANTLRWorks 2 tools)
* **Instant Grammar Iteration Without `javac`:** Use `org.antlr.v4.gui.TestRig <CombinedGrammar.g4> <rule> -msll -tree -diagnostics [input-file]` to test combined `.g4` grammars (or standalone lexer `.g4` grammars with start rule `tokens`) directly from the command line or IDE run configurations—without semantic predicates or embedded actions; note that `-msll` honors `-tokens`, `-tree`, `-diagnostics`, and `-encoding` while ignoring `-gui`, `-ps`, `-trace`, and `-SLL`. On `4.13.2.25-SNAPSHOT`, `org.antlr.v4.gui.Interpreter` also supports single-stack interpretation of combined or split `<Parser.g4> <Lexer.g4>` grammars (auto-swapping when the first filename ends with `lexer.g4`) with `-tokens`, `-tree`, `-gui`, `-trace`, `-encoding`, and `-profile <file.csv>` (see [interpreters.md](interpreters.md)).
* **Other Targets & Ecosystem Plugins:** See [Runtime Libraries and Targets](targets.md) for independent optimized target repositories, and [antlr.org/tools.html](https://www.antlr.org/tools.html) for the broader ANTLR IDE plugin ecosystem.
