# ANTLR 4 Documentation

Welcome to the documentation for the **optimized fork of ANTLR 4** (`daniellansun/antlr4`, default branch `opt`, Maven group `me.sunlan`, current release **`4.13.2.22`**, Java 8+).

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

* [Three-Way Distribution Comparison (`me.sunlan:4.13.2.22` vs. `com.tunnelvisionlabs:4.9.0` vs. `org.antlr:4.13.2`)](antlr4-three-way-comparison.md) — Rigorous horizontal packaging, codegen, architecture, API migration, and 9-scenario JDK 8 benchmark comparison
* [Optimized Fork Technical Reference](optimized-fork.md) — Architecture, runtime optimizations, 17 Java codegen passes, API contracts, and HPPC encapsulation
* [Release Notes](release-notes/) — Per-release vertical summaries and verified metrics (latest: [4.13.2.22](release-notes/4.13.2.22.md))
* [Performance Verification Reports](perf-reports/) — Isolated-JVM Apache Groovy macro benchmarks, JMH `1.37` sweeps, and `async-profiler` / JFR / Arthas analyses (latest: [GROOVY-12898 vs. `58ebfea` (2026-12-15)](perf-reports/performance-verification-report-vs-58ebfea-20261215.md))
* [Optimization Plans & Architectural Blueprint](opt-plans/) — Phase 0 / Phase 1 blueprint and post-OOPSLA-2014 ALL(\*) roadmap
* [Reference ALL(\*) Research Papers](papers/) — The OOPSLA 2014 ALL(\*) paper plus seven post-2014 parsing papers (8 archived) grounding the fork's algorithms and soundness guarantees
* [Structural Code Reviews](code-reviews/) — Architectural review records and remediations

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
* [Parser and Lexer Interpreters (including `MSLLParserInterpreter`)](interpreters.md)

---

## Building, Testing, and Extending ANTLR

* [Building ANTLR from Source](building-antlr.md)
* [ANTLR Project Unit Tests and Coverage](antlr-project-testing.md)
* [Runtime Test Generation Overview](runtimetests-overview.md)
* [Creating an ANTLR Language Target](creating-a-language-target.md)
* [Cutting an ANTLR Release](releasing-antlr.md)
* [Contributing to ANTLR](../CONTRIBUTING.md)
