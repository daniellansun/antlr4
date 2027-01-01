@echo off
setlocal EnableExtensions DisableDelayedExpansion

set "DRY_RUN=0"
set "ALLOW_NON_JDK8=0"
set "HAS_QUOTES=0"
call :scan_flags %*

if not "%DRY_RUN%"=="0" goto after_git_check
where git >nul 2>&1
if errorlevel 1 goto after_git_check
git rev-parse --is-inside-work-tree >nul 2>&1
if errorlevel 1 goto after_git_check
for /f "delims=" %%S in ('git status --porcelain') do goto dirty_tree
goto after_git_check

:dirty_tree
echo ERROR: Working tree has uncommitted changes. Commit or stash before cutting a release (or pass --dry-run). 1>&2
endlocal & exit /b 1

:after_git_check
if not "%ALLOW_NON_JDK8%"=="0" goto after_jdk8_check
set "JAVA_BIN=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
"%JAVA_BIN%" -version 2>&1 | "%SystemRoot%\System32\findstr.exe" /R /C:"version [^0-9]1\.8\." >nul
if not errorlevel 1 goto after_jdk8_check
echo ERROR: Release builds require OpenJDK 8 (or pass -Dmaven.compiler.release=8 -Drelease.java.version.range=[1.8,)). 1>&2
"%JAVA_BIN%" -version 1>&2
endlocal & exit /b 1

:after_jdk8_check
set "TZ=UTC"
set "MAVEN_OPTS_EXTRA=-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC"
if not defined MAVEN_OPTS goto set_fresh_maven_opts
set MAVEN_OPTS=%MAVEN_OPTS% %MAVEN_OPTS_EXTRA%
goto after_maven_opts

:set_fresh_maven_opts
set MAVEN_OPTS=%MAVEN_OPTS_EXTRA%

:after_maven_opts
if "%DRY_RUN%"=="0" goto run_direct
if /I "%~1"=="--dry-run" if [%2]==[] goto run_dry_only

if "%HAS_QUOTES%"=="1" goto dry_run_quotes_error

set "RAW_ARGS= %* "
:strip_dry_run
set "NEXT_ARGS=%RAW_ARGS: --dry-run =  %"
if /I "%NEXT_ARGS%"=="%RAW_ARGS%" goto run_dry_args
set "RAW_ARGS=%NEXT_ARGS%"
goto strip_dry_run

:run_dry_args
call mvn clean deploy -Prelease -Dmaven.build.cache.enabled=false -Dantlr.testinprocess=true -Djava.awt.headless=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package= -Dcentral.skipUpload=true %RAW_ARGS%
endlocal & exit /b %ERRORLEVEL%

:run_dry_only
call mvn clean deploy -Prelease -Dmaven.build.cache.enabled=false -Dantlr.testinprocess=true -Djava.awt.headless=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package= -Dcentral.skipUpload=true
endlocal & exit /b %ERRORLEVEL%

:run_direct
call mvn clean deploy -Prelease -Dmaven.build.cache.enabled=false -Dantlr.testinprocess=true -Djava.awt.headless=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package= %*
endlocal & exit /b %ERRORLEVEL%

:dry_run_quotes_error
echo ERROR: On Windows, pass -Dcentral.skipUpload=true instead of --dry-run when combining with quoted arguments. 1>&2
endlocal & exit /b 1

:scan_flags
if [%1]==[] goto :eof
if "%~1"==%1 set "HAS_QUOTES=1"
if /I "%~1"=="--dry-run" set "DRY_RUN=1"
if /I "%~1"=="-Drelease.java.version.range" set "ALLOW_NON_JDK8=1"
for /f "tokens=1 delims==" %%A in ("%~1") do if /I "%%~A"=="-Drelease.java.version.range" set "ALLOW_NON_JDK8=1"
shift
goto :scan_flags
