#!/usr/bin/env bash
# scripts/check.sh 的编排自测（临时目录夹具 + 假 gradlew，不跑真实检查）。
set -uo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
ENTRY=$HERE/check.sh
[ -f "$ENTRY" ] || { echo "check_test: 找不到 scripts/check.sh" >&2; exit 2; }
TMP=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-check-test.XXXXXX") || exit 2
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0; SCEN=''; OUT=''; RC=0
PASS_LINE='^check: PASS \(check-selftest,ui-guards,architecture-guard,architecture_guard_test,device_test_results_guard_test,git_hooks_test,lint_gate_test,release_test,revoke_background_location_for_device_tests_test,gradle-tests,lint-gate\)$'
check() { local d=$1; shift; if "$@"; then PASS=$((PASS+1)); echo "ok   - $d"; else FAILED=$((FAILED+1)); echo "FAIL - $d"; fi; }

fake_script() {
  local f=$SCEN/scripts/$1
  printf '#!/usr/bin/env bash\necho "%s" >> "$(dirname -- "$0")/../record"\nexit %s\n' "$1" "${2:-0}" > "$f"
  chmod +x "$f"
}

cat > "$TMP/fake-gradlew" <<'GW'
#!/usr/bin/env bash
ROOT=$(dirname -- "$(readlink -f -- "$0")")
echo "gradlew $*" >> "$ROOT/record"
for a in "$@"; do
  case "$a" in
    :sharednew:testAndroidHostTest|:app:testDebugUnitTest)
      sfx=''; [ "$a" = :app:testDebugUnitTest ] && [ -f "$ROOT/stale-app" ] && sfx=' UP-TO-DATE'
      echo "> Task :${a#:}$sfx"
      d="$ROOT/$([[ $a == :sharednew:* ]] && echo sharednew/build/test-results/testAndroidHostTest || echo app/build/test-results/testDebugUnitTest)"
      mkdir -p "$d"
      if [[ $a == :app:* && -d $ROOT/app-fixtures ]]; then
        cp "$ROOT"/app-fixtures/TEST-*.xml "$d/"
      else
        printf '<testsuite name="f" tests="2" skipped="0" failures="0" errors="0"><testcase name="a" classname="f"/></testsuite>\n' > "$d/TEST-fake.xml"
      fi ;;
    :app:compileReleaseKotlin)
      echo "> Task :app:compileReleaseKotlin"
      d="$ROOT/app/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"; mkdir -p "$d"
      sleep 0.02; printf '\xca\xfe\xba\xbe\x00\x00\x00\x34' > "$d/Fake.class" ;;
    :koverXmlReport|:koverHtmlReport)
      echo "> Task :${a#:}"; mkdir -p "$ROOT/build/reports/kover/html"
      printf '<report><counter type="LINE" missed="1" covered="3"/></report>\n' > "$ROOT/build/reports/kover/report.xml"
      echo '<html/>' > "$ROOT/build/reports/kover/html/index.html" ;;
  esac
done
GW
chmod +x "$TMP/fake-gradlew"

scenario() {
  SCEN=$TMP/$1; rm -rf -- "$SCEN"; mkdir -p "$SCEN/scripts" "$SCEN/tmp"
  cp -- "$ENTRY" "$SCEN/scripts/check.sh"; cp -- "$TMP/fake-gradlew" "$SCEN/gradlew"
  for s in check_test.sh ui_style_guard_test.sh ui_motion_guard_test.sh verify_ui.sh architecture_guard.sh \
      architecture_guard_test.sh device_test_results_guard_test.sh git_hooks_test.sh lint_gate.sh \
      lint_gate_test.sh release_test.sh revoke_background_location_for_device_tests_test.sh; do
    fake_script "$s" 0
  done
}
run_entry() { OUT=$SCEN/out; ( cd / && TMPDIR="$SCEN/tmp" "$SCEN/scripts/check.sh" "$@" ) > "$OUT" 2>&1; RC=$?; }

scenario default; run_entry
check "默认模式全部通过、末行 PASS、含 --rerun 任务且不含 --full 任务" bash -c '
  [ "$1" -eq 0 ] && [[ $(tail -n 1 "$2") =~ $3 ]] \
  && L=$(grep "^gradlew " "$4") \
  && [[ $L == *":sharednew:testAndroidHostTest --rerun"* && $L == *":app:testDebugUnitTest --rerun"* && $L == *":app:compileReleaseKotlin --rerun"* ]] \
  && [[ $L != *":app:assembleDebug"* && $L != *":app:compileDebugAndroidTestKotlin"* && $L != *":koverXmlReport"* && $L != *":koverHtmlReport"* ]] \
  && ! grep -q "行覆盖：" "$2"
' _ "$RC" "$OUT" "$PASS_LINE" "$SCEN/record"

scenario full; run_entry --full
check "--full 模式全部通过、末行 PASS、含追加任务并打印覆盖率" bash -c '
  [ "$1" -eq 0 ] && [[ $(tail -n 1 "$2") =~ $3 ]] \
  && L=$(grep "^gradlew " "$4") \
  && [[ $L == *":sharednew:testAndroidHostTest --rerun"* && $L == *":app:testDebugUnitTest --rerun"* && $L == *":app:compileReleaseKotlin --rerun"* ]] \
  && [[ $L == *":app:assembleDebug"* && $L == *":app:compileDebugAndroidTestKotlin"* && $L == *":koverXmlReport"* && $L == *":koverHtmlReport"* ]] \
  && grep -q "行覆盖：75\.00%（3 / 4 行）" "$2"
' _ "$RC" "$OUT" "$PASS_LINE" "$SCEN/record"

scenario extra; fake_script unregistered_test.sh 0; run_entry
check "多出未登记 *_test.sh：退出 3 且末行 FAIL(setup)" bash -c \
  '[ "$1" -eq 3 ] && [[ $(tail -n 1 "$2") == "check: FAIL (setup exit=3)" ]] && grep -q "没有登记" "$2"' _ "$RC" "$OUT"
scenario missing; rm "$SCEN/scripts/release_test.sh"; run_entry
check "登记的自测不存在：退出 3 且末行 FAIL(setup)" bash -c \
  '[ "$1" -eq 3 ] && [[ $(tail -n 1 "$2") == "check: FAIL (setup exit=3)" ]] && grep -q "登记的自测不存在" "$2"' _ "$RC" "$OUT"
scenario step_fail; fake_script release_test.sh 17; run_entry
check "某一段失败立即结束：原样退出码、末行标明阶段、后续不跑" bash -c \
  '[ "$1" -eq 17 ] && [[ $(tail -n 1 "$2") == "check: FAIL (release_test exit=17)" ]] && ! grep -qE "^(gradlew |lint_gate\.sh$)" "$3"' _ "$RC" "$OUT" "$SCEN/record"
scenario not_run; touch "$SCEN/stale-app"; run_entry
check "测试任务 UP-TO-DATE（未真实执行）：退出 4 且末行 FAIL(gradle-tests)" bash -c \
  '[ "$1" -eq 4 ] && [[ $(tail -n 1 "$2") == "check: FAIL (gradle-tests exit=4)" ]] && grep -q "UP-TO-DATE" "$2"' _ "$RC" "$OUT"
scenario all_skipped; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="2" skipped="2"/>\n' > "$SCEN/app-fixtures/TEST-skipped.xml"
run_entry
check "任务全部跳过：退出 4 且不跑 lint" bash -c \
  '[ "$1" -eq 4 ] && [[ $(tail -n 1 "$2") == "check: FAIL (gradle-tests exit=4)" ]] && ! grep -q "^lint_gate.sh$" "$3"' _ "$RC" "$OUT" "$SCEN/record"
scenario mixed; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="3" skipped="2"/>\n' > "$SCEN/app-fixtures/TEST-one.xml"
printf '<testsuite tests="2" skipped="1"/>\n' > "$SCEN/app-fixtures/TEST-two.xml"
run_entry
check "跨套件统计发现、执行与跳过" bash -c \
  '[ "$1" -eq 0 ] && grep -q "app:testDebugUnitTest：2 个测试（本次执行）" "$2" && grep -q "发现 5，实际执行 2，跳过 3" "$2" && grep -q "合计：4 个测试" "$2" && grep -q "发现 7，实际执行 4，跳过 3" "$2"' _ "$RC" "$OUT"
scenario testcase_skipped; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="2"><testcase name="a"/><testcase name="b"><skipped/></testcase></testsuite>\n' > "$SCEN/app-fixtures/TEST-cases.xml"
run_entry
check "缺少套件跳过数时按用例扣除" bash -c \
  '[ "$1" -eq 0 ] && grep -q "app:testDebugUnitTest：1 个测试（本次执行）" "$2" && grep -q "发现 2，实际执行 1，跳过 1" "$2"' _ "$RC" "$OUT"
scenario conflicting_skipped; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="2" skipped="0"><testcase name="a"/><testcase name="b"><skipped/></testcase></testsuite>\n' > "$SCEN/app-fixtures/TEST-conflict.xml"
run_entry
check "套件与用例跳过数冲突：退出 4" bash -c \
  '[ "$1" -eq 4 ] && [[ $(tail -n 1 "$2") == "check: FAIL (gradle-tests exit=4)" ]]' _ "$RC" "$OUT"
scenario malformed; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="2" skipped="0"/>\n' > "$SCEN/app-fixtures/TEST-good.xml"
printf '<testsuite tests="2" skipped="0">\n' > "$SCEN/app-fixtures/TEST-bad.xml"
run_entry
check "结果 XML 不可读：退出 4" bash -c \
  '[ "$1" -eq 4 ] && [[ $(tail -n 1 "$2") == "check: FAIL (gradle-tests exit=4)" ]]' _ "$RC" "$OUT"
scenario failed_xml; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="2" skipped="0" failures="1" errors="0"/>\n' > "$SCEN/app-fixtures/TEST-fail.xml"
run_entry
check "Gradle 成功但结果含失败：退出 4" bash -c \
  '[ "$1" -eq 4 ] && [[ $(tail -n 1 "$2") == "check: FAIL (gradle-tests exit=4)" ]]' _ "$RC" "$OUT"
scenario invalid_counts; mkdir "$SCEN/app-fixtures"
printf '<testsuite tests="1" skipped="2"/>\n' > "$SCEN/app-fixtures/TEST-invalid.xml"
run_entry
check "跳过数超过发现数：退出 4" bash -c \
  '[ "$1" -eq 4 ] && [[ $(tail -n 1 "$2") == "check: FAIL (gradle-tests exit=4)" ]]' _ "$RC" "$OUT"
scenario bad_arg; run_entry --unknown
check "未知参数：退出 3 且末行 FAIL(setup)" bash -c \
  '[ "$1" -eq 3 ] && [[ $(tail -n 1 "$2") == "check: FAIL (setup exit=3)" ]]' _ "$RC" "$OUT"

echo "check_test: $PASS passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
