# Project Engineering Constraints (`me.sunlan/antlr4`)

## Build, JDK & Module Boundaries
- When editing Java sources, target Java 8 bytecode (`-source/-target 1.8`, classfile major `52`) and preserve `-Xlint -Xlint:-serial` cleanliness.
- Preserve readable multi-line Javadoc formatting with complete `@param`/`@return`/`@since` tags and clean `mvn javadoc:javadoc` output; never collapse multi-line Javadocs onto single lines solely to reduce LOC, and update stale `@link` or parameter-size Javadoc references during refactors.
- When editing `runtime/Java/pom.xml`, keep `<antlr4.bootstrap.version>` strictly older than `${project.version}` to prevent a Maven reactor cycle.
- When running the test suite, use `./test.sh` (or `mvn verify -DENABLE_JACOCO=true` on Maven `>= 3.9.2` to run Surefire unit tests, Failsafe OSGi/packaging ITs, `-ea` assertions, and JaCoCo).
- Pass `-Dgpg.skip=true` only when running `-Prelease` locally without a GPG key (default `mvn install`/`verify` skips GPG signing and requires zero manual bootstrap install even on freshly bumped versions); run authoritative full-reactor verification on OpenJDK 8 (on JDK 11+, pass `-Dmaven.compiler.release=8`, and always add `-am -Dsurefire.failIfNoSpecifiedTests=false` for filtered `-pl <module>` SNAPSHOT runs so Maven resolves fresh reactor modules instead of stale `~/.m2` snapshots; note `runtime/Java` tests are 100% portable across JDK 8/11/17/21/25 with `0` `--add-opens`, while `tool/test` `SecurityManager` and in-process `-source 1.8` `javac` tests require JDK 8, and `TreeViewer` live-dialog paths require non-headless AWT).
- Treat `doc/opt-plans/`, `doc/perf-reports/`, `doc/release-notes/`, `doc/code-reviews/`, `doc/papers/`, and `doc/lessons-learned/` as historical archival directories: never edit them during routine living-doc refreshes; only update `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md` (in idiomatic technical English, without spawning overlapping roadmaps) or add new timestamped/versioned reports and archived learning/retrospective documents under `doc/lessons-learned/` (using repository-relative links so valuable artifacts survive ephemeral workstation reclamation) when explicitly requested or after `/learn` approval.

## Versioning & Release Hygiene
- Before adding `@since` tags, version constants, or version labels in reports, compare the root `pom.xml` `<version>` with `git describe --tags --abbrev=0`; if the POM still equals the latest release tag, the branch is the next development line (`4.13.2.N+1-SNAPSHOT`), so bump the root and all 7 submodule POMs (or ask) before building.
- Tag new `public`/`protected` APIs `@since <next release>` (e.g., `@since 4.13.2.25`, never `-SNAPSHOT`), keep `RuntimeMetaData.VERSION` auto-generated as a compile-time constant from `${project.version}` via `templating-maven-plugin` (never hardcode version literals in tracked Java sources; `ConstantValue`/no-`<clinit>` and `${project.version}` parity are unit-test enforced), document Maven Central as publishing modular JARs (`antlr4-runtime`, `antlr4`, `antlr4-maven-plugin`, plus relocated `antlr4-annotations` POM) alongside the classified standalone CLI artifact `me.sunlan:antlr4:<version>:complete` (steering library/build-tool consumers to modular JARs), and label perf-report candidates as the SNAPSHOT measured against the released baseline tag.
- Never `mvn install` while the POMs carry an already-published version: it overwrites the released artifacts in `~/.m2/repository/me/sunlan/*/<version>` that downstream builds consume via `mavenLocal()` (e.g., `groovy-parser`). If it happens, delete those directories, re-resolve from Maven Central (`mvn dependency:get`), and verify each JAR against Central's `.sha1`.

## Licensing, Dependencies & Clean-Room Hygiene
- Never add or shade external runtime dependencies (e.g., `fastutil`, `fastutil-core`) into `runtime/Java`; keep build-time `icu4j` strictly `<scope>provided</scope>`.
- Never copy code, comments, template text, or external source line references from GPLv2+, Apache-2.0, CERN, MIT, or proprietary / field-of-use-restricted third-party sources (e.g., Coco/R-Java, `fastutil`, CongoCC, book companion archives) into production code, test suites, or implementation specifications; implement strictly clean-room under BSD-3-Clause.

## Compatibility, Performance & Verification
- Preserve a strict `public`/`protected` API/ABI superset of both `me.sunlan/antlr4` and `com.tunnelvisionlabs:antlr4:4.9.0`, with JPMS `Automatic-Module-Name` parity across published JARs and zero HPPC/shaded or internal-array leakage on `public`/`protected` signatures.
- Gate every new Java codegen optimization behind an opt-in `Target.supports*()` flag defaulting to `false`; guarantee `0.00%` happy-path overhead when opt-in features are disabled and zero overall regression on default hot paths.
- Never remove an existing high-performance dependency (such as residual HPPC sites) or accept/reject any optimization or review claim without hard in-repo evidence (exact `file:line`, `javap` bytecode, live JOL 0.17, or paired isolated-JVM throughput + allocation benchmarks).
- Explicitly document any intentional behavioral change (e.g., bugfixes, Unicode table upgrades, `dumpDFA()` visibility shifts) in tests and the roadmap Behavioral Change Register.

## Modularity & Workspace Discipline
- Do not push any `< 1,000`-LOC file (production or test) past `1,000` LOC or enlarge already `> 1,000`-LOC files (`ParserATNSimulator`, `Parser`, `ATNConfigSet`, `LexerATNSimulator`, `Grammar`); extract focused single-responsibility collaborators or test suites first.
- Do not modify unrelated files or run `git commit` / `git push` unless explicitly instructed by the user.
- When pushing, prefer the authenticated SSH remote (`GIT_TERMINAL_PROMPT=0 git push git@github.com:daniellansun/antlr4.git <branch>`); if port 22 is unavailable in a pre-authenticated OAuth devbox, fall back to `GIT_TERMINAL_PROMPT=0 git push origin <branch>`, then run `GIT_TERMINAL_PROMPT=0 git fetch origin <branch>` to sync tracking refs without failing on pruned remote branches.
- When squashing or rewriting pushed history on request, `git reset --soft HEAD~N`, recommit, confirm `git diff --quiet <old-head> HEAD` (identical tree), and push with `--force-with-lease=<branch>:<old-head-sha>`, never a bare `--force`.
- After pushing, do not poll or monitor GitHub Actions unless asked; the user reports CI failures with a run/job link.

## Detailed Rules & Skills
- `.agents/rules/runtime-hotspot-invariants.md` — HotSpot C2 budgets, JOL/JMM layouts, and concurrency invariants (auto-loaded for `runtime/Java/**`).
- `.agents/rules/runtime-soundness-and-gc-invariants.md` — Verified ANTLR 4 runtime soundness traps, `ClassValue`/ClassLoader GC-pinning rules, ABI parity, and deterministic runtime test hygiene (auto-loaded for `runtime/Java/**`).
- `.agents/rules/codegen-and-tool-invariants.md` — Codegen flags, template soundness, Tool startup, and Maven plugin rules (auto-loaded for `tool/**`, `antlr4-maven-plugin/**`).
- `.agents/rules/opt-plans-and-benchmarks.md` — Roadmap formatting, clean-room spec boundaries, and benchmark isolation rules (auto-loaded for `doc/opt-plans/**`, `doc/perf-reports/**`, `perf-testsuite/**`).
- `.agents/rules/living-docs-and-archives.md` — Archival directory boundaries, IEC binary units, version provenance, and source/bytecode fact-checking for living docs (auto-loaded for `README.md`, `CONTRIBUTING.md`, `doc/*.md`, `doc/faq/*.md`).
- `.agents/rules/ci-workflow-invariants.md` — GitHub Actions Maven multi-CDN/SHA-512 caching, Node 24 action verification, and Surefire flag hygiene (auto-loaded for `.github/workflows/*.yml`).
- `.agents/rules/packaging-osgi-and-release-invariants.md` — Single-owner runtime packaging, Maven relocation, OSGi R7/R8 Bnd `5.1.9` manifests, Central Portal / Enforcer / `MNG-6059` POM standards, reproducible builds, and `release.sh`/`release.bat` invariants (auto-loaded for `**/pom.xml`, `release.sh`, `release.bat`, `META-INF/**`, and packaging ITs).
- `.agents/skills/grok-code-review/SKILL.md` — Strict structural maintainability review.
- `.agents/skills/adjudicate-and-integrate-opt-plan/SKILL.md` — Comparative study / review adjudication and roadmap integration workflow.
- `.agents/skills/hotspot-jol-bytecode-audit/SKILL.md` — Multi-mode JOL 0.17 and HotSpot C2 bytecode/inlining audit workflow.
- `.agents/skills/diagnose-and-verify-runtime-regression/SKILL.md` — External-grammar regression reproduction, JFR profiling, shaded-JAR bit-identity check, and diff-coverage gating workflow.
- `.agents/skills/diagnose-ci-test-failure/SKILL.md` — GitHub Actions failure triage, flaky-test classification, and 2-CPU CI-like reproduction workflow.
- `.agents/skills/verify-downstream-groovy/SKILL.md` — Non-intrusive Gradle init-script verification against `daniellansun/groovy-parser` (JDK 8) and `apache/groovy` (JDK 25).
- `.agents/skills/cross-jdk-perf-verification/SKILL.md` — Multi-JDK (`8/17/25`) isolated-JVM performance campaign, `2×2` attribution, C2/JOL/ABI gating, and `doc/perf-reports/` generation workflow.
- `.agents/skills/refresh-and-audit-living-docs/SKILL.md` — Non-archived living-doc synchronization, 4-domain source/bytecode/artifact forensic review, and automated Markdown integrity verification workflow.
- `.agents/skills/multi-iteration-perf-optimization/SKILL.md` — Roofline-bounded, JFR-driven multi-iteration optimization loop with disjoint ownership, independent peer review, and single-slice ablation/rollback.
- `.agents/skills/multi-iteration-jacoco-coverage/SKILL.md` — Multi-iteration project-wide JaCoCo line and branch coverage campaign with ceiling stratification, disjoint domain tests, and strict zero-regression review.
- `.agents/skills/refactor-and-compact-unit-tests/SKILL.md` — Zero-production-edit, zero-coverage-regression multi-iteration unit test refactoring and compaction workflow with honesty metrics and dual independent peer review.
- `.agents/skills/multi-expert-feature-delivery-and-review/SKILL.md` — End-to-end spec implementation, cross-JDK zero-regression gating, and 5-to-8-expert multi-round independent review panel sign-off workflow.
- `.agents/skills/verify-packaging-and-release/SKILL.md` — End-to-end packaging, OSGi, JPMS, Gradle relocation, reproducible-build, and Central Portal dry-run verification workflow (Gates G1–G6).
