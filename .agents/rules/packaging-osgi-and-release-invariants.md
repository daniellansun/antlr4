---
trigger: glob
description: Single-owner runtime packaging, Maven relocation, OSGi Core R7/R8 Bnd 5.1.9 manifests, Central Portal / Enforcer / MNG-6059 POM standards, reproducible builds, and cross-platform release script invariants.
globs:
  - "pom.xml"
  - "*/pom.xml"
  - "*/*/pom.xml"
  - "release.sh"
  - "release.bat"
  - "runtime/Java/resources/META-INF/**"
  - "tool/resources/META-INF/**"
  - "runtime/Java/test/org/antlr/v4/runtime/packaging/**"
---

# Packaging, OSGi, Central Portal & Release Script Invariants

## Single-Owner Runtime, Maven Relocation & Annotation-Processor Wiring
- Keep `NotNull`, `Nullable`, and `NullUsageProcessor` owned solely by `runtime/Java` (compiled via the 2-pass self-hosted `antrun` `<javac fork="true">` + `jdk9plus-null-processor` `release="8"` + `combine.children="append"` `-processor org.antlr.v4.runtime.misc.NullUsageProcessor`, with `default-testCompile` `<proc>none</proc>`).
- Keep `runtime/JavaAnnotations` strictly `<packaging>pom</packaging>` with `<distributionManagement><relocation>` targeting `me.sunlan:antlr4-runtime`, and **omit `<version>` inside `<relocation>`** (Gradle `#30468` treats an explicit relocation version as a forced version constraint). Never re-add a Maven `<dependency>` on `antlr4-annotations`.
- Keep `runtime/Java/resources/META-INF/services/javax.annotation.processing.Processor` registering `RuleDependencyProcessor` only, and `META-INF/gradle/incremental.annotation.processors` declaring `org.antlr.v4.runtime.misc.RuleDependencyProcessor,aggregating` only—never SPI-register `NullUsageProcessor`.

## OSGi Core R7/R8, Bnd 5.1.9 & JPMS Manifests
- Pin `org.apache.felix:maven-bundle-plugin` at `5.1.9` (`6.x` pulls Java 17 `major 61` `bndlib:7.x`, breaking OpenJDK 8 builds) using `<packaging>jar</packaging>`, the `manifest` goal writing to `${project.build.directory}/osgi`, and `maven-jar-plugin` `<manifestFile>`.
- Mark all 11 exported `org.antlr.v4.runtime*` packages with explicit `;-noimport:=true` to prevent OSGi Core R7/R8 §3.8/§3.8.1 self-import substitution, keep `Import-Package` restricted to the explicit optional allowlist (`org.antlr.v4.gui`, `javax.annotation.processing`, `javax.lang.model`, `javax.lang.model.*`, `javax.tools`) followed by mandatory `*` catch-all (never blanket `*;resolution:=optional`), and emit `Provide-Capability: me.sunlan.antlr4.runtime;version:Version="$(Bundle-Version)"` using Bnd `$(...)` macro syntax (never `${...}`, which Maven POM interpolation intercepts).
- Omit `<_reproducible>true</_reproducible>` in Bnd instructions (otherwise Bnd forces the fixed `1980-02-01` epoch over `maven-jar-plugin:3.5.1`'s `project.build.outputTimestamp`), and keep `<_removeheaders>Include-Resource,Private-Package,Ignore-Package,Bnd-LastModified,Built-By,Build-Jdk</_removeheaders>`.

## Maven POM Standards, Enforcer, Central Portal & Zero-Bootstrap Reactor
- Keep root `pom.xml` self-contained (never reintroduce retired `org.sonatype.oss:oss-parent:9`), retain `MNG-6059` `child.project.url.inherit.append.path="false"` and `child.scm.*.inherit.append.path="false"` on root `<project>` and `<scm>` (prevents 404 `/runtime/antlr4-runtime` URLs in published child POMs), and keep `<release.arguments/>` explicitly declared.
- Preserve `maven-enforcer-plugin:3.6.2` + `extra-enforcer-rules:1.11.0` enforcing Maven `[3.9.2,)`, Java `[1.8,)`, `requirePluginVersions`, `compile`/`runtime`-scoped `banDuplicateClasses` (`ignoreWhenIdentical=false`) and `enforceBytecodeVersion` (`1.8`), plus `-Prelease` `requireReleaseDeps` (`onlyWhenRelease=true`).
- Keep `org.sonatype.central:central-publishing-maven-plugin:0.12.0` (`<extensions>true</extensions>`) with uppercase `<waitUntil>VALIDATED</waitUntil>` and `<checksums>ALL</checksums>` (shields against `PublishMojo`'s default-locale `toUpperCase()` bug under `tr_TR`), keep `maven-gpg-plugin` strictly inside `-Prelease`, and skip sources, Javadoc, GPG, deploy, and Central publishing on the 2 internal modules (`runtime-testsuite`, `perf-testsuite`; legacy `antlr4-testgen-maven-plugin` is retired).
- Keep `takari-lifecycle-plugin` pinned at `1.13.10` (`2.1.8` requires Java 11 `major 55`), never bind `${project.version}` reactor plugins in `tool` or `perf-testsuite` (`MNG-1911`; use forked `antrun` + `build-helper-maven-plugin`), keep `<createDependencyReducedPom>false</createDependencyReducedPom>` on all `maven-shade-plugin` executions (`tool` `:complete` and `perf-testsuite` `-Pjmh`), keep `META-INF/LICENSE.txt` non-duplicated across all 4 published JARs, and bundle `META-INF/THIRD-PARTY-LICENSES.txt` exclusively into `antlr4-complete.jar` (excluding `META-INF/*.{SF,DSA,RSA,EC}` and `module-info.class`).

## Reproducible Builds & Artifact Verification
- Under `maven-artifact-plugin:3.7.0`, `artifact:compare` compares against local `~/.m2` (or `-Dreference.repo`) and skips `-javadoc.jar` by default: pass 1 MUST run `install` (on `-SNAPSHOT`, or an isolated `-Dmaven.repo.local`), and pass 2 MUST pass `-Dbuildinfo.ignoreJavadoc=false`.
- In Java 8 ZIP DOS-timestamp tests, map `expectedInstant` through `LocalDateTime.ofInstant(expectedInstant, ZoneOffset.UTC).atZone(ZoneId.systemDefault())` with `<= 2000L` ms tolerance (DOS timestamps store 2-second granularity in local JVM time zone).

## Cross-Platform Release Scripts (`release.sh` & `release.bat`)
- **`release.sh`:** Use `#!/usr/bin/env bash` + `set -euo pipefail`, anchor CWD to the script root via `SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)" && cd "${SCRIPT_DIR}"`, fail fast when `JAVA_HOME` is set to a nonexistent JDK path (never silently fall back to `PATH`), enforce non-dry-run dirty-tree, `-SNAPSHOT` (`-Drelease.allowSnapshot=true` overrides), and already-tagged-`HEAD` (`-Drelease.allowTaggedHead=true` overrides) guards plus a `<project.build.outputTimestamp>` freshness warning without blocking `--dry-run`, always append `-Dcentral.skipUpload=true` after caller args under `--dry-run`, never pipe command output into `grep -q` under `set -o pipefail` (triggers exit-141 `SIGPIPE` races; use `case` or Bash here-strings `<<<`), expand optional arrays with Bash 3.2–5.x portable `${PASS_ARGS[@]+"${PASS_ARGS[@]}"}` (never bare `"${PASS_ARGS[@]}"`), pass `-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC -Djava.awt.headless=true` via `MAVEN_OPTS` (never bare Maven `-D` properties), and probe `locale -a` for portable Linux/macOS `LC_ALL`.
- **`release.bat`:** Use `setlocal EnableExtensions DisableDelayedExpansion` (prevents `!` mangling and `%1`/`shift` splitting of `-Dkey=value` on `=`/`,`), anchor CWD via `pushd "%~dp0"` and execute `popd` before every exit path (centralized `:done`), fail fast when `JAVA_HOME` is set to a nonexistent path, **never** read `%JAVA_BIN%`, `%ERRORLEVEL%`, `%PROJECT_VERSION%`, or `%MAVEN_OPTS%` inside parenthesized `if (...)` compound blocks (`cmd.exe` expands `%VAR%` at parse time before `set`/`call mvn` executes—flatten all such branches to top-level `goto` labels), enforce the single `--dry-run` rule (`DRY_RUN=1` governs dirty-tree/`-SNAPSHOT`/tagged-`HEAD`/`outputTimestamp` bypass AND unconditionally appends `-Dcentral.skipUpload=true` **after** `%RAW_ARGS%`; zero `-Dcentral.skipUpload` scanning), keep `set MAVEN_OPTS=%MAVEN_OPTS% ...` unquoted on a flat top-level line, detect empty/quoted args via `if [%1]==[]`, `if [%2]==[]`, and `if "%~1"==%1` (rejecting `--dry-run` combined with quoted arguments cleanly without Catch-22 advice), and strip all `--dry-run` occurrences from `RAW_ARGS` in a fixpoint loop (`%RAW_ARGS: --dry-run =  %`).
