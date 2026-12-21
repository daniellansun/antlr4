---
trigger: glob
description: Standards for optimization plans, comparative analyses, review adjudications, clean-room spec hygiene, and benchmark methodology.
globs:
  - "doc/opt-plans/**/*.md"
  - "doc/perf-reports/**/*.md"
  - "perf-testsuite/**/*"
---

# Optimization Roadmaps & Benchmark Standards

## Documentation & Structural Integrity
- Write all files under `doc/opt-plans/` and `doc/perf-reports/` in idiomatic technical English.
- Treat `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md` as the single active master blueprint (with `doc/opt-plans/optimization-plan-34f440ee.md` preserved as the archived Phase 0+1 baseline); integrate new comparative audits or review adjudications into it rather than creating fragmented competing plans.
- Separate **Priority** (urgency) from **Phase / Dependencies** (landing order) and maintain an exact 1-to-1 bijection between the master proposal matrix and the phased execution schedule.
- Always escape literal `|` inside Markdown table cells as `\|`, keep code fences and KaTeX `$` delimiters balanced, and verify every internal TOC anchor resolves to an existing heading.
- Record every intentional behavioral delta (bugfixes, Unicode upgrades, `dumpDFA()` changes, overflow ATN UUIDs) in the Behavioral Change Register rather than claiming blanket "zero breakage".

## Clean-Room Specification Hygiene
- Restrict external repository citations (JavaCC, `fastutil`, CongoCC, Coco/R-Java) to comparative background (§1) and the explicit rejections registry (§9), explicitly marked as non-normative context.
- Never cite third-party source or template line numbers (`.drv`, `.ctl`, `.frame`, etc.) inside implementation design sections (§3–§8).

## Benchmark & Evidence Rigor
- Strictly distinguish measured baseline numbers from `Projected` / `Inferred` / `Exploratory` hypotheses; never state unmeasured targets as verified results.
- Always disclose hardware, OS, JVM version, GC/heap flags, exact corpus scope (e.g., `17,689 / 17,690` parsed JDK 8 `src.zip` files excluding `CompactSyntax.java`), and run-to-run variance/CV.
- Never report cold-start comparisons executed sequentially inside the same JVM (JIT/classloading order bias); use isolated JVMs and per-JVM medians on a quiet host for merge gates.
- Pair throughput with heap allocation (`-prof gc` or `ThreadMXBean.getThreadAllocatedBytes`) on every microbenchmark—especially before replacing or removing high-performance dependencies like HPPC across all call sites.
- Guard against HotSpot Tier-3/Tier-4 compilation-boundary bimodality before calling a regression: use `warmup >= 24` on `RealCorpusBench` (JDK 8 `s3_twostage_tree_off`) and `warmup >= 30` on multi-scenario sequential harnesses (`GroovyParseHarness`, `ComparativeParseHarness`, where `single_profiling` can deopt `execDFASllWarm` mid-warmup), and confirm anomalies with `-XX:+PrintCompilation`.
- **Deconfound sequential multi-scenario harnesses (`GroovyParseHarness`) & re-verify after review refactors:** Running all modes sequentially inside one JVM couples earlier scenarios' wall time and allocation into later ones—faster early scenarios (`1–3`) shrink background Tier-4 C2 compilation time before `4_single_sll`, while lower allocation (`-71%` in `7_serial_ll`) defers Young GC past `12_par_sll`/`13_par_cold`, shifting Linux minor page faults on virgin `-Xms2g` Eden pages onto the faster candidate. Always pair default `-Xms2g` sweeps with `-XX:+AlwaysPreTouch` and isolated single-scenario JVMs (`IsolatedGroovyProbeAll`), and always re-run the full benchmark matrix after code-review refactors rather than assuming cleanups are performance-neutral.
- When both `runtime/Java` and `tool` codegen change together, run a 2×2 classpath isolation matrix (`{base, cand}` runtime × `{base, cand}` generated parser JAR) to attribute speedups or regressions cleanly to runtime vs. codegen.
- **Verify steady-state trajectories on cold→warm probes (`clearEpoch` backoff):** When `FlatLexerState.clearEpoch` backoff suppresses flat-table builds during consecutive `clearDFA()` passes (e.g., `S7WarmJitColdDfaProbe` Pass 2), the first `4–5` warm passes after `clearDFA()` stops absorb initial `FlatLexerTable.scanPage` and compact-packed `TokenStreamCursor` Tier-4 warmup. Always run `>= 10` warm iterations and inspect per-iteration trajectories before calling a steady-state regression.
- **Force clean parser regeneration in `perf-testsuite` after `tool/` edits:** `antlr4-maven-plugin` incremental builds track `.g4` mtimes, not `tool` template or optimizer `.class` changes. Always run `mvn -pl perf-testsuite clean package -DskipTests -Pjmh -Dgpg.skip=true` after modifying `tool/src` or `Java.stg`, and verify the regenerated benchmark parser bytecode (`javap -c`, e.g., `GroovyLikeParser`) before launching a benchmark campaign.
- **Parse JMH `-rf csv -prof gc` rows by `:` delimiter and verify allocation CIs:** JMH CSV labels secondary GC metrics as `<fqcn>.<method>:gc.alloc.rate.norm`; splitting `Benchmark` on `.` misclassifies `:gc.count`/`:gc.time`/`:gc.alloc.rate`/`:gc.alloc.rate.norm` as primary benchmarks and drops normalized B/op. Split strictly on `:` after stripping `<ClassName>.` when aggregating JMH geometric means, and inspect `Score Error (99.9%)` on multi-threaded `-prof gc` rows to catch rare single-sample `0 B/op` profiler dropouts.
- **Control cross-hardware deltas & segment long 3-JDK sweeps:** When verifying a new optimization wave on different hardware than an archived report (e.g., a 2-vCPU KVM VM vs. a 6-vCPU workstation), run rotated same-host triples (`base` vs. `prior` vs. `cand`) on flagship multi-scenario suites and disclose vCPU thread oversubscription transparently. Segment multi-JDK campaigns into `< 5 min` JSON-checkpointed stages so per-command timeouts never discard completed measurements.
- **Verify harness TSV columns & live DFA roots:** Parse `GroovyParseHarness` strictly as `[2]=mean_ms`, `[3]=syntax_errors` and `ComparativeParseHarness` as `[9]=median_ms`, `[13]=syntax_errors`. When measuring retained live DFA+ATN heap with JOL `GraphLayout`, inspect `ATN.modeToDFA` (lexer) and `ATN.decisionToDFA` (parser) rather than static `_decisionToDFA` fields on generated recognizers.
