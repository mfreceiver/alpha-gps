#!/usr/bin/env bash
# Lint 验收：跑两个模块的 Lint 并核对它们各自的报告，末行给出可机读的结论。
# 用法: scripts/lint_gate.sh        （从仓库根或任意目录执行都可以；要能运行 ./gradlew 与 python3）
# 做什么:
#   1. 先删掉上一次的两份报告，之后读到的只会是本次的产物；
#   2. ./gradlew --no-daemon --continue :app:lintDebug :sharednew:lint
#      （sharednew 是 KMP 库，没有 lintDebug；它的 Android 源集由聚合任务 :sharednew:lint 覆盖）；
#   3. 只读两份固定位置的报告:
#        app/build/reports/lint-results-debug.xml               app 的 debug 变体
#        sharednew/build/reports/lint-results-androidMain.xml   sharednew 的 Android 源集（含其主机测试）
#      不读 sharednew/build/reports/lint-results.xml（那是 JVM 目标的报告，与 Android 源码无关），
#      也不读 release / vital 报告；
#   4. 逐模块统计 <issue> 的 severity: Error 必须是 0（Fatal 与不认识的 severity 同样按错误计），
#      Warning 与 Hint 只计数、不拦截。
# 退出码: 0 = 末行 `lint: PASS (errors=0, warnings=app N / sharednew M)`
#         1 = 末行 `lint: FAIL (<原因>)`
# Gradle 的输出原样打印在判定之前；错误清单里的路径按仓库相对路径显示。
set -uo pipefail

ROOT=$(cd "$(dirname "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")")" && pwd)
APP_REPORT=app/build/reports/lint-results-debug.xml
LIBRARY_REPORT=sharednew/build/reports/lint-results-androidMain.xml
GRADLE_ARGS=(--no-daemon --continue :app:lintDebug :sharednew:lint)

fail() { # fail <原因...>
  echo "lint: FAIL ($*)"
  exit 1
}

command -v python3 >/dev/null 2>&1 || fail "需要 python3 来解析 Lint 报告"
[[ -x "$ROOT/gradlew" ]] || fail "仓库根目录下没有可执行的 gradlew"

# 上一次的报告不算数：清理失败或残留时立即失败，不调用 Gradle。
for report in "$APP_REPORT" "$LIBRARY_REPORT"; do
  if ! rm -f -- "$ROOT/$report" || [[ -e "$ROOT/$report" || -L "$ROOT/$report" ]]; then
    fail "无法清理上一次的 Lint 报告 $report"
  fi
done

LOG=$(mktemp) || fail "无法创建 Lint 临时日志文件"
trap 'rm -rf -- "$LOG"' EXIT

echo "+ ./gradlew ${GRADLE_ARGS[*]}"
(cd "$ROOT" && ./gradlew "${GRADLE_ARGS[@]}") 2>&1 | tee -- "$LOG"
PIPE=("${PIPESTATUS[@]}")
GRADLE_STATUS=${PIPE[0]}
TEE_STATUS=${PIPE[1]}

# 判定全部放在这一步里：它的末行就是结论，它的退出码就是本脚本的退出码。
python3 - "$ROOT" "$APP_REPORT" "$LIBRARY_REPORT" "$GRADLE_STATUS" "$TEE_STATUS" "$LOG" <<'PY'
import os
import sys
import xml.etree.ElementTree as ET

root, app_report, library_report, gradle_status, tee_status, log = sys.argv[1:7]
gradle_status = int(gradle_status)
tee_status = int(tee_status)
MODULES = (("app", app_report), ("sharednew", library_report))


def relative(path):
    return os.path.relpath(path, root) if os.path.isabs(path) else path


def read(report):
    """返回 (计数, 错误清单, 问题)。问题非空表示这份报告缺失、读不了或结构不认识。"""
    path = os.path.join(root, report)
    if not os.path.isfile(path):
        return None, None, "缺少报告 " + report
    try:
        with open(path, "rb") as handle:
            document = ET.parse(handle)
    except (OSError, ET.ParseError, LookupError, UnicodeDecodeError, ValueError) as error:
        return None, None, "报告读不了 %s: %s" % (report, error)
    root_el = document.getroot()
    if root_el.tag != "issues":
        return None, None, "报告 %s 的根元素不是 <issues>（是 <%s>）" % (report, root_el.tag)
    counts = {"error": 0, "warning": 0, "hint": 0}
    errors = []
    for issue in root_el:
        if issue.tag != "issue":
            return None, None, "报告 %s 出现未知元素 <%s>" % (report, issue.tag)
        for detail in issue:
            if detail.tag != "location" or len(detail) > 0:
                bad = detail.tag if detail.tag != "location" else detail[0].tag
                return None, None, "报告 %s 的 <issue> 内出现未知结构 <%s>" % (report, bad)
        severity = issue.get("severity")
        if severity == "Warning":
            counts["warning"] += 1
        elif severity in ("Hint", "Information"):
            counts["hint"] += 1
        else:
            # Error、Fatal，以及没见过的严重度：门禁只放过它认识的无害级别。
            counts["error"] += 1
            where = "?"
            location = issue.find("location")
            if location is not None and location.get("file"):
                where = relative(location.get("file"))
                for attribute in ("line", "column"):
                    if location.get(attribute):
                        where += ":" + location.get(attribute)
            errors.append("%s  %s  [%s] %s" % (where, issue.get("id"), severity, issue.get("message")))
    return counts, errors, None


def gradle_reason():
    """Gradle 失败时 'What went wrong' 后面的第一行；找不到就不添。"""
    try:
        with open(log, encoding="utf-8", errors="replace") as handle:
            lines = handle.read().splitlines()
    except OSError:
        return ""
    for index, line in enumerate(lines):
        if line.startswith("* What went wrong:"):
            for follow in lines[index + 1:]:
                if follow.strip():
                    return "：" + follow.strip()
    return ""


results = {name: read(report) for name, report in MODULES}
reasons = []
for name, _ in MODULES:
    problem = results[name][2]
    if problem:
        reasons.append(problem)
for name, _ in MODULES:
    counts, errors, _ = results[name]
    if counts and counts["error"]:
        for entry in errors:
            print("  %s  %s" % (name, entry))
        reasons.append("%s 有 %d 个 Lint 错误" % (name, counts["error"]))
if gradle_status != 0:
    reasons.append("gradle 退出码=%d%s" % (gradle_status, gradle_reason()))
if tee_status != 0:
    reasons.append("日志写入失败（tee 退出码=%d）" % tee_status)
if reasons:
    print("lint: FAIL (%s)" % "；".join(reasons))
    sys.exit(1)

for name, _ in MODULES:
    counts = results[name][0]
    print("%s: errors=0 warnings=%d hints=%d" % (name, counts["warning"], counts["hint"]))
print("lint: PASS (errors=0, warnings=app %d / sharednew %d)" % (results["app"][0]["warning"], results["sharednew"][0]["warning"]))
PY
