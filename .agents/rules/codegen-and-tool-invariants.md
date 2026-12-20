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
- Gate *every* downstream surface of an opt-in codegen feature—including `Java.stg` formatting rules, line-wrapping widths (`Target.getCompactLineWidth()`), and packed literal limits (`Recognizer`)—and guard target micro-template bypasses with `getClass() == JavaTarget.class` so custom `Target` subclasses stay unaffected.
- In output-model optimizers (`JavaOutputModelOptimizer`, `JavaCompactLayoutOptimizer`), dispatch on exact class equality (`op.getClass() == MatchToken.class`) rather than `instanceof MatchToken` (which silently matches subclasses `MatchSet`, `MatchNotSet`, and `Wildcard`), and require `!containsAction` before collapsing loop blocks.
- For opt-in left-recursive optimizations (`supportsFastLeftRecursiveRule` / `JavaLeftRecursiveSafetyAnalyzer`), scan all action/option surfaces—`r.actions`, `r.namedActions`, `r.finallyAction`, `r.exceptions`, `r.args`/`r.retvals`/`r.locals`, and recursive AST/option walks (`ARG_ACTION`, `ActionAST`, `GrammarASTWithOptions.getOptions()` such as `<fail={...}>`)—before eliding `_prevctx` or rewriting stop updates (`_setRecStop()`), and gate `_setRecStop()` on grammar-wide checks for `_input`/`lastConsumed`/`getInputStream`/`getTokenStream`/`setInputStream`/`setTokenStream`. Note that ANTLR emits `locals [...]` as fields on `static class <Rule>Context` (where `_prevctx` is out of Java scope), so verify `locals`-triggered `_prevctx` retention on generated source rather than compiling invalid Java in `execParser`.
- For opt-in direct precedence switches (`supportsDirectPrecedenceSwitch` / `JavaPrecedenceSwitchOptimizer`), scan every `StarBlock` in `outerAlt.ops`, verify `starState.ruleIndex == ruleIndex`, match `ATNDeserializer.markPrecedenceDecisions` via pure-epsilon loop entry/exit (`isDirectRuleStopLoopEnd` + `reachesOnlyTargetPureEpsilon`), filter `rt.precedence > 0` before skipping self-loopbacks in pre-indexed caller lists, latch `requiredPrec` across converging diamonds in `inspectUnambiguousPrefixPrec`, and wrap exposed `StarBlock.DirectPrecSwitch` lists defensively with `Collections.unmodifiableList(new ArrayList<>(...))`. In `Java.stg`, emit a single `_syncPredict` outer fallback returning `-1` (keeping `_precSwitch<N>` well below `325 B`) and run `<iteration>` strictly before `switch (_alt > 0 ? _alt : _syncPredict(...))` so error-recovery and sync ordering remain bit-identical.
- Never fold the final alternative of `LL1PlusBlock` (`do { ... } while (...)`) into a bare `else` branch: the first iteration does not test entry conditions, so a bare `else` would silently enter a valid arm on invalid input.
- In recursion-depth guards (`supportsRecursionDepthGuard`), wrap user `<finallyAction>` inside a nested `try/finally` so a throwing `<finallyAction>` cannot skip `_recursionDepth--`, and reset `_recursionDepth = 0` in `Parser.reset()`.
- Keep generated parser rule methods safely below HotSpot's `8,000 B` `DontCompileHugeMethods` cliff; run post-optimizer bytecode size linting (`RuleBytecodeEstimator`) after `JavaOutputModelOptimizer` (and after any huge-rule outlining pass).
- Do not implement automatic indirect left-recursion elimination in the parser generator (breaks operator precedence/associativity, parse-tree parent/listener invariants, and active Java codegen passes).

## Cold JDK 8 Tool Startup & Cleanliness
- Avoid introducing `invokedynamic` lambdas (`LambdaMetafactory`) in non-GUI `tool` code paths and `ATNSerializer` to prevent cold JDK 8 startup regressions.
- Never add the `synchronized` modifier to an existing `public`/`protected` method signature (changes `ACC_SYNCHRONIZED` in `javap` ABI audits, e.g., `ErrorManager.setFormat`); synchronize inside the method body (`synchronized (this)`). Wrap any cached `STGroup` in `ThreadLocal<SoftReference<STGroup>>` rather than a strong `ThreadLocal` to avoid thread-pool/classloader retention leaks.
- Do not allocate dead `Tuple3` epsilon-block tracking entries inside `LexerATNFactory` unless explicitly requested by a static lint hook (`trackEpsilonBlocks()`).
- Preserve ST4 strict Model-View separation and never mutate grammar state during template rendering.

## Unicode, Grammar Options & Maven Plugin
- Keep `icu4j` strictly `<scope>provided</scope>` (build-time table generation only); never leak `icu4j` into runtime or `:complete` classpaths, and explicitly diff Unicode property-set changes when upgrading ICU versions.
- Reject `options { caseInsensitive = true; }` on pure `parser grammar` definitions.
- Keep `antlr4-maven-plugin` safe for `threadSafe = true` parallel builds (`mvn -T 1C`): isolate `DOTGenerator.stlib` per thread without breaking public ABI, copy mutable `excludes` sets, and avoid MD5 or `ObjectInputStream` for incremental build caches (use SHA-256 + plain text/JSON state).
- In concurrent `antlr4-maven-plugin` tests, never call takari `TestResources.getBasedir(name)` once per thread: it returns the same directory within a test method, so threads race on the same output files (a reader may hash a file mid-rewrite and get the empty-file SHA-256 `e3b0c442…`). Copy the template into a distinct directory per thread, and require repeated passes on 2 CPUs (`taskset -c 0-1`, `>= 20` runs) before landing any concurrency test.
