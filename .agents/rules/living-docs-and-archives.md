---
trigger: glob
description: Archival directory boundaries, IEC binary units, version provenance, source/bytecode fact-checking, and structural integrity rules for non-archived living documentation.
globs:
  - "README.md"
  - "CONTRIBUTING.md"
  - "doc/*.md"
  - "doc/faq/*.md"
---

# Living Documentation & Archival Boundaries

## Archival Scope & Historical Scorecards
- Keep all six archival directories (`doc/opt-plans/`, `doc/perf-reports/`, `doc/release-notes/`, `doc/code-reviews/`, `doc/papers/`, and `doc/lessons-learned/`) strictly untouched during routine living-doc refreshes (`CONTRIBUTING.md`).
- Never alter measured historical release scorecards (e.g., the published `4.13.2.24` three-way comparison tables and prose in `doc/antlr4-three-way-comparison.md`, `README.md`, `doc/optimized-fork.md`, and `doc/faq/general.md`); record newer tag or `-SNAPSHOT` deltas only in clearly separated "Later trees" / version-qualified callouts.
- Write all living docs in idiomatic technical English, use the typographic minus sign (`−`) in signed percentage/byte deltas without double negatives (write `−78.5% heap allocation` or `78.5% less heap allocation`, never `−78.5% less` / `−49.2% smaller` / `cuts by −71.7%`), and never prefix multiplicative speedups with `+` (write `1.45×–1.60× additional`, never `+1.45×–1.60×`).

## Units, Metrics & Version Provenance
- Always compute IEC binary artifact sizes strictly with base `1024` (`KiB = bytes / 1024`, `MiB = bytes / 1048576`) from built JAR raw byte counts—never divide raw bytes by `1000` / `10^6` and stamp `KiB`/`MiB`. Prefer citing both IEC binary and raw bytes on headline artifact sizes.
- Document Maven Central accurately as publishing modular artifacts (`antlr4-runtime`, `antlr4`, `antlr4-maven-plugin`, plus the relocated `antlr4-annotations` POM) alongside the classified standalone CLI artifact `me.sunlan:antlr4:<version>:complete` (`META-INF/THIRD-PARTY-LICENSES.txt` bundled exclusively in `-complete.jar`, matching upstream `org.antlr:antlr4:<version>:complete`); steer library and build-tool consumers to modular JARs rather than labeling `-complete.jar` "local/CLI only".
- Separate ABI baseline denominators strictly (e.g., `com.tunnelvisionlabs:4.9.0` public top-level type superset vs. prior `me.sunlan` tag public/protected member parity), and separate fork-specific `@since` convenience helpers from upstream `org.antlr:4.13.2` compatibility-bridge lists.
- Narrow `(@since <version>)` labels on multi-feature table rows and sentences so capabilities shipped in earlier releases are never mis-tagged as new; append `etc.` (and link to `doc/optimized-fork.md#api-compatibility-and-subclass-contracts`) on abbreviated API bridge summaries.
- Distinguish `.class` size accounting explicitly (`All .class` vs. `Parser+Lexer (+Inner)` vs. top-level `Parser+Lexer`), verify suite geomean ranges across *all* primary suites (including `+AlwaysPreTouch`), and label suite geomeans distinctly from individual scenario ranges.
- Never misattribute a suite geometric mean to a single benchmark scenario or use a geometric mean as the lower bound of an individual scenario range; never silently mix metrics measured against different report baselines (e.g., `vs. 4.13.2.24` vs. an incremental wave commit) inside one unqualified bullet, and never drop `-SNAPSHOT` / `unreleased` qualifiers from unreleased features in tables or summaries.
- Always count live `Target.supports*()` optimization hooks directly in `Target.java` and `JavaTarget.java` and distinguish passes enabled automatically by default from CLI-opt-in passes—never label all hooks as "automatic" or reuse stale counts from an earlier wave.

## Source, Bytecode & Cross-Doc Fact-Checking
- Verify every cited class/method name, modifier (`public final` vs. `protected final` vs. package-private vs. `private`), compiled `code_length` (`<= 35 B` / `<= 325 B` / `> 325 B`), `wc -l` LOC count, POM plugin version (`pom.xml`), default constant, live JOL size, CLI stream routing & exact diagnostic code sets (e.g., `-perf-lint` writing `PL103`/`PL105`/`PL203`/`PL303` to `stdout`), net post-wave JAR deltas, and test skip condition directly against live `HEAD` files and compiled `.class` artifacts—never trust memory or earlier-wave summaries after multi-wave refactors.
- Never claim immutability, `< 1,000` LOC status, or internal storage locations without checking the live declaration (e.g., `ParserRuleContext.EMPTY` is a plain mutable sentinel; `ShadowFullDFA` stores an internal per-decision `DFA` in `ATN.shadowFullDfas` leaving public `DFA.s0full` and `dumpDFA()` untouched; `CodePointCharStream` constructors are package-private; `Target.getCompactLineWidth()` defaults to `72`; `DfaStats.getShadowFullStates()` is reserved until populated).
- Keep `README.md` concise and scannable for first-time visitors: open with a crisp value pitch, compact released-version scorecard, balanced trade-off decision guide, and copy-pasteable released-version Quick Start; split secondary details (e.g., Kotlin DSL, artifact inventory, migration notes) into separate persona-scoped `<details>` disclosures; place unreleased `-SNAPSHOT` previews *below* Quick Start without internal campaign codenames or shorthand (e.g., "Swarm wave", "modular-CP"); offload encyclopedia-level internals to `doc/optimized-fork.md`; and preserve exact inbound `#anchor` headings (`## Maven Artifacts and Quick Start`, `### Maven`) linked from `doc/getting-started.md` and `doc/faq/`.
- Audit secondary reference docs (`doc/options.md`, `doc/tool-options.md`, `doc/predicates.md`, `doc/parsing-binary-files.md`, `doc/faq/actions-preds.md`, etc.) whenever refactors relocate optimizer helpers or introduce new `@since` options or `-Xforce-atn` gates.
- Before finishing any living-doc update, run an automated integrity check verifying `0` archival files modified, `0` broken relative links (URL-decoding `%XX` paths), `0` broken GitHub `#anchor` targets (including all inbound links into `README.md` from `CONTRIBUTING.md` and `doc/**`, retaining text inside backticked `<...>` tokens while stripping punctuation), `0` unclosed code fences, `0` unbalanced `<details>` tags, and `0` Markdown table column mismatches.
