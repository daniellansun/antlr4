# Runtime Libraries and Code-Generation Targets

This repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, **Java 8+**) develops, tests, and publishes the optimized **Java** runtime (`runtime/Java`, `runtime/JavaAnnotations`) and `JavaTarget` code generator.

* **[Java (bundled in this repository)](java-target.md)** — `me.sunlan:antlr4-runtime`, `me.sunlan:antlr4-annotations`, `me.sunlan:antlr4`, and `me.sunlan:antlr4-maven-plugin` (`4.13.2.22`)

### Separate Optimized Target Repositories

Historically, the Tunnel Vision Laboratories optimized fork developed non-Java runtimes as independent repositories with their own release cadences and installation instructions. Those projects are maintained separately and do **not** track `daniellansun/antlr4`'s `4.13.2.x` Java releases:

* **[C#](https://github.com/tunnelvisionlabs/antlr4cs)**
* **[TypeScript](https://github.com/tunnelvisionlabs/antlr4ts)**

### Pluggable Third-Party Targets

`org.antlr.v4.codegen.CodeGenerator` retains full support for loading external targets on the classpath via `org.antlr.v4.codegen.target.<Language>Target`. All **17** fork-specific Java code-generation capability flags on `Target` (`supports*`) default to `false` and are enabled exclusively in `JavaTarget`, ensuring pluggable non-Java targets remain completely unaffected unless they explicitly opt in. See [Creating an ANTLR Language Target](creating-a-language-target.md) and [Optimized Fork Technical Reference](optimized-fork.md#api-compatibility-and-subclass-contracts).
