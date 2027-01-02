# Creating an ANTLR Language Target

This guide explains how to build a code-generation target for a new language *X* on top of this optimized ANTLR 4 fork (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, **Java 8+**).

---

## Pluggable Target Architecture

In this repository, only the **Java** target (`JavaTarget`, `Java.stg`, `runtime/Java`) is bundled (`runtime/JavaAnnotations` is kept solely as a transitional Maven POM-only relocation to `me.sunlan:antlr4-runtime` on `4.13.2.25-SNAPSHOT`). Non-Java targets are developed as **independent repositories** (see [targets.md](targets.md)) that depend on `me.sunlan:antlr4` and reuse the language-agnostic `.stg` test definitions from `runtime-testsuite`.

When invoked with `-Dlanguage=<X>` (or `options { language=<X>; }`), `org.antlr.v4.codegen.CodeGenerator.loadLanguageTarget(String)` resolves the target as follows:

1. **JPMS-safe `TargetProvider` SPI (`@since 4.13.2.24`):** Discovers `org.antlr.v4.codegen.TargetProvider` implementations registered under `META-INF/services/org.antlr.v4.codegen.TargetProvider` (or `provides org.antlr.v4.codegen.TargetProvider` in `module-info.java`) whose `getLanguage()` matches `<X>`, and invokes `createTarget(CodeGenerator)` (cached per `ClassLoader` via weak references so custom classloaders are never pinned; `"Java"` fast-paths `JavaTargetProvider` directly to `new JavaTarget(this)`). On `4.13.2.25-SNAPSHOT`, `TargetProviderDiscovery` performs a bounded, fail-closed `cl.getResources(...)` inspection (`<= 64` `file:`/`jar:` service descriptors, `<= 64 KiB` each, disabling `URLConnection` caching via `conn.setUseCaches(false)` so `JarURLConnection` closes its underlying `JarFile` immediately and avoids temp-JAR handle locks on Windows) on the standard non-modular app `ClassLoader` when built-in `JavaTargetProvider` is the sole registered provider—avoiding `ServiceLoader` startup classloads on CLI builds—and falls back automatically to `java.util.ServiceLoader` (`ServiceLoaderFallback`) for custom classloaders, named JPMS modules, non-`file:`/`jar:` protocols, oversized/excess descriptors, or third-party `TargetProvider` entries. The bundled Java target registers `org.antlr.v4.codegen.target.JavaTargetProvider`.
2. **Direct default / reflective fallback (backwards compatible):** If no `TargetProvider` matches, `"Java"` constructs `JavaTarget` directly and any other language falls back to loading **`org.antlr.v4.codegen.target.<X>Target`** reflectively on the classpath (`isValidTargetLanguageName` validates the language identifier, loads the candidate class uninitialized via `Class.forName(targetName, false, loader)` and checks `Target.class.isAssignableFrom(raw)` before class initialization, then instantiates via `public <X>Target(CodeGenerator gen)`).
3. **Templates:** The target loads its StringTemplate group **`org/antlr/v4/tool/templates/codegen/<X>/<X>.stg`** from the classpath (see [StringTemplate](https://www.stringtemplate.org/)).

---

## Step-by-Step Overview

### 1. Subclass `org.antlr.v4.codegen.Target`

Create `org.antlr.v4.codegen.target.<X>Target extends Target` (invoking `super(gen, "<X>")` from `public <X>Target(CodeGenerator gen)`) and implement the **4 required abstract methods** in [`Target.java`](../tool/src/org/antlr/v4/codegen/Target.java):

* `appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb)`
* `getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes)`
* `encodeIntAsCharEscape(int v)`
* `visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode)`

Override standard target hooks as appropriate for language *X*:
* `getSerializedATNSegmentLimit()` — maximum literal length per serialized ATN chunk
* `appendIntAsCharEscape(StringBuilder out, int v)` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`) — appends the target-escaped character representation of `v` directly to `out` (defaults to `out.append(encodeIntAsCharEscape(v))`; `JavaTarget` guards its fast path with `getClass() != JavaTarget.class` so subclasses overriding `encodeIntAsCharEscape(int)` stay consistent)
* `getInlineTestSetWordSize()` — bit-width for inline token-set bitmask tests (e.g., `64` for `long`)
* `normalizeAccessLevel(Grammar g, String accessLevel)` (`@since 4.13.2.24`) — optional visibility modifier normalization for grammars declaring `options { accessLevel=...; }`
* `getSplitTemplates()` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`) — optional split-parser `STGroup` loader when `supportsSplitParser()` is enabled
* `createTemplateErrorListener()` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`) — creates the StringTemplate `STErrorListener` bridging template errors to `ErrorManager`
* `wantsBaseListener()`, `wantsBaseVisitor()`, `supportsOverloadedMethods()`, and `needsHeader()` — when `needsHeader()` returns `true`, `CodeGenPipeline` also renders `*Header` templates (`ParserFileHeader`, `LexerFileHeader`, `ListenerFileHeader`, `VisitorFileHeader`, and `BaseListenerFileHeader`/`BaseVisitorFileHeader`). **Important:** the default `Target.get*FileName(boolean header)` methods ignore the `header` flag, so any target enabling `needsHeader()` **must** override all five `get*FileName(boolean)` methods (`getRecognizerFileName`, `getListenerFileName`, `getBaseListenerFileName`, `getVisitorFileName`, `getBaseVisitorFileName`) to return distinct header vs. implementation filenames (otherwise generated sources silently overwrite the headers).

#### Opt-In Java Codegen Flags (Safe by Default for New Targets)

`Target.java` defines **33 fork-specific opt-in capability flags** on `4.13.2.25-SNAPSHOT` (`22` on tag `4.13.2.24`, `17` on tag `4.13.2.23`, plus base `supportsOverloadedMethods()` defaulting to `true` for **`34`** `supports*()` methods total): `supportsCompactSingleTokenStarLoop`, `supportsCompactLL1AltTests`, `supportsFlatActionAndSempredDispatch`, `supportsCompactMetadataTables`, `supportsCompactContextClasses`, `supportsDeferredAltBlockContext`, `supportsFusedStateMatch`, `supportsCompactSingleTokenOpt`, `supportsExactUtf8ATNSegments`, `supportsCompactAltBlocks`, `supportsCompactRuleEntry`, `supportsVerifiedLL1Consume`, `supportsCompactSyncLa`, `supportsCompactBitmaskTests`, `supportsCompactTwoAltSwitch`, `supportsFusedDeferredAltEntry`, `supportsDeferredChoiceSync`; `@since 4.13.2.24`: `supportsDirectPrecedenceCheck`, `supportsCompactListenerAndVisitor`, `supportsCompactControlFlow` (paired with `getCompactLineWidth()`, defaulting to `72` on `Target` and `220` in `JavaTarget`), `supportsFastLeftRecursiveRule`, `supportsDirectPrecedenceSwitch`; and `@since 4.13.2.25` (`4.13.2.25-SNAPSHOT`): `supportsSplitParser`, `supportsHugeRuleOutlining`, `supportsCompactSwitchLowering`, `supportsCompactRuleDispatch`, `supportsBoundedLL2Dispatch`, `supportsFlatCst`, `supportsStaticLexerDfa`, `supportsStaticParserDfa`, `supportsSoftKeywords`, `supportsAstProjection`, and `supportsGreenCst`.

* **All 33 fork opt-in flags default to `false` on `Target`:** [`JavaTarget.java`](../tool/src/org/antlr/v4/codegen/target/JavaTarget.java) overrides **all `33`** of them—`26` unconditionally `true` (`22` from `4.13.2.24` plus `supportsHugeRuleOutlining()`, `supportsCompactSwitchLowering()`, `supportsCompactRuleDispatch()`, and `supportsSoftKeywords()`, where soft-keyword lowering activates only when a grammar declares `TOKEN_REF<text='...'>`), plus `7` CLI-gated opt-in overrides (`supportsSplitParser()` returning `"Java".equals(getLanguage())` and activated by `-split-parser`, `supportsBoundedLL2Dispatch()` gated on `-bounded-ll2`, `supportsFlatCst()` gated on `-flat-cst`, `supportsGreenCst()` gated on `-green-cst`, `supportsStaticLexerDfa()` gated on `-static-lexer-dfa`, `supportsStaticParserDfa()` gated on `-static-parser-dfa`, and `supportsAstProjection()` gated on `-gen-ast` / `-ast-spec`).
* While `JavaOutputModelOptimizer` populates Tier 2a/2b auxiliary fields on output-model objects unconditionally (harmlessly ignored by non-Java `.stg` templates that do not reference them), all 33 flag-gated codegen rewrites stay disabled unless opted in, `JavaFlatDispatchOptimizer.populateAllowListedSempredTexts` is explicitly gated on `JavaTarget`, `-compile-error-messages` requires `"Java".equals(target.getLanguage())`, `-gen-ast` / `-ast-spec` requires `target.supportsAstProjection()`, and Warning `207` (`RAW_JAVA_CONTEXT_IN_PREDICATE`) is gated on target language `"Java"`.

### 2. Author `<X>.stg` Code-Generation Templates

Create `org/antlr/v4/tool/templates/codegen/<X>/<X>.stg` defining the core output-model templates (`ParserFile`, `Parser`, `LexerFile`, `Lexer`, `ListenerFile`, `BaseListenerFile`, `VisitorFile`, `BaseVisitorFile`, `CodeBlockForAlt`, `AltBlock`, etc.).

[`tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg`](../tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg) is the sole bundled reference template in this repository (precompiled into `Java.stg.bin` at build time via `PrecompiledSTGroupGenerator` alongside `JavaSplitParser.stg.bin` and `LeftRecursiveRules.stg.bin`—with `PrecompiledSTGroup` enforcing a `32 MiB` cumulative deserialization cap—and sharing single-author Java rule/outer-alt/choice/`DirectLL2Switch` rendering with `DirectJavaCodeEmitter` via `St4JavaFragmentBridge`); note that branches guarded by the 33 opt-in flags are Java-specific and are not required for a baseline target.

### 3. Implement the Runtime Library for Language *X*

Provide a runtime library implementing the ANTLR 4 ATN/DFA simulation, streams, token, parse-tree, listener/visitor, and error-strategy APIs using idiomatic conventions for language *X* (using [`runtime/Java/src/org/antlr/v4/runtime/`](../runtime/Java/src/org/antlr/v4/runtime/) as the reference architecture).

### 4. Wire the Cross-Runtime Test Suite (`runtime-testsuite`)

Rather than writing runtime tests from scratch, reuse the language-agnostic `.stg` test definitions maintained in this repository (`runtime-testsuite` is an internal reactor module excluded from Maven Central publishing starting with `4.13.2.25-SNAPSHOT`, and legacy `antlr4-testgen-maven-plugin` was retired from the reactor in `4.13.2.25-SNAPSHOT`; external targets can build/install `runtime-testsuite` locally from source, invoke `org.antlr.v4.testgen.TestGenerator.main` directly, or pin published `<= 4.13.2.24` coordinates):

1. Invoke `org.antlr.v4.testgen.TestGenerator.main` directly (as `tool/pom.xml` does via `maven-antrun-plugin` + `build-helper-maven-plugin` during `generate-test-sources`), pointing it at your target's `<X>.test.stg` (external targets pinning a published `<= 4.13.2.24` `me.sunlan:antlr4-testgen-maven-plugin` coordinate may continue configuring its `antlr4.testgen` goal).
2. Author `<X>.test.stg` (modeled on [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg)) mapping language-neutral test primitives (such as `writeln`, `write`, `InitIntMember`, `TestFile`, and `IgnoredTests`) to language *X*.
3. Provide the JUnit base runner class referenced by `<X>.test.stg` to compile and execute each generated grammar test against your runtime.

See [antlr-project-testing.md](antlr-project-testing.md) and [runtimetests-overview.md](runtimetests-overview.md) for details.

### 5. Set Up CI

For reference CI configuration on this repository, see [`.github/workflows/build-test.yml`](../.github/workflows/build-test.yml) (GitHub Actions on Ubuntu 24.04 and Windows 2025 building with Zulu JDK 8 and Maven `3.9.16` under `-Werror`, running `mvn verify`—Surefire unit tests + Failsafe OSGi/packaging ITs including `RuntimePackagingManifestIT`, `RuntimeOsgiResolutionIT`, and `ToolPackagingIT`—across **JDK 8, 11, 17, 21, and 25** plus GraalVM Community 25 JVM & Native Image CLI, and verifying cross-timezone reproducible builds via `maven-artifact-plugin:3.7.0`).

---

## Contributing Changes to `daniellansun/antlr4`

If your target needs enhancements to the core `tool` module:

1. Fork [`daniellansun/antlr4`](https://github.com/daniellansun/antlr4) (`opt` branch) and clone your fork.
2. Build and install locally with `./mvnw clean install -DskipTests` (or `mvn clean install -DskipTests`; see [building-antlr.md](building-antlr.md#installing-locally)) and verify all unit & integration tests pass with `./mvnw verify` (or `./test.sh`).
3. Open a [pull request](https://docs.github.com/en/pull-requests) against `daniellansun/antlr4` (`opt`).
