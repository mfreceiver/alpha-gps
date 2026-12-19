#!/usr/bin/env bash
# scripts/check.sh 的编排自测：在临时目录里搭一个假仓库（入口副本、按参数行事的假 gradlew、同名的假子脚本），
# 确认入口该通过时通过，该失败时以约定的退出码和末行失败。不运行任何真实检查。
#
# 场景（每行一个 check）：
#   S1   正常路径：从别的目录运行，退出 0，末行与阶段清单精确相符，假 gradlew 的参数正确，测试数与覆盖率被打印
#   S2   连续运行两次：两次都要求 gradlew 产出本次结果；第二次不产出结果文件时退出 4（不能拿上一次的结果充数）
#   S3   上一次留下的旧结果文件：入口运行前先清掉，本次没写出结果仍然失败
#   S4   某个发版自测退出 17：入口退出 17，后面的步骤不再运行，日志目录保留且里面有该段输出
#   S5   verify_ui.sh 退出 2 / architecture_guard.sh 退出 1 / check_test.sh 退出 9 / gradlew 退出 17：原样返回，末行标明是哪一段
#   S6   测试任务带状态后缀（FROM-CACHE、UP-TO-DATE、SKIPPED、NO-SOURCE）或任务行缺失/重复：退出 4；
#        release 编译任务（:app:compileReleaseKotlin）FROM-CACHE、任务行缺失或重复、任务行后没有本次写出的编译产物：退出 4
#   S7   本次没有结果文件、结果里 0 个测试、结果文件读不了：退出 4
#   S8   本次没有覆盖率报告（第一次就没生成；或第二次沿用上一次的）：退出 4
#   S9   自测对账：多出没登记的自测、登记的自测不存在、未登记或失效的符号链接、scripts 目录读不了、缺 verify_ui.sh、architecture_guard.sh 或 gradlew：退出 3
#   S10  日志写不进去：命令成功也算失败（退出 5）；命令失败时先报命令的退出码，同时说明日志不完整
#   变异 m1–m16：把入口副本改坏一处，对应的场景必须变成失败（证明这些场景真的在守着）
# 运行：bash scripts/check_test.sh。设置 CHECK_TEST_KEEP=1 可保留现场（路径在输出末尾）。
set -uo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
ENTRY=$HERE/check.sh
[ -f "$ENTRY" ] || { echo "check_test: 找不到 scripts/check.sh" >&2; exit 2; }

TMP=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-check-test.XXXXXX") || { echo "check_test: 无法创建临时目录" >&2; exit 2; }
KEEP=${CHECK_TEST_KEEP:-}
cleanup() {
  [ -n "${TMP:-}" ] || return 0
  if [ -n "$KEEP" ]; then echo "check_test: 现场保留在 $TMP"; else rm -rf -- "$TMP"; fi
}
trap cleanup EXIT

PASS=0
FAILED=0
SCEN=''
OUT=''
RC=0

check() { # check <描述> <断言命令…>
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

# ---------- 夹具 ----------

fake_script() { # fake_script <文件名> [退出码]：在夹具的 scripts/ 下放一个同名假脚本，调用会记进 record
  local f=$SCEN/scripts/$1
  printf '#!/usr/bin/env bash\necho "fake %s ran"\necho "%s args: $*" >> "$(dirname -- "$0")/../record"\nexit %s\n' \
    "$1" "$1" "${2:-0}" > "$f"
  chmod +x "$f"
}

write_fake_gradlew() { # 假 gradlew：按参数里的任务打印任务行、写出结果文件；行为由同目录下的标记文件控制
  cat > "$TMP/fake-gradlew" <<'GW'
#!/usr/bin/env bash
ROOT=$(dirname -- "$(readlink -f -- "$0")")
echo "gradlew $*" >> "$ROOT/record"
ran=0; [ ! -f "$ROOT/gradlew.ran" ] || ran=1
xml=1
[ ! -f "$ROOT/gradlew.no-xml" ] || xml=0
{ [ "$ran" -eq 0 ] || [ ! -f "$ROOT/gradlew.no-xml-second-run" ]; } || xml=0
suffix() {
  case "$1" in
    :sharednew:testAndroidHostTest)
      [ ! -f "$ROOT/gradlew.cached-shared" ] || { echo ' FROM-CACHE'; return; }
      [ ! -f "$ROOT/gradlew.skipped-shared" ] || { echo ' SKIPPED'; return; } ;;
    :app:testDebugUnitTest)
      [ ! -f "$ROOT/gradlew.stale-app" ] || { echo ' UP-TO-DATE'; return; }
      [ ! -f "$ROOT/gradlew.nosource-app" ] || { echo ' NO-SOURCE'; return; } ;;
    :app:compileReleaseKotlin)
      [ ! -f "$ROOT/gradlew.cached-release" ] || { echo ' FROM-CACHE'; return; } ;;
  esac
  echo ''
}
result_dir() {
  case "$1" in
    :sharednew:testAndroidHostTest) echo "$ROOT/sharednew/build/test-results/testAndroidHostTest" ;;
    :app:testDebugUnitTest) echo "$ROOT/app/build/test-results/testDebugUnitTest" ;;
  esac
}
tests() {
  if [ "$1" = :sharednew:testAndroidHostTest ]; then echo 3
  elif [ -f "$ROOT/gradlew.zero-app" ]; then echo 0
  else echo 2; fi
}
for a in "$@"; do
  case "$a" in
    :sharednew:testAndroidHostTest | :app:testDebugUnitTest)
      if [ ! -f "$ROOT/gradlew.no-task-line" ]; then
        line="> Task :${a#:}$(suffix "$a")"
        echo "$line"
        [ ! -f "$ROOT/gradlew.dup-task-line" ] || echo "$line"
      fi
      if [ "$xml" -eq 1 ]; then
        d=$(result_dir "$a"); mkdir -p "$d"
        f="$d/TEST-fake.xml"
        printf '<testsuite name="fake" tests="%s" skipped="0" failures="0" errors="0">\n<testcase name="a" classname="fake"/>\n</testsuite>\n' "$(tests "$a")" > "$f"
        if [ "$a" = :app:testDebugUnitTest ] && [ -f "$ROOT/gradlew.unreadable-app" ]; then chmod 000 "$f"; fi
      fi ;;
    :app:compileReleaseKotlin)
      if [ ! -f "$ROOT/gradlew.no-release-line" ]; then
        line="> Task :${a#:}$(suffix "$a")"
        echo "$line"
        [ ! -f "$ROOT/gradlew.dup-release-line" ] || echo "$line"
        if [ ! -f "$ROOT/gradlew.no-compiler-evidence" ]; then
          d="$ROOT/app/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"
          mkdir -p "$d"
          if [ -f "$ROOT/gradlew.bad-class-magic" ]; then
            printf 'fake\n' > "$d/Fake.class"
          else
            printf '\xca\xfe\xba\xbe\x00\x00\x00\x34' > "$d/Fake.class"
          fi
        fi
      fi ;;
    :koverXmlReport | :koverHtmlReport)
      if [ ! -f "$ROOT/gradlew.no-kover" ] && { [ "$ran" -eq 0 ] || [ ! -f "$ROOT/gradlew.stale-kover-second-run" ]; }; then
        echo "> Task :${a#:}"
        mkdir -p "$ROOT/build/reports/kover/html"
        printf '<?xml version="1.0" encoding="UTF-8"?>\n<report name="fake">\n<counter type="INSTRUCTION" missed="1" covered="1"/>\n<counter type="BRANCH" missed="1" covered="1"/>\n<counter type="LINE" missed="7634" covered="19962"/>\n</report>\n' > "$ROOT/build/reports/kover/report.xml"
        printf '<html><body>kover</body></html>\n' > "$ROOT/build/reports/kover/html/index.html"
      fi ;;
  esac
done
touch "$ROOT/gradlew.ran"
[ ! -f "$ROOT/gradlew.rc" ] || exit "$(cat "$ROOT/gradlew.rc")"
exit 0
GW
  chmod +x "$TMP/fake-gradlew"
}

scenario() { # scenario <名称>：建立夹具目录（入口副本 + 假脚本），之后 run_entry 在里面运行
  SCEN=$TMP/$1
  rm -rf -- "$SCEN"
  mkdir -p "$SCEN/scripts" "$SCEN/tmp"
  cp -- "$ENTRY" "$SCEN/scripts/check.sh"
  cp -- "$TMP/fake-gradlew" "$SCEN/gradlew"
  local s
  for s in check_test.sh ui_style_guard_test.sh ui_motion_guard_test.sh ui_style_guard.sh ui_motion_guard.sh verify_ui.sh architecture_guard.sh \
      architecture_guard_test.sh device_test_results_guard_test.sh git_hooks_test.sh lint_gate.sh lint_gate_test.sh release_assert_apk_test.sh release_fingerprint_scan_test.sh release_github_test.sh release_local_env_test.sh release_url_guard_test.sh \
      release_version_code_test.sh release_version_inject_test.sh revoke_background_location_for_device_tests_test.sh sandbox_git_hermetic_test.sh; do
    fake_script "$s" 0
  done
}

run_entry() { # 运行夹具里的入口：从别的目录调用，stdout 与 stderr 合并写到 $OUT
  OUT=$SCEN/out
  ( cd / && TMPDIR="$SCEN/tmp" "$SCEN/scripts/check.sh" ) > "$OUT" 2>&1
  RC=$?
}

patch_entry() { # patch_entry <旧文本> <新文本>：对夹具里的入口副本做一次字面替换；旧文本必须存在
  local old=$1 new=$2 text
  text=$(<"$SCEN/scripts/check.sh")
  [[ $text == *"$old"* ]] || { echo "    补丁找不到文本：$old" >&2; return 1; }
  text=${text//"$old"/"$new"}
  printf '%s\n' "$text" > "$SCEN/scripts/check.sh"
}

# ---------- 断言 ----------

rc_is() { [ "$RC" -eq "$1" ]; }
out_has() { grep -qE -- "$1" "$OUT"; }
out_lacks() { ! grep -qE -- "$1" "$OUT"; }
last_is() { [[ $(tail -n 1 "$OUT") =~ $1 ]]; }
no_pass() { ! grep -q '^check: PASS' "$OUT"; }
tmp_empty() { [ -z "$(ls -A "$SCEN/tmp")" ]; }
kept_log_dir() { KEPT=$(ls -d "$SCEN"/tmp/alphagps-check.* 2>/dev/null | head -n 1); [ -n "$KEPT" ] && [ -d "$KEPT" ]; }
record_count() { [ "$(grep -c -- "^$1 " "$SCEN/record" 2>/dev/null)" -eq "$2" ]; }
record_lacks() { ! grep -q -- "^$1 " "$SCEN/record" 2>/dev/null; }
record_order_is() { # record_order_is <按顺序的名字…>：record 里每行第一个词必须恰好是这个序列
  local expected="$*" got
  got=$(awk '{print $1}' "$SCEN/record" 2>/dev/null | tr '\n' ' ')
  got=${got% }
  [ "$got" = "$expected" ]
}
gradle_args() { # 把 record 里 gradlew 那一行的参数读进 GARGS
  local line
  line=$(grep '^gradlew ' "$SCEN/record" | head -n 1)
  [ -n "$line" ] || return 1
  read -r -a GARGS <<< "${line#gradlew }"
}
has_arg() { local a; for a in ${GARGS+"${GARGS[@]}"}; do [ "$a" = "$1" ] && return 0; done; return 1; }
arg_followed_by() { # arg_followed_by <任务> <选项>：该任务在 gradlew 参数里恰好出现一次，且后面紧跟该选项
  local task=$1 opt=$2 i n=0 ok=0
  for i in ${GARGS+"${!GARGS[@]}"}; do
    if [ "${GARGS[$i]}" = "$task" ]; then
      n=$((n + 1))
      if [ $((i + 1)) -lt ${#GARGS[@]} ] && [ "${GARGS[$((i + 1))]}" = "$opt" ]; then ok=1; fi
    fi
  done
  [ "$n" -eq 1 ] && [ "$ok" -eq 1 ]
}
gradle_args_ok() {
  gradle_args && arg_followed_by :sharednew:testAndroidHostTest --rerun && arg_followed_by :app:testDebugUnitTest --rerun \
    && arg_followed_by :app:compileReleaseKotlin --rerun \
    && has_arg :app:assembleDebug && has_arg :app:compileDebugAndroidTestKotlin \
    && has_arg :koverXmlReport && has_arg :koverHtmlReport
}
evidence_fail() { # 退出 4，末行指明是测试证据的问题
  rc_is 4 && last_is '^check: FAIL \(gradle-tests exit=4\)$' && no_pass
}
setup_fail() { # 退出 3，末行指明是入口配置的问题
  rc_is 3 && last_is '^check: FAIL \(setup exit=3\)$' && no_pass
}

PASS_LINE='^check: PASS \(check-selftest,ui-guards,architecture-guard,architecture_guard_test,device_test_results_guard_test,git_hooks_test,lint_gate_test,release_assert_apk_test,release_fingerprint_scan_test,release_github_test,release_local_env_test,release_url_guard_test,release_version_code_test,release_version_inject_test,revoke_background_location_for_device_tests_test,sandbox_git_hermetic_test,gradle-tests,lint-gate\)$'
ORDER='check_test.sh verify_ui.sh architecture_guard.sh architecture_guard_test.sh device_test_results_guard_test.sh git_hooks_test.sh lint_gate_test.sh release_assert_apk_test.sh release_fingerprint_scan_test.sh release_github_test.sh release_local_env_test.sh release_url_guard_test.sh release_version_code_test.sh release_version_inject_test.sh revoke_background_location_for_device_tests_test.sh sandbox_git_hermetic_test.sh gradlew lint_gate.sh'

# ---------- 场景：每个函数 setup 建夹具，assert 断言 ----------

s1() {
  if [ "$1" = setup ]; then scenario s1; return; fi
  rc_is 0 && last_is "$PASS_LINE" && out_lacks 'check: FAIL' \
    && out_has '^\[check\]   sharednew:testAndroidHostTest：3 个测试（本次执行）$' \
    && out_has '^\[check\]   app:testDebugUnitTest：2 个测试（本次执行）$' \
    && out_has '^\[check\]   合计：5 个测试$' \
    && out_has '^\[check\]   :app:compileReleaseKotlin：本次执行，编译产物已取证（release 变体可编译）$' \
    && out_has '^\[check\]   行覆盖：72\.34%（19962 / 27596 行）$' \
    && record_order_is $ORDER && record_count gradlew 1 && gradle_args_ok && tmp_empty
}

s1b() { # 从夹具根目录用相对路径运行
  if [ "$1" = setup ]; then scenario s1b; return; fi
  rc_is 0 && last_is "$PASS_LINE"
}
run_s1b() { # run_s1b：s1b 的运行方式不同（相对路径），所以单独写运行函数
  local rc
  s1b setup
  OUT=$SCEN/out
  ( cd "$SCEN" && TMPDIR="$SCEN/tmp" scripts/check.sh ) > "$OUT" 2>&1
  RC=$?
  s1b assert
  rc=$?
  BASELINE[s1b]=$rc
  return $rc
}

s3() { # 运行前留有上一次的旧结果与旧报告，本次 gradlew 什么都不写
  if [ "$1" = setup ]; then
    scenario s3
    mkdir -p "$SCEN/sharednew/build/test-results/testAndroidHostTest" "$SCEN/app/build/test-results/testDebugUnitTest" "$SCEN/build/reports/kover/html"
    printf '<testsuite name="old" tests="9" skipped="0" failures="0" errors="0">\n</testsuite>\n' > "$SCEN/sharednew/build/test-results/testAndroidHostTest/TEST-old.xml"
    cp "$SCEN/sharednew/build/test-results/testAndroidHostTest/TEST-old.xml" "$SCEN/app/build/test-results/testDebugUnitTest/TEST-old.xml"
    echo '<report/>' > "$SCEN/build/reports/kover/report.xml"
    echo '<html/>' > "$SCEN/build/reports/kover/html/index.html"
    touch "$SCEN/gradlew.no-xml" "$SCEN/gradlew.no-kover"
    return
  fi
  evidence_fail && out_has '本次没有写出测试结果' \
    && [ ! -e "$SCEN/app/build/test-results/testDebugUnitTest/TEST-old.xml" ] \
    && [ ! -e "$SCEN/build/reports/kover/report.xml" ]
}

s4() { # 发版自测退出 17
  if [ "$1" = setup ]; then
    scenario s4
    fake_script release_url_guard_test.sh 17
    return
  fi
  rc_is 17 && last_is '^check: FAIL \(release_url_guard_test exit=17\)$' && no_pass \
    && out_has '^\[check\] release_url_guard_test: FAILED exit=17 \([0-9]+s\)$' \
    && record_order_is 'check_test.sh verify_ui.sh architecture_guard.sh architecture_guard_test.sh device_test_results_guard_test.sh git_hooks_test.sh lint_gate_test.sh release_assert_apk_test.sh release_fingerprint_scan_test.sh release_github_test.sh release_local_env_test.sh release_url_guard_test.sh' \
    && kept_log_dir && grep -q '^fake release_url_guard_test.sh ran$' "$KEPT/release_url_guard_test.log" \
    && grep -q '^fake verify_ui.sh ran$' "$KEPT/ui-guards.log" \
    && out_has "各段输出与日志：$KEPT\$"
}

s5a() { # verify_ui.sh 退出 2
  if [ "$1" = setup ]; then scenario s5a; fake_script verify_ui.sh 2; return; fi
  rc_is 2 && last_is '^check: FAIL \(ui-guards exit=2\)$' && no_pass && record_lacks gradlew
}

s5b() { # 编排自测退出 9
  if [ "$1" = setup ]; then scenario s5b; fake_script check_test.sh 9; return; fi
  rc_is 9 && last_is '^check: FAIL \(check-selftest exit=9\)$' && no_pass && record_lacks verify_ui.sh && record_lacks gradlew
}

s5d() { # 架构守卫退出 1：原样返回，带 --strict 调用，后面的离线自测与 gradlew 都不跑
  if [ "$1" = setup ]; then scenario s5d; fake_script architecture_guard.sh 1; return; fi
  rc_is 1 && last_is '^check: FAIL \(architecture-guard exit=1\)$' && no_pass \
    && record_order_is 'check_test.sh verify_ui.sh architecture_guard.sh' \
    && grep -q '^architecture_guard.sh args: --strict$' "$SCEN/record"
}

s5c() { # gradlew 退出 17
  if [ "$1" = setup ]; then scenario s5c; echo 17 > "$SCEN/gradlew.rc"; return; fi
  rc_is 17 && last_is '^check: FAIL \(gradle-tests exit=17\)$' && no_pass && kept_log_dir \
    && grep -q '^> Task :app:testDebugUnitTest$' "$KEPT/gradle-tests.log" \
    && out_has 'testDebugUnitTest/index\.html' \
    && record_lacks lint_gate.sh
}
s5e() { # lint_gate.sh 退出 1：原样返回，末行标明 lint-gate
  if [ "$1" = setup ]; then scenario s5e; fake_script lint_gate.sh 1; return; fi
  rc_is 1 && last_is '^check: FAIL \(lint-gate exit=1\)$' && no_pass \
    && kept_log_dir && grep -q '^fake lint_gate.sh ran$' "$KEPT/lint-gate.log" \
    && out_has 'lint-results-androidMain\.xml'
}

s6a() { [ "$1" = setup ] && { scenario s6a; touch "$SCEN/gradlew.cached-shared"; return; }; evidence_fail && out_has '没有真实执行：任务行是「> Task :sharednew:testAndroidHostTest FROM-CACHE」'; }
s6b() { [ "$1" = setup ] && { scenario s6b; touch "$SCEN/gradlew.stale-app"; return; }; evidence_fail && out_has '没有真实执行：任务行是「> Task :app:testDebugUnitTest UP-TO-DATE」'; }
s6c() { [ "$1" = setup ] && { scenario s6c; touch "$SCEN/gradlew.skipped-shared"; return; }; evidence_fail && out_has '没有真实执行：任务行是「> Task :sharednew:testAndroidHostTest SKIPPED」'; }
s6d() { [ "$1" = setup ] && { scenario s6d; touch "$SCEN/gradlew.nosource-app"; return; }; evidence_fail && out_has '没有真实执行：任务行是「> Task :app:testDebugUnitTest NO-SOURCE」'; }
s6e() { [ "$1" = setup ] && { scenario s6e; touch "$SCEN/gradlew.no-task-line"; return; }; evidence_fail && out_has '没有测试任务行'; }
s6f() { [ "$1" = setup ] && { scenario s6f; touch "$SCEN/gradlew.dup-task-line"; return; }; evidence_fail && out_has '出现了 2 次'; }
s6g() { [ "$1" = setup ] && { scenario s6g; touch "$SCEN/gradlew.cached-release"; return; }; evidence_fail && out_has '没有真实执行：任务行是「> Task :app:compileReleaseKotlin FROM-CACHE」'; }
s6h() { [ "$1" = setup ] && { scenario s6h; touch "$SCEN/gradlew.no-release-line"; return; }; evidence_fail && out_has '没有 release 编译任务行'; }
s6i() { [ "$1" = setup ] && { scenario s6i; touch "$SCEN/gradlew.dup-release-line"; return; }; evidence_fail && out_has 'release 编译任务行出现了 2 次'; }
s6j() { [ "$1" = setup ] && { scenario s6j; touch "$SCEN/gradlew.no-compiler-evidence"; return; }; evidence_fail && out_has '没有本次写出的编译产物'; }
s6k() { [ "$1" = setup ] && { scenario s6k; touch "$SCEN/gradlew.bad-class-magic"; return; }; evidence_fail && out_has '不是合法的 class 文件'; }

s7a() { [ "$1" = setup ] && { scenario s7a; touch "$SCEN/gradlew.no-xml"; return; }; evidence_fail && out_has '本次没有写出测试结果'; }
s7b() { [ "$1" = setup ] && { scenario s7b; touch "$SCEN/gradlew.zero-app"; return; }; evidence_fail && out_has '没有测试（0 个）'; }
s7c() { [ "$1" = setup ] && { scenario s7c; touch "$SCEN/gradlew.unreadable-app"; return; }; evidence_fail && out_has '无法读取'; }

s8a() { [ "$1" = setup ] && { scenario s8a; touch "$SCEN/gradlew.no-kover"; return; }; evidence_fail && out_has '没有生成覆盖率报告'; }

s9a() { [ "$1" = setup ] && { scenario s9a; rm "$SCEN/scripts/release_url_guard_test.sh"; return; }; setup_fail && out_has '登记的自测不存在：scripts/release_url_guard_test\.sh'; }
s9b() { [ "$1" = setup ] && { scenario s9b; fake_script release_new_test.sh 0; return; }; setup_fail && out_has '没有登记进统一检查'; }
s9c() { [ "$1" = setup ] && { scenario s9c; ln -s release_url_guard_test.sh "$SCEN/scripts/zz_link_test.sh"; return; }; setup_fail && out_has '没有登记进统一检查'; }
s9d() { [ "$1" = setup ] && { scenario s9d; ln -s nowhere "$SCEN/scripts/zz_dangling_test.sh"; return; }; setup_fail && out_has '失效的符号链接'; }
s9e() { # scripts 目录读不了：连入口自己都无法启动。无论以哪种方式失败，都必须是非零退出且没有 PASS
  if [ "$1" = setup ]; then
    scenario s9e
    chmod 000 "$SCEN/scripts"
    return
  fi
  local rc=$RC
  chmod 755 "$SCEN/scripts"
  [ "$rc" -ne 0 ] && no_pass
}
s9f() { [ "$1" = setup ] && { scenario s9f; rm "$SCEN/scripts/verify_ui.sh"; return; }; setup_fail && out_has '缺少 scripts/verify_ui\.sh'; }
s9i() { [ "$1" = setup ] && { scenario s9i; rm "$SCEN/scripts/architecture_guard.sh"; return; }; setup_fail && out_has '缺少 scripts/architecture_guard\.sh'; }
s9j() { [ "$1" = setup ] && { scenario s9j; rm "$SCEN/scripts/lint_gate.sh"; return; }; setup_fail && out_has '缺少 scripts/lint_gate\.sh'; }
s9g() { [ "$1" = setup ] && { scenario s9g; rm "$SCEN/gradlew"; return; }; setup_fail && out_has '缺少 gradlew'; }
s9h() { [ "$1" = setup ] && { scenario s9h; mkdir "$SCEN/scripts/dir_test.sh"; return; }; setup_fail && out_has '不是普通文件'; }

tee_bad() { # tee_bad <步骤名>：让指定那一步的日志写到一个不存在的子目录（tee 失败）
  patch_entry 'tee "$LOG_DIR/$name.log"' "tee \"\$LOG_DIR/\$name.log\$( [ \"\$name\" = $1 ] && echo /nowhere )\""
}
s10a() { # gradlew 成功但日志写不进去
  if [ "$1" = setup ]; then scenario s10a; tee_bad gradle-tests; return; fi
  rc_is 5 && last_is '^check: FAIL \(gradle-tests exit=5\)$' && no_pass && out_has 'RECORD-FAILED exit=' && out_has '没能完整写入'
}
s10b() { # gradlew 退出 17 且日志写不进去：退出码是 17，两种信息都出现
  if [ "$1" = setup ]; then scenario s10b; echo 17 > "$SCEN/gradlew.rc"; tee_bad gradle-tests; return; fi
  rc_is 17 && last_is '^check: FAIL \(gradle-tests exit=17\)$' && out_has 'FAILED exit=17' && out_has '没能完整写入' && out_lacks 'RECORD-FAILED'
}
s10c() { # 发版自测成功但日志写不进去：退出 5，后面的步骤不跑
  if [ "$1" = setup ]; then scenario s10c; tee_bad release_url_guard_test; return; fi
  rc_is 5 && last_is '^check: FAIL \(release_url_guard_test exit=5\)$' && no_pass && record_lacks gradlew
}

declare -A BASELINE=() # BASELINE[场景函数]=未变异时的断言结果（0 = 通过）；变异只对基线通过的场景有意义
run_scenario() { # run_scenario <场景函数>
  local fn=$1 rc
  "$fn" setup
  run_entry
  "$fn" assert
  rc=$?
  BASELINE[$fn]=$rc
  return $rc
}

# ---------- 变异：改坏入口副本一处，指定场景必须失败 ----------

mutated() { # mutated <变异名> <补丁函数> <场景函数…>
  local name=$1 patch=$2 s
  shift 2
  for s in "$@"; do
    if [ "${BASELINE[$s]:-1}" -ne 0 ]; then
      FAILED=$((FAILED + 1))
      echo "FAIL - 变异 $name：场景 $s 在入口没被改坏时就不通过，无法判断变异是否被发现"
      continue
    fi
    "$s" setup
    if ! "$patch"; then
      FAILED=$((FAILED + 1))
      echo "FAIL - 变异 $name：补丁没有生效（$s）"
      continue
    fi
    run_entry
    if "$s" assert; then
      FAILED=$((FAILED + 1))
      echo "FAIL - 变异 $name 没有被发现（$s）"
    else
      PASS=$((PASS + 1))
      echo "ok   - 变异 $name 被发现（$s）"
    fi
  done
}

m_ignore_tee() { patch_entry 'trc=${ps[1]}' 'trc=0'; }
m_rerun_at_end() {
  patch_entry $':sharednew:testAndroidHostTest --rerun\n  :app:testDebugUnitTest --rerun\n' $':sharednew:testAndroidHostTest\n  :app:testDebugUnitTest\n' \
    && patch_entry ':app:compileDebugAndroidTestKotlin :app:assembleDebug
' ':app:compileDebugAndroidTestKotlin :app:assembleDebug --rerun
'
}
m_drop_test_task() { patch_entry ':app:testDebugUnitTest --rerun
' ''; }
m_drop_coverage_tasks() { patch_entry ' :koverXmlReport :koverHtmlReport' ''; }
m_no_verify() { patch_entry 'verify_tests_ran "$LOG_DIR/gradle-tests.log"' ':'; }
m_no_reconcile() { patch_entry 'reconcile_self_tests
LOG_DIR=' 'LOG_DIR='; }
m_wrong_summary() { patch_entry 'STEPS_RUN+=("$name")' 'STEPS_RUN+=("${name}-x")'; }
m_any_suffix_ok() { patch_entry 'if [ "$line" != "> Task :$task" ]; then' 'if false; then'; }
m_log_dir_typo() { patch_entry 'run_step ui-guards ' 'LOG_DIR="$LOG_DIR/nowhere"
run_step ui-guards '; }
m_keep_old_results() { patch_entry 'clear_old_evidence
' ''; }
m_last_task_line_only() { patch_entry 'mapfile -t lines < <(grep -E "^> Task :$task( |$)" "$log" || true)' 'mapfile -t lines < <(grep -E "^> Task :$task( |$)" "$log" | tail -n 1 || true)'; }
m_drop_release_compile() { patch_entry '  :app:compileReleaseKotlin --rerun
' ''; }
m_no_release_verify() { patch_entry 'verify_release_compiled "$LOG_DIR/gradle-tests.log" "$LOG_DIR/gradle-start"
' ''; }
m_release_no_rerun() { patch_entry ':app:compileReleaseKotlin --rerun' ':app:compileReleaseKotlin'; }
m_release_dup_ok() { patch_entry $'  mapfile -t lines < <(grep -E "^> Task $task( |$)" "$log" || true)\n  if [ "${#lines[@]}" -ne 1 ]; then' $'  mapfile -t lines < <(grep -E "^> Task $task( |$)" "$log" || true)\n  if [ "${#lines[@]}" -eq 0 ]; then'; }
m_release_no_compiler_evidence() { patch_entry 'if [ -z "$evidence" ]; then' 'if false; then'; }

# ---------- 运行 ----------

write_fake_gradlew

while IFS=$'\t' read -r name fn; do
  [ -n "$name" ] || continue
  check "$name" run_scenario "$fn"
done <<LIST
S1 正常路径：退出 0、末行与阶段清单精确相符、gradlew 参数正确、测试数与覆盖率被打印	s1
S3 运行前留有旧结果与旧报告、本次没写出：退出 4，旧文件已被清掉	s3
S4 发版自测退出 17：退出 17、后续步骤不跑、日志目录保留且含该段输出	s4
S5 verify_ui.sh 退出 2：原样返回	s5a
S5 编排自测退出 9：原样返回、后续步骤不跑	s5b
S5 gradlew 退出 17：原样返回、日志里保留任务行	s5c
S5 架构守卫退出 1：原样返回、带 --strict 调用、后续步骤不跑	s5d
S5 Lint 验收退出 1：原样返回，日志目录保留且含该段输出	s5e
S6 测试任务 FROM-CACHE：退出 4	s6a
S6 测试任务 UP-TO-DATE：退出 4	s6b
S6 测试任务 SKIPPED：退出 4	s6c
S6 测试任务 NO-SOURCE：退出 4	s6d
S6 输出里没有任务行：退出 4	s6e
S6 任务行出现两次：退出 4	s6f
S6 release 编译任务 FROM-CACHE：退出 4	s6g
S6 输出里没有 release 编译任务行：退出 4	s6h
S6 release 编译任务行出现两次：退出 4	s6i
S6 release 编译任务行后没有本次写出的编译产物：退出 4	s6j
S6b release 编译产物不是合法 class 文件（魔数不符）：退出 4	s6k
S7 本次没有结果文件：退出 4	s7a
S7 结果里 0 个测试：退出 4	s7b
S7 结果文件读不了：退出 4	s7c
S8 本次没有覆盖率报告：退出 4	s8a
S9 登记的自测不存在：退出 3	s9a
S9 多出没登记的自测：退出 3	s9b
S9 多出没登记的符号链接：退出 3	s9c
S9 失效的符号链接：退出 3	s9d
S9 scripts 目录读不了：非零退出且没有 PASS	s9e
S9 缺 verify_ui.sh：退出 3	s9f
S9 缺 architecture_guard.sh：退出 3	s9i
S9 缺 lint_gate.sh：退出 3	s9j
S9 缺 gradlew：退出 3	s9g
S9 名字像自测的目录：退出 3	s9h
S10 gradlew 成功但日志写不进去：退出 5	s10a
S10 gradlew 退出 17 且日志写不进去：退出 17 并说明日志不完整	s10b
S10 发版自测成功但日志写不进去：退出 5、后续不跑	s10c
LIST
check 'S1 从仓库根目录用相对路径运行：退出 0' run_s1b

# S2：连续两次。第一次通过；第二次 gradlew 只打印任务行、不写结果文件与报告 → 必须退出 4
scenario s2
run_entry
first_ok=0
if rc_is 0 && last_is "$PASS_LINE"; then first_ok=1; fi
if [ "$first_ok" -eq 1 ]; then
  PASS=$((PASS + 1)); echo "ok   - S2 连续两次：第一次通过"
else
  FAILED=$((FAILED + 1)); echo "FAIL - S2 连续两次：第一次通过"
fi
touch "$SCEN/gradlew.no-xml-second-run" "$SCEN/gradlew.stale-kover-second-run"
run_entry
if [ "$first_ok" -eq 1 ] && [ "$RC" -eq 4 ] && evidence_fail && out_has '本次没有写出测试结果' && record_count gradlew 2; then
  PASS=$((PASS + 1)); echo "ok   - S2 连续两次：第二次没有新结果时退出 4"
else
  FAILED=$((FAILED + 1)); echo "FAIL - S2 连续两次：第二次没有新结果时退出 4"
fi
# 第二次不重写覆盖率报告（结果文件正常）：仍然退出 4
scenario s2b
run_entry
touch "$SCEN/gradlew.stale-kover-second-run"
run_entry
if [ "$RC" -eq 4 ] && evidence_fail && out_has '没有生成覆盖率报告'; then
  PASS=$((PASS + 1)); echo "ok   - S8 第二次沿用上一次的覆盖率报告：退出 4"
else
  FAILED=$((FAILED + 1)); echo "FAIL - S8 第二次沿用上一次的覆盖率报告：退出 4"
fi

mutated 'm1 忽略日志写入状态' m_ignore_tee s10a s10b s10c
mutated 'm2 --rerun 写到命令末尾' m_rerun_at_end s1
# 说明：m3、m4 只用 s1 判断。其它场景本来就预期失败，删掉任务后入口照样失败（少了任务行或报告就退出 4），
# 在那些场景上「断言失败」说明不了问题。
mutated 'm3 从 gradlew 参数里删掉一个测试任务' m_drop_test_task s1
mutated 'm4 从 gradlew 参数里删掉覆盖率任务' m_drop_coverage_tasks s1
mutated 'm5 不核对测试证据' m_no_verify s6a s7a s8a
mutated 'm6 不对账自测登记' m_no_reconcile s9a s9b s9c
mutated 'm7 阶段摘要写错' m_wrong_summary s1
mutated 'm8 测试任务带任何状态后缀都放行' m_any_suffix_ok s6a s6b s6c s6d
mutated 'm9 日志目录路径写错' m_log_dir_typo s1
mutated 'm10 运行前不清旧结果' m_keep_old_results s3
mutated 'm11 任务行只看最后一个' m_last_task_line_only s6f
mutated 'm12 从 gradlew 参数里删掉 release 编译任务' m_drop_release_compile s1
mutated 'm13 不核对 release 编译任务行' m_no_release_verify s6g s6h
mutated 'm14 release 编译任务不带 --rerun' m_release_no_rerun s1
mutated 'm15 放行重复的 release 编译任务行' m_release_dup_ok s6i
mutated 'm16 不核对 release 编译任务的编译器证据' m_release_no_compiler_evidence s6j

echo "check_test: $PASS passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
