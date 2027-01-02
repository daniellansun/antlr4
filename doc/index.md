# ANTLR 4 Documentation

Welcome to the documentation for the **optimized fork of ANTLR 4** (`daniellansun/antlr4`, default branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**, Java 8+).

Please check the [Frequently Asked Questions (FAQ)](faq/index.md) before asking questions on Stack Overflow or the ANTLR discussion list.

> **Contributing to Documentation:** To improve these docs, fork [`daniellansun/antlr4`](https://github.com/daniellansun/antlr4) (`opt` branch), update the relevant file(s) under `doc/`, and open a [pull request](https://docs.github.com/en/pull-requests). Please keep documentation edits separate from code changes in the same pull request, and sign [`contributors.txt`](../contributors.txt) if you have not done so before.
>
> **Copyright & Attribution:** Portions of the core ANTLR 4 reference pages are adapted with permission from [*The Definitive ANTLR 4 Reference*](https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/) (Copyright © 2012, The Pragmatic Bookshelf, licensed under a nonexclusive, irrevocable, royalty-free, worldwide license for use as part of the ANTLR project and its documentation) and updated continuously to match this optimized fork.

Two free excerpts from *The Definitive ANTLR 4 Reference* are available on the publisher's site—[Let's Get Meta](https://media.pragprog.com/titles/tpantlr2/picture.pdf) and [Building a Translator with a Listener](https://media.pragprog.com/titles/tpantlr2/listener.pdf)—along with the companion books and introductory videos below:

<a href="https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/"><img src="images/tpantlr2.png" width="120" alt="The Definitive ANTLR 4 Reference"></a>
<a href="https://pragprog.com/titles/tpdsl/language-implementation-patterns/"><img src="images/tpdsl.png" width="120" alt="Language Implementation Patterns"></a>
<a href="https://www.youtube.com/watch?v=OAoA3E-cyug"><img src="images/teronbook.png" width="250" alt="Terence Parr on The Definitive ANTLR 4 Reference"></a>
<a href="https://vimeo.com/59285751"><img src="images/tertalk.png" width="200" alt="ANTLR 4 overview talk"></a>

---

## Optimized Fork Documentation

* [Three-Way Distribution Comparison (`me.sunlan:4.13.2.25` vs. `com.tunnelvisionlabs:4.9.0` vs. `org.antlr:4.13.2`)](antlr4-three-way-comparison.md) — Freshly measured `4.13.2.25` pre-release candidate (`4.13.2.25-SNAPSHOT`) scorecard, bytecode analysis, and API migration matrix
* [Optimized Fork Technical Reference](optimized-fork.md) — Architecture, runtime optimizations, `33` fork-specific Java codegen flags on `Target` (`34` `supports*()` total including base `supportsOverloadedMethods()`; `22` on tag `4.13.2.24`; `26` default-on [`25` automatic + grammar-syntax `supportsSoftKeywords()`] + `7` CLI-gated opt-in on `4.13.2.25-SNAPSHOT`), ATN varint32/v4, Tool VFS SPI, opt-in CST/AST/incremental/recovery tooling, and API contracts
* [Release Notes](release-notes/) — Per-release summaries (latest tag: [4.13.2.24](release-notes/4.13.2.24.md))
* [Performance Verification Reports](perf-reports/) — Isolated-JVM cross-JDK (`8 / 17 / 25`) benchmarks (latest reports: [`4.13.2.25-SNAPSHOT` Iteration 3 Performance, Code-Quality & Downstream Groovy Verification](perf-reports/performance-verification-report-4.13.2.25-iter3-perf-quality-vs-cc49302b0-jdk8-17-25-20270102.md), [`4.13.2.25-SNAPSHOT` Roofline Performance, Coverage & Downstream Groovy Verification](perf-reports/performance-verification-report-4.13.2.25-3iter-roofline-cov-vs-acc5bf8e1-jdk8-17-25-20270101.md), [`4.13.2.25-SNAPSHOT` Cross-JDK Hot-Path & Tool Tuning](perf-reports/performance-verification-report-4.13.2.25-nextgen-perf-recovery-vs-37be4a9ca-jdk8-17-25-20261231.md), [`4.13.2.25-SNAPSHOT` CST, AST, Incremental & Recovery Evolution](perf-reports/performance-verification-report-4.13.2.25-nextgen-evolution-vs-37be4a9ca-jdk8-17-25-20261230.md), [`4.13.2.25-SNAPSHOT` Large-Scale ATN Varint32 & v4 Interop](perf-reports/performance-verification-report-4.13.2.25-atn-varint32-v4-vs-c72d573c6-jdk8-17-25-20261230.md), [`4.13.2.25-SNAPSHOT` Structural Refactor & Codegen Unification](perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md), [`4.13.2.25-SNAPSHOT` Automatic Runtime & Codegen Optimizations](perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Direct Java Emitter & Runtime](perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [`4.13.2.25-SNAPSHOT` vs. `4.13.2.24`](perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), and [`4.13.2.24` vs. `4.13.2.23`](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md))
* [Optimization Plans & Architectural Blueprint](opt-plans/) — Comparative optimization roadmap, CST/AST/incremental/recovery architecture evolution plan, Large-Scale ATN Varint32 & v4 evolution plan, automatic runtime/codegen optimization plan, Tool Virtual Filesystem SPI architecture, External Ecosystem Forks comparative analysis, Phase 0 / Phase 1 blueprint, and post-OOPSLA-2014 ALL(\*) plans
* [Reference ALL(\*) Research Papers](papers/) — The OOPSLA 2014 ALL(\*) paper plus seven post-2014 parsing papers (8 archived) grounding the fork's algorithms and soundness guarantees
* [Structural Code Reviews](code-reviews/) — Architectural review records and remediations
* [Lessons Learned](lessons-learned/) — Archived engineering retrospectives and optimization wave takeaways

---

## Getting Started & Tooling

* [Getting Started with ANTLR 4](getting-started.md)
* [Java Target, Maven, and Gradle Guide](java-target.md)
* [Integrating ANTLR into IDEs and Build Systems](IDEs.md)
* [ANTLR Tool Command-Line Options](tool-options.md)
* [Runtime Libraries and Code-Generation Targets](targets.md)
* [Frequently Asked Questions (FAQ)](faq/index.md)
* [Resources](resources.md)

---

## Grammar Language Reference

* [Grammar Lexicon](lexicon.md)
* [Grammar Structure](grammars.md)
* [Parser Rules](parser-rules.md)
* [Left-Recursive Rules](left-recursion.md)
* [Lexer Rules](lexer-rules.md)
* [Wildcard Operator and Nongreedy Subrules](wildcard.md)
* [Options](options.md)
* [Actions and Attributes](actions.md)
* [Semantic Predicates](predicates.md)

---

## Parse Trees, Streams, and Interpreters

* [Parse Tree Listeners](listeners.md)
* [Parse Tree Matching and XPath](tree-matching.md)
* [Unicode (`U+0000..U+10FFFF`) Character Streams](unicode.md)
* [Parsing Binary Streams](parsing-binary-files.md)
* [Case-Insensitive Lexing](case-insensitive-lexing.md)
* [Parser and Lexer Interpreters (including `Interpreter`, `MSLLParserInterpreter`, and `IncrementalParserInterpreter`)](interpreters.md)

---

## Building, Testing, and Extending ANTLR

* [Building ANTLR from Source](building-antlr.md)
* [ANTLR Project Unit Tests and Coverage](antlr-project-testing.md)
* [Runtime Test Generation Overview](runtimetests-overview.md)
* [Creating an ANTLR Language Target](creating-a-language-target.md)
* [Cutting an ANTLR Release](releasing-antlr.md)
* [Contributing to ANTLR](../CONTRIBUTING.md)
