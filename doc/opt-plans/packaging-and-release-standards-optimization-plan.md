# Packaging, Modularity & Release Standards Optimization Plan (`me.sunlan/antlr4`)

- **Target Release Line:** `4.13.2.25-SNAPSHOT` -> `4.13.2.25` (with `4.14.0` retirement milestone for transitional relocation coordinates)
- **Authoritative Baseline Commit:** `2fb273d57` (`opt` branch; latest published release tag `4.13.2.24`)
- **Upstream Reference Baseline:** `https://github.com/antlr/antlr4` (`4.13.2` release tag and `dev` branch at `4.13.3-SNAPSHOT`)
- **Bytecode & Build Toolchain Floor:** Java 8 bytecode (`-source/-target 1.8`, classfile major `52`, `-Xlint -Xlint:-serial`); authoritative reactor build on OpenJDK 8 with Apache Maven `>= 3.9.2` (required by `central-publishing-maven-plugin:0.12.0`); runtime test portability across OpenJDK 8, 11, 17, 21, and 25 with `0` `--add-opens`
- **License & Dependency Constraints:** Strictly `BSD-3-Clause` clean-room design; `0` external runtime dependencies added to `antlr4-runtime`; `com.ibm.icu:icu4j` strictly `<scope>provided</scope>`
- **Scope Boundary:** Governs the orthogonal packaging, modularity, and release-engineering domain only; complements (and does not replace) `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md` or archived `doc/opt-plans/optimization-plan-34f440ee.md`
- **Expert Seminar Panel:** Java & JPMS Standards Architect, OSGi Core R7/R8 & Bnd Packaging Architect, Maven/Gradle & Sonatype Central Portal Release Architect
- **Status:** Reviewed Specification (v2.0) — Revised Following Evidence-Grounded Adjudication of `doc/opt-plans/review-packaging-and-release-standards-optimization-plan.md` (Pending Implementation Verification)

---

## Table of Contents

- [1. Executive Summary & Normative Standards Verdict](#1-executive-summary--normative-standards-verdict)
- [2. Forensic Comparison: Upstream `antlr/antlr4` vs. `me.sunlan/antlr4` (`opt`)](#2-forensic-comparison-upstream-antlrantlr4-vs-mesunlanantlr4-opt)
- [3. Artifact Ownership & Eliminating Duplicate Classes (`PKG-1`–`PKG-3`)](#3-artifact-ownership--eliminating-duplicate-classes-pkg-1pkg-3)
- [4. Java & Annotation Processor Compliance Across JDK 8–25 (`PKG-4`–`PKG-5`)](#4-java--annotation-processor-compliance-across-jdk-825-pkg-4pkg-5)
- [5. OSGi Core R7/R8 & Bnd Compliance Architecture (`PKG-6`–`PKG-8`)](#5-osgi-core-r7r8--bnd-compliance-architecture-pkg-6pkg-8)
- [6. JPMS Modularity & Gradle Ecosystem Architecture (`PKG-9`–`PKG-12`)](#6-jpms-modularity--gradle-ecosystem-architecture-pkg-9pkg-12)
- [7. Maven POM Modernization, Published Scope, Reproducible Builds & Central Portal Pipeline (`PKG-13`–`PKG-19`)](#7-maven-pom-modernization-published-scope-reproducible-builds--central-portal-pipeline-pkg-13pkg-19)
- [8. Master Proposal Matrix, Phased Execution Schedule, Verification Gates & Behavioral Change Register](#8-master-proposal-matrix-phased-execution-schedule-verification-gates--behavioral-change-register)
- [9. Explicit Rejections & Non-Goals Registry](#9-explicit-rejections--non-goals-registry)

---

## 1. Executive Summary & Normative Standards Verdict

### 1.1 Normative Verdict on Duplicate Classes Across `antlr4-runtime.jar` and `antlr4-annotations.jar`

> **Verdict: NON-CONFORMANT.** Shipping the four compiled classes `NotNull.class`, `Nullable.class`, `NullUsageProcessor.class`, and `NullUsageProcessor$1.class` (all in package `org.antlr.v4.runtime.misc`) inside **both** published artifacts `me.sunlan:antlr4-runtime` and `me.sunlan:antlr4-annotations` violates normative modularity, packaging, and release standards across **JPMS (JLS SE 21 §7.3/§7.4.3, JEP 261)**, **OSGi Core R7/R8 (§3.6.6, §3.8, §3.8.1)**, **Apache Maven & Sonatype Central Portal**, **Gradle**, and **Android D8/R8** — while introducing flat-classpath shadowing and version-skew hazards under JVMS §5.3 defining-loader semantics.

**Verified Empirical Root Cause (`HEAD` `2fb273d57` & Published `me.sunlan:4.13.2.24`):**
`runtime/Java/pom.xml:21` declares `<packaging>bundle</packaging>` (inherited from `com.tunnelvisionlabs:antlr4:4.9.0`) and depends on `me.sunlan:antlr4-annotations` (`<scope>compile</scope><optional>true</optional>`, `runtime/Java/pom.xml:36-42`) without constraining `<Export-Package>` (`runtime/Java/pom.xml:310-319`). Verified via `javap -c` inspection of `org.apache.felix:maven-bundle-plugin:5.1.9` (`BundlePlugin.addLocalPackages` & `Builder.doExpand`), Bnd synthesizes `org.antlr.v4.runtime.misc;-split-package:=merge-first` and scans the entire compile classpath, silently copying all four `.class` files from `antlr4-annotations.jar` into `antlr4-runtime.jar` while:
1. Omitting their `.java` sources from `antlr4-runtime-*-sources.jar` (verified live on Maven Central `me.sunlan:antlr4-runtime:4.13.2.24-sources.jar`: `0 / 3` source files present);
2. Omitting their API documentation from `antlr4-runtime-*-javadoc.jar` (verified live on Maven Central `me.sunlan:antlr4-runtime:4.13.2.24-javadoc.jar`: `0 / 3` HTML docs present);
3. Leaving `META-INF/services/javax.annotation.processing.Processor` unmerged (listing only `RuleDependencyProcessor` in `antlr4-runtime.jar` vs. `NullUsageProcessor` in `antlr4-annotations.jar`);
4. Causing `runtime/Java/target/classes` (used by reactor `mvn test`) to **diverge** from packaged `antlr4-runtime.jar`, which forced a four-module `<optional>true</optional>` `antlr4-annotations` workaround across `runtime/Java/pom.xml:36-42`, `tool/pom.xml:33-39`, `antlr4-maven-plugin/pom.xml:98-104`, and `perf-testsuite/pom.xml:39-45`.

### 1.2 Strategic Principle: Align Where Upstream Conforms, Surpass Where Upstream Is Non-Conformant

A line-by-line audit of upstream `https://github.com/antlr/antlr4` (`4.13.2` and `dev` `4.13.3-SNAPSHOT`) shows a sharp split between clean packaging patterns that `opt` should adopt directly and outdated or non-conformant release practices that `opt` must reject and surpass:

| Dimension | Upstream `antlr/antlr4` Status | Consensus Directive for `me.sunlan/antlr4` (`opt`) |
| :--- | :--- | :--- |
| **Single-owner runtime (no split `JavaAnnotations` JAR)** | **CONFORMANT** — `NotNull.java` lives directly in `runtime/Java/src/org/antlr/v4/runtime/misc/`; zero duplicate classes, zero split packages. | **ALIGN** — Move `NotNull.java`, `Nullable.java`, and `NullUsageProcessor.java` into `runtime/Java/src/org/antlr/v4/runtime/misc/` (`PKG-1`), and convert `me.sunlan:antlr4-annotations` into a Maven standard POM-only `<relocation>` during `4.13.2.x` (`PKG-3`), retiring it in `4.14.0`. |
| **JAR packaging (`<packaging>jar</packaging>` + `bundle:manifest`)** | **CONFORMANT** — `upstream runtime/Java/pom.xml:76-108` runs `maven-bundle-plugin:5.1.9` `manifest` goal + `maven-jar-plugin` `<manifestFile>`, structurally preventing classpath class-pulling. | **ALIGN & IMPROVE** — Switch `runtime/Java` to `<packaging>jar</packaging>` + `bundle:manifest` (`PKG-2`), writing the manifest to `${project.build.directory}/osgi/MANIFEST.MF` (eliminating upstream's non-clean self-merge trap in `target/classes/META-INF`). |
| **OSGi `Import-Package` optionality & isolation** | **PARTIALLY CONFORMANT** — marks `org.antlr.v4.gui;resolution:=optional`, but emits unversioned substitutable self-imports (`org.antlr.v4.runtime*`). | **ALIGN & SURPASS** — Mark `org.antlr.v4.gui`, `javax.annotation.processing`, `javax.lang.model*`, and `javax.tools` `;resolution:=optional` (`PKG-6`), add `-noimport:=true` on all runtime exports (`PKG-7`), fix `_removeheaders` & reproducible JAR timestamps (`PKG-8`), and add `Provide-Capability`. |
| **SPDX license & HTTPS POM metadata** | **CONFORMANT** — `BSD-3-Clause` + `https://www.antlr.org/license.html`. | **ALIGN** — Replace `The BSD License` + `http://` URLs and fix `<issueManagement>` pointing to `antlr/antlr4/issues` (`PKG-13`). |
| **Parent POM & Central Portal publishing** | **NON-CONFORMANT** — still inherits dead `org.sonatype.oss:oss-parent:9` (leaks shut-down `oss.sonatype.org` snapshot repo) and documents retired OSSRH (`2025-06-30` EOL). | **SURPASS** — Retire `oss-parent:9` completely (`PKG-13`) and migrate to native `org.sonatype.central:central-publishing-maven-plugin:0.12.0` (`PKG-16`). |
| **Published module scope & toolchain floor** | **NON-CONFORMANT** — publishes `antlr4-runtime-testsuite` & `antlr4-tool-testsuite` to Central; requires Java 11 for `tool`; pulls `13.72 MiB` `icu4j:72.1` at compile scope; lacks `Automatic-Module-Name` on `tool`/plugin; runs unfiltered `shade`. | **SURPASS** — Keep Java 8 bytecode + `<scope>provided</scope>` `icu4j:77.1` + reverse-DNS `Automatic-Module-Name` + filtered `shade`; skip publishing the 3 internal modules (`runtime-testsuite`, `antlr4-testgen-maven-plugin`, `antlr4-perf-testsuite`, `PKG-17`); eliminate the 4-step MNG-1911 bootstrap trap (`PKG-18`). |
| **Annotation processors, Gradle & JPMS** | **PARTIAL / ABSENT** — no `NullUsageProcessor`/`RuleDependencyProcessor`, no Gradle incremental metadata, no `module-info.class`, no `maven-enforcer-plugin` duplicate gate. | **SURPASS** — Fix JDK 8–25 `SourceVersion.latestSupported()` & constructor/record/buggy-`dependents` defects (`PKG-4`, `PKG-5`); ship `META-INF/gradle/incremental.annotation.processors` (`PKG-11`); enforce `banDuplicateClasses` + `artifact:compare` (`PKG-15`); evaluate MR-JAR `META-INF/versions/9/module-info.class` (`PKG-10`). |

### 1.3 Verified Forensic Baseline (`HEAD` `2fb273d57` & Live Maven Central)

All artifact byte counts, class counts, and manifests below were verified directly against `repo1.maven.org/maven2/`, `~/.m2/repository/`, and committed POMs at `2fb273d57`:

| Published Artifact (Maven Central) | Size (Bytes / IEC) | Classes | Duplicate `misc` Classes | `Automatic-Module-Name` | OSGi Resolvable Out-of-the-Box? |
| :--- | :--- | :---: | :---: | :--- | :--- |
| `org.antlr:antlr4-runtime:4.13.2.jar` | `326,307 B` (`318.7 KiB`) | `215` | `0` (`NotNull` native) | `org.antlr.antlr4.runtime` | **Yes** (`org.antlr.v4.gui;resolution:=optional`) |
| `org.antlr:antlr4:4.13.2.jar` | `1,350,599 B` (`1.29 MiB`) | `434` | `0` | *(none)* | No (not an OSGi bundle) |
| `org.antlr:antlr4:4.13.2-complete.jar` | `2,140,045 B` (`2.04 MiB`) | — | `0` | *(none)* | No (fat CLI JAR) |
| `com.tunnelvisionlabs:antlr4-runtime:4.9.0.jar` | `428,275 B` (`418.2 KiB`) | `260` | **`4`** (copied by Bnd) | *(none)* | **Partial** (mandatory `javax.*`, split `misc`) |
| `com.tunnelvisionlabs:antlr4-annotations:4.9.0.jar` | `11,053 B` (`10.8 KiB`) | `4` | **`4`** | *(none)* | **Broken** (unprotected split `misc`) |
| `me.sunlan:antlr4-runtime:4.13.2.24.jar` | `901,630 B` (`880.5 KiB`) | `378` | **`4`** (copied by Bnd) | `org.antlr.antlr4.runtime` | **NO** — mandatory `org.antlr.v4.gui` + mandatory `javax.*` + substitutable `misc` |
| `me.sunlan:antlr4-annotations:4.13.2.24.jar` | `10,858 B` (`10.6 KiB`) | `4` | **`4`** | `org.antlr.antlr4.annotations` | **Broken** — unprotected split `org.antlr.v4.runtime.misc` |
| `me.sunlan:antlr4:4.13.2.24.jar` | `1,491,677 B` (`1.42 MiB`) | `447` | `0` | `org.antlr.antlr4` | No (not an OSGi bundle; deps non-OSGi) |
| `me.sunlan:antlr4:4.13.2.24-complete.jar` | `2,853,678 B` (`2.72 MiB`) | — | `4` shade-overlap warnings | `org.antlr.antlr4.complete` | No (fat CLI JAR; **actually published to Central!**) |

---

## 2. Forensic Comparison: Upstream `antlr/antlr4` vs. `me.sunlan/antlr4` (`opt`)

### 2.1 Module Topology & Live Maven Central Publication Matrix

Direct inspection of `https://repo1.maven.org/maven2/org/antlr/` (`4.13.2`) and `https://repo1.maven.org/maven2/me/sunlan/` (`4.13.2.24`) exposes two critical facts:

| Module Role | Upstream `org.antlr:4.13.2` (Central) | Current `me.sunlan:4.13.2.24` (Central) | Target `me.sunlan:4.13.2.25` (Central) |
| :--- | :--- | :--- | :--- |
| Parent POM | `antlr4-master` (`.pom`) | `antlr4-master` (`.pom`) | **Publish** (`antlr4-master`, self-contained — mandatory parent for child POMs) |
| Java Runtime | `antlr4-runtime` (`.jar`, `-sources`, `-javadoc`, `.pom`) | `antlr4-runtime` (`.jar`, `-sources`, `-javadoc`, `.pom`) | **Publish** (single owner of `NotNull`, `Nullable`, `NullUsageProcessor`; `<packaging>jar</packaging>`) |
| Annotations | *(does not exist)* | `antlr4-annotations` (`.jar`, `-sources`, `-javadoc`, `.pom`) | **Publish POM-only `<relocation>`** (`4.13.2.x` -> `antlr4-runtime`); **retire in `4.14.0`** |
| Grammar Compiler Tool | `antlr4` (`.jar`, **`-complete.jar`**, `-sources`, `-javadoc`, `.pom`) | `antlr4` (`.jar`, **`-complete.jar`**, `-sources`, `-javadoc`, `.pom`) | **Publish** (reconcile `-complete.jar` policy & docs; see §7.3) |
| Maven Plugin | `antlr4-maven-plugin` (`.jar`, `-sources`, `-javadoc`, `.pom`) | `antlr4-maven-plugin` (`.jar`, `-sources`, `-javadoc`, `.pom`) | **Publish** |
| Internal Runtime Testsuite | `antlr4-runtime-testsuite` (**leaked to Central**) | `runtime-testsuite` (**leaked to Central**) | **DO NOT PUBLISH** (`skipPublishing=true`, `maven.deploy.skip=true`) |
| Internal Tool Testsuite / TestGen | `antlr4-tool-testsuite` (**leaked to Central**) | `antlr4-testgen-maven-plugin` (**leaked to Central**) | **DO NOT PUBLISH** (`skipPublishing=true`, `maven.deploy.skip=true`) |
| Internal Perf/JMH Suite | *(not in upstream)* | `antlr4-perf-testsuite` (**leaked to Central**, pulling `hppc`, `jol`, `jmh` & packing `../runtime/Java/src/**`!) | **DO NOT PUBLISH** (`skipPublishing=true`, `maven.deploy.skip=true`) |

> **Factual Discrepancy Resolved (`antlr4-<version>-complete.jar`):** Existing docs (`doc/faq/installation.md:8`, `doc/releasing-antlr.md:118`) state that Maven Central publishes modular JARs only and that `-complete.jar` is a local CLI artifact. In reality, `tool/pom.xml:319-320` (`<shadedArtifactAttached>true</shadedArtifactAttached>`) has deployed `me.sunlan:antlr4:4.13.2.24-complete.jar` (`2,853,678 B` / `2.72 MiB`) to Maven Central — matching upstream `org.antlr:antlr4:4.13.2-complete.jar` (`2,140,045 B` / `2.04 MiB`). Meanwhile, `runtime/Java/pom.xml:136-173`'s `antlr4-runtime-*-complete.jar` is inside the unused `sonatype-oss-release` profile and was never published. §7.3 explicitly resolves this policy contradiction.

### 2.2 Detailed Packaging & Build-Hygiene Audit (`upstream` vs. `opt` `2fb273d57`)

1. **Where Upstream Conforms (Adopt):**
   - **Single-owner runtime JAR:** `upstream/dev/runtime/Java/src/org/antlr/v4/runtime/misc/NotNull.java` lives directly in `runtime/Java` (zero split package, `NotNull.java` present in `org.antlr:antlr4-runtime:4.13.2-sources.jar`).
   - **Safe OSGi manifest generation:** `upstream/dev/runtime/Java/pom.xml:76-108` uses `<packaging>jar</packaging>` + `maven-bundle-plugin:5.1.9` (`manifest` goal) + `maven-jar-plugin` `<manifestFile>` and marks `<Import-Package>org.antlr.v4.gui;resolution:=optional, *</Import-Package>`.
   - **Canonical SPDX license & HTTPS:** `upstream/dev/pom.xml:33-37` declares `<name>BSD-3-Clause</name>` and `https://www.antlr.org/license.html`.
   - **Clean `<pluginManagement>` without unconditional GPG/Javadoc:** `upstream/dev/pom.xml:153-179` does not force `gpg:sign` on local developer builds, and `upstream/dev/antlr4-maven-plugin/pom.xml` sets no `<defaultGoal>install</defaultGoal>`.
   - **Reproducible-build property:** `upstream/dev/pom.xml:101` sets `<project.build.outputTimestamp>` (which `opt` already adopted at `pom.xml:90`).
2. **Where Upstream Is Outdated or Non-Conformant (Do NOT Copy — Surpass):**
   - **Dead `org.sonatype.oss:oss-parent:9` (`upstream/dev/pom.xml:9-13`):** Verified from `oss-parent-9.pom`: it injects the shut-down `https://oss.sonatype.org/content/repositories/snapshots` `<repository>` (404 since `2025-06-30`) into every downstream consumer's effective POM, binds `maven-enforcer-plugin:1.2`, and pins 2010–2011 plugin versions. (`opt` currently inherits the same dead parent at `pom.xml:9-13`!)
   - **Retired OSSRH release flow & broken SCM (`upstream/dev/doc/releasing-antlr.md:159-256`, `dev/pom.xml:121-123`):** Still documents `oss.sonatype.org`, uses milestone `maven-release-plugin:3.0.0-M6`, uses unencrypted `scm:git:git://` (disabled by GitHub in March 2022), and carries stale `<tag>4.13.0</tag>` on `4.13.3-SNAPSHOT`.
   - **Java 11 Tool floor + `13.72 MiB` compile-scope `icu4j:72.1` (`upstream/dev/pom.xml:103-104`, `tool/pom.xml:45-48,119`):** Upstream bloats every modular Tool consumer's 6-JAR compile classpath to `15.75 MiB` (`16,514,008 B` = `antlr4` `1,350,599 B` + `antlr4-runtime` `326,307 B` + `antlr-runtime:3.5.3` `173,220 B` + `ST4:4.3.4` `251,081 B` + `treelayout.core:1.0.3` `26,773 B` + `icu4j:72.1` `14,386,028 B`) while excluding `icu4j` from `-complete.jar` (`L119`), creating inconsistent modular vs. shaded behavior. `opt` already surpasses this with Java 8 bytecode (`major 52`), `<scope>provided</scope>` `icu4j:77.1` (Unicode 16.0), and binary `unicodedata.bin`.
   - **Missing JPMS headers & unfiltered `shade` (`upstream/dev/tool/pom.xml:105-141`):** `org.antlr:antlr4:4.13.2.jar`, `-complete.jar`, and `antlr4-maven-plugin` all lack `Automatic-Module-Name`; upstream's `maven-shade-plugin:3.2.4` omits `META-INF/*.{SF,DSA,RSA}` and `module-info.class` filters and omits `ServicesResourceTransformer`. `opt` already surpasses this (`tool/pom.xml:292,326-346`).
   - **Broken plugin bindings & leaked dependencies:** Upstream binds forking `source:jar` (not `jar-no-fork`), binds `javadoc:javadoc` inside `<phase>deploy</phase>` (`upstream/dev/tool/pom.xml:78-84`) with `<failOnError>false</failOnError>`, runs `us.bryon:graphviz-maven-plugin:1.0` unconditionally, sets deprecated `<prerequisites><maven>` on non-plugin POMs, sets contradictory `<release>8</release>` + `<source>9</source><target>9</target>` in `upstream/dev/runtime-testsuite/pom.xml:116-123` (with `maven-surefire-plugin:2.22.0` at `L79`), leaks `slf4j-simple:2.0.0` in `upstream/dev/antlr4-maven-plugin/pom.xml:95-104` and `jol-core:0.16` at compile scope in `upstream/dev/runtime-testsuite/pom.xml:67-70`, and deploys testsuites to Maven Central.

---

## 3. Artifact Ownership & Eliminating Duplicate Classes (`PKG-1`–`PKG-3`)

### 3.1 Bytecode Root-Cause Anatomy & Reactor Divergence

Why does `me.sunlan:antlr4-runtime` embed `antlr4-annotations`'s 4 classes today? Bytecode disassembly of `maven-bundle-plugin:5.1.9` (`biz.aQute.bndlib:6.3.1`) proves a five-step failure chain:

1. `runtime/Java/pom.xml:21` sets `<packaging>bundle</packaging>`, binding `BundlePlugin.execute()` to the `package` phase.
2. `BundlePlugin.getClasspath(project)` passes `target/classes` **plus all compile-scope dependencies** — including `<optional>true</optional>` `me.sunlan:antlr4-annotations.jar` (`runtime/Java/pom.xml:36-42`) — to Bnd's `Builder.setClasspath(...)`.
3. Because `runtime/Java/pom.xml:314-317` declares neither `<Export-Package>` nor `<_exportcontents>`, `BundlePlugin.addLocalPackages()` (bytecode offsets `294–316`) scans `target/classes` and emits `org.antlr.v4.runtime.misc;-split-package:=merge-first`.
4. `Builder.doExpand()` constructs a new `aQute.bnd.osgi.Jar` from **every** classpath entry matching `Export-Package`, invoking `Builder.copyPackage(..., SPLIT_MERGE_FIRST)` and silently pulling `NotNull.class`, `Nullable.class`, `NullUsageProcessor.class`, and `NullUsageProcessor$1.class` from `antlr4-annotations.jar` into `antlr4-runtime.jar` — while leaving `META-INF/services/javax.annotation.processing.Processor` unmerged (`RuleDependencyProcessor` only) and leaving `runtime/Java`'s `-sources.jar` and `-javadoc.jar` completely missing those classes (`runtime/Java/pom.xml:127` even carries a stale `<dependencySourceInclude>org.antlr:*</dependencySourceInclude>` filter!).
5. Next, `BundlePlugin.mergeMavenManifest()` calls `getOptionalPackages(project)`, sees `org.antlr.v4.runtime.misc` inside `<optional>true</optional>` `antlr4-annotations.jar`, and mutates `Import-Package` to `org.antlr.v4.runtime.misc;version="[4.13,5)";resolution:=optional` — creating a live OSGi self-substitution trap (see §5.1).

**Reactor `mvn test` Divergence:** During `compile`/`test` (prior to `package`), Maven resolves inter-module dependencies to `runtime/Java/target/classes` (**0 / 4** annotation classes present) instead of `antlr4-runtime.jar` (**4 / 4** present). Because `runtime/Java/src` uses `@NotNull`/`@Nullable` across **252** `.java` files (`244` `@NotNull`, `173` `@Nullable`), `tool/src` across **46** `.java` files (`31` `@NotNull`, `31` `@Nullable`), `tool/test` across **4** `.java` files, `antlr4-maven-plugin/src` across **2** `.java` files, and `Java.stg` contains **4 `NotNull` import lines and 38 annotation emission sites (`32` `@NotNull`, `6` `@Nullable`) across 34 lines** for generated parsers, lexers, listeners, and visitors, reactor `mvn test` broke until `<optional>true</optional>` `antlr4-annotations` was pasted into **4 separate POMs** (`runtime/Java`, `tool`, `antlr4-maven-plugin`, `perf-testsuite`).

### 3.2 Five-Ecosystem Failure Mode Matrix

| Ecosystem & Normative Standard | Concrete Failure Mode Under Current 2-JAR Duplicate Packaging |
| :--- | :--- |
| **Java Classpath Semantics (JVMS §5.3 defining-loader rule), JAR Sealing Compatibility & Android D8/R8** | While a flat Java classpath permits duplicate class entries via first-JAR-wins `ClassLoader.defineClass` loading (JVMS §5.3), shipping identical binary names across two Maven coordinates introduces silent version-skew shadowing when mixing `antlr4-runtime:4.13.2.25` with `antlr4-annotations:4.13.2.24` (or `tvl:4.9.0`), is incompatible with JAR sealing (`Sealed: true`, though published `4.13.2.24` manifests are unsealed), and fails Android D8/R8 builds (`Duplicate class org.antlr.v4.runtime.misc.NotNull`). |
| **JPMS (JLS SE 21 §7.3 & §7.4.3, `Configuration#resolve`, JEP 261)** | **Reproduced on OpenJDK 25.0.5.1 (panel probe):** JEP 261 enumerates *all* observable automatic modules once at least one automatic module is resolved. Because both `4.13.2.24` JARs are automatic modules, placing both on `--module-path` — even when `module-info.java` only `requires org.antlr.antlr4.runtime` — fails JLS §7.4.3 unique-package visibility during boot-layer resolution with `java.lang.module.ResolutionException: Module org.antlr.antlr4.runtime contains package org.antlr.v4.runtime.misc, module org.antlr.antlr4.annotations exports package org.antlr.v4.runtime.misc to org.antlr.antlr4.runtime`. Also causes `Elements.getTypeElement(CharSequence)` to return `null` on ambiguous multi-module types (NPE at `NullUsageProcessor.java:114-117`). |
| **OSGi Core R7/R8 (§3.6.6, §3.8 & §3.8.1)** | `antlr4-annotations:4.13.2.24` exports `org.antlr.v4.runtime.misc;version="4.13.2"` (4 classes, non-substitutable) while `antlr4-runtime:4.13.2.24` exports and substitutably imports `org.antlr.v4.runtime.misc;version="[4.13,5)";resolution:=optional`. Under §3.8's mandatory exporter preference order (already-resolved exporter > higher version > lower bundle ID / earlier install order per §4.4.1/§4.4.3), §3.8.1 (`External`) drops `antlr4-runtime`'s export and wires `antlr4-runtime` to the 4-class bundle -> deterministic **`NoClassDefFoundError: org/antlr/v4/runtime/misc/IntervalSet`**. |
| **Apache Maven & Sonatype Central Portal** | Fails `maven-enforcer-plugin` `banDuplicateClasses`; fails `duplicate-finder-maven-plugin` on both the 4 `.class` files and conflicting `META-INF/services/javax.annotation.processing.Processor` bytes; emits 4 `maven-shade-plugin` overlap warnings in `tool` (`antlr4-complete.jar`) and `perf-testsuite -Pjmh` (`benchmarks.jar`, where missing `ServicesResourceTransformer` silently clobbers SPI!); violates Central Portal's source/Javadoc completeness requirement because `antlr4-runtime-{sources,javadoc}.jar` omit all 4 classes. |
| **Gradle 7–9 (`DuplicatesStrategy.FAIL`, `inferModulePath`)** | Hard failure under Gradle 7+ default `DuplicatesStrategy.FAIL` in `Jar`/`ShadowJar`/`Copy` tasks; following current `doc/java-target.md:208` (`implementation antlr4-runtime` + `compileOnly antlr4-annotations`) under `java.modularity.inferModulePath = true` puts both automatic modules on `--module-path` and fails `compileJava` with a JPMS split-package error! |

### 3.3 Architectural Topology Options Trade-Off Matrix

Five candidate topologies were evaluated against all five standards plus `AGENTS.md`'s strict `com.tunnelvisionlabs:4.9.0` & `me.sunlan` public/protected ABI superset requirement:

| Topology Option | 0 Duplicate Classes? | 0 JPMS Split Packages? | 0 OSGi Split Packages? | `tvl:4.9.0` & `4.13.2.24` Runtime ABI Superset? | 100% `-sources`/`-javadoc`/`mvn test` Parity? | Decision |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| **Option 0: Hardened Dual-JAR** (keep 4 classes in both JARs; fix manifests/APs only) | **NO** | **NO** | Mitigated only via `mandatory:=split` | Yes | **NO** (retains 4-POM `<optional>` hack & source/Javadoc skew) | **REJECT** |
| **Option 1b: Move `NotNull`/`Nullable` to `runtime/Java`; keep `NullUsageProcessor` in `antlr4-annotations` (`org.antlr.v4.runtime.misc`)** | Yes | **NO** — JLS §7.4.3 forbids *split packages*, not just duplicate classes! | **NO** (still splits `misc`) | **NO** (drops `NullUsageProcessor` from `antlr4-runtime.jar`) | Partial | **REJECT** |
| **Option 1c: Move `NotNull`/`Nullable` to `runtime/Java`; move `NullUsageProcessor` to new package `org.antlr.v4.annotations.processor`** | Yes | Yes | Yes | **NO** (breaks binary/source ABI for `org.antlr.v4.runtime.misc.NullUsageProcessor` on `4.13.2.x`) | Yes | **REJECT on `4.13.2.x`** *(re-evaluate only for breaking `4.14.0`/`5.0` processor split)* |
| **Option 1a + B2: Merge all 3 `.java` files into `runtime/Java` + classless transitional JAR for `antlr4-annotations` (`0` classes, depends on `antlr4-runtime`)** | Yes | Yes *(MUST omit `META-INF/services` or `ModuleFinder` throws `FindException`!)* | Yes (no exports) | **YES (100% runtime types)** | Yes for runtime; awkward dummy `-sources`/`-javadoc` JARs for empty artifact | **FALLBACK ONLY** (spurious empty automatic module blocks `jlink`; fails `transitive = false`; misses Maven relocation warning) |
| **Option 1a + B1 (RECOMMENDED): Merge `NotNull`, `Nullable`, `NullUsageProcessor` into `runtime/Java/src/org/antlr/v4/runtime/misc/` + `<packaging>jar</packaging>` + `bundle:manifest` + Maven POM-only `<relocation>` on `antlr4-annotations` (`4.13.2.x`), retired in `4.14.0`** | **YES (100%)** | **YES (100%)** | **YES (100%)** | **YES (100% of public/protected types inside `antlr4-runtime`; `antlr4-annotations` becomes POM-only per `BC-1`)** | **YES (100%)** — removes `<optional>true</optional>` `antlr4-annotations` from all 4 POMs | **ADOPT (`PKG-1`, `PKG-2`, `PKG-3`)** |

### 3.4 Self-Hosted Two-Pass `NullUsageProcessor` Compilation & Dependency Cleanup (`PKG-1`)

Because `runtime/Java` validates its own 252 annotated source files using `NullUsageProcessor` during compilation (`runtime/Java/pom.xml:206-215`), and `javac` cannot execute an annotation processor compiled inside the same `javac` invocation, `runtime/Java/pom.xml` executes a clean, offline-safe, self-hosted two-pass compilation — **avoiding two verified build hazards**:
1. **Why Pass 1 uses `maven-antrun-plugin` `<javac fork="true">` instead of a second `maven-compiler-plugin:compile` execution:** Bytecode inspection of `CompilerMojo.execute()` (`maven-compiler-plugin:3.16.0`) shows that every `compile` execution unconditionally sets `projectArtifact.setFile(this.outputDirectory)`, causing `default-compile` to log `[WARNING] Overwriting artifact's file from .../target/null-processor-classes to .../target/classes` on every build, while `CompilerMojo.preparePaths()` puts `target/classes` on Pass 1's classpath (triggering incremental staleness churn on non-clean rebuilds). Compiling the 3 self-contained files via the `maven-antrun-plugin:3.2.0` already declared in `runtime/Java/pom.xml:258` produces zero warnings, zero `projectArtifact` mutation, and zero `target/classes` leakage. **Crucially, `fork="true"` is mandatory on OpenJDK 8**: Maven 3.9 and `maven-antrun-plugin:3.2.0` do not place `${java.home}/../lib/tools.jar` on the plugin ClassRealm, whereas `fork="true"` invokes `JavacExternal` (`${java.home}/../bin/javac` on JDK 8 and `${java.home}/bin/javac` on JDK 9–25) cleanly with zero `tools.jar` dependency. On OpenJDK 8, Pass 1 uses `source="1.8" target="1.8"`; when running on JDK 9+ (e.g., `-Dmaven.compiler.release=8`), pass `release="8"` (omitting `source`/`target` per JEP 247) via a JDK `[9,)` profile or Ant `<condition>` (note that Pass 2 `default-compile` recompiles all 3 files into the shipped `target/classes` under `maven.compiler.release`).
2. **Why `default-testCompile` uses `<proc>none</proc>` (and NOT `-processor NullUsageProcessor`):** At `HEAD` (`2fb273d57`), plugin-level `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` (`runtime/Java/pom.xml:206-215`) suppressed `javac`'s automatic SPI discovery of `RuleDependencyProcessor` during `default-testCompile`. Moving `-processor` into `default-compile` alone would cause `default-testCompile` on **OpenJDK 8–22 (prior to `JDK-8321314`)** to auto-discover `RuleDependencyProcessor` from `target/classes/META-INF/services/` and **fail immediately** on the intentionally invalid `@RuleDependency` fixtures in `TestRuleDependencyChecker.java:183-260`, `TestRuleDependencyProcessor.java:583-588`, and `TestTreesAndNodes.java:349`. Moreover, `runtime/Java/test/` contains **`0`** `@NotNull`/`@Nullable` annotations and **`600`** non-platform JUnit/Rule annotations (`543` `@Test`, `3` `@Rule`, `36` `@RuleDependency`, `18` `@RuleVersion`); running `-processor NullUsageProcessor` on `default-testCompile` under root `-Xlint` validates zero nullability annotations while emitting `-Xlint:processing` unclaimed-annotation warnings. Explicitly setting `<proc>none</proc>` on `default-testCompile` keeps test compilation warning-free and deterministic across JDK 8–25 (matching `TestRuleVersioning.java:254`), while `TestNullUsageProcessor` invokes `NullUsageProcessor` directly via `ToolProvider.getSystemJavaCompiler()`.

```xml
<!-- Pass 1 (inside runtime/Java/pom.xml maven-antrun-plugin, phase process-sources):
     Compile the 3 self-contained null-annotation sources into an isolated staging directory.
     fork="true" is mandatory so OpenJDK 8 resolves bin/javac without tools.jar on the plugin classpath.
     On JDK 9+, activate release="8" (omitting source/target per JEP 247) via a JDK [9,) profile or Ant condition. -->
<execution>
    <id>compile-null-processor</id>
    <phase>process-sources</phase>
    <goals>
        <goal>run</goal>
    </goals>
    <configuration>
        <target>
            <mkdir dir="${project.build.directory}/null-processor-classes"/>
            <javac srcdir="${project.basedir}/src"
                   destdir="${project.build.directory}/null-processor-classes"
                   fork="true"
                   includeantruntime="false"
                   source="1.8"
                   target="1.8"
                   encoding="UTF-8">
                <include name="org/antlr/v4/runtime/misc/NotNull.java"/>
                <include name="org/antlr/v4/runtime/misc/Nullable.java"/>
                <include name="org/antlr/v4/runtime/misc/NullUsageProcessor.java"/>
                <compilerarg value="-proc:none"/>
                <compilerarg value="-Xlint:-options"/>
            </javac>
        </target>
    </configuration>
</execution>

<!-- Pass 2 + Test Compile (runtime/Java/pom.xml maven-compiler-plugin) -->
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-compiler-plugin</artifactId>
    <executions>
        <execution>
            <id>default-compile</id>
            <phase>compile</phase>
            <goals>
                <goal>compile</goal>
            </goals>
            <configuration>
                <!-- combine.children="append" is REQUIRED because both parent pom.xml:242-245
                     and this execution use <arg> child elements (at HEAD, runtime/Java used
                     <compilerArg>, which merged beside parent <arg> without replacing it). -->
                <compilerArgs combine.children="append">
                    <arg>-processorpath</arg>
                    <arg>${project.build.directory}/null-processor-classes</arg>
                    <arg>-processor</arg>
                    <arg>org.antlr.v4.runtime.misc.NullUsageProcessor</arg>
                </compilerArgs>
            </configuration>
        </execution>
        <execution>
            <id>default-testCompile</id>
            <phase>test-compile</phase>
            <goals>
                <goal>testCompile</goal>
            </goals>
            <configuration>
                <!-- Prevents JDK 8-22 SPI auto-discovery of RuleDependencyProcessor from failing
                     on intentionally broken @RuleDependency fixtures and avoids -Xlint:processing
                     warnings on JUnit annotations (runtime/Java/test has 0 @NotNull/@Nullable). -->
                <proc>none</proc>
            </configuration>
        </execution>
    </executions>
</plugin>
```

**Key Properties & Cleanup Scope of `PKG-1`:**
- Zero external bootstrap dependency on an older buggy `antlr4-annotations:${antlr4.bootstrap.version}` (edits to `NullUsageProcessor` take effect immediately in the same commit).
- Preserves strict `-Xlint -Xlint:-serial` checking on all of `runtime/Java/src` cleanly via `combine.children="append"` (verified via `mvn help:effective-pom`).
- Deletes `<dependency>me.sunlan:antlr4-annotations` from all **4** consumer POMs (`runtime/Java/pom.xml:36-42`, `tool/pom.xml:33-39`, `antlr4-maven-plugin/pom.xml:98-104`, and `perf-testsuite/pom.xml:39-45`), ensuring `runtime/Java` has zero compile/provided dependencies before `PKG-2` runs (so `bundle:manifest` requires no `<excludeDependencies>`). Also deletes the obsolete `shade-complete` (`runtime/Java/pom.xml:136-173`) and stale `org.antlr:*` Javadoc include (`runtime/Java/pom.xml:121-130`).
- `target/classes` receives the full single-pass `default-compile` output of all `runtime/Java/src` files (including `NotNull`, `Nullable`, `NullUsageProcessor`), guaranteeing 100% parity across `target/classes`, `antlr4-runtime.jar`, `-sources.jar`, and `-javadoc.jar`.
- `NotNull.java` remains **non-`@Deprecated`** (unlike upstream `NotNull.java:20`, which is `@Deprecated`): `Java.stg` emits `@NotNull` on generated Java recognizers, so marking `@NotNull` `@Deprecated` would flood every downstream consumer using `-Xlint:deprecation` / `-Werror`.

### 3.5 SPI Policy, Relocation POM Specification & Known Edge Cases (`PKG-3`)

1. **SPI Policy (`runtime/Java/resources/META-INF/services/javax.annotation.processing.Processor`):**
   - **Keep `NullUsageProcessor` OUT of `antlr4-runtime`'s `META-INF/services/javax.annotation.processing.Processor` during `4.13.2.x`!**
   - `antlr4-runtime.jar` already ships `NullUsageProcessor.class` without SPI registration in both `com.tunnelvisionlabs:4.9.0` and `me.sunlan:4.13.2.24`. Adding `NullUsageProcessor` to SPI would suddenly trigger nullability warnings/errors on JDK 8–22 Maven consumers (and JDK 23+ `-proc:full` builds) that have `antlr4-runtime` on `-classpath` with `-Werror`.
   - **Exact invocation semantics & multi-processor caveat:** Because `NullUsageProcessor` is not SPI-registered, adding `me.sunlan:antlr4-runtime` to `<annotationProcessorPaths>` (Maven) or `annotationProcessor` (Gradle) **alone** auto-discovers **only `RuleDependencyProcessor`** (not `NullUsageProcessor`). To run `NullUsageProcessor`, users pass `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` alongside `me.sunlan:antlr4-runtime` on the processor path. **Crucially**, per the `javac` specification, passing `-processor` disables SPI discovery for all other annotation processors (`RuleDependencyProcessor`, Lombok, MapStruct, Dagger, AutoValue, etc.) — multi-processor projects must list every desired processor FQN comma-separated (e.g., `-processor org.antlr.v4.runtime.misc.NullUsageProcessor,org.antlr.v4.runtime.misc.RuleDependencyProcessor,...`), and Gradle falls back to non-incremental Java compilation whenever `-processor` names a non-SPI processor (see §6.3).
   - Keep `RuleDependencyProcessor` in `META-INF/services/javax.annotation.processing.Processor` for `4.13.2.x` backward compatibility (with its `RELEASE_8` cap fixed per `PKG-5`), and evaluate retiring automatic SPI discovery — or splitting both processors into a dedicated opt-in SPI-registered processor artifact in a disjoint package — in `4.14.0` (which also eliminates the JDK 21–22 implicit-AP `NOTE` and unlocks Gradle `isolating` incrementality for `NullUsageProcessor`).
2. **Transitional Relocation POM (`runtime/JavaAnnotations/pom.xml`, `4.13.2.x` only; retired in `4.14.0`):**
   - Convert `runtime/JavaAnnotations/pom.xml` to `<packaging>pom</packaging>` with zero Java sources/resources and a standard Apache Maven Model 4.0.0 relocation block. **Crucially, OMIT `<version>` inside `<relocation>`**: standard `mvn deploy` uploads the raw POM without interpolating `${project.version}` inside `<relocation>`, which causes Gradle `<= 8.10.x` to fail with `Could not find ...:${project.version}` (`gradle/gradle#30468`). Per Apache Maven's Guide to Relocation, omitting `<version>` leaves it at the POM's own version across both Maven Resolver and every Gradle version:
     ```xml
     <packaging>pom</packaging>
     <distributionManagement>
         <relocation>
             <groupId>me.sunlan</groupId>
             <artifactId>antlr4-runtime</artifactId>
             <!-- Omit <version> intentionally: Maven inherits the POM's own version,
                  avoiding uninterpolated ${project.version} failures in Gradle <= 8.10.x (gradle/gradle#30468). -->
             <message>NotNull, Nullable, and NullUsageProcessor now live directly in me.sunlan:antlr4-runtime. Remove the me.sunlan:antlr4-annotations dependency; to run NullUsageProcessor explicitly (no longer SPI auto-discovered), put me.sunlan:antlr4-runtime on the processor path and pass -processor org.antlr.v4.runtime.misc.NullUsageProcessor (comma-listing any other active processors).</message>
         </relocation>
     </distributionManagement>
     ```
   - Accepted natively by Sonatype Central Portal (POM-packaging artifacts require no `-sources.jar` or `-javadoc.jar`).
   - Supported natively by both Maven Resolver (Aether) and Gradle (`GradlePomModuleDescriptorParser`), transparently deduplicating `antlr4-annotations` + `antlr4-runtime` into a single `antlr4-runtime.jar` across `compileClasspath`, `runtimeClasspath`, `--module-path`, and `annotationProcessor`.
3. **Documented Relocation Edge Cases (Recorded in §8.4 Behavioral Change Register & Release Notes):**
   - **Silent loss of automatic `NullUsageProcessor` discovery for existing `antlr4-annotations` AP users:** Maven (`<annotationProcessorPaths>`) and Gradle (`annotationProcessor "me.sunlan:antlr4-annotations:4.13.2.24"`, `doc/java-target.md:208`) users who upgrade to `4.13.2.25` via relocation will silently stop running `NullUsageProcessor` (only `RuleDependencyProcessor` is SPI-registered in `antlr4-runtime.jar`) unless they add `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` (plus any other active processors).
   - **Maven depth-1 `provided`-scope shadowing:** If a Maven consumer declares direct `<dependency>me.sunlan:antlr4-annotations` with `<scope>provided</scope>` while inheriting `me.sunlan:antlr4-runtime` *transitively* at `compile` scope (depth `>= 2`), Maven's nearest-definition mediation lets the direct relocated `provided` scope shadow the transitive `compile` scope (dropping `antlr4-runtime` from runtime classpath). Consumers upgrading to `4.13.2.25` should simply delete the obsolete `antlr4-annotations` dependency. (Gradle is unaffected because Gradle separates `compileOnly` from `runtimeClasspath` cleanly.)
   - **Gradle `transitive = false`, `@jar`, and raw-URL JAR fetchers:** Verified in Gradle 8.8 `GradlePomModuleDescriptorParser`, Gradle models a cross-`artifactId` Maven `<relocation>` as a transitive dependency on a `packaging=pom` (`0`-JAR) component. Therefore Gradle `transitive = false`, Gradle `@jar` artifact-only notation, and direct HTTP `.jar` URL downloaders targeting `me.sunlan:antlr4-annotations:4.13.2.25` resolve `0` JARs (or HTTP 404) and must switch to `me.sunlan:antlr4-runtime:4.13.2.25`.

---

## 4. Java & Annotation Processor Compliance Across JDK 8–25 (`PKG-4`–`PKG-5`)

### 4.1 `NullUsageProcessor.java` Line-by-Line Remediation (`PKG-4`)

Once moved to `runtime/Java/src/org/antlr/v4/runtime/misc/NullUsageProcessor.java`, remediate all nine verified JSR 269 / JDK 9–25 defects (preserving 100% Java 8 `major 52` bytecode compatibility):

| Line Reference (Current `runtime/JavaAnnotations/src/...`) | Verified Defect | Normative Spec / Reproduction | Clean-Room Java 8 Fix |
| :--- | :--- | :--- | :--- |
| `L85-99` (`L97`) | `getSupportedSourceVersion()` hard-caps at `SourceVersion.values()[8]` (`RELEASE_8`). | **Reproduced on OpenJDK 25:** emits `WARNING: Supported source version 'RELEASE_8' ... less than -source '25'`, aborting `-Werror` builds on JDK 9–25. | Return `SourceVersion.latestSupported();` (update Javadoc; verify `default:` branches safely skip JDK 9–25 `ElementKind` values such as `MODULE`, `RECORD`, `RECORD_COMPONENT`, `BINDING_VARIABLE`). |
| `L218-221` (`L220`) | `assert method.getKind() == ElementKind.METHOD;` runs for every `ElementKind.PARAMETER`. | **Reproduced `AssertionError` on JDK 25 `-J-ea`** for constructor parameters (`Foo(@NotNull String x)`) AND Java 16+ records (`record R(@NotNull String x) {}`, JLS §8.10.4 propagates `@NotNull` to canonical constructor `PARAMETER`). Under `-da`, constructors fall through to override checking. | Replace with `Element enc = element.getEnclosingElement(); if (enc == null \|\| enc.getKind() != ElementKind.METHOD) continue;` and skip `PRIVATE`/`STATIC` methods before override lookup. |
| `L109-118` | Missing `roundEnv.processingOver() \|\| annotations.isEmpty()` guard; no `null` check on `getTypeElement(...)`. | JDK 9+ `Elements.getTypeElement(CharSequence)` returns `null` when absent or ambiguous across modules -> `NullPointerException` at `L116-117`. | Short-circuit `if (roundEnv.processingOver() \|\| annotations.isEmpty()) return false;`; treat `null` `TypeElement` as `Collections.emptySet()`. |
| `L111, L144` | Active-round return policy (`true` vs. `false`) requires explicit contract alignment with `-Xlint:processing`. | **Empirically verified on OpenJDK 8 & 25:** JSR 269 `Processor.process` permits returning `true`; returning `false` leaves `@NotNull`/`@Nullable` unclaimed, causing root `pom.xml:242-245`'s `-Xlint` and Gate G3's `-Xlint:all -Werror` to fail with `warning: [processing] No processor claimed any of these annotations`. (NullAway runs as an Error Prone `BugChecker`, and Lombok/MapStruct read `getAnnotationMirrors()` unaffected.) | **Retain `return true;` on active processing rounds in `4.13.2.x`** (returning `false` only in the `roundEnv.processingOver() \|\| annotations.isEmpty()` short-circuit where no unmatched annotations exist). Record in §8.4 (`BC-3`). |
| `L147-168` (`L148-150`) | `checkClassNameConstants()` references `NotNull.class`/`Nullable.class` every round and emits the sole element-less `printMessage` (`L163`). | Unnecessary runtime classloader coupling, per-round overhead, and element-less diagnostic incompatible with Gradle `isolating` AP semantics. | Remove `checkClassNameConstants()` / `checkClassNameConstant()` from `process()` and assert `NotNullClassName`/`NullableClassName` in `TestNullUsageProcessor`. |
| `L122, L208` *(+ `String.format` style at `L179, 282, 286, 294, 298`)* | `.toLowerCase()` at `L122, L208` uses `Locale.getDefault()`. | Under `tr_TR`/`az_AZ`, `"FIELD".toLowerCase()` -> dotless `f\u0131eld` and `"LOCAL_VARIABLE"` -> `local var\u0131able` (corrupting diagnostic text; `%s`-only `String.format` calls on non-`Formattable` arguments are not locale-sensitive). | Use `.toLowerCase(Locale.ROOT)` at `L122, L208` (optionally passing `Locale.ROOT` to `String.format` calls for static-analysis uniformity). |
| `L249, L253-254` | `getDeclaredType(declaringType)` constructs raw types for generic declarations (JLS §4.8; strict JSR 269 impls like ECJ reject inner classes of generic outers); unchecked `(TypeElement)` casts. | Crashes with `IllegalArgumentException`/`ClassCastException`/`NullPointerException` on generic/error types in multi-round builds. | Use `declaringType.asType()`, guard `enclosing instanceof TypeElement`, and guard `asElement(supertypeMirror) instanceof TypeElement`. |
| `L266` | `Set<TypeMirror> supertypes = new HashSet<TypeMirror>()`. | Violates `javax.lang.model.type.TypeMirror.equals` spec (*"does not indicate whether two types represent the same type"*), and arbitrary `HashSet` iteration order causes nondeterministic warning suppression at `L281-300` (`!errorElements.contains(overrider)`). | Track visited supertypes in a **`LinkedHashSet<TypeElement>`** (deterministic BFS from nearest to farthest supertype, valid per JSR 269 `Element.equals`). |
| `L320-328` (`L322`) | `annotationMirror.getAnnotationType().asElement() == annotationType`. | Violates `javax.lang.model.element.Element` spec (no reference-identity guarantee across compiler implementations). **NPE Guard Required:** when only one of `notNullType`/`nullableType` is `null`, `isNotNull`/`isNullable` still calls `getAnnotationMirror(..., null)`. | Guard `if (annotationType == null) return null;` at the top of `getAnnotationMirror`, then match via `processingEnv.getTypeUtils().isSameType(annotationMirror.getAnnotationType(), annotationType.asType())`. |

### 4.2 `RuleDependencyProcessor.java` Line-by-Line Remediation (`PKG-5`)

`runtime/Java/src/org/antlr/v4/runtime/misc/RuleDependencyProcessor.java` carries an equally severe JDK 9–25 `-Werror` failure because it is SPI-registered in `antlr4-runtime.jar`:

| Line Reference (`RuleDependencyProcessor.java`) | Verified Defect | Normative Spec / Reproduction | Clean-Room Java 8 Fix |
| :--- | :--- | :--- | :--- |
| `L81-94` (`L92`) | Hard-caps `getSupportedSourceVersion()` at `SourceVersion.values()[8]` (`RELEASE_8`). | **Reproduced on OpenJDK 21 (plain `-cp antlr4-runtime-4.13.2.24.jar`, zero AP flags!) and OpenJDK 25 (`-proc:full`):** triggers `WARNING: Supported source version 'RELEASE_8' ... less than -source '21'/'25'`, **breaking every JDK 9–22 `-Werror` build** that merely depends on `antlr4-runtime` and every JDK 23–25 build with APs enabled! | Return `SourceVersion.latestSupported();`; update Javadoc (`L73-79`) and verify `TestRuleDependencyProcessor.java:96-98`. |
| `L106-127` (`L108, L126`) | Lacks `roundEnv.processingOver() \|\| annotations.isEmpty()` guard; must preserve `return true` on active rounds to avoid `-Xlint:processing` warnings. | Returning `false` on active rounds triggers `warning: [processing] No processor claimed any of these annotations` on `@RuleDependency`/`@RuleVersion` under `-Xlint -Werror` (reproduced on JDK 8 & 25). | Short-circuit `if (roundEnv.processingOver() \|\| annotations.isEmpty()) return false;`, **retain `return true;` on active processing rounds in `4.13.2.x`**, update `TestRuleDependencyProcessor.java:145, 324, 343` (pass non-empty `annotations` for active-round tests and assert `false` on `processingOver()` / empty `annotations`), and record in §8.4 (`BC-3`). |
| `L112-113` | `Map<TypeMirror, ...> recognizerDependencies = new HashMap<>()`. | Violates `TypeMirror.equals` spec. | Key by **`LinkedHashMap<TypeElement, ...>`** (valid per JSR 269 `Element.equals`, preserves deterministic diagnostic order, and avoids breaking `MockProcEnv.typeEl` at `TestRuleDependencyProcessor.java:699-709`, which does not implement `getQualifiedName()`), storing the `TypeMirror` alongside the list. |
| `L342, 392, 425, 682` | Unchecked `(TypeElement) processingEnv.getTypeUtils().asElement(recognizerClass)` casts in `getRuleVersions`, `getRuleMethod`, `getRuleNames`, and `getSerializedATN`. | `NullPointerException`/`ClassCastException` on unresolved `ErrorType`. | Skip non-`TypeElement` recognizers in `process()` (`L115`), and in each of the four non-loop helper methods guard `Element e = asElement(recognizerClass); if (!(e instanceof TypeElement))` returning safe defaults (`versions` / `null` / `new String[0]` / `null`). |
| `L520-524, L530` | `ruleDependencyTypeElement.asType()` / `ruleDependenciesTypeElement.asType()` without `null` check. | NPE if `getTypeElement(...)` returns `null`. | Null-check both `TypeElement`s before calling `.asType()`. |
| `L533, 568, 573, 585, 599, 625-627` | Matches unspecified `ExecutableElement.toString()` (`"rule()"`, `"value()"`, etc.); **`dependentsValue` (`L568`) is never assigned in the `L571-611` loop**, leaving `RuleDependencyProperty.DEPENDENTS` (`L626`) permanently `null`! | Compiler-fragile string comparison; silently drops pinpoint diagnostic position for `dependents = {...}` warnings (falling back to the `rule` element at `L285-288`). Furthermore, per JSR 269 `AnnotationMirror.getElementValues()`, omitted defaulted members (`RuleDependency.java:60` `default {Dependents.SELF, Dependents.PARENTS}`) are absent from the map. | Match via `value.getKey().getSimpleName().contentEquals("rule")` (etc.); when matching a `@RuleDependency` mirror, extract its `dependents` member as an `EnumSet<Dependents>` (treating an absent member as `EnumSet.of(Dependents.SELF, Dependents.PARENTS)` and validating `List` of `VariableElement` enum constants when present), require **exact set equality** against `EnumSet` of `dependency.getItem1().dependents()` to disambiguate multiple entries sharing `(recognizer, rule, version)` inside `@RuleDependencies`, and assign `dependentsValue` when present (leaving `dependentsValue == null` on omitted default so `L285-288` falls back cleanly to `RULE`). Update `TestRuleDependencyProcessor.java:246-249, 267-277, 287-289, 313` to pass simple names without `()` and add a `"dependents"` test case (keeping `TestRuleDependencyProcessor.java`, currently `871` LOC, strictly `< 1,000` LOC per `AGENTS.md`). |
| `L122, 173, 256, 290, 320, 362` *(+ `%s`-only `L140, 150, 273, 313, 374, 554`)* | The six `%d` `String.format(...)` calls omit `Locale.ROOT` (and `L129-145` retains per-round `checkClassNameConstants()`). | Non-ASCII integer digits under locales such as `ar_SA`/`hi_IN` (plus unnecessary per-round reflection check). | Pass `Locale.ROOT` to all six `%d` `String.format` calls (and optionally the remaining `%s` calls for uniformity; keep `checkClassNameConstant` testable or update `TestRuleDependencyProcessor.java:134` in lockstep). |

### 4.3 `JDK-8306819` / `JDK-8321314` Guidance & `TestRig` JPMS Modular Access Audit (`PKG-9` / `PKG-10`)

1. **JDK 21–25 `javac` Policy (`JDK-8306819` & `JDK-8321314`, `PKG-9`):** JDK 21–22 (`JDK-8306819`) introduced `-proc:full` and `compiler.note.implicit.annotation.processing` while still executing implicit classpath processors; JDK 23+ (`JDK-8321314`, reinstating default-off AP) disabled implicit classpath annotation processing unless explicitly requested (`-proc:full`, `-processor`, `-processorpath`, or `--processor-module-path`). Update `doc/java-target.md:203-211` to remove the hazardous `compileOnly "me.sunlan:antlr4-annotations"` advice and state the exact processor-path contract transparently:
   - Putting `me.sunlan:antlr4-runtime:<version>` on Maven `<annotationProcessorPaths>` or Gradle `annotationProcessor` automatically discovers **`RuleDependencyProcessor` only** (SPI-registered; Gradle-incremental as `aggregating`).
   - To enable **`NullUsageProcessor`**, pass `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` alongside `me.sunlan:antlr4-runtime` on the processor path. Document clearly that `-processor` disables `javac` SPI discovery for all other processors (so projects using `RuleDependencyProcessor`, Lombok, MapStruct, Dagger, etc. must pass a comma-separated list of all desired processor FQNs), and that Gradle runs non-incrementally when `-processor` names a non-SPI processor (see §6.3).
2. **`TestRig.java:25-41` JPMS Explicit-Module Access Analysis (Deferred to Phase 4 `PKG-10` Gate G4 — NO Proactive `Module.addReads`):**
   - `runtime/Java/src/org/antlr/v4/runtime/misc/TestRig.java:27-31` calls `Class.forName("org.antlr.v4.gui.TestRig")`, `getMethod("main", String[].class)`, and `mainMethod.invoke(...)`.
   - **Verified directly in OpenJDK 17 & 25 bytecode (`jdk.internal.reflect.Reflection.verifyModuleAccess`) and live JDK 17/25 probes:** While compile-time access (JLS SE 21 §6.6.1) and `MethodHandles.Lookup` check `Module.canRead`, **Core Reflection (`java.lang.reflect`) normatively assumes readability since JDK 9 GA (`JDK-8147051`)** and checks only `targetModule.isExported(pkg, currentModule)` — never `currentModule.canRead(targetModule)`! Live probes on both OpenJDK 17 and OpenJDK 25 confirmed that an explicit module invoking a public `main` in an automatic or exported explicit module succeeds with `canRead == false` (and `addReads` neither resolves an unrequired automatic module when `--add-modules org.antlr.antlr4` is omitted nor exports a concealed package).
   - Likewise, omitting `requires static org.antlr.antlr4` from Phase 4's `module-info.java` is motivated by **JLS SE 21 §7.7.1**'s warning against requiring automatic modules (`-Xlint:requires-automatic`), clean runtime-vs-tool layering (preventing a future cycle if `org.antlr.antlr4` ever becomes explicit), and keeping `antlr4-runtime` resolvable without `tool` — not an immediate cycle while `org.antlr.antlr4` remains automatic.
   - **Decision:** Do **not** add dead reflective `Module.addReads` code to deprecated `TestRig.java` in Phase 1. Instead, Phase 4 (`PKG-10` / Gate G4) executes an automated JDK 17/25 modular-access test matrix verifying `TestRig` with `tool` on classpath (unnamed module), on `--module-path` with `--add-modules org.antlr.antlr4`, without `--add-modules` (`ClassNotFoundException`), and against a concealed package (`IllegalAccessException`). Add reflective `addReads` only if a test ever demonstrates a missing read edge.

---

## 5. OSGi Core R7/R8 & Bnd Compliance Architecture (`PKG-6`–`PKG-8`)

### 5.1 Normative OSGi Core R7/R8 Defect Audit

Direct inspection of `me.sunlan:antlr4-runtime:4.13.2.24.jar` and `HEAD` `2fb273d57` (`runtime/Java/pom.xml:21,310-319`) exposes **five** OSGi Core R7/R8 & Bnd defects:

1. **Mandatory `Import-Package: org.antlr.v4.gui` (OSGi Core R7/R8 §3.7.5 & §3.8 — Fatal Resolution Failure):**
   `TestRig.java:27` calls `Class.forName("org.antlr.v4.gui.TestRig")`. Bnd's bytecode scanner adds `org.antlr.v4.gui` to `referred`, emitting a **mandatory** import under default `Import-Package: *`. Because `org.antlr.v4.gui` resides in `me.sunlan:antlr4` (`tool`), which is neither deployed at runtime nor an OSGi bundle, `me.sunlan:antlr4-runtime:4.13.2.24` **cannot transition from `INSTALLED` to `RESOLVED` in Apache Felix, Eclipse Equinox, or Apache Karaf**. Fix: `org.antlr.v4.gui;resolution:=optional` (matching upstream `runtime/Java/pom.xml:88`).
2. **Split Package `org.antlr.v4.runtime.misc` + Substitutable Export (OSGi Core R7/R8 §3.6.6, §3.8 & §3.8.1 — Deterministic `NoClassDefFoundError`):**
   Even after `antlr4-annotations` is retired via POM-only relocation (`PKG-3`), a user's OSGi container can still host a legacy `me.sunlan:antlr4-annotations:4.13.2.24` bundle exporting the 4-class `org.antlr.v4.runtime.misc;version="4.13.2"` (which satisfies `antlr4-runtime:4.13.2.24`'s `version="[4.13,5)";resolution:=optional` import; by contrast, `com.tunnelvisionlabs:antlr4-annotations:4.9.0` exports `version="4.9.0"` and would match only an unversioned import). Under **§3.8** ("Resolving Process"), a conformant resolver **must prefer** (1) an already-resolved exporter over an unresolved one, (2) a higher version, and (3) a lower bundle ID (earlier install order per §4.4.1/§4.4.3). When `antlr4-runtime` substitutably imports `org.antlr.v4.runtime.misc`, **§3.8.1** ("Importing and Exporting the Same Package", `External` outcome) discards `antlr4-runtime`'s own export and wires it to the 4-class bundle, immediately throwing `NoClassDefFoundError: org/antlr/v4/runtime/misc/IntervalSet`. Fix: **`-noimport:=true`** on all `antlr4-runtime` exports (`PKG-7`), so no overlapping import exists and §3.8.1 cannot apply.
3. **Unversioned Substitutable Self-Imports of Internal Runtime Packages (OSGi Core R7/R8 §3.6.6, §3.8.1 & §3.2.6):**
   Published `me.sunlan:antlr4-runtime:4.13.2.24` exports **8** packages (`org.antlr.v4.runtime`, `.atn`, `.dfa`, `.misc`, `.msll`, `.tree`, `.tree.pattern`, `.tree.xpath`) and unversioned-self-imports 6 of them (`[0.0.0, ∞)` per §3.2.6, plus optional `misc`), while `HEAD` `2fb273d57` expands the source tree to **11** packages (adding `.incremental`, `.tree.flat`, and `.tree.green`). As **§3.6.6** ("Importing Exported Packages") notes, substitutable exports are designed for pure specification API packages, not tightly coupled implementation libraries sharing cyclic internal contracts across sub-packages. If `org.antlr:antlr4-runtime:4.13.2` (which also exports `version="4.13.2"`) coexists in the same Karaf/Equinox container, unversioned self-imports allow the resolver to cross-wire `me.sunlan`'s `.atn` or `.tree.green` against `org.antlr`'s `org.antlr.v4.runtime`, triggering `NoSuchMethodError` / `LinkageError`. Adding **`-noimport:=true`** across all 11 exported packages in `4.13.2.25` guarantees an atomic, self-consistent class space (`PKG-7`).
4. **Mandatory `javax.*` (`java.compiler`) Imports Break Minimal OSGi Runtimes (OSGi Core R7/R8 §3.7.5, §3.7.6, §3.9.3–§3.9.4 & §4.2.2):**
   Only `RuleDependencyProcessor` and `NullUsageProcessor` (compile-time `javac` processors) reference `javax.annotation.processing`, `javax.lang.model`, `javax.lang.model.element`, `javax.lang.model.type`, `javax.lang.model.util`, and `javax.tools`. Under **§3.9.3–§3.9.4**, only `java.*` is always boot-delegated to the parent class loader; `javax.*` packages require explicit `Import-Package` wires unless added to `org.osgi.framework.bootdelegation` (**§4.2.2**). On minimal JDK 9+ runtimes omitting `java.compiler`, mandatory `javax.*` imports prevent `antlr4-runtime` from resolving! Marking all six packages `;resolution:=optional` (**§3.7.5**, `PKG-6`) lets the bundle resolve while tolerating unwired processor classes (`IntervalSet` and the entire parser/lexer runtime work unaffected) and keeps Bnd's `uses:=` constraints (**§3.7.6**) intact (unwired optional imports add zero `uses` constraints, whereas wired imports preserve class-space consistency for `RuleDependencyProcessor`'s public signatures). Do **not** set `-nouses: true`.
5. **`<_removeheaders>` Default-Override Trap, Bnd `1980-02-01` Timestamp Override & `Build-Jdk-Spec` Ownership (`PKG-2`, `PKG-8`):**
   - Verified in `maven-bundle-plugin:5.1.9` bytecode (`BundlePlugin.getDefaultProperties` & `getOSGiBuilder`): Felix's default `-removeheaders` is `Include-Resource,Private-Package`. `runtime/Java/pom.xml:316`'s `<_removeheaders>Bnd-LastModified,Built-By</_removeheaders>` (added after tag `4.13.2.24`, which had neither `project.build.outputTimestamp` nor `<_removeheaders>` — explaining `Bnd-LastModified` in published `4.13.2.24.jar`) **replaces** that default, re-enabling `Include-Resource` and `Private-Package` (which can leak local build-machine paths into `MANIFEST.MF`, breaking reproducible builds!). Furthermore, `BundlePlugin.mergeMavenManifest()` matches `-removeheaders` tokens with Java regex (`String.matches`), so bare wildcards like `Bnd-*` fail; always list exact header names: `Include-Resource,Private-Package,Ignore-Package,Bnd-LastModified,Built-By,Build-Jdk`.
   - Verified in `aQute.bnd.osgi.Jar.setReproducible(String)` (`bndlib:6.3.1`): under `<packaging>bundle</packaging>`, `maven-bundle-plugin:5.1.9` auto-sets `-reproducible=true` when `project.build.outputTimestamp` is valid, which stamps every ZIP entry at `318211200000L` (**`1980-02-01T00:00:00Z`**), silently ignoring root `pom.xml:90`'s `<project.build.outputTimestamp>2026-12-23T00:00:00Z</project.build.outputTimestamp>`! Switching to `<packaging>jar</packaging>` + `bundle:manifest` (and **omitting `<_reproducible>true</_reproducible>`** from the POM so it can never be copied onto a `bundle`-packaged module) lets `maven-jar-plugin:3.5.1` own ZIP entry timestamps consistently via `project.build.outputTimestamp`.
   - **`Build-Jdk-Spec` ownership (`maven-archiver:3.6.6` & `plexus-archiver:4.12.0`):** Bytecode inspection of `MavenArchiver.handleDefaultEntries()` and `JarArchiver.createManifest()` (`mergeManifestsMain=true`) proves that `maven-jar-plugin:3.5.1` always emits `Build-Jdk-Spec: System.getProperty("java.specification.version")` *after* `bundle:manifest` (putting `Build-Jdk-Spec` in Bnd's `<_removeheaders>` alone is a silent no-op on the final JAR). Because `Build-Jdk-Spec: 1.8` is Apache Maven Reproducible Builds' standard header (invariant across OpenJDK 8 patch versions, vendors, OSes, and timezones, matching `antlr4`, `antlr4-maven-plugin`, and upstream `org.antlr:antlr4-runtime:4.13.2`), retain `Build-Jdk-Spec` via `maven-jar-plugin:3.5.1` and omit it from Gate G1's forbidden list (only if cross-JDK-major manifest bit-identity were ever required would `<archive><manifest><addDefaultEntries>false</addDefaultEntries></manifest></archive>` in `maven-jar-plugin` + `Build-Jdk-Spec` in `<_removeheaders>` be paired).

### 5.2 Copy-Ready `bundle:manifest` + `maven-jar-plugin` Configuration (`PKG-2`, `PKG-6`–`PKG-8`)

Note three verified `maven-bundle-plugin:5.1.9` traps avoided in this configuration:
- **Avoid `manifestLocation` inside `target/classes/META-INF`:** Upstream `runtime/Java/pom.xml:105` writes to `${project.build.outputDirectory}/META-INF/MANIFEST.MF`, causing non-clean rebuilds to merge stale manifest headers via `builder.mergeManifest(dot.getManifest())`. Writing to `${project.build.directory}/osgi` isolates `MANIFEST.MF` cleanly.
- **Avoid `{local-packages};-noimport:=true`:** Verified in `BundlePlugin.addLocalPackages` (offsets `339–369`), `{local-packages}` performs naive `StringUtils.replace` (`pkg1,pkg2,...,pkg11;-noimport:=true`), applying `-noimport:=true` **only to the final package**! Explicit package patterns (`org.antlr.v4.runtime;-noimport:=true, org.antlr.v4.runtime.*;-noimport:=true`) apply cleanly to all 11 current runtime packages (`org.antlr.v4.runtime`, `.atn`, `.dfa`, `.incremental`, `.misc`, `.msll`, `.tree`, `.tree.flat`, `.tree.green`, `.tree.pattern`, `.tree.xpath`). *(Note: unlike Felix's default local-package scanner, `org.antlr.v4.runtime.*` does not auto-skip `.internal` or `.impl` sub-packages; zero exist at `2fb273d57`, and any future `.internal`/`.impl` package must be explicitly negated ahead of the wildcard, enforced by Gate G1's exact-11-package check.)*
- **Keep trailing `*` mandatory (do NOT write `*;resolution:=optional`):** Trailing `*` in `<Import-Package>` is a Bnd catch-all instruction (never emitted literally in `MANIFEST.MF`). Keeping it mandatory guarantees that any accidentally introduced future non-`java.*` dependency fails Gates G1 and G2 immediately instead of silently becoming an optional import that masks runtime `NoClassDefFoundError`.

```xml
<!-- In runtime/Java/pom.xml (<packaging>jar</packaging>) -->
<plugin>
    <groupId>org.apache.felix</groupId>
    <artifactId>maven-bundle-plugin</artifactId>
    <executions>
        <execution>
            <id>bundle-manifest</id>
            <phase>process-classes</phase>
            <goals>
                <goal>manifest</goal>
            </goals>
            <configuration>
                <manifestLocation>${project.build.directory}/osgi</manifestLocation>
                <instructions>
                    <Automatic-Module-Name>org.antlr.antlr4.runtime</Automatic-Module-Name>
                    <Bundle-SymbolicName>me.sunlan.antlr4-runtime</Bundle-SymbolicName>
                    <Export-Package>
                        org.antlr.v4.runtime;-noimport:=true,
                        org.antlr.v4.runtime.*;-noimport:=true
                    </Export-Package>
                    <!-- Trailing '*' is a Bnd catch-all instruction (never emitted literally);
                         kept mandatory so accidental non-java.* deps fail Gates G1 & G2. -->
                    <Import-Package>
                        org.antlr.v4.gui;resolution:=optional,
                        javax.annotation.processing;resolution:=optional,
                        javax.lang.model;resolution:=optional,
                        javax.lang.model.*;resolution:=optional,
                        javax.tools;resolution:=optional,
                        *
                    </Import-Package>
                    <!-- Use Bnd's $(...) macro syntax (not ${...}) so Maven POM interpolation
                         and IDE POM validators never intercept or flag Bundle-Version. -->
                    <Provide-Capability>
                        me.sunlan.antlr4.runtime;version:Version="$(Bundle-Version)"
                    </Provide-Capability>
                    <_removeheaders>Include-Resource,Private-Package,Ignore-Package,Bnd-LastModified,Built-By,Build-Jdk</_removeheaders>
                </instructions>
            </configuration>
        </execution>
    </executions>
</plugin>

<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-jar-plugin</artifactId>
    <executions>
        <execution>
            <id>default-jar</id>
            <configuration>
                <archive>
                    <manifestFile>${project.build.directory}/osgi/MANIFEST.MF</manifestFile>
                </archive>
            </configuration>
        </execution>
    </executions>
</plugin>
```

*(Note: `<niceManifest>true</niceManifest>` is intentionally omitted because `maven-jar-plugin:3.5.1` / `plexus-archiver:4.12.0` re-serializes `<manifestFile>` back to standard 72-byte RFC-822 folded lines inside the packaged JAR; `maven-jar-plugin:3.5.1` owns ZIP entry timestamps via `project.build.outputTimestamp` and writes Maven-standard `Build-Jdk-Spec`.)*

### 5.3 OSGi `Version` Semantics (§3.2.5) on 4-Segment Fork Versions & `Bundle-SymbolicName`

Under **OSGi Core R7/R8 §3.2.5**, `Version` is `major.minor.micro(.qualifier)?`, where `major`, `minor`, and `micro` compare numerically while **`qualifier` compares lexicographically via `String.compareTo`** (`""` < any non-empty qualifier):
- `DefaultMaven2OsgiConverter` maps `4.13.2.24` -> `(4, 13, 2, "24")` and `4.13.2.25-SNAPSHOT` -> `(4, 13, 2, "25-SNAPSHOT")`.
- **Two OSGi §3.2.5 ordering hazards:** (1) `"9" > "25"` lexicographically (`4.13.2.9 > 4.13.2.25`), and (2) `"25-SNAPSHOT" > "25"` (`4.13.2.25-SNAPSHOT > 4.13.2.25`).
- **Two constraints on `4.13.2.x`:**
  1. **Do NOT retroactively zero-pad `Bundle-Version`** (e.g., `4.13.2.0025`): `'0' < '2'`, so `"0025" < "24"` would sort *older* than already-published `4.13.2.1`–`4.13.2.24`. Reserve zero-padded qualifiers (`4.13.3.0001`) or standard 3-segment SemVer for a future `4.13.3` or `4.14.0` baseline.
  2. **Do NOT encode `25` into `micro` (`4.13.25`)** on `Export-Package`: that breaks consumers declaring `[4.13.2,4.13.3)` and sorts higher than future upstream `4.13.3`.
- **Recommended Strategy:**
  - **Keep `Bundle-SymbolicName: me.sunlan.antlr4-runtime`** (preserving bundle identity across all 24 published `me.sunlan` releases per OSGi Core R7/R8 **§3.6.2 & §4.4.1** and cleanly distinguishing `me.sunlan` from `org.antlr.antlr4-runtime`).
  - Let Bnd derive uniform `version="4.13.2"` across all 11 exported packages (maintaining full upstream & `4.13.2.24` `[4.13,5)` compatibility, zero hardcoded version literals in POM), **paired with `Provide-Capability: me.sunlan.antlr4.runtime;version:Version="$(Bundle-Version)"`** (OSGi Core R7/R8 **§3.2.1.28 & §3.3.3–§3.3.4**; verified in Bnd 6.3.1 `Verifier.verifyCapabilities` with 0 warnings/errors for both `4.13.2.25` and `4.13.2.25-SNAPSHOT`) so `me.sunlan`-specific OSGi consumers can pin the fork capability explicitly without colliding with upstream `org.antlr:antlr4-runtime:4.13.2`.

### 5.4 Toolchain Floor (`maven-bundle-plugin:5.1.9`) & Deferring `tool` OSGi Metadata

- **Mandatory JDK 8 Pin (`maven-bundle-plugin:5.1.9`):** Direct classfile inspection of Maven Central JARs confirms that `maven-bundle-plugin:5.1.9` + `biz.aQute.bndlib:6.3.1` are pure **Java 8 (`major 52`)**, whereas `maven-bundle-plugin:6.2.0` depends on `biz.aQute.bnd:biz.aQute.bndlib:7.4.0` containing **Java 17 (`major 61`)** classes — which fails immediately with `UnsupportedClassVersionError` on OpenJDK 8. Stay on `5.1.9` (matching upstream `antlr/antlr4`) in root `<pluginManagement>` and delete the dead `jdk6-bnd` (`2.5.4`) and `jdk7plus-bnd` (`<extensions>true</extensions>`) profiles from `pom.xml:196-228`.
- **Defer `tool` (`me.sunlan:antlr4`) OSGi Headers:** Verified on Maven Central JARs: `org.antlr:ST4:4.3.4` and `org.antlr:antlr-runtime:3.5.3` are **not OSGi bundles** (zero OSGi headers), `tool/src/org/antlr/v4/unicode/{UnicodeDataBinaryGenerator,UnicodeDataTemplateController}.java` compile against `<scope>provided</scope>` `com.ibm.icu.*` (risking mandatory ICU imports), and `org.antlr.v4.gui` imports `javax.swing*`/`javax.imageio*`/`javax.print*`. Do **not** emit OSGi bundle metadata on `tool` in Phases 1–3; re-evaluate only if Eclipse Orbit/Xtext consumers request it (with optional `com.ibm.icu.*` & `java.desktop` imports and OSGi header stripping in `antlr4-complete.jar`).

---

## 6. JPMS Modularity & Gradle Ecosystem Architecture (`PKG-9`–`PKG-12`)

### 6.1 Complete Reactor & Transitive Dependency JPMS Audit

Verified via `jar --describe-module` and `jdeps` on OpenJDK 25:

| Artifact | JPMS Module Name | Kind | Transitive Non-Modular Deps | `jdeps` JDK Module Deps | Target JPMS Policy |
| :--- | :--- | :--- | :---: | :--- | :--- |
| `me.sunlan:antlr4-runtime` | `org.antlr.antlr4.runtime` | Automatic (Phase 1–3) -> Optional MR-JAR Explicit (Phase 4) | **0** | `java.base`, `java.logging`, `java.compiler` (APs only) | **ONLY artifact eligible for explicit `module-info.class`** |
| `me.sunlan:antlr4-annotations` | *(relocation POM only)* | *(no JAR)* | 0 | — | Eliminates split package completely (`PKG-3`) |
| `me.sunlan:antlr4` (`tool`) | `org.antlr.antlr4` | Automatic | **3** (`antlr-runtime:3.5.3`, `ST4:4.3.4`, `treelayout.core:1.0.3` — all lack `Automatic-Module-Name`!) | `java.base`, `java.desktop`, `java.logging`, `java.prefs` | **MUST stay Automatic** (JEP 261: never publish explicit `module-info` requiring filename-derived automatic modules) |
| `me.sunlan:antlr4:complete` | `org.antlr.antlr4.complete` | Automatic | 0 (shaded) | `java.base`, `java.compiler`, `java.desktop`, `java.logging`, `java.prefs` | Stay Automatic (strips `module-info.class` at `tool/pom.xml:333-334`) |
| `me.sunlan:antlr4-maven-plugin` | `org.antlr.antlr4.maven.plugin` | Automatic | Maven/Plexus | `java.base`, `java.xml` | Stay Automatic |
| Internal modules (`runtime-testsuite`, `antlr4-testgen-maven-plugin`, `antlr4-perf-testsuite`) | `org.antlr.antlr4.*` | Automatic (not published) | Test/bench deps | `java.base` | Stay Automatic (local build only) |

### 6.2 Optional Multi-Release `META-INF/versions/9/module-info.class` for `antlr4-runtime` (`PKG-10`, Phase 4)

Because `antlr4-runtime` has **zero external dependencies**, adding a Multi-Release `META-INF/versions/9/module-info.class` (JEP 238, `Multi-Release: true`) enables **`jlink` custom runtime images** for modular Java 9–25 applications. Verified on Maven Central: `org.moditect:moditect-maven-plugin:1.3.0.Final` is pure **Java 8 (`major 52`)**, parses `<moduleInfoSource>` / `<moduleInfoFile>` via JavaParser + ASM with **zero JDK 9+ `javac` requirement**, respects `${project.build.outputTimestamp}`, and places `module-info.class` (`major 53`) strictly inside `META-INF/versions/9/` (leaving 100% of root classes at Java 8 `major 52`):

```java
module org.antlr.antlr4.runtime {
    requires java.logging;
    requires static java.compiler;

    exports org.antlr.v4.runtime;
    exports org.antlr.v4.runtime.atn;
    exports org.antlr.v4.runtime.dfa;
    exports org.antlr.v4.runtime.incremental;
    exports org.antlr.v4.runtime.misc;
    exports org.antlr.v4.runtime.msll;
    exports org.antlr.v4.runtime.tree;
    exports org.antlr.v4.runtime.tree.flat;
    exports org.antlr.v4.runtime.tree.green;
    exports org.antlr.v4.runtime.tree.pattern;
    exports org.antlr.v4.runtime.tree.xpath;

    provides javax.annotation.processing.Processor
        with org.antlr.v4.runtime.misc.RuleDependencyProcessor;
}
```

**Design Rationale & Five Mandatory Gating Invariants for Phase 4 (`PKG-10`):**
- **Why mandatory `requires java.logging;` (`RuleDependencyChecker.java:26-27,35`):** `RuleDependencyChecker` is the sole runtime class importing `java.util.logging.Logger`/`Level`. Keeping `requires java.logging;` (~80 KiB module) guarantees `RuleDependencyChecker.checkDependencies` never throws `NoClassDefFoundError` inside a `jlink` custom image without requiring callers to know about JUL. (In OSGi Gate G2, `java.*` is boot-delegated per OSGi Core R7/R8 §3.9.3–§3.9.4 and `module-info.class` is not consulted by the OSGi resolver, while a real minimal `jlink` runtime still includes `java.base` + `java.logging`.)
- **`--processor-module-path` vs. `-processorpath` nuance:** Verified on OpenJDK 25 `JavacProcessingEnvironment.initProcessorIterator`, `--processor-module-path` loads `-processor` names exclusively via `ServiceLoader` (`NameServiceIterator`). While `NullUsageProcessor` stays omitted from `provides` during `4.13.2.x` (`BC-2`), callers pass `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` on `-processorpath` / Maven `<annotationProcessorPaths>` / Gradle `annotationProcessor` (`NameProcessIterator`), not `--processor-module-path`.
1. **Gate on a live JDK 17/25 `TestRig` modular-access test matrix (`JDK-8147051`):** Both OpenJDK 17 & 25 `jdk.internal.reflect.Reflection.verifyModuleAccess` bytecode and live JDK 17/25 probes confirm that Core Reflection normatively assumes readability since JDK 9 GA without checking `Module.canRead`, so `TestRig.main()` succeeds when `org.antlr.v4.gui.TestRig` is present on the classpath (unnamed module) or resolved via `--add-modules org.antlr.antlr4`. Record the full matrix in Gate G4 (including missing `--add-modules` -> `ClassNotFoundException` and concealed package -> `IllegalAccessException`), and add reflective `Module.addReads` only if a future test demonstrates a missing read edge.
2. **Must run AFTER `bundle:manifest` + `maven-jar-plugin` (at `package` phase):** Keep `Automatic-Module-Name: org.antlr.antlr4.runtime` alongside `Multi-Release: true` for legacy tooling; `maven-bundle-plugin:5.1.9` does not inspect `META-INF/versions/9/module-info.class` when `moditect` runs after `jar`.
3. **Bytecode major-52 verification gates:** Add/extend major-52 JAR classfile verification (e.g., in `verify-runtime-jar` / `TestHppcApiBoundary`) permitting `major 53` **exclusively** for `META-INF/versions/9/module-info.class` while enforcing `major 52` on 100% of root classes.
4. **Implicit `opens` behavioral shift:** Explicit modules do not implicitly `opens` packages to deep reflection (unlike automatic modules). Must pass full `verify-downstream-groovy` (`daniellansun/groovy-parser` JDK 8 + `apache/groovy` JDK 25, verifying Groovy's jarjar/shadow build strips `META-INF/versions/9/module-info.class` cleanly) and a real `jlink --add-modules org.antlr.antlr4.runtime` smoke test before landing.
5. **Reproducible-build verification:** Must pass `maven-artifact-plugin` `artifact:compare` bit-for-bit across timezones.

### 6.3 Gradle Consumer Ergonomics & Incremental Annotation Processing (`PKG-11`)

With `PKG-1`–`PKG-3` landed:
- Gradle users declare only `implementation "me.sunlan:antlr4-runtime:<version>"` (plus `antlr "me.sunlan:antlr4:<version>"` with `antlr` detached from `api`/`implementation` per `doc/java-target.md:191-198`).
- Existing Gradle builds that still declare `compileOnly "me.sunlan:antlr4-annotations:<version>"` resolve via Maven `<relocation>` to the **single** `antlr4-runtime.jar` — achieving **0** JPMS split packages under `java.modularity.inferModulePath = true` and **0** `DuplicatesStrategy.FAIL` errors.
- **Gradle Incremental Annotation Processing (`META-INF/gradle/incremental.annotation.processors`):** Today, `antlr4-runtime` ships no incremental descriptor, causing Gradle to fall back to **full non-incremental recompilation** of every Java source file on any edit when `annotationProcessor "me.sunlan:antlr4-runtime:<version>"` is configured. Audited against Gradle's incremental AP specification and Gradle 8.8 bytecode (`AnnotationProcessorDetector$ProcessorServiceLocator.toProcessorDeclarations` & `AnnotationProcessorDiscoveringCompiler.getEffectiveAnnotationProcessors`; also checked in panel probes on `7.4.2` and `9.9.3`):
  - **`org.antlr.v4.runtime.misc.RuleDependencyProcessor` -> `aggregating` (IMMEDIATELY ACTIVE):** Groups all `@RuleDependency`/`@RuleDependencies` across the compilation unit by `recognizerType`, emits element-less summary diagnostics (`RuleDependencyProcessor.java:122,698`), and inspects `@RuleVersion` + `_serializedATN` across unrelated ancestor/descendant rules (`L342-460,681-700`). Marking it `isolating` would be **unsound** (a `@RuleVersion` change on an ancestor rule could skip re-validating a dependent class!). Under `aggregating`, Gradle re-runs validation when annotated types change while preserving full incremental compilation on all unannotated files. Because `RuleDependencyProcessor` is registered in `META-INF/services/javax.annotation.processing.Processor`, Gradle detects and honors `RuleDependencyProcessor,aggregating` immediately.
  - **`org.antlr.v4.runtime.misc.NullUsageProcessor` -> `isolating` (INACTIVE WHILE NON-SPI — DO NOT SHIP DEAD METADATA IN `4.13.2.x`):** Semantically, once `PKG-4` removes the sole element-less `printMessage` at `L163`, `NullUsageProcessor` satisfies Gradle's `isolating` contract (in Gradle 8.8 `ApiMemberSelector` + `ClassSetAnalysis`, `CLASS`-retention annotations on supertype methods/parameters/fields are hashed into ABI fingerprints and trigger recompilation of dependent subtypes). **However**, Gradle 8.8 bytecode proves that `ProcessorServiceLocator.toProcessorDeclarations()` iterates **exclusively** over `META-INF/services/javax.annotation.processing.Processor`: any entry in `META-INF/gradle/incremental.annotation.processors` absent from SPI is **silently discarded**, and explicit `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` synthesizes `IncrementalAnnotationProcessorType.UNKNOWN` (full rebuild). Therefore:
    1. In **`4.13.2.x` (`PKG-11`)**, ship **only** the active, SPI-registered entry in `runtime/Java/resources/META-INF/gradle/incremental.annotation.processors`:
       ```properties
       org.antlr.v4.runtime.misc.RuleDependencyProcessor,aggregating
       ```
    2. In **`4.14.0`**, if `NullUsageProcessor` is moved into a dedicated opt-in SPI-registered annotation-processor module (disjoint package, zero runtime `-classpath` blast radius), pair its SPI entry with `NullUsageProcessor,isolating` so Gradle consumers gain full `isolating` incrementality without `-processor` overrides.

### 6.4 Gradle Module Metadata (`.module`) Assessment (`PKG-12`, Optional Phase 4)

Verified on Maven Central: `org.gradlex:gradle-module-metadata-maven-plugin:1.1` is pure **Java 8 (`major 52`)**. However, adopting `.module` metadata carries three non-trivial engineering hazards:
1. **Critical ABI-Soundness Trap on `org.antlr:antlr4-runtime` Capability:** `me.sunlan:antlr4-runtime` is a 100% strict public/protected ABI superset of `com.tunnelvisionlabs:antlr4-runtime:4.9.0`, **but NOT a 100% binary drop-in for `org.antlr:antlr4-runtime:4.13.2`** — verified directly via `javap -p` on both Maven Central JARs (`ANTLRErrorListener<Symbol>` with `syntaxError` only vs. raw 4-method `ANTLRErrorListener`; non-generic `TokenFactory` taking `Tuple2` vs. `TokenFactory<Symbol extends Token>` taking `Pair`; 1-/2-arg `ParserATNSimulator`/`LexerATNSimulator` constructors `(ATN)` / `(Parser|Lexer, ATN)` vs. upstream 3-/4-arg `(ATN, DFA[], PredictionContextCache)` / `(Parser|Lexer, ATN, DFA[], PredictionContextCache)` constructors; and absence of `LexerATNConfig`). Declaring capability `org.antlr:antlr4-runtime` on `me.sunlan:antlr4-runtime` would allow Gradle conflict-resolution plugins (`selectHighestVersion()`) to **silently substitute** `me.sunlan:4.13.2.25` for `org.antlr:4.13.2` required by Hibernate/Checkstyle/Spark and crash at runtime with `NoSuchMethodError`! Only `com.tunnelvisionlabs:antlr4-runtime` is ABI-sound as a declared capability; `org.antlr` collisions should remain consumer-configured conflict checks.
2. **POM-Shadowing & Reproducibility Risk:** Once `<!-- do_not_remove: published-with-gradle-metadata -->` appears in a POM, Gradle ignores the Maven POM completely, creating `.pom`/`.module` drift risk; `.module` also embeds artifact SHA-256/SHA-512 hashes and must run strictly after `jar`/`moditect`/`shade` and before `gpg:sign`.
3. **Relocation POM Exclusion:** If `PKG-12` is enabled on `4.13.2.x`, **`runtime/JavaAnnotations` (`<packaging>pom</packaging>` relocation) MUST be explicitly excluded** from `.module` generation so a generated `.module` file never shadows `<distributionManagement><relocation>` with an empty Gradle variant.

**Decision:** Prioritize spotless Maven POMs + `PKG-1`–`PKG-11` first (Phases 1–3 deliver ~95% of Gradle ecosystem value with zero drift risk); defer `gradle-module-metadata-maven-plugin:1.1` to optional Phase 4 (`PKG-12`), restricted strictly to ABI-sound `com.tunnelvisionlabs:*` capabilities (excluding `runtime/JavaAnnotations`) and gated on `artifact:compare` + live Gradle consumer builds.

---

## 7. Maven POM Modernization, Published Scope, Reproducible Builds & Central Portal Pipeline (`PKG-13`–`PKG-19`)

### 7.1 Self-Contained Root POM & Cross-Module Cleanup (`PKG-13`, `PKG-14`)

Complete line-by-line remediation across all 8 POMs (verified against `HEAD` `2fb273d57`):

| File & Lines | Verified Defect in `HEAD` `2fb273d57` | Standards-Compliant Remediation |
| :--- | :--- | :--- |
| `pom.xml:9-13` | Inherits dead `org.sonatype.oss:oss-parent:9` (injects dead `oss.sonatype.org` snapshot repo into every consumer's effective POM; binds `maven-enforcer-plugin:1.2`). | Delete `<parent>` completely; make `me.sunlan:antlr4-master` self-contained (`PKG-13`). |
| `pom.xml:34-40, 46, 54, 63, 129-132, 138` | `<name>The BSD License</name>`, `http://` license & developer URLs (leaking into OSGi `Bundle-License`), `<issueManagement><url>` points to **`antlr/antlr4/issues`**, misaligned `<tag>HEAD</tag>`. | `<name>BSD-3-Clause</name>`, `https://www.antlr.org/license.html`, `https://` developer URLs, `<issueManagement><url>https://github.com/${project.repository}/issues</url></issueManagement>` (`PKG-13`). |
| `pom.xml:93-98, 160-228` | Dead `java5.home`, `java6.home`, `bootclasspath.*`, broken `sonatype-oss-release` profile (`-bootclasspath ${bootclasspath.compile}`), dead `jdk6-bnd` (`2.5.4`) & `jdk7plus-bnd` (`<extensions>true</extensions>`). | Delete all dead properties and profiles; manage `maven-bundle-plugin:5.1.9` in `<build><pluginManagement>` without `<extensions>true</extensions>` (`PKG-13`, `PKG-14`). |
| `pom.xml:89, 268-331` | `<maven.javadoc.failOnError>false</maven.javadoc.failOnError>`; missing `<notimestamp>true</notimestamp>` (breaks JDK 8 Javadoc reproducibility); `source:jar` (**forks a duplicate `generate-sources` lifecycle!**), `javadoc:jar`, and `gpg:sign` run unconditionally on every local build (forcing `-Dgpg.skip=true`); default lifecycle plugins (`clean`, `resources`, `site`, `failsafe`) unpinned in root POM. | Centralize plugin versions in `<pluginManagement>` (`maven-failsafe-plugin:3.7.0` pinned in Phase 1 `PKG-8`; remaining Java-8-verified pins — `maven-clean-plugin:3.4.1`, `maven-resources-plugin:3.3.1`, `maven-deploy-plugin:3.1.4`, `maven-install-plugin:3.1.4`, `maven-site-plugin:3.22.0`, and `build-helper-maven-plugin:3.6.1` — in `PKG-14`); set `<maven.javadoc.failOnError>true</maven.javadoc.failOnError>` and `<notimestamp>true</notimestamp>`; add `<maven.source.skip>true</maven.source.skip>` and `<maven.javadoc.skip>true</maven.javadoc.skip>` to the 3 internal modules (`runtime-testsuite`, `antlr4-testgen-maven-plugin`, `perf-testsuite`) in `PKG-14` so strict reactor `javadoc:jar` passes cleanly; switch `source:jar` -> **`source:jar-no-fork`**; bind `source:jar-no-fork`, `javadoc:jar`, and `gpg:sign` inside `<profile><id>release</id></profile>` (`PKG-14`). |
| `pom.xml:333-343` | `maven-release-plugin:3.3.1` passes dead `-Psonatype-oss-release` and stale `<tagNameFormat>@{project.version}-opt</tagNameFormat>` (actual git tags are `4.13.2.20`–`4.13.2.24`). | Move to `<pluginManagement>`; set `<arguments>-Prelease ${release.arguments}</arguments>` and `<tagNameFormat>@{project.version}</tagNameFormat>` (`PKG-14`). |
| `runtime/Java/pom.xml:99-176` & `runtime/Java/lib/org.abego.treelayout.core.jar` | Broken `sonatype-oss-release` profile (`graphviz`, stale `org.antlr:*` javadoc include, obsolete `shade-complete`); dead tracked binary `runtime/Java/lib/org.abego.treelayout.core.jar` (unreferenced anywhere); duplicated `jacoco` profile. | Delete `sonatype-oss-release` profile; remove dead `runtime/Java/lib/org.abego.treelayout.core.jar`; hoist identical `jacoco` profile once into root `pom.xml` (verify `perf-testsuite`'s 2 JUnit test classes / 10 `@Test` methods pass quickly under JaCoCo + `-ea` or set `<jacoco.skip>true</jacoco.skip>` in `perf-testsuite/pom.xml`) (`PKG-14`). |
| `tool/pom.xml:67-83, 297-301` | Legacy `sonatype-oss-release` profile; unconditional `<goal>test-jar</goal>` (`L299`) with `0` consumers (`git grep test-jar`), currently hidden from Central only because `release.sh` passes `-Dmaven.test.skip=true`! | Delete `sonatype-oss-release` profile and **remove `test-jar` execution** so running tests during release never uploads `antlr4-<ver>-tests.jar` to Central (`PKG-14`). |
| `antlr4-maven-plugin/pom.xml:26-28, 166-200, 251` & `antlr4-testgen-maven-plugin/pom.xml:22-24, 121` | Dead `jdk=1.6` profile (`maven-plugin-no-tests`) & `!1.6` wrapper (`maven-plugin-tests`); `<defaultGoal>install</defaultGoal>` risking accidental `~/.m2` overwrites; outdated `<prerequisites><maven>3.0</maven>` on `antlr4-testgen-maven-plugin`; duplicated `jacoco` profile. | Delete `jdk=1.6` profile; move `takari-lifecycle-plugin` directly into `<build><plugins>`; remove `<defaultGoal>install</defaultGoal>` from both plugin POMs; bump consumer `<prerequisites><maven>` to `3.6.3` on both plugin POMs (`PKG-14`). |
| `runtime-testsuite/pom.xml:23-25` | Deprecated `<prerequisites><maven>3.0</maven>` on a `jar`-packaged module. | Delete `<prerequisites>` (Maven 3 ignores it outside `maven-plugin`; build-time Maven floor moves to Enforcer) (`PKG-14`). |
| `perf-testsuite/pom.xml:19, 96-113` | Copy-pasted `<description>The ANTLR 4 grammar compiler.</description>`; `-Pjmh` `maven-shade-plugin` omits `<createDependencyReducedPom>false</createDependencyReducedPom>` (spawning untracked `perf-testsuite/dependency-reduced-pom.xml`) and omits `ServicesResourceTransformer` & `module-info.class` filter. | Fix `<description>`; add `<createDependencyReducedPom>false</createDependencyReducedPom>`, `ServicesResourceTransformer`, and `module-info.class` filter in `-Pjmh` (`PKG-14`). |

### 7.2 Native Sonatype Central Portal Publishing (`PKG-16`)

Legacy OSSRH (`oss.sonatype.org`) was shut down on `2025-06-30`. Root `pom.xml:106,344-354` currently relies on the transitional OSSRH Staging API compatibility bridge (`nexus-staging-maven-plugin:1.7.0` -> `https://ossrh-staging-api.central.sonatype.com`). Verified directly from `central-publishing-maven-plugin-0.12.0.jar` (`META-INF/maven/plugin.xml` and classfile headers): **`org.sonatype.central:central-publishing-maven-plugin:0.12.0`** is compiled for **Java 8 (`major 52`)**, declares **`<requiredMavenVersion>3.9.2</requiredMavenVersion>`**, natively supports per-module `<skipPublishing>`, local dry-runs via `<skipUpload>`, and automatic MD5/SHA-1/SHA-256/SHA-512 checksum generation for release bundles:

```xml
<!-- Root pom.xml properties -->
<properties>
    <central.serverId>central</central.serverId>
    <central.autoPublish>false</central.autoPublish>
    <!-- Uppercase enum values protect against PublishMojo's default-locale String.toUpperCase()
         (PublishMojo.java:281,290; WaitUntilRequest.java:33; ChecksumRequest.java:33) under tr_TR/az_AZ. -->
    <central.waitUntil>VALIDATED</central.waitUntil>
    <central.skipUpload>false</central.skipUpload>
    <central.skipPublishing>false</central.skipPublishing>
</properties>

<distributionManagement>
    <!-- central-publishing-maven-plugin:0.12.0 routes -SNAPSHOT deploys automatically -->
    <snapshotRepository>
        <id>${central.serverId}</id>
        <name>Central Portal Snapshots</name>
        <url>https://central.sonatype.com/repository/maven-snapshots/</url>
    </snapshotRepository>
</distributionManagement>

<!-- In root pom.xml <build><plugins> (replaces nexus-staging-maven-plugin:1.7.0) -->
<plugin>
    <groupId>org.sonatype.central</groupId>
    <artifactId>central-publishing-maven-plugin</artifactId>
    <version>0.12.0</version>
    <extensions>true</extensions>
    <configuration>
        <publishingServerId>${central.serverId}</publishingServerId>
        <autoPublish>${central.autoPublish}</autoPublish>
        <waitUntil>${central.waitUntil}</waitUntil>
        <skipPublishing>${central.skipPublishing}</skipPublishing>
        <skipUpload>${central.skipUpload}</skipUpload>
        <checksums>ALL</checksums>
    </configuration>
</plugin>
```

**Operational Advantages & Verified `-SNAPSHOT` vs. Release Dry-Run Behavior (`PublishMojo.java`):**
- **Default-locale hazard in `central-publishing-maven-plugin:0.12.0`:** Verified in `PublishMojo.java:281,290`, `ChecksumRequest.java:33`, and `WaitUntilRequest.java:33`: all three call `String.toUpperCase()` without `Locale.ROOT`. Under Turkish/Azerbaijani locales (`tr_TR`/`az_AZ`), lowercase `"validated"` upper-cases to `"VAL\u0130DATED"` (and `"published"` -> `"PUBL\u0130SHED"`), aborting `Enum.valueOf` with `MojoExecutionException`. Setting uppercase defaults (`VALIDATED`, `ALL`) in `pom.xml` **and** preserving `-Duser.language=en` in `release.sh` / `release.bat` prevents locale-triggered release failures even when users pass lowercase CLI overrides.
- **Two distinct zero-credential dry-run modes (`PublishMojo` is `@Mojo(requiresOnline = true)`, so do not pass `-o`):**
  1. **On `-SNAPSHOT` commits (`4.13.2.25-SNAPSHOT`):** `PublishMojo.doExecute()` routes via `processSnapshot()` into **`target/central-deferred/`** (with `.index`) and returns early on `-Dcentral.skipUpload=true` without invoking `processRelease()`, `preBundle()`, or `bundle()`. Running `mvn clean verify deploy -Prelease -Dcentral.skipUpload=true -Dgpg.skip=true` on SNAPSHOT commits validates `skipPublishing` module filtering, POM/JAR/`-sources`/`-javadoc` attachment, and plugin execution cleanly without credentials (zero checksums or zip bundle created).
  2. **Full release-bundle verification (`target/central-staging/`, `target/central-publishing/central-bundle.zip`, and MD5/SHA-1/SHA-256/SHA-512 checksums):** Run inside a **disposable workspace copy** (never `mvn install`ed into `~/.m2` and never committed) after setting a temporary non-SNAPSHOT version (e.g., `mvn versions:set -DnewVersion=4.13.2.25-dryrun`), then execute `mvn clean verify deploy -Prelease -Dcentral.skipUpload=true -Dgpg.skip=true`. This exercises `processRelease()`, `artifactBundler.preBundle()`, and `artifactBundler.bundle()`, verifying the exact release zip uploaded to Central Portal.
- **Safer publication default:** `central.autoPublish=false` + `waitUntil=VALIDATED` validates the bundle on Central Portal and pauses for maintainer sign-off before irreversible publication (or pass `-Dcentral.autoPublish=true -Dcentral.waitUntil=PUBLISHED` for one-shot release).
- **Single `<server><id>central</id>` credential** in `~/.m2/settings.xml` (with `-Dcentral.serverId=sonatype-nexus-staging` escape hatch during transition).

### 7.3 Published Artifact Scope & `antlr4-<version>-complete.jar` Governance (`PKG-17`)

1. **Skip All Three Internal Modules:** Add `<maven.source.skip>true</maven.source.skip>` and `<maven.javadoc.skip>true</maven.javadoc.skip>` in Phase 2 (`PKG-14`, so strict `maven.javadoc.failOnError=true` releases never choke on internal testgen/benchmark Javadocs), and add `<maven.deploy.skip>true</maven.deploy.skip>` and `<central.skipPublishing>true</central.skipPublishing>` in Phase 3 (`PKG-17`) to `runtime-testsuite/pom.xml`, `antlr4-testgen-maven-plugin/pom.xml`, and `perf-testsuite/pom.xml` so neither Central Portal release bundles nor snapshot deploys ever publish internal test/benchmark harnesses:
   ```xml
   <properties>
       <!-- Phase 2 (PKG-14): keep internal test/bench modules out of strict -Prelease Javadoc/sources -->
       <maven.source.skip>true</maven.source.skip>
       <maven.javadoc.skip>true</maven.javadoc.skip>
       <!-- Phase 3 (PKG-17): exclude internal modules from deploy and Central Portal bundles -->
       <maven.deploy.skip>true</maven.deploy.skip>
       <central.skipPublishing>true</central.skipPublishing>
   </properties>
   ```
   *(Keep `me.sunlan:antlr4-master` published — parent POMs are mandatory transitive resolution dependencies for every published child POM in both Maven and Gradle. Under `PKG-18` below, `tool/pom.xml` declares **zero** `<dependency>` on unpublished `me.sunlan:runtime-testsuite`, ensuring every published Central POM references exclusively published coordinates.)*
2. **Reconciling `antlr4-<version>-complete.jar` Governance:**
   - **Recommended Policy (Option 1 — Upstream & `4.13.2.24` Parity + Accurate Docs):** Retain classified publication of `me.sunlan:antlr4:<version>:complete` (`tool/pom.xml:319-320`) on Maven Central, **bundle `LICENSE.txt` and third-party BSD-3 notices (`ST4`, `antlr-runtime`, `org.abego.treelayout.core`) inside `META-INF/`** for clean BSD-3 attribution, and **update `doc/faq/installation.md`, `doc/releasing-antlr.md`, and `AGENTS.md`** to state accurately that Maven Central publishes the modular JARs (recommended for library/build-tool dependencies) plus the standalone classified CLI artifact `me.sunlan:antlr4:<version>:complete` (matching upstream `org.antlr:antlr4:<version>:complete`, `0%` impact on modular POM resolution because `createDependencyReducedPom=false`).
   - **Alternative Policy (Option 2 — Modular-Only on Central, GitHub Release Asset for `-complete.jar`):** If the maintainer explicitly chooses to cease publishing `-complete.jar` to Central, beware the **Maven Shade replacement trap** (`maven-shade-plugin:3.6.2` `ShadeMojo.java:514, 568-661`): setting `<shadedArtifactAttached>false</shadedArtifactAttached>` with **unset `<outputFile>`** overwrites the primary modular `antlr4-<version>.jar` with the shaded uber-JAR (`"Replacing original artifact with shaded artifact."`). Setting `<outputFile>${project.build.directory}/${project.build.finalName}-complete.jar</outputFile>` bypasses both attachment and replacement so the modular JAR remains untouched while `-complete.jar` is produced locally for `-Pnative-image` and manual GitHub Release upload (set `<shadedArtifactAttached>false</shadedArtifactAttached>` alongside `<outputFile>` for clarity).

### 7.4 Eliminating the 4-Step MNG-1911 Bootstrap Trap & Hardening `release.sh` / `release.bat` (`PKG-18`)

- **Root Cause of the Manual 4-Step Bootstrap Install (`doc/releasing-antlr.md:53-62`):** Under Maven 3 (`MNG-1911`), Maven resolves all `<build><plugins>` across the reactor **before module 1 builds**. Two internal `${project.version}` plugin bindings currently fail on any freshly bumped version:
  1. `tool/pom.xml:264-278`: `me.sunlan:antlr4-testgen-maven-plugin:${project.version}` (`Antlr4TestGeneratorMojo.java`, `115` lines, binding `generate-test-sources` without honoring `-Dmaven.test.skip=true`, wrapping `org.antlr.v4.testgen.TestGenerator` from `runtime-testsuite`).
  2. `perf-testsuite/pom.xml:145-159`: `me.sunlan:antlr4-maven-plugin:${project.version}` (compiles 3 standalone combined `.g4` grammars across 2 packages: `perf-testsuite/src/org/antlr/v4/test/runtime/java/api/{Java.g4,GroovyLike.g4}` and `.../api/perf/graphemes.g4`).
- **Root-Cause Fix (Zero Unpublished POM Dependencies; Verified Against `TestGenerator.java`, `Tool.java`, `Antlr4Mojo.java`, and `perf-testsuite`):**
  - **In `runtime-testsuite/src/org/antlr/v4/testgen/TestGenerator.java` + `tool/pom.xml`:**
    - Add a `public static void main(String[] args)` entry point to `TestGenerator.java` (`187` lines; currently has the 4-arg constructor `TestGenerator(String encoding, File runtimeTemplates, File outputDirectory, boolean visualize)` at `L37`, `execute()`, file generation/writing, and `info`/`warn`/`error` hooks at `L176-186` — where `error()` currently only prints to `System.err` and does not throw!). Specify the explicit CLI contract: `args[0]=encoding`, `args[1]=runtimeTemplates` (`isFile()` validated), `args[2]=outputDirectory`, optional `args[3]=visualize` (default `false`); reject `args.length < 3 || args.length > 4` with `IllegalArgumentException`; and override/track `error(...)` so any template or I/O failure throws an exception and fails Ant `<java failonerror="true">`.
    - **Avoid referencing unpublished `me.sunlan:runtime-testsuite` in `tool/pom.xml`:** `runtime-testsuite/src/org/antlr/v4/testgen/` consists of **only 5 small `.java` files (`390` LOC total)** whose sole external dependency is `org.antlr:ST4:4.3.4` — already a `<scope>compile</scope>` dependency of `tool/pom.xml:47-51`. Instead of adding `<dependency>me.sunlan:runtime-testsuite` (at `<scope>test</scope>`) to the published `me.sunlan:antlr4` POM, declare `<maven.test.skip>false</maven.test.skip>` in root `<properties>` and compile + execute `TestGenerator` directly inside `tool/pom.xml`'s `maven-antrun-plugin` `generate-test-sources` execution (`<skip>${maven.test.skip}</skip>`):
      ```xml
      <execution>
          <id>generate-runtime-tests</id>
          <phase>generate-test-sources</phase>
          <goals><goal>run</goal></goals>
          <configuration>
              <skip>${maven.test.skip}</skip>
              <target>
                  <mkdir dir="${project.build.directory}/testgen-classes"/>
                  <javac srcdir="${project.basedir}/../runtime-testsuite/src"
                         destdir="${project.build.directory}/testgen-classes"
                         classpathref="maven.compile.classpath"
                         fork="true"
                         includeantruntime="false"
                         source="1.8"
                         target="1.8"
                         encoding="UTF-8">
                      <compilerarg value="-proc:none"/>
                      <compilerarg value="-Xlint:-options"/>
                  </javac>
                  <java classname="org.antlr.v4.testgen.TestGenerator"
                        fork="true"
                        failonerror="true">
                      <classpath>
                          <pathelement location="${project.build.directory}/testgen-classes"/>
                          <pathelement location="${project.basedir}/../runtime-testsuite/resources"/>
                          <path refid="maven.compile.classpath"/>
                      </classpath>
                      <arg value="${project.build.sourceEncoding}"/>
                      <arg value="${project.basedir}/test/org/antlr/v4/test/runtime/java/Java.test.stg"/>
                      <arg value="${project.build.directory}/generated-test-sources/antlr4-tests"/>
                      <arg value="false"/>
                  </java>
              </target>
          </configuration>
      </execution>
      ```
      followed by pinned `org.codehaus.mojo:build-helper-maven-plugin:3.6.1` (`add-test-source` on `${project.build.directory}/generated-test-sources/antlr4-tests`). This guarantees `0` unpublished coordinates in `me.sunlan:antlr4`'s published POM, full safety under `mvn -T 1C` and `mvn clean test -pl tool -am`, clean `ST4` TCCL classloading (`fork="true"`), and unbroken `tool/target/site/jacoco/jacoco.xml` coverage.
  - **In `perf-testsuite/pom.xml`:** `perf-testsuite` already depends on `me.sunlan:antlr4:${project.version}` at `<scope>compile</scope>` (`L28-32`). Because `Tool.main()` reaches `antlr.exit(...)` -> `System.exit(...)` whenever `return_dont_exit` is `false` (its default at `Tool.java:288, 338-343, 994`, with no CLI flag to flip it) and JEP 486 removed `SecurityManager` on JDK 24–25 (breaking Ant's `fork="false"` exit trap), invoke `org.antlr.v4.Tool` via **`<java classname="org.antlr.v4.Tool" fork="true" failonerror="true" classpathref="maven.compile.classpath">`** in **two** package-specific invocations using exact grammar paths:
    1. `-encoding UTF-8 -Xexact-output-dir -package org.antlr.v4.test.runtime.java.api -o ${project.build.directory}/generated-sources/antlr4/org/antlr/v4/test/runtime/java/api` on `${project.basedir}/src/org/antlr/v4/test/runtime/java/api/Java.g4` and `${project.basedir}/src/org/antlr/v4/test/runtime/java/api/GroovyLike.g4`;
    2. `-encoding UTF-8 -Xexact-output-dir -package org.antlr.v4.test.runtime.java.api.perf -o ${project.build.directory}/generated-sources/antlr4/org/antlr/v4/test/runtime/java/api/perf` on `${project.basedir}/src/org/antlr/v4/test/runtime/java/api/perf/graphemes.g4`;
    followed by `build-helper-maven-plugin:3.6.1` (`add-source` on `${project.build.directory}/generated-sources/antlr4`). *(Layout difference note: `Antlr4Mojo.java:779-782` lifts `.tokens` files into the base `target/generated-sources/antlr4/` directory while `Tool.getOutputDirectory` [`Tool.java:920-934`] with `-Xexact-output-dir` co-locates `.java`, `.interp`, and `.tokens` under `-o`. Audited across all `perf-testsuite` grammars, Java sources, JUnit tests, scripts, and packaged JARs: all 3 grammars are standalone combined grammars with `0` `tokenVocab`/`import`/`@header` directives, and `0` files or JAR entries consume `.tokens`, so co-location is strictly harmless.)*
  - Keep `runtime/Java/pom.xml:32` `<antlr4.bootstrap.version>` pinned strictly prior to `${project.version}` (already resolved from Central, zero reactor cycle).
  - Once both `${project.version}` reactor plugin bindings are removed, enable Maven Enforcer **`requirePluginVersions`** (`<banSnapshots>true</banSnapshots>`, `<banMavenDefaults>true</banMavenDefaults>`) in root `pom.xml` (completing `PKG-15`'s plugin-version governance).
  - **Result:** Any freshly bumped release version builds, tests, packages, and deploys in **one** clean reactor command (`mvn clean deploy -Prelease`) — permanently eliminating the 4-step manual bootstrap install!
- **Hardening `release.sh` & `release.bat`:**
  - **Remove blind `-Dmaven.test.skip=true` (`release.sh:3`, `release.bat:2`)!** Never publish untested artifacts; run the full reactor test suite as part of `mvn clean deploy -Prelease` with `-Dantlr.testinprocess=true -Djava.awt.headless=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=`.
  - Change `release.sh:1` shebang from `#!/usr/bin/env sh` to **`#!/usr/bin/env bash`** before adding `set -euo pipefail` (preventing Ubuntu/Debian `dash` `Illegal option -o pipefail` failures), **preserve `-Duser.language=en`** in both `release.sh` and `release.bat` (required against `PublishMojo`'s default-locale `.toUpperCase()` bug in §7.2), add `LC_ALL=C.UTF-8 TZ=UTC`, JDK 8 verification, clean `git status` check, `--dry-run` flag (`-Dcentral.skipUpload=true`), pass-through `"$@"` arguments (e.g., `-Dgpg.skip=true` for keyless CI dry-runs), and exact UTF-8/UTC/`-Duser.language=en` parity in `release.bat` (fixing missing `-Dfile.encoding=UTF-8 -Duser.timezone=UTC`).

### 7.5 Enforcer Guardrails, Verified Reproducible Builds & Optional CycloneDX SBOM (`PKG-15`, `PKG-19`)

Verified directly against Maven Central JAR classfile headers and plugin descriptors: all four plugins below are pure **Java 8 (`major 52`)**:

1. **`org.apache.maven.plugins:maven-enforcer-plugin:3.6.2` + `org.codehaus.mojo:extra-enforcer-rules:1.11.0` (`PKG-15`, with `requirePluginVersions` activated in `PKG-18`):**
   - `requireMavenVersion`: **`[3.9.2,)`** (matches `central-publishing-maven-plugin:0.12.0`'s `<requiredMavenVersion>3.9.2</requiredMavenVersion>` and covers `surefire:3.7.0`'s `3.9.0` floor).
   - `requireJavaVersion`: `[1.8,)` in default builds; parameterized via `<version>${release.java.version.range}</version>` (default `[1.8,1.9)`) inside `-Prelease` so releases enforce OpenJDK 8 while intentional cross-compiles can pass `-Dmaven.compiler.release=8 -Drelease.java.version.range=[1.8,)`.
   - `banDuplicateClasses` (`findAllDuplicates=true`, `ignoreWhenIdentical=false`, **`<scopes><scope>compile</scope><scope>runtime</scope></scopes>`**): permanent CI/build gate banning any recurrence of `antlr4-runtime`/`antlr4-annotations` class overlap. Audited via direct dependency classpath classfile scan on baseline `2fb273d57` (`0` `compile`/`runtime` overlaps outside the 4 `antlr4-annotations` classes; limiting scopes to `compile`/`runtime` excludes `107` pre-existing `test`-vs-`provided` Maven-harness overlaps: `3` in `antlr4-maven-plugin` [`maven-api-meta` vs. `maven-core`] and `104` in `antlr4-testgen-maven-plugin` [`78` `sisu.plexus` vs. `plexus-container-default`, `11` `classworlds` vs. `plexus-classworlds`, `11` `maven-core` vs. `maven-project`, `4` `maven-artifact-manager` vs. `maven-core`], to be enforced automatically once `PKG-15` lands).
   - `enforceBytecodeVersion` (`maxJdkVersion=1.8`, **`<scopes><scope>compile</scope><scope>runtime</scope></scopes>`**, default `strict=false`): enforces Java 8 bytecode across all shipped compile/runtime dependencies (audited via direct dependency classpath classfile scan on baseline `2fb273d57` — `0` classes `> major 52` across all 8 reactor modules, to be enforced automatically once `PKG-15` lands; default `strict=false` cleanly allows versioned `META-INF/versions/9/module-info.class` when `PKG-10` is active).
   - `requireReleaseDeps` (inside `-Prelease`, **`<onlyWhenRelease>true</onlyWhenRelease>`**): blocks accidentally publishing a non-SNAPSHOT release containing `-SNAPSHOT` dependencies or parent POMs while allowing `-Prelease` dry-runs on `4.13.2.25-SNAPSHOT` to succeed.
   - `requirePluginVersions` (`<banSnapshots>true</banSnapshots>`, default `<banMavenDefaults>true</banMavenDefaults>`): **activated in Phase 3 (`PKG-18`)** once the two `${project.version}` reactor plugin bindings are removed and all default lifecycle plugins (`maven-failsafe-plugin:3.7.0` in `PKG-8`; `maven-clean-plugin:3.4.1`, `maven-resources-plugin:3.3.1`, `maven-deploy-plugin:3.1.4`, `maven-install-plugin:3.1.4`, `maven-site-plugin:3.22.0`, and `build-helper-maven-plugin:3.6.1` in `PKG-14`) are pinned in root `<pluginManagement>`.
2. **`org.apache.maven.plugins:maven-artifact-plugin:3.7.0` (`PKG-15`):**
   - Manage in root `<pluginManagement>`; run `mvn artifact:check-buildplan` and cross-timezone `mvn artifact:compare` (`TZ=UTC` vs. `TZ=America/Los_Angeles`) in CI to prove bit-for-bit reproducibility across JARs, `-sources.jar`, `-javadoc.jar`, `unicodedata.bin`, and precompiled STG files; optionally emit `.buildinfo` in `-Prelease`.
3. **Optional CycloneDX SBOM (`org.cyclonedx:cyclonedx-maven-plugin:2.9.1`, `PKG-19`, Phase 4):**
   - Bound in opt-in `-Psbom` (or `-Prelease`) with **`<includeBomSerialNumber>false</includeBomSerialNumber>`** (so random UUID serial numbers never break `artifact:compare`!) AND **`<includeProvidedScope>false</includeProvidedScope>`** (verified in `cyclonedx-maven-plugin:2.9.1` `plugin.xml` that `includeProvidedScope` defaults to `true`, which would otherwise leak `<scope>provided</scope>` `com.ibm.icu:icu4j:77.1` into `antlr4`'s SBOM!), attaching signed `-cyclonedx.json`/`-cyclonedx.xml` SBOMs proving `antlr4-runtime` has `0` external runtime dependencies and `antlr4` has `0` ICU/HPPC dependencies.

---

## 8. Master Proposal Matrix, Phased Execution Schedule, Verification Gates & Behavioral Change Register

### 8.1 Master Proposal Matrix (`PKG-1`–`PKG-19`)

Priority (urgency: `P0` critical standards violation -> `P3` optional enhancement) is tracked independently from Phase (execution order `1`–`4`):

| ID | Proposal | Domain | Priority | Phase | Dependencies | Key Target Files |
| :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| `PKG-1` | Move `NotNull.java`, `Nullable.java`, `NullUsageProcessor.java` into `runtime/Java/src/org/antlr/v4/runtime/misc/` with self-hosted `antrun` `<javac fork="true">` Pass 1 (`source/target 1.8` on JDK 8, `release="8"` on JDK 9+) + `default-compile` (`combine.children="append"`) + `default-testCompile` (`<proc>none</proc>`); delete `<dependency>antlr4-annotations` from all 4 POMs | Java / Maven | `P0` | `1` | None | `runtime/Java/src/...`, `runtime/Java/pom.xml`, `tool/pom.xml`, `antlr4-maven-plugin/pom.xml`, `perf-testsuite/pom.xml` |
| `PKG-2` | Switch `runtime/Java` from `<packaging>bundle</packaging>` to `<packaging>jar</packaging>` + `maven-bundle-plugin:5.1.9` (`manifest` goal, `manifestLocation=${project.build.directory}/osgi`) + `maven-jar-plugin` `<manifestFile>` | OSGi / Maven | `P0` | `1` | `PKG-1` | `runtime/Java/pom.xml`, `pom.xml` |
| `PKG-3` | Convert `runtime/JavaAnnotations/pom.xml` to `<packaging>pom</packaging>` Maven standard `<distributionManagement><relocation>` -> `me.sunlan:antlr4-runtime` (omitting `<version>` per Maven Relocation Guide & Gradle `#30468`; `4.13.2.x`, retired in `4.14.0`) | Maven / JPMS / Gradle | `P0` | `1` | `PKG-1`, `PKG-2` | `runtime/JavaAnnotations/pom.xml`, `runtime/JavaAnnotations/src/**` (moved) |
| `PKG-4` | Remediate all 9 JDK 8–25 defects in `NullUsageProcessor` (`SourceVersion.latestSupported()`, constructor/record `PARAMETER` fix, `null` & `processingOver() \|\| annotations.isEmpty()` guards while keeping `return true` on active rounds, `Locale.ROOT` on `.toLowerCase()`, `declaringType.asType()`, `LinkedHashSet<TypeElement>`, null-guarded `isSameType`) | Java (JSR 269) | `P0` | `1` | `PKG-1` | `runtime/Java/src/org/antlr/v4/runtime/misc/NullUsageProcessor.java`, new `TestNullUsageProcessor.java` |
| `PKG-5` | Remediate all 7 JDK 8–25 defects in `RuleDependencyProcessor` (`SourceVersion.latestSupported()` fixing JDK 9–22 `-Werror` crash, `processingOver() \|\| annotations.isEmpty()` guard while keeping `return true` on active rounds, `LinkedHashMap<TypeElement, ...>`, `ErrorType`/`null` guards, `getSimpleName()` + `dependentsValue` `EnumSet` equality matching, `Locale.ROOT` on `%d` formats) | Java (JSR 269) | `P0` | `1` | None | `runtime/Java/src/org/antlr/v4/runtime/misc/RuleDependencyProcessor.java`, `TestRuleDependencyProcessor.java` |
| `PKG-6` | Fix OSGi `Import-Package` optionality (`org.antlr.v4.gui;resolution:=optional`, `javax.annotation.processing`, `javax.lang.model`, `javax.lang.model.*`, `javax.tools` `;resolution:=optional`, keeping `uses:=` and trailing Bnd catch-all `*`) | OSGi R7/R8 | `P0` | `1` | `PKG-2` | `runtime/Java/pom.xml` |
| `PKG-7` | Eliminate OSGi substitutable self-imports via explicit `Export-Package` `-noimport:=true` across all 11 runtime packages (noting explicit `!` negation if `.internal`/`.impl` is ever added) + add `Provide-Capability: me.sunlan.antlr4.runtime;version:Version="$(Bundle-Version)"` | OSGi R7/R8 | `P0` | `1` | `PKG-2`, `PKG-6` | `runtime/Java/pom.xml` |
| `PKG-8` | Fix `<_removeheaders>` default-override trap (`Include-Resource,Private-Package,Ignore-Package,Bnd-LastModified,Built-By,Build-Jdk`, omitting `<_reproducible>true</_reproducible>` so `maven-jar-plugin:3.5.1` owns ZIP timestamps & Maven-standard `Build-Jdk-Spec`) + pin `maven-failsafe-plugin:3.7.0` + Tier 1/2 OSGi verification tests (structured manifest parser + Failsafe Felix 7.0.5 IT) | OSGi / Reproducibility | `P1` | `1` | `PKG-2`, `PKG-6`, `PKG-7` | `pom.xml`, `runtime/Java/pom.xml`, `runtime/Java/test/...` |
| `PKG-9` | Update `doc/java-target.md` for `JDK-8306819` (JDK 21–22) & `JDK-8321314` (JDK 23+): remove `compileOnly antlr4-annotations` and document exact SPI vs. explicit `-processor` multi-processor & Gradle non-incremental caveats | JPMS / Docs | `P1` | `1` | `PKG-1`, `PKG-3` | `doc/java-target.md` |
| `PKG-11` | Ship `META-INF/gradle/incremental.annotation.processors` with active `RuleDependencyProcessor,aggregating` (deferring `NullUsageProcessor,isolating` until a dedicated SPI-registered processor module in `4.14.0`) | Gradle | `P1` | `1` | `PKG-1`, `PKG-4`, `PKG-5` | `runtime/Java/resources/META-INF/gradle/incremental.annotation.processors` |
| `PKG-13` | Retire dead `org.sonatype.oss:oss-parent:9`; make `antlr4-master` self-contained with SPDX `BSD-3-Clause`, `https://` URLs, and accurate `daniellansun/antlr4/issues` | Maven / Central | `P0` | `2` | None | `pom.xml` |
| `PKG-14` | Clean all 8 POMs: delete `java5/6.home`, `sonatype-oss-release`, `jdk6-bnd`/`jdk7plus-bnd`, `tool` `test-jar`, `<defaultGoal>install</defaultGoal>`, `runtime-testsuite` `<prerequisites>`, dead `runtime/Java/lib/org.abego.treelayout.core.jar`; hoist `jacoco`; pin remaining default lifecycle plugins; skip `-sources`/`-javadoc` on the 3 internal modules; move `source:jar-no-fork`, `javadoc:jar` (`failOnError=true`, `notimestamp=true`), and `gpg:sign` into `-Prelease`; fix `perf-testsuite` description + `-Pjmh` shade | Maven | `P1` | `2` | `PKG-2`, `PKG-8`, `PKG-13` | All 8 `pom.xml` files |
| `PKG-15` | Enforce `maven-enforcer-plugin:3.6.2` (`requireMavenVersion [3.9.2,)`, `${release.java.version.range}`, `compile`/`runtime`-scoped `banDuplicateClasses` & `enforceBytecodeVersion 1.8`, `requireReleaseDeps` `onlyWhenRelease=true`) + `maven-artifact-plugin:3.7.0` (`check-buildplan`, `compare`) | Maven / Supply Chain | `P1` | `2` | `PKG-1`, `PKG-3`, `PKG-13`, `PKG-14` | `pom.xml`, `.github/workflows/build-test.yml` |
| `PKG-16` | Migrate from `nexus-staging-maven-plugin:1.7.0` (OSSRH Staging API bridge) to native `org.sonatype.central:central-publishing-maven-plugin:0.12.0` (`autoPublish=false`, `waitUntil=VALIDATED`, `checksums=ALL`, `skipUpload` dry-run; preserve `-Duser.language=en`) | Central Portal | `P0` | `3` | `PKG-13`, `PKG-14`, `PKG-15` | `pom.xml`, `doc/releasing-antlr.md` |
| `PKG-17` | Skip publishing (`maven.deploy.skip=true`, `central.skipPublishing=true`) on 3 internal modules (`runtime-testsuite`, `antlr4-testgen-maven-plugin`, `antlr4-perf-testsuite`); reconcile `antlr4-<version>-complete.jar` Central policy (bundle BSD-3 notices & align docs) | Central Portal / Scope | `P1` | `3` | `PKG-14`, `PKG-16` | `runtime-testsuite/pom.xml`, `antlr4-testgen-maven-plugin/pom.xml`, `perf-testsuite/pom.xml`, `tool/pom.xml`, `doc/` |
| `PKG-18` | Eliminate the 4-step MNG-1911 manual bootstrap install (compile & invoke the 5 `testgen` sources via `antrun` `<skip>${maven.test.skip}</skip>` + `TestGenerator.main` in `tool` with zero unpublished `<dependency>`; `fork="true"` two-package `Tool` invocations on exact `perf-testsuite` paths; `build-helper-maven-plugin:3.6.1`); enable Enforcer `requirePluginVersions`; harden `release.sh` (`#!/usr/bin/env bash`, preserve `-Duser.language=en`, remove `-Dmaven.test.skip=true`, `--dry-run`, `"$@"`) & `release.bat` (UTF-8/UTC/en parity) | Release Engineering | `P1` | `3` | `PKG-14`, `PKG-15`, `PKG-16`, `PKG-17` | `runtime-testsuite/src/org/antlr/v4/testgen/TestGenerator.java`, `tool/pom.xml`, `perf-testsuite/pom.xml`, `pom.xml`, `release.sh`, `release.bat`, `doc/releasing-antlr.md` |
| `PKG-10` | Optional Multi-Release `META-INF/versions/9/module-info.class` on `antlr4-runtime` via `moditect-maven-plugin:1.3.0.Final` (`requires java.logging;`, `requires static java.compiler;`, `provides Processor`), gated on JDK 17/25 `TestRig` modular-access test matrix + real `jlink` + Groovy | JPMS | `P2` | `4` | `PKG-2`, `PKG-9`, `PKG-15` | `runtime/Java/pom.xml`, `runtime/Java/test/...` |
| `PKG-12` | Optional Gradle Module Metadata (`.module`) via `gradlex-org/gradle-module-metadata-maven-plugin:1.1` (strictly ABI-sound `com.tunnelvisionlabs:*` capabilities only; NEVER declare `org.antlr:antlr4-runtime`; exclude `runtime/JavaAnnotations`) | Gradle | `P3` | `4` | `PKG-15`, `PKG-16`, `PKG-17` | `pom.xml`, `runtime/Java/pom.xml`, `tool/pom.xml` |
| `PKG-19` | Optional reproducible CycloneDX SBOM generation (`org.cyclonedx:cyclonedx-maven-plugin:2.9.1`, `includeBomSerialNumber=false`, `includeProvidedScope=false`) in `-Psbom` / `-Prelease` | Supply Chain | `P3` | `4` | `PKG-15`, `PKG-16` | `pom.xml` |

### 8.2 Phased Execution Schedule (Exact 1-to-1 Bijection with §8.1)

Every single proposal ID (`PKG-1` through `PKG-19` — `19` proposals total) maps cleanly to exactly one phase:

- **Phase 1 — Zero-Duplicate Single-Owner Runtime, OSGi R7/R8, AP Fixes & Gradle Incremental (`4.13.2.25`, Mandatory):**
  `PKG-1`, `PKG-2`, `PKG-3`, `PKG-4`, `PKG-5`, `PKG-6`, `PKG-7`, `PKG-8`, `PKG-9`, `PKG-11` *(10 proposals)*
  *Exit criterion:* `0` duplicate classes across all reactor JARs, `0` JPMS split packages, `0` OSGi resolution errors in Gate G2 (embedded Felix 7.0.5 minimal system-package emulation and coexistence scenarios, with `maven-failsafe-plugin:3.7.0` pinned in root `<pluginManagement>`), `0` `-Werror` failures on JDK 8/11/17/21/25 (Gate G3, including `-proc:full` on JDK 23–25), `100%` `-sources.jar`/`-javadoc.jar`/`target/classes` parity, and `100%` existing test suite pass (including `runtime/Java` `default-testCompile` on JDK 8–25).
- **Phase 2 — Self-Contained Root POM, Enforcer Guardrails & Verified Reproducible Builds (`4.13.2.25`, Mandatory):**
  `PKG-13`, `PKG-14`, `PKG-15` *(3 proposals)*
  *Exit criterion:* `oss-parent:9` fully removed, `mvn install` succeeds cleanly without `-Dgpg.skip=true`, `mvn verify -Prelease -Dgpg.skip=true` passes strict `javadoc:jar` (`failOnError=true`, with the 3 internal modules skipping `-sources`/`-javadoc` under `PKG-14`), `compile`/`runtime`-scoped `banDuplicateClasses` & `enforceBytecodeVersion 1.8`, and cross-timezone `artifact:compare` reports `0` non-reproducible artifacts.
- **Phase 3 — Native Sonatype Central Portal, Published Scope Governance & Zero-Bootstrap Release Pipeline (`4.13.2.25`, Mandatory):**
  `PKG-16`, `PKG-17`, `PKG-18` *(3 proposals)*
  *Exit criterion:* Freshly bumped disposable non-SNAPSHOT version builds, tests (passing Enforcer `requirePluginVersions`), and executes `./release.sh --dry-run -Dgpg.skip=true` in a single reactor invocation with `0` manual bootstrap steps and `0` unpublished `<dependency>` entries in published POMs, staging `target/central-staging/` + `target/central-publishing/central-bundle.zip` with MD5/SHA-1/SHA-256/SHA-512 checksums strictly matching Gate G6's POM-only vs. JAR-producing partition across the 5 published coordinates and `0` internal test/perf files.
- **Phase 4 — Optional Gated Ecosystem Enhancements (`4.13.2.25` if gated cleanly, else `4.13.2.26`):**
  `PKG-10`, `PKG-12`, `PKG-19` *(3 proposals)*
  *Exit criterion:* Each optional enhancement independently passes `artifact:compare`, JDK 8 major-52 verification (`META-INF/versions/9/module-info.class` exempted for `PKG-10`), the JDK 17/25 `TestRig` modular-access test matrix and real `jlink --add-modules org.antlr.antlr4.runtime` image smoke test (`PKG-10`), and full `verify-downstream-groovy` (`daniellansun/groovy-parser` JDK 8 + `apache/groovy` JDK 25).
- **Post-`4.13.2.x` Retirement Milestone (`4.14.0`):**
  Remove `runtime/JavaAnnotations` from root `<modules>` after downstream consumers have migrated off `me.sunlan:antlr4-annotations`, evaluate extracting `NullUsageProcessor` (with SPI + `isolating` Gradle metadata) and/or `RuleDependencyProcessor` SPI into a dedicated opt-in processor module (eliminating the JDK 21–22 implicit-AP `NOTE`), and adopt 3-segment SemVer or zero-padded OSGi qualifiers on `4.14.0`.

*(Bijection check: `10 + 3 + 3 + 3 = 19` proposals — exact 1-to-1 match with `PKG-1`..`PKG-19`.)*

### 8.3 Automated Verification & CI Merge-Gate Matrix

| Gate | Scope & Mechanism | Pass Criterion |
| :--- | :--- | :--- |
| **G1: Zero-Dependency Structural Manifest & Class-Isolation Gate** | Structured `java.util.jar.Manifest` + OSGi clause parser executing in `verify` (Failsafe IT or pure-JDK verifier against packaged `target/antlr4-runtime-${project.version}.jar`, immune to 72-byte `\r\n ` line folding) + `TestHppcApiBoundary` | `Bundle-ManifestVersion == 2`, `Bundle-SymbolicName == me.sunlan.antlr4-runtime`, `Automatic-Module-Name == org.antlr.antlr4.runtime`, `Require-Capability` has `(&(osgi.ee=JavaSE)(version=1.8))`, **`Provide-Capability` matches `me.sunlan.antlr4.runtime;version:Version="<expanded OSGi version>"` with `0` unexpanded `$`**; `Export-Package` contains **exactly** the 11 expected `org.antlr.v4.runtime*` packages (each with `uses:=`, zero `.internal`/`.impl`); every `Import-Package` clause has `resolution:=optional`, belongs to the exact approved allowlist `{org.antlr.v4.gui, javax.annotation.processing, javax.lang.model, javax.lang.model.element, javax.lang.model.type, javax.lang.model.util, javax.tools}`, and never starts with `org.antlr.v4.runtime`; forbidden headers (`Bnd-LastModified`, `Built-By`, `Build-Jdk`, `Include-Resource`, `Private-Package`, `Ignore-Package`) all absent (`Build-Jdk-Spec` remains Maven-standard via `maven-jar-plugin:3.5.1`); `NotNull`/`Nullable`/`NullUsageProcessor` present in `.jar`, `-sources.jar`, and `-javadoc.jar`; ZIP entry timestamps match `project.build.outputTimestamp` (not `1980-02-01`); `0` HPPC/ICU/fastutil entries. |
| **G2: Live Embedded OSGi Core R7/R8 Resolution Suite** | `<scope>test</scope>` `org.apache.felix:org.apache.felix.framework:7.0.5` (Java 8 compatible; zero runtime dep) executed in **`integration-test`/`verify` via `maven-failsafe-plugin:3.7.0`** (pinned in Phase 1 `PKG-8`) against the real packaged `target/antlr4-runtime-${project.version}.jar` (wire a `mvn verify` CI step alongside `.github/workflows/build-test.yml`'s `mvn test`) | Three live framework tests pass: (1) minimal system-package test — **explicitly setting `Constants.FRAMEWORK_SYSTEMPACKAGES`** to the minimal framework package set required by the harness (e.g., `org.osgi.framework`, omitting all `javax.*` compiler packages) and `Constants.FRAMEWORK_SYSTEMCAPABILITIES` (`JavaSE` `1.8`), noting `java.*` remains boot-delegated per §3.9.3–§3.9.4 (real `jlink` `java.*` absence is tested separately in Gate G4) — `antlr4-runtime` reaches `ACTIVE` and executes `IntervalSet`/`CharStreams`; (2) synthetic 4-class `antlr4-annotations` stub bundle exporting `org.antlr.v4.runtime.misc;version="4.13.2"` **without mandatory `javax.*` imports** (because real `4.13.2.24` annotations cannot resolve without `javax.*`) is installed and explicitly asserted `Bundle.RESOLVED` first -> `antlr4-runtime` is never substituted under §3.8/§3.8.1 and consumer loads `IntervalSet` with `0` `NoClassDefFoundError`; (3) foreign `org.antlr.v4.runtime;version="4.13.2"` bundle installed and resolved first -> `-noimport:=true` keeps `me.sunlan.antlr4-runtime` isolated. |
| **G3: Cross-JDK `javac` `-Werror` & AP Compliance Matrix** | OpenJDK 8, 11, 17, 21, 22 (where available), 25 (in-process & CLI `javac`) | On **JDK 8/11/17/21/22**: plain `javac -Xlint:all -Werror -cp antlr4-runtime.jar` compiles clean with `0` `RELEASE_8` warnings (exercising implicit classpath discovery of `RuleDependencyProcessor`); on **JDK 23–25**: `javac -Xlint:all -Werror -cp antlr4-runtime.jar -proc:full` (and/or `-processorpath antlr4-runtime.jar`) compiles clean with `0` `RELEASE_8` warnings (because `JDK-8321314` disables plain `-cp` AP discovery on JDK 23+); explicit `-Xlint:all -Werror -J-ea -processorpath antlr4-runtime.jar -processor org.antlr.v4.runtime.misc.NullUsageProcessor` compiles clean (passing `-Xlint:processing` because `return true` is retained) on Java 16+ `record R(@NotNull String x) {}`, constructors, generic overrides, and `-Duser.language=tr -Duser.country=TR`; `RuleDependencyProcessor` disambiguates multi-`@RuleDependency` `dependents` diagnostics cleanly. |
| **G4: JPMS `--module-path`, `TestRig` Access & `jlink` Verification** | OpenJDK 17, 21, 25 CLI `javac` / `java` / `jlink` | Modular consumer (`module-info.java` requiring `org.antlr.antlr4.runtime`) compiles and runs cleanly with `0` split-package `ResolutionException`; under Phase 4 (`PKG-10`), `jlink --add-modules org.antlr.antlr4.runtime` builds a runnable minimal custom image (`java.base` + `java.logging` + `org.antlr.antlr4.runtime`), and an automated JDK 17/25 test matrix records `TestRig` `Class.forName`/`Method.invoke` with `tool` on classpath (unnamed module), on `--module-path` with `--add-modules org.antlr.antlr4` (confirming Core Reflection succeeds under `JDK-8147051` while `canRead == false`), on `--module-path` without `--add-modules` (`ClassNotFoundException`), and against a concealed package (`IllegalAccessException`). |
| **G5: Maven Enforcer & Reproducible Builds Gate** | `maven-enforcer-plugin:3.6.2` + `extra-enforcer-rules:1.11.0` + `maven-artifact-plugin:3.7.0` | `0` `compile`/`runtime` duplicate classes across reactor; `100%` Java 8 `major 52` `compile`/`runtime` deps; Maven `>= 3.9.2`; `requirePluginVersions` active from Phase 3 (`PKG-18`); `artifact:check-buildplan` clean; cross-timezone `artifact:compare` (`TZ=UTC` vs. `TZ=America/Los_Angeles`) reports `0` byte diffs across all published artifacts. |
| **G6: Central Portal Dry-Run Bundle Gate** | Two online modes (`PublishMojo` requires online): (a) on `-SNAPSHOT` commits, `mvn clean verify deploy -Prelease -Dcentral.skipUpload=true -Dgpg.skip=true` inspects `target/central-deferred/`; (b) pre-release / CI staging verification runs in a disposable workspace copy with temporary non-SNAPSHOT version (`mvn versions:set -DnewVersion=4.13.2.25-dryrun`, never `mvn install`ed) | Mode (a) confirms `skipPublishing` excludes all 3 internal modules and attaches the expected files for the 5 published coordinates; Mode (b) confirms `target/central-staging/` and `target/central-publishing/central-bundle.zip` contain **exclusively** the 5 published coordinates partitioned strictly as: **(i) 2 POM-only coordinates** (`antlr4-master`, `antlr4-annotations`) with `.pom`, optional `.asc`, MD5/SHA-1/SHA-256/SHA-512 checksums, and **`0` `.jar`, `-sources.jar`, or `-javadoc.jar`**; **(ii) 3 JAR-producing coordinates** (`antlr4-runtime`, `antlr4` [plus `antlr4-<ver>-complete.jar` under Option 1], `antlr4-maven-plugin`) with `.pom`, `.jar`, `-sources.jar`, `-javadoc.jar`, optional `.asc`, and 4 checksums; and **`0` files** from `runtime-testsuite`, `antlr4-testgen-maven-plugin`, `antlr4-perf-testsuite`, or `antlr4-*-tests.jar`. |
| **G7: Downstream & Performance Zero-Regression Gate** | `verify-downstream-groovy` + existing `perf-testsuite` | `daniellansun/groovy-parser` (OpenJDK 8) and `apache/groovy` (OpenJDK 25) pass 100%; `0.00%` runtime or Cold Tool performance regression (packaging/AP changes touch zero parser/lexer/ATN/DFA hot paths). |

### 8.4 Behavioral, ABI & Compatibility Change Register

In compliance with repository governance (`AGENTS.md`), every intentional behavioral, packaging, or publishing change introduced by this plan is explicitly registered below:

| Change ID | Proposal | Intentional Change & Affected Cohort | Compatibility & Migration Path |
| :--- | :---: | :--- | :--- |
| `BC-1` | `PKG-3` | `me.sunlan:antlr4-annotations` changes from `<packaging>bundle</packaging>` (4-class JAR) to `<packaging>pom</packaging>` Maven `<relocation>` -> `me.sunlan:antlr4-runtime` (omitting `<version>` per Gradle `#30468`). | Maven & Gradle consumers automatically resolve to `antlr4-runtime` with zero duplicate classes or split packages. Gradle `transitive = false`, Gradle `@jar`, and raw-URL JAR downloaders resolve `0` JARs (or 404) and must switch to `antlr4-runtime`; Maven consumers declaring `antlr4-annotations` at direct `provided` scope while inheriting `antlr4-runtime` transitively should remove `antlr4-annotations` to avoid depth-1 `provided` shadowing. |
| `BC-2` | `PKG-1`, `PKG-3`, `PKG-11` | `NullUsageProcessor` is no longer auto-discovered via `META-INF/services/javax.annotation.processing.Processor` (matching `antlr4-runtime`'s existing `4.13.2.24` / `tvl:4.9.0` SPI behavior and JDK 23+ `JDK-8321314`). Existing `antlr4-annotations` `annotationProcessor` / `<annotationProcessorPaths>` users silently stop running `NullUsageProcessor` upon relocation upgrade unless configured explicitly. | Users wanting compile-time nullability validation place `antlr4-runtime` on `<annotationProcessorPaths>` / `annotationProcessor` and pass `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` (comma-listing `RuleDependencyProcessor` and any third-party processors such as Lombok/MapStruct because `-processor` disables SPI discovery; note Gradle compiles non-incrementally for non-SPI `-processor` entries until `4.14.0`). Standard runtime users gain zero surprise `-Werror` breakages. |
| `BC-3` | `PKG-4`, `PKG-5` | `NullUsageProcessor` and `RuleDependencyProcessor` return `SourceVersion.latestSupported()` instead of capping at `RELEASE_8` and short-circuit with `return false` when `roundEnv.processingOver() \|\| annotations.isEmpty()` (while **retaining `return true` on active processing rounds** so `-Xlint:processing` / `-Werror` builds never emit unclaimed-annotation warnings). | Fixes JDK 9–25 `-Werror` `RELEASE_8` warnings and avoids redundant final-round work with zero `-Xlint:processing` regression; updates `TestRuleDependencyProcessor.java:145, 246-249, 267-277, 287-289, 313, 324, 343` to pass non-empty `annotations` on active-round tests and simple method names without `()`. |
| `BC-4` | `PKG-7` | `antlr4-runtime` adds `-noimport:=true` to `Export-Package` (dropping substitutable self-imports of `org.antlr.v4.runtime*`) and adds `Provide-Capability: me.sunlan.antlr4.runtime`. | Prevents fatal OSGi §3.8/§3.8.1 cross-wiring against `org.antlr:antlr4-runtime` or legacy `antlr4-annotations`; OSGi containers can no longer substitute individual runtime sub-packages from another provider. |
| `BC-5` | `PKG-17` | `runtime-testsuite`, `antlr4-testgen-maven-plugin`, and `antlr4-perf-testsuite` are no longer published to Maven Central starting with `4.13.2.25`. | Internal build/test/benchmark harnesses only; prior versions remain immutable on Maven Central. |
| `BC-6` | `PKG-17` | Reconciles living documentation (`doc/faq/installation.md`, `doc/releasing-antlr.md`, `AGENTS.md`) with empirical Maven Central reality regarding `me.sunlan:antlr4:<version>:complete` (classified CLI artifact published alongside modular JARs, matching upstream `org.antlr:antlr4:<version>:complete`). | Zero breaking change for Maven Central consumers; clarifies CLI usage (`:complete@jar`) vs. modular library coordinates. |
| `BC-7` | `PKG-10` *(Phase 4)* | Promoting `antlr4-runtime` from an automatic module to an explicit Multi-Release named module (`META-INF/versions/9/module-info.class`) removes implicit `opens` for deep non-public reflection on JDK 9+ `--module-path`. | Public/protected APIs remain fully exported across all 11 packages; callers using `setAccessible(true)` on private runtime internals on `--module-path` must add `--add-opens`. Gated on Groovy verification. |

---

## 9. Explicit Rejections & Non-Goals Registry

The following alternatives were rigorously evaluated and explicitly **rejected**:

1. **Keeping Duplicate Classes Across `antlr4-runtime.jar` and `antlr4-annotations.jar` (Option 0):** Fails JPMS (`ResolutionException` under JLS §7.3/§7.4.3 & JEP 261), OSGi (`NoClassDefFoundError` via §3.8/§3.8.1 substitution), Maven (`banDuplicateClasses`, `duplicate-finder`, `shade`), Gradle (`DuplicatesStrategy.FAIL`, `inferModulePath`), Android D8/R8, and Central Portal `-sources.jar`/`-javadoc.jar` completeness.
2. **Moving Only `NotNull`/`Nullable` to `runtime/Java` While Keeping `NullUsageProcessor` in `antlr4-annotations` (`org.antlr.v4.runtime.misc`, Option 1b):** Fails JPMS JLS §7.4.3 (which prohibits *split packages*, regardless of whether individual class names collide!) and breaks `tvl:4.9.0` / `me.sunlan:4.13.2.24` runtime ABI superset by removing `NullUsageProcessor` from `antlr4-runtime.jar`.
3. **Renaming `NullUsageProcessor` to a New Package (`org.antlr.v4.annotations.processor`, Option 1c) on `4.13.2.x`:** Breaks existing `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` invocations and `AGENTS.md`'s `com.tunnelvisionlabs:4.9.0` runtime ABI superset contract on a patch line; only viable for a major/minor breaking release (`4.14.0`/`5.0`) if both processors are extracted together.
4. **Adding `@Deprecated` to `org.antlr.v4.runtime.misc.NotNull` (Diverging Intentionally from Upstream `NotNull.java:20`):** Upstream deprecated `NotNull` in 4.5, whereas `me.sunlan/antlr4`'s `Java.stg` emits `@NotNull` on generated Java recognizers; deprecating it would flood downstream `-Xlint:deprecation` / `-Werror` builds.
5. **Upgrading `maven-bundle-plugin` to `6.0.0`–`6.2.0` While OpenJDK 8 Is the Build Floor:** Empirically verified on Maven Central: `maven-bundle-plugin:6.2.0` pulls `biz.aQute.bnd:biz.aQute.bndlib:7.4.0` containing **Java 17 (`major 61`)** bytecode, breaking OpenJDK 8 reactor builds immediately.
6. **Adding Explicit `module-info.class` to `me.sunlan:antlr4` (`tool`), `antlr4-complete`, or Maven Plugins:** `tool`'s mandatory dependencies `org.antlr:antlr-runtime:3.5.3`, `org.antlr:ST4:4.3.4`, and `org.abego.treelayout.core:1.0.3` all lack `Automatic-Module-Name` and `module-info.class`; publishing an explicit `module-info` requiring filename-derived automatic modules triggers JLS §7.7.1 warnings and violates JEP 261 Maven Central publishing practice.
7. **Adding OSGi Bundle Metadata to `me.sunlan:antlr4` (`tool`) in Phases 1–3:** Its mandatory dependencies `ST4:4.3.4` and `antlr-runtime:3.5.3` are non-OSGi JARs on Maven Central, so `antlr4` cannot resolve out-of-the-box in standard OSGi containers; naive Bnd scanning would also emit mandatory `com.ibm.icu.*` and `javax.swing.*` imports.
8. **Declaring Capability `org.antlr:antlr4-runtime` in Gradle Module Metadata (`.module`):** Unsound due to verified binary incompatibilities between `org.antlr:4.13.2` and `me.sunlan:4.13.2.x` (`ANTLRErrorListener<Symbol>` vs. raw 4-method `ANTLRErrorListener`, non-generic `TokenFactory` with `Tuple2` vs. generic `TokenFactory<Symbol>` with `Pair`, 1-/2-arg `ParserATNSimulator`/`LexerATNSimulator` constructors vs. upstream 3-/4-arg `(ATN, DFA[], PredictionContextCache)` / `(Parser|Lexer, ATN, DFA[], PredictionContextCache)` constructors, and absence of `LexerATNConfig`); silent Gradle substitution would cause runtime `NoSuchMethodError` in unrelated libraries (Hibernate, Checkstyle, Spark).
9. **Retroactively Zero-Padding `Bundle-Version` (`4.13.2.0025`) or Encoding Fork Revision in `Export-Package` Micro (`4.13.25`) on `4.13.2.x`:** Under OSGi Core §3.2.5, `"0025" < "24"` sorts *older* than already-published `4.13.2.24`, and `4.13.25` breaks `[4.13.2,4.13.3)` consumers and outranks upstream `4.13.3`.
10. **Changing `NullUsageProcessor.process()` / `RuleDependencyProcessor.process()` to Return `false` on `4.13.2.x`:** Empirically reproduced on OpenJDK 8 and OpenJDK 25: returning `false` leaves `@NotNull`/`@Nullable`/`@RuleVersion` unclaimed, causing `javac -Xlint` (enabled in root `pom.xml:242-245`) and `-Xlint:all -Werror` builds to fail with `warning: [processing] No processor claimed any of these annotations`. JSR 269 explicitly permits `return true`.
11. **Using Blanket `*;resolution:=optional` in Bnd `<Import-Package>` or Adding Proactive Reflective `Module.addReads` to `TestRig.java`:** Blanket `*;resolution:=optional` violates OSGi Core §3.7.5 discipline and silently masks accidental future non-`java.*` dependencies from Gates G1 and G2. Proactive reflective `Module.addReads` in `TestRig.java` is provably dead code: OpenJDK 17 & 25 `jdk.internal.reflect.Reflection.verifyModuleAccess` normatively assumes readability for Core Reflection since JDK 9 GA (`JDK-8147051`) and never checks `Module.canRead`, while `addReads` neither resolves unrequired automatic modules nor exports concealed packages.
12. **Adding Any External Runtime Dependency to `antlr4-runtime`:** Strictly prohibited (`AGENTS.md`); OSGi framework testing (`org.apache.felix.framework:7.0.5`) stays `<scope>test</scope>` only, and all build plugins (`maven-bundle-plugin:5.1.9`, `central-publishing-maven-plugin:0.12.0`, `maven-enforcer-plugin:3.6.2`, `maven-artifact-plugin:3.7.0`, `moditect-maven-plugin:1.3.0.Final`) run strictly at build time on Java 8 (`major 52`).
