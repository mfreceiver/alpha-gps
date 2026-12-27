#!/usr/bin/env bash
# 本机统一检查入口（docs/audit-2026-12-plan.md F-E01）。
#
# 从仓库根或任意目录运行：scripts/check.sh [--full]。依次运行下面六段，任一段失败立即以该段的退出码结束；
# 全部成功时末行是 "check: PASS (…)"，括号里列出本次实际运行的阶段；失败时末行是 "check: FAIL (…)"。
#   1. check-selftest      本入口的编排自测 scripts/check_test.sh（临时目录夹具，不跑真实检查）
#   2. ui-guards           scripts/verify_ui.sh（两个严格守卫 + 两个守卫自测）
#   3. architecture-guard  scripts/architecture_guard.sh --strict（依赖方向守卫：与已提交的基线比，只降不升）
#   4. *-test              逐个运行的离线自测（架构守卫、设备测试前置/结果、提交钩子、Lint 验收、发版脚本；下面显式列名）
#   5. gradle-tests        一次 Gradle 调用：默认跑两个测试任务与 release 变体的 Kotlin 编译（各带任务选项 --rerun）；
#                          --full（发版前）另追加 :app:compileDebugAndroidTestKotlin、:app:assembleDebug 与覆盖率报告
#                          （只记录，不设门槛，DECISIONS.md D-009）
#   6. lint-gate           scripts/lint_gate.sh（:app:lintDebug 与 :sharednew:lint 零错误门禁）
# 之后核对本次运行写出的证据：两个测试任务本次确实执行（不是从缓存或上次结果恢复）且结果 XML 里有测试；
# release 变体的 Kotlin 编译本次确实执行（DECISIONS.md D-025）；--full 另核对覆盖率报告是本次新生成的。
#
# 只做本机检查：不发布、不改版本、不读取签名口令、不需要手机。
# 未包含：设备测试、真机冒烟（见 SMOKE_TESTS.md）。
# 退出码：某段失败 = 该段的退出码；3 = 入口配置有误（未知参数、缺脚本、自测未登记）；
#         4 = 测试证据不对（被静默跳过、没有本次的结果、--full 缺覆盖率报告）；5 = 某段的日志没能写入。
# 改动本脚本后运行：bash scripts/check_test.sh
set -euo pipefail
shopt -s nullglob
exec 2>&1 # 所有输出（包括出错说明）走同一个流，「输出的最后一行」才是确定的

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
REPO=$(cd -- "$HERE/.." && pwd)
cd "$REPO"

# 逐个运行的离线自测：显式列名。目录里出现没登记的 *_test.sh 时，下面的对账会失败。
RELEASE_SELF_TESTS=(
  architecture_guard_test.sh
  device_test_results_guard_test.sh
  git_hooks_test.sh
  lint_gate_test.sh
  release_test.sh
  revoke_background_location_for_device_tests_test.sh
)
# 不在本入口直接运行的自测：check_test.sh 由第 1 段运行，两个界面守卫自测由 verify_ui.sh 运行（第 2 段）。
SELF_TESTS_ELSEWHERE=(
  check_test.sh
  ui_style_guard_test.sh
  ui_motion_guard_test.sh
)

# 测试任务与各自的结果目录（结果目录里的 XML 只在运行后读取，运行前先清掉上一次的）。
TEST_SPECS=(
  'sharednew:testAndroidHostTest:sharednew/build/test-results/testAndroidHostTest'
  'app:testDebugUnitTest:app/build/test-results/testDebugUnitTest'
)
# 覆盖率报告（根项目聚合；生成它的两个任务写在下面的 Gradle 参数里）。
COVERAGE_XML=build/reports/kover/report.xml
COVERAGE_HTML=build/reports/kover/html/index.html
# 第 5 段的 Gradle 参数：--rerun 是任务选项，只作用于紧挨在它前面的那个任务，所以每个测试任务和 release 编译任务
# 后面各写一个；写在整条命令末尾会让测试被静默跳过。编排自测会核对这些参数。
FULL=0
GRADLE_ARGS=(
  --no-daemon --console=plain
  :sharednew:testAndroidHostTest --rerun
  :app:testDebugUnitTest --rerun
  :app:compileReleaseKotlin --rerun
)

LOG_DIR=''
STEPS_RUN=()
FAIL_HINT=''

finish_fail() { # finish_fail <阶段> <退出码>：失败时的末行
  printf 'check: FAIL (%s exit=%s)\n' "$1" "$2"
}

fail_setup() { # 入口配置有误：固定退出码 3
  printf '[check] FAIL: %s\n' "$*"
  finish_fail setup 3
  exit 3
}

fail_evidence() { # 测试证据不对：固定退出码 4
  printf '[check] FAIL: %s\n' "$*"
  printf '[check] 各段输出与日志：%s\n' "$LOG_DIR"
  if [ -n "${FAIL_HINT:-}" ]; then printf '[check] %s\n' "$FAIL_HINT"; fi
  finish_fail gradle-tests 4
  exit 4
}

reconcile_self_tests() {
  # 每个 *_test.sh 都必须被登记，每个登记的名字都必须存在；新加自测而忘了登记时在这里失败。
  # 用 shell 通配枚举（不用 find | sort）：枚举不出来时，下面「登记的必须存在」会失败，不会悄悄得到空清单。
  # 指向普通文件的符号链接按脚本对待（同样必须登记）；失效的链接或目录直接报错。
  local f name listed g
  for f in "$HERE"/*_test.sh; do
    if [ -L "$f" ] && [ ! -e "$f" ]; then fail_setup "scripts/${f##*/} 是失效的符号链接"; fi
    [ -f "$f" ] || fail_setup "scripts/${f##*/} 不是普通文件，无法作为自测登记"
    name=${f##*/}
    listed=0
    for g in "${RELEASE_SELF_TESTS[@]}" "${SELF_TESTS_ELSEWHERE[@]}"; do
      if [ "$g" = "$name" ]; then listed=1; fi
    done
    [ "$listed" -eq 1 ] || fail_setup "scripts/$name 没有登记进统一检查（RELEASE_SELF_TESTS 或 SELF_TESTS_ELSEWHERE）"
  done
  for g in "${RELEASE_SELF_TESTS[@]}" "${SELF_TESTS_ELSEWHERE[@]}"; do
    [ -f "$HERE/$g" ] || fail_setup "登记的自测不存在：scripts/$g"
  done
  [ -f "$HERE/verify_ui.sh" ] || fail_setup "缺少 scripts/verify_ui.sh"
  [ -f "$HERE/architecture_guard.sh" ] || fail_setup "缺少 scripts/architecture_guard.sh"
  [ -f "$HERE/lint_gate.sh" ] || fail_setup "缺少 scripts/lint_gate.sh"
  [ -f "$REPO/gradlew" ] || fail_setup "缺少 gradlew"
}

clear_old_evidence() { # 运行前清掉上一次的测试结果与覆盖率报告，之后看到的都只能是本次写出的
  local spec results f
  for spec in "${TEST_SPECS[@]}"; do
    results=${spec##*:}
    for f in "$results"/TEST-*.xml; do
      rm -f -- "$f" || fail_evidence "无法清理上一次的测试结果：$f"
    done
  done
  if [ "$FULL" -eq 1 ]; then
    rm -f -- "$COVERAGE_XML" "$COVERAGE_HTML" || fail_evidence "无法清理上一次的覆盖率报告：$COVERAGE_XML"
  fi
}

sum_tests() { # sum_tests <XML 文件…>：按套件汇总发现、实际执行与跳过数
  python3 - "$@" <<'PY'
import sys
import xml.etree.ElementTree as ET

discovered = skipped = 0
try:
    for path in sys.argv[1:]:
        root = ET.parse(path).getroot()
        if root.tag not in ('testsuite', 'testsuites'):
            raise ValueError('not a test report')
        suites = [suite for suite in root.iter('testsuite')
                  if not list(suite.iter('testsuite'))[1:]]
        if not suites:
            raise ValueError('no test suites')
        for suite in suites:
            def count(name, default=None):
                value = suite.get(name, default)
                if value is None or not value.isascii() or not value.isdigit():
                    raise ValueError('invalid ' + name)
                return int(value)
            tests = count('tests')
            cases = suite.findall('testcase')
            case_skipped = sum(case.find('skipped') is not None for case in cases)
            if suite.get('skipped') is None:
                omitted = case_skipped
            else:
                omitted = count('skipped')
                if cases and omitted != case_skipped:
                    raise ValueError('conflicting skipped counts')
            failures = count('failures', '0')
            errors = count('errors', '0')
            if omitted + failures + errors > tests or failures or errors:
                raise ValueError('invalid or failing test results')
            if any(node.tag in ('failure', 'error') for node in suite.iter()):
                raise ValueError('failing test result')
            discovered += tests
            skipped += omitted
except (OSError, ET.ParseError, ValueError, OverflowError) as exc:
    print('无法读取测试结果：' + str(exc), file=sys.stderr)
    sys.exit(1)
print(discovered, discovered - skipped, skipped)
PY
}

# release 变体必须真的编译一次（DECISIONS.md D-025）：调试源码不进 release 变体，只在调试包里被引用的接缝
# 在 release 下能不能编译，只有执行这个任务才知道。--rerun 保证不从缓存取结果，下面再按任务行核对。
# 任务行本身可以是合成的（假 gradlew 打印一行就退出），所以还要编译器动作级证据：本次运行（运行起点之后）
# 必须在 release Kotlin 编译产物目录里写出新的 .class；产物目录随 AGP / Kotlin 插件版本固定，路径变了会
# 在这里失败（fail-closed），升级插件时一并核对。
RELEASE_COMPILE_TASK=':app:compileReleaseKotlin'
RELEASE_CLASSES_DIR='app/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes'

verify_release_compiled() { # verify_release_compiled <Gradle 输出日志> <本次运行起点标记文件>
  local log=$1 task=$RELEASE_COMPILE_TASK
  local -a lines=()
  local evidence
  mapfile -t lines < <(grep -E "^> Task $task( |$)" "$log" || true)
  if [ "${#lines[@]}" -ne 1 ]; then
    if [ "${#lines[@]}" -eq 0 ]; then
      fail_evidence "Gradle 输出里没有 release 编译任务行：$task"
    fi
    fail_evidence "Gradle 输出里 release 编译任务行出现了 ${#lines[@]} 次（应恰好 1 次）：$task"
  fi
  if [ "${lines[0]}" != "> Task $task" ]; then
    fail_evidence "$task 没有真实执行：任务行是「${lines[0]}」，结果来自缓存或上一次运行，不能算本次通过"
  fi
  # 产物取证：普通文件、比运行起点新、时间不在未来、以 class 魔数开头。防的是合成任务行；不防范主动伪造产物，
  # 编译器是否执行以 Gradle 自己的任务行（无 UP-TO-DATE / FROM-CACHE 后缀）为准（DECISIONS.md D-025）。
  evidence=$(find "$REPO/$RELEASE_CLASSES_DIR" -type f -name '*.class' -newer "$2" ! -newermt "now" -print -quit 2>/dev/null || true)
  if [ -z "$evidence" ]; then
    fail_evidence "release 编译任务行之后没有本次写出的编译产物（$RELEASE_CLASSES_DIR 下没有比运行起点更新、且时间不在未来的 .class）：任务行可能是合成的，或编译动作没有真正执行"
  fi
  if [ "$(head -c 4 -- "$evidence" | od -An -tx1 | tr -d ' \n')" != "cafebabe" ]; then
    fail_evidence "release 编译产物不是合法的 class 文件（$evidence 开头不是 cafebabe）：取证文件可能是伪造的"
  fi
  printf '[check]   %s：本次执行，编译产物已取证（release 变体可编译）\n' "$task"
}

verify_tests_ran() { # verify_tests_ran <Gradle 输出日志>
  local log=$1 spec task results line counts count executed skipped files total=0 total_executed=0 total_skipped=0
  local -a lines=()
  for spec in "${TEST_SPECS[@]}"; do
    task=${spec%:*}
    results=${spec##*:}
    # 任务行必须恰好出现一次，且不带任何状态后缀（FROM-CACHE、UP-TO-DATE、SKIPPED、NO-SOURCE 或其它）。
    mapfile -t lines < <(grep -E "^> Task :$task( |$)" "$log" || true)
    if [ "${#lines[@]}" -ne 1 ]; then
      if [ "${#lines[@]}" -eq 0 ]; then
        fail_evidence "Gradle 输出里没有测试任务行：$task"
      fi
      fail_evidence "Gradle 输出里测试任务行出现了 ${#lines[@]} 次（应恰好 1 次）：$task"
    fi
    line=${lines[0]}
    if [ "$line" != "> Task :$task" ]; then
      fail_evidence "$task 没有真实执行：任务行是「$line」，结果来自缓存、上一次运行或被跳过，不能算本次通过"
    fi
    files=("$results"/TEST-*.xml)
    if [ "${#files[@]}" -eq 0 ]; then
      fail_evidence "$task 本次没有写出测试结果（$results 里没有 TEST-*.xml）"
    fi
    counts=$(sum_tests "${files[@]}") || fail_evidence "无法读取 $task 的测试结果：$results"
    [[ $counts =~ ^[0-9]+\ [0-9]+\ [0-9]+$ ]] || fail_evidence "无法汇总 $task 的测试结果（得到的是「$counts」）：$results"
    read -r count executed skipped <<< "$counts"
    if [ "$count" -eq 0 ]; then
      fail_evidence "$task 本次写出的结果里没有测试（0 个）"
    fi
    if [ "$executed" -eq 0 ]; then
      fail_evidence "$task 本次写出的测试全部跳过（发现 $count，跳过 $skipped）"
    fi
    printf '[check]   %s：%s 个测试（本次执行）\n' "$task" "$executed"
    printf '[check]     发现 %s，实际执行 %s，跳过 %s\n' "$count" "$executed" "$skipped"
    total=$((total + count))
    total_executed=$((total_executed + executed))
    total_skipped=$((total_skipped + skipped))
  done
  printf '[check]   合计：%s 个测试\n' "$total_executed"
  printf '[check]     发现 %s，实际执行 %s，跳过 %s\n' "$total" "$total_executed" "$total_skipped"
  if [ "$FULL" -eq 1 ]; then
    if [ ! -s "$COVERAGE_XML" ] || [ ! -s "$COVERAGE_HTML" ]; then
      fail_evidence "本次没有生成覆盖率报告：$COVERAGE_XML、$COVERAGE_HTML"
    fi
    local counters
    # 报告级（整个项目合计）的计数排在 XML 最后，取最后一个 LINE 计数。
    counters=$(grep -o '<counter type="LINE" missed="[0-9]*" covered="[0-9]*"/>' "$COVERAGE_XML" | tail -n 1 || true)
    if [ -z "$counters" ]; then fail_evidence "覆盖率报告里没有行覆盖计数：$COVERAGE_XML"; fi
    printf '[check]   覆盖率报告（只记录，不设门槛）：%s\n' "$COVERAGE_XML"
    printf '[check]   行覆盖：%s\n' "$(printf '%s' "$counters" | awk '{
      missed = $0; covered = $0
      sub(/.*missed="/, "", missed); sub(/".*/, "", missed)
      sub(/.*covered="/, "", covered); sub(/".*/, "", covered)
      if (missed + covered > 0) printf "%.2f%%（%s / %s 行）", 100 * covered / (missed + covered), covered, missed + covered
      else print "无法计算（没有可统计的行）" }')"
  fi
}

run_step() { # run_step <名称> <命令> [参数…]：失败时立即以同一退出码结束；日志写不进去也算失败（退出码 5）
  local name=$1
  shift
  local start end rc trc
  local -a ps=()
  STEPS_RUN+=("$name")
  start=$(date +%s)
  printf '\n[check] %s: START\n[check]   工作目录：%s\n[check]   $ ' "$name" "$REPO"
  printf ' %q' "$@"
  printf '\n'
  set +e
  "$@" 2>&1 | tee "$LOG_DIR/$name.log"
  ps=("${PIPESTATUS[@]}")
  set -e
  rc=${ps[0]}
  trc=${ps[1]}
  end=$(date +%s)
  if [ "$rc" -ne 0 ]; then
    printf '[check] %s: FAILED exit=%s (%ss)\n' "$name" "$rc" "$((end - start))"
    if [ "$trc" -ne 0 ]; then
      printf '[check] 该段的日志 %s 没能完整写入（tee 退出 %s），上面的输出可能不完整\n' "$LOG_DIR/$name.log" "$trc"
    fi
    printf '[check] 各段输出与日志：%s\n' "$LOG_DIR"
    if [ -n "${FAIL_HINT:-}" ]; then printf '[check] %s\n' "$FAIL_HINT"; fi
    finish_fail "$name" "$rc"
    exit "$rc"
  fi
  if [ "$trc" -ne 0 ]; then
    printf '[check] %s: RECORD-FAILED exit=%s (%ss)\n' "$name" "$trc" "$((end - start))"
    printf '[check] 该段命令成功，但日志 %s 没能完整写入\n' "$LOG_DIR/$name.log"
    printf '[check] 各段输出与日志：%s\n' "$LOG_DIR"
    finish_fail "$name" 5
    exit 5
  fi
  printf '[check] %s: OK (%ss)\n' "$name" "$((end - start))"
}

for arg in "$@"; do
  case "$arg" in
    --full) FULL=1 ;;
    *) fail_setup "未知参数：$arg（只支持无参数或 --full）" ;;
  esac
done
if [ "$FULL" -eq 1 ]; then
  GRADLE_ARGS+=(:app:compileDebugAndroidTestKotlin :app:assembleDebug :koverXmlReport :koverHtmlReport)
fi

reconcile_self_tests
LOG_DIR=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-check.XXXXXX")

run_step check-selftest bash "$HERE/check_test.sh"
run_step ui-guards bash "$HERE/verify_ui.sh"
run_step architecture-guard bash "$HERE/architecture_guard.sh" --strict
for t in "${RELEASE_SELF_TESTS[@]}"; do
  run_step "${t%.sh}" bash "$HERE/$t"
done
FAIL_HINT='测试报告：app/build/reports/tests/testDebugUnitTest/index.html、sharednew/build/reports/tests/testAndroidHostTest/index.html'
if [ "$FULL" -eq 1 ]; then
  FAIL_HINT+='；覆盖率报告：build/reports/kover/html/index.html'
fi
clear_old_evidence
touch "$LOG_DIR/gradle-start"
run_step gradle-tests ./gradlew "${GRADLE_ARGS[@]}"
verify_tests_ran "$LOG_DIR/gradle-tests.log"
verify_release_compiled "$LOG_DIR/gradle-tests.log" "$LOG_DIR/gradle-start"
FAIL_HINT='Lint 报告：app/build/reports/lint-results-debug.xml、sharednew/build/reports/lint-results-androidMain.xml'
run_step lint-gate bash "$HERE/lint_gate.sh"

rm -rf -- "$LOG_DIR"
printf '\ncheck: PASS (%s)\n' "$(IFS=,; echo "${STEPS_RUN[*]}")"
