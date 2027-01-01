---
name: verify-packaging-and-release
description: Execute end-to-end packaging, OSGi Core R7/R8, JSR 269, JPMS, Maven Enforcer, MNG-6059 effective-POM, Gradle relocation, Reproducible Builds, and Central Portal dry-run verification (Gates G1–G6). Use after editing POMs, OSGi/JPMS manifests, annotation processors, shade filters, or release scripts, or before cutting a release. Do NOT use for runtime performance campaigns (use cross-jdk-perf-verification), downstream Groovy repo tests (use verify-downstream-groovy), or HotSpot C2/JOL micro-audits (use hotspot-jol-bytecode-audit).
---

# Packaging, OSGi, JPMS & Release Standards Verification (Gates G1–G6)

Run this workflow to validate that all published artifacts, POM metadata, OSGi/JPMS descriptors, JSR 269 processors, Gradle relocations, reproducible builds, and Central Portal staging bundles meet release standards with zero warnings and zero `~/.m2` pollution.

## Step 1: Authoritative JDK 8 Verification & Zero-Warning Local Install Audit (Gates G1 & G2)
1. Confirm OpenJDK 8 and Apache Maven `>= 3.9.2` are active, and confirm root `pom.xml` `<version>` is a `-SNAPSHOT` before running any local `install` (never overwrite an already-published version in `~/.m2`).
2. Run the full reactor verification including Enforcer, Surefire unit tests, `runtime/Java` Failsafe OSGi/packaging ITs (`RuntimePackagingManifestIT`, `RuntimeOsgiResolutionIT`), and `tool` Failsafe packaging IT (`ToolPackagingIT`):
   ```sh
   ./mvnw clean verify -DENABLE_JACOCO=true
   ```
3. Audit Maven build logs across dependency analysis (`./mvnw -B dependency:analyze-only`), default local install (`./mvnw install -DskipTests -DskipITs`), release packaging (`./mvnw verify -Prelease -Dgpg.skip=true -Dmaven.test.skip=true`), and JMH packaging (`./mvnw -pl perf-testsuite package -Pjmh -Dmaven.test.skip=true`) for:
   - `0` `[WARNING]` lines originating from project POMs, Enforcer, Bnd, Surefire, shade, or Javadoc.
   - `0` used-undeclared / unused-declared warnings in `dependency:analyze-only`, `0` unclosed `{@code`/`{@link` leaks in generated `*-javadoc.jar` `index-all.html` files, and `0` `Tool`/`ST4`/`treelayout` classes in `perf-testsuite/target/benchmarks.jar`.
   - `0` untracked `dependency-reduced-pom.xml` files in `git status`.
   - `0` leftover temp directories leaked into `/tmp` by tests or Felix ITs.

## Step 2: ABI, Classfile, Duplicate-Class, License & `MNG-6059` Effective-POM Audit (Gate G3)
1. **Bytecode & ABI:** Verify `100%` classfile major `52` across all published JARs (`antlr4-runtime`, `antlr4`, `antlr4-complete`, `antlr4-maven-plugin`), `0` missing `public`/`protected` types or members vs. the prior baseline JAR, `0` HPPC/ICU4J/shaded classes in `antlr4-runtime`, and `0` duplicate `.class` entries across `antlr4-runtime` and `antlr4`.
2. **JPMS & OSGi Manifests:** Confirm exact `Automatic-Module-Name` headers across all published JARs, `-noimport:=true` on all 11 exported runtime packages (no self-import of `org.antlr.v4.runtime*`), explicit optional allowlist on `Import-Package`, and `Provide-Capability: me.sunlan.antlr4.runtime;version:Version="..."`.
3. **Licenses & Shade Hygiene:** Confirm non-duplicated `META-INF/LICENSE.txt` across all 4 published JARs, `META-INF/THIRD-PARTY-LICENSES.txt` present exclusively in `antlr4-complete.jar`, and `0` `META-INF/*.{SF,DSA,RSA,EC}` or `module-info.class` entries in `antlr4-complete.jar`.
4. **Effective POM (`MNG-6059` & Relocation):** Inspect `mvn help:effective-pom` on all published modules to confirm child `<url>` and `<scm>` URLs do not append module subpaths (no 404 `/runtime/antlr4-runtime`), confirm `antlr4-annotations` is `<packaging>pom</packaging>` with `<relocation>` omitting `<version>`, and confirm internal modules (`runtime-testsuite`, `perf-testsuite`) skip sources, Javadoc, GPG, deploy, and Central publishing.

## Step 3: Cross-JDK `javac -Werror` AP & JPMS `--module-path` Portability (Gate G4)
Across all installed JDKs (`8`, `11`, `17`, `21`, `25`):
1. Run portable `runtime/Java` unit & packaging ITs with `-Djvm=<jdk>/bin/java` (`0` `--add-opens`, `0` failures/errors/skips).
2. Execute `MATRIX_JAVA=<ver> TEST_JAVA_HOME=<jdk> bash .github/scripts/verify-gate-g4.sh` (which compiles synthetic valid, invalid-rule, and unresolved `ErrorType` `@RuleDependency` consumers with `-Xlint:all -Werror` and `-proc:full` on JDK 21+, and on JDK 11+ compiles and runs a named JPMS `module-info.java` with both `antlr4-runtime.jar` and `antlr4.jar` on `--module-path`).

## Step 4: Reproducible Builds Across Time Zones (Gate G5)
Using a `-SNAPSHOT` version (or `-Dmaven.repo.local=<scratch>/m2`):
```sh
mvn artifact:check-buildplan
TZ=UTC mvn clean install -Prelease -Dgpg.skip=true -Dmaven.test.skip=true
TZ=America/Los_Angeles mvn clean verify artifact:compare -Prelease -Dgpg.skip=true \
  -Dmaven.test.skip=true -Dbuildinfo.ignoreJavadoc=false
TZ=America/Los_Angeles mvn -pl runtime/Java test-compile failsafe:integration-test failsafe:verify
```
Verify `artifact:compare` reports `0` differences across every published JAR, `-sources.jar`, `-javadoc.jar`, `-complete.jar`, and `.pom`, and `RuntimePackagingManifestIT` passes under `TZ=America/Los_Angeles`.

## Step 5: Live Gradle Relocation Smoke Test
In a disposable scratch directory `<scratch>/gradle-reloc/`, run Gradle resolving `me.sunlan:antlr4-annotations:<SNAPSHOT_VERSION>` from `mavenLocal()` (asserting `runtimeClasspath` resolves to `antlr4-runtime-<SNAPSHOT_VERSION>.jar` without requiring an `antlr4-annotations` JAR and compiles a consumer referencing `@NotNull` and `@Nullable` cleanly).

## Step 6: Disposable Non-SNAPSHOT Zero-Bootstrap Release Dry-Run & Script Audit (Gate G6)
1. Validate `bash -n release.sh .github/scripts/*.sh`, verify `release.sh` negative guards (nonexistent/non-JDK-8 `JAVA_HOME`, stale `outputTimestamp`, `RequireReleaseVersion` SNAPSHOT refusal on real deploy), and inspect `release.bat` for CRLF + `DisableDelayedExpansion` safety (single `:run_mvn`, zero `%VAR%` reads of mutated variables inside parenthesized `if (...)` blocks).
2. Copy the repository into `<scratch>/repo` using **root-anchored** `rsync` exclusions (never bare `--exclude='target'`, which deletes the Java package `tool/src/org/antlr/v4/codegen/target/`):
   ```sh
   rsync -a --exclude='/.git' --exclude='/target' --exclude='/*/target' --exclude='/*/*/target' ./ <scratch>/repo/
   ```
3. Inside `<scratch>/repo`, bump all reactor POMs to a disposable non-SNAPSHOT version `<TEST_RELEASE_VER>` via `mvn versions:set -DnewVersion=<TEST_RELEASE_VER> -DgenerateBackupPoms=false` (never touching the real workspace), and execute a zero-bootstrap dry-run without polluting `~/.m2`:
   ```sh
   ./release.sh --dry-run -Dgpg.skip=true -Dmaven.test.skip=true -Dmaven.install.skip=true
   ```
4. Inspect `target/central-staging/` and `target/central-publishing/central-bundle.zip` to confirm:
   - Exact expected count of published modules (`5`), artifacts (`15` primaries / `75` files with `.md5`/`.sha1`/`.sha256`/`.sha512` checksums), and zero internal-module or retired `antlr4-testgen-maven-plugin` files.
   - `${HOME}/.m2/repository/me/sunlan/*/<TEST_RELEASE_VER>` does **not** exist (`0` `~/.m2` pollution).

## Step 7: Cleanup & Success Criteria
Remove `<scratch>` and confirm all criteria passed:
- `0` unit/IT failures across JDK 8 and installed JDK 11/17/21/25 legs (`0` `--add-opens`).
- `0` project build warnings across default, `-Prelease`, and `-Pjmh` builds.
- `0` ABI regressions, `0` duplicate classes, `0` `MNG-6059` broken URLs, and valid OSGi Felix resolution.
- `0` `artifact:compare` diffs across `UTC` vs. `America/Los_Angeles` with `-Dbuildinfo.ignoreJavadoc=false`.
- Live Gradle relocation passes, zero-bootstrap non-SNAPSHOT `--dry-run` produces a complete `central-bundle.zip` with `0` `~/.m2` pollution, and `git status` in the real workspace is completely clean.
