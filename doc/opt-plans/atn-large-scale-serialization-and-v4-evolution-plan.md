# Large-Scale ATN Serialization (`> 65,533` States & `>= 65,535` Tokens), Runtime Bit-Packing Soundness & Read-Only ATN v4 Interoperability Plan (`me.sunlan/antlr4`)

- **Target Release Line:** `4.13.2.25-SNAPSHOT` (new `public`/`protected` APIs tagged `@since 4.13.2.25`, or `@since 4.13.2.26` if landing after the `4.13.2.25` release tag)
- **Authoritative Baseline Commit:** `56f9b5e28` (`opt` branch; latest Maven Central release tag `4.13.2.24`)
- **Bytecode & JDK Target:** Java 8 bytecode (`-source/-target 1.8`, classfile major `52`, `-Xlint -Xlint:-serial` clean), 100% portable across OpenJDK 8, 11, 17, 21, and 25 with `0` `--add-opens`, `0` non-GUI `invokedynamic`, and net **`-1` synthetic `$SwitchMap` class** on legacy v3 lexers with lexer actions & Cold Tool lexer builds (`0` delta on pure parsers / action-free lexers)
- **License & Clean-Room Status:** Strictly BSD-3-Clause clean-room design; `0` new external compile, runtime, or test dependencies
- **Paramount Performance Mandate:** **`0.00%` warm and cold regression** on all legacy `<= 65,535`-slot ATN v3 grammars (`100%` byte-identical wire output on every existing grammar, `+0` extra classes loaded — net **`-1`** classload on legacy v3 lexers with actions & Cold Tool lexer builds — and `0 B` JOL object growth across all runtime classes)
- **Status:** Revision 4 — Peer-Reviewed & Unanimously Approved (3/3 Independent Panel Consensus: Wire-Protocol, Compiler & Runtime Soundness `APPROVE`; Performance Engineering, Security, ABI & SonarCloud `APPROVE`; Principal Systems Architect `APPROVE`)

---

## Table of Contents

- [1. Executive Summary & Comparative Background (Non-Normative Context)](#1-executive-summary--comparative-background-non-normative-context)
- [2. Measured Baseline Anchors & Complete 16-Bit Failure Taxonomy](#2-measured-baseline-anchors--complete-16-bit-failure-taxonomy)
- [3. Modular Zero-Classload Architecture (`ATNDeserializer` & `ATNSerializer` Decomposition)](#3-modular-zero-classload-architecture-atndeserializer--atnserializer-decomposition)
- [4. Canonical Zero-`\u0000` 31-Bit Varint32 Wire Protocol (`ADDED_VARINT32_ENCODING`)](#4-canonical-zero-u0000-31-bit-varint32-wire-protocol-added_varint32_encoding)
- [5. Read-Only Upstream ATN v4 Interoperability (`ATNv4Deserializer` & `.interp` Ingestion)](#5-read-only-upstream-atn-v4-interoperability-atnv4deserializer--interp-ingestion)
- [6. Runtime & Tool `> 65,533`-State / `>= 65,535`-Token Soundness & Scaling Blueprint](#6-runtime--tool--65533-state---65535-token-soundness--scaling-blueprint)
- [7. Security Hardening for Untrusted Wire Inputs & ABI Compatibility Proof](#7-security-hardening-for-untrusted-wire-inputs--abi-compatibility-proof)
- [8. Master Proposal Matrix, Phased Execution Schedule, Behavioral Change Register & Verification Gates](#8-master-proposal-matrix-phased-execution-schedule-behavioral-change-register--verification-gates)
- [9. Explicit Rejections & Non-Goals Registry (Non-Normative Context)](#9-explicit-rejections--non-goals-registry-non-normative-context)

---

## 1. Executive Summary & Comparative Background (Non-Normative Context)

> **Clean-Room & Archival Provenance Notice:** Non-normative references to upstream `antlr/antlr4` (`4.13.2` ATN v4 wire protocol) and historical optimization plans (`doc/opt-plans/upstream-antlr4-java-gap-and-design-analysis.md` §2.3 `U22`, `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md` §7 `A7`) are confined strictly to this section (§1) and the Explicit Rejections Registry (§9). All normative specifications in §3–§8 are self-contained and authored clean-room under BSD-3-Clause directly against `me.sunlan/antlr4` `HEAD` (`56f9b5e28`) and standard Java 8 APIs.

### 1.1 Why Replacing ATN v3 With ATN v4 as Default Is Architecturally Wrong — and How to Beat Both

`me.sunlan/antlr4` currently defaults to **ATN Serialization Version 3** (`ATNDeserializer.SERIALIZED_VERSION = 3`, `SERIALIZED_UUID = ADDED_UNICODE_SMP`), whereas upstream `antlr/antlr4` (`4.10+` through `4.13.2`) replaced v3 unconditionally with **ATN Serialization Version 4** (`int[]` stream packed into UTF-16 `char[]` via `encodeIntsWith16BitWords`).

Direct architectural comparison reveals a sharp asymmetry:

1. **Where ATN v3 (`me.sunlan`) Strictly Beats Upstream ATN v4 (Must Preserve at `0.00%` Cost):**
   - **Classfile & Modified UTF-8 compactness:** By applying the `+2` modular shift (`-1 → \u0001`, `0 → \u0002`, `1..125 → \u0003..\u007F`), ATN v3 keeps both `0` and `-1` (`Token.EOF` / unset sentinel) in **1 byte** of JVM Modified UTF-8, whereas upstream ATN v4 drops the `+2` shift (`0 → 2 B` `0xC0 0x80`, `-1 → 6 B` `[0xFFFF, 0xFFFF]`), inflating generated `Java8Parser` `_serializedATN` by **`+19.4%`** in Modified UTF-8 bytes.
   - **Cold startup allocation:** `me.sunlan`'s `ATNDeserializer.deserialize(String)` performs a **single** `char[]` allocation (`data.toCharArray()`) mutated in place, whereas upstream v4 decodes `String → char[] → untrimmed int[]` (`4×` byte footprint per char during `<clinit>`).
   - **Richer static metadata:** `me.sunlan` v3 preserves `sllStates` (`DecisionState.sll`) and per-rule `leftFactored` flags (`ATNSerializer.java:237-239, 288-291, 307-309`), which upstream ATN v4 does not serialize.
   - **Strict backward compatibility:** Legacy `me.sunlan` and `com.tunnelvisionlabs:antlr4:4.9.0` (`tvl:4.9.0`) runtimes load standard v3 ATNs natively.

2. **Where Legacy ATN v3 Hits Hard 16-Bit Cliffs (Must Solve Cleanly):**
   - **Early `nedges` & `numStates` cliff (`EXCEPTION`):** `ATNSerializer.java:337, 492-499` writes `nedges` and `numStates` as unsigned 16-bit integers (`0..65,535`). On real large SQL/COBOL/generated grammars (averaging `2–3` non-stop edges per state), **`nedges >= 65,536` fails at only `~22,000–32,000` ATN states** — well before `65,536` states (`AtnStatesSizeMoreThan65535`).
   - **Silent `0xFFFF` sentinel corruption (`CORRUPTION`):** Across **9** sentinel-aliased fields (`ATNState.ruleIndex`, `ATN.ruleToTokenType[r]`, `ActionTransition.actionIndex`, and all 6 `LexerAction` arguments), legacy v3 maps `-1 ↔ 0xFFFF`. Consequently, `A : 'a' -> type(65535);` (`TokenType0xFFFF`) passes `ATNSerializer` without error and **silently deserializes as `Token.EOF` (`-1`)**!
   - **Upstream v4 interpreter interoperability gap:** Callers holding `org.antlr:4.13.2` ATN v4 `int[]` payloads or `.interp` files currently cannot ingest them into `me.sunlan`'s `ParserInterpreter`, `LexerInterpreter`, or `MSLLParserInterpreter`.

3. **Critical Corrections Uncovered by Multidisciplinary Audit, Peer Review & Systems Architecture Review:**
   Our 3-expert design panel plus 3 independent adversarial reviewers (Wire-Protocol/Soundness Referee, Performance/Security/ABI Referee, and Principal Systems Architect) uncovered **seven non-obvious defects and traps** that would have broken a naive implementation of `U22` / `A7`:
   - **Trap 1 — Earlier Roadmap `A7` 3-Word Varint32 Math Bug (1 Bit Short of `Integer.MAX_VALUE`):** `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md:861` reserved only `w0 == 0xFFFF` as a 3-word escape followed by two 15-bit words (`0x8000 | bits`), which carries only **30 bits** (`0..0x3FFFFFFF`) and cannot encode 31-bit `0x40000000..0x7FFFFFFF`! Our canonical **Scheme B-31** reserves `w0 ∈ {0xFFFE, 0xFFFF}` (bit 0 carries bit 30), covers `[-1 .. Integer.MAX_VALUE]` bijectively with zero `\u0000`, eliminates overlong 2-char codes by construction, and shrinks `32K..82K` Modified UTF-8 by `~3%`.
   - **Trap 2 — False Promotion on BMP `\uFFFE`/`\uFFFF` & `maxTokenType == 0xFFFF`:** Earlier `U22` prose suggested promoting on "any value `>= 65,534`". Live verification proved that would falsely promote ordinary small BMP lexers containing `~'\n'` (`IntervalSet` `11..65535`), literal `'\uFFFE'`/`'\uFFFF'` transitions, and existing unit tests (`TestATNDeserializerAndLegacyUuids.java:194`, `TestAtnDeepBranchProbes.java:237, 261`). Our exact necessary-and-sufficient predicate promotes **only** when a sentinel-aliased field is `>= 0xFFFF` (`-1` stays legacy v3!) or a non-sentinel 16-bit slot is `> 0xFFFF`.
   - **Trap 3 — Legacy v3 `ActionTransition.actionIndex == -1` Round-Trip Idempotency Trap:** `ParserATNFactory.java:465` sets `actionIndex = -1` on every parser `{...}` action; `ATNSerializer.java:397-399` writes `0xFFFF`, yet `ATNDeserializer.java:432, 915` **never converted `0xFFFF` back to `-1`**! Without fixing legacy v3 decode of `Transition.ACTION` (`arg2 == 0xFFFF → -1` before calling `edgeFactory`), the second serialization in `TestATNDeserialization.checkDeserializationIsStable` would see `actionIndex == 65535` and spuriously promote an ordinary grammar to `ADDED_VARINT32_ENCODING`!
   - **Trap 4 — Live Runtime `ATN.ll1Overflow`, `ensureLl1Dense` & `ConcurrentIntIntMapView` Aliasing/Overflow Above `65,535` (`CORRUPTION`):** `ATN.java:732`, `ATNLl1TableSupport.java:224,279,289`, `ATNStaticSummary.java:741`, and `ConcurrentIntIntMapView.java:412` pack `(decision << 16) + token` into an `Integer` key (silently aliasing `(d, 65536 + t)` onto `(d + 1, t)`), while `ATNLl1TableSupport.ensureLl1Dense:293-298` overflows `Integer.MAX_VALUE + 1` to `stride = 1`! Migrating internal `ll1Overflow` to `ConcurrentHashMap<Long, Integer>`, fixing `ensureLl1Dense` with `long strideL`, and harmonizing all 10 `ConcurrentIntIntMapView` call sites closes every vector at `0.00%` hot-path cost.
   - **Trap 5 — `StaticLL1Analyzer` Unbounded OOM, TOCTOU, Lock-Contention & `maxTokenType == Integer.MAX_VALUE` Loops:** `ATNDeserializationOptimizer.freezeAndFinalize` (`:149`) eagerly builds `ATNStaticSummary` (allocating up to **`4 × long[nRules][words]`** including `firstUnder` at `StaticLL1Analyzer.java:431` plus lazy `long[nStates * words]`) with no cap, while `PredicateRuntimeSymbolResolver.java:55-61` and `StructuralTokens.java:82-95` loop/allocate up to `maxTokenType` (infinite loop / multi-GiB OOM at `Integer.MAX_VALUE`). Enforcing DoS-safe budgets (`4 MiB`/rule-table, `16 MiB` `stateNextBits`, `24 MiB` combined) + lock-free TOCTOU-checked `StaticLL1Analyzer.isWithinBudget(atn)` before `synchronized (atn.ll1Lock)` + vocabulary-clamped token loops eliminates all DoS and contention hazards at `0.00%` hot-path cost.
   - **Trap 6 — Modularity Ceiling, Cohesion & `JVMS §4.10.1.2` Classload Isolation:** `ATNDeserializer.java` is `989` LOC (`10` LOC below `< 1,000`), and dumping all cold fallbacks onto `ATNDeserializationOptimizer` (`641` LOC) would push it near `~945` LOC while fusing 6 concerns. Splitting active post-wire routines into `ATNDeserializationOptimizer` (`~750` LOC) and isolating the 3 cold-only routines (`generateRuleBypassTransitions`, `resolveLegacyLexerActions`, and step-budget-exceeded reverse-`EPSILON` BFS) into package-private **`ATNDeserializationColdSupport`** (`~215` LOC) alongside `ATNVarint32Deserializer`, `ATNVarint32Serializer`, and `ATNv4Deserializer` keeps every file `<= 855` LOC, loads **`+0` cold classes** on default legacy v3, and eliminates both synthetic `$SwitchMap` classes (`ATNDeserializer$3`, `ATNSerializer$3`) for a **net `-1` classload** on legacy v3 lexers with actions & Cold Tool lexer builds.
   - **Trap 7 — Safe Ship Order & Forward-Extensible Protocol Dispatch:** Landing runtime soundness (`Phase 2`: `L5`–`L9`) **strictly before** widening the wire protocol (`Phase 3`: `L3`–`L4`) ensures zero intermediate OOM or aliasing window if phases ship or revert independently. In `ATNDeserializer.deserializeMutating`, validating `SUPPORTED_UUIDS.contains(uuid)` first and dispatching via `isFeatureSupported(ADDED_VARINT32_ENCODING, uuid)` (passing `uuid` forward) guarantees any future v3 UUID added after `ADDED_VARINT32_ENCODING` evolves cleanly without misrouting into 16-bit v3.

---

## 2. Measured Baseline Anchors & Complete 16-Bit Failure Taxonomy

### 2.1 Live `HEAD` (`56f9b5e28`) Baseline Measurements

All file sizes, bytecode counts, and runtime invariants below were measured directly on `HEAD` `56f9b5e28` (`4.13.2.25-SNAPSHOT`, `git describe --tags --abbrev=0` = `4.13.2.24`):

| File (`runtime/Java/src/...` or `tool/src/...`) | Current LOC | Headroom to `1,000` | Planned Post-Change LOC | Notes |
| :--- | :---: | :---: | :---: | :--- |
| `runtime/.../atn/ATNDeserializer.java` | **`989`** | `10` | **`~855`** (`-134` net) | Shared wiring + `markPrecedenceDecisions` body moved to `ATNDeserializationOptimizer`; `ATNDeserializer$3` (`$SwitchMap`, `1,059 B`) eliminated; exposes shared package-private `require*`/`resolve*`/`isVarint32Uuid`/`MAX_ARRAY_SIZE`. |
| `runtime/.../atn/ATNDeserializationOptimizer.java` | **`641`** | `358` | **`~750`** (`+109`) | Already unconditionally loaded on every `deserialize()` (`:617-618`). Cohesive active post-wire pipeline (`wireRuleStopStates`, `resolveDeferredStateLinks`, `wirePostEdgeGraph`, `registerDecisionState`, `markPrecedenceDecisions`, `optimize`, step-budgeted `identifyTailCalls`, `freezeAndFinalize` with 24-bit `alt` check); cold bypass/legacy/BFS delegated to `ATNDeserializationColdSupport`. |
| *New* `ATNDeserializationColdSupport.java` | — | — | **`~215`** | Package-private, cold-only (`+0` default legacy v3 classloads): `generateRuleBypassTransitions`, `resolveLegacyLexerActions`, and step-budget-exceeded $O(V + E)$ reverse-`EPSILON` BFS. |
| `runtime/.../atn/ATNSerializer.java` | **`820`** | `179` | **`~855`** (`+35`) | Adds $O(1)$ entry pre-check, mid-pass abort, single-pass promotion flag, non-mutating header-only `decode()` dispatch, and `serializeLexerActions` helper; shares package-private zero-field-growth `SetIndexTable(boolean)` (`smpSets == null` unified mode, `+0 B` JOL), `serializeUUID`/`serializeLong`, and decode helpers; eliminates `ATNSerializer$3` (`$SwitchMap`, `1,053 B`). |
| `runtime/.../atn/ATN.java` | **`989`** | `10` | **`989`** (`+0` net) | In-place type swap `ConcurrentHashMap<Long, Integer> ll1Overflow` (`:251, 728`) + `packLl1Key` call (`:732`) (`+0` LOC). |
| `runtime/.../atn/ATNStaticSummary.java` | **`989`** | `10` | **`989`** (`+0` net) | In-place parameter & lookup swap in `mergeLl1TemplateCopy` (`:727, 741`) (`+0` LOC). |
| `runtime/.../atn/StaticLL1Analyzer.java` | **`883`** | `116` | **`~920`** (`+37`) | Adds lock-free `isWithinBudget(ATN)` + `isWithinBudgetCounts(int, int, int)` TOCTOU re-check, `MAX_STATIC_SUMMARY_TOKEN_TYPE`, `4 MiB`/rule-table, `16 MiB` `stateNextBits`, and `24 MiB` combined budget guards. |
| `runtime/.../atn/ATNLl1TableSupport.java` | **`421`** | `578` | **`~440`** (`+19`) | Adds `packLl1Key(int, int)`, updates all `ll1Overflow` sites (`:223,224,274,279,284,289,306`), adds lock-free `isWithinBudget` check before `synchronized (atn.ll1Lock)` at `:253`, and fixes `ensureLl1Dense:293-298` `long strideL` overflow. |
| `runtime/.../atn/ConcurrentIntIntMapView.java` | **`626`** | `373` | **`~660`** (`+34`) | Translates all 5 keyed sites via `toOverflowKey(int)`, updates all 10 `ll1Overflow` sites, and applies consistent 16+16 legacy filtering across `snapshotEntries`, `size`, `isEmpty`, and `containsValue`. |
| `runtime/.../atn/ConcurrentContextInterner.java` | **`685`** | `314` | **`~698`** (`+13`) | Adds `private void initEmptyChildrenUnpublished(int)` called exclusively by `initForATN` before volatile publication. |
| `runtime/.../misc/Utils.java` | **`508`** | `491` | **`~532`** (`+24`) | Pre-sized `String[]` fast path in `Utils.join(T[], String)` using `MAX_ARRAY_SIZE` + 1-element zero-`StringBuilder` fast path. |
| `runtime/.../misc/InterpreterDataReader.java` | **`180`** | `819` | **`~198`** (`+18`) | Optional v4 `.interp` detection (`"4".equals(elements[0].trim())`) → `deserialize(int[])`, plus updated `@throws` Javadoc at `:83`. |
| `runtime/.../ParserInterpreter.java` | **`957`** | `42` | **`957`** (`+0`) | Constant `65535 → Integer.MAX_VALUE` at `:380, :765`. |
| `runtime/.../msll/MSLLParserInterpreter.java` | **`757`** | `242` | **`757`** (`+0`) | Constant `65535 → Integer.MAX_VALUE` at `:193`. |
| `runtime/.../msll/MsllEventArena.java` | **`332`** | `667` | **`~336`** (`+4`) | 28-bit payload bounds check in `appendTreeEvent:97`. |
| `runtime/.../atn/LexerKeywordTable.java` | **`487`** | `512` | **`~492`** (`+5`) | Cold ctor `Short.MAX_VALUE` bounds check before narrowing cast at `:103`. |
| `runtime/.../atn/LexerPredEdgeTable.java` | **`700`** | `299` | **`~706`** (`+6`) | Optional dense-state cap at `:609-614` mirroring `LexerMintermEdgeCache`. |
| `runtime/.../atn/PredicateRuntimeSymbolResolver.java` | **`201`** | `798` | **`~205`** (`+4`) | Null-safe clamp of `maxType` to `Vocabulary.getMaxTokenType()` (cap `1 << 20`, no `Integer.MAX_VALUE` infinite loop) at `:53-61`. |
| `runtime/.../StructuralTokens.java` | **`183`** | `816` | **`~188`** (`+5`) | Clamp `maxTok` inside `fromVocabulary` to `Vocabulary.getMaxTokenType()` & `0xFFFF` (no `Integer.MAX_VALUE + 1` overflow / OOM) at `:82-95`. |
| `tool/.../codegen/model/SerializedATN.java` | **`119`** | `880` | **`119`** (`0` edits) | Already segments any `0x0001..0xFFFF` stream into exact `<= 65,535`-byte Modified UTF-8 chunks! |
| `tool/.../codegen/DirectJavaMetadataEmitter.java` | **`494`** | `505` | **`494`** (`0` edits) | Already emits multi-segment `_serializedATNSegmentN` + `Utils.join(...)` (including `<P>DFA` under `-split-parser`)! |
| `tool/.../templates/codegen/Java/Java.stg` & `JavaSplitParser.stg` | **`1,054`** / **`89`** | — | **`1,054`** / **`89`** (`0` edits) | Live-verified `0` edits required across all templates, `ATNSerializationCache`, `InterpreterDataGenerator`, `StaticDfaCodeGenSupport`, and `Antlr4Mojo`. |
| *New* `ATNVarint32Deserializer.java` | — | — | **`~220`** | Package-private, section-decomposed (`S3776 <= 15`), reuses shared `ATNDeserializer`/`ATNDeserializationOptimizer` helpers; cold-loaded only on `ADDED_VARINT32_ENCODING`+. |
| *New* `ATNVarint32Serializer.java` | — | — | **`~235`** | Package-private, section-decomposed (`S3776 <= 15`), reuses shared `ATNSerializer.SetIndexTable` & decode helpers; cold-loaded only on overflow serialize/decode. |
| *New* `ATNv4Deserializer.java` | — | — | **`~210`** | Package-private, section-decomposed (`S3776 <= 15`), reuses shared `ATNDeserializer`/`ATNDeserializationOptimizer` helpers; cold-loaded only on `deserialize(int[])` or 16-bit helpers. |

### 2.2 Complete 16-Bit & Fixed-Width Failure Taxonomy Across `runtime/Java/src/` and `tool/src/`

An exhaustive scan of all 310 files in `runtime/Java/src/` and all compiler/automata/analysis/codegen files in `tool/src/` classifies every single component under three stress regimes: (A) `ATNState.stateNumber > 65,533` (`70,000–200,000+` states), (B) `Token.getType() >= 65,535`, and (C) `ruleIndex`/`decision`/`mode`/`channel`/`actionIndex`/`nedges`/`nsets` `>= 65,535`:

| Class | Component & Exact `file:line` | Current Behavior | Threshold | Remediation |
| :---: | :--- | :--- | :--- | :--- |
| **`CORRUPTION`** | `ATNSerializer.java:248-253, 311-316, 396-399, 436-479` & `ATNDeserializer.java:282-285, 356-359, 432, 546-555, 915` | 9 sentinel-aliased fields collide `0xFFFF` with `-1` (`Token.EOF` / unset); `ActionTransition.actionIndex == -1` round-trips as `65535`. | Exact value `== 65,535` (or `-1` on `ActionTransition`) | **`L2` + `L3` + `L4`** (auto-promote `>= 0xFFFF` to varint32; decode legacy v3 `ActionTransition` `0xFFFF → -1`). |
| **`CORRUPTION`** | `ATN.java:251,713-735`, `ATNLl1TableSupport.java:223-224,274-306`, `ATNStaticSummary.java:727,741`, `ConcurrentIntIntMapView.java:64,81,99,118,144,199,224,238,290,412,416` | `ll1Overflow` and `ConcurrentIntIntMapView` pack `(decision << 16) + token` into 32-bit `Integer` (silently aliasing `(d, 65536 + t)` with `(d + 1, t)`); `ensureLl1Dense:293-298` overflows `Integer.MAX_VALUE + 1` to `stride = 1`! | `token >= 65,536`, `decision >= 65,536`, or `maxTokenType == Integer.MAX_VALUE` | **`L5`** (64-bit `ConcurrentHashMap<Long, Integer>` key + harmonized `ConcurrentIntIntMapView` + `long strideL` in `ensureLl1Dense`; `0.00%` hot cost). |
| **`EXCEPTION`** | `ATNSerializer.java:212, 222, 300, 321, 337, 377-386, 406, 422, 431, 490-502, 513-524` | Throws `UnsupportedOperationException` when any 16-bit slot `> 65,535`. **`nedges` triggers first at `~22,000–32,000` states!** | Any non-sentinel slot `>= 65,536` | **`L3` + `L4`** (automatic `ADDED_VARINT32_ENCODING` promotion). |
| **`OOM` / `EXCEPTION`** | `StaticLL1Analyzer.java:60-61, 126-131, 257, 431`, `ATNStaticSummary.java:463-470,511,523,542,556,579`, `ATNLl1TableSupport.java:250-266` | Unbounded `4 × new long[nRules][words]` and `new long[nStates * words]` eagerly invoked during `freezeAndFinalize`; `maxTok + 1` or `nStates * words` overflows `int` (`NegativeArraySizeException` / multi-GiB OOM). | Crafted `maxTokenType = Integer.MAX_VALUE` or `100k+` states × `65k` tokens | **`L6`** (DoS-safe `4 MiB` / `16 MiB` / `24 MiB` combined caps + lock-free TOCTOU-checked `isWithinBudget(ATN)` before `synchronized (atn.ll1Lock)`). |
| **`INFINITE LOOP` / `OOM`** | `PredicateRuntimeSymbolResolver.java:55-61`, `StructuralTokens.java:82-95` | `for (int i = 1; i <= maxType; i++)` loops infinitely at `Integer.MAX_VALUE`; `new int[maxTok + 1]` throws `NegativeArraySizeException` / multi-GiB OOM. | `atn.maxTokenType == Integer.MAX_VALUE` (or multi-million synthetic `maxTokenType`) | **`L9`** (clamp against `Vocabulary.getMaxTokenType()` and safe cap; `0.00%` hot-path cost). |
| **`CORRUPTION`** | `ParserInterpreter.java:380, 765` & `MSLLParserInterpreter.java:193` | Fallback `maxSym = 65535` when `atn.maxTokenType <= 0` causes `NOT_SET`/`RANGE`/`WILDCARD` to reject tokens `> 65,535`. | Synthetic ATN (`maxTokenType <= 0`) + `tokenType > 65,535` | **`L9`** (`65535 → Integer.MAX_VALUE`). |
| **`CORRUPTION`** | `ATNConfig.java:85,107,197`, `ATNConfigSet.java:814-817`, `ClosureVisitedSet.java:56-62` | 24-bit `alt` field (`0..16,777,215`) silently corrupts `outerContextDepth` without `-ea` (`AssertionError` with `-ea`). | `alt >= 16,777,216` (`2^24`) | **`L9`** (cold `verifyATN` + `freezeAndFinalize` check `<= 0xFFFFFF`). |
| **`CORRUPTION`** | `MsllEventArena.java:97, 255-256` | 28-bit `payload` field silently wraps `ruleIndex` or token `stepIdx`. | `>= 268,435,456` (`2^28`) | **`L9`** (cold interpreter bounds check in `appendTreeEvent`). |
| **`LATENT`** | `LexerKeywordTable.java:47, 70, 103` | `short[] types` silently truncates `> 32,767` at `:103` if constructed directly outside `LexerKeywordAnalyzer` (which already caps `1..1022`). | Direct ctor `tokenType > 32,767` | **`L9`** (cold ctor bounds check `0..Short.MAX_VALUE`). |
| **`PERF CLIFF`** | `ConcurrentContextInterner.java:111-205` (`initForATN` → `hintMaxState`) | On brand-new unpublished interner (`100k` states), allocates transient `copied[131,072]` (`512 KiB–1 MiB`) and executes `262,144` `lazySet`/`set` fences (`~1.3–2.0 ms`). | Any fresh `ATN` (amplified at `>= 65,536` states) | **`L7`** (`private initEmptyChildrenUnpublished(int)` before volatile publish). |
| **`PERF CLIFF`** | `Utils.java:49-51, 62-71` (`Utils.join(T[], String)`) | Unsized `new StringBuilder()` (`cap = 16`) triggers `~16` array doublings (`~4 MiB` garbage) joining `23` `_serializedATNSegmentN` strings in `<clinit>`. | Multi-segment `_serializedATN` (`>= 2` segments) | **`L8`** (exact pre-sized `String[]` fast path bounded by `MAX_ARRAY_SIZE` + 1-element fast path). |
| **`SAFE`** | `TokenList` (`<= 65533`), `FlatParserDfaBuilder` (`<= 65533`), `StaticParserDfaBuilder` (`<= 4094`), `FlatLexerTableBuilder` / `StaticLexerDfaBuilder` (`<= 4096` states, `<= 1022` compact type), `LexerModeMinterms` (`<= 65535`), `LexerMintermEdgeCache` (`< 1024` dense + sparse map), `FixedLiteralAnalyzer` (`<= 65535`), `ATN.Ll1Table` (`<= 4 MiB`), `ATN.PrecedenceTable` (`<= 4096`), `FlatCstEligibilityAnalyzer` (`<= 65535` rules), `ConcurrentContextInterner` (`MAX_EMPTY_CHILDREN_CACHE = 65536` + shard spill), `ArrayEdgeMap` (`long` span) | All verified graceful fallbacks — **zero silent corruption, zero `OOM`, zero changes needed**. | — | Verified Safe (covered by §8 regression suite). |
| **`32-BIT CLEAN`** | `PredictionContext` family, `ATNConfigSet` (`stateNumber`), `ClosureVisitedSet` (`stateNumber`), `EpsilonClosure`, `ReachComputation`, `ParserATNSimulator` (outside `ll1Overflow`), `LexerATNSimulator`, `ShadowFullDFA`, `ContextFollowAnalyzer`, `PredicateCseSupport`, `LexerPredEdgeTable` (48-bit state key; optional dense-array cap in `L9`), `DFA`, `CommonToken`, `CommonTokenStream`, `tool/src/.../{automata,analysis,codegen}/*`, `antlr4-maven-plugin` | Verified 100% 32-bit clean on state numbers, token types, rule indices, decisions, modes, channels, and edge counts. | — | Verified Clean. |

---

## 3. Modular Zero-Classload Architecture (`ATNDeserializer` & `ATNSerializer` Decomposition)

### 3.1 Modularity Ceiling, Cohesion & Collaborator Extraction (`L1`)

Because `ATNDeserializer.java` stands at **`989` LOC** (`10` LOC under the hard `< 1,000`-LOC ceiling) and `ATNDeserializationOptimizer.java` stands at **`641` LOC**, cramming both active post-wire routines and cold-only fallbacks into `ATNDeserializationOptimizer` would bloat it to `~945` LOC while fusing 6 unrelated concerns. Instead, we partition cleanly along the **live-vs-cold classloading boundary**, maintaining **`+0` extra classloads on default legacy v3** while giving every class **`>= 145` LOC of headroom**:

1. **Active Post-Wire Pipeline in Already-Loaded `ATNDeserializationOptimizer.java` (`641 → ~750` LOC, `+0` classloads):**
   `ATNDeserializationOptimizer` is already unconditionally loaded on every `ATNDeserializer.deserialize()` (`ATNDeserializer.java:617-618`). It owns the cohesive active post-deserialization pipeline shared across legacy v3, varint32 v3, and ATN v4:
   - `static void resolveDeferredStateLinks(ATN, List<Tuple2<LoopEndState, Integer>>, List<Tuple2<BlockStartState, Integer>>)` — shared link resolver enforcing `PlusLoopbackState || StarLoopbackState` and `BlockEndState`.
   - `static void wireRuleStopStates(ATN atn)` — moved from `ATNDeserializer.java:375-387` (`-13` LOC), hardened against null `ruleToStartState[r]` and duplicate `RuleStopState` per rule.
   - `static void wirePostEdgeGraph(ATN atn)` — moved from `ATNDeserializer.java:440-516` (`-77` LOC): derived `RuleStopState` return transitions (deduplicated via `OpenLongHashSet` with 64-bit collision-free key `(((long) targetRuleIndex) << 33) | (((long) followStateNumber & 0xFFFFFFFFL) << 1) | flag`, already 31-bit clean!), `BlockStartState.endState.startState` 1:1 bijection wiring, and `PlusLoopbackState` / `StarLoopbackState` back-linking.
   - `static void registerDecisionState(ATN atn, int stateNumber, int decisionIndex)` — shared decision registration rejecting duplicate `decState.decision != -1`.
   - `static void markPrecedenceDecisions(ATN atn)` — body moved from `ATNDeserializer.java:694-753` (`-58` LOC), hardened against quadratic `BitSet` amplification (§7.1). Keep `protected void markPrecedenceDecisions(@NotNull ATN atn)` on `ATNDeserializer` as a 1-line delegator (`ATNDeserializationOptimizer.markPrecedenceDecisions(atn);`) so subclass overrides and reflective callers (`TestAtnDeepBranchProbes.java:379`) remain 100% ABI-identical.
   - Keep `optimize(ATN)`, step-budgeted `identifyTailCalls(ATN)` (preserving reflective `TailCallScratch` and `testTailCallDfs` verified by `TestATNSerializationAndOptimizer.java:422-443`!), `freezeAndFinalize(ATN)` (with 24-bit `alt` guard), and a 1-line package-private delegator `static void generateRuleBypassTransitions(@NotNull ATN atn)` preserving `TestATNSerializationAndOptimizer.java:220, 239`.
   - **Retain `protected void verifyATN(ATN atn)` (`:761-821`) on `ATNDeserializer`** because it calls overridable `protected checkCondition(boolean)` `16` times (plus `1` direct `throw new IllegalStateException()` at `:788`); `ATNDeserializer.java` drops from **`989 → ~855` LOC** (`145` LOC headroom).
   - **Add package-private instance method `ATN finalizeDeserializedATN(ATN atn)`** (`~30` LOC, extracted from `:588-620`) on `ATNDeserializer`. All three decoders (legacy v3, `ATNVarint32Deserializer`, `ATNv4Deserializer`) terminate by calling `owner.finalizeDeserializedATN(atn)`.

2. **Isolate Cold-Only Deserialization Support Into Package-Private `ATNDeserializationColdSupport.java` (`~215` LOC, `+0` default legacy v3 classloads):**
   Three routines are **never executed on default legacy v3 `ATNDeserializer.deserialize()`**:
   - `static void generateRuleBypassTransitions(ATN atn)` (`~95` LOC hardened; default `generateRuleBypassTransitions == false` at `ATNDeserializationOptions.java:36`).
   - `static void resolveLegacyLexerActions(ATN atn)` (`~28` LOC; 2013 `BASE_SERIALIZED_UUID` only).
   - `static void identifyTailCallsReverseBfs(ATN atn)` (`~85` LOC; triggered **only** when `identifyTailCalls`'s cumulative bounded DFS steps exceed `stepBudget = Math.max(256, stateCount * 2)` — never on real grammars!).

3. **Centralized Zero-Classload Shared Primitives (Preventing Copy-Paste Drift Across 3 Deserializers & 2 Serializers):**
   Expose 6 already-loaded helpers as package-private (`+0` extra classloads, zero duplicated probing/bounds/formatting logic):
   - On `ATNDeserializer`: `static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;`, `static boolean isVarint32Uuid(UUID uuid)` (`int idx = SUPPORTED_UUIDS.indexOf(uuid); return idx >= 0 && idx >= SUPPORTED_UUIDS.indexOf(ADDED_VARINT32_ENCODING);`), `requireCountRemaining(...)`, `requireStateAllowNull`, `requireState`, `requireStateOfType` (`:630-653`), plus `resolveGrammarType(int)` and `resolveLexerActionType(int)` backed by cached `ATN_TYPES`/`LEXER_ACTION_TYPES` (also eliminating `ATNSerializer.java:673`'s per-iteration `LexerActionType.values()` array allocation!).
   - On `ATNDeserializationOptimizer`: `resolveDeferredStateLinks(...)` and `registerDecisionState(...)`.
   - On `ATNSerializer`: make `SetIndexTable` (`:58-150`, `93` LOC) package-private with constructor `SetIndexTable(boolean splitBmpSmp)` initializing `this.smpSets = splitBmpSmp ? new ArrayList<>() : null;` (**zero new fields — true `+0 B` JOL in both COOPS `40 B` and Non-COOPS `64 B`**, plus `-1` wasted `ArrayList` allocation in unified mode!), branching `if (smpSets == null || (!set.isNil() && set.getMaxElement() <= Character.MAX_VALUE))` in `add(IntervalSet)` so **all** unified-mode sets (including `set.isNil()` and SMP `> 0xFFFF`) append into `bmpSets` and return non-negative `encoded = bmpSets.size() >= 0` directly usable as `arg1` in `ATNVarint32Serializer` (eliminating `~90` LOC of duplicated hash-table code); make `serializeUUID`/`serializeLong` package-private `static`; and share `decode` state/edge/set formatting + `serializationNames` bounds helpers between `ATNSerializer.decode` and `ATNVarint32Serializer.decode`.

4. **Eliminate Synthetic `$SwitchMap` Classes (`ATNDeserializer$3` & `ATNSerializer$3`) — Net `-1` Classload on Lexers With Actions:**
   - Live bytecode inspection on `HEAD` shows `ATNDeserializer$3.class` (`1,059 B`, from `switch (type)` at `ATNDeserializer.java:959`) and `ATNSerializer$3.class` (`1,053 B`, from `switch (action.getActionType())` at `ATNSerializer.java:434`) exist solely to dispatch the 8-constant `LexerActionType` enum.
   - Replace both switches with `if / else if` identity comparisons (`type == LexerActionType.CHANNEL`, etc.) — extracting `ATNSerializer.serializeLexerActions(...)` as a dedicated helper to keep cognitive complexity low — preceded by `Objects.requireNonNull(type, "type")` in `lexerActionFactory` and `LexerActionType actionType = action.getActionType(); data.add(actionType.ordinal());` in `ATNSerializer` (preserving exact `NullPointerException` semantics verified by `TestATNSerializationAndOptimizer.java:178-183`).
   - Result: **zero `$SwitchMap` classes** generated in either class — **net `-1` class loaded** during legacy v3 lexer deserialization when lexer actions exist and during Cold Tool lexer compilation with lexer actions (`0` classload delta on pure parser ATNs and action-free lexers, which never loaded `$3` at baseline).

5. **Zero-Allocation UUID Initialization in `ATNDeserializer.<clinit>`:**
   - Replace `UUID.fromString(...)` (`ATNDeserializer.java:71-73`, which invokes regex `String.split("-")` + 5× `Long.decode` on JDK 8, allocating `~100` temporary objects in `<clinit>`) with literal `new UUID(msb, lsb)` constructors (`4` objects total, pre-sized `new ArrayList<>(4)`), verified bit-equal against `UUID.fromString(...)` in unit tests.

### 3.2 `JVMS §4.10.1.2` Proof of Zero Extra Classloads on Legacy ATN v3

Under `JVMS §4.10.1.2`, the bytecode verifier loads a referenced class during verification of `ATNDeserializer`, `ATNDeserializationOptimizer`, or `ATNSerializer` **only** if it participates in an assignability (`isAssignable`) check (subtype return/parameter/field/local/stack-merge or exception `catch` type). Under `JVMS §5.4.3.3`, a `CONSTANT_Methodref` targeted by `invokestatic` is resolved **lazily upon first execution** when its descriptor mentions only already-loaded types.

Therefore, all four new cold package-private collaborators expose **exclusively `static` entry points whose parameter and return types are already-loaded classes**:

```java
// Cold collaborator 1 — loaded ONLY on rule-bypass, 2013 BASE_SERIALIZED_UUID, or extreme DFS step-budget overflow
final class ATNDeserializationColdSupport {
    static void generateRuleBypassTransitions(ATN atn) { ... }
    static void resolveLegacyLexerActions(ATN atn) { ... }
    static void identifyTailCallsReverseBfs(ATN atn) { ... }
}

// Cold collaborator 2 — loaded ONLY when isFeatureSupported(ADDED_VARINT32_ENCODING, uuid) is true
final class ATNVarint32Deserializer {
    static ATN deserialize(ATNDeserializer owner, char[] data, UUID uuid) { ... }
}

// Cold collaborator 3 — loaded ONLY when ATNSerializer auto-promotes or decodes ADDED_VARINT32_ENCODING+
final class ATNVarint32Serializer {
    static IntegerList serialize(ATN atn, List<String> ruleNames) { ... }
    static String decode(ATNSerializer owner, char[] data, UUID uuid) { ... }
}

// Cold collaborator 4 — loaded ONLY when caller invokes deserialize(int[]) or 16-bit word helpers
final class ATNv4Deserializer {
    static ATN deserialize(ATNDeserializer owner, int[] data) { ... }
    static int[] decodeIntsEncodedAs16BitWords(char[] data16, boolean trimToSize) { ... }
    static IntegerList encodeIntsWith16BitWords(IntegerList data) { ... }
}
```

**Verification invariant:** Inside `ATNDeserializer`, `ATNDeserializationOptimizer`, and `ATNSerializer`, there are **zero** fields, local variables, `new` instructions, `instanceof`/casts, or `catch` clauses mentioning any of the 4 cold collaborators. Consequently, running `ATNDeserializer.deserialize(String)` or `ATNSerializer.serialize()` on any default legacy `<= 65,535`-slot grammar **never loads any of the 4 classes** (enforced by an automated `-verbose:class` child-JVM gate on OpenJDK 8, 17, and 25 in §8.4).

### 3.3 Bytecode Budgets & SonarCloud Structural Hygiene (`S3776 <= 15`)

- **HotSpot C2 bytecode budgets:** All hot/leaf methods on `ATNDeserializer` remain strictly `<= 35 B` (`MaxInlineSize`): `ATNDeserializer()` (`8 B`), `ATNDeserializer(opts)` (`18 B`), `isFeatureSupported` (`35 B`), `deserialize(String)` (`9 B`), `deserialize(char[])` (`12 B`), new `deserialize(int[])` (`~14 B`: `Objects.requireNonNull` + `invokestatic`), `checkCondition` (`7 B` / `14 B`), `toInt` (`2 B`), `toInt32` (`13 B`), `toLong` (`25 B`), `toUUID` (`26 B`), `getUnicodeDeserializer` (`17 B`). `deserializeMutating` shrinks from `2,833 B` to `~1,600 B`, and `finalizeDeserializedATN` is `~160 B <= 325 B` (`FreqInlineSize`).
- **Zero `invokedynamic` / zero `$SwitchMap`:** Zero `CONSTANT_InvokeDynamic` entries and zero synthetic `$SwitchMap` classes across `ATNDeserializer`, `ATNSerializer`, `ATNDeserializationOptimizer`, and all 4 new collaborators.
- **SonarCloud method decomposition (`java:S3776 <= 15`, `java:S107 <= 7` params, zero `java:S2178`):** Every new collaborator and refactored section MUST be decomposed into focused section-level private helpers (never a single monolithic 200-line method):
  - `ATNVarint32Deserializer`: `readStates`, `readFlagList`, `readRules`, `readModes`, `readSets`, `readEdges`, `readDecisions`, `readLexerActions`, `readSignedVarint32`, `readNonNegativeVarint32`.
  - `ATNVarint32Serializer`: `writeStates`, `writeFlagList`, `writeRules`, `writeModes`, `writeSets`, `writeEdges`, `writeDecisions`, `writeLexerActions`, `writeSignedVarint32`, `writeNonNegativeVarint32`, plus section helpers for `decode(...)`.
  - `ATNv4Deserializer`: `readStates`, `readRules`, `readModes`, `readSets`, `readEdges`, `readDecisions`, `readLexerActions`, `decodeIntsEncodedAs16BitWords`, `encodeIntsWith16BitWords`.
  - `ATNDeserializationColdSupport`: `generateRuleBypassTransitions`, `findPrecedenceBypassEndState`, `resolveLegacyLexerActions`, `identifyTailCallsReverseBfs`, `buildReverseEpsilonTailCache`.
  - `ATNSerializer`: extract `serializeLexerActions(...)` so replacing `switch (actionType)` with `if / else if` keeps every method strictly under cognitive complexity `15`.

---

## 4. Canonical Zero-`\u0000` 31-Bit Varint32 Wire Protocol (`ADDED_VARINT32_ENCODING`)

### 4.1 Feature UUID & Zero-`\u0000` Header Invariant

Define package-private `static final UUID ADDED_VARINT32_ENCODING` on `ATNDeserializer`, appended at index `3` of `SUPPORTED_UUIDS` (while keeping `public static final UUID SERIALIZED_UUID = ADDED_UNICODE_SMP` unchanged for 100% legacy ABI parity):

- **Value:** `E1B74A2C-9D38-4F61-8A54-7C2E91D03B65` (RFC 4122 Version 4, Variant 1)
  - `MSB = 0xE1B74A2C9D384F61L` → little-endian 16-bit halfwords: `0x4F61`, `0x9D38`, `0x4A2C`, `0xE1B7`
  - `LSB = 0x8A547C2E91D03B65L` → little-endian 16-bit halfwords: `0x3B65`, `0x91D0`, `0x7C2E`, `0x8A54`
- **UUID Halfword Constraint:** Because `data[1..8]` is shifted by `+2 (mod 65536)` to match the legacy v3 header, **none** of the 8 16-bit halfwords may equal `0xFFFE` (which would shift to `\u0000`). After `+2`, the wire header halfwords are `0x3B67, 0x91D2, 0x7C30, 0x8A56, 0x4F63, 0x9D3A, 0x4A2E, 0xE1B9` — **strictly zero `\u0000` in the entire stream including the header**.
- **`isFeatureSupported` Ordering:** Appending `ADDED_VARINT32_ENCODING` after `ADDED_UNICODE_SMP` ensures:
  - `isFeatureSupported(BASE_SERIALIZED_UUID | ADDED_LEXER_ACTIONS | ADDED_UNICODE_SMP, ADDED_VARINT32_ENCODING) == true`
  - `isFeatureSupported(ADDED_VARINT32_ENCODING, ADDED_UNICODE_SMP) == false`
  - All existing `TestATNDeserializerAndLegacyUuids.java:131-145` assertions remain 100% intact.

### 4.2 Forward-Extensible Header-Only Shift & Strict Exception-Order Preservation in `ATNDeserializer`

In `ATNDeserializer.deserializeMutating(char[] data)` (`ATNDeserializer.java:212-250`), replace the eager full-array `-2` loop with a surgical header-only shift that preserves both the exact historical exception hierarchy **and** ANTLR 4's ordered `SUPPORTED_UUIDS` / `isFeatureSupported` evolution ladder:

```java
if (data.length == 0) {
    throw new IllegalArgumentException("Serialized ATN data is empty.");
}
int version = toInt(data[0]);
if (version != SERIALIZED_VERSION) {
    String reason = String.format(Locale.getDefault(),
        "Could not deserialize ATN with version %d (expected %d).", version, SERIALIZED_VERSION);
    throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
}
if (data.length < 12) {
    throw new IllegalArgumentException("Serialized ATN data is truncated (length " + data.length + ").");
}
// Shift ONLY the 8-char UUID header data[1..8] before inspecting the format UUID.
for (int i = 1; i < 9; i++) {
    data[i] = (char) (data[i] - 2);
}
UUID uuid = toUUID(data, 1);
if (!SUPPORTED_UUIDS.contains(uuid)) {
    String reason = String.format(Locale.getDefault(),
        "Could not deserialize ATN with UUID %s (expected %s or a legacy UUID).", uuid, SERIALIZED_UUID);
    throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
}
// Forward-extensible dispatch: any future v3 UUID added after ADDED_VARINT32_ENCODING routes here too.
if (isFeatureSupported(ADDED_VARINT32_ENCODING, uuid)) {
    return ATNVarint32Deserializer.deserialize(this, data, uuid);
}
// Legacy v3: shift remaining payload data[9..n-1] (identical total subtractions as before).
for (int i = 9; i < data.length; i++) {
    data[i] = (char) (data[i] - 2);
}
int p = 9;
```

**Why this exact ordering is mandatory:**
1. `deserialize(new char[0])` → `IllegalArgumentException` (empty).
2. `deserialize(new char[] { 4 })` and `deserialize(new String(new char[] { (char) 99 }))` → `UnsupportedOperationException(InvalidClassException)` (checked *before* `data.length < 12`, preserving `TestATNDeserializerAndLegacyUuids.java:350`!).
3. `deserialize(new char[] { 3 })` (or length `1..11`) → `IllegalArgumentException` (truncated).
4. Unknown UUIDs fail `SUPPORTED_UUIDS.contains(uuid)` **first**, and any current or future v3 feature UUID `>= ADDED_VARINT32_ENCODING` dispatches through `isFeatureSupported(ADDED_VARINT32_ENCODING, uuid)` (passing `uuid` into `ATNVarint32Deserializer` so future optional sections can query `owner.isFeatureSupported(...)` cleanly without ever misrouting into legacy 16-bit v3).
5. Legacy v3 executes the exact same total `(data.length - 1)` subtractions (`8` on `[1..8]` + `n - 9` on `[9..n-1]`) with **zero** extra passes and **zero** branches inside the loop.

### 4.3 Formal Codec Selection & Bijection Proof — **Scheme B-31** (`L3`)

#### Trade-Off Comparison of Zero-`\u0000` 31-Bit Codecs Over `[-1 .. Integer.MAX_VALUE]`

| Property | Scheme A-31 (Unbiased 15+15 + `0xFFFE\|0xFFFF`) | **Scheme B-31 (Biased 15+15 + `+1` Low Words, Selected)** | Scheme C (Biased Base-65535) |
| :--- | :--- | :--- | :--- |
| Domain | `[-1 .. Integer.MAX_VALUE]` (31-bit) | **`[-1 .. Integer.MAX_VALUE]` (31-bit)** | `[-1 .. Integer.MAX_VALUE - 2]` (or 3-char top 2) |
| Zero `\u0000` ever emitted? | Yes (`w0,w1,w2 >= 1`) | **Yes (`w0,w1,w2 >= 1`)** | Yes (`w0,w1 >= 1`) |
| Encode/Decode ALU ops | Pure shifts/masks | **Pure shifts/masks (`+1`/`-1`/`<< 15`)** | Integer division `/` & modulo `%` (`65535`) |
| Overlong 2-char encodings possible? | Yes (`v < 32,766` must be rejected) | **No — naturally bijective by construction** | No — naturally bijective |
| MUTF-8 bytes for `-1` (`EOF`) / `0` | `1 B` / `1 B` | **`1 B` / `1 B`** | `1 B` / `1 B` |
| MUTF-8 bytes for `65,535` (`0xFFFF`) | `6 B` (`[0x8001, 0xFFFF]`) | **`4 B` (`[0x8001, 0x0002]`)** | `6 B` (`[0x8000, 0x8002]`) |
| MUTF-8 bytes for `0x10FFFF` (max SMP) | `6 B` (`[0x8021, 0xFFFF]`) | **`4 B` (`[0x8021, 0x0002]`)** | `6 B` |
| MUTF-8 size on `32K..82K`-state ATNs | Baseline (`6 B` for all 2-char) | **`~3%` smaller (`4–6 B`, never `> 6 B`)** | `~2%` smaller (`4–6 B`) |

#### Normative Specification of **Scheme B-31**

Let $\mathcal{D} = \{-1, 0, 1, \dots, 2^{31}-1\}$ (`[-1 .. Integer.MAX_VALUE]`) and $\Sigma = \{1, 2, \dots, 65535\}$ (`[0x0001 .. 0xFFFF]`, strictly excluding `'\u0000'`).

| Tier | Logical Domain $v$ | Wire Code Units (`char`) | Exact Encoding Formulas | Exact Decoding & Canonical Validation |
| :---: | :--- | :---: | :--- | :--- |
| **1-char** | `[-1 .. 32,765]` (`[-1 .. 0x7FFD]`) | `1` | `w0 = (char) (v + 2)` (`0x0001..0x7FFF`) | Require `p < len`; `w0 = data[p++]`; `w0 == 0` → `IAE`; `w0 <= 0x7FFF` → `v = w0 - 2`. |
| **2-char** | `[32,766 .. 1,073,709,053]` (`[0x7FFE .. 0x3FFF7FFD]`) | `2` | `u = v - 32766` (`0..0x3FFEFFFF`); `w0 = (char) (0x8000 \| (u >>> 15))` (`0x8000..0xFFFD`); `w1 = (char) ((u & 0x7FFF) + 1)` (`0x0001..0x8000`) | Require `p < len`; `lo = data[p++] - 1`; if `(lo & ~0x7FFF) != 0` → `IAE`; `v = (((w0 & 0x7FFF) << 15) \| lo) + 32766`. *(Naturally canonical: $v \in [32766, \text{0x3FFF7FFD}]$ always!)* |
| **3-char** | `[1,073,709,054 .. 2,147,483,647]` (`[0x3FFF7FFE .. 0x7FFFFFFF]`) | `3` | `w0 = (char) (0xFFFE \| (v >>> 30))` (`0xFFFE..0xFFFF`); `w1 = (char) (((v >>> 15) & 0x7FFF) + 1)` (`0x0001..0x8000`); `w2 = (char) ((v & 0x7FFF) + 1)` (`0x0001..0x8000`) | Require `p <= len - 2`; `mid = data[p++] - 1`; `lo = data[p++] - 1`; if `((mid \| lo) & ~0x7FFF) != 0` → `IAE`; `v = ((w0 & 1) << 30) \| (mid << 15) \| lo`; if `v < 0x3FFF7FFE` → `IAE` *(rejects overlong 3-char codes)*. |
| **Invalid** | `v < -1` | — | Throw `UnsupportedOperationException` on encode | `w0 == 0`, truncated trailing chars, `lo`/`mid` outside `0..0x7FFF`, or overlong 3-char → `IllegalArgumentException`. |

**Domain-Strict Writer / Reader Pair (Mandatory Parity With Legacy v3):**
Because Scheme B-31 permits `v == -1` (`\u0001`), `ATNVarint32Serializer` MUST expose **two distinct encoders** so promoted ATNs never silently accept `-1` on non-sentinel fields that legacy v3 rejects with `UnsupportedOperationException`:
- `writeSignedVarint32(IntegerList out, int v)`: accepts `v >= -1` (throws `UnsupportedOperationException` on `v < -1`); used **exclusively** for the **9 sentinel-aliased fields** listed in §4.4.
- `writeNonNegativeVarint32(IntegerList out, int v)`: accepts `v >= 0` (throws `UnsupportedOperationException` on `v < 0`); used for `maxTokenType`, all counts, all state numbers, non-EOF `Atom`/`Range` operands, `Rule`/`Predicate`/`Precedence`/`Action.ruleIndex` args, and set interval endpoints `a, b >= 0`.
- `ATNVarint32Deserializer` mirrors this strictly with `readSignedVarint32` (`>= -1`) vs. `readNonNegativeVarint32` (`>= 0`, throwing `IllegalArgumentException` on `-1`).

**Formal Bijection & Zero-Overflow Proof:**
1. **Disjoint prefixes:** `w0` partitions $\Sigma$ into three mutually disjoint ranges: `[0x0001..0x7FFF]` (1-char), `[0x8000..0xFFFD]` (2-char), `{0xFFFE, 0xFFFF}` (3-char), making the stream strictly prefix-free.
2. **Exact boundary continuity & 32-bit overflow freedom:**
   - Max 1-char: `v = 32,765` → `w0 = 0x7FFF`; decodes `0x7FFF - 2 = 32,765`.
   - Min 2-char: `v = 32,766` → `u = 0` → `[0x8000, 0x0001]`; decodes `((0 << 15) | 0) + 32,766 = 32,766`.
   - Key landmarks: `v = -1` → `[0x0001]` (`1 B` MUTF-8); `v = 0` → `[0x0002]` (`1 B`); `v = 65,534` → `[0x8001, 0x0001]` (`4 B`); `v = 65,535` → `[0x8001, 0x0002]` (`4 B`); `v = 0x10FFFF` → `[0x8021, 0x0002]` (`4 B`).
   - Max 2-char: `v = 0x3FFF7FFD` (`1,073,709,053`) → `u = 0x3FFEFFFF = (0x7FFD << 15) | 0x7FFF` → `[0xFFFD, 0x8000]`; intermediate `(0x7FFD << 15) | 0x7FFF = 0x3FFEFFFF`, `+ 32,766 = 0x3FFF7FFD < 2^31` (zero signed overflow).
   - Min 3-char: `v = 0x3FFF7FFE` (`1,073,709,054`) → `[0xFFFE, 0x7FFF, 0x7FFF]`; decodes `0 | (0x7FFE << 15) | 0x7FFE = 0x3FFF7FFE >= 0x3FFF7FFE`.
   - Max 3-char: `v = 0x7FFFFFFF` (`Integer.MAX_VALUE`) → `[0xFFFF, 0x8000, 0x8000]`; decodes `(1 << 30) | (0x7FFF << 15) | 0x7FFF = 0x7FFFFFFF` (zero signed overflow).
3. **Zero `\u0000` proof:** In Tier 1, `w0 >= 0x0001`; in Tier 2, `w0 >= 0x8000` and `w1 >= 0x0001`; in Tier 3, `w0 >= 0xFFFE` and `w1, w2 >= 0x0001`. Hence `\u0000` never appears in any valid wire stream.

### 4.4 Exact Necessary-and-Sufficient Auto-Promotion Predicate (`L4`)

`ATNSerializer.serialize()` keeps legacy ATN v3 (`ADDED_UNICODE_SMP`) **100% byte-identical** for every ATN representable losslessly in legacy v3, and auto-promotes to `ADDED_VARINT32_ENCODING` **if and only if** legacy v3 would fail or silently alias a sentinel.

1. **9 Sentinel-Aliased Fields** (legacy v3 maps `-1 ↔ 0xFFFF`):
   - `ATNState.ruleIndex` (`ATNSerializer.java:248-253`)
   - `ATN.ruleToTokenType[r]` (`ATNSerializer.java:311-316`)
   - `ActionTransition.actionIndex` (`ATNSerializer.java:396-399` — note `ParserATNFactory.java:465` sets `-1` on every parser `{...}` action!)
   - `LexerChannelAction.channel` (`:436-438`), `LexerCustomAction.ruleIndex` (`:442-444`), `LexerCustomAction.actionIndex` (`:443-445`), `LexerModeAction.mode` (`:449-451`), `LexerPushModeAction.mode` (`:465-467`), `LexerTypeAction.type` (`:476-478`)
   - **Exact rule:** `val < -1` → throw `UnsupportedOperationException`; `val == -1` or `0 <= val <= 0xFFFE` → stay legacy v3; **`val >= 0xFFFF`** (`65,535`, catching `TokenType0xFFFF`!) → **promote to `ADDED_VARINT32_ENCODING`**.

2. **All Non-Sentinel 16-Bit Fields** (`maxTokenType`, `numStates`, `nrules`, `nmodes`, `bmpSets.size()`, `smpSets.size()`, `bmpSets.size() + smpSets.size() - 1` [max `setIndex`], `nIntervals`, `nedges`, `ndecisions`, `nlexerActions`, state numbers, `RuleTransition` args, `PredicateTransition` args, `PrecedencePredicateTransition.precedence`, `ActionTransition.ruleIndex`, non-EOF `AtomTransition.label`, non-EOF `RangeTransition.from`/`to`, `setIndex`):
   - **Exact rule:** `val < 0` → throw `UnsupportedOperationException`; `0 <= val <= 0xFFFF` → stay legacy v3; **`val > 0xFFFF`** (`>= 65,536`, catching `AtnStatesSizeMoreThan65535`, `nedges >= 65,536`, `maxTokenType = 0x10FFFF`, `atom(70000)`) → **promote to `ADDED_VARINT32_ENCODING`**.
   - **Why `<= 0xFFFF` (not `<= 0xFFFD`) is critical:** Preserves 100% byte-identity on ordinary BMP lexers containing `~'\n'` (`11..65535`) or literal `'\uFFFE'`/`'\uFFFF'` transitions, and keeps `TestATNDeserializerAndLegacyUuids.java:194` (`AtnBuilder.lexer(0xFFFF)`) and `TestAtnDeepBranchProbes.java:237, 261` on legacy v3 with zero false promotions!
   - **Mandatory `IntervalSet` minimum-element check:** In **both** `ATNSerializer.serializeSets` (`:515-525`) and `ATNVarint32Serializer.serializeSets`, validate `if (!set.isNil() && set.getMinElement() < Token.EOF) throw new UnsupportedOperationException(...)` strictly *before* computing `containsEof` / `nIvals` (preventing negative-interval length corruption on `[-5..-1] ∪ [0x10000..0x10000]`).

3. **Zero-Extra-Pass Detection Pipeline Inside `ATNSerializer.serialize()`:**
   - **Stage 0 ($O(1)$ pre-check before allocating legacy `IntegerList`):** Reject `atn.maxTokenType < 0` with `UnsupportedOperationException`. If `atn.maxTokenType > 0xFFFF || numStates > 0xFFFF || nrules > 0xFFFF || nmodes > 0xFFFF || ndecisions > 0xFFFF || (atn.grammarType == ATNType.LEXER && atn.lexerActions != null && atn.lexerActions.length > 0xFFFF)`, immediately `return ATNVarint32Serializer.serialize(atn, ruleNames);` — zero wasted legacy buffer allocation on `82,000`-state grammars!
   - **Stage 1 (Mid-pass check after state loop, before writing sets/edges):** Accumulate `long nedges = 0L` (preventing `int` overflow in both `ATNSerializer` and `ATNVarint32Serializer`, where `ATNVarint32Serializer` also rejects `nedges > Integer.MAX_VALUE`). If `nedges > 0xFFFFL || setTable.bmpSets.size() > 0xFFFF || setTable.smpSets.size() > 0xFFFF || (long) setTable.bmpSets.size() + setTable.smpSets.size() > 0x10000L` (exact legacy cliff: `65,536` combined sets still have max `setIndex = 65,535 <= 0xFFFF`!), abort early and `return ATNVarint32Serializer.serialize(atn, ruleNames);`.
   - **Stage 2 (Inline single-pass `boolean promoteVarint32 = false;`):** Check the 9 sentinel-aliased fields (`>= 0xFFFF`, rejecting `< -1`) and remaining non-sentinel fields (`> 0xFFFF`, rejecting `< 0`, including `nIntervals` in `serializeSets` and non-EOF `Atom`/`Range` operands) inline during the single existing pass. Immediately before the `+2` shift loop (`ATNSerializer.java:490`), `if (promoteVarint32) { return ATNVarint32Serializer.serialize(atn, ruleNames); }`.
   - **Mandatory `ATNVarint32Serializer` fidelity invariants:** Reuse package-private `ATNSerializer.SetIndexTable(false)` (`smpSets == null` unified mode: all sets including `set.isNil()` and SMP append into `bmpSets` returning non-negative `encoded >= 0` directly usable as `arg1`) and `ATNSerializer.serializeUUID`, preserve `leftFactored` rule-name detection (`ruleStartState.leftFactored || (ruleName != null && ruleName.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0)`, matching `ATNSerializer.java:305-308`), preserve `IllegalStateException` on transitions targeting removed (`null`) states (`ATNSerializer.java:349-351`), and clamp initial `IntegerList` capacity via `long` (`(int) Math.min(ATNDeserializer.MAX_ARRAY_SIZE, Math.max(64L, (long) numStates * 8L))`) to prevent `numStates * 8` `int` overflow on extreme synthetic ATNs.
   - **Idempotency Theorem:** Combined with `L2`'s legacy v3 decode fix (`if (ttype == Transition.ACTION && arg2 == 0xFFFF) arg2 = -1;` before `edgeFactory`), for every valid ATN $A$:
     $$\operatorname{serialize}(\operatorname{deserialize}(\operatorname{serialize}(A))) \equiv \operatorname{serialize}(A)$$
     preserving identical UUID, identical wire chars, and identical `ATNSerializer.getDecoded(...)` output across both legacy v3 and `ADDED_VARINT32_ENCODING`.

### 4.5 Complete `ADDED_VARINT32_ENCODING` Wire Section Layout & Hardened `decode(char[])` Parity

Starting at `data[9]` (all payload integers encoded with Scheme B-31; `data[0] = 3`, `data[1..8] = ADDED_VARINT32_ENCODING` shifted `+2`):

| # | Section | Exact Varint32 Payload Layout |
| :-: | :--- | :--- |
| 1 | **Metadata** | `grammarType.ordinal()` (non-neg), `maxTokenType` (non-neg) |
| 2 | **States** | `numStates` (non-neg), then per state: `stype` (non-neg); if `stype != INVALID_TYPE`: raw signed `ruleIndex` (`-1 → \u0001`), plus non-neg `loopBackStateNumber` (if `LOOP_END`) or `endStateNumber` (if `BlockStartState`) |
| 3 | **State Flags** | `nonGreedyStates` (`count`, `stateNumber...`), **`sllStates`** (`count`, `stateNumber...`), `precedenceStates` (`count`, `stateNumber...`) — **preserves 100% of `me.sunlan`/`tvl` static metadata!** |
| 4 | **Rules** | `nrules` (non-neg), then per rule: `startStateNumber` (non-neg), **`leftFactored ? 1 : 0`** (non-neg), and (if `LEXER`) raw signed `ruleToTokenType[r]` (`Token.EOF == -1 → \u0001`; `65535 → [0x8001, 0x0002]`) |
| 5 | **Modes** | `nmodes` (non-neg), then `nmodes` × `modeStartStateNumber` (non-neg; deserializer initializes `atn.modeToDFA = new DFA[nmodes]`) |
| 6 | **Unified Sets** | **Single unified `sets` section** (no redundant BMP/SMP split!): `nsets`, then per set: `nintervals`, `containsEof ? 1 : 0`, then `nintervals` pairs `(a, b)` via `readNonNegativeVarint32` enforcing **`a >= 0 && b >= a`** (rejecting `b < a` with `IAE`; `Token.EOF` encoded via `containsEof`). Eliminates split-table overhead, avoids false SMP marking on parser tokens `> 0xFFFF`, and sets `atn.setHasUnicodeSMPTransitions(true)` on `LEXER` ATNs iff any set interval has `b > 0xFFFF`, any non-EOF `AtomTransition` has `arg1 > 0xFFFF`, or any `RangeTransition` has `(arg3 == 0 && arg1 > 0xFFFF) \|\| arg2 > 0xFFFF` (checking `arg2` even when `arg3 != 0`!). |
| 7 | **Edges** | `nedges`, then `nedges` × 6 varint32s `(src, trg, edgeType, arg1, arg2, arg3)`: `ActionTransition.arg2` writes/reads signed `actionIndex` (`-1 → \u0001`, `65535 → [0x8001, 0x0002]`); all other transition fields use non-neg varint32; `Atom`/`Range` retain `arg3 = 1` for `Token.EOF` so `owner.edgeFactory(...)` stays 100% shared. |
| 8 | **Decisions** | `ndecisions`, then `ndecisions` × `decisionStateNumber` (non-neg) |
| 9 | **Lexer Actions** | If `LEXER`: `nlexerActions`, then `nlexerActions` × 3 varint32s `(actionType.ordinal() [non-neg], rawData1 [signed], rawData2 [signed])` with native `-1` (`\u0001`) and distinct `65535` (`[0x8001, 0x0002]`) |
| 10 | **Exact-EOF Check** | After all sections enabled for `uuid` finish, **strictly require `p == data.length`** (else throw `IllegalArgumentException("Trailing serialized ATN data at offset " + p + ".")`), preventing silent acceptance of truncated-prefix / trailing-garbage streams (unlike ATN v4's explicit untrimmed-array tolerance in §5.2). |

- **Hardened, Non-Mutating `ATNSerializer.decode(char[])` Contract (`ATNSerializer.java:547-704`):**
  1. Strictly enforce **`data.length == 0` (`IAE`) → `toInt(data[0]) != 3` (`UOE(InvalidClassException)`) → `data.length < 12` (`IAE`)** *before* inspecting `data[1..8]` (preventing `AIOOBE` regressions on short/bad-version arrays such as `decode(new char[]{4})`).
  2. **Preserve caller non-mutation (`ATNSerializer.java:550, 555`):** Decode the 8-char UUID header from `data[1..8]` non-destructively via an 8-char stack-local header copy (`hdr[i] = (char) (data[i + 1] - 2)`), skipping full `data.clone()` entirely on `ADDED_VARINT32_ENCODING`!
  3. **Strict UUID whitelist:** If `ATNDeserializer.isVarint32Uuid(uuid)` (static package-private helper checking `int idx = SUPPORTED_UUIDS.indexOf(uuid); return idx >= 0 && idx >= SUPPORTED_UUIDS.indexOf(ADDED_VARINT32_ENCODING);`), dispatch immediately to `ATNVarint32Serializer.decode(this, data, uuid)` (emitting the standard dump format via shared helpers + `owner.getTokenName(...)` with signed `ruleToTokenType`, enforcing exact EOF). Else require **`ATNDeserializer.SERIALIZED_UUID.equals(uuid)`** (throwing `UnsupportedOperationException(InvalidClassException)` strictly *before* cloning/shifting `data[9..n-1]`, matching live `ATNSerializer.java:571`!), then clone and shift `data[9..n-1]` for the hardened legacy decoder.
  4. Validate **`ATNType wireGrammarType = ATNDeserializer.resolveGrammarType(...)`** and dispatch wire-section parsing (Rules `ruleToTokenType` & Lexer Actions) on **`wireGrammarType == ATNType.LEXER`** (while `owner.getTokenName` retains `this.atn.grammarType`), preventing mutated `data[9]` fuzz inputs from desyncing section strides or exact-EOF checks; enforce `requireCountRemaining`, `ATNState.serializationNames`, `Transition.serializationNames`, and `ATNDeserializer.resolveLexerActionType(...)` bounds in **both** `ATNSerializer.decode` and `ATNVarint32Serializer.decode`.
- **Codegen & JVM `<clinit>` Limits Verification (`0` Template Edits!):** Because every emitted char is in `0x0001..0xFFFF`, live inspection confirms `SerializedATN.buildExactUtf8Segments` (`<= 65,535` MUTF-8 bytes/segment), `JavaTarget.encodeIntAsCharEscape`, `DirectJavaMetadataEmitter` (including `-split-parser` `<P>DFA`), `Java.stg`, `JavaSplitParser.stg`, `ATNSerializationCache`, `InterpreterDataGenerator`, `StaticDfaCodeGenSupport`, and `Antlr4Mojo` require **zero edits**. For an `82,000`-state grammar (`AtnStatesSizeMoreThan65535`), `_serializedATN` packs cleanly into `~23` segments (`~184 B` `<clinit>` bytecode, `46` constant-pool entries, `<= 48` lines/segment — orders of magnitude below every `javac` and `JVMS` limit).

---

## 5. Read-Only Upstream ATN v4 Interoperability (`ATNv4Deserializer` & `.interp` Ingestion)

### 5.1 Additive Public APIs (`@since 4.13.2.25`) & Exact Scope

Add four 1-line delegating public methods on `ATNDeserializer` (all backed by cold package-private `ATNv4Deserializer.java`, `~210` LOC, never loaded on v3):

```java
/** @since 4.13.2.25 */
@NotNull
public ATN deserialize(@NotNull int[] data) {
    Objects.requireNonNull(data, "data");
    return ATNv4Deserializer.deserialize(this, data);
}

/** @since 4.13.2.25 */
@NotNull
public static int[] decodeIntsEncodedAs16BitWords(@NotNull char[] data16) {
    return decodeIntsEncodedAs16BitWords(data16, false);
}

/** @since 4.13.2.25 */
@NotNull
public static int[] decodeIntsEncodedAs16BitWords(@NotNull char[] data16, boolean trimToSize) {
    Objects.requireNonNull(data16, "data16");
    return ATNv4Deserializer.decodeIntsEncodedAs16BitWords(data16, trimToSize);
}

/** @since 4.13.2.25 */
@NotNull
public static IntegerList encodeIntsWith16BitWords(@NotNull IntegerList data) {
    Objects.requireNonNull(data, "data");
    return ATNv4Deserializer.encodeIntsWith16BitWords(data);
}
```

**Scope clarity:** Compiled external v4 recognizers already cannot binary-link against `me.sunlan`'s `ParserATNSimulator(Parser, ATN)` constructor signatures (`ParserATNSimulator.java:425-432`). Read-only ATN v4 ingestion enables **`ParserInterpreter`, `LexerInterpreter`, `MSLLParserInterpreter`, `.interp` files, and embedding tools** to execute ATN v4 streams directly on `me.sunlan`'s faster runtime while keeping `deserialize(char[])` / `deserialize(String)` strictly ATN v3 (preserving `deserialize(new char[] { 4 }) → UnsupportedOperationException`).

### 5.2 Normative ATN v4 Wire Layout & 16-Bit Word Codec Specification (`L10`)

#### A. Normative ATN v4 (`int[]`) Section Layout

`ATNv4Deserializer.deserialize(ATNDeserializer owner, int[] data)` parses an unshifted signed 32-bit `int[]` stream sequentially from cursor `p = 0`. **Trailing-padding tolerance invariant:** after the final section completes, `ATNv4Deserializer` stops cleanly and ignores any remaining trailing elements in `data` (required so untrimmed arrays returned by `decodeIntsEncodedAs16BitWords(char[])` with `trimToSize == false` deserialize directly without extra copying).

| # | Section | Exact `int[]` Layout & Normative Semantics |
| :-: | :--- | :--- |
| 1 | **Header** | `data.length == 0` → `IAE`; `version = data[0] != 4` → `UOE(InvalidClassException)`; `data.length < 4` → `IAE`. Read `grammarType = ATNDeserializer.resolveGrammarType(data[1])`, `maxTokenType = data[2]` (`>= 0`). |
| 2 | **States** | `nstates` (`requireCountRemaining(..., stride=1)`). Per state: `stype`; if `stype == INVALID_TYPE` → `atn.addState(null)` and continue; else read signed `ruleIndex` (`>= -1`; never map `0xFFFF → -1`), invoke `owner.stateFactory(stype, ruleIndex)`, and read non-neg `loopBackStateNumber` (if `LOOP_END`) or `endStateNumber` (if `BlockStartState`). Call `ATNDeserializationOptimizer.resolveDeferredStateLinks(...)`. |
| 3 | **State Flags** | `numNonGreedyStates` (`stride=1`, marks `DecisionState.nonGreedy = true`); **no `sllStates` section** (`DecisionState.sll` remains `false`); `numPrecedenceStates` (`stride=1`, marks `RuleStartState.isPrecedenceRule = true`). |
| 4 | **Rules** | `nrules` (`stride = grammarType == LEXER ? 2 : 1`). Per rule: `startState` (`RuleStartState`, `leftFactored` remains `false`); if `LEXER`, read raw signed `ruleToTokenType[i]` (`>= -1`; never map `0xFFFF → -1`). Invoke `ATNDeserializationOptimizer.wireRuleStopStates(atn)`. |
| 5 | **Modes** | `nmodes` (`stride=1`). Per mode: `modeStart` (`TokensStartState`). Populate `atn.modeToDFA = new DFA[nmodes]` (`new DFA(atn.modeToStartState.get(i))`). |
| 6 | **Unified Sets** | Single unified set section: `nsets` (`stride=2`). Per set: `nintervals` (`stride=2`), `containsEof` (`!= 0` adds `Token.EOF`), then `nintervals` pairs `(a, b)` rejecting `a < Token.EOF \|\| b < a`. Mark each set read-only. If `grammarType == LEXER && b > 0xFFFF`, record `hasSmp = true`. |
| 7 | **Edges** | `nedges` (`stride=6`). Per edge: `(src, trg, ttype, arg1, arg2, arg3)` (non-neg except signed `ActionTransition.arg2 >= -1`; `arg3 != 0` encodes `Token.EOF` on `ATOM`/`RANGE`; never map `0xFFFF → -1`). If `grammarType == LEXER`, mark `hasSmp = true` when `(ttype == ATOM && arg3 == 0 && arg1 > 0xFFFF) \|\| (ttype == RANGE && ((arg3 == 0 && arg1 > 0xFFFF) \|\| arg2 > 0xFFFF))`. Invoke `owner.edgeFactory(...)`, attach to `srcState`, then call `ATNDeserializationOptimizer.wirePostEdgeGraph(atn)` and `atn.setHasUnicodeSMPTransitions(hasSmp)` (if `LEXER`). |
| 8 | **Decisions** | `ndecisions` (`stride=1`). Per decision `i`: invoke `ATNDeserializationOptimizer.registerDecisionState(atn, s, i)`. |
| 9 | **Lexer Actions** | If `LEXER`: `nlexerActions` (`stride=3`). Per action: `actionType = ATNDeserializer.resolveLexerActionType(data[p++])`, raw signed `data1`, raw signed `data2` (never map `0xFFFF → -1`); invoke `owner.lexerActionFactory(actionType, data1, data2)`. |
| 10 | **Finalization** | Return `owner.finalizeDeserializedATN(atn)` (executes virtual `markPrecedenceDecisions`, `decisionToDFA`, `ensureLl1Dense`, virtual `verifyATN`, optional bypass/optimize, `identifyTailCalls`, and `freezeAndFinalize`). |

#### B. Normative 16-Bit Word Packing Codec (`encodeIntsWith16BitWords` / `decodeIntsEncodedAs16BitWords`)

- **`encodeIntsWith16BitWords(IntegerList data)`:**
  - Allocate `IntegerList out` with overflow-safe initial capacity `(int) Math.min(ATNDeserializer.MAX_ARRAY_SIZE, (long) n + (n >>> 1))`.
  - For each element `v = data.get(i)`:
    - `v < -1 || v >= 0x7FFF_FFFF`: throw `UnsupportedOperationException` (`0x7FFF_FFFF` collides with the `-1` sentinel `[0xFFFF, 0xFFFF]`, and values `< -1` are out of domain).
    - `v == -1`: emit two `char`s `[0xFFFF, 0xFFFF]`.
    - `0 <= v <= 0x7FFF`: emit one `char` `(char) v` (MSB `0`).
    - `0x8000 <= v <= 0x7FFF_FFFE`: emit two `char`s `[(char) (0x8000 | (v >>> 16)), (char) (v & 0xFFFF)]` (high 15 bits with MSB `1` first, followed by low 16 bits).
- **`decodeIntsEncodedAs16BitWords(char[] data16, boolean trimToSize)`:**
  - Allocate `int[] out = new int[data16.length]`, `int i = 0, outPos = 0`.
  - While `i < data16.length`:
    - Read `char hi = data16[i++]`.
    - If `(hi & 0x8000) == 0`: `out[outPos++] = hi;`.
    - Else: require `i < data16.length` (else throw `IllegalArgumentException("Truncated 16-bit encoded ATN data at offset " + (i - 1) + ".")`); read `char lo = data16[i++]`; `int v = ((hi & 0x7FFF) << 16) | (lo & 0xFFFF)`; `out[outPos++] = (v == 0x7FFF_FFFF) ? -1 : v;`.
  - Return `trimToSize ? Arrays.copyOf(out, outPos) : out;` (when `trimToSize == false`, trailing slots `out[outPos .. data16.length - 1]` remain `0` and are safely ignored by `ATNv4Deserializer`).

### 5.3 Seamless v4 `.interp` Ingestion in `InterpreterDataReader` (`L11`)

In `InterpreterDataReader.java:83, 159-171`:
- Both legacy v3 and `ADDED_VARINT32_ENCODING` `.interp` files emit values strictly in `1..65535` (`0x0001..0xFFFF`), so the existing `char[]` loop works unchanged with `0` overhead.
- Add a 1-check branch before allocating `char[]`: if `elements.length > 0 && "4".equals(elements[0].trim())`, parse `elements` directly into `int[]` (accepting full signed 32-bit ints including `-1` and `> 65535`) and call `deserializer.deserialize(intData)`. On v3 `.interp` files, `"4".equals("3")` fails in 1 comparison (`0.00%` cost) and never loads `ATNv4Deserializer`.
- Update the `@throws` Javadoc at `InterpreterDataReader.java:83` to document both v3 (`char[]`) and v4 (`int[]`) `.interp` ATN payload validation cleanly.

---

## 6. Runtime & Tool `> 65,533`-State / `>= 65,535`-Token Soundness & Scaling Blueprint

Breaking the wire ceiling without hardening downstream runtime data structures would expose silent prediction corruption and multi-GiB OOMs at `> 65,535` states or tokens. Every fix below lands **strictly before** wire widening (Phase 2 before Phase 3) and maintains **`0.00%` warm hot-path overhead** and **`+0 B` JOL growth** on standard grammars.

### 6.1 `L5` (P0): Eliminate `ATN.ll1Overflow`, `ensureLl1Dense` & `ConcurrentIntIntMapView` 16-Bit Aliasing/Overflow

- **Root Cause:**
  1. `ATN.ll1Overflow` (`ATN.java:251, 727-735`), `ATNLl1TableSupport.java:223-224, 274-289, 306`, `ATNStaticSummary.java:727, 741`, and `ConcurrentIntIntMapView.java:64, 81, 99, 118, 144, 199, 224, 238, 290, 412, 416` pack `(decision << 16) + token` into a 32-bit `Integer` key. Whenever `token >= 65,536` or `decision >= 65,536`, `(d, 65536 + t)` collides with `(d + 1, t)` and returns another decision's predicted alternative in `ParserATNSimulator.java:717, 892`. Even in `table.dense`, `ATNLl1TableSupport.ensureLl1Dense:297-298` allocates a dense array whenever `decisionCount * stride <= 4 MiB` (e.g., `10 × 100,001` or `70,000 × 51`), causing `ConcurrentIntIntMapView.snapshotEntries:412` to alias dense `(0, 70_000)` onto `(1, 4464)`.
  2. **`ATNLl1TableSupport.ensureLl1Dense:293-298` (executed on EVERY deserialized ATN):** `int stride = atn.maxTokenType + 1; if (stride < 1) stride = 1;` overflows `Integer.MAX_VALUE + 1` to `Integer.MIN_VALUE`, clamps `stride = 1`, and allocates up to `4 MiB` of bogus `stride = 1` dense array instead of `EMPTY_LL1_DENSE` (also exposing `stride = 1 <= MAX_PRECEDENCE_LL1_STRIDE` to `cachePrecedenceAlt:135`).
- **Zero-Hot-Path-Cost Fix:**
  1. Keep `ATN.Ll1Table.probe(decision, la)` (`decision * stride + la`) **100% untouched**.
  2. Fix `ATNLl1TableSupport.ensureLl1Dense:293-298` using 64-bit `long strideL = atn.maxTokenType >= 0 ? (long) atn.maxTokenType + 1L : 1L;`, forcing `need = 0` whenever `strideL > ATN.MAX_LL1_DENSE_SLOTS` and storing `int stride = strideL <= Integer.MAX_VALUE ? (int) strideL : 0;` (`EMPTY_LL1_DENSE` when `need == 0`).
  3. Change package-private `ATN.ll1Overflow` (`ATN.java:251`) from `ConcurrentHashMap<Integer, Integer>` to `ConcurrentHashMap<Long, Integer>`, keyed by `ATNLl1TableSupport.packLl1Key(int decision, int token)`:
     ```java
     static long packLl1Key(int decision, int token) {
         return (((long) decision) << 32) | (token & 0xFFFFFFFFL);
     }
     ```
  4. Update all internal field/local declarations and key lookups: `ATN.java:251, 728, 732`, `ATNLl1TableSupport.java:223, 224, 274, 279, 284, 289, 306`, and `ATNStaticSummary.java:727, 741` — **`+0` net LOC in `ATN.java` (`989`) and `ATNStaticSummary.java` (`989`)!**
  5. In `ConcurrentIntIntMapView.java` (cold compatibility view backing `protected ConcurrentMap<Integer, Integer> ATN.LL1Table`):
     - Define `private static Long toOverflowKey(int packedKey) { return Long.valueOf(ATNLl1TableSupport.packLl1Key(packedKey >>> 16, packedKey & 0xFFFF)); }` and `private static boolean fitsLegacyPackedKey(long key) { return (key & ~0x0000FFFF_0000FFFFL) == 0L; }`.
     - Translate **all 5** keyed sites explicitly via `toOverflowKey(k)` (`readLocked:82`, `writeLocked:101, 105`, `removeLocked:120`, and **`get(Object key):144-145`** — avoiding the silent `Map.get(Object)` `Integer`-vs-`Long` miss trap!) and update all 10 `atn.ll1Overflow` declarations (`:64, 81, 99, 118, 144, 199, 224, 238, 290, 416`).
     - Apply consistent legacy 16+16 filtering (`((decision | token) & ~0xFFFF) == 0` on dense slots with a zero-overhead fast path when `table.decisionCount <= 0x10000 && table.stride <= 0x10000`, and `fitsLegacyPackedKey(e.getKey().longValue())` on `ll1Overflow` entries) across **all 4** aggregate/view methods (`snapshotEntries()`, `size()`, `isEmpty()`, and `containsValue(Object)`), guaranteeing strict `Map`/`EntrySet` contract consistency!
  6. Update the single package-private test field assignment at `TestParserATNSimulatorBranchesAndClosure.java:238` (`new ConcurrentHashMap<Long, Integer>()`).
  - **Performance & Memory Impact:** `ll1Overflow` remains `null` on `99.99%` of grammars (`+0 B` retained heap, `0.00%` warm hot-path delta).

### 6.2 `L6` (P0): `StaticLL1Analyzer` DoS-Safe Memory Budgets, Lock-Free TOCTOU-Safe Pre-Check & `@NotNull` Contract

- **Root Cause:** `ATNDeserializationOptimizer.freezeAndFinalize` (`:149`) calls `atn.buildAndPublishStaticSummary()` → `StaticLL1Analyzer.buildSummary(atn)` unconditionally on every parser ATN. `StaticLL1Analyzer.build()` (`:60-61, 126-131, 257, 431`) allocates up to **`4 × long[nRules][words]`** (`firstOver`, `followOver`, `followUnder`, and `firstUnder[r]` at `:431` whenever `reachesPred[r]` is true) plus lazy `long[nStates * words]` (`computeStateNextBits:257`) with no `long` overflow check or memory cap. Furthermore, when `atn.staticSummary == null`, every call to `atn.getStaticSummary()` (`ATN.java:528-534`) from `DefaultErrorStrategy.syncCore`/`tryFastSync`, `EpsilonClosure.close`, `FlatCstParserSupport`, `ParserDiagnostics`, and `MSLLParserInterpreter` enters `ATNLl1TableSupport.computeStaticSummarySlow(atn)` (`:250-266`) and acquires `synchronized (atn.ll1Lock)`!
- **Zero-Hot-Path-Cost, DoS-Safe, Lock-Free, TOCTOU-Safe Fix:**
  1. Define conservative DoS-safe ceilings on `StaticLL1Analyzer` (aligned with `ATN.MAX_LL1_DENSE_SLOTS = 4 MiB`):
     - `private static final int MAX_STATIC_SUMMARY_TOKEN_TYPE = 65_535;` (checked strictly before computing `eofBit = maxTok + 1` and `words = (eofBit + 64) >>> 6 <= 1,025`)
     - `private static final long MAX_SUMMARY_RULE_WORDS = 512L * 1024L;` (`4 MiB` per rule table → `<= 16 MiB` worst-case across all 4 tables; still covers e.g. `1,500` tokens × `21,000` rules!)
     - `private static final long MAX_STATE_NEXT_WORDS = 2L * 1024L * 1024L;` (`16 MiB` for `stateNextBits`; still covers e.g. `1,500` tokens × `87,000` states, and strictly `< Integer.MAX_VALUE`, preventing `NegativeArraySizeException` and `stateNumber * wordStride` `int` overflow in `ATNStaticSummary.java:511, 523, 542, 556, 579`!)
     - `private static final long MAX_SUMMARY_TOTAL_WORDS = 3L * 1024L * 1024L;` (`24 MiB` combined ceiling on `4L * nRules * words + (long) nStates * words`, defeating crafted `32–64 KiB` heap-amplification payloads and preventing `nRules * 2` `int` overflow at `:452, :625`!).
  2. Factor out pure primitive `static boolean isWithinBudgetCounts(int nRules, int nStates, int maxTok)` enforcing all overflow-free `long` checks (`nRules > 0`, `nStates > 0`, `0 <= maxTok <= MAX_STATIC_SUMMARY_TOKEN_TYPE`, `ruleWords <= MAX_SUMMARY_RULE_WORDS`, `stateWords <= MAX_STATE_NEXT_WORDS`, `4L * ruleWords + stateWords <= MAX_SUMMARY_TOTAL_WORDS`).
  3. Add lock-free, zero-allocation package-private `StaticLL1Analyzer.isWithinBudget(@NotNull ATN atn)`: read `grammarType == PARSER`, valid `ruleStarts`/`ruleStops`, and `int nStates = atn.states.size();` (single atomic 32-bit `ArrayList.size` load, zero allocation, zero SonarCloud `S3923` redundant branch), then delegate to `isWithinBudgetCounts(ruleStarts.length, nStates, atn.maxTokenType)`.
  4. **Eliminate monitor contention & close TOCTOU window:**
     - In `ATNLl1TableSupport.computeStaticSummarySlow(@NotNull ATN atn)` (`ATNLl1TableSupport.java:253`), immediately add `if (!StaticLL1Analyzer.isWithinBudget(atn)) { return null; }` **strictly before `synchronized (atn.ll1Lock)`** — zero lock acquisition, `+0 B` JOL, and `+0 B` bytecode on `ATN.getStaticSummary()` (`<= 35 B` preserved!).
     - Inside `buildSummary(ATN)` and `seed(ATN, byte[], int)`: check `isWithinBudget(atn)` *before* `snapshotStates(atn)` **and** re-check `isWithinBudgetCounts(ruleStarts.length, states.length, maxTok)` *after* `snapshotStates(atn)` (closing any concurrent mutation TOCTOU window!).
  5. **Strict return-type & `@NotNull` contracts:** `buildSummary(ATN)` returns `null` when out of budget; `seed(...)` (`void`) executes early `return;`; `computeStateNextBits(...)` keeps its `@NotNull` contract (never returns `null`, preserving all 5 unchecked dereferences in `ATNStaticSummary.java:511,523,542,556,579`; rejects direct out-of-budget calls with `IllegalArgumentException`).
  - **Performance Impact:** Normal grammars (e.g., `Java.g4`: `maxTok ~ 115`, `words = 2`, `nStates ~ 3,000` → `6,000` longs = `46.9 KiB`, `350×` below the `16 MiB` cap!) execute 4 integer comparisons once during cold `<clinit>` (`0.00%` warm impact).

### 6.3 `L7` (P1): Eliminate `ConcurrentContextInterner.initForATN` Transient Buffer & `262,144`-Fence Stall

- **Root Cause:** `ConcurrentContextInterner.initForATN` (`:111-126`, sole caller `ATN.getContextCache()` at `ATN.java:760`) constructs a brand-new, **unpublished** interner and calls `created.hintMaxState(n)` (`:137-205`). Because `hintMaxState` is designed for live concurrent resizing, it allocates a redundant `SingletonPredictionContext[nextLen]` `copied` array (`512 KiB` COOPS / `1 MiB` Non-COOPS at `>= 65,536` states), runs `nextLen` `lazySet(MOVED)` writes, scans all empty shards, and runs `nextLen` volatile `set(null)` writes (`262,144` fences = `~1.3–2.0 ms` cold stall!).
- **Sound Confinement-Safe Fix:** Add **`private`** `void initEmptyChildrenUnpublished(int stateCount)` on `ConcurrentContextInterner`, called **exclusively** inside `initForATN` strictly *before* the volatile write `atn.contextCache = created;` (`:123`):
  ```java
  private void initEmptyChildrenUnpublished(int stateCount) {
      if (stateCount <= 0) {
          return;
      }
      int half = Math.min(stateCount, MAX_EMPTY_CHILDREN_CACHE);
      this.emptyHalfLen = half;
      this.emptyChildren = new AtomicReferenceArray<>(half << 1);
  }
  ```
  - **JMM Soundness:** Making the method `private` prevents any accidental post-publication caller at compile time. Because `created` is thread-confined until `atn.contextCache = created;` (a `volatile` release inside `synchronized (atn.shadowFullDfaLock)`), the JVM's zero-initialized `AtomicReferenceArray` and `emptyHalfLen` are safely published with **zero** `copied[]` allocation, **zero** `MOVED` loop, and **zero** per-slot volatile writes. Existing live-resize `hintMaxState` (called by `ATN.freezeStatesSnapshot:683` when `contextCache != null`) remains untouched.
  - **Bonus Win:** Accelerates cold `initForATN` on **all** grammars (including standard `Java`/`Groovy` parsers), not only `> 65,535`-state grammars!

### 6.4 `L8` (P1): Pre-Sized `Utils.join(T[] array, String separator)` for Multi-Segment `_serializedATN`

- **Root Cause:** Multi-segment recognizers (`Java.stg`, `DirectJavaMetadataEmitter.java:447,473`) concatenate `_serializedATNSegment0..N` via `Utils.join(new String[] { ... }, "")`. Currently `Utils.join(T[], String)` (`Utils.java:49-51`) wraps the array in `Arrays.asList(array)` + `Iterator` and calls `new StringBuilder()` (initial capacity `16`), forcing `~16` doubling reallocations and `~4 MiB` transient garbage on a `23`-segment `82,000`-state ATN!
- **Exact Zero-Allocation-Churn Fix (`Utils.java:49-51`):**
  - Handle `array.length == 0` → `return "";`.
  - When `array instanceof String[]`:
    - 1-element fast path: `if (len == 1) return sa[0] != null ? sa[0] : "null";` (zero `StringBuilder` allocation!).
    - Compute `int sepLen = separator != null ? separator.length() : 4;` (`"null"`) and `long totalLen = (long) (len - 1) * sepLen;`; accumulate `totalLen += (s != null ? s.length() : 4)` breaking early if `totalLen > MAX_ARRAY_SIZE` (already defined at `Utils.java:28` as `Integer.MAX_VALUE - 8`, preventing both HotSpot `Requested array size exceeds VM limit` OOM and signed `long` wraparound!).
    - Allocate `new StringBuilder(totalLen <= MAX_ARRAY_SIZE ? (int) totalLen : 16)` **once** and append directly in a plain `for` loop (zero `Arrays.asList`, zero `Iterator`, exact `"null"` parity when an element or `separator` is `null`).
  - For non-`String[]` `T[]`, loop directly without `Arrays.asList`/`Iterator`.

### 6.5 `L9` (P1): Secondary Fixed-Width & `Integer.MAX_VALUE` Runtime Hardening (`0.00%` Hot-Path Cost)

1. **`ParserInterpreter.java:380, 765` & `MSLLParserInterpreter.java:193`:** Change synthetic fallback `atn.maxTokenType > 0 ? atn.maxTokenType : 65535` → `Integer.MAX_VALUE` (`+0` LOC, `0.00%` cost).
2. **`ATNConfig` 24-Bit `alt` Ceiling Guard (`ATNDeserializer.verifyATN:815` + `ATNDeserializationOptimizer.freezeAndFinalize:135-147`):** Validate `decisionState.getNumberOfTransitions() <= 0x00FFFFFF` (throwing `IllegalStateException` in `verifyATN` via `checkCondition` and `IllegalArgumentException` in `freezeAndFinalize`) **after** all transitions are attached — keeping `ATN.java` strictly at `989 (+0 net)` LOC while covering both `verifyATN = true` and `verifyATN = false` so `ATNConfig.altAndOuterContextDepth` (`ATNConfig.java:85,107,197`) can never silently corrupt `outerContextDepth` without `-ea`.
3. **`PredicateRuntimeSymbolResolver.java:53-61`:** Guard `int vocabMax = vocab != null ? Math.max(0, vocab.getMaxTokenType()) : 0;` (`Vocabulary.java:25`) and clamp `maxType = Math.min(Math.min(maxType, vocabMax), 1 << 20)`, preventing an infinite `for (int i = 1; i <= maxType; i++)` loop at `atn.maxTokenType == Integer.MAX_VALUE` and staying NPE-safe on synthetic recognizers (`0.00%` hot-path cost).
4. **`StructuralTokens.java:82-95` (invoked by opt-in `ResilientErrorStrategy.java:111`):** Clamp `maxTok` inside `fromVocabulary` to `Math.min(Math.min(Math.max(0, maxTokenType), Math.max(0, vocab.getMaxTokenType())), 0xFFFF)` (keeping `getCached:64` cache-key parity with `TestResilientErrorStrategy.java:812, 881-890`), preventing `NegativeArraySizeException` / multi-GiB `OOM` / infinite loop (`~536 KiB` / `<= 540 KiB` max allocation for `2 × int[65536]` + `3 × long[1025]`; `0.00%` impact on `DefaultErrorStrategy`).
5. **`MsllEventArena.java:97`:** In opt-in interpreter `appendTreeEvent`, guard `if ((payload & ~0x0FFFFFFF) != 0) throw new IllegalArgumentException("MSLL event payload exceeds 28-bit limit: " + payload);` (`0.00%` impact on generated parsers).
6. **`LexerKeywordTable.java:70, 103`:** In cold constructor (before the narrowing `(short) tokenTypes[i]` cast at `:103`), guard `if (tokenTypes[i] < 0 || tokenTypes[i] > Short.MAX_VALUE) throw new IllegalArgumentException(...)` (`0.00%` lookup overhead).
7. **`LexerPredEdgeTable.java:609-614` (Optional Defense-in-Depth):** Mirror `LexerMintermEdgeCache.MAX_DENSE_STATES` (`1,024` or `4,096`) to cap the dense `byState` array and skip/fallback cleanly if a predicate-heavy lexer ever reaches extreme DFA state numbers (`0.00%` fast-path overhead).

---

## 7. Security Hardening for Untrusted Wire Inputs & ABI Compatibility Proof

### 7.1 Untrusted Wire Input Hardening (`L2`, `L3`, `L10`)

Deserializing or decoding untrusted or fuzzed ATN wire blobs (`char[]`, `String`, or `int[]`) MUST fail deterministically in `< 5 ms` with `IllegalArgumentException`, `IllegalStateException`, or `UnsupportedOperationException` — **never** `OutOfMemoryError`, `NegativeArraySizeException`, `ArrayIndexOutOfBoundsException`, `NullPointerException`, quadratic heap amplification, or $O(E \cdot V)$ CPU stalls.

1. **Unified 64-Bit Overflow-Safe Allocation Gate (`requireCountRemaining`):**
   Replace vulnerable 32-bit multiplications (`nedges * 6` at `ATNDeserializer.java:426`, overflowing `int` to `+4` at `nedges = 357,913,942`; `nlexerActions * 3` at `:538`, overflowing at `715,827,883`; unguarded `ensureCapacity(nstates)` at `:270`; unguarded `new RuleStartState[nrules]` at `:347`; unguarded `nsets` at `:657`; and negative counts in signed varint32/v4) across **all 3 deserializers AND both `decode` paths (`ATNSerializer.decode`, `ATNVarint32Serializer.decode`)** with:
   ```java
   static void requireCountRemaining(int dataLen, int p, int count, int minUnitsPerItem, String section) {
       if (count < 0 || p < 0 || p > dataLen || (long) count * (long) minUnitsPerItem > (long) (dataLen - p)) {
           throw new IllegalArgumentException("Serialized ATN " + section + " count " + count
               + " exceeds remaining input at offset " + p + ".");
       }
   }
   ```
   Enforce **strictly before every allocation** with exact minimum element strides:
   - `nstates`: stride `1` (`min 1` unit for `INVALID_TYPE`)
   - `nonGreedyStates` / `sllStates` / `precedenceStates`: stride `1`
   - `nrules`: stride `2` (v3 parser), `3` (v3 lexer with lexer actions), `4` (v3 legacy `BASE_SERIALIZED_UUID` lexer), `1` (v4 parser), `2` (v4 lexer)
   - `nmodes`: stride `1`
   - `nsets`: stride `2` (`nintervals` + `containsEof`)
   - `nintervals`: stride `2 * minElemUnits` (`2` for BMP/varint32/v4, `4` for legacy SMP)
   - `nedges`: stride `6`
   - `ndecisions`: stride `1`
   - `nlexerActions`: stride `3`
2. **Signed Ordinal & Domain Bounds Validation Across All 3 Decoders + `decode()`:**
   - Validate `grammarTypeOrdinal` via `ATNDeserializer.resolveGrammarType(int)` (`0 <= ord < ATN_TYPES.length`) in all 3 deserializers **and** both `decode` paths.
   - Validate `actionOrdinal` via `ATNDeserializer.resolveLexerActionType(int)` (`0 <= ord < LEXER_ACTION_TYPES.length`) in all 3 deserializers and both `decode` paths.
   - Check `ATNState.serializationNames` and `Transition.serializationNames` bounds in `ATNSerializer.decode` (`:598, 655`) and `ATNVarint32Serializer.decode`.
   - Reject `maxTokenType < 0` (`IllegalArgumentException`).
   - Enforce `a < Token.EOF || b < a` set-interval validation **uniformly across all 3 deserializers** (including legacy v3 `ATNDeserializer.deserializeSets:675-681`, where `UNICODE_SMP` `toInt32` can decode arbitrary negative 32-bit ints or inverted intervals; `ATNVarint32Deserializer` further requires `a >= 0 && b >= a` since `Token.EOF` uses `containsEof`).
3. **Graph Topology, Quadratic-Memory & CPU-Amplification Integrity:**
   - **`LoopEndState.loopBackState` (`:303` → `resolveDeferredStateLinks`):** Enforce `if (lb != null && !(lb instanceof PlusLoopbackState || lb instanceof StarLoopbackState)) throw new IllegalArgumentException(...)` (prevents self-cyclic `LoopEndState → LoopEndState` graphs).
   - **Duplicate decision registration (`:524-529` → `registerDecisionState`):** Enforce `if (decState.decision != -1) throw new IllegalArgumentException("Duplicate ATN decision state: " + s);`.
   - **`RuleStopState` wiring (`:376-387` → `wireRuleStopStates`):** Guard `if (atn.ruleToStartState[r] == null)` and reject duplicate `RuleStopState` targeting the same `ruleIndex`.
   - **`LEXER` `ActionTransition.actionIndex` validation in `verifyATN`:** When `atn.grammarType == ATNType.LEXER && atn.lexerActions != null`, check `0 <= actionIndex < atn.lexerActions.length` (preventing delayed `AIOOBE` at `LexerATNSimulator.java:841` and `LexerStaticFastPathAnalyzer.java:964`, while leaving parser `actionIndex == -1` intact and preserving `TestATNDeserializerAndLegacyUuids.java:519`'s direct `edgeFactory` test!).
   - **`ATNDeserializationOptimizer.markPrecedenceDecisions` (`:723, 750`) Quadratic-`BitSet` Fix:** Reject duplicate precedence `StarLoopEntryState` per `ruleIndex` **AND** allocate default-capacity `new BitSet()` (NOT `new BitSet(atn.states.size())`) inside the second loop strictly for each winning `rulePrecedenceDecisions[ruleIndex]` — defeating BOTH duplicate-rule (`~312 MiB`) and many-distinct-precedence-rules (`20,000 × 10 KiB ≈ 200 MiB`) amplification while preserving the non-null `precedenceLoopbackStates` invariant (`EpsilonClosure.java:983`, `StaticParserDfaClosure.java:336`, `TestATNDeserializerAndLegacyUuids.java:269`) — and guard `int sn = transition.target.stateNumber; if (sn >= 0)` at `:750`.
   - **`ATNDeserializationColdSupport.generateRuleBypassTransitions` (`:33, 62, 66, 74, 77, 103`):** Guard `(long) atn.maxTokenType + atn.ruleToStartState.length > Integer.MAX_VALUE` before `:33`; guard `state.getNumberOfTransitions() > 0`, `maybeLoopEndState.getNumberOfTransitions() > 0`, and `((StarLoopEntryState) endState).loopBackState != null && loopBackState.getNumberOfTransitions() > 0` on precedence rules; and guard `if (endState == null) throw new IllegalArgumentException("Missing stop state for rule " + i);` before `:80` on non-precedence rules (eliminating raw `NPE` at `:103` when `verifyATN == false`).
   - **`ATNDeserializationOptimizer.identifyTailCalls` (`:483-534`) — Step-Budgeted DFS + Cold $O(V + E)$ Reverse-`EPSILON` BFS (`ATNDeserializationColdSupport`):**
     - **Fast normal path (`0 B` extra allocation & `0` extra classloads on 100% of real grammars):** Execute `testTailCallFast` followed by bounded DFS (preserving the exact `TailCallScratch(int)` constructor and 3-arg `testTailCallDfs(ATNState, boolean, TailCallScratch)` signature intact for reflective tests `TestATNSerializationAndOptimizer.java:422-443` and detached-state negative tests `TestConcurrentIntIntMapAndCollections.java:556-563`, e.g., via a separate bounded helper or `remainingSteps = Integer.MAX_VALUE` default, plus `1 << 30` capacity-doubling guard in `TailCallScratch.markVisited`) under a cumulative ATN-wide step budget `stepBudget = Math.max(256, stateCount * 2)`. Real grammars (`Java.g4`, `GroovyParser`) resolve every 2-hop block chain in a handful of steps without ever loading `ATNDeserializationColdSupport` or allocating full-ATN CSR arrays!
     - **Adversarial fallback (`ATNDeserializationColdSupport.identifyTailCallsReverseBfs`):** Only when cumulative DFS steps exceed `stepBudget`, delegate to an exact $O(V + E)$ reverse-`EPSILON` BFS that:
       1. **Strictly excludes `u instanceof RuleStopState`** (and already-bad states `u`) when building reverse adjacency edges — critical because `wirePostEdgeGraph` attaches derived `RuleStopState → callerFollow` epsilon edges that forward DFS (`:617-619`) terminates on and never traverses!
       2. Seeds the reverse BFS from all non-`RuleStopState` bad states (`!u.onlyHasEpsilonTransitions()` or carrying any transition with `serializationType != Transition.EPSILON`), marking reverse-reachable states `false` (`1`) and all remaining canonical states `true` (`2`).
       3. Maintains separate lazy caches `rawTailCache` (`s.transitions`) and `optTailCache` (`s.optimizedTransitions`), aliasing `optTailCache = rawTailCache` whenever no state has `isOptimized()`.
       4. During CSR construction, marks any state `u` with a non-canonical `EPSILON` target (`sn < 0 || sn >= stateCount || states.get(sn) != target`) as `NEEDS_DFS` and reverse-propagates `NEEDS_DFS`, so **only** `RuleTransition.followState`s that can actually reach a detached/negative state delegate back to `testTailCallDfs` (preserving exact `IAE` parity on reachable negative states without ever throwing on unreachable states!).

### 7.2 Public / Protected ABI & JLS §15.12.2.5 Overload-Ambiguity Proof

- **Strict ABI Superset (`me.sunlan:4.13.2.24` ∪ `tvl:4.9.0` ∪ additive `org.antlr:4.13.2`):**
  - Every `public`, `protected`, and test-visible package-private member on `ATNDeserializer` (`SERIALIZED_VERSION = 3` non-`ConstantValue`, `SERIALIZED_UUID = ADDED_UNICODE_SMP`, reflective `BASE_SERIALIZED_UUID`/`ADDED_LEXER_ACTIONS`/`ADDED_UNICODE_SMP`/`SUPPORTED_UUIDS`, `UnicodeDeserializer`, `UnicodeDeserializingMode`, `getUnicodeDeserializer`, and all 14 `public`/`protected` ctors & methods) and `ATNSerializer` remains 100% intact.
  - All subclass overrides of `stateFactory`, `edgeFactory`, `lexerActionFactory`, `markPrecedenceDecisions`, `verifyATN`, and `checkCondition` execute identically across legacy v3, `ADDED_VARINT32_ENCODING`, and ATN v4.
- **JLS §15.12.2.5 `deserialize(null)` Source-Compatibility Proof:**
  - `ATNDeserializer` **already** defines both `deserialize(@NotNull String)` (`:185`) and `deserialize(@NotNull char[])` (`:203`) in `4.13.2.24`. Because `String` and `char[]` are unrelated reference types, untyped `deserializer.deserialize(null)` is **already** a compile-time ambiguity error today. Adding `deserialize(@NotNull int[])` introduces **zero new source ambiguity** and **zero binary incompatibility** (`([I)Lorg/antlr/v4/runtime/atn/ATN;`).
  - Conversely, `ATNSimulator` (`ATNSimulator.java:116`) currently exposes only the deprecated single-overload `deserialize(char[])`; we **explicitly DO NOT overload `ATNSimulator.deserialize(int[])`** because doing so would introduce a brand-new `ATNSimulator.deserialize(null)` source ambiguity!
- **JPMS & Packaging:** Zero new public packages, zero shaded/external dependencies, `Automatic-Module-Name` unchanged across all published JARs.

---

## 8. Master Proposal Matrix, Phased Execution Schedule, Behavioral Change Register & Verification Gates

### 8.1 Master Proposal Matrix (`L1`–`L12`)

| ID | Priority | Phase | Dependencies | Scope & Summary | Zero-Regression Guarantee |
| :--- | :---: | :---: | :---: | :--- | :--- |
| **`L1`** | **P0** | Phase 1 | None | Extract active post-wire routines & `markPrecedenceDecisions` body from `ATNDeserializer` (`989 → ~855` LOC) to `ATNDeserializationOptimizer` (`~750` LOC) and cold-only routines (`generateRuleBypassTransitions`, `resolveLegacyLexerActions`, reverse-`EPSILON` BFS) to `ATNDeserializationColdSupport` (`~215` LOC); centralize shared package-private `require*`/`resolve*`/`MAX_ARRAY_SIZE`/`SetIndexTable` helpers; extract `finalizeDeserializedATN`; replace `UUID.fromString` with `new UUID(msb, lsb)`; extract `ATNSerializer.serializeLexerActions` and remove `ATNDeserializer$3` & `ATNSerializer$3` `$SwitchMap`. | **`−1` classload** on legacy v3 lexers with actions & Cold Tool lexer builds (`0` delta on pure parsers); `+0` cold collaborator loads; `−~96` `<clinit>` allocs; `0` hot-path edits. |
| **`L2`** | **P0** | Phase 1 | `L1` | Harden legacy v3 `ATNDeserializer`, non-mutating `ATNSerializer.decode`, `ATNDeserializationOptimizer`, & `ATNDeserializationColdSupport` (`requireCountRemaining`, `< 0` ordinal & set-interval checks, `LoopEndState.loopBackState` type check, duplicate decision/`RuleStopState` checks, `LEXER` `ActionTransition.actionIndex` verify, `markPrecedenceDecisions` lazy `BitSet`, bypass `endState == null`/overflow guards, step-budgeted `identifyTailCalls` + `RuleStopState`-excluded reverse-`EPSILON` BFS fallback, `TailCallScratch` overflow guard) + legacy v3 `ActionTransition.actionIndex == 0xFFFF → -1` decode fix. | Cold deserialization checks only; `0 B` extra alloc on real grammars in `identifyTailCalls`; `0.00%` warm delta; fixes `checkDeserializationIsStable` idempotency and defeats DoS amplification. |
| **`L5`** | **P0** | Phase 2 | None | Migrate internal `ATN.ll1Overflow` from 16+16 `ConcurrentHashMap<Integer, Integer>` to 64-bit `ConcurrentHashMap<Long, Integer>` across `ATN`, `ATNLl1TableSupport`, `ATNStaticSummary`, and all 10 sites + 4 aggregate/view filters in `ConcurrentIntIntMapView` (`+0` LOC on `ATN` & `ATNStaticSummary`), and fix `ATNLl1TableSupport.ensureLl1Dense` `long strideL` overflow. | `ATN.Ll1Table.probe` untouched; `ll1Overflow == null` on `99.99%` of grammars (`0.00%` warm delta). |
| **`L6`** | **P0** | Phase 2 | None | Add lock-free TOCTOU-safe `StaticLL1Analyzer.isWithinBudget(ATN)` + `isWithinBudgetCounts(...)` (called before `synchronized (atn.ll1Lock)` in `ATNLl1TableSupport.computeStaticSummarySlow` and re-checked after `snapshotStates`) with DoS-safe caps (`maxTok <= 65_535`, `4 MiB`/rule-table, `16 MiB` `stateNextBits`, `24 MiB` combined); keep `computeStateNextBits` strictly `@NotNull` and `seed` `void` early-return. | 4 integer comparisons once during cold `<clinit>`; zero lock contention on over-budget ATNs; `0.00%` warm delta. |
| **`L7`** | **P1** | Phase 2 | None | Add confinement-safe `private ConcurrentContextInterner.initEmptyChildrenUnpublished(int)` invoked exclusively by `initForATN` before `atn.contextCache` volatile publish. | Eliminates `copied[]` (`512 KiB–1 MiB`) & `262,144` fences at `100k` states; faster cold init on ALL grammars! |
| **`L8`** | **P1** | Phase 2 | None | Pre-size `Utils.join(T[], String)` for `String[]` bounded by `Utils.MAX_ARRAY_SIZE` with 1-element zero-`StringBuilder` fast path and exact `null → "null"` parity. | Eliminates `~16` `StringBuilder` doublings (`~4 MiB` garbage) on multi-segment `_serializedATN` `<clinit>`. |
| **`L9`** | **P1** | Phase 2 | `L2` | Fix secondary fixed-width & `Integer.MAX_VALUE` ceilings: `ParserInterpreter`/`MSLLParserInterpreter` `65535 → Integer.MAX_VALUE`; `ATNConfig` 24-bit `alt` check in `verifyATN` + `freezeAndFinalize` (`+0` LOC on `ATN.java`); `PredicateRuntimeSymbolResolver` & `StructuralTokens` vocabulary-clamped token loops; `MsllEventArena` 28-bit payload check; `LexerKeywordTable` cold ctor `Short.MAX_VALUE` check; optional `LexerPredEdgeTable` dense-state cap. | `0.00%` generated parser/lexer hot-path overhead. |
| **`L3`** | **P0** | Phase 3 | `L1`, `L2`, `L5`, `L6` | Add `ADDED_VARINT32_ENCODING` UUID (`E1B74A2C-9D38-4F61-8A54-7C2E91D03B65`), forward-extensible `isFeatureSupported(ADDED_VARINT32_ENCODING, uuid)` header-only shift dispatch in `ATNDeserializer.deserializeMutating`, and section-decomposed (`S3776 <= 15`) cold `ATNVarint32Deserializer` implementing canonical zero-`\u0000` 31-bit **Scheme B-31** (distinct signed vs. non-negative readers), unified set section, SMP detection, and exact-EOF check. | **`+0` classloads** on legacy v3 (`JVMS §4.10.1.2`); exact same legacy shift count; lands strictly after runtime OOM/aliasing hardening (`L5`, `L6`). |
| **`L4`** | **P0** | Phase 3 | `L1`, `L3` | Add exact necessary-and-sufficient auto-promotion predicate ($O(1)$ entry pre-check + mid-pass `long nedges` & `> 0x10000L` set abort + single-pass `promoteVarint32` + `set.getMinElement() >= Token.EOF` check) to `ATNSerializer.serialize()`, non-mutating strict-whitelist `decode(char[])` dispatch, and section-decomposed (`S3776 <= 15`) cold `ATNVarint32Serializer` (reusing `SetIndexTable`, distinct signed vs. non-negative writers + `decode()` parity). | `100%` byte-identical legacy v3 output; **`+0` classloads** on legacy v3; zero extra pass. |
| **`L10`** | **P1** | Phase 4 | `L1`, `L2`, `L5`, `L6` | Add `ATNDeserializer.deserialize(int[])`, `decodeIntsEncodedAs16BitWords`, `encodeIntsWith16BitWords` (`@since 4.13.2.25`) backed by section-decomposed (`S3776 <= 15`) cold `ATNv4Deserializer` (hardened bounds, trailing-padding tolerance, `isPrecedenceRule`, `modeToDFA`, lexer SMP detection on sets + `Atom`/`Range`). | **`+0` classloads** on legacy v3 (`JVMS §4.10.1.2`); zero new `deserialize(null)` ambiguity. |
| **`L11`** | **P2** | Phase 4 | `L10` | Add version-`4` `.interp` detection (`"4".equals(elements[0].trim())`) in `InterpreterDataReader.parseFile(...)` delegating to `deserialize(int[])`, updating `@throws` Javadoc at `:83`. | 1 string compare on cold `.interp` read; `0` overhead on v3 `.interp`. |
| **`L12`** | **P0** | Phase 4 | `L1`–`L11` | Land complete verification suite: `U20b` (`AtnStatesSizeMoreThan65535`, `TokenType0xFFFF`), `-split-parser` `> 65,535`-state & varint32 `.interp` round-trip gates, Scheme B-31 boundary/zero-`\u0000` tests, real `org.antlr:4.13.2` v4 interop tests, `10,000`-mutation fuzz suite, `TestHppcApiBoundary` registration (all 4 cold collaborators), `-verbose:class` classload test, and 3-JDK (`8/17/25`) performance gates. | Authoritative merge gate enforcing `>= 1.00×` cold & warm parity across JDK 8, 17, and 25. |

### 8.2 Phased Execution Schedule (Exact 1-to-1 Bijection With `L1`–`L12`, Independently Ship-Safe & Revertible)

- **Phase 1 — Zero-Classload Modular Refactor & Legacy Wire Hardening (`L1`, `L2`):** Pure structural decomposition (`ATNDeserializer` `989 → ~855` LOC, `ATNDeserializationOptimizer` `641 → ~750` LOC, cold-only `ATNDeserializationColdSupport` `~215` LOC), centralized shared helpers, `$SwitchMap` removal (`-1` classload on lexers with actions), `new UUID(msb, lsb)`, legacy wire & non-mutating `decode()` bounds/topology hardening, `markPrecedenceDecisions` lazy `BitSet`, step-budgeted `identifyTailCalls` + `RuleStopState`-excluded reverse-`EPSILON` BFS fallback, and legacy `ActionTransition.actionIndex == 0xFFFF → -1` fix *(standalone-safe: zero existing tests assert `actionIndex == 65535`)*. *Gate:* Full OpenJDK 8 reactor (`./test.sh`) green + `javap` confirms `ATNDeserializer$3` and `ATNSerializer$3` gone + `0` `CONSTANT_InvokeDynamic` + `0` `ATNDeserializationColdSupport` loads on default `Java.g4`.
- **Phase 2 — Large-ATN Runtime Soundness & Cold-Init Scaling (`L5`, `L6`, `L7`, `L8`, `L9`):** Land runtime hardening **strictly before** widening the wire protocol so no intermediate OOM or aliasing window can ever exist! Fix `ATN.ll1Overflow` 64-bit keys, `ensureLl1Dense` `long strideL`, and all 10 `ConcurrentIntIntMapView` sites; add `StaticLL1Analyzer` DoS-safe memory/overflow guards + lock-free TOCTOU-checked `isWithinBudget`; add `private ConcurrentContextInterner.initEmptyChildrenUnpublished`; add `MAX_ARRAY_SIZE`-safe pre-sized `Utils.join`; close `PredicateRuntimeSymbolResolver`, `StructuralTokens`, `ParserInterpreter`, `ATNConfig`, `MsllEventArena`, `LexerKeywordTable`, and `LexerPredEdgeTable` ceilings. *Gate:* `100,000`-state + `tokenType == 65,535` + `tokenType == 70,000` + `maxTokenType == Integer.MAX_VALUE` synthetic runtime tests pass cleanly with bounded heap, zero lock contention, and faster cold init on all grammars.
- **Phase 3 — Zero-`\u0000` Scheme B-31 Varint32 Wire Protocol (`L3`, `L4`):** Land `ADDED_VARINT32_ENCODING` on top of the already hardened runtime: section-decomposed `ATNVarint32Deserializer` & `ATNVarint32Serializer` (signed vs. non-negative split, shared `SetIndexTable`, exact-EOF check), forward-extensible `isFeatureSupported(ADDED_VARINT32_ENCODING, uuid)` dispatch in `ATNDeserializer` & non-mutating strict-whitelist `ATNSerializer.decode`, `IntervalSet.getMinElement() >= Token.EOF` check, and exact auto-promotion predicate in `ATNSerializer.serialize`. *Gate:* Legacy v3 byte-identity verified across all existing grammars & `TestATNDeserializerAndLegacyUuids:194`; `ATNVarint32*` never loaded on `Java.g4`.
- **Phase 4 — Read-Only ATN v4 Interop & Authoritative Multi-JDK Verification (`L10`, `L11`, `L12`):** Land `ATNv4Deserializer`, `ATNDeserializer.deserialize(int[])` + 16-bit-word helpers, `InterpreterDataReader` v4 `.interp` support, upstream `U20b` (`AtnStatesSizeMoreThan65535`, `TokenType0xFFFF`), `-split-parser` `> 65,535`-state & varint32 `.interp` round-trip tests, real `org.antlr:4.13.2` v4 interop fixtures, `10,000`-mutation fuzz suite, `TestHppcApiBoundary` updates (all 4 cold collaborators), `-verbose:class` proof, and 3-JDK (`8/17/25`) isolated-JVM performance campaign.

### 8.3 Behavioral Change Register

Every intentional behavioral delta introduced by `L1`–`L12` is explicitly registered below:

| ID | Affected Behavior | Prior Behavior (`56f9b5e28`) | New Behavior | Impact & Rationale |
| :--- | :--- | :--- | :--- | :--- |
| **`BC-1`** | Overflow ATN serialization (`numStates > 65,535`, `nedges > 65,535`, `maxTokenType > 65,535`, `atom(70000)`, etc.) | Threw `UnsupportedOperationException` (`ATNSerializer.java:493`). | Auto-promotes to `ADDED_VARINT32_ENCODING` and round-trips losslessly. | Fixes `AtnStatesSizeMoreThan65535`. Update `TestATNSerializationAndOptimizer.java:166-173` to verify overflow round-trip and assert `UOE` on truly invalid values (`< -1` / `maxTokenType = -1`). Note: overflow ATNs require an upgraded `me.sunlan` runtime (older runtimes could not serialize them at all). |
| **`BC-2`** | Sentinel-aliased `0xFFFF` (`65,535`) fields (e.g., `LexerTypeAction(65535)`, `ruleToTokenType[r] = 65535`, `ruleIndex = 65535`) | Passed `ATNSerializer` and silently deserialized as **`-1` (`Token.EOF`)**! | Auto-promotes to `ADDED_VARINT32_ENCODING` and round-trips faithfully as literal `65,535` (distinct from `-1`). | Fixes silent corruption bug (`TokenType0xFFFF`). |
| **`BC-3`** | Legacy v3 `ActionTransition.actionIndex == -1` round-trip | Serialized `-1 → 0xFFFF`, then deserialized as `65535` (`ATNDeserializer.java:432,915`). | Legacy v3 decodes `Transition.ACTION` `arg2 == 0xFFFF → -1` before `edgeFactory`. | Fixes latent legacy corruption and guarantees `serialize(deserialize(serialize(A))) == serialize(A)` idempotency. |
| **`BC-4`** | `ATNSerializer.decode(char[])` on `ADDED_VARINT32_ENCODING`+ | Rejected unknown UUID with `UnsupportedOperationException`. | Non-destructively inspects header UUID, dispatches `ADDED_VARINT32_ENCODING`+ to `ATNVarint32Serializer.decode(this, data, uuid)` (emitting the standard dump format with raw signed `ruleToTokenType` `-1` / `65535`), preserves strict `SERIALIZED_UUID` whitelist for legacy v3, and enforces header/bounds safety on both paths. | Required for `ATNSerializer.getDecoded(...)` and `TestATNDeserialization.checkDeserializationIsStable` on overflow ATNs. |
| **`BC-5`** | Extreme parser ATNs exceeding `StaticLL1Analyzer` DoS-safe caps (`maxTok > 65,535`, `nRules * words > 4 MiB`, `nStates * words > 16 MiB`, or combined `4 * nRules * words + nStates * words > 24 MiB`) | Attempted unbounded allocation → `OOM` or `NegativeArraySizeException`. | `StaticLL1Analyzer.isWithinBudget(atn)` returns `false` lock-free; `buildSummary` returns `null` and parser falls back transparently to live DFA / `LL1Analyzer` with zero `ll1Lock` contention. | Eliminates DoS heap amplification (`> 6,000×`) and OOM crashes on crafted or extreme parser ATNs with zero semantic change. |
| **`BC-6`** | Package-private `ATN.ll1Overflow` map key type, `ensureLl1Dense` `stride`, & legacy `protected ATN.LL1Table` view (`ConcurrentIntIntMapView`) | `ConcurrentHashMap<Integer, Integer>` (`(decision << 16) + token`), silently aliasing `> 65,535` decisions/tokens; `ensureLl1Dense` overflowed `Integer.MAX_VALUE + 1` to `stride = 1`. | `ConcurrentHashMap<Long, Integer>` (`(decision << 32) \| (token & 0xFFFFFFFFL)`); `ensureLl1Dense` uses `long strideL` → `EMPTY_LL1_DENSE` when `strideL > 4 MiB`. Entries with `decision > 65,535` or `token > 65,535` (or negative `token`) live in internal `ll1Overflow` and are consistently omitted from the legacy 16+16 `protected ATN.LL1Table` view (`snapshotEntries`, `size`, `isEmpty`, `containsValue`). | Internal field only (`protected ATN.LL1Table` ABI preserved 100%); updates 1 test line (`TestParserATNSimulatorBranchesAndClosure.java:238`). |
| **`BC-7`** | Malformed ATN wire inputs (truncated varints/v4/`decode()`, trailing garbage on varint32, negative ordinals/counts, `nedges * 6` overflow, inverted/negative set intervals, out-of-range lexer `ActionTransition.actionIndex`, self-cyclic `LoopEndState`, duplicate decisions/precedence loops, missing bypass stop state) | Threw raw `AIOOBE`, `NPE`, `NegativeArraySizeException`, `OOM`, or incurred quadratic `BitSet`/DFS amplification. | Deterministically throws `IllegalArgumentException` / `IllegalStateException` / `UnsupportedOperationException` in `< 5 ms`. | Security & robustness hardening across all 3 wire formats and `ATNSerializer.decode`. |
| **`BC-8`** | `InterpreterDataReader.parseFile(...)` on upstream v4 `.interp` files | Failed `val < 0 \|\| val > 0xFFFF` or `version != 3`. | Detects leading `"4"` and ingests via `ATNDeserializer.deserialize(int[])`. | Additive interoperability; v3 `.interp` handling unchanged. |
| **`BC-9`** | Secondary runtime fixed-width & `Integer.MAX_VALUE` ceilings (`L9`): `ParserInterpreter`/`MSLLParserInterpreter` synthetic `maxSym`, `ATNConfig` 24-bit `alt`, `PredicateRuntimeSymbolResolver`, `StructuralTokens`, `MsllEventArena` 28-bit `payload`, `LexerKeywordTable` ctor `short`, `LexerPredEdgeTable` dense-state cap | Synthetic ATNs with `maxTokenType <= 0` capped `maxSym = 65535`; `alt >= 2^24`, `payload >= 2^28`, and direct `LexerKeywordTable` `tokenType > 32,767` silently corrupted packed bits; `maxTokenType == Integer.MAX_VALUE` caused infinite loops / OOM in `PredicateRuntimeSymbolResolver` and `StructuralTokens`. | `maxSym` defaults to `Integer.MAX_VALUE`; `alt > 0xFFFFFF` throws **`IllegalStateException`** when `verifyATN == true` (`verifyATN`) and **`IllegalArgumentException`** when `verifyATN == false` (`freezeAndFinalize`); `PredicateRuntimeSymbolResolver` & `StructuralTokens` clamp to `Vocabulary.getMaxTokenType()` & safe cap; `MsllEventArena` & `LexerKeywordTable` throw `IllegalArgumentException`; `LexerPredEdgeTable` falls back cleanly past dense cap. | Eliminates silent bit-packing corruption, infinite loops, and OOM at `0.00%` hot-path cost. |

### 8.4 Verification, Testing & 3-JDK Zero-Regression Merge Gates (`L12`)

Every phase MUST satisfy all applicable gates below before merge:

1. **Scheme B-31 Codec & Auto-Promotion Unit Suite (`runtime/Java/test/org/antlr/v4/runtime/atn/`):**
   - Exact round-trip + `c != '\u0000'` across all tier boundaries: `-1`, `0`, `1`, `125`, `126`, `2,045`, `2,046`, `32,765`, `32,766`, `65,533`, `65,534`, `65,535`, `65,536`, `0x10FFFF`, `0x3FFF7FFD`, `0x3FFF7FFE`, `0x40000000`, `Integer.MAX_VALUE`; assert `UnsupportedOperationException` on `-2`, `Integer.MIN_VALUE`, non-sentinel `-1` on promoted ATNs, and `IntervalSet` containing `minElement < Token.EOF` (`[-5..-1]`); assert `IllegalArgumentException` on trailing extra chars in `ADDED_VARINT32_ENCODING` payloads.
   - **Legacy v3 Byte-Identity Boundary Proof:** Assert bit-for-bit equality against legacy v3 (`ADDED_UNICODE_SMP`) for: (a) `numStates = 65,535` (with `nedges <= 65,535`), (b) `maxTokenType = 65,535`, (c) BMP `IntervalSet` containing `0xFFFE`/`0xFFFF` (`~'\n'`), (d) SMP `IntervalSet` containing `U+10FFFF` (whose low 16-bit halfword is `0xFFFF`), (e) `ActionTransition.actionIndex = -1`, and (f) `40,000` BMP + `25,536` SMP = `65,536` combined sets (`max setIndex = 65,535`). Assert auto-promotion to `ADDED_VARINT32_ENCODING` + idempotent double round-trip (and non-mutated `ATNSerializer.decode` input array!) for `numStates = 65,536`, `nedges = 65,536` (with `< 30,000` states), `LexerTypeAction(65535)`, `ruleToTokenType = 65535`, `ruleIndex = 65535`, `ActionTransition.actionIndex = 65535`, `maxTokenType = 0x10FFFF`, and `atom(70000)`.
   - **Protected Hook Subclass Test:** Custom `ATNDeserializer` subclass overriding `stateFactory`, `edgeFactory`, `lexerActionFactory`, `markPrecedenceDecisions`, `verifyATN`, and `checkCondition` verified across **all 3** wire formats (legacy v3, varint32 v3, ATN v4).
   - **`L5` / `L6` / `L8` / `L9` Unit Proofs:** Verify `ATN.ll1Overflow` + `ConcurrentIntIntMapView` (`get`, `put`, `remove`, `size`, `isEmpty`, `containsValue`, `entrySet`) with both `<= 65,535` and `> 65,535` decisions/tokens (including dense `10 × 100,001`) and `ensureLl1Dense` at `maxTokenType = Integer.MAX_VALUE`; verify `StaticLL1Analyzer.isWithinBudget` lock-free return, TOCTOU `isWithinBudgetCounts`, and `computeStateNextBits` `@NotNull` contract; verify `PredicateRuntimeSymbolResolver` and `StructuralTokens` at `maxTokenType = Integer.MAX_VALUE`; verify `Utils.join` (`0`, `1`, `23` segments, `null` elements, `null` separator); verify `identifyTailCallsReverseBfs` parity against `testTailCallDfs` on `RuleStopState` return edges, `raw` vs `optimized` divergence, epsilon cycles, diamonds, and detached negative states.
2. **Upstream Parity End-to-End Tests (`U20b`), `-split-parser` & `.interp` Round-Trip + Real `org.antlr:4.13.2` v4 Interop:**
   - **`AtnStatesSizeMoreThan65535` (`tool/test`):** `1,024` lexer rules × `78`-char unique literals (`> 80,000` ATN states) compiled, javac-compiled, and executed end-to-end, verifying multi-segment `_serializedATN`, `FlatLexerTable`, and `TokenList`.
   - **`TokenType0xFFFF` (`tool/test`):** `A : 'a' -> type(65535); B : 'b' -> type(-1);`, verifying `'a'` emits type `65535` (never `-1`) and `'b'` emits `-1` across both eager-line and line-free `TokenList` paths.
   - **`-split-parser` `> 65,535`-State Parser Gate (`tool/test`):** Compile and run a synthetic `> 65,535`-state parser grammar with `-split-parser`, verifying multi-segment `_serializedATNSegment0..N` + `Utils.join` inside `<P>DFA` and `0 B` ATN constant-pool leakage into `<P>.class`.
   - **Varint32 `.interp` Round-Trip Gate (`tool/test`):** Generate `.interp` via `InterpreterDataGenerator` on an `ADDED_VARINT32_ENCODING` grammar (`> 65,535` states / `TokenType0xFFFF`) and re-ingest via `InterpreterDataReader.parseFile(...)`, asserting exact runtime execution parity.
   - **Real `org.antlr:4.13.2` v4 Fixtures:** Checked-in compact fixtures generated by real `org.antlr:antlr4:4.13.2` (lexer with modes/actions/BMP+SMP sets/EOF, parser with precedence/nonGreedy/predicates/loops, `> 65,535`-state ATN, and `.interp` file) verified through `deserialize(int[])`, `decodeIntsEncodedAs16BitWords` (`trimToSize = false` AND `true`), `encodeIntsWith16BitWords`, `InterpreterDataReader`, `LexerInterpreter`, and `ParserInterpreter` (including `hasUnicodeSMPTransitions() == true`).
3. **Adversarial Untrusted-Wire Security & Fuzz Suite:**
   - Exact exception-order checks (`new char[0]` → `IAE`, `new char[]{4}` & `new char[]{(char) 99}` → `UOE`, `new char[]{3}` → `IAE`, `decode(new char[]{4})` → `UOE`, `decode(baseUuidPayload)` → `UOE`, `new int[]{3}` → `UOE`, `(int[]) null` → `NPE`).
   - Targeted DoS/corruption payloads (`< 5 ms`, zero `OOM`/`AIOOBE`/`NegativeArraySizeException`/`NPE`): `\u0000` varint lead/continuation, truncated 2-word/3-word varints, overlong 3-word varints (`[0xFFFE, 0x0001, 0x0001]`), trailing garbage on `ADDED_VARINT32_ENCODING`, truncated `decodeIntsEncodedAs16BitWords`, `encodeIntsWith16BitWords` on `-2` & `Integer.MAX_VALUE`, `nstates = 1_000_000_000`, `nedges = 357_913_942`, `nlexerActions = 715_827_883`, `nintervals = -1`, `maxTokenType = Integer.MAX_VALUE`, crafted `32 KiB` `StaticLL1Analyzer` heap-amplification payload (`maxTok = 65_535, nRules = 8,183` confirming `isWithinBudget == false` and `< 5 ms`!), crafted `50,000`-state duplicate precedence `StarLoopEntryState` payload, crafted epsilon-chain `identifyTailCalls` payload (triggering `stepBudget` → `identifyTailCallsReverseBfs` in `< 5 ms`!), missing stop state with `generateRuleBypassTransitions = true && verifyATN = false`, out-of-range lexer `ActionTransition.actionIndex`, inverted/negative SMP set intervals, negative ordinals, self-cyclic `LoopEndState.loopBackState`, duplicate decisions, duplicate `RuleStopState`, and `10,000` deterministic seeded mutations across all 3 formats + `decode()`.
4. **Static Bytecode, ABI, Javadoc & Zero-Extra-Classload Proof:**
   - `javap -v` confirms Java 8 classfile major `52`, `0` `CONSTANT_InvokeDynamic`, `0` `$SwitchMap` (`ATNDeserializer$3` and `ATNSerializer$3` absent).
   - Register `ATNDeserializationColdSupport.class`, `ATNVarint32Deserializer.class`, `ATNVarint32Serializer.class`, and `ATNv4Deserializer.class` in `TestHppcApiBoundary.java:74-87` (`internalTypes`) to enforce strict package-private encapsulation.
   - Isolated child-JVM `-verbose:class` tests on OpenJDK 8, 17, and 25 confirm **`0` loads** of `ATNDeserializationColdSupport`, `ATNVarint32Deserializer`, `ATNVarint32Serializer`, `ATNv4Deserializer`, `ATNDeserializer$3`, and `ATNSerializer$3` when compiling & deserializing `Java.g4` / `JavaLR.g4`.
   - `mvn javadoc:javadoc` (`0` warnings/errors), `./test.sh` (full OpenJDK 8 reactor with `-ea` and JaCoCo), and `runtime/Java` portable test suite on OpenJDK 8, 11, 17, 21, and 25 (`0` `--add-opens`).
5. **3-JDK (`8 / 17 / 25`) Isolated-JVM Performance Gate (Zero Regression):**
   - **Cold Tool (`Java.g4` / `JavaLR.g4`, isolated JVMs):** Median wall time `<= 1.00×` baseline (`Projected`: neutral to `−1..2 ms` from eliminating `ATNSerializer$3` + `UUID.fromString`).
   - **Cold Runtime ATN Deserialization (`JavaParser` + `JavaLexer` `<clinit>`, isolated JVMs):** Median wall time & `ThreadMXBean` allocated bytes `<= 1.00×` baseline (`Projected`: neutral to slight improvement from `L1` + `L7` + `L8`).
   - **Warm Runtime (`RealCorpusBench`, `GroovyParseHarness`, `RuntimeHotPathJmhBenchmark -prof gc`):** **`0.00%` delta** on throughput, allocation (`B/op`), and JOL `0.17` retained heap (`+0 B` on every class).
   - **Large-ATN Scaling Benchmark:** `100,000`-state lexer deserialization + `initForATN` completes in `< 50 ms` (`Projected`) with bounded `ConcurrentContextInterner` retained heap (`<= 512 KiB` COOPS / `<= 1 MiB` Non-COOPS).

---

## 9. Explicit Rejections & Non-Goals Registry (Non-Normative Context)

| ID | Rejected Alternative | Reason for Rejection |
| :--- | :--- | :--- |
| **`R1`** | Replacing default ATN v3 with upstream ATN v4 (`SERIALIZED_VERSION = 4`) | Inflates `Java8Parser` Modified UTF-8 `_serializedATN` by **`+19.4%`**, adds an untrimmed `int[]` (`4×` char width) allocation to every recognizer `<clinit>`, drops `sllStates` and `leftFactored` metadata, and breaks `me.sunlan`/`tvl:4.9.0` wire compatibility for the `99.9%` of grammars that fit in v3. |
| **`R2`** | Auto-promoting on "any value `>= 65,534`" (naive `0xFFFE` threshold across all fields) | Falsely promotes ordinary BMP lexers containing `~'\n'` (`11..65535`) or literal `'\uFFFE'`/`'\uFFFF'` transitions, plus existing tests (`TestATNDeserializerAndLegacyUuids.java:194`, `TestAtnDeepBranchProbes.java:237, 261`), needlessly loading `ATNVarint32Serializer`/`ATNVarint32Deserializer` on normal grammars. |
| **`R3`** | Blindly scanning serialized `IntegerList data[9..n-1]` for `raw >= 0xFFFE` | Breaks on every SMP grammar (`U+10FFFE`/`U+10FFFF` split into low 16-bit `0xFFFE`/`0xFFFF` words) and every grammar with `ruleIndex == -1` (pre-encoded as `0xFFFF`), causing mass false promotions. |
| **`R4`** | Roadmap `A7`'s single-prefix `w0 == 0xFFFF` 3-word escape (`doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md:861`) | Mathematically incomplete: two 15-bit trailing words carry only 30 bits (`2^30`), failing to represent `0x40000000..0x7FFFFFFF`. Replaced cleanly by **Scheme B-31** (`w0 ∈ {0xFFFE, 0xFFFF}`). |
| **`R5`** | Adding `ATNSimulator.deserialize(int[])` overload | Unlike `ATNDeserializer` (which already overloads `String` and `char[]`), `ATNSimulator` currently has only `deserialize(char[])` (`ATNSimulator.java:116`), so overloading it would create a brand-new `ATNSimulator.deserialize(null)` compile-time ambiguity under JLS §15.12.2.5. |
| **`R6`** | Routing `ATNDeserializer.deserialize(char[])` to `ATNv4Deserializer` when `data[0] == 4` | Breaks existing v3 contract verified by `TestATNDeserializerAndLegacyUuids.java:350` (`deserialize(new char[] { 4 })` and `deserialize(new String(new char[] { (char) 99 }))` must throw `UnsupportedOperationException(InvalidClassException)`). External UTF-16 v4 strings are cleanly decoded via `deserialize(decodeIntsEncodedAs16BitWords(chars))`. |
| **`R7`** | Making `ATNDeserializationColdSupport`, `ATNVarint32Deserializer`, `ATNVarint32Serializer`, or `ATNv4Deserializer` `public` or adding an opt-in `Target.supportsAtnV4()` codegen flag | Internal wire codecs and cold fallbacks belong behind package-private encapsulation (`TestHppcApiBoundary`); automatic overflow promotion solves `> 65,535` states/edges and `TokenType0xFFFF` out of the box with zero CLI flags and `0.00%` overhead on legacy v3, while read-only `deserialize(int[])` covers v4 interop cleanly without maintaining two divergent codegen emitters. |
| **`R8`** | Emitting `ATN v4` write support (`ATNv4Serializer`) | Out of scope: compiled external v4 parsers already cannot link against `me.sunlan` runtime constructors, and `ADDED_VARINT32_ENCODING` strictly dominates ATN v4 on Modified UTF-8 density, cold startup allocation, and `sllStates`/`leftFactored` fidelity. |
| **`R9`** | Widening `ATNConfig` (`24 B` → `32 B`) or `TokenList` (`8 B/token`) to support `> 16M` alts or `> 65,533` packed token types | Would regress JOL layout and cache-line density on `100%` of normal grammars; `TokenList` already falls back gracefully to `CommonToken` (`32-bit int`) above `65,533`, and `16,777,215` alternatives in a single decision is guarded cleanly at cold ATN verification & finalization (`L9`). |
