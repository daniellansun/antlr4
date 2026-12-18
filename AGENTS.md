# Project Engineering Constraints (`me.sunlan/antlr4`)

## Build, JDK & Module Boundaries
- When editing Java sources, target Java 8 bytecode (`-source/-target 1.8`, classfile major `52`) and preserve `-Xlint -Xlint:-serial` cleanliness.
- When editing `runtime/Java/pom.xml`, keep `<antlr4.bootstrap.version>` strictly older than `${project.version}` to prevent a Maven reactor cycle.
- When running the test suite, use `./test.sh` (or `mvn test -DENABLE_JACOCO=true` to run with `-ea` assertions and JaCoCo).
- When running local `mvn install` without a GPG key, pass `-Dgpg.skip=true`; run authoritative full-reactor tests on OpenJDK 8 (on JDK 21+, pass `-Dmaven.compiler.release=8` to avoid `SequencedCollection.removeLast()` clashes, noting `Field.modifiers`, `SecurityManager`, and in-process `-source 1.8` `javac` tests require JDK 8, and `TreeViewer` GUI tests require non-headless AWT).
- When modifying `doc/opt-plans/` or `doc/perf-reports/`, write in idiomatic technical English and consolidate plans into `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md` rather than spawning overlapping roadmap files.

## Licensing, Dependencies & Clean-Room Hygiene
- Never add or shade external runtime dependencies (e.g., `fastutil`, `fastutil-core`) into `runtime/Java`; keep build-time `icu4j` strictly `<scope>provided</scope>`.
- Never copy code, comments, template text, or external source line references from GPLv2+, Apache-2.0, CERN, or MIT third-party repositories (e.g., Coco/R-Java, `fastutil`, CongoCC) into production code or implementation specifications; implement strictly clean-room under BSD-3-Clause.

## Compatibility, Performance & Verification
- Preserve a strict `public`/`protected` API/ABI superset of both `me.sunlan/antlr4` and `com.tunnelvisionlabs:antlr4:4.9.0`, with JPMS `Automatic-Module-Name` parity across published JARs and zero HPPC/shaded or internal-array leakage on `public`/`protected` signatures.
- Gate every new Java codegen optimization behind an opt-in `Target.supports*()` flag defaulting to `false`; guarantee `0.00%` happy-path overhead when opt-in features are disabled and zero overall regression on default hot paths.
- Never remove an existing high-performance dependency (such as residual HPPC sites) or accept/reject any optimization or review claim without hard in-repo evidence (exact `file:line`, `javap` bytecode, live JOL 0.16, or paired isolated-JVM throughput + allocation benchmarks).
- Explicitly document any intentional behavioral change (e.g., bugfixes, Unicode table upgrades, `dumpDFA()` visibility shifts) in tests and the roadmap Behavioral Change Register.

## Modularity & Workspace Discipline
- Do not push any `< 1,000`-LOC file past `1,000` LOC or enlarge already `> 1,000`-LOC files (`ParserATNSimulator`, `Parser`, `LexerATNSimulator`, `ATNDeserializer`, `ATNConfigSet`, `DFAState`); extract focused single-responsibility collaborators first.
- Do not modify unrelated files or run `git commit` / `git push` unless explicitly instructed by the user.

## Detailed Rules & Skills
- `.agents/rules/runtime-hotspot-invariants.md` — C2 budgets, JOL/JMM layouts, and verified ANTLR 4 runtime traps (auto-loaded for `runtime/Java/**`).
- `.agents/rules/codegen-and-tool-invariants.md` — Codegen flags, template soundness, Tool startup, and Maven plugin rules (auto-loaded for `tool/**`, `antlr4-maven-plugin/**`).
- `.agents/rules/opt-plans-and-benchmarks.md` — Roadmap formatting, clean-room spec boundaries, and benchmark isolation rules (auto-loaded for `doc/opt-plans/**`, `doc/perf-reports/**`, `perf-testsuite/**`).
- `.agents/skills/grok-code-review/SKILL.md` — Strict structural maintainability review.
- `.agents/skills/adjudicate-and-integrate-opt-plan/SKILL.md` — Comparative study / review adjudication and roadmap integration workflow.
- `.agents/skills/hotspot-jol-bytecode-audit/SKILL.md` — Multi-mode JOL 0.16 and HotSpot C2 bytecode/inlining audit workflow.
- `.agents/skills/diagnose-and-verify-runtime-regression/SKILL.md` — External-grammar regression reproduction, JFR profiling, shaded-JAR bit-identity check, and diff-coverage gating workflow.
