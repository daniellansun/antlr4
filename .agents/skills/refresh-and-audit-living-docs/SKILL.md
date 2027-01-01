---
name: refresh-and-audit-living-docs
description: Synchronize non-archived living Markdown documentation (README.md, CONTRIBUTING.md, doc/*.md, doc/faq/*.md) with current HEAD source, compiled bytecode, JAR artifacts, and benchmark reports, followed by a 4-domain forensic review and automated link/anchor/archive-boundary gate. Use after completing an optimization wave, before cutting a release, or when asked to update or fact-check non-archived project docs. Do NOT use for editing optimization roadmaps in doc/opt-plans/ (use adjudicate-and-integrate-opt-plan), authoring benchmark reports in doc/perf-reports/ (use cross-jdk-perf-verification), or auditing Java code quality (use grok-code-review).
---

# Living Documentation Refresh & 4-Domain Forensic Audit

Use this workflow to bring all non-archived project documentation (`README.md`, `CONTRIBUTING.md`, `doc/*.md`, and `doc/faq/*.md`) into exact factual alignment with the current repository `HEAD` while keeping all historical archives and agent configuration files untouched.

## Step 1: Lock Scope & Collect Live Ground Truth
1. Confirm all 6 archival directories (`doc/opt-plans/`, `doc/perf-reports/`, `doc/release-notes/`, `doc/code-reviews/`, `doc/papers/`, `doc/lessons-learned/`) as well as agent rule/skill configs (`AGENTS.md` and `.agents/**`) are strictly out of scope for routine living-doc edits.
2. Gather authoritative facts from the live workspace before editing a single line:
   - **Versioning & POMs:** Compare root `pom.xml` `<version>` with `git describe --tags --abbrev=0`, check plugin versions (`central-publishing-maven-plugin`, `maven-bundle-plugin`, `maven-enforcer-plugin`, `maven-artifact-plugin`, `maven-gpg-plugin`, `maven-surefire-plugin`, `icu4j`, etc.), and inspect `runtime/JavaAnnotations` POM relocation and `tool` `:complete` shade filters.
   - **Built Artifacts:** Read exact raw byte sizes and class counts of built `antlr4-runtime`, `antlr4`, and `antlr4-complete` JARs (or latest verified report), and convert to true IEC binary units (`bytes / 1024` for `KiB`, `bytes / 1048576` for `MiB`).
   - **Code & Bytecode Delta Since Latest Tag:** Inspect `git log <latest-tag>..HEAD --oneline` and `git diff --stat <latest-tag>..HEAD` for new/moved/deleted classes, `@since` APIs, `Target.supports*()` flags, default constants, and `wc -l` LOC counts on large files.
   - **Tests & Benchmarks:** Record exact Surefire test/suite/skip counts (including `-DJDK_SOURCE_ROOT` skip dependency and portable multi-JDK `8/11/17/21/25` counts) and pull exact geomean ranges, `.class` byte breakdowns (`All` vs. `Parser+Lexer (+Inner)` vs. top-level), and `2×2` attribution ranges from the latest verified report.

## Step 2: Update All Relevant Non-Archived Living Docs
1. Update primary guides (`README.md`, `CONTRIBUTING.md`, `doc/optimized-fork.md`, `doc/java-target.md`, `doc/creating-a-language-target.md`, `doc/releasing-antlr.md`, `doc/antlr-project-testing.md`, `doc/building-antlr.md`, `doc/index.md`, `doc/resources.md`, `doc/targets.md`, `doc/unicode.md`, `doc/faq/*.md`).
2. Sweep secondary reference pages (`doc/options.md`, `doc/tool-options.md`, `doc/predicates.md`, `doc/parser-rules.md`, `doc/lexer-rules.md`, `doc/case-insensitive-lexing.md`, `doc/parsing-binary-files.md`, `doc/left-recursion.md`, `doc/listeners.md`, `doc/tree-matching.md`, `doc/faq/actions-preds.md`) for moved helper names, newly added `@since` options, `-Xforce-atn` gates, and constructor/API visibility notes.
3. Keep measured historical scorecards (e.g., published `4.13.2.24` tables and prose) intact; update only clearly separated "Later trees" / current-SNAPSHOT notes.
4. Keep `README.md` as a concise first-time-visitor landing page rather than an encyclopedia: update headline numbers, Quick Start coordinates, and the concise unreleased `-SNAPSHOT` summary (strictly below Quick Start, free of internal wave codenames), split secondary Quick Start details into persona-scoped `<details>` blocks, preserve inbound `#maven-artifacts-and-quick-start` and `#maven` headings, and route deep class/constant details into `doc/optimized-fork.md`.

## Step 3: Run a 4-Domain Forensic Audit
Dispatch four independent read-only audit tracks (or execute systematically across all four domains) verifying every changed and cross-referenced claim against live `src/`, compiled `.class` `code_length` via `javap -v`, built JARs, and verified perf reports:
1. **Runtime Lexer, Streams, Parse-Tree & JOL/Bytecode:** Verify stream/lexer runner entry points, constructor visibility, `FlatLexerTable`/`FlatLexerState` bounds and invalidation semantics, `TokenList`/cursor extraction history and allocation boundaries, and `SmallChildList`/`SmallChildListOps` inline/cold paths.
2. **ALL(\*) Prediction, DFA, Concurrency, Diagnostics & ABI:** Verify `ShadowFullDFA` storage vs. public `DFA.s0full`, `DFAState` edge/snapshot methods and exact bytecode lengths, `Parser` reserved hook visibility (`public final` vs. `protected final` vs. internal helpers) and `code_length`, `DefaultErrorStrategy` LOC/methods, `DfaStats` populated vs. reserved counters, `@since` tags against the prior release tag (`git show <tag>:...`), and every class in the package-private encapsulation list.
3. **Tool, Codegen, Packaging, Maven Plugin & Tests:** Verify `Target` flag counts (distinguishing total `Target.supports*()` hooks from passes enabled automatically by default in `JavaTarget`) and default return values (`getCompactLineWidth()`, `normalizeAccessLevel`), `CodeGenerator.loadLanguageTarget` resolution order, relocated optimizer helper names, CLI stream routing (`stdout` vs. `stderr`) and exact diagnostic code sets (e.g., `-perf-lint`), `SerializedATN` line-wrap width, POM plugin versions, and test counts/skip conditions.
4. **Quantitative Metrics, Units, Provenance & Cross-Doc Consistency:** Recompute every `KiB`/`MiB` conversion from raw bytes, verify net post-wave JAR deltas and every speedup/allocation/`.class` range against the exact report tables, confirm ABI baseline denominators are never conflated, verify `@since` labels are accurately narrowed, and reject double-negative sign phrases (`−X% less/smaller`), leading-plus multipliers (`+1.45×`), geomean-to-single-scenario misattribution or geomean-as-range-floor errors, unqualified mixed baselines across wave reports, and dropped `-SNAPSHOT` qualifiers on unreleased features. When `README.md` undergoes structural edits, add an independent **First-Time-Visitor UX / Readability Review** pass verifying 5-second comprehension, scanability, and persona-scoped `<details>` ergonomics.

Fix every verified P0/P1/P2 defect before proceeding.

## Step 4: Automated Markdown Integrity & Archive-Boundary Gate
Run a deterministic verification script across **all** living `.md` files (`README.md`, `CONTRIBUTING.md`, `doc/*.md`, `doc/faq/*.md`) and require zero defects:
- `git status --porcelain` shows **0** modified or untracked files under `doc/opt-plans/`, `doc/perf-reports/`, `doc/release-notes/`, `doc/code-reviews/`, `doc/papers/`, `doc/lessons-learned/`, `AGENTS.md`, or `.agents/`.
- **0** broken relative file links (URL-decoding `%XX` paths before checking existence).
- **0** broken `#anchor` links (including all inbound links and `#anchors` into `README.md` from `CONTRIBUTING.md` and `doc/**`, matching GitHub slugger rules: preserving text inside backticked `<...>` tokens while stripping punctuation and explicit `<a id="...">` anchors).
- **0** unclosed fenced code blocks, **0** unbalanced `<details>` tags, **0** Markdown table column-count mismatches, **0** non-IEC binary units (`KB`/`MB`/`GB`), and **0** ASCII minus percentages (`-\d+%`).
- **0** leftover stale symbol names, wrong IEC conversions, or unverified claims flagged during Step 3.

## Completion Criteria
- Only non-archived living `.md` files appear in `git status`, with `0` untracked files.
- Every factual, numeric, bytecode, LOC, visibility, and provenance claim is backed by live `HEAD` evidence.
- Automated link, anchor, table, fence, and archive-boundary checks pass with `0` errors.
- Do **not** run `git commit` or `git push` unless explicitly instructed by the user.
