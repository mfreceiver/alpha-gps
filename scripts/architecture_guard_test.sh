#!/usr/bin/env bash
# architecture_guard.sh 自测：纯离线，在临时目录搭最小仓库骨架（git init，不联网），不读写真实基线。
#   场景 1  真实仓库：当前基线下 --strict 通过
#   场景 2  读取方式（R1 样例，一次只改一个条件）：import / as 别名 / 星号 / 代码里的全限定名 / 字符串模板里；
#           注释、KDoc、字符串里的同名字样不误报；不在 service 包、目标不是 ui 包时不误报；Java 源码直接报错
#   场景 3  七条规则各自的正例与反例（R5 两类豁免各一正例 + 一个不豁免的反例）
#   场景 4  基线的日常流程：初始登记、同次数换文件、次数下降 / 增长、--update-baseline 拒绝吸收新越界、
#           原样改名、删掉已提交的基线、格式错误
#   场景 5  扫描范围：未跟踪的新文件在内；build/、测试源集、非源码文件在外
#   场景 6  --git-ref 读的是那个提交的版本
#   场景 7  扫描必须真实发生：根无效、缺源集目录、0 个文件、不是 git 仓库、词法错误、缺 package、
#           包与模块不符、基线格式错误、未知参数 → rc=2
#   场景 8  Kotlin 词法：合法的换行与多行块注释里的 import、正文软关键字 import、写坏的 import、
#           原始字符串反斜杠、反引号名字（含嵌套具名类型与 | 拒绝）、多美元字符串（逐行对应复审报告）
#   场景 9  R7 按声明：只在 debug 源集声明的类型、同包里 main 另有声明、debug 包的生产子包、
#           debug 独占包的子包、嵌套类型、类型别名、不是声明的 class / object
#   场景 10 基线固定只认仓库默认文件：路径在仓库外、缺失时 --strict、换用替代路径（含已提交）、符号链接、
#           提交删除之后拒绝；按单键锁定额度拒绝部分挪用与同目标加次数，核对得上的整文件改名放行
#   场景 11 变异验证：把守卫改坏一处，对应用例的结论必须翻转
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
BASELINE=
GUARD_CWD=
GUARD_TIMEOUT=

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
NEW_KEY="R1 | app/src/main | java/com/saschl/cameragps/service/New.kt | $LIB_UI"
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
run_guard() { # run_guard <仓库根> [参数…]：按 BASELINE / GUARD_TIMEOUT 的设置运行一次守卫
  local root=$1
  shift
  local -a command=()
  if [ -n "$GUARD_TIMEOUT" ] && command -v timeout >/dev/null 2>&1; then
    command=(timeout "$GUARD_TIMEOUT")  # 守卫与 git 互相等待时按时限失败，而不是挂住整套自测
  fi
  command+=("${BIN:-$GUARD}")
  ARCHITECTURE_GUARD_ROOT=$root ARCHITECTURE_GUARD_BASELINE="$BASELINE" \
    "${command[@]}" "$@" >"$TMP/out" 2>"$TMP/err" </dev/null
}
guard() { # guard <仓库根> [参数…]：退出码 → RC，stdout → $TMP/out，stderr → $TMP/err；GUARD_CWD 指定运行目录
  local root=$1
  shift
  if [ -n "$GUARD_CWD" ]; then
    (cd "$GUARD_CWD" && run_guard "$root" "$@")
  else
    run_guard "$root" "$@"
  fi
  RC=$?
}
rc_is() { [ "$RC" -eq "$1" ]; }
out_has() { grep -qF -- "$1" "$TMP/out"; }
out_lacks() { ! grep -qF -- "$1" "$TMP/out"; }
err_has() { grep -qF -- "$1" "$TMP/err"; }
err_lacks() { ! grep -qF -- "$1" "$TMP/err"; }
rc_out() { rc_is "$1" && out_has "$2"; }
rc_err() { rc_is "$1" && err_has "$2"; }
rc_out_err() { rc_is "$1" && out_has "$2" && err_has "$3"; }
rc_err_lacks() { rc_is "$1" && ! grep -qF -- "$2" "$TMP/err"; }
mutation_caught_without() { # 退出码不再是 $1，或者 stderr 里没有 $2：两者任一即说明变异被守住它的用例发现
  [ "$RC" -ne "$1" ] || ! grep -qF -- "$2" "$TMP/err"
}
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
register() { # register <根>：初始登记基线并提交，之后 HEAD 里才有基线可比对
  guard "$1" --init-baseline
  commit "$1" baseline
}
new_repo() { # new_repo <名字>：四个源集各一个干净文件 + 只有一个占位文件的 docs 目录；输出仓库根
  local r
  r=$(mktemp -d "$TMP/$1.XXXXXX")
  kt "$r" "$APP_MAIN/AppServices.kt" com.saschl.cameragps
  kt "$r" "$APP_DEBUG/debug/RuntimeOverrides.kt" com.saschl.cameragps.debug
  kt "$r" "$LIB_CM/Core.kt" com.sasch.cameragps.sharednew
  kt "$r" "$LIB_AM/Platform.android.kt" com.sasch.cameragps.sharednew
  mkdir -p "$r/docs"
  printf 'placeholder\n' >"$r/docs/keep.txt"  # 删掉基线之后 docs 目录还在：拒绝重建只能来自守卫的判断，不是写不进文件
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
for set in app/src/main app/src/debug sharednew/src/commonMain sharednew/src/androidMain; do
  R=$(new_repo "java-${set//\//-}")
  put "$R" "$set/com/example/Svc.java" 'package com.example;' "import $LIB_UI;"
  guard "$R"
  check "$set 里出现 Java 源码 → 扫描错误并指出文件" \
    rc_err 2 "$set/com/example/Svc.java：受管源集里有 Java 源码，守卫还不认识它"
done
check "报错里说明了出路（扩展守卫，或者不在这个源集放 Java）" \
  err_has "要么先把守卫扩展到 Java，要么不要在这个源集放 Java"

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

echo "场景 4：基线的日常流程"
R=$(new_repo base)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R"
check "没有基线：越界即失败" rc_out 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)"
guard "$R" --update-baseline
check "--update-baseline 不再建立基线（初始登记走 --init-baseline）" rc_err 2 "初始登记请用 --init-baseline"
check "被拒绝时没有写出基线文件" [ ! -e "$R/$BASE" ]
guard "$R" --init-baseline
check "--init-baseline 首次建立基线" rc_out 0 "architecture-guard: 基线已首次建立（1 条 / 共 1 处）"
check "首次建立的基线含这一个键" grep -qxF -- "$SVC_KEY | 1" "$R/$BASE"
guard "$R" --strict
check "登记后未提交：--strict 拒绝（HEAD 里还没有基线）" rc_err 2 "基线还没有提交到 HEAD（仓库还没有提交）"
guard "$R" --update-baseline
check "登记后未提交：--update-baseline 拒绝" rc_err 2 "基线还没有提交到 HEAD（仓库还没有提交）"
guard "$R"
check "登记后未提交：默认模式按这份基线比对，只提示不棘轮" rc_out_err 0 "$PASS" "不与 HEAD 比对基线（仓库还没有提交）"
guard "$R" --init-baseline
check "--init-baseline 不覆盖已有的基线文件" rc_err 2 "基线文件已存在"
commit "$R" base
guard "$R" --strict
check "基线提交之后 --strict 通过" rc_out 0 "architecture-guard: PASS (1 处 / 1 文件，基线外 0 处)"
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
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处；拒绝更新基线)" "architecture_guard: 存在基线外的键或次数增长，拒绝更新基线"
check "被拒绝时基线文件不变" cmp -s "$R/$BASE" "$TMP/base-saved"
rm "$R/$OTHER"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --strict
check "还原后 --strict 通过" rc_out 0 "$PASS"

R=$(new_repo decrease)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
guard "$R" --init-baseline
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
register "$R"
cp "$R/$BASE" "$TMP/increase-saved"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
guard "$R"
check "次数增长即失败" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" \
  "基线外次数增长：$SVC_KEY | 当前 2，基线 1"
guard "$R" --update-baseline
check "--update-baseline 拒绝吸收次数增长" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处；拒绝更新基线)" "architecture_guard: 存在基线外的键或次数增长，拒绝更新基线"
check "基线未被改写" cmp -s "$R/$BASE" "$TMP/increase-saved"

R=$(new_repo handedit)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
cp "$R/$BASE" "$TMP/handedit-saved"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
guard "$R" --update-baseline
check "新增越界后 --update-baseline 被拒" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处；拒绝更新基线)" "architecture_guard: 存在基线外的键或次数增长，拒绝更新基线"
check "新增越界后基线文件不变" cmp -s "$R/$BASE" "$TMP/handedit-saved"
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
  rc_out_err 1 "architecture-guard: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)" "architecture_guard: 基线相对 HEAD 有新增或上升，拒绝更新"
check "手改后的基线没有被静默重写" cmp -s "$R/$BASE" "$TMP/handedit-edited"

R=$(new_repo rename)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
mv "$R/$SVC" "$R/$RENAMED"
guard "$R" --strict
check "文件改名后旧键过期、新键出现 → 严格模式失败" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Renamed.kt | $LIB_UI | 当前 1，基线 0"
check "改名被点名为疑似迁移" \
  err_has "note architecture_guard: 疑似文件改名或原样迁移（规则、目标与次数都相同）：$SVC → $RENAMED"
sed -i 's#service/Svc\.kt#service/Renamed.kt#' "$R/$BASE"
cp "$R/$BASE" "$TMP/rename-edited"
guard "$R" --strict
check "原样改名（手改路径、合计不变）后 --strict 通过" rc_out 0 "$PASS"
check "逐条打印核对得上的改名" err_has \
  "note architecture_guard: 已核对的文件改名：app/src/main/java/com/saschl/cameragps/service/Svc.kt → app/src/main/java/com/saschl/cameragps/service/Renamed.kt（R1 | $LIB_UI | 1，规则、目标与次数和 HEAD 相同）"
guard "$R" --update-baseline
check "改名之后 --update-baseline 无需更新" rc_out 0 "architecture-guard: 基线无需更新（1 条 / 共 1 处）"
check "改名后的基线没有被改写" cmp -s "$R/$BASE" "$TMP/rename-edited"
rm "$R/$BASE"
guard "$R"
check "工作区删掉已提交的基线 → 扫描错误" rc_err 2 "基线文件不存在但 HEAD 里有"
guard "$R" --update-baseline
check "删掉之后 --update-baseline 拒绝，不重建" rc_err 2 "基线文件不存在但 HEAD 里有"
guard "$R" --init-baseline
check "删掉之后 --init-baseline 拒绝，不重建" rc_err 2 "基线文件不存在但 HEAD 里有"
check "基线文件仍然不存在" [ ! -e "$R/$BASE" ]

R=$(new_repo format)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
guard "$R" --init-baseline
GOOD=$(tail -1 "$R/$BASE")
bad_lines=(
  "R9 | app/src/main | $P/Svc.kt | com.example.X | 1"
  "R1 | app/src/test | $P/Svc.kt | com.example.X | 1"
  "R1 | app/src/main | app/src/main/$P/Svc.kt | com.example.X | 1"
  "R1 | app/src/main | $P/Svc.java | com.example.X | 1"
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
guard "$R"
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
guard "$R" --git-ref HEAD --update-baseline
check "--git-ref 不能与 --update-baseline 同用" rc_err 2 "--git-ref 不能与 --update-baseline、--init-baseline 同用"
guard "$R" --git-ref HEAD --init-baseline
check "--git-ref 不能与 --init-baseline 同用" rc_err 2 "--git-ref 不能与 --update-baseline、--init-baseline 同用"
guard "$R" --git-ref=-oops
check "--git-ref 的值以 - 开头 → 用法错误并说明原因" rc_err 2 "--git-ref 的值不能以 - 开头"
guard "$R" --git-ref --strict
check "--git-ref 缺参数 → 用法错误" rc_err 2 "expected one argument"
guard "$R" --init-baseline --strict
check "--init-baseline 不能与 --strict 同用" rc_err 2 "--init-baseline 不能与 --strict、--update-baseline 同用"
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
GUARD_TIMEOUT=20
guard "$REPO" --strict
check "真实仓库 --strict 成功结束（与 git 互相等待或超时都会让这一条失败）" rc_out 0 "$PASS"
check "真实仓库 --strict 有扫描计数" grep -Eq '扫描了 [1-9][0-9]* 个文件；R1 ' "$TMP/err"
cp "$TMP/out" "$TMP/real-default.out"
guard "$REPO" --git-ref HEAD --strict
check "真实仓库 --git-ref HEAD --strict 成功结束" rc_out 0 "$PASS"
check "真实仓库 --git-ref HEAD --strict 有扫描计数" grep -Eq '扫描了 [1-9][0-9]* 个文件（HEAD）；R1 ' "$TMP/err"
check "真实仓库 --git-ref HEAD 与工作区扫描的命中一致" cmp -s "$TMP/out" "$TMP/real-default.out"
GUARD_TIMEOUT=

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
lex_case lex-comment "点之间夹单行注释：合法的 import，照常拦下并给出完整目标" 1 out "R1 $SVC:2 → $RECEIPT" \
  "import com.saschl.cameragps./* 注释 */ui.Receipt"
lex_case lex-multiline-comment "点之间夹跨行块注释：Kotlin 忽略注释内换行，照常拦下" 1 out "R1 $SVC:2 → $RECEIPT" \
  "import com.saschl.cameragps./*" "*/ui.Receipt" "val use: Receipt? = null"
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
R=$(r1_sample lex-file-annotation)
put "$R" "$SVC" '@file:JvmName("Svc")' "package com.saschl.cameragps.service import $RECEIPT" "val x = 1"
guard "$R"
check "文件注解之后、与 package 同一行的 import 被拦" rc_out 1 "R1 $SVC:2 → $RECEIPT"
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
lex_case lex-raw-backslash-interp "三引号原始字符串反斜杠是字面值，紧贴插值仍被拦" 1 out "R1 $SVC:2 → $RECEIPT" \
  'val a = """\${'"$RECEIPT"'::class}"""'
lex_case lex-raw-backslash-multi-interp "多美元原始字符串反斜杠紧贴插值仍被拦" 1 out "R1 $SVC:2 → $RECEIPT" \
  'val b = $$"""\$${'"$RECEIPT"'::class}"""'
lex_case lex-raw-backslash-close "三引号原始字符串以反斜杠结尾正常结束且绿灯" 0 out "$PASS" \
  'val c = """ends with backslash\"""'
lex_case lex-plain-escaped-dollar "普通字符串转义美元不开启插值（绿灯对照）" 0 out "$PASS" \
  'val d = "\${'"$RECEIPT"'}"'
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
R=$(r1_sample lex-backtick-fqn-pipe "val x: $UI.\`a|b\`? = null")
guard "$R" --init-baseline
check "反引号里的 | 写在代码 FQN 时同样报错并拒绝写基线" rc_err 2 "无法写进基线的字符"
check "报错后没有写出坏的基线文件" [ ! -e "$R/$BASE" ]
lex_case lex-backtick-quote "反引号名字里的引号不开启字符串" 1 out "R1 $SVC:2 → $RECEIPT" \
  "val s = \`a\"\` + \"\${$RECEIPT}\""
lex_case lex-import-as-name "val import = 1：import 是普通名字" 0 out "$PASS" "val import = 1"
lex_case lex-import-as-property "Holder(val import: Int).import：import 是普通名字" 0 out "$PASS" \
  "class Holder(val import: Int)" "val x get() = Holder(1).import"
lex_case lex-import-as-parameter "函数里的 import 参数是普通名字" 0 out "$PASS" "fun f(import: Int) = import"
lex_case lex-import-body-soft "函数体内换行后的软关键字 import 不被当成指令" 0 out "$PASS" \
  "fun read(): Int {" "    val import = 1" "    return (" "        import" "    )" "}"
R=$(r1_sample lex-backtick-baseline "import $UI.\`A B\`")
guard "$R" --init-baseline
check "含空格的反引号目标原样写进基线" \
  grep -qxF -- "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.\`A B\` | 1" "$R/$BASE"
commit "$R" baseline
guard "$R" --strict
check "含空格的反引号目标在基线里往返之后 --strict 通过" rc_out 0 "$PASS"
kt "$R" "$SVC" com.saschl.cameragps.service "import $UI.\`C D\`"
guard "$R" --strict
check "A B 换成 C D 是另一个键，旧键不再抵账" rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.\`C D\` | 当前 1，基线 0"
R=$(new_repo nested-backtick)
kt "$R" "$APP_MAIN/ui/Names.kt" com.saschl.cameragps.ui 'object Names { class `A B`; class `C D` }'
kt "$R" "$SVC" com.saschl.cameragps.service 'val x: com.saschl.cameragps.ui.Names.`A B`? = null'
guard "$R" --init-baseline
check "嵌套反引号具名类型写入完整外层.内层键" \
  grep -qxF -- "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.\`A B\` | 1" "$R/$BASE"
commit "$R" nested-base
guard "$R" --strict
check "嵌套反引号类型在基线往返之后 --strict 通过" rc_out 0 "$PASS"
kt "$R" "$SVC" com.saschl.cameragps.service 'val x: com.saschl.cameragps.ui.Names.`C D`? = null'
guard "$R" --strict
check "嵌套反引号类型换名（A B → C D）触发新增键与过期键" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" \
  "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.\`C D\` | 当前 1，基线 0"
check "同时指出旧嵌套类型过期" err_has "过期键（已消失，删除这一行）：R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.\`A B\`"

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
R=$(new_repo r7aftertemplate)
kt "$R" "$DBG" com.saschl.cameragps.debug 'val tag = "${1 + 1}"' 'val raw = $$"""$${1}"""' "object RuntimeOverrides"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"
check "字符串模板（含多美元插值）之后的顶层声明照常收集" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7nestedtemplate)
kt "$R" "$DBG" com.saschl.cameragps.debug 'class Holder { val tag = "${1 + 1}"; class Nested }' \
  'val text = "$ tag"'
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debug.Nested"
guard "$R"
check "类体里的字符串模板不改变嵌套深度：模板之后的嵌套类型不算顶层声明" rc_out 0 "$PASS"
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
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  "import com.saschl.cameragps.debugonly.preview.probe" \
  "val probe = com.saschl.cameragps.debugonly.preview.probe()"
guard "$R"
check "debug 独占包的子包：import 与顶层函数全限定名分别在第 2、3 行命中" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debugonly.preview.probe"
check "debug 独占包的子包：第 3 行全限定名同样命中" \
  out_has "R7 $APP_MAIN/AppServices.kt:3 → com.saschl.cameragps.debugonly.preview.probe"
check "debug 独占包的子包：import 与全限定名各算一处" out_has "architecture-guard: FAIL (基线外 2 处，过期键 0 条)"

echo "场景 10：基线只认仓库里的那一份；挪用与原样改名"
R=$(new_repo no-baseline-strict)
commit "$R" clean-head
guard "$R" --strict
check "有 HEAD 但从未登记基线、零命中：--strict 拒绝并报缺失" rc_err 2 "基线文件不存在"
guard "$R" --git-ref HEAD --strict
check "有 HEAD 但从未登记基线、零命中：--git-ref HEAD --strict 拒绝" rc_err 2 "基线文件不存在"
guard "$R" --git-ref HEAD
check "无 --strict 的 --git-ref HEAD 对零命中仓库照常通过" rc_out 0 "$PASS"
guard "$R" --init-baseline
check "无基线仓库正常首次登记通过" rc_out 0 "基线已首次建立"

R=$(new_repo outside-path)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
printf '%s | 1\n%s | 1\n' "$SVC_KEY" "$NEW_KEY" >"$TMP/outside-baseline.txt"
cp "$TMP/outside-baseline.txt" "$TMP/outside-saved"
BASELINE="$TMP/outside-baseline.txt"
guard "$R"
check "基线放在仓库外 → 默认模式扫描错误" rc_err 2 "基线必须放在仓库里"
guard "$R" --strict
check "基线放在仓库外 → --strict 扫描错误" rc_err 2 "基线必须放在仓库里"
guard "$R" --update-baseline
check "基线放在仓库外 → --update-baseline 扫描错误" rc_err 2 "基线必须放在仓库里"
check "仓库外的基线没有被改写" cmp -s "$TMP/outside-baseline.txt" "$TMP/outside-saved"
GUARD_CWD="$R" BASELINE="../outside-baseline.txt"
guard "$R" --strict
GUARD_CWD= BASELINE=
check "相对路径按真实路径解析：仓库外的 ../outside-baseline.txt 同样被拒" rc_err 2 "基线必须放在仓库里"
for spelling in "$R/docs/./${BASE##*/}" "$R/docs/../docs/${BASE##*/}"; do
  BASELINE="$spelling"
  guard "$R" --strict
  check "指向仓库内那一份的别种写法（$spelling）按同一份基线比对" \
    rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" "基线外新增键：$NEW_KEY | 当前 1，基线 0"
done
GUARD_CWD="$R/docs" BASELINE="../$BASE"
guard "$R" --strict
GUARD_CWD= BASELINE=
check "从子目录用相对路径指向仓库内那一份：同样按同一份基线比对" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" "基线外新增键：$NEW_KEY | 当前 1，基线 0"
BASELINE="$R/docs/other-baseline.txt"
guard "$R" --init-baseline
check "标准路径已登记时对替代路径 --init-baseline 拒绝" rc_err 2 "基线必须固定使用 $BASE"
check "替代路径 --init-baseline 拒绝后不生成文件" [ ! -e "$R/docs/other-baseline.txt" ]
printf '%s | 1\n%s | 1\n' "$SVC_KEY" "$NEW_KEY" >"$R/docs/other-baseline.txt"
git -C "$R" add docs/other-baseline.txt
commit "$R" commit-alt-baseline
guard "$R" --strict
check "换到仓库里另一个替代路径（即使已提交）→ --strict 拒绝" \
  rc_err 2 "基线必须固定使用 $BASE"
guard "$R" --update-baseline
check "换到替代路径 → --update-baseline 拒绝" rc_err 2 "基线必须固定使用 $BASE"
check "换路径被拒时那份文件没有被动过" cmp -s "$R/docs/other-baseline.txt" "$TMP/outside-saved"
guard "$R"
check "换到替代路径 → 默认模式同样拒绝" rc_err 2 "基线必须固定使用 $BASE"
mv "$R/$BASE" "$TMP/symlink-target.txt"
ln -s "$TMP/symlink-target.txt" "$R/$BASE"
BASELINE=
guard "$R" --strict
check "默认路径是指向仓库外的符号链接 → 扫描错误" rc_err 2 "基线必须放在仓库里"
rm "$R/$BASE"
ln -s "$R/docs/other-baseline.txt" "$R/$BASE"
guard "$R" --strict
check "默认路径是指向已提交替代文件的向内符号链接 → 拒绝" \
  rc_err 2 "基线必须固定使用 $BASE"
rm "$R/$BASE"
git -C "$R" checkout -q -- "$BASE"
guard "$R" --strict
check "还原默认路径之后恢复比对（新越界仍是红灯）" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" "基线外新增键：$NEW_KEY | 当前 1，基线 0"

R=$(new_repo deleted)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
git -C "$R" rm -q -- "$BASE"
commit "$R" remove-baseline
guard "$R"
check "提交删除之后：默认模式照常扫描，有命中即失败" \
  rc_out_err 1 "R1 $SVC:2 → $LIB_UI" "不与 HEAD 比对基线（$BASE 在历史里登记过，后来被删除）"
guard "$R" --update-baseline
check "提交删除之后：--update-baseline 拒绝" rc_err 2 "提交删除之后不能重建或重新登记"
guard "$R" --init-baseline
check "提交删除之后：--init-baseline 拒绝" rc_err 2 "提交删除之后不能重建或重新登记"
check "提交删除之后基线文件没有被重建" [ ! -e "$R/$BASE" ]
guard "$R" --git-ref HEAD
check "提交删除之后 --git-ref 仍可复算历史源码" \
  rc_out_err 1 "R1 $SVC:2 → $LIB_UI" "不与 HEAD 比对基线（$BASE 在历史里登记过，后来被删除）"
guard "$R" --git-ref HEAD --strict
check "提交删除之后 --git-ref --strict 拒绝" rc_err 2 "提交删除之后不能重建或重新登记"

R=$(new_repo misappropriate)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "val keep = 1"
kt "$R" "$NEW" com.saschl.cameragps.service "val added: $LIB_UI? = null"
guard "$R" --strict
check "旧文件去掉引用、新文件写同一个目标：严格模式失败" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 1 条)" "基线外新增键：$NEW_KEY | 当前 1，基线 0"
sed -i 's#service/Svc\.kt#service/New.kt#' "$R/$BASE"
cp "$R/$BASE" "$TMP/moved"
guard "$R" --strict
check "手改基线路径之后：--strict 仍拒绝（疑似挪用）" \
  rc_out_err 1 "architecture-guard: FAIL (疑似挪用 1 条；基线外 1 处，过期键 0 条)" \
  "FAIL architecture_guard: 疑似挪用：R1 | $SVC → $NEW | $LIB_UI"
check "疑似挪用时基线文件不变" cmp -s "$R/$BASE" "$TMP/moved"
guard "$R" --update-baseline
check "手改基线路径之后：--update-baseline 拒绝（疑似挪用）" \
  rc_out_err 1 "architecture-guard: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)" \
  "FAIL architecture_guard: 疑似挪用：R1 | $SVC → $NEW | $LIB_UI"
check "疑似挪用时 --update-baseline 没有改写基线" cmp -s "$R/$BASE" "$TMP/moved"
guard "$R"
check "默认模式同样指出疑似挪用" rc_err 1 "疑似挪用"
R=$(new_repo misappropriate-exists)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
kt "$R" "$OTHER" com.saschl.cameragps.service "val other = 1"
register "$R"
rm "$R/$SVC"
kt "$R" "$OTHER" com.saschl.cameragps.service "val other = 1" "val added: $LIB_UI? = null"
sed -i 's#service/Svc\.kt#service/Other.kt#' "$R/$BASE"
guard "$R" --strict
check "新路径在 HEAD 里已有 → 不算改名" rc_err 1 "疑似挪用：R1 | $SVC → $OTHER | $LIB_UI"
R=$(new_repo misappropriate-count)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
rm "$R/$SVC"
kt "$R" "$NEW" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
sed -i 's#service/Svc\.kt#service/New.kt#' "$R/$BASE"
guard "$R" --strict
check "原样改名之后新文件多出一处 → 仍然红灯（次数增长）" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" "基线外次数增长：$NEW_KEY | 当前 2，基线 1"
check "基线行与 HEAD 完全相同：改名的部分逐条打印" err_has "已核对的文件改名：$SVC → $NEW"

R=$(new_repo partial-move)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val x: $LIB_UI? = null"
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
kt "$R" "$NEW" com.saschl.cameragps.service "val x: $LIB_UI? = null"
printf '%s | 1\n%s | 1\n' "$SVC_KEY" "$NEW_KEY" >"$R/$BASE"
cp "$R/$BASE" "$TMP/partial-saved"
guard "$R" --strict
check "部分挪用（旧 2 拆成旧 1 新 1）：--strict 拒绝并指出新增键" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" "基线外新增键（HEAD 里没有这一行，不计入）：$NEW_KEY | 当前 1，基线 0"
guard "$R" --update-baseline
check "部分挪用：--update-baseline 拒绝并指出新增键" \
  rc_out_err 1 "architecture-guard: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)" "基线外新增键（HEAD 里没有这一行，不计入）：$NEW_KEY | 当前 1，基线 0"
check "部分挪用被拒后基线没有改写" cmp -s "$R/$BASE" "$TMP/partial-saved"

R=$(new_repo count-move)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
kt "$R" "$OTHER" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val x: $LIB_UI? = null"
rm "$R/$OTHER"
printf '%s | 2\n' "$SVC_KEY" >"$R/$BASE"
cp "$R/$BASE" "$TMP/countmove-saved"
guard "$R" --strict
check "跨键挪用次数（A1 B1 改成 A2 删 B）：--strict 拒绝并指出次数增长" \
  rc_out_err 1 "architecture-guard: FAIL (基线外 1 处，过期键 0 条)" "基线外次数增长：$SVC_KEY | 当前 2，基线 1"
guard "$R" --update-baseline
check "跨键挪用次数：--update-baseline 拒绝并指出次数增长" \
  rc_out_err 1 "architecture-guard: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)" "基线外次数增长：$SVC_KEY | 当前 2，基线 1"
check "跨键挪用被拒后基线没有改写" cmp -s "$R/$BASE" "$TMP/countmove-saved"
R=$(new_repo misappropriate-sourceset)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
rm "$R/$SVC"
kt "$R" "$APP_DEBUG/service/DebugSvc.kt" com.saschl.cameragps.service "import $LIB_UI"
sed -i 's#^R1 | app/src/main | java/com/saschl/cameragps/service/Svc\.kt#R1 | app/src/debug | java/com/saschl/cameragps/service/DebugSvc.kt#' "$R/$BASE"
guard "$R" --strict
check "跨源集 → 不算改名" rc_err 1 "疑似挪用：R1 | $SVC → app/src/debug/java/com/saschl/cameragps/service/DebugSvc.kt | $LIB_UI"
R=$(new_repo quota)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
printf '%s | 1\n%s | 1\n' "$NEW_KEY" "$SVC_KEY" >"$R/$BASE"
guard "$R" --strict
check "新键排在基线前面也拿不到 HEAD 旧键的配额" rc_err 1 \
  "基线外新增键（HEAD 里没有这一行，不计入）：$NEW_KEY | 当前 1，基线 0"
check "诊断指向真正新增的键，而不是 HEAD 里已有的键" \
  err_lacks "基线外新增键（HEAD 里没有这一行，不计入）：$SVC_KEY | 当前 1，基线 0"

echo "场景 11：变异验证（改坏守卫的一处，对应用例的结论必须翻转）"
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
check "变异 4 改动了守卫（R1 不再判违规）" mutate "$TMP/mut4" 's/return "R1", resolved/return None/'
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
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
check "变异 7 改动了守卫（严格模式不再拒绝过期键）" \
  mutate "$TMP/mut7" 's/if outside or grown or suspected or (stale and args.strict):/if outside or grown or suspected:/'
BIN="$TMP/mut7/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 7 被发现：过期键在严格模式下不再导致失败" rc_is 0
R=$(new_repo mut-label)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val receipt: $LIB_UI? = null"
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
check "变异 7b 改动了守卫（过期键在严格模式下只打印 note）" \
  mutate "$TMP/mut7b" "s/'FAIL' if strict else 'note'/'note'/"
BIN="$TMP/mut7b/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 7b 被发现：过期键不再以 FAIL 报出" rc_err_lacks 1 "FAIL architecture_guard: 过期键"
R=$(new_repo mut-absorb)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
check "变异 8 改动了守卫（--update-baseline 不再拒绝新越界）" mutate "$TMP/mut8" 's/if outside:/if False:/'
BIN="$TMP/mut8/architecture_guard.sh" guard "$R" --update-baseline
BIN=
check "变异 8 被发现：新越界被吸收进基线" rc_is 0
R=$(new_repo mut-ratchet)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
printf '%s | 1\n' "$NEW_KEY" >>"$R/$BASE"
check "变异 9 改动了守卫（不再与 HEAD 里已提交的基线比对）" \
  mutate "$TMP/mut9" \
  's/if work_totals\[pair\] > head_totals.get(pair, 0):/if False:/' \
  's/if work\[key\] > allowed:/if False:/' \
  's/keep = min(count, quota.get(key, 0))/keep = count/'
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
R=$(r1_sample mut-import-name "fun read(): Int {" "    val import = 1" "    return (" "        import" "    )" "}")
check "变异 12 改动了守卫（不再把 import 限制在文件头，正文换行后的 import 被误当指令）" mutate "$TMP/mut12" \
  $'s/^            else:$/            else:\\n                index += 1\\n                continue\\n            if False:/'
BIN="$TMP/mut12/architecture_guard.sh" guard "$R"
BIN=
check "变异 12 被发现：正文里的普通名字 import 被当成写坏的指令" rc_is 2
R=$(r1_sample mut-eol "import com.saschl.cameragps" ".ui.Receipt")
check "变异 13 改动了守卫（点前换行的合法 import 被当成写坏了）" \
  mutate "$TMP/mut13" 's/parts.append(take_name(dot_logic))/parts.append(take_name(logic))/'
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
R=$(new_repo mut-outside-path)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
printf '%s | 1\n' "$SVC_KEY" >"$TMP/mut-outside-baseline.txt"
BASELINE="$TMP/mut-outside-baseline.txt"
check "变异 17 改动了守卫（基线路径不再限制在仓库里）" mutate "$TMP/mut17" \
  's/        raise ValueError(f"基线必须放在仓库里（{root} 之内），现在指向仓库之外：{baseline}") from None/        return baseline.resolve().as_posix()/'
BIN="$TMP/mut17/architecture_guard.sh" guard "$R" --strict
BIN= BASELINE=
check "变异 17 被发现：仓库外的基线不再被「基线必须放在仓库里」拒绝" mutation_caught_without 2 "基线必须放在仓库里"
R=$(new_repo mut-unregistered)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$NEW" com.saschl.cameragps.service "val receipt: $LIB_UI? = null"
printf '%s | 1\n%s | 1\n' "$SVC_KEY" "$NEW_KEY" >"$R/docs/other-baseline.txt"
BASELINE="$R/docs/other-baseline.txt"
check "变异 18 改动了守卫（未提交的替代基线也参与 --strict）" \
  mutate "$TMP/mut18" \
  's/    if os.path.islink(baseline) or relative != DEFAULT_BASELINE:/    if False:/' \
  's/if exists and state != REGISTERED and (args.strict or args.update_baseline):/if False:/'
BIN="$TMP/mut18/architecture_guard.sh" guard "$R" --strict
BIN= BASELINE=
check "变异 18 被发现：未提交的替代基线放行了新越界" rc_is 0
R=$(new_repo mut-misappropriate)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "val keep = 1"
kt "$R" "$NEW" com.saschl.cameragps.service "val added: $LIB_UI? = null"
sed -i 's#service/Svc\.kt#service/New.kt#' "$R/$BASE"
check "变异 19 改动了守卫（不再识别疑似挪用）" mutate "$TMP/mut19" 's/suspected.append((old_key, new_key))/pass/'
BIN="$TMP/mut19/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 19 被发现：不再点名「疑似挪用」" err_lacks "FAIL architecture_guard: 疑似挪用"
R=$(new_repo mut-deleted)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
git -C "$R" rm -q -- "$BASE"
commit "$R" remove-baseline
check "变异 20 改动了守卫（提交删除基线之后不再拒绝）" \
  mutate "$TMP/mut20" \
  's/if state == DELETED and (args.strict or args.update_baseline):/if False:/' \
  's/if not exists and (args.strict or args.update_baseline):/if False:/'
BIN="$TMP/mut20/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 20 被发现：删掉基线之后严格模式按没有基线继续比对" rc_is 1
BIN="$TMP/mut20/architecture_guard.sh" guard "$R" --update-baseline
BIN=
check "变异 20 被发现：删掉基线之后 --update-baseline 不再指向「提交删除」" \
  mutation_caught_without 2 "提交删除之后不能重建或重新登记"
check "变异 20 没有借 --update-baseline 重建基线" [ ! -e "$R/$BASE" ]
check "变异 28 改动了守卫（--init-baseline 在提交删除之后不再拒绝）" \
  mutate "$TMP/mut28" 's/^        if state == DELETED:$/        if False:/'
BIN="$TMP/mut28/architecture_guard.sh" guard "$R" --init-baseline
BIN=
check "变异 28 被发现：提交删除之后 --init-baseline 重新登记了现状" rc_is 0
check "变异 28 被发现：基线文件被重建出来（夹具的 docs 目录还在，所以不是写不进文件）" [ -e "$R/$BASE" ]
R=$(new_repo mut-quota)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI" "val x: $LIB_UI? = null"
register "$R"
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
kt "$R" "$NEW" com.saschl.cameragps.service "val x: $LIB_UI? = null"
printf '%s | 1\n%s | 1\n' "$SVC_KEY" "$NEW_KEY" >"$R/$BASE"
check "变异 21 改动了守卫（按单键锁定额度改弱成全行信任 work）" \
  mutate "$TMP/mut21" 's/effective = effective_baseline(work, quota) if head is not None else work/effective = dict(work)/'
BIN="$TMP/mut21/architecture_guard.sh" guard "$R" --update-baseline
BIN=
check "变异 21 被发现：部分挪用在 --update-baseline 不再报告新增键" \
  rc_is 1
check "变异 21 被发现：不再报基线外新增键" \
  err_lacks "基线外新增键（HEAD 里没有这一行，不计入）：$NEW_KEY | 当前 1，基线 0"
R=$(new_repo mut-fixed)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
printf '%s | 1\n%s | 1\n' "$SVC_KEY" "$NEW_KEY" >"$R/docs/other-baseline.txt"
git -C "$R" add docs/other-baseline.txt
commit "$R" commit-alt
BASELINE="$R/docs/other-baseline.txt"
check "变异 22 改动了守卫（不再把基线固定到默认路径）" \
  mutate "$TMP/mut22" 's/    if os.path.islink(baseline) or relative != DEFAULT_BASELINE:/    if False:/'
BIN="$TMP/mut22/architecture_guard.sh" guard "$R" --strict
BIN= BASELINE=
check "变异 22 被发现：已提交的替代路径通过或降为业务红灯而不是配置拒绝" rc_is 1
R=$(new_repo mut-exists)
kt "$R" "$SVC" com.saschl.cameragps.service "import $LIB_UI"
kt "$R" "$OTHER" com.saschl.cameragps.service "val other = 1"
register "$R"
rm "$R/$SVC"
kt "$R" "$OTHER" com.saschl.cameragps.service "val other = 1" "val added: $LIB_UI? = null"
sed -i 's#service/Svc\.kt#service/Other.kt#' "$R/$BASE"
check "变异 23 改动了守卫（改名核对不再要求新路径不在 HEAD 里）" mutate "$TMP/mut23" \
  's/os.path.lexists(root \/ old\[0\] \/ old\[1\]) or in_head(new\[0\], new\[1\]):/os.path.lexists(root \/ old[0] \/ old[1]):/'
BIN="$TMP/mut23/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 23 被发现：HEAD 里已有的文件被当成改名后的新文件" rc_is 0
R=$(new_repo mut-star)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.*"
check "变异 24 改动了守卫（所在包不看名字本身，只看上级包）" \
  mutate "$TMP/mut24" 's/^    prefix = name$/    prefix = name.rpartition(".")[0]/'
BIN="$TMP/mut24/architecture_guard.sh" guard "$R"
BIN=
check "变异 24 被发现：星号导入的调试专属包不再命中" rc_is 0
R=$(new_repo mut-brace)
kt "$R" "$DBG" com.saschl.cameragps.debug 'val tag = "${1 + 1}"' "object RuntimeOverrides"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
check "变异 25 改动了守卫（模板收尾的 } 不再产出）" \
  mutate "$TMP/mut25" 's/^            yield token, line, logic$/            if not (in_template and token == "}" and braces == 0):\n                yield token, line, logic/'
BIN="$TMP/mut25/architecture_guard.sh" guard "$R"
BIN=
check "变异 25 被发现：字符串模板之后声明的类型没被收集" rc_is 0
R=$(r1_sample mut-newline-import "import" "com.saschl.cameragps.ui.Receipt")
check "变异 26 改动了守卫（import 之后另起一行不再报错）" \
  mutate "$TMP/mut26" 's/        if token_logic != after_logic or not is_identifier(token):/        if not is_identifier(token):/'
BIN="$TMP/mut26/architecture_guard.sh" guard "$R"
BIN=
check "变异 26 被发现：关键字后换行的写坏 import 不再报扫描错误" mutation_caught_without 2 "import 无法解析"
R=$(new_repo mut-classref)
kt "$R" "$DBG" com.saschl.cameragps.debug "val c = String::class" "val d = 1"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debug.val"
guard "$R"
check "::class 后面跟着名字时也不算声明" rc_out 0 "$PASS"
check "变异 27 改动了守卫（::class 里的 class 也当成声明关键字）" \
  mutate "$TMP/mut27" 's/            if in_type_scope and not is_kclass/            if in_type_scope/'
BIN="$TMP/mut27/architecture_guard.sh" guard "$R"
BIN=
check "变异 27 被发现：::class 被当成了一个叫 val 的声明" rc_is 1
R=$(new_repo mut-raw-bs)
kt "$R" "$SVC" com.saschl.cameragps.service 'val c = """ends with backslash\"""'
check "变异 29 改动了守卫（三引号原始字符串误按反斜杠转义）" \
  mutate "$TMP/mut29" 's/if quote == '\''"""'\'':/if False:/'
BIN="$TMP/mut29/architecture_guard.sh" guard "$R"
BIN=
check "变异 29 被发现：以反斜杠结尾的原始字符串误报字符串未结束" rc_is 2
R=$(new_repo mut-nested)
kt "$R" "$APP_MAIN/ui/Names.kt" com.saschl.cameragps.ui 'object Names { class `A B`; class `C D` }'
kt "$R" "$SVC" com.saschl.cameragps.service 'val x: com.saschl.cameragps.ui.Names.`A B`? = null'
check "变异 30 改动了守卫（不再按已声明类型分辨嵌套类型）" \
  mutate "$TMP/mut30" 's/^    if full == target:$/    if True:/'
BIN="$TMP/mut30/architecture_guard.sh" guard "$R" --init-baseline
BIN=
commit "$R" mut30-base
kt "$R" "$SVC" com.saschl.cameragps.service 'val x: com.saschl.cameragps.ui.Names.`C D`? = null'
BIN="$TMP/mut30/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 30 被发现：嵌套类型换名被当成同一键，--strict 漏放" rc_is 0

echo "architecture_guard_test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
