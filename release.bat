@echo off
setlocal EnableExtensions DisableDelayedExpansion

pushd "%~dp0"
if errorlevel 1 (
    echo ERROR: Failed to change directory to script root "%~dp0". 1>&2
    endlocal & exit /b 1
)

set "MVN_RC=0"
set "DRY_RUN=0"
set "ALLOW_NON_JDK8=0"
set "ALLOW_TAGGED_HEAD=0"
set "ALLOW_STALE_TIMESTAMP=0"
set "HAS_QUOTES=0"
call :scan_flags %*

set "JAVA_BIN=java"
if not defined JAVA_HOME goto check_jdk8_version
if not exist "%JAVA_HOME%\bin\java.exe" goto bad_java_home
set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
goto check_jdk8_version

:bad_java_home
echo ERROR: JAVA_HOME is set to "%JAVA_HOME%", but "%JAVA_HOME%\bin\java.exe" does not exist. 1>&2
set "MVN_RC=1"
goto done

:check_jdk8_version
if not "%ALLOW_NON_JDK8%"=="0" goto after_jdk8_check
"%JAVA_BIN%" -version 2>&1 | "%SystemRoot%\System32\findstr.exe" /R /C:"version [^0-9]1\.8\." >nul
if not errorlevel 1 goto after_jdk8_check
echo ERROR: Release builds require OpenJDK 8 (or pass -Dmaven.compiler.release=8 -Drelease.java.version.range=[1.8,)). 1>&2
"%JAVA_BIN%" -version 1>&2
set "MVN_RC=1"
goto done

:after_jdk8_check
set "TZ=UTC"
set "MAVEN_OPTS_EXTRA=-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC -Djava.awt.headless=true"
if not defined MAVEN_OPTS goto set_fresh_maven_opts
set MAVEN_OPTS=%MAVEN_OPTS% %MAVEN_OPTS_EXTRA%
goto after_maven_opts

:set_fresh_maven_opts
set MAVEN_OPTS=%MAVEN_OPTS_EXTRA%

:after_maven_opts
if not "%DRY_RUN%"=="0" goto run_dry_setup

set "HEAD_DATE="
where git >nul 2>&1
if errorlevel 1 goto check_timestamp_freshness
git rev-parse --is-inside-work-tree >nul 2>&1
if errorlevel 1 goto check_timestamp_freshness
for /f "delims=" %%S in ('git status --porcelain') do goto dirty_tree
if not "%ALLOW_TAGGED_HEAD%"=="0" goto read_head_date
for /f "delims=" %%T in ('git tag --points-at HEAD 2^>nul') do goto tagged_head

:read_head_date
for /f "delims=" %%D in ('git show -s "--format=%%cs" HEAD 2^>nul') do set "HEAD_DATE=%%D"
goto check_timestamp_freshness

:dirty_tree
echo ERROR: Working tree has uncommitted changes. Commit or stash before cutting a release (or pass --dry-run). 1>&2
set "MVN_RC=1"
goto done

:tagged_head
echo ERROR: HEAD is already tagged. Refusing duplicate release deploy (pass --dry-run or -Drelease.allowTaggedHead=true to override). 1>&2
set "MVN_RC=1"
goto done

:check_timestamp_freshness
if not "%ALLOW_STALE_TIMESTAMP%"=="0" goto run_direct
if not defined HEAD_DATE goto run_direct
if not exist "pom.xml" goto run_direct
set "OUTPUT_TIMESTAMP="
for /f "delims=" %%T in ('mvn -q -N -DforceStdout help:evaluate "-Dexpression=project.build.outputTimestamp" 2^>nul') do set "OUTPUT_TIMESTAMP=%%T"
if not defined OUTPUT_TIMESTAMP goto run_direct
set "TS_DATE=%OUTPUT_TIMESTAMP:~0,10%"
if not "%TS_DATE:~4,1%"=="-" goto run_direct
if not "%TS_DATE:~7,1%"=="-" goto run_direct
if "%TS_DATE%" LSS "%HEAD_DATE%" goto stale_timestamp_error
goto run_direct

:stale_timestamp_error
echo ERROR: pom.xml ^<project.build.outputTimestamp^> (%OUTPUT_TIMESTAMP%) predates HEAD commit date (%HEAD_DATE%). Update it before cutting a release (pass --dry-run or -Drelease.allowStaleTimestamp=true to override). 1>&2
set "MVN_RC=1"
goto done

:run_direct
rem Enforce -Prelease RequireReleaseVersion before caller args so -Drelease.allowSnapshot=true overrides.
call :run_mvn -Drelease.allowSnapshot=false %*
goto done

:run_dry_setup
set "RAW_ARGS="
if /I "%~1"=="--dry-run" if [%2]==[] goto run_dry
if "%HAS_QUOTES%"=="1" goto dry_run_quotes_error

set "RAW_ARGS= %* "
:strip_dry_run
set "NEXT_ARGS=%RAW_ARGS: --dry-run =  %"
if /I "%NEXT_ARGS%"=="%RAW_ARGS%" goto run_dry
set "RAW_ARGS=%NEXT_ARGS%"
goto strip_dry_run

:run_dry
rem Single --dry-run rule: always append after caller args so Maven's last -D wins.
call :run_mvn %RAW_ARGS% -Dcentral.skipUpload=true
goto done

:dry_run_quotes_error
echo ERROR: On Windows, release.bat --dry-run cannot be combined with quoted arguments. Remove unnecessary quotes around -D properties, or invoke mvn directly on a clean worktree with -Dcentral.skipUpload=true. 1>&2
set "MVN_RC=1"
goto done

:run_mvn
call mvn clean deploy -Prelease -Dmaven.build.cache.enabled=false -Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package= %*
set "MVN_RC=%ERRORLEVEL%"
goto :eof

:done
popd
endlocal & exit /b %MVN_RC%

:scan_flags
if [%1]==[] goto :eof
if "%~1"==%1 set "HAS_QUOTES=1"
if /I "%~1"=="--dry-run" set "DRY_RUN=1"
if /I "%~1"=="-Drelease.java.version.range" set "ALLOW_NON_JDK8=1"
for /f "tokens=1 delims==" %%A in ("%~1") do if /I "%%~A"=="-Drelease.java.version.range" set "ALLOW_NON_JDK8=1"
if /I "%~1"=="-Drelease.allowTaggedHead" if /I "%~2"=="true" set "ALLOW_TAGGED_HEAD=1"
for /f "tokens=1,2 delims==" %%A in ("%~1") do if /I "%%~A"=="-Drelease.allowTaggedHead" if /I "%%~B"=="true" set "ALLOW_TAGGED_HEAD=1"
if /I "%~1"=="-Drelease.allowStaleTimestamp" if /I "%~2"=="true" set "ALLOW_STALE_TIMESTAMP=1"
for /f "tokens=1,2 delims==" %%A in ("%~1") do if /I "%%~A"=="-Drelease.allowStaleTimestamp" if /I "%%~B"=="true" set "ALLOW_STALE_TIMESTAMP=1"
shift
goto :scan_flags
