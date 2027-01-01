#!/usr/bin/env bash
set -euo pipefail

# End-to-end verification for the GraalVM Native Image ANTLR 4 Tool CLI.
# Works on both Linux and Windows (Git Bash / MSYS2).

IS_WINDOWS=0
if [ "${RUNNER_OS:-}" = "Windows" ]; then
  IS_WINDOWS=1
elif command -v cygpath >/dev/null 2>&1; then
  case "$(uname -s 2>/dev/null || true)" in
    MINGW*|MSYS*|CYGWIN*) IS_WINDOWS=1 ;;
  esac
fi

to_host_path() {
  if [ "${IS_WINDOWS}" -eq 1 ] && command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1"
  else
    printf '%s' "$1"
  fi
}

find_single_file() {
  local dir="$1"
  local pattern="$2"
  local found=""
  local count=0
  local candidate
  for candidate in "${dir}"/${pattern}; do
    if [ -f "${candidate}" ]; then
      found="${candidate}"
      count=$((count + 1))
    fi
  done
  if [ "${count}" -ne 1 ]; then
    echo "ERROR: Expected exactly 1 file matching ${dir}/${pattern}, found ${count}" >&2
    exit 1
  fi
  printf '%s' "${found}"
}

if [ -n "${NATIVE_BIN:-}" ]; then
  CLI_BIN="${NATIVE_BIN}"
elif [ "${IS_WINDOWS}" -eq 1 ]; then
  CLI_BIN="tool/target/antlr4.exe"
else
  CLI_BIN="tool/target/antlr4"
fi

if [ ! -x "${CLI_BIN}" ] && [ ! -f "${CLI_BIN}" ]; then
  echo "ERROR: Native CLI binary not found: ${CLI_BIN}" >&2
  exit 1
fi

COMPLETE_JAR="$(find_single_file "tool/target" "antlr4-*-complete.jar")"
RUNTIME_JAR=""
for candidate in runtime/Java/target/antlr4-runtime-*.jar; do
  case "${candidate}" in
    *-sources.jar|*-javadoc.jar|*-tests.jar) continue ;;
  esac
  if [ -f "${candidate}" ]; then
    RUNTIME_JAR="${candidate}"
    break
  fi
done
if [ -z "${RUNTIME_JAR}" ]; then
  echo "ERROR: Packaged antlr4-runtime JAR not found under runtime/Java/target/" >&2
  exit 1
fi

if [ -n "${GRAALVM_HOME:-}" ]; then
  GRAAL_PREFIX="$(to_host_path "${GRAALVM_HOME}")"
  if [ "${IS_WINDOWS}" -eq 1 ]; then
    JAVA_BIN="${GRAAL_PREFIX}/bin/java.exe"
    JAVAC_BIN="${GRAAL_PREFIX}/bin/javac.exe"
  else
    JAVA_BIN="${GRAAL_PREFIX}/bin/java"
    JAVAC_BIN="${GRAAL_PREFIX}/bin/javac"
  fi
elif [ -n "${JAVA_HOME:-}" ]; then
  JDK_PREFIX="$(to_host_path "${JAVA_HOME}")"
  if [ "${IS_WINDOWS}" -eq 1 ]; then
    JAVA_BIN="${JDK_PREFIX}/bin/java.exe"
    JAVAC_BIN="${JDK_PREFIX}/bin/javac.exe"
  else
    JAVA_BIN="${JDK_PREFIX}/bin/java"
    JAVAC_BIN="${JDK_PREFIX}/bin/javac"
  fi
else
  JAVA_BIN="java"
  JAVAC_BIN="javac"
fi

if [ "${IS_WINDOWS}" -eq 1 ]; then
  CP_SEP=";"
else
  CP_SEP=":"
fi

TMP_BASE="${RUNNER_TEMP:-/tmp}"
if [ "${IS_WINDOWS}" -eq 1 ] && command -v cygpath >/dev/null 2>&1; then
  TMP_BASE="$(cygpath -u "${TMP_BASE}")"
fi
WORK_DIR="$(mktemp -d "${TMP_BASE}/antlr4-native-verify-XXXXXX")"
trap 'rm -rf "${WORK_DIR}"' EXIT

HOST_WORK="$(to_host_path "${WORK_DIR}")"
HOST_COMPLETE_JAR="$(to_host_path "${COMPLETE_JAR}")"
HOST_RUNTIME_JAR="$(to_host_path "${RUNTIME_JAR}")"

echo "=== 1. Zero-arg usage & version check ==="
USAGE_OUT="$("${CLI_BIN}" 2>&1 || true)"
case "${USAGE_OUT}" in
  *"ANTLR Parser Generator"*"Version "*) ;;
  *)
    echo "ERROR: Unexpected zero-arg native CLI output:" >&2
    printf '%s\n' "${USAGE_OUT}" >&2
    exit 1
    ;;
esac
printf '%s\n' "${USAGE_OUT}" | sed -n '1,3p'

cat > "${WORK_DIR}/NativeSmoke.g4" <<'EOF'
grammar NativeSmoke;

prog : stmt+ EOF ;
stmt : ID<text='let'> name=ID '=' expr ';' ;
expr
    : expr op=('*' | '/') expr
    | expr op=('+' | '-') expr
    | INT
    | ID
    | '(' expr ')'
    ;

ID  : [\p{Lu}\p{Ll}_][\p{Lu}\p{Ll}0-9_]* ;
INT : [0-9]+ ;
WS  : [ \t\r\n]+ -> skip ;
EOF

GRAMMAR_HOST="${HOST_WORK}/NativeSmoke.g4"
mkdir -p "${WORK_DIR}/out-native" "${WORK_DIR}/out-jvm" "${WORK_DIR}/out-opt" "${WORK_DIR}/out-atn" "${WORK_DIR}/classes"

echo "=== 2. Standard codegen + 0-byte JVM parity ==="
"${CLI_BIN}" -Werror -visitor -listener -package org.example.smoke -Xexact-output-dir \
  -o "${HOST_WORK}/out-native" "${GRAMMAR_HOST}"
"${JAVA_BIN}" -jar "${HOST_COMPLETE_JAR}" -Werror -visitor -listener -package org.example.smoke -Xexact-output-dir \
  -o "${HOST_WORK}/out-jvm" "${GRAMMAR_HOST}"
diff -ru "${WORK_DIR}/out-jvm" "${WORK_DIR}/out-native"
echo "0-byte parity verified between JVM complete JAR and GraalVM Native Image CLI."

echo "=== 3. Compile & execute native-generated parser ==="
cat > "${WORK_DIR}/SmokeMain.java" <<'EOF'
package org.example.smoke;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

public final class SmokeMain {
    public static void main(String[] args) {
        NativeSmokeLexer lexer = new NativeSmokeLexer(CharStreams.fromString("let Alpha = 1 + 2 * 3;"));
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        NativeSmokeParser parser = new NativeSmokeParser(tokens);
        NativeSmokeParser.ProgContext tree = parser.prog();
        if (parser.getNumberOfSyntaxErrors() != 0) {
            throw new AssertionError("Unexpected syntax errors: " + parser.getNumberOfSyntaxErrors());
        }
        String lisp = tree.toStringTree(parser);
        String expected = "(prog (stmt let Alpha = (expr (expr 1) + (expr (expr 2) * (expr 3))) ;) <EOF>)";
        if (!expected.equals(lisp)) {
            throw new AssertionError("Unexpected parse tree: " + lisp);
        }
        System.out.println("Native-generated parser OK: " + lisp);
    }
}
EOF

"${JAVAC_BIN}" -Xlint:all -Xlint:-serial -Werror -proc:none \
  -cp "${HOST_RUNTIME_JAR}" \
  -d "${HOST_WORK}/classes" \
  "${HOST_WORK}/out-native/NativeSmokeLexer.java" \
  "${HOST_WORK}/out-native/NativeSmokeParser.java" \
  "${HOST_WORK}/out-native/NativeSmokeListener.java" \
  "${HOST_WORK}/out-native/NativeSmokeBaseListener.java" \
  "${HOST_WORK}/out-native/NativeSmokeVisitor.java" \
  "${HOST_WORK}/out-native/NativeSmokeBaseVisitor.java" \
  "${HOST_WORK}/SmokeMain.java"

"${JAVA_BIN}" -ea -cp "${HOST_WORK}/classes${CP_SEP}${HOST_RUNTIME_JAR}" org.example.smoke.SmokeMain

echo "=== 4. Opt-in codegen modes (-split-parser, static DFAs, CSTs, -perf-lint) ==="
"${CLI_BIN}" -Werror -split-parser -static-lexer-dfa -static-parser-dfa -flat-cst -green-cst -perf-lint \
  -package org.example.opt -Xexact-output-dir -o "${HOST_WORK}/out-opt" "${GRAMMAR_HOST}"
for expected_file in NativeSmokeLexer.java NativeSmokeParser.java NativeSmokeParserDFA.java NativeSmokeParserContexts.java; do
  if [ ! -f "${WORK_DIR}/out-opt/${expected_file}" ]; then
    echo "ERROR: Missing opt-in generated file: ${expected_file}" >&2
    exit 1
  fi
done
echo "Opt-in split-parser/static-DFA/CST/perf-lint codegen OK."

echo "=== 5. Dependency generation (-depend) ==="
DEPEND_OUT="$("${CLI_BIN}" -depend -Xexact-output-dir -o "${HOST_WORK}/out-native" "${GRAMMAR_HOST}")"
case "${DEPEND_OUT}" in
  *"NativeSmokeParser.java"*) ;;
  *)
    echo "ERROR: Unexpected -depend output:" >&2
    printf '%s\n' "${DEPEND_OUT}" >&2
    exit 1
    ;;
esac
echo "-depend OK."

echo "=== 6. ATN DOT generation (-atn, runtime-initialized DOTGenerator) ==="
"${CLI_BIN}" -Werror -atn -Xexact-output-dir -o "${HOST_WORK}/out-atn" "${GRAMMAR_HOST}"
DOT_COUNT=0
for dot_file in "${WORK_DIR}/out-atn"/*.dot; do
  if [ -f "${dot_file}" ]; then
    DOT_COUNT=$((DOT_COUNT + 1))
  fi
done
if [ "${DOT_COUNT}" -lt 1 ]; then
  echo "ERROR: Expected .dot files from -atn, found 0" >&2
  exit 1
fi
echo "-atn OK (${DOT_COUNT} DOT files generated)."

echo "=== 7. Error formatting (-message-format antlr, gnu, vs2005) ==="
cat > "${WORK_DIR}/Broken.g4" <<'EOF'
grammar Broken;
s : missingRule ;
EOF
mkdir -p "${WORK_DIR}/out-err"
for fmt in antlr gnu vs2005; do
  set +e
  ERR_OUT="$("${CLI_BIN}" -message-format "${fmt}" -Xexact-output-dir -o "${HOST_WORK}/out-err" "${HOST_WORK}/Broken.g4" 2>&1)"
  ERR_RC=$?
  set -e
  if [ "${ERR_RC}" -eq 0 ]; then
    echo "ERROR: Expected non-zero exit code for Broken.g4 (format=${fmt})" >&2
    exit 1
  fi
  case "${ERR_OUT}" in
    *"missingRule"*) ;;
    *)
      echo "ERROR: Expected missingRule diagnostic in -message-format ${fmt} output:" >&2
      printf '%s\n' "${ERR_OUT}" >&2
      exit 1
      ;;
  esac
done
echo "Error formatting OK (antlr, gnu, vs2005)."
echo "ALL GraalVM Native Image CLI checks PASSED."
