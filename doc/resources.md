# Articles and Resources

## Optimized Fork Documentation & Research

* **[Three-Way Distribution Comparison (`me.sunlan:4.13.2.25` vs. `com.tunnelvisionlabs:4.9.0` vs. `org.antlr:4.13.2`)](antlr4-three-way-comparison.md)** — Horizontal packaging, bytecode, architecture, API migration, and 9-scenario JDK 8 benchmark comparison (freshly measured on `4.13.2.25-SNAPSHOT`)
* **[Optimized Fork Technical Reference](optimized-fork.md)** — Complete engineering guide to this fork's runtime architecture, `33` fork-specific Java code-generation flags on `Target` (`34` `supports*()` total including base `supportsOverloadedMethods()`; `22` on tag `4.13.2.24`; `26` default-on [`25` automatic + grammar-syntax `supportsSoftKeywords()`] + `7` CLI-gated opt-in on `4.13.2.25-SNAPSHOT`), ATN varint32/v4, Tool VFS SPI, opt-in CST/AST/incremental/recovery tooling, pure-Java primitive tables, and API contracts
* **[Release Notes](release-notes/)** — Per-release vertical highlights, compatibility notes, and verified benchmarks (latest: [4.13.2.24](release-notes/4.13.2.24.md))
* **[Optimization Plans & Architectural Blueprint](opt-plans/)** — Unified comparative optimization roadmap, CST/AST/incremental/recovery architecture evolution plan, Large-Scale ATN Varint32 & v4 evolution plan, automatic runtime/codegen optimization plan, Tool Virtual Filesystem SPI architecture, External Ecosystem Forks comparative analysis, Phase 0 / Phase 1 plans, and post-OOPSLA-2014 ALL(\*) blueprint
* **[Archived ALL(\*) Research Papers](papers/)** — Eight academic papers grounding the fork's algorithms and soundness guarantees (*ALL(\*)* OOPSLA 2014, *CoStar* PLDI 2021, *CoStar++* NFM 2023, Lasser PhD Dissertation 2022, *MSLL* arXiv:2609.19063, *flap* PLDI 2023, *Empirical Comparison of General Context-Free Parsers* arXiv:2606.08465, and *PEG Error Recovery* ACM SAC 2018)
* **[Performance Verification Reports](perf-reports/)** (latest cross-JDK reports: [`4.13.2.25-SNAPSHOT` Iteration 3 Performance, Code-Quality & Downstream Groovy Verification (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-iter3-perf-quality-vs-cc49302b0-jdk8-17-25-20270102.md), [`4.13.2.25-SNAPSHOT` Roofline Performance, Coverage & Downstream Groovy Verification (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-3iter-roofline-cov-vs-acc5bf8e1-jdk8-17-25-20270101.md), [`4.13.2.25-SNAPSHOT` Cross-JDK Hot-Path & Tool Tuning (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-nextgen-perf-recovery-vs-37be4a9ca-jdk8-17-25-20261231.md), [`4.13.2.25-SNAPSHOT` CST, AST, Incremental & Recovery Evolution (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-nextgen-evolution-vs-37be4a9ca-jdk8-17-25-20261230.md), [`4.13.2.25-SNAPSHOT` Large-Scale ATN Varint32 & v4 Interop (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-atn-varint32-v4-vs-c72d573c6-jdk8-17-25-20261230.md), [`4.13.2.25-SNAPSHOT` Structural Refactor & Codegen Unification (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md), [`4.13.2.25-SNAPSHOT` Automatic Runtime & Codegen Optimizations (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Direct Java Emitter & Runtime (JDK 8/17/25)](perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [`4.13.2.25-SNAPSHOT` vs. `4.13.2.24` (JDK 8/17/25)](perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), [`4.13.2.24` vs. `4.13.2.23` (JDK 8/17/25)](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md); deep-nesting closure: [GROOVY-12898 vs. `58ebfea` (2026-12-15)](perf-reports/performance-verification-report-vs-58ebfea-20261215.md)), **[Structural Code Reviews](code-reviews/)**, & **[Lessons Learned](lessons-learned/)**
* **Repositories & Artifacts:** [`daniellansun/antlr4`](https://github.com/daniellansun/antlr4) (`opt` branch), [Maven Central (`me.sunlan:antlr4`)](https://central.sonatype.com/artifact/me.sunlan/antlr4), [Upstream ANTLR 4](https://github.com/antlr/antlr4), and [Community Grammar Collection (`antlr/grammars-v4`)](https://github.com/antlr/grammars-v4)

---

## Books

<a href="https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/"><img src="images/tpantlr2.png" width="120" alt="The Definitive ANTLR 4 Reference"></a>
<a href="https://pragprog.com/titles/tpdsl/language-implementation-patterns/"><img src="images/tpdsl.png" width="120" alt="Language Implementation Patterns"></a>

* [*The Definitive ANTLR 4 Reference*](https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/) by Terence Parr ([free book source code](https://pragprog.com/titles/tpantlr2/source_code))
* [*Language Implementation Patterns*](https://pragprog.com/titles/tpdsl/language-implementation-patterns/) by Terence Parr

---

## Videos & Presentations

<a href="https://www.youtube.com/watch?v=OAoA3E-cyug"><img src="images/teronbook.png" width="250" alt="Terence Parr on The Definitive ANTLR 4 Reference"></a>
<a href="https://vimeo.com/59285751"><img src="images/tertalk.png" width="200" alt="ANTLR 4 overview talk"></a>

* [Terence Parr on *The Definitive ANTLR 4 Reference* (YouTube)](https://www.youtube.com/watch?v=OAoA3E-cyug)
* [Introduction to ANTLR 4 by Oliver Zeigermann](https://docs.google.com/presentation/d/1XS_VIdicCQVonPK6AGYkWTp-3VeHfGuD2l8yNMpAfuQ/edit#slide=id.p)
* [ANTLR 4 Overview Talk by Terence Parr (Vimeo)](https://vimeo.com/59285751)

---

## Community & Reference Links

* [Official ANTLR Website](https://www.antlr.org/)
* [Fork Runtime Javadoc (`me.sunlan:antlr4-runtime` on javadoc.io)](https://javadoc.io/doc/me.sunlan/antlr4-runtime) & [Reference Upstream (`org.antlr`) Java API Documentation](https://www.antlr.org/api/Java/index.html) *(note: `me.sunlan:4.13.2.24` bridges most mechanical APIs like `CharStreams.fromPath` and `Parser.getTokenStream()`, but structural `tunnelvisionlabs`-lineage signatures remain on `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, non-generic `TokenFactory`, and 2-arg simulator constructors; see [Migration Friction Matrix](antlr4-three-way-comparison.md#52-migration-friction-matrix))*
* [Stack Overflow `antlr4` tag](https://stackoverflow.com/questions/tagged/antlr4)
* Historical upstream articles *(note: Maven/Gradle coordinates and Java API snippets below target early `org.antlr` releases; see [Java Target, Maven, and Gradle Guide](java-target.md) for current `me.sunlan` setup)*:
  * [A Tale of Two Grammars](https://dexvis.wordpress.com/2012/11/22/a-tale-of-two-grammars/)
  * [Generate Parsers with ANTLR 4 via Maven](https://ljelonek.wordpress.com/2014/01/03/generate-parsers-with-antlr4-via-maven/)
