#!/usr/bin/env bash
# device_test_results_guard.py 精简自测：纯离线合成 JUnit XML，不跑 Gradle 或模拟器。
# 覆盖：齐全通过、结果文件缺失拒绝、过期拒绝、不全（tests=0 / 缺 --class / 含失败）拒绝、参数缺失退出 2。
set -uo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
SCRIPT=$HERE/device_test_results_guard.py
TMP=$(mktemp -d)
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0; RC=0; OUT=$TMP/out; ERR=$TMP/err
check() {
  local desc=$1; shift
  if "$@"; then PASS=$((PASS + 1)); echo "ok   - $desc"
  else FAILED=$((FAILED + 1)); echo "FAIL - $desc"; cat "$OUT" "$ERR"; fi
}
reset_case() {
  RESULTS=$TMP/results; SINCE=$TMP/since.stamp
  rm -rf -- "$RESULTS" "$SINCE"
  mkdir -p -- "$RESULTS"
  touch -d "2026-12-16 10:00:00" -- "$SINCE"
}
write_xml() { # write_xml <文件> <类名> <用例数> <时间戳> [failures] [加 failure 节点]
  local f=$1 cls=$2 n=$3 ts=$4 fail=${5:-0} body=""
  for ((i = 1; i <= n; i++)); do
    if [ "$i" -le "$fail" ]; then body+="<testcase name=\"t$i\" classname=\"$cls\"><failure message=\"boom\"/></testcase>"
    else body+="<testcase name=\"t$i\" classname=\"$cls\"/>"; fi
  done
  printf "<?xml version='1.0' encoding='UTF-8'?><testsuites tests='%s' failures='%s' errors='0'><testsuite name='%s' tests='%s' failures='%s' errors='0'><properties><property name='device' value='emulator-5554'/></properties>%s</testsuite></testsuites>\n" \
    "$n" "$fail" "$cls" "$n" "$fail" "$body" >"$RESULTS/$f"
  touch -d "$ts" -- "$RESULTS/$f"
}
run_guard() { python3 "$SCRIPT" "$@" >"$OUT" 2>"$ERR"; RC=$?; }

reset_case; write_xml TEST-ok.xml com.example.TestA 2 "2026-12-16 10:00:05"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --class com.example.TestA --serial emulator-5554
check "结果齐全（新鲜、tests>0、类与串号匹配）→ 通过" bash -c '[ "$1" -eq 0 ] && grep -qF "PASS" "$2"' _ "$RC" "$OUT"

reset_case
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "结果文件缺失（无 TEST-*.xml）→ 拒绝" test "$RC" -eq 1

reset_case; write_xml TEST-stale.xml com.example.TestA 2 "2026-12-16 09:59:59"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "结果文件早于 --since（过期）→ 拒绝" test "$RC" -eq 1

reset_case; write_xml TEST-zero.xml com.example.TestA 0 "2026-12-16 10:00:05"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "结果不全（tests=0）→ 拒绝" test "$RC" -eq 1

reset_case; write_xml TEST-only-a.xml com.example.ClassA 2 "2026-12-16 10:00:05"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --class com.example.ClassA --class com.example.ClassB
check "结果不全（缺指定 --class）→ 拒绝并点名缺失类" bash -c '[ "$1" -eq 1 ] && grep -qF "com.example.ClassB" "$2" "$3"' _ "$RC" "$OUT" "$ERR"

reset_case; write_xml TEST-fail.xml com.example.TestA 2 "2026-12-16 10:00:05" 1
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "含失败用例（<failure>）→ 拒绝" test "$RC" -eq 1

reset_case; run_guard --module sharednew --since "$SINCE"
check "参数缺失（缺 --results）→ 退出 2" test "$RC" -eq 2

echo "device_test_results_guard_test: PASS=$PASS FAIL=$FAILED"
[ "$FAILED" -eq 0 ]
