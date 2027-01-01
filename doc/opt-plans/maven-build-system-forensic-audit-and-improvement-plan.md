# Maven Build System Forensic Audit & Improvement Plan (`me.sunlan/antlr4`)

- **Repository / Branch:** `daniellansun/antlr4` (`opt`)
- **Audited Baseline Commit:** `2cbc9f10f` (`4.13.2.25-SNAPSHOT`; latest released tag: `4.13.2.24`)
- **Authoritative CI Baseline:** GitHub Actions Run [`53119928747`](https://github.com/daniellansun/antlr4/actions/runs/53119928747) (12/12 green: Linux + Windows × JDK 8/11/17/21/25 + GraalVM Community 25 JVM & Native Image)
- **Audit Panel:** Maven Core Architecture, Build Performance & DevEx Engineering, Release/OSGi/Supply-Chain Security, and Cross-Platform CI/CD Engineering
- **Status:** Approved (Independent 2-Round Senior Peer Review Sign-Off)

---

## Table of Contents

- [1. Executive Summary & Empirical Baseline](#1-executive-summary--empirical-baseline)
  - [1.1 Strategic Build-Tool Verdict (Why Retain Apache Maven 3.9.x)](#11-strategic-build-tool-verdict-why-retain-apache-maven-39x)
  - [1.2 Reactor Inventory & Empirical CI Baseline (HEAD `2cbc9f10f`)](#12-reactor-inventory--empirical-ci-baseline-head-2cbc9f10f)
- [2. Master Findings & Proposal Matrix (`MB-01` – `MB-28`)](#2-master-findings--proposal-matrix-mb-01--mb-28)
- [3. Correctness, Release Safety & Packaging Verification Gaps (`MB-01` – `MB-07`)](#3-correctness-release-safety--packaging-verification-gaps-mb-01--mb-07)
  - [3.1 `MB-01` — `release.bat` `--dry-run` Silent Upload Override & Dirty-Tree Catch-22](#31-mb-01--releasebat---dry-run-silent-upload-override--dirty-tree-catch-22)
  - [3.2 `MB-02` — Dead `tool` Packaging Assertions on Clean/CI Builds & License Audit Gaps](#32-mb-02--dead-tool-packaging-assertions-on-cleanci-builds--license-audit-gaps)
  - [3.3 `MB-03` — `<doclint>none</doclint>` Hiding ~36 Real Javadoc HTML/Syntax Defects](#33-mb-03--doclintnonedoclint-hiding-36-real-javadoc-htmlsyntax-defects)
  - [3.4 `MB-04` — Compiler Warning Enforcement Gap, 3 Live Warnings & JDK 21/25 `--release 8` Trap](#34-mb-04--compiler-warning-enforcement-gap-3-live-warnings--jdk-2125---release-8-trap)
  - [3.5 `MB-05` — Surefire/Failsafe `argLine` Clobbering, Dead `antlr.testinprocess`, Child-ClassLoader `-ea`, JaCoCo Phase Bug & `test.sh` Drift](#35-mb-05--surefirefailsafe-argline-clobbering-dead-antlrtestinprocess-child-classloader--ea-jacoco-phase-bug--testsh-drift)
  - [3.6 `MB-06` — Frozen `outputTimestamp`, `~/.m2` Doc Hazard, Untested `release.sh` & Rule/Skill Drift](#36-mb-06--frozen-outputtimestamp-m2-doc-hazard-untested-releasesh--ruleskill-drift)
  - [3.7 `MB-07` — GraalVM Native Image `reflect-config.json` Drift & `verify-native-image.sh` Blind Spots](#37-mb-07--graalvm-native-image-reflect-configjson-drift--verify-native-imagesh-blind-spots)
- [4. Build Performance, Incrementalism, Parallelism & Test Execution (`MB-08` – `MB-12`)](#4-build-performance-incrementalism-parallelism--test-execution-mb-08--mb-12)
  - [4.1 `MB-08` — `generate-unicode-data` `fork="false"` Global `SecurityManager` Race & Daemon Leak](#41-mb-08--generate-unicode-data-forkfalse-global-securitymanager-race--daemon-leak)
  - [4.2 `MB-09` — Unconditional Non-Incremental `antrun` Codegen Cascades (`tool` & `perf-testsuite`)](#42-mb-09--unconditional-non-incremental-antrun-codegen-cascades-tool--perf-testsuite)
  - [4.3 `MB-10` — Safe Multi-JVM Test Forking (`forkCount=1C`), Cross-Fork Isolation & Per-Fork JaCoCo Merge](#43-mb-10--safe-multi-jvm-test-forking-forkcount1c-cross-fork-isolation--per-fork-jacoco-merge)
  - [4.4 `MB-11` — Activating `BaseTest.useInMemoryPipeline()` Across Eligible `tool` Suites](#44-mb-11--activating-basetestuseinmemorypipeline-across-eligible-tool-suites)
  - [4.5 `MB-12` — `-T 1C` / `mvnd` Enablement & `maven-build-cache-extension` Contract Specification](#45-mb-12---t-1c--mvnd-enablement--maven-build-cache-extension-contract-specification)
- [5. Dependency Hygiene, POM Cleanliness & Enforcer Hardening (`MB-13` – `MB-18`)](#5-dependency-hygiene-pom-cleanliness--enforcer-hardening-mb-13--mb-18)
  - [5.1 `MB-13` — `plexus-xml:4.0.4:test` Dragging Maven 4 `4.0.0-alpha-9` Artifacts](#51-mb-13--plexus-xml404test-dragging-maven-4-400-alpha-9-artifacts)
  - [5.2 `MB-14` — `dependency:analyze-only` Violations, `-Pjmh` Shade Leak & `slf4j-api` Downgrade](#52-mb-14--dependencyanalyze-only-violations--pjmh-shade-leak--slf4j-api-downgrade)
  - [5.3 `MB-15` — Retiring or Isolating the Dead `antlr4-testgen-maven-plugin` Module](#53-mb-15--retiring-or-isolating-the-dead-antlr4-testgen-maven-plugin-module)
  - [5.4 `MB-16` — Enforcer Guardrail Expansion & `antlr4-maven-plugin` API/Prerequisite Alignment](#54-mb-16--enforcer-guardrail-expansion--antlr4-maven-plugin-apiprerequisite-alignment)
  - [5.5 `MB-17` — Centralizing Dependency/Plugin Management, Stripping `.java` Test Resources & Dead POM Stanzas](#55-mb-17--centralizing-dependencyplugin-management-stripping-java-test-resources--dead-pom-stanzas)
  - [5.6 `MB-18` — `.mvn/jvm.config` & SHA-256-Pinned Maven Wrapper (`mvnw` / `mvnw.cmd`)](#56-mb-18--mvnjvmconfig--sha-256-pinned-maven-wrapper-mvnw--mvnwcmd)
- [6. GitHub Actions CI/CD, Cross-OS Reproducibility & Supply-Chain Hardening (`MB-19` – `MB-25`)](#6-github-actions-cicd-cross-os-reproducibility--supply-chain-hardening-mb-19--mb-25)
  - [6.1 `MB-19` — Codecov Coverage Blindness & External-Fork PR Failure](#61-mb-19--codecov-coverage-blindness--external-fork-pr-failure)
  - [6.2 `MB-20` — Eliminating Redundant Test Rebuilds in Gate G5, `release.bat` & GraalVM + `setup-maven` Fixes](#62-mb-20--eliminating-redundant-test-rebuilds-in-gate-g5-releasebat--graalvm--setup-maven-fixes)
  - [6.3 `MB-21` — Immutable Action SHA Pinning, Dependabot Java-8 Ignores & Maven Cache Hygiene](#63-mb-21--immutable-action-sha-pinning-dependabot-java-8-ignores--maven-cache-hygiene)
  - [6.4 `MB-22` — Runner OS Decoupling (`ubuntu-24.04`, `windows-2025`) & Branch-Protection-Safe Doc Filtering](#64-mb-22--runner-os-decoupling-ubuntu-2404-windows-2025--branch-protection-safe-doc-filtering)
  - [6.5 `MB-23` — Closing Missing CI Gates (`release.sh`, JDK 17/25 `--release 8`, Gradle Relocation, Gate G4 AP/JPMS)](#65-mb-23--closing-missing-ci-gates-releasesh-jdk-1725---release-8-gradle-relocation-gate-g4-apjpms)
  - [6.6 `MB-24` — `.gitattributes` Cross-OS Reproducibility & CI Rule Synchronization](#66-mb-24--gitattributes-cross-os-reproducibility--ci-rule-synchronization)
  - [6.7 `MB-25` — Phase 4 Packaging & Supply-Chain Evolution (`PKG-10/12/19`, SLSA Provenance)](#67-mb-25--phase-4-packaging--supply-chain-evolution-pkg-101219-slsa-provenance)
- [7. Maven 4 Readiness Roadmap (`MB-26` – `MB-28`)](#7-maven-4-readiness-roadmap-mb-26--mb-28)
  - [7.1 `MB-26` — `Antlr4Mojo` Parameter Hygiene & `plexus-build-api` Migration Trade-Off](#71-mb-26--antlr4mojo-parameter-hygiene--plexus-build-api-migration-trade-off)
  - [7.2 `MB-27` — Replacing `plexus-compiler-api` with Java NIO & Auditing `maven-compat` Removal](#72-mb-27--replacing-plexus-compiler-api-with-java-nio--auditing-maven-compat-removal)
  - [7.3 `MB-28` — Structural Maven 4 Compatibility Checklist (Paths, Consumer POM, Takari Replacement)](#73-mb-28--structural-maven-4-compatibility-checklist-paths-consumer-pom-takari-replacement)
- [8. Explicit Non-Goals & Architectural Rejections Registry](#8-explicit-non-goals--architectural-rejections-registry)
- [9. Phased Execution Roadmap & Quantified Impact](#9-phased-execution-roadmap--quantified-impact)
  - [9.1 Wave Schedule (1-to-1 Bijection with Master Matrix)](#91-wave-schedule-1-to-1-bijection-with-master-matrix)
  - [9.2 Projected Wall-Clock & Runner-Minute Savings](#92-projected-wall-clock--runner-minute-savings)
- [10. Behavioral Change & Risk Register](#10-behavioral-change--risk-register)

---

## 1. Executive Summary & Empirical Baseline

Commit `14ab80d66` (`PKG-1..9, 11, 13..18`) and the subsequent Windows/GraalVM CI commits (`b89be10a5`, `8cac48307`, `f2ee590bc`, `3c4a7a5af`) established a strong modern packaging foundation for `me.sunlan/antlr4`: self-contained root POM free of retired `oss-parent:9`, native Sonatype Central Portal publishing (`central-publishing-maven-plugin:0.12.0`), OSGi Core R7/R8 verification under embedded Apache Felix `7.0.5`, single-owner `antlr4-runtime` packaging with Gradle `#30468`-safe relocation on `antlr4-annotations`, zero-bootstrap reactor builds (`MNG-1911`), cross-timezone reproducible builds (`artifact:compare`), and 12/12 green cross-OS/multi-JDK/GraalVM CI verification.

A line-by-line forensic audit at `HEAD 2cbc9f10f`—covering all 8 POMs (`2,208` lines), compiled plugin descriptors in `~/.m2`, `mvn -o dependency:analyze-only`, `help:effective-pom`, `javap` bytecode inspection of `maven-surefire-plugin:3.7.0` / `jacoco-maven-plugin:0.8.16` / `ant:1.10.15`, published JAR/Javadoc artifacts, release scripts, and live CI Run `53119928747` logs—uncovered **28 concrete, verified defects and high-ROI improvements** (`9 P0`, `11 P1`, `6 P2`, `2 P3`).

### 1.1 Strategic Build-Tool Verdict (Why Retain Apache Maven 3.9.x)

Before auditing Maven improvements, the panel evaluated migrating the repository from Maven `3.9.x` to Gradle. The conclusion is an unequivocal **stay on Maven**:

1. **Structural Maven-plugin ownership:** `me.sunlan:antlr4-maven-plugin` is a first-class published `<packaging>maven-plugin</packaging>` artifact tested via `maven-plugin-plugin:3.16.0` (`HelpMojo` + `plugin.xml`) and `takari-lifecycle-plugin:1.13.10` / `takari-plugin-testing:3.1.1`. Gradle has no official Maven-plugin builder or Takari test container equivalent.
2. **JDK 8 baseline vs. Gradle 8/9 daemon floor:** OpenJDK 8 remains the authoritative release and `SecurityManager`/in-process `javac` test baseline, while Gradle 9 requires JDK 17+ for its daemon and Gradle 8.x deprecates JDK 8 daemons without supporting JDK 25.
3. **Amdahl's Law:** In live CI Run `53119928747`, single-fork `tool` testing accounts for **69.0%** of Linux JDK 8 verify time (`56.6 s / 82 s`) and **75.6%** of Windows JDK 8 verify time (`90 s / 119 s`); the 8-module DAG is ~95% serial (`runtime/Java -> tool -> antlr4-maven-plugin`), and `runtime/Java`'s mandatory `-processor NullUsageProcessor` disables Gradle Java incremental compilation on the repository's most frequently modified module.
4. **Release/compliance parity:** Maven natively provides official Sonatype Central Portal publishing, `maven-artifact-plugin:3.7.0` (`check-buildplan` + cross-timezone `artifact:compare`), `maven-enforcer-plugin:3.6.2`, `maven-bundle-plugin:5.1.9`, and direct structural alignment with upstream `antlr/antlr4`, while downstream Gradle consumers (`apache/groovy`, `daniellansun/groovy-parser`, Nextflow) consume published Maven Central artifacts only.

Targeted Maven-native fixes (`MB-08`–`MB-11`, `MB-20`, `MB-22`) capture the entire achievable CI and local speedup at roughly one-seventh the engineering cost of a build-tool migration and with zero release or upstream-alignment risk.

### 1.2 Reactor Inventory & Empirical CI Baseline (HEAD `2cbc9f10f`)

All counts below are directly verified on disk at `HEAD 2cbc9f10f` and from GitHub Actions Run `53119928747` (`12/12` passing):

| Module | Artifact (`me.sunlan:*`) | Packaging | POM LOC | Tracked `.java` (Main / Test) | Live Tests (Run `53119928747`) | Linux JDK 8 + JaCoCo Verify | Windows JDK 8 Verify | Published |
|---|---|---|---:|---:|---:|---:|---:|---|
| `.` (`pom.xml`) | `antlr4-master` | `pom` | 537 | 0 / 0 | 0 | `1.0 s` | `0.3 s` | Yes |
| `runtime/Java` | `antlr4-runtime` | `jar` | 367 | 359 / 209 | `804` unit + `5` IT | `16.3 s` | `18.7 s` | Yes |
| `runtime/JavaAnnotations` | `antlr4-annotations` | `pom` | 34 | 0 / 0 | 0 | `< 0.1 s` | `< 0.1 s` | Yes (relocation) |
| `tool` | `antlr4` (+ `:complete`) | `jar` | 411 | 372 / 184 (+16 gen) | `1,289` (`9` skip) | **`56.6 s`** | **`90.0 s`** | Yes (`jar` + `:complete`) |
| `antlr4-maven-plugin` | `antlr4-maven-plugin` | `maven-plugin` | 276 | 8 / 12 | `46` (`1` skip) | `5.5 s` | `6.6 s` | Yes |
| `runtime-testsuite` | `runtime-testsuite` | `jar` | 84 | 5 / 0 | 0 | `0.1 s` | `0.3 s` | No (`skip=true`) |
| `antlr4-testgen-maven-plugin` | `antlr4-testgen-maven-plugin` | `maven-plugin` | 217 | 1 / 0 | 0 | `0.3 s` | `0.5 s` | No (`skip=true`) |
| `perf-testsuite` | `antlr4-perf-testsuite` | `jar` (+ `-Pjmh`) | 282 | 13 / 2 | `10` | `2.2 s` | `2.5 s` | No (`skip=true`) |
| **Reactor Total** | **8 POMs** | — | **2,208** | **758 / 407 (`1,165` module `src`/`test`; +2 outside = `1,167`)** | **`2,154` (`10` skip)** | **`82.0 s` (`1:22`)** | **`119.0 s` (`1:59`)** | **5 published** |

*(The 2 tracked `.java` files outside module `src`/`test` trees are `runtime/Java/src-templates/org/antlr/v4/runtime/RuntimeVersion.java` and `doc/resources/CaseChangingCharStream.java`.)*

**Full 12-Leg CI Wall-Clock Footprint (Run `53119928747`, HEAD `2cbc9f10f`):**
- **6 Linux jobs (`918 s` / `15.3 min` cumulative):** `test (ubuntu-22.04, 8)` `154 s` (`verify+JaCoCo` `83 s`, Codecov `4 s`, Gate G5 `55 s` = `check-buildplan` `3.1 s` + Pass 1 `24.4 s` + Pass 2 `23.1 s`), `JDK 11` `141 s`, `JDK 17` `129 s`, `JDK 21` `144 s`, `JDK 25` `147 s`, `graalvm (ubuntu-22.04, 25)` `203 s`.
- **6 Windows jobs (`1,311 s` / `21.9 min` cumulative, billed at 2× Linux weight = `43.7` Linux-equivalent min):** `test (windows-latest, 8)` `182 s` (`verify` `121 s`, `release.bat --dry-run` `37 s`), `JDK 11` `198 s`, `JDK 17` `226 s`, `JDK 21` `294 s`, `JDK 25` `178 s`, `graalvm (windows-latest, 25)` `233 s` (`verify` `122 s`, `-Pnative-image` `80 s`, `verify-native-image.sh` `1 s`).
- **Per-push billable compute:** `~59.0` Linux-equivalent runner-minutes—even on documentation-only commits such as `2cbc9f10f`.

---

## 2. Master Findings & Proposal Matrix (`MB-01` – `MB-28`)

Priority reflects severity/urgency (`P0` critical correctness/safety/major bottleneck → `P3` strategic evolution); Wave reflects dependency-ordered implementation sequence (`Wave 1` → `Wave 4`). Every ID appears **exactly once** here and **exactly once** in [Section 9.1](#91-wave-schedule-1-to-1-bijection-with-master-matrix).

| ID | Priority | Wave | Domain | Primary File(s) & Line(s) | Concise Summary | Effort |
|---|:---:|:---:|---|---|---|---:|
| `MB-01` | **P0** | Wave 1 | Release Safety | `release.bat:9-19,45,55,67,70-77` | Move `-Dcentral.skipUpload=true` after `%RAW_ARGS%` (prevent silent upload override) & track `-Dcentral.skipUpload` last-wins to break dirty-tree Catch-22 | `0.5 h` |
| `MB-02` | **P0** | Wave 1 | Packaging Verification | `tool/pom.xml`, `TestToolGrammarPipelinesAndPackaging.java:118-153`, `runtime/Java/pom.xml:266-270`, `THIRD-PARTY-LICENSES.txt` | Extract dead `tool` JAR/shade assertions into Failsafe `ToolPackagingIT`; harden `verify-runtime-jar` & license-version parity | `3 h` |
| `MB-03` | **P0** | Wave 1 | Javadoc Quality | `pom.xml:380`, `ATNState.java:43-75` + 15 Java files (`14` pub/prot + `2` private) | Fix ~36 real Javadoc HTML/SVG/`{@code}` defects corrupting published `*-javadoc.jar`, then tighten `<doclint>` to `html,syntax,reference` | `4 h` |
| `MB-04` | **P0** | Wave 1 | Compiler Hygiene | `pom.xml:302-316`, `runtime/Java/pom.xml:65-80`, `tool/pom.xml:77-90`, 3 test files | Fix 3 live `-Xlint` warnings; enable `<failOnWarning>true</failOnWarning>`; add JDK 9+ `--release 8` + `-Xlint:-options` profile (fixes JDK 21/25 trap) | `2 h` |
| `MB-05` | **P0** | Wave 1 | Test & Coverage Core | `pom.xml:87,146-199,331-341`, `test.sh:1-3`, `build-test.yml:89-135` | Fix `@{jacoco.argLine}` vs `-DargLine` clobbering (additive `<antlr.defaultArgLine>` + empty `<argLine/>`), forward `antlr.testinprocess` & child-CL `-ea`/headless, fix `jacoco:report` phase, modernize `test.sh` | `3 h` |
| `MB-06` | **P1** | Wave 1 | Release Hygiene | `pom.xml:84`, `release.{sh,bat}`, `doc/releasing-antlr.md`, `packaging-osgi-and-release-invariants.md:39`, `SKILL.md:12` | Guard frozen `outputTimestamp`, add `-Dmaven.install.skip=true` to release docs, add CWD/SNAPSHOT/tag/`JAVA_HOME` guards, sync stale rules/skills | `2 h` |
| `MB-07` | **P1** | Wave 1 | Native Image | `reflect-config.json`, `verify-native-image.sh:51-66,113,192-252`, `tool/pom.xml:134-141` | Register 3 missing `d71ac40ca` model inner classes; fix 2 shell bugs & 4 verification blind spots in `verify-native-image.sh`; harden Windows `cmd /s /c` | `3 h` |
| `MB-08` | **P0** | Wave 2 | Parallel & Daemon Safety | `tool/pom.xml:249-263` | Switch `generate-unicode-data` from `fork="false"` (JVM-global `SecurityManager` race & ICU4J leak) to `fork="true"` | `0.5 h` |
| `MB-09` | **P0** | Wave 2 | Incremental Builds | `tool/pom.xml:71-106,241-307`, `TestGenerator.java:231-242`, `UnicodeDataBinaryGenerator.java:66`, `PrecompiledSTGroupGenerator.java:89`, `perf-testsuite/pom.xml:180-219` | Add `<uptodate>` guards & content-preserving writes to stop unconditional 83k-LOC `tool` test recompile & downstream repackaging cascades | `5 h` |
| `MB-10` | **P0** | Wave 2 | Test Throughput | `pom.xml:160-196,331-335`, `BaseTest.java:143`, `ToolTestSupport.java:70-100` | Fix `BaseTest` duplicate-simple-name `tmpdir` & 3 `-Xlog` CWD races; enable `forkCount=1C` in `runtime/Java` & `tool` with separate Surefire/Failsafe per-fork JaCoCo merge | `6 h` |
| `MB-11` | **P1** | Wave 2 | Windows & Local Test Speed | `Java.test.stg:21,31,63`, `BaseTest.java:163`, 18 eligible handwritten `BaseTest` suites | Enable `useInMemoryPipeline()` on 34 eligible suites (`540` tests, `54.6%` of `tool` test time), guarding `mkdir(tmpdir)` on slave/after grammars | `8 h` |
| `MB-12` | **P2** | Wave 2 | `-T 1C` / `mvnd` / Cache | `runtime/Java/pom.xml:30,194`, optional `.mvn/maven-build-cache-config.xml` | Bump `<antlr4.bootstrap.version>` `4.13.2.23 -> 4.13.2.24` (`threadSafe=true`); codify 5 cache-key boundaries before enabling build cache | `2 h` |
| `MB-13` | **P1** | Wave 3 | Dependency Hygiene | `antlr4-maven-plugin/pom.xml:148-153` | Replace `plexus-xml:4.0.4:test` (pulls abandoned Maven 4 `4.0.0-alpha-9`) with Maven 3.x `plexus-xml:3.1.1` (major `52`, 0 transitive deps) | `0.5 h` |
| `MB-14` | **P1** | Wave 3 | Dependency & Scope Hygiene | `tool/pom.xml`, `antlr4-maven-plugin/pom.xml`, `runtime-testsuite/pom.xml`, `perf-testsuite/pom.xml:36-41,70-75` | Fix all `dependency:analyze-only` gaps, change `perf-testsuite` `antlr4` to `provided` (fixes `-Pjmh` shade bloat), resolve `slf4j-api` `1.7.36 < 2.0.20` skew | `2 h` |
| `MB-15` | **P1** | Wave 3 | Reactor Cleanliness | `pom.xml:77`, `antlr4-testgen-maven-plugin/**` | Retire (or opt-in profile) dead `antlr4-testgen-maven-plugin` module dragging 2005 Maven 2.0 test deps, `threadSafe=false`, and stale 2009 site docs | `1.5 h` |
| `MB-16` | **P1** | Wave 3 | Enforcer Hardening | `pom.xml:475-501`, `antlr4-maven-plugin/pom.xml:26-28,51,58` | Add `reactorModuleConvergence`, `banDuplicatePomDependencyVersions`, `banDynamicVersions`, `provided` bytecode check, `<bannedDependencies>`, `requireUpperBoundDeps`; align plugin min-Maven vs API | `2 h` |
| `MB-17` | **P2** | Wave 3 | POM Structural Cleanup | All 8 POMs (`pom.xml:107-115,288-454,507-520`, `<testResources>`, `<reporting>`) | Centralize `<dependencyManagement>`/`<pluginManagement>`, set root `<proc>none</proc>`, stop copying `395` `.java` test files into `target/test-classes/`, drop dead site/stubs, standardize `https://` XSD | `4 h` |
| `MB-18` | **P2** | Wave 3 | Developer Ergonomics | `.mvn/jvm.config`, `.mvn/wrapper/maven-wrapper.properties`, `mvnw`, `mvnw.cmd` | Add `.mvn/jvm.config` (`-Xmx1g -Djava.awt.headless=true`) and SHA-256-pinned Maven `3.9.16` Wrapper | `1.5 h` |
| `MB-19` | **P0** | Wave 1 | CI Coverage & Fork PRs | `.github/workflows/build-test.yml:136-148`, `pom.xml:165-180` | Add `antlr4-maven-plugin` `jacoco.xml` to Codecov; regenerate report post-ITs; guard external-fork PRs so missing `CODECOV_TOKEN` never aborts Gate G5 | `1 h` |
| `MB-20` | **P1** | Wave 2 | CI Efficiency & Installer | `.github/workflows/build-test.yml:163-166,179,255`, `runtime/Java/pom.xml:349-361`, `.github/actions/setup-maven/action.yml:29,78-122` | Use `-Dmaven.test.skip=true` in Gate G5/`release.bat` (+ hoisted-config `runtime/Java` Pass-2 IT), invoke `native-image` directly in Step 2 (or `-Pnative-image` in Step 1); fix `pwsh` Linux crash & `M2_HOME` in `setup-maven` | `2 h` |
| `MB-21` | **P1** | Wave 3 | CI Supply Chain & Cache | `.github/workflows/build-test.yml:41-59,156-163,191-208`, `.github/dependabot.yml:18-31` | Pin all 5 external Actions to 40-char SHAs (verify `graalvm/setup-graalvm` Node 24); add 3 Java-8-ceiling Dependabot ignores; clean Gate G5 `~/.m2` unconditionally | `2 h` |
| `MB-22` | **P1** | Wave 3 | CI Runners & Filtering | `.github/workflows/build-test.yml:18,37,86-187` | Replace 5 hardcoded `ubuntu-22.04` checks with `runner.os`; upgrade `ubuntu-24.04` & pin `windows-2025`; add change-detection preflight + aggregator gate | `3 h` |
| `MB-23` | **P1** | Wave 3 | Missing CI Gates | `.github/workflows/build-test.yml` | Add CI gates for `release.sh --dry-run` + negative JDK-8 check, JDK 17/25 `-Dmaven.compiler.release=8`, automated Gradle relocation, and Gate G4 AP + JPMS `--module-path` | `4 h` |
| `MB-24` | **P2** | Wave 3 | Cross-OS Reproducibility | `.gitattributes:1-5`, `.agents/rules/ci-workflow-invariants.md:18-22` | Enforce `eol=lf` on packaged text files (`*.java`, `LICENSE.txt`, `META-INF/**`, `*.properties`, `*.json`) & `binary` on `*.png`/`*.pdf`; sync CI rules | `1 h` |
| `MB-25` | **P3** | Wave 4 | Phase 4 Supply Chain | `pom.xml`, `runtime/Java/pom.xml`, `.github/workflows/` | Schedule `PKG-10` (MR-JAR `module-info.class`), `PKG-12` (ABI-safe `.module`), `PKG-19` (reproducible CycloneDX SBOM), and SLSA build-provenance attestations | `12–16 h` |
| `MB-26` | **P2** | Wave 4 | Maven 4 Readiness | `Antlr4Mojo.java:80,86,293,318,330`, `antlr4-maven-plugin/pom.xml:81-85` | Replace `${basedir}` -> `${project.basedir}`, fix `@Parameter(property="project")` & split encoding props; document retaining `plexus-build-api:0.0.7` (avoiding `1.2.0`'s package break, `slf4j-api:1.7.36`, and `-M2` milestone) | `2 h` |
| `MB-27` | **P2** | Wave 4 | Maven 4 Readiness | `Antlr4Mojo.java:26-29,611-621`, `antlr4-maven-plugin/pom.xml:75-79,134-139` | Replace `plexus-compiler-api:2.19.0` (`SimpleSourceInclusionScanner`) with ~40 LOC NIO `PathMatcher` (drops `slf4j-api:1.7.36` compile dep); verify removal of `maven-compat:3.10.3:test` | `3 h` |
| `MB-28` | **P3** | Wave 4 | Maven 4 Transition | `perf-testsuite/pom.xml:156`, `tool/pom.xml:81,95,281,297`, `antlr4-maven-plugin/pom.xml:114-125,189-202` | Prefix bare `../runtime` with `${project.basedir}/..`; plan Maven 4 consumer-POM (`runtime-testsuite` `<scope>test</scope>`) & Takari-to-`maven-invoker-plugin` migration | `8–12 h` |

---

## 3. Correctness, Release Safety & Packaging Verification Gaps (`MB-01` – `MB-07`)

### 3.1 `MB-01` — `release.bat` `--dry-run` Silent Upload Override & Dirty-Tree Catch-22
- **Severity / Priority:** `P0` (Critical Release Safety)
- **Locations:** `release.bat:9-19, 45, 55, 67, 70-77` (contrast `release.sh:22`)
- **Verified Defect Mechanism:**
  1. **Silent upload override (`release.bat:55`):** `release.sh:22` appends `-Dcentral.skipUpload=true` *after* all caller flags (`PASS_ARGS+=("-Dcentral.skipUpload=true")`), guaranteeing `--dry-run` wins under Maven's last-`-D`-wins semantics. By contrast, `release.bat:55` places `-Dcentral.skipUpload=true` *before* `%RAW_ARGS%`:
     ```bat
     call mvn clean deploy -Prelease ... -Dcentral.skipUpload=true %RAW_ARGS%
     ```
     Passing `release.bat --dry-run -Dcentral.skipUpload=false` (or invoking through a wrapper that appends default properties) silently cancels `--dry-run` and uploads to Central Portal.
  2. **Dirty-tree Catch-22 (`release.bat:9-19, 45, 67`):** When `--dry-run` is combined with quoted arguments, `release.bat:67` instructs the user to *"pass `-Dcentral.skipUpload=true` instead of `--dry-run` when combining with quoted arguments."* However, following that advice leaves `DRY_RUN=0`, causing `release.bat:9-19` to abort immediately if the working tree has uncommitted changes.
- **Remediation:**
  1. Move `-Dcentral.skipUpload=true` to the end of `release.bat:55` (`... %RAW_ARGS% -Dcentral.skipUpload=true`).
  2. In `:scan_flags` (`release.bat:70-77`), track `-Dcentral.skipUpload` with **last-`-D`-wins** semantics (handling both unquoted `=`-split `%~1`/`%~2` and quoted `"-Dcentral.skipUpload=..."` via `for /f "tokens=1,2 delims=="`): set `SKIP_UPLOAD=1` on `true` and **reset `SKIP_UPLOAD=0`** on any subsequent non-`true` value (so `-Dcentral.skipUpload=true -Dcentral.skipUpload=false` cannot bypass the dirty-tree guard and upload a dirty tree), and bypass `release.bat:9` when `DRY_RUN=1` or `SKIP_UPLOAD=1`.

### 3.2 `MB-02` — Dead `tool` Packaging Assertions on Clean/CI Builds & License Audit Gaps
- **Severity / Priority:** `P0` (Broken Packaging Gate)
- **Locations:** `tool/test/org/antlr/v4/tool/TestToolGrammarPipelinesAndPackaging.java:118-153`, `tool/pom.xml`, `runtime/Java/pom.xml:237-281`, `tool/resources/META-INF/THIRD-PARTY-LICENSES.txt:13-28`
- **Verified Defect Mechanism:**
  1. **100% skipped on clean & CI builds:** `TestToolGrammarPipelinesAndPackaging.java:118-153` runs inside **Surefire (`test` phase — before `package` and `maven-shade-plugin`)**, wrapped in `if (toolJar != null && toolJar.isFile())` and `if (completeJar != null && completeJar.isFile())`. Because `tool/pom.xml` configures no `maven-failsafe-plugin` execution, every `mvn clean verify` and every CI run finds zero JARs in `tool/target/` and skips all `antlr4.jar` and `antlr4-complete.jar` manifest, SPI, ICU4J-exclusion, and signature-stripping checks. On incremental runs, it inspects *stale* JARs from the prior build. Even when active, lines 131–153 omit checks for `META-INF/LICENSE.txt`, `META-INF/THIRD-PARTY-LICENSES.txt`, `META-INF/*.EC`, and `META-INF/native-image/**`.
  2. **Hardcoded license versions & notice audit:** `antlr4-complete.jar` currently shades 5 exact modules (`me.sunlan:antlr4`, `me.sunlan:antlr4-runtime`, `org.antlr:ST4:4.3.4`, `org.antlr:antlr-runtime:3.5.3`, `org.abego.treelayout:org.abego.treelayout.core:1.0.3`; verified `0` ICU4J/HPPC/fastutil/duplicate entries/signatures/`module-info.class`). However, `THIRD-PARTY-LICENSES.txt:13,18,23` hardcodes `4.3.4`, `3.5.3`, and `1.0.3` with zero automated verification against `META-INF/maven/*/*/pom.properties`, and delegates full text to `META-INF/LICENSE.txt` (`2012 The ANTLR Project` / `BY THE AUTHOR` wording) rather than preserving verbatim BSD-3-Clause copyright ranges/disclaimers for `ST4` (`2012–2022`), `antlr-runtime`, and `abego TreeLayout Core`. Note also that `IncludeResourceTransformer` (`tool/pom.xml:392-395`) stamps `META-INF/THIRD-PARTY-LICENSES.txt` with DOS epoch `1980-01-01` (deterministic across timezones, but anomalous vs. `project.build.outputTimestamp`).
  3. **`verify-runtime-jar` gap (`runtime/Java/pom.xml:266-270`):** Runs even under `-DskipITs` (complementary to `RuntimePackagingManifestIT`), but omits `com/ibm/icu/**` and `META-INF/LICENSE.txt` assertions.
- **Remediation:**
  1. Extract `TestToolGrammarPipelinesAndPackaging.java:118-153` into a Failsafe `ToolPackagingIT` bound in `tool/pom.xml` (`integration-test`/`verify`), unconditionally asserting both JARs exist and validating manifests, `Automatic-Module-Name` (`org.antlr.antlr4` / `org.antlr.antlr4.complete`), `Main-Class`, `TargetProvider` SPI, `LICENSE.txt`, `THIRD-PARTY-LICENSES.txt` vs. every `META-INF/maven/*/*/pom.properties`, `META-INF/native-image/**`, bytecode major `52` (for ANTLR classes), and zero forbidden entries (`com/ibm/icu/**`, `com/carrotsearch/**`, `*.{SF,DSA,RSA,EC}`, `module-info.class`).
  2. Parameterize shaded dependency versions in `THIRD-PARTY-LICENSES.txt` via POM properties/filtering and align per-component BSD-3-Clause notices; add `com/ibm/icu/**` and `META-INF/LICENSE.txt` checks to `verify-runtime-jar`.

### 3.3 `MB-03` — `<doclint>none</doclint>` Hiding ~36 Real Javadoc HTML/Syntax Defects
- **Severity / Priority:** `P0` (Corrupted Published `-javadoc.jar` Artifacts)
- **Locations:** `pom.xml:380`, plus 16 distinct Java source files (`14` public/protected files affecting published `*-javadoc.jar` + `2` private-member source Javadoc defects) across `runtime/Java`, `tool`, and `antlr4-maven-plugin`
- **Verified Evidence (inspected directly in source and generated `*-javadoc.jar` HTML):**
  1. **8 broken `<embed src="images/*.svg" type="image/svg+xml"/>` tags** in `runtime/Java/src/org/antlr/v4/runtime/atn/ATNState.java:43,47,53,57,61,67,71,75` — `antlr4-runtime-*-javadoc.jar` ships **`0` `.svg` files** (the legacy `graphviz-maven-plugin` was removed in `PKG-14`, stranding `23` orphaned `.dot` files in `runtime/Java/src/main/dot/org/antlr/v4/runtime/atn/images/`), and `<embed>` is a hard JDK 8 `-Xdoclint:html` error.
  2. **8 broken first-sentence `{@code ... .. ...}` summaries** leaking literal raw markup (`{@code data[start ..</div>`) into `index-all.html` and summary tables (`.. ` triggers JDK 8's `BreakIterator` sentence boundary inside `{@code}`):
     - `runtime/Java/src/org/antlr/v4/runtime/atn/LexerKeywordTable.java:265,307,348,389`
     - `runtime/Java/src/org/antlr/v4/runtime/tree/Tree.java:54`
     - `tool/src/org/antlr/v4/codegen/model/CodeBlockForAlt.java:16`
     - `tool/src/org/antlr/v4/codegen/staticdfa/StaticDfaEncoder.java:134,179`
  3. **6 illegal self-closing `<p/>` tags** (`RuleDependency.java:16,52`; `LL1Analyzer.java:346`; `PredictionMode.java:329,334,339`).
  4. **12 unescaped `<` / `<=` / `<-` / `<--` / `>` characters** outside `{@code}` (`RuleContext.java:35,36,38,52,53,54`; `CodePointTransitions.java:16,18`; `ParseTreeListener.java:16`; `CharStreams.java:29`; `CodePointCharStream.java:18`; plus `private` member `LexerStaticFastPathAnalyzer.java:622`).
  5. **1 unescaped `&`** (`private` member `GrammarDependencies.java:192`: `digest & read buffer`) and **1 empty `@param node`** (`ATNFactory.java:183`). *(Because default `mvn javadoc:javadoc` uses `<show>protected</show>`, the 2 `private` defects do not enter `*-javadoc.jar` today but fail under `-private` / IDE Javadoc inspection.)*
- **Remediation:** Fix all ~36 Javadoc defects across all 16 files (and remove or pre-render the `23` orphaned `.dot` files), then change `pom.xml:380` from `<doclint>none</doclint>` to `<doclint>html,syntax,reference</doclint>` so `mvn javadoc:javadoc` and `-Prelease` permanently reject broken HTML, unescaped entities, and stale `@link` references.

### 3.4 `MB-04` — Compiler Warning Enforcement Gap, 3 Live Warnings & JDK 21/25 `--release 8` Trap
- **Severity / Priority:** `P0` (Active `-Xlint` Drift & Cross-JDK Build Breakage Risk)
- **Locations:** `pom.xml:302-316`, `runtime/Java/pom.xml:65-80`, `tool/pom.xml:77-90`, `TestFlatLexerCharChunkScanner.java:9,286,375,418`, `TestIter2CursorAndBackpressure.java:89`, `TestContentPreservingOutput.java:509-511`
- **Verified Evidence (live Run `53119928747` logs + empirical OpenJDK `8 / 21.0.13 / 25.0.5` probes):**
  1. `pom.xml:306-315` sets `-Xlint -Xlint:-serial` without `<failOnWarning>true</failOnWarning>`. Three warnings already slipped into `HEAD 2cbc9f10f` `testCompile` (emitted 3× per Linux/Windows JDK 8 CI run):
     - `TestFlatLexerCharChunkScanner.java:[9,28]` (`ANTLRInputStream` deprecated);
     - `TestIter2CursorAndBackpressure.java:[89,51]` (`Recognizer.getTokenNames()` deprecated);
     - `TestContentPreservingOutput.java:[509,37]` (`auto-closeable resource w is never referenced`).
  2. `pom.xml:309-310` specifies `<source>1.8</source><target>1.8</target>` without a `<jdk>[9,)</jdk>` profile. Plain `mvn test` on JDK 17/21/25 (without manually remembering `-Dmaven.compiler.release=8`) compiles against JDK 17/21/25 `rt.jar`, silently permitting JDK 9+ stdlib calls that crash at runtime on JDK 8 (`enforceBytecodeVersion` checks dependency JARs only, not reactor-compiled linkage).
  3. **Empirically verified JDK 21/25 `[options]` trap:** On OpenJDK `21.0.13` and `25.0.5`, even with `--release 8`, `javac` emits 3 obsolete-8 `[options]` warnings unless `-Xlint:-options` is supplied. Enabling `<failOnWarning>true</failOnWarning>` without pairing `-Xlint:-options` on JDK 9+ breaks JDK 21/25 compilation. Worse, both `jdk9plus-null-processor` (`runtime/Java/pom.xml:68-78`) and `jdk9plus-testgen` (`tool/pom.xml:81-89`) use `combine.self="override"` and **dropped `<compilerarg value="-Xlint:-options"/>`** present in their JDK 8 base executions (`runtime/Java/pom.xml:230`, `tool/pom.xml:290`).
- **Remediation:**
  1. Fix the 3 live test warnings.
  2. Add `<maven.compiler.failOnWarning>true</maven.compiler.failOnWarning>` and `<failOnWarning>${maven.compiler.failOnWarning}</failOnWarning>` in `pom.xml:306-315`.
  3. Add a root `<profile><id>jdk9plus-release</id><activation><jdk>[9,)</jdk></activation>` setting `<release>8</release>` + `<compilerArgs combine.children="append"><arg>-Xlint:-options</arg></compilerArgs>`, and restore `<compilerarg value="-Xlint:-options"/>` in `runtime/Java/pom.xml:77` and `tool/pom.xml:88`.

### 3.5 `MB-05` — Surefire/Failsafe `argLine` Clobbering, Dead `antlr.testinprocess`, Child-ClassLoader `-ea`, JaCoCo Phase Bug & `test.sh` Drift
- **Severity / Priority:** `P0` (Correctness, Developer Friction & Coverage Accuracy)
- **Locations:** `pom.xml:87, 146-199, 331-341`, `test.sh:1-3`, `.github/workflows/build-test.yml:89-135, 244`, `release.sh:61-64`, `release.bat:55,59,63`
- **Bytecode-Verified Mechanisms (`maven-surefire-plugin:3.7.0` `AbstractSurefireMojo` / `ForkedBooter` & `jacoco-maven-plugin:0.8.16` `AbstractAgentMojo`):**
  1. **Dead POM property (`pom.xml:87`):** Surefire `3.7.0` promotes CLI `-D` user properties to forked JVMs (`promoteUserPropertiesToSystemProperties=true`) but **ignores** POM `<properties>` unless mapped in `<systemPropertyVariables>`. Running `mvn test` or `mvn verify -DENABLE_JACOCO=true` directly (as documented in `AGENTS.md`) leaves `BaseTest.TEST_IN_SAME_PROCESS == false`, spawning ~500+ sequential external `java` subprocesses and forcing `test.sh`, `release.{sh,bat}`, and 4 CI steps to repeat `-Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=`.
  2. **Silent `-DargLine` discard under JaCoCo (`pom.xml:187,194`):** Because the `jacoco` profile hardcodes `<argLine>@{argLine} -ea</argLine>`, Maven ignores CLI `-DargLine=...` injection and `AbstractSurefireMojo.interpolatedArgLine()` resolves `@{argLine}` exclusively from `model.getProperties()` (set by `jacoco:prepare-agent`). Any `-DargLine="..."` passed alongside `-DENABLE_JACOCO=true` is silently dropped.
  3. **Inconsistent JVM `-ea` & headless outside JaCoCo:** Surefire and Failsafe `3.7.0` default `<enableAssertions>true</enableAssertions>` (calling `setDefaultAssertionStatus(true)` on the AppClassLoader in `ForkedBooter`), so assertions already run on AppClassLoader classes; however, without explicit JVM `-ea` in `<argLine>`, assertions remain disabled on **custom child `ClassLoader`s** (`BaseTest`'s `URLClassLoader`/`InMemoryClassLoader` for generated parsers and Apache Felix OSGi bundle classloaders in `RuntimeOsgiResolutionIT`) and early-loaded classes. Outside the `jacoco` profile, Surefire/Failsafe define no `<argLine>`, forcing `build-test.yml:109,131,244` to pass `-DargLine="-ea -Djava.awt.headless=true"` manually while `build-test.yml:89` carries the false comment `# JVM opts for Maven + surefire/failsafe forks` (`MAVEN_OPTS` is never inherited by forks) and `line 98` passes bare `-Djava.awt.headless=true`.
  4. **JaCoCo `report` bound to `test` before Failsafe ITs (`pom.xml:166-196`):** Failsafe ITs (`runtime/Java`) execute with the JaCoCo agent and append probes to `target/jacoco.exec` *after* `jacoco:report` already generated `jacoco.xml`.
  5. **`test.sh:3` 5-defect drift:** Runs `mvn clean test ...`, skipping `verify` (all 5 Failsafe OSGi/packaging ITs + `verify-runtime-jar`), forcing `clean` every time, omitting JVM `-ea` (child classloaders), omitting `-Djava.awt.headless=true` (popping live Swing dialogs on desktop hosts), omitting `-DENABLE_JACOCO=true`, and dropping `"$@"`.
- **Remediation:**
  1. In root `<properties>`, declare `<jacoco.argLine/>`, `<jacoco.it.argLine/>`, `<antlr.headless>true</antlr.headless>`, `<antlr.defaultArgLine>-ea -Djava.awt.headless=${antlr.headless}</antlr.defaultArgLine>`, and `<argLine/>` (an empty additive CLI hook—never overloading `${argLine}` with required defaults so `-DargLine="-Xmx2g"` never strips `-ea` or headless, while `-DargLine="-da"` or `-Dantlr.headless=false` still overrides cleanly).
  2. In `jacoco` profile, configure `prepare-agent` with `<propertyName>jacoco.argLine</propertyName>` and `prepare-agent-integration` with `<propertyName>jacoco.it.argLine</propertyName>` (paired with `MB-10`'s per-fork `.exec` separation).
  3. In root `<pluginManagement>`, set `<argLine>@{jacoco.argLine} ${antlr.defaultArgLine} ${argLine}</argLine>` on Surefire and `<argLine>@{jacoco.it.argLine} ${antlr.defaultArgLine} ${argLine}</argLine>` on Failsafe, plus `<systemPropertyVariables>` forwarding `antlr.testinprocess` (and `JDK_SOURCE_ROOT` / `performance.package` in `tool/pom.xml`).
  4. Add a `report-verify` execution (or bind `jacoco:report` on Failsafe modules at `verify`) so `jacoco.xml` includes IT probes while preserving standalone `mvn test -DENABLE_JACOCO=true`.
  5. Update `test.sh` to `mvn verify -DENABLE_JACOCO=true "$@"` (no forced `clean`; caller can pass `clean` or `-pl ... -Dtest=...`).

### 3.6 `MB-06` — Frozen `outputTimestamp`, `~/.m2` Doc Hazard, Untested `release.sh` & Rule/Skill Drift
- **Severity / Priority:** `P1` (Release Engineering Integrity)
- **Locations:** `pom.xml:84`, `doc/releasing-antlr.md:23,29,33,104-113`, `release.sh:1-66`, `release.bat:1-78`, `.agents/rules/packaging-osgi-and-release-invariants.md:39`, `.agents/skills/verify-packaging-and-release/SKILL.md:12`
- **Verified Gaps:**
  1. **`<project.build.outputTimestamp>` frozen (`pom.xml:84`):** Hardcoded at `2026-12-23T00:00:00Z` with `0` mentions in `doc/releasing-antlr.md`, `release.sh`, or `release.bat`. Manual release cuts risk permanently shipping stale timestamps.
  2. **`~/.m2` pollution trap in `doc/releasing-antlr.md:104,107`:** Recommends `./release.sh --dry-run -Dgpg.skip=true` on a non-SNAPSHOT version without `-Dmaven.install.skip=true`; because `mvn deploy` runs `install` first, it overwrites `~/.m2/repository/me/sunlan/*/<version>`.
  3. **Release script operational gaps:** Neither `release.sh` nor `release.bat` anchors CWD (`cd "$(dirname "$0")"` / `pushd "%~dp0"`), breaking relative `-DJDK_SOURCE_ROOT=../runtime/Java/src` when invoked from outside repo root; neither warns/guards on non-dry-run `-SNAPSHOT` or already-tagged commits; and a nonexistent `JAVA_HOME` silently falls back to `PATH` `java` before `mvn` fails.
  4. **Documentation & rule drift:**
     - `.agents/rules/packaging-osgi-and-release-invariants.md:39` still cites pre-`3c4a7a5af` `if "%~1"=="" if "%1"==""` (replaced by `if [%1]==[]` / `if [%2]==[]` in `release.bat:43,71`) and misdescribes `release.bat:47-52` as stripping *leading* `--dry-run` only.
     - `.agents/skills/verify-packaging-and-release/SKILL.md:12` cites obsolete IT names (`PackagingManifestAndMetadataIT`, `OsgiFelixResolutionIT`) instead of `RuntimePackagingManifestIT`, `RuntimeOsgiResolutionIT`.
     - `doc/releasing-antlr.md:23,29` use `-DskipTests` / `package` (skipping `RuntimePackagingManifestIT`'s `-sources`/`-javadoc` parity), `L113` wrongly states `release.bat` sets `LC_ALL`, and `L33` omits Windows & GraalVM 25 CI legs.
- **Remediation:** Add `project.build.outputTimestamp` update step to `doc/releasing-antlr.md` + freshness check in `release.{sh,bat}`; add `-Dmaven.install.skip=true` to `doc/releasing-antlr.md:104-107`; add CWD anchoring, broken-`JAVA_HOME` fail-fast, and non-dry-run SNAPSHOT/tag guard; synchronize rule/skill/doc text.

### 3.7 `MB-07` — GraalVM Native Image `reflect-config.json` Drift & `verify-native-image.sh` Blind Spots
- **Severity / Priority:** `P1` (AOT CLI Reliability & Test Validity)
- **Locations:** `tool/resources/META-INF/native-image/me.sunlan/antlr4/reflect-config.json`, `.github/scripts/verify-native-image.sh:51-66, 113, 124-254`, `tool/pom.xml:134-141`
- **Verified Findings:**
  1. **3 missing public codegen model inner classes (`reflect-config.json`):** Commit `d71ac40ca` added `DirectLL2Switch$MaskCase` (`DirectLL2Switch.java:172`), `StarBlock$PrecMaskCase` (`StarBlock.java:80`), and `StarBlock$PrecLl2Arm` (`StarBlock.java:115`) alongside siblings already registered at `reflect-config.json:52-53,99-100`. Any ST4 fallback or `FastObjectModelAdaptor` reflective introspection in Native Image fails on these 3 classes. *(Note: 4 other public types in `org.antlr.v4.codegen.model`—`CodeBlockForOuterMostAlt$OuterAltEntryKind`, `RuleFunction$EntryKind`, `ElementFrequenciesVisitor`, and `dbg`—are Java-emitter/visitor types not directly rendered by `.stg` templates.)*
  2. **2 shell bugs in `verify-native-image.sh`:**
     - `line 51`: `if [ ! -x "${CLI_BIN}" ] && [ ! -f "${CLI_BIN}" ]` uses `&&` instead of `||`, letting a non-executable regular file or directory pass the check.
     - `line 113`: `|| true` masks non-zero crashes/segfaults after printing the banner (`Tool.java:322` exits `0` on zero args); `lines 58-66` `break` on the first `antlr4-runtime-*.jar` instead of enforcing uniqueness.
  3. **4 verification blind spots in `verify-native-image.sh`:**
     - Step 4 (`lines 192-201`) checks only `[ -f ]` on 4 filenames—never compiles or runs `-split-parser`/`-static-lexer-dfa`/`-static-parser-dfa`/`-flat-cst`/`-green-cst` outputs, never verifies `progFlat(`/`progGreen(` presence, and never diffs `out-opt` against JVM `COMPLETE_JAR`.
     - `NativeSmoke.g4` and `Broken.g4` stay 100% on `DirectG4Parser` + `DirectJavaCodeEmitter` (`Tool.java:807-813`), never exercising `Antlr3GrammarParserFallback`, `LeftRecursiveRules.stg.bin`, or ST4 `Java.stg.bin` reflection (~120 lines of `reflect-config.json`).
     - `SmokeMain.java:162` lexes ASCII only—never exercising Unicode SMP (`U+10000+`) surrogate-pair lexing.
     - Step 7 (`lines 235-252`) checks only `ERR_RC != 0` and `*"missingRule"*`: per `ErrorManager.java:389-393`, if `gnu.stg` or `vs2005.stg` were missing from `resource-config.json`, `ErrorManager` falls back to `antlr.stg`, prints `missingRule`, and exits `1`—passing Step 7 falsely!
  4. **Windows path-with-spaces quoting (`tool/pom.xml:134-141`):** `<exec executable="cmd"><arg value="/c"/><arg value="native-image"/>...` is vulnerable to `cmd /c` quote stripping when ≥2 arguments contain spaces on local Windows builds.
- **Remediation:** Add the 3 missing inner classes to `reflect-config.json` and add a unit/IT reflection completeness test scoped to `OutputModelObject` subclasses plus ST-rendered model value types (filtering out non-template visitor/debug helpers like `ElementFrequenciesVisitor`/`dbg`); fix `verify-native-image.sh` lines 51, 58–66, 113; compile+execute Step 4 opt-in modes + SMP input + fallback grammar + format-specific error markers (`[error 56]` for `gnu`, `Broken.g4(2,` for `vs2005`, rejecting `no such message format file`); use `cmd /s /c` (or `native-image.cmd`) in `tool/pom.xml:134-141`.

---

## 4. Build Performance, Incrementalism, Parallelism & Test Execution (`MB-08` – `MB-12`)

### 4.1 `MB-08` — `generate-unicode-data` `fork="false"` Global `SecurityManager` Race & Daemon Leak
- **Severity / Priority:** `P0` (Thread-Safety Bug under `-T 1C` & `mvnd` Heap Leak)
- **Location:** `tool/pom.xml:249-263`
- **Bytecode-Verified Mechanism (`ant-1.10.15.jar` `Java.executeJava()` / `ExecuteJava.run()`):**
  - On JDK 8–17, `<java fork="false">` constructs `new Permissions(true)` and mutates JVM-global **`System.setSecurityManager(...)`** inside Maven's own JVM, alters `Thread.currentThread().setContextClassLoader(...)`, and loads `icu4j:77.1` (~14 MiB JAR with heavy static `UCharacter`/`ICUBinary` caches) and `ST4:4.3.4` (`STGroup` mutable static fields `verbose`, `trackCreationEvents`, `defaultGroup`, `DEFAULT_ERR_MGR`) into an `AntClassLoader`.
  - Under `mvn -T 1C`, `tool` `process-classes` runs concurrently with `runtime-testsuite` / `antlr4-testgen-maven-plugin` in the same JVM, racing on the global `SecurityManager`. Under `mvnd`, repeated invocations leak classloader/Metaspace state. (`perf-testsuite/pom.xml:176-178` already switched to `fork="true"` for JDK 8–25 / JEP 486 safety.)
- **Remediation:** Change `fork="false"` to `fork="true"` on lines `251` and `257` of `tool/pom.xml` (paired with `MB-09`'s `<uptodate>` guard so incremental runs skip spawning the JVM entirely).

### 4.2 `MB-09` — Unconditional Non-Incremental `antrun` Codegen Cascades (`tool` & `perf-testsuite`)
- **Severity / Priority:** `P0` (Primary Local Edit-Compile-Test Bottleneck)
- **Locations:** `tool/pom.xml:71-106, 241-307`, `runtime-testsuite/src/org/antlr/v4/testgen/TestGenerator.java:231-242`, `UnicodeDataBinaryGenerator.java:66-67`, `PrecompiledSTGroupGenerator.java:70-109`, `perf-testsuite/pom.xml:180-219`
- **Verified Incremental Audit across all 11 codegen/antrun executions:**
  - **7 already incremental (bytecode-verified):** `templating-maven-plugin:3.2.1` (`isFileDifferent`), bootstrap `antlr4-maven-plugin` (`GrammarDependencies`), `compile-null-processor` (Ant `<javac>`), `maven-bundle-plugin:5.1.9` (`ManifestPlugin.lastModified`), `antlr3-maven-plugin:3.5.3` (`tool.setMake(true)`), `maven-plugin-plugin:3.16.0` (`CachingOutputStream`), and `takari-lifecycle-plugin:1.13.10` (`BasicBuildContext`). (`normalize-generated-sources` re-scans `941.3 KiB` but uses `preserveLastModified="true"`, avoiding `javac` triggers.)
  - **3 unconditionally non-incremental (triggering cascading full recompiles):**
    1. **`tool:generate-runtime-tests` (`tool/pom.xml:71-106,271-307`):** Unconditionally forks `TestGenerator`, parsing 442 `.stg` templates and overwriting all **16 `Test*.java` files (`15,145 LOC`, `616.3 KiB`)** via `new FileOutputStream(file)` (`TestGenerator.java:231-242`). Fresh mtimes force `maven-compiler-plugin:3.16.0` to **delete and recompile all 200 `tool` test `.java` files (`83,352 LOC`) on every single `mvn test -pl tool -Dtest=OneTest`**.
    2. **`tool:generate-unicode-data` (`tool/pom.xml:241-266`):** Unconditionally scans all `1,114,112` Unicode code points twice + parses 3 `.stg` files and overwrites 4 `.bin` files (`209.6 KiB`). On `package`/`verify`, fresh mtimes force `maven-jar-plugin` and `maven-shade-plugin` to rebuild `antlr4.jar` / `antlr4-complete.jar`, which trips `maven-compiler-plugin`'s `DependencyState` (`{"class","jar"}`) and cascades full recompilation into `antlr4-maven-plugin` and `perf-testsuite`.
    3. **`perf-testsuite:generate-perf-grammars` (`perf-testsuite/pom.xml:180-219`):** Unconditionally forks **2** `org.antlr.v4.Tool` JVMs overwriting 24 files (`540.1 KiB`), forcing full `perf-testsuite` recompilation including `jmh-generator-annprocess` + `testCompile`.
- **Remediation:** Add content-preserving write guards (`Arrays.equals(existing, bytes)`) in `TestGenerator.writeFile()`, `UnicodeDataBinaryGenerator`, and `PrecompiledSTGroupGenerator`, **and** wrap all 3 `antrun` invocations in Ant `<uptodate>` checks against stamp/output files so unchanged incremental builds skip JVM forks and downstream recompilation completely.

### 4.3 `MB-10` — Safe Multi-JVM Test Forking (`forkCount=1C`), Cross-Fork Isolation & Per-Fork JaCoCo Merge
- **Severity / Priority:** `P0` (Largest Clean CI & Full-Verify Speedup: `~32–48%`)
- **Locations:** `pom.xml:160-196, 331-335`, `tool/test/org/antlr/v4/test/tool/BaseTest.java:143-145`, `tool/test/org/antlr/v4/test/tool/ToolTestSupport.java:70-100`
- **Full 394-Class Global-Mutable-State Audit:**
  - **Thread-level `parallel=classes|methods` is UNSAFE everywhere** (`24` `System.setOut/Err` sites + `SecurityManager` + `Locale.setDefault` + 64-slot `ColdEdgeSingleFlight` in `runtime/Java/test`; `26` `System.setOut/Err/In` + `29` `System.setProperty` + `SecurityManager` + `Locale` + `STGroup` statics in `tool/test`; `System.setErr` in `TestHelpMojo.java`).
  - **Process-level `forkCount=1C` (`reuseForks=true`) isolates all JVM-global mutations per OS process:**
    - **`runtime/Java` (`804` tests):** Safe immediately (with per-fork JaCoCo `destFile`).
    - **`tool` (`1,289` tests — `69%` Linux / `75.6%` Windows of reactor verify):** Blocked today by exactly **2 trivial cross-fork filesystem collisions**:
      1. **`BaseTest.tmpdir` duplicate-simple-name collision (`BaseTest.java:143-145`):** `getClass().getSimpleName() + "-" + System.currentTimeMillis() + "-" + TEST_DIR_SEQ.incrementAndGet()` collides across **10 pairs of test classes sharing identical simple names** between `org.antlr.v4.test.runtime.*` and `org.antlr.v4.test.tool.*` (`TestParserExec`, `TestLexerExec`, `TestSets`, `TestSemPredEvalParser`, `TestSemPredEvalLexer`, `TestFullContextParsing`, `TestListeners`, `TestParseTrees`, `TestLexerErrors`, `TestPerformance`) when two forks run a pair within the same millisecond. **1-line fix:** include `System.getProperty("surefire.forkNumber", "0")` (or `Files.createTempDirectory`).
      2. **Concurrent `-Xlog` CWD collision (`ToolTestSupport.java:70-100`):** 3 test classes (`TestGuiAndTestRig`, `TestToolApiCliAndErrorManager`, `TestToolGrammarPipelinesAndPackaging`) write/delete `tool/antlr-yyyy-MM-dd-HH.mm.ss.log` in shared CWD `tool/`. Two forks hitting the same 1-second timestamp fail with Windows NTFS lock exceptions or cross-fork deletions. **Fix:** guard `AntlrLogGuard` with a `FileChannel.lock()` lockfile in `target/` or route `-Xlog` tests through an isolated temp dir / `NioToolFileSystem`.
    - **`antlr4-maven-plugin` (`46` tests, `5.5 s`):** **Keep `forkCount=1`**—bytecode of `takari-plugin-testing:3.1.1` `AbstractTestResources.getBasedir()` asserts `dir.mkdirs()` (`Assert.assertTrue`), which suffers a Java `File.mkdirs()` TOCTOU race across concurrent forks on `target/test-projects` after `clean`.
    - **`perf-testsuite` (`10` tests, `2.2 s`):** **Keep `forkCount=1`**.
  - **JaCoCo Multi-Fork `destFile` Safety (bytecode-verified in `org.jacoco.agent-0.8.16-runtime.jar` & `maven-surefire-common:3.7.0`):** `FileOutput.openFile()` retries `FileChannel.lock()` only on intra-JVM `OverlappingFileLockException`, leaving Windows NTFS/Defender exposed to unretried `FileNotFoundException` across OS processes. Furthermore, because both Surefire and Failsafe inherit `AbstractSurefireMojo` and substitute `${surefire.forkNumber}` starting at `1`, sharing `jacoco-${surefire.forkNumber}.exec` with `<append>false</append>` would cause Failsafe (`forkCount=1`) to truncate Surefire Fork #1's `target/jacoco-1.exec`!
- **Remediation:** Fix both `tool` collisions, enable `<forkCount>1C</forkCount><reuseForks>true</reuseForks>` on `runtime/Java` and `tool` (overridable via `-Dsurefire.forkCount=1`), configure Surefire's `jacoco:prepare-agent` with `<propertyName>jacoco.argLine</propertyName>` and `<destFile>${project.build.directory}/jacoco-${surefire.forkNumber}.exec</destFile>` (`<append>false</append>`), bind a separate `jacoco:prepare-agent-integration` execution with `<propertyName>jacoco.it.argLine</propertyName>` and `<destFile>${project.build.directory}/jacoco-it-${surefire.forkNumber}.exec</destFile>` (`<append>false</append>`) wired into Failsafe `<argLine>@{jacoco.it.argLine} ...</argLine>`, and bind `jacoco:merge` (`jacoco-*.exec` -> `target/jacoco.exec`, verified in `MergeMojo` bytecode to skip cleanly on modules with 0 `.exec` files) before `jacoco:report`. Validate with a 20× 2-vCPU soak test on Linux and Windows.

### 4.4 `MB-11` — Activating `BaseTest.useInMemoryPipeline()` Across Eligible `tool` Suites
- **Severity / Priority:** `P1` (High-ROI Windows & Local `tool` Speedup)
- **Locations:** `tool/test/org/antlr/v4/test/tool/BaseTest.java:163-167`, `BaseTestInMemorySupport.java:1-227`, `tool/test/org/antlr/v4/test/runtime/java/Java.test.stg:21,31,63`
- **Verified Audit (`HEAD 2cbc9f10f`):**
  - Currently **`0 / 184` real `tool` test suites** enable `useInMemoryPipeline()` (only a 3-line fixture in `TestToolVfsIntegrationAndConcurrency.java:698` uses it).
  - **54 suites (`632` tests, `89.6%` of pre-wave `tool` test time)** still compile via disk `javac` + temp dirs:
    - **16 generated `org.antlr.v4.test.runtime.*` suites (`379` tests, `33.4%` of `tool` time):** 100% eligible once `Java.test.stg:21` overrides `useInMemoryPipeline() { return true; }` and `Java.test.stg:31,63` guard `mkdir(tmpdir);` to emit only when `test.SlaveGrammars` or `test.AfterGrammar` is present.
    - **18 handwritten `BaseTest` suites (`161` tests, `21.2%` of `tool` time):** Immediately eligible (excluding `TestRuleVersioning` which spawns an external process, and 12 suites directly asserting on-disk files).
- **Expected Impact:** Eliminates `~4,000–6,000` transient NTFS file creations/deletions scanned by Windows Defender, halves `javac` invocations (`2 -> 1` per test), reuses a thread-confined `StandardJavaFileManager`, and eliminates `1,080` `StreamVacuum` threads + `Piped*Stream` pairs.

### 4.5 `MB-12` — `-T 1C` / `mvnd` Enablement & `maven-build-cache-extension` Contract Specification
- **Severity / Priority:** `P2` (Local DevEx & Parallel Release Builds)
- **Locations:** `runtime/Java/pom.xml:30, 190-194`, `tool/pom.xml:249-263`, `release.{sh,bat}`
- **Verified Thread-Safety Audit (`META-INF/maven/plugin.xml` across all 26 bound plugins):**
  - Every bound plugin in the default/verify lifecycle is `threadSafe=true` **except** `me.sunlan:antlr4-maven-plugin:4.13.2.23` (`runtime/Java/pom.xml:30`, `threadSafe=false`), whereas **`4.13.2.24` (already released and `< 4.13.2.25-SNAPSHOT`) has `threadSafe=true`** and upgrades `maven-plugin-api` from `3.0.5` to `3.10.3` (note: `4.13.2.24` still declares `maven-project:2.2.1`, which is removed once `4.13.2.25` ships and `<antlr4.bootstrap.version>` advances to `4.13.2.25`). (Also note `maven-artifact-plugin:3.7.0` `buildinfo`/`compare` are `threadSafe=false`, so keep Gate G5 `artifact:compare` single-threaded `-T 1`.)
  - Zero cross-module filesystem write races exist under `-T 1C` (all sibling reads—`../runtime-testsuite`, `../perf-testsuite/src`, `../runtime/Java/src`, `../LICENSE.txt`—read tracked source files only).
  - Fixing `MB-08` (`generate-unicode-data` `fork="true"`) + bumping `<antlr4.bootstrap.version>` to `4.13.2.24` (and `4.13.2.25` after release) + changing `runtime/Java/pom.xml:194` to `${project.basedir}/src` makes **`mvn -T 1C`** and **`mvnd`** 100% clean immediately.
- **`maven-build-cache-extension` 5-Blocker Contract (DO NOT enable without `.mvn/maven-build-cache-config.xml`):**
  1. **Undeclared out-of-basedir inputs:** `tool` reads `../runtime-testsuite/{src,resources}`, `../perf-testsuite/src/.../{Java,GroovyLike}.g4`, `-DJDK_SOURCE_ROOT=../runtime/Java/src`, and `../LICENSE.txt` without Maven `<dependency>` edges; `perf-testsuite` reads `../runtime/Java/src/**`; `runtime/Java` & `antlr4-maven-plugin` read `../LICENSE.txt`. Must declare explicit `<extraInputs>` or edits trigger false cache hits.
  2. **6 opaque `maven-antrun-plugin:run` executions** require explicit `<reconcile>` / `<runAlways>` rules.
  3. **Non-standard auxiliary `target/` outputs** (`XPathLexer.interp` read by `TestMiscUtilities.java:58`, `null-processor-classes`, `target/osgi/MANIFEST.MF`, attached `:complete` JAR) must be declared in `<attachedOutputs>`.
  4. **Dynamic matrix properties** (`-Djvm`, `-DENABLE_JACOCO`, `-DargLine`, JDK-activated `jdk9plus-*` profiles, `-Prelease`) must be reconciled into cache keys so JDK 8 cached `verify` never satisfies a JDK 25 run or skips `jacoco.xml`.
  5. **Non-relocatable Takari `test.properties`:** Embeds machine-local absolute paths; mark `takari-lifecycle-plugin:testProperties` `<runAlways>`.

---

## 5. Dependency Hygiene, POM Cleanliness & Enforcer Hardening (`MB-13` – `MB-18`)

### 5.1 `MB-13` — `plexus-xml:4.0.4:test` Dragging Maven 4 `4.0.0-alpha-9` Artifacts
- **Severity / Priority:** `P1` (Dependency Pollution & Future Maven 4 Breakage)
- **Location:** `antlr4-maven-plugin/pom.xml:148-153`
- **Verified Evidence (`mvn -o dependency:tree` & `plexus-xml-4.0.4.pom:55-65`):** `plexus-xml:4.0.4` is the Maven 4 line and transitively pulls `maven-xml-impl:4.0.0-alpha-9`, `maven-api-xml:4.0.0-alpha-9`, `maven-api-meta:4.0.0-alpha-9`, `woodstox-core:6.5.1`, and `stax2-api:4.2.1` onto the test classpath (bypassing Enforcer because `enforceBytecodeVersion` skips `test` scope and `requireReleaseDeps` only bans `-SNAPSHOT`).
- **Remediation:** Pin `org.codehaus.plexus:plexus-xml:3.1.1` (Maven 3.x branch, bytecode major `52`, **0** transitive dependencies, already cached in `~/.m2`).

### 5.2 `MB-14` — `dependency:analyze-only` Violations, `-Pjmh` Shade Leak & `slf4j-api` Downgrade
- **Severity / Priority:** `P1` (Compile/Shade Correctness & Transitive Drift)
- **Verified Evidence (`JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64 mvn -o -B dependency:analyze-only`):**
  1. **4 used-undeclared dependencies:** `org.hamcrest:hamcrest-core:1.3:test` in `tool` (`TestPerformance.java:43-44`); `me.sunlan:antlr4-runtime:${project.version}`, `org.antlr:antlr-runtime:3.5.3`, and `org.antlr:ST4:4.3.4` in `antlr4-maven-plugin` (`Antlr4Mojo.java:11-13`, `GrammarDependencies.java:9`, `Antlr4ErrorLog.java:9,83,91`).
  2. **Scope leak bloating `-Pjmh` `benchmarks.jar` (`perf-testsuite/pom.xml:36-41`):** Zero `.java` files in `perf-testsuite/{src,test}` import `org.antlr.v4.Tool`; `me.sunlan:antlr4` is needed solely on `maven.compile.classpath` for `antrun:generate-perf-grammars`. Declaring it `compile` scope causes `-Pjmh` (`perf-testsuite/pom.xml:85-145`) to shade `antlr4`, `ST4:4.3.4`, `antlr-runtime:3.5.3`, and `treelayout:1.0.3` into `benchmarks.jar`. Switching to `<scope>provided</scope>` keeps it on `maven.compile.classpath` while stripping tool artifacts from the runtime benchmark JAR.
  3. **Unused declared dependencies:** `junit:4.13.2:test` in `runtime-testsuite/pom.xml:42-46` (0 tests); `jmh-generator-annprocess:1.37:provided` in `perf-testsuite/pom.xml:70-75` (redundant with `<annotationProcessorPaths>`); `plexus-utils:4.3.0:provided` in `antlr4-maven-plugin/pom.xml:141-146` (verify removal after tests; keep `org.eclipse.sisu.inject:1.1.2:test` with an inline comment explaining Takari DI pinning).
  4. **Real transitive upper-bound downgrade (`antlr4-maven-plugin/pom.xml:55-85,134-146`):** `plexus-compiler-api:2.19.0` (`compile`) pulls `slf4j-api:1.7.36`, downgrading `maven-compat:3.10.3` / `takari-plugin-testing:3.1.1` (`slf4j-api:2.0.20`) via nearest-wins mediation (also resolved cleanly by `MB-27`).
- **Remediation:** Declare the 4 used-undeclared dependencies, remove the 3 unused ones, change `perf-testsuite` `me.sunlan:antlr4` to `<scope>provided</scope>`, and resolve `slf4j-api` alignment.

### 5.3 `MB-15` — Retiring or Isolating the Dead `antlr4-testgen-maven-plugin` Module
- **Severity / Priority:** `P1` (Reactor Bloat & Legacy Maven 2.0 Dependency Liability)
- **Locations:** `pom.xml:77`, `antlr4-testgen-maven-plugin/**`, `runtime-testsuite/nb-configuration.xml`
- **Verified Evidence:** Zero reactor consumers (`tool/pom.xml:272-307` calls `TestGenerator.main` directly to avoid `MNG-1911`), zero tests (`src/test` absent), unpublished (`central.skipPublishing=true`), `threadSafe=false`, stale copy-pasted 2009 ANTLR 4.0 `src/site/apt/*`, legacy NetBeans `nb-configuration.xml`, and **5 of 9 dependencies unused**—including 2005 Maven 2.0 `maven-plugin-testing-harness:1.1` (`maven-project:2.0`, `wagon-provider-api:1.0-alpha-5`, `plexus-container-default:1.0-alpha-8`).
- **Remediation:** Remove `antlr4-testgen-maven-plugin` from `<modules>` (retire the module, or place behind an opt-in profile with the 5 unused deps, dead `<reporting>`/`site`, and `nb-configuration.xml` deleted and `threadSafe = true` set).

### 5.4 `MB-16` — Enforcer Guardrail Expansion & `antlr4-maven-plugin` API/Prerequisite Alignment
- **Severity / Priority:** `P1` (Structural Prevention of Regressions)
- **Locations:** `pom.xml:457-505`, `antlr4-maven-plugin/pom.xml:26-28, 51, 58`
- **Verified Gaps:**
  1. Missing zero-friction Enforcer rules: `reactorModuleConvergence` (guarantees lockstep versions across all 8 POMs), `banDuplicatePomDependencyVersions`, `banDynamicVersions` (already on plugin classpath via `extra-enforcer-rules:1.11.0`), `<bannedDependencies>` (banning `me.sunlan:antlr4-annotations`, `org.sonatype.oss:*`, `org.apache.maven:maven-project`, and `*-alpha-*`/`*-beta-*` pre-releases), and expanding `enforceBytecodeVersion` to `<scope>provided</scope>` (verified against `~/.m2`: 0 `provided` dependencies exceed root classfile major `52`). Enable `requireUpperBoundDeps` on published modules once `MB-13`/`MB-14` resolve `slf4j-api`.
  2. **Plugin prerequisite vs. compile API skew (`antlr4-maven-plugin/pom.xml:26-28,51,58`):** Declares `<prerequisites><maven>3.6.3</maven></prerequisites>` (`<requiredMavenVersion>3.6.3</requiredMavenVersion>` in `plugin.xml`), yet compiles against `maven-plugin-api:3.10.3` and `maven-core:3.10.3`—risking undetected calls to Maven 3.9/3.10-only methods that fail with `NoSuchMethodError` on Maven 3.6.3 consumers.
- **Remediation:** Add the Enforcer rules above to `pom.xml:475-501`, and either compile `antlr4-maven-plugin` against `3.6.3` APIs or raise its declared minimum Maven version to `3.9.2` (matching `pom.xml:477`).

### 5.5 `MB-17` — Centralizing Dependency/Plugin Management, Stripping `.java` Test Resources & Dead POM Stanzas
- **Severity / Priority:** `P2` (Maintainability & Build Cleanliness)
- **Verified Evidence:**
  1. **Unfiltered `<testResources>`/`<resources>` copying `408` `.java` files into `target/*-classes/`:**
     - `runtime/Java/pom.xml:116-120`: copies **`209`** `.java` files into `target/test-classes/` (`runtime/Java/test` has **`0`** non-`.java` resources!).
     - `tool/pom.xml:173-177`: copies **`184`** `.java` files alongside `8` actual fixture files.
     - `perf-testsuite/pom.xml:151-168`: copies `13` main `.java` files into `target/classes/` and `2` test `.java` files into `target/test-classes/` (`0` non-`.java` test resources).
  2. **Near-empty `<dependencyManagement>` (`pom.xml:107-115`):** Manages only `junit:4.13.2`, leaving `ST4:4.3.4` (3×), Maven `3.10.3` APIs (5×), `jmh:1.37` (3×), `maven-plugin-annotations:3.16.0` (2×), `plexus-compiler-api:2.19.0` (2×), and single-module versions scattered inline; 6 non-bootstrap plugins (`templating-maven-plugin`, `antlr3-maven-plugin`, `takari-lifecycle-plugin`, `maven-project-info-reports-plugin`, `maven-jxr-plugin`, `exec-maven-plugin`) live outside root `<pluginManagement>` (while bootstrap `me.sunlan:antlr4-maven-plugin` at `runtime/Java/pom.xml:190-195` intentionally stays pinned to `${antlr4.bootstrap.version}`).
  3. **Repeated `<proc>none</proc>` (5×):** Set `<proc>none</proc>` once in root `<pluginManagement>` and override only on `runtime/Java` `default-compile` and `perf-testsuite` `default-compile` (scoping JMH's `<annotationProcessorPaths>` strictly to `default-compile`).
  4. **Dead stanzas & schema drift:** Remove empty root `<build><plugins>` stubs (`pom.xml:507-520`, duplicating `<pluginManagement>` on `pom`-packaged modules), dead `maven-site-plugin:3.22.0` / `<reporting>` blocks (which omit root Javadoc `locale`/`notimestamp`/`doclint`), redundant child `<url>` entries, and standardize all 8 POMs on `https://maven.apache.org/xsd/maven-4.0.0.xsd`. Evaluate retiring unused `maven-release-plugin:3.3.1` (`pom.xml:395-404`, updating `packaging-osgi-and-release-invariants.md:28` if removed).

### 5.6 `MB-18` — `.mvn/jvm.config` & SHA-256-Pinned Maven Wrapper (`mvnw` / `mvnw.cmd`)
- **Severity / Priority:** `P2` (Contributor & CI Consistency)
- **Locations:** Repository root (currently zero `.mvn/` files), `.github/workflows/build-test.yml:28-29, 90, 106, 118, 152, 172, 234, 252`
- **Verified Evidence:** CI pins Maven `3.9.16` via `.github/actions/setup-maven` and repeats `MAVEN_OPTS: -Xmx1g -Djava.awt.headless=true` 7 times across `build-test.yml`, while developer hosts drift (e.g., `3.9.15` vs. `3.9.16`).
- **Remediation:** Add `.mvn/jvm.config` (`-Xmx1g -Djava.awt.headless=true`) and an `only-script` Maven Wrapper (`mvnw` + `mvnw.cmd` + `.mvn/wrapper/maven-wrapper.properties` pinned to `3.9.16` with `distributionSha256Sum`, keeping **zero binary `.jar` blobs** in git). Do **not** place `-T` or `-B` in `.mvn/maven.config` to preserve IDE and single-threaded Gate G5 `artifact:compare` compatibility.

---

## 6. GitHub Actions CI/CD, Cross-OS Reproducibility & Supply-Chain Hardening (`MB-19` – `MB-25`)

### 6.1 `MB-19` — Codecov Coverage Blindness & External-Fork PR Failure
- **Severity / Priority:** `P0` (Coverage Accuracy & External Contributor PR Breakage)
- **Locations:** `.github/workflows/build-test.yml:136-148`, `pom.xml:165-180`
- **Verified Defects:**
  1. `build-test.yml:145` sets `disable_search: true` with `files: runtime/Java/target/site/jacoco/jacoco.xml,tool/target/site/jacoco/jacoco.xml`, silently omitting `antlr4-maven-plugin/target/site/jacoco/jacoco.xml` (8 production classes, 46 tests, 3 dedicated coverage suites).
  2. `fail_ci_if_error: true` (`line 146`) with `token: ${{ secrets.CODECOV_TOKEN }}` fails on external fork PRs (where GitHub strips secrets to `""`) or transient Codecov 5xx errors, **aborting the downstream Gate G5 Reproducible Builds step (`lines 148-167`)**.
- **Remediation:** Add `antlr4-maven-plugin/target/site/jacoco/jacoco.xml` to `files:`, gate Codecov on same-repo events (or set `fail_ci_if_error: ${{ github.event_name == 'push' }}`), and ensure `jacoco:report` reflects Failsafe IT probes (`MB-05`).

### 6.2 `MB-20` — Eliminating Redundant Test Rebuilds in Gate G5, `release.bat` & GraalVM + `setup-maven` Fixes
- **Severity / Priority:** `P1` (CI Efficiency & Cross-OS Installer Correctness)
- **Locations:** `.github/workflows/build-test.yml:163-166, 179, 255`, `runtime/Java/pom.xml:349-361`, `.github/actions/setup-maven/action.yml:29, 78-122`
- **Verified Inefficiencies & Defects:**
  1. **Gate G5 (`lines 163-166`) & `release.bat --dry-run` (`line 179`):** Gate G5 Pass 1 (`line 163`) and `release.bat --dry-run` (`line 179`) pass `-DskipTests -DskipITs`, while Gate G5 Pass 2 (`lines 164-166`) passes `-Dtest=NonExistentUnitTest -Dsurefire.failIfNoSpecifiedTests=false` (so `runtime/Java` Failsafe ITs run under `TZ=America/Los_Angeles` and `-Prelease`). Because all three leave `maven.test.skip=false` and `tool/pom.xml:78,278` gates `generate-runtime-tests` on `${maven.test.skip}`, **all `442` `.stg` templates are parsed to regenerate all 16 `Test*.java` files and all `423` test `.java` files are compiled** on Pass 1, Pass 2, and `release.bat --dry-run` (confirmed in Run `53119928747`: the 3 test-compile warnings printed 3 times on Linux JDK 8!). Zero modules produce/consume a `test-jar`.
  2. **GraalVM Step 2 (`line 255`):** `mvn -pl tool -am verify -DskipTests -DskipITs -Pnative-image` re-executes `runtime/Java`, `generate-runtime-tests`, 400+ test compilations, and `maven-shade-plugin` on the workspace already built and verified by Step 1 (`line 242`). *(Note: invoking `mvn -pl tool antrun:run@build-native-cli` directly fails on clean CI runners / bumped versions because `antrun:run` declares `<requiresDependencyResolution>test</requiresDependencyResolution>` and Step 1 ran `verify`, not `install`, so `me.sunlan:antlr4-runtime:${project.version}` is absent from `~/.m2`.)*
  3. **`setup-maven/action.yml` bugs:**
     - `lines 78-82`: `elif command -v pwsh` calls `cygpath -w` unconditionally—crashing on Ubuntu runners (which pre-install `pwsh` without `cygpath`) if `unzip` is ever absent, before reaching the working `jar xf` fallback.
     - `lines 88-95`: `jar xf` fallback checks `[ -n "${JAVA_HOME:-}" ]` without verifying `[ -x "${JAVA_HOME_POSIX}/bin/jar" ]`; `line 104` restores `+x` only on `bin/mvn` (not `bin/mvnDebug`).
     - `line 29`: Windows cache validation checks `[ -f "${MAVEN_DIR}/bin/mvn.cmd" ]` (passes on 0-byte truncated file) instead of `[ -s ... ]` + version probe.
     - `lines 118-122`: Appends `GITHUB_PATH` without exporting `MAVEN_HOME` / `M2_HOME` to `GITHUB_ENV`, leaving pre-installed runner `M2_HOME` pointing at an older Maven.
- **Remediation:**
  1. Use `-Dmaven.test.skip=true` in Gate G5 Pass 1, Pass 2, and `release.bat --dry-run`. Hoist `<systemPropertyVariables>` (`antlr4.runtime.jar`, `antlr4.project.version`, `antlr4.output.timestamp`) in `runtime/Java/pom.xml:354-360` to plugin-level `<configuration>` (otherwise CLI `failsafe:integration-test` runs execution `default-cli` with `null` properties and silently skips `RuntimePackagingManifestIT`'s non-UTC DOS timestamp and version assertions!), then immediately after Pass 2 run `TZ=America/Los_Angeles mvn -pl runtime/Java test-compile failsafe:integration-test failsafe:verify` (or `failsafe:integration-test@default failsafe:verify@default`).
  2. In GraalVM CI (`build-test.yml:242-255`), either invoke `native-image` directly in Step 2 against Step 1's already-packaged `tool/target/antlr4-*-complete.jar` (retaining `-Pnative-image` in `tool/pom.xml` for standalone local `mvn -pl tool -am verify -Dmaven.test.skip=true -Pnative-image`), or pass `-Pnative-image` directly into Step 1 so `build-native-cli` runs once during `tool`'s `verify` phase with zero second Maven invocation.
  3. Guard `cygpath -w`, validate `bin/jar` executability, strengthen Windows `mvn.cmd` cache validation, `chmod +x` all `bin/mvn*`, and export `MAVEN_HOME`/`M2_HOME` to `GITHUB_ENV` in `setup-maven/action.yml`.

### 6.3 `MB-21` — Immutable Action SHA Pinning, Dependabot Java-8 Ignores & Maven Cache Hygiene
- **Severity / Priority:** `P1` (Supply-Chain Security & Cache Determinism)
- **Locations:** `.github/workflows/build-test.yml:41-59, 138, 156-163, 191-208`, `.github/actions/setup-maven/action.yml:15`, `.github/dependabot.yml:18-31`
- **Verified Findings:**
  1. **Mutable action tags:** All 5 external actions use mutable tags (`@v7`/`@v6`/`@v1`), including credential-receiving third-party `codecov/codecov-action@v7` (`CODECOV_TOKEN`) and `graalvm/setup-graalvm@v1` (`github.token`, long-lived `@v1` with Node 24 migration risk).
  2. **Missing Java-8-ceiling Dependabot ignores (`.github/dependabot.yml:23-26`):** Only `me.sunlan:antlr4-maven-plugin` is ignored, omitting all 3 documented Java 8 bytecode ceilings (`org.apache.felix:maven-bundle-plugin >= 6.0.0`, `io.takari.maven.plugins:takari-lifecycle-plugin >= 2.0.0`, `com.carrotsearch:hppc >= 0.10.0`).
  3. **6-way `cache: 'maven'` write race & SNAPSHOT pollution (`build-test.yml:59, 156-163, 208`):** All 6 Linux legs write the exact same `setup-java` Maven cache key (and all 6 Windows legs share one key). Faster non-JDK-8 legs win the save race, dropping JaCoCo and `-Prelease` plugins from cache; conversely, when Linux JDK 8 wins on `-SNAPSHOT`, `cleanup_non_snapshot` (`lines 157-159`) intentionally leaves `-SNAPSHOT` artifacts installed by Gate G5 Pass 1 inside the shared `~/.m2` cache.
- **Remediation:** Pin all 5 actions to immutable 40-char commit SHAs with `# vX.Y.Z` comments (verifying `graalvm/setup-graalvm` Node runtime via `gh api`); add the 3 `ignore:` blocks to `.github/dependabot.yml`; make Gate G5's `EXIT` trap unconditionally remove `${HOME}/.m2/repository/me/sunlan/*/${PROJECT_VER}` (for both SNAPSHOT and non-SNAPSHOT).

### 6.4 `MB-22` — Runner OS Decoupling (`ubuntu-24.04`, `windows-2025`) & Branch-Protection-Safe Doc Filtering
- **Severity / Priority:** `P1` (CI Maintainability & ~38% Compute Reduction)
- **Locations:** `.github/workflows/build-test.yml:18, 37, 86, 103, 137, 149, 169, 187`
- **Verified Findings:**
  1. Five `if:` expressions hardcode `matrix.os == 'ubuntu-22.04'` / `matrix.os != 'ubuntu-22.04'` instead of `runner.os == 'Linux'` / `runner.os == 'Windows'`. Bumping `ubuntu-22.04` (approaching Ubuntu LTS Standard Support EOL in April 2027) to `ubuntu-24.04` without editing all 5 conditions silently skips JaCoCo/Codecov/Gate G5 and runs `release.bat` with `shell: cmd` on Linux!
  2. Floating `windows-latest` (`windows-2025-vs2026`) can break GraalVM Native Image's MSVC toolchain unexpectedly.
  3. Zero path filtering causes pure `doc/**` / `.agents/**` / `*.md` commits (~38% of recent commits, zero test dependencies—keeping `LICENSE.txt` triggering builds since it is packaged into JARs) to burn all 12 legs (`~59` Linux-equivalent billable minutes per push).
- **Remediation:** Replace all 5 hardcoded OS predicates with `runner.os == 'Linux'` / `runner.os == 'Windows'`; migrate to `ubuntu-24.04` and pin `windows-2025`; introduce a 5-second `changes` preflight job gating `test`/`graalvm` paired with an `if: always()` `build-gate` aggregator job so branch protection never stalls on doc-only PRs.

### 6.5 `MB-23` — Closing Missing CI Gates (`release.sh`, JDK 17/25 `--release 8`, Gradle Relocation, Gate G4 AP/JPMS)
- **Severity / Priority:** `P1` (Eliminating Manual-Only Verification Blind Spots)
- **Locations:** `.github/workflows/build-test.yml`, `AGENTS.md:8`, `.agents/skills/verify-packaging-and-release/SKILL.md:27-45`
- **Verified Blind Spots:**
  1. **`release.sh --dry-run` never tested in CI** (asymmetric with Windows `release.bat --dry-run`; neither OS tests the non-JDK-8 fail-fast guard).
  2. **JDK 11+ Build-JDK (`-Dmaven.compiler.release=8`) never tested in CI** (`jdk9plus-null-processor` and `jdk9plus-testgen` profiles are 100% untested in CI, allowing `MB-04`'s dropped `-Xlint:-options` bug to go undetected!).
  3. **Gradle relocation (`runtime/JavaAnnotations` / `gradle/gradle#30468`)** is manual-only in `SKILL.md:44-45`.
  4. **Gate G4 cross-JDK consumer AP (`RuleDependencyProcessor` compiled with `-Xlint:all -Werror` *without* `-proc:none`) + JPMS `--module-path`** (`requires org.antlr.antlr4.runtime;`) is manual-only in `SKILL.md:27-31`.
- **Remediation:** Add `release.sh --dry-run` + negative JDK-8 check on Linux JDK 8; add a fast Linux JDK 21/25 build-JDK smoke step (`mvn -pl runtime/Java,tool -am test-compile -Dmaven.compiler.release=8` + `runtime/Java` `verify`); add automated Gradle relocation and Gate G4 AP/JPMS `--module-path` smoke checks on Linux CI.

### 6.6 `MB-24` — `.gitattributes` Cross-OS Reproducibility & CI Rule Synchronization
- **Severity / Priority:** `P2` (Cross-OS Artifact Determinism)
- **Locations:** `.gitattributes:1-5`, `.agents/rules/ci-workflow-invariants.md:18-22`
- **Verified Evidence:** `.gitattributes` enforces `eol=lf` only on `*.sh` and `*.stg`. Packaged text files (`*.java`, `LICENSE.txt`, `THIRD-PARTY-LICENSES.txt`, `*.properties`, `*.json`, `META-INF/services/*`, `META-INF/gradle/*`) inherit `* text=auto`, producing CRLF on Windows and LF on Linux—causing cross-OS JAR and `-sources.jar` checksum divergence if a release is cut on Windows. Binary assets (`19` `.png`, `8` `.pdf`) also lack explicit `binary` attributes. In addition, `ci-workflow-invariants.md:18-22` omits `graalvm/setup-graalvm` and codifies the stale Gate G5 `-DskipTests -DskipITs` pattern.
- **Remediation:** Add explicit `text eol=lf` rules for packaged source/resource/metadata extensions and `*.png binary` / `*.pdf binary` in `.gitattributes`, and update `ci-workflow-invariants.md` when landing `MB-19`–`MB-23`.

### 6.7 `MB-25` — Phase 4 Packaging & Supply-Chain Evolution (`PKG-10/12/19`, SLSA Provenance)
- **Severity / Priority:** `P3` (Strategic Standards Roadmap)
- **Locations:** `doc/opt-plans/packaging-and-release-standards-optimization-plan.md`, `pom.xml`, `runtime/Java/pom.xml`, `.github/workflows/`
- **Scope:** Track and stage the remaining non-blocking Phase 4 items from the Packaging Plan:
  1. **`PKG-10`:** Multi-Release `META-INF/versions/9/module-info.class` on `antlr4-runtime` (`moditect-maven-plugin:1.3.0.Final`) enabling `jlink` custom runtime images (gated on `TestRig` modular access, `jlink`, and downstream Groovy).
  2. **`PKG-12`:** Optional `.module` Gradle Module Metadata (`org.gradlex:gradle-module-metadata-maven-plugin:1.1`) declaring strictly ABI-sound `com.tunnelvisionlabs:*` capabilities (**never** `org.antlr:antlr4-runtime`), explicitly excluding `runtime/JavaAnnotations`, and gated on `artifact:compare` + `apache/groovy` verification.
  3. **`PKG-19`:** Reproducible CycloneDX SBOM (`cyclonedx-maven-plugin:2.9.1` with `includeBomSerialNumber=false`, `includeProvidedScope=false` so `icu4j:77.1` never leaks into `antlr4` SBOM).
  4. **SLSA / Sigstore Provenance:** `actions/attest-build-provenance` + SHA-256 manifests for GitHub Release artifacts (`antlr4-complete.jar`, Native Image CLI binaries) if moving to CI-assisted releases.

---

## 7. Maven 4 Readiness Roadmap (`MB-26` – `MB-28`)

Migrating `Antlr4Mojo` to the native Maven 4 Plugin API (`org.apache.maven.api.plugin.annotations.Mojo`) requires Java 17+, which is intentionally out of scope while Java 8 (`major 52`) remains mandatory. The items below ensure clean execution on both **Maven 3.9.x** and **Maven 4's v3 compatibility layer** while preserving Java 8 bytecode.

### 7.1 `MB-26` — `Antlr4Mojo` Parameter Hygiene & `plexus-build-api` Migration Trade-Off
- **Severity / Priority:** `P2`
- **Locations:** `antlr4-maven-plugin/src/main/java/org/antlr/mojo/antlr4/Antlr4Mojo.java:80,86,293,318,330`, `antlr4-maven-plugin/pom.xml:81-85`
- **Verified Evidence:**
  1. `Antlr4Mojo.java:318,330` emit deprecated `${basedir}` in `plugin.xml:310,321` (removed in Maven 4) -> replace with `${project.basedir}`.
  2. `Antlr4Mojo.java:293` uses `@Parameter(property = "project", required = true, readonly = true)` (anti-pattern/deprecated in Plugin Tools 3.x/4.x; contrast `mojoExecution` at `L343` using `defaultValue = "${mojoExecution}"`) and lines `80,86` bind both `inputEncoding` and `outputEncoding` to the same user property `project.build.sourceEncoding` -> use `defaultValue = "${project}"` and `defaultValue = "${project.build.sourceEncoding}"` with distinct properties (`antlr4.inputEncoding` / `antlr4.outputEncoding`).
  3. **`org.sonatype.plexus:plexus-build-api:0.0.7` (2010) vs. `org.codehaus.plexus:plexus-build-api:1.2.0` (verified from `~/.m2` POM/JAR):** `0.0.7` ships legacy `META-INF/plexus/components.xml` (zero `META-INF/sisu/javax.inject.Named` index). However, `org.codehaus.plexus:plexus-build-api:1.2.0` is **not** a drop-in upgrade: it renames `org.sonatype.plexus.build.incremental.BuildContext` to `org.codehaus.plexus.build.BuildContext` (requiring source migration across `Antlr4Mojo`, `Antlr4ErrorLog`, `ContentPreservingOutputWriter`, and tests) **and** its POM transitively pulls `org.slf4j:slf4j-api:1.7.36` (re-introducing the `1.7.36 < 2.0.20` downgrade that `MB-27` removes), `org.sonatype.plexus:plexus-build-api:0.0.7` itself, and pre-release `org.eclipse.sisu:org.eclipse.sisu.plexus:0.9.0.M2` (conflicting with `MB-16` pre-release bans).
- **Remediation:** Land items 1–2 immediately, and **retain `org.sonatype.plexus:plexus-build-api:0.0.7`** while on Maven 3.9.x (dropping `BuildContext` cleanly during the future Maven 4 native API migration rather than incurring `1.2.0`'s package break, `slf4j-api:1.7.36` regression, and `-M2` milestone dependency).

### 7.2 `MB-27` — Replacing `plexus-compiler-api` with Java NIO & Auditing `maven-compat` Removal
- **Severity / Priority:** `P2`
- **Locations:** `antlr4-maven-plugin/pom.xml:75-79, 134-139`, `Antlr4Mojo.java:26-29, 611-621`
- **Verified Evidence:**
  1. `plexus-compiler-api:2.19.0` is used solely for `SimpleSourceInclusionScanner` (glob include/exclude matching), yet pulls `org.slf4j:slf4j-api:1.7.36:compile` into `antlr4-maven-plugin`'s published dependencies (causing `MB-14`'s `1.7.36 < 2.0.20` upper-bound downgrade). Replacing it with ~40 LOC of standard JDK 8 NIO `Files.walkFileTree` + `FileSystem.getPathMatcher("glob:...")` eliminates both `plexus-compiler-api` and `slf4j-api` from the plugin's compile classpath.
  2. `maven-compat:3.10.3:test` is flagged unused by `dependency:analyze-only` and is removed in Maven 4; verify test suite execution without it and remove if Takari does not require it at runtime.

### 7.3 `MB-28` — Structural Maven 4 Compatibility Checklist (Paths, Consumer POM, Takari Replacement)
- **Severity / Priority:** `P3`
- **Locations:** `perf-testsuite/pom.xml:156`, `tool/pom.xml:81,95,281,297`, `antlr4-maven-plugin/pom.xml:114-125,189-202`
- **Action Plan:**
  1. Prefix bare relative `<directory>../runtime</directory>` (`perf-testsuite/pom.xml:156`) with `${project.basedir}/..` immediately (and keep `modelVersion 4.0.0` while supporting Maven 3.9.x).
  2. When Maven 4 becomes the minimum build version: replace `${project.basedir}/..` with `${session.rootDirectory}`, replace `tool`'s `runtime-testsuite` `antrun` compile workaround with a standard `<scope>test</scope>` dependency (stripped automatically from Maven 4's published consumer POM), and migrate `takari-lifecycle-plugin:1.13.10` / `takari-plugin-testing:3.1.1` integration tests to `maven-invoker-plugin` or Maven 4's official plugin-testing harness.

---

## 8. Explicit Non-Goals & Architectural Rejections Registry

| Rejected / Deferred Proposal | Concrete Technical Evidence |
|---|---|
| **Migrate the build from Maven to Gradle** | Severe blocker in `antlr4-maven-plugin` (`maven-plugin-tools:3.16.0` + Takari); Gradle 9 JDK 17+ daemon vs. JDK 8 baseline; Gradle hardcoded `1980-02-01` ZIP timestamps breaking `RuntimePackagingManifestIT`; zero official Central Portal plugin; `0` consumer upside; negative net ROI (`26–38` person-days upfront + `30–60 h/yr` tax vs. Maven-native optimizations). |
| **Bump `maven-bundle-plugin` to `6.x`, `takari-lifecycle-plugin` to `2.x`, or `hppc` to `0.10.x`** | Bytecode-verified Java version floor violations (`6.x` pulls Java 17 `major 61` `bndlib:7.x`; `takari 2.x` and `hppc 0.10.x` require Java 11 `major 55`), breaking OpenJDK 8 builds and `enforceBytecodeVersion 1.8`. Must stay explicitly ignored in `.github/dependabot.yml` (`MB-21`). |
| **Enable Surefire thread-level `parallel=classes\|methods`** | Unsound across all 3 main test modules due to `50+` `System.setOut/Err/In` captures, `System.setSecurityManager`, `Locale.setDefault`, `29` `System.setProperty` mutations, `STGroup` static flags, and the JVM-global `ColdEdgeSingleFlight` table. Use OS-process `forkCount=1C` instead (`MB-10`). |
| **Enable `forkCount > 1` on `antlr4-maven-plugin`** | `takari-plugin-testing:3.1.1` `AbstractTestResources.getBasedir()` asserts `dir.mkdirs()` (TOCTOU race on `target/test-projects` after `clean`), and the 46-test suite runs in only `5.5–6.6 s` single-fork. |
| **Enable `maven-build-cache-extension` with default settings** | Unsafe without explicit `.mvn/maven-build-cache-config.xml` covering all 5 blockers in `MB-12` (undeclared `../runtime-testsuite` / `../perf-testsuite` / `../runtime/Java/src` inputs, 6 opaque `antrun` goals, auxiliary `target/` artifacts, `-Djvm`/`-DENABLE_JACOCO` matrix keys, and non-relocatable Takari `test.properties`). |
| **Declare `org.antlr:antlr4-runtime` capability in `.module` metadata** | Verified binary incompatibilities (`ANTLRErrorListener`, `TokenFactory`, simulator constructors, absent `LexerATNConfig`) would cause silent substitution `NoSuchMethodError` in third-party libraries (Hibernate, Checkstyle, Spark). |

---

## 9. Phased Execution Roadmap & Quantified Impact

### 9.1 Wave Schedule (1-to-1 Bijection with Master Matrix)

Every single proposal ID (`MB-01` through `MB-28`, `28` total) maps to **one and only one** wave:

| Wave | Theme & Landing Order | Included IDs (Exact Count) | Total Est. Effort | Mandatory Exit Gate |
|---|---|---|---:|---|
| **Wave 1** | **Correctness, Release Safety, Compiler/Javadoc/Coverage Gates** | `MB-01`, `MB-02`, `MB-03`, `MB-04`, `MB-05`, `MB-06`, `MB-07`, `MB-19` (**8 IDs**) | `~18.5 h` | OpenJDK 8 + 25 clean `mvn verify -DENABLE_JACOCO=true` (`0` javac warnings, `0` javadoc errors under `html,syntax,reference`), `ToolPackagingIT` passing, `release.{sh,bat} --dry-run` verified, `verify-native-image.sh` enhanced checks passing |
| **Wave 2** | **Build Performance, Incrementalism, Parallel Forking & CI Speed** | `MB-08`, `MB-09`, `MB-10`, `MB-11`, `MB-12`, `MB-20` (**6 IDs**) | `~23.5 h` | Incremental `mvn test -pl tool -Dtest=TestATN` skips `TestGenerator` & `testCompile`; `mvn -T 1C verify` green with 0 thread-safety warnings; 20× 2-vCPU soak test on `forkCount=1C` + per-fork JaCoCo merge passes on Linux & Windows; Gate G5 `artifact:compare` 0-byte diff |
| **Wave 3** | **Dependency/POM Hygiene, Enforcer, CI Supply-Chain & Missing Gates** | `MB-13`, `MB-14`, `MB-15`, `MB-16`, `MB-17`, `MB-18`, `MB-21`, `MB-22`, `MB-23`, `MB-24` (**10 IDs**) | `~21.5 h` | `mvn dependency:analyze-only` clean across all active modules; Enforcer (`reactorModuleConvergence`, `banDynamicVersions`, `provided` bytecode, `requireUpperBoundDeps`) green; `./mvnw --version` = `3.9.16`; 12/12 CI legs green on `ubuntu-24.04` + `windows-2025` + new CI gates |
| **Wave 4** | **Maven 4 Readiness & Phase 4 Supply-Chain Evolution** | `MB-25`, `MB-26`, `MB-27`, `MB-28` (**4 IDs**) | `~25–33 h` | `antlr4-maven-plugin` zero `slf4j-api`/`plexus-compiler-api` compile deps (`0.0.7` retained until Maven 4 native API migration); Maven 4 v3-compat smoke build green; Phase 4 `PKG-10`/`12`/`19` gated on `jlink` + Groovy (`daniellansun/groovy-parser` JDK 8 & `apache/groovy` JDK 25) + `artifact:compare` |
| **Total** | **All 4 Waves** | **`MB-01` – `MB-28` (`8 + 6 + 10 + 4 = 28` IDs)** | **`~88.5–96.5 h`** | **Zero runtime performance/ABI regression; 100% Gates G1–G6 preserved** |

*(Waves 1–3 deliver ~95% of all correctness, speed, hygiene, and CI security gains in `~63.5` engineer-hours without waiting on Maven 4 or MR-JAR evolution.)*

### 9.2 Projected Wall-Clock & Runner-Minute Savings

Distinguishing **Measured Baseline** (Run `53119928747`, HEAD `2cbc9f10f`) from **Projected** post-Wave 1–3 outcomes:

| Workflow / Metric | Measured Baseline (`2cbc9f10f`) | Projected Post-Wave 1–3 | Primary Drivers |
|---|---:|---:|---|
| **Linux JDK 8 + JaCoCo `mvn verify`** | `82 s` (`tool` `56.6 s`) | **`~45–55 s`** (`-33%` to `-45%`, Projected) | `MB-10` (`forkCount=1C`) + `MB-11` (in-memory `BaseTest`) |
| **Linux JDK 8 Gate G5 (Reproducible Builds)** | `55 s` (`2×` redundant test compiles in Pass 1 & Pass 2) | **`~28–36 s`** (`-35%` to `-49%`, Projected) | `MB-20` (`-Dmaven.test.skip=true` + hoisted-config `runtime/Java` Pass-2 IT) |
| **Windows JDK 8 `mvn verify` + `release.bat`** | `119 s` + `37 s` (`tool` `90 s`) | **`~50–70 s` + `~20 s`** (`-45%` to `-55%`, Projected) | `MB-10` (`forkCount=1C`) + `MB-11` (zero-disk Defender relief) + `MB-20` |
| **GraalVM Step 2 (`-Pnative-image`) overhead** | Rebuilds `runtime` + `tool` + 423 tests + `shade` before `native-image` | **Saves `~15–25 s` per OS** (Projected) | `MB-20` (invoke `native-image` directly on Step 1's `:complete` JAR or pass `-Pnative-image` to Step 1) |
| **Local incremental `mvn test -pl tool -Dtest=X`** | Rewrites 16 `Test*.java` + recompiles 200 test files (`83.4k` LOC) + 4 `.bin` | **Skips codegen & untouched `testCompile` (`~5–10 s` saved per run)** (Projected) | `MB-09` (`<uptodate>` + content-preserving writes) + `MB-12` (`mvnd`) |
| **Weekly CI runner-minutes (incl. ~38% doc/agent commits)** | `~59.0` Linux-eq. min / push | **`~50–65%` cumulative reduction** (Projected) | `MB-22` (doc preflight) + `MB-10` + `MB-11` + `MB-20` |

---

## 10. Behavioral Change & Risk Register

Every intentional behavioral change introduced by this plan is explicitly documented below:

| Change ID | Observable Behavioral Shift | Compatibility & Mitigation |
|---|---|---|
| `MB-03` | `mvn javadoc:javadoc` and `-Prelease` fail on malformed HTML, unescaped `<`/`>`/`&`, and broken `@link` tags (`<doclint>html,syntax,reference</doclint>`) | All ~36 pre-existing defects are fixed in the same commit; `-Ddoclint=none` remains available as an emergency CLI override. |
| `MB-04` | `mvn compile` / `test-compile` fail on `-Xlint` warnings (`<failOnWarning>true</failOnWarning>`); JDK 9+ builds automatically apply `--release 8` + `-Xlint:-options` | The 3 live test warnings are fixed first; `-Dmaven.compiler.failOnWarning=false` allows temporary local bypass while prototyping. |
| `MB-05` | Plain `mvn test` / `mvn verify` / `release.{sh,bat}` now pass JVM `-ea` (extending assertions to custom child `ClassLoader`s and OSGi bundles beyond Surefire's AppClassLoader default), `-Djava.awt.headless=true`, and `antlr.testinprocess=true` by default; `./test.sh` runs `mvn verify -DENABLE_JACOCO=true "$@"` without forced `clean` | Strictly safer default; pass `-Dantlr.headless=false` for interactive `TreeViewer` dialog testing, `-DargLine="-Xmx2g"` additively without losing `-ea`/headless, and `./test.sh clean` when a clean build is desired. |
| `MB-10` | Surefire in `runtime/Java` and `tool` runs `forkCount=1C` instead of `1` | Overridable via `-Dsurefire.forkCount=1`; requires fixing both `tool` cross-fork collisions, separating Failsafe `jacoco-it-${surefire.forkNumber}.exec`, and running a 20× 2-vCPU soak before landing. |
| `MB-14` / `MB-27` | `perf-testsuite` `-Pjmh` `benchmarks.jar` no longer bundles `antlr4` / `ST4` / `antlr-runtime:3.5.3` / `treelayout`; `antlr4-maven-plugin` drops transitive `plexus-compiler-api` / `slf4j-api:1.7.36` | Confirmed zero source imports of `Tool` in `perf-testsuite`; smaller, cleaner `benchmarks.jar` and cleaner Maven plugin classpath. |
| `MB-15` | `antlr4-testgen-maven-plugin` removed from default reactor (or retired) | Unpublished internal module with zero consumers and zero tests; `tool` continues invoking `runtime-testsuite`'s `TestGenerator` directly. |
| `MB-24` | `.gitattributes` forces LF on packaged text files (`*.java`, `LICENSE.txt`, `META-INF/**`, `*.properties`, `*.json`) on Windows checkouts | Ensures cross-OS byte-identical JARs and `-sources.jar`; modern Windows editors/IDEs (`IntelliJ`, `VS Code`) handle LF transparently. |
| `MB-26` | `Antlr4Mojo` splits `inputEncoding` (`antlr4.inputEncoding`) and `outputEncoding` (`antlr4.outputEncoding`), both defaulting to `${project.build.sourceEncoding}` | 100% backward-compatible with POM XML `<inputEncoding>` / `<outputEncoding>` and `-Dproject.build.sourceEncoding=...`, while enabling independent CLI overrides. |
