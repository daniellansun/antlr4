# Frequently Asked Questions (FAQ)

Welcome to the FAQ for the **optimized fork of ANTLR 4** (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest release **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**, **Java 8+**). For full fork internals and comparisons, see [README.md](../../README.md), [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), [Optimized Fork Technical Reference](../optimized-fork.md), and [4.13.2.24 Release Notes](../release-notes/4.13.2.24.md).

> *To improve this FAQ, fork [`daniellansun/antlr4`](https://github.com/daniellansun/antlr4) (`opt` branch), update the relevant file(s) under `doc/faq/`, and submit a [pull request](https://docs.github.com/en/pull-requests). Please keep FAQ updates separate from code changes in the same pull request, and sign [`contributors.txt`](../../contributors.txt) (see [CONTRIBUTING.md](../../CONTRIBUTING.md)) if you have not done so before.*

---

## Getting Started

* [How do I install and run a simple grammar?](getting-started.md#how-do-i-install-and-run-a-simple-grammar)
* [Why does my parser test program hang?](getting-started.md#why-does-my-parser-test-program-hang)

## Installation

* [Why can't ANTLR (`grun`) find my lexer or parser?](installation.md#why-cant-antlr-grun-find-my-lexer-or-parser)
* [Why can't I run the ANTLR tool?](installation.md#why-cant-i-run-the-antlr-tool)
* [Why doesn't my parser compile?](installation.md#why-doesnt-my-parser-compile)

## General

* [What is the `me.sunlan` / `daniellansun/antlr4` optimized fork?](general.md#what-is-the-mesunlan--daniellansunantlr4-optimized-fork)
* [How does `me.sunlan:4.13.2.24` compare with `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`?](general.md#how-does-mesunlan413224-compare-with-organtlr4132-and-comtunnelvisionlabs490)
* [Why do we need ANTLR 4?](general.md#why-do-we-need-antlr-4)
* [What is the difference between ANTLR 3 and 4?](general.md#what-is-the-difference-between-antlr-3-and-4)
* [Why is my expression parser slow?](general.md#why-is-my-expression-parser-slow)
* [Are generated parsers and DFAs thread-safe (and when should I call `clearDFA()`)?](general.md#are-generated-parsers-and-dfas-thread-safe-and-when-should-i-call-cleardfa)

## Grammar Syntax

* [Grammar Structure](../grammars.md), [Parser Rules](../parser-rules.md), [Left-Recursive Rules](../left-recursion.md), [Options](../options.md) (including [`sll=true`](../options.md#block-options), [`<text='...'>`](../options.md#contextual-soft-keyword-text-since-413225), [`stdMacros`](../options.md#grammar-options), and [`inline`](../options.md#rule-options)), and [Fork Grammar Features (`baseContext`, `@leftfactor`, `@version`, soft keywords, parameterized rules)](../optimized-fork.md#grammar-and-runtime-features)

## Lexical Analysis

* [How can I parse non-ASCII text and use characters in token rules?](lexical.md#how-can-i-parse-non-ascii-text-and-use-characters-in-token-rules)
* [How do I replace escape characters in string tokens?](lexical.md#how-do-i-replace-escape-characters-in-string-tokens)
* [How do I do case-insensitive lexing (`options { caseInsensitive=true; }` in `4.13.2.25-SNAPSHOT` vs. `4.13.2.24`)?](lexical.md#how-do-i-do-case-insensitive-lexing-and-why-did-options--caseinsensitivetrue--emit-warning-83)
* [Why are my keywords treated as identifiers?](lexical.md#why-are-my-keywords-treated-as-identifiers)
* [Why are there no whitespace tokens in the token stream?](lexical.md#why-are-there-no-whitespace-tokens-in-the-token-stream)
* [How does this fork handle bare carriage-return (`\r`) line endings?](lexical.md#how-does-this-fork-handle-bare-carriage-return-r-line-endings)

## Parse Trees

* [How do I get the input text for a parse-tree subtree?](parse-trees.md#how-do-i-get-the-input-text-for-a-parse-tree-subtree)
* [What if I need ASTs instead of parse trees?](parse-trees.md#what-if-i-need-asts-instead-of-parse-trees)
* [When should I use listeners/visitors vs. XPath vs. tree pattern matching?](parse-trees.md#when-should-i-use-listenersvisitors-vs-xpath-vs-tree-pattern-matching)

## Translation

* [ASTs vs. parse trees](translation.md#asts-vs-parse-trees)
* [Decoupling input walking from output generation](translation.md#decoupling-input-walking-from-output-generation)

## Actions and Semantic Predicates

* [How do I test if an optional rule was matched?](actions-preds.md#how-do-i-test-if-an-optional-rule-was-matched)
* [Why is my semantic predicate ignored during prediction (Warning 206)?](actions-preds.md#why-is-my-semantic-predicate-ignored-during-prediction-warning-206)
* [Why did I get Warning 207 for `_localctx` or `_ctx` in a predicate?](actions-preds.md#why-did-i-get-warning-207-for-_localctx-or-_ctx-in-a-predicate)
* [How does this fork optimize semantic predicates without breaking side-effecting predicates?](actions-preds.md#how-does-this-fork-optimize-semantic-predicates-without-breaking-side-effecting-predicates)

## Error Handling

* [How do I write a custom error listener for a `Parser` vs. a `Lexer` in this fork?](error-handling.md#how-do-i-write-a-custom-error-listener-for-a-parser-vs-a-lexer-in-this-fork)
* [How do I perform semantic checking with ANTLR?](error-handling.md#how-do-i-perform-semantic-checking-with-antlr)
* [How do I reduce error cascades on broken input (`ResilientErrorStrategy` & `BoundedRepairErrorStrategy`)?](error-handling.md#how-do-i-reduce-error-cascades-on-broken-input-resilienterrorstrategy--boundedrepairerrorstrategy)
* [What is `NoViableAltException.getStaticExpectedTokens()`?](error-handling.md#what-is-noviablealtexceptiongetstaticexpectedtokens)
* [What should custom `ANTLRErrorStrategy` subclasses override in this fork?](error-handling.md#what-should-custom-antlrerrorstrategy-subclasses-override-in-this-fork)
