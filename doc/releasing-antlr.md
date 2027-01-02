# Cutting an ANTLR Release

This runbook documents the release process for **`daniellansun/antlr4`** (branch `opt`, Maven group **`me.sunlan`**, **Java 8+**, Apache Maven **`>= 3.9.2`**). Published artifacts live on Maven Central under [`me.sunlan`](https://central.sonatype.com/artifact/me.sunlan/antlr4) ([repo1.maven.org/maven2/me/sunlan/](https://repo1.maven.org/maven2/me/sunlan/)).

> **Native Sonatype Central Portal publishing:** Legacy OSSRH (`oss.sonatype.org`) was shut down on 2025-06-30. Root `pom.xml` is completely self-contained (dead `org.sonatype.oss:oss-parent:9` retired) and publishes directly via `org.sonatype.central:central-publishing-maven-plugin:0.12.0` (`autoPublish=false`, `waitUntil=VALIDATED`, `checksums=ALL`).

---

## 1. Pre-Release Verification

Before bumping the version on `opt`, verify every quality gate on **OpenJDK 8** (bytecode classfile major **`52` / `0x34`**, `-Werror` enabled via `<maven.compiler.failOnWarning>true</maven.compiler.failOnWarning>`) with **Apache Maven `>= 3.9.2`** (or the bundled Maven Wrapper `./mvnw` / `mvnw.cmd` pinned to Maven **`3.9.16`**, with [`.mvn/jvm.config`](../.mvn/jvm.config) automatically setting `-Xmx1g -Djava.awt.headless=true`):

```bash
# Run full unit + Failsafe OSGi/packaging integration test suite with JaCoCo coverage (matching CI)
./mvnw verify -DENABLE_JACOCO=true   # or: mvn verify -DENABLE_JACOCO=true

# Verify release-profile packaging (-sources.jar, strict javadoc:jar failOnError=true/failOnWarnings=true, Enforcer)
./mvnw clean verify -Prelease -Dgpg.skip=true -DskipTests

# Verify reproducible builds across timezones (on -SNAPSHOT before bumping version,
# or pass -Dmaven.repo.local=/tmp/antlr4-repro-m2 to avoid mutating ~/.m2/repository)
./mvnw artifact:check-buildplan
TZ=UTC ./mvnw clean install -Prelease -Dgpg.skip=true -Dmaven.test.skip=true
TZ=America/Los_Angeles ./mvnw clean verify artifact:compare -Prelease -Dgpg.skip=true \
  -Dmaven.test.skip=true -Dbuildinfo.ignoreJavadoc=false
TZ=America/Los_Angeles ./mvnw -pl runtime/Java test-compile failsafe:integration-test failsafe:verify
```

Confirm:
* Zero test failures/errors across all reactor modules on OpenJDK 8 (`2,392` unit & Failsafe tests across `405` suites), green CI across both Linux (`ubuntu-24.04`) and Windows (`windows-2025`) on the 5-JDK matrix (`8, 11, 17, 21, 25`), green GraalVM Community 25 JVM + Native Image CLI legs (Linux & Windows), green Gate G4 consumer AP/JPMS `--module-path` (`verify-gate-g4.sh`), Gate G5 cross-timezone reproducible builds (`maven-artifact-plugin:3.7.0`), Gradle relocation, and JDK 25 build-JDK `--release 8` verification, plus 100% portable `runtime/Java` unit & Failsafe packaging/OSGi test passes (`920 / 920` across `200` suites, `0` skips, `0` `--add-opens`) across JDK 8, 11, 17, 21, and 25 (`jdk9plus-release` activates `--release 8` automatically when building directly on JDK 9+).
* Maven Enforcer (`maven-enforcer-plugin:3.6.2` + `extra-enforcer-rules:1.11.0`) passes `requireMavenVersion [3.9.2,)`, `requireJavaVersion`, `requirePluginVersions` (`banSnapshots=true`, `banMavenDefaults=true`), `reactorModuleConvergence`, `banDuplicatePomDependencyVersions`, `banDynamicVersions`, `requireUpperBoundDeps`, `bannedDependencies`, `compile`/`runtime`-scoped `banDuplicateClasses`, `compile`/`runtime`/`provided`-scoped `enforceBytecodeVersion 1.8`, and `-Prelease` `requireReleaseDeps` (`onlyWhenRelease=true`) + `requireReleaseVersion` (skipped when `release.allowSnapshot=true`; enforced on non-dry-run deploys via `-Drelease.allowSnapshot=false`).
* `TestHppcApiBoundary`, `verify-runtime-jar`, `RuntimePackagingManifestIT` (Gate G1), `RuntimeOsgiResolutionIT` (Gate G2, embedded Apache Felix `7.0.5`), and `ToolPackagingIT` (`tool` Failsafe JAR/shade/license verification) all pass:
  * `antlr4-runtime` declares `Automatic-Module-Name: org.antlr.antlr4.runtime`, `Bundle-SymbolicName: me.sunlan.antlr4-runtime`, `Provide-Capability: me.sunlan.antlr4.runtime`, `-noimport:=true` across all 11 exported runtime packages, optional-only `Import-Package` (`org.antlr.v4.gui`, `javax.*`), `META-INF/LICENSE.txt`, and `META-INF/gradle/incremental.annotation.processors`.
  * `NotNull`, `Nullable`, and `NullUsageProcessor` live solely in `antlr4-runtime` with 100% parity across `.jar`, `-sources.jar`, and `-javadoc.jar`; `antlr4-annotations` is a POM-only Maven `<relocation>` (zero duplicate classes, zero JPMS/OSGi split packages).
  * `0` `com/carrotsearch/**`, `org/antlr/v4/runtime/shaded/**`, `it/unimi/dsi/fastutil/**`, or `com/ibm/icu/**` entries in `antlr4-runtime`.
* Compiled `.class` files carry major version `52` (`0x34`, Java 8).
* Downstream compatibility tests (`daniellansun/groovy-parser` on OpenJDK 8: `10,516 / 10,516` passed, `0` failures; `apache/groovy` on OpenJDK 25: `30,210 / 30,599` passed, `389` skipped, `0` failures) pass against the locally installed SNAPSHOT artifacts.

---

## 2. Bump Version, Prepare Release Notes, and Commit

This repository stores the project version solely in its **7 Maven `pom.xml` files** (`RuntimeMetaData.VERSION` is automatically generated as a JLS §4.12.4 compile-time constant from `${project.version}` via `templating-maven-plugin`, and `Tool.VERSION` reads the JAR manifest `Implementation-Version` populated by `maven-jar-plugin`, falling back to `RuntimeMetaData.getRuntimeVersion()` when loaded outside a JAR):

1. `pom.xml` (`<version>`)
2. `runtime/Java/pom.xml` (`<parent><version>`)
3. `runtime/JavaAnnotations/pom.xml` (`<parent><version>`)
4. `tool/pom.xml` (`<parent><version>`)
5. `antlr4-maven-plugin/pom.xml` (`<parent><version>`)
6. `runtime-testsuite/pom.xml` (`<parent><version>`)
7. `perf-testsuite/pom.xml` (`<parent><version>`)

*(Legacy `antlr4-testgen-maven-plugin` was retired from the reactor in `4.13.2.25-SNAPSHOT`; prior `<= 4.13.2.24` releases remain on Maven Central.)*

Update `<version>` in the root `pom.xml` and `<parent><version>` in all 6 submodules, update `<project.build.outputTimestamp>` in root `pom.xml` to the release's ISO-8601 UTC timestamp (e.g., `2027-01-01T00:00:00Z`—`release.sh` and `release.bat` fail fast on real releases when it predates `HEAD`, unless `-Drelease.allowStaleTimestamp=true` is passed), add `doc/release-notes/<version>.md`, and synchronize version references in `README.md` and `doc/`. Leave `<antlr4.bootstrap.version>` in `runtime/Java/pom.xml` pinned to an already-published `me.sunlan:antlr4-maven-plugin` release strictly prior to `${project.version}` (matching `${project.version}` would create a Maven reactor cycle `antlr4-runtime -> antlr4-maven-plugin -> antlr4 -> antlr4-runtime`).

**Zero manual bootstrap install required:** Neither `tool` nor `perf-testsuite` binds a `${project.version}` Maven plugin (avoiding `MNG-1911`). Any freshly bumped release version builds, tests, packages, signs, and stages in **one single reactor invocation**. Commit the release preparation on `opt` before deploying:

```bash
git commit -m "release <version>"
```

---

## 3. Configure `~/.m2/settings.xml` and GPG

Ensure `~/.m2/settings.xml` (mode `0600`) has Central Publisher Portal user-token credentials for server ID `central` (override via `-Dcentral.serverId=...` if needed), plus GPG signing configuration (`maven-gpg-plugin:3.2.8` runs inside `-Prelease` during `verify` with `--pinentry-mode loopback`):

```xml
<settings>
  <servers>
    <server>
      <id>central</id>
      <username>CENTRAL_PORTAL_TOKEN_USERNAME</username>
      <password>CENTRAL_PORTAL_TOKEN_PASSWORD</password>
    </server>
  </servers>
  <profiles>
    <profile>
      <id>gpg</id>
      <activation>
        <activeByDefault>true</activeByDefault>
      </activation>
      <properties>
        <gpg.keyname>YOUR_KEY_ID</gpg.keyname>
      </properties>
    </profile>
  </profiles>
</settings>
```

Because `-Prelease` configures `maven-gpg-plugin` with `--pinentry-mode loopback`, an interactive TTY pinentry dialog is bypassed (`export GPG_TTY=$(tty)` alone is not sufficient unless your passphrase is supplied). Ensure `allow-loopback-pinentry` is enabled in `~/.gnupg/gpg-agent.conf` (reload with `gpgconf --reload gpg-agent`), and either supply `-Dgpg.passphrase=...` (or `<gpg.passphrase>` in `~/.m2/settings.xml`, mode `0600`) or pre-seed the key in `gpg-agent` via `gpg-preset-passphrase`.

---

## 4. Dry-Run & Deploy to Maven Central (`release.sh` / `release.bat`)

Run the repository release script from the root directory on **OpenJDK 8**:

* **Local dry-run (no upload, zero `~/.m2` overwrite, optional `-Dgpg.skip=true` for keyless verification):**
  ```bash
  ./release.sh --dry-run -Dgpg.skip=true -Dmaven.install.skip=true
  ```
  * Always pass `-Dmaven.install.skip=true` when dry-running a non-SNAPSHOT version (`mvn deploy` invokes `install` first, which would otherwise overwrite `~/.m2/repository/me/sunlan/*/<version>`).
  * On `-SNAPSHOT` commits, stages into `target/central-deferred/`.
  * On a non-SNAPSHOT version (testable inside a disposable workspace copy without polluting `~/.m2`), stages `target/central-staging/` and `target/central-publishing/central-bundle.zip` with MD5/SHA-1/SHA-256/SHA-512 checksums.
* **Production release upload (validates on Central Portal and pauses for maintainer sign-off):**
  * **Linux / macOS:** `./release.sh`
  * **Windows:** `release.bat`
  * To publish automatically upon validation instead of pausing for manual review, pass `-Dcentral.autoPublish=true -Dcentral.waitUntil=PUBLISHED`.
  * Both scripts anchor their working directory to the repository root, fail fast if `JAVA_HOME` points to a nonexistent JDK or non-JDK-8 runtime (unless `-Drelease.java.version.range=...` is passed), and on non-dry-run deploys enforce a clean git tree, refuse already-tagged `HEAD` commits (`-Drelease.allowTaggedHead=true` overrides), fail fast when `<project.build.outputTimestamp>` (evaluated via `mvn help:evaluate`) predates the `HEAD` commit date (`-Drelease.allowStaleTimestamp=true` overrides), and pass `-Drelease.allowSnapshot=false` before caller arguments so `-Prelease`'s `requireReleaseVersion` enforcer rule refuses `-SNAPSHOT` deploys (`-Drelease.allowSnapshot=true` overrides).

Both `release.sh` and `release.bat` execute the full reactor test suite (never passing `-Dmaven.test.skip=true`) with deterministic UTF-8 / UTC / English locale flags via `TZ=UTC`, `MAVEN_OPTS` (`-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC -Djava.awt.headless=true`), and `-Dmaven.build.cache.enabled=false` (`release.sh` additionally probes `locale -a` and exports `LC_ALL` to `C.UTF-8` / `en_US.UTF-8` / `C`):

```bash
TZ=UTC LC_ALL=C.UTF-8 \
MAVEN_OPTS="${MAVEN_OPTS:+${MAVEN_OPTS} }-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC -Djava.awt.headless=true" \
mvn clean deploy -Prelease \
  -Dmaven.build.cache.enabled=false \
  -Dantlr.testinprocess=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package=
```

* **Published Central Portal scope (5 coordinates only):**
  1. `me.sunlan:antlr4-master` (parent POM only: `.pom`, `.asc`, checksums)
  2. `me.sunlan:antlr4-annotations` (transitional POM-only `<relocation>` -> `me.sunlan:antlr4-runtime`: `.pom`, `.asc`, checksums; zero JARs)
  3. `me.sunlan:antlr4-runtime` (`.jar`, `-sources.jar`, `-javadoc.jar`, `.pom`, `.asc`, checksums)
  4. `me.sunlan:antlr4` (modular `.jar`, classified CLI `-complete.jar`, `-sources.jar`, `-javadoc.jar`, `.pom`, `.asc`, checksums; zero `-tests.jar`)
  5. `me.sunlan:antlr4-maven-plugin` (`.jar`, `-sources.jar`, `-javadoc.jar`, `.pom`, `.asc`, checksums)
* **Internal modules excluded from publishing:** `runtime-testsuite` and `antlr4-perf-testsuite` set `<maven.deploy.skip>true</maven.deploy.skip>`, `<central.skipPublishing>true</central.skipPublishing>`, `<maven.source.skip>true</maven.source.skip>`, `<maven.javadoc.skip>true</maven.javadoc.skip>`, and `<gpg.skip>true</gpg.skip>`, so internal test/benchmark harnesses are never signed or uploaded to Maven Central (legacy `antlr4-testgen-maven-plugin` was retired from the reactor in `4.13.2.25-SNAPSHOT`; prior `<= 4.13.2.24` releases remain on Maven Central).
* **Modular vs. classified `-complete.jar` distribution:** Library and build-tool consumers should depend on the modular JARs (`me.sunlan:antlr4-runtime`, `me.sunlan:antlr4`, `me.sunlan:antlr4-maven-plugin`). Matching upstream `org.antlr:antlr4:<version>:complete`, Maven Central also publishes the standalone zero-ICU CLI classified artifact `me.sunlan:antlr4:<version>:complete` (`Automatic-Module-Name: org.antlr.antlr4.complete`, bundling `META-INF/LICENSE.txt` and `META-INF/THIRD-PARTY-LICENSES.txt`, with `createDependencyReducedPom=false` so modular POM resolution is unaffected).

---

## 5. Tag & Publish GitHub Release

1. Create an annotated git tag on the release commit. The next release from `4.13.2.25-SNAPSHOT` is `4.13.2.25` (the latest published tag on this line is `4.13.2.24`). Push both `opt` and the tag:
   ```bash
   git tag -a 4.13.2.25 -m "Release 4.13.2.25"
   git push origin opt 4.13.2.25
   ```
2. Verify the published artifacts on [Maven Central (`me.sunlan:antlr4`)](https://central.sonatype.com/artifact/me.sunlan/antlr4) and [repo1.maven.org/maven2/me/sunlan/](https://repo1.maven.org/maven2/me/sunlan/).
3. Publish the corresponding GitHub Release at [`daniellansun/antlr4/releases`](https://github.com/daniellansun/antlr4/releases) using the contents of `doc/release-notes/<version>.md`.

*(For independent non-Java optimized targets such as C# or TypeScript, follow each target repository's own release process; see [targets.md](targets.md).)*
