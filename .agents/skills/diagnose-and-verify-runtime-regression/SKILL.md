---
name: diagnose-and-verify-runtime-regression
description: Reproduce, JFR-profile, fix, and verify ANTLR 4 Java runtime performance regressions or deep-nesting scaling bugs using real external grammars, packaged shaded JARs, SHA-256 parse-tree bit-identity checks, and diff-targeted JaCoCo coverage. Use when investigating reported parser/lexer slowdowns, algorithmic complexity regressions (e.g., O(D^2) scaling), or runtime behavioral regressions against a prior release. Do NOT use for micro-level C2 bytecode/JOL object-layout audits (use hotspot-jol-bytecode-audit), roadmap adjudications (use adjudicate-and-integrate-opt-plan), or general code-quality reviews (use grok-code-review).
---

# Runtime Regression Diagnosis, JFR Profiling & Shaded-JAR Verification

Use this workflow whenever a downstream grammar or user report exhibits a runtime performance regression, non-linear scaling blowup, or behavioral discrepancy compared to a prior `me.sunlan:antlr4-runtime` release.

## Step 1: Stage an Isolated Reproducer Outside the Workspace
1. Create a temporary scratch directory **outside** the repository working tree so no third-party grammars, baseline JARs, or JFR dumps enter `git status`.
2. Obtain the baseline release runtime/tool JARs and the exact reported grammar/support sources into the scratch directory.
3. Generate parser/lexer sources separately for the baseline and candidate versions if tool codegen changed, or share generated recognizers when isolating pure runtime changes.

## Step 2: Reproduce Scaling & Capture JFR Root-Cause Evidence
1. Build a minimal harness that reproduces both:
   - **Cold/first-parse scaling** across increasing input sizes or nesting depths (e.g., `D = 100, 300, 600, 1200, 2000`, with adequate `-Xss` if the generated recursive-descent parser itself recurses deeply).
   - **Construct matrix & execution modes:** SLL vs. LL (`PredictionMode.LL`), and base simulator vs. `ProfilingATNSimulator` (`--profile`, exercising `!isBaseSimulator` virtual paths).
2. Run baseline and candidate in **isolated JVMs** and record a JFR profile on the regressing run:
   ```sh
   java -XX:StartFlightRecording=filename=/path/to/scratch/repro.jfr,settings=profile -cp ... ReproHarness
   jfr view hot-methods /path/to/scratch/repro.jfr
   ```
3. Inspect the target grammar's ATN static properties (rule count, nullable rules, cycle structure, offending decision IDs) to confirm the exact algorithmic trigger before writing a fix.

## Step 3: Implement & Guard Both Fast and Fallback Paths
1. Prefer a layered fix that eliminates overhead on the common provably safe case (e.g., via epoch-validated static ATN properties) while bounding worst-case complexity on fallback/cyclic/virtual paths (`ProfilingATNSimulator`, `treatEofAsEpsilon`, unverified/cyclic ATNs).
2. Verify all invariants in `.agents/rules/runtime-hotspot-invariants.md` (zero added fields on layout-pinned classes, `< 1,000` LOC file hygiene, zero `public`/`protected` ABI drift, zero HPPC leakage).

## Step 4: Verify Shaded-JAR Bit-Identity & Re-Benchmark
1. Package the actual shaded runtime artifact rather than benchmarking unshaded `target/classes` (which requires manual HPPC classpath wiring and can mask shading issues):
   ```sh
   mvn -pl runtime/Java package -DskipTests -Dgpg.skip=true
   ```
   (Add `-Dmaven.compiler.release=8` when building under JDK 21+.)
2. Run a deterministic parse-tree digest harness (`toStringTree` → SHA-256) comparing the baseline JAR against the fixed shaded JAR in **both** direct mode and `--profile` virtual mode across a matrix of representative and adversarial inputs; require **100% SHA-256 bit-identity**.
3. Re-run the isolated-JVM scaling matrix and capture a post-fix JFR recording to confirm the original hotspot has dropped out of the profile and scaling is linear (no hidden secondary bottleneck).
4. When a regression appears only in cumulative runs, bisect across archived per-chunk/per-iteration JARs with the cheapest reproducer and run **single-class ablation** (repacking individual modified `.class` files atop the prior JAR) to isolate the exact offending class(es), then confirm the mechanism with `-XX:+LogCompilation` / `-XX:+PrintCompilation` (`made not entrant`, `<uncommon_trap`) and `-XX:+PrintInlining` (`too big`, `already compiled into a big method`, `inlining prohibited by policy`).
5. When artifacts must be re-locked after metadata-only changes (version bump, Javadoc), compare every `.class` entry between the benchmarked and re-locked JARs and explain each residual delta (e.g., a version string constant) instead of re-running benchmarks; record both checksum sets in the report.

## Step 5: Run Diff-Targeted JaCoCo Coverage & OpenJDK 8 Gates
1. Add regression tests covering the exact complexity/edge-case trigger (including deep pre-existing DAGs, heterogeneous depths, virtual subclass paths, and conservative fallback guards).
2. Run JaCoCo on `runtime/Java` and audit line/branch coverage specifically against `git diff -U0 HEAD -- runtime/Java/src/...` lines; close dead or untested branches to reach near-100% diff coverage.
3. Run the authoritative test suite on **OpenJDK 8** across `runtime/Java` (full suite, zero exclusions) and affected downstream modules (`tool`, `antlr4-maven-plugin`), and verify:
   - Max compiled classfile major version `<= 52` (Java 8).
   - Zero Javadoc errors/new warnings on modified files.
   - Zero untracked scratch or `dependency-reduced-pom.xml` leftovers in `git status`.

## Success Criteria
- Post-fix shaded JAR eliminates the reported regression, scales linearly across the target depth/size matrix in both direct and `--profile` modes, and JFR confirms the root-cause hotspot is gone.
- 100% SHA-256 parse-tree bit-identity against the baseline release across all verification cases.
- Full OpenJDK 8 `runtime/Java` test suite passes with `0` failures/errors and high diff-level JaCoCo line/branch coverage.
- Clean `git status` containing only intended source and test changes; no `git commit` or `git push` without explicit user instruction.
