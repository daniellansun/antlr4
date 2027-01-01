# Learning Proposal: `code-review-3d57644b` Remediation & Windows CI Invariants

**Date:** 2027-01-01  
**Status:** Approved & Applied  
**Source Commits & CI Runs:**
- `52b62b472` — Multi-expert `/swarm` remediation of [code-review-3d57644b.md](../code-reviews/code-review-3d57644b.md) (§1–§8) with 3-JDK zero-regression verification, `40,726` downstream Groovy tests passing, and unanimous 11-domain approval.
- `bc2f29f3d` — Windows CI run `53139105350` fix: disable `URLConnection` caching (`conn.setUseCaches(false)`) in [TargetProviderDiscovery.java](../../tool/src/org/antlr/v4/codegen/TargetProviderDiscovery.java) to prevent `JarURLConnection`/`JarFileFactory` temp-JAR handle locking across JDK 8/11/17/21/25 and GraalVM 25.
- `e9c466f4f` — Windows CI run `53141214479` fix: normalize ST4 `AutoIndentWriter` CRLF (`\r\n`) to `\n` in [TestDirectLeftRecursiveRuleAnalyzer.java](../../tool/test/org/antlr/v4/analysis/TestDirectLeftRecursiveRuleAnalyzer.java) when asserting parity with deterministic `'\n'` direct rendering.

---

## 1. Reusable Engineering Invariants Codified

### A. Tool, Codegen & VFS Invariants
- **[codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md):**
  - Updated `DirectG4*`, `DirectLeftRecursiveRuleAnalyzer`, `BoundedLL2*`, `TargetProviderDiscovery`, and `StGroupDebugState` invariants (`DirectG4ElementParser` zero-lambda `ElementSyntax` singletons, exact `// $ANTLRsrc` and `\u{1..6 hex}` fail-closed parity, empty `options {}` acceptance, pre-`t1` `allowDepth0PrecedencePred` scoping, `Tool.cliMain` replacing `Throwable.getStackTrace()`).
  - Codified mandatory `conn.setUseCaches(false)` on `url.openConnection()` before `conn.getInputStream()` in `TargetProviderDiscovery.inspectServiceUrl` to prevent `JarURLConnection`/`JarFileFactory` handle retention on Windows and dynamic classloaders.
- **[tool-vfs-and-maven-plugin-invariants.md](../../.agents/rules/tool-vfs-and-maven-plugin-invariants.md):**
  - Codified the 3-JDK empirical guardrail preserving `ContentPreservingOutputWriter`'s pure-ASCII `compareAsciiChunked` fast path (`1.85×` faster, `-24.9%` alloc vs `CharsetEncoder` streaming; pre-scanning ASCII regressed `-40%..-56.5%`).

### B. Runtime Flat-Lexer, Reactive UTF-8 & Loom Concurrency Invariants
- **[runtime-flat-aot-and-cst-invariants.md](../../.agents/rules/runtime-flat-aot-and-cst-invariants.md):**
  - Codified `CodePointFrontierScanner.nextStreamToken` `(allowOffChannel || discardOffChannel)` AOT hidden-channel gating (preventing AOT `clearDFA()` hidden-token leakage caught by cross-module `TestWave3Ef9StaticDfaCodegen`).
  - Codified `CommonTokenStreamCursor.advanceNonEOF > 325 B` (`468 B` C2 `InlineSmallCode` boundary), 13-bit `complexEdge` (`0..8191` covering `MAX_FLAT_STATES = 4096`) + `finishWalkChars` (`<= 35 B`) in `FlatLexerCharChunkScanner`, `FlatCstPackedCursor.pageOrNull` (`<= 70 B`, `inline (hot)`), and `SlidingWindowTokenStream.reserveSlot` (`<= 35 B`).
- **[runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md):**
  - Codified `CharStreams.fromByteBuffer` shared OOM-atomic `CodePointUtf8ChunkDecoder.tryCopyHeapAscii` for both `UTF_8` and `US_ASCII` (preventing `-30%..-41%` throughput / `+133%` alloc regressions).
  - Codified byte-exact `utf8In.position()` / `utf8Pending` OOM failure atomicity across heap/direct buffers, `CodePointBuffer.Builder` allocate-before-`flip()` exception safety, and mixed `appendUtf8`/`append(CharBuffer)` ordering via `prepareUtf16Append`.
- **[runtime-jmm-and-concurrency-invariants.md](../../.agents/rules/runtime-jmm-and-concurrency-invariants.md):**
  - Updated Project Loom virtual-thread detection to unified lazy `RuntimeTreeSupport.isCurrentThreadVirtual()` (`<= 35 B`, `exc = 0`, explicit `Error` rethrow, `0` platform-thread classloads) and 128-byte-padded `SmallChildListWalker.VirtualWalkPoolHolder` (`SoftReference` + bootstrap `Object[]`, `clearCache` before CAS publish, strong `ref.get()` before CAS checkout).

### C. Cross-OS Test Portability & CI Triage Runbook
- **[test-portability-and-determinism-invariants.md](../../.agents/rules/test-portability-and-determinism-invariants.md):**
  - Generalized ST4 `AutoIndentWriter` CRLF normalization to all tests comparing `ST.render()` against deterministic `'\n'` emitters, with local Linux verification via `java -ea -Dline.separator=$'\r\n'`.
  - Added the Windows `JarURLConnection` temp-JAR handle-locking rule (`conn.setUseCaches(false)`, `/proc/self/fd` zero-FD verification across JDK 8/17/25, custom `URLStreamHandler` probe, and immediate `jar.delete()` assertion).
- **[diagnose-ci-test-failure/SKILL.md](../../.agents/skills/diagnose-ci-test-failure/SKILL.md):**
  - Added the Linux-side Windows failure simulation recipes (`-Dline.separator=$'\r\n'`, `/proc/self/fd` JAR handle check, CRLF `.g4` parity) and updated Step 4 sibling sweeps.
