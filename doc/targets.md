# Runtime Libraries and Code-Generation Targets

This repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, **Java 8+**) develops, tests, and publishes the optimized **Java** runtime (`runtime/Java`, with `runtime/JavaAnnotations` kept as a transitional Maven POM-only relocation on `4.13.2.25-SNAPSHOT`) and `JavaTarget` code generator.

* **[Java (bundled in this repository)](java-target.md)** — `me.sunlan:antlr4-runtime`, `me.sunlan:antlr4`, and `me.sunlan:antlr4-maven-plugin` (`4.13.2.24`; `me.sunlan:antlr4-annotations` relocates to `antlr4-runtime` on `4.13.2.25-SNAPSHOT`)

> **Horizontal target-scope comparison:** Unlike `org.antlr:4.13.2`, which bundles **10** built-in code-generation targets (`Java`, `CSharp`, `Cpp`, `Dart`, `Go`, `JavaScript`, `PHP`, `Python3`, `Swift`, and `TypeScript`), both `me.sunlan:4.13.2.24` and `com.tunnelvisionlabs:4.9.0` bundle only `JavaTarget` and rely on pluggable external target artifacts for other languages. If you require multi-language code generation from one `.g4` grammar out of the box, choose `org.antlr:4.13.2`; see [Three-Way Distribution Comparison](antlr4-three-way-comparison.md).

## Separate Optimized Target Repositories

Historically, the Tunnel Vision Laboratories optimized fork developed non-Java runtimes as independent repositories with their own release cadences and installation instructions. Those projects are maintained separately and do **not** track `daniellansun/antlr4`'s `4.13.2.x` Java releases:

* **[C#](https://github.com/tunnelvisionlabs/antlr4cs)**
* **[TypeScript](https://github.com/tunnelvisionlabs/antlr4ts)**

## Pluggable Third-Party Targets

`org.antlr.v4.codegen.CodeGenerator` retains full support for loading external targets via the JPMS-safe `org.antlr.v4.codegen.TargetProvider` SPI (`ServiceLoader`, `@since 4.13.2.24`) as well as legacy reflective lookup of `org.antlr.v4.codegen.target.<Language>Target` on the classpath (on `4.13.2.25-SNAPSHOT`, reflective lookup validates the language identifier `[A-Za-z_][A-Za-z0-9_]*` [max `128` chars] and verifies `Target.class.isAssignableFrom(...)` on the uninitialized class before running static initializers). All **33** fork-specific Java code-generation opt-in capability flags on `Target` (`34` `supports*()` total including base `supportsOverloadedMethods()`; `22` on tag `4.13.2.24`; on `4.13.2.25-SNAPSHOT`, `JavaTarget` overrides all `33`—`26` default-on [`25` automatic including `supportsCompactRuleDispatch()` + grammar-syntax-opt-in `supportsSoftKeywords()`] + `7` CLI-gated opt-in: `supportsSplitParser()`, `supportsBoundedLL2Dispatch()`, `supportsFlatCst()`, `supportsGreenCst()`, `supportsStaticLexerDfa()`, `supportsStaticParserDfa()`, and `supportsAstProjection()`) default to `false` on `Target`, ensuring pluggable non-Java targets remain completely unaffected unless they explicitly opt in. See [Creating an ANTLR Language Target](creating-a-language-target.md) and [Optimized Fork Technical Reference](optimized-fork.md#api-compatibility-and-subclass-contracts).
