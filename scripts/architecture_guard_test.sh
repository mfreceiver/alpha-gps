#!/usr/bin/env bash
# architecture_guard.sh 精简自测：纯离线临时 git 仓库，不读写真实基线。
# 覆盖：真实仓库 --strict、R1–R7 各一正一反、包互斥与保留根布局（LAYOUT app:/root:）、
#       基线只降不升（一正一反）。
set -uo pipefail
export PYTHONDONTWRITEBYTECODE=1
HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
GUARD="$HERE/architecture_guard.sh"
REPO=$(cd "$HERE/.." && pwd)
TMP=$(mktemp -d) || { echo "architecture_guard_test: 无法创建临时目录（mktemp -d 失败），中止" >&2; exit 2; }
trap 'rm -rf -- "$TMP"' EXIT

PASSED=0; FAILED=0; RC=0
APP_MAIN=app/src/main/java/com/saschl/cameragps
APP_DEBUG=app/src/debug/java/com/saschl/cameragps
LIB_CM=sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew
LIB_AM=sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew
BASE=docs/architecture-guard-baseline.txt
LIB_UI=com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
APP_UI=com.saschl.cameragps.ui.device.AssociatedPairingResult
BT=com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
SVC="$APP_MAIN/service/Svc.kt"
WIFI="$LIB_CM/remote/wifi/Wifi.kt"
ORCH="$LIB_CM/bluetooth/session/Orchestrator.kt"
DATA="$LIB_CM/data/Repo.kt"
LOG="$LIB_CM/logging/Log.kt"
SCREEN="$APP_MAIN/ui/device/Screen.kt"
DBG="$APP_DEBUG/debug/RuntimeOverrides.kt"
DBG_TYPE=com.saschl.cameragps.debug.RuntimeOverrides
SVC_KEY="R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $LIB_UI"

check() {
  local what=$1; shift
  if "$@"; then PASSED=$((PASSED + 1)); echo "ok   - $what"
  else FAILED=$((FAILED + 1)); echo "FAIL - $what (rc=$RC)"; sed 's/^/       out: /' "$TMP/out" | head -3; sed 's/^/       err: /' "$TMP/err" | head -3; fi
}
guard() { local root=$1; shift; ARCHITECTURE_GUARD_ROOT=$root "$GUARD" "$@" >"$TMP/out" 2>"$TMP/err" </dev/null; RC=$?; }
rc_is() { [ "$RC" -eq "$1" ]; }
out_has() { grep -qF -- "$1" "$TMP/out"; }
rc_out() { rc_is "$1" && out_has "$2"; }
rc_err() { rc_is "$1" && grep -qF -- "$2" "$TMP/err"; }
kt() { local r=$1 f=$2 pkg=$3; shift 3; mkdir -p "$r/$(dirname "$f")"; { printf 'package %s\n' "$pkg"; printf '%s\n' "$@"; } >"$r/$f"; }
commit() { git -C "$1" add -A >/dev/null 2>&1; git -C "$1" -c commit.gpgsign=false -c user.email=t@t -c user.name=t commit -q --no-verify -m "${2:-init}"; }
new_repo() { # 建夹具仓库，路径写入全局 R（不用命令替换：失败时才能在这里直接退出）
  local r; r=$(mktemp -d "$TMP/$1.XXXXXX") || { echo "architecture_guard_test: 无法创建夹具仓库目录，中止" >&2; exit 2; }
  [[ -d "$r" && "$r" == "$TMP/"* ]] || { echo "architecture_guard_test: 夹具仓库不在临时目录之下，中止" >&2; exit 2; }
  R=$r
  kt "$r" "$APP_MAIN/AppServices.kt" com.saschl.cameragps
  kt "$r" "$DBG" com.saschl.cameragps.debug
  kt "$r" "$LIB_CM/Core.kt" com.sasch.cameragps.sharednew
  kt "$r" "$LIB_AM/Platform.android.kt" com.sasch.cameragps.sharednew
  mkdir -p "$r/docs"
  git -C "$r" init -q
}

# 真实仓库
guard "$REPO" --strict
check "真实仓库 --strict 通过且实际扫描源码" bash -c '[ "$1" -eq 0 ] && grep -Eq "扫描了 [1-9][0-9]* 个文件" "$2"' _ "$RC" "$TMP/err"

# R1: service → ui
new_repo r1-bad; kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"; check "R1 违例：service 导入公共库 ui" rc_out 1 "R1 $SVC:2 → $LIB_UI"
new_repo r1-ok; kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $LIB_UI"
guard "$R"; check "R1 合法：service 包外导入公共库 ui" rc_is 0

# R2: remote/wifi → bluetooth / ui / compose / app
new_repo r2-bad; kt "$R" "$WIFI" com.sasch.cameragps.sharednew.remote.wifi "import $BT"
guard "$R"; check "R2 违例：remote/wifi 导入 bluetooth" rc_out 1 "R2 $WIFI:2 → $BT"
new_repo r2-ok; kt "$R" "$LIB_CM/ui/remote/WifiUi.kt" com.sasch.cameragps.sharednew.ui.remote "import $BT"
guard "$R"; check "R2 合法：ui/remote 导入 bluetooth" rc_is 0

# R3: bluetooth → remote/wifi
new_repo r3-bad; kt "$R" "$ORCH" com.sasch.cameragps.sharednew.bluetooth.session "import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase"
guard "$R"; check "R3 违例：bluetooth 导入 remote/wifi" rc_out 1 "R3 $ORCH:2 → com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase"
new_repo r3-ok; kt "$R" "$ORCH" com.sasch.cameragps.sharednew.bluetooth.session "import com.sasch.cameragps.sharednew.ui.device.DeviceTransitions"
guard "$R"; check "R3 合法：bluetooth 导入公共库 ui" rc_is 0

# R4: sharednew → app
new_repo r4-bad; kt "$R" "$DATA" com.sasch.cameragps.sharednew.data "import $APP_UI"
guard "$R"; check "R4 违例：公共库导入应用" rc_out 1 "R4 $DATA:2 → $APP_UI"
new_repo r4-ok; kt "$R" "$DATA" com.sasch.cameragps.sharednew.data "import com.sasch.cameragps.sharednew.ui.device.DeviceTransitions"
guard "$R"; check "R4 合法：公共库导入自身 ui 包" rc_is 0

# R5: commonMain → android/java/javax（androidMain 与 .android.kt 豁免）
new_repo r5-bad; kt "$R" "$LOG" com.sasch.cameragps.sharednew.logging "import android.util.Log"
guard "$R"; check "R5 违例：commonMain 导入平台 API" rc_out 1 "R5 $LOG:2 → android.util.Log"
new_repo r5-ok; kt "$R" "$LIB_CM/logging/PlatformLog.android.kt" com.sasch.cameragps.sharednew.logging "import android.util.Log"
guard "$R"; check "R5 合法：.android.kt 豁免平台 API" rc_is 0

# R6: app ui → android.bluetooth / android.companion
new_repo r6-bad; kt "$R" "$SCREEN" com.saschl.cameragps.ui.device "import android.bluetooth.BluetoothDevice"
guard "$R"; check "R6 违例：app ui 导入 android.bluetooth" rc_out 1 "R6 $SCREEN:2 → android.bluetooth.BluetoothDevice"
new_repo r6-ok; kt "$R" "$SVC" com.saschl.cameragps.service "import android.bluetooth.BluetoothDevice"
guard "$R"; check "R6 合法：service 导入 android.bluetooth" rc_is 0

# R7: 生产源集 → 调试保留根
new_repo r7-bad; kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"; check "R7 违例：main 导入调试保留根" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
new_repo r7-ok; kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$APP_DEBUG/debug/Caller.kt" com.saschl.cameragps.debug "import $DBG_TYPE"
guard "$R"; check "R7 合法：debug 源集引用调试保留根" rc_is 0

# LAYOUT: 包互斥与调试保留根布局
new_repo layout-mutex;
kt "$R" "$APP_MAIN/ui/panel/Panel.kt" com.saschl.cameragps.debug.ui "class Panel"
kt "$R" "$DBG" com.saschl.cameragps.debug.ui "object Panel"
guard "$R"; check "LAYOUT app 违例：main 与 debug 同包" rc_out 1 "LAYOUT app:"
new_repo layout-root;
kt "$R" "$APP_DEBUG/feature/DebugFeature.kt" com.saschl.cameragps.feature "object DebugFeature"
guard "$R"; check "LAYOUT root 违例：debug 文件包越出保留根" rc_out 1 "LAYOUT root:"
new_repo layout-ok;
kt "$R" "$APP_MAIN/debugger/Stable.kt" com.saschl.cameragps.debugger "object Stable"
kt "$R" "$DBG" com.saschl.cameragps.debug "object DebugOnly"
guard "$R"; check "LAYOUT 合法：兄弟包与保留根互不冲突" rc_is 0

# 基线只降不升：一正（下降可下调并通过）一反（增长或手改上调被拒）
new_repo base-down;
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val r: $LIB_UI? = null"
guard "$R" --init-baseline && commit "$R" baseline
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --strict
check "基线正例前提：下降未同步时 --strict 提醒失败" rc_is 1
guard "$R" --update-baseline
check "基线正例：下降后 --update-baseline 允许下调" rc_is 0
guard "$R" --strict
check "基线正例：下调后 --strict 通过" rc_is 0

new_repo base-up;
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --init-baseline && commit "$R" baseline
cp "$R/$BASE" "$TMP/base-saved"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val r: $LIB_UI? = null"
guard "$R" --update-baseline
check "基线反例：次数增长时 --update-baseline 拒绝且不改写基线" bash -c '[ "$1" -eq 1 ] && cmp -s "$2" "$3"' _ "$RC" "$R/$BASE" "$TMP/base-saved"
printf '%s | 2\n' "$SVC_KEY" >"$R/$BASE"
guard "$R" --strict
check "基线反例：手改基线放行增长被 --strict 拒绝" rc_err 1 "基线只能下降"

echo "architecture_guard_test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
