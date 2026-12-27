# Learning Proposal — CI Flake Hardening, Living-Doc Audit & `README.md` Craft (`4.13.2.25-SNAPSHOT`)

- **Date:** `2026-12-27`
- **Status:** Approved & Applied (`2026-12-27`)
- **Source Commits:** `9ab2d575b`..`f6535646e` (following the Frontier Wave archival retrospective [learning-proposal-4.13.2.25-frontier-20261227.md](learning-proposal-4.13.2.25-frontier-20261227.md) at `6a6679204`):
  1. `9ab2d575b` — 2-vCPU + JaCoCo CI flake thorough remediation across `runtime/Java/test`, `tool/test`, and `antlr4-maven-plugin/src/test`.
  2. `7215ae4d1` — 40-file living-doc synchronization & 4-domain forensic audit across `README.md`, `CONTRIBUTING.md`, `doc/*.md`, and `doc/faq/*.md`.
  3. `f6535646e` — First-time-visitor `README.md` landing-page redesign (`3,169 → 1,498` default-visible words, `−52.7%`) with dual technical-writing/DX and fact-checking peer review.

This document archives the distilled, reusable CI test-hardening invariants, living-documentation provenance/typography guardrails, and `README.md` progressive-disclosure practices promoted into existing scoped workspace rules and skills under `.agents/`.

> [!NOTE]
> **Update-Existing Discipline & Rule-Budget Safety:** Every lesson fit cleanly into existing scoped `trigger: glob` rules and on-demand skills—zero new `.agents/` files were created and always-on [AGENTS.md](../../AGENTS.md) (`9,108 B`) remained untouched. All modified rule files stay comfortably below the `24,000 B` per-file cap.

---

## Summary of Applied Changes & Verified Byte Budgets

| Target File | Action | Prior Size | Applied Size | Budget Status (`24,000 B` rule cap) |
| :--- | :--- | ---: | ---: | :--- |
| [runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md) | **Update** (`LockSupport.getBlocker` polling, isolated timeout fixtures, `finally` worker cleanup, separate-frame `WeakReference` GC testing under Zulu 8 + JaCoCo) | `17,779 B` | `18,431 B` | Safe (`+652 B`, `5,569 B` headroom) |
| [codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md) | **Update** (sequential Takari/Plexus Mojo setup before concurrent `mojo.execute()`, `BaseTest` `AtomicLong` temp-dir suffix, `>= 10–15 s` CI/JaCoCo wall-clock ceilings) | `16,693 B` | `17,324 B` | Safe (`+631 B`, `6,676 B` headroom) |
| [living-docs-and-archives.md](../../.agents/rules/living-docs-and-archives.md) | **Update** (refresh `4.13.2.22 → 4.13.2.24` example; add no-double-negative & no-`+multiplier` rules, geomean/baseline/hook-split accuracy, CLI/JOL/net-JAR live checks, `README.md` landing-page & inbound-anchor rules) | `4,131 B` | `6,059 B` | Safe (`+1,928 B`, `17,941 B` headroom) |
| [diagnose-ci-test-failure/SKILL.md](../../.agents/skills/diagnose-ci-test-failure/SKILL.md) | **Update** (Step 4: proactive sibling-flake sweep checklist across all 3 test modules) | `2,795 B` | `3,912 B` | Skill (on-demand, `+1,117 B`) |
| [refresh-and-audit-living-docs/SKILL.md](../../.agents/skills/refresh-and-audit-living-docs/SKILL.md) | **Update** (Steps 2–4: `README.md` landing-page progressive disclosure, Domain 3/4 prose & provenance traps, UX review pass, inbound-anchor & `<details>` automated gate) | `6,653 B` | `8,085 B` | Skill (on-demand, `+1,432 B`) |

---

## 1. 2-vCPU + JaCoCo CI Flake Hardening (`9ab2d575b`)

### Root Causes
1. **Fixed-sleep waiter races & shared short timeouts (`TestColdEdgeSingleFlight`):** Fixed `Thread.sleep(10/40)` windows and a `40 ms` `waitNanos` instance reused across non-timeout sub-tests flaked under 2-vCPU CI scheduling + JaCoCo instrumentation.
2. **Same-frame `WeakReference` bytecode-slot retention (`TestF12MixedPredTreeAndAbsorption`):** Nulling `atn1`/`p1` in the test method before `System.gc()` allowed Zulu 8 + JaCoCo bytecode instrumentation to keep local references alive across GC cycles.
3. **Background stress worker cleanup (`TestF20FlatParserDfaTable`, `TestWaveP2BF25EvictAndF27SingleFlightWiring`, `TestF01aUnicodeMinterms`):** Stress workers needed guaranteed `try/finally` stop flags and bounded `join(...)` termination.
4. **Takari/Plexus container lookup races (`TestMojoIncrementalAndConcurrency`):** Calling `TestMavenRuntime.readMavenProject` / `lookupConfiguredMojo` concurrently from worker threads raced inside Takari's Plexus container rather than testing `Antlr4Mojo.execute()` thread safety.
5. **Same-millisecond `BaseTest` temp-dir collisions & tight CI wall-clock assertions (`BaseTest`, `TestToolFeaturesAndOptimizations`, `TestCaseInsensitiveOption`):** Keying temp dirs solely on `System.currentTimeMillis()` risked collisions, and `2–5 s` wall-clock ceilings false-failed under 2-vCPU JaCoCo instrumentation.

### Applied Updates
- **[runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md):** Added rules requiring `LockSupport.getBlocker(waiter)` polling instead of `Thread.sleep(...)`, isolated short-timeout fixtures, `try/finally` worker shutdown/join, and separate static helper frames for `WeakReference` GC-collectability tests under OpenJDK 8 + JaCoCo.
- **[codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md):** Added rule `(e)` for sequential `Antlr4Mojo` setup before concurrent `mojo.execute()`, monotonic `AtomicLong` suffixes on `BaseTest` per-test directories, and conservative `>= 10–15 s` wall-clock regression bounds under CI/JaCoCo.
- **[diagnose-ci-test-failure/SKILL.md](../../.agents/skills/diagnose-ci-test-failure/SKILL.md):** Extended Step 4 with an explicit multi-module sibling-flake sweep checklist so fixing one 2-vCPU/JaCoCo flake proactively hardens sibling tests sharing the same antipattern.

---

## 2. Living-Doc Fact-Checking & First-Time-Visitor `README.md` Craft (`7215ae4d1`, `f6535646e`)

### Root Causes
1. **Stale scorecard example & drifted secondary details (`7215ae4d1`):** The living-doc rule still referenced `4.13.2.22` instead of published `4.13.2.24`, and the 4-domain forensic audit caught subtleties requiring live `HEAD` checks (`-perf-lint` `stdout` routing and exact `PL103`/`PL105`/`PL203`/`PL303` codes, net post-wave `antlr4.jar` delta `−16.8%` vs. pre-Swarm `−33.9%`, live constants, and live JOL sizes).
2. **Dense encyclopedia `README.md` & compression traps (`f6535646e`):** Rewriting [README.md](../../README.md) from a 3,169-word reference dump into a scannable first-time-visitor landing page (`1,498` default-visible words) surfaced specific prose and provenance traps during dual expert review:
   - Double-negative sign grammar (`−78.5% less`, `−49.2% smaller`, `cuts by −71.7%`) and ambiguous leading-plus multipliers (`+1.45×–1.60×`).
   - Misattributing a 9-scenario geometric mean (`2.39×` / `−78.5%`) to a single scenario (`Full JDK 8 Parse` = `1.43×` / `−46.0%`), or using a geometric mean as the lower bound of an individual scenario range (`2.4×–33×` vs. `1.20×–33.03×`).
   - Labeling all `27` `4.13.2.25-SNAPSHOT` `Target.supports*()` hooks as "automatic" when `JavaTarget` enables `24` automatically and keeps `3` opt-in (`-split-parser`, `-flat-cst`, `supportsBoundedLL2Dispatch`).
   - Dropping `-SNAPSHOT` / `unreleased` qualifiers in comparison tables, silently mixing different wave report baselines in one bullet, or leaking internal campaign codenames (`Swarm wave`, `modular-CP`) into public prose.
   - Overloading one `<details>` disclosure with unrelated user personas instead of splitting Gradle Kotlin DSL, published modular artifacts, and migration notes separately—while strictly preserving inbound `#maven-artifacts-and-quick-start` and `#maven` heading anchors referenced from [doc/getting-started.md](../getting-started.md), [doc/faq/getting-started.md](../faq/getting-started.md), and [doc/faq/installation.md](../faq/installation.md).

### Applied Updates
- **[living-docs-and-archives.md](../../.agents/rules/living-docs-and-archives.md):** Refreshed the historical scorecard example to `4.13.2.24`; codified no-double-negative and no-leading-plus-multiplier typography, geomean/range/baseline/unreleased-`-SNAPSHOT` hygiene, automatic-vs-opt-in `JavaTarget` hook separation, live CLI/JOL/net-JAR verification, `README.md` progressive-disclosure & inbound-anchor preservation, and balanced `<details>` checking.
- **[refresh-and-audit-living-docs/SKILL.md](../../.agents/skills/refresh-and-audit-living-docs/SKILL.md):** Updated Step 2 (`4.13.2.24` baseline + `README.md` landing-page progressive-disclosure rule), Step 3 (Domain 3 hook-split & CLI-stream checks, Domain 4 prose/baseline/provenance checks + optional UX/readability review pass on structural `README.md` edits), and Step 4 (inbound `README.md` anchor gate, balanced `<details>`, non-IEC units, and ASCII minus checks).

---

## Explicitly Excluded (Not Persisted into Rules/Skills)
- Session-specific commit SHAs (`9ab2d575b`, `7215ae4d1`, `f6535646e`), one-off `README.md` word-count tables, and temporary `/tmp` test logs (kept in git history and this retrospective archive rather than agent prompt rules).
- General Git or Markdown fundamentals already covered by baseline behavior or [AGENTS.md](../../AGENTS.md).
