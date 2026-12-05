#!/usr/bin/env bash
# 本机统一检查入口（docs/audit-2026-12-plan.md F-E01）。
#
# 从仓库根或任意目录运行：scripts/check.sh。依次运行下面四段，任一段失败立即以该段的退出码结束；
# 全部成功时末行是 "check: PASS (…)"，括号里列出本次实际运行的阶段。
#   1. check-selftest      本入口的编排自测 scripts/check_test.sh（临时目录夹具，不跑真实检查）
#   2. ui-guards           scripts/verify_ui.sh（两个严格守卫 + 两个守卫自测）
#   3. release-*-test      发版脚本的离线自测（下面显式列名）
#   4. gradle-tests        一次 Gradle 调用：两个测试任务各带任务选项 --rerun，其余任务可增量
# 之后核对两个测试任务本次确实执行（不是从缓存或上次结果恢复），并从本次结果 XML 汇总测试数。
#
# 只做本机检查：不发布、不改版本、不读取签名口令、不需要手机。
# 未包含：Lint、设备测试、真机冒烟（后两项见 SMOKE_TESTS.md）。
# 退出码：某段失败 = 该段的退出码；3 = 入口配置有误（缺脚本、自测未登记）；4 = 测试被静默跳过。
# 改动本脚本后运行：bash scripts/check_test.sh
set -euo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
REPO=$(cd -- "$HERE/.." && pwd)
cd "$REPO"

# 发版脚本的离线自测：显式列名，逐个运行。目录里出现没登记的 *_test.sh 时，下面的对账会失败。
RELEASE_SELF_TESTS=(
  release_assert_apk_test.sh
  release_github_test.sh
  release_local_env_test.sh
  release_url_guard_test.sh
  release_version_code_test.sh
  release_version_inject_test.sh
)
# 不在本入口直接运行的自测：check_test.sh 由第 1 段运行，两个守卫自测由 verify_ui.sh 运行。
SELF_TESTS_ELSEWHERE=(
  check_test.sh
  ui_style_guard_test.sh
  ui_motion_guard_test.sh
)

# 测试任务与各自的结果目录。
TEST_SPECS=(
  'sharednew:testAndroidHostTest:sharednew/build/test-results/testAndroidHostTest'
  'app:testDebugUnitTest:app/build/test-results/testDebugUnitTest'
)

LOG_DIR=''
STEPS_RUN=()
FAIL_HINT=''

fail_setup() { # 入口配置有误：固定退出码 3
  printf '[check] FAIL: %s\n' "$*" >&2
  exit 3
}

reconcile_self_tests() {
  # 每个 *_test.sh 都必须被登记，每个登记的名字都必须存在；新加自测而忘了登记时在这里失败。
  local f name listed
  while IFS= read -r f; do
    name=${f##*/}
    listed=0
    for g in "${RELEASE_SELF_TESTS[@]}" "${SELF_TESTS_ELSEWHERE[@]}"; do
      if [ "$g" = "$name" ]; then listed=1; fi
    done
    [ "$listed" -eq 1 ] || fail_setup "scripts/$name 没有登记进统一检查（RELEASE_SELF_TESTS 或 SELF_TESTS_ELSEWHERE）"
  done < <(find "$HERE" -maxdepth 1 -type f -name '*_test.sh' | LC_ALL=C sort)
  for g in "${RELEASE_SELF_TESTS[@]}" "${SELF_TESTS_ELSEWHERE[@]}"; do
    [ -f "$HERE/$g" ] || fail_setup "登记的自测不存在：scripts/$g"
  done
  [ -f "$HERE/verify_ui.sh" ] || fail_setup "缺少 scripts/verify_ui.sh"
  [ -f "$REPO/gradlew" ] || fail_setup "缺少 gradlew"
}

sum_tests() { # sum_tests <结果目录>：汇总 XML 里每个 <testsuite … tests="N"> 的 N
  cat "$1"/TEST-*.xml 2>/dev/null \
    | tr '\n' ' ' \
    | { grep -o '<testsuite [^>]*' || true; } \
    | { grep -o ' tests="[0-9]*"' || true; } \
    | { grep -o '[0-9]*' || true; } \
    | awk '{ s += $1 } END { print s + 0 }'
}

verify_tests_ran() { # verify_tests_ran <gradle 输出>：两个测试任务必须本次真实执行，且结果里有测试
  local log=$1 spec task results line count
  for spec in "${TEST_SPECS[@]}"; do
    task=${spec%:*}
    results=${spec##*:}
    line=$(grep -E "^> Task :${task}( |$)" "$log" | tail -n 1 || true)
    [ -n "$line" ] || fail_skipped "Gradle 输出里没有测试任务行：$task"
    case "$line" in
      *FROM-CACHE* | *UP-TO-DATE* | *SKIPPED* | *NO-SOURCE*)
        fail_skipped "$task 没有真实执行（${line#> Task }）：结果来自缓存或上一次运行，不能算本次通过"
        ;;
    esac
    count=$(sum_tests "$results" || true)
    [ "$count" -gt 0 ] || fail_skipped "$task 的结果目录里没有测试：$results"
    printf '[check]   %s：%s 个测试（本次执行）\n' "$task" "$count"
  done
}

fail_skipped() { # 测试被静默跳过：固定退出码 4
  printf '[check] FAIL: %s\n' "$*" >&2
  printf '[check] 日志：%s\n' "$LOG_DIR" >&2
  exit 4
}

run_step() { # run_step <名称> <命令> [参数…]：失败时立即以同一退出码结束
  local name=$1
  shift
  local start end rc
  STEPS_RUN+=("$name")
  start=$(date +%s)
  printf '\n[check] %s: START\n[check]   $ %s\n' "$name" "${*//$REPO\//}"
  set +e
  "$@" 2>&1 | tee "$LOG_DIR/$name.log"
  rc=${PIPESTATUS[0]}
  set -e
  end=$(date +%s)
  if [ "$rc" -ne 0 ]; then
    printf '[check] %s: FAILED exit=%s (%ss)\n' "$name" "$rc" "$((end - start))"
    printf '[check] 各段输出与日志：%s\n' "$LOG_DIR"
    if [ -n "${FAIL_HINT:-}" ]; then printf '[check] %s\n' "$FAIL_HINT"; fi
    exit "$rc"
  fi
  printf '[check] %s: OK (%ss)\n' "$name" "$((end - start))"
}

reconcile_self_tests
LOG_DIR=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-check.XXXXXX")

run_step check-selftest bash "$HERE/check_test.sh"
run_step ui-guards bash "$HERE/verify_ui.sh"
for t in "${RELEASE_SELF_TESTS[@]}"; do
  run_step "${t%.sh}" bash "$HERE/$t"
done
FAIL_HINT='测试报告（如有）：app/build/reports/tests/testDebugUnitTest/index.html、sharednew/build/reports/tests/testAndroidHostTest/index.html'
run_step gradle-tests ./gradlew --no-daemon --console=plain :sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun :app:compileDebugAndroidTestKotlin :app:assembleDebug
verify_tests_ran "$LOG_DIR/gradle-tests.log"

rm -rf -- "$LOG_DIR"
printf '\ncheck: PASS (%s)\n' "$(IFS=,; echo "${STEPS_RUN[*]}")"
