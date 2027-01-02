# Contributing to ANTLR 4 (Optimized Fork)

Thank you for your interest in contributing to **`daniellansun/antlr4`** (default branch **`opt`**, Maven group **`me.sunlan`**, **Java 8+**). This repository develops and maintains the optimized **Java** runtime (`runtime/Java`, with `runtime/JavaAnnotations` kept as a transitional Maven POM-only relocation), ANTLR 4 tool & `JavaTarget` code generator (`tool`), and Maven plugin (`antlr4-maven-plugin`).

*(For changes targeting upstream reference ANTLR 4 or its bundled non-Java targets, contribute to [`antlr/antlr4`](https://github.com/antlr/antlr4); for pluggable external targets built on this fork, see [doc/targets.md](doc/targets.md) and [doc/creating-a-language-target.md](doc/creating-a-language-target.md).)*

---

## Quick Contribution Workflow

1. **[Fork](https://docs.github.com/en/pull-requests/collaborating-with-pull-requests/working-with-forks/fork-a-repo)** [`daniellansun/antlr4`](https://github.com/daniellansun/antlr4) and create a topic branch from **`opt`**.
2. **Configure [EditorConfig](https://editorconfig.org/)** in your editor or IDE. [`.editorconfig`](.editorconfig) enforces UTF-8 encoding, tab indentation (`tab_width = 4`), trimmed trailing whitespace, and a trailing newline for `*.java` and `*.stg` files, while [`.gitattributes`](.gitattributes) enforces LF line endings (`*.java`, `*.g`, `*.g4`, `*.stg`, `*.xml`, `*.properties`, `*.json`, `*.sh`, `mvnw`) and binary attributes for cross-OS reproducibility.
3. **Build and install locally on JDK 8** (see [doc/building-antlr.md](doc/building-antlr.md#installing-locally)):
   * Requires **JDK 8** and **Apache Maven `3.9.2` or newer**—or use the bundled Maven Wrapper `./mvnw` / `mvnw.cmd` (Wrapper `3.3.4` pinned to Apache Maven **`3.9.16`** with SHA-256 verification; enforced via `maven-enforcer-plugin:3.6.2`). [`.mvn/jvm.config`](.mvn/jvm.config) automatically sets `-Xmx1g -Djava.awt.headless=true`. During `verify`, `runtime/Java` runs `verify-runtime-jar` (pure Ant), `RuntimePackagingManifestIT` (Gate G1), and `RuntimeOsgiResolutionIT` (Gate G2, embedded Apache Felix `7.0.5`), and `tool` runs `ToolPackagingIT` (verifying both modular `antlr4.jar` and shaded `antlr4-complete.jar`).
   * Run `./mvnw clean install -DskipTests` (or `mvn clean install -DskipTests`) in one single reactor invocation (zero bootstrap order and no `-Dgpg.skip=true` required; GPG signing runs only inside `-Prelease`).
4. **Run the full test suite and verify coverage** (see [doc/antlr-project-testing.md](doc/antlr-project-testing.md)):
   ```bash
   ./mvnw verify -DENABLE_JACOCO=true   # or: ./test.sh
   ```
   *(Matches [`.github/workflows/build-test.yml`](.github/workflows/build-test.yml) on Linux JDK 8 with JVM `-ea` assertions, headless AWT, `antlr.testinprocess=true`, `JDK_SOURCE_ROOT`, and `performance.package=` forwarded automatically by root `pom.xml` / `tool/pom.xml` + `.mvn/jvm.config`, Failsafe OSGi/packaging ITs, and JaCoCo `0.8.16` per-fork merged coverage enabled; CI tests Linux `ubuntu-24.04` and Windows `windows-2025` across JDK 8, 11, 17, 21, and 25 via `-Djvm`, runs Gate G4 consumer AP/JPMS `--module-path` and Gate G5 cross-timezone reproducible builds via `maven-artifact-plugin:3.7.0`, and verifies GraalVM Community 25 JVM + Native Image CLI legs.)*
5. **Sign [`contributors.txt`](contributors.txt)** if you have not done so previously (see [Contributor Certificate of Origin](#contributor-certificate-of-origin) below).
6. **Open a [pull request](https://docs.github.com/en/pull-requests)** targeting the **`opt`** branch with a clear description of the motivation, behavioral impact, and verification performed.

---

## Engineering & Code Quality Standards

Contributions to this fork must uphold strict compatibility, encapsulation, and performance contracts (see [doc/optimized-fork.md](doc/optimized-fork.md#api-compatibility-and-subclass-contracts)):

* **Java 8 bytecode, `-Werror`, nullability & Javadoc contracts:** All shipped JARs target **Java 8+** (classfile major `52`), must compile cleanly under `-Xlint -Xlint:-serial` with `<maven.compiler.failOnWarning>true</maven.compiler.failOnWarning>` (`-Werror` across all modules) and `NullUsageProcessor` (`@NotNull` / `@Nullable` annotations owned directly by `runtime/Java`), enforce LF line endings per `.gitattributes`, and maintain complete, readable multi-line production Javadoc (`@param`/`@return`/`@since`, enforced by `<maven.javadoc.failOnError>true</maven.javadoc.failOnError>`, `<maven.javadoc.failOnWarnings>true</maven.javadoc.failOnWarnings>`, and `<doclint>html,syntax,reference</doclint>`, passing single-reactor `./mvnw compile javadoc:javadoc -DskipTests`).
* **Strict API compatibility & zero HPPC leakage:**
  * Preserve source and binary compatibility across `me.sunlan:4.13.2.x` (and strict public-type superset compatibility with `com.tunnelvisionlabs:4.9.0`).
  * **Never** expose `com.carrotsearch.hppc.*`, relocated `org.antlr.v4.runtime.shaded.*`, or fastutil types in any `public` or `protected` class, field, method, constructor, generic signature, or annotation—program against standard JDK interfaces on public/protected boundaries. `TestHppcApiBoundary` scans those signatures. `verify-runtime-jar` and `RuntimePackagingManifestIT` fail the build if the runtime JAR contains any such entry.
* **Pluggable multi-target safety:** Any Java-specific code-generation optimization in `tool` must be opt-in via a `Target` capability flag defaulting to `false` and enabled only in `JavaTarget`, keeping pluggable non-Java targets unaffected.
* **Unit tests & coverage:**
  * Add focused JUnit 4 unit tests under [`runtime/Java/test/`](runtime/Java/test/) or [`tool/test/`](tool/test/) matching existing test style and covering edge/error branches.
  * When adding or modifying language-agnostic `.stg` tests under [`runtime-testsuite/`](runtime-testsuite/), register new tests in `<Category>/Index.stg` and run `tool` tests directly (`tool/pom.xml` reads `../runtime-testsuite/resources` directly during `generate-test-sources` with no separate reinstall required; see [doc/runtimetests-overview.md](doc/runtimetests-overview.md)).
* **Performance & correctness verification:**
  * Hot-path runtime and codegen changes should include reproducible benchmark evidence (e.g., `perf-testsuite` JMH `1.37` benchmarks via `mvn -pl perf-testsuite -am package -DskipTests -Pjmh` and corpus benchmarks) and respect HotSpot C2 inlining thresholds (`<= 35 B` `MaxInlineSize` on leaf hot hooks; `<= 325 B` `FreqInlineSize` on hot generated parser rule methods).
  * Keep observable parse semantics and default error recovery (`DefaultErrorStrategy`) unchanged unless an explicit opt-in API is introduced.
* **Maintainability & structural hygiene:** Follow the repository's [structural review checklist](.agents/skills/grok-code-review/SKILL.md)—prefer structural simplification and direct, maintainable code over thin wrappers, avoid pushing files past `1,000` LOC without a compelling reason by extracting cohesive components (such as `FreshReturnTracker`, `TokenStreamCursor`, `CommonTokenStreamCursor`, `SmallChildListOps`, `FlatLexerTable`, `ATNConfigSetColdSupport`, and `DirectUtf8FileWriter`), prevent ad-hoc branching sprawl, reuse canonical helpers within clean package and type boundaries, and avoid non-atomic partial state updates.

---

## Documentation Contributions

* Keep documentation pull requests separate from code changes so reviews stay focused.
* Update active guides under [`README.md`](README.md), [`doc/`](doc/index.md), and [`doc/faq/`](doc/faq/index.md) alongside any user-visible feature or API change.
* Leave historical archival directories (`doc/perf-reports/`, `doc/code-reviews/`, `doc/opt-plans/`, `doc/release-notes/`, `doc/papers/`, and `doc/lessons-learned/`) unmodified—add new timestamped/versioned reports, release notes, or lessons-learned archives rather than editing archived records.

---

## Contributor Certificate of Origin

All contributors must agree to the ANTLR Project Contributors Certificate of Origin and Rights (3-clause BSD license; see [`LICENSE.txt`](LICENSE.txt)) by appending a sign-off line to the end of [`contributors.txt`](contributors.txt) in their pull request if not already listed:

```text
YYYY/MM/DD, github-username, Full Name, email@example.com
```

