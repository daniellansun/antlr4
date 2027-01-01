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

if [ ! -f "${CLI_BIN}" ] || [ ! -x "${CLI_BIN}" ]; then
  echo "ERROR: Native CLI binary not found or not executable: ${CLI_BIN}" >&2
  exit 1
fi

COMPLETE_JAR="$(find_single_file "tool/target" "antlr4-*-complete.jar")"
RUNTIME_JAR=""
RUNTIME_COUNT=0
for candidate in runtime/Java/target/antlr4-runtime-*.jar; do
  case "${candidate}" in
    *-sources.jar|*-javadoc.jar|*-tests.jar) continue ;;
  esac
  if [ -f "${candidate}" ]; then
    RUNTIME_JAR="${candidate}"
    RUNTIME_COUNT=$((RUNTIME_COUNT + 1))
  fi
done
if [ "${RUNTIME_COUNT}" -ne 1 ]; then
  echo "ERROR: Expected exactly 1 packaged antlr4-runtime JAR under runtime/Java/target/, found ${RUNTIME_COUNT}" >&2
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
set +e
USAGE_OUT="$("${CLI_BIN}" 2>&1)"
USAGE_RC=$?
set -e
if [ "${USAGE_RC}" -ne 0 ]; then
  echo "ERROR: Zero-arg native CLI exited with status ${USAGE_RC}:" >&2
  printf '%s\n' "${USAGE_OUT}" >&2
  exit 1
fi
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
WS  : [ \t\r\n]+ -> channel(HIDDEN) ;
EOF

GRAMMAR_HOST="${HOST_WORK}/NativeSmoke.g4"
mkdir -p \
  "${WORK_DIR}/out-native" \
  "${WORK_DIR}/out-jvm" \
  "${WORK_DIR}/out-opt" \
  "${WORK_DIR}/out-opt-jvm" \
  "${WORK_DIR}/out-fallback-native" \
  "${WORK_DIR}/out-fallback-jvm" \
  "${WORK_DIR}/out-atn" \
  "${WORK_DIR}/classes" \
  "${WORK_DIR}/classes-opt" \
  "${WORK_DIR}/classes-fallback"

echo "=== 2. Standard codegen + 0-byte JVM parity ==="
"${CLI_BIN}" -Werror -visitor -listener -package org.example.smoke -Xexact-output-dir \
  -o "${HOST_WORK}/out-native" "${GRAMMAR_HOST}"
"${JAVA_BIN}" -jar "${HOST_COMPLETE_JAR}" -Werror -visitor -listener -package org.example.smoke -Xexact-output-dir \
  -o "${HOST_WORK}/out-jvm" "${GRAMMAR_HOST}"
diff -ru "${WORK_DIR}/out-jvm" "${WORK_DIR}/out-native"
echo "0-byte parity verified between JVM complete JAR and GraalVM Native Image CLI."

echo "=== 3. Compile & execute native-generated parser (ASCII + Unicode SMP U+10000+) ==="
cat > "${WORK_DIR}/SmokeMain.java" <<'EOF'
package org.example.smoke;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

public final class SmokeMain {
    public static void main(String[] args) {
        // U+1D400 (MATHEMATICAL BOLD CAPITAL A, Lu) + U+1D41A (MATHEMATICAL BOLD SMALL A, Ll)
        String smpId = "\uD835\uDC00\uD835\uDC1A";
        String input = "let Alpha = 1 + 2 * 3; let " + smpId + " = 4;";
        NativeSmokeLexer lexer = new NativeSmokeLexer(CharStreams.fromString(input));
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        NativeSmokeParser parser = new NativeSmokeParser(tokens);
        NativeSmokeParser.ProgContext tree = parser.prog();
        if (parser.getNumberOfSyntaxErrors() != 0) {
            throw new AssertionError("Unexpected syntax errors: " + parser.getNumberOfSyntaxErrors());
        }
        String lisp = tree.toStringTree(parser);
        String expected = "(prog (stmt let Alpha = (expr (expr 1) + (expr (expr 2) * (expr 3))) ;) "
            + "(stmt let " + smpId + " = (expr 4) ;) <EOF>)";
        if (!expected.equals(lisp)) {
            throw new AssertionError("Unexpected parse tree: " + lisp);
        }
        System.out.println("Native-generated parser OK (ASCII + SMP): " + lisp);
    }
}
EOF

"${JAVAC_BIN}" -encoding UTF-8 -Xlint:all -Xlint:-serial -Werror -proc:none \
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

echo "=== 4. Opt-in codegen modes (-split-parser, static DFAs, CSTs, -perf-lint) + parity + execution ==="
"${CLI_BIN}" -Werror -split-parser -static-lexer-dfa -static-parser-dfa -flat-cst -green-cst -perf-lint \
  -package org.example.opt -Xexact-output-dir -o "${HOST_WORK}/out-opt" "${GRAMMAR_HOST}"
"${JAVA_BIN}" -jar "${HOST_COMPLETE_JAR}" -Werror -split-parser -static-lexer-dfa -static-parser-dfa -flat-cst -green-cst -perf-lint \
  -package org.example.opt -Xexact-output-dir -o "${HOST_WORK}/out-opt-jvm" "${GRAMMAR_HOST}"
diff -ru "${WORK_DIR}/out-opt-jvm" "${WORK_DIR}/out-opt"
for expected_file in \
  NativeSmokeLexer.java \
  NativeSmokeParser.java \
  NativeSmokeParserDFA.java \
  NativeSmokeParserContexts.java \
  NativeSmokeListener.java \
  NativeSmokeBaseListener.java; do
  if [ ! -f "${WORK_DIR}/out-opt/${expected_file}" ]; then
    echo "ERROR: Missing opt-in generated file: ${expected_file}" >&2
    exit 1
  fi
done
if ! grep -q 'progFlat(' "${WORK_DIR}/out-opt/NativeSmokeParser.java"; then
  echo "ERROR: Expected progFlat( in opt-in NativeSmokeParser.java" >&2
  exit 1
fi
if ! grep -q 'progGreen(' "${WORK_DIR}/out-opt/NativeSmokeParser.java"; then
  echo "ERROR: Expected progGreen( in opt-in NativeSmokeParser.java" >&2
  exit 1
fi

cat > "${WORK_DIR}/OptSmokeMain.java" <<'EOF'
package org.example.opt;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.green.GreenCst;

public final class OptSmokeMain {
    public static void main(String[] args) {
        String smpId = "\uD835\uDC00\uD835\uDC1A";
        String input = "let Alpha = 1 + 2 * 3; let " + smpId + " = 4;";
        String expected = "(prog (stmt let Alpha = (expr (expr 1) + (expr (expr 2) * (expr 3))) ;) "
            + "(stmt let " + smpId + " = (expr 4) ;) <EOF>)";

        NativeSmokeParser stdParser = new NativeSmokeParser(
            new CommonTokenStream(new NativeSmokeLexer(CharStreams.fromString(input))));
        String stdTree = stdParser.prog().toStringTree(stdParser);
        if (stdParser.getNumberOfSyntaxErrors() != 0 || !expected.equals(stdTree)) {
            throw new AssertionError("Opt-in standard parse mismatch: " + stdTree);
        }

        NativeSmokeParser flatParser = new NativeSmokeParser(
            new CommonTokenStream(new NativeSmokeLexer(CharStreams.fromString(input))));
        FlatCst flat = flatParser.progFlat();
        if (flatParser.getNumberOfSyntaxErrors() != 0 || flat.getNodeCount() <= 0) {
            throw new AssertionError("Opt-in FlatCst failed: errors=" + flatParser.getNumberOfSyntaxErrors());
        }
        String flatTree = flat.toStringTree();
        if (!expected.equals(flatTree)) {
            throw new AssertionError("Opt-in FlatCst tree mismatch: " + flatTree);
        }

        NativeSmokeParser greenParser = new NativeSmokeParser(
            new CommonTokenStream(new NativeSmokeLexer(CharStreams.fromString(input))));
        GreenCst green = greenParser.progGreen();
        if (greenParser.getNumberOfSyntaxErrors() != 0) {
            throw new AssertionError("Opt-in GreenCst failed: errors=" + greenParser.getNumberOfSyntaxErrors());
        }
        String greenTree = green.toStringTree();
        if (!expected.equals(greenTree)) {
            throw new AssertionError("Opt-in GreenCst tree mismatch: " + greenTree);
        }
        System.out.println("Opt-in split-parser/static-DFA/FlatCst/GreenCst OK.");
    }
}
EOF

"${JAVAC_BIN}" -encoding UTF-8 -Xlint:all -Xlint:-serial -Werror -proc:none \
  -cp "${HOST_RUNTIME_JAR}" \
  -d "${HOST_WORK}/classes-opt" \
  "${HOST_WORK}/out-opt/NativeSmokeLexer.java" \
  "${HOST_WORK}/out-opt/NativeSmokeParser.java" \
  "${HOST_WORK}/out-opt/NativeSmokeParserDFA.java" \
  "${HOST_WORK}/out-opt/NativeSmokeParserContexts.java" \
  "${HOST_WORK}/out-opt/NativeSmokeListener.java" \
  "${HOST_WORK}/out-opt/NativeSmokeBaseListener.java" \
  "${HOST_WORK}/OptSmokeMain.java"

"${JAVA_BIN}" -ea -cp "${HOST_WORK}/classes-opt${CP_SEP}${HOST_RUNTIME_JAR}" org.example.opt.OptSmokeMain

echo "=== 5. Fallback paths (Antlr3GrammarParserFallback, LeftRecursiveRules.stg.bin, ST4 Java.stg.bin reflection) ==="
# 65 nested parens exceed DirectG4Parser.MAX_DEPTH (64), routing parsing through
# Antlr3GrammarParserFallback; -XdbgSTWait (without -XdbgST) sets isStGroupDebugActive()
# without launching Swing, routing LR rewrite through LeftRecursiveRules.stg.bin and
# codegen through ST4 Java.stg.bin + OutputModelWalker/reflect-config.json.
OPEN_65="((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((("
CLOSE_65=")))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))"
cat > "${WORK_DIR}/NativeFallback.g4" <<EOF
grammar NativeFallback;

prog : expr EOF | deep EOF ;
deep : ${OPEN_65}'a'${CLOSE_65} ;
expr
    : expr op=('*' | '/') expr
    | expr op=('+' | '-') expr
    | INT
    | '(' expr ')'
    ;

INT : [0-9]+ ;
WS  : [ \t\r\n]+ -> skip ;
EOF

FALLBACK_GRAMMAR_HOST="${HOST_WORK}/NativeFallback.g4"
"${CLI_BIN}" -XdbgSTWait -Werror -visitor -listener -package org.example.fallback -Xexact-output-dir \
  -o "${HOST_WORK}/out-fallback-native" "${FALLBACK_GRAMMAR_HOST}"
"${JAVA_BIN}" -jar "${HOST_COMPLETE_JAR}" -XdbgSTWait -Werror -visitor -listener -package org.example.fallback -Xexact-output-dir \
  -o "${HOST_WORK}/out-fallback-jvm" "${FALLBACK_GRAMMAR_HOST}"
diff -ru "${WORK_DIR}/out-fallback-jvm" "${WORK_DIR}/out-fallback-native"

cat > "${WORK_DIR}/FallbackMain.java" <<'EOF'
package org.example.fallback;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

public final class FallbackMain {
    public static void main(String[] args) {
        NativeFallbackParser p1 = new NativeFallbackParser(
            new CommonTokenStream(new NativeFallbackLexer(CharStreams.fromString("2 + 3 * 4"))));
        String t1 = p1.prog().toStringTree(p1);
        String exp1 = "(prog (expr (expr 2) + (expr (expr 3) * (expr 4))) <EOF>)";
        if (p1.getNumberOfSyntaxErrors() != 0 || !exp1.equals(t1)) {
            throw new AssertionError("Fallback expr parse mismatch: " + t1);
        }

        NativeFallbackParser p2 = new NativeFallbackParser(
            new CommonTokenStream(new NativeFallbackLexer(CharStreams.fromString("a"))));
        String t2 = p2.prog().toStringTree(p2);
        String exp2 = "(prog (deep a) <EOF>)";
        if (p2.getNumberOfSyntaxErrors() != 0 || !exp2.equals(t2)) {
            throw new AssertionError("Fallback deep parse mismatch: " + t2);
        }
        System.out.println("Fallback ANTLR3 parser + LeftRecursiveRules.stg.bin + ST4 Java.stg.bin OK.");
    }
}
EOF

"${JAVAC_BIN}" -encoding UTF-8 -Xlint:all -Xlint:-serial -Werror -proc:none \
  -cp "${HOST_RUNTIME_JAR}" \
  -d "${HOST_WORK}/classes-fallback" \
  "${HOST_WORK}/out-fallback-native/NativeFallbackLexer.java" \
  "${HOST_WORK}/out-fallback-native/NativeFallbackParser.java" \
  "${HOST_WORK}/out-fallback-native/NativeFallbackListener.java" \
  "${HOST_WORK}/out-fallback-native/NativeFallbackBaseListener.java" \
  "${HOST_WORK}/out-fallback-native/NativeFallbackVisitor.java" \
  "${HOST_WORK}/out-fallback-native/NativeFallbackBaseVisitor.java" \
  "${HOST_WORK}/FallbackMain.java"

"${JAVA_BIN}" -ea -cp "${HOST_WORK}/classes-fallback${CP_SEP}${HOST_RUNTIME_JAR}" org.example.fallback.FallbackMain

echo "=== 6. Dependency generation (-depend) ==="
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

echo "=== 7. ATN DOT generation (-atn, runtime-initialized DOTGenerator) ==="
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

echo "=== 8. Error formatting (-message-format antlr, gnu, vs2005) ==="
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
    *"no such message format file"*)
      echo "ERROR: Message format '${fmt}' unexpectedly fell back to default ANTLR format:" >&2
      printf '%s\n' "${ERR_OUT}" >&2
      exit 1
      ;;
  esac
  case "${ERR_OUT}" in
    *"missingRule"*) ;;
    *)
      echo "ERROR: Expected missingRule diagnostic in -message-format ${fmt} output:" >&2
      printf '%s\n' "${ERR_OUT}" >&2
      exit 1
      ;;
  esac
  case "${ERR_OUT}" in
    *"STNoSuchPropertyException"*|*"warning(22)"*)
      echo "ERROR: Unexpected template reflection error in -message-format ${fmt} output:" >&2
      printf '%s\n' "${ERR_OUT}" >&2
      exit 1
      ;;
  esac
  case "${fmt}" in
    antlr)
      case "${ERR_OUT}" in
        *"error(56): "*"Broken.g4:2:"*) ;;
        *)
          echo "ERROR: Missing antlr format marker in -message-format antlr output:" >&2
          printf '%s\n' "${ERR_OUT}" >&2
          exit 1
          ;;
      esac
      ;;
    gnu)
      case "${ERR_OUT}" in
        *"Broken.g4:2:"*"error:"*"[error 56]"*) ;;
        *)
          echo "ERROR: Missing gnu format marker ([error 56]) in -message-format gnu output:" >&2
          printf '%s\n' "${ERR_OUT}" >&2
          exit 1
          ;;
      esac
      ;;
    vs2005)
      case "${ERR_OUT}" in
        *"Broken.g4(2,"*"error 56 :"*) ;;
        *)
          echo "ERROR: Missing vs2005 format marker (Broken.g4(2,) in -message-format vs2005 output:" >&2
          printf '%s\n' "${ERR_OUT}" >&2
          exit 1
          ;;
      esac
      ;;
  esac
done
cat > "${WORK_DIR}/EmptyLexer.g4" <<'EOF'
lexer grammar EmptyLexer;
EOF
set +e
LEX_ERR_OUT="$("${CLI_BIN}" -message-format antlr -Xexact-output-dir -o "${HOST_WORK}/out-err" "${HOST_WORK}/EmptyLexer.g4" 2>&1)"
LEX_ERR_RC=$?
set -e
if [ "${LEX_ERR_RC}" -eq 0 ]; then
  echo "ERROR: Expected non-zero exit code for EmptyLexer.g4" >&2
  exit 1
fi
case "${LEX_ERR_OUT}" in
  *"STNoSuchPropertyException"*|*"warning(22)"*)
    echo "ERROR: Unexpected template reflection error on EmptyLexer.g4 diagnostic:" >&2
    printf '%s\n' "${LEX_ERR_OUT}" >&2
    exit 1
    ;;
esac
case "${LEX_ERR_OUT}" in
  *"error(99): "*"grammar 'EmptyLexer' has no rules"*) ;;
  *)
    echo "ERROR: Missing expected error(99) LexerGrammar diagnostic:" >&2
    printf '%s\n' "${LEX_ERR_OUT}" >&2
    exit 1
    ;;
esac
echo "Error formatting OK (antlr, gnu, vs2005, LexerGrammar)."
echo "ALL GraalVM Native Image CLI checks PASSED."
