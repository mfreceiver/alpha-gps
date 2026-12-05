#!/usr/bin/env bash
# scripts/check.sh 的编排自测（docs/audit-2026-12-plan.md F-E01）。
# 在临时目录搭夹具：入口副本、假 gradlew、同名假子脚本，逐段记录调用参数；
# 不运行真实检查，不联网，不读写仓库。每项检查输出一行，末行汇总。
#   S1   从其它目录调用 → 退出 0，末行 check: PASS，阶段顺序正确，gradlew 只调用一次，
#        两个测试任务后面各紧跟 --rerun，输出两组本次测试数，成功后不保留日志目录
#   S2   连跑两次，两次都调用 gradlew
#   S3   某发版自测退出 17 → 原样退出 17，步骤名与退出码可见，后续不再调用，无 PASS，日志目录保留
#   S4   verify_ui.sh 退出 2 → 原样退出 2，后续不再调用
#   S5   gradlew 退出 1 → 原样退出 1，给出测试报告位置
#   S6   测试任务行带 UP-TO-DATE / FROM-CACHE（退出 0）→ 必须失败
#   S7   结果目录里没有测试 → 必须失败
#   S8   输出里没有测试任务行 → 必须失败
#   S9   缺 verify_ui.sh、缺已登记的自测、多出未登记的自测 → 都必须失败
#   S10  编排自测桩退出 9 → 原样退出 9，后续不再调用
#   S11  PASS 摘要列出已运行的阶段，不包含 Lint
#   mut  变异（入口被改坏后，上面的场景必须出现失败）：
#        m1 吞掉失败；m2 --rerun 只给末任务；m3 去掉「测试真实执行」核对；m4 去掉自测对账；m5 跳过界面守卫
set -uo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
ENTRY=$HERE/check.sh

TMP=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-check-test.XXXXXX") || exit 2
# 排查失败时设 CHECK_TEST_KEEP=1 保留现场（各场景的 out、rc、record）。
cleanup() {
  if [ "${CHECK_TEST_KEEP:-}" = 1 ]; then echo "check_test: 现场保留在 $TMP" >&2; else rm -rf -- "$TMP"; fi
}
trap cleanup EXIT

PASS=0
FAILED=0
QUIET=''
SUITE_COUNT=0
ENTRY_UNDER_TEST=$ENTRY

check() { # check <说明> <断言命令…>
  local desc=$1 verdict
  shift
  if "$@"; then PASS=$((PASS + 1)); verdict='ok  '; else FAILED=$((FAILED + 1)); verdict='FAIL'; fi
  if [ -n "$QUIET" ]; then printf '%s - %s\n' "$verdict" "$desc" >> "$QUIET"; else printf '%s - %s\n' "$verdict" "$desc"; fi
}

# 入口必须按这个顺序调用各段；gradlew 的参数另行核对。
EXPECTED_ORDER='check_test|verify_ui|release_assert_apk_test|release_github_test|release_local_env_test|release_url_guard_test|release_version_code_test|release_version_inject_test|gradlew|'

fake_script() { # fake_script <文件> <夹具根> <记录名>：记录调用参数；<夹具根>/<记录名>.rc 存在时以其中的退出码退出
  local f=$1 r=$2 name=$3
  cat > "$f" <<EOF
#!/usr/bin/env bash
echo "$name \$*" >> "\$CHECK_TEST_RECORD"
[ ! -f "$r/$name.rc" ] || exit "\$(cat "$r/$name.rc")"
exit 0
EOF
  chmod +x "$f"
}

fake_gradlew() { # 假 gradlew：记录参数；用标记文件模拟上次结果、缓存、没写结果、没打印任务行
  local f=$1
  cat > "$f" <<'EOF'
#!/usr/bin/env bash
ROOT=$(dirname -- "$(readlink -f -- "$0")")
echo "gradlew $*" >> "$CHECK_TEST_RECORD"
if [ ! -f "$ROOT/gradlew.no-task-line" ]; then
  shared='' app=''
  [ ! -f "$ROOT/gradlew.cached-shared" ] || shared=' FROM-CACHE'
  [ ! -f "$ROOT/gradlew.stale-app" ] || app=' UP-TO-DATE'
  echo "> Task :sharednew:testAndroidHostTest$shared"
  echo "> Task :app:testDebugUnitTest$app"
fi
if [ ! -f "$ROOT/gradlew.no-xml" ]; then
  d=$ROOT/sharednew/build/test-results/testAndroidHostTest
  mkdir -p "$d"
  printf '<testsuite name="a" tests="3" skipped="0" failures="0" errors="0">\n</testsuite>\n' > "$d/TEST-a.xml"
  d=$ROOT/app/build/test-results/testDebugUnitTest
  mkdir -p "$d"
  printf '<testsuite name="b" tests="2" skipped="0" failures="0" errors="0">\n</testsuite>\n' > "$d/TEST-b.xml"
fi
d=$ROOT/app/build/reports/tests/testDebugUnitTest
mkdir -p "$d"
echo '<html></html>' > "$d/index.html"
[ ! -f "$ROOT/gradlew.rc" ] || exit "$(cat "$ROOT/gradlew.rc")"
exit 0
EOF
  chmod +x "$f"
}

scenario() { # scenario <名字>：在本次套件目录下新建夹具 <SUITE_DIR>/<名字>，输出其路径
  local r=${SUITE_DIR:-$TMP/main}/$1 name
  mkdir -p "$r/scripts" "$r/tmp"
  : > "$r/record"
  cp "$ENTRY_UNDER_TEST" "$r/scripts/check.sh"
  fake_script "$r/scripts/check_test.sh" "$r" check_test
  fake_script "$r/scripts/verify_ui.sh" "$r" verify_ui
  # 这两个自测在真实仓库里由 verify_ui.sh 运行；入口只核对它们已登记且存在。
  for name in ui_style_guard_test ui_motion_guard_test; do
    fake_script "$r/scripts/$name.sh" "$r" "$name"
  done
  for name in release_assert_apk_test release_github_test release_local_env_test \
    release_url_guard_test release_version_code_test release_version_inject_test; do
    fake_script "$r/scripts/$name.sh" "$r" "$name"
  done
  fake_gradlew "$r/gradlew"
  echo "$r"
}

run_entry() { # run_entry <场景目录>：从夹具之外的目录运行入口；输出 → out，退出码 → rc
  local r=$1
  (cd / && CHECK_TEST_RECORD="$r/record" TMPDIR="$r/tmp" bash "$r/scripts/check.sh") > "$r/out" 2>&1
  echo $? > "$r/rc"
}

rc_is() { [ "$(cat "$1/rc")" -eq "$2" ]; }
out_has() { grep -qF -- "$2" "$1/out"; }
out_lacks() { ! grep -qiF -- "$2" "$1/out"; }
no_pass() { ! grep -q '^check: PASS' "$1/out"; }
pass_line() { tail -n 1 "$1/out" | grep -Eq '^check: PASS \([a-z0-9_,-]+\)$'; }
order_is() {
  [ "$(sed -E 's/ +$//; s/^gradlew .*/gradlew/' "$1/record" | tr '\n' '|')" = "$EXPECTED_ORDER" ]
}
gradlew_calls() { [ "$(grep -c '^gradlew ' "$1/record")" -eq "$2" ]; }
record_lines() { [ "$(wc -l < "$1/record")" -eq "$2" ]; }
record_lacks() { ! grep -qF -- "$2" "$1/record"; }
counts_printed() {
  out_has "$1" 'sharednew:testAndroidHostTest：3 个测试（本次执行）' &&
    out_has "$1" 'app:testDebugUnitTest：2 个测试（本次执行）'
}
tmp_empty() { [ -z "$(ls -A "$1/tmp")" ]; }
log_dir_kept() { # 失败时打印的日志目录必须真实存在
  local d
  d=$(sed -n 's/^\[check\] 各段输出与日志：//p' "$1/out" | head -n 1)
  [ -n "$d" ] && [ -d "$d" ]
}
rerun_follows_each_test_task() { # gradlew 的参数里，两个测试任务后面必须紧跟 --rerun（写在整条命令末尾不算）
  local args ok=1
  args=$(grep '^gradlew ' "$1/record" | head -n 1 | cut -d' ' -f2-)
  set -- $args
  while [ $# -gt 0 ]; do
    case "$1" in
      :sharednew:testAndroidHostTest | :app:testDebugUnitTest)
        [ "${2-}" = '--rerun' ] || ok=0
        ;;
    esac
    shift
  done
  [ "$ok" -eq 1 ]
}

scenarios() {
  local r

  r=$(scenario s1)
  run_entry "$r"
  check 'S1 从其它目录调用，退出 0' rc_is "$r" 0
  check 'S1 末行是 check: PASS (阶段列表)' pass_line "$r"
  check 'S1 阶段顺序：编排自测 → 界面守卫 → 发版自测 → gradlew' order_is "$r"
  check 'S1 gradlew 只调用一次' gradlew_calls "$r" 1
  check 'S1 两个测试任务后面各紧跟 --rerun' rerun_follows_each_test_task "$r"
  check 'S1 输出两组本次执行的测试数' counts_printed "$r"
  check 'S1 成功后不保留日志目录' tmp_empty "$r"
  check 'S11 PASS 摘要列出已运行的阶段且不含 Lint' out_lacks "$r" 'lint'

  r=$(scenario s2)
  run_entry "$r"
  run_entry "$r"
  check 'S2 连跑两次，两次都调用 gradlew' gradlew_calls "$r" 2
  check 'S2 第二次仍然退出 0' rc_is "$r" 0

  r=$(scenario s3)
  echo 17 > "$r/release_url_guard_test.rc"
  run_entry "$r"
  check 'S3 自测退出 17 → 入口退出 17' rc_is "$r" 17
  check 'S3 失败的步骤名与退出码可见' out_has "$r" '[check] release_url_guard_test: FAILED exit=17'
  check 'S3 失败后不再调用后面的阶段' out_lacks "$r" 'release_version_code_test'
  check 'S3 没有最终 PASS' no_pass "$r"
  check 'S3 保留日志目录并打印位置' log_dir_kept "$r"

  r=$(scenario s4)
  echo 2 > "$r/verify_ui.rc"
  run_entry "$r"
  check 'S4 界面守卫退出 2 → 入口退出 2' rc_is "$r" 2
  check 'S4 之后不再调用发版自测' out_lacks "$r" 'release_assert_apk_test'
  check 'S4 没有最终 PASS' no_pass "$r"

  r=$(scenario s5)
  echo 1 > "$r/gradlew.rc"
  run_entry "$r"
  check 'S5 gradlew 退出 1 → 入口退出 1' rc_is "$r" 1
  check 'S5 给出测试报告位置' out_has "$r" 'app/build/reports/tests/testDebugUnitTest/index.html'
  check 'S5 没有最终 PASS' no_pass "$r"

  r=$(scenario s6a)
  touch "$r/gradlew.stale-app"
  run_entry "$r"
  check 'S6 app 测试任务是 UP-TO-DATE（退出 0）→ 入口失败' rc_is "$r" 4
  check 'S6 说明测试没有真实执行' out_has "$r" '没有真实执行'

  r=$(scenario s6b)
  touch "$r/gradlew.cached-shared"
  run_entry "$r"
  check 'S6 sharednew 测试任务来自缓存（退出 0）→ 入口失败' rc_is "$r" 4
  check 'S6 没有最终 PASS' no_pass "$r"

  r=$(scenario s7)
  touch "$r/gradlew.no-xml"
  run_entry "$r"
  check 'S7 结果目录里没有测试 → 入口失败' rc_is "$r" 4
  check 'S7 说明结果里没有测试' out_has "$r" '没有测试'

  r=$(scenario s8)
  touch "$r/gradlew.no-task-line"
  run_entry "$r"
  check 'S8 输出里没有测试任务行 → 入口失败' rc_is "$r" 4
  check 'S8 说明缺少任务行' out_has "$r" '没有测试任务行'

  r=$(scenario s9a)
  rm "$r/scripts/verify_ui.sh"
  run_entry "$r"
  check 'S9 缺 verify_ui.sh → 入口失败' rc_is "$r" 3
  check 'S9 指出缺少的脚本' out_has "$r" 'verify_ui.sh'

  r=$(scenario s9b)
  rm "$r/scripts/release_url_guard_test.sh"
  run_entry "$r"
  check 'S9 缺已登记的自测 → 入口失败' rc_is "$r" 3
  check 'S9 指出缺少的自测' out_has "$r" 'release_url_guard_test.sh'
  check 'S9 没有最终 PASS' no_pass "$r"

  r=$(scenario s9c)
  fake_script "$r/scripts/release_new_test.sh" "$r" release_new_test
  run_entry "$r"
  check 'S9 多出未登记的自测 → 入口失败' rc_is "$r" 3
  check 'S9 指出未登记的自测' out_has "$r" 'release_new_test.sh'
  check 'S9 未登记的自测不会被直接运行' record_lacks "$r" 'release_new_test'

  r=$(scenario s10)
  echo 9 > "$r/check_test.rc"
  run_entry "$r"
  check 'S10 编排自测退出 9 → 入口退出 9' rc_is "$r" 9
  check 'S10 之后不再调用任何阶段' record_lines "$r" 1
  check 'S10 没有最终 PASS' no_pass "$r"
}

suite_failures() { # suite_failures <入口>：对一个入口运行全部场景（各自独立的夹具目录），输出失败的断言数
  local before=$FAILED before_pass=$PASS n
  SUITE_DIR=$TMP/suite-$((SUITE_COUNT += 1))
  ENTRY_UNDER_TEST=$1
  scenarios
  n=$((FAILED - before))
  # 变异套件里的断言结果只用于判断「变异是否被发现」，不计入本次自测的总数。
  PASS=$before_pass
  FAILED=$before
  echo "$n"
}

mutate() { # mutate <编号> <说明> <sed 表达式>：入口被改坏后，场景套件必须出现失败
  local id=$1 desc=$2 expr=$3 r
  SUITE_DIR=$TMP/mut-$1
  r=$(scenario entry)
  sed -e "$expr" "$ENTRY" > "$r/scripts/check.sh"
  if cmp -s "$ENTRY" "$r/scripts/check.sh"; then
    check "$id 变异没有改动入口（sed 表达式需更新）：$desc" false
    return
  fi
  QUIET=$r/suite.log suite_failures "$r/scripts/check.sh" > "$r/failures"
  QUIET=''
  if [ "$(cat "$r/failures")" -eq 0 ]; then
    check "$id 变异被发现：$desc" false
    grep '^FAIL' "$r/suite.log" | sed 's/^/        /' || true
  else
    check "$id 变异被发现：$desc" true
  fi
}

scenarios
mutate m1 '吞掉某段的失败' 's/^    exit "\$rc"$/    :/'
mutate m2 '--rerun 只给整条命令的最后一个任务' \
  's/:sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun/:sharednew:testAndroidHostTest :app:testDebugUnitTest --rerun/'
mutate m3 '去掉「测试真实执行」核对' 's/^verify_tests_ran /true # /'
mutate m4 '去掉自测对账' 's/^reconcile_self_tests$/true/'
mutate m5 '跳过界面守卫' 's/^run_step ui-guards /true run_step ui-guards /'

printf 'check_test: %s passed, %s failed\n' "$PASS" "$FAILED"
[ "$FAILED" -eq 0 ]
