#!/usr/bin/env bash
# scripts/lint_gate.sh 自测：沙箱 + 假 gradlew，无网络、不碰真实仓库、不跑 Gradle。
# 沙箱是一个临时目录下的仓库：scripts/lint_gate.sh 的副本 + 假 gradlew（按 FAKE 指定的模式写合成 Lint 报告），
# 门禁从副本自己的位置推出仓库根，所以自测可以验证「读的是哪份报告」。
#   场景 1  两模块零错误（app 2 警告 1 提示 / sharednew 3 警告）→ PASS，警告与提示只计数；
#           Gradle 参数恰好四项；JVM / release / vital 报告里有错误也不读
#   场景 2  app 报告有 1 个 Error、Gradle 退出 1 → FAIL，点名模块与条目（仓库相对路径），不泄漏沙箱绝对路径
#   场景 3  报告有 Error 但 Gradle 退出 0 → 仍 FAIL（不依赖 abortOnError）
#   场景 4  Gradle 退出 0 但缺一份报告（缺 sharednew / 缺 app）→ FAIL，点名缺的报告
#   场景 5  Gradle 因任务不存在失败、没有报告 → FAIL，带 gradle 退出码与原因
#   场景 6  运行前留有旧的干净报告、本次没有产出 → FAIL（不读旧报告，旧报告被清掉）
#   场景 7  模块任务名写错（:sharednew:lintDebug）→ FAIL；任务名正确才 PASS
#   场景 8  报告干净但 Gradle 退出 1 → FAIL
#   场景 9  Fatal 与不认识的 severity → 按错误计，FAIL
#   场景 10 报告不是 XML / 根元素不是 <issues> → FAIL
#   场景 11 从别的工作目录、用相对路径或绝对路径调用 → 同样 PASS
#   场景 12 脚本变异（改读 JVM 报告 / 不清理旧报告 / 仅去掉残留检查 / 仅去掉符号链接检查 / 不看 Gradle 退出码）→ 都被本自测检出
#   场景 13 清理旧报告失败（目录只读）→ 不调用 Gradle，立即 FAIL
#   场景 14 临时日志初始化或 tee 失败 → FAIL（且同时保留 Gradle / Lint 诊断）
#   场景 15 结构错误的 Lint XML（未知子元素 / <issue> 嵌套结构 / 未知编码 / 合法空报告与 <location>）
#   场景 16 rm 返回 0 但保留旧报告或悬空符号链接 → 不调用 Gradle，立即 FAIL
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
GATE=$HERE/lint_gate.sh
[[ -f "$GATE" ]] || { echo "缺少 scripts/lint_gate.sh" >&2; exit 3; }

TMP=$(mktemp -d) || { echo "lint_gate_test: 无法创建临时目录" >&2; exit 2; }
cleanup() {
  [[ -n "${TMP:-}" ]] || return 0
  find "$TMP" -type d -exec chmod u+rwx -- {} + 2>/dev/null || true
  rm -rf -- "$TMP"
}
trap cleanup EXIT

PASS=0; FAILED=0
check() { # check <desc> <expr...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

# ---------------------------------------------------------------- 假 gradlew
FAKE_GRADLEW=$TMP/gradlew-fake
cat > "$FAKE_GRADLEW" <<'FAKE'
#!/usr/bin/env bash
# 假 gradlew（lint_gate_test.sh 的沙箱用）：记下参数，按 FAKE 指定的模式写合成 Lint 报告后退出。
REPO=$(cd "$(dirname "$(readlink -f -- "$0")")" && pwd)
printf '%s\n' "$@" > "$REPO/gradle-argv.txt"
echo "> Task :app:lintDebug"
echo "> Task :sharednew:lint"

report() { # report <仓库相对路径> <severity|id|message|文件|行|列>...
  local out="$REPO/$1"; shift
  mkdir -p "$(dirname "$out")"
  python3 - "$out" "$REPO" "$@" <<'PYX'
import sys
out, repo, issues = sys.argv[1], sys.argv[2], sys.argv[3:]
lines = ['<?xml version="1.0" encoding="UTF-8"?>', '<issues format="6" by="lint 9.4.1">']
for spec in issues:
    severity, ident, message, path, line, column = spec.split("|")
    lines.append('    <issue id="%s" severity="%s" message="%s" category="Correctness" priority="1" '
                 'summary="s" explanation="e" errorLine1="l" errorLine2="l">' % (ident, severity, message))
    lines.append('        <location file="%s/%s" line="%s" column="%s"/>' % (repo, path, line, column))
    lines.append("    </issue>")
lines.append("</issues>")
with open(out, "w", encoding="utf-8") as handle:
    handle.write("\n".join(lines) + "\n")
PYX
}

APP_CLEAN=(
  "Warning|GradleDependency|A newer version is available|app/build.gradle.kts|73|27"
  "Warning|UseKtx|Use KTX extension|app/src/main/java/com/saschl/cameragps/AppServices.kt|122|17"
  "Hint|AutoboxingStateCreation|Avoid creating auto-boxed state|app/src/main/java/com/saschl/cameragps/Status.kt|1|1"
)
LIBRARY_CLEAN=(
  "Warning|ModifierParameter|Modifier parameter should be the first optional parameter|sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceDetailScreen.kt|91|5"
  "Warning|InlinedApi|Field requires API level 33|sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiCredentialClip.android.kt|12|24"
  "Warning|InlinedApi|Field requires API level 33|sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiCredentialClip.android.kt|12|24"
)
APP_ERROR="Error|MissingPermission|Call requires permission which may be rejected by user|app/src/main/java/com/saschl/cameragps/AppServices.kt|154|17"
LIBRARY_ERROR="Error|NonObservableLocale|Using Locale.getDefault to get the locale|sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceInfoReadTime.android.kt|13|59"

# 与门禁无关的报告，故意放错误：sharednew 的 JVM 目标、app 的 release 变体、release 的 vital 报告。
noise() {
  report sharednew/build/reports/lint-results.xml "Error|SomeIssue|Must not be read|sharednew/src/jvmMain/kotlin/x.kt|1|1"
  report app/build/reports/lint-results-release.xml "Fatal|FatalIssue|Must not be read either|app/src/release/kotlin/x.kt|1|1"
  report app/build/reports/lint-results-vitalRelease.xml "Fatal|FatalIssue|Must not be read either|app/src/release/kotlin/x.kt|1|1"
}
clean_reports() {
  report app/build/reports/lint-results-debug.xml "${APP_CLEAN[@]}"
  report sharednew/build/reports/lint-results-androidMain.xml "${LIBRARY_CLEAN[@]}"
}
failure() { # failure <What went wrong 后面的那一行>
  echo "FAILURE: Build failed with an exception."
  echo "* What went wrong:"
  echo "$1"
}

case "${FAKE:-clean}" in
  clean)
    noise; clean_reports ;;
  strict) # 参数必须恰好是门禁该给的那四项，否则像 Gradle 一样拒绝
    EXPECTED=(--no-daemon --continue :app:lintDebug :sharednew:lint)
    for arg in "$@"; do
      case " ${EXPECTED[*]} " in *" $arg "*) ;; *)
        project=${arg%:*}
        failure "Task '${arg##*:}' not found in project '$project'."
        exit 1 ;;
      esac
    done
    noise; clean_reports ;;
  error)
    noise
    report app/build/reports/lint-results-debug.xml "$APP_ERROR" "${APP_CLEAN[@]}"
    report sharednew/build/reports/lint-results-androidMain.xml "${LIBRARY_CLEAN[@]}"
    echo "Lint found 1 errors and 5 warnings. First failure:"
    exit 1 ;;
  error-exit-0) # 报告有错，但这一次 Gradle 没有让它变成失败
    report app/build/reports/lint-results-debug.xml "$APP_ERROR" "${APP_CLEAN[@]}"
    report sharednew/build/reports/lint-results-androidMain.xml "${LIBRARY_CLEAN[@]}" ;;
  library-error-quiet) # sharednew 的 Android 报告有错、JVM 报告干净、Gradle 退出 0
    report sharednew/build/reports/lint-results.xml "${LIBRARY_CLEAN[@]}"
    report app/build/reports/lint-results-debug.xml "${APP_CLEAN[@]}"
    report sharednew/build/reports/lint-results-androidMain.xml "$LIBRARY_ERROR" "${LIBRARY_CLEAN[@]}" ;;
  missing-library)
    report app/build/reports/lint-results-debug.xml "${APP_CLEAN[@]}" ;;
  missing-app)
    report sharednew/build/reports/lint-results-androidMain.xml "${LIBRARY_CLEAN[@]}" ;;
  silent) # 什么都不写
    ;;
  clean-but-failing)
    clean_reports
    failure "Execution failed for task ':app:lintDebug'."
    exit 1 ;;
  gradle-fails)
    failure "Task 'lintDebug' not found in project ':sharednew'."
    exit 1 ;;
  fatal)
    report sharednew/build/reports/lint-results-androidMain.xml "Fatal|ForegroundServiceType|Missing foreground service type|sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/x/Service.kt|20|5" "${LIBRARY_CLEAN[@]}"
    report app/build/reports/lint-results-debug.xml "${APP_CLEAN[@]}"
    exit 1 ;;
  unknown-severity)
    report app/build/reports/lint-results-debug.xml "Notice|SomeFutureSeverity|A severity this gate has never seen|app/src/main/kotlin/com/saschl/cameragps/AppServices.kt|154|17" "${APP_CLEAN[@]}"
    report sharednew/build/reports/lint-results-androidMain.xml "${LIBRARY_CLEAN[@]}" ;;
  not-xml)
    mkdir -p "$REPO/app/build/reports"
    echo "this is not an XML report" > "$REPO/app/build/reports/lint-results-debug.xml"
    exit 1 ;;
  wrong-root)
    mkdir -p "$REPO/app/build/reports"
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<report format="6"/>\n' > "$REPO/app/build/reports/lint-results-debug.xml"
    exit 1 ;;
  *) echo "假 gradlew 不认识模式: $FAKE" >&2; exit 2 ;;
esac
FAKE

# ---------------------------------------------------------------- 助手
fresh() { # 全新的沙箱仓库：lint_gate.sh（或其变异副本）+ 假 gradlew
  [[ -n "${TMP:-}" ]] || { echo "lint_gate_test: 临时目录为空" >&2; exit 2; }
  find "$TMP/repo" -type d -exec chmod u+rwx -- {} + 2>/dev/null || true
  rm -rf -- "$TMP/repo"
  mkdir -p "$TMP/repo/scripts"
  cp -- "${1:-$GATE}" "$TMP/repo/scripts/lint_gate.sh"
  cp -- "$FAKE_GRADLEW" "$TMP/repo/gradlew"
  chmod +x "$TMP/repo/gradlew"
}
run() { # run <FAKE 模式> [工作目录] [脚本] → 输出在 $OUT、退出码在 $STATUS、末行在 $LAST
  local mode=$1 cwd=${2:-$TMP} script=${3:-repo/scripts/lint_gate.sh}
  OUT=$(cd "$cwd" && FAKE="$mode" bash "$script" 2>&1); STATUS=$?
  LAST=${OUT##*$'\n'}
}
passed() { [[ "$STATUS" -eq 0 && "$LAST" == "lint: PASS"* ]]; }
failed() { [[ "$STATUS" -eq 1 && "$LAST" == "lint: FAIL"* ]]; }
# 变异副本在真门禁 FAIL 的场景里 PASS：与本自测对这一场景的要求相反，所以这一场景能把它和真门禁区分开。
escapes() { [[ "$STATUS" -eq 0 && "$LAST" == "lint: PASS"* ]]; }
has() { [[ "$1" == *"$2"* ]]; }   # has <文本> <子串>

echo "== 场景 1: 两模块零错误 → PASS（警告与提示只计数；别的报告有错也不读） =="
fresh
run clean
check "退出码 0 且末行 lint: PASS" passed
check "末行给出两模块的警告数" test "$LAST" == "lint: PASS (errors=0, warnings=app 2 / sharednew 3)"
check "逐模块打印 errors / warnings / hints" bash -c '[[ "$1" == *"app: errors=0 warnings=2 hints=1"* && "$1" == *"sharednew: errors=0 warnings=3 hints=0"* ]]' _ "$OUT"
check "Gradle 参数恰好四项" test "$(tr '\n' ' ' < "$TMP/repo/gradle-argv.txt")" == "--no-daemon --continue :app:lintDebug :sharednew:lint "
check "不读 JVM / release / vital 报告" bash -c '[[ "$1" != *"Must not be read"* ]]' _ "$OUT"
check "Gradle 输出保留在判定之前" bash -c '[[ "$1" == *"> Task :sharednew:lint"*"lint: PASS"* ]] && [[ "$1" != *"lint: PASS"*"Task :"* ]]' _ "$OUT"

echo "== 场景 2: app 报告有 1 个 Error、Gradle 退出 1 → FAIL =="
fresh
run error
check "退出码 1 且末行 lint: FAIL" failed
check "原因点名模块与错误数" has "$LAST" "app 有 1 个 Lint 错误"
check "原因带 gradle 退出码" has "$LAST" "gradle 退出码=1"
check "列出条目的相对路径、规则与消息" has "$OUT" "app/src/main/java/com/saschl/cameragps/AppServices.kt:154:17  MissingPermission  [Error] Call requires permission which may be rejected by user"
check "不泄漏沙箱绝对路径" bash -c '[[ "$1" != *"$2"* ]]' _ "$OUT" "$TMP"
check "警告仍然只计数、不进原因" bash -c '[[ "$1" != *"warning"* && "$1" != *"GradleDependency"* ]]' _ "$LAST"

echo "== 场景 3: 报告有 Error 但 Gradle 退出 0 → 仍 FAIL（不依赖 abortOnError） =="
fresh
run error-exit-0
check "退出码 1 且末行 lint: FAIL" failed
check "原因点名 app 的错误" has "$LAST" "app 有 1 个 Lint 错误"
check "原因里没有 gradle 退出码（Gradle 确实成功了）" bash -c '[[ "$1" != *"gradle 退出码"* ]]' _ "$LAST"

echo "== 场景 4: Gradle 退出 0 但缺一份报告 → FAIL =="
fresh
run missing-library
check "缺 sharednew 报告 → FAIL" failed
check "点名缺的 sharednew 报告" has "$LAST" "缺少报告 sharednew/build/reports/lint-results-androidMain.xml"
fresh
run missing-app
check "缺 app 报告 → FAIL" failed
check "点名缺的 app 报告" has "$LAST" "缺少报告 app/build/reports/lint-results-debug.xml"

echo "== 场景 5: Gradle 因任务不存在失败、没有报告 → FAIL =="
fresh
run gradle-fails
check "退出码 1 且末行 lint: FAIL" failed
check "原因带 gradle 退出码与原因首行" has "$LAST" "gradle 退出码=1：Task 'lintDebug' not found in project ':sharednew'."
check "原因也点名缺的报告" has "$LAST" "缺少报告 app/build/reports/lint-results-debug.xml"

echo "== 场景 6: 运行前留有旧的干净报告、本次没有产出 → FAIL（不读旧报告） =="
fresh
FAKE=clean "$TMP/repo/gradlew" --no-daemon --continue :app:lintDebug :sharednew:lint >/dev/null
check "前提：两份旧报告都在" bash -c '[[ -f "$1/app/build/reports/lint-results-debug.xml" && -f "$1/sharednew/build/reports/lint-results-androidMain.xml" ]]' _ "$TMP/repo"
run silent
check "本次没产出 → FAIL" failed
check "原因点名两份报告都缺" bash -c '[[ "$1" == *"缺少报告 app/build/reports/lint-results-debug.xml"* && "$1" == *"缺少报告 sharednew/build/reports/lint-results-androidMain.xml"* ]]' _ "$LAST"
check "旧报告已被清掉" bash -c '[[ ! -e "$1" && ! -e "$2" ]]' _ "$TMP/repo/app/build/reports/lint-results-debug.xml" "$TMP/repo/sharednew/build/reports/lint-results-androidMain.xml"

echo "== 场景 7: 模块任务名写错（:sharednew:lintDebug）→ FAIL；任务名正确才 PASS =="
sed 's/:sharednew:lint)/:sharednew:lintDebug)/' "$GATE" > "$TMP/lint_gate-wrong-task.sh"
check "前提：变异副本与原脚本不同" bash -c '! cmp -s -- "$1" "$2"' _ "$GATE" "$TMP/lint_gate-wrong-task.sh"
fresh "$TMP/lint_gate-wrong-task.sh"
run strict
check "任务名写错 → FAIL" failed
check "原因是 Gradle 拒绝了该任务" has "$LAST" "Task 'lintDebug' not found in project ':sharednew'."
fresh
run strict
check "任务名正确 → PASS" passed

echo "== 场景 8: 报告干净但 Gradle 退出 1 → FAIL =="
fresh
run clean-but-failing
check "退出码 1 且末行 lint: FAIL" failed
check "原因是 gradle 退出码" has "$LAST" "gradle 退出码=1：Execution failed for task ':app:lintDebug'."

echo "== 场景 9: Fatal 与不认识的 severity → 按错误计，FAIL =="
fresh
run fatal
check "Fatal → FAIL" failed
check "原因点名 sharednew 的错误" has "$LAST" "sharednew 有 1 个 Lint 错误"
check "清单标出 [Fatal]" has "$OUT" "Service.kt:20:5  ForegroundServiceType  [Fatal]"
fresh
run unknown-severity
check "不认识的 severity → FAIL" failed
check "原因点名 app 的错误" has "$LAST" "app 有 1 个 Lint 错误"
check "清单标出该 severity" has "$OUT" "[Notice]"

echo "== 场景 10: 报告不是 XML / 根元素不是 <issues> → FAIL =="
fresh
run not-xml
check "非 XML → FAIL" failed
check "原因是报告读不了" has "$LAST" "报告读不了 app/build/reports/lint-results-debug.xml"
fresh
run wrong-root
check "根元素不对 → FAIL" failed
check "原因是根元素不是 <issues>" has "$LAST" "根元素不是 <issues>（是 <report>）"

echo "== 场景 11: 从别的工作目录、用相对路径或绝对路径调用 → 同样 PASS =="
fresh
run clean "$TMP" "repo/scripts/lint_gate.sh"
check "相对路径 + 别的工作目录 → PASS" passed
run clean "$TMP/repo/scripts" "$TMP/repo/scripts/lint_gate.sh"
check "绝对路径 + 仓库内子目录 → PASS" passed
check "两次都读到同一沙箱里的报告" test "$LAST" == "lint: PASS (errors=0, warnings=app 2 / sharednew 3)"

echo "== 场景 12: 脚本变异（改读 JVM 报告 / 不清理旧报告 / 不看 Gradle 退出码）→ 都被检出 =="
# 12a 改读 JVM 报告：sharednew 的 Android 报告有错、JVM 报告干净 → 真门禁 FAIL，变异副本 PASS
sed 's#sharednew/build/reports/lint-results-androidMain.xml#sharednew/build/reports/lint-results.xml#' "$GATE" > "$TMP/lint_gate-reads-jvm.sh"
check "前提：变异副本与原脚本不同" bash -c '! cmp -s -- "$1" "$2"' _ "$GATE" "$TMP/lint_gate-reads-jvm.sh"
fresh
run library-error-quiet
check "真门禁：Android 报告的错误 → FAIL" failed
check "真门禁点名 sharednew 的错误" has "$LAST" "sharednew 有 1 个 Lint 错误"
fresh "$TMP/lint_gate-reads-jvm.sh"
run library-error-quiet
check "变异（读 JVM 报告）在这一场景 PASS，与真门禁相反 → 可被检出" escapes

# 12b 不清理旧报告：运行前有旧的干净报告、本次没有产出（场景 6）→ 真门禁 FAIL，变异副本 PASS
sed -e 's/! rm -f -- "\$ROOT\/\$report"/false/' -e 's/\[\[ -e "\$ROOT\/\$report" || -L "\$ROOT\/\$report" \]\]/false/' "$GATE" > "$TMP/lint_gate-keeps-stale.sh"
check "前提：变异副本与原脚本不同" bash -c '! cmp -s -- "$1" "$2"' _ "$GATE" "$TMP/lint_gate-keeps-stale.sh"
fresh "$TMP/lint_gate-keeps-stale.sh"
FAKE=clean "$TMP/repo/gradlew" --no-daemon --continue :app:lintDebug :sharednew:lint >/dev/null
run silent
check "变异（不清理旧报告）在这一场景 PASS，与真门禁相反 → 可被检出" escapes

# 12c 不看 Gradle 退出码：报告干净但 Gradle 退出 1（场景 8）→ 真门禁 FAIL，变异副本 PASS
sed 's/^if gradle_status != 0:/if False:/' "$GATE" > "$TMP/lint_gate-ignores-status.sh"
check "前提：变异副本与原脚本不同" bash -c '! cmp -s -- "$1" "$2"' _ "$GATE" "$TMP/lint_gate-ignores-status.sh"
fresh "$TMP/lint_gate-ignores-status.sh"
run clean-but-failing
check "变异（不看 Gradle 退出码）在这一场景 PASS，与真门禁相反 → 可被检出" escapes

# 12d 仅去掉残留检查（rm 返回 0 但旧报告仍在）：真门禁拒绝进 Gradle；变异副本进入 Gradle 并用旧报告 PASS
mkdir -p "$TMP/noop-rm-bin"
printf '#!/usr/bin/env bash\nexit 0\n' > "$TMP/noop-rm-bin/rm"
chmod +x "$TMP/noop-rm-bin/rm"
sed 's/\[\[ -e "\$ROOT\/\$report" || -L "\$ROOT\/\$report" \]\]/false/' "$GATE" > "$TMP/lint_gate-no-residual-check.sh"
check "前提：去掉残留检查的变异与原脚本不同" bash -c '! cmp -s -- "$1" "$2"' _ "$GATE" "$TMP/lint_gate-no-residual-check.sh"
fresh "$TMP/lint_gate-no-residual-check.sh"
FAKE=clean "$TMP/repo/gradlew" --no-daemon --continue :app:lintDebug :sharednew:lint >/dev/null
rm -f -- "$TMP/repo/gradle-argv.txt"
OUT=$(cd "$TMP" && PATH="$TMP/noop-rm-bin:$PATH" FAKE=silent bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "变异（去掉残留检查，rm 返回 0 留旧报告）会误 PASS → 可被检出" escapes
check "变异（去掉残留检查）调用了 Gradle" test -e "$TMP/repo/gradle-argv.txt"

# 12e 仅去掉悬空符号链接检查（-L）：真门禁拒绝进 Gradle；变异副本漏过并调用 Gradle（clean 时误 PASS）
sed 's/ || -L "\$ROOT\/\$report"//' "$GATE" > "$TMP/lint_gate-no-symlink-check.sh"
check "前提：去掉 -L 检查的变异与原脚本不同" bash -c '! cmp -s -- "$1" "$2"' _ "$GATE" "$TMP/lint_gate-no-symlink-check.sh"
fresh "$TMP/lint_gate-no-symlink-check.sh"
mkdir -p "$TMP/repo/app/build/reports" "$TMP/repo/sharednew/build/reports"
rm -f -- "$TMP/dangling-target.xml" "$TMP/repo/gradle-argv.txt"
ln -s "$TMP/dangling-target.xml" "$TMP/repo/app/build/reports/lint-results-debug.xml"
OUT=$(cd "$TMP" && PATH="$TMP/noop-rm-bin:$PATH" FAKE=clean bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "变异（去掉 -L，rm 返回 0 留悬空链接）会误 PASS → 可被检出" escapes
check "变异（去掉 -L）调用了 Gradle" test -e "$TMP/repo/gradle-argv.txt"

echo "== 场景 13: 清理旧报告失败（目录只读）→ 不调用 Gradle，立即 FAIL =="
fresh
FAKE=clean "$TMP/repo/gradlew" --no-daemon --continue :app:lintDebug :sharednew:lint >/dev/null
rm -f -- "$TMP/repo/gradle-argv.txt"
chmod 555 "$TMP/repo/app/build/reports"
run silent
chmod 755 "$TMP/repo/app/build/reports"
check "清理旧报告失败 → FAIL" failed
check "原因点名清理旧报告失败" has "$LAST" "无法清理上一次的 Lint 报告 app/build/reports/lint-results-debug.xml"
check "清理失败后没有调用 Gradle" test ! -e "$TMP/repo/gradle-argv.txt"

echo "== 场景 14: 临时日志初始化或 tee 失败 → FAIL（且保留 Gradle / Lint 诊断） =="
fresh
OUT=$(cd "$TMP" && TMPDIR="$TMP/missing-tmp-dir" FAKE=clean bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "mktemp 失败 → FAIL" failed
check "点名临时日志文件创建失败" has "$LAST" "无法创建 Lint 临时日志文件"

mkdir -p "$TMP/bad-tee-bin"
printf '#!/usr/bin/env bash\ncat >/dev/null\nexit 1\n' > "$TMP/bad-tee-bin/tee"
chmod +x "$TMP/bad-tee-bin/tee"
fresh
OUT=$(cd "$TMP" && PATH="$TMP/bad-tee-bin:$PATH" FAKE=clean bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "Gradle 成功但 tee 失败 → FAIL" failed
check "原因点名日志写入失败" has "$LAST" "日志写入失败"

fresh
OUT=$(cd "$TMP" && PATH="$TMP/bad-tee-bin:$PATH" FAKE=error bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "Gradle 与 tee 同时失败 → FAIL" failed
check "仍保留 Lint 错误计数" has "$LAST" "app 有 1 个 Lint 错误"
check "仍保留 Gradle 退出码" has "$LAST" "gradle 退出码=1"
check "同时标出日志写入失败" has "$LAST" "日志写入失败"

echo "== 场景 15: 结构错误的 Lint XML（未知子元素 / <issue> 嵌套结构 / 未知编码 / 合法空报告与 <location>） =="
fresh
mkdir -p "$TMP/repo/app/build/reports" "$TMP/repo/sharednew/build/reports"
# 让 Fake 在 clean 下写出另一份合法报告后，我们在测试前不写 clean；这里用自定义假 gradlew
cat > "$TMP/repo/gradlew" <<'GXML'
#!/usr/bin/env bash
REPO=$(cd "$(dirname "$(readlink -f -- "$0")")" && pwd)
mkdir -p "$REPO/app/build/reports" "$REPO/sharednew/build/reports"
printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1">\n</issues>\n' \
  > "$REPO/sharednew/build/reports/lint-results-androidMain.xml"
case "$MODE" in
  namespaced)
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1"><x:issue xmlns:x="urn:invalid-lint" severity="Error" id="MissingPermission"/></issues>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
  nested-error)
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1">\n  <issue severity="Warning" id="Example">\n    <issue severity="Error" id="MissingPermission"/>\n  </issue>\n</issues>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
  nested-namespaced)
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1">\n  <issue severity="Warning" id="Example">\n    <x:location xmlns:x="urn:invalid-lint" file="app/src/Foo.kt"/>\n  </issue>\n</issues>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
  location-child)
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1">\n  <issue severity="Warning" id="Example">\n    <location file="app/src/Foo.kt"><extra/></location>\n  </issue>\n</issues>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
  valid-location)
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1">\n  <issue severity="Warning" id="Example" message="warn">\n    <location file="app/src/Foo.kt" line="1" column="1"/>\n  </issue>\n</issues>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
  bad-encoding)
    printf '<?xml version="1.0" encoding="no-such-encoding"?>\n<issues format="6" by="lint 9.4.1"/>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
  empty)
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<issues format="6" by="lint 9.4.1"/>\n' \
      > "$REPO/app/build/reports/lint-results-debug.xml" ;;
esac
exit 0
GXML
chmod +x "$TMP/repo/gradlew"
OUT=$(cd "$TMP" && MODE=namespaced bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "含带命名空间未知子元素（Gradle=0）→ FAIL" failed
check "指出未知元素" has "$LAST" "未知元素"
OUT=$(cd "$TMP" && MODE=nested-error bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "<issue> 内嵌 <issue severity=\"Error\">（Gradle=0）→ FAIL" failed
check "内嵌 Error 末行点名报告与未知结构" has "$LAST" "app/build/reports/lint-results-debug.xml 的 <issue> 内出现未知结构 <issue>"
OUT=$(cd "$TMP" && MODE=nested-namespaced bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "<issue> 内含带命名空间元素（Gradle=0）→ FAIL" failed
check "内含带命名空间元素末行指出未知结构" has "$LAST" "未知结构"
OUT=$(cd "$TMP" && MODE=location-child bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "<location> 内嵌未知子元素（Gradle=0）→ FAIL" failed
check "<location> 子元素末行指出未知结构" has "$LAST" "未知结构"
OUT=$(cd "$TMP" && MODE=valid-location bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "合法 <issue> 含 <location>（Gradle=0）→ PASS" passed
check "合法 <location> 正确计数警告" test "$LAST" == "lint: PASS (errors=0, warnings=app 1 / sharednew 0)"
OUT=$(cd "$TMP" && MODE=bad-encoding bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "未知 XML 编码（Gradle=0）→ FAIL（不吐未捕获异常）" failed
check "未知编码末行是报告读不了" has "$LAST" "报告读不了 app/build/reports/lint-results-debug.xml"
OUT=$(cd "$TMP" && MODE=empty bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?; LAST=${OUT##*$'\n'}
check "合法空 <issues/>（Gradle=0）→ PASS" passed

echo "== 场景 16: rm 返回 0 但保留旧报告或悬空符号链接 → 不调用 Gradle，立即 FAIL =="
fresh
FAKE=clean "$TMP/repo/gradlew" --no-daemon --continue :app:lintDebug :sharednew:lint >/dev/null
rm -f -- "$TMP/repo/gradle-argv.txt"
OUT=$(cd "$TMP" && PATH="$TMP/noop-rm-bin:$PATH" FAKE=silent bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "rm 返回 0 但旧报告仍在 → FAIL" failed
check "rm 静默保留旧报告末行点名清理失败" has "$LAST" "无法清理上一次的 Lint 报告 app/build/reports/lint-results-debug.xml"
check "rm 静默保留旧报告后未调用 Gradle" test ! -e "$TMP/repo/gradle-argv.txt"

fresh
mkdir -p "$TMP/repo/app/build/reports" "$TMP/repo/sharednew/build/reports"
ln -s /nonexistent/stale-lint-report.xml "$TMP/repo/app/build/reports/lint-results-debug.xml"
rm -f -- "$TMP/repo/gradle-argv.txt"
OUT=$(cd "$TMP" && PATH="$TMP/noop-rm-bin:$PATH" FAKE=silent bash repo/scripts/lint_gate.sh 2>&1); STATUS=$?
LAST=${OUT##*$'\n'}
check "残留悬空符号链接 → FAIL" failed
check "悬空符号链接末行点名清理失败" has "$LAST" "无法清理上一次的 Lint 报告 app/build/reports/lint-results-debug.xml"
check "悬空符号链接被拦截、未调用 Gradle" test ! -e "$TMP/repo/gradle-argv.txt"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
