#!/usr/bin/env bash
# scripts/lint_gate.sh 精简自测：沙箱 + 假 gradlew，无网络、不跑真 Gradle。
# 覆盖：零 error 通过（忽略噪声报告）、有 error 失败、Gradle 退出 0 但报告有 error 仍失败、
#       缺少报告失败、门禁自身前置校验（无可执行 gradlew）失败。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
GATE=$HERE/lint_gate.sh
TMP=$(mktemp -d) || exit 2
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0; OUT=""; STATUS=0
check() {
  local desc=$1; shift
  if "$@"; then PASS=$((PASS + 1)); echo "ok   - $desc"
  else FAILED=$((FAILED + 1)); echo "FAIL - $desc"; echo "       ${OUT##*$'\n'}"; fi
}

fresh() {
  rm -rf -- "$TMP/repo"
  mkdir -p "$TMP/repo/scripts"
  cp -- "$GATE" "$TMP/repo/scripts/lint_gate.sh"
  cat >"$TMP/repo/gradlew" <<'FAKE'
#!/usr/bin/env bash
REPO=$(cd "$(dirname "$(readlink -f -- "$0")")" && pwd)
write_xml() {
  mkdir -p "$(dirname "$REPO/$1")"
  printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6">\n%s</issues>\n' "$2" >"$REPO/$1"
}
ERR='<issue id="MissingPermission" severity="Error" message="boom"><location file="app/src/A.kt" line="1" column="1"/></issue>'
WARN='<issue id="UseKtx" severity="Warning" message="w"><location file="app/src/A.kt" line="2" column="1"/></issue>'
write_xml sharednew/build/reports/lint-results.xml "$ERR"
case "${FAKE:-clean}" in
  clean)
    write_xml app/build/reports/lint-results-debug.xml "$WARN"
    write_xml sharednew/build/reports/lint-results-androidMain.xml "$WARN" ;;
  error)
    write_xml app/build/reports/lint-results-debug.xml "$ERR"
    write_xml sharednew/build/reports/lint-results-androidMain.xml "$WARN"; exit 1 ;;
  error-exit-0)
    write_xml app/build/reports/lint-results-debug.xml "$ERR"
    write_xml sharednew/build/reports/lint-results-androidMain.xml "$WARN" ;;
  missing-report)
    write_xml app/build/reports/lint-results-debug.xml "$WARN" ;;
esac
FAKE
  chmod +x "$TMP/repo/gradlew"
}
run() { OUT=$(FAKE="$1" bash "$TMP/repo/scripts/lint_gate.sh" 2>&1); STATUS=$?; }

fresh; run clean
check "零 error（含 Warning 与无关 JVM 报告 Error）→ PASS" bash -c '[ "$1" -eq 0 ] && [[ "$2" == *"lint: PASS (errors=0"* ]]' _ "$STATUS" "$OUT"
fresh; run error
check "app 报告有 Error → FAIL" bash -c '[ "$1" -eq 1 ] && [[ "$2" == *"lint: FAIL"* ]] && [[ "$2" == *"MissingPermission"* ]]' _ "$STATUS" "$OUT"
fresh; run error-exit-0
check "报告有 Error 但 Gradle 退出 0 → 仍 FAIL" bash -c '[ "$1" -eq 1 ] && [[ "$2" == *"lint: FAIL"* ]]' _ "$STATUS" "$OUT"
fresh; run missing-report
check "缺 sharednew 报告 → FAIL" bash -c '[ "$1" -eq 1 ] && [[ "$2" == *"缺少报告"* ]]' _ "$STATUS" "$OUT"
# 预放的旧干净报告不算数：门禁先清掉上一次的报告再跑 Gradle。
fresh; mkdir -p "$TMP/repo/sharednew/build/reports"
printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6">\n</issues>\n' >"$TMP/repo/sharednew/build/reports/lint-results-androidMain.xml"
run missing-report
check "预放的旧干净报告不替代本次报告 → FAIL" bash -c '[ "$1" -eq 1 ] && [[ "$2" == *"缺少报告"* ]]' _ "$STATUS" "$OUT"
# lint_gate.sh 不接收命令行参数，验证其自身前置校验（无可执行 gradlew）。
fresh; rm -f "$TMP/repo/gradlew"; run clean
check "前置校验：无可执行 gradlew → FAIL" bash -c '[ "$1" -eq 1 ] && [[ "$2" == *"lint: FAIL"* ]]' _ "$STATUS" "$OUT"

echo "lint_gate_test: PASS=$PASS FAIL=$FAILED"
[ "$FAILED" -eq 0 ]
