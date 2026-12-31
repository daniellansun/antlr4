# Cutting an ANTLR Release

This runbook documents the release process for **`daniellansun/antlr4`** (branch `opt`, Maven group **`me.sunlan`**, **Java 8+**). Published artifacts live on Maven Central under [`me.sunlan`](https://central.sonatype.com/artifact/me.sunlan/antlr4) ([repo1.maven.org/maven2/me/sunlan/](https://repo1.maven.org/maven2/me/sunlan/)).

> **Note on OSSRH retirement:** Legacy `oss.sonatype.org` was shut down on 2025-06-30. Root `pom.xml` deploys via `nexus-staging-maven-plugin:1.7.0` to the Central Publisher Portal OSSRH Staging API (`https://ossrh-staging-api.central.sonatype.com`) with `<autoReleaseAfterClose>true</autoReleaseAfterClose>`.

---

## 1. Pre-Release Verification

Before bumping the version on `opt`, verify every quality gate on **JDK 8** (bytecode classfile major **`52` / `0x34`**):

```bash
# Run full unit test suite with JaCoCo coverage (matching CI)
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test \
  -DENABLE_JACOCO=true \
  -Dantlr.testinprocess=true \
  -Djava.awt.headless=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package=

# Verify packaging (verify-runtime-jar) and strict Javadoc generation
mvn clean install -DskipTests -Dgpg.skip=true
# Note: production sources carry complete Javadoc (4.13.2.25-SNAPSHOT), while root pom.xml
# keeps doclint none and maven.javadoc.failOnError=false by default; pass failOnError=true here.
mvn compile javadoc:javadoc -pl runtime/JavaAnnotations,runtime/Java,tool,antlr4-maven-plugin -am -DskipTests -Dmaven.javadoc.failOnError=true
```

Confirm:
* Zero test failures/errors across all modules on OpenJDK 8 (`1,714` tests across `254` suites in `runtime/Java`, `tool`, `antlr4-maven-plugin`, and `perf-testsuite`), green CI across the 5-JDK matrix (`8, 11, 17, 21, 25`), plus 100% portable `runtime/Java` test passes (`539 / 539` tests across `118` suites, `0` skips, `0` `--add-opens`) across JDK 8, 11, 17, 21, and 25 (with `-Dmaven.compiler.release=8` when compiling directly on JDK 11+).
* `TestHppcApiBoundary` and `verify-runtime-jar` pass. The runtime JAR declares `Automatic-Module-Name: org.antlr.antlr4.runtime`, contains zero `com/carrotsearch/**`, `org/antlr/v4/runtime/shaded/**`, or `it/unimi/dsi/fastutil/**` entries, and exposes no HPPC type on a `public` or `protected` API.
* All 7 JAR-producing reactor modules (plus the local/CLI shaded `antlr4-<version>-complete.jar` with `org.antlr.antlr4.complete`) declare their expected `Automatic-Module-Name` (`org.antlr.antlr4.*`) and `Implementation-Version` manifest entries (while `-sources.jar`, `-javadoc.jar`, and `-tests.jar` omit `Automatic-Module-Name`), and `me.sunlan:antlr4-annotations` stays `<optional>true</optional>` so `--module-path` resolution with `antlr4-runtime` has zero split packages.
* Compiled `.class` files carry major version `52` (`0x34`, Java 8).
* Downstream compatibility tests (such as `daniellansun/groovy-parser` on OpenJDK 8 and `apache/groovy` on OpenJDK 25) pass against the locally installed artifacts.

---

## 2. Bump Version, Prepare Release Notes, and Commit

This repository stores the project version solely in its **8 Maven `pom.xml` files** (`RuntimeMetaData.VERSION` is automatically generated as a JLS §4.12.4 compile-time constant from `${project.version}` via `templating-maven-plugin`, and `Tool.VERSION` reads the JAR manifest `Implementation-Version` populated by `maven-jar-plugin`, falling back to `RuntimeMetaData.getRuntimeVersion()` when loaded outside a JAR):

1. `pom.xml` (`<version>`)
2. `runtime/JavaAnnotations/pom.xml` (`<parent><version>`)
3. `runtime/Java/pom.xml` (`<parent><version>`)
4. `tool/pom.xml` (`<parent><version>`)
5. `antlr4-maven-plugin/pom.xml` (`<parent><version>`)
6. `antlr4-testgen-maven-plugin/pom.xml` (`<parent><version>`)
7. `runtime-testsuite/pom.xml` (`<parent><version>`)
8. `perf-testsuite/pom.xml` (`<parent><version>`)

Update `<version>` in the root `pom.xml` and `<parent><version>` in all 7 submodules (no Java source files need manual version edits; `runtime/Java` generates `RuntimeVersion.java` from `${project.version}` during `generate-sources`, and unit tests verify `RuntimeMetaData.VERSION` carries the matching `ConstantValue` attribute with no `<clinit>`), add `doc/release-notes/<version>.md`, and synchronize version references in `README.md` and `doc/`. Leave `<antlr4.bootstrap.version>` in `runtime/Java/pom.xml` pinned to an already-published `me.sunlan:antlr4-maven-plugin` release strictly prior to `${project.version}` (matching `${project.version}` would create a Maven reactor cycle `antlr4-runtime -> antlr4-maven-plugin -> antlr4 -> antlr4-runtime`; only bump it to a previously published release once that release is live on Maven Central *and* `${project.version}` has moved to a newer version, e.g. during the next release's version bump).

**Mandatory bootstrap install:** Install the bumped version locally *before* running `release.sh` / `release.bat`, because `tool`'s `antlr4-testgen-maven-plugin` (`Antlr4TestGeneratorMojo`) runs during `generate-test-sources` even when `-Dmaven.test.skip=true` is passed and `perf-testsuite` invokes `me.sunlan:antlr4-maven-plugin:${project.version}`—so Maven must resolve both internal plugins for the new version from `~/.m2/repository`. Once verified, commit the release preparation on `opt` before deploying:

```bash
export MAVEN_OPTS="-Xmx1g"
mvn install -N -Dgpg.skip=true
mvn clean install -pl runtime-testsuite,antlr4-testgen-maven-plugin -DskipTests -Dgpg.skip=true
mvn clean install -pl runtime/JavaAnnotations,runtime/Java,tool,antlr4-maven-plugin -DskipTests -Dgpg.skip=true
mvn clean install -pl perf-testsuite -DskipTests -Dgpg.skip=true
git commit -m "release <version>"
```

---

## 3. Configure `~/.m2/settings.xml` and GPG

Ensure `~/.m2/settings.xml` (mode `0600`) has Central Publisher Portal user-token credentials for `sonatype-nexus-staging` and `sonatype-nexus-snapshots`, plus GPG signing configuration (`maven-gpg-plugin:3.2.8` runs automatically during `verify` with `--pinentry-mode loopback`):

```xml
<settings>
  <servers>
    <server>
      <id>sonatype-nexus-staging</id>
      <username>CENTRAL_PORTAL_TOKEN_USERNAME</username>
      <password>CENTRAL_PORTAL_TOKEN_PASSWORD</password>
    </server>
    <server>
      <id>sonatype-nexus-snapshots</id>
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

Because root `pom.xml` configures `maven-gpg-plugin` with `--pinentry-mode loopback`, an interactive TTY pinentry dialog is bypassed (`export GPG_TTY=$(tty)` alone is not sufficient unless your passphrase is supplied). Ensure `allow-loopback-pinentry` is enabled in `~/.gnupg/gpg-agent.conf` (reload with `gpgconf --reload gpg-agent`), and either supply `-Dgpg.passphrase=...` (or `<gpg.passphrase>` in `~/.m2/settings.xml`, mode `0600`) or pre-seed the key in `gpg-agent` via `gpg-preset-passphrase`.

---

## 4. Deploy to Maven Central (`release.sh` / `release.bat`)

Run the repository release script from the root directory on JDK 8:

* **Linux / macOS:** `./release.sh`
* **Windows:** `release.bat` (`verify-runtime-jar` is pure Ant and does not need `bash` or `grep`)

`release.bat` executes (and `release.sh` additionally exports `TZ=UTC LC_ALL=C.UTF-8` and passes `-Dfile.encoding=UTF-8 -Duser.timezone=UTC`):

```bash
mvn clean deploy -Dmaven.test.skip=true -Duser.language=en -Dmaven.build.cache.enabled=false
```

* **Reactor scope:** This deploys all **8** Maven reactor modules (`antlr4-master`, `antlr4-annotations`, `antlr4-runtime`, `antlr4`, `antlr4-maven-plugin`, `runtime-testsuite`, `antlr4-testgen-maven-plugin`, and `antlr4-perf-testsuite`), not only the 4 core Java artifacts.
* `-Dmaven.build.cache.enabled=false` guarantees freshly built, cleanly signed release artifacts.
* `-Dmaven.test.skip=true` skips test compilation and `-tests.jar` creation; standard `.jar`, `-sources.jar`, `-javadoc.jar`, and `.pom` artifacts (plus `.asc` signatures) are published.
* **Modular Maven Central distribution & local CLI shaded JAR:** Consumers should depend on the published modular JARs (`me.sunlan:antlr4-runtime`, `me.sunlan:antlr4`, `me.sunlan:antlr4-annotations`, `me.sunlan:antlr4-maven-plugin`). During `package`, `tool`'s `maven-shade-plugin` execution also assembles the standalone zero-ICU CLI shaded artifact `antlr4-<version>-complete.jar` (`Automatic-Module-Name: org.antlr.antlr4.complete`, ICU excluded) for local/CLI usage; Maven Central release documentation should always present the modular JARs as the published coordinates (the runtime `complete` classifier stays inside the legacy `sonatype-oss-release` profile and is not built by `release.sh` / `release.bat`).
* `nexus-staging-maven-plugin` automatically closes and releases the staging repository (`<autoReleaseAfterClose>true</autoReleaseAfterClose>`).
* *(Warning: avoid `mvn release:prepare` / `mvn release:perform` or activating `-Psonatype-oss-release` without first auditing that legacy profile in `pom.xml`, `tool/pom.xml`, and `runtime/Java/pom.xml`—it still references `${env.JAVA6_HOME}/lib/rt.jar`, Graphviz `dot`, a stale `org.antlr:*` `dependencySourceInclude` filter in `runtime/Java/pom.xml` [`tool/pom.xml` already uses `me.sunlan:antlr4-*`], and `<tagNameFormat>@{project.version}-opt</tagNameFormat>`.)*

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
