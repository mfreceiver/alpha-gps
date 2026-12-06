#!/usr/bin/env bash
# architecture_guard.sh 自测：纯离线，在临时目录搭最小仓库骨架（git init，不联网），不读写真实基线。
#   场景 1  真实仓库：当前基线下 --strict 通过
#   场景 2  读取方式（R1 样例，一次只改一个条件）：import / as 别名 / 星号 / 代码里的全限定名 / 字符串模板里；
#           注释、KDoc、字符串里的同名字样不误报；不在 service 包、目标不是 ui 包时不误报
#   场景 3  七条规则各自的正例与反例（R5 两类豁免各一正例 + 一个不豁免的反例；R7 按声明的类型与包）
#   场景 4  基线：首次建立、同次数换文件、次数下降 / 增长、--update-baseline 拒绝吸收新越界、
#           手改基线放行新越界被拒、原样迁移（改名）、删掉已提交的基线、格式错误
#   场景 5  扫描范围：未跟踪的新文件在内；build/、测试源集、非源码文件在外
#   场景 6  --git-ref 读的是那个提交的版本
#   场景 7  扫描必须真实发生：根无效、缺源集目录、0 个文件、不是 git 仓库、词法错误、缺 package、
#           包与模块不符、基线格式错误、未知参数 → rc=2
#   场景 8  Kotlin 词法：合法的换行与注释里的 import、写坏的 import、反引号名字、多美元字符串、
#           名字叫 import 的普通标识符（逐行对应复审报告里的样例表）
#   场景 9  R7 按声明：只在 debug 源集声明的类型、同包里 main 另有声明、debug 包的生产子包、
#           debug 独占包的子包、嵌套类型、类型别名、不是声明的 class / object
#   场景 10 变异验证：把守卫改坏一处，对应用例的结论必须翻转
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
GUARD="$HERE/architecture_guard.sh"
REPO=$(cd "$HERE/.." && pwd)
TMP=$(mktemp -d)
trap 'rm -rf -- "$TMP"' EXIT

PASSED=0
FAILED=0
RC=0
BIN=

APP_MAIN=app/src/main/java/com/saschl/cameragps
APP_DEBUG=app/src/debug/java/com/saschl/cameragps
LIB_CM=sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew
LIB_AM=sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew
BASE=docs/architecture-guard-baseline.txt
LIB_UI=com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
APP_UI=com.saschl.cameragps.ui.device.AssociatedPairingResult
SVC=app/src/main/java/com/saschl/cameragps/service/Svc.kt
P=app/src/main/java/com/saschl/cameragps/service
OTHER=app/src/main/java/com/saschl/cameragps/service/Other.kt
NEW=app/src/main/java/com/saschl/cameragps/service/New.kt
RENAMED=app/src/main/java/com/saschl/cameragps/service/Renamed.kt
SVC_KEY="R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $LIB_UI"
PASS="architecture-guard: PASS ("

check() {
  local what=$1
  shift
  if "$@"; then
    PASSED=$((PASSED + 1))
    echo "ok   - $what"
  else
    FAILED=$((FAILED + 1))
    echo "FAIL - $what（rc=$RC）"
    sed 's/^/       out: /' "$TMP/out" | head -4
    sed 's/^/       err: /' "$TMP/err" | head -4
  fi
}
guard() { # guard <仓库根> [参数…]：退出码 → RC，stdout → $TMP/out，stderr → $TMP/err
  local root=$1
  shift
  ARCHITECTURE_GUARD_ROOT=$root "${BIN:-$GUARD}" "$@" >"$TMP/out" 2>"$TMP/err" </dev/null
  RC=$?
}
rc_is() { [ "$RC" -eq "$1" ]; }
out_has() { grep -qF -- "$1" "$TMP/out"; }
out_lacks() { ! grep -qF -- "$1" "$TMP/out"; }
err_has() { grep -qF -- "$1" "$TMP/err"; }
rc_out() { rc_is "$1" && out_has "$2"; }
rc_err() { rc_is "$1" && err_has "$2"; }
rc_out_err() { rc_is "$1" && out_has "$2" && { [ $# -lt 3 ] || err_has "$3"; }; }
rc_err_lacks() { rc_is "$1" && ! grep -qF -- "$2" "$TMP/err"; }
kt() { # kt <根> <路径> <package> [正文行…]：写一个带 package 声明的源码文件
  local r=$1 f=$2 pkg=$3
  shift 3
  mkdir -p "$r/$(dirname "$f")"
  { printf 'package %s\n' "$pkg"; printf '%s\n' "$@"; } >"$r/$f"
}
put() { # put <根> <路径> [行…]：原样写文件（造没有 package、词法不完整的样例）
  local r=$1 f=$2
  shift 2
  mkdir -p "$r/$(dirname "$f")"
  printf '%s\n' "$@" >"$r/$f"
}
commit() { # commit <根> [说明]
  git -C "$1" add -A >/dev/null 2>&1
  git -C "$1" -c commit.gpgsign=false -c user.email=t@t -c user.name=t commit -q --no-verify -m "${2:-init}"
}
new_repo() { # new_repo <名字>：四个源集各一个干净文件 + 空基线；输出仓库根
  local r
  r=$(mktemp -d "$TMP/$1.XXXXXX")
  kt "$r" "$APP_MAIN/AppServices.kt" com.saschl.cameragps
  kt "$r" "$APP_DEBUG/debug/RuntimeOverrides.kt" com.saschl.cameragps.debug
  kt "$r" "$LIB_CM/Core.kt" com.sasch.cameragps.sharednew
  kt "$r" "$LIB_AM/Platform.android.kt" com.sasch.cameragps.sharednew
  mkdir -p "$r/docs"
  git -C "$r" init -q
  echo "$r"
}
r1_sample() { # r1_sample <名字> [正文行…]：service 包里一个文件；输出仓库根
  local r
  r=$(new_repo "$1")
  shift
  kt "$r" "$SVC" com.saschl.cameragps.service "$@"
  echo "$r"
}
lex_case() { # lex_case <名字> <说明> <退出码> <out|err> <片段> [正文行…]：一段词法样例放进 service 包，跑一次守卫
  local name=$1 what=$2 code=$3 where=$4 fragment=$5
  shift 5
  R=$(r1_sample "$name" "$@")
  guard "$R"
  check "$what" "rc_$where" "$code" "$fragment"
}
mutate() { # mutate <目录> <sed 表达式>…：复制守卫并改坏一处；锚点没命中（文件没变）时返回失败
  local dir=$1
  shift
  mkdir -p "$dir"
  cp "$HERE/architecture_guard.sh" "$HERE/architecture_guard.py" "$dir/"
  local expressions=()
  for expression in "$@"; do
    expressions+=(-e "$expression")
  done
  sed -i "${expressions[@]}" "$dir/architecture_guard.py"
  ! cmp -s "$dir/architecture_guard.py" "$HERE/architecture_guard.py"
}
echo "场景 1：真实仓库"
guard "$REPO" --strict
check "真实仓库 --strict 通过" rc_out 0 "$PASS"
check "真实仓库确实扫描到了源码" grep -Eq '扫描了 [1-9][0-9]* 个文件' "$TMP/err"

echo "场景 2：读取方式（R1 样例）"
R=$(r1_sample plain "import $LIB_UI")
guard "$R"
check "旧 import 被拦（即使没有用到）" rc_out 1 "R1 $SVC:2 → $LIB_UI"
R=$(r1_sample alias "import $LIB_UI as Receipt")
guard "$R"
check "import … as 别名同样被拦" rc_out 1 "R1 $SVC:2 → $LIB_UI"
R=$(r1_sample star "import com.sasch.cameragps.sharednew.ui.device.*")
guard "$R"
check "星号导入被拦，目标记作 a.b.*" rc_out 1 "R1 $SVC:2 → com.sasch.cameragps.sharednew.ui.device.*"
R=$(r1_sample fqn "val receipt: $LIB_UI? = null")
guard "$R"
check "代码里的全限定名被拦" rc_out 1 "R1 $SVC:2 → $LIB_UI"
R=$(r1_sample template 'val name = "receipt=${'"$LIB_UI"'::class.simpleName}"')
guard "$R"
check "字符串模板里的全限定名被拦" rc_out 1 "R1 $SVC:2 → $LIB_UI"
R=$(r1_sample member "val kind = $LIB_UI.Accepted.name")
guard "$R"
check "成员链截到类名" rc_out 1 "R1 $SVC:2 → $LIB_UI"
for set in app/src/main app/src/debug sharednew/src/commonMain sharednew/src/androidMain; do
  R=$(new_repo "java-${set//\//-}")
  put "$R" "$set/com/example/Svc.java" 'package com.example;' "import $LIB_UI;"
  guard "$R"
  check "$set 里出现 Java 源码 → 扫描错误并指出文件" \
    rc_err 2 "$set/com/example/Svc.java：受管源集里有 Java 源码，守卫还不认识它"
done
check "报错里说明了出路（扩展守卫，或者不在这个源集放 Java）" \
  err_has "要么先把守卫扩展到 Java，要么不要在这个源集放 Java"
R=$(r1_sample quiet "// import $LIB_UI" "/* import $LIB_UI */" "/** KDoc：见 [$LIB_UI] */" \
  "val text = \"$LIB_UI\"" 'val doc = """' "    import $LIB_UI" '"""')
guard "$R"
check "注释、KDoc、字符串里的同名字样不误报" rc_out 0 "architecture-guard: PASS (0 处 / 0 文件，基线外 0 处)"
R=$(new_repo outside)
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $LIB_UI"
guard "$R"
check "同一个 import 放在 service 包之外不算（R1 只管 service 包）" rc_out 0 "$PASS"
R=$(new_repo near)
kt "$R" "$SVC" com.saschl.cameragps.service \
  "import com.sasch.cameragps.sharednew.util.device.Receipt" \
  "import com.sasch.cameragps.sharednew.uiextra.Receipt" \
  "import com.saschl.cameragps.utils.device.Receipt"
guard "$R"
check "近似的目标（公共库非 ui 包、只是前缀相同的包、应用非 ui 包）不误报" rc_out 0 "$PASS"
R=$(r1_sample appui "import $APP_UI")
guard "$R"
check "R1 的另一个目标：应用的 ui 包" rc_out 1 "R1 $SVC:2 → $APP_UI"
R=$(new_repo dbgsource)
kt "$R" "$APP_DEBUG/service/DebugSvc.kt" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"
check "app/src/debug 源集里的 service 包同样受管" \
  rc_out 1 "R1 app/src/debug/java/com/saschl/cameragps/service/DebugSvc.kt:2 → $LIB_UI"

echo "场景 3：七条规则的正例与反例"
WIFI=$LIB_CM/remote/wifi/Wifi.kt
WIFI_AM=$LIB_AM/remote/wifi/AndroidWifi.kt
ORCH=$LIB_CM/bluetooth/session/Orchestrator.kt
DATA=$LIB_CM/data/Repo.kt
LOG=$LIB_CM/logging/Log.kt
SCREEN=$APP_MAIN/ui/device/Screen.kt
BT=com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
R=$(new_repo r2bt)
kt "$R" "$WIFI" com.sasch.cameragps.sharednew.remote.wifi "import $BT"
guard "$R"
check "R2 remote/wifi → bluetooth 被拦" rc_out 1 "R2 $WIFI:2 → $BT"
R=$(new_repo r2elsewhere)
kt "$R" "$LIB_CM/ui/remote/WifiUi.kt" com.sasch.cameragps.sharednew.ui.remote "import $BT"
guard "$R"
check "同一个 import 放在公共库 ui/remote 包不算（R2 只管 remote/wifi）" rc_out 0 "$PASS"
R=$(new_repo nearsource)
kt "$R" "$APP_MAIN/serviceextra/NearService.kt" com.saschl.cameragps.serviceextra "import $LIB_UI"
kt "$R" "$LIB_CM/remote/wifiextra/NearWifi.kt" com.sasch.cameragps.sharednew.remote.wifiextra "import $BT"
kt "$R" "$LIB_CM/bluetoothextra/NearBt.kt" com.sasch.cameragps.sharednew.bluetoothextra \
  "import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase"
guard "$R"
check "近似的源包（serviceextra、remote.wifiextra、bluetoothextra）不是受管的源" rc_out 0 "$PASS"
R=$(new_repo r2libui)
kt "$R" "$WIFI" com.sasch.cameragps.sharednew.remote.wifi "import com.sasch.cameragps.sharednew.ui.device.DeviceTransitions"
guard "$R"
check "R2 remote/wifi → 公共库 ui 被拦" \
  rc_out 1 "R2 $WIFI:2 → com.sasch.cameragps.sharednew.ui.device.DeviceTransitions"
R=$(new_repo r2compose)
kt "$R" "$WIFI" com.sasch.cameragps.sharednew.remote.wifi "import androidx.compose.ui.graphics.ImageBitmap"
guard "$R"
check "R2 remote/wifi → 界面框架 androidx.compose 被拦" rc_out 1 "R2 $WIFI:2 → androidx.compose.ui.graphics.ImageBitmap"
R=$(new_repo r2app)
kt "$R" "$WIFI" com.sasch.cameragps.sharednew.remote.wifi "import com.saschl.cameragps.AppServices"
guard "$R"
check "R2 remote/wifi → 应用被拦" rc_out 1 "R2 $WIFI:2 → com.saschl.cameragps.AppServices"
check "同一条命中不重复记 R4" out_lacks "R4 "
R=$(new_repo r2androidmain)
kt "$R" "$WIFI_AM" com.sasch.cameragps.sharednew.remote.wifi "import $BT"
guard "$R"
check "R2 在 androidMain 源集同样生效" rc_out 1 "R2 $WIFI_AM:2 → $BT"
R=$(new_repo r3)
kt "$R" "$ORCH" com.sasch.cameragps.sharednew.bluetooth.session "import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase"
guard "$R"
check "R3 bluetooth → remote/wifi 的 import 被拦" \
  rc_out 1 "R3 $ORCH:2 → com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase"
R=$(new_repo r3fqn)
kt "$R" "$ORCH" com.sasch.cameragps.sharednew.bluetooth.session \
  "val idle = com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase.Idle"
guard "$R"
check "R3 bluetooth → remote/wifi 的全限定名被拦" \
  rc_out 1 "R3 $ORCH:2 → com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase"
R=$(new_repo r3elsewhere)
kt "$R" "$ORCH" com.sasch.cameragps.sharednew.bluetooth.session "import com.sasch.cameragps.sharednew.ui.device.DeviceTransitions"
guard "$R"
check "bluetooth → 公共库 ui 不在 R3 里（R3 只管 remote/wifi 目标）" rc_out 0 "$PASS"
R=$(new_repo r4)
kt "$R" "$DATA" com.sasch.cameragps.sharednew.data "import $APP_UI"
guard "$R"
check "R4 公共库 → 应用被拦" rc_out 1 "R4 $DATA:2 → $APP_UI"
R=$(new_repo r4fqn)
kt "$R" "$DATA" com.sasch.cameragps.sharednew.data "val result = com.saschl.cameragps.service.LocationSenderService"
guard "$R"
check "R4 代码里的全限定名同样被拦" rc_out 1 "R4 $DATA:2 → com.saschl.cameragps.service.LocationSenderService"
R=$(new_repo r4lib)
kt "$R" "$DATA" com.sasch.cameragps.sharednew.data "import com.sasch.cameragps.sharednew.ui.device.DeviceTransitions"
guard "$R"
check "公共库引用自己的 ui 包不算（R4 只管应用目标）" rc_out 0 "$PASS"
for target in android.util.Log java.util.UUID javax.crypto.Cipher; do
  R=$(new_repo "r5${target%%.*}")
  kt "$R" "$LOG" com.sasch.cameragps.sharednew.logging "import $target"
  guard "$R"
  check "R5 commonMain 里 import $target 被拦" rc_out 1 "R5 $LOG:2 → $target"
done
R=$(new_repo r5fqn)
kt "$R" "$LOG" com.sasch.cameragps.sharednew.logging "val log = android.util.Log"
guard "$R"
check "R5 代码里的全限定名同样被拦" rc_out 1 "R5 $LOG:2 → android.util.Log"
R=$(new_repo r5star)
kt "$R" "$LOG" com.sasch.cameragps.sharednew.logging "import android.*"
guard "$R"
check "R5 星号导入 android.* 同样被拦" rc_out 1 "R5 $LOG:2 → android.*"
R=$(new_repo r5androidmain)
kt "$R" "$LIB_AM/logging/Log.kt" com.sasch.cameragps.sharednew.logging "import android.util.Log"
guard "$R"
check "R5 豁免正例：androidMain 源集里的平台 API 不计" rc_out_err 0 "$PASS" "豁免 1 处 / 1 文件"
R=$(new_repo r5suffix)
kt "$R" "$LIB_CM/logging/PlatformLog.android.kt" com.sasch.cameragps.sharednew.logging "import android.util.Log"
guard "$R"
check "R5 豁免正例：文件名以 .android.kt 结尾的不计" rc_out_err 0 "$PASS" "豁免 1 处 / 1 文件"
R=$(new_repo r5nosuffix)
kt "$R" "$LIB_CM/logging/PlatformLog.kt" com.sasch.cameragps.sharednew.logging "import android.util.Log"
guard "$R"
check "R5 反例：同内容、文件名不带 .android.kt → 不豁免" \
  rc_out 1 "R5 $LIB_CM/logging/PlatformLog.kt:2 → android.util.Log"
R=$(new_repo r5app)
kt "$R" "$SVC" com.saschl.cameragps.service "import android.util.Log"
guard "$R"
check "应用代码用平台 API 不在 R5 里（R5 只管公共库）" rc_out 0 "$PASS"
for target in android.bluetooth.BluetoothDevice android.companion.CompanionDeviceManager; do
  R=$(new_repo "r6${target##*.}")
  kt "$R" "$SCREEN" com.saschl.cameragps.ui.device "import $target"
  guard "$R"
  check "R6 应用的 ui 包 → $target 被拦" rc_out 1 "R6 $SCREEN:2 → $target"
done
R=$(new_repo r6service)
kt "$R" "$SVC" com.saschl.cameragps.service "import android.bluetooth.BluetoothDevice"
guard "$R"
check "service 包用 android.bluetooth 不在 R6 里（R6 只管 ui 包）" rc_out 0 "$PASS"
R=$(new_repo r6near)
kt "$R" "$SCREEN" com.saschl.cameragps.ui.device "import androidx.bluetooth.BluetoothDevice"
guard "$R"
check "R6 近似前缀（androidx.bluetooth）不误报" rc_out 0 "$PASS"
PREVIEW=$APP_DEBUG/ui/preview/GlassComponentsPreview.kt
PREVIEW_PKG=com.saschl.cameragps.ui.preview
R=$(new_repo r7)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.GlassComponentsPreview"
guard "$R"
check "R7 main 引用只存在于 debug 源集的包被拦" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $PREVIEW_PKG.GlassComponentsPreview"
R=$(new_repo r7lib)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$LIB_CM/Core.kt" com.sasch.cameragps.sharednew "val preview = $PREVIEW_PKG.GlassComponentsPreview"
guard "$R"
check "R7 公共库里的全限定名同样被拦" \
  rc_out 1 "R7 $LIB_CM/Core.kt:2 → $PREVIEW_PKG.GlassComponentsPreview"
R=$(new_repo r7debugsource)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$APP_DEBUG/debug/RuntimeOverrides.kt" com.saschl.cameragps.debug "import $PREVIEW_PKG.GlassComponentsPreview"
guard "$R"
check "debug 源集引用调试包不算（R7 不管 app/src/debug）" rc_out 0 "$PASS"
R=$(new_repo r7pkgstar)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.*"
guard "$R"
check "R7 星号导入只在 debug 声明的包被拦" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $PREVIEW_PKG.*"
R=$(new_repo r7sharedpkg)
kt "$R" "$PREVIEW" "$PREVIEW_PKG" "class GlassComponentsPreview"
kt "$R" "$APP_MAIN/ui/preview/SharedPreview.kt" "$PREVIEW_PKG" "class SharedPreview"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.*"
guard "$R"
check "main 与 debug 共有的包：星号导入只按包判断，不命中" rc_out 0 "$PASS"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.GlassComponentsPreview"
guard "$R"
check "同一个包：按名字导入只在 debug 声明的类型 → 命中" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $PREVIEW_PKG.GlassComponentsPreview"
echo "场景 4：基线"
R=$(new_repo base)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"
check "没有基线：越界即失败" rc_out 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)"
guard "$R" --update-baseline
check "--update-baseline 首次建立基线" rc_out 0 "architecture-guard: 基线已首次建立（1 条 / 共 1 处）"
check "首次建立的基线含这一个键" grep -qxF -- "$SVC_KEY | 1" "$R/$BASE"
guard "$R" --strict
check "基线覆盖后 --strict 通过" rc_out 0 "architecture-guard: PASS (1 处 / 1 文件，基线外 0 处)"
commit "$R" base
cp "$R/$BASE" "$TMP/base-saved"
kt "$R" "$SVC" com.saschl.cameragps.service
kt "$R" "$OTHER" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"
check "同次数换到另一个文件：默认模式失败（新键）" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Other.kt | $LIB_UI | 当前 1，基线 0"
check "非严格模式只提示旧键过期" err_has "note architecture_guard: 过期键（已消失，删除这一行）：$SVC_KEY"
guard "$R" --strict
check "严格模式同时拒绝新键与过期键" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "FAIL architecture_guard: 过期键（已消失，删除这一行）：$SVC_KEY"
check "同次数换到另一个文件被点名为疑似迁移（单独评审）" \
  err_has "note architecture_guard: 疑似文件改名或原样迁移（规则、目标与次数都相同）：$SVC → $OTHER"
guard "$R" --update-baseline
check "--update-baseline 不把新文件吸收进基线" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处；拒绝更新基线)" "拒绝更新基线"
check "被拒绝时基线文件不变" cmp -s "$R/$BASE" "$TMP/base-saved"
rm "$R/$OTHER"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --strict
check "还原后 --strict 通过" rc_out 0 "$PASS"

R=$(new_repo decrease)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
guard "$R" --update-baseline
check "首次建立记录同一个键的两处" rc_out 0 "architecture-guard: 基线已首次建立（1 条 / 共 2 处）"
commit "$R" decrease
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"
check "次数下降未同步：默认模式只提示" rc_out_err 0 "$PASS" \
  "note architecture_guard: 过期键（把 2 改为 1）：$SVC_KEY"
guard "$R" --strict
check "次数下降未同步：严格模式失败" rc_out_err 1 "architecture-guard: FAIL (基线外 0 处，过期键 1 条)" \
  "FAIL architecture_guard: 过期键（把 2 改为 1）：$SVC_KEY"
sed -i '1i # 保留原因：等待公共库把数据类型下沉之后再处理' "$R/$BASE"
guard "$R" --update-baseline
check "--update-baseline 把 2 改为 1" rc_out 0 "architecture-guard: 基线已更新（移除 0 条，下调 1 条；余 1 条 / 共 1 处）"
check "基线里现在是 1" grep -qxF -- "$SVC_KEY | 1" "$R/$BASE"
check "更新保留注释行" grep -qF '# 保留原因：等待公共库把数据类型下沉之后再处理' "$R/$BASE"
guard "$R" --strict
check "更新后 --strict 通过" rc_out 0 "$PASS"
guard "$R" --update-baseline
check "没有可下调的键时提示无需更新" rc_out 0 "architecture-guard: 基线无需更新（1 条 / 共 1 处）"

R=$(new_repo increase)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --update-baseline
commit "$R" increase
cp "$R/$BASE" "$TMP/increase-saved"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
guard "$R"
check "次数增长即失败" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" \
  "基线外次数增长：$SVC_KEY | 当前 2，基线 1"
guard "$R" --update-baseline
check "--update-baseline 拒绝吸收次数增长" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处；拒绝更新基线)"
check "基线未被改写" cmp -s "$R/$BASE" "$TMP/increase-saved"

R=$(new_repo handedit)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --update-baseline
commit "$R" handedit
cp "$R/$BASE" "$TMP/handedit-saved"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
guard "$R" --update-baseline
check "新增越界后 --update-baseline 被拒" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处；拒绝更新基线)"
check "新增越界后基线文件不变" cmp -s "$R/$BASE" "$TMP/handedit-saved"
NEW_KEY="R1 | app/src/main | java/com/saschl/cameragps/service/New.kt | $LIB_UI"
printf '%s | 1\n' "$NEW_KEY" >>"$R/$BASE"
cp "$R/$BASE" "$TMP/handedit-edited"
guard "$R" --strict
check "手改基线放行新越界：--strict 拒绝" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" \
  "基线只能下降：R1 | $LIB_UI | 工作区合计 2 > HEAD 1"
guard "$R"
check "手改基线放行新越界：默认模式也拒绝" rc_err 1 "基线只能下降"
guard "$R" --update-baseline
check "手改基线放行新越界：--update-baseline 拒绝" \
  rc_out_err 1 "architecture-guard: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)" "基线相对 HEAD 有新增或上升，拒绝更新"
check "手改后的基线没有被静默重写" cmp -s "$R/$BASE" "$TMP/handedit-edited"
sed -i '/New\.kt/d' "$R/$BASE"
rm "$R/$NEW"
mv "$R/$SVC" "$R/$RENAMED"
guard "$R" --strict
check "文件改名后旧键过期、新键出现 → 严格模式失败" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Renamed.kt | $LIB_UI | 当前 1，基线 0"
check "改名被点名为疑似迁移" \
  err_has "note architecture_guard: 疑似文件改名或原样迁移（规则、目标与次数都相同）：$SVC → $RENAMED"
sed -i 's#service/Svc\.kt#service/Renamed.kt#' "$R/$BASE"
guard "$R" --strict
check "原样迁移（改路径、合计不变）后 --strict 通过" rc_out 0 "$PASS"
mv "$R/$RENAMED" "$R/$SVC"
sed -i 's#service/Renamed\.kt#service/Svc.kt#' "$R/$BASE"
rm "$R/$BASE"
guard "$R"
check "工作区删掉已提交的基线 → 扫描错误" rc_err 2 "基线文件不存在但 HEAD 里有"

R=$(new_repo format)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --update-baseline
GOOD=$(tail -1 "$R/$BASE")
bad_lines=(
  "R9 | app/src/main | $P/Svc.kt | com.example.X | 1"
  "R1 | app/src/test | $P/Svc.kt | com.example.X | 1"
  "R1 | app/src/main | app/src/main/$P/Svc.kt | com.example.X | 1"
  "R1 | app/src/main | $P/Svc.kt | com.example.X | 0"
  "R1 | app/src/main | $P/Svc.kt | com.example.X | 2 处"
  "R1 | app/src/main | $P/Svc.kt | com.example.X"
  "R1 | app/src/main | $P/Svc.kt | com..X | 1"
  "R1 | app/src/main | $P/Svc.kt | com.example.X | 1"
)
for bad in "${bad_lines[@]}"; do
  printf '%s\n%s\n' "$GOOD" "$bad" >"$R/$BASE"
  guard "$R"
  check "基线格式错误被拒绝：$bad" rc_err 2 "第 2 行"
done
printf '%s\n' "$GOOD" >"$R/$BASE"
guard "$R" --strict
check "去掉坏行后恢复通过" rc_out 0 "$PASS"

echo "场景 5：扫描范围"
R=$(new_repo scope)
commit "$R" scope
kt "$R" "$NEW" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"
check "未跟踪的新文件在扫描内" rc_out 1 "R1 $NEW:2 → $LIB_UI"
rm "$R/$NEW"
kt "$R" app/build/generated/source/Svc.kt com.saschl.cameragps.service "import $LIB_UI"
kt "$R" sharednew/build/generated/source/Svc.kt com.sasch.cameragps.sharednew.remote.wifi "import $BT"
kt "$R" app/src/test/java/com/saschl/cameragps/service/T.kt com.saschl.cameragps.service "import $LIB_UI"
kt "$R" app/src/androidTest/java/com/saschl/cameragps/service/T.kt com.saschl.cameragps.service "import $LIB_UI"
kt "$R" "$P/build/Generated.kt" com.saschl.cameragps.service "import $LIB_UI"
for set in commonTest androidHostTest androidInstrumentedTest; do
  kt "$R" "sharednew/src/$set/kotlin/com/sasch/cameragps/sharednew/remote/wifi/T.kt" \
    com.sasch.cameragps.sharednew.remote.wifi "import $BT"
done
put "$R" app/src/main/res/values/strings.xml \
  '<resources><string name="x">import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt</string></resources>'
put "$R" "$P/Preview.kt.bak" "import $LIB_UI"
put "$R" "$P/notes.txt" "import $LIB_UI"
put "$R" app/src/main/AndroidManifest.xml '<manifest package="com.saschl.cameragps" />'
put "$R" app/src/debug/AndroidManifest.xml '<manifest package="com.saschl.cameragps" />'
put "$R" "$P/Preview.kt.bak" "import $LIB_UI"
put "$R" "$P/notes.txt" "import $LIB_UI"
guard "$R"
check "build/、测试源集、非源码文件（含清单）不在扫描内" rc_out_err 0 "$PASS" "扫描了 4 个文件"
kt "$R" "$P/Second.kt" com.saschl.cameragps.service
guard "$R"
check "扫描数量随源码文件变化（4 → 5）" err_has "扫描了 5 个文件"

echo "场景 6：--git-ref"
R=$(new_repo gitref)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
commit "$R" gitref
kt "$R" "$SVC" com.saschl.cameragps.service "import $APP_UI"
kt "$R" "$NEW" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --git-ref HEAD
check "--git-ref 读的是那个提交里的版本" rc_out_err 1 "R1 $SVC:2 → $LIB_UI" "（HEAD）"
check "工作区里未提交的改动不进 --git-ref" out_lacks "New.kt"
guard "$R"
check "默认模式看的是工作区" rc_out 1 "R1 $NEW:2 → $LIB_UI"
git -C "$R" tag v1 HEAD
guard "$R" --git-ref v1
check "--git-ref 接受 tag" rc_out 1 "R1 $SVC:2 → $LIB_UI"
guard "$R" --git-ref no-such-ref
check "--git-ref 的提交不存在 → 扫描错误" rc_is 2
R=$(new_repo javahistory)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
commit "$R" clean
put "$R" "$P/Legacy.java" 'package com.saschl.cameragps.service;'
guard "$R"
check "工作区里有 Java：扫描错误" rc_err 2 "$P/Legacy.java：受管源集里有 Java 源码"
guard "$R" --git-ref HEAD
check "那个提交里没有 Java：--git-ref 照常扫描" rc_out 1 "R1 $SVC:2 → $LIB_UI"
commit "$R" java
guard "$R" --git-ref HEAD
check "提交里有 Java：--git-ref 同样报错并指出文件" rc_err 2 "HEAD 的 $P/Legacy.java：受管源集里有 Java 源码"
guard "$R" --git-ref HEAD --update-baseline
check "--git-ref 不能与 --update-baseline 同用" rc_is 2
guard "$R" --git-ref --strict
check "--git-ref 的值不能以 - 开头" rc_is 2
guard "$REPO" --strict
cp "$TMP/out" "$TMP/real-default.out"
guard "$REPO" --git-ref HEAD --strict
check "真实仓库 --git-ref HEAD 与工作区扫描的命中一致" cmp -s "$TMP/out" "$TMP/real-default.out"

echo "场景 7：扫描必须真实发生"
guard /dev/null
check "ROOT=/dev/null → 扫描错误" rc_err 2 "仓库根不存在或不是目录"
guard "$TMP/does-not-exist"
check "根目录不存在 → 扫描错误" rc_err 2 "仓库根不存在或不是目录"
R=$(new_repo nodirs)
rm -rf "$R/app/src/debug"
guard "$R"
check "缺源集目录 → 扫描错误" rc_err 2 "扫描目录缺失"
R=$(new_repo nofiles)
find "$R" -name '*.kt' -delete
guard "$R"
check "扫描到 0 个文件 → 扫描错误" rc_err 2 "扫描了 0 个文件"
R=$(new_repo nogit)
rm -rf "$R/.git"
guard "$R"
check "不是 git 仓库 → 扫描错误" rc_err 2 "git ls-files 失败"
R=$(new_repo unterminated)
kt "$R" "$SVC" com.saschl.cameragps.service 'val s = "abc'
guard "$R"
check "字符串未结束 → 扫描错误" rc_err 2 "$SVC：第 2 行的字符串未结束"
kt "$R" "$SVC" com.saschl.cameragps.service 'val s = "x ${a'
guard "$R"
check "字符串模板未结束 → 扫描错误" rc_err 2 "第 2 行的字符串模板未结束"
kt "$R" "$SVC" com.saschl.cameragps.service '/* 没有结束的块注释'
guard "$R"
check "块注释未结束 → 扫描错误" rc_err 2 "第 2 行的块注释未结束"
R=$(new_repo badimport)
put "$R" "$SVC" 'package com.saschl.cameragps.service' 'import com.saschl.cameragps..ui'
guard "$R"
check "import 无法解析 → 扫描错误" rc_err 2 "import 无法解析"
R=$(new_repo nopackage)
put "$R" "$SVC" "import $LIB_UI"
guard "$R"
check "没有 package 声明 → 扫描错误" rc_err 2 "没有 package 声明"
R=$(new_repo wrongmodule)
put "$R" "$LIB_CM/core/X.kt" 'package com.saschl.cameragps.service'
guard "$R"
check "公共库文件声明了应用的包 → 扫描错误" rc_err 2 "与所在模块不符"
R=$(new_repo foreignpackage)
put "$R" "$SVC" 'package org.example.service' "import $LIB_UI"
guard "$R"
check "应用文件声明了别的包 → 扫描错误" rc_err 2 "与所在模块不符"
R=$(new_repo usage)
guard "$R" --no-such-option
check "未知参数 → 用法错误" rc_is 2
guard "$R" --help
check "--help → 0" rc_out 0 "R7"
guard "$R" -h
check "-h 打印头注释 → 0" rc_out 0 "声明的类型（类 / 对象 / 接口 / 类型别名）与包"
check "-h 只打印头注释" out_lacks "set -uo pipefail"
echo "场景 8：Kotlin 词法（逐行对应复审报告的样例表）"
UI=com.saschl.cameragps.ui
RECEIPT=$UI.Receipt
lex_case lex-keyword-eol "关键字后换行：Kotlin 拒绝，守卫报扫描错误" 2 err "import 无法解析" "import" "$RECEIPT"
lex_case lex-dot-eol "点后换行：Kotlin 拒绝，守卫报扫描错误" 2 err "import 无法解析" "import com.saschl.cameragps." "ui.Receipt"
lex_case lex-before-dot "点前换行：合法的 import，照常拦下并给出完整目标" 1 out "R1 $SVC:2 → $RECEIPT" \
  "import com.saschl.cameragps" ".ui.Receipt"
lex_case lex-comment "点之间夹注释：合法的 import，照常拦下并给出完整目标" 1 out "R1 $SVC:2 → $RECEIPT" \
  "import com.saschl.cameragps./* 注释 */ui.Receipt"
lex_case lex-before-as "as 前换行：合法的 import，照常拦下" 1 out "R1 $SVC:2 → $RECEIPT" "import $RECEIPT" "as ReceiptAlias"
lex_case lex-after-as "as 后换行：Kotlin 拒绝，守卫报扫描错误" 2 err "import 无法解析" "import $RECEIPT as" "ReceiptAlias"
R=$(r1_sample lex-one-line)
put "$R" "$SVC" "package com.saschl.cameragps.service; import $RECEIPT; val x = 0"
guard "$R"
check "同一行里的 package、import、声明：import 所在行是第 1 行" rc_out 1 "R1 $SVC:1 → $RECEIPT"
R=$(r1_sample lex-one-line-no-semi)
put "$R" "$SVC" "package com.saschl.cameragps.service import $RECEIPT"
guard "$R"
check "同一行不加分号的 import 被拦" rc_out 1 "R1 $SVC:1 → $RECEIPT"
R=$(r1_sample lex-two-imports)
put "$R" "$SVC" "package com.saschl.cameragps.service import $APP_UI import $RECEIPT"
guard "$R"
check "同一行两个 import 都被拦" rc_out 1 "R1 $SVC:1 → $APP_UI"
check "同一行两个 import 各算一处" out_has "architecture-guard: FAIL (基线外 2 处，过期键 0 条)"
lex_case lex-backtick-segments "逐段反引号的普通标识符规范化成限定名" 1 out "R1 $SVC:2 → $RECEIPT" \
  "import com.saschl.cameragps.\`ui\`.\`Receipt\` as ReceiptAlias"
lex_case lex-alias "as 别名不进目标" 1 out "R1 $SVC:2 → $RECEIPT" "import $RECEIPT as R"
lex_case lex-star "星号导入的目标记作 a.b.*" 1 out "R1 $SVC:2 → $UI.*" "import $UI.*"
lex_case lex-annotation "注解里的全限定名" 1 out "R1 $SVC:2 → $UI.Mark" "@$UI.Mark class A"
lex_case lex-generic "泛型里的全限定名" 1 out "R1 $SVC:2 → $RECEIPT" "val x: List<$RECEIPT?>? = null"
lex_case lex-nested-template "嵌套模板只报一处（内层）" 1 out "R1 $SVC:2 → $RECEIPT" \
  'val x = "x ${ "y ${'"$RECEIPT"'::class.simpleName}" }"'
check "嵌套模板只有一处命中" out_has "architecture-guard: FAIL (基线外 1 处，过期键 0 条)"
lex_case lex-kdoc "KDoc 里的引用不误报" 0 out "architecture-guard: PASS (0 处 / 0 文件，基线外 0 处)" "/** [$RECEIPT] */ val x = 0"
lex_case lex-char "字符字面量里的引号与花括号不开启字符串" 0 out "$PASS" "val c = '\"'; val b = '}'"
lex_case lex-char-then-template "字符字面量之后同一行的字符串模板照常读取" 1 out "R1 $SVC:2 → $RECEIPT" \
  "val c = '\"'; val b = '}'; val x = \"\${$RECEIPT}\""
lex_case lex-char-escape "转义的字符字面量不开启字符串" 0 out "$PASS" "val c = '\\u0027'; val b = '\\u007D'"
lex_case lex-char-escape-then-template "转义的字符字面量之后同一行的字符串模板照常读取" 1 out "R1 $SVC:2 → $RECEIPT" \
  "val c = '\\u0027'; val b = '\\u007D'; val x = \"\${$RECEIPT}\""
lex_case lex-escaped-interpolation "转义的 \${ 是字面文本" 0 out "$PASS" 'val x = "quoted \" \${'"$RECEIPT"'}"'
lex_case lex-template-char "模板里的字符字面量不截断模板" 1 out "R1 $SVC:2 → $RECEIPT" \
  "val x = \"\${ if ('}' == '\\u007D') $RECEIPT::class else Unit::class }\""
lex_case lex-multidollar-one "多美元字符串里的单美元 \${…} 是字面文本" 0 out "$PASS" 'val x = $$"""文字 ${'"$RECEIPT"'}"""'
lex_case lex-multidollar-two "多美元字符串里的双美元 \$\${…} 才是插值" 1 out "R1 $SVC:2 → $RECEIPT" \
  'val x = $$"""$${'"$RECEIPT"'::class}"""'
lex_case lex-three-dollars-one "三个 $ 开头的字符串里两个 $ 接 { 仍是字面文本" 0 out "$PASS" \
  'val x = $$$"""$${'"$RECEIPT"'}"""'
lex_case lex-three-dollars-two "三个 $ 开头的字符串里三个 $ 接 { 才是插值" 1 out "R1 $SVC:2 → $RECEIPT" \
  'val x = $$$"""$$${'"$RECEIPT"'}"""'
lex_case lex-plain-two-dollars "普通字符串同样按多美元规则：两个 $ 开头时单美元是字面文本" 0 out "$PASS" \
  'val x = $$"${'"$RECEIPT"'}"'
lex_case lex-plain-two-dollars-two "普通字符串两个 $ 开头、两个 $ 接 { 是插值" 1 out "R1 $SVC:2 → $RECEIPT" \
  'val x = $$"$${'"$RECEIPT"'}"'
lex_case lex-backtick-space-import "含空格的反引号标识符：import 的目标是完整限定名" 1 out "R1 $SVC:2 → $UI.\`A B\`" \
  "import $UI.\`A B\`"
lex_case lex-backtick-space-fqn "含空格的反引号标识符：全限定名的目标是完整限定名" 1 out "R1 $SVC:2 → $UI.\`A B\`" \
  "val x: $UI.\`A B\`? = null"
lex_case lex-backtick-alias "含空格的反引号别名不进目标（允许边不误报）" 0 out "$PASS" \
  "import com.saschl.cameragps.Safe as \`A B\`"
lex_case lex-backtick-pipe "反引号里的 | 无法在基线里往返：import 按无法解析处理" 2 err "import 无法解析" "import $UI.\`x|y\`"
lex_case lex-backtick-quote "反引号名字里的引号不开启字符串" 1 out "R1 $SVC:2 → $RECEIPT" \
  "val s = \`a\"\` + \"\${$RECEIPT}\""
lex_case lex-import-as-name "val import = 1：import 是普通名字" 0 out "$PASS" "val import = 1"
lex_case lex-import-as-property "Holder(val import: Int).import：import 是普通名字" 0 out "$PASS" \
  "class Holder(val import: Int)" "val x get() = Holder(1).import"
lex_case lex-import-as-parameter "函数里的 import 参数是普通名字" 0 out "$PASS" "fun f(import: Int) = import"
R=$(r1_sample lex-backtick-baseline "import $UI.\`A B\`")
guard "$R" --update-baseline
check "含空格的反引号目标原样写进基线" \
  grep -qxF -- "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.\`A B\` | 1" "$R/$BASE"
guard "$R" --strict
check "含空格的反引号目标在基线里往返之后 --strict 通过" rc_out 0 "$PASS"
kt "$R" "$SVC" com.saschl.cameragps.service "import $UI.\`C D\`"
guard "$R" --strict
check "A B 换成 C D 是另一个键，旧键不再抵账" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.\`C D\` | 当前 1，基线 0"

echo "场景 9：R7 按声明"
DBG=$APP_DEBUG/debug/RuntimeOverrides.kt
DBG_TYPE=com.saschl.cameragps.debug.RuntimeOverrides
SEAM=$APP_MAIN/debug/Seam.kt
R=$(new_repo r7decl)
kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"
check "main 引用只在 debug 源集声明的类型被拦（同包里 main 另有声明不算豁免）" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7nested)
kt "$R" "$DBG" com.saschl.cameragps.debug "class RuntimeOverrides { class Inner }"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE.Inner"
guard "$R"
check "嵌套类型记到外层声明上" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7alias)
kt "$R" "$DBG" com.saschl.cameragps.debug "typealias RuntimeOverrides = Any"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"
check "类型别名同样算声明" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7interface)
kt "$R" "$DBG" com.saschl.cameragps.debug "interface RuntimeOverrides"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val overrides: $DBG_TYPE? = null"
guard "$R"
check "接口同样算声明（全限定名引用）" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7libdecl)
kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$LIB_CM/Core.kt" com.sasch.cameragps.sharednew "val overrides = $DBG_TYPE"
guard "$R"
check "公共库引用 debug 专属类型同样被拦" rc_out 1 "R7 $LIB_CM/Core.kt:2 → $DBG_TYPE"
R=$(new_repo r7local)
kt "$R" "$DBG" com.saschl.cameragps.debug "val c = String::class" "fun make() = object : Runnable { override fun run() {} }" \
  "fun helper() { class Local }"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debug.String" \
  "import com.saschl.cameragps.debug.Runnable" "import com.saschl.cameragps.debug.Local"
guard "$R"
check "::class、匿名 object、函数里的局部类不是声明" rc_out 0 "$PASS"
R=$(new_repo r7prodsub)
kt "$R" "$APP_DEBUG/feature/DebugFeature.kt" com.saschl.cameragps.feature "object DebugFeature"
kt "$R" "$APP_MAIN/feature/prod/Stable.kt" com.saschl.cameragps.feature.prod "object Stable"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.feature.prod.Stable"
guard "$R"
check "debug 包的生产子包不是调试专属" rc_out 0 "$PASS"
R=$(new_repo r7subdecl)
kt "$R" "$APP_DEBUG/debugonly/Only.kt" com.saschl.cameragps.debugonly "object Only"
kt "$R" "$APP_DEBUG/debugonly/preview/Probe.kt" com.saschl.cameragps.debugonly.preview "object Probe"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val probe = com.saschl.cameragps.debugonly.preview.Probe"
guard "$R"
check "debug 独占包的子包：按声明的类型拦下" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debugonly.preview.Probe"
R=$(new_repo r7subfn)
kt "$R" "$APP_DEBUG/debugonly/Only.kt" com.saschl.cameragps.debugonly "object Only"
kt "$R" "$APP_DEBUG/debugonly/preview/Probe.kt" com.saschl.cameragps.debugonly.preview "fun probe() {}"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val probe = com.saschl.cameragps.debugonly.preview.probe()" \
  "import com.saschl.cameragps.debugonly.preview.probe"
guard "$R"
check "debug 独占包的子包：顶层函数的全限定名同样拦下（按包判断）" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debugonly.preview.probe"
check "debug 独占包的子包：import 与全限定名各算一处" out_has "architecture-guard: FAIL (基线外 2 处，过期键 0 条)"
echo "场景 10：变异验证（改坏守卫的一处，对应用例的结论必须翻转）"
R=$(r1_sample mut-fqn "val receipt: $LIB_UI? = null")
check "变异 1 改动了守卫（不再读代码里的全限定名）" \
  mutate "$TMP/mut1" 's/sorted(imports + list(qualified_names(tokens, skip)))/sorted(imports)/'
BIN="$TMP/mut1/architecture_guard.sh" guard "$R"
BIN=
check "变异 1 被发现：全限定名样例不再被拦" rc_is 0
R=$(r1_sample mut-comment "/* import $LIB_UI */")
check "变异 2 改动了守卫（不再跳过块注释）" mutate "$TMP/mut2" 's#if token == "/\*":#if token == "/*" and False:#'
BIN="$TMP/mut2/architecture_guard.sh" guard "$R"
BIN=
check "变异 2 被发现：块注释里的字样被误报" rc_is 1
R=$(r1_sample mut-template 'val name = "receipt=${'"$LIB_UI"'::class.simpleName}"')
check "变异 3 改动了守卫（不读字符串模板里的代码）" mutate "$TMP/mut3" 's/yield from self.code(in_template=True)/pass/'
BIN="$TMP/mut3/architecture_guard.sh" guard "$R"
BIN=
check "变异 3 被发现：字符串模板里的全限定名不再被拦" rc_is 0
R=$(r1_sample mut-rule "import $LIB_UI")
check "变异 4 改动了守卫（R1 不再判违规）" mutate "$TMP/mut4" 's/return "R1", target/return None/'
BIN="$TMP/mut4/architecture_guard.sh" guard "$R"
BIN=
check "变异 4 被发现：service → ui 的 import 不再被拦" rc_is 0
R=$(new_repo mut-scope)
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $LIB_UI"
check "变异 5 改动了守卫（R1 扩大到整个应用包）" \
  mutate "$TMP/mut5" 's/under(source.package, APP_PACKAGE + ".service")/under(source.package, APP_PACKAGE)/'
BIN="$TMP/mut5/architecture_guard.sh" guard "$R"
BIN=
check "变异 5 被发现：service 包之外的引用被误拦" rc_is 1
R=$(new_repo mut-r7)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.GlassComponentsPreview"
check "变异 6 改动了守卫（R7 不再判违规）" mutate "$TMP/mut6" 's/return "R7", leaked/return None/'
BIN="$TMP/mut6/architecture_guard.sh" guard "$R"
BIN=
check "变异 6 被发现：引用 debug 专属包不再被拦" rc_is 0
R=$(new_repo mut-strict)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
guard "$R" --update-baseline
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
check "变异 7 改动了守卫（严格模式不再拒绝过期键）" \
  mutate "$TMP/mut7" 's/if outside or grown or (stale and args.strict):/if outside or grown:/'
BIN="$TMP/mut7/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 7 被发现：过期键在严格模式下不再导致失败" rc_is 0
R=$(new_repo mut-label)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
guard "$R" --update-baseline
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
check "变异 7b 改动了守卫（过期键在严格模式下只打印 note）" \
  mutate "$TMP/mut7b" "s/'FAIL' if strict else 'note'/'note'/"
BIN="$TMP/mut7b/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 7b 被发现：过期键不再以 FAIL 报出" rc_err_lacks 1 "FAIL architecture_guard: 过期键"
R=$(new_repo mut-absorb)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --update-baseline
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
check "变异 8 改动了守卫（--update-baseline 不再拒绝新越界）" mutate "$TMP/mut8" 's/if outside:/if False:/'
BIN="$TMP/mut8/architecture_guard.sh" guard "$R" --update-baseline
BIN=
check "变异 8 被发现：新越界被吸收进基线" rc_is 0
R=$(new_repo mut-ratchet)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --update-baseline
commit "$R" mut-ratchet
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
printf 'R1 | app/src/main | java/com/saschl/cameragps/service/New.kt | %s | 1\n' "$LIB_UI" >>"$R/$BASE"
check "变异 9 改动了守卫（不再与 HEAD 里已提交的基线比对）" \
  mutate "$TMP/mut9" 's/if work_totals\[pair\] > head_totals.get(pair, 0):/if False:/' \
  's/keep = min(count, room.get(pair, 0))/keep = count/'
BIN="$TMP/mut9/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 9 被发现：手改基线放行的新越界通过了 --strict" rc_is 0
R=$(new_repo mut-java)
put "$R" "$APP_MAIN/service/Legacy.java" 'package com.saschl.cameragps.service;' "import $LIB_UI;"
check "变异 10 改动了守卫（受管源集里的 Java 被静默跳过）" mutate "$TMP/mut10" 's/if path.endswith(FOREIGN_SUFFIXES):/if False:/'
BIN="$TMP/mut10/architecture_guard.sh" guard "$R"
BIN=
check "变异 10 被发现：Java 源码不再报错" rc_is 0
R=$(r1_sample mut-multidollar 'val x = $$"""文字 ${'"$LIB_UI"'}"""')
check "变异 11 改动了守卫（不按多美元前缀判断插值）" mutate "$TMP/mut11" 's/max(1, len(token) - len(quote))/1/'
BIN="$TMP/mut11/architecture_guard.sh" guard "$R"
BIN=
check "变异 11 被发现：字面文本被当成插值" rc_is 1
R=$(r1_sample mut-import-name "class Holder(val import: Int)" "val x get() = Holder(1).import")
check "变异 12 改动了守卫（不再区分指令与普通名字 import）" mutate "$TMP/mut12" \
  's/if previous not in DIRECTIVE_ENDERS and index - 1 not in skip and previous_line == tokens\[index\]\[1\]:/if False:/'
BIN="$TMP/mut12/architecture_guard.sh" guard "$R"
BIN=
check "变异 12 被发现：普通名字 import 被当成写坏的指令" rc_is 2
R=$(r1_sample mut-eol "import com.saschl.cameragps" ".ui.Receipt")
check "变异 13 改动了守卫（点前换行的合法 import 被当成写坏了）" \
  mutate "$TMP/mut13" 's/parts.append(take_name(dot_line))/parts.append(take_name(line))/'
BIN="$TMP/mut13/architecture_guard.sh" guard "$R"
BIN=
check "变异 13 被发现：合法的换行 import 报扫描错误" rc_is 2
R=$(r1_sample mut-backtick 'import com.saschl.cameragps.`ui`.Receipt')
check "变异 14 改动了守卫（反引号里的普通标识符不再规范化）" \
  mutate "$TMP/mut14" 's/return inner if IDENTIFIER.fullmatch(inner) else token/return token/'
BIN="$TMP/mut14/architecture_guard.sh" guard "$R"
BIN=
check "变异 14 被发现：目标里的反引号没有去掉，规则匹配不上" rc_is 0
R=$(new_repo mut-decl)
kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
check "变异 15 改动了守卫（不再收集只在 debug 声明的类型）" mutate "$TMP/mut15" \
  's/return {symbol for symbol, owners in types.items() if owners == {True}}, packages/return set(), packages/'
BIN="$TMP/mut15/architecture_guard.sh" guard "$R"
BIN=
check "变异 15 被发现：引用 debug 专属类型不再被拦" rc_is 0
R=$(new_repo mut-prodsub)
kt "$R" "$APP_DEBUG/feature/DebugFeature.kt" com.saschl.cameragps.feature "object DebugFeature"
kt "$R" "$APP_MAIN/feature/prod/Stable.kt" com.saschl.cameragps.feature.prod "object Stable"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.feature.prod.Stable"
check "变异 16 改动了守卫（所在包只看 debug 声明的包）" \
  mutate "$TMP/mut16" 's/if package is None or not packages\[package\]:/if package is None:/'
BIN="$TMP/mut16/architecture_guard.sh" guard "$R"
BIN=
check "变异 16 被发现：生产子包被当成调试专属" rc_is 1

echo "architecture_guard_test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
