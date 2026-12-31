# Contributing to ANTLR 4 (Optimized Fork)

Thank you for your interest in contributing to **`daniellansun/antlr4`** (default branch **`opt`**, Maven group **`me.sunlan`**, **Java 8+**). This repository develops and maintains the optimized **Java** runtime (`runtime/Java`, `runtime/JavaAnnotations`), ANTLR 4 tool & `JavaTarget` code generator (`tool`), and Maven plugin (`antlr4-maven-plugin`).

*(For changes targeting upstream reference ANTLR 4 or its bundled non-Java targets, contribute to [`antlr/antlr4`](https://github.com/antlr/antlr4); for pluggable external targets built on this fork, see [doc/targets.md](doc/targets.md) and [doc/creating-a-language-target.md](doc/creating-a-language-target.md).)*

---

## Quick Contribution Workflow

1. **[Fork](https://docs.github.com/en/pull-requests/collaborating-with-pull-requests/working-with-forks/fork-a-repo)** [`daniellansun/antlr4`](https://github.com/daniellansun/antlr4) and create a topic branch from **`opt`**.
2. **Configure [EditorConfig](https://editorconfig.org/)** in your editor or IDE. [`.editorconfig`](.editorconfig) enforces UTF-8 encoding, tab indentation (`tab_width = 4`), trimmed trailing whitespace, and a trailing newline for `*.java` and `*.stg` files.
3. **Build and install locally on JDK 8** (see [doc/building-antlr.md](doc/building-antlr.md)):
   * Requires **JDK 8** and **Maven 3.9 or newer** (`MAVEN_OPTS="-Xmx1g"` recommended; `maven-surefire-plugin` 3.7.0 refuses Maven 3.8 and older). `runtime/Java`'s `verify-runtime-jar` gate is pure Ant: it requires `Automatic-Module-Name: org.antlr.antlr4.runtime` and fails if the runtime JAR contains any HPPC, shaded, or fastutil entry.
   * Pass `-Dgpg.skip=true` for unsigned local installs (and follow the bootstrap order in [doc/building-antlr.md](doc/building-antlr.md#first-build-of-a-brand-new-version-bootstrap-order) whenever building a version not yet in `~/.m2/repository/me/sunlan/`).
4. **Run the full test suite and verify coverage** (see [doc/antlr-project-testing.md](doc/antlr-project-testing.md)):
   ```bash
   MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test \
     -DENABLE_JACOCO=true \
     -Dantlr.testinprocess=true \
     -Djava.awt.headless=true \
     -DJDK_SOURCE_ROOT=../runtime/Java/src \
     -Dperformance.package=
   ```
   *(Matches [`.github/workflows/build-test.yml`](.github/workflows/build-test.yml) on JDK 8 with JVM `-ea` assertions and JaCoCo coverage enabled; CI also builds with JDK 8 + Maven `3.9.16` and forks Surefire across JDK 11, 17, 21, and 25 via `-Djvm`.)*
5. **Sign [`contributors.txt`](contributors.txt)** if you have not done so previously (see [Contributor Certificate of Origin](#contributor-certificate-of-origin) below).
6. **Open a [pull request](https://docs.github.com/en/pull-requests)** targeting the **`opt`** branch with a clear description of the motivation, behavioral impact, and verification performed.

---

## Engineering & Code Quality Standards

Contributions to this fork must uphold strict compatibility, encapsulation, and performance contracts (see [doc/optimized-fork.md](doc/optimized-fork.md#api-compatibility-and-subclass-contracts)):

* **Java 8 bytecode, nullability & Javadoc contracts:** All shipped JARs target **Java 8+** (classfile major `52`), must compile cleanly under `-Xlint -Xlint:-serial` and `NullUsageProcessor` (`@NotNull` / `@Nullable` annotations from `runtime/JavaAnnotations`), and maintain complete, readable multi-line production Javadoc (`@param`/`@return`/`@since`, passing single-reactor `mvn compile javadoc:javadoc -DskipTests -Dmaven.javadoc.failOnError=true`).
* **Strict API compatibility & zero HPPC leakage:**
  * Preserve source and binary compatibility across `me.sunlan:4.13.2.x` (and strict public-type superset compatibility with `com.tunnelvisionlabs:4.9.0`).
  * **Never** expose `com.carrotsearch.hppc.*`, relocated `org.antlr.v4.runtime.shaded.*`, or fastutil types in any `public` or `protected` class, field, method, constructor, generic signature, or annotation—program against standard JDK interfaces on public/protected boundaries. `TestHppcApiBoundary` scans those signatures. `verify-runtime-jar` fails the build if the runtime JAR contains any such entry.
* **Pluggable multi-target safety:** Any Java-specific code-generation optimization in `tool` must be opt-in via a `Target` capability flag defaulting to `false` and enabled only in `JavaTarget`, keeping pluggable non-Java targets unaffected.
* **Unit tests & coverage:**
  * Add focused JUnit 4 unit tests under [`runtime/Java/test/`](runtime/Java/test/) or [`tool/test/`](tool/test/) matching existing test style and covering edge/error branches.
  * When adding or modifying language-agnostic `.stg` tests under [`runtime-testsuite/`](runtime-testsuite/), register new tests in `<Category>/Index.stg` and reinstall `runtime-testsuite` (`mvn install -pl runtime-testsuite -Dgpg.skip=true`) before running `tool` tests (see [doc/runtimetests-overview.md](doc/runtimetests-overview.md)).
* **Performance & correctness verification:**
  * Hot-path runtime and codegen changes should include reproducible benchmark evidence (e.g., `perf-testsuite` JMH `1.37` benchmarks via `mvn -pl perf-testsuite -am package -DskipTests -Pjmh` and corpus benchmarks) and respect HotSpot C2 inlining thresholds (`<= 35 B` `MaxInlineSize` on leaf hot hooks; `<= 325 B` `FreqInlineSize` on hot generated parser rule methods).
  * Keep observable parse semantics and default error recovery (`DefaultErrorStrategy`) unchanged unless an explicit opt-in API is introduced.
* **Maintainability & structural hygiene:** Follow the repository's [structural review checklist](.agents/skills/grok-code-review/SKILL.md)—prefer structural simplification and direct, maintainable code over thin wrappers, avoid pushing files past `1,000` LOC without a compelling reason by extracting cohesive components (such as `FreshReturnTracker`, `TokenStreamCursor`, `CommonTokenStreamCursor`, `SmallChildListOps`, and `FlatLexerTable`), prevent ad-hoc branching sprawl, reuse canonical helpers within clean package and type boundaries, and avoid non-atomic partial state updates.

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

