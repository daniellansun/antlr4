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
