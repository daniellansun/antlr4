---
name: hotspot-jol-bytecode-audit
description: Verify HotSpot C2 bytecode inlining budgets, register-argument limits, public/protected ABI parity, and multi-mode JOL object layouts across COOPS and non-COOPS JVMs. Use when designing, auditing, or gating runtime Java hot-path changes or generated recognizer bytecode in runtime/Java or tool/. Do NOT use for full macro throughput benchmarks, functional grammar test suites, or non-Java targets.
---

# HotSpot C2 Bytecode & Multi-Mode JOL Audit

Use this workflow to gather empirical bytecode and object-layout proof before claiming C2 inlining compliance, zero-JOL impact, or cache-line padding soundness.

## Step 1: Compile With Target Project Bytecode Settings
1. Compile the module under test with Maven (`mvn -pl runtime/Java test-compile` or `mvn -pl tool test-compile`) so `.class` files reflect the project's Java 8 (`major 52`) target and compiler flags (`-Xlint -Xlint:-serial`).
2. For quick isolated method-size prototypes, compile with `javac --release 8` (or Java 8 `javac`) in a scratch directory outside tracked source trees; clean up scratch artifacts afterwards.

## Step 2: Audit Bytecode Size, Exception Tables & Inlining Budgets
1. Run `javap -c -p -v <class>` on every touched or proposed hot class. When extracting exact `code_length` programmatically across many classes, parse the binary `.class` `Code` attribute length directly (JDK 8 `javap -v` does not emit a `code_length=<N>` token).
2. Record and verify:
   - **Hot leaves:** `Code` attribute length `<= 35 B` (`MaxInlineSize`).
   - **Mid-tier / outlined loops:** `<= 325 B` (`FreqInlineSize`) for inlined mid-tier methods; `exc = 0` exception table entries on hot loops; `<= 6` arguments (including `this` on instance methods) for x86-64 register passing (`j_rarg0..5`) on static hot loops.
   - **Intentionally non-inlined cold / `try/finally` boundaries:** Strictly `> 325 B` (`FreqInlineSize`) and verified as `hot method too big` / `too big` in `-XX:+PrintInlining` on **both** JDK 8 and JDK 17 so C2 never silently inlines exception handlers or register-spilling cold paths into hot loops.
   - **Generated parser/lexer rules:** Safely `< 8,000 B` (`DontCompileHugeMethods`).
   - **Cold JDK 8 startup paths (Tool / `ATNSerializer`):** Zero unintended `invokedynamic` / `BootstrapMethods` entries.
3. When validating actual HotSpot JIT behavior (especially JDK 8 `MaxInlineLevel=9` vs. JDK 25 `15`), run with `-XX:+UnlockDiagnosticVMOptions -XX:+LogCompilation -XX:LogFile=<path>` (or `-XX:-BackgroundCompilation -XX:+PrintInlining` for compact logs) on **both** JDK 8 and a modern JDK (17/25). When parsing `<nmethod level='4'>` entries from `LogCompilation` XML, normalize `.`/`/` class names, scope `<method id=...>` tables strictly per `<task>`, compute exact compiled machine-code size as **decimal** `stub_offset - insts_offset` (not total `size`, and not hex) against `InlineSmallCode` (`2,000 B` JDK 8 / `2,500 B` JDK 17+), never blanket-label missing standalone Tier-4 entries as `*(inlined)*`—distinguish verified `<inline_success>` (`*(inlined)*`), workload-inapplicable methods (`*(n/a)*`), and un-inlined non-Tier-4 methods (`*(no standalone Tier-4)*`)—and report `<inline_fail reason='already compiled into a big method'/>` counts, exact `±8 B` Tier-4 `insts` shifts, and all tracked `<uncommon_trap` deoptimization counters (`scanPage`, `consume`, `lookupEdge`, `execDFASll*`, `getTarget`) transparently.

## Step 3: Run Live Multi-Mode JOL Object-Layout Inspection
1. Resolve a local `jol-core` JAR (e.g., from the local Maven repository or test classpath — **never** add JOL to production `pom.xml` dependencies).
2. Run `ClassLayout.parseClass(Target.class)` (`toPrintable()`, `instanceSize()`, `getLossesTotal()` — note JOL 0.17 uses `getLossesTotal()`, not `lossesTotal()`) against every modified runtime class under:
   - **Java 8 COOPS** (default `-XX:+UseCompressedOops`),
   - **Modern JDK COOPS** (JDK 17 and JDK 25),
   - **Non-COOPS** (`-XX:-UseCompressedOops` across JDK 8/17/25), and **OpenJDK 25 Compact Object Headers** (`-XX:+UseCompactObjectHeaders`) as the 7th layout mode.
3. Check exact field offsets, internal/external padding bytes, and superclass-vs.-subclass packing:
   - Confirm zero unintentional instance-size increases on high-cardinality classes (`DFAState`, `IntervalSet`, `ParserRuleContext`, `CommonToken`, `ATNConfig`, `PredictionContext`).
   - For padded concurrent structures (e.g., `FlatLexerState`, `ConcurrentContextInterner$Shard`), verify `0/16` 128-byte cache-line overlap across all 8-byte base alignments (`base % 128 ∈ {0, 8, ..., 120}`) against adjacent heap objects and confirm JDK 15+ `FieldLayoutBuilder` does not backfill narrow subclass fields into leading header gaps across COOPS, non-COOPS, and JDK 25 COH.

## Step 4: Verify Public/Protected ABI & Packaging Boundaries
1. Compare `javap -protected -constants` output against the baseline build/JAR to ensure zero broken or narrowed `public`/`protected` signatures and zero leaked shaded/internal types. Exclude `org/antlr/v4/runtime/shaded/**` and anonymous `*\$\d+.class` entries, and reset the active class context on `Compiled from` and non-public class headers so package-private inner classes do not misattribute members to the preceding public class.
2. Confirm no new subclasses break `TypeProfileWidth = 2` on hot call sites (`CodePointCharStream`, `EdgeMap`).

## Success Criteria
- Exact `Code` byte lengths and multi-mode JOL layouts (COOPS + non-COOPS) are recorded and match budget targets.
- Zero unintentional `> 35 B` hot-leaf regressions, zero unbudgeted object-size growth, and zero `> 0/16` 128-byte cache-line overlap or JDK 15+ backfill leakage on padded concurrent structs.
- Zero production `pom.xml` dependency additions and zero tracked scratch files left in the working tree.
