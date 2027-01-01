# Code Review: `c9835d89` through `388c78f77`

**Range.** The four commits are exactly `130d4517a..388c78f77`, in ancestry order.

| Commit | Subject |
| --- | --- |
| `c9835d89` | Enforce LF line endings and binary attributes in `.gitattributes` (MB-24) |
| `34d13370` | Implement Maven build system improvements (MB-01..MB-24, MB-26..MB-28) |
| `d039695a` | Register GrammarAST subclasses, LexerGrammar, and ST4 writers in Native Image reflect-config |
| `388c78f77` | Update `graphemes.g4` to Unicode 11+ Emoji modifier properties and enforce `-Werror` |

**Tree.** `388c78f778b8545e8bf7420c325299a5008576b6`. Root POM version `4.13.2.25-SNAPSHOT`. Sources were read at this tree. The review did not run the reactor, JaCoCo, GraalVM Native Image, or `cmd.exe`.

**Diff.** 134 files, +4,448 / −2,534 against `130d4517a`. The structural review is the build, the plugin scanner, the release scripts, the Native Image metadata, and the graphemes grammar. Javadoc HTML escapes that exist so doclint can stay on are not findings.

**Verdict.** The structural bar is not met.

Deleting `antlr4-testgen-maven-plugin`, centralizing dependency and plugin versions, and replacing the Plexus inclusion scanner are the right deletions. The release policy is still two interpreters, and the batch interpreter rejects the dry-run command the Windows job is written to run. The Native Image test parses a smaller schema than `reflect-config.json`. `GrammarFileScanner` drops walk failures and then reports a successful, partial grammar set. Gate G4 is two hundred lines of bash inside the workflow, beside a script that already knows how to find one JAR.

## What holds up

These parts should stay.

`antlr4-testgen-maven-plugin` is gone, including its Mojo, site, and NetBeans file. The reactor modules are the six that still build. `runtime-testsuite` remains a source tree compiled by the `tool` antrun execution (`tool/pom.xml` 345–396), which is the MNG-1911 boundary the deleted plugin was papering over.

Root `dependencyManagement` (`pom.xml` 136–244) and `pluginManagement` (`pom.xml` 526–741) are the version owners. Module POMs inherit them. The enforcer execution bans snapshots, Maven 2 artifact ids, dynamic versions outside `me.sunlan:*`, duplicate classes, and bytecode above Java 8 (`pom.xml` 776–821). `-Prelease` keeps `requireJavaVersion` and `requireReleaseDeps` (`pom.xml` 455–461). Doclint is `html,syntax,reference` with `failOnError` and `failOnWarnings` (`pom.xml` 84–86, 635–638). `failOnWarning` is on for `javac` (`pom.xml` 82, 547). The JDK 21 and JDK 23 profiles append only the `-Xlint` categories those JDKs introduced (`pom.xml` 306–324).

`GrammarFileScanner` is a real Ant-style segment matcher, and it is the right replacement for `plexus-compiler-api`. Includes win only when excludes miss, `**` is one segment token, `?` and `*` stay inside a segment, and the result is a `TreeMap` order (`GrammarFileScanner.java` 55–92, 167–189). `Antlr4Mojo.getGrammarFiles` and `getImportFiles` are the only callers (`Antlr4Mojo.java` 611–623). The default include remains `**/*.g4` (`Antlr4Mojo.java` 640–641).

Distinct input and output encodings survive. `execute` validates `inputEncoding` and copies it onto `outputEncoding` only when output is empty (`Antlr4Mojo.java` 406–415). `Antlr4MojoArgsBuilder` no longer overwrites a configured output encoding with the input encoding (`Antlr4MojoArgsBuilder.java` 34–38).

The antrun stamps are the incremental gate, and the generators still refuse a byte-identical rewrite so a skipped write keeps the downstream timestamp. Unicode data, the three `.stg.bin` payloads, and the runtime-test generator each have their own `available` plus `uptodate` condition (`tool/pom.xml` 291–337, 354–365). Perf grammars use the same shape and now pass `-Werror` (`perf-testsuite/pom.xml` 176–221). `graphemes.g4` uses `{Emoji_Modifier_Base}` and `{Emoji_Modifier}` (`graphemes.g4` 13–14). `TestGraphemesLexer` pins a modifier sequence, a ZWJ sequence, and a clean lex of `emoji.txt`.

JaCoCo uses `jacoco.argLine` and `jacoco.it.argLine`, writes `jacoco-ut-${surefire.forkNumber}.exec` and `jacoco-it-${surefire.forkNumber}.exec`, and merges both at `verify` (`pom.xml` 91–96, 340–431). `runtime/Java` and `tool` set `forkCount` to `${surefire.forkCount}` (`runtime/Java/pom.xml` 347, `tool/pom.xml` 423). The Maven plugin stays at `forkCount` 1 (`antlr4-maven-plugin/pom.xml` 214). `BaseTest` puts `surefire.forkNumber` into the temp-directory name (`BaseTest.java` 139–148). `ToolTestSupport.AntlrLogGuard` holds one `FileChannel` lock across Surefire forks and a `ReentrantLock` inside the JVM (`ToolTestSupport.java` 71–160).

`setup-maven` is a composite action. The cache key includes the SHA-512, a bad cache is re-downloaded, and `sha512sum -c` runs before `mv` (`action.yml` 13–18, 62–83). `.gitattributes` forces LF on Java, grammars, templates, XML, JSON, and shell, and CRLF on `*.bat` / `*.cmd` (`.gitattributes` 6–29). The `changes` job fails open: an unknown diff range runs the full matrix (`build-test.yml` 59–62).

`verify-native-image.sh` is the right home for the native CLI smoke test. `TestNativeImageReflectConfig` discovering `OutputModelObject`, `GrammarAST`, `Grammar`, `Rule`, and `ANTLRMessage` subtypes from the classpath, then running a live ST4 property audit on a worker thread, is the right check (`TestNativeImageReflectConfig.java` 137–182, 207–256, 259–327). The parser under that check is finding 2.

No production Java file crossed 1,000 lines. `GrammarFileScanner` is 190. `Antlr4Mojo` is 856. `TestNativeImageReflectConfig` is 665. `build-test.yml` is 626. `verify-native-image.sh` is 497. The next gate does not land inline in the workflow, and the next reflect-config assertion does not land in the regex parser.

## 1. One release policy, one argument vector

`release.sh` and `release.bat` each implement dirty tree, tagged HEAD, SNAPSHOT refusal, timestamp freshness, the JDK 8 check, and `mvn clean deploy -Prelease`. They already disagree.

`release.sh` reads the project version and `<project.build.outputTimestamp>` with `awk` on the first matching tag (`release.sh` 27–29). Today that first `<version>` is the project version (`pom.xml` 12), so the parse is accidentally right. The Windows job next to it already asks Maven: `mvn -q -N -DforceStdout help:evaluate -Dexpression=project.version` (`build-test.yml` 385, 402, 460). The scripts should use that, or they should stop parsing the POM.

SNAPSHOT refusal and the JDK range are already enforcer rules waiting for a home. `-Prelease` runs `requireJavaVersion` on `${release.java.version.range}` and `requireReleaseDeps` (`pom.xml` 455–461). `requireReleaseVersion` is the SNAPSHOT rule. Dirty tree and `git tag --points-at HEAD` are the two checks that need git. Everything else in both scripts is a second copy of the profile.

The batch file is also a broken argv. `scan_flags` does this (`release.bat` 140–142):

```bat
if "%~1"==%1 set "HAS_QUOTES=1"
```

`%~1` strips quotes. For an unquoted token the two sides are the same string, and the `if` is true. `--dry-run` is unquoted in every invocation, so `HAS_QUOTES` is set before any later `-D` is inspected. Control then falls through (`release.bat` 104–107):

```bat
if "%DRY_RUN%"=="0" goto run_direct
if /I "%~1"=="--dry-run" if [%2]==[] goto run_dry_only
if "%HAS_QUOTES%"=="1" goto dry_run_quotes_error
```

A bare `release.bat --dry-run` still reaches `run_dry_only`, because `%2` is empty. `release.bat --dry-run -Dgpg.skip=true -Dmaven.test.skip=true -Dmaven.install.skip=true` has a second argument, takes the `HAS_QUOTES` branch, and exits 1 at `dry_run_quotes_error` (`release.bat` 131–133). That is the command the Windows job runs and treats as success (`build-test.yml` 451). The earlier step expects `release.bat --dry-run "-Dquoted=reject"` to fail (`build-test.yml` 438–442). It does fail, and it would fail the same way with the quotes removed. The step does not prove that the detector can see a quote.

Below that, dry-run arguments are recovered by replacing the substring ` --dry-run ` (`release.bat` 109–114). The deploy line is then pasted three times (`release.bat` 117, 122, 127). `release.sh` keeps one argv array and one `mvn` line, and appends `-Dcentral.skipUpload=true` after the caller’s `-D` so the last definition wins (`release.sh` 10–23, 67–68, 108–113).

Collect the non-`--dry-run` arguments in `scan_flags` the way `PASS_ARGS` does, append `-Dcentral.skipUpload=true` for a dry run, and delete `HAS_QUOTES`, `strip_dry_run`, and the quoted-argument error. Move SNAPSHOT refusal and the JDK range into `-Prelease`. Leave git dirty-tree and tagged-HEAD checks in one place. The Windows job should then run the same dry-run command the Linux job runs (`build-test.yml` 428), quotes included.

Two smaller drifts belong to the same split. The timestamp warning compares `<project.build.outputTimestamp>` (`pom.xml` 87, `2026-12-23T00:00:00Z`) with the HEAD commit date. HEAD of this range is 2027-01-01, so a real release always warns (`release.sh` 54–64). The batch file warns only when `git show -s --format=%cs` returns a date (`release.bat` 56–70). A warning that fires on every release is a warning nobody reads. Move the timestamp when a release is cut, or fail the release when it is older than HEAD. Bash also treats a missing HEAD date as today. Batch skips the check.

This review did not execute `cmd.exe`. The failure follows from the comparison on line 142 and the branch on lines 104–107.

## 2. The reflect-config test must see the flags the JSON stores

`reflect-config.json` is a flat array of registration objects. Several entries require more than public members. `FastAutoIndentWriter` sets `allDeclaredConstructors` (`reflect-config.json` 3). `GrammarParserInterpreter`, `Parser`, `Lexer`, `ParserRuleContext`, `RuleContext`, `LexerATNSimulator`, and `ParserATNSimulator` set `allDeclaredMethods` (`reflect-config.json` 49–58).

`ReflectEntry` stores three booleans (`TestNativeImageReflectConfig.java` 88–99): `allPublicConstructors`, `allPublicFields`, `allPublicMethods`. `loadReflectConfig` keeps only those keys (`TestNativeImageReflectConfig.java` 648–656). `allDeclaredConstructors` and `allDeclaredMethods` are read by the regex and discarded. `assertPublicMembers` and the coverage loops then require `allPublicFields` and `allPublicMethods` (`TestNativeImageReflectConfig.java` 195–197, 247–249, 509–513). Deleting `allDeclaredMethods` from `Parser` leaves every assertion green.

The loader is also tied to today’s file shape (`TestNativeImageReflectConfig.java` 84–86):

```java
Pattern.compile("\\{([^{}]*)\\}")
```

An entry that contains a nested `methods` array has a `{`, so the object pattern skips it or splits it. The test would still report a populated map. The live ST4 audit records classes the template walk touched. It does not record which JSON flag made the member visible.

Parse each object into a map of the booleans it actually contains. Assert `allDeclaredMethods` on the runtime types that need non-public members, and `allDeclaredConstructors` on `FastAutoIndentWriter`. Reject a nested object until the parser understands one. The classpath discovery and the worker-thread ST4 audit stay.

## 3. A grammar the scanner cannot read must fail the build

`GrammarFileScanner.scan` documents `IOException` when the walk fails unexpectedly (`GrammarFileScanner.java` 53). The visitor does this (`GrammarFileScanner.java` 82–89):

```java
public FileVisitResult visitFileFailed(Path file, IOException exc) {
    return FileVisitResult.CONTINUE;
}
public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
    return FileVisitResult.CONTINUE;
}
```

`Files.walkFileTree` reports an unreadable file, a directory that cannot be listed, and a symlink cycle (`FileSystemLoopException`, because the walk follows links at line 40) through those two methods. Returning `CONTINUE` drops the path. `Antlr4Mojo.getGrammarFiles` then returns the files that happened to be readable (`Antlr4Mojo.java` 616–623), and `execute` compiles that set. A source tree the build cannot read becomes a successful build with a missing grammar.

Throw the `IOException` from both callbacks. A cycle is a failed build, not an empty include. The segment matcher and the deterministic `TreeMap` stay.

The tests pin `/` versus `\`, `**`, `?`, and a single-segment `*.g4` (`TestGrammarFileScanner.java` 69–71). They never pin case. The matcher compares bytes (`GrammarFileScanner.java` 179–188), so `*.g4` does not select `Foo.G4` on Windows or on Linux. The Plexus `DirectoryScanner` this class replaces is case-insensitive on Windows. Add `Foo.G4` to the `*.g4` assertions so that contract is explicit. If Windows grammars named `*.G4` must still compile, fold case only for the suffix compare on that platform. A second, silent dialect is how the next include pattern drifts.

## 4. Gate G4 is a script already

`verify-native-image.sh` exists so the native CLI check is not a YAML string. Gate G4 did not get that treatment. `build-test.yml` 185–379 is one `run:` block: three copies of the “exactly one JAR” loop (203–240), a generated grammar, three annotation-processor compiles, and a JPMS `--module-path` smoke test. `verify-native-image.sh` already has `find_single_file` (24–41) and the same runtime-JAR case filter (57–71).

The workflow’s job is the matrix, the path filter, and which script runs. A 195-line bash program inside a step is the next special case that gets pasted for Gate G6. Move the block to `.github/scripts/verify-gate-g4.sh`, call `find_single_file` from the native script or from one shared snippet, and leave the step as `bash .github/scripts/verify-gate-g4.sh`. The Linux-only `if:` stays on the step (`build-test.yml` 186), which is why the classpath separator in that block can stay `:`.

The same split applies to the release dry-run steps (`build-test.yml` 397–452) once finding 1 has one argument vector. Those steps are assertions about `release.sh` and `release.bat`. They should keep calling the scripts. They should stop encoding a batch limitation as the expected result.

## 5. One byte-skip, one in-memory opt-in

Three generators grew the same early return: the file is a regular file, the length matches, and `Arrays.equals` on a full read says the bytes match.

- `UnicodeDataBinaryGenerator.main` (`UnicodeDataBinaryGenerator.java` 64–67)
- `PrecompiledSTGroupGenerator.compileOne` (`PrecompiledSTGroupGenerator.java` 115–118)
- `TestGenerator.writeFile` (`TestGenerator.java` 236–239)

The first two are both in `tool` and both run from the same antrun execution. One package-private `writeIfChanged(Path, byte[])` next to them deletes the way those three predicates drift. `TestGenerator` lives in `runtime-testsuite` and must not depend on `tool`. Its copy stays. `ContentPreservingOutputWriter` is the Mojo’s streaming writer. It is the wrong type for a `main` that already holds the `byte[]`.

The in-memory pipeline has the same shape. `Java.test.stg` opts every generated runtime test in at one method (`Java.test.stg` 23–26). Eighteen handwritten suites then repeat it: `TestCaseInsensitiveOption`, `TestCompositeGrammars`, `TestDollarParser`, `TestFullContextParsing`, `TestLeftRecursionToolIssues`, `TestLexerActions`, `TestLexerErrors`, `TestLexerExec`, `TestListeners`, `TestParseErrors`, `TestParseTreeMatcher`, `TestParseTrees`, `TestParserExec`, `TestParserProfiler`, `TestSemPredEvalLexer`, `TestSemPredEvalParser`, `TestSets`, and `TestXPath`. Each method is `return true`.

One `InMemoryToolTest extends BaseTest` that returns true, with those eighteen classes extending it, deletes the copies. `BaseTest.useInMemoryPipeline` stays false (`BaseTest.java` 167), so a suite that still needs the disk layout does not change. The activation predicate (`BaseTest.java` 169–170) stays on `BaseTest`.

## Files against the 1,000-line line

None of these crossed 1,000. The next edit extracts first.

| File | Lines | What the next edit has to respect |
| --- | ---: | --- |
| `build-test.yml` | 626 | New gates go under `.github/scripts/`. The `changes` job stays fail-open. |
| `TestNativeImageReflectConfig.java` | 665 | Classpath discovery and the ST4 worker stay. The flag map has to grow before the class does. |
| `verify-native-image.sh` | 497 | `find_single_file` is the JAR lookup. Gate G4 should call it. |
| `pom.xml` | 842 | `surefire.forkCount` is `1C` (`pom.xml` 98) and pluginManagement hardcodes `<forkCount>1</forkCount>` (`pom.xml` 577). `runtime/Java` and `tool` override. A new module inherits 1. |
| `Antlr4Mojo.java` | 856 | Encoding resolution stays in `execute`. The scanner’s `IOException` has to propagate. |
| `GrammarDependencies.java` | 844 | Unchanged structure in this range. A new dependency policy goes in a collaborator. |
