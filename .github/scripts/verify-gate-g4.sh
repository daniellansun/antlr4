#!/usr/bin/env bash
set -euo pipefail

# Gate G4 verification: consumer @RuleDependency annotation-processor SPI discovery
# (valid, unknown rule, unresolved ErrorType) and JDK 11+ JPMS --module-path smoke check.
# Intended for Linux runners (classpath/module-path separator is ':').

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib-artifacts.sh
source "${SCRIPT_DIR}/lib-artifacts.sh"

MATRIX_JAVA="${MATRIX_JAVA:-8}"
if [ "${MATRIX_JAVA}" = "8" ]; then
  if [ -n "${JAVA_HOME:-}" ]; then
    TARGET_JAVA="${JAVA_HOME}/bin/java"
    TARGET_JAVAC="${JAVA_HOME}/bin/javac"
  else
    TARGET_JAVA="java"
    TARGET_JAVAC="javac"
  fi
else
  if [ -z "${TEST_JAVA_HOME:-}" ]; then
    echo "ERROR: TEST_JAVA_HOME must be set when MATRIX_JAVA=${MATRIX_JAVA}" >&2
    exit 1
  fi
  TARGET_JAVA="${TEST_JAVA_HOME}/bin/java"
  TARGET_JAVAC="${TEST_JAVA_HOME}/bin/javac"
fi

RUNTIME_JAR="$(find_runtime_jar)"
TOOL_JAR="$(find_tool_jar)"
COMPLETE_JAR="$(find_complete_jar)"

WORK_DIR="$(mktemp -d "${RUNNER_TEMP:-/tmp}/antlr4-gate-g4-XXXXXX")"
trap 'rm -rf "${WORK_DIR}"' EXIT
mkdir -p "${WORK_DIR}/gen" "${WORK_DIR}/rec" "${WORK_DIR}/ap-valid" "${WORK_DIR}/ap-bad" "${WORK_DIR}/ap-err"

cat > "${WORK_DIR}/G4Smoke.g4" <<'EOF'
grammar G4Smoke;
prog : ID EOF ;
ID : [a-z]+ ;
EOF
"${TARGET_JAVA}" -jar "${COMPLETE_JAR}" -no-listener -package g4smoke -Xexact-output-dir \
  -o "${WORK_DIR}/gen" "${WORK_DIR}/G4Smoke.g4"
"${TARGET_JAVAC}" -encoding UTF-8 -proc:none -cp "${RUNTIME_JAR}" -d "${WORK_DIR}/rec" \
  "${WORK_DIR}/gen/G4SmokeLexer.java" "${WORK_DIR}/gen/G4SmokeParser.java"

AP_PROC_ARGS=()
JAVAC_HELP="$("${TARGET_JAVAC}" --help 2>&1 || true)"
case "${JAVAC_HELP}" in
  *"-proc:{none,only,full}"*) AP_PROC_ARGS=("-proc:full") ;;
esac

# 1. Valid @RuleDependency consumer compiled with -Xlint:all -Werror (SPI AP discovery)
cat > "${WORK_DIR}/ValidConsumer.java" <<'EOF'
package g4smoke;
import org.antlr.v4.runtime.Dependents;
import org.antlr.v4.runtime.RuleDependency;
public final class ValidConsumer {
    @RuleDependency(recognizer = G4SmokeParser.class, rule = G4SmokeParser.RULE_prog, version = 0,
        dependents = { Dependents.SELF, Dependents.PARENTS })
    public int ok;
}
EOF
VALID_OUT="$("${TARGET_JAVAC}" -encoding UTF-8 -Xlint:all -Werror \
  ${AP_PROC_ARGS[@]+"${AP_PROC_ARGS[@]}"} \
  -cp "${RUNTIME_JAR}:${WORK_DIR}/rec" -d "${WORK_DIR}/ap-valid" \
  "${WORK_DIR}/ValidConsumer.java" 2>&1)"
case "${VALID_OUT}" in
  *"Validating 1 dependencies on rules in g4smoke.G4SmokeParser"*) ;;
  *)
    echo "ERROR: Expected RuleDependencyProcessor NOTE diagnostic:" >&2
    printf '%s\n' "${VALID_OUT}" >&2
    exit 1
    ;;
esac

# 2. Broken @RuleDependency (unknown rule index) must emit exact processor error
cat > "${WORK_DIR}/BadRuleConsumer.java" <<'EOF'
package g4smoke;
import org.antlr.v4.runtime.RuleDependency;
public final class BadRuleConsumer {
    @RuleDependency(recognizer = G4SmokeParser.class, rule = 99, version = 0)
    public int bad;
}
EOF
set +e
BAD_OUT="$("${TARGET_JAVAC}" -encoding UTF-8 -Xlint:all -Werror \
  ${AP_PROC_ARGS[@]+"${AP_PROC_ARGS[@]}"} \
  -cp "${RUNTIME_JAR}:${WORK_DIR}/rec" -d "${WORK_DIR}/ap-bad" \
  "${WORK_DIR}/BadRuleConsumer.java" 2>&1)"
BAD_RC=$?
set -e
if [ "${BAD_RC}" -eq 0 ]; then
  echo "ERROR: Expected compilation failure for unknown rule index 99" >&2
  exit 1
fi
case "${BAD_OUT}" in
  *"Rule dependency on unknown rule 99@0"*) ;;
  *)
    echo "ERROR: Missing expected RuleDependencyProcessor error:" >&2
    printf '%s\n' "${BAD_OUT}" >&2
    exit 1
    ;;
esac

# 3. Unresolved recognizer ErrorType must fail cleanly with zero processor crash
cat > "${WORK_DIR}/UnresolvedConsumer.java" <<'EOF'
package g4smoke;
import org.antlr.v4.runtime.RuleDependency;
public final class UnresolvedConsumer {
    @RuleDependency(recognizer = MissingRecognizer.class, rule = 0, version = 0)
    public int broken;
}
EOF
set +e
ERR_OUT="$("${TARGET_JAVAC}" -encoding UTF-8 \
  ${AP_PROC_ARGS[@]+"${AP_PROC_ARGS[@]}"} \
  -cp "${RUNTIME_JAR}:${WORK_DIR}/rec" -d "${WORK_DIR}/ap-err" \
  "${WORK_DIR}/UnresolvedConsumer.java" 2>&1)"
ERR_RC=$?
set -e
if [ "${ERR_RC}" -eq 0 ]; then
  echo "ERROR: Expected compilation failure for unresolved MissingRecognizer" >&2
  exit 1
fi
case "${ERR_OUT}" in
  *"NullPointerException"*|*"ClassCastException"*|*"Annotation processing got disabled"*)
    echo "ERROR: RuleDependencyProcessor crashed on unresolved ErrorType:" >&2
    printf '%s\n' "${ERR_OUT}" >&2
    exit 1
    ;;
esac
echo "Gate G4 consumer AP check PASSED on JDK ${MATRIX_JAVA}."

# 4. JPMS --module-path smoke check on JDK 11+
if [ "${MATRIX_JAVA}" != "8" ]; then
  mkdir -p "${WORK_DIR}/jpms/smoke" "${WORK_DIR}/mods"
  cat > "${WORK_DIR}/jpms/module-info.java" <<'EOF'
module antlr4.jpms.smoke {
    requires org.antlr.antlr4.runtime;
}
EOF
  cat > "${WORK_DIR}/jpms/smoke/JpmsSmoke.java" <<'EOF'
package smoke;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.RuntimeMetaData;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
public final class JpmsSmoke {
    @Nullable
    private static String echo(@NotNull String value) { return value; }
    public static void main(String[] args) {
        String text = echo(CharStreams.fromString("jpms:" + RuntimeMetaData.VERSION).toString());
        if (text == null || !text.startsWith("jpms:")) {
            throw new AssertionError("Unexpected JPMS smoke output: " + text);
        }
        System.out.println("JPMS module-path OK: " + text);
    }
}
EOF
  "${TARGET_JAVAC}" -encoding UTF-8 -proc:none \
    --module-path "${RUNTIME_JAR}:${TOOL_JAR}" \
    -d "${WORK_DIR}/mods" \
    "${WORK_DIR}/jpms/module-info.java" \
    "${WORK_DIR}/jpms/smoke/JpmsSmoke.java"
  "${TARGET_JAVA}" -ea \
    --module-path "${WORK_DIR}/mods:${RUNTIME_JAR}:${TOOL_JAR}" \
    --module antlr4.jpms.smoke/smoke.JpmsSmoke
fi
