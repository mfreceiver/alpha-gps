#!/usr/bin/env bash
# device_test_results_guard.py 的离线自测：纯离线，合成 JUnit XML 放临时目录，不跑 Gradle，不碰模拟器。
# 场景：
#   1. 正例：新写的有效 XML（单/多 testsuite、单 testsuite 根、边界时间戳、子目录不递归）
#   2. 反例 tests="0"：INSTRUMENTATION_FAILED 形状（无 <testcase>）与空 <testsuites>
#   3. 反例 时间异常：XML 早于 --since、XML 时间在未来、新旧报告混存
#   4. 反例 失败与不一致：<failure>、<error>、failures=0 但有 <failure>、failures=1 但无 <failure>、tests 与 <testcase> 数量不符
#   5. 反例 按类筛选：--class A --class B 但报告只有 A（拒绝并点名 B）；全匹配通过
#   6. 反例 读不到与解析失败：无 TEST-*.xml、目录不存在、XML 截断、非 XML、tests 非整数、不可读/断链（退出 1 一行，无 traceback）
#   7. 用法错误：缺 --results / --since / --module、--since 不存在或为目录、未知参数（退出 2）
#   8. 可选 --serial：device 属性不符/缺失时拒绝，相符时通过
#   9. 反例 未纳入统计的元素：<testsuites> 下并列的 <failure/>、<testsuite> 里再嵌 <testsuite>、<testcase> 里再嵌 <testcase>（都退出 1 并点名文件）；
#      XML 声明未知编码按解析失败点名文件；<testcase> 里的 <system-out>/<skipped> 是允许的文本节点
set -uo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
SCRIPT=$HERE/device_test_results_guard.py

TMP=$(mktemp -d)
trap 'chmod -R u+rwX -- "$TMP" 2>/dev/null || true; rm -rf -- "$TMP"' EXIT

OUT=$TMP/stdout
ERR=$TMP/stderr
PASS=0
FAILED=0
RC=0

check() { # check <描述> <命令…>
  local desc=$1
  shift
  if "$@"; then
    PASS=$((PASS + 1))
    echo "ok   - $desc"
  else
    FAILED=$((FAILED + 1))
    echo "FAIL - $desc"
  fi
}

reset_case() {
  CASE_DIR=$TMP/case
  RESULTS=$CASE_DIR/results
  SINCE=$CASE_DIR/since.stamp
  rm -rf -- "$CASE_DIR"
  mkdir -p -- "$RESULTS"
  touch -d "2026-12-16 10:00:00" -- "$SINCE"
}

write_valid_xml() { # write_valid_xml <路径> <classname> <count> [serial] [timestamp]
  local path=$1 classname=$2 count=$3 serial=${4:-emulator-5554} ts=${5:-2026-12-16T02:00:05}
  local i
  {
    printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
    printf '<testsuites tests="%s" failures="0" errors="0" skipped="0" time="1.000" timestamp="%s" hostname="localhost">\n' "$count" "$ts"
    printf '  <testsuite name="%s" tests="%s" failures="0" errors="0" skipped="0" time="1.000" timestamp="%s" hostname="localhost">\n' "$classname" "$count" "$ts"
    printf '    <properties>\n'
    printf '      <property name="device" value="%s" />\n' "$serial"
    printf '    </properties>\n'
    for ((i = 1; i <= count; i++)); do
      printf '    <testcase name="case_%s" classname="%s" time="0.001" />\n' "$i" "$classname"
    done
    printf '  </testsuite>\n'
    printf '</testsuites>\n'
  } > "$path"
  touch -d "2026-12-16 10:00:05" -- "$path"
}

run_guard() {
  python3 "$SCRIPT" "$@" > "$OUT" 2> "$ERR"
  RC=$?
}

combined_lines() {
  cat -- "$OUT" "$ERR"
}

is_single_line() {
  local lines
  lines=$(combined_lines | wc -l)
  [ "$lines" -eq 1 ] && ! grep -qi "Traceback" "$OUT" "$ERR"
}

single_line_with_text() { # single_line_with_text <文本>：含指定文本且恰好一行无 traceback（作为 check 的命令，失败才计数）
  has_text "$1" && is_single_line
}

single_line_with_stdout_text() { # single_line_with_stdout_text <文本>：只看 stdout（同 has_text 之前 6a 的口径）含指定文本且恰好一行无 traceback
  grep -qF -- "$1" "$OUT" && is_single_line
}

has_text() {
  grep -qF -- "$1" "$OUT" "$ERR"
}

lacks_text() {
  ! grep -qF -- "$1" "$OUT" "$ERR"
}

echo "== 场景 1: 正例 =="
reset_case
write_valid_xml "$RESULTS/TEST-emulator-5554-sharednew.xml" "com.example.TestA" 25
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "正例 1a：新写的 25 项 0 败 XML 退出 0" [ "$RC" -eq 0 ]
check "正例 1a：单行摘要无 traceback" is_single_line
check "正例 1a：摘要含 PASS、模块、文件数与计数" bash -c '
  grep -qF "PASS" "$1" && grep -qF "module=sharednew" "$1" && grep -qF "files=1" "$1" && grep -qF "tests=25" "$1" && grep -qF "failures=0" "$1" && grep -qF "errors=0" "$1" && grep -qF "skipped=0" "$1"
' _ "$OUT"

reset_case
write_valid_xml "$RESULTS/TEST-a.xml" "com.example.TestA" 25
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --class com.example.TestA
check "正例 1b：指定单个 --class 匹配时退出 0" [ "$RC" -eq 0 ]
check "正例 1b：摘要包含类核对结果" has_text "com.example.TestA"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="3" failures="0" errors="0" skipped="1" time="0.5" timestamp="2026-12-16T02:00:05" hostname="localhost">\n'
  printf '  <testsuite name="suite1" tests="1" failures="0" errors="0" skipped="0" time="0.2">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '    <testcase name="t1" classname="com.example.ClassA" time="0.1" />\n'
  printf '  </testsuite>\n'
  printf '  <testsuite name="suite2" tests="2" failures="0" errors="0" skipped="1" time="0.3">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '    <testcase name="t2" classname="com.example.ClassB" time="0.1" />\n'
  printf '    <testcase name="t3" classname="com.example.ClassB" time="0.1"><skipped /></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-multi.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-multi.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE" --class com.example.ClassA --class com.example.ClassB
check "正例 1c：多 testsuite 且多类全匹配时退出 0" [ "$RC" -eq 0 ]
check "正例 1c：汇总 tests=3 且 skipped=1" bash -c 'grep -qF "tests=3" "$1" && grep -qF "skipped=1" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuite name="com.example.SingleRoot" tests="2" failures="0" errors="0" skipped="0" time="0.1">\n'
  printf '  <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '  <testcase name="t1" classname="com.example.SingleRoot" time="0.05" />\n'
  printf '  <testcase name="t2" classname="com.example.SingleRoot" time="0.05" />\n'
  printf '</testsuite>\n'
} > "$RESULTS/TEST-single-root.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-single-root.xml"
run_guard --module heif --results "$RESULTS" --since "$SINCE" --class com.example.SingleRoot
check "正例 1d：直接以 <testsuite> 为根元素时退出 0" [ "$RC" -eq 0 ]

reset_case
write_valid_xml "$RESULTS/TEST-same-ts.xml" "com.example.TestA" 2
touch -d "2026-12-16 10:00:00" -- "$RESULTS/TEST-same-ts.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "正例 1e：XML 修改时间恰好等于 --since（不早于）时退出 0" [ "$RC" -eq 0 ]

reset_case
write_valid_xml "$RESULTS/TEST-top.xml" "com.example.TestA" 2
mkdir -p "$RESULTS/nested"
printf 'not xml at all' > "$RESULTS/nested/TEST-bad.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/nested/TEST-bad.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "正例 1f：不递归读取子目录里的坏 TEST-*.xml" [ "$RC" -eq 0 ]

echo "== 场景 2: 反例 tests=0 (INSTRUMENTATION_FAILED) =="
reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="0" failures="0" errors="0" skipped="0" time="0.000" timestamp="2026-12-16T02:00:05" hostname="localhost">\n'
  printf '  <testsuite name="com.example.Empty" tests="0" failures="0" errors="0" skipped="0" time="0.000">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-zero.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-zero.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 2a：tests=0（无 testcase）退出 1" [ "$RC" -eq 1 ]
check "反例 2a：单行原因且点明 tests 与文件名" bash -c '
  [ "$(wc -l < "$1")" -eq 1 ] && grep -qF "FAIL" "$1" && grep -qF "tests" "$1" && grep -qF "TEST-zero.xml" "$1"
' _ "$OUT"

reset_case
printf "<?xml version='1.0' encoding='UTF-8' ?>\n<testsuites tests=\"0\" failures=\"0\" errors=\"0\" />\n" > "$RESULTS/TEST-empty-suites.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-empty-suites.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 2b：空 <testsuites>（无 <testsuite>）退出 1" [ "$RC" -eq 1 ]
check "反例 2b：单行输出无 traceback" is_single_line

echo "== 场景 3: 反例 上一次遗留旧报告 / 未来时间 =="
reset_case
write_valid_xml "$RESULTS/TEST-stale.xml" "com.example.TestA" 5
touch -d "2026-12-16 09:59:59" -- "$RESULTS/TEST-stale.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 3a：XML 早于 --since 退出 1" [ "$RC" -eq 1 ]
check "反例 3a：单行原因点明旧报告与文件名" bash -c '
  [ "$(wc -l < "$1")" -eq 1 ] && grep -qF "FAIL" "$1" && grep -qF "TEST-stale.xml" "$1"
' _ "$OUT"

reset_case
write_valid_xml "$RESULTS/TEST-future.xml" "com.example.TestA" 5
touch -d "+1 hour" -- "$RESULTS/TEST-future.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 3b：XML 时间在未来 退出 1" [ "$RC" -eq 1 ]
check "反例 3b：单行原因点明未来时间与文件名" bash -c '
  [ "$(wc -l < "$1")" -eq 1 ] && grep -qF "FAIL" "$1" && grep -qF "未来" "$1" && grep -qF "TEST-future.xml" "$1"
' _ "$OUT"

reset_case
write_valid_xml "$RESULTS/TEST-fresh.xml" "com.example.TestA" 5
write_valid_xml "$RESULTS/TEST-old.xml" "com.example.TestB" 5
touch -d "2026-12-16 09:50:00" -- "$RESULTS/TEST-old.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 3c：目录中混有旧报告时整批拒绝（退出 1）" [ "$RC" -eq 1 ]
check "反例 3c：点名旧报告文件 TEST-old.xml" has_text "TEST-old.xml"

echo "== 场景 4: 反例 失败与属性/子元素不一致 =="
reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="2" failures="1" errors="0" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="2" failures="1" errors="0" skipped="0">\n'
  printf '    <testcase name="ok" classname="com.example.TestA" time="0.01" />\n'
  printf '    <testcase name="bad" classname="com.example.TestA" time="0.01"><failure message="boom">stack</failure></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-fail.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-fail.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4a：带 <failure> 且属性一致 退出 1" [ "$RC" -eq 1 ]
check "反例 4a：点明 failures=1 与文件名" bash -c 'grep -qF "failures=1" "$1" && grep -qF "TEST-fail.xml" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="2" failures="0" errors="1" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="2" failures="0" errors="1" skipped="0">\n'
  printf '    <testcase name="ok" classname="com.example.TestA" time="0.01" />\n'
  printf '    <testcase name="err" classname="com.example.TestA" time="0.01"><error message="crash">trace</error></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-err.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-err.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4b：带 <error> 且属性一致 退出 1" [ "$RC" -eq 1 ]
check "反例 4b：点明 errors=1 与文件名" bash -c 'grep -qF "errors=1" "$1" && grep -qF "TEST-err.xml" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="2" failures="0" errors="0" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="2" failures="0" errors="0" skipped="0">\n'
  printf '    <testcase name="ok" classname="com.example.TestA" time="0.01" />\n'
  printf '    <testcase name="hidden_fail" classname="com.example.TestA" time="0.01"><failure message="hidden" /></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-hidden-fail.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-hidden-fail.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4c：属性写 failures=0 但有 <failure> 子元素 退出 1" [ "$RC" -eq 1 ]
check "反例 4c：点明属性与子元素不一致" bash -c 'grep -qF "不一致" "$1" && grep -qF "<failure>" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="2" failures="0" errors="0" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="2" failures="0" errors="0" skipped="0">\n'
  printf '    <testcase name="ok" classname="com.example.TestA" time="0.01" />\n'
  printf '    <testcase name="hidden_err" classname="com.example.TestA" time="0.01"><error message="hidden" /></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-hidden-err.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-hidden-err.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4d：属性写 errors=0 但有 <error> 子元素 退出 1" [ "$RC" -eq 1 ]
check "反例 4d：点明 <error> 不一致" bash -c 'grep -qF "不一致" "$1" && grep -qF "<error>" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="2" failures="1" errors="0" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="2" failures="1" errors="0" skipped="0">\n'
  printf '    <testcase name="ok1" classname="com.example.TestA" time="0.01" />\n'
  printf '    <testcase name="ok2" classname="com.example.TestA" time="0.01" />\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-missing-fail-elem.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-missing-fail-elem.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4e：属性写 failures=1 但没有 <failure> 子元素 退出 1" [ "$RC" -eq 1 ]
check "反例 4e：点明属性与子元素不一致" bash -c 'grep -qF "不一致" "$1" && grep -qF "<failure>" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="25" failures="0" errors="0" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="25" failures="0" errors="0" skipped="0">\n'
  printf '    <testcase name="only1" classname="com.example.TestA" time="0.01" />\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-mismatch-count.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-mismatch-count.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4f：tests=25 但只有 1 个 <testcase> 退出 1" [ "$RC" -eq 1 ]
check "反例 4f：点明 <testcase> 个数不一致" bash -c 'grep -qF "不一致" "$1" && grep -qF "<testcase>" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="99" failures="0" errors="0" skipped="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="1" failures="0" errors="0" skipped="0">\n'
  printf '    <testcase name="only1" classname="com.example.TestA" time="0.01" />\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-suites-mismatch.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-suites-mismatch.xml"
run_guard --module app --results "$RESULTS" --since "$SINCE"
check "反例 4g：<testsuites tests=99> 与子 <testsuite> 不一致 退出 1" [ "$RC" -eq 1 ]
check "反例 4g：点明 testsuites 不一致" has_text "不一致"

echo "== 场景 5: 反例 按类筛选遗漏 =="
reset_case
write_valid_xml "$RESULTS/TEST-only-a.xml" "com.example.ClassA" 10
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --class com.example.ClassA --class com.example.ClassB
check "反例 5：--class A --class B 但报告只有 A 退出 1" [ "$RC" -eq 1 ]
check "反例 5：输出点名缺的是 com.example.ClassB" has_text "com.example.ClassB"
check "反例 5：不误报 com.example.ClassA 缺失" lacks_text "com.example.ClassA"

reset_case
write_valid_xml "$RESULTS/TEST-only-a.xml" "com.example.ClassA" 10
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --class com.example.Class
check "反例 5：--class 只是报告中类名的前缀（不是相等）退出 1" [ "$RC" -eq 1 ]
check "反例 5：点名缺的是 com.example.Class（按完整类名核对）" has_text "报告中缺少指定测试类：com.example.Class)"

reset_case
write_valid_xml "$RESULTS/TEST-only-a.xml" "com.example.ClassA" 10
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --class com.example.ClassAExtra
check "反例 5：--class 比报告中的类名更长（不是相等）退出 1" [ "$RC" -eq 1 ]
check "反例 5：点名缺的是 com.example.ClassAExtra" has_text "报告中缺少指定测试类：com.example.ClassAExtra)"

echo "== 场景 6: 反例 读不到与不可解析 =="
reset_case
printf '<dummy/>\n' > "$RESULTS/other.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/other.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 6a：目录无 TEST-*.xml 退出 1" [ "$RC" -eq 1 ]
check "反例 6a：一行原因无 traceback 且点明 TEST-*.xml" single_line_with_stdout_text "TEST-*.xml"

reset_case
rm -rf -- "$RESULTS"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 6b：结果目录不存在 退出 1" [ "$RC" -eq 1 ]
check "反例 6b：一行原因无 traceback" is_single_line

reset_case
printf "<?xml version='1.0' encoding='UTF-8' ?>\n<testsuites tests=\"1\"><testsuite name=\"A\" tests=\"1\"" > "$RESULTS/TEST-trunc.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-trunc.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 6c：XML 截断 退出 1" [ "$RC" -eq 1 ]
check "反例 6c：一行原因无 traceback 且点名文件" single_line_with_text "TEST-trunc.xml"

reset_case
printf 'plain garbage not xml\n' > "$RESULTS/TEST-notxml.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-notxml.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 6d：不是 XML 退出 1" [ "$RC" -eq 1 ]
check "反例 6d：一行原因无 traceback 且点名文件" single_line_with_text "TEST-notxml.xml"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="abc" failures="0" errors="0">\n'
  printf '  <testsuite name="A" tests="abc" failures="0" errors="0">\n'
  printf '    <testcase name="t1" classname="A" />\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-nonint.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-nonint.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 6e：tests 属性不是整数 退出 1" [ "$RC" -eq 1 ]
check "反例 6e：一行原因无 traceback 且点明文件" single_line_with_text "TEST-nonint.xml"

reset_case
ln -s /nonexistent-target "$RESULTS/TEST-broken.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 6f：失效符号链接 TEST-broken.xml 退出 1" [ "$RC" -eq 1 ]
check "反例 6f：一行原因无 traceback 且点名文件" single_line_with_text "TEST-broken.xml"

echo "== 场景 7: 用法错误 =="
reset_case
run_guard --module sharednew --since "$SINCE"
check "用法 7a：缺 --results 退出 2" [ "$RC" -eq 2 ]
check "用法 7a：单行输出无 traceback" is_single_line

run_guard --module sharednew --results "$RESULTS"
check "用法 7b：缺 --since 退出 2" [ "$RC" -eq 2 ]
check "用法 7b：单行输出无 traceback" is_single_line

run_guard --results "$RESULTS" --since "$SINCE"
check "用法 7c：缺 --module 退出 2" [ "$RC" -eq 2 ]
check "用法 7c：单行输出无 traceback" is_single_line

run_guard --module sharednew --results "$RESULTS" --since "$CASE_DIR/no-such-stamp"
check "用法 7d：--since 指向不存在的文件 退出 2" [ "$RC" -eq 2 ]
check "用法 7d：单行输出且点明标记文件" single_line_with_text "no-such-stamp"

run_guard --module sharednew --results "$RESULTS" --since "$RESULTS"
check "用法 7e：--since 指向目录 退出 2" [ "$RC" -eq 2 ]
check "用法 7e：单行输出无 traceback" is_single_line

run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --unknown-flag
check "用法 7f：未知参数 退出 2" [ "$RC" -eq 2 ]
check "用法 7f：单行输出无 traceback" is_single_line

echo "== 场景 8: 可选 --serial =="
reset_case
write_valid_xml "$RESULTS/TEST-serial.xml" "com.example.TestA" 5 "emulator-5554"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --serial emulator-5556
check "反例 8a：device 属性不符 退出 1" [ "$RC" -eq 1 ]
check "反例 8a：输出点名期望与实际串号" bash -c 'grep -qF "emulator-5556" "$1" && grep -qF "emulator-5554" "$1"' _ "$OUT"

reset_case
write_valid_xml "$RESULTS/TEST-serial-short.xml" "com.example.TestA" 5 "emulator-555"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --serial emulator-5554
check "反例 8a：device 属性只是期望串号的前缀（不是相等）退出 1" [ "$RC" -eq 1 ]
check "反例 8a：点名实际串号 emulator-555" has_text "实际 'emulator-555')"

reset_case
write_valid_xml "$RESULTS/TEST-serial-long.xml" "com.example.TestA" 5 "emulator-55540"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --serial emulator-5554
check "反例 8a：device 属性以期望串号开头（不是相等）退出 1" [ "$RC" -eq 1 ]
check "反例 8a：点名实际串号 emulator-55540" has_text "实际 'emulator-55540')"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="1" failures="0" errors="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="1" failures="0" errors="0">\n'
  printf '    <testcase name="t1" classname="com.example.TestA" />\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-no-device-prop.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-no-device-prop.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --serial emulator-5554
check "反例 8b：指定 --serial 但缺少 device 属性 退出 1" [ "$RC" -eq 1 ]
check "反例 8b：输出点名 device 与文件名" bash -c 'grep -qF "device" "$1" && grep -qF "TEST-no-device-prop.xml" "$1"' _ "$OUT"

reset_case
write_valid_xml "$RESULTS/TEST-serial-ok.xml" "com.example.TestA" 5 "emulator-5554"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --serial emulator-5554
check "正例 8c：device 属性相符 退出 0" [ "$RC" -eq 0 ]
check "正例 8c：单行摘要含串号" bash -c 'grep -qF "PASS" "$1" && grep -qF "emulator-5554" "$1"' _ "$OUT"

echo "== 场景 9: 反例 未纳入统计的元素与未知编码 =="
reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="1" failures="0" errors="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="1" failures="0" errors="0">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '    <testcase name="t1" classname="com.example.TestA" />\n'
  printf '  </testsuite>\n'
  printf '  <failure message="outside any suite" />\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-outer-failure.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-outer-failure.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 9a：<testsuites> 下与 <testsuite> 并列的 <failure/>（属性说 0）退出 1" [ "$RC" -eq 1 ]
check "反例 9a：点名文件" single_line_with_text "TEST-outer-failure.xml"
check "反例 9a：诊断为 unexpected-element" has_text "rule=unexpected-element"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="1" failures="0" errors="0">\n'
  printf '  <testsuite name="outer" tests="1" failures="0" errors="0">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '    <testcase name="t1" classname="com.example.TestA" />\n'
  printf '    <testsuite name="inner" tests="1" failures="0" errors="0">\n'
  printf '      <testcase name="t2" classname="com.example.TestB" />\n'
  printf '    </testsuite>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-nested-suite.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-nested-suite.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE" --serial emulator-5554
check "反例 9b：<testsuite> 里再嵌 <testsuite>（内层用例与串号都没被统计）退出 1" [ "$RC" -eq 1 ]
check "反例 9b：点名文件" single_line_with_text "TEST-nested-suite.xml"
check "反例 9b：诊断为 unexpected-element" has_text "rule=unexpected-element"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="1" failures="0" errors="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="1" failures="0" errors="0">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '    <testcase name="t1" classname="com.example.TestA"><testcase name="t2" classname="com.example.TestB" /></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-nested-case.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-nested-case.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 9c：<testcase> 里再嵌 <testcase>（内层没被统计）退出 1" [ "$RC" -eq 1 ]
check "反例 9c：点名文件且诊断为 unexpected-element" bash -c 'grep -qF "TEST-nested-case.xml" "$1" && grep -qF "rule=unexpected-element" "$1"' _ "$OUT"

reset_case
{
  printf "<?xml version='1.0' encoding='unknown-encoding' ?>\n"
  printf '<testsuites tests="1" failures="0" errors="0">\n'
  printf '  <testsuite name="com.example.TestA" tests="1" failures="0" errors="0">\n'
  printf '    <testcase name="t1" classname="com.example.TestA" />\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-encoding.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-encoding.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "反例 9d：XML 声明了未知编码 退出 1" [ "$RC" -eq 1 ]
check "反例 9d：按解析失败点名文件（不是 internal-error）" single_line_with_text "TEST-encoding.xml"
check "反例 9d：诊断为 invalid-xml" has_text "rule=invalid-xml"

reset_case
{
  printf "<?xml version='1.0' encoding='UTF-8' ?>\n"
  printf '<testsuites tests="2" failures="0" errors="0" skipped="1">\n'
  printf '  <testsuite name="com.example.TestA" tests="2" failures="0" errors="0" skipped="1">\n'
  printf '    <properties><property name="device" value="emulator-5554" /></properties>\n'
  printf '    <testcase name="t1" classname="com.example.TestA" time="0.1"><system-out>log line</system-out></testcase>\n'
  printf '    <testcase name="t2" classname="com.example.TestA" time="0.0"><skipped /></testcase>\n'
  printf '  </testsuite>\n'
  printf '</testsuites>\n'
} > "$RESULTS/TEST-text-nodes.xml"
touch -d "2026-12-16 10:00:05" -- "$RESULTS/TEST-text-nodes.xml"
run_guard --module sharednew --results "$RESULTS" --since "$SINCE"
check "正例 9e：<testcase> 里的 <system-out> 与 <skipped> 不算未统计的结果节点 退出 0" [ "$RC" -eq 0 ]

echo
echo "device_test_results_guard_test: PASS=$PASS FAIL=$FAILED"
[ "$FAILED" -eq 0 ]
