---
name: verify-downstream-groovy
description: Verify local me.sunlan/antlr4 SNAPSHOT builds against downstream daniellansun/groovy-parser (OpenJDK 8) and apache/groovy (OpenJDK 25) via non-intrusive Gradle init scripts, regenerate parsers, aggregate JUnit XML counts, and leave both external repositories completely clean. Use when validating ANTLR 4 runtime or codegen compatibility against Groovy before release or reporting. Do NOT use for internal Maven reactor tests or microbenchmarks.
---

# Downstream Groovy Compatibility Verification

Verify `me.sunlan:antlr4`, `me.sunlan:antlr4-runtime`, and `me.sunlan:antlr4-annotations` against both downstream Groovy repositories **without editing any tracked file** in either repo.

## Prerequisites
1. Confirm the local `antlr4` POM version is a `-SNAPSHOT` (never overwrite a published release version in `~/.m2`) and install all modules locally:
   ```sh
   mvn install -DskipTests -Dgpg.skip=true
   ```
2. Verify both `/home/daniel/IdeaProjects/groovy-parser` and `/home/daniel/IdeaProjects/groovy` have clean `git status`.

## Step 1: Verify `daniellansun/groovy-parser` (OpenJDK 8)
Create a temporary Gradle init script `/tmp/use-antlr4-snapshot-gp.gradle` with a `printAntlr4Resolved` proof task and `resolutionStrategy` substituting `me.sunlan:antlr4*` to `<SNAPSHOT_VERSION>`:
```groovy
allprojects {
    repositories { mavenLocal() }
    configurations.all {
        resolutionStrategy.eachDependency { d ->
            if (d.requested.group == 'me.sunlan' && d.requested.name.startsWith('antlr4')) {
                d.useVersion '<SNAPSHOT_VERSION>'
            }
        }
    }
    afterEvaluate {
        tasks.register('printAntlr4Resolved') {
            doLast {
                ['antlr', 'compileClasspath', 'testRuntimeClasspath'].each { c ->
                    configurations.findByName(c)?.resolve()?.findAll { it.name.contains('antlr4') }
                        ?.each { println "RESOLVED[$c]: ${it.absolutePath}" }
                }
            }
        }
    }
}
```
Run on OpenJDK 8 (`--no-daemon --no-build-cache --refresh-dependencies`):
```sh
export JAVA_HOME=/home/daniel/.sdkman/candidates/java/8.514.1.1-amzn
export PATH="$JAVA_HOME/bin:$PATH"
cd /home/daniel/IdeaProjects/groovy-parser
./gradlew -I /tmp/use-antlr4-snapshot-gp.gradle --no-daemon --no-build-cache --refresh-dependencies clean printAntlr4Resolved test
rm -f /tmp/use-antlr4-snapshot-gp.gradle
```
Confirm:
- `RESOLVED[antlr]`, `RESOLVED[compileClasspath]`, and `RESOLVED[testRuntimeClasspath]` point to `<SNAPSHOT_VERSION>` in `~/.m2`.
- All `10,516` tests pass (`0` failures, `0` errors, `0` skipped) via `build/test-results/test/TEST-*.xml`.
- Record generated `Groovy*.java` LOC under `build/generated-src/antlr/main/org/apache/groovy/parser/antlr4/`.

## Step 2: Verify `apache/groovy` (OpenJDK 25, Gradle 9.x)
`apache/groovy` enforces `gradle/verification-metadata.xml` and has subprojects (`:groovy-groovysh`) declaring their own `repositories {}` block (which overrides `settings.dependencyResolutionManagement`). On minimal headless Linux hosts without `libfontconfig.so.1`, OpenJDK 25 AWT (`:groovy-console:test`) also needs `-Dsun.awt.fontconfig` pointing at the JDK 8 Noto font properties, while OpenJFX Stage/Scene tests (`:groovy-fx:test`, 10/51 tests) fail with `LogicalFont.<init>` NPE absent `libfontconfig.so.1`.

Create `/tmp/use-antlr4-snapshot-groovy.gradle`:
```groovy
beforeSettings { settings ->
    settings.dependencyResolutionManagement { repositories { mavenLocal() } }
}
allprojects {
    afterEvaluate {
        if (!repositories.isEmpty()) { repositories.mavenLocal() }
    }
    configurations.configureEach {
        resolutionStrategy.eachDependency { d ->
            if (d.requested.group == 'me.sunlan' && d.requested.name.startsWith('antlr4')) {
                d.useVersion '<SNAPSHOT_VERSION>'
            }
        }
    }
    tasks.withType(Test).configureEach {
        systemProperty 'sun.awt.fontconfig', '/home/daniel/.sdkman/candidates/java/8.514.1.1-amzn/jre/lib/fontconfig.properties'
    }
}
```
Run grammar regeneration + shaded `:jar` first (verifying resolved `4.13.2.x-SNAPSHOT` JARs and generated LOC under `build/generated/sources/antlr4/...`), then execute the full root + subprojects test suite:
```sh
export JAVA_HOME=/home/daniel/.sdkman/candidates/java/25.0.5.1.2-amzn
export PATH="$JAVA_HOME/bin:$PATH"
cd /home/daniel/IdeaProjects/groovy
./gradlew -I /tmp/use-antlr4-snapshot-groovy.gradle --no-build-cache --dependency-verification=off :generateGrammarSource --rerun-tasks :jar
./gradlew -I /tmp/use-antlr4-snapshot-groovy.gradle --no-build-cache --dependency-verification=off -Djava.awt.headless=true -x :groovy-fx:test test
./gradlew --stop || true
rm -f /tmp/use-antlr4-snapshot-groovy.gradle
```
*(If `ldconfig -p | grep fontconfig` is non-empty, omit `-x :groovy-fx:test`; otherwise document the headless `libfontconfig.so.1` limitation transparently.)*

## Step 3: Aggregate Results & Clean Up
1. Parse `build/test-results/test/TEST-*.xml` and `subprojects/*/build/test-results/test/TEST-*.xml` for exact suite, test, pass, fail, error, and skip counts (`0` failures, `0` errors required). When running `apache/groovy` with `-x :groovy-fx:test` (without `clean`), exclude `subprojects/groovy-fx/` from XML aggregation so stale `:groovy-fx` XML files from earlier runs do not produce false failure counts.
2. Confirm `git status --short` is empty in both `/home/daniel/IdeaProjects/groovy-parser` and `/home/daniel/IdeaProjects/groovy`, no `/tmp/use-antlr4-snapshot*.gradle` files remain, and `pgrep -af 'GradleDaemon|gradle-launcher|gradlew'` returns nothing before running quiet-host benchmarks (avoid bare `pgrep -af gradle`, which false-matches parent shells whose `PATH` contains `gradle`).
