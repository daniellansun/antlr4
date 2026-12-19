---
trigger: glob
description: ANTLR 4 Tool startup, Java codegen opt-in gating, ST4 template soundness, Unicode packaging, and Maven plugin concurrency invariants.
globs:
  - "tool/src/**/*"
  - "tool/resources/**/*"
  - "antlr4-maven-plugin/src/**/*"
---

# Tool, Codegen & Maven Plugin Invariants

## Codegen Gating & Template Soundness
- Gate every new Java codegen pass behind a `Target.supports*()` flag defaulting to `false` so non-Java targets and default templates remain bit-identical.
- Never fold the final alternative of `LL1PlusBlock` (`do { ... } while (...)`) into a bare `else` branch: the first iteration does not test entry conditions, so a bare `else` would silently enter a valid arm on invalid input.
- In recursion-depth guards (`supportsRecursionDepthGuard`), wrap user `<finallyAction>` inside a nested `try/finally` so a throwing `<finallyAction>` cannot skip `_recursionDepth--`, and reset `_recursionDepth = 0` in `Parser.reset()`.
- Keep generated parser rule methods safely below HotSpot's `8,000 B` `DontCompileHugeMethods` cliff; run post-optimizer bytecode size linting (`RuleBytecodeEstimator`) after `JavaOutputModelOptimizer` (and after any huge-rule outlining pass).
- Do not implement automatic indirect left-recursion elimination in the parser generator (breaks operator precedence/associativity, parse-tree parent/listener invariants, and active Java codegen passes).

## Cold JDK 8 Tool Startup & Cleanliness
- Avoid introducing `invokedynamic` lambdas (`LambdaMetafactory`) in non-GUI `tool` code paths and `ATNSerializer` to prevent cold JDK 8 startup regressions.
- Do not allocate dead `Tuple3` epsilon-block tracking entries inside `LexerATNFactory` unless explicitly requested by a static lint hook (`trackEpsilonBlocks()`).
- Preserve ST4 strict Model-View separation and never mutate grammar state during template rendering.

## Unicode, Grammar Options & Maven Plugin
- Keep `icu4j` strictly `<scope>provided</scope>` (build-time table generation only); never leak `icu4j` into runtime or `:complete` classpaths, and explicitly diff Unicode property-set changes when upgrading ICU versions.
- Reject `options { caseInsensitive = true; }` on pure `parser grammar` definitions.
- Keep `antlr4-maven-plugin` safe for `threadSafe = true` parallel builds (`mvn -T 1C`): isolate `DOTGenerator.stlib` per thread without breaking public ABI, copy mutable `excludes` sets, and avoid MD5 or `ObjectInputStream` for incremental build caches (use SHA-256 + plain text/JSON state).
- In concurrent `antlr4-maven-plugin` tests, never call takari `TestResources.getBasedir(name)` once per thread: it returns the same directory within a test method, so threads race on the same output files (a reader may hash a file mid-rewrite and get the empty-file SHA-256 `e3b0c442…`). Copy the template into a distinct directory per thread, and require repeated passes on 2 CPUs (`taskset -c 0-1`, `>= 20` runs) before landing any concurrency test.
