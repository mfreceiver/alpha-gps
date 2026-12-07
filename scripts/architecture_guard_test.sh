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
#   场景 11 R7 共有包：星号导入与同包作用域里的调试专属符号（类型、顶层函数与属性）按裸名找，
#           显式导入不重复计数、同名声明与参数遮蔽、扩展成员只经显式导入拦、真实仓库零误报
#   场景 12 类头按结构解析：构造器默认值 lambda、委托表达式、无体类、companion、枚举常量，各嵌套类型按自己的名字登记
#   场景 13 基线字段必须能原样往返：含 | 或控制字符的源码路径在入口就拒绝、写基线之前先断言能原样读回
#   场景 14 行尾与编码：CR、CRLF、BOM 规范化后两入口行号一致，非法 UTF-8 直接拒绝
#   场景 15 受管源集里的符号链接与子模块一律拒绝（工作区与 --git-ref 两个入口）
#   场景 16 HEAD 基线按完整前缀树校验条目模式，基线路径逐级查符号链接
#   场景 17 变异验证：把守卫改坏一处，对应用例的结论必须翻转
#   场景 18 F-A07 复审回归：作用域遮蔽/插值/未绑定引用、带注解扩展声明、where/infix 类头、write_baseline CR、源集前缀子模块、基线别名与测试源集
set -uo pipefail

# 自测里直接 import 守卫模块；不让 Python 往 scripts/__pycache__/ 写字节码，跑完工作区保持干净。
export PYTHONDONTWRITEBYTECODE=1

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
check "main 与 debug 共有的包：星号导入本身不命中（正文没用到 debug 专属符号）" rc_out 0 "$PASS"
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
check "-h 打印头注释 → 0" rc_out 0 "声明的类型（类 / 对象 / 接口 / 类型别名）、顶层函数与属性"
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

echo "场景 11：R7 共有包：星号导入与同包作用域里的调试专属符号按裸名找（第 4 轮结构化收敛）"
DBGP=com.saschl.cameragps.debug
quiet() { # quiet <根>：把装配入口文件还原成没有任何引用的样子
  kt "$1" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val appServices = 1"
}
R=$(new_repo r7sharedstar)
kt "$R" "$DBG" "$DBGP" "class RuntimeOverrides"
kt "$R" "$SEAM" "$DBGP" "class Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.*" "val x: RuntimeOverrides? = null"
guard "$R"
check "星号导入共有包 + 使用只在 debug 声明的类型 → 命中在正文那一行" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:3 → $DBGP.RuntimeOverrides"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.*" "val s: Seam? = null"
guard "$R"
check "星号导入共有包 + 只用 main 自己也声明的类型 → 不命中" rc_out 0 "$PASS"
kt "$R" "$DBG" "$DBGP" "fun debugProbe() {}" "val debugFlag = 1" "val latencyPresets = listOf(\"a\")"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.debugProbe" "fun call() = debugProbe()"
guard "$R"
check "共有包的具名导入：只在 debug 声明的顶层函数 → 命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBGP.debugProbe"
check "具名导入 + 同文件调用只计一次（import 行），正文不双计" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
check "具名导入 + 同文件调用：输出里只有一条 R7" bash -c "[ \"\$(grep -c '^R7 ' \"\$1\")\" -eq 1 ]" _ "$TMP/out"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "fun call() = $DBGP.debugProbe()"
guard "$R"
check "共有包的全限定调用（全小写链）→ 命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBGP.debugProbe"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.*" "fun call() = debugProbe()"
guard "$R"
check "共有包的星号导入 + 裸名调用 → 命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:3 → $DBGP.debugProbe"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.debugProbe as probe" "fun call() = probe()"
guard "$R"
check "as 别名导入：import 行按原名字命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBGP.debugProbe"
check "as 别名导入：正文里的别名不重复计" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
quiet "$R"
kt "$R" "$APP_MAIN/service/Local.kt" com.saschl.cameragps.service "fun debugProbe() {}"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.*" "import com.saschl.cameragps.service.debugProbe" \
  "fun call() = debugProbe()"
guard "$R"
check "显式导入的同名符号遮蔽星号导入：裸名不算 debug 专属符号" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "fun call() = debugProbe()"
guard "$R"
check "同包作用域（main 的同包文件）直接调用 → 命中" rc_out 1 "R7 $SEAM:2 → $DBGP.debugProbe"
kt "$R" "$SEAM" "$DBGP" "fun call() = $DBGP.latencyPresets.size"
guard "$R"
check "全小写链后面的成员访问不改变登记的目标" rc_out 1 "R7 $SEAM:2 → $DBGP.latencyPresets"
kt "$R" "$SEAM" "$DBGP" "val first = listOf(debugProbe(), debugFlag, latencyPresets)"
guard "$R"
check "一个裸名出现一次算一处（三个符号各一处）" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"
check "命中的是三个不同的调试专属符号" bash -c "[ \"\$(grep -c \"→ \$1\\.\" \"\$2\")\" -eq 3 ]" _ "$DBGP" "$TMP/out"
kt "$R" "$SEAM" "$DBGP" "fun debugProbe() {}" "val call = debugProbe()"
guard "$R"
check "本文件另有同名声明 → 裸名不算 debug 专属符号" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "fun read(): Int {" "    val debugFlag = 2" "    return debugFlag" "}"
guard "$R"
check "同包另有同名局部变量 → 裸名指向它，不命中" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "fun read(): Int {" \
  "    for (debugFlag in listOf(1)) { if (debugFlag > 0) { debugProbe() } }" \
  "    return listOf(1).map { latencyPresets -> latencyPresets }.firstOrNull() ?: 0" "}"
guard "$R"
check "循环变量、lambda 参数遮蔽同名裸名；没被遮蔽的 debugProbe 仍命中" rc_out 1 "R7 $SEAM:3 → $DBGP.debugProbe"
check "被遮蔽的两个名字都不算" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
kt "$R" "$SEAM" "$DBGP" "fun read(): Int {" \
  "    for (debugFlag in listOf(1)) { if (debugFlag > 0) { Unit } }" \
  "    return debugFlag" "}"
guard "$R"
check "for 循环变量退出循环体后不再遮蔽外层裸名" rc_out 1 "R7 $SEAM:4 → $DBGP.debugFlag"
kt "$R" "$SEAM" "$DBGP" "fun read(debugFlag: Int) = debugFlag"
guard "$R"
check "参数名与它的使用不算引用" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "fun write() = listOf(1).singleOrNull(debugFlag = 1)" "val bound = String::debugFlag" \
  "val callable = ::debugFlag" "fun compare() = listOf(1).any { it == debugFlag }"
guard "$R"
check "命名实参、带接收者的绑定引用不算；::name 与比较里的裸名算" rc_out 1 "R7 $SEAM:4 → $DBGP.debugFlag"
out_has "R7 $SEAM:5 → $DBGP.debugFlag"
check "第 5 行的比较也算" [ "$?" -eq 0 ]
check "命名实参（第 2 行）与 String::debugFlag（第 3 行）都不算" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
kt "$R" "$DBG" "$DBGP" "fun interface Probe { fun run() }" "private fun hidden() {}" "private val secret = 1"
kt "$R" "$SEAM" "$DBGP" "fun interface Other { fun run() }" "val secret = hidden()"
guard "$R"
check "private 顶层函数与属性不收集；fun interface 不当成顶层函数" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "fun interface Other { fun run() }" "val probe: Probe? = null"
guard "$R"
check "fun interface 仍按类型收集：同包裸名引用 → 命中" rc_out 1 "R7 $SEAM:3 → $DBGP.Probe"
kt "$R" "$DBG" "$DBGP" "val String.label: CharSequence get() = this" "fun <T> List<T>.second(): T = this[1]" \
  "fun <T> identity(item: T): T = item"
kt "$R" "$SEAM" "$DBGP" "fun use(s: String, l: List<Int>) = listOf(s.label, l.second())"
guard "$R"
check "扩展成员不按裸写的成员访问猜接收者 → 不命中" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "val same = identity(1)"
guard "$R"
check "带泛型的非扩展顶层函数按声明收集 → 命中" rc_out 1 "R7 $SEAM:2 → $DBGP.identity"
quiet "$R"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.label"
guard "$R"
check "扩展属性经显式导入 → 命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBGP.label"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.second"
guard "$R"
check "扩展函数经显式导入 → 命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBGP.second"
kt "$R" "$DBG" "$DBGP" "var counter = 0" "    private set" "fun helper() {}"
kt "$R" "$SEAM" "$DBGP" "val once = helper()"
guard "$R"
check "private set 的 set 不是下一条声明的修饰符：helper 仍被收集 → 命中" rc_out 1 "R7 $SEAM:2 → $DBGP.helper"
kt "$R" "$DBG" "$DBGP" "class Outer {" "    val nested = 1" "    fun member() {}" "}" \
  'class `Back Tick`' "object Named { val x = 1 }"
kt "$R" "$SEAM" "$DBGP" "val m = listOf(1).member()" "val n = host.nested"
guard "$R"
check "嵌套成员不单独收集 → 不命中" rc_out 0 "$PASS"
kt "$R" "$SEAM" "$DBGP" "val a = Outer()" "val b = Named()" 'val c = `Back Tick`()'
guard "$R"
check "类型（含反引号名）按声明收集 → 各命中一次" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"
out_has "R7 $SEAM:4 → $DBGP.\`Back Tick\`"
check "反引号类型名也登记" [ "$?" -eq 0 ]
kt "$R" "$APP_MAIN/debug/sub/Child.kt" "$DBGP.sub" "val child = RuntimeOverrides"
kt "$R" "$DBG" "$DBGP" "class RuntimeOverrides"
guard "$R"
check "debug 独占包的生产子包不因前缀被当成同一作用域 → 不命中" rc_out 0 "$PASS"
kt "$R" "$DBG" "$DBGP" "object RuntimeOverrides" "val debugFlag = true" "fun debugProbe() {}"
quiet "$R"
kt "$R" "$SEAM" "$DBGP" "val kind = RuntimeOverrides::class" "val java = RuntimeOverrides::class.java"
guard "$R"
check "::class 引用的是类型（不是名叫 class 的声明）→ 两处都命中" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
out_has "R7 $SEAM:2 → $DBGP.RuntimeOverrides"
out_has "R7 $SEAM:3 → $DBGP.RuntimeOverrides"
check "两行都是 RuntimeOverrides" [ "$?" -eq 0 ]
kt "$R" "$SEAM" "$DBGP" "fun pick() = when (" "        debugFlag" "    ) {" "        true -> 1" "        else -> 0" "    }"
guard "$R"
check "when (subject) 的 subject 是引用 → 命中" rc_out 1 "R7 $SEAM:3 → $DBGP.debugFlag"
kt "$R" "$SEAM" "$DBGP" "fun pick(x: Any) = when (x) {" "    is RuntimeOverrides -> 1" "    in 1..debugFlag -> 2" "    debugFlag < 1 -> 3" "    else -> 0" "}"
guard "$R"
check "when 分支条件里的裸名是引用，不是 lambda 参数 → 三处" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"
out_has "R7 $SEAM:3 → $DBGP.RuntimeOverrides"
out_has "R7 $SEAM:4 → $DBGP.debugFlag"
out_has "R7 $SEAM:5 → $DBGP.debugFlag"
check "第 3、4、5 行各一处" [ "$?" -eq 0 ]
kt "$R" "$SEAM" "$DBGP" "val range = 1..debugFlag" "val until = 1 until debugFlag" "val chain = host.debugFlag" "val safe = host?.debugFlag"
guard "$R"
check "区间运算符（两个点）不是成员访问；host.debugFlag 仍是成员访问" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
out_has "R7 $SEAM:2 → $DBGP.debugFlag"
out_has "R7 $SEAM:3 → $DBGP.debugFlag"
check "第 2、3 行各一处" [ "$?" -eq 0 ]
kt "$R" "$SEAM" "$DBGP" "val typed: (Int) -> RuntimeOverrides? = null" "val bare: () -> RuntimeOverrides? = null" \
  "fun <T> bound(t: T) where T : () -> RuntimeOverrides? = null" "val quoted = \`RuntimeOverrides\`"
guard "$R"
check "函数类型里的返回类型是引用（-> 之后不再是统一跳过）→ 四处" rc_out 1 "FAIL (基线外 4 处，过期键 0 条)"
out_has "R7 $SEAM:2 → $DBGP.RuntimeOverrides"
out_has "R7 $SEAM:3 → $DBGP.RuntimeOverrides"
out_has "R7 $SEAM:4 → $DBGP.RuntimeOverrides"
out_has "R7 $SEAM:5 → $DBGP.RuntimeOverrides"
check "第 2、3、4、5 行各一处" [ "$?" -eq 0 ]
kt "$R" "$SEAM" "$DBGP" "val destructured = map { (debugFlag, other) -> debugFlag }" "val nested = run { x -> run { debugFlag -> debugFlag } }" \
  "val inParens = foo({ debugFlag -> debugFlag })" "val lambda = listOf(1).map { debugFlag -> debugFlag }"
guard "$R"
check "lambda 参数表里的名字（含解构、嵌套、写在括号里的 lambda）仅在其作用域内遮蔽裸名 → 不命中" rc_out 0 "$PASS"
guard "$REPO" --strict
check "真实仓库全量：R7 = 0 处 / 0 文件" rc_err 0 "R7 0 处 / 0 文件"
echo "场景 12：类头按结构解析（构造器默认值、委托表达式、无体类、companion；第 4 轮结构化收敛）"
UI=com.saschl.cameragps.ui
NAMES=$APP_MAIN/ui/Names.kt
R=$(new_repo header-lambda)
kt "$R" "$NAMES" "$UI" 'class Names(val cb: () -> Unit = { val x = 1 }) { class `A B`; class `C D` }'
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.\`A B\`? = null"
guard "$R" --init-baseline
check "构造器默认值 lambda 不抢类体：嵌套类型按 Outer.Nested 登记" rc_out 0 "基线已首次建立"
grep -qF "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.\`A B\` | 1" "$R/$BASE"
check "基线里是 ui.Names.\`A B\` 这一个键" [ "$?" -eq 0 ]
commit "$R" names-a
guard "$R" --strict
check "正例：类型没换名 → --strict 通过" rc_out 0 "$PASS"
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.\`C D\`? = null"
guard "$R" --strict
check "嵌套类型换名（曾经共享同一个键）→ --strict 失败" rc_is 1
err_has "基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.\`C D\` | 当前 1，基线 0"
check "报出新键 ui.Names.\`C D\`" [ "$?" -eq 0 ]
err_has "过期键（已消失，删除这一行）：R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.\`A B\`"
check "报出过期键 ui.Names.\`A B\`" [ "$?" -eq 0 ]
R=$(new_repo header-delegation)
kt "$R" "$NAMES" "$UI" "interface I" "interface J" "open class Impl : I" \
  'class Names : I by run { Impl() }, J by object : J { class NotNested } { class `A B`; class `C D` }' \
  'class Solo : I by object : I { class NotNested }' \
  'class Lazy : I by lazy { Impl() } { class `A B` }' \
  'class Tail : I by lazy { Impl() }.let { it } { class `A B` }' \
  'class Empty(val x: Int)' 'val later = run {' '    class Local' '    Empty(1)' '}'
kt "$R" "$SVC" com.saschl.cameragps.service "val a: $UI.Names.\`A B\`? = null" "val b: $UI.Solo.NotNested? = null" \
  "val c: $UI.Names.NotNested? = null" "val d: $UI.Lazy.\`A B\`? = null" "val e: $UI.Tail.\`A B\`? = null" \
  "val f: $UI.Empty.Local? = null"
guard "$R"
check "委托的尾随 lambda 不是类体：Lazy.\`A B\` 按嵌套类型登记" rc_out 1 "R1 $SVC:5 → $UI.Lazy.\`A B\`"
out_has "R1 $SVC:6 → $UI.Tail.\`A B\`"
check "链式调用之后的 { } 才是类体：Tail.\`A B\`" [ "$?" -eq 0 ]
out_has "R1 $SVC:2 → $UI.Names.\`A B\`"
check "run { } 之后才是类体：Names.\`A B\` 登记" [ "$?" -eq 0 ]
out_has "R1 $SVC:3 → $UI.Solo"
check "匿名对象委托里的类不挂到外层名下：Solo.NotNested 收成 Solo" [ "$?" -eq 0 ]
out_has "R1 $SVC:4 → $UI.Names"
check "Names.NotNested 收成 Names" [ "$?" -eq 0 ]
out_has "R1 $SVC:7 → $UI.Empty"
check "无体类后面的块不是它的类体：Empty.Local 收成 Empty" [ "$?" -eq 0 ]
out_lacks "NotNested |"
check "任何目标都不是 …NotNested" [ "$?" -eq 0 ]
out_lacks "Empty.Local"
check "Empty.Local 不是登记过的类型" [ "$?" -eq 0 ]
R=$(new_repo header-enum)
PHASE=com.sasch.cameragps.sharednew.remote.wifi.Phase
kt "$R" "$LIB_CM/remote/wifi/Phase.kt" com.sasch.cameragps.sharednew.remote.wifi \
  'enum class Phase { Idle, Failed { fun f() {} }; companion object { const val X = 1 }; class Nested }'
kt "$R" "$ORCH" com.sasch.cameragps.sharednew.bluetooth.session "val a = $PHASE.Idle" "val b = $PHASE.Failed" \
  "val c = $PHASE.Companion.X" "val d = $PHASE.Nested"
guard "$R"
check "枚举常量与 Companion 记到枚举类型上，嵌套类型记到自己名下" rc_out 1 "R3 $ORCH:5 → $PHASE.Nested"
out_has "R3 $ORCH:2 → $PHASE"
check "Phase.Idle 记为 Phase" [ "$?" -eq 0 ]
out_has "R3 $ORCH:3 → $PHASE"
check "Phase.Failed 记为 Phase（Failed { … } 的块是匿名块）" [ "$?" -eq 0 ]
out_has "R3 $ORCH:4 → $PHASE.Companion"
check "companion object 记为 Phase.Companion，引用截到它" [ "$?" -eq 0 ]
check "四处各归各家" rc_err 1 "R3 4 处 / 1 文件"
R=$(new_repo header-shapes)
kt "$R" "$APP_MAIN/ui/Shapes.kt" "$UI" "interface Base1" "open class Impl1 : Base1" \
  "class Ann @Inject private constructor(val z: Int) { class Inner }" \
  "class Gen<T : Any>(val t: T) where T : Comparable<T> { class Inner2 }" \
  "class BodyLess(val x: Int)" "class AfterImpl { class Deep }" \
  "class Holder { companion object Factory { class Built } }" "object Singleton { companion object { class InCompanion } }" \
  "class Callbacks(val cb: () -> Unit = {}, val a: Int = 1) { class Inner3 }" \
  "sealed interface Shape" "annotation class Mark" "value class Wrapped(val v: Int)" "data class PairOf(val a: Int, val b: Int)" \
  "enum class Kind { A, B }" "internal class Hidden { class Inside }" "abstract class Base { abstract fun f() }"
kt "$R" "$SVC" com.saschl.cameragps.service "val a: $UI.Ann.Inner? = null" "val b: $UI.Gen.Inner2? = null" \
  "val c: $UI.Holder.Factory.Built? = null" "val d: $UI.Singleton.Companion.InCompanion? = null" \
  "val e: $UI.Callbacks.Inner3? = null" "val f: $UI.Hidden.Inside? = null" "val g: $UI.AfterImpl.Deep? = null"
guard "$R"
check "带注解 / 修饰符的构造器、泛型与 where、具名 companion、匿名 companion、多个默认值参数、无体类之后的新声明：嵌套类型各归各家" \
  rc_out 1 "R1 $SVC:7 → $UI.Hidden.Inside"
for line in "R1 $SVC:2 → $UI.Ann.Inner" "R1 $SVC:3 → $UI.Gen.Inner2" "R1 $SVC:4 → $UI.Holder.Factory.Built" \
  "R1 $SVC:5 → $UI.Singleton.Companion.InCompanion" "R1 $SVC:6 → $UI.Callbacks.Inner3" "R1 $SVC:8 → $UI.AfterImpl.Deep"; do
  out_has "$line"
  check "登记：$line" [ "$?" -eq 0 ]
done
check "八处嵌套类型全部按自己的名字登记" rc_err 1 "R1 7 处 / 1 文件"
echo "场景 13：基线字段必须能原样往返（写不进基线的源码路径在入口就拒绝；第 4 轮结构化收敛）"
R=$(new_repo pipe-path)
kt "$R" "$P/Svc|Extra.kt" com.saschl.cameragps.service "val value: $LIB_UI? = null"
guard "$R" --init-baseline
check "路径含 | 的源码：--init-baseline 拒绝并点名文件" rc_err 2 "$P/Svc|Extra.kt：源码路径写不进基线"
check "被拒之后没有留下基线文件" [ ! -e "$R/$BASE" ]
commit "$R" bad-path
guard "$R" --strict
check "路径含 | 的源码已提交：工作区入口拒绝" rc_err 2 "$P/Svc|Extra.kt：源码路径写不进基线"
guard "$R" --git-ref HEAD --strict
check "路径含 | 的源码已提交：--git-ref 入口同样拒绝" rc_err 2 "HEAD 的 $P/Svc|Extra.kt：源码路径写不进基线"
labels=(前导空格 U+2028 U+0085 控制字符 反斜杠)
paths=(' SvcSpace.kt' $'Svc\u2028Extra.kt' $'Svc\x85Extra.kt' $'Svc\x01Extra.kt' 'Svc\Extra.kt')
for i in "${!paths[@]}"; do
  R=$(new_repo "bad-path$i")
  kt "$R" "$P/${paths[$i]}" com.saschl.cameragps.service "val value: $LIB_UI? = null"
  guard "$R" --init-baseline
  check "路径含${labels[$i]}：--init-baseline 拒绝" rc_err 2 "源码路径写不进基线"
  check "路径含${labels[$i]}：没有留下基线文件" [ ! -e "$R/$BASE" ]
  commit "$R" bad-path
  guard "$R" --git-ref HEAD --strict
  check "路径含${labels[$i]}：--git-ref 入口同样拒绝" rc_err 2 "源码路径写不进基线"
done
R=$(r1_sample pipe-row "val value: $LIB_UI? = null")
printf 'R1 | app/src/main | java/com/saschl.cameragps/service/Svc|Extra.kt | %s | 1\n' "$LIB_UI" >"$R/$BASE"
guard "$R"
check "手改的基线行里路径含 | → 字段数不对，拒绝" rc_err 2 "应为 5 个字段"
R=$(r1_sample pipe-row-2 "val value: $LIB_UI? = null")
printf 'R1 | app/src/main | java/com/saschl.cameragps/service/Svc\xe2\x80\xa8Extra.kt | %s | 1\n' "$LIB_UI" >"$R/$BASE"
guard "$R"
check "手改的基线行里路径含 U+2028 → 拒绝" rc_err 2 "的文件路径无效"
printf 'R1 | app/src/main | java/com/saschl.cameragps.service/Svc.kt | %s | \xe2\x91\xa3\n' "$LIB_UI" >"$R/$BASE"
guard "$R"
check "次数写成非 ASCII 数字 → 拒绝" rc_err 2 "次数应为正整数"
R=$(new_repo unicode-separator)
printf '# 说明：这一行里带一个 U+2028（\xe2\x80\xa8），它不是换行，后面的内容仍然是注释\n' >"$R/$BASE"
printf '# 说明（U+2028 之后看起来像一条基线行）\xe2\x80\xa8R1 | app/src/main | java/com/saschl.cameragps/service/Svc.kt | %s | 1\n' "$LIB_UI" >>"$R/$BASE"
commit "$R" comment
guard "$R" --strict
check "基线只按 \\n 拆行：注释里的 U+2028 不会被当成一行的开始 → 没有过期键" rc_out 0 "$PASS"
printf '# 说明：这一行里带一个 U+0085（\xc2\x85）R1 | app/src/main | java/com/saschl.cameragps/service/Svc.kt | %s | 1\n' "$LIB_UI" >>"$R/$BASE"
guard "$R" --strict
check "基线只按 \\n 拆行：U+0085 同理" rc_out 0 "$PASS"
R=$(new_repo round-trip)
kt "$R" "$APP_MAIN/ui/Names.kt" com.saschl.cameragps.ui 'class Names { class `A B` }'
kt "$R" "$SVC" com.saschl.cameragps.service "val value: com.saschl.cameragps.ui.Names.\`A B\`? = null"
guard "$R" --init-baseline
check "正例：反引号含空格的目标写得进基线 → --init-baseline 写入" rc_out 0 "基线已首次建立"
grep -qF -- "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | com.saschl.cameragps.ui.Names.\`A B\` | 1" "$R/$BASE"
check "写出的那一行带着反引号与空格" [ "$?" -eq 0 ]
commit "$R" baseline
guard "$R" --strict
check "正例：写出的基线原样读回同一组键 → --strict 通过" rc_out 0 "$PASS"
echo "场景 14：行尾与编码（工作区、git blob 与 HEAD 基线走同一个解码入口；第 4 轮结构化收敛）"
R=$(new_repo line-endings)
kt "$R" "$OTHER" com.saschl.cameragps.service "import $LIB_UI"
register "$R"
hit_lines() { grep '^R1 ' "$TMP/out"; }
endings=(CR CRLF LF BOM+CRLF)
bodies=(
  'package com.saschl.cameragps.service\r// comment\rval value: %s? = null\r'
  'package com.saschl.cameragps.service\r\n// comment\r\nval value: %s? = null\r\n'
  'package com.saschl.cameragps.service\n// comment\nval value: %s? = null\n'
  '\xef\xbb\xbfpackage com.saschl.cameragps.service\r\n// comment\r\nval value: %s? = null\r\n'
)
for i in "${!endings[@]}"; do
  printf "${bodies[$i]}" "$LIB_UI" >"$R/$SVC"
  commit "$R" "line-endings-${endings[$i]}"
  guard "$R" --strict
  check "${endings[$i]} 行尾：注释只占一行，引用报在第 3 行（工作区）" rc_out 1 "R1 $SVC:3 → $LIB_UI"
  hit_lines >"$TMP/endings-work"
  guard "$R" --git-ref HEAD --strict
  check "${endings[$i]} 行尾：--git-ref 入口也报第 3 行" rc_out 1 "R1 $SVC:3 → $LIB_UI"
  hit_lines >"$TMP/endings-ref"
  check "${endings[$i]} 行尾：两个入口的命中行逐字节一致" cmp -s "$TMP/endings-work" "$TMP/endings-ref"
  check "${endings[$i]} 行尾：恰好一处命中" bash -c '[ "$(grep -cF -- "$2" "$1")" -eq 1 ]' _ "$TMP/endings-work" "R1 $SVC:3 → $LIB_UI"
done
kt "$R" "$SVC" com.saschl.cameragps.service "val clean = 1"
sed -i 's/$/\r/' "$R/$BASE"
commit "$R" crlf-baseline
guard "$R" --strict
check "基线本身是 CRLF（工作区与 HEAD）→ 照常读回，通过" rc_out 0 "$PASS"
printf 'package com.saschl.cameragps.service\nval broken = "\xff"\n' >"$R/$SVC"
guard "$R"
check "工作区里的非法 UTF-8 → 拒绝" rc_err 2 "不是 UTF-8 编码"
commit "$R" bad-utf8
guard "$R" --git-ref HEAD --strict
check "提交里的非法 UTF-8 → --git-ref 入口同样拒绝" rc_err 2 "不是 UTF-8 编码"
echo "场景 15：受管源集里的符号链接与子模块一律拒绝（既不跟随也不静默跳过；第 4 轮结构化收敛）"
mkdir -p "$TMP/elsewhere" "$TMP/elsewhere_dir/service"
kt "$TMP/elsewhere" "Svc.kt" com.saschl.cameragps.service "val value: $LIB_UI? = null"
kt "$TMP/elsewhere_dir/service" "Linked.kt" com.saschl.cameragps.service "val value: $LIB_UI? = null"
LINKED_DIR=$P/linked_dir
GITLINK=app/src/main/java/vendor/lib
R=$(r1_sample link-file "val clean = 1")
rm "$R/$SVC"
ln -s "$TMP/elsewhere/Svc.kt" "$R/$SVC"
guard "$R"
check "源集里的 .kt 符号链接（未提交）：拒绝并点名" rc_err 2 "工作区的 $SVC：受管源集里有符号链接"
commit "$R" link
guard "$R" --strict
check "源集里的 .kt 符号链接（已提交）：工作区入口拒绝" rc_err 2 "工作区的 $SVC：受管源集里有符号链接"
guard "$R" --git-ref HEAD --strict
check "源集里的 .kt 符号链接（已提交）：--git-ref 入口拒绝" rc_err 2 "HEAD 的 $SVC：受管源集里有符号链接"
R=$(r1_sample link-dir "val clean = 1")
ln -s "$TMP/elsewhere_dir" "$R/$LINKED_DIR"
guard "$R"
check "源集里的目录符号链接（未提交）：拒绝并点名" rc_err 2 "工作区的 $LINKED_DIR：受管源集里有符号链接"
commit "$R" link
guard "$R" --git-ref HEAD --strict
check "源集里的目录符号链接（已提交）：--git-ref 入口拒绝" rc_err 2 "HEAD 的 $LINKED_DIR：受管源集里有符号链接"
R=$(r1_sample link-broken "val clean = 1")
ln -s "$TMP/nowhere/Broken.kt" "$R/$P/Broken.kt"
guard "$R"
check "断链也是符号链接：拒绝并点名" rc_err 2 "工作区的 $P/Broken.kt：受管源集里有符号链接"
R=$(new_repo link-prefix)
mv "$R/app/src/main" "$R/app/src/real_main"
ln -s real_main "$R/app/src/main"
guard "$R"
check "源集路径的某一级（app/src/main）是符号链接：工作区入口拒绝" rc_err 2 "工作区的 app/src/main：受管源集里有符号链接"
commit "$R" link
guard "$R" --git-ref HEAD --strict
check "源集路径的某一级（app/src/main）是符号链接：--git-ref 入口拒绝" rc_err 2 "HEAD 的 app/src/main：受管源集里有符号链接"
R=$(new_repo link-middle)
kt "$R" "$P/Real.kt" com.saschl.cameragps.service "val real = 1"
commit "$R" real
rm "$R/$P/Real.kt"
rmdir "$R/$P"
ln -s "$TMP/elsewhere_dir/service" "$R/$P"
guard "$R"
check "已跟踪文件上层的目录被换成符号链接：拒绝并点名那一级目录" rc_err 2 "工作区的 $P：受管源集里有符号链接"
R=$(new_repo link-ignored)
mkdir -p "$R/app/src/main/build"
ln -s "$TMP/elsewhere/Svc.kt" "$R/app/src/main/build/Link.kt"
guard "$R"
check "排除目录（build）里的符号链接不扫、也不报错" rc_out 0 "$PASS"
mkdir -p "$TMP/other-repo"
printf 'vendored\n' >"$TMP/other-repo/vendor.txt"
git -C "$TMP/other-repo" init -q
git -C "$TMP/other-repo" add vendor.txt
git -C "$TMP/other-repo" -c commit.gpgsign=false -c user.email=t@t -c user.name=t commit -q --no-verify -m vendor
R=$(new_repo gitlink)
git -C "$R" -c protocol.file.allow=always submodule add -q "$TMP/other-repo" "$GITLINK" >/dev/null 2>&1
guard "$R"
check "源集里的子模块（gitlink，已检出）：工作区入口拒绝" rc_err 2 "工作区的 $GITLINK：受管源集里有子模块（gitlink）"
commit "$R" submodule
guard "$R" --git-ref HEAD --strict
check "提交里的 gitlink：--git-ref 入口拒绝" rc_err 2 "HEAD 的 $GITLINK：受管源集里有子模块（gitlink）"
R=$(new_repo gitlink-index)
SHA=$(git -C "$TMP/other-repo" rev-parse HEAD)
git -C "$R" update-index --add --cacheinfo "160000,$SHA,$GITLINK"  # 只在索引里登记，目录没有检出
guard "$R"
check "索引里的子模块（没有检出内容）：工作区入口同样拒绝" rc_err 2 "工作区的 $GITLINK：受管源集里有子模块（gitlink）"
echo "场景 16：HEAD 基线按完整前缀树校验条目模式（第 4 轮结构化收敛）"
all_modes_reject() { # all_modes_reject <片段>：四种会读 HEAD 基线的模式都拒绝，且不改写工作区基线
  local fragment=$1 mode
  for mode in "--strict" "--git-ref HEAD --strict" "--update-baseline" "--init-baseline"; do
    guard "$R" $mode
    check "HEAD 的 $2 不是普通条目：$mode 拒绝" rc_err 2 "$fragment"
    cmp -s "$R/$BASE" "$TMP/head-baseline-saved"
    check "HEAD 的 $2 不是普通条目：$mode 不改写工作区基线" cmp -s "$R/$BASE" "$TMP/head-baseline-saved"
  done
}
R=$(r1_sample head-link-baseline "val clean = 1")
ln -s '#empty' "$R/$BASE"
commit "$R" link-baseline
rm "$R/$BASE"
printf '# empty\n' >"$R/$BASE"
cp "$R/$BASE" "$TMP/head-baseline-saved"
all_modes_reject "HEAD 的 $BASE：HEAD 基线路径上有符号链接" "基线文件"
R=$(r1_sample head-link-parent "val clean = 1")
register "$R"
git -C "$R" mv docs alt_docs
ln -s alt_docs "$R/docs"
commit "$R" link-parent
rm "$R/docs"
git -C "$R" mv alt_docs docs
cp "$R/$BASE" "$TMP/head-baseline-saved"
all_modes_reject "HEAD 的 docs：HEAD 基线路径上有符号链接" "父目录"
R=$(r1_sample head-ok "val clean = 1")
register "$R"
BASELINE="$R/./$BASE" guard "$R" --strict
check "基线写成 <仓库>/./docs/… 的等价拼写：照常通过" rc_out 0 "$PASS"
BASELINE="$R/docs/../$BASE" guard "$R" --strict
check "基线写成 <仓库>/docs/../docs/… 的等价拼写：照常通过" rc_out 0 "$PASS"
ln -s docs "$R/otherdocs"
BASELINE="$R/otherdocs/$BASE" guard "$R" --strict
check "指向同一文件的父目录别名：不算默认路径" rc_err 2 "基线必须固定使用 $BASE"
ln -s . "$R/docs/inner"
printf '# another file\n' >"$R/architecture-guard-baseline.txt"  # 那条拼写实际读到的是仓库根下的另一份文件
BASELINE="$R/docs/inner/../${BASE#docs/}" guard "$R" --strict
check "用 .. 穿过路径里的符号链接：拼写等于默认路径也拒绝" rc_err 2 "基线路径上有符号链接"
echo "场景 17：变异验证（改坏守卫的一处，对应用例的结论必须翻转）"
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
  $'/^def analyze(/,/^def /s/^            else:$/            else:\\n                index += 1\\n                continue\\n            if False:/'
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
  's/        if all(debug for debug, _ in owners):/        if False:/'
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
  's/    if relative != DEFAULT_BASELINE:/    if False:/' \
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
  mutate "$TMP/mut22" 's/    if relative != DEFAULT_BASELINE:/    if False:/'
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
  mutate "$TMP/mut25" 's/^            yield self\._emit(token, line, logic, tight=tight)$/            if not (in_template and token == "}" and braces == 0):\n                yield self._emit(token, line, logic, tight=tight)/'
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
kt "$R" "$DBG" com.saschl.cameragps.debug "val c = String::class to 1"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debug.to"
guard "$R"
check "::class 后面跟着名字时也不算声明" rc_out 0 "$PASS"
check "变异 27 改动了守卫（::class 里的 class 也当成声明关键字）" \
  mutate "$TMP/mut27" 's/        if token == "class" and index > 0 and tokens\[index - 1\]\[0\] == ":":/        if False:/'
BIN="$TMP/mut27/architecture_guard.sh" guard "$R"
BIN=
check "变异 27 被发现：::class 被当成了一个叫 to 的声明" rc_is 1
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

R=$(new_repo mut-bare)
kt "$R" "$DBG" "$DBGP" "fun debugProbe() {}"
kt "$R" "$SEAM" "$DBGP" "fun call() = debugProbe()"
check "变异 31 改动了守卫（不再按裸名找同包 / 星号导入作用域里的调试专属符号）" \
  mutate "$TMP/mut31" 's/for line, symbol in bare_references/for line, symbol in (lambda _source, _types, _extensions: [])/'
BIN="$TMP/mut31/architecture_guard.sh" guard "$R"
BIN=
check "变异 31 被发现：同包里的裸名调用不再被拦" rc_is 0
R=$(new_repo mut-members)
kt "$R" "$DBG" "$DBGP" "fun debugProbe() {}"
kt "$R" "$SEAM" "$DBGP" "val seam = 1"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBGP.debugProbe"
guard "$R"
check "正例：共有包里具名导入 debug 顶层函数 → 命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBGP.debugProbe"
check "变异 32 改动了守卫（顶层函数与属性不再当声明收集，只收类型）" \
  mutate "$TMP/mut32" 's/if token not in DECLARATION_KEYWORDS and token not in MEMBER_KEYWORDS:/if token not in DECLARATION_KEYWORDS:/'
BIN="$TMP/mut32/architecture_guard.sh" guard "$R"
BIN=
check "变异 32 被发现：具名导入 debug 顶层函数不再被拦" rc_is 0
R=$(new_repo mut-lambda)
kt "$R" "$APP_MAIN/ui/Names.kt" com.saschl.cameragps.ui "interface I" 'class Lazy : I by lazy { Impl() } { class `A B` }' \
  "class Impl : I"
kt "$R" "$SVC" com.saschl.cameragps.service 'val x: com.saschl.cameragps.ui.Lazy.`A B`? = null'
check "变异 33 改动了守卫（委托表达式里的尾随 lambda 被当成类体）" \
  mutate "$TMP/mut33" 's/if not allow_trailing_brace and not continues_expression(tokens, after):/if True:/'
BIN="$TMP/mut33/architecture_guard.sh" guard "$R"
BIN=
check "变异 33 被发现：Lazy 的嵌套类型不再登记成 Lazy.\`A B\`" \
  out_lacks 'R1 app/src/main/java/com/saschl.cameragps/service/Svc.kt:2 → com.saschl.cameragps.ui.Lazy.`A B`'
R=$(new_repo mut-bodyless)
register "$R"
kt "$R" "$APP_MAIN/ui/Shapes.kt" com.saschl.cameragps.ui "class BodyLess(val x: Int)" "class After { class Deep }" "class Stable"
kt "$R" "$SVC" com.saschl.cameragps.service "val g: com.saschl.cameragps.ui.After.Deep? = null" "val s: com.saschl.cameragps.ui.Stable? = null"
guard "$R" --strict
WORK_RC=$RC
commit "$R" "fixture mut-bodyless"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$R" "$GUARD" --git-ref HEAD --strict >"$TMP/mut34ref_out" 2>"$TMP/mut34ref_err" || REF_RC=$?
printf 'R1 %s:2 → com.saschl.cameragps.ui.After.Deep\nR1 %s:3 → com.saschl.cameragps.ui.Stable\n' "$SVC" "$SVC" >"$TMP/mut34_base"
check "Mut 34 正例在双入口均退出 1 并精确命中 After.Deep 与 Stable" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$4" && grep -q "^architecture-guard: FAIL" "$5" && diff -u "$3" <(grep "^R1 " "$4") && diff -u "$3" <(grep "^R1 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/mut34_base" "$TMP/out" "$TMP/mut34ref_out"
check "变异 34 改动了守卫（无体类也压栈，后面的声明挂到它名下）" \
  mutate "$TMP/mut34" '/# 只有紧跟类头的 { 才是类体/,/mark_decl_stmt_end(header_end)/s/mark_decl_stmt_end(header_end)/stack.append((declared, header_end))/'
BIN="$TMP/mut34/architecture_guard.sh" guard "$R" --strict
BIN=
printf 'R1 %s:2 → com.saschl.cameragps.ui.After\nR1 %s:3 → com.saschl.cameragps.ui.Stable\n' "$SVC" "$SVC" >"$TMP/mut34_expected"
check "变异 34 被发现：双入口均有效运行且精确清单退化为 After（保留 Stable）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R1 " "$3")' _ "$RC" "$TMP/mut34_expected" "$TMP/out"
REF_MUT34_RC=0
ARCHITECTURE_GUARD_ROOT="$R" "$TMP/mut34/architecture_guard.sh" --git-ref HEAD --strict >"$TMP/mut34_mutref_out" 2>"$TMP/mut34_mutref_err" || REF_MUT34_RC=$?
check "变异 34 的 --git-ref 入口同样精确退化为 After（保留 Stable）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R1 " "$3")' _ "$REF_MUT34_RC" "$TMP/mut34_expected" "$TMP/mut34_mutref_out"
R=$(new_repo mut-typename)
register "$R"
kt "$R" "$APP_MAIN/ui/Shapes.kt" com.saschl.cameragps.ui "interface Base1" "open class Impl1 : Base1" "fun wrap() { class Deep }" "class After { class Deep }"
kt "$R" "$SVC" com.saschl.cameragps.service "val g: com.saschl.cameragps.ui.After.Deep? = null" "val h: com.saschl.cameragps.ui.Impl1.Deep? = null"
guard "$R" --strict
WORK_RC=$RC
commit "$R" "fixture mut-typename"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$R" "$GUARD" --git-ref HEAD --strict >"$TMP/mut35ref_out" 2>"$TMP/mut35ref_err" || REF_RC=$?
printf 'R1 %s:2 → com.saschl.cameragps.ui.After.Deep\nR1 %s:3 → com.saschl.cameragps.ui.Impl1\n' "$SVC" "$SVC" >"$TMP/mut35_base"
check "Mut 35 正例在双入口均退出 1 并精确命中 After.Deep 与 Impl1" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$4" && grep -q "^architecture-guard: FAIL" "$5" && diff -u "$3" <(grep "^R1 " "$4") && diff -u "$3" <(grep "^R1 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/mut35_base" "$TMP/out" "$TMP/mut35ref_out"
check "变异 35 改动了守卫（超类型列表不再要求逗号分隔，把后面的声明关键字当成下一项超类型）" \
  mutate "$TMP/mut35" 's/if index < total and tokens\[index\]\[0\] == ",":  # 超类型列表项必须以逗号分隔/if index < total and is_identifier(tokens[index][0]):  # 超类型列表项必须以逗号分隔/'
BIN="$TMP/mut35/architecture_guard.sh" guard "$R" --strict
BIN=
printf 'R1 %s:2 → com.saschl.cameragps.ui.After.Deep\nR1 %s:3 → com.saschl.cameragps.ui.Impl1.Deep\n' "$SVC" "$SVC" >"$TMP/mut35_expected"
check "变异 35 被发现：双入口均有效运行且精确清单变化（wrap 内 Deep 泄漏进 Impl1.Deep，非崩溃空输出）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R1 " "$3")' _ "$RC" "$TMP/mut35_expected" "$TMP/out"
REF_MUT_RC=0
ARCHITECTURE_GUARD_ROOT="$R" "$TMP/mut35/architecture_guard.sh" --git-ref HEAD --strict >"$TMP/mut35_mutref_out" 2>"$TMP/mut35_mutref_err" || REF_MUT_RC=$?
check "变异 35 的 --git-ref 入口同样精确变化（Impl1 退化为 Impl1.Deep）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R1 " "$3")' _ "$REF_MUT_RC" "$TMP/mut35_expected" "$TMP/mut35_mutref_out"
R=$(new_repo mut-entry)
kt "$R" "$P/Svc|Extra.kt" com.saschl.cameragps.service "val value: $LIB_UI? = null"
check "变异 36 改动了守卫（工作区入口不再检查源码路径）" \
  mutate "$TMP/mut36" 's/check_source_path(located\[0\], located\[1\], path)/pass/'
BIN="$TMP/mut36/architecture_guard.sh" guard "$R" --init-baseline
BIN=
check "变异 36 仍被挡住：写基线之前的往返断言拒绝，不留坏基线" rc_err 2 "待写入的基线"
check "变异 36 仍被挡住：基线文件不存在" [ ! -e "$R/$BASE" ]
check "变异 37 改动了守卫（入口检查与写前往返断言一起去掉）" \
  mutate "$TMP/mut37" 's/check_source_path(located\[0\], located\[1\], path)/pass/' \
  's/if "\\r" in text or text.startswith("\\ufeff"):/if False:/' \
  's/if read_baseline(decode_utf8_source(raw, "待写入的基线"), "待写入的基线") != dict(expected):/if False:/'
BIN="$TMP/mut37/architecture_guard.sh" guard "$R" --init-baseline
BIN=
check "变异 37 被发现：路径含 | 的源码写出了坏基线" rc_is 0
check "变异 37 被发现：坏基线里确实有那个路径" grep -qF -- "Svc|Extra.kt" "$R/$BASE"
R=$(new_repo mut-pathchars)
kt "$R" "$P/Svc"$'\u2028'"Extra.kt" com.saschl.cameragps.service "val value: $LIB_UI? = null"
check "变异 38 改动了守卫（路径里的控制字符与行分隔符不再拒绝）" \
  mutate "$TMP/mut38" 's/or BAD_PATH_CHARACTER.search(path)/or False/'
BIN="$TMP/mut38/architecture_guard.sh" guard "$R" --init-baseline
BIN=
check "变异 38 被发现：带 U+2028 的路径被写进了基线" rc_is 0
R=$(new_repo mut-split)
printf '# 说明（U+2028 之后看起来像一条基线行）\xe2\x80\xa8R1 | app/src/main | java/com/saschl.cameragps/service/Svc.kt | %s | 1\n' "$LIB_UI" >"$R/$BASE"
commit "$R" comment
check "变异 39 改动了守卫（基线改按 Unicode 行分隔符拆行）" \
  mutate "$TMP/mut39" 's/for number, row in enumerate(text.split("\\n"), 1):/for number, row in enumerate(text.splitlines(), 1):/'
BIN="$TMP/mut39/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 39 被发现：注释里的 U+2028 被当成换行，多出一条过期键" rc_is 1
R=$(r1_sample mut-count "val clean = 1")
printf 'R1 | app/src/main | java/com/saschl.cameragps/service/Svc.kt | %s | 1\xd9\xa4\n' "$LIB_UI" >"$R/$BASE"  # 1 后面跟一个阿拉伯-印度数字（十进制数字类别：\d 认，[0-9] 不认）
check "变异 40 改动了守卫（次数又接受 Unicode 数字）" \
  mutate "$TMP/mut40" 's/^COUNT = re.compile(r"\[1-9\]\[0-9\]\*")/COUNT = re.compile(r"[1-9]\\d*")/'
BIN="$TMP/mut40/architecture_guard.sh" guard "$R"
BIN=
check "变异 40 被发现：非 ASCII 数字被当成次数" rc_is 0
R=$(r1_sample mut-cr "val clean = 1")
printf 'package com.saschl.cameragps.service\r// comment\rval value: %s? = null\r' "$LIB_UI" >"$R/$SVC"
check "变异 41 改动了守卫（孤立的 CR 不再规范成换行）" \
  mutate "$TMP/mut41" 's/\.replace("\\r", "\\n")$//'
BIN="$TMP/mut41/architecture_guard.sh" guard "$R"
BIN=
check "变异 41 被发现：CR 行尾文件里的引用被行注释吞掉" rc_is 0
R=$(r1_sample mut-utf8 "val clean = 1")
printf 'package com.saschl.cameragps.service\nval broken = "\xff"\n' >"$R/$SVC"
check "变异 42 改动了守卫（源码不再严格按 UTF-8 解码）" \
  mutate "$TMP/mut42" 's/text = raw.decode("utf-8")/text = raw.decode("utf-8", "replace")/'
BIN="$TMP/mut42/architecture_guard.sh" guard "$R"
BIN=
check "变异 42 被发现：非法 UTF-8 被静默替换后照常扫描" rc_is 0
R=$(r1_sample mut-link "val clean = 1")
rm "$R/$SVC"
ln -s "$TMP/elsewhere/Svc.kt" "$R/$SVC"
check "变异 43 改动了守卫（源集里的符号链接又被静默跳过或跟随）" \
  mutate "$TMP/mut43" 's/if os.path.islink(file):  # 先于 lexists 判断/if False:  # 先于 lexists 判断/'
BIN="$TMP/mut43/architecture_guard.sh" guard "$R"
BIN=
check "变异 43 被发现：源集里的 .kt 符号链接不再被拒绝" rc_is 1
R=$(r1_sample mut-refmode "val clean = 1")
commit "$R" clean
rm "$R/$SVC"
ln -s "$TMP/elsewhere/Svc.kt" "$R/$SVC"
commit "$R" link
check "变异 44 改动了守卫（--git-ref 不再核对提交里的条目模式）" \
  mutate "$TMP/mut44" 's/^        if mode not in FILE_MODES:$/        if False:/'
BIN="$TMP/mut44/architecture_guard.sh" guard "$R" --git-ref HEAD --strict
BIN=
check "变异 44 被发现：提交里的符号链接不再被点名" mutation_caught_without 2 "受管源集里有符号链接"
R=$(new_repo mut-prefix)
mv "$R/app/src/main" "$R/app/src/real_main"
ln -s real_main "$R/app/src/main"
check "变异 45 改动了守卫（不再检查源集路径上的每一级）" \
  mutate "$TMP/mut45" 's/^        if os.path.islink(root \/ prefix):$/        if False:/' \
  's/^                if os.path.islink(root \/ prefix):$/                if False:/'
BIN="$TMP/mut45/architecture_guard.sh" guard "$R"
BIN=
check "变异 45 被发现：源集路径上的符号链接被跟随" rc_is 0
R=$(new_repo mut-headmode)
ln -s '#empty' "$R/$BASE"
commit "$R" link-baseline
rm "$R/$BASE"
printf '# empty\n' >"$R/$BASE"
check "变异 46 改动了守卫（HEAD 基线不再按条目模式校验）" \
  mutate "$TMP/mut46" 's/^            if mode not in FILE_MODES:$/            if False:/'
BIN="$TMP/mut46/architecture_guard.sh" guard "$R" --strict
BIN=
check "变异 46 被发现：HEAD 里的符号链接基线不再被点名" mutation_caught_without 2 "HEAD 基线路径上有符号链接"
R=$(r1_sample mut-spelled "val clean = 1")
register "$R"
ln -s . "$R/docs/inner"
printf '# another file\n' >"$R/architecture-guard-baseline.txt"  # 那条拼写实际读到的是仓库根下的另一份文件
check "变异 47 改动了守卫（不再比较基线路径的拼写与实际位置）" \
  mutate "$TMP/mut47" \
  's/if has_symlink_component(baseline) is not None or os.path.islink(baseline):/if os.path.islink(baseline):/' \
  's/if spelled != resolved:/if False:/'
BASELINE="$R/docs/inner/../${BASE#docs/}" BIN="$TMP/mut47/architecture_guard.sh" guard "$R" --strict
BIN=
BASELINE=
check "变异 47 被发现：用 .. 穿过符号链接的基线路径被放行" rc_is 0
R=$(new_repo mut-arrows)
kt "$R" "$DBG" "$DBGP" "val debugFlag = true"
kt "$R" "$SEAM" "$DBGP" "val lambda = listOf(1).map { debugFlag -> debugFlag }"
guard "$R"
check "变异 48 的正例：lambda 参数表里的名字遮蔽裸名" rc_out 0 "$PASS"
check "变异 48 改动了守卫（-> 不再分辨 lambda 参数表与 when 分支）" \
  mutate "$TMP/mut48" 's/arrow_kind(tokens, index) == "lambda"/False/'
BIN="$TMP/mut48/architecture_guard.sh" guard "$R"
BIN=
check "变异 48 被发现：lambda 参数被当成了引用" rc_out 1 "R7 $SEAM:2 → $DBGP.debugFlag"
R=$(new_repo mut-classref)
kt "$R" "$DBG" "$DBGP" "object RuntimeOverrides"
kt "$R" "$SEAM" "$DBGP" "val kind = RuntimeOverrides::class"
guard "$R"
check "变异 49 的正例：::class 引用类型" rc_out 1 "R7 $SEAM:2 → $DBGP.RuntimeOverrides"
check "变异 49 改动了守卫（X::class 的 X 被当成声明位置）" \
  mutate "$TMP/mut49" 's/(after == ":" and later != ":") or declared_in_for(tokens, index)/(after == ":") or declared_in_for(tokens, index)/'
BIN="$TMP/mut49/architecture_guard.sh" guard "$R"
BIN=
check "变异 49 被发现：::class 的类型名被遮蔽，引用漏放" rc_out 0 "$PASS"
R=$(new_repo mut-index)
SHA=$(git -C "$TMP/other-repo" rev-parse HEAD)
git -C "$R" update-index --add --cacheinfo "160000,$SHA,$GITLINK"
guard "$R"
check "变异 50 的正例：索引里的子模块被拒绝" rc_err 2 "工作区的 $GITLINK：受管源集里有子模块（gitlink）"
check "变异 50 改动了守卫（工作区入口不再按索引核对条目模式）" \
  mutate "$TMP/mut50" 's/if mode not in FILE_MODES and locate(path) is not None:/if False:/'
BIN="$TMP/mut50/architecture_guard.sh" guard "$R"
BIN=
check "变异 50 被发现：没检出的子模块被静默跳过" rc_out 0 "$PASS"
R=$(new_repo mut-range)
kt "$R" "$DBG" "$DBGP" "val debugFlag = true"
kt "$R" "$SEAM" "$DBGP" "val range = 1..debugFlag" "val member = host.debugFlag"
guard "$R"
check "变异 51 的正例：区间运算符之后的裸名是引用" rc_out 1 "R7 $SEAM:2 → $DBGP.debugFlag"
check "变异 51 改动了守卫（区间运算符被当成成员访问）" \
  mutate "$TMP/mut51" 's/member = before == "." and earlier != "."/member = before == "."/'
BIN="$TMP/mut51/architecture_guard.sh" guard "$R"
BIN=
check "变异 51 被发现：1..debugFlag 的 debugFlag 被当成了成员" rc_out 0 "$PASS"
echo "场景 18：F-A07 复审回归与对应变异"
R=$(new_repo b3b4-r7-bare)
kt "$R" "$DBG" "$DBGP" \
  "val debugFlag = 1" \
  "fun debugProbe() = 1" \
  "object RuntimeOverrides" \
  "class LocalDebugClass { fun v() = 1 }" \
  'val `debug Flag` = 1' \
  'val `this` = 2'
kt "$R" "$SEAM" "$DBGP" \
  'fun unrelated(debugProbe: Int) = debugProbe' \
  'fun bad() = debugProbe()' \
  'fun pick(flag: Boolean) = if (flag) ::debugProbe else ::debugProbe' \
  'fun retLabel(): () -> Int = run outer@{ return@outer ::debugProbe }' \
  'class LocalHolder { fun debugProbe() = 1 }; fun boundRef() = LocalHolder()::debugProbe' \
  'val typedLambda: Any = { RuntimeOverrides: Int, other: RuntimeOverrides -> other }' \
  'fun selfInit(): Int { val debugFlag = debugFlag; return debugFlag }' \
  'fun selfDestruct(pair: Pair<Int, Int>): Int { val (debugFlag, other) = debugFlag to 1; return debugFlag + other }' \
  'fun innerScope(): Int { run { val debugFlag = 1; debugFlag }; return debugFlag }' \
  'fun defaultParam(debugFlag: Int, value: Int = debugFlag) = value' \
  'fun identity(fn: () -> Int) = fn()' \
  'fun parenLambda(): Int = identity({ val debugFlag = 1; debugFlag })' \
  'fun <T> cleanWhere(debugFlag: T): T where T : CharSequence { return debugFlag }' \
  'class Host(debugFlag: Int, value: Int = debugFlag) {' \
  '    val x = debugFlag' \
  '    init { val y = debugFlag }' \
  '    fun leak() = debugFlag' \
  '}' \
  'fun localClassShadow(): Int { class LocalDebugClass { fun v() = 1 }; return LocalDebugClass().v() }' \
  'fun use(v: Int) = v' \
  'fun bareForMultiline(cond: Boolean): Int {' \
  '    for (debugFlag in listOf(1))' \
  '        if (cond)' \
  '            use(debugFlag)' \
  '    return debugFlag' \
  '}' \
  'val shortTpl = "$debugFlag"' \
  'val multiTpl = $$"$$debugFlag"' \
  'val btShort = "$`debug Flag`"' \
  'val btMulti = $$"$$`debug Flag`"' \
  'val btBraced = "${`debug Flag`}"' \
  'class SelfMsg { val m = "$this" }' \
  'val safeTpl = "\$`debug Flag`"' \
  'val safeMulti = $$"$`debug Flag`"' \
  'val plainStr = "debugFlag"'
guard "$R"
check "R7 裸名与作用域总次数（15 处真实命中，其余局部/默认/构造/括号/where/转义/this 全部放行）" \
  rc_out 1 "FAIL (基线外 15 处，过期键 0 条)"
check "精确命中 bad() 第 3 行 debugProbe" out_has "R7 $SEAM:3 → $DBGP.debugProbe"
check "精确命中 if/else ::debugProbe 第 4 行（2 处）" bash -c "[ \"\$(grep -cF \"R7 $SEAM:4 → $DBGP.debugProbe\" \"$TMP/out\")\" -eq 2 ]"
check "精确命中 return@outer ::debugProbe 第 5 行" out_has "R7 $SEAM:5 → $DBGP.debugProbe"
check "精确命中 lambda 第二参数类型 RuntimeOverrides 第 7 行" out_has "R7 $SEAM:7 → $DBGP.RuntimeOverrides"
check "精确命中 selfInit 初始化式右值 第 8 行" out_has "R7 $SEAM:8 → $DBGP.debugFlag"
check "精确命中 selfDestruct 右值 第 9 行" out_has "R7 $SEAM:9 → $DBGP.debugFlag"
check "精确命中 innerScope 外层 return 第 10 行" out_has "R7 $SEAM:10 → $DBGP.debugFlag"
check "精确命中 Host.leak 非属性构造参数漏用 第 18 行" out_has "R7 $SEAM:18 → $DBGP.debugFlag"
check "精确命中多行无花括号 for 退出后 return 第 26 行" out_has "R7 $SEAM:26 → $DBGP.debugFlag"
check "精确命中短模板 第 28 行" out_has "R7 $SEAM:28 → $DBGP.debugFlag"
check "精确命中多美元短模板 第 29 行" out_has "R7 $SEAM:29 → $DBGP.debugFlag"
check "精确命中反引号短模板 第 30 行" out_has "R7 $SEAM:30 → $DBGP.\`debug Flag\`"
check "精确命中反引号多美元短模板 第 31 行" out_has "R7 $SEAM:31 → $DBGP.\`debug Flag\`"
check "精确命中反引号花括号模板 第 32 行" out_has "R7 $SEAM:32 → $DBGP.\`debug Flag\`"
check "变异 52 改动了守卫（else 不在 UNBOUND_CALLABLE_PRECEDING 里）" \
  mutate "$TMP/mut52" 's/"return", "throw", "break", "continue", "else", "in", "is", "as", "when", "if",/"return", "throw", "break", "continue", "in", "is", "as", "when", "if",/'
BIN="$TMP/mut52/architecture_guard.sh" guard "$R"
BIN=
check "变异 52 被发现：else ::debugProbe 漏放导致总命中减 1" out_lacks "FAIL (基线外 15 处"
check "变异 53 改动了守卫（简单模板 \$ident 不再展开）" \
  mutate "$TMP/mut53" 's/elif edge\[0\]\.startswith("\$"):/elif False:/'
BIN="$TMP/mut53/architecture_guard.sh" guard "$R"
BIN=
check "变异 53 被发现：短/多美元模板与反引号插值全部漏放" out_lacks "R7 $SEAM:30 → $DBGP.\`debug Flag\`"

R=$(new_repo b3b4-r7-scope-edges)
kt "$R" "$DBG" "$DBGP" \
  "val debugFlag = 1" \
  "fun debugProbe() = 1" \
  "object RuntimeOverrides" \
  "class LocalDebugClass { fun v() = 1 }"
kt "$R" "$SEAM" "$DBGP" \
  'fun trailInit(): Int { val debugFlag = run { debugFlag }; return debugFlag }' \
  'fun trailDestruct(): Int { val (debugFlag, other) = run { debugFlag to 1 }; return debugFlag + other }' \
  'fun cmpInit(limit: Int): Int { val debugFlag = limit < debugFlag; return if (debugFlag) 1 else 0 }' \
  'fun exprLambdaParam(debugFlag: Int) = run { debugFlag }' \
  'fun useLambda(fn: () -> Int) = fn()' \
  'fun bareForTrailing(): Int {' \
  '    for (debugFlag in listOf(1)) useLambda { debugFlag }' \
  '    return debugFlag' \
  '}' \
  'fun <A, B> identity2(x: Int) = x' \
  'fun defaultGeneric(debugFlag: Int, value: Int = identity2<Int, String>(debugFlag), next: Int = debugFlag) = value + next' \
  'fun defaultCmp(debugFlag: Int, b: Boolean = debugFlag < 10, next: Int = debugFlag) = next' \
  'open class Base(v: Int)' \
  'class Host2(debugFlag: Int) : Base(debugFlag) {' \
  '    val initProp = run { debugFlag }' \
  '    val lazyProp by lazy { debugFlag }' \
  '    init { val y = debugFlag }' \
  '    val getter get() = debugFlag' \
  '    val blockGetter get(): Int { return debugFlag }' \
  '}' \
  'class HostTypeLeak(RuntimeOverrides: Int) {' \
  '    val prop: RuntimeOverrides? = null' \
  '    fun fn(x: RuntimeOverrides): RuntimeOverrides = x' \
  '}' \
  'fun localClassSelf(): Any { class LocalDebugClass { fun newLocal() = LocalDebugClass() }; return LocalDebugClass() }' \
  'fun whenSubject(): Int {' \
  '    val r = when (val debugFlag = 1) { else -> debugFlag }' \
  '    return r + debugFlag' \
  '}' \
  'fun loopLabels(flag: Boolean): () -> Int {' \
  '    stop@ for (i in 1..2) {' \
  '        if (flag) break@stop' \
  '        ::debugProbe' \
  '        if (flag) continue@stop' \
  '        ::debugProbe' \
  '    }' \
  '    return ::debugProbe' \
  '}'
guard "$R"
check "R7 作用域边界与标签跳转总次数（13 处精确命中）" rc_out 1 "FAIL (基线外 13 处，过期键 0 条)"
check "精确命中 trailInit 尾随 lambda 右值 第 2 行" out_has "R7 $SEAM:2 → $DBGP.debugFlag"
check "精确命中 trailDestruct 尾随 lambda 右值 第 3 行" out_has "R7 $SEAM:3 → $DBGP.debugFlag"
check "精确命中 cmpInit 比较右值（未误把 return 吞掉）第 4 行" out_has "R7 $SEAM:4 → $DBGP.debugFlag"
check "精确命中 bareForTrailing 退出后 第 9 行" out_has "R7 $SEAM:9 → $DBGP.debugFlag"
check "精确命中 Host2 getter 第 19 行" out_has "R7 $SEAM:19 → $DBGP.debugFlag"
check "精确命中 Host2 blockGetter 第 20 行" out_has "R7 $SEAM:20 → $DBGP.debugFlag"
check "精确命中 HostTypeLeak 属性类型 第 23 行" out_has "R7 $SEAM:23 → $DBGP.RuntimeOverrides"
check "精确命中 HostTypeLeak 函数签名两处类型 第 24 行" bash -c "[ \"\$(grep -cF \"R7 $SEAM:24 → $DBGP.RuntimeOverrides\" \"$TMP/out\")\" -eq 2 ]"
check "精确命中 whenSubject 分支外 第 29 行（分支内与声明未误报）" out_has "R7 $SEAM:29 → $DBGP.debugFlag"
check "精确命中 break@stop 后 ::debugProbe 第 34 行" out_has "R7 $SEAM:34 → $DBGP.debugProbe"
check "精确命中 continue@stop 后 ::debugProbe 第 36 行" out_has "R7 $SEAM:36 → $DBGP.debugProbe"
check "精确命中 return ::debugProbe 第 38 行" out_has "R7 $SEAM:38 → $DBGP.debugProbe"
check "放行行数校验：exprLambdaParam/defaultGeneric/defaultCmp/init/lazy/localClassSelf 零命中" \
  bash -c "! grep -qE \"Seam\\.kt:(5|6|8|12|13|16|17|18|26|28) \" \"$TMP/out\""

R=$(new_repo b3b4-r7-decl)
kt "$R" "$DBG" "$DBGP" \
  '@Target(AnnotationTarget.TYPE) annotation class Ann' \
  'annotation class Mark' \
  'fun @Ann String.debugThing() = 1' \
  'val @Ann String.debugVal get() = 1' \
  'val ((Int) -> Int).debugFn get() = 1' \
  'fun debugMixed() = 1' \
  'fun String.debugMixed() = 1' \
  'private @[Mark] class Hidden' \
  'private @get:[Mark] val secret = 1'
kt "$R" "$APP_MAIN/other/ProdHidden.kt" "com.saschl.cameragps.other" \
  'class Hidden' \
  'val secret = 1'
kt "$R" "$SEAM" "com.saschl.cameragps.other" \
  "import $DBGP.*" \
  "import $DBGP.debugThing" \
  "import $DBGP.debugVal as dv" \
  "import $DBGP.debugFn" \
  'val h: Hidden? = null' \
  'val s = secret'
kt "$R" "$APP_MAIN/service/MixedCall.kt" "$DBGP" 'fun callMixed() = debugMixed()'
guard "$R"
check "带 @Target(TYPE) 注解与函数接收者扩展仅在显式导入拦截，普通+扩展同名在裸名命中，private @[]/@get:[] 不误报同包外同名" \
  rc_out 1 "FAIL (基线外 4 处，过期键 0 条)"
check "精确命中 debugThing 第 3 行" out_has "R7 $SEAM:3 → $DBGP.debugThing"
check "精确命中 debugVal as dv 第 4 行" out_has "R7 $SEAM:4 → $DBGP.debugVal"
check "精确命中 debugFn 第 5 行" out_has "R7 $SEAM:5 → $DBGP.debugFn"
check "精确命中同名混合裸名调用 debugMixed" out_has "R7 $APP_MAIN/service/MixedCall.kt:2 → $DBGP.debugMixed"
check "private @[Mark] class Hidden 与 @get:[Mark] secret 未误报" bash -c "! grep -qE \"Hidden|secret\" \"$TMP/out\""
check "变异 54 改动了守卫（同名声明里只要有一个是扩展就把全部当扩展）" \
  mutate "$TMP/mut54" 's/if all(extension for _, extension in owners):/if any(extension for _, extension in owners):/'
BIN="$TMP/mut54/architecture_guard.sh" guard "$R"
BIN=
check "变异 54 被发现：普通+扩展同名时的裸名调用漏放" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"

R=$(new_repo b3b4-r7-overload)
kt "$R" "$APP_MAIN/service/OverloadMain.kt" "$DBGP" \
  'fun debugOverload(x: Int) = x' \
  'fun bareStringCall() = debugOverload("a")'
kt "$R" "$APP_MAIN/other/UseOverloadNamed.kt" "com.saschl.cameragps.other" \
  "import $DBGP.debugOverload" \
  'fun callNamed() = debugOverload("b")'
kt "$R" "$APP_MAIN/other/UseOverloadAlias.kt" "com.saschl.cameragps.other2" \
  "import $DBGP.debugOverload as ov" \
  'fun callAlias() = ov("c")' \
  "fun callQualified() = $DBGP.debugOverload(\"d\")"
kt "$R" "$DBG" "$DBGP" 'fun debugOverload(x: String) = x'
guard "$R"
check "共有包同名重载按 FQN 合并（裸名、具名导入、别名导入与全限定引用调用 debug String 重载均按 ARCHITECTURE.md 放行）" rc_out 0 "$PASS"

R=$(new_repo b3b4-header-where)
kt "$R" "$NAMES" "$UI" \
  '@Target(AnnotationTarget.TYPE) annotation class Ann' \
  'class Names<T> where T : @Ann Any { class A; class B }'
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.A? = null"
guard "$R" --init-baseline
check "where 带类型注解不吞掉嵌套类型" rc_out 0 "基线已首次建立"
check "where 基线登记完整外层.内层键 Names.A" grep -qF "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.A | 1" "$R/$BASE"
commit "$R" where-a
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.B? = null"
guard "$R" --strict
check "where 换用 Names.B → 严格模式拒绝" rc_out 1 "FAIL (基线外 1 处，过期键 1 条)"
R=$(new_repo mut55-header-where)
kt "$R" "$NAMES" "$UI" \
  '@Target(AnnotationTarget.TYPE) annotation class Ann' \
  'class Names<T> where T : @Ann Any { class A; class B }'
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.A? = null"
check "变异 55 改动了守卫（skip_type 不再跳过注解）" \
  mutate "$TMP/mut55" 's/^        while index < total and (tokens\[index\]\[0\] == "@" or ($/        while index < total and (False or (/'
BIN="$TMP/mut55/architecture_guard.sh" guard "$R" --init-baseline
BIN=
check "变异 55 被发现：@Ann 让 where 吞掉类头，Names.A 被截断成 A" bash -c "! grep -qF \"Names.A\" \"$R/$BASE\""

R=$(new_repo b3b4-header-infix)
kt "$R" "$NAMES" "$UI" \
  'interface I' 'object Impl : I' 'infix fun I.choose(other: I) = other' \
  'class Names : I by Impl choose Impl { class A; class B }'
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.A? = null"
guard "$R" --init-baseline
check "by 委托含中缀表达式不吞掉嵌套类型" rc_out 0 "基线已首次建立"
check "infix by 基线登记完整 Names.A" grep -qF "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.A | 1" "$R/$BASE"
commit "$R" infix-a
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.B? = null"
guard "$R" --strict
check "infix by 换用 Names.B → 严格模式拒绝" rc_out 1 "FAIL (基线外 1 处，过期键 1 条)"

R=$(new_repo b3b4-header-callable-unbound)
SVC_UI_KEY="R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI"
kt "$R" "$NAMES" "$UI" \
  'fun implementation() = 1' \
  'class Names : Function0<Int> by ::implementation { class A; class B }'
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.A? = null"
guard "$R" --init-baseline
check "未绑定 callable reference 委托 ::implementation 不吞掉嵌套类型" rc_out 0 "基线已首次建立"
check "by ::implementation 基线登记完整 Names.A" grep -qF "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.A | 1" "$R/$BASE"
commit "$R" callable-unbound-a
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.B? = null"
guard "$R" --strict
check "by ::implementation 换用 Names.B → 严格模式拒绝" rc_out 1 "FAIL (基线外 1 处，过期键 1 条)"
check "by ::implementation 命中完整 Names.B" out_has "R1 $SVC:2 → $UI.Names.B"
check "by ::implementation 指出新增键 Names.B" err_has "基线外新增键：$SVC_UI_KEY.Names.B | 当前 1，基线 0"
check "by ::implementation 指出过期键 Names.A" err_has "过期键（已消失，删除这一行）：$SVC_UI_KEY.Names.A"
commit "$R" callable-unbound-b
guard "$R" --git-ref HEAD --strict
check "by ::implementation B 版在 --git-ref HEAD --strict 同样拒绝" rc_out 1 "FAIL (基线外 1 处，过期键 1 条)"
check "by ::implementation --git-ref HEAD 指出完整 Names.B" err_has "基线外新增键：$SVC_UI_KEY.Names.B | 当前 1，基线 0"
check "by ::implementation --git-ref HEAD 指出过期键 Names.A" err_has "过期键（已消失，删除这一行）：$SVC_UI_KEY.Names.A"

R=$(new_repo b3b4-header-callable-bound)
kt "$R" "$NAMES" "$UI" \
  'object Impl { fun n() = 1 }' \
  'class Names : Function0<Int> by Impl::n { class A; class B }'
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.A? = null"
guard "$R" --init-baseline
check "绑定 callable reference 委托 Impl::n 不吞掉嵌套类型" rc_out 0 "基线已首次建立"
check "by Impl::n 基线登记完整 Names.A" grep -qF "R1 | app/src/main | java/com/saschl/cameragps/service/Svc.kt | $UI.Names.A | 1" "$R/$BASE"
commit "$R" callable-bound-a
kt "$R" "$SVC" com.saschl.cameragps.service "val x: $UI.Names.B? = null"
guard "$R" --strict
check "by Impl::n 换用 Names.B → 严格模式拒绝" rc_out 1 "FAIL (基线外 1 处，过期键 1 条)"
check "by Impl::n 命中完整 Names.B" out_has "R1 $SVC:2 → $UI.Names.B"
check "by Impl::n 指出新增键 Names.B" err_has "基线外新增键：$SVC_UI_KEY.Names.B | 当前 1，基线 0"
check "by Impl::n 指出过期键 Names.A" err_has "过期键（已消失，删除这一行）：$SVC_UI_KEY.Names.A"
commit "$R" callable-bound-b
guard "$R" --git-ref HEAD --strict
check "by Impl::n B 版在 --git-ref HEAD --strict 同样拒绝" rc_out 1 "FAIL (基线外 1 处，过期键 1 条)"
check "by Impl::n --git-ref HEAD 指出完整 Names.B" err_has "基线外新增键：$SVC_UI_KEY.Names.B | 当前 1，基线 0"
check "by Impl::n --git-ref HEAD 指出过期键 Names.A" err_has "过期键（已消失，删除这一行）：$SVC_UI_KEY.Names.A"

R=$(new_repo b3b4-write-cr)
python3 - <<'PY' "$HERE" "$R/$BASE" && rc_write=0 || rc_write=1
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("ag", pathlib.Path(sys.argv[1]) / "architecture_guard.py")
ag = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ag)
target = pathlib.Path(sys.argv[2])
try:
    ag.write_baseline(target, "# injected\rR1 | app/src/main | java/x/Svc.kt | a.b.C | 1\n", {})
except ValueError:
    pass
else:
    sys.exit(1)
try:
    ag.write_baseline(target, "\ufeff# bom\n", {})
except ValueError:
    sys.exit(0)
sys.exit(1)
PY
check "直接调用 write_baseline 传入空期望与注释 CR / BOM 时拒绝且不生成文件" bash -c "[ $rc_write -eq 0 ] && [ ! -e \"$R/$BASE\" ]"
printf '# keep me intact\n' >"$R/$BASE"
cp "$R/$BASE" "$TMP/keep-base.saved"
python3 - <<'PY' "$HERE" "$R/$BASE" && rc_keep=0 || rc_keep=1
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("ag", pathlib.Path(sys.argv[1]) / "architecture_guard.py")
ag = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ag)
try:
    ag.write_baseline(pathlib.Path(sys.argv[2]), "# injected\rR1 | app/src/main | java/x/Svc.kt | a.b.C | 1\n", {})
except ValueError:
    sys.exit(0)
sys.exit(1)
PY
check "直接调用 write_baseline 拒绝 CR 时原有基线字节不变" bash -c "[ $rc_keep -eq 0 ] && cmp -s \"$R/$BASE\" \"$TMP/keep-base.saved\""
check "变异 57 改动了守卫（write_baseline 去掉 CR 与写盘往返检查）" \
  mutate "$TMP/mut57" 's/if "\\r" in text or text.startswith("\\ufeff"):/if False:/' \
  's/if read_baseline(decode_utf8_source(raw, "待写入的基线"), "待写入的基线") != dict(expected):/if False:/'
python3 - <<'PY' "$TMP/mut57" "$TMP/mut57-base.txt" && rc_mut57=0 || rc_mut57=1
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location("ag", pathlib.Path(sys.argv[1]) / "architecture_guard.py")
ag = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ag)
p = pathlib.Path(sys.argv[2])
ag.write_baseline(p, "# injected\rR1 | app/src/main | java/x/Svc.kt | a.b.C | 1\n", {})
read_back = ag.read_baseline(ag.decode_utf8_source(p.read_bytes(), "probe"), "probe")
sys.exit(0 if len(read_back) == 1 else 1)
PY
check "变异 57 被发现：传入空期望的 CR 注入落盘并读回 1 条多出键" [ "$rc_mut57" -eq 0 ]

for sub_prefix in app app/src app/src/main; do
  R=$(new_repo "b3b4-submod-$(printf '%s' "$sub_prefix" | tr / -)")
  commit "$R" clean
  git -C "$R" rm -rq --cached "$sub_prefix" >/dev/null 2>&1 || true
  rm -rf "$R/$sub_prefix"
  SHA=$(git -C "$TMP/other-repo" rev-parse HEAD)
  git -C "$R" update-index --add --cacheinfo "160000,$SHA,$sub_prefix"
  git -C "$R" -c commit.gpgsign=false -c user.email=t@t -c user.name=t commit -q --no-verify -m "submod-$sub_prefix"
  guard "$R"
  check "工作区把未检出子模块挂在 $sub_prefix 时拒绝" rc_err 2 "工作区的 $sub_prefix：受管源集里有子模块"
  guard "$R" --git-ref HEAD --strict
  check "--git-ref 把子模块挂在 $sub_prefix 时拒绝" rc_err 2 "HEAD 的 $sub_prefix：受管源集里有子模块"
  check "工作区把已检出真实子模块挂在 $sub_prefix 时检出成功" \
    bash -c "git -C \"\$1\" clone -q \"\$2\" \"\$3\" && [ -e \"\$3/.git\" ] && [ -f \"\$3/vendor.txt\" ] && [ \"\$(git -C \"\$3\" rev-parse HEAD)\" = \"\$4\" ]" _ "$TMP/other-repo" "$TMP/other-repo" "$R/$sub_prefix" "$SHA"
  guard "$R"
  check "工作区把已检出真实子模块挂在 $sub_prefix 时同样拒绝" rc_err 2 "工作区的 $sub_prefix：受管源集里有子模块"
done
R=$(new_repo mut56-prefix)
commit "$R" clean
git -C "$R" rm -rq --cached app >/dev/null 2>&1 || true
rm -rf "$R/app"
SHA=$(git -C "$TMP/other-repo" rev-parse HEAD)
git -C "$R" update-index --add --cacheinfo "160000,$SHA,app"
check "变异 56 改动了守卫（工作区不再检查 SOURCE_SET_PREFIXES）" \
  mutate "$TMP/mut56" 's/^        if path in SOURCE_SET_PREFIXES:$/        if False:/'
BIN="$TMP/mut56/architecture_guard.sh" guard "$R"
BIN=
check "变异 56 被发现：工作区 app 挂载子模块时退化成缺源集而不是点名 gitlink" err_lacks "工作区的 app：受管源集里有子模块"

R=$(r1_sample b3b4-symalias "val clean = 1")
register "$R"
mkdir -p "$R/flat"
ln -s flat "$R/alias"
ln -s "$R" "$TMP/outside_alias"
BASELINE="$R/alias/../$BASE" guard "$R" --strict
check "alias/../$BASE（折叠前经过符号链接）在 --strict 被拒" rc_err 2 "基线路径上有符号链接"
BASELINE="$R/alias/../$BASE" guard "$R" --update-baseline
check "alias/../$BASE 在 --update-baseline 被拒" rc_err 2 "基线路径上有符号链接"
BASELINE="$TMP/outside_alias/$BASE" guard "$R" --strict
check "仓外别名指向仓库的基线路径在 --strict 被拒" rc_err 2 "基线路径上有符号链接"
BASELINE="alias/../$BASE" GUARD_CWD="$R" guard "$R" --strict
GUARD_CWD=
check "相对路径 alias/../$BASE 在 --strict 被拒" rc_err 2 "基线路径上有符号链接"
rm -f "$R/$BASE"
commit "$R" drop-base-temp
R=$(r1_sample b3b4-symalias-init "val clean = 1")
mkdir -p "$R/flat"
ln -s flat "$R/alias"
BASELINE="$R/alias/../$BASE" guard "$R" --init-baseline
check "alias/../$BASE 在 --init-baseline 被拒" rc_err 2 "基线路径上有符号链接"
check "alias/../$BASE 被拒时未写出基线" [ ! -e "$R/$BASE" ]
R=$(r1_sample b3b4-realdotdot "val clean = 1")
register "$R"
BASELINE="$R/docs/../$BASE" guard "$R" --strict
check "真实目录拼写 docs/../$BASE 仍可通过 --strict" rc_out 0 "$PASS"
BASELINE="../$BASE" GUARD_CWD="$R/docs" guard "$R" --strict
GUARD_CWD=
check "子目录里相对路径 ../$BASE 仍可通过 --strict" rc_out 0 "$PASS"

R=$(new_repo b3b4-unit-test)
kt "$R" "$DBG" "$DBGP" 'class DebugOnlyHelper'
kt "$R" "app/src/test/java/com/saschl/cameragps/TestDebug.kt" "$DBGP" \
  "import $DBGP.DebugOnlyHelper" \
  'class TestDebug { val h: DebugOnlyHelper? = null }'
register "$R"
guard "$R" --strict
check "app/src/test 单元测试引用调试符号在工作区不误报" rc_out 0 "$PASS"
guard "$R" --git-ref HEAD --strict
check "app/src/test 单元测试引用调试符号在 --git-ref 不误报" rc_out 0 "$PASS"

R=$(new_repo b3b7-r7-six-edges)
kt "$R" "$DBG" "$DBGP" \
  'val debugFlag = 99' \
  'val debugProbe = 1' \
  'class RuntimeOverrides' \
  'class LocalDebugClass(val block: () -> Any = {})'
kt "$R" "app/src/main/java/com/example/dbg/Main.kt" "$DBGP" \
  'val limit = 1' \
  'val flag = true' \
  'fun <A, B> identity2(block: () -> B): B = block()' \
  'class Host3(debugFlag: Int) {' \
  '  val plus = 1 + debugFlag' \
  '  val cmp = debugFlag >= debugFlag' \
  '  val b = flag && debugFlag > 0' \
  '  val eq = debugFlag == debugFlag' \
  '  fun m() = debugFlag' \
  '}' \
  'fun initArithmetic() {' \
  '  val debugFlag = 1 + debugFlag' \
  '}' \
  'fun initCompare() {' \
  '  val debugFlag = limit <= debugFlag' \
  '}' \
  'fun initGenericLabeled() {' \
  '  val debugFlag = identity2<Int, String> label@{ debugFlag }' \
  '}' \
  'fun defaultLabeledGeneric(' \
  '  debugFlag: Int,' \
  '  value: Int = identity2<Int, String> label@{ debugFlag },' \
  '  next: Int = debugFlag' \
  ') = value + next' \
  'class HostProp(private val debugFlag: Int) {' \
  '  val getter get() = debugFlag' \
  '  fun memberFn() = debugFlag' \
  '}' \
  'class HostInitTypes(RuntimeOverrides: Int) {' \
  '  val p = run {' \
  '    val item: RuntimeOverrides? = null' \
  '    item' \
  '  }' \
  '  val asVal = run {' \
  '    val x: Any = RuntimeOverrides' \
  '    x as RuntimeOverrides' \
  '  }' \
  '  init {' \
  '    val item: RuntimeOverrides? = null' \
  '    val valueUse = RuntimeOverrides' \
  '  }' \
  '}' \
  'val topWhen = when (val debugFlag = 1) {' \
  '  else -> debugFlag' \
  '}' \
  'class MemberWhen {' \
  '  val p = when (val debugFlag = 1) {' \
  '    else -> debugFlag' \
  '  }' \
  '  fun m() = debugFlag' \
  '}' \
  'fun bracelessLoops(flag: Boolean) {' \
  '  stop@ for (debugProbe in 1..2) if (flag) break@stop' \
  '  ::debugProbe' \
  '  top@ for (debugProbe in 1..2) if (flag) continue@top' \
  '  ::debugProbe' \
  '  for (debugProbe in 1..2) break' \
  '  val b = ::debugProbe' \
  '  for (debugProbe in 1..2) continue' \
  '  val c = ::debugProbe' \
  '}' \
  'open class ParentRef { fun debugProbe() = 1 }' \
  'class ChildRef : ParentRef() {' \
  '  fun inherited() = this@ChildRef::debugProbe' \
  '}' \
  'fun localClassCtor(): Any {' \
  '  class LocalDebugClass(val block: () -> Any = { LocalDebugClass() }) {' \
  '    fun self() = LocalDebugClass()' \
  '  }' \
  '  return LocalDebugClass()' \
  '}'
kt "$R" "app/src/main/java/com/example/dbg/Caller.kt" "$DBGP" \
  'fun useCrossFileWhen() = debugFlag'
MAIN_B3B7="app/src/main/java/com/example/dbg/Main.kt"
CALLER_B3B7="app/src/main/java/com/example/dbg/Caller.kt"
guard "$R"
check "B3-B7 总命中为 13 处 / 2 文件" err_has "R7 13 处 / 2 文件"
check "B3-B7 Host3.m 命中第 10 行（主构造参数不遮蔽成员方法）" out_has "R7 $MAIN_B3B7:10 → $DBGP.debugFlag"
check "B3-B7 initArithmetic 1 + debugFlag 命中第 13 行" out_has "R7 $MAIN_B3B7:13 → $DBGP.debugFlag"
check "B3-B7 initCompare limit <= debugFlag 命中第 16 行" out_has "R7 $MAIN_B3B7:16 → $DBGP.debugFlag"
check "B3-B7 initGenericLabeled identity2<Int, String> label@{} 命中第 19 行" out_has "R7 $MAIN_B3B7:19 → $DBGP.debugFlag"
check "B3-B7 HostInitTypes run 块类型标注 RuntimeOverrides? 命中第 32 行" out_has "R7 $MAIN_B3B7:32 → $DBGP.RuntimeOverrides"
check "B3-B7 HostInitTypes as RuntimeOverrides 命中第 37 行" out_has "R7 $MAIN_B3B7:37 → $DBGP.RuntimeOverrides"
check "B3-B7 HostInitTypes init 块类型标注 RuntimeOverrides? 命中第 40 行" out_has "R7 $MAIN_B3B7:40 → $DBGP.RuntimeOverrides"
check "B3-B7 MemberWhen.m 命中第 51 行（when 主体绑定未漏出类体）" out_has "R7 $MAIN_B3B7:51 → $DBGP.debugFlag"
check "B3-B7 break@stop 后 ::debugProbe 命中第 55 行" out_has "R7 $MAIN_B3B7:55 → $DBGP.debugProbe"
check "B3-B7 continue@top 后 ::debugProbe 命中第 57 行" out_has "R7 $MAIN_B3B7:57 → $DBGP.debugProbe"
check "B3-B7 无花括号 for break 后 ::debugProbe 命中第 59 行" out_has "R7 $MAIN_B3B7:59 → $DBGP.debugProbe"
check "B3-B7 无花括号 for continue 后 ::debugProbe 命中第 61 行" out_has "R7 $MAIN_B3B7:61 → $DBGP.debugProbe"
check "B3-B7 顶层 when(val debugFlag) 不遮蔽同包另一文件的 debugFlag" out_has "R7 $CALLER_B3B7:2 → $DBGP.debugFlag"
check "B3-B7 放行：Host3 成员初始化 / defaultLabeledGeneric / HostProp / 值位 RuntimeOverrides / when 内 / this@ChildRef::debugProbe / LocalDebugClass 零误报" \
  bash -c '! grep -qE "Main\.kt:(6|7|8|9|23|24|27|28|36|41|45|49|54|56|58|60|65|68|69|71) " "$1"' _ "$TMP/out"

check "变异 58 改动了守卫（skip_expression_term 跳过数字字面量，_consume_binary_operator 去掉多字符比较符）" \
  mutate "$TMP/mut58" \
  's/elif token\[0\]\.isdigit():/elif False:/' \
  's/if two in ("==", "!=", "<=", ">=", "&&", "||", "?:", ".."):/if False:/'
BIN="$TMP/mut58/architecture_guard.sh" guard "$R"
BIN=
check "变异 58 被发现：1 + debugFlag 与 limit <= debugFlag 在局部声明后漏报且 Host3.cmp 误报" \
  bash -c '! grep -qF "Main.kt:13 " "$1" && ! grep -qF "Main.kt:16 " "$1" && grep -qF "Main.kt:7 " "$1"' _ "$TMP/out"

check "变异 59 改动了守卫（find_type_args_end 去掉后续标签与注解尾随 lambda 检查）" \
  mutate "$TMP/mut59" 's/if probe > cursor + 1 and probe < total and tokens\[probe\]\[0\] == "{":/if False:/'
BIN="$TMP/mut59/architecture_guard.sh" guard "$R"
BIN=
check "变异 59 被发现：identity2<Int, String> label@{ debugFlag } 漏报" out_lacks "R7 $MAIN_B3B7:19 → $DBGP.debugFlag"

check "变异 60 改动了守卫（parse_declarations 主构造参数切片未剥除左右括号）" \
  mutate "$TMP/mut60" '/^def parse_declarations/,/^def debug_only_symbols/s/found, tokens, ctor_pos + 1, ctor_end - 1,/found, tokens, ctor_pos, ctor_end,/'
BIN="$TMP/mut60/architecture_guard.sh" guard "$R"
BIN=
check "变异 60 被发现：HostProp(private val debugFlag) 成员 getter 误报" out_has "R7 $MAIN_B3B7:27 → $DBGP.debugFlag"

check "变异 61 改动了守卫（is_shadowed 不再区分类型位置）" \
  mutate "$TMP/mut61" 's/key = "types" if type_only else "names"/key = "names"/'
BIN="$TMP/mut61/architecture_guard.sh" guard "$R"
BIN=
check "变异 61 被发现：HostInitTypes 里的 : RuntimeOverrides? 与 as RuntimeOverrides 被参数名遮蔽漏报" \
  bash -c '! grep -qF "Main.kt:32 " "$1" && ! grep -qF "Main.kt:37 " "$1"' _ "$TMP/out"

R62=$(new_repo mut62-when)
register "$R62"
kt "$R62" "$DBG" "$DBGP" \
  'val probe = 9' \
  'val other = 10'
USE62="app/src/main/java/com/saschl/cameragps/debug/UseMut62.kt"
CALLER62="app/src/main/java/com/saschl/cameragps/debug/CallerMut62.kt"
kt "$R62" "$USE62" "$DBGP" \
  'val top = when (val probe = 1) { else -> probe }' \
  'class Host {' \
  '    val own = when (val probe = 2) { else -> probe }' \
  '    fun read() = probe' \
  '}'
kt "$R62" "$CALLER62" "$DBGP" \
  'val outside = probe' \
  'val stillReal = other'
guard "$R62" --strict
WORK62_RC=$RC
commit "$R62" "fixture mut62-when"
REF62_RC=0
ARCHITECTURE_GUARD_ROOT="$R62" "$GUARD" --git-ref HEAD --strict >"$TMP/mut62ref_out" 2>"$TMP/mut62ref_err" || REF62_RC=$?
cat > "$TMP/mut62_base" <<EOF
R7 $CALLER62:2 → $DBGP.probe
R7 $CALLER62:3 → $DBGP.other
R7 $USE62:5 → $DBGP.probe
EOF
check "Mut 62 合法缩小夹具在双入口均退出 1 并精确命中 3 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$4" && grep -q "^architecture-guard: FAIL" "$5" && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK62_RC" "$REF62_RC" "$TMP/mut62_base" "$TMP/out" "$TMP/mut62ref_out"
check "变异 62 改动了守卫（parse_declarations 去掉圆括号内 val 绑定过滤）" \
  mutate "$TMP/mut62" 's/if paren_depth > paren_floor_stack\[-1\]:/if False:/'
BIN="$TMP/mut62/architecture_guard.sh" guard "$R62" --strict
BIN=
printf 'R7 %s:3 → %s.other\n' "$CALLER62" "$DBGP" >"$TMP/mut62_expected"
check "变异 62 被发现：when(val probe) 吞掉 Caller.probe 与 Host.read 但保留独立 other（退出 1）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut62_expected" "$TMP/out"
REF_MUT62_RC=0
ARCHITECTURE_GUARD_ROOT="$R62" "$TMP/mut62/architecture_guard.sh" --git-ref HEAD --strict >"$TMP/mut62_mutref_out" 2>"$TMP/mut62_mutref_err" || REF_MUT62_RC=$?
check "变异 62 的 --git-ref 入口同样精确只余 Caller.other（退出 1）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$REF_MUT62_RC" "$TMP/mut62_expected" "$TMP/mut62_mutref_out"

check "变异 63 改动了守卫（skip_statement 与 skip_expression_term 退回旧无花括号跳转行为）" \
  mutate "$TMP/mut63" \
  's/if tok in ("break", "continue"):/if False:/' \
  's/elif token in ("break", "continue"):/elif False:/' \
  's/ and tokens\[index\]\[0\] not in KOTLIN_HARD_KEYWORDS//' \
  's/ and (not same_line_callable or tokens\[index\]\[2\] == tokens\[index - 1\]\[2\])//'
BIN="$TMP/mut63/architecture_guard.sh" guard "$R"
BIN=
check "变异 63 被发现：无花括号 for break@stop / continue@top 吞掉外层 ::debugProbe 第 55/57 行" \
  bash -c '! grep -qF "Main.kt:55 " "$1" && ! grep -qF "Main.kt:57 " "$1"' _ "$TMP/out"

check "变异 64 改动了守卫（局部类头不压入 expr_param 作用域）" \
  mutate "$TMP/mut64" 's/if cur < header_end:/if False:/'
BIN="$TMP/mut64/architecture_guard.sh" guard "$R"
BIN=
check "变异 64 被发现：localClassCtor 构造参数默认值里 { LocalDebugClass() } 误报第 68 行" out_has "R7 $MAIN_B3B7:68 → $DBGP.LocalDebugClass"

R=$(new_repo b3b8-r7-edges)
register "$R"
kt "$R" "$DBG" "$DBGP" \
  'val debugFlag = 99' \
  'val debugProbe = 1' \
  'val debugAnnArg = 99' \
  'class RuntimeOverrides' \
  'class LocalBound<T : LocalBound<T>>'
kt "$R" "app/src/main/java/com/saschl/cameragps/prod/Main.kt" "com.saschl.cameragps.prod" \
  "import $DBGP.*" \
  '@Target(AnnotationTarget.TYPE, AnnotationTarget.VALUE_PARAMETER)' \
  'annotation class Tag(val value: Int)' \
  '@Target(AnnotationTarget.TYPE, AnnotationTarget.VALUE_PARAMETER)' \
  'annotation class BoolTag(val ok: Boolean)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  'annotation class Mark' \
  'fun <A, B> identity2(block: () -> A): A = block()' \
  'fun <T> prodListOf(): List<T> = kotlin.collections.emptyList()' \
  'private const val debugAnnArg = 2' \
  'private val RuntimeOverrides = 1' \
  'fun fracAndUnary() {' \
  '  val debugFlag = .5 + debugFlag' \
  '}' \
  'fun unaryPlusInit() {' \
  '  val debugFlag = 1 + +debugFlag' \
  '}' \
  'class HostFrac(debugFlag: Int) {' \
  '  val frac = .5 + debugFlag' \
  '  val unary = 1 + +debugFlag' \
  '  fun m() = debugFlag' \
  '}' \
  'fun annTrailingInit() {' \
  '  val debugFlag = identity2<Int, String> @Mark { debugFlag }' \
  '}' \
  'fun defaultAnnGeneric(' \
  '  debugFlag: Int,' \
  '  value: Int = identity2<Int, String> @Mark { debugFlag },' \
  '  next: Int = debugFlag' \
  ') = value + next' \
  'class CompareCtor(' \
  '  private val debugFlag: Int,' \
  '  comparison: Boolean = 1 < 2,' \
  '  val generic: Map<String, List<Int>> = kotlin.collections.emptyMap(),' \
  '  private val debugProbe: Int' \
  ') {' \
  '  fun useBoth() = debugFlag + debugProbe' \
  '}' \
  'class NonPropCompare(debugFlag: Int, comparison: Boolean = 1 < 2, debugProbe: Int) {' \
  '  fun useBoth() = debugFlag + debugProbe' \
  '}' \
  'val typedAnnOk: @Tag(debugAnnArg) String = ""' \
  'val typedAnnDebug: @Tag(debugAnnArg) RuntimeOverrides? = null' \
  'typealias AliasDirect = RuntimeOverrides' \
  'typealias AliasGeneric = List<RuntimeOverrides>' \
  'class ExprGenericTypes(RuntimeOverrides: Int) {' \
  '  val items = prodListOf<RuntimeOverrides>()' \
  '}' \
  'fun jumpReturnInExpr(flag: Boolean): Int {' \
  '  val debugFlag = if (flag) return@jumpReturnInExpr debugFlag else 0' \
  '  return debugFlag' \
  '}' \
  'fun bracelessStandalone(): Int {' \
  '  for (debugProbe in 1..2) return@bracelessStandalone debugProbe' \
  '  ::debugProbe' \
  '  for (debugProbe in 1..2) break' \
  '  ::debugProbe' \
  '  for (debugProbe in 1..2) continue' \
  '  ::debugProbe' \
  '  for (debugProbe in 1..2) break' \
  '  -debugProbe' \
  '  return 0' \
  '}' \
  'fun localBoundCheck(): Any {' \
  '  val before = LocalBound<Nothing>()' \
  '  class LocalBound<T : LocalBound<T>>(val block: () -> Any = { LocalBound<Nothing>() }) {' \
  '    fun self() = LocalBound<Nothing>()' \
  '  }' \
  '  val after: LocalBound<*>? = null' \
  '  return after ?: LocalBound<Nothing>()' \
  '}'
MAIN_B3B8="app/src/main/java/com/saschl/cameragps/prod/Main.kt"
guard "$R" --strict
WORK_RC=$RC
commit "$R" "fixture b3b8"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$R" "$GUARD" --git-ref HEAD --strict >"$TMP/ref_out" 2>"$TMP/ref_err" || REF_RC=$?
check "B3-B8 fracAndUnary .5 + debugFlag 命中第 15 行" out_has "R7 $MAIN_B3B8:15 → $DBGP.debugFlag"
check "B3-B8 unaryPlusInit 1 + +debugFlag 命中第 18 行" out_has "R7 $MAIN_B3B8:18 → $DBGP.debugFlag"
check "B3-B8 HostFrac.m 命中第 23 行（frac/unary 未误报）" out_has "R7 $MAIN_B3B8:23 → $DBGP.debugFlag"
check "B3-B8 annTrailingInit @Mark { debugFlag } 命中第 26 行" out_has "R7 $MAIN_B3B8:26 → $DBGP.debugFlag"
check "B3-B8 NonPropCompare.useBoth 同时命中 debugFlag 与 debugProbe 第 42 行" \
  bash -c 'grep -qF "R7 $2:42 → $3.debugFlag" "$1" && grep -qF "R7 $2:42 → $3.debugProbe" "$1"' _ "$TMP/out" "$MAIN_B3B8" "$DBGP"
check "B3-B8 typedAnnDebug 的注解后类型 RuntimeOverrides? 命中第 45 行" out_has "R7 $MAIN_B3B8:45 → $DBGP.RuntimeOverrides"
check "B3-B8 typealias 直接右值 AliasDirect 命中第 46 行" out_has "R7 $MAIN_B3B8:46 → $DBGP.RuntimeOverrides"
check "B3-B8 typealias 泛型右值 AliasGeneric 命中第 47 行" out_has "R7 $MAIN_B3B8:47 → $DBGP.RuntimeOverrides"
check "B3-B8 prodListOf<RuntimeOverrides>() 命中第 49 行" out_has "R7 $MAIN_B3B8:49 → $DBGP.RuntimeOverrides"
check "B3-B8 jumpReturnInExpr 命中 return@jumpReturnInExpr debugFlag 第 52 行" out_has "R7 $MAIN_B3B8:52 → $DBGP.debugFlag"
check "B3-B8 无花括号 for return@bracelessStandalone 后独立 ::debugProbe 命中第 57 行" out_has "R7 $MAIN_B3B8:57 → $DBGP.debugProbe"
check "B3-B8 无花括号 for break 后独立 ::debugProbe 命中第 59 行" out_has "R7 $MAIN_B3B8:59 → $DBGP.debugProbe"
check "B3-B8 无花括号 for continue 后独立 ::debugProbe 命中第 61 行" out_has "R7 $MAIN_B3B8:61 → $DBGP.debugProbe"
check "B3-B8 无花括号 for break 后 -debugProbe 命中第 63 行" out_has "R7 $MAIN_B3B8:63 → $DBGP.debugProbe"
check "B3-B8 localBoundCheck 声明前 before 命中第 67 行" out_has "R7 $MAIN_B3B8:67 → $DBGP.LocalBound"
check "B3-B8 放行：HostFrac 初始化 / defaultAnnGeneric / CompareCtor / @Tag(debugAnnArg) / return 尾 / LocalBound 泛型上界及后续零误报" \
  bash -c '! grep -qE "Main\.kt:(21|22|30|31|39|44|53|56|58|60|62|68|69|71|72) " "$1"' _ "$TMP/out"
check "B3-B8 注解实参 @Tag(debugAnnArg) 在第 45 行自身不误报 debugAnnArg" out_lacks "R7 $MAIN_B3B8:45 → $DBGP.debugAnnArg"
cat > "$TMP/b3b8_expected" <<EOF
R7 $MAIN_B3B8:2 → $DBGP.*
R7 $MAIN_B3B8:15 → $DBGP.debugFlag
R7 $MAIN_B3B8:18 → $DBGP.debugFlag
R7 $MAIN_B3B8:23 → $DBGP.debugFlag
R7 $MAIN_B3B8:26 → $DBGP.debugFlag
R7 $MAIN_B3B8:42 → $DBGP.debugFlag
R7 $MAIN_B3B8:42 → $DBGP.debugProbe
R7 $MAIN_B3B8:45 → $DBGP.RuntimeOverrides
R7 $MAIN_B3B8:46 → $DBGP.RuntimeOverrides
R7 $MAIN_B3B8:47 → $DBGP.RuntimeOverrides
R7 $MAIN_B3B8:49 → $DBGP.RuntimeOverrides
R7 $MAIN_B3B8:52 → $DBGP.debugFlag
R7 $MAIN_B3B8:57 → $DBGP.debugProbe
R7 $MAIN_B3B8:59 → $DBGP.debugProbe
R7 $MAIN_B3B8:61 → $DBGP.debugProbe
R7 $MAIN_B3B8:63 → $DBGP.debugProbe
R7 $MAIN_B3B8:67 → $DBGP.LocalBound
EOF
check "B3-B8 完整 R7 诊断清单与工作区/提交双入口均退出 1 且精确一致（17 条）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b3b8_expected" "$TMP/out" "$TMP/ref_out"

check "变异 65 改动了守卫（skip_expression_term 去掉前导点小数分支）" \
  mutate "$TMP/mut65" 's/elif token == "\." and index + 1 < total and tokens\[index + 1\]\[0\]\[0\]\.isdigit():/elif False:/'
BIN="$TMP/mut65/architecture_guard.sh" guard "$R"
BIN=
check "变异 65 被发现：.5 + debugFlag 漏报第 15 行且 HostFrac.frac 误报第 21 行" \
  bash -c '! grep -qF "Main.kt:15 " "$1" && grep -qF "Main.kt:21 " "$1"' _ "$TMP/out"

check "变异 66 改动了守卫（skip_expression_term 去掉一元 +）" \
  mutate "$TMP/mut66" 's/elif token in ("+", "-", "!"):/elif token in ("-", "!"):/'
BIN="$TMP/mut66/architecture_guard.sh" guard "$R"
BIN=
check "变异 66 被发现：1 + +debugFlag 漏报第 18 行且 HostFrac.unary 误报第 22 行" \
  bash -c '! grep -qF "Main.kt:18 " "$1" && grep -qF "Main.kt:22 " "$1"' _ "$TMP/out"

check "变异 67 改动了守卫（declare_parameters 无条件把 < 计作角括号深度）" \
  mutate "$TMP/mut67" 's/if paren == 0 and bracket == 0 and brace == 0 and not in_default and after_colon:/if True:/'
BIN="$TMP/mut67/architecture_guard.sh" guard "$R"
BIN=
check "变异 67 被发现：CompareCtor 比较默认值 1 < 2 吞掉第二个构造属性，useBoth 误报第 39 行" \
  out_has "R7 $MAIN_B3B8:39 → $DBGP.debugProbe"

check "变异 68 改动了守卫（去掉表达式泛型与 typealias 类型区间及注解参数暂停）" \
  mutate "$TMP/mut68" \
  's/was_in_type_zone = index < type_zone_end/was_in_type_zone = False/' \
  's/type_zone_end = max(type_zone_end, end_gt)/type_zone_end = type_zone_end/' \
  's/type_zone_end = max(type_zone_end, typealias_eq_end\.pop(index))/type_zone_end = type_zone_end/'
BIN="$TMP/mut68/architecture_guard.sh" guard "$R"
BIN=
check "变异 68 被发现：@Tag(debugAnnArg) 误报第 44 行且 prodListOf<RuntimeOverrides>() 与 typealias AliasGeneric 漏报第 47/49 行" \
  bash -c 'grep -qF "Main.kt:44 " "$1" && ! grep -qF "Main.kt:47 " "$1" && ! grep -qF "Main.kt:49 " "$1"' _ "$TMP/out"

check "变异 69 改动了守卫（skip_expression_term 去掉 jump 表达式与跨行 :: 约束）" \
  mutate "$TMP/mut69" \
  's/elif token in ("return", "throw"):/elif False:/' \
  's/and (not same_line_callable or tokens\[index\]\[2\] == tokens\[index - 1\]\[2\])):/):/'
BIN="$TMP/mut69/architecture_guard.sh" guard "$R"
BIN=
check "变异 69 被发现：return@jumpReturnInExpr debugFlag 漏报第 52 行且 return@bracelessStandalone 后 ::debugProbe 漏报第 57 行" \
  bash -c '! grep -qF "Main.kt:52 " "$1" && ! grep -qF "Main.kt:57 " "$1"' _ "$TMP/out"

check "变异 70 改动了守卫（局部变量/类头前缘回退 ctor_pos 且去掉声明后局部类型登记）" \
  mutate "$TMP/mut70" \
  's/expr_param_start\.setdefault(cur, \[\])/expr_param_start.setdefault(ctor_pos, [])/' \
  's/deferred_local_types_at\.setdefault(min(header_end, total - 1), set())\.add(local_t)/pass/'
BIN="$TMP/mut70/architecture_guard.sh" guard "$R"
BIN=
check "变异 70 被发现：LocalBound 泛型上界与声明后类型标注分别误报第 68/71 行" \
  bash -c 'grep -qF "Main.kt:68 " "$1" && grep -qF "Main.kt:71 " "$1"' _ "$TMP/out"

check "变异 71 改动了守卫（find_type_args_end 不再识别泛型后紧跟 @Mark 注解的尾随 lambda）" \
  mutate "$TMP/mut71" 's/if tokens\[probe\]\[0\] == "@":/if False:/'
BIN="$TMP/mut71/architecture_guard.sh" guard "$R"
BIN=
check "变异 71 被发现：identity2<Int, String> @Mark { debugFlag } 漏报第 26 行且 defaultAnnGeneric.value 误报第 30 行" \
  bash -c '! grep -qF "Main.kt:26 " "$1" && grep -qF "Main.kt:30 " "$1"' _ "$TMP/out"

R=$(new_repo b3b9-r7-edges)
register "$R"
kt "$R" "$DBG" "$DBGP" \
  'val debugFlag = 99' \
  'val debugProbe = 1' \
  'val debugError = 7' \
  'val localProdFlag = 99' \
  'class RuntimeOverrides' \
  'class DebugFnType9' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class DebugMark9'
kt "$R" "app/src/main/java/com/saschl/cameragps/prod/More.kt" "com.saschl.cameragps.prod" \
  "import $DBGP.*" \
  '@Target(AnnotationTarget.TYPE, AnnotationTarget.VALUE_PARAMETER)' \
  'annotation class BoolTag9(val ok: Boolean)' \
  '@Target(AnnotationTarget.TYPE)' \
  'annotation class Tag9(val value: Int)' \
  '@Target(AnnotationTarget.TYPE)' \
  'annotation class Truth9(val ok: Boolean)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  'annotation class Mark9' \
  'fun <A, B> id9(block: () -> A): A = block()' \
  'fun <T> prodListOf9(): List<T> = kotlin.collections.emptyList()' \
  'private const val localProdFlag = 2' \
  'private val RuntimeOverrides = 1' \
  'fun genericNewlineLambdas(): Int {' \
  '  val debugFlag = id9<Int, Int>' \
  '    @Mark9 { debugFlag }' \
  '  val debugProbe = id9<Int, Int>' \
  '    lbl@{ debugProbe }' \
  '  return debugFlag + debugProbe' \
  '}' \
  'fun newlineStandaloneLambdas(): Int {' \
  '  val value9 = 1' \
  '  val debugFlag = value9' \
  '  @Mark9 { debugFlag }' \
  '  val debugProbe = (1)' \
  '  lbl@{ debugProbe }' \
  '  return debugFlag + debugProbe' \
  '}' \
  'operator fun Int.invoke(block: () -> Int): Int = block()' \
  'operator fun Double.invoke(block: () -> Int): Int = block()' \
  'fun takesLambda9(block: () -> Int): Int = block()' \
  'operator fun kotlin.reflect.KFunction1<() -> Int, Int>.invoke(block: () -> Int): Int = block()' \
  'interface Inv9 { operator fun invoke(block: () -> Int): Int }' \
  'fun litInvoke(): Int {' \
  '  val debugFlag = 1 { debugFlag }' \
  '  return debugFlag' \
  '}' \
  'fun fracInvoke(): Int {' \
  '  val debugFlag = .5 { debugFlag }' \
  '  return debugFlag' \
  '}' \
  'fun refInvoke(): Int {' \
  '  val debugFlag = ::takesLambda9 { debugFlag }' \
  '  return debugFlag' \
  '}' \
  'fun objInvoke(): Int {' \
  '  val debugFlag = object : Inv9 { override fun invoke(block: () -> Int) = block() } { debugFlag }' \
  '  return debugFlag' \
  '}' \
  'fun maybe9(): Int? = 1' \
  'fun notNullAfterCall(): Int {' \
  '  val debugFlag = maybe9()!!' \
  '  @Mark9 { debugFlag }' \
  '  val debugProbe = maybe9()!!' \
  '  lbl@{ debugProbe }' \
  '  val debugError = maybe9()!! @Mark9 { debugError }' \
  '  return debugFlag + debugProbe + debugError' \
  '}' \
  'fun debugInitAnn(): Int {' \
  '  val a = debugFlag' \
  '  @Mark9 { a }' \
  '  val b = debugFlag @Mark9 { 1 }' \
  '  return a + b' \
  '}' \
  'fun plainCall9(x: Int = 0, block: () -> Int): Int = x + block()' \
  'fun newlinePlainCall(): Int {' \
  '  val debugFlag = plainCall9()' \
  '    { debugFlag }' \
  '  return debugFlag' \
  '}' \
  'class InvRecv9 { fun use(block: () -> Int) = block() }' \
  'fun boundRefCall(r: InvRecv9): Int {' \
  '  val debugFlag = r::use { debugFlag }' \
  '  return debugFlag' \
  '}' \
  'class NestedAnnProp(' \
  '  val items: List<@BoolTag9(1 < 2) String>,' \
  '  @param:BoolTag9(1 < 2) private val debugAnnArg: Int,' \
  '  private val debugError: Int' \
  ') {' \
  '  fun useBoth() = debugAnnArg + debugError' \
  '}' \
  'class FunParamAngle9(' \
  '  tagged: (List<@BoolTag9(1 < 2) String>) -> Unit,' \
  '  debugProbe: Int,' \
  '  x: Int = debugProbe' \
  ') {' \
  '  val y = debugProbe' \
  '}' \
  'fun lambdaParamAngle9(): (List<String>, Int) -> Int =' \
  '  { items: List<@BoolTag9(1 < 2) String>, debugProbe -> 0 + debugProbe }' \
  'fun lambdaDirectBody(): (List<String>, Int) -> Int =' \
  '  { items: List<@BoolTag9(true) String>, debugProbe: Int -> debugProbe }' \
  'fun lambdaFnTypeRet() = { fn: (Int) ->' \
  '  DebugFnType9,' \
  '  debugError: Int ->' \
  '  fn(debugError).let { DebugFnType9() }' \
  '}' \
  'fun lambdaFnNestedRet() = { fn: (Int) ->' \
  '  (DebugFnType9) -> Int ->' \
  '  fn(1)(DebugFnType9())' \
  '}' \
  'fun lambdaCommaFnType() = { fn: (Int,' \
  '  DebugFnType9) -> Int ->' \
  '  fn(1, DebugFnType9())' \
  '}' \
  'fun genericAnnDefault(' \
  '  debugProbe: Int,' \
  '  value: Int = id9<@BoolTag9(2 > 1) Int, String> @Mark9 { debugProbe },' \
  '  valueNl: Int = id9<@BoolTag9(2 > 1) Int, String>' \
  '    @Mark9 { debugProbe },' \
  '  next: Int = debugProbe' \
  ') = value + valueNl + next' \
  'class TypeZoneAngle {' \
  '  val tagged: List<@BoolTag9(1 < 2) RuntimeOverrides> = kotlin.collections.emptyList()' \
  '  val safe = prodListOf9<Int>()' \
  '  val readProd = localProdFlag' \
  '}' \
  'val groupedAnn: @[Tag9(localProdFlag) Truth9(localProdFlag > 0)] RuntimeOverrides? = null' \
  'typealias Wrapped9<RuntimeOverrides> = List<RuntimeOverrides>' \
  'typealias ReceiverFn9 = String.(RuntimeOverrides) -> RuntimeOverrides' \
  'class Outer9<A> { inner class Inner9<B> }' \
  'typealias NestedGeneric9 = Outer9<String>.Inner9<RuntimeOverrides>' \
  'class Box9 { operator fun get(k: Any) = 1 }' \
  'open class Recv9 { fun debugProbe() = 1 }' \
  'fun bracketCallable(lookup: Box9, receiver: Recv9) = lookup[receiver' \
  '  ::debugProbe]' \
  'fun throwMultiline(flag: Boolean): Int {' \
  '  val debugError = if (flag) throw' \
  '    IllegalStateException(debugError.toString()) else 1' \
  '  return debugError' \
  '}' \
  'fun throwLoop(errors: List<Throwable>): Int {' \
  '  for (debugError in errors) throw' \
  '    debugError' \
  '  return 0' \
  '}' \
  'fun castFnParam(x: Any): Int {' \
  '  val f = x as (debugProbe: Int) -> Int' \
  '  return debugProbe + if (f(0) > 0) 0 else 0' \
  '}' \
  'fun typedDestructuringClear() = { (debugFlag, extra): Pair<Int, Int> ->' \
  '  1 + debugFlag + extra' \
  '}' \
  'fun typedDestructuringDebugType() = { (debugFlag, extra): Pair<RuntimeOverrides, Int> ->' \
  '  kotlin.collections.listOf(debugFlag, extra).size' \
  '}' \
  'fun forValueThenSeparateAnn(): Int {' \
  '  for (debugFlag in 1..2) debugFlag' \
  '  @Mark9 { debugFlag }' \
  '  for (debugFlag in 1..2) debugFlag' \
  '  lbl@{ debugFlag }' \
  '  for (debugFlag in 1..2) debugFlag @Mark9 { 1 }' \
  '  for (debugFlag in 1..2) body@{ debugFlag }' \
  '  return 0' \
  '}' \
  'fun jumpBreakContinueAnn(flag: Boolean): Int {' \
  '  for (i in 1..2) break' \
  '  @DebugMark9 { 1 }' \
  '  for (i in 1..2) continue' \
  '  @DebugMark9 { 1 }' \
  '  DebugMark9@ for (i in 1..2) {' \
  '    if (flag) break@DebugMark9' \
  '    continue@DebugMark9' \
  '  }' \
  '  return 0' \
  '}' \
  'fun jumpReturnSeparateAnn() {' \
  '  for (i in 1..2) return' \
  '  @DebugMark9 { 1 }' \
  '}' \
  'fun jumpReturnLabel() {' \
  '  run DebugMark9@{ return@DebugMark9 }' \
  '}'
MORE_B3B9="app/src/main/java/com/saschl/cameragps/prod/More.kt"
kt "$R" "app/src/debug/java/com/saschl/cameragps/debug/DebugAnnArg.kt" "$DBGP" 'val debugAnnArg = 99'
guard "$R" --strict
WORK_RC=$RC
commit "$R" "fixture b3b9"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$R" "$GUARD" --git-ref HEAD --strict >"$TMP/ref_out" 2>"$TMP/ref_err" || REF_RC=$?
cat > "$TMP/b3b9_expected" <<EOF
R7 $MORE_B3B9:2 → $DBGP.*
R7 $MORE_B3B9:18 → $DBGP.debugFlag
R7 $MORE_B3B9:20 → $DBGP.debugProbe
R7 $MORE_B3B9:37 → $DBGP.debugFlag
R7 $MORE_B3B9:41 → $DBGP.debugFlag
R7 $MORE_B3B9:45 → $DBGP.debugFlag
R7 $MORE_B3B9:49 → $DBGP.debugFlag
R7 $MORE_B3B9:58 → $DBGP.debugError
R7 $MORE_B3B9:62 → $DBGP.debugFlag
R7 $MORE_B3B9:64 → $DBGP.debugFlag
R7 $MORE_B3B9:70 → $DBGP.debugFlag
R7 $MORE_B3B9:75 → $DBGP.debugFlag
R7 $MORE_B3B9:97 → $DBGP.DebugFnType9
R7 $MORE_B3B9:99 → $DBGP.DebugFnType9
R7 $MORE_B3B9:102 → $DBGP.DebugFnType9
R7 $MORE_B3B9:103 → $DBGP.DebugFnType9
R7 $MORE_B3B9:106 → $DBGP.DebugFnType9
R7 $MORE_B3B9:107 → $DBGP.DebugFnType9
R7 $MORE_B3B9:117 → $DBGP.RuntimeOverrides
R7 $MORE_B3B9:121 → $DBGP.RuntimeOverrides
R7 $MORE_B3B9:123 → $DBGP.RuntimeOverrides
R7 $MORE_B3B9:123 → $DBGP.RuntimeOverrides
R7 $MORE_B3B9:125 → $DBGP.RuntimeOverrides
R7 $MORE_B3B9:132 → $DBGP.debugError
R7 $MORE_B3B9:142 → $DBGP.debugProbe
R7 $MORE_B3B9:147 → $DBGP.RuntimeOverrides
R7 $MORE_B3B9:152 → $DBGP.debugFlag
R7 $MORE_B3B9:154 → $DBGP.debugFlag
R7 $MORE_B3B9:161 → $DBGP.DebugMark9
R7 $MORE_B3B9:163 → $DBGP.DebugMark9
R7 $MORE_B3B9:172 → $DBGP.DebugMark9
EOF
check "B3-B9 完整 R7 诊断清单与工作区/提交双入口均退出 1 且精确一致（31 条）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b3b9_expected" "$TMP/out" "$TMP/ref_out"

check "变异 72 改动了守卫（skip_expression_term 允许跨换行 @Mark / label@ 尾随 lambda 吞掉独立语句，或把跨行 @Mark 错当标签）" \
  mutate "$TMP/mut72" \
  's/and (trailing_lambda_newline_ok or (index > 0 and tokens\[index\]\[2\] == tokens\[index - 1\]\[2\])):/:/' \
  's/and _is_tight_at(tokens, index + 1)):  # 标签/and True):  # 标签/'
BIN="$TMP/mut72/architecture_guard.sh" guard "$R"
BIN=
check "变异 72 被发现：newlineStandaloneLambdas 跨行 @Mark9 / lbl@ 误报第 26/28 行" \
  bash -c 'grep -qF "More.kt:26 " "$1" && grep -qF "More.kt:28 " "$1"' _ "$TMP/out"

check "变异 73 改动了守卫（declare_parameters 不跳过 @param 注解且泛型角括号未排除注解内比较）" \
  mutate "$TMP/mut73" \
  '/^def declare_parameters/,/^def /s/if depth_zero and not in_default and tok == "@":/if False:/' \
  '/^def declare_parameters/,/^def /s/if paren == 0 and bracket == 0 and brace == 0 and not in_default and after_colon:/if not in_default and after_colon:/'
BIN="$TMP/mut73/architecture_guard.sh" guard "$R"
BIN=
check "变异 73 被发现：NestedAnnProp.useBoth 误报 debugAnnArg 与 debugError 第 83 行" \
  bash -c 'grep -qF "More.kt:83 → $2.debugAnnArg" "$1" && grep -qF "More.kt:83 → $2.debugError" "$1"' _ "$TMP/out" "$DBGP"

check "变异 74 改动了守卫（find_type_args_end 计入注解圆括号里的 > 且 skip_balanced 计入注解内 <）" \
  mutate "$TMP/mut74" \
  's/if tok == "<" and paren == 0 and bracket == 0 and brace == 0:/if tok == "<":/' \
  's/elif tok == ">" and paren == 0 and bracket == 0 and brace == 0:/elif tok == ">":/' \
  's/if opening == "<" and token in nested_pairs:/if False:/'
BIN="$TMP/mut74/architecture_guard.sh" guard "$R"
BIN=
check "变异 74 被发现：genericAnnDefault 误报第 114 行且 TypeZoneAngle.readProd 误报第 119 行" \
  bash -c 'grep -qF "More.kt:114 " "$1" && grep -qF "More.kt:119 " "$1"' _ "$TMP/out"

check "变异 75 改动了守卫（bare_references 去掉成组 @[...] 注解参数暂停与 typealias 泛型/点分扩展作用域）" \
  mutate "$TMP/mut75" \
  's/if pos < total and tokens\[pos\]\[0\] == "\[":/if False:/' \
  's/if index + 1 < total and tokens\[index\]\[0\] == "\." and tokens\[index + 1\]\[0\] == "(":/if False:/' \
  's/if type_params:/if False:/'
BIN="$TMP/mut75/architecture_guard.sh" guard "$R"
BIN=
check "变异 75 被发现：groupedAnn 额外误报两处 localProdFlag 第 121 行、Wrapped9 误报第 122 行且 ReceiverFn9 漏报第 123 行" \
  bash -c '[ "$(grep -cF "More.kt:121 → $2.localProdFlag" "$1")" -eq 2 ] && grep -qF "More.kt:122 " "$1" && ! grep -qF "More.kt:123 " "$1"' _ "$TMP/out" "$DBGP"

check "变异 76 改动了守卫（delim_stack 不追踪方括号）" \
  mutate "$TMP/mut76" 's/elif tok == "\[":/elif False:/'
BIN="$TMP/mut76/architecture_guard.sh" guard "$R"
BIN=
check "变异 76 被发现：bracketCallable 方括号内跨行 receiver\n::debugProbe 误报第 129 行" \
  out_has "R7 $MORE_B3B9:129 → $DBGP.debugProbe"

check "变异 77 改动了守卫（_skip_jump_expression 对 throw 也限制同逻辑行）" \
  mutate "$TMP/mut77" 's/same_line_ok = tok == "throw" or (index < total and tokens\[index\]\[2\] == jump_line)/same_line_ok = index < total and tokens[index][2] == jump_line/'
BIN="$TMP/mut77/architecture_guard.sh" guard "$R"
BIN=
check "变异 77 被发现：throwMultiline 漏报第 132 行且 throwLoop 循环变量误报第 137 行" \
  bash -c '! grep -qF "More.kt:132 " "$1" && grep -qF "More.kt:137 " "$1"' _ "$TMP/out"

check "变异 78 改动了守卫（裸标识符后跨行 @Mark 仍被当成 label@ 前缀）" \
  mutate "$TMP/mut78" 's/and _is_tight_at(tokens, index + 1)):  # 标签/and True):  # 标签/'
BIN="$TMP/mut78/architecture_guard.sh" guard "$R"
BIN=
check "变异 78 被发现：val debugFlag = value9 后跨行 @Mark9 误报第 26 行" \
  out_has "More.kt:26 "

check "变异 79 改动了守卫（find_type_args_end 拒绝跨行泛型尾随 lambda）" \
  mutate "$TMP/mut79" 's/probe = _skip_trailing_lambda_prefix(tokens, cursor + 1)/if tokens[cursor + 1][2] != tokens[cursor][2]: return None\n                probe = _skip_trailing_lambda_prefix(tokens, cursor + 1)/'
BIN="$TMP/mut79/architecture_guard.sh" guard "$R"
BIN=
check "变异 79 被发现：genericNewlineLambdas 漏报第 18/20 行且 genericAnnDefault 跨行默认值误报第 113 行" \
  bash -c '! grep -qF "More.kt:18 " "$1" && ! grep -qF "More.kt:20 " "$1" && grep -qF "More.kt:113 → $2.debugProbe" "$1"' _ "$TMP/out" "$DBGP"

check "变异 80 改动了守卫（skip_expression_term 漏掉 :: / .5 / 整数 / object 的 callable_head）" \
  mutate "$TMP/mut80" \
  '/^def skip_expression_term/,/^    while index < total:/s/callable_head = True/callable_head = False/'
BIN="$TMP/mut80/architecture_guard.sh" guard "$R"
BIN=
check "变异 80 被发现：1 / .5 / ::takesLambda9 / object 尾随 lambda 漏报第 37/41/45/49 行" \
  bash -c 'for ln in 37 41 45 49; do ! grep -qF "More.kt:$ln " "$1" || exit 1; done' _ "$TMP/out"

check "变异 81 改动了守卫（仅 _extract_param_specs 去掉嵌套比较排除）" \
  mutate "$TMP/mut81" \
  '/^def _extract_param_specs/,/^def /s/if paren == 0 and bracket == 0 and brace == 0 and not in_default and after_colon:/if not in_default and after_colon:/'
BIN="$TMP/mut81/architecture_guard.sh" guard "$R"
BIN=
check "变异 81 被发现：FunParamAngle9 默认值与成员初始化式误报第 88/90 行" \
  bash -c 'grep -qF "More.kt:88 " "$1" && grep -qF "More.kt:90 " "$1"' _ "$TMP/out"

check "变异 82 改动了守卫（extract_lambda_param_entries 在注解实参里的 < 增加泛型深度）" \
  mutate "$TMP/mut82" \
  '/^def extract_lambda_param_entries/,/^def /s/if tok == "@":/if angle == 0 and bracket == 0 and tok == "@":/' \
  '/^def extract_lambda_param_entries/,/^def /s/elif tok == "<" and after_colon and bracket == 0 and brace_depth == 0:/elif tok == "<" and after_colon:/'
BIN="$TMP/mut82/architecture_guard.sh" guard "$R"
BIN=
check "变异 82 被发现：lambdaParamAngle9 参数声明与体误报第 93 行" \
  bash -c '[ "$(grep -cF "More.kt:93 → $2.debugProbe" "$1")" -eq 2 ]' _ "$TMP/out" "$DBGP"

check "变异 83 改动了守卫（后缀 ?! 后未清除跨行尾随 lambda 许可）" \
  mutate "$TMP/mut83" \
  '/elif token in ("?", "!"):/,/elif token in /s/trailing_lambda_newline_ok = False/pass/'
BIN="$TMP/mut83/architecture_guard.sh" guard "$R"
BIN=
check "变异 83 被发现：notNullAfterCall 跨行 @Mark9 / lbl@ 误报第 55/57 行" \
  bash -c 'grep -qF "More.kt:55 " "$1" && grep -qF "More.kt:57 " "$1"' _ "$TMP/out"

check "变异 84 改动了守卫（bare_references 不区分紧贴标签@与值后注解@）" \
  mutate "$TMP/mut84" \
  's/if member or (after == "@" and (index + 1) in label_at_indices):/if member or after == "@":/'
BIN="$TMP/mut84/architecture_guard.sh" guard "$R"
BIN=
check "变异 84 被发现：debugInitAnn 漏报第 62/64 行 debugFlag" \
  bash -c '! grep -qF "More.kt:62 " "$1" && ! grep -qF "More.kt:64 " "$1"' _ "$TMP/out"

check "变异 85 改动了守卫（arrow_kind 未核对 lambda_arrow_index）" \
  mutate "$TMP/mut85" \
  's/return "lambda" if lambda_arrow_index(tokens, cursor) == index else "type"/return "lambda"/'
BIN="$TMP/mut85/architecture_guard.sh" guard "$R"
BIN=
check "变异 85 被发现：castFnParam 函数体内 as (debugProbe: Int) -> Int 箭头吞掉后续 debugProbe 第 142 行" \
  bash -c '! grep -qF "More.kt:142 " "$1"' _ "$TMP/out"

check "变异 86 改动了守卫（skip_type 在非圆括号之后也吃掉 ->）" \
  mutate "$TMP/mut86" \
  '/^def skip_type/,/^def /s/if was_parens and index < total and tokens\[index\]\[0\] == "->":/if index < total and tokens[index][0] == "->":/'
BIN="$TMP/mut86/architecture_guard.sh" guard "$R"
BIN=
check "变异 86 被发现：lambdaDirectBody 误报第 95 行 debugProbe" \
  out_has "R7 $MORE_B3B9:95 → $DBGP.debugProbe"

check "变异 87 改动了守卫（extract_lambda_param_entries 在 paren==0 的内层圆括号复位类型域）" \
  mutate "$TMP/mut87" \
  '/^def extract_lambda_param_entries/,/^def /s/if paren < colon_paren:/if paren < colon_paren or paren == 0:/'
BIN="$TMP/mut87/architecture_guard.sh" guard "$R"
BIN=
check "变异 87 被发现：lambdaFnTypeRet 漏报第 97/99 行 DebugFnType9" \
  bash -c '! grep -qF "More.kt:97 " "$1" && ! grep -qF "More.kt:99 " "$1"' _ "$TMP/out"

check "变异 88 改动了守卫（lambda 参数类型域里的逗号不检查圆括号深度）" \
  mutate "$TMP/mut88" \
  '/^def extract_lambda_param_entries/,/^def /s/(not after_colon or paren <= colon_paren) and tok == ",":/tok == ",":/'
BIN="$TMP/mut88/architecture_guard.sh" guard "$R"
BIN=
check "变异 88 被发现：lambdaCommaFnType 漏报第 106/107 行 DebugFnType9" \
  bash -c '! grep -qF "More.kt:106 " "$1" && ! grep -qF "More.kt:107 " "$1"' _ "$TMP/out"

check "变异 89 改动了守卫（关闭 () 后的跨行尾随 lambda 许可）" \
  mutate "$TMP/mut89" \
  's/trailing_lambda_newline_ok = token == "("/trailing_lambda_newline_ok = False/'
BIN="$TMP/mut89/architecture_guard.sh" guard "$R"
BIN=
check "变异 89 被发现：newlinePlainCall 漏报第 70 行 debugFlag" \
  bash -c '! grep -qF "More.kt:70 " "$1"' _ "$TMP/out"

check "变异 90 改动了守卫（撤掉 receiver::member 后缀分支的 callable_head）" \
  mutate "$TMP/mut90" \
  '/elif (token == ":" and index + 2 < total/,/elif token in /s/callable_head = True/callable_head = False/'
BIN="$TMP/mut90/architecture_guard.sh" guard "$R"
BIN=
check "变异 90 被发现：boundRefCall 漏报第 75 行 debugFlag" \
  bash -c '! grep -qF "More.kt:75 " "$1"' _ "$TMP/out"

check "变异 91 改动了守卫（lambda_arrow_index 不允许解构右括号后接 : Type）" \
  mutate "$TMP/mut91" \
  '/^def lambda_arrow_index/,/^def /s/and can_have_colon and/and last_ident is not None and/'
BIN="$TMP/mut91/architecture_guard.sh" guard "$R"
BIN=
check "变异 91 被发现：typedDestructuringClear 误报第 144/145 行且 typedDestructuringDebugType 额外误报第 147/148 行" \
  bash -c 'grep -qF "More.kt:144 " "$1" && grep -qF "More.kt:145 " "$1" && grep -qF "More.kt:147 → $2.debugFlag" "$1" && grep -qF "More.kt:148 " "$1"' _ "$TMP/out" "$DBGP"

check "变异 92 改动了守卫（skip_statement 未用紧贴 @ 判定标签）" \
  mutate "$TMP/mut92" \
  '/^def skip_statement/,/^def /s/and _is_tight_at(tokens, index + 1)):$/):/'
BIN="$TMP/mut92/architecture_guard.sh" guard "$R"
BIN=
check "变异 92 被发现：forValueThenSeparateAnn 跨行 @Mark9 漏报第 152 行" \
  bash -c '! grep -qF "More.kt:152 " "$1"' _ "$TMP/out"

RJUMP=$(new_repo b3b13-jump-ann)
register "$RJUMP"
kt "$RJUMP" "$DBG" "$DBGP" \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class DebugMark'
JUSE="app/src/main/java/com/saschl/cameragps/debug/UseJumpMark.kt"
kt "$RJUMP" "$JUSE" "$DBGP" \
  'fun read(flag: Boolean) {' \
  '  for (i in 1..2) break' \
  '  @DebugMark { 1 }' \
  '  for (i in 1..2) continue' \
  '  @DebugMark { 1 }' \
  '  for (i in 1..2) return' \
  '  @DebugMark { 1 }' \
  '  DebugMark@ for (i in 1..2) {' \
  '    if (flag) break@DebugMark' \
  '    continue@DebugMark' \
  '  }' \
  '  run DebugMark@{ return@DebugMark }' \
  '}'
guard "$RJUMP" --strict
WORK_RC=$RC
commit "$RJUMP" "fixture jump-ann"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RJUMP" "$GUARD" --git-ref HEAD --strict >"$TMP/jref_out" 2>"$TMP/jref_err" || REF_RC=$?
cat > "$TMP/jump_expected" <<EOF
R7 $JUSE:4 → $DBGP.DebugMark
R7 $JUSE:6 → $DBGP.DebugMark
R7 $JUSE:8 → $DBGP.DebugMark
EOF
check "B3-B13 同包无星号夹具中跳转后独立 @DebugMark 准确报 3 条且真标签零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/jump_expected" "$TMP/out" "$TMP/jref_out"

check "变异 93 改动了守卫（bare_references 放开跳转关键字后 @ 的紧贴校验）" \
  mutate "$TMP/mut93" \
  's/if before == "@" and _is_tight_at(tokens, index - 1) and earlier in ("return", "break", "continue", "this", "super"):/if before == "@" and earlier in ("return", "break", "continue", "this", "super"):/'
BIN="$TMP/mut93/architecture_guard.sh" guard "$RJUMP" --strict
BIN=
check "变异 93 被发现：同包无星号夹具退出 0 且 3 条 @DebugMark 全部漏报" rc_is 0

RANN=$(new_repo b3b14-ann-callable)
register "$RANN"
kt "$RANN" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class DebugMark'
CUSE="app/src/main/java/com/saschl/cameragps/debug/UseAnnCallable.kt"
kt "$RANN" "$CUSE" "$DBGP" \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class ProdMark(val value: Int = 0)' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class ProdArgMark(val v: Int)' \
  'class Holder { fun debugProbe(): Int = 2 }' \
  'fun readReturn() {' \
  '  for (i in 1..2) return' \
  '  @ProdMark ::debugProbe' \
  '}' \
  'fun readBreak() {' \
  '  for (i in 1..2) break' \
  '  @ProdArgMark(1)::debugProbe' \
  '}' \
  'fun readContinue() {' \
  '  for (i in 1..2) continue' \
  '  @com.saschl.cameragps.debug.ProdMark ::debugProbe' \
  '}' \
  'fun stacked() {' \
  '  for (i in 1..2) return' \
  '  @ProdMark@ProdArgMark(1) ::debugProbe' \
  '  @com.saschl.cameragps.debug.ProdMark@ProdArgMark(1) ::debugProbe' \
  '  @ProdMark @ProdArgMark(1) ::debugProbe' \
  '}' \
  'fun branch(flag: Boolean) = if (flag) null else@ProdMark ::debugProbe' \
  'fun labeledReturn() = run debugProbe@{ return@debugProbe@ProdMark ::debugProbe }' \
  'fun bound(holder: Holder) {' \
  '  @ProdMark holder::debugProbe' \
  '  @ProdMark@ProdArgMark(1) holder::debugProbe' \
  '  holder::debugProbe' \
  '  @ProdMark Holder::debugProbe' \
  '  run debugProbe@{ return@debugProbe@ProdMark holder::debugProbe }' \
  '}' \
  'fun trueLabel() {' \
  '  for (i in 1..2) break' \
  '  debugProbe@ for (j in 1..2) {' \
  '    if (j == 1) break@debugProbe' \
  '    continue@debugProbe' \
  '  }' \
  '  run debugProbe@{ return@debugProbe }' \
  '}' \
  'fun debugStackedAnn() {' \
  '  for (i in 1..2) return' \
  '  @DebugMark@ProdArgMark(1) ::debugProbe' \
  '}'
guard "$RANN" --strict
WORK_RC=$RC
commit "$RANN" "fixture ann-callable"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RANN" "$GUARD" --git-ref HEAD --strict >"$TMP/cref_out" 2>"$TMP/cref_err" || REF_RC=$?
cat > "$TMP/cann_expected" <<EOF
R7 $CUSE:11 → $DBGP.debugProbe
R7 $CUSE:15 → $DBGP.debugProbe
R7 $CUSE:19 → $DBGP.debugProbe
R7 $CUSE:23 → $DBGP.debugProbe
R7 $CUSE:24 → $DBGP.debugProbe
R7 $CUSE:25 → $DBGP.debugProbe
R7 $CUSE:27 → $DBGP.debugProbe
R7 $CUSE:28 → $DBGP.debugProbe
R7 $CUSE:46 → $DBGP.DebugMark
R7 $CUSE:46 → $DBGP.debugProbe
EOF
check "B3-B14/B15 同包无星号夹具中单/多/紧贴注解 ::debugProbe 准确报 10 条且成员引用与真标签零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/cann_expected" "$TMP/out" "$TMP/cref_out"

cat > "$TMP/mut94_expected" <<EOF
R7 $CUSE:11 → $DBGP.debugProbe
R7 $CUSE:15 → $DBGP.debugProbe
R7 $CUSE:19 → $DBGP.debugProbe
R7 $CUSE:27 → $DBGP.debugProbe
R7 $CUSE:28 → $DBGP.debugProbe
R7 $CUSE:46 → $DBGP.DebugMark
EOF
check "变异 94 改动了守卫（只回退一层注解前缀，未循环回溯多重注解）" \
  mutate "$TMP/mut94" \
  's/while pos in prefix_ann_ends:/if pos in prefix_ann_ends:/'
BIN="$TMP/mut94/architecture_guard.sh" guard "$RANN" --strict
BIN=
check "变异 94 被发现：仅保留 6 条单注解命中，第 23/24/25/46 行多重注解 ::debugProbe 全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut94_expected" "$TMP/out"

cat > "$TMP/mut95_expected" <<EOF
R7 $CUSE:11 → $DBGP.debugProbe
R7 $CUSE:15 → $DBGP.debugProbe
R7 $CUSE:19 → $DBGP.debugProbe
R7 $CUSE:25 → $DBGP.debugProbe
R7 $CUSE:31 → $DBGP.debugProbe
R7 $CUSE:34 → $DBGP.debugProbe
EOF
check "变异 95 改动了守卫（else@ / @ann@ / return@lbl@ 后紧贴 @ 被错判为标签）" \
  mutate "$TMP/mut95" \
  's/and at_index not in prefix_ann_ends and at_index not in jump_label_ends//; s/ and prev_tok not in KOTLIN_HARD_KEYWORDS//'
BIN="$TMP/mut95/architecture_guard.sh" guard "$RANN" --strict
BIN=
check "变异 95 被发现：漏报第 23/24/27/28/46 行紧贴注解，并在第 31/34 行误把 holder 当作中缀调用" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut95_expected" "$TMP/out"

RGEN=$(new_repo b3b16-generic-infix-ann)
register "$RGEN"
kt "$RGEN" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class DebugMark'
GUSE="app/src/main/java/com/saschl/cameragps/debug/UseGenInfix.kt"
kt "$RGEN" "$GUSE" "$DBGP" \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class ProdGenericMark<T>' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class Ann' \
  'class Holder {' \
  '  fun debugProbe(): Int = 2' \
  '  operator fun compareTo(fn: () -> Int): Int = 0' \
  '}' \
  'open class Base {' \
  '  open fun debugProbe(): Int = 3' \
  '}' \
  'class Sub : Base() {' \
  '  inner class Inner {' \
  '    fun callLabel(): Int = super<Base>@Sub.debugProbe()' \
  '  }' \
  '}' \
  'infix fun Int.takeArg(arg: Int): Int = arg' \
  'infix fun Int.takeArgFn(fn: () -> Int): Int = fn()' \
  'fun testGenericAnn() = @com.saschl.cameragps.debug.ProdGenericMark<Int>@Ann ::debugProbe' \
  'fun testGenericAnnShort() = @ProdGenericMark<Int>@Ann ::debugProbe' \
  'fun testGreater(holder: Holder) {' \
  '  val a = holder>@Ann ::debugProbe' \
  '  val b = holder > ::debugProbe' \
  '}' \
  'fun testInfix(holder: Holder, x: Int, n: Int?): Int {' \
  '  val a = 1 takeArg@DebugMark@Ann 2' \
  '  val b = x takeArg@DebugMark@Ann 2' \
  '  val c = (n ?: 1) takeArg@DebugMark@Ann 2' \
  '  val d = n!! takeArg@DebugMark@Ann 2' \
  '  val e = run { 1 } takeArg@DebugMark@Ann 2' \
  '  val f = 1 takeArgFn@Ann ::debugProbe' \
  '  val g = 1 takeArgFn ::debugProbe' \
  '  val h = 1 takeArgFn holder::debugProbe' \
  '  val i = 1 takeArgFn @Ann holder::debugProbe' \
  '  val j = 1 takeArgFn DebugMark@{ return@DebugMark 2 }' \
  '  return a + b + c + d + e + f + g + h + i + j' \
  '}'
guard "$RGEN" --strict
WORK_RC=$RC
commit "$RGEN" "fixture gen-infix-ann"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RGEN" "$GUARD" --git-ref HEAD --strict >"$TMP/gref_out" 2>"$TMP/gref_err" || REF_RC=$?
cat > "$TMP/gen_expected" <<EOF
R7 $GUSE:22 → $DBGP.debugProbe
R7 $GUSE:23 → $DBGP.debugProbe
R7 $GUSE:25 → $DBGP.debugProbe
R7 $GUSE:26 → $DBGP.debugProbe
R7 $GUSE:29 → $DBGP.DebugMark
R7 $GUSE:30 → $DBGP.DebugMark
R7 $GUSE:31 → $DBGP.DebugMark
R7 $GUSE:32 → $DBGP.DebugMark
R7 $GUSE:33 → $DBGP.DebugMark
R7 $GUSE:34 → $DBGP.debugProbe
R7 $GUSE:35 → $DBGP.debugProbe
EOF
check "B3-B16 同包无星号夹具中泛型注解叠层、大于比较与中缀实参注解准确报 11 条且 bound/super/标签零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/gen_expected" "$TMP/out" "$TMP/gref_out"

check "变异 96 改动了守卫（classify_at 把所有 > 后紧贴 @ 都当成跳转标签）" \
  mutate "$TMP/mut96" \
  's/prev_tok in ("return", "break", "continue", "this", "super") or at_index in super_type_ends/prev_tok in ("return", "break", "continue", "this", "super", ">")/'
BIN="$TMP/mut96/architecture_guard.sh" guard "$RGEN" --strict
BIN=
grep -vE ":22 |:23 |:25 " "$TMP/gen_expected" > "$TMP/mut96_expected"
check "变异 96 被发现：第 22/23 行泛型注解叠层与第 25 行 holder>@Ann ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut96_expected" "$TMP/out"

check "变异 97 改动了守卫（把所有 > 视为 :: 接收者）" \
  mutate "$TMP/mut97" \
  's/or bound in (")", "\]") or pos in type_arg_callable_ends:/or bound in (")", "\]", ">"):/'
BIN="$TMP/mut97/architecture_guard.sh" guard "$RGEN" --strict
BIN=
grep -vE ":25 |:26 " "$TMP/gen_expected" > "$TMP/mut97_expected"
check "变异 97 被发现：第 25/26 行比较运算 > 后 ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut97_expected" "$TMP/out"

check "变异 98 改动了守卫（不认中缀实参位置的注解与 ::debugProbe）" \
  mutate "$TMP/mut98" \
  's/and not infix_arg_ann//; s/ and bound_idx not in infix_call_indices//'
BIN="$TMP/mut98/architecture_guard.sh" guard "$RGEN" --strict
BIN=
grep -vE ":29 |:30 |:31 |:32 |:33 |:34 |:35 " "$TMP/gen_expected" > "$TMP/mut98_expected"
check "变异 98 被发现：第 29–35 行中缀实参 @DebugMark 与 ::debugProbe 全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut98_expected" "$TMP/out"

RB17=$(new_repo b3b17-edges)
register "$RB17"
kt "$RB17" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1' \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class DebugMark'
B17USE="app/src/main/java/com/saschl/cameragps/debug/UseB317.kt"
kt "$RB17" "$B17USE" "$DBGP" \
  '@Target(AnnotationTarget.EXPRESSION, AnnotationTarget.TYPE)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class Ann' \
  'class GenericHolder<T> { fun debugProbe(): Int = 2 }' \
  'class PropBox { var p = 1; private set; val q = 1; get() = field }' \
  'operator fun (() -> Int).unaryPlus(): () -> Int = this' \
  'operator fun (() -> Int).unaryMinus(): () -> Int = this' \
  'operator fun Int.plus(fn: () -> Int): Int = fn()' \
  'operator fun Int.minus(fn: () -> Int): Int = fn()' \
  'infix fun Int.take(arg: Int): Int = arg' \
  'infix fun Int.takeFn(fn: () -> Int): Int = fn()' \
  'infix fun Int.get(arg: Int): Int = arg' \
  'infix fun Int.get(fn: () -> Int): Int = fn()' \
  'infix fun Int.by(arg: Int): Int = arg' \
  'infix fun Int.private(arg: Int): Int = arg' \
  'infix fun Int.private(fn: () -> Int): Int = fn()' \
  'class WrapBox { operator fun get(x: Int): Int = x }' \
  'fun testGenericReceivers(h: GenericHolder<Int>): Int {' \
  '  val f1: (GenericHolder<Int>) -> Int = GenericHolder<Int>::debugProbe' \
  '  val f2: (GenericHolder<List<Int>>) -> Int = GenericHolder<List<Int>>::debugProbe' \
  '  val f3: (GenericHolder<Int>) -> Int = @Ann GenericHolder<Int>::debugProbe' \
  '  return f1(h) + f2(GenericHolder()) + f3(h)' \
  '}' \
  'fun testParenNewline(h: GenericHolder<Int>): Int {' \
  '  val a = (1' \
  '    takeFn ::debugProbe)' \
  '  val b = (1 take 2' \
  '    takeFn ::debugProbe)' \
  '  val c = (1 take 2' \
  '    take@DebugMark@Ann 3)' \
  '  val d = (1' \
  '    takeFn h::debugProbe)' \
  '  val e = WrapBox()[1' \
  '    take@DebugMark@Ann 0]' \
  '  return a + b + c + d + e' \
  '}' \
  'fun testSoftKeywords(h: GenericHolder<Int>): Int {' \
  '  val a = 1 get ::debugProbe' \
  '  val b = 1 get@DebugMark@Ann 2' \
  '  val c = 1 by@DebugMark@Ann 2' \
  '  val d = 1 private@DebugMark@Ann 2' \
  '  val e = 1 private h::debugProbe' \
  '  return a + b + c + d + e' \
  '}' \
  'fun testPostfixIncDec(h: GenericHolder<Int>): Int {' \
  '  var i = 0' \
  '  val a = i++ takeFn ::debugProbe' \
  '  val b = i-- takeFn ::debugProbe' \
  '  val c = i++ take@DebugMark@Ann 2' \
  '  val d = i ++ takeFn ::debugProbe' \
  '  val e = 1 + +h::debugProbe' \
  '  val f = 1 - -h::debugProbe' \
  '  return a + b + c + d + e + f + PropBox().p + PropBox().q' \
  '}'
guard "$RB17" --strict
WORK_RC=$RC
commit "$RB17" "fixture b3b17-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB17" "$GUARD" --git-ref HEAD --strict >"$TMP/b17ref_out" 2>"$TMP/b17ref_err" || REF_RC=$?
cat > "$TMP/b17_expected" <<EOF
R7 $B17USE:27 → $DBGP.debugProbe
R7 $B17USE:29 → $DBGP.debugProbe
R7 $B17USE:31 → $DBGP.DebugMark
R7 $B17USE:35 → $DBGP.DebugMark
R7 $B17USE:39 → $DBGP.debugProbe
R7 $B17USE:40 → $DBGP.DebugMark
R7 $B17USE:41 → $DBGP.DebugMark
R7 $B17USE:42 → $DBGP.DebugMark
R7 $B17USE:48 → $DBGP.debugProbe
R7 $B17USE:49 → $DBGP.debugProbe
R7 $B17USE:50 → $DBGP.DebugMark
R7 $B17USE:51 → $DBGP.debugProbe
EOF
check "B3-B17 同包无星号夹具准确报 12 条且泛型接收者/成员引用/分开二元一元零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b17_expected" "$TMP/out" "$TMP/b17ref_out"

check "变异 99 改动了守卫（去掉 :: 接收者对 type_arg_callable_ends 的放行）" \
  mutate "$TMP/mut99" \
  's/ or pos in type_arg_callable_ends//'
BIN="$TMP/mut99/architecture_guard.sh" guard "$RB17" --strict
BIN=
{ echo "R7 $B17USE:20 → $DBGP.debugProbe"; echo "R7 $B17USE:21 → $DBGP.debugProbe"; echo "R7 $B17USE:22 → $DBGP.debugProbe"; cat "$TMP/b17_expected"; } > "$TMP/mut99_expected"
check "变异 99 被发现：第 20/21/22 行 GenericHolder<...>::debugProbe 误报 R7" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut99_expected" "$TMP/out"

check "变异 100 改动了守卫（中缀左操作数仅限同逻辑行，不允许圆/方括号内换行）" \
  mutate "$TMP/mut100" \
  's/and (in_paren_or_bracket or tokens\[prev_idx\]\[2\] == tokens\[index\]\[2\])/and tokens[prev_idx][2] == tokens[index][2]/'
BIN="$TMP/mut100/architecture_guard.sh" guard "$RB17" --strict
BIN=
{ grep -vE ":27 |:29 |:31 |:35 " "$TMP/b17_expected"; echo "R7 $B17USE:33 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut100_expected"
check "变异 100 被发现：括号与方括号内换行中缀第 27/29/31/35 行漏报且第 33 行误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut100_expected" "$TMP/out"

check "变异 101 改动了守卫（退回排除所有软关键字中缀）" \
  mutate "$TMP/mut101" \
  's/and index not in prefix_ann_ends):/and tok not in ("where", "by", "catch", "finally", "constructor", "init", "get", "set", "private", "protected", "internal", "public") and index not in prefix_ann_ends):/'
BIN="$TMP/mut101/architecture_guard.sh" guard "$RB17" --strict
BIN=
{ grep -vE ":39 |:40 |:41 |:42 " "$TMP/b17_expected"; echo "R7 $B17USE:43 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut101_expected"
check "变异 101 被发现：软关键字 get/by/private 中缀第 39–42 行漏报且第 43 行误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut101_expected" "$TMP/out"

check "变异 102 改动了守卫（去掉后置 ++ / -- 左操作数识别）" \
  mutate "$TMP/mut102" \
  's/prev_tok in ("+", "-") and prev_idx >= 2/False/'
BIN="$TMP/mut102/architecture_guard.sh" guard "$RB17" --strict
BIN=
grep -vE ":48 |:49 |:50 |:51 " "$TMP/b17_expected" > "$TMP/mut102_expected"
check "变异 102 被发现：后置 ++ / -- 中缀第 48–51 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut102_expected" "$TMP/out"

RB18=$(new_repo b3b18-edges)
register "$RB18"
kt "$RB18" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B18USE="app/src/main/java/com/saschl/cameragps/debug/UseB318.kt"
kt "$RB18" "$B18USE" "$DBGP" \
  '@Target(AnnotationTarget.EXPRESSION)' \
  '@Retention(AnnotationRetention.SOURCE)' \
  'annotation class Ann' \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'operator fun (() -> Int).getValue(owner: Any?, property: kotlin.reflect.KProperty<*>) = listOf(this())' \
  'infix fun Int.take(fn: () -> Int): Int = fn()' \
  'fun castThenCallable(x: Any): () -> Int {' \
  '  val y = x as List<Int>' \
  '  ::debugProbe' \
  '  return { y.size }' \
  '}' \
  'val h = Holder<Int>()' \
  'val delegatedList: List<Int> by h::debugProbe' \
  'val delegatedNull: List<Int>? by h::debugProbe' \
  'val delegatedUnbound: List<Int> by ::debugProbe' \
  'fun testMultilinePostfix(xs: IntArray): Int {' \
  '  var i = 0' \
  '  val a = (i' \
  '    ++ take ::debugProbe)' \
  '  val b = (i' \
  '    -- take ::debugProbe)' \
  '  val c = xs[i' \
  '    ++ take ::debugProbe]' \
  '  val d = (Holder<Int>' \
  '    ::debugProbe)' \
  '  return a + b + c + d(h) + delegatedList.size + (delegatedNull?.size ?: 0) + delegatedUnbound.size' \
  '}'
guard "$RB18" --strict
WORK_RC=$RC
commit "$RB18" "fixture b3b18-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB18" "$GUARD" --git-ref HEAD --strict >"$TMP/b18ref_out" 2>"$TMP/b18ref_err" || REF_RC=$?
cat > "$TMP/b18_expected" <<EOF
R7 $B18USE:10 → $DBGP.debugProbe
R7 $B18USE:16 → $DBGP.debugProbe
R7 $B18USE:20 → $DBGP.debugProbe
R7 $B18USE:22 → $DBGP.debugProbe
R7 $B18USE:24 → $DBGP.debugProbe
EOF
check "B3-B18 同包无星号夹具准确报 5 条且显式泛型委托与括号跨行泛型成员引用零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b18_expected" "$TMP/out" "$TMP/b18ref_out"

check "变异 103 改动了守卫（type_arg_callable_ends 登记不核对同逻辑行或括号）" \
  mutate "$TMP/mut103" \
  's/and (in_paren_or_bracket or tokens\[end_gt - 1\]\[2\] == tokens\[end_gt\]\[2\])//'
BIN="$TMP/mut103/architecture_guard.sh" guard "$RB18" --strict
BIN=
grep -vE ":10 " "$TMP/b18_expected" > "$TMP/mut103_expected"
check "变异 103 被发现：第 10 行 x as List<Int> 换行后 ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut103_expected" "$TMP/out"

check "变异 104 改动了守卫（去掉显式泛型/可空类型委托 by 判定）" \
  mutate "$TMP/mut104" \
  's/if index in delegation_by_indices:/if False:/'
BIN="$TMP/mut104/architecture_guard.sh" guard "$RB18" --strict
BIN=
{ grep -vE ":16 " "$TMP/b18_expected"; echo "R7 $B18USE:14 → $DBGP.debugProbe"; echo "R7 $B18USE:15 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut104_expected"
check "变异 104 被发现：第 14/15 行显式泛型与可空委托属性 h::debugProbe 误报 R7 且第 16 行 by ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut104_expected" "$TMP/out"

check "变异 105 改动了守卫（后置 ++ / -- 左操作数不允许圆/方括号内换行）" \
  mutate "$TMP/mut105" \
  's/and (in_paren_or_bracket or tokens\[prev_idx - 2\]\[2\] == tokens\[prev_idx - 1\]\[2\])/and tokens[prev_idx - 2][2] == tokens[prev_idx - 1][2]/'
BIN="$TMP/mut105/architecture_guard.sh" guard "$RB18" --strict
BIN=
grep -vE ":20 |:22 |:24 " "$TMP/b18_expected" > "$TMP/mut105_expected"
check "变异 105 被发现：圆/方括号内跨行后置 ++ / -- 第 20/22/24 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut105_expected" "$TMP/out"

RB19=$(new_repo b3b19-edges)
register "$RB19"
kt "$RB19" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B19USE="app/src/main/java/com/saschl/cameragps/debug/UseB319.kt"
kt "$RB19" "$B19USE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'open class BaseBox(val v: Int)' \
  'typealias BoxFn<T> = () -> T' \
  'operator fun (() -> Int).getValue(owner: Any?, property: kotlin.reflect.KProperty<*>) = listOf(this())' \
  'infix fun Int.take(fn: () -> Int): Int = fn()' \
  'val h = Holder<Int>()' \
  'fun cmpParamBy(by: Int): Boolean = 1 > by take ::debugProbe' \
  'val by = Holder<Int>()' \
  'fun receiverParamBy(by: Holder<Int>): () -> Int = by::debugProbe' \
  'val topDelegateByReceiver: List<Int> by by::debugProbe' \
  'val topNewlineTyped' \
  '  : List<Int>' \
  '  by h::debugProbe' \
  'val topNewlineUntyped' \
  '  by h::debugProbe' \
  'val topNewlineUnbound: List<Int>' \
  '  by ::debugProbe' \
  'class SubDeleg : BaseBox(1), BoxFn<Int> by h::debugProbe' \
  'class SubMultiline : BaseBox(1), BoxFn<Int>' \
  '  by h::debugProbe {' \
  '  val memberDeleg: List<Int>' \
  '    by h::debugProbe' \
  '  fun localDeleg(): Int {' \
  '    val locTyped: List<Int>' \
  '      by h::debugProbe' \
  '    val locUntyped' \
  '      by h::debugProbe' \
  '    val obj = object : BoxFn<Int>' \
  '      by h::debugProbe {}' \
  '    return locTyped.size + locUntyped.size + obj()' \
  '  }' \
  '}'
guard "$RB19" --strict
WORK_RC=$RC
commit "$RB19" "fixture b3b19-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB19" "$GUARD" --git-ref HEAD --strict >"$TMP/b19ref_out" 2>"$TMP/b19ref_err" || REF_RC=$?
cat > "$TMP/b19_expected" <<EOF
R7 $B19USE:8 → $DBGP.debugProbe
R7 $B19USE:18 → $DBGP.debugProbe
EOF
check "B3-B19 同包无星号夹具准确报 2 条且 > 后 by 参数、名为 by 的接收者与跨行属性/类头/对象委托零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b19_expected" "$TMP/out" "$TMP/b19ref_out"

check "变异 106 改动了守卫（把 by 放回 UNBOUND_CALLABLE_PRECEDING）" \
  mutate "$TMP/mut106" \
  's/"do", "for", "yield"/"do", "for", "by", "yield"/'
BIN="$TMP/mut106/architecture_guard.sh" guard "$RB19" --strict
BIN=
{ cat "$TMP/b19_expected"; echo "R7 $B19USE:10 → $DBGP.debugProbe"; echo "R7 $B19USE:11 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut106_expected"
check "变异 106 被发现：第 10/11 行名为 by 的成员引用与委托接收者误报 R7" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut106_expected" "$TMP/out"

check "变异 107 改动了守卫（只撤掉超类型与匿名对象委托的 delegation_by_indices 登记）" \
  mutate "$TMP/mut107" \
  's/delegation_by_indices.add(by_pos)/pass/'
BIN="$TMP/mut107/architecture_guard.sh" guard "$RB19" --strict
BIN=
{ cat "$TMP/b19_expected"; echo "R7 $B19USE:19 → $DBGP.debugProbe"; echo "R7 $B19USE:21 → $DBGP.debugProbe"; echo "R7 $B19USE:30 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut107_expected"
check "变异 107 被发现：第 19/21/30 行类头与匿名对象委托 h::debugProbe 误报 R7" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut107_expected" "$TMP/out"

check "变异 108 改动了守卫（只撤掉 val/var 属性与局部变量委托的 delegation_by_indices 登记）" \
  mutate "$TMP/mut108" \
  's/delegation_by_indices.add(after_sig)/pass/'
BIN="$TMP/mut108/architecture_guard.sh" guard "$RB19" --strict
BIN=
{ grep -vE ":18 " "$TMP/b19_expected"; echo "R7 $B19USE:11 → $DBGP.debugProbe"; echo "R7 $B19USE:14 → $DBGP.debugProbe"; echo "R7 $B19USE:16 → $DBGP.debugProbe"; echo "R7 $B19USE:23 → $DBGP.debugProbe"; echo "R7 $B19USE:26 → $DBGP.debugProbe"; echo "R7 $B19USE:28 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut108_expected"
check "变异 108 被发现：第 11/14/16/23/26/28 行委托误报 R7 且第 18 行跨行 by ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut108_expected" "$TMP/out"

RB20=$(new_repo b3b20-edges)
register "$RB20"
kt "$RB20" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B20USE="app/src/main/java/com/saschl/cameragps/debug/UseB320.kt"
kt "$RB20" "$B20USE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'val h = Holder<Int>()' \
  'interface I' \
  'object O : I' \
  'typealias by = () -> Int' \
  'typealias Fn<T> = () -> T' \
  'class suspend' \
  'infix fun Int.by(x: I): I = x' \
  'infix fun Int.get(x: I): I = x' \
  'operator fun (() -> Int).getValue(owner: Any?, prop: kotlin.reflect.KProperty<*>) = this' \
  'class CSuperInfix1 : I by 1 by O, Fn<Int> by h::debugProbe' \
  'class CSuperInfix2 : I by 1 get O, Fn<Int>' \
  '  by ::debugProbe' \
  'class CSuperInfix3 : I by 1 by O, Fn<Int>' \
  '  by ::debugProbe' \
  'val <T> T.whereProp: () -> Int where T : Any' \
  '  by h::debugProbe' \
  'val <T> T.wherePropUnbound where T : Any' \
  '  by ::debugProbe' \
  'val propTypeBy: by' \
  '  by h::debugProbe' \
  'val propTypeByUnbound: by' \
  '  by ::debugProbe' \
  'class SuperTypeBy : by' \
  '  by h::debugProbe' \
  'class SuperTypeByUnbound : by' \
  '  by ::debugProbe' \
  'class SuspendMemberOwner {' \
  '  val suspend' \
  '    by h::debugProbe' \
  '}' \
  'val suspend.ext' \
  '  by h::debugProbe' \
  'fun suspendLocal(): Int {' \
  '  val suspend' \
  '    by ::debugProbe' \
  '  return suspend()' \
  '}'
guard "$RB20" --strict
WORK_RC=$RC
commit "$RB20" "fixture b3b20-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB20" "$GUARD" --git-ref HEAD --strict >"$TMP/b20ref_out" 2>"$TMP/b20ref_err" || REF_RC=$?
cat > "$TMP/b20_expected" <<EOF
R7 $B20USE:14 → $DBGP.debugProbe
R7 $B20USE:16 → $DBGP.debugProbe
R7 $B20USE:20 → $DBGP.debugProbe
R7 $B20USE:24 → $DBGP.debugProbe
R7 $B20USE:28 → $DBGP.debugProbe
R7 $B20USE:37 → $DBGP.debugProbe
EOF
check "B3-B20 同包无星号夹具准确报 6 条且类委托软关键字中缀、where/by/suspend 属性与超类型零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b20_expected" "$TMP/out" "$TMP/b20ref_out"

check "变异 109 改动了守卫（skip_delegation 不认软关键字中缀 by/get）" \
  mutate "$TMP/mut109" \
  '/^def skip_delegation/,/^def /s/not _is_non_infix_clause(tokens, index)/tok not in ("by", "get") and not _is_non_infix_clause(tokens, index)/'
BIN="$TMP/mut109/architecture_guard.sh" guard "$RB20" --strict
BIN=
{ grep -vE ":14 |:16 " "$TMP/b20_expected"; echo "R7 $B20USE:12 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut109_expected"
check "变异 109 被发现：第 12 行误报且第 14/16 行后项类委托 ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut109_expected" "$TMP/out"

check "变异 110 改动了守卫（_member_sig_tail 跳过 where 约束处理）" \
  mutate "$TMP/mut110" \
  '/^def _member_sig_tail/,/^def /s/if index < total and tokens\[index\]\[0\] == "where":/if False:/'
BIN="$TMP/mut110/architecture_guard.sh" guard "$RB20" --strict
BIN=
{ grep -vE ":20 " "$TMP/b20_expected"; echo "R7 $B20USE:18 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut110_expected"
check "变异 110 被发现：第 18 行泛型 where 属性误报且第 20 行 wherePropUnbound 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut110_expected" "$TMP/out"

check "变异 111 改动了守卫（退回类型黑名单重新包含 by）" \
  mutate "$TMP/mut111" \
  's/^NOT_A_TYPE_NAME = KOTLIN_HARD_KEYWORDS$/NOT_A_TYPE_NAME = KOTLIN_HARD_KEYWORDS | {"by"}/'
BIN="$TMP/mut111/architecture_guard.sh" guard "$RB20" --strict
BIN=
{ grep -vE ":24 |:28 " "$TMP/b20_expected"; echo "R7 $B20USE:22 → $DBGP.debugProbe"; echo "R7 $B20USE:26 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut111_expected"
check "变异 111 被发现：第 22/26 行名为 by 的类型与超类型误报且第 24/28 行 ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut111_expected" "$TMP/out"

check "变异 112 改动了守卫（declared_member 无条件跳过开头 suspend）" \
  mutate "$TMP/mut112" \
  '/^def declared_member/,/^    if index >= total:/s/while index < total and tokens\[index\]\[0\] == "@":/while index < total and (tokens[index][0] == "@" or tokens[index][0] == "suspend"):/'
BIN="$TMP/mut112/architecture_guard.sh" guard "$RB20" --strict
BIN=
{ grep -vE ":37 " "$TMP/b20_expected"; echo "R7 $B20USE:31 → $DBGP.debugProbe"; echo "R7 $B20USE:34 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut112_expected"
check "变异 112 被发现：第 31/34 行 val suspend 与 suspend.ext 误报且第 37 行 ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut112_expected" "$TMP/out"

RB20B=$(new_repo b3b20-by-sym)
register "$RB20B"
kt "$RB20B" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1' \
  'fun by(): Int = 1'
B20BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB320BySym.kt"
kt "$RB20B" "$B20BUSE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'val h = Holder<Int>()' \
  'typealias BoxFn<T> = () -> T' \
  'open class BaseBox(val v: Int)' \
  'operator fun (() -> Int).getValue(owner: Any?, p: kotlin.reflect.KProperty<*>) = listOf(this())' \
  'val outProp: List<Int>' \
  '  by h::debugProbe' \
  'class SubDeleg : BaseBox(1), BoxFn<Int>' \
  '  by h::debugProbe' \
  'val unboundProp: List<Int>' \
  '  by ::debugProbe' \
  'val real = by()'
guard "$RB20B" --strict
WORK_RC=$RC
commit "$RB20B" "fixture b3b20-by-sym"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB20B" "$GUARD" --git-ref HEAD --strict >"$TMP/b20bref_out" 2>"$TMP/b20bref_err" || REF_RC=$?
cat > "$TMP/b20b_expected" <<EOF
R7 $B20BUSE:12 → $DBGP.debugProbe
R7 $B20BUSE:13 → $DBGP.by
EOF
check "B3-B20 同名调试符号 by 时，委托关键字零误报且真实 by() 与 ::debugProbe 准确命中（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b20b_expected" "$TMP/out" "$TMP/b20bref_out"

check "变异 113 改动了守卫（裸名跳过未排除已登记的 delegation_by_indices）" \
  mutate "$TMP/mut113" \
  's/or index in delegation_by_indices //'
BIN="$TMP/mut113/architecture_guard.sh" guard "$RB20B" --strict
BIN=
{ echo "R7 $B20BUSE:8 → $DBGP.by"; echo "R7 $B20BUSE:10 → $DBGP.by"; echo "R7 $B20BUSE:12 → $DBGP.by"; cat "$TMP/b20b_expected"; } | sort -t: -k2,2n > "$TMP/mut113_expected"
check "变异 113 被发现：第 8/10/12 行委托关键字 by 全部误报调试符号 by" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut113_expected" "$TMP/out"

RB20S=$(new_repo b3b20-suspend-type)
register "$RB20S"
kt "$RB20S" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B20SUSE="app/src/main/java/com/saschl/cameragps/debug/UseB320SuspendType.kt"
kt "$RB20S" "$B20SUSE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'class Recv<T>' \
  'class HolderRecv { fun debugProbe(r: Recv<Int>): Int = 3 }' \
  'val h = Holder<Int>()' \
  'val hr = HolderRecv()' \
  '@Target(AnnotationTarget.TYPE) annotation class TypeMark' \
  'operator fun (() -> Int).getValue(owner: Any?, p: kotlin.reflect.KProperty<*>): suspend () -> Int = { this() }' \
  'operator fun ((Recv<Int>) -> Int).getValue(owner: Any?, p: kotlin.reflect.KProperty<*>): suspend Recv<Int>.() -> Int = { this@getValue(this) }' \
  'val suspend' \
  '  by h::debugProbe' \
  'val suspendFn: suspend () -> Int' \
  '  by h::debugProbe' \
  'val suspendExtFn: suspend Recv<Int>.() -> Int' \
  '  by hr::debugProbe' \
  'val suspendAnnFn: suspend @TypeMark () -> Int' \
  '  by ::debugProbe'
guard "$RB20S" --strict
WORK_RC=$RC
commit "$RB20S" "fixture b3b20-suspend-type"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB20S" "$GUARD" --git-ref HEAD --strict >"$TMP/b20sref_out" 2>"$TMP/b20sref_err" || REF_RC=$?
cat > "$TMP/b20s_expected" <<EOF
R7 $B20SUSE:17 → $DBGP.debugProbe
EOF
check "B3-B20 合法 suspend 函数类型与顶层 val suspend 换行委托零误报成员引用且 ::debugProbe 准确命中（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b20s_expected" "$TMP/out" "$TMP/b20sref_out"

check "变异 114 改动了守卫（_is_suspend_type_prefix 不再识别 Receiver.( 前缀）" \
  mutate "$TMP/mut114" \
  '/def _is_suspend_type_prefix/,/^def /s/return probe + 1 < total and tokens\[probe\]\[0\] == "\." and tokens\[probe + 1\]\[0\] == "("/return False/'
BIN="$TMP/mut114/architecture_guard.sh" guard "$RB20S" --strict
BIN=
{ echo "R7 $B20SUSE:15 → $DBGP.debugProbe"; cat "$TMP/b20s_expected"; } | sort -t: -k2,2n > "$TMP/mut114_expected"
check "变异 114 被发现：第 15 行 val suspendExtFn: suspend Recv<Int>.() -> Int 换行 by 误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut114_expected" "$TMP/out"

RB21=$(new_repo b3b21-edges)
register "$RB21"
kt "$RB21" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B21USE="app/src/main/java/com/saschl/cameragps/debug/UseB321.kt"
kt "$RB21" "$B21USE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'val h = Holder<Int>()' \
  'interface I' \
  'object O : I' \
  'typealias Fn = () -> Int' \
  'typealias get = () -> Int' \
  'typealias private = () -> Int' \
  'class set' \
  'class HolderSet { fun debugProbe(r: set): Int = 3 }' \
  'val hSet = HolderSet()' \
  'class Outer<A> { inner class Inner<B> { inner class Deep<C> } }' \
  'class HolderInner { fun debugProbe(r: Outer<Int>.Inner<String>): Int = 4 }' \
  'class HolderDeep { fun debugProbe(r: Outer<Int>.Inner<String>.Deep<Long>): Int = 5 }' \
  'val hInner = HolderInner()' \
  'val hDeep = HolderDeep()' \
  '@Target(AnnotationTarget.TYPE) annotation class Mark' \
  'infix fun Int.get(x: I): I = x' \
  'infix fun Int.set(x: I): I = x' \
  'infix fun Int.catch(x: I): I = x' \
  'infix fun Int.constructor(x: I): I = x' \
  'infix fun Int.init(f: () -> I): I = f()' \
  'infix fun Int.finally(f: () -> I): I = f()' \
  'infix fun Int.foo(x: I): I = x' \
  'operator fun (() -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>) = this' \
  '@JvmName("gvSet") operator fun ((set) -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>): suspend set.() -> Int = { this@getValue(this) }' \
  '@JvmName("gvInner") operator fun ((Outer<Int>.Inner<String>) -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>): suspend Outer<Int>.Inner<String>.() -> Int = { this@getValue(this) }' \
  '@JvmName("gvDeep") operator fun ((Outer<Int>.Inner<String>.Deep<Long>) -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>): suspend Outer<Int>.Inner<String>.Deep<Long>.() -> Int = { this@getValue(this) }' \
  'val public = 1' \
  'val constructor = 1' \
  'val init = 1' \
  'class CGetParens : I by 1 get (O), Fn' \
  '  by ::debugProbe' \
  'class CGetParensBound : I by 1 get (O), Fn' \
  '  by h::debugProbe' \
  'class CSetParens : I by 1 set (O), Fn' \
  '  by ::debugProbe' \
  'class CCatchParens : I by 1 catch (O), Fn' \
  '  by ::debugProbe' \
  'class CCtorParens : I by 1 constructor (O), Fn' \
  '  by ::debugProbe' \
  'class CInitBrace : I by 1 init { O }, Fn' \
  '  by ::debugProbe' \
  'class CInitBraceBound : I by 1 init { O }, Fn' \
  '  by h::debugProbe' \
  'class CFinallyBrace : I by 1 finally { O }, Fn' \
  '  by ::debugProbe' \
  'class CPublicLeft : I by public foo O, Fn' \
  '  by ::debugProbe' \
  'class CCtorLeft : I by constructor foo O, Fn' \
  '  by ::debugProbe' \
  'class CInitLeft : I by init foo O, Fn' \
  '  by h::debugProbe' \
  'val outGet: get' \
  '  by ::debugProbe' \
  'val outGetBound: get' \
  '  by h::debugProbe' \
  'val outPrivateType: private' \
  '  by ::debugProbe' \
  'val <get> get.whereSoft: () -> Int where get : Any' \
  '  by ::debugProbe' \
  'val <get> get.whereSoftBound: () -> Int where get : Any' \
  '  by h::debugProbe' \
  'val suspendSoftRecv: suspend set.() -> Int' \
  '  by hSet::debugProbe' \
  'val multiSuspend: suspend Outer<Int>.Inner<String>.() -> Int' \
  '  by hInner::debugProbe' \
  'val deepSuspend: suspend Outer<Int>.Inner<String>.Deep<Long>.() -> Int' \
  '  by hDeep::debugProbe' \
  'val annParens: @Mark (() -> Int)' \
  '  by ::debugProbe' \
  'val annParensBound: @Mark (() -> Int)' \
  '  by h::debugProbe' \
  'class ClauseControls {' \
  '  val g: Int get() = 1' \
  '  var s: Int = 1' \
  '    private set(v) { field = v }' \
  '  fun t(): Int = try { 1 } catch (e: Exception) { 2 } finally { 3 }' \
  '}'
guard "$RB21" --strict
WORK_RC=$RC
commit "$RB21" "fixture b3b21-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB21" "$GUARD" --git-ref HEAD --strict >"$TMP/b21ref_out" 2>"$TMP/b21ref_err" || REF_RC=$?
cat > "$TMP/b21_expected" <<EOF
R7 $B21USE:33 → $DBGP.debugProbe
R7 $B21USE:37 → $DBGP.debugProbe
R7 $B21USE:39 → $DBGP.debugProbe
R7 $B21USE:41 → $DBGP.debugProbe
R7 $B21USE:43 → $DBGP.debugProbe
R7 $B21USE:47 → $DBGP.debugProbe
R7 $B21USE:49 → $DBGP.debugProbe
R7 $B21USE:51 → $DBGP.debugProbe
R7 $B21USE:55 → $DBGP.debugProbe
R7 $B21USE:59 → $DBGP.debugProbe
R7 $B21USE:61 → $DBGP.debugProbe
R7 $B21USE:71 → $DBGP.debugProbe
EOF
check "B3-B21 综合夹具准确报 12 条且括号/块软关键字中缀、可见性操作数、软关键字类型/where、多段泛型 suspend 与 @Mark (() -> Int) 成员零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b21_expected" "$TMP/out" "$TMP/b21ref_out"

check "变异 115 改动了守卫（_is_non_infix_clause 退回排除 get/set/catch/constructor ( 与 finally/init {）" \
  mutate "$TMP/mut115" \
  '/def _is_non_infix_clause/,/^def /s/or _is_visibility_modifier_at(tokens, index)/or _is_visibility_modifier_at(tokens, index) or (tok in ("get", "set", "catch", "constructor") and next_tok == "(") or (tok in ("finally", "init") and next_tok == "{")/'
BIN="$TMP/mut115/architecture_guard.sh" guard "$RB21" --strict
BIN=
{ grep -vE ":33 |:37 |:39 |:41 |:43 |:47 " "$TMP/b21_expected"; echo "R7 $B21USE:35 → $DBGP.debugProbe"; echo "R7 $B21USE:45 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut115_expected"
check "变异 115 被发现：第 33/37/39/41/43/47 行括号与块中缀漏报且第 35/45 行成员误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut115_expected" "$TMP/out"

check "变异 116 改动了守卫（_is_visibility_modifier_at 退回无条件把所有 VISIBILITY_MODIFIERS 当修饰符）" \
  mutate "$TMP/mut116" \
  '/def _is_visibility_modifier_at/,/^def /s/cur = index + 1/return True/'
BIN="$TMP/mut116/architecture_guard.sh" guard "$RB21" --strict
BIN=
grep -vE ":49 " "$TMP/b21_expected" > "$TMP/mut116_expected"
check "变异 116 被发现：第 49 行 public foo O 后的 ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut116_expected" "$TMP/out"

check "变异 117 改动了守卫（NOT_A_TYPE_NAME 重新禁用 get/where/private/set）" \
  mutate "$TMP/mut117" \
  's/^NOT_A_TYPE_NAME = KOTLIN_HARD_KEYWORDS$/NOT_A_TYPE_NAME = KOTLIN_HARD_KEYWORDS | set(VISIBILITY_MODIFIERS) | {"where", "get", "set", "init", "field", "constructor"}/'
BIN="$TMP/mut117/architecture_guard.sh" guard "$RB21" --strict
BIN=
{ grep -vE ":55 |:59 |:61 " "$TMP/b21_expected"; echo "R7 $B21USE:57 → $DBGP.debugProbe"; echo "R7 $B21USE:63 → $DBGP.debugProbe"; echo "R7 $B21USE:65 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut117_expected"
check "变异 117 被发现：软关键字类型、where 与 suspend 接收者全部错位（漏报 3 处、误报 3 处）" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut117_expected" "$TMP/out"

check "变异 118 改动了守卫（_skip_dotted_type_name 不再继续扫描泛型后的 .Inner 段，重现多段泛型回归）" \
  mutate "$TMP/mut118" \
  '/_skip_dotted_type_name/,/^def /s/if index + 1 < total and tokens\[index\]\[0\] == "\." and is_type_name(tokens\[index + 1\]\[0\]):/if False:/'
BIN="$TMP/mut118/architecture_guard.sh" guard "$RB21" --strict
BIN=
{ cat "$TMP/b21_expected"; echo "R7 $B21USE:67 → $DBGP.debugProbe"; echo "R7 $B21USE:69 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut118_expected"
check "变异 118 被发现：第 67/69 行多段泛型 suspend 接收者成员引用误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut118_expected" "$TMP/out"

check "变异 119 改动了守卫（skip_annotation 退回只看最外层括号后的 -> 或 ?，不识 @Mark (() -> Int)）" \
  mutate "$TMP/mut119" \
  '/^def skip_annotation/,/^def /s/if not _parens_hold_function_type(tokens, index, end_p):/if end_p >= total or tokens[end_p][0] not in ("->", "?"):/'
BIN="$TMP/mut119/architecture_guard.sh" guard "$RB21" --strict
BIN=
{ grep -vE ":71 " "$TMP/b21_expected"; echo "R7 $B21USE:73 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut119_expected"
check "变异 119 被发现：第 71 行 @Mark (() -> Int) 漏报且第 73 行成员误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut119_expected" "$TMP/out"

RB21P=$(new_repo b3b21-priv)
register "$RB21P"
kt "$RB21P" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B21PUSE="app/src/main/java/com/saschl/cameragps/debug/UseB321Priv.kt"
kt "$RB21P" "$B21PUSE" "$DBGP" \
  'class Holder { fun debugProbe(): Int = 1 }' \
  'val private = Holder()' \
  'class Outer<A> { inner class Inner<B> }' \
  'operator fun (() -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>): suspend Outer<Int>.Inner<String>.() -> Int = { this@getValue() }' \
  'val boundPriv by private::debugProbe' \
  'val unboundMulti: suspend Outer<Int>.Inner<String>.() -> Int' \
  '  by ::debugProbe'
guard "$RB21P" --strict
WORK_RC=$RC
commit "$RB21P" "fixture b3b21-priv"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB21P" "$GUARD" --git-ref HEAD --strict >"$TMP/b21pref_out" 2>"$TMP/b21pref_err" || REF_RC=$?
cat > "$TMP/b21p_expected" <<EOF
R7 $B21PUSE:8 → $DBGP.debugProbe
EOF
check "B3-B21 private::debugProbe 成员零误报且多段泛型 suspend 未绑定委托准确命中（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b21p_expected" "$TMP/out" "$TMP/b21pref_out"

check "变异 120 改动了守卫（UNBOUND_CALLABLE_PRECEDING 重新包含 VISIBILITY_MODIFIERS）" \
  mutate "$TMP/mut120" \
  's/UNBOUND_CALLABLE_PRECEDING = DECLARATION_KEYWORDS + MEMBER_KEYWORDS + (/UNBOUND_CALLABLE_PRECEDING = DECLARATION_KEYWORDS + MEMBER_KEYWORDS + VISIBILITY_MODIFIERS + (/'
BIN="$TMP/mut120/architecture_guard.sh" guard "$RB21P" --strict
BIN=
{ echo "R7 $B21PUSE:6 → $DBGP.debugProbe"; cat "$TMP/b21p_expected"; } > "$TMP/mut120_expected"
check "变异 120 被发现：第 6 行 private::debugProbe 误报 R7" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut120_expected" "$TMP/out"

RB21Z=$(new_repo b3b21-zone)
register "$RB21Z"
kt "$RB21Z" "$DBG" "$DBGP" \
  'class DebugType' \
  'val debugProbe = 1' \
  'const val debugFlag = 2'
B21ZUSE="app/src/main/java/com/saschl/cameragps/debug/UseB321Zone.kt"
kt "$RB21Z" "$B21ZUSE" "$DBGP" \
  '@Target(AnnotationTarget.TYPE) annotation class Mark' \
  '@Target(AnnotationTarget.TYPE) annotation class MarkArg(val x: Int)' \
  'open class get(x: Int)' \
  'class CtorShadowGet(debugProbe: Int) : get(debugProbe)' \
  'fun f(DebugType: Int) {' \
  '  require(DebugType > 0)' \
  '  val a: @Mark (DebugType) -> Unit = {}' \
  '  val b: @Mark ((DebugType) -> Unit) = {}' \
  '  val c: @Mark ((DebugType) -> Unit)? = {}' \
  '  val d: @MarkArg(debugFlag) Int = 1' \
  '}'
guard "$RB21Z" --strict
WORK_RC=$RC
commit "$RB21Z" "fixture b3b21-zone"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB21Z" "$GUARD" --git-ref HEAD --strict >"$TMP/b21zref_out" 2>"$TMP/b21zref_err" || REF_RC=$?
cat > "$TMP/b21z_expected" <<EOF
R7 $B21ZUSE:8 → $DBGP.DebugType
R7 $B21ZUSE:9 → $DBGP.DebugType
R7 $B21ZUSE:10 → $DBGP.DebugType
R7 $B21ZUSE:11 → $DBGP.debugFlag
EOF
check "B3-B21 超类 get(debugProbe) 构造遮蔽零误报、同名类型区间不被值参数遮蔽且 @MarkArg(debugFlag) 保持实参识别（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b21z_expected" "$TMP/out" "$TMP/b21zref_out"

check "变异 121 改动了守卫（suspend_type_zone_at 无条件暂停带括号注解的类型区间，相当于撤销 ->/? 放行）" \
  mutate "$TMP/mut121" \
  's/if not _parens_hold_function_type(tokens, pos, end_p):/if True:/'
BIN="$TMP/mut121/architecture_guard.sh" guard "$RB21Z" --strict
BIN=
{ echo "R7 $B21ZUSE:11 → $DBGP.debugFlag"; } > "$TMP/mut121_expected"
check "变异 121 被发现：第 8/9/10 行 @Mark (DebugType) -> Unit 全部漏报（值参数遮蔽了类型）" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut121_expected" "$TMP/out"

check "变异 122 改动了守卫（suspend_type_zone_at 退回只查最外层 ->/?，漏掉 @Mark ((DebugType) -> Unit)）" \
  mutate "$TMP/mut122" \
  's/if not _parens_hold_function_type(tokens, pos, end_p):/if end_p >= total or tokens[end_p][0] not in ("->", "?"):/'
BIN="$TMP/mut122/architecture_guard.sh" guard "$RB21Z" --strict
BIN=
grep -vE ":9 " "$TMP/b21z_expected" > "$TMP/mut122_expected"
check "变异 122 被发现：第 9 行 @Mark ((DebugType) -> Unit) 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut122_expected" "$TMP/out"

RB22=$(new_repo b3b22-edges)
register "$RB22"
kt "$RB22" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B22USE="app/src/main/java/com/saschl/cameragps/debug/UseB322.kt"
B22EOF="app/src/main/java/com/saschl/cameragps/debug/UseB322Eof.kt"
kt "$RB22" "$B22USE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'val h = Holder<Int>()' \
  'interface I' \
  'object O : I' \
  'typealias Fn = () -> Int' \
  '@Target(AnnotationTarget.TYPE) annotation class Mark' \
  '@Target(AnnotationTarget.TYPE) annotation class Other' \
  'infix fun Int.finally(f: () -> Int): Int = f()' \
  'infix fun Int.catch(f: () -> Int): Int = f()' \
  'infix fun Int.catch(x: Int): Int = x' \
  'infix fun Int.constructor(x: I): I = x' \
  'infix fun Int.public(x: I): I = x' \
  'fun constructor(x: I): I = x' \
  'val public = 1' \
  'operator fun (() -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>) = this' \
  'val outcomeFinally = try { 1 } finally {} finally ::debugProbe' \
  'val outcomeCatch = try { 1 } finally {} catch ::debugProbe' \
  'class CPubCtorLeft : I by public constructor (O), Fn' \
  '  by ::debugProbe' \
  'class CPubCtorLeftBound : I by public constructor (O), Fn' \
  '  by h::debugProbe' \
  'class CPubInfixCtorCall : I by 1 public constructor(O), Fn' \
  '  by ::debugProbe' \
  'class CPubInfixCtorCallBound : I by 1 public constructor(O), Fn' \
  '  by h::debugProbe' \
  'val annInner: @Mark (@Other (() -> Int))' \
  '  by ::debugProbe' \
  'val annInnerBound: @Mark (@Other (() -> Int))' \
  '  by h::debugProbe' \
  'val annInnerCalls: @Mark (@Other() (() -> Int))' \
  '  by ::debugProbe' \
  'val annInnerCallsBound: @Mark (@Other() (() -> Int))' \
  '  by h::debugProbe' \
  'val annWrapNull: @Mark ((() -> Int)?)' \
  '  by ::debugProbe' \
  'val annWrapNullBound: @Mark ((() -> Int)?)' \
  '  by h::debugProbe'
kt "$RB22" "$B22EOF" "$DBGP" \
  'val eofCatch = try { 1 } finally {} catch (2)'
guard "$RB22" --strict
WORK_RC=$RC
commit "$RB22" "fixture b3b22-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB22" "$GUARD" --git-ref HEAD --strict >"$TMP/b22ref_out" 2>"$TMP/b22ref_err" || REF_RC=$?
cat > "$TMP/b22_expected" <<EOF
R7 $B22USE:17 → $DBGP.debugProbe
R7 $B22USE:18 → $DBGP.debugProbe
R7 $B22USE:20 → $DBGP.debugProbe
R7 $B22USE:24 → $DBGP.debugProbe
R7 $B22USE:28 → $DBGP.debugProbe
R7 $B22USE:32 → $DBGP.debugProbe
R7 $B22USE:36 → $DBGP.debugProbe
EOF
check "B3-B22 综合夹具准确报 7 条且 EOF catch(2) 无崩溃、public constructor 与内层注解/可空包装零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b22_expected" "$TMP/out" "$TMP/b22ref_out"

check "变异 123 改动了守卫（skip_try_body 在 finally {} 后继续循环且未核对 after_p < total，复现 EOF IndexError）" \
  mutate "$TMP/mut123" \
  '/^def skip_try_body/,/^def /s/while index + 1 < total and tokens\[index\]\[0\] == "catch" and tokens\[index + 1\]\[0\] == "(":/while index + 1 < total and tokens[index][0] in ("catch", "finally"):/' \
  '/^def skip_try_body/,/^def /s/after_p = skip_balanced(tokens, index + 1, "(", ")")/after_p = skip_balanced(tokens, index + 1, "(", ")") if tokens[index + 1][0] == "(" else index + 1/' \
  '/^def skip_try_body/,/^def /s/if after_p >= total or tokens\[after_p\]\[0\] != "{":/if False:/' \
  '/^def skip_try_body/,/^def /s/index = skip_balanced(tokens, after_p, "{", "}")/index = skip_balanced(tokens, after_p, "{", "}") if tokens[after_p][0] == "{" else after_p/' \
  '/^def skip_try_body/,/^def /s/if index + 1 < total and tokens\[index\]\[0\] == "finally" and tokens\[index + 1\]\[0\] == "{":/if False:/'
BIN="$TMP/mut123/architecture_guard.sh" guard "$RB22" --strict
BIN=
check "变异 123 被发现：try finally {} 末尾 catch (2) 触发 IndexError 退出 2" rc_err 2 "IndexError: list index out of range"

check "变异 123b 改动了守卫（skip_try_body 边界安全但允许 finally {} 后继续循环，复现漏报）" \
  mutate "$TMP/mut123b" \
  '/^def skip_try_body/,/^def /s/while index + 1 < total and tokens\[index\]\[0\] == "catch" and tokens\[index + 1\]\[0\] == "(":/while index + 1 < total and tokens[index][0] in ("catch", "finally"):/' \
  '/^def skip_try_body/,/^def /s/after_p = skip_balanced(tokens, index + 1, "(", ")")/after_p = skip_balanced(tokens, index + 1, "(", ")") if tokens[index + 1][0] == "(" else index + 1/' \
  '/^def skip_try_body/,/^def /s/if after_p >= total or tokens\[after_p\]\[0\] != "{":/if False:/' \
  '/^def skip_try_body/,/^def /s/index = skip_balanced(tokens, after_p, "{", "}")/index = skip_balanced(tokens, after_p, "{", "}") if after_p < total and tokens[after_p][0] == "{" else after_p/' \
  '/^def skip_try_body/,/^def /s/if index + 1 < total and tokens\[index\]\[0\] == "finally" and tokens\[index + 1\]\[0\] == "{":/if False:/'
BIN="$TMP/mut123b/architecture_guard.sh" guard "$RB22" --strict
BIN=
grep -vE ":17 |:18 " "$TMP/b22_expected" > "$TMP/mut123b_expected"
check "变异 123b 被发现：第 17/18 行 try finally {} 之后的 finally/catch ::debugProbe 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut123b_expected" "$TMP/out"

check "变异 124 改动了守卫（_is_visibility_modifier_at 无条件重新包含 constructor）" \
  mutate "$TMP/mut124" \
  '/_is_visibility_modifier_at/,/^def _is_non_infix_clause/s/return _starts_declaration_at.*/return cur < total and tokens[cur][0] in DECLARATION_KEYWORDS + MEMBER_KEYWORDS + ("constructor",)/' \
  '/_is_visibility_modifier_at/,/^def _is_non_infix_clause/s/if cur >= total or tokens\[cur\]\[0\] not in DECLARATION_KEYWORDS + MEMBER_KEYWORDS:/if False:/'
BIN="$TMP/mut124/architecture_guard.sh" guard "$RB22" --strict
BIN=
{ grep -vE ":20 |:24 " "$TMP/b22_expected"; echo "R7 $B22USE:22 → $DBGP.debugProbe"; echo "R7 $B22USE:26 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut124_expected"
check "变异 124 被发现：第 20/24 行 public constructor 委托漏报且第 22/26 行成员误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut124_expected" "$TMP/out"

check "变异 125 改动了守卫（_parens_hold_function_type 仅剥外层纯括号，不识 @Other 包装）" \
  mutate "$TMP/mut125" \
  '/_parens_hold_function_type/,/^def _wrap_end/s/if tokens\[lo\]\[0\] == "@":/if False:/' \
  '/_parens_hold_function_type/,/^def skip_annotation/s/if tokens\[lo\]\[0\] == "@":/if False:/'
BIN="$TMP/mut125/architecture_guard.sh" guard "$RB22" --strict
BIN=
{ grep -vE ":28 |:32 " "$TMP/b22_expected"; echo "R7 $B22USE:30 → $DBGP.debugProbe"; echo "R7 $B22USE:34 → $DBGP.debugProbe"; } | sort -t: -k2,2n > "$TMP/mut125_expected"
check "变异 125 被发现：第 28/32 行 @Mark (@Other (() -> Int)) 漏报且第 30/34 行成员误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut125_expected" "$TMP/out"

RB22S=$(new_repo b3b22-susp-wrap)
register "$RB22S"
kt "$RB22S" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B22SUSE="app/src/main/java/com/saschl/cameragps/debug/UseB322Susp.kt"
kt "$RB22S" "$B22SUSE" "$DBGP" \
  'class Holder<T> { fun debugProbe(): Int = 2 }' \
  'val h = Holder<Int>()' \
  '@Target(AnnotationTarget.TYPE) annotation class Mark' \
  'operator fun (() -> Int).getValue(o: Any?, p: kotlin.reflect.KProperty<*>): suspend () -> Int = { this() }' \
  'val annWrapSusp: @Mark (suspend (() -> Int))' \
  '  by ::debugProbe' \
  'val annWrapSuspBound: @Mark (suspend (() -> Int))' \
  '  by h::debugProbe'
guard "$RB22S" --strict
WORK_RC=$RC
commit "$RB22S" "fixture b3b22-susp-wrap"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB22S" "$GUARD" --git-ref HEAD --strict >"$TMP/b22sref_out" 2>"$TMP/b22sref_err" || REF_RC=$?
cat > "$TMP/b22s_expected" <<EOF
R7 $B22SUSE:7 → $DBGP.debugProbe
EOF
check "B3-B22 @Mark (suspend (() -> Int)) 委托在双入口准确命中第 7 行且第 9 行成员零误报" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b22s_expected" "$TMP/out" "$TMP/b22sref_out"

check "变异 126 改动了守卫（_parens_hold_function_type 不剥内层 suspend 与可空 ?）" \
  mutate "$TMP/mut126" \
  '/_parens_hold_function_type/,/^def skip_annotation/s/if tokens\[lo\]\[0\] == "suspend":/if False:/' \
  '/_parens_hold_function_type/,/^def skip_annotation/s/if tokens\[hi - 1\]\[0\] == "?":/if False:/'
BIN="$TMP/mut126/architecture_guard.sh" guard "$RB22S" --strict
BIN=
{ echo "R7 $B22SUSE:9 → $DBGP.debugProbe"; } > "$TMP/mut126_expected"
check "变异 126 被发现：第 7 行 @Mark (suspend (() -> Int)) 漏报且第 9 行成员误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut126_expected" "$TMP/out"

RB22Z=$(new_repo b3b22-zone)
register "$RB22Z"
kt "$RB22Z" "$DBG" "$DBGP" \
  'class DebugType' \
  'const val debugFlag = 2'
B22ZUSE="app/src/main/java/com/saschl/cameragps/debug/UseB322Zone.kt"
kt "$RB22Z" "$B22ZUSE" "$DBGP" \
  '@Target(AnnotationTarget.TYPE) annotation class Mark' \
  '@Target(AnnotationTarget.TYPE) annotation class Other' \
  '@Target(AnnotationTarget.TYPE) annotation class MarkArg(val x: Int)' \
  'fun f(DebugType: Int) {' \
  '  require(DebugType > 0)' \
  '  val a: @Mark (@Other ((DebugType) -> Unit)) = {}' \
  '  val b: @Mark (@Other() ((DebugType) -> Unit)) = {}' \
  '  val c: @Mark (((DebugType) -> Unit)?) = {}' \
  '  val d: @Mark (suspend ((DebugType) -> Unit)) = {}' \
  '  val e: @MarkArg(debugFlag) Int = 1' \
  '}'
guard "$RB22Z" --strict
WORK_RC=$RC
commit "$RB22Z" "fixture b3b22-zone"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB22Z" "$GUARD" --git-ref HEAD --strict >"$TMP/b22zref_out" 2>"$TMP/b22zref_err" || REF_RC=$?
cat > "$TMP/b22z_expected" <<EOF
R7 $B22ZUSE:7 → $DBGP.DebugType
R7 $B22ZUSE:8 → $DBGP.DebugType
R7 $B22ZUSE:9 → $DBGP.DebugType
R7 $B22ZUSE:10 → $DBGP.DebugType
R7 $B22ZUSE:11 → $DBGP.debugFlag
EOF
check "B3-B22 内层注解、可空包装与 suspend 包装函数类型在双入口准确落入类型区间（@MarkArg 实参同步保持）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b22z_expected" "$TMP/out" "$TMP/b22zref_out"

BIN="$TMP/mut126/architecture_guard.sh" guard "$RB22Z" --strict
BIN=
grep -vE ":9 |:10 " "$TMP/b22z_expected" > "$TMP/mut126z_expected"
check "变异 126 同时发现类型区间第 9/10 行可空与 suspend 包装漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut126z_expected" "$TMP/out"

RB22C=$(new_repo b3b22-clauses)
register "$RB22C"
kt "$RB22C" "$DBG" "$DBGP" \
  'fun get(n: Int): Int = n' \
  'fun set(v: Int, n: Int): Int = v + n' \
  'fun catch(n: Int): Int = n' \
  'fun finally(n: Int): Int = n' \
  'fun init(): Int = 1' \
  'fun constructor(): Int = 1' \
  'fun private(): Int = 1'
B22CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB322Clauses.kt"
kt "$RB22C" "$B22CUSE" "$DBGP" \
  'class ClauseOwner public constructor(x: Int) {' \
  '  val n: Int get() = get(3)' \
  '  var s: Int = 1' \
  '    private set(v) { field = set(v, 3) }' \
  '  var sDefault: Int = 1' \
  '    private set' \
  '  init { val a = init() }' \
  '  private constructor() : this(1) { val b = constructor() }' \
  '  private fun t(): Int = try { 1 } catch (e: Exception) { catch(1) } finally { finally(1) }' \
  '  public fun callPriv(): Int = private()' \
  '}' \
  'class PureClauseNoCalls public constructor(x: Int) {' \
  '  val n: Int get() = 1' \
  '  var s: Int = 1' \
  '    private set(v) { field = v }' \
  '  var s2: Int = 1' \
  '    private set' \
  '  init { val ok = 1 }' \
  '  private constructor() : this(1) {}' \
  '  private fun t(): Int = try { 1 } catch (e: Exception) { 2 } finally { 3 }' \
  '}'
guard "$RB22C" --strict
WORK_RC=$RC
commit "$RB22C" "fixture b3b22-clauses"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB22C" "$GUARD" --git-ref HEAD --strict >"$TMP/b22cref_out" 2>"$TMP/b22cref_err" || REF_RC=$?
cat > "$TMP/b22c_expected" <<EOF
R7 $B22CUSE:3 → $DBGP.get
R7 $B22CUSE:5 → $DBGP.set
R7 $B22CUSE:8 → $DBGP.init
R7 $B22CUSE:9 → $DBGP.constructor
R7 $B22CUSE:10 → $DBGP.catch
R7 $B22CUSE:10 → $DBGP.finally
R7 $B22CUSE:11 → $DBGP.private
EOF
check "B3-B22 存在同名调试符号时，真实访问器/init/主次构造器/catch/finally/private 零误报且仅真实调用精准命中 7 条（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b22c_expected" "$TMP/out" "$TMP/b22cref_out"

check "变异 127 改动了守卫（最终裸名过滤去掉 non_infix_clause_indices 与 visibility_mod_at）" \
  mutate "$TMP/mut127" \
  's/if index in non_infix_clause_indices or visibility_mod_at(index):/if False:/'
BIN="$TMP/mut127/architecture_guard.sh" guard "$RB22C" --strict
BIN=
{ cat "$TMP/b22c_expected"
  for ln in 2 13; do echo "R7 $B22CUSE:$ln → $DBGP.constructor"; done
  for ln in 3 14; do echo "R7 $B22CUSE:$ln → $DBGP.get"; done
  for ln in 5 16; do echo "R7 $B22CUSE:$ln → $DBGP.private"; echo "R7 $B22CUSE:$ln → $DBGP.set"; done
  for ln in 7 18; do echo "R7 $B22CUSE:$ln → $DBGP.private"; echo "R7 $B22CUSE:$ln → $DBGP.set"; done
  for ln in 8 19; do echo "R7 $B22CUSE:$ln → $DBGP.init"; done
  for ln in 9 20; do echo "R7 $B22CUSE:$ln → $DBGP.constructor"; echo "R7 $B22CUSE:$ln → $DBGP.private"; done
  for ln in 10 21; do echo "R7 $B22CUSE:$ln → $DBGP.catch"; echo "R7 $B22CUSE:$ln → $DBGP.finally"; echo "R7 $B22CUSE:$ln → $DBGP.private"; done
} | sort -t: -k2,2n -k1,1 > "$TMP/mut127_expected"
check "变异 127 被发现：ClauseOwner 与 PureClauseNoCalls 的真实子句与 private 全被误报（精确逐行对账）" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut127_expected" "$TMP/out"

check "变异 128 改动了守卫（撤销 val/var 访问器子句登记，带初始化式的 setter 与 getter 重现误报）" \
  mutate "$TMP/mut128" \
  '/if is_property_scope:/,/prop_owner = container_entry()/s/non_infix_clause_indices\.add(cur_acc)/pass/g'
BIN="$TMP/mut128/architecture_guard.sh" guard "$RB22C" --strict
BIN=
{ cat "$TMP/b22c_expected"; echo "R7 $B22CUSE:3 → $DBGP.get"; echo "R7 $B22CUSE:5 → $DBGP.set"; echo "R7 $B22CUSE:7 → $DBGP.set"; echo "R7 $B22CUSE:14 → $DBGP.get"; echo "R7 $B22CUSE:16 → $DBGP.set"; echo "R7 $B22CUSE:18 → $DBGP.set"; } | sort -t: -k2,2n -s > "$TMP/mut128_expected"
check "变异 128 被发现：第 3/5/7/14/16/18 行真实 get 与 set 访问器（含带初始化式 setter）全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut128_expected" "$TMP/out"

RB23=$(new_repo b3b23-edges)
register "$RB23"
kt "$RB23" "$DBG" "$DBGP" \
  'val debugProbe = 123' \
  'val private = 1' \
  'fun constructor(): Int = 1' \
  'fun init(body: () -> Int): Int = body()' \
  'fun get(x: () -> Unit) = x()' \
  'fun set(x: Int, body: () -> Unit) = body()'
B23USE="app/src/main/java/com/saschl/cameragps/debug/UseB323.kt"
kt "$RB23" "$B23USE" "$DBGP" \
  '@Target(AnnotationTarget.FUNCTION) annotation class Mark' \
  '@Target(AnnotationTarget.PROPERTY_GETTER) annotation class G' \
  '@Target(AnnotationTarget.PROPERTY_SETTER) annotation class S' \
  'open class Base(x: Int)' \
  'class CSecondary : Base {' \
  '  constructor(debugProbe: Int) : super(debugProbe) { require(debugProbe > 0) }' \
  '  constructor(debugProbe: Int, y: Int = debugProbe) : this(debugProbe)' \
  '}' \
  'class CInits {' \
  '  val first = constructor()' \
  '  val second = init { 1 }' \
  '}' \
  'val v = private' \
  'fun fNext(): Int = 1' \
  'val vAnn = private' \
  '@Mark' \
  'fun fNextAnn(): Int = 1' \
  'val vLine = 1' \
  'private' \
  'fun fRealMod(): Int = 1' \
  'fun fLocalCalls(): Int {' \
  '  val n = 1' \
  '  get() {}' \
  '  var v = 1' \
  '  set(2) {}' \
  '  return n + v' \
  '}' \
  'class CAccessors {' \
  '  val n: Int' \
  '    get(): Int = 1' \
  '  var bSet: Int = 1' \
  '    set' \
  '  var aSet: Int = 1' \
  '    @S set' \
  '  var aGet: Int = 1' \
  '    @G get' \
  '  var privSet: Int = 1' \
  '    private set(debugProbe) { field = debugProbe }' \
  '}'
guard "$RB23" --strict
WORK_RC=$RC
commit "$RB23" "fixture b3b23-edges"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB23" "$GUARD" --git-ref HEAD --strict >"$TMP/b23ref_out" 2>"$TMP/b23ref_err" || REF_RC=$?
cat > "$TMP/b23_expected" <<EOF
R7 $B23USE:11 → $DBGP.constructor
R7 $B23USE:12 → $DBGP.init
R7 $B23USE:14 → $DBGP.private
R7 $B23USE:16 → $DBGP.private
R7 $B23USE:24 → $DBGP.get
R7 $B23USE:26 → $DBGP.set
EOF
check "B3-B23 综合夹具准确报 6 条（类初始化式调用、跨行前表达式 private、局部 get/set 调用），次构造器与访问器作用域/默认值/显式返回与默认访问器零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b23_expected" "$TMP/out" "$TMP/b23ref_out"

check "变异 130 改动了守卫（撤销次构造器参数登记：默认值、super 委托与构造体作用域）" \
  mutate "$TMP/mut130" \
  '/^        elif tok == "constructor" and index not in primary_ctor_tokens/,/^        elif tok in VISIBILITY_MODIFIERS/s/c_names = register_param_defaults(index + 1, close_p)/c_names = set()/'
BIN="$TMP/mut130/architecture_guard.sh" guard "$RB23" --strict
BIN=
{ cat "$TMP/b23_expected"; echo "R7 $B23USE:7 → $DBGP.debugProbe"; echo "R7 $B23USE:7 → $DBGP.debugProbe"; echo "R7 $B23USE:8 → $DBGP.debugProbe"; echo "R7 $B23USE:8 → $DBGP.debugProbe"; } | sort -t: -k2,2n -s > "$TMP/mut130_expected"
check "变异 130 被发现：第 7/8 行次构造器 super/this 委托、构造体与默认值参数 debugProbe 全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut130_expected" "$TMP/out"

check "变异 131 改动了守卫（类内 init 与 constructor 不再校验成员起点与活跃表达式边界）" \
  mutate "$TMP/mut131" \
  's/and not in_active_expr() and _starts_declaration_at(tokens, index, min_index=current_stmt_boundary())//g' \
  's/and not in_active_expr():/:/g' \
  's/and _starts_declaration_at(tokens, index, min_index=current_stmt_boundary())//g'
BIN="$TMP/mut131/architecture_guard.sh" guard "$RB23" --strict
BIN=
grep -vE ":11 |:12 " "$TMP/b23_expected" > "$TMP/mut131_expected"
check "变异 131 被发现：第 11/12 行类内初始化式 constructor() 与 init { 1 } 全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut131_expected" "$TMP/out"

check "变异 132 改动了守卫（visibility_mod_at 与 _is_visibility_modifier_at 不再核对表达式与声明边界）" \
  mutate "$TMP/mut132" \
  '/_is_visibility_modifier_at/,/^def _is_non_infix_clause/s/return _starts_declaration_at(tokens, index, allow_param=(tokens\[cur\]\[0\] in MEMBER_KEYWORDS), min_index=min_index)/return True/' \
  's/and not in_active_expr(idx)//'
BIN="$TMP/mut132/architecture_guard.sh" guard "$RB23" --strict
BIN=
grep -vE ":14 |:16 " "$TMP/b23_expected" > "$TMP/mut132_expected"
check "变异 132 被发现：第 14/16 行 val v = private 后接 fun / @Mark fun 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut132_expected" "$TMP/out"

check "变异 133 改动了守卫（访问器登记退化为不限属性作用域）" \
  mutate "$TMP/mut133" \
  's/if is_property_scope:/if True:/'
BIN="$TMP/mut133/architecture_guard.sh" guard "$RB23" --strict
BIN=
grep -vE ":24 |:26 " "$TMP/b23_expected" > "$TMP/mut133_expected"
check "变异 133 被发现：局部 val/var 后的 get() {} 与 set(2) {} 调用全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut133_expected" "$TMP/out"

check "变异 135 改动了守卫（撤销 getter 显式返回、无修饰符默认 get/set 与 setter 参数作用域）" \
  mutate "$TMP/mut135" \
  's/if body_pos < total and tokens\[body_pos\]\[0\] == ":":/if False:/' \
  's/s_names = {p_n for _, p_n in s_entries}/s_names = set()/' \
  '/if is_property_scope:/,/prop_owner = container_entry()/s/non_infix_clause_indices.add(cur_acc)/non_infix_clause_indices.update([cur_acc] if (body_kind is not None or mod_idxs) else [])/'
BIN="$TMP/mut135/architecture_guard.sh" guard "$RB23" --strict
BIN=
{ cat "$TMP/b23_expected"; echo "R7 $B23USE:31 → $DBGP.get"; echo "R7 $B23USE:33 → $DBGP.set"; echo "R7 $B23USE:35 → $DBGP.set"; echo "R7 $B23USE:37 → $DBGP.get"; echo "R7 $B23USE:39 → $DBGP.debugProbe"; } | sort -t: -k2,2n -s > "$TMP/mut135_expected"
check "变异 135 被发现：第 31/33/35/37/39 行显式返回/默认 set/注解 set/注解 get/setter 参数 全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut135_expected" "$TMP/out"

RB23I=$(new_repo b3b23-infix-ctor)
register "$RB23I"
kt "$RB23I" "$DBG" "$DBGP" \
  'fun debugProbe(): Int = 1'
B23IUSE="app/src/main/java/com/saschl/cameragps/debug/UseB323Infix.kt"
kt "$RB23I" "$B23IUSE" "$DBGP" \
  'class CInfixCtorInProp {' \
  '  infix fun Int.constructor(f: () -> Int): Int = f()' \
  '  val n = 1 constructor ::debugProbe' \
  '}'
guard "$RB23I" --strict
WORK_RC=$RC
commit "$RB23I" "fixture b3b23-infix-ctor"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB23I" "$GUARD" --git-ref HEAD --strict >"$TMP/b23iref_out" 2>"$TMP/b23iref_err" || REF_RC=$?
cat > "$TMP/b23i_expected" <<EOF
R7 $B23IUSE:4 → $DBGP.debugProbe
EOF
check "B3-B23 类属性初始化式里 1 constructor ::debugProbe 右操作数准确命中第 4 行（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b23i_expected" "$TMP/out" "$TMP/b23iref_out"

BIN="$TMP/mut131/architecture_guard.sh" guard "$RB23I" --strict
BIN=
check "变异 131 同时导致类内 1 constructor ::debugProbe 右操作数漏报" rc_out 0 "$PASS"

RB23Z=$(new_repo b3b23-zone-nullable)
register "$RB23Z"
kt "$RB23Z" "$DBG" "$DBGP" \
  'class DebugType' \
  'const val debugFlag = 2'
B23ZUSE="app/src/main/java/com/saschl/cameragps/debug/UseB323Zone.kt"
kt "$RB23Z" "$B23ZUSE" "$DBGP" \
  '@Target(AnnotationTarget.TYPE) annotation class Mark' \
  '@Target(AnnotationTarget.TYPE) annotation class Num(val v: Int)' \
  'fun f(DebugType: Int) {' \
  '  require(DebugType > 0)' \
  '  val v: @Mark ((DebugType)?) = TODO()' \
  '  val w: @Num((debugFlag)) ((DebugType) -> Unit) = {}' \
  '}'
guard "$RB23Z" --strict
WORK_RC=$RC
commit "$RB23Z" "fixture b3b23-zone-nullable"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB23Z" "$GUARD" --git-ref HEAD --strict >"$TMP/b23zref_out" 2>"$TMP/b23zref_err" || REF_RC=$?
cat > "$TMP/b23z_expected" <<EOF
R7 $B23ZUSE:6 → $DBGP.DebugType
R7 $B23ZUSE:7 → $DBGP.DebugType
R7 $B23ZUSE:7 → $DBGP.debugFlag
EOF
check "B3-B23 @Mark ((DebugType)?) 保留类型证据命中第 6 行且 @Num((debugFlag)) 保持真实实参双命中（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b23z_expected" "$TMP/out" "$TMP/b23zref_out"

check "变异 134 改动了守卫（_parens_hold_function_type 去掉内层 ? 类型识别，退回仅按 -> 判断）" \
  mutate "$TMP/mut134" \
  '/_parens_hold_function_type/,/^def skip_annotation/s/if tokens\[hi - 1\]\[0\] == "?":/if False:/'
BIN="$TMP/mut134/architecture_guard.sh" guard "$RB23Z" --strict
BIN=
grep -vE ":6 " "$TMP/b23z_expected" > "$TMP/mut134_expected"
check "变异 134 被发现：第 6 行 @Mark ((DebugType)?) 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut134_expected" "$TMP/out"

RB23E=$(new_repo b3b23-catch-eof)
register "$RB23E"
kt "$RB23E" "$DBG" "$DBGP" 'val unusedDebugSym = 1'
B23EUSE="app/src/main/java/com/saschl/cameragps/debug/MainCatchEof.kt"
kt "$RB23E" "$B23EUSE" "$DBGP" \
  'val incomplete = try { 1 } catch (e: Exception) { 2 } catch (3)'
guard "$RB23E" --strict
WORK_RC=$RC
commit "$RB23E" "fixture b3b23-catch-eof"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB23E" "$GUARD" --git-ref HEAD --strict >"$TMP/b23eref_out" 2>"$TMP/b23eref_err" || REF_RC=$?
check "B3-B23 文件末尾未闭合 catch (3) 独立健壮性用例在双入口均正常通过（退出 0）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$WORK_RC" "$REF_RC"

check "变异 129 改动了守卫（仅撤销 catch 循环里的 after_p >= total 越界检查，保留其余全部条件）" \
  mutate "$TMP/mut129" \
  '/^def skip_try_body/,/^def /s/if after_p >= total or tokens\[after_p\]\[0\] != "{":/if tokens[after_p][0] != "{":/'
BIN="$TMP/mut129/architecture_guard.sh" guard "$RB23E" --strict
BIN=
check "变异 129 被发现：catch 循环末尾 catch (3) 单独触发 IndexError 退出 2" rc_err 2 "IndexError: list index out of range"

RB24B=$(new_repo b3b24-boundaries)
register "$RB24B"
kt "$RB24B" "$DBG" "$DBGP" \
  'val open = 1' \
  'val private = 2' \
  'fun constructor(): Int = 1' \
  'fun init(f: () -> Int): Int = f()' \
  'val debugTopAfterPrivateSrc = 3' \
  'val vPrivSrc = private' \
  'fun debugAfterPrivVal(): Int = 4'
B24BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB324Bounds.kt"
kt "$RB24B" "$B24BUSE" "$DBGP" \
  'infix fun Int.choose(other: Int): Int = other' \
  'class CInitNullable(debugProbe: Int) {' \
  '  val o1: List<Int>?' \
  '  init { o1 = listOf(debugProbe) }' \
  '}' \
  'class CCtorGeneric {' \
  '  val o2: List<Int>' \
  '  constructor(debugProbe: Int) { o2 = listOf(debugProbe) }' \
  '}' \
  'class CBounds(debugProbe: Int) {' \
  '  val n: Int = debugProbe' \
  '  val o3 = open' \
  '  constructor(debugProbe: Int, extra: Long) : this(debugProbe)' \
  '  val cBranch = if (true)' \
  '    constructor()' \
  '  else 0' \
  '  val iBranch = if (true)' \
  '    init { 1 }' \
  '  else 0' \
  '  val cInfix = 1 choose' \
  '    constructor()' \
  '}' \
  'val pInfix = 1 choose' \
  '  private' \
  'fun fAfterInfix(): Int = 1' \
  'val baseList: List<Int> = emptyList()' \
  'val baseStr: String? = "x"' \
  'val afterType = baseList as List<Int>' \
  'private' \
  'fun fAfterType(): Int = 1' \
  'val afterNullable = baseStr as String?' \
  'private fun fAfterNullable(): Int = 1' \
  'val afterBang = baseStr!!' \
  'private fun fAfterBang(): Int = 1' \
  'val afterSoft = open' \
  'private fun fAfterSoft(): Int = 1' \
  'val checkDebugPub = debugAfterPrivVal()'
guard "$RB24B" --strict
WORK_RC=$RC
commit "$RB24B" "fixture b3b24-boundaries"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB24B" "$GUARD" --git-ref HEAD --strict >"$TMP/b24bref_out" 2>"$TMP/b24bref_err" || REF_RC=$?
cat > "$TMP/b24b_expected" <<EOF
R7 $B24BUSE:13 → $DBGP.open
R7 $B24BUSE:16 → $DBGP.constructor
R7 $B24BUSE:19 → $DBGP.init
R7 $B24BUSE:22 → $DBGP.constructor
R7 $B24BUSE:25 → $DBGP.private
R7 $B24BUSE:36 → $DBGP.open
R7 $B24BUSE:38 → $DBGP.debugAfterPrivVal
EOF
check "B3-B24 边界夹具：跨行条件分支/中缀右操作数/debugTopAfterPrivate 精准命中 7 条，>?/!!/open 之后真实成员与 private fun 零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b24b_expected" "$TMP/out" "$TMP/b24bref_out"

check "变异 136 改动了守卫（skip_expression_term 退回拒绝可见性修饰符操作数）" \
  mutate "$TMP/mut136" \
  '/^def skip_expression_term/,/^def /s/elif is_identifier(token) and token not in KOTLIN_HARD_KEYWORDS:/elif is_identifier(token) and token not in KOTLIN_HARD_KEYWORDS and not _is_visibility_modifier_at(tokens, index):/'
BIN="$TMP/mut136/architecture_guard.sh" guard "$RB24B" --strict
BIN=
grep -vE ":25 " "$TMP/b24b_expected" > "$TMP/mut136_expected"
check "变异 136 被发现：第 25 行跨行中缀右操作数 private 漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut136_expected" "$TMP/out"

check "变异 137 改动了守卫（in_active_expr 恒假：退回不校验活跃表达式范围）" \
  mutate "$TMP/mut137" \
  's/return check_idx < expr_end_by_depth.get(brace_depth, -1)/return False/'
BIN="$TMP/mut137/architecture_guard.sh" guard "$RB24B" --strict
BIN=
grep -vE ":16 |:19 |:22 |:25 " "$TMP/b24b_expected" > "$TMP/mut137_expected"
check "变异 137 被发现：取消活跃表达式判定导致第 16/19/22/25 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut137_expected" "$TMP/out"

check "变异 138 改动了守卫（退回仅按 ?/>/!! 与无界回扫判声明边界）" \
  mutate "$TMP/mut138" \
  's/    "as", "is", "in", "return", "throw", "else", "!", "?:", "..", "..<",/    "as", "is", "in", "return", "throw", "else", "!", "?", "?:", "..", "..<",/' \
  's/_NON_DECL_BEFORE_MODIFIER = _CONTINUATION_BEFORE_DECL.*/_NON_DECL_BEFORE_MODIFIER = frozenset()/' \
  '/^def _starts_declaration_at/,/^def _is_visibility_modifier_at/s/_, hdr_start = _preceding_modifier_scan(tokens, index, min_index=min_index)/_, hdr_start = _preceding_modifier_scan(tokens, index, min_index=0)/' \
  '/^def _starts_declaration_at/,/^def _is_visibility_modifier_at/s/if prev_tok == "!" and hdr_start >= min_index + 2 and tokens\[hdr_start - 2\]\[0\] == "!" and _is_tight_op(tokens, hdr_start - 1):/if False:/' \
  's/def mark_stmt_end(pos):/def mark_stmt_end(pos):\n        return/'
BIN="$TMP/mut138/architecture_guard.sh" guard "$RB24B" --strict
BIN=
{ cat "$TMP/b24b_expected"
  echo "R7 $B24BUSE:5 → $DBGP.init"
  echo "R7 $B24BUSE:9 → $DBGP.constructor"
  echo "R7 $B24BUSE:14 → $DBGP.constructor"
  echo "R7 $B24BUSE:30 → $DBGP.private"
  echo "R7 $B24BUSE:33 → $DBGP.private"
  echo "R7 $B24BUSE:35 → $DBGP.private"
  echo "R7 $B24BUSE:37 → $DBGP.private"
} | sort -t: -k2,2n -s > "$TMP/mut138_expected"
check "变异 138 被发现：>?/!!/open 之后的真实 init/constructor/private fun 全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut138_expected" "$TMP/out"

RB24C=$(new_repo b3b24-containers)
register "$RB24C"
kt "$RB24C" "$DBG" "$DBGP" \
  'fun get(): Int = 1' \
  'fun set(x: Int) {}' \
  'fun init(f: () -> Unit) { f() }' \
  'fun debugProbe(x: Int) {}'
B24CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB324Containers.kt"
kt "$RB24C" "$B24CUSE" "$DBGP" \
  'interface IAcc {' \
  '  val a: Int' \
  '    get() = 1' \
  '  var b: Int' \
  '    get(): Int = 1' \
  '    set(debugProbe) { require(debugProbe > 0) }' \
  '  var c: Int' \
  '    get() = 1' \
  '    set(private) = println(private)' \
  '}' \
  'enum class EAcc {' \
  '  FIRST {' \
  '    init { println("enum init") }' \
  '    val x: Int' \
  '      get() = 1' \
  '    var y = 1' \
  '      set(debugProbe) { field = debugProbe }' \
  '  };' \
  '  val memberVal = 1' \
  '}' \
  'fun makeAnon() = object : IAcc {' \
  '  init { println("anon init") }' \
  '  override val a: Int' \
  '    get() = 2' \
  '  override var b: Int' \
  '    get(): Int = 2' \
  '    set(debugProbe) { println(debugProbe) }' \
  '  override var c: Int' \
  '    get() = 2' \
  '    set(value) {}' \
  '}' \
  'fun localContrast() {' \
  '  val a = 1' \
  '  get()' \
  '  var b = 1' \
  '  set(2)' \
  '}'
guard "$RB24C" --strict
WORK_RC=$RC
commit "$RB24C" "fixture b3b24-containers"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB24C" "$GUARD" --git-ref HEAD --strict >"$TMP/b24cref_out" 2>"$TMP/b24cref_err" || REF_RC=$?
cat > "$TMP/b24c_expected" <<EOF
R7 $B24CUSE:35 → $DBGP.get
R7 $B24CUSE:37 → $DBGP.set
EOF
check "B3-B24 容器作用域夹具：接口/枚举项/匿名 object 的真实 init 与访问器零误报且函数内局部 get()/set(2) 精准命中第 35/37 行（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b24c_expected" "$TMP/out" "$TMP/b24cref_out"

check "变异 139 改动了守卫（撤销匿名 object 的容器标记，复现独立复审单点变异）" \
  mutate "$TMP/mut139" \
  's/brace_owners\[obj_end\] = "object"/pass/'
BIN="$TMP/mut139/architecture_guard.sh" guard "$RB24C" --strict
BIN=
{ cat "$TMP/b24c_expected"
  echo "R7 $B24CUSE:23 → $DBGP.init"
  echo "R7 $B24CUSE:25 → $DBGP.get"
  echo "R7 $B24CUSE:27 → $DBGP.get"
  echo "R7 $B24CUSE:28 → $DBGP.debugProbe"
  echo "R7 $B24CUSE:28 → $DBGP.debugProbe"
  echo "R7 $B24CUSE:28 → $DBGP.set"
  echo "R7 $B24CUSE:30 → $DBGP.get"
  echo "R7 $B24CUSE:31 → $DBGP.set"
} | sort -t: -k2,2n -s > "$TMP/mut139_expected"
check "变异 139 被发现：匿名 object 的 init 与访问器全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut139_expected" "$TMP/out"

check "变异 140 改动了守卫（撤销 interface 与 enum_entry 容器标记）" \
  mutate "$TMP/mut140" \
  's/if tok in ("class", "interface", "object")/if tok in ("class", "object")/' \
  's/brace_owners\[brace_idx\] = "enum_entry"/pass/'
BIN="$TMP/mut140/architecture_guard.sh" guard "$RB24C" --strict
BIN=
{ cat "$TMP/b24c_expected"
  echo "R7 $B24CUSE:4 → $DBGP.get"
  echo "R7 $B24CUSE:6 → $DBGP.get"
  echo "R7 $B24CUSE:7 → $DBGP.debugProbe"
  echo "R7 $B24CUSE:7 → $DBGP.debugProbe"
  echo "R7 $B24CUSE:7 → $DBGP.set"
  echo "R7 $B24CUSE:9 → $DBGP.get"
  echo "R7 $B24CUSE:10 → $DBGP.set"
  echo "R7 $B24CUSE:14 → $DBGP.init"
  echo "R7 $B24CUSE:16 → $DBGP.get"
  echo "R7 $B24CUSE:18 → $DBGP.debugProbe"
  echo "R7 $B24CUSE:18 → $DBGP.debugProbe"
  echo "R7 $B24CUSE:18 → $DBGP.set"
} | sort -t: -k2,2n -s > "$TMP/mut140_expected"
check "变异 140 被发现：接口与枚举项中的 init 与访问器全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut140_expected" "$TMP/out"

RB24S=$(new_repo b3b24-expr-setter)
register "$RB24S"
kt "$RB24S" "$DBG" "$DBGP" \
  'val private = Unit' \
  'val debugProbe = 1'
B24SUSE="app/src/main/java/com/saschl/cameragps/debug/UseB324Setter.kt"
kt "$RB24S" "$B24SUSE" "$DBGP" \
  'class CSetterScope {' \
  '  var v1 = Unit' \
  '    set(private) = private' \
  '  val leakPriv = private' \
  '  var v2 = 0' \
  '    set(debugProbe: Int) = require(debugProbe > 0)' \
  '  val leakProbe = debugProbe' \
  '}'
guard "$RB24S" --strict
WORK_RC=$RC
commit "$RB24S" "fixture b3b24-expr-setter"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB24S" "$GUARD" --git-ref HEAD --strict >"$TMP/b24sref_out" 2>"$TMP/b24sref_err" || REF_RC=$?
cat > "$TMP/b24s_expected" <<EOF
R7 $B24SUSE:5 → $DBGP.private
R7 $B24SUSE:8 → $DBGP.debugProbe
EOF
check "B3-B24 表达式 setter 参数作用域：set(private) = private 与 set(debugProbe: Int) = ... 均遮蔽，后续属性不外溢精准命中第 5/8 行（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b24s_expected" "$TMP/out" "$TMP/b24sref_out"

check "变异 141 改动了守卫（撤销表达式 setter 参数登记，保留其余全部逻辑）" \
  mutate "$TMP/mut141" \
  '/if is_property_scope:/,/prop_owner = container_entry()/s/expr_fun_at\[body_pos\] = .*/expr_fun_at[body_pos] = (set(), body_end, ext_rec_key, {}, set(), {})/'
BIN="$TMP/mut141/architecture_guard.sh" guard "$RB24S" --strict
BIN=
{ cat "$TMP/b24s_expected"
  echo "R7 $B24SUSE:4 → $DBGP.private"
  echo "R7 $B24SUSE:7 → $DBGP.debugProbe"
} | sort -t: -k2,2n -s > "$TMP/mut141_expected"
check "变异 141 被发现：表达式 setter 第 4/7 行参数作用域丢失导致误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut141_expected" "$TMP/out"

check "变异 142 改动了守卫（expr_fun 见到修饰符字样即提前出栈，重现 set(private) = private 提前丢遮蔽）" \
  mutate "$TMP/mut142" \
  '/scope_stack\[-1\]\["kind"\] == "expr_fun"/,/break/s/if tok in ("}", ";") or index >= scope_stack\[-1\]\["end"\]:/if tok in ("}", ";") or index >= scope_stack[-1]["end"] or ((not delim_stack or delim_stack[-1] == "{") and tokens[index][0] in DECLARATION_MODIFIERS):/'
BIN="$TMP/mut142/architecture_guard.sh" guard "$RB24S" --strict
BIN=
{ cat "$TMP/b24s_expected"
  echo "R7 $B24SUSE:4 → $DBGP.private"
} | sort -t: -k2,2n -s > "$TMP/mut142_expected"
check "变异 142 被发现：set(private) = private 第 4 行提前丢参数遮蔽" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut142_expected" "$TMP/out"

RB25L=$(new_repo b3b25-literals)
register "$RB25L"
kt "$RB25L" "$DBG" "$DBGP" \
  'val private = 1' \
  'fun constructor(): Boolean = true' \
  'fun init(f: () -> Boolean): Boolean = f()' \
  'val debugProbe = 2' \
  'infix fun Boolean.consume(x: Int) {}' \
  'val hiddenDbg = true to private' \
  'fun exposedFromLit() = 3'
B25LUSE="app/src/main/java/com/saschl/cameragps/debug/UseB325Literals.kt"
kt "$RB25L" "$B25LUSE" "$DBGP" \
  'class CLiteralExpr {' \
  '  val a = true && if (true)' \
  '    constructor()' \
  '  else false' \
  '  val b = false || if (true)' \
  '    init { true }' \
  '  else false' \
  '  val c = null ?: if (true)' \
  '    constructor()' \
  '  else false' \
  '  var s = 0' \
  '    set(debugProbe) = true consume debugProbe' \
  '  val leak = debugProbe' \
  '  val out = exposedFromLit()' \
  '}'
guard "$RB25L" --strict
WORK_RC=$RC
commit "$RB25L" "fixture b3b25-literals"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB25L" "$GUARD" --git-ref HEAD --strict >"$TMP/b25lref_out" 2>"$TMP/b25lref_err" || REF_RC=$?
cat > "$TMP/b25l_expected" <<EOF
R7 $B25LUSE:4 → $DBGP.constructor
R7 $B25LUSE:7 → $DBGP.init
R7 $B25LUSE:10 → $DBGP.constructor
R7 $B25LUSE:14 → $DBGP.debugProbe
R7 $B25LUSE:15 → $DBGP.exposedFromLit
EOF
check "B3-B25 字面量 true/false/null 活跃表达式与 debug 边界精确命中 5 条，setter 内 debugProbe 零误报（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b25l_expected" "$TMP/out" "$TMP/b25lref_out"

check "变异 143 改动了守卫（skip_expression_term 撤销 true/false/null 操作数放行）" \
  mutate "$TMP/mut143" \
  '/^def skip_expression_term/,/^def /s/elif token in ("true", "false", "null"):/elif False:/'
BIN="$TMP/mut143/architecture_guard.sh" guard "$RB25L" --strict
BIN=
{ echo "R7 $B25LUSE:13 → $DBGP.debugProbe"
  echo "R7 $B25LUSE:14 → $DBGP.debugProbe"
} > "$TMP/mut143_expected"
check "变异 143 被发现：true/false/null 截断表达式导致第 4/7/10 行与 exposedFromLit 漏报且 setter 内第 13 行误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut143_expected" "$TMP/out"

RB25D=$(new_repo b3b25-debug-acc)
register "$RB25D"
kt "$RB25D" "$DBG" "$DBGP" \
  'val private = 1' \
  'infix fun Int.choose(other: Int): Int = other' \
  'infix fun Int.chooseUnit(other: Int): Unit {}' \
  'val srcGet: Int' \
  '  get() = 1 choose' \
  '    private' \
  'fun exposedAfterGetter() = 2' \
  'var srcSet: Int = 0' \
  '  set(v) = 1 chooseUnit' \
  '    private' \
  'fun exposedAfterSetter() = 3' \
  'var srcPriv: Int = 0' \
  '  get() = 1' \
  'private fun hiddenAfterGetter() = 4'
B25DUSE="app/src/main/java/com/saschl/cameragps/debug/UseB325DebugAcc.kt"
kt "$RB25D" "$B25DUSE" "$DBGP" \
  'val a = exposedAfterGetter()' \
  'val b = exposedAfterSetter()'
guard "$RB25D" --strict
WORK_RC=$RC
commit "$RB25D" "fixture b3b25-debug-acc"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB25D" "$GUARD" --git-ref HEAD --strict >"$TMP/b25dref_out" 2>"$TMP/b25dref_err" || REF_RC=$?
cat > "$TMP/b25d_expected" <<EOF
R7 $B25DUSE:2 → $DBGP.exposedAfterGetter
R7 $B25DUSE:3 → $DBGP.exposedAfterSetter
EOF
check "B3-B25 debug 源表达访问器含跨行 infix private 时，后续公开函数准确命中且真实 private 函数维持隐藏（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b25d_expected" "$TMP/out" "$TMP/b25dref_out"

check "变异 144 改动了守卫（parse_declarations 撤销属性访问器边界登记）" \
  mutate "$TMP/mut144" \
  '/^def parse_declarations/,/^def /s/accessors, _ = _scan_property_accessors(tokens, prop_end)/accessors = ()/'
BIN="$TMP/mut144/architecture_guard.sh" guard "$RB25D" --strict
BIN=
check "变异 144 被发现：debug 访问器漏声明边界导致 exposedAfterGetter 与 exposedAfterSetter 全部漏报" rc_out 0 "$PASS"

RB25E=$(new_repo b3b25-enum-anon-members)
register "$RB25E"
kt "$RB25E" "$DBG" "$DBGP" \
  'fun get(x: Int) = x' \
  'val debugProbe = 0' \
  'const val debugAnnArg = 1'
B25EUSE="app/src/main/java/com/saschl/cameragps/debug/UseB325EnumAnon.kt"
kt "$RB25E" "$B25EUSE" "$DBGP" \
  '@Target(AnnotationTarget.FIELD) annotation class Ann(val n: Int = 0)' \
  'enum class ESoft(val v: Int) {' \
  '  @Ann(debugAnnArg) get(1) { val x: Int get() = 1 },' \
  '  Other(get(2)),' \
  '  EntryMember(3) {' \
  '    val debugProbe = 1' \
  '    val x = debugProbe' \
  '  }' \
  '}' \
  'private val objAnon = object {' \
  '  fun y() = debugProbe' \
  '  val debugProbe = 2' \
  '}' \
  'val outside = debugProbe'
guard "$RB25E" --strict
WORK_RC=$RC
commit "$RB25E" "fixture b3b25-enum-anon-members"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB25E" "$GUARD" --git-ref HEAD --strict >"$TMP/b25eref_out" 2>"$TMP/b25eref_err" || REF_RC=$?
cat > "$TMP/b25e_expected" <<EOF
R7 $B25EUSE:4 → $DBGP.debugAnnArg
R7 $B25EUSE:5 → $DBGP.get
R7 $B25EUSE:15 → $DBGP.debugProbe
EOF
check "B3-B25 枚举项名 get 零误报且注解实参/构造实参分别命中，枚举项与匿名 object 成员前向遮蔽生效、对象外恢复命中（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b25e_expected" "$TMP/out" "$TMP/b25eref_out"

check "B3-B25/B3-B26 匿名对象与枚举项内的直接 inner class 不泄漏进顶层/外层 all_types，分号后具名成员类型仍保留" \
  python3 -c '
import sys; sys.path.insert(0, "scripts")
import architecture_guard as ag
src = "\n".join([
  "package com.saschl.cameragps.debug",
  "class Host {",
  "  private val o = object { inner class DebugType }",
  "}",
  "enum class ESoft(val v: Int) {",
  "  EntryMember(1) { inner class DebugType };",
  "  class Stable",
  "}",
])
decls = ag.analyze("app/src/main", "T.kt", src).declarations
assert decls.all_types == ["Host", "ESoft", "ESoft.Stable"], f"unexpected all_types: {decls.all_types}"
'

check "变异 145 改动了守卫（枚举项名不写入 decl_name_indices）" \
  mutate "$TMP/mut145" \
  '/_on_ref_enum_entry/,/step_kind = _step_enum_entries/s/decl_name_indices\.add(name_idx)/pass/'
BIN="$TMP/mut145/architecture_guard.sh" guard "$RB25E" --strict
BIN=
{ cat "$TMP/b25e_expected"; echo "R7 $B25EUSE:4 → $DBGP.get"; } | sort -t: -k2,2n -s > "$TMP/mut145_expected"
check "变异 145 被发现：带注解枚举项名 get 被误扫为裸函数调用" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut145_expected" "$TMP/out"

check "变异 146 改动了守卫（parse_declarations 退回将枚举项与匿名对象压入 None）" \
  mutate "$TMP/mut146" \
  '/^def parse_declarations/,/^def /s/elif index in anon_member_braces:/elif False:/'
BIN="$TMP/mut146/architecture_guard.sh" guard "$RB25E" --strict
BIN=
{ cat "$TMP/b25e_expected"
  echo "R7 $B25EUSE:7 → $DBGP.debugProbe"
  echo "R7 $B25EUSE:8 → $DBGP.debugProbe"
  echo "R7 $B25EUSE:12 → $DBGP.debugProbe"
  echo "R7 $B25EUSE:13 → $DBGP.debugProbe"
} | sort -t: -k2,2n -s > "$TMP/mut146_expected"
check "变异 146 被发现：枚举项与匿名对象成员未装入作用域导致声明、前向引用及成员引用全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut146_expected" "$TMP/out"

RB25F=$(new_repo b3b25-anon-fun-setter)
register "$RB25F"
kt "$RB25F" "$DBG" "$DBGP" \
  'val debugProbe = 0'
B25FUSE="app/src/main/java/com/saschl/cameragps/debug/UseB325AnonFunSetter.kt"
kt "$RB25F" "$B25FUSE" "$DBGP" \
  'infix fun Int.applyIt(fn: (Int) -> Unit) = fn(this)' \
  'class CAnonFunSetter {' \
  '  var v1 = 0' \
  '    set(debugProbe) = fun() { println(debugProbe) }.invoke()' \
  '  var v2 = 0' \
  '    set(debugProbe) = 1 applyIt fun(n: Int) { println(n + debugProbe) }' \
  '  val fSelf = fun(debugProbe: Int) { println(debugProbe) }' \
  '  val after = debugProbe' \
  '}'
guard "$RB25F" --strict
WORK_RC=$RC
commit "$RB25F" "fixture b3b25-anon-fun-setter"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB25F" "$GUARD" --git-ref HEAD --strict >"$TMP/b25fref_out" 2>"$TMP/b25fref_err" || REF_RC=$?
cat > "$TMP/b25f_expected" <<EOF
R7 $B25FUSE:9 → $DBGP.debugProbe
EOF
check "B3-B25 表达式 setter 匿名函数体与中缀匿名函数参数均保持遮蔽且不外溢至第 9 行（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b25f_expected" "$TMP/out" "$TMP/b25fref_out"

check "变异 147 改动了守卫（skip_expression_term 撤销匿名函数 fun 消费）" \
  mutate "$TMP/mut147" \
  '/^def skip_expression_term/,/^def /s/elif token == "fun" and not (index + 1 < total and tokens\[index + 1\]\[0\] == "interface"):/elif False:/'
BIN="$TMP/mut147/architecture_guard.sh" guard "$RB25F" --strict
BIN=
{ echo "R7 $B25FUSE:5 → $DBGP.debugProbe"
  echo "R7 $B25FUSE:7 → $DBGP.debugProbe"
  cat "$TMP/b25f_expected"
} > "$TMP/mut147_expected"
check "变异 147 被发现：直接与中缀匿名函数形式 setter 提前丢失第 5/7 行参数作用域" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut147_expected" "$TMP/out"

check "变异 148 改动了守卫（declared_member 撤销匿名函数参数表预判，错把 fun(debugProbe: Int) 当接收者）" \
  mutate "$TMP/mut148" \
  '/^def declared_member/,/^def /s/if probe >= total or tokens\[probe\]\[0\] not in ("->", "\."):/if False:/'
BIN="$TMP/mut148/architecture_guard.sh" guard "$RB25F" --strict
BIN=
{ echo "R7 $B25FUSE:8 → $DBGP.debugProbe"
  cat "$TMP/b25f_expected"
} > "$TMP/mut148_expected"
check "变异 148 被发现：匿名函数 fun(debugProbe: Int) 丢失第 8 行自身参数遮蔽" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut148_expected" "$TMP/out"

RB26A=$(new_repo b3b26-anon-parens-defaults)
register "$RB26A"
kt "$RB26A" "$DBG" "$DBGP" \
  'val debugProbe = 0' \
  'class DebugType'
B26AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB326Anon.kt"
kt "$RB26A" "$B26AUSE" "$DBGP" \
  'private fun hold(value: Any) = value' \
  'private val oInCall = hold(object {' \
  '  fun read() = debugProbe' \
  '  val debugProbe = 2' \
  '})' \
  'private val oInParen = (object {' \
  '  val typed: DebugType? = null' \
  '  val debugProbe = 3' \
  '})' \
  'private fun takeDef(value: Any = object {' \
  '  fun read() = debugProbe' \
  '  val debugProbe = 4' \
  '}) = value' \
  'class HostDef(private val value: Any = object {' \
  '  fun read() = debugProbe' \
  '  val debugProbe = 5' \
  '})' \
  'enum class ECallAnon(val v: Any) {' \
  '  FIRST(hold(object {' \
  '    fun read() = debugProbe' \
  '    val debugProbe = 6' \
  '  }))' \
  '}' \
  'fun whenContrast(cond: Int) {' \
  '  when (val debugProbe = cond) { else -> println(debugProbe) }' \
  '  println(debugProbe)' \
  '}' \
  'val outsideAnon = debugProbe'
guard "$RB26A" --strict
WORK_RC=$RC
commit "$RB26A" "fixture b3b26-anon-parens-defaults"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB26A" "$GUARD" --git-ref HEAD --strict >"$TMP/b26aref_out" 2>"$TMP/b26aref_err" || REF_RC=$?
cat > "$TMP/b26a_expected" <<EOF
R7 $B26AUSE:8 → $DBGP.DebugType
R7 $B26AUSE:27 → $DBGP.debugProbe
R7 $B26AUSE:29 → $DBGP.debugProbe
EOF
check "B3-B26 实参/括号/枚举实参/函数与主构造器默认值内匿名对象成员遮蔽生效，when(val) 对照、DebugType 与外部引用精确命中 3 条（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b26a_expected" "$TMP/out" "$TMP/b26aref_out"

check "变异 149 改动了守卫（val/var 退回按全局 paren_depth > 0 过滤）" \
  mutate "$TMP/mut149" \
  's/if paren_depth > paren_floor_stack\[-1\]:/if paren_depth > 0:/'
BIN="$TMP/mut149/architecture_guard.sh" guard "$RB26A" --strict
BIN=
{ cat "$TMP/b26a_expected"
  for ln in 4 5 9 12 13 16 17 21 22; do echo "R7 $B26AUSE:$ln → $DBGP.debugProbe"; done
} | sort -t: -k2,2n -s > "$TMP/mut149_expected"
check "变异 149 被发现：实参、括号、枚举实参与默认值内匿名对象成员第 4/5/9/12/13/16/17/21/22 行全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut149_expected" "$TMP/out"

check "变异 150 改动了守卫（fun 与 class 重新跳过参数表与类头默认值表达式）" \
  mutate "$TMP/mut150" \
  '/^def parse_declarations/,/^def /s/index = cursor  # 继续扫描参数默认值与委托表达式里的匿名对象，类体 { 在 class_body_meta 到达时再压栈/index = header_end/' \
  '/^def parse_declarations/,/^def /s/sig_pos = end/index = end; sig_pos = end/'
BIN="$TMP/mut150/architecture_guard.sh" guard "$RB26A" --strict
BIN=
{ cat "$TMP/b26a_expected"
  for ln in 12 13 16 17; do echo "R7 $B26AUSE:$ln → $DBGP.debugProbe"; done
} | sort -t: -k2,2n -s > "$TMP/mut150_expected"
check "变异 150 被发现：函数与主构造器默认值内匿名对象成员第 12/13/16/17 行全部误报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut150_expected" "$TMP/out"

RB26E=$(new_repo b3b26-enum-scopes)
register "$RB26E"
kt "$RB26E" "$DBG" "$DBGP" \
  'val get = 0' \
  'fun get(x: Int) = x' \
  'const val debugProbe = 1' \
  'val private = 2'
B26EUSE="app/src/main/java/com/saschl/cameragps/debug/UseB326EnumScopes.kt"
kt "$RB26E" "$B26EUSE" "$DBGP" \
  'annotation class EAnn(val v: Int)' \
  'enum class EValueAndHeader(val n: Int) {' \
  '  @EAnn(debugProbe) get(1),' \
  '  Other(get(2)),' \
  '  WithCtor(debugProbe),' \
  '  EntryBody(3) { fun read() = debugProbe };' \
  '  val debugProbe = 5' \
  '  fun entry() = get' \
  '  fun external() = get(3)' \
  '}' \
  'enum class ESoftPriv {' \
  '  private, Other;' \
  '  fun v() = private' \
  '}' \
  'enum class EHeaderBare(val n: Any) {' \
  '  Pick(0),' \
  '  BareRef(Pick)' \
  '}' \
  'val outsideGet = get' \
  'val outsideProbe = debugProbe' \
  'val outsidePriv = private'
# 在 DBG 补一个 Pick 常量供 EHeaderBare 对照（不与上面的 enum 成员名冲突）
kt "$RB26E" "$DBG" "$DBGP" \
  'val get = 0' \
  'fun get(x: Int) = x' \
  'const val debugProbe = 1' \
  'val private = 2' \
  'const val Pick = 5'
guard "$RB26E" --strict
WORK_RC=$RC
commit "$RB26E" "fixture b3b26-enum-scopes"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB26E" "$GUARD" --git-ref HEAD --strict >"$TMP/b26eref_out" 2>"$TMP/b26eref_err" || REF_RC=$?
cat > "$TMP/b26e_expected" <<EOF
R7 $B26EUSE:4 → $DBGP.debugProbe
R7 $B26EUSE:5 → $DBGP.get
R7 $B26EUSE:6 → $DBGP.debugProbe
R7 $B26EUSE:10 → $DBGP.get
R7 $B26EUSE:20 → $DBGP.get
R7 $B26EUSE:21 → $DBGP.debugProbe
R7 $B26EUSE:22 → $DBGP.private
EOF
check "B3-B26 枚举常量值读取(entry/private/BareRef)零误报、同名调用(Other/external)与项头注解/构造实参(未被实例成员遮蔽)精准命中 7 条（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b26e_expected" "$TMP/out" "$TMP/b26eref_out"

check "变异 151a 改动了守卫（仅取消枚举项头分支的常量值遮蔽，保持项体分支不变）" \
  mutate "$TMP/mut151a" \
  '/if entry\.get("in_enum_entries")/,/elif receiver_cut/s/if enum_value or _matches_arity(call_spec, entry\.get("enum_invoke_arities", ())):/if _matches_arity(call_spec, entry.get("enum_invoke_arities", ())):/'
BIN="$TMP/mut151a/architecture_guard.sh" guard "$RB26E" --strict
BIN=
{ cat "$TMP/b26e_expected"
  echo "R7 $B26EUSE:18 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut151a_expected"
check "变异 151a 被发现：工作区项头裸名引用第 18 行 BareRef(Pick) 误报且其余保持" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut151a_expected" "$TMP/out"
REF151A_RC=0
ARCHITECTURE_GUARD_ROOT="$RB26E" "$TMP/mut151a/architecture_guard.sh" --git-ref HEAD --strict >"$TMP/mut151a_ref_out" 2>"$TMP/mut151a_ref_err" || REF151A_RC=$?
check "变异 151a 的 --git-ref 入口同样精确新增第 18 行" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$REF151A_RC" "$TMP/mut151a_expected" "$TMP/mut151a_ref_out"

check "变异 151b 改动了守卫（仅取消枚举体分支的常量值遮蔽，保持项头分支不变）" \
  mutate "$TMP/mut151b" \
  '/^    def is_shadowed/,/^    def container_entry/{/^            else:/,/if entry\.get("cuts_outer_receiver")/s/if enum_value or _matches_arity(call_spec, entry\.get("enum_invoke_arities", ())):/if _matches_arity(call_spec, entry.get("enum_invoke_arities", ())):/;}'
BIN="$TMP/mut151b/architecture_guard.sh" guard "$RB26E" --strict
BIN=
{ cat "$TMP/b26e_expected"
  echo "R7 $B26EUSE:9 → $DBGP.get"
  echo "R7 $B26EUSE:14 → $DBGP.private"
} | sort -t: -k2,2n -s > "$TMP/mut151b_expected"
check "变异 151b 被发现：枚举体内常量值读取第 9 行 entry()=get 与第 14 行 private 误报且项头第 18 行保持零误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut151b_expected" "$TMP/out"
REF151B_RC=0
ARCHITECTURE_GUARD_ROOT="$RB26E" "$TMP/mut151b/architecture_guard.sh" --git-ref HEAD --strict >"$TMP/mut151b_ref_out" 2>"$TMP/mut151b_ref_err" || REF151B_RC=$?
check "变异 151b 的 --git-ref 入口同样精确新增第 9/14 行" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$REF151B_RC" "$TMP/mut151b_expected" "$TMP/mut151b_ref_out"

check "变异 152 改动了守卫（枚举常量头区不再隔离枚举实例成员遮蔽）" \
  mutate "$TMP/mut152" \
  '/^def bare_references/,/^def /s/if entry\.get("in_enum_entries") and (direct_child is None or direct_child\["kind"\] != "enum_entry"):/if False:/'
BIN="$TMP/mut152/architecture_guard.sh" guard "$RB26E" --strict
BIN=
grep -vE ":4 |:6 " "$TMP/b26e_expected" > "$TMP/mut152_expected"
check "变异 152 被发现：枚举项注解第 4 行与构造实参第 6 行真实 debugProbe 全部漏报" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut152_expected" "$TMP/out"

RB26T=$(new_repo b3b26-alltypes-filter)
register "$RB26T"
kt "$RB26T" "$DBG" "$DBGP" \
  'class DebugType'
B26TUSE="app/src/main/java/com/saschl/cameragps/debug/UseB326AllTypes.kt"
kt "$RB26T" "$B26TUSE" "$DBGP" \
  'class Host {' \
  '  private val o = object {' \
  '    inner class DebugType' \
  '    fun f(): DebugType? = null' \
  '  }' \
  '}' \
  'enum class EWithInner {' \
  '  FIRST {' \
  '    inner class DebugType' \
  '    fun f(): DebugType? = null' \
  '  };' \
  '  class Stable' \
  '}' \
  'val outside: DebugType? = null'
guard "$RB26T" --strict
WORK_RC=$RC
commit "$RB26T" "fixture b3b26-alltypes-filter"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB26T" "$GUARD" --git-ref HEAD --strict >"$TMP/b26tref_out" 2>"$TMP/b26tref_err" || REF_RC=$?
cat > "$TMP/b26t_expected" <<EOF
R7 $B26TUSE:15 → $DBGP.DebugType
EOF
check "B3-B26 匿名对象与枚举项直接 inner class 局部遮蔽零误报且容器外第 15 行精确命中（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b26t_expected" "$TMP/out" "$TMP/b26tref_out"

check "变异 153 改动了守卫（all_types 撤掉匿名成员 owner[0] is not None 过滤，其余逻辑保持不变）" \
  mutate "$TMP/mut153" \
  's/if is_type and all(owner is not None and owner\[0\] is not None for owner in stack):/if is_type and all(owner is not None for owner in stack):/'
python3 -c '
import sys; sys.path.insert(0, "'"$TMP/mut153"'")
import architecture_guard as ag
src = open("'"$RB26T/$B26TUSE"'").read()
at = ag.analyze("app/src/main", "'"$B26TUSE"'", src).declarations.all_types
assert "Host.DebugType" in at and "EWithInner.DebugType" in at, f"expected leak in all_types, got {at}"
'
check "变异 153 被发现：撤掉 owner[0] is not None 立即导致 Host.DebugType 与 EWithInner.DebugType 泄漏进 all_types" [ "$?" -eq 0 ]

RB27H=$(new_repo b3b27-enum-nested-ann-lambda-outer)
register "$RB27H"
kt "$RB27H" "$DBG" "$DBGP" \
  'fun Marker(a: Int, b: Int) = a + b' \
  'val PairBox = 4' \
  'fun PairBox(a: Int) = a' \
  'val ObjMarker = 0' \
  'val WithComp = 0' \
  'annotation class LocalMark' \
  'annotation class Mark' \
  'fun pick(f: () -> Int) = f()' \
  'val probe = 0' \
  'class OutsideMarker'
B27HUSE="app/src/main/java/com/saschl/cameragps/debug/UseB327Combined.kt"
kt "$RB27H" "$B27HUSE" "$DBGP" \
  'annotation class AnnTag' \
  'annotation class AnnWrap(val v: Int)' \
  'enum class EHeadTypes(val n: Any?) {' \
  '  A(null as Marker?),' \
  '  B(Marker()),' \
  '  C(Marker(1)),' \
  '  D(Marker(1, 2)),' \
  '  F(PairBox),' \
  '  G(PairBox(1)),' \
  '  H(ObjMarker),' \
  '  J(WithComp),' \
  '  K(Marker::class),' \
  '  @LocalMark L(0);' \
  '  class Marker(val x: Int = 0)' \
  '  class PairBox(val a: Int, val b: Int)' \
  '  object ObjMarker' \
  '  class WithComp { companion object }' \
  '  annotation class LocalMark' \
  '}' \
  'enum class ELambdaCall {' \
  '  pick;' \
  '  fun read1() = pick label@{ 1 }' \
  '  fun read2() = pick @AnnTag { 1 }' \
  '  fun keep() = pick' \
  '}' \
  'enum class EHeadLambda(val x: Int) {' \
  '  pick(0),' \
  '  Other(pick label@{ 1 })' \
  '}' \
  'enum class EAnnNoParen {' \
  '  Mark;' \
  '  @Mark fun read() = Mark' \
  '}' \
  'enum class EAnnHeadNoParen {' \
  '  @Mark Mark' \
  '}' \
  'class HostStatic {' \
  '  val probe = 1' \
  '  companion object { val compProbe = 2 }' \
  '  enum class ENested(val n: Int) { A(probe), B(compProbe); val b = compProbe }' \
  '  enum class ENestedBody { A { fun read() = probe } }' \
  '}' \
  'object ObjHost {' \
  '  val probe = 1' \
  '  enum class EO(val n: Int) { A(probe) }' \
  '}' \
  'class HostInner {' \
  '  val probe = 1' \
  '  inner class In { fun read() = probe }' \
  '}' \
  'class HostSub {' \
  '  val probe = 1' \
  '  class Sub { fun read() = probe }' \
  '}' \
  'val outsideType: OutsideMarker? = null'
guard "$RB27H" --strict
WORK_RC=$RC
commit "$RB27H" "fixture b3b27-combined"
REF_RC=0
ARCHITECTURE_GUARD_ROOT="$RB27H" "$GUARD" --git-ref HEAD --strict >"$TMP/b27href_out" 2>"$TMP/b27href_err" || REF_RC=$?
cat > "$TMP/b27h_expected" <<EOF
R7 $B27HUSE:8 → $DBGP.Marker
R7 $B27HUSE:9 → $DBGP.PairBox
R7 $B27HUSE:10 → $DBGP.PairBox
R7 $B27HUSE:23 → $DBGP.pick
R7 $B27HUSE:24 → $DBGP.pick
R7 $B27HUSE:29 → $DBGP.pick
R7 $B27HUSE:33 → $DBGP.Mark
R7 $B27HUSE:36 → $DBGP.Mark
R7 $B27HUSE:41 → $DBGP.probe
R7 $B27HUSE:42 → $DBGP.probe
R7 $B27HUSE:54 → $DBGP.probe
R7 $B27HUSE:56 → $DBGP.OutsideMarker
EOF
check "B3-B27 项头嵌套类型/构造实参、尾随lambda标签注解、无括号注解与外层静态边界均精确命中 12 条（双入口均退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$WORK_RC" "$REF_RC" "$TMP/b27h_expected" "$TMP/out" "$TMP/b27href_out"

check "变异 154 改动了守卫（枚举常量头区取消嵌套类型与匹配构造检查）" \
  mutate "$TMP/mut154" \
  '/if entry\.get("in_enum_entries")/,/elif receiver_cut/s/if _static_classifier_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, expected_ref_fn):/if False:/'
BIN="$TMP/mut154/architecture_guard.sh" guard "$RB27H" --strict
BIN=
{ cat "$TMP/b27h_expected"
  echo "R7 $B27HUSE:5 → $DBGP.Marker"
  echo "R7 $B27HUSE:6 → $DBGP.Marker"
  echo "R7 $B27HUSE:7 → $DBGP.Marker"
  echo "R7 $B27HUSE:11 → $DBGP.ObjMarker"
  echo "R7 $B27HUSE:12 → $DBGP.WithComp"
  echo "R7 $B27HUSE:13 → $DBGP.Marker"
  echo "R7 $B27HUSE:14 → $DBGP.LocalMark"
} | sort -t: -k2,2n -s > "$TMP/mut154_expected"
check "变异 154 被发现：枚举项头嵌套类型转换/匹配构造/对象/伴生/::class/注解 第 5/6/7/11/12/13/14 行全部误报（其余保持）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut154_expected" "$TMP/out"

check "变异 155 改动了守卫（_parse_call_site 撤销标签与注解尾随 lambda 前缀跳过）" \
  mutate "$TMP/mut155" \
  '/^def _parse_call_site/,/^def /s/probe = _skip_trailing_lambda_prefix(tokens, cur)/probe = cur/'
BIN="$TMP/mut155/architecture_guard.sh" guard "$RB27H" --strict
BIN=
grep -vE ":(23|24|29) " "$TMP/b27h_expected" > "$TMP/mut155_expected"
check "变异 155 被发现：带标签与注解尾随 lambda 的同名调用第 23/24/29 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut155_expected" "$TMP/out"

check "变异 156 改动了守卫（普通语句级 @Ann 退回不标记 type_zone_end）" \
  mutate "$TMP/mut156" \
  's/if tok == "@" and index not in label_at_indices:/if tok == "@" and index < type_zone_end and index not in label_at_indices:/'
BIN="$TMP/mut156/architecture_guard.sh" guard "$RB27H" --strict
BIN=
{ grep -vE ":(33|36) " "$TMP/b27h_expected"
  echo "R7 $B27HUSE:14 → $DBGP.LocalMark"
} | sort -t: -k2,2n -s > "$TMP/mut156_expected"
check "变异 156 被发现：无括号注解 @Mark 第 33/36 行被同名枚举项吞掉且第 14 行 @LocalMark 误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut156_expected" "$TMP/out"

check "变异 157 改动了守卫（取消跨非 inner 边界的 outer 实例成员隔离）" \
  mutate "$TMP/mut157" \
  's/elif receiver_cut and kind in ("class", "interface"):/elif False:/'
BIN="$TMP/mut157/architecture_guard.sh" guard "$RB27H" --strict
BIN=
grep -vE ":(41|42|54) " "$TMP/b27h_expected" > "$TMP/mut157_expected"
check "变异 157 被发现：外层 Host 实例成员吞掉 ENested/ENestedBody/HostSub 第 41/42/54 行真实引用" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut157_expected" "$TMP/out"

RB27I1=$(new_repo b3b27-enum-invoke-match)
RB27I2=$(new_repo b3b27-enum-invoke-wrong-arity)
RB27I3=$(new_repo b3b27-enum-invoke-none)
for r_i in "$RB27I1" "$RB27I2" "$RB27I3"; do
  register "$r_i"
  kt "$r_i" "$DBG" "$DBGP" 'fun Pick() = 5'
done
B27IUSE="app/src/main/java/com/saschl/cameragps/debug/UseB327Invoke.kt"
kt "$RB27I1" "$B27IUSE" "$DBGP" \
  'enum class E {' \
  '  Pick;' \
  '  operator fun invoke() = 1' \
  '  fun read() = Pick()' \
  '}' \
  'val outside = Pick()'
kt "$RB27I2" "$B27IUSE" "$DBGP" \
  'enum class E {' \
  '  Pick;' \
  '  operator fun invoke(a: Int) = a' \
  '  fun read() = Pick()' \
  '}' \
  'val outside = Pick()'
kt "$RB27I3" "$B27IUSE" "$DBGP" \
  'enum class E {' \
  '  Pick;' \
  '  fun read() = Pick()' \
  '}' \
  'val outside = Pick()'
guard "$RB27I1" --strict; I1_W=$RC; cp "$TMP/out" "$TMP/i1_w"
commit "$RB27I1" "fixture b3b27-invoke-match"
I1_R=0; ARCHITECTURE_GUARD_ROOT="$RB27I1" "$GUARD" --git-ref HEAD --strict >"$TMP/i1_r" 2>"$TMP/i1_re" || I1_R=$?
printf 'R7 %s:7 → %s.Pick\n' "$B27IUSE" "$DBGP" >"$TMP/i1_expected"
check "B3-B27 相邻对照 1：枚举匹配 operator fun invoke() 时 Pick() 零误报且仅外部第 7 行命中（双入口退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$I1_W" "$I1_R" "$TMP/i1_expected" "$TMP/i1_w" "$TMP/i1_r"

guard "$RB27I2" --strict; I2_W=$RC; cp "$TMP/out" "$TMP/i2_w"
commit "$RB27I2" "fixture b3b27-invoke-wrong"
I2_R=0; ARCHITECTURE_GUARD_ROOT="$RB27I2" "$GUARD" --git-ref HEAD --strict >"$TMP/i2_r" 2>"$TMP/i2_re" || I2_R=$?
printf 'R7 %s:5 → %s.Pick\nR7 %s:7 → %s.Pick\n' "$B27IUSE" "$DBGP" "$B27IUSE" "$DBGP" >"$TMP/i2_expected"
check "B3-B27 相邻对照 2：operator fun invoke(a: Int) 缺少实参时 Pick() 解析到 debug 并命中第 5/7 行（双入口退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$I2_W" "$I2_R" "$TMP/i2_expected" "$TMP/i2_w" "$TMP/i2_r"

guard "$RB27I3" --strict; I3_W=$RC; cp "$TMP/out" "$TMP/i3_w"
commit "$RB27I3" "fixture b3b27-invoke-none"
I3_R=0; ARCHITECTURE_GUARD_ROOT="$RB27I3" "$GUARD" --git-ref HEAD --strict >"$TMP/i3_r" 2>"$TMP/i3_re" || I3_R=$?
printf 'R7 %s:4 → %s.Pick\nR7 %s:6 → %s.Pick\n' "$B27IUSE" "$DBGP" "$B27IUSE" "$DBGP" >"$TMP/i3_expected"
check "B3-B27 相邻对照 3：无 operator invoke 时 Pick() 解析到 debug 并命中第 4/6 行（双入口退出 1）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$I3_W" "$I3_R" "$TMP/i3_expected" "$TMP/i3_w" "$TMP/i3_r"

check "变异 158a 改动了守卫（仅撤销普通枚举体分支 enum_invoke_arities 调用遮蔽）" \
  mutate "$TMP/mut158a" \
  '/^    def is_shadowed/,/^    def container_entry/{/^            else:/,/if entry\.get("cuts_outer_receiver")/s/if enum_value or _matches_arity(call_spec, entry\.get("enum_invoke_arities", ())):/if enum_value:/;}'
BIN="$TMP/mut158a/architecture_guard.sh" guard "$RB27I1" --strict
BIN=
printf 'R7 %s:5 → %s.Pick\nR7 %s:7 → %s.Pick\n' "$B27IUSE" "$DBGP" "$B27IUSE" "$DBGP" >"$TMP/mut158a_expected"
check "变异 158a 被发现：匹配 operator invoke 的 Pick() 第 5 行立即误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut158a_expected" "$TMP/out"

check "变异 158b 改动了守卫（enum_invoke_arities 存在时忽略签名约束）" \
  mutate "$TMP/mut158b" \
  's/_matches_arity(call_spec, entry\.get("enum_invoke_arities", ()))/(call_spec is not None and bool(entry.get("enum_invoke_arities")))/g'
BIN="$TMP/mut158b/architecture_guard.sh" guard "$RB27I2" --strict
BIN=
check "变异 158b 被发现：缺参调用 Pick() 第 5 行被不适用的 invoke(a: Int) 吞掉漏报（只剩第 7 行）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/i1_expected" "$TMP/out"

RB28A=$(new_repo b3b28-callable-sigs)
register "$RB28A"
kt "$RB28A" "$DBG" "$DBGP" \
  'fun Pick() = 5' \
  'fun Pick(real: Int) = real' \
  'fun VarKey() = 5' \
  'fun Box(real: Int) = real' \
  'fun <T> Box() = 1' \
  'fun <T> Tgt() = 1' \
  'fun Sam() = 1' \
  'fun VArg(x: Int) = x' \
  'fun Outside() = 0'
B28AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB328Callables.kt"
kt "$RB28A" "$B28AUSE" "$DBGP" \
  'enum class EFnReq {' \
  '  Pick;' \
  '  operator fun invoke(f: () -> Int) = f()' \
  '  fun bad() = Pick()' \
  '  fun good() = Pick { 1 }' \
  '}' \
  'enum class ECtorFnReq(val n: Any) {' \
  '  A(Pick()),' \
  '  B(Pick { 1 });' \
  '  class Pick(val f: () -> Int)' \
  '}' \
  'enum class EVarKey {' \
  '  VarKey;' \
  '  operator fun invoke(vararg: Int) = vararg' \
  '  fun bad() = VarKey()' \
  '  fun good() = VarKey(1)' \
  '}' \
  'enum class ENamed {' \
  '  Pick;' \
  '  operator fun invoke(other: Int = 1) = other' \
  '  fun bad() = Pick(real = 1)' \
  '  fun good() = Pick(other = 1)' \
  '}' \
  'enum class ETyArgs {' \
  '  Tgt;' \
  '  operator fun invoke() = 1' \
  '  fun bad() = Tgt<String>()' \
  '}' \
  'enum class ECtorMeta(val n: Any) {' \
  '  A(Box(real = 1)),' \
  '  B(Box(other = 1)),' \
  '  C(Box<String>()),' \
  '  D(GenBox<String>());' \
  '  class Box(val other: Int = 1)' \
  '  class GenBox<T>' \
  '}' \
  'enum class ENewline {' \
  '  Pick;' \
  '  fun read() {' \
  '    val r = Pick' \
  '    (1)' \
  '  }' \
  '}' \
  'enum class EWrapNL(val n: Int) {' \
  '  Pick(0),' \
  '  A(Pick' \
  '  (1));' \
  '  operator fun invoke(x: Int) = x' \
  '}' \
  'enum class ESam(val n: Any) {' \
  '  A(Sam { 1 }),' \
  '  B(Sam());' \
  '  fun interface Sam { fun read(): Int }' \
  '}' \
  'enum class EVArgMax {' \
  '  VArg;' \
  '  operator fun invoke(vararg n: Int) = n.size' \
  '  fun read() = VArg(1, 2, 3)' \
  '}' \
  'enum class EHeadInv(val n: Int) {' \
  '  Pick(1),' \
  '  A(Pick());' \
  '  operator fun invoke() = n' \
  '}' \
  'val outside28a = Outside()'
guard "$RB28A" --strict; W28A=$RC; cp "$TMP/out" "$TMP/w28a_out"
commit "$RB28A" "fixture b3b28-callable-sigs"
R28A=0; ARCHITECTURE_GUARD_ROOT="$RB28A" "$GUARD" --git-ref HEAD --strict >"$TMP/r28a_out" 2>"$TMP/r28a_err" || R28A=$?
cat > "$TMP/b28a_expected" <<EOF
R7 $B28AUSE:5 → $DBGP.Pick
R7 $B28AUSE:9 → $DBGP.Pick
R7 $B28AUSE:16 → $DBGP.VarKey
R7 $B28AUSE:22 → $DBGP.Pick
R7 $B28AUSE:28 → $DBGP.Tgt
R7 $B28AUSE:31 → $DBGP.Box
R7 $B28AUSE:33 → $DBGP.Box
R7 $B28AUSE:53 → $DBGP.Sam
R7 $B28AUSE:66 → $DBGP.Outside
EOF
check "B3-B28 可调用签名/命名实参/显式泛型/换行括号/SAM/vararg上限/项头invoke均在双入口精确命中 9 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W28A" "$R28A" "$TMP/b28a_expected" "$TMP/w28a_out" "$TMP/r28a_out"

check "变异 159a 改动了守卫（_extract_param_specs 在冒号后仍因括号清空 last_ident）" \
  mutate "$TMP/mut159a" \
  '/^def _extract_param_specs/,/^def /s/if depth_zero and not after_colon:/if depth_zero and not in_default:/'
BIN="$TMP/mut159a/architecture_guard.sh" guard "$RB28A" --strict; BIN=
{ grep -vE ":(5|9) " "$TMP/b28a_expected"
  echo "R7 $B28AUSE:6 → $DBGP.Pick"
  echo "R7 $B28AUSE:10 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut159a_expected"
check "变异 159a 被发现：f: () -> Int 被当 0 参，bad() 第 5/9 行漏报且 Pick { 1 } 第 6/10 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut159a_expected" "$TMP/out"

check "变异 159b 改动了守卫（_extract_param_specs 把冒号前的 vararg 形参名当修饰符）" \
  mutate "$TMP/mut159b" \
  '/^def _extract_param_specs/,/^def /s/and index + 1 < end and tokens\[index + 1\]\[0\] not in (":", ",", "=")):/):/'
BIN="$TMP/mut159b/architecture_guard.sh" guard "$RB28A" --strict; BIN=
{ grep -vF ":16 " "$TMP/b28a_expected"
  echo "R7 $B28AUSE:17 → $DBGP.VarKey"
} | sort -t: -k2,2n -s > "$TMP/mut159b_expected"
check "变异 159b 被发现：vararg: Int 被跳过导致 VarKey() 第 16 行漏报且 VarKey(1) 第 17 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut159b_expected" "$TMP/out"

check "变异 159c 改动了守卫（_build_sig 强制 has_vararg = False）" \
  mutate "$TMP/mut159c" \
  '/^def _build_sig/,/^def /s/has_vararg = any(is_var for _, _, is_var in params)/has_vararg = False/'
BIN="$TMP/mut159c/architecture_guard.sh" guard "$RB28A" --strict; BIN=
{ cat "$TMP/b28a_expected"
  echo "R7 $B28AUSE:59 → $DBGP.VArg"
} | sort -t: -k2,2n -s > "$TMP/mut159c_expected"
check "变异 159c 被发现：vararg 上限失效导致 VArg(1, 2, 3) 第 59 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut159c_expected" "$TMP/out"

check "变异 160 改动了守卫（仅撤销枚举项头分支的 enum_invoke_arities 调用遮蔽）" \
  mutate "$TMP/mut160" \
  '/if entry\.get("in_enum_entries")/,/elif receiver_cut/s/if enum_value or _matches_arity(call_spec, entry\.get("enum_invoke_arities", ())):/if enum_value:/'
BIN="$TMP/mut160/architecture_guard.sh" guard "$RB28A" --strict; BIN=
{ cat "$TMP/b28a_expected"
  echo "R7 $B28AUSE:47 → $DBGP.Pick"
  echo "R7 $B28AUSE:63 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut160_expected"
check "变异 160 被发现：项头 EWrapNL 第 47 行与 A(Pick()) 第 63 行误报（成员体与常量值分支保留）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut160_expected" "$TMP/out"

check "变异 161a 改动了守卫（_matches_sig 撤销未知命名实参校验）" \
  mutate "$TMP/mut161a" \
  '/^def _matches_sig/,/^def /s/if slot is None or slot in filled:/if slot in filled:/'
BIN="$TMP/mut161a/architecture_guard.sh" guard "$RB28A" --strict; BIN=
grep -vE ":(22|31) " "$TMP/b28a_expected" > "$TMP/mut161a_expected"
check "变异 161a 被发现：Pick(real = 1) 与 Box(real = 1) 第 22/31 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut161a_expected" "$TMP/out"

check "变异 161b 改动了守卫（_matches_sig 撤销显式泛型实参个数校验）" \
  mutate "$TMP/mut161b" \
  '/^def _matches_sig/,/^def /s/if type_arg_count > 0 and type_arg_count != sig\["type_param_count"\]:/if False:/'
BIN="$TMP/mut161b/architecture_guard.sh" guard "$RB28A" --strict; BIN=
grep -vE ":(28|33) " "$TMP/b28a_expected" > "$TMP/mut161b_expected"
check "变异 161b 被发现：Tgt<String>() 与 Box<String>() 第 28/33 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut161b_expected" "$TMP/out"

check "变异 166a 改动了守卫（_parse_call_site 在语句级也把换行括号并入调用）" \
  mutate "$TMP/mut166a" \
  '/^def _parse_call_site/,/^def /s/ and (allow_newline_parens or tokens\[cur\]\[2\] == tokens\[cur - 1\]\[2\])//'
BIN="$TMP/mut166a/architecture_guard.sh" guard "$RB28A" --strict; BIN=
{ cat "$TMP/b28a_expected"
  echo "R7 $B28AUSE:41 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut166a_expected"
check "变异 166a 被发现：语句级换行后的 (1) 并入 Pick 导致第 41 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut166a_expected" "$TMP/out"

check "变异 166b 改动了守卫（取消 fun interface SAM 构造签名登记）" \
  mutate "$TMP/mut166b" \
  's/if parent_brace is not None and is_fun_interface:/if False:/'
BIN="$TMP/mut166b/architecture_guard.sh" guard "$RB28A" --strict; BIN=
{ cat "$TMP/b28a_expected"
  echo "R7 $B28AUSE:52 → $DBGP.Sam"
} | sort -t: -k2,2n -s > "$TMP/mut166b_expected"
check "变异 166b 被发现：枚举项头 Sam { 1 } 第 52 行立即误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut166b_expected" "$TMP/out"

RB28B=$(new_repo b3b28-static-companion-ann-literal)
register "$RB28B"
kt "$RB28B" "$DBG" "$DBGP" \
  'val probe = 0' \
  'class Marker' \
  'fun pick() = 1' \
  'fun v() = 1' \
  'fun Pick() = 1' \
  'annotation class Mark' \
  'annotation class Other' \
  'class Missing'
B28BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB328Static.kt"
kt "$RB28B" "$B28BUSE" "$DBGP" \
  'open class BaseInt(val n: Int)' \
  'class HostHdr {' \
  '  val probe = 1' \
  '  class Sub(val n: Int = probe)' \
  '  object ObjSub : BaseInt(probe)' \
  '}' \
  'object ObjHdr {' \
  '  val probe = 1' \
  '  class Sub(val n: Int = probe)' \
  '}' \
  'enum class ECompType(val n: Any?) {' \
  '  A(null as Marker?);' \
  '  companion object { class Marker }' \
  '}' \
  'class HostCompFun {' \
  '  companion object {' \
  '    fun pick(x: Int) = x' \
  '    fun match(x: Int = 0) = x' \
  '    val v = 2' \
  '  }' \
  '  class Nested {' \
  '    fun bad1() = pick()' \
  '    fun bad2() = v()' \
  '    fun ok1() = match()' \
  '    fun ok2() = v' \
  '  }' \
  '}' \
  'class HostPrivComp {' \
  '  class Pick private constructor() { companion object { private operator fun invoke() = 2 } }' \
  '  class PubPick private constructor() { companion object { operator fun invoke() = 2 } }' \
  '  class Nested {' \
  '    fun bad() = Pick()' \
  '    fun ok() = PubPick()' \
  '  }' \
  '}' \
  'enum class ETargetAnnGroup {' \
  '  Mark, Other;' \
  '  @field:[Mark Other]' \
  '  val read = 1' \
  '}' \
  'enum class ELiteral {' \
  '  Pick;' \
  '  fun read() = Pick::class' \
  '  fun bad() = Missing::class' \
  '}'
guard "$RB28B" --strict; W28B=$RC; cp "$TMP/out" "$TMP/w28b_out"
commit "$RB28B" "fixture b3b28-static-companion-ann-literal"
R28B=0; ARCHITECTURE_GUARD_ROOT="$RB28B" "$GUARD" --git-ref HEAD --strict >"$TMP/r28b_out" 2>"$TMP/r28b_err" || R28B=$?
cat > "$TMP/b28b_expected" <<EOF
R7 $B28BUSE:5 → $DBGP.probe
R7 $B28BUSE:6 → $DBGP.probe
R7 $B28BUSE:23 → $DBGP.pick
R7 $B28BUSE:24 → $DBGP.v
R7 $B28BUSE:33 → $DBGP.Pick
R7 $B28BUSE:39 → $DBGP.Mark
R7 $B28BUSE:39 → $DBGP.Other
R7 $B28BUSE:45 → $DBGP.Missing
EOF
check "B3-B28 类头静态边界、伴生可见性/arity、@field:[...] 注解组与枚举 ::class 在双入口精确命中 8 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W28B" "$R28B" "$TMP/b28b_expected" "$TMP/w28b_out" "$TMP/r28b_out"

check "变异 162 改动了守卫（撤销非 inner 类头期间的外层接收者隔离 header_cut_at）" \
  mutate "$TMP/mut162" \
  's/if stack and stack\[-1\] is not None and not is_inner and mod_start < header_end:/if False:/' \
  's/if stack and stack\[-1\] is not None and mod_start < header_end:/if False:/'
BIN="$TMP/mut162/architecture_guard.sh" guard "$RB28B" --strict; BIN=
grep -vE ":(5|6) " "$TMP/b28b_expected" > "$TMP/mut162_expected"
check "变异 162 被发现：HostHdr.Sub 默认值与 ObjSub 超类实参第 5/6 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut162_expected" "$TMP/out"

check "变异 163a 改动了守卫（_static_classifier_shadowed 撤销伴生嵌套 static_types 查询）" \
  mutate "$TMP/mut163a" \
  's/return simple in entry\.get("types", ()) or simple in entry\.get("static_types", ())/return simple in entry.get("types", ())/'
BIN="$TMP/mut163a/architecture_guard.sh" guard "$RB28B" --strict; BIN=
{ cat "$TMP/b28b_expected"
  echo "R7 $B28BUSE:13 → $DBGP.Marker"
} | sort -t: -k2,2n -s > "$TMP/mut163a_expected"
check "变异 163a 被发现：枚举伴生嵌套类型 Marker 第 13 行立即误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut163a_expected" "$TMP/out"

check "变异 163b 改动了守卫（撤销跨边界伴生函数签名校验，退回按简单名放行调用）" \
  mutate "$TMP/mut163b" \
  's/if _matches_arity(call_spec, entry\.get("static_fun_specs", {})\.get(simple, ()), active_receivers, \*\*match_kw):/if call_spec is not None and simple in entry.get("static_fun_specs", {}):/g'
BIN="$TMP/mut163b/architecture_guard.sh" guard "$RB28B" --strict; BIN=
grep -vF ":23 " "$TMP/b28b_expected" > "$TMP/mut163b_expected"
check "变异 163b 被发现：HostCompFun.Nested.bad1()=pick() 第 23 行被不适用的 fun pick(x) 吞掉漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut163b_expected" "$TMP/out"

check "变异 163c 改动了守卫（嵌套伴生 operator invoke 向外传播时撤销 private 隔离）" \
  mutate "$TMP/mut163c" \
  '/if "operator" in mod_set and declared == "invoke":/,/found\.invoke_arities/s/if "private" in mod_set:/if False:/'
BIN="$TMP/mut163c/architecture_guard.sh" guard "$RB28B" --strict; BIN=
grep -vF ":33 " "$TMP/b28b_expected" > "$TMP/mut163c_expected"
check "变异 163c 被发现：同级 HostPrivComp.Nested.bad() 第 33 行被私有 invoke 吞掉漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut163c_expected" "$TMP/out"

check "变异 164 改动了守卫（注解 @ 判断 [ 之前未先跳过 USE_SITE_TARGETS）" \
  mutate "$TMP/mut164" \
  '/^        if tok == "@" and index not in label_at_indices:/,/if pos < total and tokens\[pos\]\[0\] == "\[":/s/if pos + 1 < total and tokens\[pos\]\[0\] in USE_SITE_TARGETS and tokens\[pos + 1\]\[0\] == ":":/if False:/'
BIN="$TMP/mut164/architecture_guard.sh" guard "$RB28B" --strict; BIN=
cat > "$TMP/mut164_expected" <<EOF
R7 $B28BUSE:5 → $DBGP.probe
R7 $B28BUSE:6 → $DBGP.probe
R7 $B28BUSE:23 → $DBGP.pick
R7 $B28BUSE:24 → $DBGP.v
R7 $B28BUSE:33 → $DBGP.Pick
R7 $B28BUSE:39 → $DBGP.Other
R7 $B28BUSE:45 → $DBGP.Missing
EOF
check "变异 164 被发现：@field:[Mark Other] 第 39 行丢失 Mark" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut164_expected" "$TMP/out"

check "变异 165 改动了守卫（can_be_direct_ref 重新排除 ::class 接收者）" \
  mutate "$TMP/mut165" \
  's/can_be_direct_ref = not type_only and index not in infix_call_indices and not is_callable_ref/can_be_direct_ref = not type_only and not is_class_literal and index not in infix_call_indices and not is_callable_ref/'
BIN="$TMP/mut165/architecture_guard.sh" guard "$RB28B" --strict; BIN=
{ cat "$TMP/b28b_expected"
  echo "R7 $B28BUSE:44 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut165_expected"
check "变异 165 被发现：枚举常量 Pick::class 第 44 行立即误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut165_expected" "$TMP/out"

RB29A=$(new_repo b3b29-mixed-vararg-sam)
register "$RB29A"
kt "$RB29A" "$DBG" "$DBGP" \
  'fun Pick(a: Int, b: Int) = a' \
  'fun Pick(other: Long) = 0' \
  'fun Pick(other: () -> Int) = 0'
B29AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB329Mixed.kt"
kt "$RB29A" "$B29AUSE" "$DBGP" \
  'enum class EMixedOk {' \
  '  Pick;' \
  '  operator fun invoke(a: Int, b: Int) = a + b' \
  '  fun ok() = Pick(a = 1, 2)' \
  '}' \
  'enum class EMixedBad {' \
  '  Pick;' \
  '  operator fun invoke(x: Int = 0, a: Int) = x + a' \
  '  fun bad() = Pick(a = 1, 2)' \
  '}' \
  'enum class EVarargTailReq {' \
  '  Pick;' \
  '  operator fun invoke(vararg xs: Int, n: Int) = n' \
  '  fun bad() = Pick(1, 2)' \
  '  fun ok() = Pick(1, 2, n = 1)' \
  '}' \
  'enum class EVarargTailCtor(val v: Any) {' \
  '  A(Pick(1, 2)),' \
  '  B(Pick(1, 2, n = 1));' \
  '  class Pick(vararg xs: Int, val n: Int)' \
  '}' \
  'enum class ENamedReqMiss {' \
  '  Pick;' \
  '  operator fun invoke(required: Int, other: Long = 0L) = required' \
  '  fun bad() = Pick(other = 1L)' \
  '}' \
  'enum class ESamNamed(val n: Any?) {' \
  '  A(Pick(function = { 1 })),' \
  '  B(Pick(other = { 1 }));' \
  '  fun interface Pick { fun run(): Int }' \
  '}'
guard "$RB29A" --strict; W29A=$RC; cp "$TMP/out" "$TMP/w29a_out"
commit "$RB29A" "fixture b3b29-mixed-vararg-sam"
R29A=0; ARCHITECTURE_GUARD_ROOT="$RB29A" "$GUARD" --git-ref HEAD --strict >"$TMP/r29a_out" 2>"$TMP/r29a_err" || R29A=$?
cat > "$TMP/b29a_expected" <<EOF
R7 $B29AUSE:10 → $DBGP.Pick
R7 $B29AUSE:15 → $DBGP.Pick
R7 $B29AUSE:19 → $DBGP.Pick
R7 $B29AUSE:26 → $DBGP.Pick
R7 $B29AUSE:30 → $DBGP.Pick
EOF
check "B3-B29 混排实参、vararg后必填、具名省略必填与SAM function名参在双入口精确命中 5 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W29A" "$R29A" "$TMP/b29a_expected" "$TMP/w29a_out" "$TMP/r29a_out"

check "变异 167a 改动了守卫（_matches_sig 撤销必填形参循环校验，保留名字集与数量上限）" \
  mutate "$TMP/mut167a" \
  '/^def _matches_sig/,/^def /s/for idx in range(len(params)):/for idx in ():/'
BIN="$TMP/mut167a/architecture_guard.sh" guard "$RB29A" --strict; BIN=
grep -vE ":(15|19|26) " "$TMP/b29a_expected" > "$TMP/mut167a_expected"
check "变异 167a 被发现：Pick(other = 1) 与 vararg 后缺 n 第 15/19/26 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut167a_expected" "$TMP/out"

check "变异 167b 改动了守卫（_matches_sig 允许无序命名实参之后继续按位置填参）" \
  mutate "$TMP/mut167b" \
  '/^def _matches_sig/,/^def /s/if not allow_positional or next_pos >= len(params):/if next_pos >= len(params):/'
BIN="$TMP/mut167b/architecture_guard.sh" guard "$RB29A" --strict; BIN=
grep -vF ":10 " "$TMP/b29a_expected" > "$TMP/mut167b_expected"
check "变异 167b 被发现：EMixedBad Pick(a = 1, 2) 第 10 行错配位置漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut167b_expected" "$TMP/out"

check "变异 167c 改动了守卫（_matches_sig 位置实参越过 vararg 推进到后续形参）" \
  mutate "$TMP/mut167c" \
  '/^def _matches_sig/,/^def /s/if not params\[next_pos\]\[2\]:/if True:/'
BIN="$TMP/mut167c/architecture_guard.sh" guard "$RB29A" --strict; BIN=
{ grep -vE ":(15|19) " "$TMP/b29a_expected"
  echo "R7 $B29AUSE:16 → $DBGP.Pick"
  echo "R7 $B29AUSE:20 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut167c_expected"
check "变异 167c 被发现：vararg 后必填 n 第 15/19 行被 Pick(1, 2) 吞掉漏报且第 16/20 行 Pick(1, 2, n = 1) 误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut167c_expected" "$TMP/out"

check "变异 167d 改动了守卫（SAM 构造器撤回 function 形参名登记）" \
  mutate "$TMP/mut167d" \
  's/named_single="function"/named_single=None/'
BIN="$TMP/mut167d/architecture_guard.sh" guard "$RB29A" --strict; BIN=
{ cat "$TMP/b29a_expected"
  echo "R7 $B29AUSE:29 → $DBGP.Pick"
} | sort -t: -k2,2n -s > "$TMP/mut167d_expected"
check "变异 167d 被发现：SAM Pick(function = { 1 }) 第 29 行立即误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut167d_expected" "$TMP/out"

RB29B=$(new_repo b3b29-companion-fn-vis-prefixann)
register "$RB29B"
kt "$RB29B" "$DBG" "$DBGP" \
  'fun nullRet(): String = ""' \
  'fun suspNullRet(): String = ""' \
  'fun nullableFn(): String = ""' \
  'fun groupedFn() = 0' \
  'fun pairFn(p: Pair<Int, Int>) = 0' \
  'fun pairFn(a: Int, b: Int) = a + b' \
  'fun recvFn(x: Int) = x' \
  'fun lam0(x: Int) = x' \
  'fun lam2(a: Int, b: Int) = a + b' \
  'fun lam2() = 0' \
  'fun anonFn(x: Int) = x' \
  'fun propExplicit() = 0' \
  'fun objPick() = 0' \
  'fun objPick(x: Int) = x' \
  'const val probe = 0' \
  'annotation class OutMark(val n: Int)' \
  'fun Pick() = 0' \
  'fun PickPrivInvoke() = 0'
B29BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB329Static.kt"
kt "$RB29B" "$B29BUSE" "$DBGP" \
  'class HostFnTypes {' \
  '  companion object {' \
  '    val nullRet: () -> String? = { null }' \
  '    val suspNullRet: suspend () -> String? = { null }' \
  '    val nullableFn: (() -> String)? = null' \
  '    val groupedFn: (() -> Int) = { 1 }' \
  '    val pairFn: (Pair<Int, Int>) -> Int = { 1 }' \
  '    val recvFn: Int.() -> Int = { this }' \
  '    val lam0 = { 1 }' \
  '    val lam2 = { a: Int, b: Int -> a - b }' \
  '    val anonFn = fun(x: Int) = x' \
  '    val propExplicit: () -> Int = { 1 }' \
  '    object objPick { operator fun invoke() = 1 }' \
  '  }' \
  '  class Nested {' \
  '    fun ok1() = nullRet()' \
  '    suspend fun ok2() = suspNullRet()' \
  '    fun badNullable() = nullableFn()' \
  '    fun ok3() = groupedFn()' \
  '    fun ok4() = pairFn(1 to 2)' \
  '    fun badComma() = pairFn(1, 2)' \
  '    fun ok5() = recvFn(1)' \
  '    fun badLam0() = lam0(4)' \
  '    fun okLam2() = lam2(1, 2)' \
  '    fun badLam2() = lam2()' \
  '    fun okAnon() = anonFn(1)' \
  '    fun badAnonNamed() = anonFn(x = 1)' \
  '    fun okProp() = propExplicit()' \
  '    fun okObj() = objPick()' \
  '    fun badObj() = objPick(1)' \
  '  }' \
  '}' \
  'class HostVis {' \
  '  val probe = 1' \
  '  @OutMark(probe) class NestedAnn' \
  '  class Pick private constructor(val n: Int) {' \
  '    private companion object { operator fun invoke() = 1 }' \
  '    fun okOwn() = Pick()' \
  '  }' \
  '  class Sibling {' \
  '    fun badSib() = Pick()' \
  '  }' \
  '  class PickPrivInvoke private constructor(val n: Int) {' \
  '    companion object { private operator fun invoke() = 1 }' \
  '    class InnerStatic {' \
  '      fun okNested() = PickPrivInvoke()' \
  '    }' \
  '  }' \
  '}'
guard "$RB29B" --strict; W29B=$RC; cp "$TMP/out" "$TMP/w29b_out"
commit "$RB29B" "fixture b3b29-companion-fn-vis-prefixann"
R29B=0; ARCHITECTURE_GUARD_ROOT="$RB29B" "$GUARD" --git-ref HEAD --strict >"$TMP/r29b_out" 2>"$TMP/r29b_err" || R29B=$?
cat > "$TMP/b29b_expected" <<EOF
R7 $B29BUSE:19 → $DBGP.nullableFn
R7 $B29BUSE:22 → $DBGP.pairFn
R7 $B29BUSE:24 → $DBGP.lam0
R7 $B29BUSE:26 → $DBGP.lam2
R7 $B29BUSE:28 → $DBGP.anonFn
R7 $B29BUSE:31 → $DBGP.objPick
R7 $B29BUSE:36 → $DBGP.OutMark
R7 $B29BUSE:36 → $DBGP.probe
R7 $B29BUSE:42 → $DBGP.Pick
EOF
check "B3-B29 伴生函数类型/lambda/匿名函数/伴生单例/可见性范围与类前缀注解在双入口精确命中 9 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W29B" "$R29B" "$TMP/b29b_expected" "$TMP/w29b_out" "$TMP/r29b_out"

check "变异 168a 改动了守卫（_function_type_sig 恢复尾部 ? 一律拒收，误杀可空返回值与括号）" \
  mutate "$TMP/mut168a" \
  '/^def _function_type_sig/,/^def /s/cur, hi = type_start, end_pos/if end_pos > type_start and tokens[end_pos - 1][0] == "?": return None\n    cur, hi = type_start, end_pos/'
BIN="$TMP/mut168a/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ cat "$TMP/b29b_expected"
  echo "R7 $B29BUSE:17 → $DBGP.nullRet"
  echo "R7 $B29BUSE:18 → $DBGP.suspNullRet"
} | sort -t: -k2,2n -s > "$TMP/mut168a_expected"
check "变异 168a 被发现：() -> String? 与 suspend () -> String? 第 17/18 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut168a_expected" "$TMP/out"

check "变异 168b 改动了守卫（_function_type_sig 取消外层分组括号解包）" \
  mutate "$TMP/mut168b" \
  '/^def _function_type_sig/,/^def /s/if close_p == hi:/if False:/'
BIN="$TMP/mut168b/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ cat "$TMP/b29b_expected"
  echo "R7 $B29BUSE:20 → $DBGP.groupedFn"
} | sort -t: -k2,2n -s > "$TMP/mut168b_expected"
check "变异 168b 被发现：(() -> Int) 括号函数类型第 20 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut168b_expected" "$TMP/out"

check "变异 168c 改动了守卫（_function_type_sig 退回表达式实参计数导致泛型逗号多算）" \
  mutate "$TMP/mut168c" \
  '/^def _function_type_sig/,/^def /s/argc = _count_comma_items(tokens, cur + 1, close_p - 1)/argc = len(_parse_parens_call_args(tokens, cur + 1, close_p - 1))/'
BIN="$TMP/mut168c/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ grep -vF ":22 " "$TMP/b29b_expected"
  echo "R7 $B29BUSE:21 → $DBGP.pairFn"
} | sort -t: -k2,2n -s > "$TMP/mut168c_expected"
check "变异 168c 被发现：(Pair<Int, Int>) -> Int 第 21 行误报且 pairFn(1, 2) 第 22 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut168c_expected" "$TMP/out"

check "变异 168d 改动了守卫（_function_type_sig 取消 Int.() -> Int 接收者函数类型）" \
  mutate "$TMP/mut168d" \
  '/^def _function_type_sig/,/^def /s/elif is_type_name(tokens\[cur\]\[0\]):/elif False:/'
BIN="$TMP/mut168d/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ cat "$TMP/b29b_expected"
  echo "R7 $B29BUSE:23 → $DBGP.recvFn"
} | sort -t: -k2,2n -s > "$TMP/mut168d_expected"
check "变异 168d 被发现：Int.() -> Int 调用 recvFn(1) 第 23 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut168d_expected" "$TMP/out"

check "变异 169a 改动了守卫（伴生 lambda 属性退回固定 (0, 1) 区间）" \
  mutate "$TMP/mut169a" \
  's/argc = _count_comma_items(tokens, rhs + 1, arrow) if arrow is not None else 0/min_lam, max_lam = 0, 1/;s/s_val = dict(_make_fixed_sig(argc, argc), _from_val_prop=True)/s_val = dict(_make_fixed_sig(min_lam, max_lam), _from_val_prop=True)/'
BIN="$TMP/mut169a/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ grep -vE ":(24|26) " "$TMP/b29b_expected"
  echo "R7 $B29BUSE:25 → $DBGP.lam2"
} | sort -t: -k2,2n -s > "$TMP/mut169a_expected"
check "变异 169a 被发现：lam0(4) 第 24 行与 lam2() 第 26 行漏报且 { a, b -> ... } 第 25 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut169a_expected" "$TMP/out"

check "变异 169b 改动了守卫（伴生匿名函数属性退回保留形参名字集）" \
  mutate "$TMP/mut169b" \
  '/elif rhs < rhs_end and tokens\[rhs\]\[0\] == "fun":/,/mark_decl_stmt_end(prop_end)/s/s_val = dict(_make_fixed_sig(min_a, max_a, receiver_type=rec_key, pending_sigs=pending_sigs), _from_val_prop=True)/s_val = dict(fn_sig, _from_val_prop=True)/'
BIN="$TMP/mut169b/architecture_guard.sh" guard "$RB29B" --strict; BIN=
grep -vF ":28 " "$TMP/b29b_expected" > "$TMP/mut169b_expected"
check "变异 169b 被发现：anonFn(x = 1) 第 28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut169b_expected" "$TMP/out"

check "变异 170 改动了守卫（_record_nested_value_invoke 停止向伴生宿主登记单例 invoke）" \
  mutate "$TMP/mut170" \
  '/^    def _record_nested_value_invoke/,/^    def /s/if parent_b in companion_owner:/if False:/'
BIN="$TMP/mut170/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ cat "$TMP/b29b_expected"
  echo "R7 $B29BUSE:30 → $DBGP.objPick"
} | sort -t: -k2,2n -s > "$TMP/mut170_expected"
check "变异 170 被发现：companion 内 object objPick() 第 30 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut170_expected" "$TMP/out"

check "变异 171a 改动了守卫（撤销 _self_owner_shadowed，类体/内嵌静态类失去自身私有 companion/invoke）" \
  mutate "$TMP/mut171a" \
  '/^    def _self_owner_shadowed/,/^    def is_shadowed/s/if simple != entry\.get("own_name") or type_only or is_class_literal:/if True:/'
BIN="$TMP/mut171a/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ cat "$TMP/b29b_expected"
  echo "R7 $B29BUSE:39 → $DBGP.Pick"
  echo "R7 $B29BUSE:47 → $DBGP.PickPrivInvoke"
} | sort -t: -k2,2n -s > "$TMP/mut171a_expected"
check "变异 171a 被发现：Pick 自身与 PickPrivInvoke.InnerStatic 调用第 39/47 行误报（Sibling 第 42 行保留）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut171a_expected" "$TMP/out"

check "变异 172 改动了守卫（static_header_cuts 仅从类头 cursor 起算，遗漏前缀注解）" \
  mutate "$TMP/mut172" \
  's/found\.static_header_cuts\.append((mod_start, header_end))/found.static_header_cuts.append((cursor, header_end))/'
BIN="$TMP/mut172/architecture_guard.sh" guard "$RB29B" --strict; BIN=
grep -vE ":(36) .*probe" "$TMP/b29b_expected" > "$TMP/mut172_expected"
check "变异 172 被发现：@OutMark(probe) class NestedAnn 第 36 行 probe 漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut172_expected" "$TMP/out"

check "变异 173 改动了守卫（停用伴生显式函数类型属性签名登记）" \
  mutate "$TMP/mut173" \
  's/if fn_prop_sig is not None:/if False:/'
BIN="$TMP/mut173/architecture_guard.sh" guard "$RB29B" --strict; BIN=
{ cat "$TMP/b29b_expected"
  echo "R7 $B29BUSE:17 → $DBGP.nullRet"
  echo "R7 $B29BUSE:18 → $DBGP.suspNullRet"
  echo "R7 $B29BUSE:20 → $DBGP.groupedFn"
  echo "R7 $B29BUSE:21 → $DBGP.pairFn"
  echo "R7 $B29BUSE:23 → $DBGP.recvFn"
  echo "R7 $B29BUSE:29 → $DBGP.propExplicit"
} | sort -t: -k2,2n -s > "$TMP/mut173_expected"
check "变异 173 被发现：显式函数类型属性第 17/18/20/21/23/29 行全部误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut173_expected" "$TMP/out"

RB30A=$(new_repo b3b30-vararg-spread-lambda)
register "$RB30A"
kt "$RB30A" "$DBG" "$DBGP" \
  'fun PickNamedVar(x: IntArray, y: Int) = y' \
  'fun PickTrail(f: () -> Int) = f()' \
  'fun PickSpread(vararg x: Int) = x.size' \
  'fun PickDup(f: () -> Int, block: () -> Int) = f() + block()'
B30AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB330Args.kt"
kt "$RB30A" "$B30AUSE" "$DBGP" \
  'enum class ENamedVarargPosOk {' \
  '  PickNamedVar;' \
  '  operator fun invoke(vararg x: Int, y: Int) = 1' \
  '  fun ok() = PickNamedVar(x = intArrayOf(1), 2)' \
  '  fun okSpread() = PickNamedVar(x = *intArrayOf(1), 2)' \
  '}' \
  'enum class ETrailVarargBad {' \
  '  PickTrail;' \
  '  operator fun invoke(vararg fs: () -> Int) = 1' \
  '  fun bad() = PickTrail { 7 }' \
  '  fun ok() = PickTrail({ 7 })' \
  '}' \
  'enum class ETrailVarargCtor(val v: Any?) {' \
  '  A(PickTrail { 7 }),' \
  '  B(PickTrail({ 7 }));' \
  '  class PickTrail(vararg fs: () -> Int)' \
  '}' \
  'enum class ESpreadBad {' \
  '  PickSpread;' \
  '  operator fun invoke(x: Int) = 1' \
  '  fun badPos() = PickSpread(*intArrayOf(1))' \
  '  fun badNamed() = PickSpread(x = *intArrayOf(1))' \
  '}' \
  'enum class ESpreadOk {' \
  '  PickSpread;' \
  '  operator fun invoke(vararg x: Int) = x.size' \
  '  fun okPos() = PickSpread(*intArrayOf(1))' \
  '  fun okNamed() = PickSpread(x = *intArrayOf(1))' \
  '}' \
  'enum class EDupTrailing {' \
  '  PickDup;' \
  '  operator fun invoke(a: Int = 0, f: () -> Int) = f()' \
  '  fun badDup() = PickDup(f = { 1 }) { 2 }' \
  '}'
guard "$RB30A" --strict; W30A=$RC; cp "$TMP/out" "$TMP/w30a_out"
commit "$RB30A" "fixture b3b30-vararg-spread-lambda"
R30A=0; ARCHITECTURE_GUARD_ROOT="$RB30A" "$GUARD" --git-ref HEAD --strict >"$TMP/r30a_out" 2>"$TMP/r30a_err" || R30A=$?
cat > "$TMP/b30a_expected" <<EOF
R7 $B30AUSE:11 → $DBGP.PickTrail
R7 $B30AUSE:15 → $DBGP.PickTrail
R7 $B30AUSE:22 → $DBGP.PickSpread
R7 $B30AUSE:23 → $DBGP.PickSpread
R7 $B30AUSE:34 → $DBGP.PickDup
EOF
check "B3-B30 具名vararg收尾、尾随vararg拒绝、*展开校验与尾随重复绑定拒绝在双入口精确命中 5 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W30A" "$R30A" "$TMP/b30a_expected" "$TMP/w30a_out" "$TMP/r30a_out"

check "变异 174 改动了守卫（_matches_sig 撤销尾随 lambda 重复绑定末槽位检查）" \
  mutate "$TMP/mut174" \
  '/^def _matches_sig/,/^def /s/if last_slot in filled or params\[last_slot\]\[2\]:/if params[last_slot][2]:/'
BIN="$TMP/mut174/architecture_guard.sh" guard "$RB30A" --strict; BIN=
grep -vF ":34 " "$TMP/b30a_expected" > "$TMP/mut174_expected"
check "变异 174 被发现：PickDup(f = { 1 }) { 2 } 第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut174_expected" "$TMP/out"

check "变异 175 改动了守卫（_matches_sig 允许尾随 lambda 绑定末位 vararg）" \
  mutate "$TMP/mut175" \
  '/^def _matches_sig/,/^def /s/if last_slot in filled or params\[last_slot\]\[2\]:/if last_slot in filled:/'
BIN="$TMP/mut175/architecture_guard.sh" guard "$RB30A" --strict; BIN=
grep -vE ":(11|15) " "$TMP/b30a_expected" > "$TMP/mut175_expected"
check "变异 175 被发现：PickTrail { 7 } 第 11/15 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut175_expected" "$TMP/out"

check "变异 176 改动了守卫（_matches_sig 按声明序具名 vararg 不推进 next_pos）" \
  mutate "$TMP/mut176" \
  '/^def _matches_sig/,/^def /s/if allow_positional and slot == next_pos:/if allow_positional and slot == next_pos and not params[slot][2]:/'
BIN="$TMP/mut176/architecture_guard.sh" guard "$RB30A" --strict; BIN=
{ cat "$TMP/b30a_expected"
  echo "R7 $B30AUSE:5 → $DBGP.PickNamedVar"
  echo "R7 $B30AUSE:6 → $DBGP.PickNamedVar"
} | sort -t: -k2,2n -s > "$TMP/mut176_expected"
check "变异 176 被发现：PickNamedVar(x = ..., 2) 第 5/6 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut176_expected" "$TMP/out"

check "变异 177 改动了守卫（_matches_sig 撤销 * 展开实参仅限 vararg 检查）" \
  mutate "$TMP/mut177" \
  '/^def _matches_sig/,/^def /s/if is_spread and not params\[/if False and not params[/g'
BIN="$TMP/mut177/architecture_guard.sh" guard "$RB30A" --strict; BIN=
grep -vE ":(22|23) " "$TMP/b30a_expected" > "$TMP/mut177_expected"
check "变异 177 被发现：PickSpread(*intArrayOf(1)) 第 22/23 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut177_expected" "$TMP/out"

RB30B=$(new_repo b3b30-anon-fn-type-receiver)
register "$RB30B"
kt "$RB30B" "$DBG" "$DBGP" \
  'fun anonRec(a: Int) = a' \
  'fun anonRec(a: Int, b: Int) = a + b' \
  'fun wrapFun(a: Int) = a' \
  'fun wrapLam(a: Int) = a' \
  'fun evalWrap(a: Int) = a' \
  'fun grpRec(a: Int, b: Int) = a + b' \
  'fun grpNullRec(a: Int?, b: Int) = b' \
  'fun impPick() = 0'
B30BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB330Receiver.kt"
kt "$RB30B" "$B30BUSE" "$DBGP" \
  'class HostB30B {' \
  '  companion object {' \
  '    val anonRec = fun Int.(x: Int) = this + x' \
  '    val wrapFun = (fun(x: Int) = x)' \
  '    val wrapLam = ({ x: Int -> x })' \
  '    val evalWrap = ({ x: Int -> x })(42)' \
  '    val grpRec: (Int).(Int) -> Int = { x -> this + x }' \
  '    val grpNullRec: (Int)?.(Int) -> Int = { x -> (this ?: 0) + x }' \
  '    val impPick: Int.() -> Int = { this }' \
  '  }' \
  '  class Nested {' \
  '    fun okAnonRec() = anonRec(1, 2)' \
  '    fun badAnonRec() = anonRec(1)' \
  '    fun okWrapFun() = wrapFun(1)' \
  '    fun okWrapLam() = wrapLam(1)' \
  '    fun badEvalWrap() = evalWrap(1)' \
  '    fun okGrpRec() = grpRec(1, 2)' \
  '    fun okGrpNullRec() = grpNullRec(null, 2)' \
  '    fun Int.okImplicit() = impPick()' \
  '    fun badNoRecv() = impPick()' \
  '    fun String.badWrongRecv() = impPick()' \
  '    fun okExplicit() = impPick(1)' \
  '  }' \
  '}'
guard "$RB30B" --strict; W30B=$RC; cp "$TMP/out" "$TMP/w30b_out"
commit "$RB30B" "fixture b3b30-anon-fn-type-receiver"
R30B=0; ARCHITECTURE_GUARD_ROOT="$RB30B" "$GUARD" --git-ref HEAD --strict >"$TMP/r30b_out" 2>"$TMP/r30b_err" || R30B=$?
cat > "$TMP/b30b_expected" <<EOF
R7 $B30BUSE:14 → $DBGP.anonRec
R7 $B30BUSE:17 → $DBGP.evalWrap
R7 $B30BUSE:21 → $DBGP.impPick
R7 $B30BUSE:22 → $DBGP.impPick
EOF
check "B3-B30 匿名接收者、括号包装、分组可空接收者与显式隐式接收者在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W30B" "$R30B" "$TMP/b30b_expected" "$TMP/w30b_out" "$TMP/r30b_out"

check "变异 178 改动了守卫（_function_type_sig 拒绝分组非空/可空接收者函数类型）" \
  mutate "$TMP/mut178" \
  '/^def _function_type_sig/,/^def /s/if rec_dot + 1 < hi and tokens\[rec_dot\]\[0\] == "\." and tokens\[rec_dot + 1\]\[0\] == "(":/if False:/'
BIN="$TMP/mut178/architecture_guard.sh" guard "$RB30B" --strict; BIN=
{ cat "$TMP/b30b_expected"
  echo "R7 $B30BUSE:18 → $DBGP.grpRec"
  echo "R7 $B30BUSE:19 → $DBGP.grpNullRec"
} | sort -t: -k2,2n -s > "$TMP/mut178_expected"
check "变异 178 被发现：(Int).(Int)->Int 与 (Int)?.(Int)->Int 第 18/19 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut178_expected" "$TMP/out"

check "变异 179 改动了守卫（伴生初始化式撤销整式外层括号解包）" \
  mutate "$TMP/mut179" \
  's/while rhs < rhs_end and tokens\[rhs\]\[0\] == "(" and skip_balanced(tokens, rhs, "(", ")") == rhs_end:/while False:/'
BIN="$TMP/mut179/architecture_guard.sh" guard "$RB30B" --strict; BIN=
{ cat "$TMP/b30b_expected"
  echo "R7 $B30BUSE:15 → $DBGP.wrapFun"
  echo "R7 $B30BUSE:16 → $DBGP.wrapLam"
} | sort -t: -k2,2n -s > "$TMP/mut179_expected"
check "变异 179 被发现：(fun(...)) 与 ({...}) 第 15/16 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut179_expected" "$TMP/out"

check "变异 180 改动了守卫（匿名函数初始化式恢复 skip_type 吞掉 .(x) 参数）" \
  mutate "$TMP/mut180" \
  '/^                        elif fp < rhs_end and is_type_name/,/^                        if fp < rhs_end and tokens\[fp\]\[0\] == "(":/s/fp = _skip_dotted_type_name(tokens, fp)/fp = skip_type(tokens, fp)/'
BIN="$TMP/mut180/architecture_guard.sh" guard "$RB30B" --strict; BIN=
{ cat "$TMP/b30b_expected"
  echo "R7 $B30BUSE:13 → $DBGP.anonRec"
} | sort -t: -k2,2n -s > "$TMP/mut180_expected"
check "变异 180 被发现：fun Int.(x: Int) 第 13 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut180_expected" "$TMP/out"

check "变异 181 改动了守卫（_matches_arity 停止使用隐式接收者满足函数值接收者参数）" \
  mutate "$TMP/mut181" \
  '/^def _matches_arity/,/^def /s/if rec_type is not None and sig\.get("without_receiver_sig") is not None:/if False:/'
BIN="$TMP/mut181/architecture_guard.sh" guard "$RB30B" --strict; BIN=
{ cat "$TMP/b30b_expected"
  echo "R7 $B30BUSE:20 → $DBGP.impPick"
} | sort -t: -k2,2n -s > "$TMP/mut181_expected"
check "变异 181 被发现：fun Int.okImplicit() = impPick() 第 20 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut181_expected" "$TMP/out"

RB30C=$(new_repo b3b30-scope-ctor-ref-object)
register "$RB30C"
kt "$RB30C" "$DBG" "$DBGP" \
  'fun PickEnumSec(a: Int) = a' \
  'fun PickAbsSec(a: Int) = a' \
  'fun PickSealedSec(a: Int) = a' \
  'fun PickPrivCtor(a: Int) = a' \
  'fun PickPrivSec(a: Int) = a' \
  'fun PickObj() = 0' \
  'fun PickPrivCompInObj() = 0' \
  'fun PickPrivCompInComp(a: Int) = a' \
  'const val hostPropOk = 1'
B30CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB330Scope.kt"
kt "$RB30C" "$B30CUSE" "$DBGP" \
  'class HostNonInst {' \
  '  enum class PickEnumSec {' \
  '    A("e");' \
  '    private constructor(x: String)' \
  '    class Inside { fun read() = PickEnumSec(argInt() + 0) }' \
  '  }' \
  '  abstract class PickAbsSec {' \
  '    private constructor(x: String)' \
  '    class Inside { fun read() = PickAbsSec(argInt() + 0) }' \
  '  }' \
  '  sealed class PickSealedSec {' \
  '    private constructor(x: String)' \
  '    class Inside { fun read() = PickSealedSec(argInt() + 0) }' \
  '  }' \
  '}' \
  'class HostCtor {' \
  '  class PickPrivCtor private constructor(n: Int) {' \
  '    companion object { operator fun invoke(a: Int, b: Int) = a + b }' \
  '    class Inside {' \
  '      fun okCall() = PickPrivCtor(1)' \
  '      fun okRef() = ::PickPrivCtor' \
  '    }' \
  '  }' \
  '  class SiblingPriv {' \
  '    fun badRef() = ::PickPrivCtor' \
  '  }' \
  '  class PickPrivSec {' \
  '    private constructor(x: Int)' \
  '    class Inside { fun okCall() = PickPrivSec(1) }' \
  '  }' \
  '}' \
  'class HostObjSelf {' \
  '  object PickObj {' \
  '    private operator fun invoke() = 1' \
  '    class Inside { fun okSelf() = PickObj() }' \
  '  }' \
  '  class Sibling { fun badSib() = PickObj() }' \
  '}' \
  'object HostStaticObj {' \
  '  val hostPropOk = 2' \
  '  class PickPrivCompInObj private constructor(n: Int) {' \
  '    private companion object { operator fun invoke() = 1 }' \
  '  }' \
  '  class Sibling {' \
  '    fun okHostProp() = hostPropOk' \
  '    fun badCall() = PickPrivCompInObj()' \
  '  }' \
  '}' \
  'class HostCompScope {' \
  '  companion object {' \
  '    class PickPrivCompInComp private constructor(n: Int) {' \
  '      private companion object { operator fun invoke(x: Int) = 1 }' \
  '    }' \
  '    class Nested { fun badCall() = PickPrivCompInComp(1) }' \
  '  }' \
  '}' \
  'fun argInt(): Int = 1'
guard "$RB30C" --strict; W30C=$RC; cp "$TMP/out" "$TMP/w30c_out"
commit "$RB30C" "fixture b3b30-scope-ctor-ref-object"
R30C=0; ARCHITECTURE_GUARD_ROOT="$RB30C" "$GUARD" --git-ref HEAD --strict >"$TMP/r30c_out" 2>"$TMP/r30c_err" || R30C=$?
cat > "$TMP/b30c_expected" <<EOF
R7 $B30CUSE:6 → $DBGP.PickEnumSec
R7 $B30CUSE:10 → $DBGP.PickAbsSec
R7 $B30CUSE:14 → $DBGP.PickSealedSec
R7 $B30CUSE:26 → $DBGP.PickPrivCtor
R7 $B30CUSE:38 → $DBGP.PickObj
R7 $B30CUSE:47 → $DBGP.PickPrivCompInObj
R7 $B30CUSE:55 → $DBGP.PickPrivCompInComp
EOF
check "B3-B30 不可实例化次构造、自身::Pick引用、具名对象私有invoke与对象/伴生嵌套隔离在双入口精确命中 7 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W30C" "$R30C" "$TMP/b30c_expected" "$TMP/w30c_out" "$TMP/r30c_out"

check "变异 182a 改动了守卫（次级构造器无条件写入 self_call_sigs，恢复枚举/抽象/密封漏报）" \
  mutate "$TMP/mut182a" \
  's/if class_is_instantiable\.get(cls_brace):/if True:/'
BIN="$TMP/mut182a/architecture_guard.sh" guard "$RB30C" --strict; BIN=
grep -vE ":(6|10|14) " "$TMP/b30c_expected" > "$TMP/mut182a_expected"
check "变异 182a 被发现：枚举/抽象/密封次级构造器第 6/10/14 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut182a_expected" "$TMP/out"

check "变异 182b 改动了守卫（撤销主构造器写入 self_call_sigs）" \
  mutate "$TMP/mut182b" \
  's/found\.self_call_sigs\.setdefault(header_end, \[\])\.append(primary_sig)/pass/'
BIN="$TMP/mut182b/architecture_guard.sh" guard "$RB30C" --strict; BIN=
{ cat "$TMP/b30c_expected"
  echo "R7 $B30CUSE:21 → $DBGP.PickPrivCtor"
} | sort -t: -k2,2n -s > "$TMP/mut182b_expected"
check "变异 182b 被发现：自有私有主构造 PickPrivCtor(1) 第 21 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut182b_expected" "$TMP/out"

check "变异 182c 改动了守卫（撤销次级构造器写入 self_call_sigs）" \
  mutate "$TMP/mut182c" \
  's/found\.self_call_sigs\.setdefault(cls_brace, \[\])\.append(sig)/pass/'
BIN="$TMP/mut182c/architecture_guard.sh" guard "$RB30C" --strict; BIN=
{ cat "$TMP/b30c_expected"
  echo "R7 $B30CUSE:30 → $DBGP.PickPrivSec"
} | sort -t: -k2,2n -s > "$TMP/mut182c_expected"
check "变异 182c 被发现：自有私有次构造 PickPrivSec(1) 第 30 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut182c_expected" "$TMP/out"

check "变异 183a 改动了守卫（_self_owner_shadowed 拒绝类自身 ::Class 构造器引用）" \
  mutate "$TMP/mut183a" \
  '/^    def _self_owner_shadowed/,/^    def is_shadowed/s/ctor_cands = entry\.get("self_ctor_sigs", ())/ctor_cands = ()/'
BIN="$TMP/mut183a/architecture_guard.sh" guard "$RB30C" --strict; BIN=
{ cat "$TMP/b30c_expected"
  echo "R7 $B30CUSE:22 → $DBGP.PickPrivCtor"
} | sort -t: -k2,2n -s > "$TMP/mut183a_expected"
check "变异 183a 被发现：自身作用域 ::PickPrivCtor 第 22 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut183a_expected" "$TMP/out"

check "变异 183b 改动了守卫（具名 object 不再登记自有 invoke 到 self_call_sigs）" \
  mutate "$TMP/mut183b" \
  's/elif owner_b in named_object_braces:/elif False:/'
BIN="$TMP/mut183b/architecture_guard.sh" guard "$RB30C" --strict; BIN=
{ cat "$TMP/b30c_expected"
  echo "R7 $B30CUSE:36 → $DBGP.PickObj"
} | sort -t: -k2,2n -s > "$TMP/mut183b_expected"
check "变异 183b 被发现：object PickObj 自身私有 invoke 第 36 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut183b_expected" "$TMP/out"

check "变异 184 改动了守卫（object/companion 作用域退回按 names 无条件放行嵌套分类器）" \
  mutate "$TMP/mut184" \
  '/^                is_nested_cls =/,/^                if is_nested_cls:/s/kind in ("class", "interface", "object")/False/'
BIN="$TMP/mut184/architecture_guard.sh" guard "$RB30C" --strict; BIN=
grep -vE ":(47|55) " "$TMP/b30c_expected" > "$TMP/mut184_expected"
check "变异 184 被发现：object/companion 内私有分类器第 47/55 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut184_expected" "$TMP/out"

RB30D=$(new_repo b3b30-ctor-ref-separation)
register "$RB30D"
kt "$RB30D" "$DBG" "$DBGP" \
  'fun PickAbsRef(a: Int): Any = a' \
  'fun PickObjRef(a: Int) = a'
B30DUSE="app/src/main/java/com/saschl/cameragps/debug/UseB330CtorRefSep.kt"
kt "$RB30D" "$B30DUSE" "$DBGP" \
  'class HostRefSep {' \
  '  abstract class PickAbsRef {' \
  '    companion object { operator fun invoke(x: Int) = x }' \
  '    class Inside {' \
  '      fun okCall() = PickAbsRef(1)' \
  '      val badRef: (Int) -> Any = ::PickAbsRef' \
  '    }' \
  '  }' \
  '  object PickObjRef { operator fun invoke() = 1 }' \
  '  fun badObjRef() = ::PickObjRef' \
  '}'
guard "$RB30D" --strict; W30D=$RC; cp "$TMP/out" "$TMP/w30d_out"
commit "$RB30D" "fixture b3b30-ctor-ref-separation"
R30D=0; ARCHITECTURE_GUARD_ROOT="$RB30D" "$GUARD" --git-ref HEAD --strict >"$TMP/r30d_out" 2>"$TMP/r30d_err" || R30D=$?
cat > "$TMP/b30d_expected" <<EOF
R7 $B30DUSE:7 → $DBGP.PickAbsRef
R7 $B30DUSE:11 → $DBGP.PickObjRef
EOF
check "B3-B30 构造器引用严格区分伴生 invoke 与对象 invoke（不可实例化/object 的 :: 引用均拒绝）" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W30D" "$R30D" "$TMP/b30d_expected" "$TMP/w30d_out" "$TMP/r30d_out"

check "变异 183c 改动了守卫（_self_owner_shadowed 退回用 self_call_sigs 放行 ::Class）" \
  mutate "$TMP/mut183c" \
  '/^    def _self_owner_shadowed/,/^    def is_shadowed/s/ctor_cands = entry\.get("self_ctor_sigs", ())/ctor_cands = entry.get("self_call_sigs", ())/'
BIN="$TMP/mut183c/architecture_guard.sh" guard "$RB30D" --strict; BIN=
grep -vF ":7 " "$TMP/b30d_expected" > "$TMP/mut183c_expected"
check "变异 183c 被发现：abstract class 伴生 invoke 混入 ::PickAbsRef 导致第 7 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut183c_expected" "$TMP/out"

RB31A=$(new_repo b3b31-arg-compat-lambda-grouping)
register "$RB31A"
kt "$RB31A" "$DBG" "$DBGP" \
  'fun PickVarScalar(x: Int, y: Int) = y' \
  'fun PickVarOnly(x: Int) = x' \
  'fun PickTailInt(f: () -> Int) = f()' \
  'fun impPick() = 0'
B31AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB331Args.kt"
kt "$RB31A" "$B31AUSE" "$DBGP" \
  'enum class EVarScalarMixed {' \
  '  PickVarScalar;' \
  '  operator fun invoke(vararg x: Int, y: Int) = 1' \
  '  fun bad() = PickVarScalar(x = 1, 2)' \
  '  fun okArr() = PickVarScalar(x = intArrayOf(1), 2)' \
  '  fun okPos() = PickVarScalar(1, y = 2)' \
  '}' \
  'enum class EVarScalarSingle {' \
  '  PickVarOnly;' \
  '  operator fun invoke(vararg x: Int) = 1' \
  '  fun bad() = PickVarOnly(x = 1)' \
  '  fun okArr() = PickVarOnly(x = intArrayOf(1))' \
  '}' \
  'enum class ETailIntBad {' \
  '  PickTailInt;' \
  '  operator fun invoke(x: Int) = x' \
  '  fun bad() = PickTailInt { 7 }' \
  '}' \
  'class HostTailOk {' \
  '  companion object {' \
  '    val impPick: Int.() -> Int = { this }' \
  '  }' \
  '  class Nested {' \
  '    val okGrouped: Int.() -> Int = ({ impPick() })' \
  '    val badGrouped: () -> Int = ({ impPick() })' \
  '  }' \
  '}'
guard "$RB31A" --strict; W31A=$RC; cp "$TMP/out" "$TMP/w31a_out"
commit "$RB31A" "fixture b3b31-arg-compat-lambda-grouping"
R31A=0; ARCHITECTURE_GUARD_ROOT="$RB31A" "$GUARD" --git-ref HEAD --strict >"$TMP/r31a_out" 2>"$TMP/r31a_err" || R31A=$?
cat > "$TMP/b31a_expected" <<EOF
R7 $B31AUSE:5 → $DBGP.PickVarScalar
R7 $B31AUSE:12 → $DBGP.PickVarOnly
R7 $B31AUSE:18 → $DBGP.PickTailInt
R7 $B31AUSE:26 → $DBGP.impPick
EOF
check "B3-B31 具名vararg标量拒绝、非函数末槽拒绝尾随lambda与分组显式接收者lambda在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W31A" "$R31A" "$TMP/b31a_expected" "$TMP/w31a_out" "$TMP/r31a_out"

check "变异 185a 改动了守卫（_matches_sig 撤销具名 vararg 标量字面量拦截）" \
  mutate "$TMP/mut185a" \
  '/^def _matches_sig/,/^def /s/if params\[slot\]\[2\]:/if False:/'
BIN="$TMP/mut185a/architecture_guard.sh" guard "$RB31A" --strict; BIN=
grep -vE ":(5|12) " "$TMP/b31a_expected" > "$TMP/mut185a_expected"
check "变异 185a 被发现：PickVarScalar(x=1,2) 第 5 行与 PickVarOnly(x=1) 第 12 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut185a_expected" "$TMP/out"

check "变异 185b 改动了守卫（_matches_sig 撤销尾随 lambda 对非函数末槽检查）" \
  mutate "$TMP/mut185b" \
  '/^def _matches_sig/,/^def /s/if not _slot_accepts_lambda(last_type, lambda_info=lambda_info, has_rec=last_rec, compat_fn=compat_fn, match_kw=match_kw):/if False:/'
BIN="$TMP/mut185b/architecture_guard.sh" guard "$RB31A" --strict; BIN=
grep -vF ":18 " "$TMP/b31a_expected" > "$TMP/mut185b_expected"
check "变异 185b 被发现：PickTailInt { 7 } 第 18 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut185b_expected" "$TMP/out"

check "变异 186 改动了守卫（显式接收者 lambda 初始化式撤销整式外层括号解包）" \
  mutate "$TMP/mut186" \
  's/while rhs_b < rhs_end and tokens\[rhs_b\]\[0\] == "(" and skip_balanced(tokens, rhs_b, "(", ")") == rhs_end:/while False:/'
BIN="$TMP/mut186/architecture_guard.sh" guard "$RB31A" --strict; BIN=
{ cat "$TMP/b31a_expected"
  echo "R7 $B31AUSE:25 → $DBGP.impPick"
} | sort -t: -k2,2n -s > "$TMP/mut186_expected"
check "变异 186 被发现：({ impPick() }) 第 25 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut186_expected" "$TMP/out"

RB31B=$(new_repo b3b31-receiver-identity-ctor-default)
register "$RB31B"
kt "$RB31B" "$DBG" "$DBGP" \
  'fun recPick() = 0' \
  'fun intPick() = 0' \
  'fun numPick() = 0' \
  'fun hostPick() = 0' \
  'fun recSelf() = 0'
B31BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB331Receivers.kt"
kt "$RB31B" "$B31BUSE" "$DBGP" \
  'class HostRec {' \
  '  class Target' \
  '  companion object {' \
  '    val recPick: Target.() -> Int = { 1 }' \
  '    val intPick: Int.() -> Int = { this }' \
  '    val nullPick: Int?.() -> Int = { 1 }' \
  '    val numPick: Number.() -> Int = { 1 }' \
  '    val hostPick: HostRec.() -> Int = { 1 }' \
  '    val recSelf: CtorDefaultBad.() -> Int = { 1 }' \
  '  }' \
  '  fun okHost() = hostPick()' \
  '  class Nested {' \
  '    class Target' \
  '    fun Target.badTarget() = recPick()' \
  '    fun HostRec.Target.okQualTarget() = recPick()' \
  '    fun kotlin.Int.okQualInt() = intPick()' \
  '    fun Int.okSubNull() = nullPick()' \
  '    fun Int?.badNullToNonNull() = intPick()' \
  '    fun Int.okIntToNumber() = numPick()' \
  '    fun badStaticHost() = hostPick()' \
  '  }' \
  '  class CtorDefaultBad {' \
  '    constructor(x: Int = recSelf())' \
  '    constructor(a: Int, b: Int) { recSelf() }' \
  '  }' \
  '  inner class InnerCtorDefaultOk {' \
  '    constructor(x: Int = hostPick())' \
  '  }' \
  '}'
guard "$RB31B" --strict; W31B=$RC; cp "$TMP/out" "$TMP/w31b_out"
commit "$RB31B" "fixture b3b31-receiver-identity-ctor-default"
R31B=0; ARCHITECTURE_GUARD_ROOT="$RB31B" "$GUARD" --git-ref HEAD --strict >"$TMP/r31b_out" 2>"$TMP/r31b_err" || R31B=$?
cat > "$TMP/b31b_expected" <<EOF
R7 $B31BUSE:15 → $DBGP.recPick
R7 $B31BUSE:19 → $DBGP.intPick
R7 $B31BUSE:21 → $DBGP.hostPick
R7 $B31BUSE:24 → $DBGP.recSelf
EOF
check "B3-B31 接收者身份区分、可空/子类型/限定名兼容、静态边界截断与次构造默认实参隔离在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W31B" "$R31B" "$TMP/b31b_expected" "$TMP/w31b_out" "$TMP/r31b_out"

check "变异 187 改动了守卫（收集隐式接收者时撤销 cuts_outer_receiver 停止条件）" \
  mutate "$TMP/mut187" \
  '/^        for entry in reversed(scope_stack):/,/^        direct_child = None/s/if entry\.get("cuts_outer_receiver"):/if False:/'
BIN="$TMP/mut187/architecture_guard.sh" guard "$RB31B" --strict; BIN=
grep -vF ":21 " "$TMP/b31b_expected" > "$TMP/mut187_expected"
check "变异 187 被发现（blind-static-cut）：静态嵌套类 HostRec.Nested 第 21 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut187_expected" "$TMP/out"

check "变异 188 改动了守卫（次构造器默认实参撤销 cuts_self_receiver 隔离）" \
  mutate "$TMP/mut188" \
  's/self_rec_cut_at\.setdefault(index + 1, \[\])\.append(cur)/pass/'
BIN="$TMP/mut188/architecture_guard.sh" guard "$RB31B" --strict; BIN=
grep -vF ":24 " "$TMP/b31b_expected" > "$TMP/mut188_expected"
check "变异 188 被发现：constructor(x: Int = recSelf()) 第 24 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut188_expected" "$TMP/out"

check "变异 189 改动了守卫（_type_compatible 跳过可空实参赋值给非空形参拒绝）" \
  mutate "$TMP/mut189" \
  '/^def _type_compatible/,/^def /s/if a_null and not r_null:/if False:/'
BIN="$TMP/mut189/architecture_guard.sh" guard "$RB31B" --strict; BIN=
grep -vF ":19 " "$TMP/b31b_expected" > "$TMP/mut189_expected"
check "变异 189 被发现：Int?.badNullToNonNull() = intPick() 第 19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut189_expected" "$TMP/out"

check "变异 190 改动了守卫（_type_compatible 撤销内置 Int→Number 超类型匹配）" \
  mutate "$TMP/mut190" \
  '/^def _type_compatible/,/^def /s/if r_base in _BUILTIN_SUPERTYPES\.get(a_base, ()) and ("<" not in r_val) and not r_args:/if False:/'
BIN="$TMP/mut190/architecture_guard.sh" guard "$RB31B" --strict; BIN=
{ cat "$TMP/b31b_expected"
  echo "R7 $B31BUSE:20 → $DBGP.numPick"
} | sort -t: -k2,2n -s > "$TMP/mut190_expected"
check "变异 190 被发现：Int 传给 Number.() -> Int 第 20 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut190_expected" "$TMP/out"

RB31C=$(new_repo b3b31-ctor-ref-expect-object-overload)
register "$RB31C"
kt "$RB31C" "$DBG" "$DBGP" \
  'fun PickPrivZero(x: String) = x' \
  'fun PickPrivInt(x: String): String = x' \
  'fun PickSecRef(x: Int): Any = x' \
  'fun SibPick(x: String) = x' \
  'fun BodylessObj() = 0' \
  'fun PickOverload(a: Int) = a' \
  'fun PickCtorFun(a: Int) = a'
B31CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB331CtorRefObj.kt"
kt "$RB31C" "$B31CUSE" "$DBGP" \
  'class HostRefCtor {' \
  '  class PickPrivZero private constructor() {' \
  '    class Inside {' \
  '      val badRef: (String) -> String = ::PickPrivZero' \
  '      val okRef: () -> PickPrivZero = ::PickPrivZero' \
  '    }' \
  '  }' \
  '  class PickPrivInt private constructor(x: Int) {' \
  '    class Inside {' \
  '      val badRef: (String) -> String = ::PickPrivInt' \
  '      val badArg: (String) -> Any = ::PickPrivInt' \
  '      val okRef: (Int) -> PickPrivInt = ::PickPrivInt' \
  '    }' \
  '  }' \
  '  class PickSecRef {' \
  '    private constructor(x: Int)' \
  '    class Inside {' \
  '      val okSecRef: (Int) -> PickSecRef = ::PickSecRef' \
  '    }' \
  '  }' \
  '  class SibPick(x: Int)' \
  '  class Sibling {' \
  '    val badRef: (String) -> String = ::SibPick' \
  '    val okRef: (Int) -> SibPick = ::SibPick' \
  '  }' \
  '}' \
  'object HostObjBodyless {' \
  '  object BodylessObj' \
  '  class Nested {' \
  '    fun badCall() = BodylessObj()' \
  '    fun badRef() = ::BodylessObj' \
  '    val okVal = BodylessObj' \
  '  }' \
  '}' \
  'object HostObjOverload {' \
  '  class PickOverload private constructor(x: Boolean, y: Int)' \
  '  fun PickOverload() = 1' \
  '  class Nested {' \
  '    fun badArity() = PickOverload(1)' \
  '    fun okFun() = PickOverload()' \
  '  }' \
  '  class PickCtorFun(x: Int)' \
  '  fun PickCtorFun() = 1' \
  '  fun okCtorFun() = PickCtorFun(1)' \
  '}'
guard "$RB31C" --strict; W31C=$RC; cp "$TMP/out" "$TMP/w31c_out"
commit "$RB31C" "fixture b3b31-ctor-ref-expect-object-overload"
R31C=0; ARCHITECTURE_GUARD_ROOT="$RB31C" "$GUARD" --git-ref HEAD --strict >"$TMP/r31c_out" 2>"$TMP/r31c_err" || R31C=$?
cat > "$TMP/b31c_expected" <<EOF
R7 $B31CUSE:5 → $DBGP.PickPrivZero
R7 $B31CUSE:11 → $DBGP.PickPrivInt
R7 $B31CUSE:12 → $DBGP.PickPrivInt
R7 $B31CUSE:24 → $DBGP.SibPick
R7 $B31CUSE:31 → $DBGP.BodylessObj
R7 $B31CUSE:32 → $DBGP.BodylessObj
R7 $B31CUSE:40 → $DBGP.PickOverload
EOF
check "B3-B31 期望函数类型::Class核对、次构造::Class引用、无体对象调用/引用与对象同名成员重载在双入口精确命中 7 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W31C" "$R31C" "$TMP/b31c_expected" "$TMP/w31c_out" "$TMP/r31c_out"

check "变异 191 改动了守卫（_self_owner_shadowed 与 _static_classifier 跳过 expected_ref_fn 检查）" \
  mutate "$TMP/mut191" \
  's/expected_ref_fn = _cur_expected_fn_context(index) if is_callable_ref else None/expected_ref_fn = None/'
BIN="$TMP/mut191/architecture_guard.sh" guard "$RB31C" --strict; BIN=
grep -vE ":(5|11|12|24) " "$TMP/b31c_expected" > "$TMP/mut191_expected"
check "变异 191 被发现：期望类型不匹配的 ::PickPrivZero / ::PickPrivInt / ::SibPick 第 5/11/12/24 行全部漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut191_expected" "$TMP/out"

check "变异 192 改动了守卫（无体具名 object 撤销 nested_classifiers 登记）" \
  mutate "$TMP/mut192" \
  '/^                elif not companion:/,/^            obj_canon =/s/found\.nested_classifiers\.setdefault(parent_brace, set())\.add(declared)/pass/'
BIN="$TMP/mut192/architecture_guard.sh" guard "$RB31C" --strict; BIN=
grep -vE ":(31|32) " "$TMP/b31c_expected" > "$TMP/mut192_expected"
check "变异 192 被发现：无体 object BodylessObj() 与 ::BodylessObj 第 31/32 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut192_expected" "$TMP/out"

check "变异 193 改动了守卫（嵌套分类器与同名普通成员并存时撤销签名分流）" \
  mutate "$TMP/mut193" \
  's/and simple in entry\.get("nested_classifiers", ())/and simple in entry.get("nested_classifiers", ()) and simple not in entry.get("non_type_names", ())/'
BIN="$TMP/mut193/architecture_guard.sh" guard "$RB31C" --strict; BIN=
{ cat "$TMP/b31c_expected"
  echo "R7 $B31CUSE:45 → $DBGP.PickCtorFun"
} | sort -t: -k2,2n -s > "$TMP/mut193_expected"
check "变异 193 被发现：同名 fun PickCtorFun() 吞掉 PickCtorFun(1) 合法构造导致第 45 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut193_expected" "$TMP/out"

check "变异 194 改动了守卫（次级构造器撤回 self_ctor_sigs 登记，保留 self_call_sigs）" \
  mutate "$TMP/mut194" \
  's/found\.self_ctor_sigs\.setdefault(cls_brace, \[\])\.append(sig)/pass/'
BIN="$TMP/mut194/architecture_guard.sh" guard "$RB31C" --strict; BIN=
{ cat "$TMP/b31c_expected"
  echo "R7 $B31CUSE:19 → $DBGP.PickSecRef"
} | sort -t: -k2,2n -s > "$TMP/mut194_expected"
check "变异 194 被发现（blind-secondary-ref）：私有次构造 ::PickSecRef 第 19 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut194_expected" "$TMP/out"

RB32A=$(new_repo b3b32-arg-compat-receiver-vararg)
register "$RB32A"
kt "$RB32A" "$DBG" "$DBGP" \
  'fun PickQual(x: (String) -> String) = x("ok")' \
  'fun PickExpr(x: Int) = x' \
  'fun PickLit(x: Int) = x' \
  'fun PickLitAdapt(y: Long) = 2' \
  'fun PickVarRef(x: (String) -> String) = x("ok")' \
  'fun PickVarLam(x: (String) -> String) = x("ok")' \
  'fun pRetA() = 0' \
  'fun pAliasA() = 0'
B32AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB332A.kt"
kt "$RB32A" "$B32AUSE" "$DBGP" \
  'object Ref { fun go(s: String) = s }' \
  'fun goA(s: String) = s' \
  'enum class EQual {' \
  '  PickQual;' \
  '  operator fun invoke(vararg x: (String) -> String) = 1' \
  '  fun bad() = PickQual(x = Ref::go)' \
  '  fun okArr() = PickQual(x = arrayOf(Ref::go))' \
  '  fun okPos() = PickQual(Ref::go)' \
  '}' \
  'enum class EExpr {' \
  '  PickExpr;' \
  '  operator fun invoke(vararg x: Int) = 1' \
  '  fun bad() = PickExpr(x = 1 + 2)' \
  '  fun okArr() = PickExpr(x = intArrayOf(1 + 2))' \
  '}' \
  'enum class ELit {' \
  '  PickLit;' \
  '  operator fun invoke(x: String) = 1' \
  '  fun badIntToStr() = PickLit(1)' \
  '  fun okStr() = PickLit("ok")' \
  '}' \
  'enum class ELitAdapt {' \
  '  PickLitAdapt;' \
  '  operator fun invoke(x: Short) = 1' \
  '  fun okShort() = PickLitAdapt(1)' \
  '}' \
  'enum class EVarRef {' \
  '  PickVarRef;' \
  '  operator fun invoke(vararg x: (String) -> String) = 1' \
  '  fun badNamed() = PickVarRef(x = ::goA)' \
  '  fun okPos() = PickVarRef(::goA)' \
  '  fun okSpread() = PickVarRef(x = *arrayOf(::goA))' \
  '}' \
  'enum class EVarLam {' \
  '  PickVarLam;' \
  '  operator fun invoke(vararg x: (String) -> String) = 1' \
  '  fun badNamed() = PickVarLam(x = { s: String -> s })' \
  '  fun okPos() = PickVarLam({ s: String -> s })' \
  '  fun okSpread() = PickVarLam(x = *arrayOf({ s: String -> s }))' \
  '}' \
  'typealias IntRecA = Int.() -> Int' \
  'class HostRecA {' \
  '  companion object {' \
  '    val pRetA: Int.() -> Int = { this }' \
  '    val pAliasA: IntRecA = { 1 }' \
  '  }' \
  '  class Nested {' \
  '    fun okExpr(): Int.() -> Int = { pRetA() }' \
  '    fun okGrouped(): Int.() -> Int = ({ pRetA() })' \
  '    fun badNoRec(): () -> Int = { pRetA() }' \
  '    fun Int.okAlias() = pAliasA()' \
  '  }' \
  '}'
guard "$RB32A" --strict; W32A=$RC; cp "$TMP/out" "$TMP/w32a_out"
commit "$RB32A" "fixture b3b32-arg-compat-receiver-vararg"
R32A=0; ARCHITECTURE_GUARD_ROOT="$RB32A" "$GUARD" --git-ref HEAD --strict >"$TMP/r32a_out" 2>"$TMP/r32a_err" || R32A=$?
cat > "$TMP/b32a_expected" <<EOF
R7 $B32AUSE:7 → $DBGP.PickQual
R7 $B32AUSE:14 → $DBGP.PickExpr
R7 $B32AUSE:20 → $DBGP.PickLit
R7 $B32AUSE:31 → $DBGP.PickVarRef
R7 $B32AUSE:38 → $DBGP.PickVarLam
R7 $B32AUSE:51 → $DBGP.pRetA
EOF
check "B3-B32 限定引用/算式标量/整数字面量拒绝、vararg引用与lambda独立覆盖及函数值接收者路径在双入口精确命中 6 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W32A" "$R32A" "$TMP/b32a_expected" "$TMP/w32a_out" "$TMP/r32a_out"

check "变异 195a 改动了守卫（_is_bound_or_qual_callable_ref 撤销限定引用形态识别）" \
  mutate "$TMP/mut195a" \
  '/^    def _is_bound_or_qual_callable_ref/,/^    def /s/return pos == hi - 3/return False/'
BIN="$TMP/mut195a/architecture_guard.sh" guard "$RB32A" --strict; BIN=
grep -vF ":7 " "$TMP/b32a_expected" > "$TMP/mut195a_expected"
check "变异 195a 被发现：PickQual(x = Ref::go) 第 7 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut195a_expected" "$TMP/out"

check "变异 195b 改动了守卫（_eval_const_scalar_kind 撤销纯常量二目表达式求值）" \
  mutate "$TMP/mut195b" \
  '/^    def _eval_const_scalar_kind/,/^    def /s/if split_idx is None:/if True:/'
BIN="$TMP/mut195b/architecture_guard.sh" guard "$RB32A" --strict; BIN=
grep -vF ":14 " "$TMP/b32a_expected" > "$TMP/mut195b_expected"
check "变异 195b 被发现：PickExpr(x = 1 + 2) 第 14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut195b_expected" "$TMP/out"

check "变异 195c 改动了守卫（_arg_shape_compatible 撤销非函数标量字面量类型核对）" \
  mutate "$TMP/mut195c" \
  '/^def _arg_shape_compatible/,/^def /s/if p_kind == "declared":/return True\n        if p_kind == "declared":/'
BIN="$TMP/mut195c/architecture_guard.sh" guard "$RB32A" --strict; BIN=
grep -vF ":20 " "$TMP/b32a_expected" > "$TMP/mut195c_expected"
check "变异 195c 被发现：PickLit(1) 对 x: String 第 20 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut195c_expected" "$TMP/out"

check "变异 196 改动了守卫（保留 scalar_literal 拦阻，撤销具名 vararg 对 callable_ref/lambda 的拒绝）" \
  mutate "$TMP/mut196" \
  '/^def _matches_sig/,/^def /s/if arg_shape in ("scalar_literal", "lambda", "callable_ref"):/if arg_shape == "scalar_literal":/'
BIN="$TMP/mut196/architecture_guard.sh" guard "$RB32A" --strict; BIN=
grep -vE ":(7|31|38) " "$TMP/b32a_expected" > "$TMP/mut196_expected"
check "变异 196 被发现：PickQual(x=Ref::go) 第 7 行、PickVarRef(x=::goA) 第 31 行与 PickVarLam(x={...}) 第 38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut196_expected" "$TMP/out"
BIN="$TMP/mut196/architecture_guard.sh" guard "$RB31A" --strict; BIN=
check "变异 196 保留 RB31A 既有具名 vararg 标量输出不变" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/b31a_expected" "$TMP/out"

check "变异 197 改动了守卫（表达式函数体返回显式接收者函数值时撤销 lambda 接收者登记）" \
  mutate "$TMP/mut197" \
  's/_register_lambda_receiver_rhs(sig_end + 1, expr_end, ret_type_sig)/pass/'
BIN="$TMP/mut197/architecture_guard.sh" guard "$RB32A" --strict; BIN=
{ cat "$TMP/b32a_expected"
  echo "R7 $B32AUSE:49 → $DBGP.pRetA"
  echo "R7 $B32AUSE:50 → $DBGP.pRetA"
} | sort -t: -k2,2n -s > "$TMP/mut197_expected"
check "变异 197 被发现：fun okExpr/okGrouped 第 49/50 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut197_expected" "$TMP/out"

check "变异 198 改动了守卫（_function_type_sig 撤销 typealias 接收者函数类型展开）" \
  mutate "$TMP/mut198" \
  '/^def _function_type_sig/,/^def /s/if alias_hit is not None and alias_hit\[0\] not in _visited_aliases:/if False:/'
BIN="$TMP/mut198/architecture_guard.sh" guard "$RB32A" --strict; BIN=
{ cat "$TMP/b32a_expected"
  echo "R7 $B32AUSE:52 → $DBGP.pAliasA"
} | sort -t: -k2,2n -s > "$TMP/mut198_expected"
check "变异 198 被发现：伴生 typealias 接收者 fun Int.okAlias 第 52 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut198_expected" "$TMP/out"

RB32B=$(new_repo b3b32-expected-fn-cast-member-ref)
register "$RB32B"
kt "$RB32B" "$DBG" "$DBGP" \
  'fun PickNamed(s: String): Any = s' \
  'fun PickAlias(s: String): Any = s' \
  'fun PickIf(s: String): Any = s' \
  'fun PickCall(s: String): Any = s' \
  'fun PickCallTop(s: String): Any = s' \
  'fun PickCast(n: Int): String = n.toString()' \
  'fun PickM6(s: String) = s' \
  'fun PickM6Ret(n: Int): String = n.toString()' \
  'fun PickCtorRet(n: Int): String = n.toString()' \
  'fun PickBlockRet(n: Int): String = n.toString()'
B32BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB332B.kt"
kt "$RB32B" "$B32BUSE" "$DBGP" \
  'class Host2B {' \
  '  class PickNamed private constructor(x: Int) {' \
  '    class Inside { val ref: (text: String) -> Any = ::PickNamed }' \
  '    class Ok { val ref: (value: Int) -> Any = ::PickNamed }' \
  '  }' \
  '  typealias BuildStr = (String) -> Any' \
  '  typealias BuildInt = (Int) -> Any' \
  '  class PickAlias private constructor(x: Int) {' \
  '    class Inside { val ref: BuildStr = ::PickAlias }' \
  '    class Ok { val ref: BuildInt = ::PickAlias }' \
  '  }' \
  '  class PickIf private constructor(x: Int) {' \
  '    class Inside { fun f(choose: Boolean): Any { val r: (String) -> Any = if (choose) ::PickIf else { s: String -> s }; return r } }' \
  '    class Ok { fun f(choose: Boolean): Any { val r: (Int) -> Any = if (choose) ::PickIf else { i: Int -> i }; return r } }' \
  '  }' \
  '  fun consumeStr(f: (String) -> Any) = f("ok")' \
  '  fun consumeInt(f: (Int) -> Any) = f(1)' \
  '  inner class PickCall private constructor(x: Int) {' \
  '    inner class Inside { fun f() = consumeStr(::PickCall) }' \
  '    inner class Ok { fun f() = consumeInt(::PickCall) }' \
  '  }' \
  '  class PickCallTop private constructor(x: Int) {' \
  '    class Inside { fun f() = consumeStrTop(::PickCallTop) }' \
  '    class Ok { fun f() = consumeIntTop(::PickCallTop) }' \
  '  }' \
  '  class PickCast private constructor(x: Int) {' \
  '    class Ok { val ref: Any = (::PickCast) as (Int) -> String }' \
  '  }' \
  '  object HostObjM6 {' \
  '    class PickM6 private constructor(a: Boolean, b: Int)' \
  '    fun PickM6(x: Int) = x' \
  '    class PickM6Ret private constructor(a: Boolean, b: Int)' \
  '    fun PickM6Ret(x: Int): Int = x' \
  '    class Nested {' \
  '      val bad: (String) -> String = ::PickM6' \
  '      val ok: (Int) -> Int = ::PickM6' \
  '      val badRet: (Int) -> String = ::PickM6Ret' \
  '      val okRet: (Int) -> Int = ::PickM6Ret' \
  '    }' \
  '  }' \
  '  class PickCtorRet private constructor(n: Int) {' \
  '    class Inside {' \
  '      val badRet: (Int) -> String = ::PickCtorRet' \
  '      val okAny: (Int) -> Any = ::PickCtorRet' \
  '    }' \
  '  }' \
  '  class PickBlockRet private constructor(n: Int) {' \
  '    class Inside {' \
  '      fun badBlock(): (Int) -> String { return ::PickBlockRet }' \
  '      fun okBlock(): (Int) -> Any { return ::PickBlockRet }' \
  '    }' \
  '  }' \
  '}' \
  'fun consumeStrTop(f: (String) -> Any) = f("ok")' \
  'fun consumeIntTop(f: (Int) -> Any) = f(1)'
guard "$RB32B" --strict; W32B=$RC; cp "$TMP/out" "$TMP/w32b_out"
commit "$RB32B" "fixture b3b32-expected-fn-cast-member-ref"
R32B=0; ARCHITECTURE_GUARD_ROOT="$RB32B" "$GUARD" --git-ref HEAD --strict >"$TMP/r32b_out" 2>"$TMP/r32b_err" || R32B=$?
cat > "$TMP/b32b_expected" <<EOF
R7 $B32BUSE:4 → $DBGP.PickNamed
R7 $B32BUSE:10 → $DBGP.PickAlias
R7 $B32BUSE:14 → $DBGP.PickIf
R7 $B32BUSE:20 → $DBGP.PickCall
R7 $B32BUSE:24 → $DBGP.PickCallTop
R7 $B32BUSE:36 → $DBGP.PickM6
R7 $B32BUSE:38 → $DBGP.PickM6Ret
R7 $B32BUSE:44 → $DBGP.PickCtorRet
R7 $B32BUSE:50 → $DBGP.PickBlockRet
EOF
check "B3-B32 函数类型命名参数/别名/if/直接调用传播、as强转豁免、成员函数引用与ctor结果/return语句回归测试在双入口精确命中 9 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W32B" "$R32B" "$TMP/b32b_expected" "$TMP/w32b_out" "$TMP/r32b_out"

check "变异 199a 改动了守卫（_strip_fn_param_name 撤销函数类型形参名剥离）" \
  mutate "$TMP/mut199a" \
  '/^def _strip_fn_param_name/,/^def /s/return cur + 2/return s/'
BIN="$TMP/mut199a/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vF ":4 " "$TMP/b32b_expected" > "$TMP/mut199a_expected"
check "变异 199a 被发现：val ref: (text: String) -> Any = ::PickNamed 第 4 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut199a_expected" "$TMP/out"

check "变异 199b 改动了守卫（_function_type_expectation 撤销函数类型别名展开）" \
  mutate "$TMP/mut199b" \
  '/^def _function_type_expectation/,/^def /s/if alias_hit is not None and alias_hit\[0\] not in _visited_aliases:/if False:/'
BIN="$TMP/mut199b/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vF ":10 " "$TMP/b32b_expected" > "$TMP/mut199b_expected"
check "变异 199b 被发现：val ref: BuildStr = ::PickAlias 第 10 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut199b_expected" "$TMP/out"

check "变异 199c 改动了守卫（_cur_expected_fn_context 退回仅紧邻赋值/return，撤销 if 区间传播）" \
  mutate "$TMP/mut199c" \
  '/^    def _cur_expected_fn_context/,/^    def /s/return top_exp\["expected"\]/return assign_expected_fn_at[ref_op - 1] if ref_op - 1 in assign_expected_fn_at else None/'
BIN="$TMP/mut199c/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vE ":(14|20|24|50) " "$TMP/b32b_expected" > "$TMP/mut199c_expected"
check "变异 199c 被发现：if/直接调用/块return 第 14/20/24/50 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut199c_expected" "$TMP/out"

check "变异 199d 改动了守卫（调用括号处撤销形参期望函数类型传播）" \
  mutate "$TMP/mut199d" \
  's/cand_sigs = _lookup_callee_sigs_at(base_callee_i, call_spec_here, act_recs)/cand_sigs = ()/'
BIN="$TMP/mut199d/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vE ":(20|24) " "$TMP/b32b_expected" > "$TMP/mut199d_expected"
check "变异 199d 被发现：consumeStr(::PickCall) 与 consumeStrTop(::PickCallTop) 第 20/24 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut199d_expected" "$TMP/out"

check "变异 200 改动了守卫（分类器并存时成员函数引用退回按简单名放行）" \
  mutate "$TMP/mut200" \
  '/^                def _member_callable_ref_shadowed/,/^                def _classifier_body_shadowed/s/if mb_funs and (expected_ref_fn is None/if mb_funs and (True/'
BIN="$TMP/mut200/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vE ":(36|38) " "$TMP/b32b_expected" > "$TMP/mut200_expected"
check "变异 200 被发现：::PickM6 与 ::PickM6Ret 第 36/38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut200_expected" "$TMP/out"

check "变异 201 改动了守卫（_callable_matches_expected 撤销结果类型核对，保留实参参数校验）" \
  mutate "$TMP/mut201" \
  '/^def _callable_matches_expected/,/^def /s/if eff_ret_k is not None and exp_ret is not None:/if False:/'
BIN="$TMP/mut201/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vE ":(38|44|50) " "$TMP/b32b_expected" > "$TMP/mut201_expected"
check "变异 201 被发现：仅返回类型不匹配的 ::PickM6Ret / ::PickCtorRet / ::PickBlockRet 第 38/44/50 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut201_expected" "$TMP/out"
BIN="$TMP/mut201/architecture_guard.sh" guard "$RB31C" --strict; BIN=
check "变异 201 下 RB31C 的 7 条既有断言仍保持完全通过" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/b31c_expected" "$TMP/out"

check "变异 202 改动了守卫（停用普通 return ::Class 期望返回类型，保留属性赋值路径）" \
  mutate "$TMP/mut202" \
  '/^        elif tok == "return":/,/^        elif /s/_push_expect(index + 1, ret_stmt_end, entry\.get("expected_return_fn"))/pass/'
BIN="$TMP/mut202/architecture_guard.sh" guard "$RB32B" --strict; BIN=
grep -vF ":50 " "$TMP/b32b_expected" > "$TMP/mut202_expected"
check "变异 202 被发现：块体 return ::PickBlockRet 第 50 行漏报且属性赋值第 4/10/44 行不受影响" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut202_expected" "$TMP/out"

RB32C=$(new_repo b3b32-generic-super-variance)
register "$RB32C"
kt "$RB32C" "$DBG" "$DBGP" \
  'fun gDiff() = 0' \
  'fun gVar() = 0' \
  'fun gInv() = 0' \
  'fun gList() = 0' \
  'fun gMList() = 0'
B32CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB332C.kt"
kt "$RB32C" "$B32CUSE" "$DBGP" \
  'open class BaseGen<T>' \
  'class ChildStr : BaseGen<String>()' \
  'class BaseOut<out T>' \
  'class BaseInv<T>' \
  'class HostGenC {' \
  '  companion object {' \
  '    val gDiff: BaseGen<Int>.() -> Int = { 1 }' \
  '    val gVar: BaseOut<Number>.() -> Int = { 1 }' \
  '    val gInv: BaseInv<Number>.() -> Int = { 1 }' \
  '    val gList: List<Number>.() -> Int = { 1 }' \
  '    val gMList: MutableList<Number>.() -> Int = { 1 }' \
  '  }' \
  '  fun ChildStr.bad() = gDiff()' \
  '  fun BaseOut<Int>.okOut() = gVar()' \
  '  fun BaseInv<Int>.badInv() = gInv()' \
  '  fun List<Int>.okList() = gList()' \
  '  fun MutableList<Int>.okMListToList() = gList()' \
  '  fun MutableList<Int>.badMListToMList() = gMList()' \
  '}'
guard "$RB32C" --strict; W32C=$RC; cp "$TMP/out" "$TMP/w32c_out"
commit "$RB32C" "fixture b3b32-generic-super-variance"
R32C=0; ARCHITECTURE_GUARD_ROOT="$RB32C" "$GUARD" --git-ref HEAD --strict >"$TMP/r32c_out" 2>"$TMP/r32c_err" || R32C=$?
cat > "$TMP/b32c_expected" <<EOF
R7 $B32CUSE:14 → $DBGP.gDiff
R7 $B32CUSE:16 → $DBGP.gInv
R7 $B32CUSE:19 → $DBGP.gMList
EOF
check "B3-B32 继承具体泛型实参、声明处 out 型变与内置泛型集合子类型型变在双入口精确命中 3 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W32C" "$R32C" "$TMP/b32c_expected" "$TMP/w32c_out" "$TMP/r32c_out"

check "变异 203a 改动了守卫（_type_compatible 撤销超类型链具体类型实参检查）" \
  mutate "$TMP/mut203a" \
  '/^def _type_compatible/,/^def /s/if r_args:/if False:/'
BIN="$TMP/mut203a/architecture_guard.sh" guard "$RB32C" --strict; BIN=
grep -vE ":(14|16) " "$TMP/b32c_expected" > "$TMP/mut203a_expected"
check "变异 203a 被发现：ChildStr : BaseGen<String>() 对 BaseGen<Int> 第 14 行与不变 BaseInv 第 16 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut203a_expected" "$TMP/out"

check "变异 203b 改动了守卫（_type_args_compatible 撤销声明处 out 协变支持）" \
  mutate "$TMP/mut203b" \
  '/^def _type_args_compatible/,/^def /s/or (r_proj == "" and decl_var == "out"):/:/'
BIN="$TMP/mut203b/architecture_guard.sh" guard "$RB32C" --strict; BIN=
{ cat "$TMP/b32c_expected"
  echo "R7 $B32CUSE:15 → $DBGP.gVar"
  echo "R7 $B32CUSE:17 → $DBGP.gList"
  echo "R7 $B32CUSE:18 → $DBGP.gList"
} | sort -t: -k2,2n -s > "$TMP/mut203b_expected"
check "变异 203b 被发现：BaseOut<Int>→BaseOut<Number>、List<Int>/MutableList<Int>→List<Number> 第 15/17/18 行全部误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut203b_expected" "$TMP/out"

check "变异 203c 改动了守卫（_type_compatible 撤销 MutableList→List 参数化内建协变转发）" \
  mutate "$TMP/mut203c" \
  '/^def _type_compatible/,/^def /s/if (r_base in _SINGLE_ARG_COLLECTION_SUPERS/if False and (r_base in _SINGLE_ARG_COLLECTION_SUPERS/'
BIN="$TMP/mut203c/architecture_guard.sh" guard "$RB32C" --strict; BIN=
{ cat "$TMP/b32c_expected"
  echo "R7 $B32CUSE:18 → $DBGP.gList"
} | sort -t: -k2,2n -s > "$TMP/mut203c_expected"
check "变异 203c 被发现：MutableList<Int> 传给 List<Number>.() 第 18 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut203c_expected" "$TMP/out"

RB33A=$(new_repo b3b33-literals-and-lambda-expr)
register "$RB33A"
kt "$RB33A" "$DBG" "$DBGP" \
  'fun PickUInt33(x: Int) = x' \
  'fun PickByte33(x: Int) = x' \
  'fun PickIntOv33(x: Long) = x' \
  'fun PickExp33(x: Double) = x' \
  'fun PickDot33(x: Double) = x' \
  'fun PickLitRef33(x: () -> String) = x()' \
  'fun PickLamArr33(x: Int) = x' \
  'fun PickLamStr33(x: Int) = x' \
  'fun PickLamNum33(x: Int) = x'
B33AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB333A.kt"
kt "$RB33A" "$B33AUSE" "$DBGP" \
  'fun String.echo33() = this' \
  'enum class EUInt33 {' \
  '  PickUInt33;' \
  '  operator fun invoke(x: UInt) = 1' \
  '  fun badSigned() = PickUInt33(1)' \
  '  fun okUnsigned() = PickUInt33(1u)' \
  '}' \
  'enum class EUByte33 {' \
  '  PickByte33;' \
  '  operator fun invoke(x: UByte) = 1' \
  '  fun okUnsigned() = PickByte33(1u)' \
  '}' \
  'enum class EByteRange33 {' \
  '  PickByte33;' \
  '  operator fun invoke(x: Byte) = 1' \
  '  fun badOver() = PickByte33(128)' \
  '  fun okMax() = PickByte33(127)' \
  '}' \
  'enum class EIntOv33 {' \
  '  PickIntOv33;' \
  '  operator fun invoke(x: Int) = 1' \
  '  fun badOver() = PickIntOv33(2147483648)' \
  '  fun okMin() = PickIntOv33(-2147483648)' \
  '}' \
  'enum class EExpOk33 {' \
  '  PickExp33;' \
  '  operator fun invoke(x: Double) = 1.0' \
  '  fun okExp() = PickExp33(1e2)' \
  '}' \
  'enum class EExpBad33 {' \
  '  PickExp33;' \
  '  operator fun invoke(x: Int) = 1' \
  '  fun badExp() = PickExp33(1e2)' \
  '}' \
  'enum class EDotBad33 {' \
  '  PickDot33;' \
  '  operator fun invoke(x: Int) = 1' \
  '  fun badDot() = PickDot33(.5)' \
  '}' \
  'enum class ELitRef33 {' \
  '  PickLitRef33;' \
  '  operator fun invoke(vararg x: () -> String) = "ok"' \
  '  fun bad() = PickLitRef33(x = "p"::echo33)' \
  '  fun okArr() = PickLitRef33(x = arrayOf("p"::echo33))' \
  '}' \
  'enum class ELamArr33 {' \
  '  PickLamArr33;' \
  '  operator fun invoke(vararg x: Int) = 1' \
  '  fun okArrLam() = PickLamArr33(x = { intArrayOf(1) }())' \
  '}' \
  'enum class ELamStr33 {' \
  '  PickLamStr33;' \
  '  operator fun invoke(x: String) = 1' \
  '  fun okStrLam() = PickLamStr33({ "p" }())' \
  '}' \
  'enum class ELamNum33 {' \
  '  PickLamNum33;' \
  '  operator fun invoke(vararg x: Int) = 1' \
  '  fun badNumLam() = PickLamNum33(x = { 1 }())' \
  '}'
guard "$RB33A" --strict; W33A=$RC; cp "$TMP/out" "$TMP/w33a_out"
commit "$RB33A" "fixture b3b33-literals-and-lambda-expr"
R33A=0; ARCHITECTURE_GUARD_ROOT="$RB33A" "$GUARD" --git-ref HEAD --strict >"$TMP/r33a_out" 2>"$TMP/r33a_err" || R33A=$?
cat > "$TMP/b33a_expected" <<EOF
R7 $B33AUSE:6 → $DBGP.PickUInt33
R7 $B33AUSE:17 → $DBGP.PickByte33
R7 $B33AUSE:23 → $DBGP.PickIntOv33
R7 $B33AUSE:34 → $DBGP.PickExp33
R7 $B33AUSE:39 → $DBGP.PickDot33
R7 $B33AUSE:44 → $DBGP.PickLitRef33
R7 $B33AUSE:60 → $DBGP.PickLamNum33
EOF
check "B3-B33 字面量符号/范围/科学记数法/前导点、字符串绑定引用与立即调用lambda结果在双入口精确命中 7 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W33A" "$R33A" "$TMP/b33a_expected" "$TMP/w33a_out" "$TMP/r33a_out"

check "变异 204a 改动了守卫（_SCALAR_TARGET_BY_LITERAL 把 UInt 加回有符号 IntLiteral 允许集）" \
  mutate "$TMP/mut204a" \
  '/^_SCALAR_TARGET_BY_LITERAL =/,/^}/s/"IntLiteral": frozenset({"Int", "Long", "Short", "Byte", "Number", "Comparable", "Any"})/"IntLiteral": frozenset({"Int", "Long", "Short", "Byte", "UInt", "Number", "Comparable", "Any"})/'
BIN="$TMP/mut204a/architecture_guard.sh" guard "$RB33A" --strict; BIN=
grep -vF ":6 " "$TMP/b33a_expected" > "$TMP/mut204a_expected"
check "变异 204a 被发现：PickUInt33(1) 第 6 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut204a_expected" "$TMP/out"

check "变异 204b 改动了守卫（_SCALAR_TARGET_BY_LITERAL 撤销 1u 对窄无符号整数 UByte 的适配）" \
  mutate "$TMP/mut204b" \
  '/^_SCALAR_TARGET_BY_LITERAL =/,/^}/s/"UIntLiteral": frozenset({"UInt", "ULong", "UShort", "UByte", "Comparable", "Any"})/"UIntLiteral": frozenset({"UInt", "Comparable", "Any"})/'
BIN="$TMP/mut204b/architecture_guard.sh" guard "$RB33A" --strict; BIN=
{ cat "$TMP/b33a_expected"
  echo "R7 $B33AUSE:12 → $DBGP.PickByte33"
} | sort -t: -k2,2n -s > "$TMP/mut204b_expected"
check "变异 204b 被发现：PickByte33(1u) 对 UByte 第 12 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut204b_expected" "$TMP/out"

check "变异 204c 改动了守卫（_arg_shape_compatible 撤销整数常量边界 _INT_LITERAL_BOUNDS 检查）" \
  mutate "$TMP/mut204c" \
  '/^def _arg_shape_compatible/,/^def /s/if lit_val is not None and p_base in _INT_LITERAL_BOUNDS:/if False:/'
BIN="$TMP/mut204c/architecture_guard.sh" guard "$RB33A" --strict; BIN=
grep -vE ":(17|23) " "$TMP/b33a_expected" > "$TMP/mut204c_expected"
check "变异 204c 被发现：Byte 接收 128 第 17 行与 Int 接收 2147483648 第 23 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut204c_expected" "$TMP/out"

check "变异 204d 改动了守卫（_classify_numeric_tok 与前导点浮点分支失效）" \
  mutate "$TMP/mut204d" \
  '/^    def _classify_numeric_tok/,/^    def /s/if _FLOAT_EXP_RE\.match(lower):/if False:/;/^    def _eval_const_scalar_kind/,/^    def /s/if lit_pos + 2 == hi and tokens\[lit_pos\]\[0\] == "\."/if False/'
BIN="$TMP/mut204d/architecture_guard.sh" guard "$RB33A" --strict; BIN=
grep -vE ":(34|39) " "$TMP/b33a_expected" > "$TMP/mut204d_expected"
{ cat "$TMP/mut204d_expected"
  echo "R7 $B33AUSE:29 → $DBGP.PickExp33"
} | sort -t: -k2,2n -s > "$TMP/mut204d_expected2"
check "变异 204d 被发现：1e2 对 Double 第 29 行误报且 1e2/.5 对 Int 第 34/39 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut204d_expected2" "$TMP/out"

check "变异 205a 改动了守卫（_is_bound_or_qual_callable_ref 撤销字符串字面量接收者 token）" \
  mutate "$TMP/mut205a" \
  '/^    def _is_bound_or_qual_callable_ref/,/^    def /s/"<literal>", "true", "false", "null"/"true", "false", "null"/'
BIN="$TMP/mut205a/architecture_guard.sh" guard "$RB33A" --strict; BIN=
grep -vF ":44 " "$TMP/b33a_expected" > "$TMP/mut205a_expected"
check "变异 205a 被发现：PickLitRef33(x = \"p\"::echo33) 第 44 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut205a_expected" "$TMP/out"

check "变异 205b 改动了守卫（_classify_arg_shape 对立即调用 lambda 退回无条件按 lambda 归类）" \
  mutate "$TMP/mut205b" \
  '/^    def _classify_arg_shape/,/^    def /s/if brace_end == hi:/if True:/'
BIN="$TMP/mut205b/architecture_guard.sh" guard "$RB33A" --strict; BIN=
{ cat "$TMP/b33a_expected"
  echo "R7 $B33AUSE:50 → $DBGP.PickLamArr33"
  echo "R7 $B33AUSE:55 → $DBGP.PickLamStr33"
} | sort -t: -k2,2n -s > "$TMP/mut205b_expected"
check "变异 205b 被发现：{ intArrayOf(1) }() 第 50 行与 { \"p\" }() 第 55 行均误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut205b_expected" "$TMP/out"

RB33B=$(new_repo b3b33-cast-shadow-alias-member)
register "$RB33B"
kt "$RB33B" "$DBG" "$DBGP" \
  'fun PickCast33(n: Int): String = n.toString()' \
  'fun PickShadow33(s: String): Any = s' \
  'fun PickGenAlias33(s: String): Any = s' \
  'fun pRecAlias33() = 0' \
  'fun PickSingle33(s: String) = s'
B33BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB333B.kt"
kt "$RB33B" "$B33BUSE" "$DBGP" \
  'class Host33B {' \
  '  class PickCast33 private constructor(x: Int) {' \
  '    class Inside {' \
  '      val okCast: (Int) -> String = (::PickCast33) as (Int) -> String' \
  '      val badDirect: (Int) -> String = ::PickCast33' \
  '    }' \
  '  }' \
  '  class PickShadow33 private constructor(x: Int) {' \
  '    class Inside {' \
  '      fun okLocalVal(): Any {' \
  '        val consume33: ((Int) -> Any) -> Any = { it(1) }' \
  '        return consume33(::PickShadow33)' \
  '      }' \
  '      fun badTopFun() = consume33(::PickShadow33)' \
  '    }' \
  '  }' \
  '  typealias BuildGen33<T> = (T) -> Any' \
  '  typealias RecGen33<T> = T.() -> Int' \
  '  class PickGenAlias33 private constructor(x: Int) {' \
  '    class Inside {' \
  '      val badAlias: BuildGen33<String> = ::PickGenAlias33' \
  '      val okAlias: BuildGen33<Int> = ::PickGenAlias33' \
  '    }' \
  '  }' \
  '  companion object {' \
  '    val pRecAlias33: RecGen33<Int> = { 1 }' \
  '  }' \
  '  fun Int.okRecAlias() = pRecAlias33()' \
  '  object SingleHost33 {' \
  '    fun PickSingle33(n: Int): Int = n' \
  '    class Nested {' \
  '      val badMember: (String) -> String = ::PickSingle33' \
  '      val okMember: (Int) -> Int = ::PickSingle33' \
  '    }' \
  '  }' \
  '}' \
  'fun consume33(f: (String) -> Any) = f("ok")'
guard "$RB33B" --strict; W33B=$RC; cp "$TMP/out" "$TMP/w33b_out"
commit "$RB33B" "fixture b3b33-cast-shadow-alias-member"
R33B=0; ARCHITECTURE_GUARD_ROOT="$RB33B" "$GUARD" --git-ref HEAD --strict >"$TMP/r33b_out" 2>"$TMP/r33b_err" || R33B=$?
cat > "$TMP/b33b_expected" <<EOF
R7 $B33BUSE:6 → $DBGP.PickCast33
R7 $B33BUSE:15 → $DBGP.PickShadow33
R7 $B33BUSE:22 → $DBGP.PickGenAlias33
R7 $B33BUSE:33 → $DBGP.PickSingle33
EOF
check "B3-B33 强转截断、局部函数值遮蔽调用传播、泛型函数别名与无分类器单成员签名校验在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W33B" "$R33B" "$TMP/b33b_expected" "$TMP/w33b_out" "$TMP/r33b_out"

check "变异 206 改动了守卫（_cur_expected_fn_context 撤销右侧 as 强转期望类型截断）" \
  mutate "$TMP/mut206" \
  '/^    def _cur_expected_fn_context/,/^    def /s/== "as":/== "__disabled_as__":/g'
BIN="$TMP/mut206/architecture_guard.sh" guard "$RB33B" --strict; BIN=
{ cat "$TMP/b33b_expected"
  echo "R7 $B33BUSE:5 → $DBGP.PickCast33"
} | sort -t: -k2,2n -s > "$TMP/mut206_expected"
check "变异 206 被发现：val okCast = (::PickCast33) as ... 第 5 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut206_expected" "$TMP/out"

check "变异 207 改动了守卫（_lookup_call_sigs 撤销局部值/形参遮蔽停止外层函数查找）" \
  mutate "$TMP/mut207" \
  '/^    def _lookup_call_sigs/,/^    def /s/if local_v:/if False:/;/^    def _lookup_call_sigs/,/^    def /s/if callee_name in entry\.get("names", ()):/if False:/'
BIN="$TMP/mut207/architecture_guard.sh" guard "$RB33B" --strict; BIN=
{ cat "$TMP/b33b_expected"
  echo "R7 $B33BUSE:13 → $DBGP.PickShadow33"
} | sort -t: -k2,2n -s > "$TMP/mut207_expected"
check "变异 207 被发现：局部 val consume33 遮蔽后 consume33(::PickShadow33) 第 13 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut207_expected" "$TMP/out"

check "变异 208 改动了守卫（_resolve_alias_target 退回拒绝带泛型实参的 typealias）" \
  mutate "$TMP/mut208" \
  '/^def _resolve_alias_target/,/^def /s/if head_end < pos:/if head_end < pos: return None\n    if False:/'
BIN="$TMP/mut208/architecture_guard.sh" guard "$RB33B" --strict; BIN=
grep -vF ":22 " "$TMP/b33b_expected" > "$TMP/mut208_expected"
{ cat "$TMP/mut208_expected"
  echo "R7 $B33BUSE:29 → $DBGP.pRecAlias33"
} | sort -t: -k2,2n -s > "$TMP/mut208_expected2"
check "变异 208 被发现：泛型别名 BuildGen33 第 22 行漏报且 RecGen33 第 29 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut208_expected2" "$TMP/out"

check "变异 209 改动了守卫（is_shadowed 撤销无同名分类器时的成员函数引用签名校验）" \
  mutate "$TMP/mut209" \
  '/^                elif (not type_only and not is_class_literal and is_callable_ref/,/^                elif kind == "file":/s/and is_callable_ref/and False/'
BIN="$TMP/mut209/architecture_guard.sh" guard "$RB33B" --strict; BIN=
grep -vF ":33 " "$TMP/b33b_expected" > "$TMP/mut209_expected"
check "变异 209 被发现：仅成员 fun PickSingle33 时 ::PickSingle33 第 33 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut209_expected" "$TMP/out"

RB33C=$(new_repo b3b33-star-entry-map-variance)
register "$RB33C"
kt "$RB33C" "$DBG" "$DBGP" \
  'fun gStar33() = 0' \
  'fun gStarInv33() = 0' \
  'fun gEntryOk33() = 0' \
  'fun gEntryBad33() = 0' \
  'fun gMapKeyAny33() = 0' \
  'fun gMapKeyNum33() = 0' \
  'fun gMapValOk33() = 0' \
  'fun gMapNumValOk33() = 0'
B33CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB333C.kt"
kt "$RB33C" "$B33CUSE" "$DBGP" \
  'class BaseOut33<out T>' \
  'class BaseInv33<T>' \
  'class Host33C {' \
  '  companion object {' \
  '    val gStar33: BaseOut33<Any?>.() -> Int = { 1 }' \
  '    val gStarInv33: BaseInv33<Any?>.() -> Int = { 1 }' \
  '    val gEntryOk33: Map.Entry<Number, CharSequence>.() -> Int = { 1 }' \
  '    val gEntryBad33: Map.Entry<Int, String>.() -> Int = { 1 }' \
  '    val gMapKeyAny33: Map<Any, Number>.() -> Int = { 1 }' \
  '    val gMapKeyNum33: Map<Number, Number>.() -> Int = { 1 }' \
  '    val gMapValOk33: Map<String, Number>.() -> Int = { 1 }' \
  '    val gMapNumValOk33: Map<Int, Number>.() -> Int = { 1 }' \
  '  }' \
  '  fun BaseOut33<*>.okStarOut() = gStar33()' \
  '  fun BaseInv33<*>.badStarInv() = gStarInv33()' \
  '  fun kotlin.collections.Map.Entry<Int, String>.okEntry() = gEntryOk33()' \
  '  fun Map.Entry<String, String>.badEntry() = gEntryBad33()' \
  '  fun Map<String, Int>.badKeyAny() = gMapKeyAny33()' \
  '  fun Map<Int, Int>.badKeyNum() = gMapKeyNum33()' \
  '  fun Map<String, Int>.okValStr() = gMapValOk33()' \
  '  fun Map<Int, Int>.okValInt() = gMapNumValOk33()' \
  '}'
guard "$RB33C" --strict; W33C=$RC; cp "$TMP/out" "$TMP/w33c_out"
commit "$RB33C" "fixture b3b33-star-entry-map-variance"
R33C=0; ARCHITECTURE_GUARD_ROOT="$RB33C" "$GUARD" --git-ref HEAD --strict >"$TMP/r33c_out" 2>"$TMP/r33c_err" || R33C=$?
cat > "$TMP/b33c_expected" <<EOF
R7 $B33CUSE:16 → $DBGP.gStarInv33
R7 $B33CUSE:18 → $DBGP.gEntryBad33
R7 $B33CUSE:19 → $DBGP.gMapKeyAny33
R7 $B33CUSE:20 → $DBGP.gMapKeyNum33
EOF
check "B3-B33 星投影协变上界、Map.Entry规范化与类型身份及Map键不变/值协变在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W33C" "$R33C" "$TMP/b33c_expected" "$TMP/w33c_out" "$TMP/r33c_out"

check "变异 210a 改动了守卫（_type_args_compatible 对协变星投影直接失败）" \
  mutate "$TMP/mut210a" \
  '/^def _type_args_compatible/,/^def /s/if not _type_compatible(upper_b, r_key, \*\*comp_kw):/if True:/'
BIN="$TMP/mut210a/architecture_guard.sh" guard "$RB33C" --strict; BIN=
{ cat "$TMP/b33c_expected"
  echo "R7 $B33CUSE:15 → $DBGP.gStar33"
} | sort -t: -k2,2n -s > "$TMP/mut210a_expected"
check "变异 210a 被发现：BaseOut33<*>.okStarOut 第 15 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut210a_expected" "$TMP/out"

check "变异 210b 改动了守卫（撤销 Map.Entry 规范化为内置集合接口键）" \
  mutate "$TMP/mut210b" \
  's/if dot_parts in _STDLIB_NESTED_TYPE_MAP:/if False:/'
BIN="$TMP/mut210b/architecture_guard.sh" guard "$RB33C" --strict; BIN=
{ cat "$TMP/b33c_expected"
  echo "R7 $B33CUSE:17 → $DBGP.gEntryOk33"
} | sort -t: -k2,2n -s > "$TMP/mut210b_expected"
check "变异 210b 被发现：Map.Entry<Int, String>.okEntry 第 17 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut210b_expected" "$TMP/out"

check "变异 210d 改动了守卫（_type_compatible 撤销实际 Any 不兼容精确子类型拒绝）" \
  mutate "$TMP/mut210d" \
  '/^def _type_compatible/,/^def /s/if a_kind == "ext" and a_val == ("Any",):/if False:/'
BIN="$TMP/mut210d/architecture_guard.sh" guard "$RB33C" --strict; BIN=
grep -vF ":19 " "$TMP/b33c_expected" > "$TMP/mut210d_expected"
check "变异 210d 被发现：Map<String, Int> 对 Map<Any, Number> 第 19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut210d_expected" "$TMP/out"

check "变异 210e 改动了守卫（_BUILTIN_TYPE_VARIANCES 把 Map 键错误改为 out 协变）" \
  mutate "$TMP/mut210e" \
  '/^_BUILTIN_TYPE_VARIANCES =/,/^}/s/"Map": ("", "out")/"Map": ("out", "out")/'
BIN="$TMP/mut210e/architecture_guard.sh" guard "$RB33C" --strict; BIN=
grep -vE ":(19|20) " "$TMP/b33c_expected" > "$TMP/mut210e_expected"
check "变异 210e 被发现：Map 错改为双协变后第 19/20 行键不兼容全部漏报且第 21/22 行值协变仍通过" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut210e_expected" "$TMP/out"

RB34A=$(new_repo b3b34-computed-iife-cast-localval)
register "$RB34A"
kt "$RB34A" "$DBG" "$DBGP" \
  'fun PickCompByte34(x: Int) = x' \
  'fun PickCompUByte34(x: UInt) = x' \
  'fun PickCompLong34(x: Int) = x' \
  'fun PickIntOvExpr34(x: Long) = x' \
  'fun PickLongOvExpr34(x: Int) = x' \
  'fun PickLamByte34(x: Int) = x' \
  'fun PickLamInt34(x: Long) = x' \
  'fun PickLamLong34(x: Int) = x' \
  'fun PickLamUByte34(x: UInt) = x' \
  'fun PickLamUInt34(x: Int) = x' \
  'fun PickWrapLam34(x: Int) = x' \
  'fun PickAnonFun34(x: Int) = x' \
  'fun PickCastCall34(s: String): Any = s' \
  'fun PickLocalNoFb34(s: String): Any = s' \
  'fun PickLocalShad34(s: String): Any = s' \
  'fun PickNonCall34(s: String): Any = s' \
  'fun PickNonCallUn34(s: String): Any = s'
B34AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB334A.kt"
kt "$RB34A" "$B34AUSE" "$DBGP" \
  'enum class ECompByte34 { PickCompByte34; operator fun invoke(x: Byte) = 0; fun bad() = PickCompByte34(1 + 2); fun ok() = PickCompByte34(1) }' \
  'enum class ECompUByte34 { PickCompUByte34; operator fun invoke(x: UByte) = 0u; fun bad() = PickCompUByte34(1u + 2u); fun ok() = PickCompUByte34(1u) }' \
  'enum class ECompLong34 { PickCompLong34; operator fun invoke(x: Long) = 0L; fun ok() = PickCompLong34(1 + 2) }' \
  'enum class EIntOvExpr34 { PickIntOvExpr34; operator fun invoke(x: Int) = 0; fun ok() = PickIntOvExpr34(2147483647 + 1) }' \
  'enum class ELongOvExpr34 { PickLongOvExpr34; operator fun invoke(x: Long) = 0L; fun ok() = PickLongOvExpr34(9223372036854775807L + 1) }' \
  'enum class ELamByte34 { PickLamByte34; operator fun invoke(x: Byte) = 0; fun bad() = PickLamByte34({ 1 }()) }' \
  'enum class ELamInt34 { PickLamInt34; operator fun invoke(x: Int) = 0; fun ok() = PickLamInt34({ 1 }()) }' \
  'enum class ELamLong34 { PickLamLong34; operator fun invoke(x: Long) = 0L; fun bad() = PickLamLong34({ 1 }()) }' \
  'enum class ELamUByte34 { PickLamUByte34; operator fun invoke(x: UByte) = 0u; fun bad() = PickLamUByte34({ 1u }()) }' \
  'enum class ELamUInt34 { PickLamUInt34; operator fun invoke(x: UInt) = 0u; fun ok() = PickLamUInt34({ 1u }()) }' \
  'enum class EWrapLam34 { PickWrapLam34; operator fun invoke(vararg x: Int) = 0; fun bad() = PickWrapLam34(x = ({ 1 })()); fun ok() = PickWrapLam34(x = ({ intArrayOf(1) })()) }' \
  'enum class EAnonFun34 { PickAnonFun34; operator fun invoke(vararg x: Int) = 0; fun bad() = PickAnonFun34(x = (fun() = 1)()); fun ok() = PickAnonFun34(x = (fun() = intArrayOf(1))()) }' \
  'class HostCastCall34 {' \
  '  class PickCastCall34 private constructor(x: Int) {' \
  '    class Inside {' \
  '      fun consumeCall34(f: (String) -> Any): Any = f("a")' \
  '      fun bad1() = consumeCall34(::PickCastCall34) as String' \
  '      fun bad2() = consumeCall34((::PickCastCall34)) as String' \
  '      val okTopCast: (Int) -> String = (::PickCastCall34) as (Int) -> String' \
  '      fun okParam(consumeCall34: ((Int) -> Any) -> Any) = consumeCall34(::PickCastCall34)' \
  '    }' \
  '  }' \
  '}' \
  'class HostLocal34A {' \
  '  class PickLocalNoFb34 private constructor(x: Int) {' \
  '    class Inside {' \
  '      fun t(): Any {' \
  '        val cNoFb34: ((String) -> Any) -> Any = { it("a") }' \
  '        return cNoFb34(::PickLocalNoFb34)' \
  '      }' \
  '    }' \
  '  }' \
  '}' \
  'class HostLocal34B {' \
  '  class PickLocalShad34 private constructor(x: Int) {' \
  '    class Inside {' \
  '      fun cShad34(f: (Int) -> Any): Any = f(1)' \
  '      fun t(): Any {' \
  '        val cShad34: ((String) -> Any) -> Any = { it("a") }' \
  '        return cShad34(::PickLocalShad34)' \
  '      }' \
  '    }' \
  '  }' \
  '}' \
  'class HostLocal34C {' \
  '  class PickNonCall34 private constructor(x: Int) {' \
  '    class Inside {' \
  '      fun t(): Any {' \
  '        val cNonCall34: Int = 0' \
  '        return cNonCall34(::PickNonCall34)' \
  '      }' \
  '    }' \
  '  }' \
  '}' \
  'class HostLocal34D {' \
  '  class PickNonCallUn34 private constructor(x: Int) {' \
  '    class Inside {' \
  '      fun t(): Any {' \
  '        val cNonCallUn34 = 0' \
  '        return cNonCallUn34(::PickNonCallUn34)' \
  '      }' \
  '    }' \
  '  }' \
  '}' \
  'fun cNonCall34(f: (String) -> Any): Any = f("a")' \
  'fun cNonCallUn34(f: (String) -> Any): Any = f("a")'
guard "$RB34A" --strict; W34A=$RC; cp "$TMP/out" "$TMP/w34a_out"
commit "$RB34A" "fixture b3b34-computed-iife-cast-localval"
R34A=0; ARCHITECTURE_GUARD_ROOT="$RB34A" "$GUARD" --git-ref HEAD --strict >"$TMP/r34a_out" 2>"$TMP/r34a_err" || R34A=$?
cat > "$TMP/b34a_expected" <<EOF
R7 $B34AUSE:2 → $DBGP.PickCompByte34
R7 $B34AUSE:3 → $DBGP.PickCompUByte34
R7 $B34AUSE:7 → $DBGP.PickLamByte34
R7 $B34AUSE:9 → $DBGP.PickLamLong34
R7 $B34AUSE:10 → $DBGP.PickLamUByte34
R7 $B34AUSE:12 → $DBGP.PickWrapLam34
R7 $B34AUSE:13 → $DBGP.PickAnonFun34
R7 $B34AUSE:18 → $DBGP.PickCastCall34
R7 $B34AUSE:19 → $DBGP.PickCastCall34
R7 $B34AUSE:30 → $DBGP.PickLocalNoFb34
R7 $B34AUSE:41 → $DBGP.PickLocalShad34
R7 $B34AUSE:51 → $DBGP.PickNonCall34
R7 $B34AUSE:61 → $DBGP.PickNonCallUn34
EOF
check "B3-B34 整数运算、立即调用、调用外强转截断与局部值/形参查找在双入口精确命中 13 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W34A" "$R34A" "$TMP/b34a_expected" "$TMP/w34a_out" "$TMP/r34a_out"

check "变异 211a 改动了守卫（ComputedSigned/ComputedUnsigned 错误放行窄整数目标）" \
  mutate "$TMP/mut211a" \
  '/^_SCALAR_TARGET_BY_LITERAL =/,/^}/s/"ComputedSigned": frozenset({"Int", "Long",/"ComputedSigned": frozenset({"Int", "Long", "Byte",/;/^_SCALAR_TARGET_BY_LITERAL =/,/^}/s/"ComputedUnsigned": frozenset({"UInt", "ULong",/"ComputedUnsigned": frozenset({"UInt", "ULong", "UByte",/'
BIN="$TMP/mut211a/architecture_guard.sh" guard "$RB34A" --strict; BIN=
grep -vE ":(2|3) " "$TMP/b34a_expected" > "$TMP/mut211a_expected"
check "变异 211a 被发现：1 + 2 与 1u + 2u 窄化漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut211a_expected" "$TMP/out"

check "变异 211b 改动了守卫（二目运算恢复有限边界值检查）" \
  mutate "$TMP/mut211b" \
  '/^    def _eval_const_scalar_kind/,/^    def /s/return (out_k, None)/return (out_k, (lv + rv) if lv is not None and rv is not None and split_op == "+" else None)/'
BIN="$TMP/mut211b/architecture_guard.sh" guard "$RB34A" --strict; BIN=
{ cat "$TMP/b34a_expected"
  echo "R7 $B34AUSE:5 → $DBGP.PickIntOvExpr34"
  echo "R7 $B34AUSE:6 → $DBGP.PickLongOvExpr34"
} | LC_ALL=C sort -t: -k1,1 -k2,2n -s > "$TMP/mut211b_expected"
check "变异 211b 被发现：2147483647 + 1 与 9223372036854775807L + 1 第 5/6 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut211b_expected" "$TMP/out"

check "变异 212a 改动了守卫（_finalize_iife_result 撤销立即调用结果整型定型）" \
  mutate "$TMP/mut212a" \
  '/^    def _finalize_iife_result/,/^    def /s/if res_shape == "scalar_literal"/if False/'
BIN="$TMP/mut212a/architecture_guard.sh" guard "$RB34A" --strict; BIN=
grep -vE ":(7|9|10) " "$TMP/b34a_expected" > "$TMP/mut212a_expected"
check "变异 212a 被发现：{ 1 }() 对 Byte/Long 与 { 1u }() 对 UByte 第 7/9/10 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut212a_expected" "$TMP/out"

check "变异 212b 改动了守卫（_classify_arg_shape 撤销括住 lambda 与匿名函数的立即调用拆解）" \
  mutate "$TMP/mut212b" \
  '/^    def _classify_arg_shape/,/^    def /s/if hi >= lo + 2 and tokens\[hi - 1\]\[0\] == ")":/if False:/'
BIN="$TMP/mut212b/architecture_guard.sh" guard "$RB34A" --strict; BIN=
grep -vE ":(12|13) " "$TMP/b34a_expected" > "$TMP/mut212b_expected"
check "变异 212b 被发现：({ 1 })() 与 (fun() = 1)() 第 12/13 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut212b_expected" "$TMP/out"

check "变异 213 改动了守卫（_cur_expected_fn_context 撤销 grouping_paren_ends 约束退回跨调用括号扫 as）" \
  mutate "$TMP/mut213" \
  '/^    def _cur_expected_fn_context/,/^    def /s/and right in grouping_paren_ends /and True /'
BIN="$TMP/mut213/architecture_guard.sh" guard "$RB34A" --strict; BIN=
grep -vE ":(18|19) " "$TMP/b34a_expected" > "$TMP/mut213_expected"
check "变异 213 被发现：consume(::Pick) as String 第 18/19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut213_expected" "$TMP/out"

check "变异 214a 改动了守卫（_lookup_call_sigs 撤销局部函数值签名 local_value_sigs 读取）" \
  mutate "$TMP/mut214a" \
  '/^    def _lookup_call_sigs/,/^    def /s/if local_v:/if False:/'
BIN="$TMP/mut214a/architecture_guard.sh" guard "$RB34A" --strict; BIN=
grep -vE ":(30|41) " "$TMP/b34a_expected" > "$TMP/mut214a_expected"
check "变异 214a 被发现：局部函数值 cNoFb34 与 cShad34 第 30/41 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut214a_expected" "$TMP/out"

check "变异 214b 改动了守卫（_lookup_call_sigs 撤销 noncallable_names 放行外层回退）" \
  mutate "$TMP/mut214b" \
  '/^    def _lookup_call_sigs/,/^    def /s/if callee_name not in entry\.get("noncallable_names", ()):/if True:/'
BIN="$TMP/mut214b/architecture_guard.sh" guard "$RB34A" --strict; BIN=
grep -vE ":(51|61) " "$TMP/b34a_expected" > "$TMP/mut214b_expected"
check "变异 214b 被发现：不可调用局部值 cNonCall34 与 cNonCallUn34 第 51/61 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut214b_expected" "$TMP/out"

RB34B=$(new_repo b3b34-alias-nested-and-member-val)
register "$RB34B"
kt "$RB34B" "$DBG" "$DBGP" \
  'fun PickNested34(f: () -> String): Any = f()' \
  'fun PickMix34(s: String): String = s' \
  'fun PickMix34(): String = "a"' \
  'fun PickCtorVal34(): String = "a"'
B34BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB334B.kt"
kt "$RB34B" "$B34BUSE" "$DBGP" \
  'typealias Build34<T> = (() -> T) -> Any' \
  'object HNested34 {' \
  '  fun PickNested34(f: () -> Int): Any = f()' \
  '  class Inside {' \
  '    val ok: Build34<Int> = ::PickNested34' \
  '    val bad: Build34<String> = ::PickNested34' \
  '  }' \
  '}' \
  'object HMix34 {' \
  '  val PickMix34: Int = 1' \
  '  fun PickMix34(n: Int): Int = n' \
  '  class Inside {' \
  '    val bad1: (String) -> String = ::PickMix34' \
  '    val bad0: () -> String = ::PickMix34' \
  '    val ok1: (Int) -> Int = ::PickMix34' \
  '    val ok0: () -> Int = ::PickMix34' \
  '  }' \
  '}' \
  'class HostCtorVal34(val PickCtorVal34: Int) {' \
  '  inner class In {' \
  '    val bad0: () -> String = ::PickCtorVal34' \
  '    val ok0: () -> Int = ::PickCtorVal34' \
  '  }' \
  '}'
guard "$RB34B" --strict; W34B=$RC; cp "$TMP/out" "$TMP/w34b_out"
commit "$RB34B" "fixture b3b34-alias-nested-and-member-val"
R34B=0; ARCHITECTURE_GUARD_ROOT="$RB34B" "$GUARD" --git-ref HEAD --strict >"$TMP/r34b_out" 2>"$TMP/r34b_err" || R34B=$?
cat > "$TMP/b34b_expected" <<EOF
R7 $B34BUSE:7 → $DBGP.PickNested34
R7 $B34BUSE:14 → $DBGP.PickMix34
R7 $B34BUSE:15 → $DBGP.PickMix34
R7 $B34BUSE:22 → $DBGP.PickCtorVal34
EOF
check "B3-B34 泛型别名嵌套函数类型实参替换与同名成员函数/属性/构造属性引用在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W34B" "$R34B" "$TMP/b34b_expected" "$TMP/w34b_out" "$TMP/r34b_out"

check "变异 215 改动了守卫（_resolve_parts_key 撤销嵌套 fn 结构体解析与类型环境替换）" \
  mutate "$TMP/mut215" \
  '/^def _resolve_parts_key/,/^def /s/if arrow_idx is not None and 0 < arrow_idx < len(core) - 1:/if False:/'
BIN="$TMP/mut215/architecture_guard.sh" guard "$RB34B" --strict; BIN=
{ cat "$TMP/b34b_expected"
  echo "R7 $B34BUSE:6 → $DBGP.PickNested34"
} | sort -t: -k2,2n -s > "$TMP/mut215_expected"
check "变异 215 被发现：Build34<Int> 第 6 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut215_expected" "$TMP/out"

check "变异 216a 改动了守卫（is_shadowed 存在同名 value_member 时跳过成员函数与值签名核对）" \
  mutate "$TMP/mut216a" \
  '/^                elif (not type_only and not is_class_literal and is_callable_ref/,/^                elif kind == "file":/s/or simple in entry\.get("value_member_names", ())/and simple not in entry.get("value_member_names", ())/'
BIN="$TMP/mut216a/architecture_guard.sh" guard "$RB34B" --strict; BIN=
grep -vE ":(14|15|22) " "$TMP/b34b_expected" > "$TMP/mut216a_expected"
check "变异 216a 被发现：HMix34 与 HostCtorVal34 第 14/15/22 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut216a_expected" "$TMP/out"

check "变异 216b 改动了守卫（_value_member_ref_shadowed 撤销成员属性结果类型核对）" \
  mutate "$TMP/mut216b" \
  '/^                def _value_member_ref_shadowed/,/^                def _member_callable_ref_shadowed/s/val_ret = entry\.get("value_member_types", {})\.get(simple)/val_ret = None/'
BIN="$TMP/mut216b/architecture_guard.sh" guard "$RB34B" --strict; BIN=
grep -vE ":(15|22) " "$TMP/b34b_expected" > "$TMP/mut216b_expected"
check "变异 216b 被发现：零参属性 ::PickMix34 与 ::PickCtorVal34 第 15/22 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut216b_expected" "$TMP/out"

RB34C=$(new_repo b3b34-star-entry-iter-comp)
register "$RB34C"
kt "$RB34C" "$DBG" "$DBGP" \
  'fun gBound34() = 0' \
  'fun gWhere34() = 0' \
  'fun gIn34() = 0' \
  'fun pickEntry34() = 0' \
  'fun pickEntryOk34() = 0' \
  'fun gIter34() = 0' \
  'fun gComp34() = 0'
B34CUSE1="app/src/main/java/com/saschl/cameragps/debug/UseB334C.kt"
kt "$RB34C" "$B34CUSE1" "$DBGP" \
  'import kotlin.collections.Map.Entry' \
  'import kotlin.collections.Map.Entry as Slot34' \
  'class BaseBound34<out T : Number>' \
  'class BaseWhere34<out T> where T : Number' \
  'class BaseIn34<in T>' \
  'class Host34C {' \
  '  companion object {' \
  '    val gBound34: BaseBound34<Number>.() -> Int = { 1 }' \
  '    val gBoundBad34: BaseBound34<Int>.() -> Int = { 1 }' \
  '    val gWhere34: BaseWhere34<Number>.() -> Int = { 1 }' \
  '    val gIn34: BaseIn34<Nothing>.() -> Int = { 1 }' \
  '    val pickEntry34: Map.Entry<Int, String>.() -> Int = { 1 }' \
  '    val pickEntryOk34: Map.Entry<Number, CharSequence>.() -> Int = { 1 }' \
  '    val gIter34: Iterator<Number>.() -> Int = { 1 }' \
  '    val gComp34: Comparable<String>.() -> Int = { 1 }' \
  '  }' \
  '  fun BaseBound34<*>.okBound() = gBound34()' \
  '  fun BaseWhere34<*>.okWhere() = gWhere34()' \
  '  fun BaseIn34<*>.okIn() = gIn34()' \
  '  fun Entry<String, String>.badEntry() = pickEntry34()' \
  '  fun Slot34<String, String>.badAlias() = pickEntry34()' \
  '  fun Slot34<Int, String>.okAlias() = pickEntryOk34()' \
  '  fun ListIterator<Int>.okIter() = gIter34()' \
  '  fun ListIterator<String>.badIter() = gIter34()' \
  '  fun String.okComp() = gComp34()' \
  '}' \
  'class Host34C2 {' \
  '  companion object {' \
  '    val gBound34: BaseBound34<Int>.() -> Int = { 1 }' \
  '    val gWhere34: BaseWhere34<Int>.() -> Int = { 1 }' \
  '    val gIn34: BaseIn34<Int>.() -> Int = { 1 }' \
  '    val gComp34: Comparable<CharSequence>.() -> Int = { 1 }' \
  '  }' \
  '  fun BaseBound34<*>.badBound() = gBound34()' \
  '  fun BaseWhere34<*>.badWhere() = gWhere34()' \
  '  fun BaseIn34<*>.badIn() = gIn34()' \
  '  fun String.badComp() = gComp34()' \
  '}'
B34CUSE2="app/src/main/java/com/saschl/cameragps/debug/UseB334CLocalEntry.kt"
kt "$RB34C" "$B34CUSE2" "$DBGP" \
  'class LocalEntry34Host {' \
  '  class Entry<A, B>' \
  '  companion object { val pickEntry34: Map.Entry<Int, String>.() -> Int = { 1 } }' \
  '  fun Entry<Int, String>.badLocal() = pickEntry34()' \
  '}'
guard "$RB34C" --strict; W34C=$RC; cp "$TMP/out" "$TMP/w34c_out"
commit "$RB34C" "fixture b3b34-star-entry-iter-comp"
R34C=0; ARCHITECTURE_GUARD_ROOT="$RB34C" "$GUARD" --git-ref HEAD --strict >"$TMP/r34c_out" 2>"$TMP/r34c_err" || R34C=$?
cat > "$TMP/b34c_expected" <<EOF
R7 $B34CUSE1:21 → $DBGP.pickEntry34
R7 $B34CUSE1:22 → $DBGP.pickEntry34
R7 $B34CUSE1:25 → $DBGP.gIter34
R7 $B34CUSE1:35 → $DBGP.gBound34
R7 $B34CUSE1:36 → $DBGP.gWhere34
R7 $B34CUSE1:37 → $DBGP.gIn34
R7 $B34CUSE1:38 → $DBGP.gComp34
R7 $B34CUSE2:5 → $DBGP.pickEntry34
EOF
check "B3-B34 星投影声明上界/逆变下界、Map.Entry导入与别名身份及ListIterator/Comparable超类型在双入口精确命中 8 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W34C" "$R34C" "$TMP/b34c_expected" "$TMP/w34c_out" "$TMP/r34c_out"

check "变异 217a 改动了守卫（_type_args_compatible 撤销声明上界读取退回 Any?）" \
  mutate "$TMP/mut217a" \
  '/^def _type_args_compatible/,/^def /s/upper_b = a_bounds\[idx\] if idx < len(a_bounds) else ("ext", ("Any",), True)/upper_b = ("ext", ("Any",), True)/'
BIN="$TMP/mut217a/architecture_guard.sh" guard "$RB34C" --strict; BIN=
{ cat "$TMP/b34c_expected"
  echo "R7 $B34CUSE1:18 → $DBGP.gBound34"
  echo "R7 $B34CUSE1:19 → $DBGP.gWhere34"
} | LC_ALL=C sort -t: -k1,1 -k2,2n -s > "$TMP/mut217a_expected"
check "变异 217a 被发现：BaseBound34<*> 与 BaseWhere34<*> 第 18/19 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut217a_expected" "$TMP/out"

check "变异 217b 改动了守卫（_type_args_compatible 对逆变星投影拒绝 Nothing 下界）" \
  mutate "$TMP/mut217b" \
  '/^def _type_args_compatible/,/^def /{/elif r_proj == "in"/,/else:/s/if not _type_compatible(r_key, ("ext", ("Nothing",), False), \*\*comp_kw):/if True:/}'
BIN="$TMP/mut217b/architecture_guard.sh" guard "$RB34C" --strict; BIN=
{ cat "$TMP/b34c_expected"
  echo "R7 $B34CUSE1:20 → $DBGP.gIn34"
} | LC_ALL=C sort -t: -k1,1 -k2,2n -s > "$TMP/mut217b_expected"
check "变异 217b 被发现：BaseIn34<*> 对 BaseIn34<Nothing> 第 20 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut217b_expected" "$TMP/out"

check "变异 218 改动了守卫（_resolve_parts_key 撤销显式导入及别名展开）" \
  mutate "$TMP/mut218" \
  '/^def _resolve_parts_key/,/^def /s/if imported_aliases and dot_parts\[0\] in imported_aliases:/if False:/'
BIN="$TMP/mut218/architecture_guard.sh" guard "$RB34C" --strict; BIN=
{ cat "$TMP/b34c_expected"
  echo "R7 $B34CUSE1:23 → $DBGP.pickEntryOk34"
} | LC_ALL=C sort -t: -k1,1 -k2,2n -s > "$TMP/mut218_expected"
check "变异 218 被发现：导入别名 Slot34 未展开导致 okAlias 第 23 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut218_expected" "$TMP/out"

check "变异 219a 改动了守卫（_SINGLE_ARG_COLLECTION_SUPERS 移除 ListIterator -> Iterator）" \
  mutate "$TMP/mut219a" \
  '/^_SINGLE_ARG_COLLECTION_SUPERS =/,/^}/s/    "ListIterator": frozenset({"Iterator"}),//'
BIN="$TMP/mut219a/architecture_guard.sh" guard "$RB34C" --strict; BIN=
{ cat "$TMP/b34c_expected"
  echo "R7 $B34CUSE1:24 → $DBGP.gIter34"
} | LC_ALL=C sort -t: -k1,1 -k2,2n -s > "$TMP/mut219a_expected"
check "变异 219a 被发现：ListIterator<Int> 对 Iterator<Number> 第 24 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut219a_expected" "$TMP/out"

check "变异 210c 改动了守卫（撤销 Iterator 在 _NON_FUNCTION_BUILTIN_TYPES 中的已知接口身份）" \
  mutate "$TMP/mut210c" \
  '/^_NON_FUNCTION_BUILTIN_TYPES =/,/^})/s/"Iterator", //'
BIN="$TMP/mut210c/architecture_guard.sh" guard "$RB34C" --strict; BIN=
grep -vF ":25 " "$TMP/b34c_expected" > "$TMP/mut210c_expected"
check "变异 210c 被发现：宿主隐式类误充 Iterator 导致第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut210c_expected" "$TMP/out"

check "变异 219b 改动了守卫（_type_compatible 撤销 Comparable<T> 泛型超类型匹配）" \
  mutate "$TMP/mut219b" \
  '/^def _type_compatible/,/^def /s/if r_base == "Comparable" and r_args/if False and r_base == "Comparable" and r_args/'
BIN="$TMP/mut219b/architecture_guard.sh" guard "$RB34C" --strict; BIN=
{ cat "$TMP/b34c_expected"
  echo "R7 $B34CUSE1:26 → $DBGP.gComp34"
} | LC_ALL=C sort -t: -k1,1 -k2,2n -s > "$TMP/mut219b_expected"
check "变异 219b 被发现：String 对 Comparable<String> 第 26 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut219b_expected" "$TMP/out"

RB35A=$(new_repo b3b35-shift-iife-callable-fallback)
register "$RB35A"
kt "$RB35A" "$DBG" "$DBGP" \
  'fun PickUByte35(x: UInt) = x' \
  'fun PickUInt35(x: ULong) = x' \
  'fun PickULong35(x: UInt) = x' \
  'fun PickByte35(x: Int) = x' \
  'fun PickLong35(x: Int) = x' \
  'fun PickWideU35(x: ULong) = x' \
  'fun PickWideS35(x: Long) = x' \
  'fun PickWideProp35() = "s"' \
  'fun wideU35(): UInt = 1u' \
  'fun wideS35(): Int = 1' \
  'fun PickBlockIife35(x: Int) = x' \
  'fun PickTypedByte35(x: Byte) = x' \
  'fun PickNewlineIife35(x: Int) = x' \
  'fun PickInvokeIife35(x: Int) = x' \
  'fun PickStrFn35(x: Int): Any = x' \
  'fun PickIntFn35(x: String): Any = x' \
  'fun cZeroFb35(f: (Int) -> Int) = 0' \
  'fun cNullFb35(f: (Int) -> Int) = 0' \
  'fun mNoInvFb35(f: (Int) -> Int) = 0' \
  'fun cMemFunFb35(f: (Int) -> Int) = 0' \
  'fun mInv35(f: (Int) -> Int) = 0'
B35AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB335A.kt"
kt "$RB35A" "$B35AUSE" "$DBGP" \
  'class MarkerNoInv35' \
  'class MarkerInv35 {' \
  '  operator fun invoke(f: (String) -> Any) = 0' \
  '}' \
  'fun okIntFn35(x: Int): Int = x' \
  'val topC35: ((Int) -> Any) -> Any = { f -> f(1) }' \
  'fun verifyCall35(block: (((Int) -> Any) -> Any) -> Any): Any = block { it(1) }' \
  'class Host35A(val mNoInvFb35: MarkerNoInv35, val mInv35: MarkerInv35) {' \
  '  companion object {' \
  '    val wideU35 = 4294967296u' \
  '    val wideS35 = 2147483648' \
  '    val compInf35 = { f: (Int) -> Any -> f(1) }' \
  '  }' \
  '  val cMem35: ((Int) -> Any) -> Any = { f -> f(1) }' \
  '  fun PickUByte35(x: UByte) = x' \
  '  fun PickUInt35(x: UInt) = x' \
  '  fun PickULong35(x: ULong) = x' \
  '  fun PickByte35(x: Byte) = x' \
  '  fun PickLong35(x: Long) = x' \
  '  fun PickWideU35(x: UInt) = x' \
  '  fun PickWideS35(x: Int) = x' \
  '  fun PickBlockIife35(x: String) = x' \
  '  fun PickTypedByte35(x: Int) = x' \
  '  fun PickNewlineIife35(x: String) = x' \
  '  fun PickInvokeIife35(x: Byte) = x' \
  '  fun PickStrFn35(x: String): Any = x' \
  '  fun PickIntFn35(x: Int): Any = x' \
  '  fun cMemFunFb35() = 1' \
  '  fun verifyDef35(' \
  '    c: ((Int) -> Any) -> Any,' \
  '    ok: Any = c(::PickIntFn35),' \
  '    bad: Any = c(::PickStrFn35)' \
  '  ) = Pair(ok, bad)' \
  '  fun shifts() {' \
  '    PickUByte35(1u shl 2)' \
  '    PickUInt35(1u shl 2)' \
  '    PickULong35(1u shl 2)' \
  '    PickULong35(1uL shl 2)' \
  '    PickUInt35(1uL shl 2)' \
  '    PickByte35(1 shl 2)' \
  '    PickLong35(1 shl 2)' \
  '  }' \
  '  fun wideIifes() {' \
  '    PickWideU35({ 4294967296u }())' \
  '    PickWideS35({ 2147483648 }())' \
  '    PickWideS35({ -2147483649 }())' \
  '    val okU: () -> ULong = ::wideU35' \
  '    val okS: () -> Long = ::wideS35' \
  '    val badU: () -> UInt = ::wideU35' \
  '    val badS: () -> Int = ::wideS35' \
  '    PickBlockIife35(fun(): Int { return 1 }())' \
  '    PickTypedByte35((fun(): Byte = 1)())' \
  '    PickNewlineIife35(({' \
  '      val a = 1' \
  '      a' \
  '    })())' \
  '    PickInvokeIife35(({ 1 }).invoke())' \
  '  }' \
  '  fun callables() {' \
  '    val cInf = { f: (Int) -> Any -> f(1) }' \
  '    val bad1 = cInf(::PickStrFn35)' \
  '    val ok1 = cInf(::PickIntFn35)' \
  '    val bad2 = compInf35(::PickStrFn35)' \
  '    val bad3 = verifyCall35({ f -> f(::PickStrFn35) })' \
  '    val bad4 = verifyCall35 { it(::PickStrFn35) }' \
  '    val bad5 = cMem35(::PickStrFn35)' \
  '    val bad6 = topC35(::PickStrFn35)' \
  '    val bad7 = (cMem35)((((::PickStrFn35))))' \
  '    val ok8 = mInv35(::PickStrFn35)' \
  '    val cZeroFb35: () -> Int = { 1 }' \
  '    val cNullFb35: (((String) -> Any) -> Any)? = null' \
  '    cZeroFb35(::okIntFn35)' \
  '    cNullFb35(::okIntFn35)' \
  '    mNoInvFb35(::okIntFn35)' \
  '    cMemFunFb35(::okIntFn35)' \
  '  }' \
  '}'
guard "$RB35A" --strict; W35A=$RC; cp "$TMP/out" "$TMP/w35a_out"
commit "$RB35A" "fixture b3b35-shift-iife-callable-fallback"
R35A=0; ARCHITECTURE_GUARD_ROOT="$RB35A" "$GUARD" --git-ref HEAD --strict >"$TMP/r35a_out" 2>"$TMP/r35a_err" || R35A=$?
cat > "$TMP/b35a_expected" <<EOF
R7 $B35AUSE:33 → $DBGP.PickStrFn35
R7 $B35AUSE:36 → $DBGP.PickUByte35
R7 $B35AUSE:40 → $DBGP.PickUInt35
R7 $B35AUSE:41 → $DBGP.PickByte35
R7 $B35AUSE:45 → $DBGP.PickWideU35
R7 $B35AUSE:46 → $DBGP.PickWideS35
R7 $B35AUSE:47 → $DBGP.PickWideS35
R7 $B35AUSE:50 → $DBGP.wideU35
R7 $B35AUSE:51 → $DBGP.wideS35
R7 $B35AUSE:52 → $DBGP.PickBlockIife35
R7 $B35AUSE:53 → $DBGP.PickTypedByte35
R7 $B35AUSE:54 → $DBGP.PickNewlineIife35
R7 $B35AUSE:58 → $DBGP.PickInvokeIife35
R7 $B35AUSE:62 → $DBGP.PickStrFn35
R7 $B35AUSE:64 → $DBGP.PickStrFn35
R7 $B35AUSE:65 → $DBGP.PickStrFn35
R7 $B35AUSE:66 → $DBGP.PickStrFn35
R7 $B35AUSE:67 → $DBGP.PickStrFn35
R7 $B35AUSE:68 → $DBGP.PickStrFn35
R7 $B35AUSE:69 → $DBGP.PickStrFn35
R7 $B35AUSE:73 → $DBGP.cZeroFb35
R7 $B35AUSE:74 → $DBGP.cNullFb35
R7 $B35AUSE:75 → $DBGP.mNoInvFb35
R7 $B35AUSE:76 → $DBGP.cMemFunFb35
EOF
check "B3-B35 移位定型/越界IIFE与伴生宽整数/多形态IIFE/全作用域函数值传播与外层回退在双入口精确命中 24 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W35A" "$R35A" "$TMP/b35a_expected" "$TMP/w35a_out" "$TMP/r35a_out"

check "变异 220a 改动了守卫（移位运算符撤销无符号 ComputedUnsigned 归类）" \
  mutate "$TMP/mut220a" \
  's/if lk == "UIntLiteral":/if False:/'
BIN="$TMP/mut220a/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":36 " "$TMP/b35a_expected" > "$TMP/mut220a_expected"
check "变异 220a 被发现：PickUByte35(1u shl 2) 第 36 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut220a_expected" "$TMP/out"

check "变异 220b 改动了守卫（_default_scalar_type_name 撤销超出 32 位整数字面量自动扩宽）" \
  mutate "$TMP/mut220b" \
  '/^def _default_scalar_type_name/,/^_INT_LITERAL_BOUNDS/s/return "Int" if lo_i <= val <= hi_i else "Long"/return "Int"/; /^def _default_scalar_type_name/,/^_INT_LITERAL_BOUNDS/s/return "UInt" if lo_u <= val <= hi_u else "ULong"/return "UInt"/'
BIN="$TMP/mut220b/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vE ":(45|46|47|50|51) " "$TMP/b35a_expected" > "$TMP/mut220b_base"
{ cat "$TMP/mut220b_base"
  echo "R7 $B35AUSE:48 → $DBGP.wideU35"
  echo "R7 $B35AUSE:49 → $DBGP.wideS35"
} | sort -t: -k2,2n -s > "$TMP/mut220b_expected"
check "变异 220b 被发现：宽整数 IIFE 第 45-47 行漏报且 ::wideU35/::wideS35 第 48-51 行高低位互换" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut220b_expected" "$TMP/out"

check "变异 221a1 改动了守卫（_classify_arg_shape 撤销匿名 fun 块体 IIFE 下探）" \
  mutate "$TMP/mut221a1" \
  's/if hi <= lo or tokens\[hi - 1\]\[0\] != ")":/if True:/'
BIN="$TMP/mut221a1/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":52 " "$TMP/b35a_expected" > "$TMP/mut221a1_expected"
check "变异 221a1 被发现：fun(): Int { return 1 }() 第 52 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221a1_expected" "$TMP/out"

check "变异 221a2 改动了守卫（_scalar_from_type_span 撤销匿名 fun 显式标量返回类型识别）" \
  mutate "$TMP/mut221a2" \
  's/sc = _scalar_from_type_span(ret_span)/sc = None/'
BIN="$TMP/mut221a2/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vE ":(52|53) " "$TMP/b35a_expected" > "$TMP/mut221a2_expected"
check "变异 221a2 被发现：显式返回 fun(): Int/Byte IIFE 第 52/53 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221a2_expected" "$TMP/out"

check "变异 221a3 改动了守卫（_classify_lambda_iife_body 撤销多行局部 val 跟踪）" \
  mutate "$TMP/mut221a3" \
  '/^    def _collect_early_returns/,/^    def _classify_lambda_iife_body/s/locals_map\[v_name\] = v_shape if v_shape is not None else ("other", None)/locals_map[v_name] = ("other", None)/'
BIN="$TMP/mut221a3/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":54 " "$TMP/b35a_expected" > "$TMP/mut221a3_expected"
check "变异 221a3 被发现：多行局部 val IIFE 第 54 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221a3_expected" "$TMP/out"

check "变异 221a4 改动了守卫（_classify_arg_shape 撤销尾随 .invoke() 剥离）" \
  mutate "$TMP/mut221a4" \
  '/^    def _classify_arg_shape/,/^    lit_info/s/tokens\[brace_end + 2\]\[0\] == "\." and name(tokens\[brace_end + 3\]\[0\]) == "invoke"/False/; /^    def _classify_arg_shape/,/^    lit_info/s/tokens\[c_hi - 2\]\[0\] == "\." and name(tokens\[c_hi - 1\]\[0\]) == "invoke"/False/'
BIN="$TMP/mut221a4/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":58 " "$TMP/b35a_expected" > "$TMP/mut221a4_expected"
check "变异 221a4 被发现：({ 1 }).invoke() 第 58 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221a4_expected" "$TMP/out"

check "变异 221b 改动了守卫（_inferred_callable_fn_key 撤销无显式标注 lambda 类型推导）" \
  mutate "$TMP/mut221b" \
  '/^def _inferred_callable_fn_key/,/^def /s/return _ret(("fn", (p_keys, None), False), rec_sp is not None)/return _ret(None)/'
BIN="$TMP/mut221b/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vE ":(62|64) " "$TMP/b35a_expected" > "$TMP/mut221b_expected"
check "变异 221b 被发现：推断局部/伴生 lambda cInf 与 compInf35 第 62/64 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221b_expected" "$TMP/out"

check "变异 221c1 改动了守卫（_unwrap_paren_callee 撤销括住 callee 解包）" \
  mutate "$TMP/mut221c1" \
  '/^    def _unwrap_paren_callee/,/^    def _effective_matched_sigs/s/if inner_l == inner_r and is_identifier(tokens\[inner_l\]\[0\]):/if False:/'
BIN="$TMP/mut221c1/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":69 " "$TMP/b35a_expected" > "$TMP/mut221c1_expected"
check "变异 221c1 被发现：(cMem35)(::PickStrFn35) 第 69 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221c1_expected" "$TMP/out"

check "变异 221c2 改动了守卫（撤销 lambda_value_sigs_at_arrow 形参期望传播）" \
  mutate "$TMP/mut221c2" \
  's/if index in lambda_value_sigs_at_arrow and scope_stack:/if False and index in lambda_value_sigs_at_arrow:/'
BIN="$TMP/mut221c2/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":65 " "$TMP/b35a_expected" > "$TMP/mut221c2_expected"
check "变异 221c2 被发现：lambda 显式参数调用第 65 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221c2_expected" "$TMP/out"

check "变异 221c3 改动了守卫（撤销 lambda 隐式 it 函数类型期望绑定）" \
  mutate "$TMP/mut221c3" \
  's/if not is_transparent_brace and kind == "block" and not opens_when(tokens, index) and lambda_exp is not None:/if False:/'
BIN="$TMP/mut221c3/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":66 " "$TMP/b35a_expected" > "$TMP/mut221c3_expected"
check "变异 221c3 被发现：lambda 隐式 it 调用第 66 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221c3_expected" "$TMP/out"

check "变异 221c4 改动了守卫（expr_param_start 撤销默认实参类型收集）" \
  mutate "$TMP/mut221c4" \
  's/"local_value_sigs": p_vsigs, "noncallable_names": p_noncall/"local_value_sigs": {}, "noncallable_names": set()/'
BIN="$TMP/mut221c4/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":33 " "$TMP/b35a_expected" > "$TMP/mut221c4_expected"
check "变异 221c4 被发现：默认形参内函数值调用第 33 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut221c4_expected" "$TMP/out"

check "变异 222a1 改动了守卫（is_shadowed 撤销 noncallable_names 适用性检查）" \
  mutate "$TMP/mut222a1" \
  '/elif (not type_only and not is_class_literal and call_spec is not None/,/return True/s/or simple in entry\.get("noncallable_names", ())//'
BIN="$TMP/mut222a1/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":74 " "$TMP/b35a_expected" > "$TMP/mut222a1_expected"
check "变异 222a1 被发现：可空函数类型 cNullFb35 第 74 行外层回退漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut222a1_expected" "$TMP/out"

check "变异 222a2 改动了守卫（is_shadowed 撤销 local_value_sigs 适用性检查）" \
  mutate "$TMP/mut222a2" \
  '/elif (not type_only and not is_class_literal and call_spec is not None/,/return True/s/or simple in entry\.get("local_value_sigs", ())//'
BIN="$TMP/mut222a2/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":73 " "$TMP/b35a_expected" > "$TMP/mut222a2_expected"
check "变异 222a2 被发现：零参局部函数值 cZeroFb35 第 73 行外层回退漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut222a2_expected" "$TMP/out"

check "变异 222a3 改动了守卫（is_shadowed 撤销 value_member_names 适用性检查）" \
  mutate "$TMP/mut222a3" \
  '/elif (not type_only and not is_class_literal and call_spec is not None/,/return True/s/or simple in entry\.get("value_member_names", ())//'
BIN="$TMP/mut222a3/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vF ":75 " "$TMP/b35a_expected" > "$TMP/mut222a3_expected"
check "变异 222a3 被发现：无可调用成员属性 mNoInvFb35 第 75 行外层回退漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut222a3_expected" "$TMP/out"

check "变异 222a4 改动了守卫（is_shadowed 撤销 member_fun_specs 适用性检查）" \
  mutate "$TMP/mut222a4" \
  '/elif (not type_only and not is_class_literal and call_spec is not None/,/return True/s/or simple in entry\.get("member_fun_specs", ())//'
BIN="$TMP/mut222a4/architecture_guard.sh" guard "$RB35A" --strict; BIN=
grep -vE ":(36|40|41|45|46|47|52|53|54|58|76) " "$TMP/b35a_expected" > "$TMP/mut222a4_expected"
check "变异 222a4 被发现：零参及成员重载 11 处外层回退漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut222a4_expected" "$TMP/out"

check "变异 222b 改动了守卫（_collect_declared_invoke_sigs 同文件撤销 invoke_arities 阻塞外层 mInv35）" \
  mutate "$TMP/mut222b" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/raw_invs\.extend(decls\.invoke_arities\.get(b_idx, ()))/pass/'
BIN="$TMP/mut222b/architecture_guard.sh" guard "$RB35A" --strict; BIN=
{ cat "$TMP/b35a_expected"
  echo "R7 $B35AUSE:70 → $DBGP.mInv35"
} | sort -t: -k2,2n -s > "$TMP/mut222b_expected"
check "变异 222b 被发现：同文件可调用 MarkerInv35 实例第 70 行被误漏回退并触发 mInv35 误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut222b_expected" "$TMP/out"

RB35MC=$(new_repo b3b35-cross-invoke)
register "$RB35MC"
kt "$RB35MC" "$DBG" "$DBGP" 'fun mInv35C(f: (String) -> Int) = 0'
kt "$RB35MC" "$APP_MAIN/debug/MarkerCross35.kt" "$DBGP" \
  'class MarkerInv35C { operator fun invoke(f: (String) -> Any) = 0 }'
B35MCUSE=$APP_MAIN/debug/UseCross35.kt
kt "$RB35MC" "$B35MCUSE" "$DBGP" \
  'fun pickStr35C(s: String) = 0' \
  'class Host35C(val mInv35C: MarkerInv35C) {' \
  '  fun useCross35() = mInv35C(::pickStr35C)' \
  '}'
guard "$RB35MC" --strict; W35MC=$RC
commit "$RB35MC" "fixture b3b35-cross-invoke"
BIN="$TMP/mut222b/architecture_guard.sh" guard "$RB35MC" --strict; BIN=
check "同文件变异 222b 不影响跨文件 MarkerInv35C（基线 0 命中）" rc_is 0
check "变异 222b_cross 改动了守卫（_collect_declared_invoke_sigs 撤销跨文件 invoke_sigs 读取）" \
  mutate "$TMP/mut222b_cross" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/if cname in project_types\.get("invoke_sigs", ()):/if False:/'
BIN="$TMP/mut222b_cross/architecture_guard.sh" guard "$RB35MC" --strict; BIN=
printf 'R7 %s:4 → %s.mInv35C\n' "$B35MCUSE" "$DBGP" > "$TMP/mut222b_cross_expected"
check "变异 222b_cross 被发现：跨文件 MarkerInv35C 实例第 4 行触发 mInv35C 误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut222b_cross_expected" "$TMP/out"
BIN="$TMP/mut222b_cross/architecture_guard.sh" guard "$RB35A" --strict; BIN=
check "变异 222b_cross 不影响同文件 MarkerInv35（RB35A 结果逐字不变）" \
  bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/b35a_expected" "$TMP/out"

RB35B=$(new_repo b3b35-typealias-fntype-compval-ref)
register "$RB35B"
kt "$RB35B" "$DBG" "$DBGP" \
  'fun PickNestedOk35(f: (Int) -> Int): Any = f(1)' \
  'fun PickNestedBad35(f: () -> Int): Any = f()' \
  'fun PickNestedRetBad35(f: () -> String): Any = 1' \
  'fun PickAliasRec35() = 0' \
  'fun PickNullParamOk35(f: () -> Int): Any = 1' \
  'fun PickNullParamBad35(f: (() -> Int)?): Any = 1' \
  'fun PickRetFnOk35(): Int? = 1' \
  'fun PickRetFnBad35(): () -> Int = { 1 }' \
  'fun PickSuspOk35(f: () -> Int): Any = 1' \
  'fun PickSuspBad35(f: suspend () -> Int): Any = 1' \
  'fun PickPlainOk35(f: suspend () -> Int): Any = 1' \
  'fun PickPlainBad35(f: () -> Int): Any = 1' \
  'fun PickCompVal35() = "s"' \
  'fun PickNullVal35() = "s"'
B35BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB335B.kt"
kt "$RB35B" "$B35BUSE" "$DBGP" \
  'typealias AliasA35<T> = () -> T' \
  'typealias AliasB35<U> = (AliasA35<U>) -> Any' \
  'typealias RecList35<T> = List<T>' \
  'class Host35B {' \
  '  companion object {' \
  '    val PickAliasRec35: RecList35<Number>.() -> Int = { 1 }' \
  '    val PickCompVal35: Int = 1' \
  '    val PickNullVal35 = null' \
  '  }' \
  '  fun PickNestedOk35(f: () -> Int): Any = f()' \
  '  fun PickNestedBad35(f: (Int) -> Int): Any = f(1)' \
  '  fun PickNullParamOk35(f: (() -> Int)?): Any = 1' \
  '  fun PickNullParamBad35(f: () -> Int): Any = 1' \
  '  fun PickRetFnOk35(): () -> Int = { 1 }' \
  '  fun PickRetFnBad35(): Int? = 1' \
  '  fun PickSuspOk35(f: suspend () -> Int): Any = 1' \
  '  fun PickSuspBad35(f: () -> Int): Any = 1' \
  '  fun PickPlainOk35(f: () -> Int): Any = 1' \
  '  fun PickPlainBad35(f: suspend () -> Int): Any = 1' \
  '  val okNestedB: AliasB35<Int> = ::PickNestedOk35' \
  '  val badNestedB: AliasB35<Int> = ::PickNestedBad35' \
  '  fun RecList35<Int>.okRec() = PickAliasRec35()' \
  '  fun RecList35<String>.badRec() = PickAliasRec35()' \
  '  val okNullP: ((() -> Int)?) -> Any = ::PickNullParamOk35' \
  '  val badNullP: ((() -> Int)?) -> Any = ::PickNullParamBad35' \
  '  val okRetFn: () -> (() -> Int) = ::PickRetFnOk35' \
  '  val badRetFn: () -> (() -> Int) = ::PickRetFnBad35' \
  '  val okSusp: (suspend () -> Int) -> Any = ::PickSuspOk35' \
  '  val badSusp: (suspend () -> Int) -> Any = ::PickSuspBad35' \
  '  val okPlain: (() -> Int) -> Any = ::PickPlainOk35' \
  '  val badPlain: (() -> Int) -> Any = ::PickPlainBad35' \
  '  val badCompRef: () -> String = ::PickCompVal35' \
  '  val okCompRef: () -> Int = ::PickCompVal35' \
  '  val badNullRef: () -> String = ::PickNullVal35' \
  '  val okNullRef: () -> String? = ::PickNullVal35' \
  '  fun PickNestedRetBad35(f: () -> Int): Any = 1' \
  '  val badNestedRet: AliasB35<String> = ::PickNestedRetBad35' \
  '}'
guard "$RB35B" --strict; W35B=$RC; cp "$TMP/out" "$TMP/w35b_out"
commit "$RB35B" "fixture b3b35-typealias-fntype-compval-ref"
R35B=0; ARCHITECTURE_GUARD_ROOT="$RB35B" "$GUARD" --git-ref HEAD --strict >"$TMP/r35b_out" 2>"$TMP/r35b_err" || R35B=$?
cat > "$TMP/b35b_expected" <<EOF
R7 $B35BUSE:22 → $DBGP.PickNestedBad35
R7 $B35BUSE:24 → $DBGP.PickAliasRec35
R7 $B35BUSE:26 → $DBGP.PickNullParamBad35
R7 $B35BUSE:28 → $DBGP.PickRetFnBad35
R7 $B35BUSE:30 → $DBGP.PickSuspBad35
R7 $B35BUSE:32 → $DBGP.PickPlainBad35
R7 $B35BUSE:33 → $DBGP.PickCompVal35
R7 $B35BUSE:35 → $DBGP.PickNullVal35
R7 $B35BUSE:38 → $DBGP.PickNestedRetBad35
EOF
check "B3-B35 嵌套泛型别名与接收者/函数类型空性与suspend区分/伴生属性及null引用在双入口精确命中 9 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W35B" "$R35B" "$TMP/b35b_expected" "$TMP/w35b_out" "$TMP/r35b_out"

check "变异 223a 改动了守卫（_resolve_parts_key 撤销泛型接收者别名二次展开）" \
  mutate "$TMP/mut223a" \
  '/^def _resolve_parts_key/,/^def _resolve_type_key/s/if (tokens is not None and alias_defs and resolved in alias_defs/if False and (tokens is not None and alias_defs and resolved in alias_defs/'
BIN="$TMP/mut223a/architecture_guard.sh" guard "$RB35B" --strict; BIN=
grep -vE ":(22|38) " "$TMP/b35b_expected" > "$TMP/mut223a_base"
{ cat "$TMP/mut223a_base"
  echo "R7 $B35BUSE:23 → $DBGP.PickAliasRec35"
} | sort -t: -k2,2n -s > "$TMP/mut223a_expected"
check "变异 223a 被发现：RecList35<Int>.okRec() 第 23 行误报且嵌套泛型别名第 22/38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut223a_expected" "$TMP/out"

check "变异 223b 改动了守卫（_function_type_expectation 撤销别名类型实参替换环境）" \
  mutate "$TMP/mut223b" \
  '/^def _function_type_expectation/,/^def /s/_type_env=new_env or None/_type_env=None/'
BIN="$TMP/mut223b/architecture_guard.sh" guard "$RB35B" --strict; BIN=
grep -vF ":38 " "$TMP/b35b_expected" > "$TMP/mut223b_expected"
check "变异 223b 被发现：AliasB35<String> 返回类型实参未替换导致 第 38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut223b_expected" "$TMP/out"

check "变异 224 改动了守卫（_type_compatible 混同普通与 suspend 函数类型）" \
  mutate "$TMP/mut224" \
  '/^def _type_compatible/,/^def /s/if a_kind != r_kind:/if False:/'
BIN="$TMP/mut224/architecture_guard.sh" guard "$RB35B" --strict; BIN=
grep -vE ":(30|32) " "$TMP/b35b_expected" > "$TMP/mut224_expected"
check "变异 224 被发现：PickSuspBad35 与 PickPlainBad35 第 30/32 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut224_expected" "$TMP/out"

check "变异 225 改动了守卫（_static_value_ref_shadowed 撤销伴生属性类型核对）" \
  mutate "$TMP/mut225" \
  '/^    def _static_value_ref_shadowed/,/^    def /s/st_ret = entry\.get("static_value_types_map", {})\.get(simple)/return True; st_ret = None/'
BIN="$TMP/mut225/architecture_guard.sh" guard "$RB35B" --strict; BIN=
grep -vE ":(33|35) " "$TMP/b35b_expected" > "$TMP/mut225_expected"
check "变异 225 被发现：::PickCompVal35 与 ::PickNullVal35 第 33/35 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut225_expected" "$TMP/out"

RB35C=$(new_repo b3b35-starbound-crossfile-mutiter)
register "$RB35C"
kt "$RB35C" "$DBG" "$DBGP" \
  'fun gDepOk35() = 0' \
  'fun gDepBad35() = 0' \
  'fun gBoundedIn35() = 0' \
  'fun gCrossSlot35() = 0' \
  'fun gCrossStd35() = 0' \
  'fun gCrossCov35() = 0' \
  'fun gMutIter35() = 0' \
  'fun gIter35() = 0' \
  'fun gMutListIter35() = 0'
B35COTHER="app/src/main/java/com/saschl/cameragps/other/Other35.kt"
kt "$RB35C" "$B35COTHER" "com.saschl.cameragps.other" \
  'class Entry<out A, out B>'
B35CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB335C.kt"
kt "$RB35C" "$B35CUSE" "$DBGP" \
  'import com.saschl.cameragps.other.Entry' \
  'import com.saschl.cameragps.other.Entry as Slot35' \
  'class Dep35<A, out B : A>' \
  'class Bounded35<T : Number>' \
  'class Host35C {' \
  '  companion object {' \
  '    val gDepOk35: Dep35<Number, Number>.() -> Int = { 1 }' \
  '    val gDepBad35: Dep35<Number, Int>.() -> Int = { 1 }' \
  '    val gBoundedIn35: Bounded35<out Number>.() -> Int = { 1 }' \
  '    val gCrossSlot35: Entry<Int, String>.() -> Int = { 1 }' \
  '    val gCrossStd35: Map.Entry<Int, String>.() -> Int = { 1 }' \
  '    val gMutIter35: MutableIterator<Number>.() -> Int = { 1 }' \
  '    val gIter35: Iterator<Number>.() -> Int = { 1 }' \
  '    val gMutListIter35: MutableListIterator<Number>.() -> Int = { 1 }' \
  '    val gCrossCov35: Entry<Number, CharSequence>.() -> Int = { 1 }' \
  '  }' \
  '  fun Dep35<Number, *>.okDep() = gDepOk35()' \
  '  fun Dep35<Number, *>.badDep() = gDepBad35()' \
  '  fun Bounded35<in Int>.okBoundedIn() = gBoundedIn35()' \
  '  fun Slot35<Int, String>.okSlot() = gCrossSlot35()' \
  '  fun Slot35<String, String>.badSlot() = gCrossSlot35()' \
  '  fun Slot35<Int, String>.badStd() = gCrossStd35()' \
  '  fun MutableIterator<Int>.okMutIter() = gMutIter35()' \
  '  fun MutableIterator<Int>.okIter() = gIter35()' \
  '  fun MutableListIterator<Int>.okListToMut() = gMutIter35()' \
  '  fun MutableListIterator<Int>.badListToMutList() = gMutListIter35()' \
  '  fun Slot35<Int, String>.okCovSlot() = gCrossCov35()' \
  '}'
guard "$RB35C" --strict; W35C=$RC; cp "$TMP/out" "$TMP/w35c_out"
commit "$RB35C" "fixture b3b35-starbound-crossfile-mutiter"
R35C=0; ARCHITECTURE_GUARD_ROOT="$RB35C" "$GUARD" --git-ref HEAD --strict >"$TMP/r35c_out" 2>"$TMP/r35c_err" || R35C=$?
cat > "$TMP/b35c_expected" <<EOF
R7 $B35CUSE:19 → $DBGP.gDepBad35
R7 $B35CUSE:22 → $DBGP.gCrossSlot35
R7 $B35CUSE:23 → $DBGP.gCrossStd35
R7 $B35CUSE:27 → $DBGP.gMutListIter35
EOF
check "B3-B35 依赖泛型星投影上界/in投影上界/跨文件别名身份与泛型实参及MutableIterator协变体系在双入口精确命中 4 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W35C" "$R35C" "$TMP/b35c_expected" "$TMP/w35c_out" "$TMP/r35c_out"

check "变异 226 改动了守卫（_type_args_compatible 撤销依赖上界 a_subst 实例化）" \
  mutate "$TMP/mut226" \
  '/^def _type_args_compatible/,/^def /s/if a_subst:/if False:/'
BIN="$TMP/mut226/architecture_guard.sh" guard "$RB35C" --strict; BIN=
grep -vF ":19 " "$TMP/b35c_expected" > "$TMP/mut226_expected"
check "变异 226 被发现：Dep35<Number, *> 未实例化 B:A 导致 gDepBad35 第 19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut226_expected" "$TMP/out"

check "变异 227 改动了守卫（scan 撤销跨文件 project_types 注入）" \
  mutate "$TMP/mut227" \
  's/source\.declarations\._project_types = project_types/pass/'
BIN="$TMP/mut227/architecture_guard.sh" guard "$RB35C" --strict; BIN=
{ cat "$TMP/b35c_expected"
  echo "R7 $B35CUSE:21 → $DBGP.gCrossSlot35"
  echo "R7 $B35CUSE:28 → $DBGP.gCrossCov35"
} | sort -t: -k2,2n -s > "$TMP/mut227_expected"
check "变异 227 被发现：跨文件导入别名 Entry<out A, out B> 型变与身份信息丢失导致第 21/28 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut227_expected" "$TMP/out"

check "变异 228 改动了守卫（_BUILTIN_TYPE_VARIANCES 把 MutableIterator 错改为不变，与撤销 MutableListIterator→MutableIterator）" \
  mutate "$TMP/mut228" \
  '/^_BUILTIN_TYPE_VARIANCES =/,/^}/s/"MutableIterator": ("out",)/"MutableIterator": ("",)/'
BIN="$TMP/mut228/architecture_guard.sh" guard "$RB35C" --strict; BIN=
{ cat "$TMP/b35c_expected"
  echo "R7 $B35CUSE:24 → $DBGP.gMutIter35"
  echo "R7 $B35CUSE:26 → $DBGP.gMutIter35"
} | sort -t: -k2,2n -s > "$TMP/mut228_expected"
check "变异 228 被发现：MutableIterator 与 MutableListIterator 传 MutableIterator 第 24/26 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut228_expected" "$TMP/out"

RB36A=$(new_repo b3b36-shift-iife-callable)
register "$RB36A"
kt "$RB36A" "$DBG" "$DBGP" \
  'fun gWideShift36(x: Long) = 1' \
  'fun gUWideShift36(x: ULong) = 1' \
  'fun gShiftVar36(x: UInt) = 1' \
  'fun gIife36(x: Int) = 1' \
  'fun gLong36(x: Long) = 1' \
  'fun gNull36(x: Int?) = 1' \
  'fun gShadow36(x: Int) = 1' \
  'fun pick36(x: Int): Any = x'
B36AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB336A.kt"
kt "$RB36A" "$B36AUSE" "$DBGP" \
  'typealias Count36 = Int' \
  'class Holder36 {' \
  '  fun pick36(x: String): Any = x' \
  '  fun call(f: (Int) -> Any): Any = f(1)' \
  '  fun callStr(f: (String) -> Any): Any = f("a")' \
  '}' \
  'class Runner36(val f: (((Int) -> Any) -> Any) -> Any)' \
  'fun interface SamRunner36 { fun go(f: ((Int) -> Any) -> Any): Any }' \
  'class ShadowHost36 {' \
  '  typealias Int = String' \
  '  fun gShadow36(x: String) = 2' \
  '  fun okShadow() = gShadow36((fun(): kotlin.Int = 1)())' \
  '  fun badShadow() = gShadow36((fun(): Int = "s")())' \
  '}' \
  'class UseB336A(val steps36: Int, val flag36: Boolean, val h36: Holder36) {' \
  '  fun pick36(x: String): Any = x' \
  '  fun pickStr36(x: String): Any = x' \
  '  fun gWideShift36(x: Int) = 2' \
  '  fun gWideShiftOk36(x: Int) = 2' \
  '  fun gUWideShift36(x: UInt) = 2' \
  '  fun gShiftVar36(x: String) = 2' \
  '  fun gIife36(x: String) = 2' \
  '  fun gLong36(x: Int) = 2' \
  '  fun gNull36(x: Int) = 2' \
  '  var mut36 = 1' \
  '  fun t1() = gWideShift36(2147483648 shl 2)' \
  '  fun t2() = gUWideShift36(4294967296u shl 2)' \
  '  fun t3() = gShiftVar36(1u shl steps36)' \
  '  fun ok1() = gWideShiftOk36(1 shl steps36)' \
  '  fun t4(): Int { val v = 1; return gIife36(({ v })()) }' \
  '  fun t5() = gIife36(({ mut36 })())' \
  '  fun t6() = gIife36(({ x: kotlin.Int -> x })(1))' \
  '  fun t7() = gLong36((outer@ { if (flag36) return@outer 2L; 1 })())' \
  '  fun t8() = gNull36((fun(): kotlin.Int? { return 1 })())' \
  '  fun t9() = gIife36((fun(): Count36 { return 1 })())' \
  '  fun t10() = gIife36({ 1 }.invoke())' \
  '  val cFn36: ((kotlin.Int) -> Any) -> Any = { it(1) }' \
  '  val cNullFn36: (((kotlin.Int) -> Any) -> Any)? = { it(1) }' \
  '  val extFn36 = fun String.(f: (kotlin.Int) -> Any) = f(length)' \
  '  val extGen36 = fun List<kotlin.Int>.(f: (kotlin.Int) -> Any) = f(size)' \
  '  val m5Fn36 = { hh: Holder36 -> hh.call(::pick36) }' \
  '  fun t11() = cFn36.invoke(::pick36)' \
  '  fun t12() = cNullFn36?.invoke(::pick36)' \
  '  fun t13() = Runner36 { it(::pick36) }' \
  '  fun t14() = SamRunner36 { it(::pick36) }' \
  '  fun t15() = h36.call(::pick36)' \
  '  fun String.t16() = extFn36(::pick36)' \
  '  fun List<kotlin.Int>.t17() = extGen36(::pick36)' \
  '  fun ok2() = h36.callStr(::pickStr36)' \
  '}'
guard "$RB36A" --strict; W36A=$RC; cp "$TMP/out" "$TMP/w36a_out"
commit "$RB36A" "fixture b3b36-shift-iife-callable"
R36A=0; ARCHITECTURE_GUARD_ROOT="$RB36A" "$GUARD" --git-ref HEAD --strict >"$TMP/r36a_out" 2>"$TMP/r36a_err" || R36A=$?
cat > "$TMP/b36a_expected" <<EOF
R7 $B36AUSE:13 → $DBGP.gShadow36
R7 $B36AUSE:27 → $DBGP.gWideShift36
R7 $B36AUSE:28 → $DBGP.gUWideShift36
R7 $B36AUSE:29 → $DBGP.gShiftVar36
R7 $B36AUSE:31 → $DBGP.gIife36
R7 $B36AUSE:32 → $DBGP.gIife36
R7 $B36AUSE:33 → $DBGP.gIife36
R7 $B36AUSE:34 → $DBGP.gLong36
R7 $B36AUSE:35 → $DBGP.gNull36
R7 $B36AUSE:36 → $DBGP.gIife36
R7 $B36AUSE:37 → $DBGP.gIife36
R7 $B36AUSE:42 → $DBGP.pick36
R7 $B36AUSE:43 → $DBGP.pick36
R7 $B36AUSE:44 → $DBGP.pick36
R7 $B36AUSE:45 → $DBGP.pick36
R7 $B36AUSE:46 → $DBGP.pick36
R7 $B36AUSE:47 → $DBGP.pick36
R7 $B36AUSE:48 → $DBGP.pick36
R7 $B36AUSE:49 → $DBGP.pick36
EOF
check "B3-B36 移位/IIFE控制流与遮蔽内建/实参函数期望在双入口精确命中 19 条且对照全放行" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W36A" "$R36A" "$TMP/b36a_expected" "$TMP/w36a_out" "$TMP/r36a_out"

check "变异 229a 改动了守卫（_eval_const_scalar_kind 撤销 32 位以上移位宽化）" \
  mutate "$TMP/mut229a" \
  '/^        if lk in _NUMERIC_LITERAL_RANKS and rk in _NUMERIC_LITERAL_RANKS:/,/^        if split_op in ("&&", "||"):/s/if lk == "UIntLiteral":/if False:/; s/if lk == "IntLiteral":/if False:/'
BIN="$TMP/mut229a/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vE ":(27|28) " "$TMP/b36a_expected" > "$TMP/mut229a_expected"
check "变异 229a 被发现：2147483648 shl 2 与 4294967296u shl 2 第 27/28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut229a_expected" "$TMP/out"

check "变异 229b 改动了守卫（_lookup_scalar_ident 撤销局部变量移位指数解析）" \
  mutate "$TMP/mut229b" \
  '/def _lookup_scalar_ident/,/def _eval_const_scalar_kind/s/if lookup_var_type_fn is None:/if True:/'
BIN="$TMP/mut229b/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vF ":29 " "$TMP/b36a_expected" > "$TMP/mut229b_expected"
check "变异 229b 被发现：1u shl steps36 第 29 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut229b_expected" "$TMP/out"

check "变异 230a 改动了守卫（_collect_early_returns 撤销标签 return@outer 收集）" \
  mutate "$TMP/mut230a" \
  '/def _collect_early_returns/,/def _classify_lambda_iife_body/s/if tokens\[cur\]\[0\] == "return":/if False:/'
BIN="$TMP/mut230a/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vF ":34 " "$TMP/b36a_expected" > "$TMP/mut230a_expected"
check "变异 230a 被发现：return@outer 2L 第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut230a_expected" "$TMP/out"

check "变异 230b 改动了守卫（_scalar_from_type_span 撤销 resolve_type_fn 别名与限定内建解析）" \
  mutate "$TMP/mut230b" \
  '/def _scalar_from_type_span/,/def _split_if_expr/s/if resolve_type_fn is not None:/if False:/'
BIN="$TMP/mut230b/architecture_guard.sh" guard "$RB36A" --strict; BIN=
{ grep -vE ":(35|36) " "$TMP/b36a_expected"
  echo "R7 $B36AUSE:14 → $DBGP.gShadow36"
} | sort -t: -k2,2n -s > "$TMP/mut230b_expected"
check "变异 230b 被发现：kotlin.Int 与 Count36 与 Int? 在第 14/35/36 行出现误报或漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut230b_expected" "$TMP/out"

check "变异 230c 改动了守卫（_classify_arg_shape 撤销无括号 { 1 }.invoke() 识别）" \
  mutate "$TMP/mut230c" \
  '/def _classify_arg_shape/,/lit_info/s/if brace_end + 2 < hi and tokens\[brace_end\]\[0\] == "\." and name(tokens\[brace_end + 1\]\[0\]) == "invoke"/if False/'
BIN="$TMP/mut230c/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vF ":37 " "$TMP/b36a_expected" > "$TMP/mut230c_expected"
check "变异 230c 被发现：无外层括号 { 1 }.invoke() 第 37 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut230c_expected" "$TMP/out"

check "变异 231a 改动了守卫（_lookup_callee_sigs_at 撤销显式 invoke 与安全 ?.invoke 解包）" \
  mutate "$TMP/mut231a" \
  '/def _lookup_callee_sigs_at/,/def _unwrap_paren_callee/s/if c_name == "invoke":/if False:/'
BIN="$TMP/mut231a/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vE ":(43|44) " "$TMP/b36a_expected" > "$TMP/mut231a_expected"
check "变异 231a 被发现：cFn36.invoke 与 cNullFn36?.invoke 第 43/44 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut231a_expected" "$TMP/out"

check "变异 231b 改动了守卫（_lookup_callee_sigs_at 撤销受信类型成员方法期待）" \
  mutate "$TMP/mut231b" \
  '/def _lookup_callee_sigs_at/,/def _unwrap_paren_callee/s/return _pick_first_tier((fun_sigs, val_sigs, ext_sigs))/return ext_sigs/'
BIN="$TMP/mut231b/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vE ":(42|47) " "$TMP/b36a_expected" > "$TMP/mut231b_expected"
check "变异 231b 被发现：h36.call 与 { hh: Holder36 -> ... } 第 42/47 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut231b_expected" "$TMP/out"

check "变异 231c 改动了守卫（_sig_from_fn_key 丢失推断扩展函数值 receiver_type）" \
  mutate "$TMP/mut231c" \
  's/rec_key = p_keys\[0\] if (has_receiver and argc >= 1) else None/rec_key = None/'
BIN="$TMP/mut231c/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vE ":(48|49) " "$TMP/b36a_expected" > "$TMP/mut231c_expected"
check "变异 231c 被发现：extFn36 与 extGen36 推断接收者lambda 第 48/49 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut231c_expected" "$TMP/out"

check "变异 231d 改动了守卫（撤销 SAM 单抽象方法期待绑定）" \
  mutate "$TMP/mut231d" \
  's/m_sig = sam_abstract_method\.get(owner_b)/m_sig = None/'
BIN="$TMP/mut231d/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vF ":46 " "$TMP/b36a_expected" > "$TMP/mut231d_expected"
check "变异 231d 被发现：SamRunner36 { it(::pick36) } 第 46 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut231d_expected" "$TMP/out"

check "变异 231e 改动了守卫（撤销无外层期望时的显式 lambda 形参类型标注）" \
  mutate "$TMP/mut231e" \
  's/if p_tspan is not None:/if False and p_tspan is not None:/'
BIN="$TMP/mut231e/architecture_guard.sh" guard "$RB36A" --strict; BIN=
grep -vF ":42 " "$TMP/b36a_expected" > "$TMP/mut231e_expected"
check "变异 231e 被发现：无外层期望 { hh: Holder36 -> hh.call(::pick36) } 第 42 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut231e_expected" "$TMP/out"

RB36B=$(new_repo b3b36-invoke-tower-prop)
register "$RB36B"
kt "$RB36B" "$DBG" "$DBGP" \
  'fun privInv36(x: String) = 2' \
  'fun samVal36(x: String) = 2' \
  'fun topShadow36(x: String) = 2' \
  'fun memVal36(x: String) = 2' \
  'fun objVal36(x: String) = 2' \
  'fun compVal36(x: String) = 2' \
  'fun extInv36(x: Int) = 2' \
  'fun boxInv36(x: String) = 2' \
  'fun propNonFn36(): Unit = Unit'
B36BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB336B.kt"
kt "$RB36B" "$B36BUSE" "$DBGP" \
  'class PrivInv36 {' \
  '  private operator fun invoke(x: String) = 1' \
  '  fun okInside() = invoke("x")' \
  '}' \
  'fun interface Sam36 { fun go(x: String): Int }' \
  'object ObjImpl36 { operator fun invoke(x: String) = 1 }' \
  'class CompImpl36 { operator fun invoke(x: String) = 1 }' \
  'class BoxInv36<T> { operator fun invoke(x: T) = 1 }' \
  'class PlainExt36' \
  'operator fun PlainExt36?.invoke(x: String) = 1' \
  'private val topShadow36: (String) -> Int = { it.length }' \
  'class UseB336B {' \
  '  val privInv36: PrivInv36 = PrivInv36()' \
  '  val samVal36: Sam36 = Sam36 { 1 }' \
  '  val memVal36: (String) -> Int = { it.length }' \
  '  val objVal36 = ObjImpl36' \
  '  val extInv36: PlainExt36? = null' \
  '  val boxInv36: BoxInv36<String> = BoxInv36()' \
  '  companion object {' \
  '    val compVal36: CompImpl36 = CompImpl36()' \
  '    val propPick36: () -> Int = { 1 }' \
  '    val propNonFn36: Int = 1' \
  '    val propNullFn36: Nothing? = null' \
  '  }' \
  '  fun b1() = privInv36("x")' \
  '  fun b2() = samVal36("x")' \
  '  fun b3() = topShadow36("x")' \
  '  fun ok1() = memVal36("x")' \
  '  fun ok2() = objVal36("x")' \
  '  fun ok3() = compVal36("x")' \
  '  fun ok4() = extInv36("x")' \
  '  fun okBox() = boxInv36("x")' \
  '  val b4: () -> Unit = ::propNonFn36' \
  '  val ok5: () -> (() -> Int) = ::propPick36' \
  '  val ok6: () -> Int? = ::propNullFn36' \
  '}'
guard "$RB36B" --strict; W36B=$RC; cp "$TMP/out" "$TMP/w36b_out"
commit "$RB36B" "fixture b3b36-invoke-tower-prop"
R36B=0; ARCHITECTURE_GUARD_ROOT="$RB36B" "$GUARD" --git-ref HEAD --strict >"$TMP/r36b_out" 2>"$TMP/r36b_err" || R36B=$?
cat > "$TMP/b36b_expected" <<EOF
R7 $B36BUSE:26 → $DBGP.privInv36
R7 $B36BUSE:27 → $DBGP.samVal36
R7 $B36BUSE:28 → $DBGP.topShadow36
R7 $B36BUSE:34 → $DBGP.propNonFn36
EOF
check "B3-B36 invoke可见性/SAM不可调/扩展与伴生invoke/作用域塔/::属性规则精确命中 4 条且对照全放行" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W36B" "$R36B" "$TMP/b36b_expected" "$TMP/w36b_out" "$TMP/r36b_out"

check "变异 232a 改动了守卫（_collect_declared_invoke_sigs 放开跨类 private invoke 可见性）" \
  mutate "$TMP/mut232a" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/if b_idx in all_braces:/if True:/'
BIN="$TMP/mut232a/architecture_guard.sh" guard "$RB36B" --strict; BIN=
grep -vF ":26 " "$TMP/b36b_expected" > "$TMP/mut232a_expected"
check "变异 232a 被发现：跨类不可见 private operator fun invoke 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut232a_expected" "$TMP/out"

check "变异 232b 改动了守卫（_active_ext_invoke_sigs 撤销可空扩展 invoke 查找）" \
  mutate "$TMP/mut232b" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/if rec_t is not None and _type_compatible(t_key, rec_t, \*\*match_kw):/if False:/'
BIN="$TMP/mut232b/architecture_guard.sh" guard "$RB36B" --strict; BIN=
{ cat "$TMP/b36b_expected"
  echo "R7 $B36BUSE:32 → $DBGP.extInv36"
} | sort -t: -k2,2n -s > "$TMP/mut232b_expected"
check "变异 232b 被发现：可空接收者扩展 operator fun PlainExt36?.invoke 第 32 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut232b_expected" "$TMP/out"

check "变异 232c 改动了守卫（is_shadowed 撤销同包顶层函数胜出顶层 val）" \
  mutate "$TMP/mut232c" \
  's/if dbg_same_funs and _matches_arity(call_spec, dbg_same_funs, active_receivers, \*\*match_kw):/if False:/'
BIN="$TMP/mut232c/architecture_guard.sh" guard "$RB36B" --strict; BIN=
grep -vF ":28 " "$TMP/b36b_expected" > "$TMP/mut232c_expected"
check "变异 232c 被发现：同包顶层 fun topShadow36 胜出 file private val 第 28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut232c_expected" "$TMP/out"

check "变异 232d 改动了守卫（_static_value_shadows_call 撤销伴生自定义 invoke 类型属性调用）" \
  mutate "$TMP/mut232d" \
  '/def _static_value_shadows_call/,/def _member_value_shadows_call/s/return _sigs_shadow_with_tower(simple, st_sigs, call_spec, active_receivers)/return False/'
BIN="$TMP/mut232d/architecture_guard.sh" guard "$RB36B" --strict; BIN=
{ cat "$TMP/b36b_expected"
  echo "R7 $B36BUSE:31 → $DBGP.compVal36"
} | sort -t: -k2,2n -s > "$TMP/mut232d_expected"
check "变异 232d 被发现：companion val compVal36: CompImpl36 调用第 31 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut232d_expected" "$TMP/out"

check "变异 234 改动了守卫（_static_value_ref_shadowed 撤销 ::属性不适应 () -> Unit 约束）" \
  mutate "$TMP/mut234" \
  's/property_reference=True/property_reference=False/'
BIN="$TMP/mut234/architecture_guard.sh" guard "$RB36B" --strict; BIN=
grep -vF ":34 " "$TMP/b36b_expected" > "$TMP/mut234_expected"
check "变异 234 被发现：::propNonFn36 不能适配 () -> Unit 第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut234_expected" "$TMP/out"

RB36C=$(new_repo b3b36-crossfile-ext-bounds)
register "$RB36C"
kt "$RB36C" "$DBG" "$DBGP" \
  'fun gGenSlot36() = 2' \
  'fun gNonGen36() = 2' \
  'fun gInBound36() = 2' \
  'fun gUnbBox36() = 2' \
  'fun gIter36() = 2' \
  'fun gExtIo36() = 2' \
  'fun gExtFis36() = 2' \
  'fun gExtCoro36() = 2' \
  'fun ch36(x: String) = 2'
B36CTYPES="app/src/main/java/com/saschl/cameragps/other/TypesB336C.kt"
kt "$RB36C" "$B36CTYPES" "com.saschl.cameragps.other" \
  'typealias GenSlot36<T> = List<T>' \
  'typealias NonGenSlot36 = List<Int>' \
  'open class BaseParent36 { operator fun invoke(x: String) = 1 }' \
  'class BoxIn36<T : CharSequence>' \
  'class UnboundedBox36<T>' \
  'abstract class MyListIter36 : MutableListIterator<Int>'
B36CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB336C.kt"
kt "$RB36C" "$B36CUSE" "$DBGP" \
  'import com.saschl.cameragps.other.GenSlot36' \
  'import com.saschl.cameragps.other.NonGenSlot36' \
  'import com.saschl.cameragps.other.BaseParent36' \
  'import com.saschl.cameragps.other.BoxIn36' \
  'import com.saschl.cameragps.other.UnboundedBox36' \
  'import com.saschl.cameragps.other.MyListIter36' \
  'class ChildLocal36 : BaseParent36()' \
  'class UseB336C {' \
  '  companion object {' \
  '    val gGenSlot36: GenSlot36<Int>.() -> Int = { 1 }' \
  '    val gNonGen36: List<Int>.() -> Int = { 1 }' \
  '    val gInBound36: BoxIn36<out CharSequence>.() -> Int = { 1 }' \
  '    val gUnbBox36: UnboundedBox36<out Number>.() -> Int = { 1 }' \
  '    val gIter36: Iterator<Int>.() -> Int = { 1 }' \
  '    val gExtIo36: java.io.InputStream.() -> Int = { 1 }' \
  '    val gExtFis36: java.io.FileInputStream.() -> Int = { 1 }' \
  '    val gExtCoro36: kotlin.coroutines.CoroutineContext.Element.() -> Int = { 1 }' \
  '  }' \
  '  val ch36: ChildLocal36 = ChildLocal36()' \
  '  fun GenSlot36<Int>.okGen() = gGenSlot36()' \
  '  fun GenSlot36<String>.badGen() = gGenSlot36()' \
  '  fun NonGenSlot36.okNonGen() = gNonGen36()' \
  '  fun BoxIn36<in String>.okInBound() = gInBound36()' \
  '  fun UnboundedBox36<in Int>.badInProj() = gUnbBox36()' \
  '  fun MutableListIterator<Int>.okIter() = gIter36()' \
  '  fun MyListIter36.okDeclIter() = gIter36()' \
  '  fun okCh() = ch36("x")' \
  '  fun java.io.FileInputStream.okFis() = gExtIo36()' \
  '  fun java.io.InputStream.badIs() = gExtFis36()' \
  '  fun java.io.File.badFile() = gExtIo36()' \
  '  fun kotlin.coroutines.AbstractCoroutineContextElement.okCoro() = gExtCoro36()' \
  '}'
guard "$RB36C" --strict; W36C=$RC; cp "$TMP/out" "$TMP/w36c_out"
commit "$RB36C" "fixture b3b36-crossfile-ext-bounds"
R36C=0; ARCHITECTURE_GUARD_ROOT="$RB36C" "$GUARD" --git-ref HEAD --strict >"$TMP/r36c_out" 2>"$TMP/r36c_err" || R36C=$?
cat > "$TMP/b36c_expected" <<EOF
R7 $B36CUSE:22 → $DBGP.gGenSlot36
R7 $B36CUSE:25 → $DBGP.gUnbBox36
R7 $B36CUSE:30 → $DBGP.gExtFis36
R7 $B36CUSE:31 → $DBGP.gExtIo36
EOF
check "B3-B36 跨文件别名与继承/外部超类型表/in投影上界/MutableListIterator体系精确命中 4 条且对照全放行" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W36C" "$R36C" "$TMP/b36c_expected" "$TMP/w36c_out" "$TMP/r36c_out"

check "变异 233a 改动了守卫（_type_args_compatible 把 in 投影错混同为普通具体实参）" \
  mutate "$TMP/mut233a" \
  '/^def _type_args_compatible/,/^def /s/if a_proj in ("\*", "in"):/if a_proj == "*":/'
BIN="$TMP/mut233a/architecture_guard.sh" guard "$RB36C" --strict; BIN=
grep -vF ":25 " "$TMP/b36c_expected" > "$TMP/mut233a_expected"
check "变异 233a 被发现：UnboundedBox36<in Int> 未按上界核对导致第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut233a_expected" "$TMP/out"

check "变异 233b 改动了守卫（_BUILTIN_SUPERTYPES 撤销 MutableListIterator->Iterator 边）" \
  mutate "$TMP/mut233b" \
  '/^_BUILTIN_SUPERTYPES = {/,/^}/s/"MutableListIterator": frozenset({"ListIterator", "MutableIterator", "Iterator", "Any"})/"MutableListIterator": frozenset({"ListIterator", "MutableIterator", "Any"})/'
BIN="$TMP/mut233b/architecture_guard.sh" guard "$RB36C" --strict; BIN=
{ cat "$TMP/b36c_expected"
  echo "R7 $B36CUSE:27 → $DBGP.gIter36"
} | sort -t: -k2,2n -s > "$TMP/mut233b_expected"
check "变异 233b 被发现：MyListIter36 传 Iterator 第 27 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut233b_expected" "$TMP/out"

check "变异 233c 改动了守卫（_SINGLE_ARG_COLLECTION_SUPERS 撤销 MutableListIterator->Iterator 边）" \
  mutate "$TMP/mut233c" \
  '/^_SINGLE_ARG_COLLECTION_SUPERS = {/,/^}/s/"MutableListIterator": frozenset({"ListIterator", "MutableIterator", "Iterator"})/"MutableListIterator": frozenset({"ListIterator", "MutableIterator"})/'
BIN="$TMP/mut233c/architecture_guard.sh" guard "$RB36C" --strict; BIN=
{ cat "$TMP/b36c_expected"
  echo "R7 $B36CUSE:26 → $DBGP.gIter36"
  echo "R7 $B36CUSE:27 → $DBGP.gIter36"
} | sort -t: -k2,2n -s > "$TMP/mut233c_expected"
check "变异 233c 被发现：MutableListIterator 与 MyListIter36 传 Iterator 第 26/27 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut233c_expected" "$TMP/out"

check "变异 233d 改动了守卫（_resolve_parts_key 撤销跨文件 alias_defs 别名展开）" \
  mutate "$TMP/mut233d" \
  's/if (fqn in proj_alias_defs and fqn not in _visited_aliases):/if False:/'
BIN="$TMP/mut233d/architecture_guard.sh" guard "$RB36C" --strict; BIN=
{ cat "$TMP/b36c_expected"
  echo "R7 $B36CUSE:23 → $DBGP.gNonGen36"
} | sort -t: -k2,2n -s > "$TMP/mut233d_expected"
check "变异 233d 被发现：跨文件非泛型 NonGenSlot36 第 23 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut233d_expected" "$TMP/out"

check "变异 233e 改动了守卫（_build_project_types 撤销首轮后 _re_resolve 二次重解析）" \
  mutate "$TMP/mut233e" \
  's/source\.declarations\._re_resolve(base_pt)/pass/'
BIN="$TMP/mut233e/architecture_guard.sh" guard "$RB36C" --strict; BIN=
{ cat "$TMP/b36c_expected"
  echo "R7 $B36CUSE:21 → $DBGP.gGenSlot36"
} | sort -t: -k2,2n -s > "$TMP/mut233e_expected"
check "变异 233e 被发现：跨文件导入泛型别名 GenSlot36<Int> 二次重解析失败导致第 21 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut233e_expected" "$TMP/out"

check "变异 233f 改动了守卫（_type_compatible 放开未识别外部限定类型兼容性）" \
  mutate "$TMP/mut233f" \
  's/ext_sub = _external_is_subtype(a_base, r_base)/ext_sub = True/'
BIN="$TMP/mut233f/architecture_guard.sh" guard "$RB36C" --strict; BIN=
grep -vE ":(30|31) " "$TMP/b36c_expected" > "$TMP/mut233f_expected"
check "变异 233f 被发现：java.io.InputStream 与 java.io.File 第 30/31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut233f_expected" "$TMP/out"

RB37A=$(new_repo b3b37-dot-vararg-lub-ctor)
register "$RB37A"
kt "$RB37A" "$DBG" "$DBGP" \
  'fun locBox37(x: String) = 2' \
  'fun pick37(x: Int): Any = x' \
  'fun pickVar37(vararg x: Int) = 2' \
  'fun pickVarInt37(vararg x: String) = 2' \
  'fun pickByte37(x: Int) = 2' \
  'fun pickNum37(x: Any) = 2' \
  'fun pickIntOnly37(x: Any) = 2' \
  'fun pickDecl37(x: Any) = 2'
B37AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB337A.kt"
kt "$RB37A" "$B37AUSE" "$DBGP" \
  'class Box37 { operator fun invoke(value: Int) = 1 }' \
  'class Holder37<T>(val v: T) {' \
  '  companion object {' \
  '    val callComp: ((Int) -> Any) -> Any = { it(1) }' \
  '    fun runComp(f: (Int) -> Any) = f(1)' \
  '  }' \
  '  val call: ((Int) -> Any) -> Any = { it(1) }' \
  '  fun callT(f: (T) -> Any) = f(v)' \
  '}' \
  'open class LubParent37' \
  'class LubLeft37 : LubParent37()' \
  'class LubRight37 : LubParent37()' \
  'class UseB337A(val flag: Boolean, val iVal: Int, val dVal: Double, val leftVal: LubLeft37, val rightVal: LubRight37) {' \
  '  fun pick37(x: String): Any = x' \
  '  fun pickVar37(vararg x: String) = 1' \
  '  fun pickVarInt37(vararg x: Int) = 1' \
  '  fun pickByte37(x: Byte) = 1' \
  '  fun pickNum37(x: Number) = 1' \
  '  fun pickIntOnly37(x: Int) = 1' \
  '  fun pickDecl37(x: LubParent37) = 1' \
  '  val extF37 = fun String.(fn: (Int) -> Any) = fn(length)' \
  '  val extAnn37: String.((Int) -> Any) -> Any = { it(length) }' \
  '  fun a1(): Any { val locBox37 = Box37(); return locBox37("x") }' \
  '  fun a2(h: Holder37<String>) = h.call(::pick37)' \
  '  fun a3() = Holder37(1).callT(::pick37)' \
  '  fun okGen(h: Holder37<String>) = h.callT(::pick37)' \
  '  fun a4() = Holder37.callComp(::pick37)' \
  '  fun a5() = Holder37.runComp(::pick37)' \
  '  fun a6() = "abc".extF37(::pick37)' \
  '  fun a7(s: String) = s.extAnn37(::pick37)' \
  '  fun a8(vIntArr: IntArray) = pickVar37(x = vIntArr)' \
  '  fun a9(vIntArr: IntArray) = pickVar37(*vIntArr)' \
  '  fun a10() = pickVar37(x = *(fun(): IntArray = intArrayOf(1))())' \
  '  fun okSp1() = pickVar37(*(fun(): Array<String> = arrayOf("a"))())' \
  '  fun okSp2() = pickVarInt37(*(fun(): IntArray = intArrayOf(1))())' \
  '  fun a11() = pickByte37(({ var lx = 1; lx })())' \
  '  fun okNum() = pickNum37((body@ { if (flag) return@body iVal; dVal })())' \
  '  fun a12() = pickIntOnly37((body@ { if (flag) return@body iVal; dVal })())' \
  '  fun okDecl() = pickDecl37(({ if (flag) leftVal else rightVal })())' \
  '}'
guard "$RB37A" --strict; W37A=$RC; cp "$TMP/out" "$TMP/w37a_out"
commit "$RB37A" "fixture b3b37-dot-vararg-lub-ctor"
R37A=0; ARCHITECTURE_GUARD_ROOT="$RB37A" "$GUARD" --git-ref HEAD --strict >"$TMP/r37a_out" 2>"$TMP/r37a_err" || R37A=$?
cat > "$TMP/b37a_expected" <<EOF
R7 $B37AUSE:24 → $DBGP.locBox37
R7 $B37AUSE:25 → $DBGP.pick37
R7 $B37AUSE:26 → $DBGP.pick37
R7 $B37AUSE:28 → $DBGP.pick37
R7 $B37AUSE:29 → $DBGP.pick37
R7 $B37AUSE:30 → $DBGP.pick37
R7 $B37AUSE:31 → $DBGP.pick37
R7 $B37AUSE:32 → $DBGP.pickVar37
R7 $B37AUSE:33 → $DBGP.pickVar37
R7 $B37AUSE:34 → $DBGP.pickVar37
R7 $B37AUSE:37 → $DBGP.pickByte37
R7 $B37AUSE:39 → $DBGP.pickIntOnly37
EOF
check "B3-B37 局部构造/点调用期望/vararg数组与展开/IIFE公共类型与局部var在双入口精确命中 12 条且对照全放行" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W37A" "$R37A" "$TMP/b37a_expected" "$TMP/w37a_out" "$TMP/r37a_out"

check "变异 235a 改动了守卫（_lookup_declared_member_sigs 本文件成员调用撤销 _subst_sig 泛型替换）" \
  mutate "$TMP/mut235a" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/{/if b_idx is not None:/,/elif project_types:/s/sub_ms = _subst_sig_with_map(ms, subst) if subst else ms/sub_ms = ms/;}'
BIN="$TMP/mut235a/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vF ":26 " "$TMP/b37a_expected" > "$TMP/mut235a_expected"
check "变异 235a 被发现：Holder37(1).callT(::pick37) 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut235a_expected" "$TMP/out"

check "变异 235b 改动了守卫（_collect_early_returns 撤销 IIFE 局部 var 跟踪）" \
  mutate "$TMP/mut235b" \
  '/def _collect_early_returns/,/def _classify_lambda_iife_body/s/if tokens\[cur\]\[0\] in ("val", "var"):/if tokens[cur][0] == "val":/'
BIN="$TMP/mut235b/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vF ":37 " "$TMP/b37a_expected" > "$TMP/mut235b_expected"
check "变异 235b 被发现：IIFE 局部 var lx 第 37 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut235b_expected" "$TMP/out"

check "变异 236a 改动了守卫（_classify_value_binding 撤销构造器推断）" \
  mutate "$TMP/mut236a" \
  '/def _classify_value_binding/,/def _cur_expected_fn_context/s/if ctor_k is not None:/if False:/'
BIN="$TMP/mut236a/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vF ":24 " "$TMP/b37a_expected" > "$TMP/mut236a_expected"
check "变异 236a 被发现：局部 val locBox37 = Box37() 第 24 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut236a_expected" "$TMP/out"

check "变异 238a 改动了守卫（_lookup_callee_sigs_at 撤销伴生限定名接收者）" \
  mutate "$TMP/mut238a" \
  's/if qual_canon is not None:/if False:/'
BIN="$TMP/mut238a/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vE ":(28|29) " "$TMP/b37a_expected" > "$TMP/mut238a_expected"
check "变异 238a 被发现：Holder37.callComp 与 Holder37.runComp 第 28/29 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut238a_expected" "$TMP/out"

check "变异 238b 改动了守卫（_lookup_callee_sigs_at 撤销显式点调用扩展函数值接收者匹配）" \
  mutate "$TMP/mut238b" \
  's/scope_ext_cands = _lookup_call_sigs(c_name, call_spec=None, active_receivers=\[eff_key\])/scope_ext_cands = ()/'
BIN="$TMP/mut238b/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vE ":(30|31) " "$TMP/b37a_expected" > "$TMP/mut238b_expected"
check "变异 238b 被发现：\"abc\".extF37 与 s.extAnn37 第 30/31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut238b_expected" "$TMP/out"

check "变异 238c 改动了守卫（_lookup_declared_member_sigs 撤销成员函数值属性查找）" \
  mutate "$TMP/mut238c" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/s/vm_t = decls\.value_member_types\.get(b_idx, {})\.get(member_name)/vm_t = None/'
BIN="$TMP/mut238c/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vF ":25 " "$TMP/b37a_expected" > "$TMP/mut238c_expected"
check "变异 238c 被发现：h.call(::pick37) 第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut238c_expected" "$TMP/out"

check "变异 239a 改动了守卫（_matches_sig 撤销位置 * 展开按数组元素核对）" \
  mutate "$TMP/mut239a" \
  '/def _matches_sig/,/def _ctor_matches_expected/s/if params\[next_pos\]\[2\] and is_spread:/if False:/'
BIN="$TMP/mut239a/architecture_guard.sh" guard "$RB37A" --strict; BIN=
{ cat "$TMP/b37a_expected"
  echo "R7 $B37AUSE:35 → $DBGP.pickVar37"
  echo "R7 $B37AUSE:36 → $DBGP.pickVarInt37"
} | sort -t: -k2,2n -s > "$TMP/mut239a_expected"
check "变异 239a 被发现：合法数组展开第 35/36 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut239a_expected" "$TMP/out"

check "变异 239b 改动了守卫（_classify_arg_shape 撤销变量实参类型键查询）" \
  mutate "$TMP/mut239b" \
  '/def _classify_arg_shape/,/def _arg_spec/s/if lookup_var_type_fn is not None:/if False:/'
BIN="$TMP/mut239b/architecture_guard.sh" guard "$RB37A" --strict; BIN=
grep -vE ":(32|33) " "$TMP/b37a_expected" > "$TMP/mut239b_expected"
check "变异 239b 被发现：vIntArr 变量具名/展开传入 vararg 第 32/33 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut239b_expected" "$TMP/out"

check "变异 240a 改动了守卫（_BUILTIN_SUPERTYPES 撤销 Double->Number 公共超类型）" \
  mutate "$TMP/mut240a" \
  '/^_BUILTIN_SUPERTYPES = {/,/^}/s/"Double": frozenset({"Number",/"Double": frozenset({/'
BIN="$TMP/mut240a/architecture_guard.sh" guard "$RB37A" --strict; BIN=
{ cat "$TMP/b37a_expected"
  echo "R7 $B37AUSE:38 → $DBGP.pickNum37"
} | sort -t: -k2,2n -s > "$TMP/mut240a_expected"
check "变异 240a 被发现：Int 与 Double 公共类型 Number 第 38 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut240a_expected" "$TMP/out"

check "变异 240b 改动了守卫（_lub_shapes 撤销声明类型公共祖先查找）" \
  mutate "$TMP/mut240b" \
  's/if common_super_fn is not None and len(non_nothing) > 1:/if False:/'
BIN="$TMP/mut240b/architecture_guard.sh" guard "$RB37A" --strict; BIN=
{ cat "$TMP/b37a_expected"
  echo "R7 $B37AUSE:38 → $DBGP.pickNum37"
  echo "R7 $B37AUSE:40 → $DBGP.pickDecl37"
} | sort -t: -k2,2n -s > "$TMP/mut240b_expected"
check "变异 240b 被发现：Int 与 Double 及 LubParent37 公共超类型第 38/40 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut240b_expected" "$TMP/out"

RB37B=$(new_repo b3b37-ext-prot-ctor-bound)
register "$RB37B"
kt "$RB37B" "$DBG" "$DBGP" \
  'fun topTower37(s: String) = 2' \
  'fun memWin37(s: String) = 2' \
  'fun unrel37(s: String) = 2' \
  'fun noImp37(s: String) = 2' \
  'fun yesImp37(s: String) = 2' \
  'fun pOk37(s: String) = 2' \
  'fun pBad37(s: String) = 2' \
  'fun memCtor37(s: String) = 2' \
  'fun compCtor37(s: String) = 2' \
  'fun genCtorBad37(s: String) = 2' \
  'fun genCtorOk37(s: String) = 2' \
  'fun bNum37(s: String) = 2' \
  'fun bCs37(s: String) = 2'
B37BDBGSTAR="app/src/debug/java/com/saschl/cameragps/dbgstar/DebugStar37.kt"
kt "$RB37B" "$B37BDBGSTAR" "com.saschl.cameragps.dbgstar" \
  'fun starNoImp37(s: String) = 2'
B37BOTHER="app/src/main/java/com/saschl/cameragps/other/OtherExt37.kt"
kt "$RB37B" "$B37BOTHER" "com.saschl.cameragps.other" \
  'class ExtC37' \
  'operator fun ExtC37.invoke(s: String) = 1'
B37BIMP="app/src/main/java/com/saschl/cameragps/imp/ImpExt37.kt"
kt "$RB37B" "$B37BIMP" "com.saschl.cameragps.imp" \
  'class ImpC37' \
  'operator fun ImpC37.invoke(s: String) = 1'
B37BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB337B.kt"
kt "$RB37B" "$B37BUSE" "$DBGP" \
  'import com.saschl.cameragps.dbgstar.*' \
  'import com.saschl.cameragps.imp.ImpC37' \
  'import com.saschl.cameragps.imp.invoke' \
  'import com.saschl.cameragps.other.ExtC37' \
  'class LocalExtC37' \
  'operator fun LocalExtC37.invoke(s: String) = 1' \
  'class UnrelC37' \
  'class UnrelOther37 { operator fun UnrelC37.invoke(s: String) = 1 }' \
  'class MemC37 { operator fun invoke(s: String) = 1 }' \
  'operator fun MemC37.invoke(i: Int) = 2' \
  'open class ProtParent37 { protected operator fun invoke(s: String) = 1 }' \
  'class ProtChild37 : ProtParent37() {' \
  '  val pOk37: ProtChild37 = this' \
  '  fun ok() = pOk37("x")' \
  '}' \
  'class CtorBox37 { operator fun invoke(v: Int) = 1 }' \
  'class CtorOkBox37 { operator fun invoke(v: String) = 1 }' \
  'class GenCtorBox37<T>(val v: T) { operator fun invoke(x: T) = 1 }' \
  'class BoundNumInv37 { operator fun <T : Number> invoke(v: T) = 1 }' \
  'class BoundCsInv37 { operator fun <T : CharSequence> invoke(v: T) = 1 }' \
  'class UseB337B {' \
  '  val topTower37: LocalExtC37 = LocalExtC37()' \
  '  val memWin37: MemC37 = MemC37()' \
  '  val unrel37: UnrelC37 = UnrelC37()' \
  '  val noImp37: ExtC37 = ExtC37()' \
  '  val starNoImp37: ExtC37 = ExtC37()' \
  '  val yesImp37: ImpC37 = ImpC37()' \
  '  val pBad37: ProtChild37 = ProtChild37()' \
  '  val memCtor37 = CtorBox37()' \
  '  val genCtorBad37 = GenCtorBox37(1)' \
  '  val genCtorOk37 = GenCtorBox37("a")' \
  '  val bNum37: BoundNumInv37 = BoundNumInv37()' \
  '  val bCs37: BoundCsInv37 = BoundCsInv37()' \
  '  companion object { val compCtor37 = CtorOkBox37() }' \
  '  fun u1() = topTower37("x")' \
  '  fun ok1() = memWin37("x")' \
  '  fun u2() = unrel37("x")' \
  '  fun u3() = noImp37("x")' \
  '  fun uStar() = starNoImp37("x")' \
  '  fun ok2() = yesImp37("x")' \
  '  fun u4() = pBad37("x")' \
  '  fun u5() = memCtor37("x")' \
  '  fun ok3() = compCtor37("x")' \
  '  fun u6() = genCtorBad37("x")' \
  '  fun ok4() = genCtorOk37("x")' \
  '  fun u7() = bNum37("x")' \
  '  fun ok5() = bCs37("x")' \
  '}'
guard "$RB37B" --strict; W37B=$RC; cp "$TMP/out" "$TMP/w37b_out"
commit "$RB37B" "fixture b3b37-ext-prot-ctor-bound"
R37B=0; ARCHITECTURE_GUARD_ROOT="$RB37B" "$GUARD" --git-ref HEAD --strict >"$TMP/r37b_out" 2>"$TMP/r37b_err" || R37B=$?
cat > "$TMP/b37b_expected" <<EOF
R7 $B37BUSE:2 → com.saschl.cameragps.dbgstar.*
R7 $B37BUSE:36 → $DBGP.topTower37
R7 $B37BUSE:38 → $DBGP.unrel37
R7 $B37BUSE:39 → $DBGP.noImp37
R7 $B37BUSE:40 → com.saschl.cameragps.dbgstar.starNoImp37
R7 $B37BUSE:42 → $DBGP.pBad37
R7 $B37BUSE:43 → $DBGP.memCtor37
R7 $B37BUSE:45 → $DBGP.genCtorBad37
R7 $B37BUSE:47 → $DBGP.bNum37
EOF
check "B3-B37 扩展invoke作用域与塔序/protected继承/成员伴生泛型构造/方法泛型上界精确命中 9 条且对照全放行" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W37B" "$R37B" "$TMP/b37b_expected" "$TMP/w37b_out" "$TMP/r37b_out"

check "变异 236b 改动了守卫（_infer_ctor_or_object_rhs_key 撤销成员构造器推断）" \
  mutate "$TMP/mut236b" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if not ctor_list and not has_comp_inv:/if True:/'
BIN="$TMP/mut236b/architecture_guard.sh" guard "$RB37B" --strict; BIN=
{ grep -vE ":(43|45) " "$TMP/b37b_expected"
  echo "R7 $B37BUSE:44 → $DBGP.compCtor37"
} | sort -t: -k2,2n -s > "$TMP/mut236b_expected"
check "变异 236b 被发现：memCtor37 与 genCtorBad37 第 43/45 行漏报且 companion compCtor37 第 44 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut236b_expected" "$TMP/out"

check "变异 236c 改动了守卫（_infer_ctor_or_object_rhs_key 撤销构造实参泛型推断）" \
  mutate "$TMP/mut236c" \
  's/return ("declared", (cb, inst_args), False)/return cand_k/'
BIN="$TMP/mut236c/architecture_guard.sh" guard "$RB37B" --strict; BIN=
grep -vF ":45 " "$TMP/b37b_expected" > "$TMP/mut236c_expected"
check "变异 236c 被发现：GenCtorBox37(1) 推断失真导致第 45 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut236c_expected" "$TMP/out"

check "变异 237 改动了守卫（_arg_shape_compatible 撤销 mvar 上界检查）" \
  mutate "$TMP/mut237" \
  '/def _arg_shape_compatible/,/def _vararg_array_compatible/s/if param_type\[0\] == "mvar":/if False:/'
BIN="$TMP/mut237/architecture_guard.sh" guard "$RB37B" --strict; BIN=
grep -vF ":47 " "$TMP/b37b_expected" > "$TMP/mut237_expected"
check "变异 237 被发现：BoundNumInv37 <T : Number> invoke 第 47 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut237_expected" "$TMP/out"

check "变异 241a 改动了守卫（_sigs_shadow_with_tower 撤销同包顶层函数胜出包级扩展 invoke）" \
  mutate "$TMP/mut241a" \
  's/return not _has_applicable_direct_debug_fun(simple, call_spec, active_receivers)$/return True/'
BIN="$TMP/mut241a/architecture_guard.sh" guard "$RB37B" --strict; BIN=
grep -vF ":36 " "$TMP/b37b_expected" > "$TMP/mut241a_expected"
check "变异 241a 被发现：同包 fun topTower37 胜出 LocalExtC37.invoke 第 36 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut241a_expected" "$TMP/out"

check "变异 241b 改动了守卫（_sigs_shadow_with_tower 混淆显式导入与同包扩展 invoke 优先级）" \
  mutate "$TMP/mut241b" \
  's/return not _has_applicable_direct_debug_fun(simple, call_spec, active_receivers, explicit_only=True)/return not _has_applicable_direct_debug_fun(simple, call_spec, active_receivers)/'
BIN="$TMP/mut241b/architecture_guard.sh" guard "$RB37B" --strict; BIN=
{ cat "$TMP/b37b_expected"
  echo "R7 $B37BUSE:41 → $DBGP.yesImp37"
} | sort -t: -k2,2n -s > "$TMP/mut241b_expected"
check "变异 241b 被发现：显式导入 ImpC37.invoke 第 41 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut241b_expected" "$TMP/out"

check "变异 241c 改动了守卫（_active_ext_invoke_sigs 撤销跨包扩展 invoke 包/import 作用域过滤）" \
  mutate "$TMP/mut241c" \
  's/if e_pkg != source\.package and e_pkg not in source\.star_imports and not in_imp:/if False:/'
BIN="$TMP/mut241c/architecture_guard.sh" guard "$RB37B" --strict; BIN=
grep -vF ":40 " "$TMP/b37b_expected" > "$TMP/mut241c_expected"
check "变异 241c 被发现：未导入包 other 的 ExtC37.invoke 越界吞掉星号导入 debug 第 40 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut241c_expected" "$TMP/out"

check "变异 241d 改动了守卫（_collect_declared_invoke_sigs 撤销子类可见 protected invoke）" \
  mutate "$TMP/mut241d" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/raw_invs\.extend(decls\.protected_invoke_arities\.get(b_idx, ()))/pass/'
BIN="$TMP/mut241d/architecture_guard.sh" guard "$RB37B" --strict; BIN=
{ cat "$TMP/b37b_expected"
  echo "R7 $B37BUSE:15 → $DBGP.pOk37"
} | sort -t: -k2,2n -s > "$TMP/mut241d_expected"
check "变异 241d 被发现：ProtChild37 子类内部访问 protected invoke 第 15 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut241d_expected" "$TMP/out"

RB37C=$(new_repo b3b37-external-reader-comparable)
register "$RB37C"
kt "$RB37C" "$DBG" "$DBGP" \
  'fun gReader37() = 2' \
  'fun gFileReader37() = 2' \
  'fun gCompFile37() = 2' \
  'fun gCompInt37() = 2'
B37CUSE="app/src/main/java/com/saschl/cameragps/debug/UseB337C.kt"
kt "$RB37C" "$B37CUSE" "$DBGP" \
  'class UseB337C {' \
  '  companion object {' \
  '    val gReader37: java.io.Reader.() -> Int = { 1 }' \
  '    val gFileReader37: java.io.FileReader.() -> Int = { 1 }' \
  '    val gCompFile37: Comparable<java.io.File>.() -> Int = { 1 }' \
  '    val gCompInt37: Comparable<Int>.() -> Int = { 1 }' \
  '  }' \
  '  fun java.io.FileReader.okReader() = gReader37()' \
  '  fun java.io.Reader.badReader() = gFileReader37()' \
  '  fun java.io.File.okCompFile() = gCompFile37()' \
  '  fun java.io.File.badCompInt() = gCompInt37()' \
  '}'
guard "$RB37C" --strict; W37C=$RC; cp "$TMP/out" "$TMP/w37c_out"
commit "$RB37C" "fixture b3b37-external-reader-comparable"
R37C=0; ARCHITECTURE_GUARD_ROOT="$RB37C" "$GUARD" --git-ref HEAD --strict >"$TMP/r37c_out" 2>"$TMP/r37c_err" || R37C=$?
cat > "$TMP/b37c_expected" <<EOF
R7 $B37CUSE:10 → $DBGP.gFileReader37
R7 $B37CUSE:12 → $DBGP.gCompInt37
EOF
check "B3-B37 外部 FileReader/Reader 继承方向与 File Comparable<T> 泛型实参精确命中 2 条且对照全放行" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W37C" "$R37C" "$TMP/b37c_expected" "$TMP/w37c_out" "$TMP/r37c_out"

check "变异 242a 改动了守卫（_EXTERNAL_SUPERTYPES 撤销 FileReader->Reader 边）" \
  mutate "$TMP/mut242a" \
  's/"java\.io\.FileReader": ("java\.io\.InputStreamReader", "java\.io\.Reader"),/"java.io.FileReader": (),/'
BIN="$TMP/mut242a/architecture_guard.sh" guard "$RB37C" --strict; BIN=
{ cat "$TMP/b37c_expected"
  echo "R7 $B37CUSE:9 → $DBGP.gReader37"
} | sort -t: -k2,2n -s > "$TMP/mut242a_expected"
check "变异 242a 被发现：FileReader 传 Reader 第 9 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut242a_expected" "$TMP/out"

check "变异 242b 改动了守卫（_EXTERNAL_GENERIC_SUPERS 撤销 File 的 Comparable<File> 实参校验）" \
  mutate "$TMP/mut242b" \
  's/("java\.io\.File", "Comparable"): (("", ("ext", ("java\.io\.File",), False)),),//'
BIN="$TMP/mut242b/architecture_guard.sh" guard "$RB37C" --strict; BIN=
grep -vF ":12 " "$TMP/b37c_expected" > "$TMP/mut242b_expected"
check "变异 242b 被发现：java.io.File 不满足 Comparable<Int> 第 12 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut242b_expected" "$TMP/out"

RB38A=$(new_repo b3b38-ext-ctor-mvar-bounds)
register "$RB38A"
kt "$RB38A" "$DBG" "$DBGP" \
  'fun locC38(x: String) = 2' \
  'fun locOutC38(x: String) = 2' \
  'fun compExt38(x: String) = 2' \
  'fun extChild38(x: String) = 2' \
  'fun pIn38(x: String) = 2' \
  'fun pOut38(x: String) = 2' \
  'fun sameImp38(x: String) = 2' \
  'fun dbgSplit38(x: String) = 2' \
  'fun ctorComp38(x: String) = 2' \
  'fun repOk38(x: Any) = 2' \
  'fun repBad38(x: Any) = 2' \
  'fun ctorMulti38(x: String) = 2' \
  'fun ctorFld38(x: Any) = 2' \
  'fun genM38(x: Any) = 2' \
  'fun genDepU38(x: Any) = 2' \
  'fun whereBad38(x: String) = 2' \
  'fun whereOk38(x: String) = 2' \
  'fun depBad38(a: Int, b: String) = 2'
B38ADBGSPLIT="app/src/debug/java/com/saschl/cameragps/debug/ZDebug38.kt"
kt "$RB38A" "$B38ADBGSPLIT" "$DBGP" \
  'fun dbgSplit38(x: Int) = 2'
B38ATYPES="app/src/main/java/com/saschl/cameragps/debug/TypesB338A.kt"
kt "$RB38A" "$B38ATYPES" "$DBGP" \
  'class C38A' \
  'open class Base38A {' \
  '  protected operator fun C38A.invoke(x: String) = 1' \
  '  protected operator fun invoke(x: String) = 1' \
  '}'
B38ASAME="app/src/main/java/com/saschl/cameragps/debug/UseB338ASameImp.kt"
kt "$RB38A" "$B38ASAME" "$DBGP" \
  'import com.saschl.cameragps.debug.invoke' \
  'class SameImpC38' \
  'operator fun SameImpC38.invoke(x: String) = 1' \
  'class UseB338ASameImp {' \
  '  val sameImp38: SameImpC38 = SameImpC38()' \
  '  fun uSameImp() = sameImp38("x")' \
  '}'
B38AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB338A.kt"
kt "$RB38A" "$B38AUSE" "$DBGP" \
  'class LocC38' \
  'class LocOutC38' \
  'class CompC38' \
  'class SplitC38' \
  'operator fun SplitC38.invoke(x: String) = 1' \
  'class CtorCompBox38 { operator fun invoke(x: Int) = 1; companion object { operator fun invoke(x: Int) = CtorCompBox38() } }' \
  'interface IfA38' \
  'class SubB38 : IfA38' \
  'class SubC38 : IfA38' \
  'class GenPairBox38<T>(val a: T, val b: T) { operator fun invoke(x: T) = 1 }' \
  'class GenSingleBox38<T>(val a: T) { operator fun invoke(x: T) = 1 }' \
  'class GenOuterBox38<U> { operator fun <T : Number> invoke(x: T) = 1 }' \
  'class GenOuterDepBox38<U> { operator fun <T : U> invoke(x: T) = 1 }' \
  'interface Mark38' \
  'class WhereBox38 { operator fun <T : CharSequence> invoke(x: T) where T : Mark38 = 1 }' \
  'class WhereOk38 { operator fun <T> invoke(x: T) where T : CharSequence = 1 }' \
  'class DepBox38 { operator fun <T : Number, U : T> invoke(a: T, b: U) = 1 }' \
  'class CompHost38 {' \
  '  companion object { operator fun CompC38.invoke(x: String) = 1 }' \
  '  val compExt38: CompC38 = CompC38()' \
  '  fun ok() = compExt38("x")' \
  '}' \
  'class CtorFieldHost38(c: SubC38) {' \
  '  val ctorFld38 = GenSingleBox38(c)' \
  '  fun bad(b: SubB38) = ctorFld38(b)' \
  '}' \
  'class Child38 : Base38A() {' \
  '  val extChild38: C38A = C38A()' \
  '  val pIn38: Child38 = this' \
  '  val pOut38: Base38A = Base38A()' \
  '  fun ok1() = extChild38("x")' \
  '  fun ok2() = pIn38("x")' \
  '  fun bad1() = pOut38("x")' \
  '}' \
  'class UseB338A {' \
  '  val locC38: LocC38 = LocC38()' \
  '  val locOutC38: LocOutC38 = LocOutC38()' \
  '  val dbgSplit38: SplitC38 = SplitC38()' \
  '  val ctorComp38 = CtorCompBox38()' \
  '  val ctorMulti38 = GenPairBox38(1, "s")' \
  '  val genM38: GenOuterBox38<Int> = GenOuterBox38()' \
  '  val genDepU38: GenOuterDepBox38<Number> = GenOuterDepBox38()' \
  '  val whereBad38 = WhereBox38()' \
  '  val whereOk38 = WhereOk38()' \
  '  val depBad38 = DepBox38()' \
  '  fun uLocOk(): Int {' \
  '    operator fun LocC38.invoke(x: String) = 1' \
  '    operator fun LocOutC38.invoke(x: String) = 1' \
  '    return locC38("x")' \
  '  }' \
  '  fun uLocOut() = locOutC38("x")' \
  '  fun uDbgSplit() = dbgSplit38("x")' \
  '  fun uCtorComp() = ctorComp38("x")' \
  '  fun uRepOk(c: SubC38, b: SubB38): Int { val repOk38 = GenPairBox38(c, b); return repOk38(b) }' \
  '  fun uRepBad(c: SubC38, b: SubB38): Int { val repBad38 = GenPairBox38(c, c); return repBad38(b) }' \
  '  fun uCtorMulti() = ctorMulti38("t")' \
  '  fun uGenMOk() = genM38(3)' \
  '  fun uGenMBad() = genM38("x")' \
  '  fun uGenDepUOk() = genDepU38(3)' \
  '  fun uGenDepUBad() = genDepU38("x")' \
  '  fun uWhereBad() = whereBad38("x")' \
  '  fun uWhereOk() = whereOk38("x")' \
  '  fun uDepBad() = depBad38(1, "str")' \
  '}'
guard "$RB38A" --strict; W38A=$RC; cp "$TMP/out" "$TMP/w38a_out"
commit "$RB38A" "fixture b3b38-ext-ctor-mvar-bounds"
R38A=0; ARCHITECTURE_GUARD_ROOT="$RB38A" "$GUARD" --git-ref HEAD --strict >"$TMP/r38a_out" 2>"$TMP/r38a_err" || R38A=$?
cat > "$TMP/b38a_expected" <<EOF
R7 $B38AUSE:26 → $DBGP.ctorFld38
R7 $B38AUSE:34 → $DBGP.pOut38
R7 $B38AUSE:52 → $DBGP.locOutC38
R7 $B38AUSE:53 → $DBGP.dbgSplit38
R7 $B38AUSE:54 → $DBGP.ctorComp38
R7 $B38AUSE:56 → $DBGP.repBad38
R7 $B38AUSE:57 → $DBGP.ctorMulti38
R7 $B38AUSE:59 → $DBGP.genM38
R7 $B38AUSE:61 → $DBGP.genDepU38
R7 $B38AUSE:62 → $DBGP.whereBad38
R7 $B38AUSE:64 → $DBGP.depBad38
EOF
check "B3-B38 局部与伴生及跨文件扩展invoke/同名显式导入/debug重载合并/伴生并存构造/重复与多态构造/泛型类内mvar上界合取与依赖精确命中 11 条且不退化退出2" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W38A" "$R38A" "$TMP/b38a_expected" "$TMP/w38a_out" "$TMP/r38a_out"

check "变异 243a 改动了守卫（_active_ext_invoke_sigs 撤销局部扩展 invoke 读取）" \
  mutate "$TMP/mut243a" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/for esig in entry\.get("local_ext_invoke_sigs", ()):/for esig in ():/'
BIN="$TMP/mut243a/architecture_guard.sh" guard "$RB38A" --strict; BIN=
{ cat "$TMP/b38a_expected"
  echo "R7 $B38AUSE:50 → $DBGP.locC38"
} | sort -t: -k2,2n -s > "$TMP/mut243a_expected"
check "变异 243a 被发现：局部 operator fun LocC38.invoke 第 50 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut243a_expected" "$TMP/out"

check "变异 243b 改动了守卫（_active_ext_invoke_sigs 撤销伴生扩展 invoke 查找）" \
  mutate "$TMP/mut243b" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/elif comp_hit:/elif False:/'
BIN="$TMP/mut243b/architecture_guard.sh" guard "$RB38A" --strict; BIN=
{ cat "$TMP/b38a_expected"
  echo "R7 $B38AUSE:22 → $DBGP.compExt38"
} | sort -t: -k2,2n -s > "$TMP/mut243b_expected"
check "变异 243b 被发现：伴生扩展 CompC38.invoke 第 22 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut243b_expected" "$TMP/out"

check "变异 243c 改动了守卫（_active_ext_invoke_sigs 撤销跨文件成员扩展 invoke 查找）" \
  mutate "$TMP/mut243c" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/mem_ext_map = project_types\.get("member_ext_invoke_sigs", ())/mem_ext_map = ()/'
BIN="$TMP/mut243c/architecture_guard.sh" guard "$RB38A" --strict; BIN=
{ cat "$TMP/b38a_expected"
  echo "R7 $B38AUSE:32 → $DBGP.extChild38"
} | sort -t: -k2,2n -s > "$TMP/mut243c_expected"
check "变异 243c 被发现：跨文件父类 protected 扩展 C38A.invoke 第 32 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut243c_expected" "$TMP/out"

check "变异 243d 改动了守卫（_active_ext_invoke_sigs 撤销同文件显式 import invoke 标记）" \
  mutate "$TMP/mut243d" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/pkg_flag = "explicit" if source\.package in inv_pkgs else True/pkg_flag = True/'
BIN="$TMP/mut243d/architecture_guard.sh" guard "$RB38A" --strict; BIN=
{ cat "$TMP/b38a_expected"
  echo "R7 $B38ASAME:7 → $DBGP.sameImp38"
} > "$TMP/mut243d_expected"
check "变异 243d 被发现：同文件显式 import invoke 第 7 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut243d_expected" "$TMP/out"

check "变异 243e 改动了守卫（_build_project_types 撤销跨文件 debug_fun_sigs 合并）" \
  mutate "$TMP/mut243e" \
  's/debug_fun_sigs\.setdefault(f"{pkg}\.{fname}", \[\])\.extend(/debug_fun_sigs[f"{pkg}.{fname}"] = list(/g'
BIN="$TMP/mut243e/architecture_guard.sh" guard "$RB38A" --strict; BIN=
grep -vF ":53 " "$TMP/b38a_expected" > "$TMP/mut243e_expected"
check "变异 243e 被发现：跨文件合并 debug 重载丢失导致第 53 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut243e_expected" "$TMP/out"

check "变异 243f 改动了守卫（_collect_declared_invoke_sigs 撤销跨文件 protected_invoke_sigs 读取）" \
  mutate "$TMP/mut243f" \
  '/elif project_types:/,/c_pnames = m_pnames\.get/s/if prot_allowed and cname in project_types\.get("protected_invoke_sigs", ()):/if False:/'
BIN="$TMP/mut243f/architecture_guard.sh" guard "$RB38A" --strict; BIN=
{ cat "$TMP/b38a_expected"
  echo "R7 $B38AUSE:33 → $DBGP.pIn38"
} | sort -t: -k2,2n -s > "$TMP/mut243f_expected"
check "变异 243f 被发现：跨文件 protected invoke 在子类第 33 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut243f_expected" "$TMP/out"

check "变异 244a 改动了守卫（_infer_ctor_or_object_rhs_key 遇到伴生 invoke 未试构造即放弃）" \
  mutate "$TMP/mut244a" \
  's/has_comp_inv = cb in companion_invoke_canons/if cb in companion_invoke_canons: return None\n    has_comp_inv = False/'
BIN="$TMP/mut244a/architecture_guard.sh" guard "$RB38A" --strict; BIN=
grep -vF ":54 " "$TMP/b38a_expected" > "$TMP/mut244a_expected"
check "变异 244a 被发现：无参构造与伴生 invoke 并存第 54 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut244a_expected" "$TMP/out"

check "变异 244b 改动了守卫（_extract_generic_bindings 仅保留首个类类型变量约束）" \
  mutate "$TMP/mut244b" \
  '/def _extract_generic_bindings/,/def _extract_mvar_bindings/s/if pk == "ext" and pv and len(pv) == 1 and pv\[0\] in tp_set:/if pk == "ext" and pv and len(pv) == 1 and pv[0] in tp_set and pv[0] not in out_map:/'
BIN="$TMP/mut244b/architecture_guard.sh" guard "$RB38A" --strict; BIN=
{ cat "$TMP/b38a_expected"
  echo "R7 $B38AUSE:55 → $DBGP.repOk38"
} | sort -t: -k2,2n -s > "$TMP/mut244b_expected"
check "变异 244b 被发现：Box(c, b) 仅按首参绑定导致第 55 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut244b_expected" "$TMP/out"

check "变异 244c 改动了守卫（_resolve_decl_types 撤销成员初始化构造参数类型查询）" \
  mutate "$TMP/mut244c" \
  '/def _br_var_lookup/,/def _br_is_owner/s/psig = class_primary_sigs.get(eff_host_b)/psig = None/'
BIN="$TMP/mut244c/architecture_guard.sh" guard "$RB38A" --strict; BIN=
grep -vF ":26 " "$TMP/b38a_expected" > "$TMP/mut244c_expected"
check "变异 244c 被发现：主构造参数初始化成员 val ctorFld38 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut244c_expected" "$TMP/out"

check "变异 245 改动了守卫（_subst_type_key 撤销 mvar 泛型类上界实参替换）" \
  mutate "$TMP/mut245" \
  '/def _subst_type_key/,/def _reach_declared_supers/s/tuple(_subst_type_key(bk, sub_inner) for bk in bounds_tuple)/(("ext", ("Any",), True),)/'
BIN="$TMP/mut245/architecture_guard.sh" guard "$RB38A" --strict; BIN=
grep -vE ":(59|61) " "$TMP/b38a_expected" > "$TMP/mut245_expected"
check "变异 245 被发现：GenOuterBox38 与 GenOuterDepBox38 mvar 泛型上界实参替换失效第 59/61 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut245_expected" "$TMP/out"

check "变异 246a 改动了守卫（_collect_where_bounds 仅保留单一上界）" \
  mutate "$TMP/mut246a" \
  '/def _collect_where_bounds/,/def _resolve_mvar_env/s/tp_bounds\[idx_tp\]\.append((s_i + 2, e_i))/if not tp_bounds[idx_tp]: tp_bounds[idx_tp].append((s_i + 2, e_i))/'
BIN="$TMP/mut246a/architecture_guard.sh" guard "$RB38A" --strict; BIN=
grep -vF ":62 " "$TMP/b38a_expected" > "$TMP/mut246a_expected"
check "变异 246a 被发现：<T : CharSequence> where T : Mark38 丢弃第二上界第 62 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut246a_expected" "$TMP/out"

check "变异 246b 改动了守卫（_resolve_mvar_env 撤销依赖类型参数上界解析）" \
  mutate "$TMP/mut246b" \
  '/def _resolve_mvar_env/,/def parse_declarations/s/_type_env=own_env,/_type_env=base_env,/'
BIN="$TMP/mut246b/architecture_guard.sh" guard "$RB38A" --strict; BIN=
grep -vF ":64 " "$TMP/b38a_expected" > "$TMP/mut246b_expected"
check "变异 246b 被发现：<T : Number, U : T> 依赖上界失效第 64 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut246b_expected" "$TMP/out"

RB38B=$(new_repo b3b38-dot-vararg-ext-iife)
register "$RB38B"
kt "$RB38B" "$DBG" "$DBGP" \
  'fun dotPick38(x: Int) = 2' \
  'fun vBoxed38(vararg v: Int) = 2' \
  'fun vPrim38(vararg v: Number) = 2' \
  'fun extRdr38() = 2' \
  'fun extComp38() = 2' \
  'fun extSerStr38() = 2' \
  'fun takeSerNum38(x: Any) = 2' \
  'fun takeA38(x: Any) = 2' \
  'fun takeZ38(x: Any) = 2' \
  'fun takeRdr38(x: Any) = 2' \
  'fun takeFileRdrBad38(x: Any) = 2' \
  'fun takeStar38(x: Any) = 2' \
  'fun takeIntBad38(x: Any) = 2'
B38BTYPES="app/src/main/java/com/saschl/cameragps/debug/TypesB338B.kt"
kt "$RB38B" "$B38BTYPES" "$DBGP" \
  'class CrossC38B<T>(val value: T) { fun caller(f: (T) -> Int) = f(value) }'
B38BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB338B.kt"
kt "$RB38B" "$B38BUSE" "$DBGP" \
  'private fun dotPick38(x: String) = 1' \
  'class ValDotBox38<T>(v: T) { val caller: ((T) -> Int) -> Int = { it(v) } }' \
  'class BangC38 {' \
  '  private fun caller(f: (String) -> Int) = 1' \
  '  val caller: ((Int) -> Int) -> Int = { it(2) }' \
  '}' \
  'class MyReader38 : java.io.StringReader("t")' \
  'class MyFile38 : java.io.File("t")' \
  'interface IntA38' \
  'interface IntZ38' \
  'class ILeft38 : IntA38, IntZ38' \
  'class IRight38 : IntZ38, IntA38' \
  'interface GBox38<T>' \
  'class GLeft38 : GBox38<Int>' \
  'class GRight38 : GBox38<String>' \
  'class UseB338B {' \
  '  companion object {' \
  '    val extRdr38: java.io.Reader.() -> Int = { 1 }' \
  '    val extComp38: Comparable<java.io.File>.() -> Int = { 1 }' \
  '    val extSerStr38: java.io.Serializable.() -> Int = { 1 }' \
  '  }' \
  '  fun vBoxed38(vararg v: Number) = 1' \
  '  fun vPrim38(vararg v: Int) = 1' \
  '  fun takeSerNum38(x: java.io.Serializable) = 1' \
  '  fun takeA38(x: IntA38) = 1' \
  '  fun takeZ38(x: IntZ38) = 1' \
  '  fun takeRdr38(x: java.io.Reader) = 1' \
  '  fun takeFileRdrBad38(x: java.io.FileReader) = 1' \
  '  fun takeStar38(x: GBox38<*>) = 1' \
  '  fun takeIntBad38(x: GBox38<Int>) = 1' \
  '  fun crossDotBad(c: CrossC38B<Int>) = c.caller(::dotPick38)' \
  '  fun valDotBad(c: ValDotBox38<Int>) = c.caller(::dotPick38)' \
  '  fun bangBad(c: BangC38?) = c!!.caller(::dotPick38)' \
  '  fun privOvlBad() = BangC38().caller(::dotPick38)' \
  '  fun vp1(v: IntArray) = vBoxed38(*v)' \
  '  fun vp2(v: IntArray) = vBoxed38(v = v)' \
  '  fun vp3(v: IntArray) = vBoxed38(v = *v)' \
  '  fun vb1(v: Array<Int>) = vPrim38(*v)' \
  '  fun vb2(v: Array<Int>) = vPrim38(v = v)' \
  '  fun vbOk(v: Array<out Int>) = vBoxed38(*v)' \
  '  fun MyReader38.okReader() = extRdr38()' \
  '  fun MyFile38.okComp() = extComp38()' \
  '  fun String.okSerStr() = extSerStr38()' \
  '  fun okSerNum(b: Boolean, i: Int, d: Double) = takeSerNum38((body@{ if (b) return@body i; d })())' \
  '  fun okIA(b: Boolean, l: ILeft38, r: IRight38) = takeA38((body@{ if (b) return@body l; r })())' \
  '  fun okIZ(b: Boolean, l: ILeft38, r: IRight38) = takeZ38((body@{ if (b) return@body l; r })())' \
  '  fun okExtRdr(b: Boolean, l: java.io.FileReader, r: java.io.StringReader) = takeRdr38((body@{ if (b) return@body l; r })())' \
  '  fun badExtRdr(b: Boolean, l: java.io.FileReader, r: java.io.StringReader) = takeFileRdrBad38((body@{ if (b) return@body l; r })())' \
  '  fun okGStar(b: Boolean, l: GLeft38, r: GRight38) = takeStar38((body@{ if (b) return@body l; r })())' \
  '  fun badGInt(b: Boolean, l: GLeft38, r: GRight38) = takeIntBad38((body@{ if (b) return@body l; r })())' \
  '}'
guard "$RB38B" --strict; W38B=$RC; cp "$TMP/out" "$TMP/w38b_out"
commit "$RB38B" "fixture b3b38-dot-vararg-ext-iife"
R38B=0; ARCHITECTURE_GUARD_ROOT="$RB38B" "$GUARD" --git-ref HEAD --strict >"$TMP/r38b_out" 2>"$TMP/r38b_err" || R38B=$?
cat > "$TMP/b38b_expected" <<EOF
R7 $B38BUSE:32 → $DBGP.dotPick38
R7 $B38BUSE:33 → $DBGP.dotPick38
R7 $B38BUSE:34 → $DBGP.dotPick38
R7 $B38BUSE:35 → $DBGP.dotPick38
R7 $B38BUSE:36 → $DBGP.vBoxed38
R7 $B38BUSE:37 → $DBGP.vBoxed38
R7 $B38BUSE:38 → $DBGP.vBoxed38
R7 $B38BUSE:39 → $DBGP.vPrim38
R7 $B38BUSE:40 → $DBGP.vPrim38
R7 $B38BUSE:49 → $DBGP.takeFileRdrBad38
R7 $B38BUSE:51 → $DBGP.takeIntBad38
EOF
check "B3-B38 跨文件与值成员泛型dot/!!/private重载/原始vs装箱vararg/声明子类外部超图/String与Number实现Serializable/多接口交集与泛型LUB精确命中 11 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W38B" "$R38B" "$TMP/b38b_expected" "$TMP/w38b_out" "$TMP/r38b_out"

check "B3-B38 IIFE 多最小公共接口判定不随 PYTHONHASHSEED(0/1) 漂移" \
  bash -c '
    RC0=0; PYTHONHASHSEED=0 ARCHITECTURE_GUARD_ROOT="$1" "$2" --strict >"$3/s0" 2>"$3/s0e" || RC0=$?
    RC1=0; PYTHONHASHSEED=1 ARCHITECTURE_GUARD_ROOT="$1" "$2" --strict >"$3/s1" 2>"$3/s1e" || RC1=$?
    [ "$RC0" -eq 1 ] && [ "$RC1" -eq 1 ] && diff -u "$4" <(grep "^R7 " "$3/s0") && diff -u "$4" <(grep "^R7 " "$3/s1")
  ' _ "$RB38B" "$GUARD" "$TMP" "$TMP/b38b_expected"

check "变异 247a 改动了守卫（_lookup_declared_member_sigs 撤销跨文件成员调用 _subst_sig 泛型替换）" \
  mutate "$TMP/mut247a" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/{/elif project_types:/,/return fun_sigs/s/sub_ms = _subst_sig_with_map(ms, subst) if subst else ms/sub_ms = ms/;}'
BIN="$TMP/mut247a/architecture_guard.sh" guard "$RB38B" --strict; BIN=
grep -vF ":32 " "$TMP/b38b_expected" > "$TMP/mut247a_expected"
check "变异 247a 被发现：跨文件 CrossC38B<Int>.caller(::dotPick38) 第 32 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut247a_expected" "$TMP/out"

check "变异 247b 改动了守卫（_lookup_declared_member_sigs 撤销本文件成员函数值 _subst_sig 泛型替换）" \
  mutate "$TMP/mut247b" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/{/if b_idx is not None:/,/elif project_types:/s/sub_vs = _subst_sig_with_map(vs, subst) if subst else vs/sub_vs = vs/;}'
BIN="$TMP/mut247b/architecture_guard.sh" guard "$RB38B" --strict; BIN=
grep -vF ":33 " "$TMP/b38b_expected" > "$TMP/mut247b_expected"
check "变异 247b 被发现：ValDotBox38<Int>.caller(::dotPick38) 第 33 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut247b_expected" "$TMP/out"

check "变异 247c 改动了守卫（_lookup_callee_sigs_at 撤销接收者尾部 !! 剥离）" \
  mutate "$TMP/mut247c" \
  's/if hi - 2 >= lo and tokens\[hi - 1\]\[0\] == "!" and tokens\[hi - 2\]\[0\] == "!":/if False:/'
BIN="$TMP/mut247c/architecture_guard.sh" guard "$RB38B" --strict; BIN=
grep -vF ":34 " "$TMP/b38b_expected" > "$TMP/mut247c_expected"
check "变异 247c 被发现：c!!.caller(::dotPick38) 第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut247c_expected" "$TMP/out"

check "变异 247d 改动了守卫（_lookup_declared_member_sigs 放开跨类 private 成员重载）" \
  mutate "$TMP/mut247d" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/s/if ms\.get("_is_private") and not in_owner:/if False:/'
BIN="$TMP/mut247d/architecture_guard.sh" guard "$RB38B" --strict; BIN=
grep -vE ":(34|35) " "$TMP/b38b_expected" > "$TMP/mut247d_expected"
check "变异 247d 被发现：private fun caller 遮蔽导致第 34/35 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut247d_expected" "$TMP/out"

check "变异 248a 改动了守卫（_vararg_array_compatible 混同原始数组与 Number 装箱 vararg）" \
  mutate "$TMP/mut248a" \
  '/def _vararg_array_compatible/,/def _matches_sig/s/return p_type is None or (p_type\[0\] == "ext" and p_type\[1\] == (elem_name,) and not p_type\[2\])/return p_type is None or cfn(("ext", (elem_name,), False), p_type)/'
BIN="$TMP/mut248a/architecture_guard.sh" guard "$RB38B" --strict; BIN=
grep -vE ":(36|37|38) " "$TMP/b38b_expected" > "$TMP/mut248a_expected"
check "变异 248a 被发现：IntArray 传入 vararg Number 第 36/37/38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut248a_expected" "$TMP/out"

check "变异 248b 改动了守卫（_vararg_array_compatible 放行 Array<Int> 传入原始 vararg Int）" \
  mutate "$TMP/mut248b" \
  '/def _vararg_array_compatible/,/def _matches_sig/s/if (not boxed_elem and p_type\[0\] == "ext" and p_type\[1\]/if (False and p_type[0] == "ext" and p_type[1]/'
BIN="$TMP/mut248b/architecture_guard.sh" guard "$RB38B" --strict; BIN=
grep -vE ":(39|40) " "$TMP/b38b_expected" > "$TMP/mut248b_expected"
check "变异 248b 被发现：Array<Int> 传入 vararg Int 第 39/40 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut248b_expected" "$TMP/out"

check "变异 249a 改动了守卫（_type_compatible 撤销声明子类进入已知外部超类型图续查）" \
  mutate "$TMP/mut249a" \
  's/ext_sub = _external_is_subtype(eh, r_base)/ext_sub = None/'
BIN="$TMP/mut249a/architecture_guard.sh" guard "$RB38B" --strict; BIN=
{ cat "$TMP/b38b_expected"
  echo "R7 $B38BUSE:42 → $DBGP.extRdr38"
  echo "R7 $B38BUSE:43 → $DBGP.extComp38"
} | sort -t: -k2,2n -s > "$TMP/mut249a_expected"
check "变异 249a 被发现：MyReader38->Reader 与 MyFile38->Comparable<File> 第 42/43 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut249a_expected" "$TMP/out"

check "变异 249b 改动了守卫（_BUILTIN_SUPERTYPES 撤销 String->java.io.Serializable）" \
  mutate "$TMP/mut249b" \
  '/^_BUILTIN_SUPERTYPES = {/,/^}/s/"String": frozenset({"CharSequence", "Comparable", "java\.io\.Serializable", "Any"})/"String": frozenset({"CharSequence", "Comparable", "Any"})/'
BIN="$TMP/mut249b/architecture_guard.sh" guard "$RB38B" --strict; BIN=
{ cat "$TMP/b38b_expected"
  echo "R7 $B38BUSE:44 → $DBGP.extSerStr38"
} | sort -t: -k2,2n -s > "$TMP/mut249b_expected"
check "变异 249b 被发现：String 实现 java.io.Serializable 第 44 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut249b_expected" "$TMP/out"

check "变异 250 改动了守卫（_compute_common_super_key 退化为只取单一最小超类型）" \
  mutate "$TMP/mut250" \
  '/def _compute_common_super_key/,/def _infer_ctor_or_object_rhs_key/s/return ("intersection", tuple(result_keys), has_null)/return (result_keys[0][0], result_keys[0][1], has_null)/'
BIN="$TMP/mut250/architecture_guard.sh" guard "$RB38B" --strict; BIN=
{ cat "$TMP/b38b_expected"
  echo "R7 $B38BUSE:45 → $DBGP.takeSerNum38"
  echo "R7 $B38BUSE:47 → $DBGP.takeZ38"
} | sort -t: -k2,2n -s > "$TMP/mut250_expected"
cat "$TMP/mut250_expected" >/dev/null
check "变异 250 被发现：多最小公共接口交集退化导致第 45/47 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut250_expected" "$TMP/out"

RB39A=$(new_repo b3b39-ext-ctor-bounds)
register "$RB39A"
kt "$RB39A" "$DBG" "$DBGP" \
  'fun extPrivNest39(x: String) = 2' \
  'fun extGenCross39(x: String) = 2' \
  'fun extGenLoc39(x: String) = 2' \
  'fun cPriv39(x: String) = 2' \
  'fun cExp39(x: String) = 2' \
  'fun cUnbound39(x: String) = 2' \
  'fun cGood39(x: String) = 2' \
  'fun cVa39(x: String) = 2' \
  'fun cNone39(x: String) = 2' \
  'fun selfComp39(x: Any) = 2' \
  'fun shadowT39(x: Int) = 2'
B39ATYPES="app/src/main/java/com/saschl/cameragps/debug/TypesB339A.kt"
kt "$RB39A" "$B39ATYPES" "$DBGP" \
  'class Rec39A' \
  'open class ExtGenParent39<T> {' \
  '    protected operator fun Rec39A.invoke(x: T) = 1' \
  '}'
B39AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB339A.kt"
kt "$RB39A" "$B39AUSE" "$DBGP" \
  'class Wrong39' \
  'class OuterNested39A {' \
  '    private operator fun Rec39A.invoke(x: String) = 1' \
  '    class Nested {' \
  '        val extPrivNest39: Rec39A = Rec39A()' \
  '        fun use() = extPrivNest39("x")' \
  '    }' \
  '}' \
  'class ExtGenChild39 : ExtGenParent39<Int>() {' \
  '    val extGenCross39: Rec39A = Rec39A()' \
  '    fun use() = extGenCross39("x")' \
  '}' \
  'open class ExtGenLocParent39<T> {' \
  '    protected operator fun Rec39A.invoke(x: T) = 1' \
  '}' \
  'class ExtGenLocChild39 : ExtGenLocParent39<Int>() {' \
  '    val extGenLoc39: Rec39A = Rec39A()' \
  '    fun use() = extGenLoc39("x")' \
  '}' \
  'class CtorPrivBox39 private constructor() {' \
  '    operator fun invoke(x: String) = 1' \
  '    companion object { operator fun invoke(): Wrong39 = Wrong39() }' \
  '}' \
  'class CtorExpBox39<T>(val v: T) {' \
  '    operator fun invoke(x: String) = 1' \
  '    companion object { operator fun <T> invoke(x: String): Wrong39 = Wrong39() }' \
  '}' \
  'class CtorBoundFnBox39<T>(val v: T) {' \
  '    operator fun invoke(x: Int) = 1' \
  '    companion object { operator fun invoke(x: String): (String) -> Int = { 1 } }' \
  '}' \
  'class ExplicitCtorGoodBox39<T>(x: T) {' \
  '    operator fun invoke(x: Int) = 1' \
  '    companion object { operator fun <T> invoke(x: String): Wrong39 = Wrong39() }' \
  '}' \
  'class CtorVarargBox39<T>(vararg val items: T) { operator fun invoke(x: T) = 1 }' \
  'class CtorNoneBox39(x: Int) {' \
  '    operator fun invoke(x: String) = 1' \
  '    companion object { operator fun invoke(): Unit = Unit }' \
  '}' \
  'class ExtNotSelfComp39 : Comparable<String> { override fun compareTo(other: String) = 0 }' \
  'class SelfCompBox39 { operator fun <T : Comparable<T>> invoke(x: T) = 1 }' \
  'class ShadowTBox39<T> { operator fun <T : CharSequence> invoke(x: T) = 1 }' \
  'class HostB339A {' \
  '    val selfComp39 = SelfCompBox39()' \
  '    val shadowT39: ShadowTBox39<Int> = ShadowTBox39()' \
  '    fun useCtorPriv(): Int { val cPriv39 = CtorPrivBox39(); return cPriv39("x") }' \
  '    fun useCtorExp(): Int { val cExp39 = CtorExpBox39<Int>("x"); return cExp39("x") }' \
  '    fun useCtorUnbound(): Int { val cUnbound39 = CtorBoundFnBox39("x"); return cUnbound39("x") }' \
  '    fun useCtorGood(): Int { val cGood39 = ExplicitCtorGoodBox39<Int>(1); return cGood39("x") }' \
  '    fun useCtorVa(v: Array<Int>): Int { val cVa39 = CtorVarargBox39(*v); return cVa39("x") }' \
  '    fun useCtorNone(): Int { val cNone39 = CtorNoneBox39(); return cNone39("x") }' \
  '    fun useSelfComp() = selfComp39(ExtNotSelfComp39())' \
  '    fun useShadowT() = shadowT39(2)' \
  '}'
git -C "$RB39A" add -A && git -C "$RB39A" commit -qm "b39a"
guard "$RB39A" --strict
W39A=$RC; cp "$TMP/out" "$TMP/w39a_out"
guard "$RB39A" --strict --git-ref HEAD
R39A=$RC; cp "$TMP/out" "$TMP/r39a_out"
cat > "$TMP/b39a_expected" <<EOF
R7 $B39AUSE:7 → $DBGP.extPrivNest39
R7 $B39AUSE:12 → $DBGP.extGenCross39
R7 $B39AUSE:19 → $DBGP.extGenLoc39
R7 $B39AUSE:48 → $DBGP.cPriv39
R7 $B39AUSE:49 → $DBGP.cExp39
R7 $B39AUSE:50 → $DBGP.cUnbound39
R7 $B39AUSE:51 → $DBGP.cGood39
R7 $B39AUSE:52 → $DBGP.cVa39
R7 $B39AUSE:53 → $DBGP.cNone39
R7 $B39AUSE:54 → $DBGP.selfComp39
R7 $B39AUSE:55 → $DBGP.shadowT39
EOF
check "B3-B39A 扩展私有嵌套/跨文件泛型扩展/伴生工厂/自引用上界精确命中 11 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W39A" "$R39A" "$TMP/b39a_expected" "$TMP/w39a_out" "$TMP/r39a_out"

RB39AC=$(new_repo b3b39-ext-ctor-bounds-controls)
register "$RB39AC"
kt "$RB39AC" "$DBG" "$DBGP" \
  'fun okPrivInner39(x: String) = 2' \
  'fun okPrivComp39(x: String) = 2' \
  'fun okProtComp39(x: String) = 2' \
  'fun okExtStr39(x: String) = 2' \
  'fun okExtRecGen39(x: String) = 2' \
  'fun okDbgPriv39(x: Int) = 2' \
  'private fun okDbgPriv39(x: String) = 3' \
  'fun okFn39(x: String) = 2' \
  'fun okOwnerCtor39(x: String) = 2' \
  'fun okSelfComp39(x: Any) = 2' \
  'fun okBoundTU39(a: Nothing?) = 2'
B39ACTYPES="app/src/main/java/com/saschl/cameragps/debug/TypesB339AC.kt"
kt "$RB39AC" "$B39ACTYPES" "$DBGP" \
  'class Rec39AC' \
  'class RecGen39AC<T>' \
  'open class ParentComp39AC {' \
  '    companion object { protected @JvmStatic operator fun Rec39AC.invoke(x: String) = 1 }' \
  '}' \
  'open class ParentStr39AC<T> { protected operator fun Rec39AC.invoke(x: T) = 1 }' \
  'open class ParentRecGen39AC<T> { protected operator fun RecGen39AC<T>.invoke(x: T) = 1 }' \
  'class BoundTU39AC<U> { operator fun <T : U?> invoke(a: T) = 1 }'
B39ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB339AC.kt"
kt "$RB39AC" "$B39ACUSE" "$DBGP" \
  'class Wrong39C' \
  'class HostInner39AC {' \
  '    private operator fun Rec39AC.invoke(x: String) = 1' \
  '    inner class Inner {' \
  '        val okPrivInner39: Rec39AC = Rec39AC()' \
  '        fun use() = okPrivInner39("x")' \
  '    }' \
  '}' \
  'class HostCompPriv39AC {' \
  '    companion object { private operator fun Rec39AC.invoke(x: String) = 1 }' \
  '    val okPrivComp39: Rec39AC = Rec39AC()' \
  '    fun use() = okPrivComp39("x")' \
  '}' \
  'class ChildComp39AC : ParentComp39AC() {' \
  '    val okProtComp39: Rec39AC = Rec39AC()' \
  '    fun use() = okProtComp39("x")' \
  '}' \
  'class ChildStr39AC : ParentStr39AC<String>() {' \
  '    val okExtStr39: Rec39AC = Rec39AC()' \
  '    fun use() = okExtStr39("x")' \
  '}' \
  'class ChildRecGen39AC : ParentRecGen39AC<String>() {' \
  '    val okExtRecGen39: RecGen39AC<String> = RecGen39AC()' \
  '    fun use() = okExtRecGen39("x")' \
  '}' \
  'class TagDbg39AC' \
  'operator fun TagDbg39AC.invoke(x: String) = 1' \
  'class BoxNum39AC<T : Number>(val v: T) {' \
  '    operator fun invoke(x: Int) = 1' \
  '    companion object { operator fun invoke(x: String): (String) -> Int = { 1 } }' \
  '}' \
  'class BoxOwner39AC private constructor() {' \
  '    operator fun invoke(x: String) = 1' \
  '    companion object { operator fun invoke(): Wrong39C = Wrong39C() }' \
  '    fun use(): Int { val okOwnerCtor39 = BoxOwner39AC(); return okOwnerCtor39("x") }' \
  '}' \
  'class ExtGood39AC : Comparable<ExtGood39AC> { override fun compareTo(other: ExtGood39AC) = 0 }' \
  'class SelfBox39AC { operator fun <T : Comparable<T>> invoke(x: T) = 1 }' \
  'class HostB339AC {' \
  '    val okDbgPriv39: TagDbg39AC = TagDbg39AC()' \
  '    val okSelfComp39 = SelfBox39AC()' \
  '    val okBoundTU39: BoundTU39AC<Int> = BoundTU39AC()' \
  '    fun useDbgPriv() = okDbgPriv39("x")' \
  '    fun useFn(): Int { val okFn39 = BoxNum39AC("x"); return okFn39("x") }' \
  '    fun useSelf() = okSelfComp39(ExtGood39AC())' \
  '    fun useBoundTU() = okBoundTU39(null)' \
  '}'
git -C "$RB39AC" add -A && git -C "$RB39AC" commit -qm "b39ac"
guard "$RB39AC" --strict
W39AC=$RC
guard "$RB39AC" --strict --git-ref HEAD
R39AC=$RC
check "B3-B39A 对照全放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W39AC" "$R39AC"

check "变异 251a 改动了守卫（_active_ext_invoke_sigs 私有扩展混淆全类体与实例分派）" \
  mutate "$TMP/mut251a" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/if owner_b in inst_braces:/if owner_b in all_braces:/'
BIN="$TMP/mut251a/architecture_guard.sh" guard "$RB39A" --strict; BIN=
grep -vF ":7 " "$TMP/b39a_expected" > "$TMP/mut251a_expected"
check "变异 251a 被发现：非 inner Nested 私用外部类扩展 第 7 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut251a_expected" "$TMP/out"

check "变异 251b 改动了守卫（_active_ext_invoke_sigs 继承泛型成员扩展不代入分派实参）" \
  mutate "$TMP/mut251b" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/sub_esig = _subst_sig(esig, c_pnames, ia)/sub_esig = esig/'
BIN="$TMP/mut251b/architecture_guard.sh" guard "$RB39A" --strict; BIN=
grep -vE ":(12|19) " "$TMP/b39a_expected" > "$TMP/mut251b_expected"
check "变异 251b 被发现：同文件与跨文件继承泛型扩展第 12/19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut251b_expected" "$TMP/out"

check "变异 252 改动了守卫（_build_project_types 放行 debug 文件 private 函数入重载表）" \
  mutate "$TMP/mut252" \
  's/\[_qualify_sig(s, pkg, local_ts) for s in flist if not s\.get("_is_private")\]/[_qualify_sig(s, pkg, local_ts) for s in flist]/g'
BIN="$TMP/mut252/architecture_guard.sh" guard "$RB39AC" --strict; BIN=
check "变异 252 被发现：Debug.kt private fun okDbgPriv39(String) 误报" out_has "R7 $B39ACUSE:44 → $DBGP.okDbgPriv39"

check "变异 253a 改动了守卫（_infer_ctor_or_object_rhs_key 撤销类类型上界验证）" \
  mutate "$TMP/mut253a" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if tp_bounds:/if False:/'
BIN="$TMP/mut253a/architecture_guard.sh" guard "$RB39AC" --strict; BIN=
check "变异 253a 被发现：BoxNum39AC<T : Number>(\"x\") 选伴生工厂函数值误报" out_has "R7 $B39ACUSE:45 → $DBGP.okFn39"

check "变异 253b 改动了守卫（_extract_from_slots 跳过 vararg * 展开泛型推断）" \
  mutate "$TMP/mut253b" \
  '/_extract_from_slots/,/^def _reduce_inferred_tp_map/s/arg_k = _vararg_array_elem_key(.*/arg_k = None/'
BIN="$TMP/mut253b/architecture_guard.sh" guard "$RB39A" --strict; BIN=
grep -vF ":52 " "$TMP/b39a_expected" > "$TMP/mut253b_expected"
check "变异 253b 被发现：CtorVarargBox39(*v) 推断 T 丢失第 52 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut253b_expected" "$TMP/out"

check "变异 254 改动了守卫（_subst_mvar_ref 撤销自引用上界内层类型实参替换）" \
  mutate "$TMP/mut254" \
  '/def _subst_mvar_ref/,/def _arg_shape_compatible/s/if kind == "mvar_ref" and val == tp_name:/if False:/'
BIN="$TMP/mut254/architecture_guard.sh" guard "$RB39A" --strict; BIN=
grep -vF ":54 " "$TMP/b39a_expected" > "$TMP/mut254_expected"
check "变异 254 被发现：T : Comparable<T> 自引用约束退化第 54 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut254_expected" "$TMP/out"

RB39B=$(new_repo b3b39-tower-vararg-iife)
register "$RB39B"
kt "$RB39B" "$DBG" "$DBGP" \
  'fun twPubPick39(x: Int) = 2' \
  'fun twProtPick39(x: Int) = 2' \
  'fun protOnlyVal39(x: Int) = 2' \
  'fun cgValPick39(x: Int) = 2' \
  'fun vProjIn39(vararg v: Any?) = 2' \
  'fun vGenPrim39(vararg v: Int) = 2' \
  'fun iifeContraBad39(x: Any) = 2' \
  'fun iifeInvBad39(x: Any) = 2' \
  'fun outBoxBad39(x: String) = 2'
B39BTYPES="app/src/main/java/com/saschl/cameragps/debug/TypesB339B.kt"
kt "$RB39B" "$B39BTYPES" "$DBGP" \
  'class ValProtCallee39 {' \
  '    protected val call: ((String) -> Int) -> Int = { it("x") }' \
  '    fun call(f: (Int) -> Int) = f(1)' \
  '}' \
  'class ProtOnlyVal39 {' \
  '    protected val call: ((String) -> Int) -> Int = { it("x") }' \
  '}' \
  'class CrossGenCallee39<T>(v: T) {' \
  '    val call: ((T) -> Int) -> Int = { f -> f(v) }' \
  '}'
B39BUSE="app/src/main/java/com/saschl/cameragps/debug/UseB339B.kt"
kt "$RB39B" "$B39BUSE" "$DBGP" \
  'class ValPubCallee39 {' \
  '    public val call: ((String) -> Int) -> Int = { it("x") }' \
  '    fun call(f: (Int) -> Int) = f(1)' \
  '}' \
  'open class IifeB39' \
  'class IifeC39 : IifeB39()' \
  'interface ContraG39<in T>' \
  'class CG1_39 : ContraG39<IifeB39>' \
  'class CG2_39 : ContraG39<IifeC39>' \
  'interface InvG39<T>' \
  'class IG1_39 : InvG39<Int>' \
  'class IG2_39 : InvG39<Double>' \
  'class OutBox39<T>(val v: T) { operator fun invoke(x: T) = 1 }' \
  'private fun twPubPick39(x: String) = 1' \
  'private fun twProtPick39(x: String) = 1' \
  'private fun protOnlyVal39(x: String) = 1' \
  'private fun cgValPick39(x: String) = 1' \
  'class HostB339B {' \
  '    val outBoxBad39: OutBox39<out String> = OutBox39("a")' \
  '    fun vProjIn39(vararg v: Number) = 1' \
  '    fun <T> vGenPrim39(vararg v: T) = 1' \
  '    fun iifeContraBad39(x: ContraG39<IifeB39>) = 1' \
  '    fun iifeInvBad39(x: InvG39<Number>) = 1' \
  '    fun useTowerPub(c: ValPubCallee39?) = c!!.call(::twPubPick39)' \
  '    fun useTowerProt(c: ValProtCallee39?) = c!!.call(::twProtPick39)' \
  '    fun useProtOnlyVal(c: ProtOnlyVal39): Int {' \
  '        val call: ProtOnlyVal39.((Int) -> Int) -> Int = { f -> f(1) }' \
  '        return c.call(::protOnlyVal39)' \
  '    }' \
  '    fun useCrossGenVal(c: CrossGenCallee39<Int>) = c.call(::cgValPick39)' \
  '    fun useVarargIn(v: Array<in Int>) = vProjIn39(*v)' \
  '    fun useVarargPrim(v: IntArray) = vGenPrim39(*v)' \
  '    fun useIifeContra(b: Boolean, l: CG1_39, r: CG2_39) = iifeContraBad39((loop@{ if (b) return@loop l; r })())' \
  '    fun useIifeInv(b: Boolean, l: IG1_39, r: IG2_39) = iifeInvBad39((loop@{ if (b) return@loop l; r })())' \
  '    fun useOutBox() = outBoxBad39("t")' \
  '}'
git -C "$RB39B" add -A && git -C "$RB39B" commit -qm "b39b"
guard "$RB39B" --strict
W39B=$RC; cp "$TMP/out" "$TMP/w39b_out"
guard "$RB39B" --strict --git-ref HEAD
R39B=$RC; cp "$TMP/out" "$TMP/r39b_out"
cat > "$TMP/b39b_expected" <<EOF
R7 $B39BUSE:25 → $DBGP.twPubPick39
R7 $B39BUSE:26 → $DBGP.twProtPick39
R7 $B39BUSE:29 → $DBGP.protOnlyVal39
R7 $B39BUSE:31 → $DBGP.cgValPick39
R7 $B39BUSE:32 → $DBGP.vProjIn39
R7 $B39BUSE:33 → $DBGP.vGenPrim39
R7 $B39BUSE:34 → $DBGP.iifeContraBad39
R7 $B39BUSE:35 → $DBGP.iifeInvBad39
R7 $B39BUSE:36 → $DBGP.outBoxBad39
EOF
check "B3-B39B 塔序成员函数值/跨文件泛型函数值/vararg投影/逆变与不变LUB/out阻塞精确命中 9 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' _ "$W39B" "$R39B" "$TMP/b39b_expected" "$TMP/w39b_out" "$TMP/r39b_out"

RB39BC=$(new_repo b3b39-tower-vararg-iife-controls)
register "$RB39BC"
kt "$RB39BC" "$DBG" "$DBGP" \
  'fun okVaGenInt39(vararg v: Int?) = 2' \
  'fun okContraC39(x: Any) = 2' \
  'fun okContraNothing39(x: Any) = 2' \
  'fun okIifeOutNum39(x: Any) = 2' \
  'fun okCrossValStr39(x: Int) = 2' \
  'fun okValFallback39(x: Int) = 2'
B39BCTYPES="app/src/main/java/com/saschl/cameragps/debug/TypesB339BC.kt"
kt "$RB39BC" "$B39BCTYPES" "$DBGP" \
  'class CrossGenStrCallee39<T>(v: T) { val call: ((T) -> Int) -> Int = { f -> f(v) } }'
B39BCUSE="app/src/main/java/com/saschl/cameragps/debug/UseB339BC.kt"
kt "$RB39BC" "$B39BCUSE" "$DBGP" \
  'open class VaParent39C<T> { fun okVaGenInt39(vararg v: T) = 1 }' \
  'open class IifeBC39' \
  'class IifeCC39 : IifeBC39()' \
  'interface ContraGC39<in T>' \
  'class CG1C_39 : ContraGC39<IifeBC39>' \
  'class CG2C_39 : ContraGC39<IifeCC39>' \
  'interface InvGC39<T>' \
  'class IG1C_39 : InvGC39<Int>' \
  'class IG2C_39 : InvGC39<Double>' \
  'class ValFallbackCallee39 {' \
  '    public val call: ((String) -> Int) -> Int = { it("x") }' \
  '    fun call(a: Int, b: Int) = a + b' \
  '}' \
  'private fun okCrossValStr39(x: String) = 1' \
  'private fun okValFallback39(x: String) = 1' \
  'class HostB339BC : VaParent39C<Int>() {' \
  '    fun okContraC39(x: ContraGC39<IifeCC39>) = 1' \
  '    fun okContraNothing39(x: ContraGC39<Nothing>) = 1' \
  '    fun okIifeOutNum39(x: InvGC39<out Number>) = 1' \
  '    fun useVaGenInt(v: Array<out Int>) = okVaGenInt39(*v)' \
  '    fun useContraC(b: Boolean, l: CG1C_39, r: CG2C_39) = okContraC39((loop@{ if (b) return@loop l; r })())' \
  '    fun useContraN(b: Boolean, l: CG1C_39, r: CG2C_39) = okContraNothing39((loop@{ if (b) return@loop l; r })())' \
  '    fun useOutNum(b: Boolean, l: IG1C_39, r: IG2C_39) = okIifeOutNum39((loop@{ if (b) return@loop l; r })())' \
  '    fun useCrossStr(c: CrossGenStrCallee39<String>) = c.call(::okCrossValStr39)' \
  '    fun useFallback(c: ValFallbackCallee39) = c.call(::okValFallback39)' \
  '}'
git -C "$RB39BC" add -A && git -C "$RB39BC" commit -qm "b39bc"
guard "$RB39BC" --strict
W39BC=$RC
guard "$RB39BC" --strict --git-ref HEAD
R39BC=$RC
check "B3-B39B 对照全放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W39BC" "$R39BC"

check "变异 255a 改动了守卫（_lookup_callee_sigs_at 混同成员方法与函数值塔序）" \
  mutate "$TMP/mut255a" \
  '/def _lookup_callee_sigs_at/,/def _unwrap_paren_callee/s/return _pick_first_tier((fun_sigs, val_sigs, ext_sigs))/return [*fun_sigs, *val_sigs, *ext_sigs]/'
BIN="$TMP/mut255a/architecture_guard.sh" guard "$RB39B" --strict; BIN=
grep -vF ":25 " "$TMP/b39b_expected" > "$TMP/mut255a_expected"
check "变异 255a 被发现：val call 混入 fun call 导致第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut255a_expected" "$TMP/out"

check "变异 255b 改动了守卫（_lookup_declared_member_sigs 撤销跨文件 protected 函数值过滤）" \
  mutate "$TMP/mut255b" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/s/if prot_ok or member_name not in project_types\.get("protected_value_members", {})\.get(cname, ()):/if True:/'
BIN="$TMP/mut255b/architecture_guard.sh" guard "$RB39B" --strict; BIN=
grep -vF ":29 " "$TMP/b39b_expected" > "$TMP/mut255b_expected"
check "变异 255b 被发现：跨文件 protected val call 未拦截导致第 29 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut255b_expected" "$TMP/out"

check "变异 256 改动了守卫（_subst_sig_with_map 丢失泛型类 vararg 装箱表示标记）" \
  mutate "$TMP/mut256" \
  '/def _subst_sig_with_map/,/def _extract_tp_arg_bindings/s/if boxed_varargs:/if False:/'
BIN="$TMP/mut256/architecture_guard.sh" guard "$RB39BC" --strict; BIN=
check "变异 256 被发现：Parent<Int> 继承 vararg T 退化为原始 IntArray 误报" out_has "R7 $B39BCUSE:21 → $DBGP.okVaGenInt39"

check "变异 257 改动了守卫（_compute_common_super_key 撤销逆变泛型参数下界合并）" \
  mutate "$TMP/mut257" \
  '/def _compute_common_super_key/,/def _infer_ctor_or_object_rhs_key/s/elif (dvar == "in"/elif (False/'
BIN="$TMP/mut257/architecture_guard.sh" guard "$RB39BC" --strict; BIN=
{ echo "R7 $B39BCUSE:22 → $DBGP.okContraC39"
  echo "R7 $B39BCUSE:23 → $DBGP.okContraNothing39"
} > "$TMP/mut257_expected"
check "变异 257 被发现：ContraG<IifeBC39> 与 ContraG<IifeCC39> 第 22/23 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut257_expected" "$TMP/out"

check "变异 258a 改动了守卫（crossfile-value-nosubst：跨文件成员函数值撤销实参替换）" \
  mutate "$TMP/mut258a" \
  '/def _lookup_declared_member_sigs/,/^def _type_args_compatible/{/vm_t = project_types\.get("value_member_types", {})\.get(cname/,/return fun_sigs/s/sub_vs = _subst_sig_with_map(vs, subst) if subst else vs/sub_vs = vs/;}'
BIN="$TMP/mut258a/architecture_guard.sh" guard "$RB39B" --strict; BIN=
grep -vF ":31 " "$TMP/b39b_expected" > "$TMP/mut258a_expected"
check "变异 258a 被发现：CrossGenCallee39<Int>.call(::cgValPick39) 第 31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut258a_expected" "$TMP/out"

check "变异 258b 改动了守卫（generic-lub-drop-recursion：关闭泛型公共参数递归合并）" \
  mutate "$TMP/mut258b" \
  '/def _compute_common_super_key/,/def _infer_ctor_or_object_rhs_key/s/elif _depth < 2 and /elif False and _depth < 2 and /'
BIN="$TMP/mut258b/architecture_guard.sh" guard "$RB39BC" --strict; BIN=
check "变异 258b 被发现：InvG39<out Number> 公共超类型退化第 24 行误报" out_has "R7 $B39BCUSE:24 → $DBGP.okIifeOutNum39"

check "变异 258c 改动了守卫（out-unblocks-input：out 投影不再拦截输入槽位替换）" \
  mutate "$TMP/mut258c" \
  '/def _subst_sig_with_map/,/def _extract_tp_arg_bindings/s/if proj in ("\*", "out")}/if proj in ("*",)}/'
BIN="$TMP/mut258c/architecture_guard.sh" guard "$RB39B" --strict; BIN=
grep -vF ":36 " "$TMP/b39b_expected" > "$TMP/mut258c_expected"
check "变异 258c 被发现：OutBox39<out String> 第 36 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut258c_expected" "$TMP/out"

check "变异 258d 改动了守卫（vararg-ignore-in：_vararg_array_compatible 放行 Array<in Int>）" \
  mutate "$TMP/mut258d" \
  '/def _vararg_array_compatible/,/def _matches_sig/s/if aa\[0\]\[0\] in ("\*", "in") or aa\[0\]\[1\] is None:/if aa[0][0] in ("*",) or aa[0][1] is None:/'
BIN="$TMP/mut258d/architecture_guard.sh" guard "$RB39B" --strict; BIN=
grep -vF ":32 " "$TMP/b39b_expected" > "$TMP/mut258d_expected"
check "变异 258d 被发现：vProjIn39(*Array<in Int>) 第 32 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut258d_expected" "$TMP/out"

RB40A=$(new_repo b3b40-a)
register "$RB40A"
kt "$RB40A" "$DBG" "$DBGP" \
  'fun namedExtPick40(x: String) = 2' \
  'fun fNarrowWrong40(x: String) = 2' \
  'fun fBoundBad40(x: String) = 2' \
  'fun ctorDepCross40(x: String) = 2' \
  'fun ctorDepLoc40(x: String) = 2' \
  'fun ctorDepInf40(x: String) = 2' \
  'fun ctorExpDir40(x: String) = 2' \
  'fun ctorGenPrim40(x: String) = 2' \
  'fun witBad40(x: Any) = 2' \
  'fun tierPick40(x: Int) = 2' \
  'fun lubPick40(x: Any) = 2' \
  'fun pickCrossNoBody40(x: String) = 2' \
  'fun pickLocNoBody40(x: String) = 2' \
  'fun <T> witExpFail40(x: T) = 2'
kt "$RB40A" "app/src/main/java/com/saschl/cameragps/debug/TypesB340A.kt" "$DBGP" \
  'class Wrong40' \
  'class NamedRec40' \
  'open class NamedParent40 {' \
  '  companion object Factory {' \
  '    protected @JvmStatic operator fun NamedRec40.invoke(x: String) = 1' \
  '  }' \
  '}' \
  'class FactoryGenBound40 private constructor() {' \
  '  companion object {' \
  '    operator fun <T : Number> invoke(x: String): (String) -> Int = { 1 }' \
  '    operator fun <T : CharSequence> invoke(x: Any): Wrong40 = Wrong40()' \
  '  }' \
  '}' \
  'class CtorDepCross40<T, U : T>(x: U) {' \
  '  operator fun invoke(s: String) = 1' \
  '  companion object { operator fun <T, U> invoke(x: String): Wrong40 = Wrong40() }' \
  '}' \
  'open class NoBodyParent40<T>(val pickCrossNoBody40: (T) -> Int = { 1 })'
B40AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB340A.kt"
kt "$RB40A" "$B40AUSE" "$DBGP" \
  'class NamedUnrelated40 { val namedExtPick40 = NamedRec40(); fun bad() = namedExtPick40("x") }' \
  'class FactoryNW40 private constructor() { companion object { operator fun invoke(x: Any): (String) -> Int = { 1 }; operator fun invoke(x: String): Wrong40 = Wrong40() } }' \
  'fun useFacNW40(): Int { val fNarrowWrong40 = FactoryNW40("x"); return fNarrowWrong40("x") }' \
  'fun useFacBound40(): Int { val fBoundBad40 = FactoryGenBound40<String>("x"); return fBoundBad40("x") }' \
  'fun useCtorDepCross40(): Int { val ctorDepCross40 = CtorDepCross40<Int, String>("x"); return ctorDepCross40("x") }' \
  'class CtorDepLoc40<T, U : T>(x: U) { operator fun invoke(s: String) = 1; companion object { operator fun <T, U> invoke(x: String): Wrong40 = Wrong40() } }' \
  'fun useCtorDepLoc40(): Int { val ctorDepLoc40 = CtorDepLoc40<Int, String>("x"); return ctorDepLoc40("x") }' \
  'class CtorDepInf40<T, U : T>(a: T, x: U) { operator fun invoke(x: Int) = 1; companion object { operator fun invoke(a: Int, x: String): (String) -> Int = { 1 } } }' \
  'fun useCtorDepInf40(): Int { val ctorDepInf40 = CtorDepInf40(1, "x"); return ctorDepInf40("x") }' \
  'class CtorExpDir40<T : Number>(x: String) { operator fun invoke(s: String) = 1; companion object { operator fun <T> invoke(x: String): Wrong40 = Wrong40() } }' \
  'fun useCtorExpDir40(): Int { val ctorExpDir40 = CtorExpDir40<String>("x"); return ctorExpDir40("x") }' \
  'class CtorGenPrim40<T>(vararg vals: T) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(vararg vals: Int): Unit = Unit } }' \
  'fun useCtorGenPrim40(v: IntArray): Int { val ctorGenPrim40 = CtorGenPrim40(*v); return ctorGenPrim40("x") }' \
  'interface Wit40<T>; open class WitBadBase40 : Wit40<String>; class WitBadChild40 : WitBadBase40()' \
  'class WitBox40 { operator fun <T : Wit40<T>> invoke(x: T) = 1 }' \
  'fun useWitBad40(x: WitBadChild40): Int { val witBad40 = WitBox40(); return witBad40(x) }' \
  'class TierCallee40 { fun call(a: (Int) -> Int, b: (Int) -> Int) = 1; val call: ((String) -> Int, (String) -> Int) -> Int = { _, _ -> 1 } }' \
  'private fun tierPick40(x: String) = 1; fun onlyInt40(x: Int) = 1' \
  'fun useTierCtrl40(c: TierCallee40) = c.call(::tierPick40, ::onlyInt40)' \
  'interface LubL40; interface LubR40; interface LubBoth40 : LubL40, LubR40; class Contra40<in T>' \
  'class LubHost40 { fun lubPick40(x: Contra40<LubL40>) = 1; fun use(f: Boolean) = lubPick40({ if (f) Contra40<LubL40>() else Contra40<LubR40>() }()) }' \
  'class NoBodyChildInt40 : NoBodyParent40<Int>() { fun bad() = pickCrossNoBody40("x") }' \
  'open class LocalNoBody40<T>(val pickLocNoBody40: (T) -> Int = { 1 })' \
  'class LocalNoBodyInt40 : LocalNoBody40<Int>() { fun bad() = pickLocNoBody40("x") }' \
  'open class WitExpOkBase40 : Wit40<WitExpOkBase40>; class WitExpOkChild40 : WitExpOkBase40()' \
  'fun useWitExpFail40(x: WitExpOkChild40): Int { val witExpFail40 = WitBox40(); return witExpFail40<WitExpOkChild40>(x) }'
guard "$RB40A" --strict; W40A=$RC; cp "$TMP/out" "$TMP/w40a_out"
commit "$RB40A" "fixture b3b40-a"
{ echo "R7 $B40AUSE:2 → $DBGP.namedExtPick40"
  echo "R7 $B40AUSE:4 → $DBGP.fNarrowWrong40"
  echo "R7 $B40AUSE:5 → $DBGP.fBoundBad40"
  echo "R7 $B40AUSE:6 → $DBGP.ctorDepCross40"
  echo "R7 $B40AUSE:8 → $DBGP.ctorDepLoc40"
  echo "R7 $B40AUSE:10 → $DBGP.ctorDepInf40"
  echo "R7 $B40AUSE:12 → $DBGP.ctorExpDir40"
  echo "R7 $B40AUSE:14 → $DBGP.ctorGenPrim40"
  echo "R7 $B40AUSE:17 → $DBGP.witBad40"
  echo "R7 $B40AUSE:20 → $DBGP.tierPick40"
  echo "R7 $B40AUSE:22 → $DBGP.lubPick40"
  echo "R7 $B40AUSE:23 → $DBGP.pickCrossNoBody40"
  echo "R7 $B40AUSE:25 → $DBGP.pickLocNoBody40"
  echo "R7 $B40AUSE:27 → $DBGP.witExpFail40"
} > "$TMP/b40a_expected"
guard "$RB40A" --strict --git-ref HEAD
R40A=$RC; cp "$TMP/out" "$TMP/r40a_out"
check "B3-B40A 命名伴生/工厂特异性与显式上界/构造依赖上界与vararg/自引用与显式约束/选层/逆变交集/无体属性精确命中 14 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W40A" "$R40A" "$TMP/b40a_expected" "$TMP/w40a_out" "$TMP/r40a_out"

RB40AC=$(new_repo b3b40-controls)
register "$RB40AC"
kt "$RB40AC" "$DBG" "$DBGP" \
  'fun namedExtPick40(x: String) = 2' \
  'fun fWideFirst40(x: String) = 2' \
  'fun fBoundGood40(x: String) = 2' \
  'fun ctorDepCrossOk40(x: String) = 2' \
  'fun ctorExpDirOk40(x: String) = 2' \
  'fun ctorGenPrimOk40(x: String) = 2' \
  'fun witInfOk40(x: Any) = 2' \
  'fun witExpOk40(x: Any) = 2' \
  'fun tierPick40(x: Int) = 2' \
  'fun missPick40(x: Boolean) = 2' \
  'fun lubBoth40(x: Any) = 2' \
  'fun pickCrossNoBody40(x: String) = 2' \
  'fun pickLocNoBody40(x: String) = 2'
kt "$RB40AC" "app/src/main/java/com/saschl/cameragps/debug/TypesB340AC.kt" "$DBGP" \
  'class Wrong40' \
  'class NamedRec40' \
  'open class NamedParent40 {' \
  '  companion object Factory {' \
  '    protected @JvmStatic operator fun NamedRec40.invoke(x: String) = 1' \
  '  }' \
  '}' \
  'class FactoryGenBound40 private constructor() {' \
  '  companion object {' \
  '    operator fun <T : Number> invoke(x: String): (String) -> Int = { 1 }' \
  '    operator fun <T : CharSequence> invoke(x: Any): Wrong40 = Wrong40()' \
  '  }' \
  '}' \
  'class CtorDepCross40<T, U : T>(x: U) {' \
  '  operator fun invoke(s: String) = 1' \
  '  companion object { operator fun <T, U> invoke(x: String): Wrong40 = Wrong40() }' \
  '}' \
  'open class NoBodyParent40<T>(val pickCrossNoBody40: (T) -> Int = { 1 })'
B40ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB340AC.kt"
kt "$RB40AC" "$B40ACUSE" "$DBGP" \
  'class NamedChild40 : NamedParent40() { val namedExtPick40 = NamedRec40(); fun ok() = namedExtPick40("x") }' \
  'class FactoryWF40 private constructor() { companion object { operator fun invoke(x: Any): Wrong40 = Wrong40(); operator fun invoke(x: String): (String) -> Int = { 1 } } }' \
  'fun useFacWF40(): Int { val fWideFirst40 = FactoryWF40("x"); return fWideFirst40("x") }' \
  'fun useFacBoundOk40(): Int { val fBoundGood40 = FactoryGenBound40<Int>("x"); return fBoundGood40("x") }' \
  'fun useCtorDepCrossOk40(): Int { val ctorDepCrossOk40 = CtorDepCross40<CharSequence, String>("x"); return ctorDepCrossOk40("x") }' \
  'class CtorExpDir40<T : Number>(x: String) { operator fun invoke(s: String) = 1; companion object { operator fun <T> invoke(x: String): Wrong40 = Wrong40() } }' \
  'fun useCtorExpDirOk40(): Int { val ctorExpDirOk40 = CtorExpDir40<Int>("x"); return ctorExpDirOk40("x") }' \
  'class CtorGenPrim40<T>(vararg vals: T) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(vararg vals: Int): Unit = Unit } }' \
  'fun useCtorGenPrimOk40(v: Array<Int>): Int { val ctorGenPrimOk40 = CtorGenPrim40(*v); return ctorGenPrimOk40("x") }' \
  'interface Wit40<T>; open class WitOkBase40 : Wit40<WitOkBase40>; class WitOkChild40 : WitOkBase40()' \
  'class WitBox40 { operator fun <T : Wit40<T>> invoke(x: T) = 1 }' \
  'fun useWitInfOk40(x: WitOkChild40): Int { val witInfOk40 = WitBox40(); return witInfOk40(x) }' \
  'fun useWitExpOk40(x: WitOkChild40): Int { val witExpOk40 = WitBox40(); return witExpOk40<WitOkBase40>(x) }' \
  'class TierCallee40 { fun call(a: (Int) -> Int, b: (Int) -> Int) = 1; val call: ((String) -> Int, (String) -> Int) -> Int = { _, _ -> 1 } }' \
  'private fun tierPick40(x: String) = 1; fun onlyString40(x: String) = 1' \
  'fun useTierOk40(c: TierCallee40) = c.call(::tierPick40, ::onlyString40)' \
  'class TierMiss40 { fun call(a: (Int) -> Int) = 1; val call: ((String) -> Int) -> Int = { 1 } }' \
  'private fun missPick40(x: String) = 1' \
  'fun useTierMiss40(c: TierMiss40) = c.call(::missPick40)' \
  'interface LubL40; interface LubR40; interface LubBoth40 : LubL40, LubR40; class Contra40<in T>' \
  'class LubHost40 { fun lubBoth40(x: Contra40<LubBoth40>) = 1; fun use(f: Boolean) = lubBoth40({ if (f) Contra40<LubL40>() else Contra40<LubR40>() }()) }' \
  'class NoBodyChildStr40 : NoBodyParent40<String>() { fun ok() = pickCrossNoBody40("x") }' \
  'open class LocalNoBody40<T>(val pickLocNoBody40: (T) -> Int = { 1 })' \
  'class LocalNoBodyStr40 : LocalNoBody40<String>() { fun ok() = pickLocNoBody40("x") }'
guard "$RB40AC" --strict; W40AC=$RC
commit "$RB40AC" "fixture b3b40-controls"
guard "$RB40AC" --strict --git-ref HEAD; R40AC=$RC
check "B3-B40 正向对照全部放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W40AC" "$R40AC"

check "变异 259a 改动了守卫（_inherited_member_cands 同文件裸继承成员函数值撤销实参替换）" \
  mutate "$TMP/mut259a" \
  '/def _inherited_member_cands/,/elif project_types:/s/sub_vs = _subst_sig(vs, c_pnames, inst_args)/sub_vs = vs/'
BIN="$TMP/mut259a/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vF ":25 " "$TMP/b40a_expected" > "$TMP/mut259a_expected"
check "变异 259a 被发现：LocalNoBody40<Int> 同文件裸调用 pickLocNoBody40 第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut259a_expected" "$TMP/out"

check "变异 259b 改动了守卫（_inherited_member_cands 跨文件裸继承成员函数值撤销实参替换）" \
  mutate "$TMP/mut259b" \
  '/def _inherited_member_cands/,/def _classify_value_binding/{/elif project_types:/,/def _classify_value_binding/s/sub_vs = _subst_sig(vs, c_pnames, inst_args)/sub_vs = vs/;}'
BIN="$TMP/mut259b/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vF ":23 " "$TMP/b40a_expected" > "$TMP/mut259b_expected"
check "变异 259b 被发现：NoBodyParent40<Int> 跨文件裸调用 pickCrossNoBody40 第 23 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut259b_expected" "$TMP/out"

check "变异 260a 改动了守卫（_active_ext_invoke_sigs 跨文件伴生扩展硬编码 Companion）" \
  mutate "$TMP/mut260a" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/comp_c = comp_canon_map\.get(anc_c)/comp_c = f"{anc_c}.Companion"/'
BIN="$TMP/mut260a/architecture_guard.sh" guard "$RB40AC" --strict; BIN=
check "变异 260a 被发现：跨文件 companion object Factory 第 2 行误报" out_has "R7 $B40ACUSE:2 → $DBGP.namedExtPick40"

check "变异 260b 改动了守卫（_infer_ctor_or_object_rhs_key 伴生工厂回退按声明次序取首项）" \
  mutate "$TMP/mut260b" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/win_sig = _pick_most_specific_sig(matched_comp, fake_call, compat_fn=ctor_compat, match_kw=ctor_match_kw)/win_sig = matched_comp[0]/'
BIN="$TMP/mut260b/architecture_guard.sh" guard "$RB40AC" --strict; BIN=
check "变异 260b 被发现（对照）：FactoryWF40 宽重载优先返回 Wrong40 第 4 行误报" out_has "R7 $B40ACUSE:4 → $DBGP.fWideFirst40"
BIN="$TMP/mut260b/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vF ":4 " "$TMP/b40a_expected" > "$TMP/mut260b_expected"
check "变异 260b 被发现（正例）：FactoryNW40 窄重载返回 Wrong40 第 4 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260b_expected" "$TMP/out"

check "变异 260c 改动了守卫（_bind_explicit_sig_type_args 跳过显式方法类型参数上界校验）" \
  mutate "$TMP/mut260c" \
  '/def _bind_explicit_sig_type_args/,/def _call_arg_slots/s/for mv in sig\.get("_tp_mvars", ()):/for mv in ():/'
BIN="$TMP/mut260c/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vE ":(5|27) " "$TMP/b40a_expected" > "$TMP/mut260c_expected"
check "变异 260c 被发现：FactoryGenBound40<String> 与 WitBox40<WitExpOkChild40> 第 5/27 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260c_expected" "$TMP/out"

check "变异 260d 改动了守卫（_infer_ctor_or_object_rhs_key 显式类上界未代入同伴类型实参）" \
  mutate "$TMP/mut260d" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/req_b = _subst_type_key(tp_bounds\[idx_b\], tp_subst)/req_b = tp_bounds[idx_b]/'
BIN="$TMP/mut260d/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vE ":(6|8) " "$TMP/b40a_expected" > "$TMP/mut260d_expected"
check "变异 260d 被发现：CtorDepCross40 与 CtorDepLoc40 <Int, String> 第 6/8 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260d_expected" "$TMP/out"

check "变异 260e 改动了守卫（_infer_ctor_or_object_rhs_key 跳过显式直接类上界检查）" \
  mutate "$TMP/mut260e" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if not ctor_compat(ak, req_b):/if False:/'
BIN="$TMP/mut260e/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vE ":(6|8|12) " "$TMP/b40a_expected" > "$TMP/mut260e_expected"
check "变异 260e 被发现：CtorDepCross40/CtorDepLoc40/CtorExpDir40<String> 第 6/8/12 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260e_expected" "$TMP/out"

check "变异 260f 改动了守卫（_infer_ctor_or_object_rhs_key 遮蔽泛型构造 vararg 丢失装箱形状）" \
  mutate "$TMP/mut260f" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if boxed_slots:/if False:/'
BIN="$TMP/mut260f/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vF ":14 " "$TMP/b40a_expected" > "$TMP/mut260f_expected"
check "变异 260f 被发现：CtorGenPrim40(*IntArray) 第 14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260f_expected" "$TMP/out"

check "变异 260g 改动了守卫（_arg_shape_compatible 撤销自引用上界超类型见证枚举）" \
  mutate "$TMP/mut260g" \
  '/def _arg_shape_compatible/,/def _vararg_array_compatible/s/if repl_k is not None and _bounds_has_mvar_ref(bounds_tuple, tp_n):/if False:/'
BIN="$TMP/mut260g/architecture_guard.sh" guard "$RB40AC" --strict; BIN=
check "变异 260g 被发现：WitBox40()(WitOkChild40) 第 13 行误报" out_has "R7 $B40ACUSE:13 → $DBGP.witInfOk40"

check "变异 260h 改动了守卫（_parse_call_site 撤销方法调用显式类型实参解析）" \
  mutate "$TMP/mut260h" \
  '/def _parse_call_site/,/^_NON_FUNCTION_BUILTIN_TYPES/s/if resolve_type_fn is not None:/if False:/'
BIN="$TMP/mut260h/architecture_guard.sh" guard "$RB40A" --strict; BIN=
grep -vF ":27 " "$TMP/b40a_expected" > "$TMP/mut260h_expected"
check "变异 260h 被发现：WitBox40()<WitExpOkChild40>(x) 显式约束校验失效第 27 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260h_expected" "$TMP/out"

check "变异 260i 改动了守卫（_arg_shape_compatible 撤销 callable reference 目标重载适用性检查）" \
  mutate "$TMP/mut260i" \
  '/def _arg_shape_compatible/,/def _vararg_array_compatible/s/if lit_kind is not None and param_type\[0\] in ("fn", "suspend_fn"):/if False:/'
BIN="$TMP/mut260i/architecture_guard.sh" guard "$RB40AC" --strict; BIN=
{ echo "R7 $B40ACUSE:17 → $DBGP.tierPick40"
  echo "R7 $B40ACUSE:20 → $DBGP.missPick40"
} > "$TMP/mut260i_expected"
check "变异 260i 被发现：TierCallee40 与 TierMiss40 选错层第 17/20 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260i_expected" "$TMP/out"

check "变异 260j 改动了守卫（_compute_common_super_key 逆变列无公共子类型时丢失接口交集）" \
  mutate "$TMP/mut260j" \
  '/def _compute_common_super_key/,/def _infer_ctor_or_object_rhs_key/s/elif uniq_aks:/elif False:/'
BIN="$TMP/mut260j/architecture_guard.sh" guard "$RB40AC" --strict; BIN=
check "变异 260j 被发现：Contra40<LubBoth40> 第 22 行误报" out_has "R7 $B40ACUSE:22 → $DBGP.lubBoth40"

check "变异 260k 改动了守卫（parse_declarations 撤销无类体主构造器函数值成员登记）" \
  mutate "$TMP/mut260k" \
  '/def parse_declarations/,/def debug_only_symbols/{/mark_decl_stmt_end(header_end)/,/if parent_brace is not None and can_instantiate:/s/if ctor_props:/if False:/;}'
BIN="$TMP/mut260k/architecture_guard.sh" guard "$RB40AC" --strict; BIN=
{ echo "R7 $B40ACUSE:23 → $DBGP.pickCrossNoBody40"
  echo "R7 $B40ACUSE:25 → $DBGP.pickLocNoBody40"
} > "$TMP/mut260k_expected"
check "变异 260k 被发现：跨文件与同文件无体父类构造属性 第 23/25 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut260k_expected" "$TMP/out"

RB41A=$(new_repo b3b41-a)
register "$RB41A"
kt "$RB41A" "$DBG" "$DBGP" \
  'fun facLit41(x: String) = 2' \
  'fun facImp41(x: String) = 2' \
  'fun ctorSelfBad41(x: String) = 2' \
  'fun ctorNestedBad41(x: String) = 2' \
  'fun twoWit41(a: Any, b: Any) = 2' \
  'fun tpPick41(x: Int) = 2' \
  'fun bpPick41(x: Int) = 2' \
  'fun bmPick41(x: Int) = 2' \
  'fun irPick41(x: Int) = 2' \
  'fun spPick41(x: Int) = 2' \
  'fun scPick41(x: Int) = 2'
B41AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB341A.kt"
kt "$RB41A" "$B41AUSE" "$DBGP" \
  'class Wrong41' \
  'class FacLit41 private constructor() { companion object { operator fun invoke(x: Long): (String) -> Int = { 1 }; operator fun invoke(x: Int): Wrong41 = Wrong41() } }' \
  'fun useFacLit41(): Int { val facLit41 = FacLit41(1); return facLit41("x") }' \
  'class FacImp41 private constructor() { companion object { operator fun <T> invoke(x: T): (T) -> Int = { 1 } } }' \
  'fun useFacImp41(): Int { val facImp41 = FacImp41(1); return facImp41("x") }' \
  'interface Wit41<T>; open class WitBadBase41 : Wit41<String>; class WitBadChild41 : WitBadBase41()' \
  'class CtorSelfBad41<T : Wit41<T>>(x: T) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(x: Any): Unit = Unit } }' \
  'fun useCtorSelfBad41(x: WitBadChild41): Int { val ctorSelfBad41 = CtorSelfBad41(x); return ctorSelfBad41("x") }' \
  'class CtorNestedBad41<T : Number, U : List<T>>(a: T, b: U) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: List<String>): Unit = Unit } }' \
  'fun useCtorNestedBad41(x: List<String>): Int { val ctorNestedBad41 = CtorNestedBad41(1, x); return ctorNestedBad41("x") }' \
  'open class WitA41 : Wit41<WitA41>; class WitA241 : WitA41(); class WitB41 : Wit41<WitB41>' \
  'class TwoWitBox41 { operator fun <T : Wit41<T>> invoke(a: T, b: T) = 1 }' \
  'fun useTwoWit41(a: WitA241, b: WitB41): Int { val twoWit41 = TwoWitBox41(); return twoWit41(a, b) }' \
  'class TierCallee41A { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'private fun tpPick41(x: String) = 1; private val labelProp41: String = "s"' \
  'fun usePropMiss41(c: TierCallee41A) = c.call(::tpPick41, ::labelProp41)' \
  'class LblProp41(val lbl41: String); private fun bpPick41(x: String) = 1' \
  'fun useBoundPropMiss41(c: TierCallee41A, l: LblProp41) = c.call(::bpPick41, l::lbl41)' \
  'class LblFun41 { fun lblFun41(): String = "s" }; private fun bmPick41(x: String) = 1' \
  'fun useBoundFunMiss41(c: TierCallee41A, l: LblFun41) = c.call(::bmPick41, l::lblFun41)' \
  'private fun infRet41() = "s"; private fun irPick41(x: String) = 1' \
  'fun useInfRetMiss41(c: TierCallee41A) = c.call(::irPick41, ::infRet41)' \
  'class TierCalleeSusp41A { fun call(a: (String) -> Int, b: () -> String) = 1; val call: ((Int) -> Int, suspend () -> String) -> Int = { _, _ -> 1 } }' \
  'private suspend fun suspLbl41(): String = "s"; private fun spPick41(x: String) = 1' \
  'fun useSuspPlainMiss41(c: TierCalleeSusp41A) = c.call(::spPick41, ::suspLbl41)' \
  'class TierCalleeConv41 { fun call(a: (Int) -> Int, b: suspend () -> String) = 1; val call: ((String) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'private fun plainLbl41(): String = "s"; private fun scPick41(x: String) = 1' \
  'fun useSuspConv41(c: TierCalleeConv41) = c.call(::scPick41, ::plainLbl41)'
guard "$RB41A" --strict; W41A=$RC; cp "$TMP/out" "$TMP/w41a_out"
commit "$RB41A" "fixture b3b41-a"
{ echo "R7 $B41AUSE:4 → $DBGP.facLit41"
  echo "R7 $B41AUSE:6 → $DBGP.facImp41"
  echo "R7 $B41AUSE:9 → $DBGP.ctorSelfBad41"
  echo "R7 $B41AUSE:11 → $DBGP.ctorNestedBad41"
  echo "R7 $B41AUSE:14 → $DBGP.twoWit41"
  echo "R7 $B41AUSE:17 → $DBGP.tpPick41"
  echo "R7 $B41AUSE:19 → $DBGP.bpPick41"
  echo "R7 $B41AUSE:21 → $DBGP.bmPick41"
  echo "R7 $B41AUSE:23 → $DBGP.irPick41"
  echo "R7 $B41AUSE:26 → $DBGP.spPick41"
  echo "R7 $B41AUSE:29 → $DBGP.scPick41"
} > "$TMP/b41a_expected"
guard "$RB41A" --strict --git-ref HEAD
R41A=$RC; cp "$TMP/out" "$TMP/r41a_out"
check "B3-B41A 工厂字面量与推断返回/双实参见证/属性与绑定引用及表达式与suspend引用精确命中 11 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W41A" "$R41A" "$TMP/b41a_expected" "$TMP/w41a_out" "$TMP/r41a_out"

RB41AC=$(new_repo b3b41-controls)
register "$RB41AC"
kt "$RB41AC" "$DBG" "$DBGP" \
  'fun facLitOk41(x: String) = 2' \
  'fun facImpOk41(x: Int) = 2' \
  'fun ctorSelfOk41(x: String) = 2' \
  'fun ctorNestedOk41(x: String) = 2' \
  'fun twoWitOk41(a: Any, b: Any) = 2' \
  'fun tpPick41(x: Int) = 2' \
  'fun spPick41(x: Int) = 2'
B41ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB341AC.kt"
kt "$RB41AC" "$B41ACUSE" "$DBGP" \
  'class Wrong41' \
  'class FacLit41 private constructor() { companion object { operator fun invoke(x: Long): (String) -> Int = { 1 }; operator fun invoke(x: Int): Wrong41 = Wrong41() } }' \
  'fun useFacLitOk41(): Int { val facLitOk41 = FacLit41(1L); return facLitOk41("x") }' \
  'class FacImp41 private constructor() { companion object { operator fun <T> invoke(x: T): (T) -> Int = { 1 } } }' \
  'fun useFacImpOk41(): Int { val facImpOk41 = FacImp41(1); return facImpOk41(2) }' \
  'interface Wit41<T>; open class WitOkBase41 : Wit41<WitOkBase41>; class WitOkChild41 : WitOkBase41()' \
  'class CtorSelfOk41<T : Wit41<T>>(x: T) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(x: Any): Unit = Unit } }' \
  'fun useCtorSelfOk41(x: WitOkChild41): Int { val ctorSelfOk41 = CtorSelfOk41(x); return ctorSelfOk41("x") }' \
  'class CtorNestedOk41<T, U : List<T>>(a: T, b: U) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: List<String>): Unit = Unit } }' \
  'fun useCtorNestedOk41(x: List<String>): Int { val ctorNestedOk41 = CtorNestedOk41(1, x); return ctorNestedOk41("x") }' \
  'class TwoWitBox41 { operator fun <T : Wit41<T>> invoke(a: T, b: T) = 1 }' \
  'fun useTwoWitOk41(a: WitOkChild41, b: WitOkBase41): Int { val twoWitOk41 = TwoWitBox41(); return twoWitOk41(a, b) }' \
  'class TierCallee41C { fun call(a: (Int) -> Int, b: () -> Int) = 1; val call: ((String) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'private fun tpPick41(x: String) = 1; private val labelProp41: String = "s"' \
  'fun usePropOk41(c: TierCallee41C) = c.call(::tpPick41, ::labelProp41)' \
  'class TierCalleeSusp41C { fun call(a: (Int) -> Int, b: () -> String) = 1; val call: ((String) -> Int, suspend () -> String) -> Int = { _, _ -> 1 } }' \
  'private suspend fun suspLbl41(): String = "s"; private fun spPick41(x: String) = 1' \
  'fun useSuspPlainOk41(c: TierCalleeSusp41C) = c.call(::spPick41, ::suspLbl41)'
guard "$RB41AC" --strict; W41AC=$RC
commit "$RB41AC" "fixture b3b41-controls"
guard "$RB41AC" --strict --git-ref HEAD; R41AC=$RC
check "B3-B41 正向对照全部放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W41AC" "$R41AC"

check "变异 261a 改动了守卫（_scalar_literal_le 撤销数值字面量特化次序）" \
  mutate "$TMP/mut261a" \
  '/def _scalar_literal_le/,/def _subst_mvar_map/s/dn = _default_scalar_type_name(lit_kind)/return False/'
BIN="$TMP/mut261a/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vF ":4 " "$TMP/b41a_expected" > "$TMP/mut261a_expected"
check "变异 261a 被发现：FacLit41(1) 整数重载漏判第 4 行" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261a_expected" "$TMP/out"

check "变异 261b 改动了守卫（_infer_ctor_or_object_rhs_key 撤销伴生工厂隐式推断实参代入返回类型）" \
  mutate "$TMP/mut261b" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if win_inf or win_contra:/if False:/'
BIN="$TMP/mut261b/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vF ":6 " "$TMP/b41a_expected" > "$TMP/mut261b_expected"
check "变异 261b 被发现：FacImp41(1) 返回 (T)->Int 未绑定 Int 第 6 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261b_expected" "$TMP/out"

check "变异 261c 改动了守卫（_infer_ctor_or_object_rhs_key 撤销构造器自引用类上界见证提升）" \
  mutate "$TMP/mut261c" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if not ctor_compat(resolved_tp\[tp\], req_b) and _key_has_type_name(tb, tp):/if False:/'
BIN="$TMP/mut261c/architecture_guard.sh" guard "$RB41AC" --strict; BIN=
printf 'R7 %s:9 → %s.ctorSelfOk41\n' "$B41ACUSE" "$DBGP" > "$TMP/mut261c_expected"
check "变异 261c 被发现：CtorSelfOk41(WitOkChild41) 精确新增第 9 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261c_expected" "$TMP/out"

check "变异 261d 改动了守卫（_infer_ctor_or_object_rhs_key 撤销构造器嵌套依赖上界外层放宽）" \
  mutate "$TMP/mut261d" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/for tb_item in tb_items:/for tb_item in ():/'
BIN="$TMP/mut261d/architecture_guard.sh" guard "$RB41AC" --strict; BIN=
printf 'R7 %s:11 → %s.ctorNestedOk41\n' "$B41ACUSE" "$DBGP" > "$TMP/mut261d_expected"
check "变异 261d 被发现：CtorNestedOk41(1, List<String>) 精确新增第 11 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261d_expected" "$TMP/out"

check "变异 261e 改动了守卫（_matches_sig 撤销同一自引用泛型形参多实参共用见证检验）" \
  mutate "$TMP/mut261e" \
  '/def _matches_sig/,/def _matches_arity/s/if mvar_bound_args and not exp_targs:/if False:/'
BIN="$TMP/mut261e/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vF ":14 " "$TMP/b41a_expected" > "$TMP/mut261e_expected"
check "变异 261e 被发现：TwoWitBox41(WitA241, WitB41) 第 14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261e_expected" "$TMP/out"

check "变异 261f 改动了守卫（_lookup_callable_ref_cands 仅撤销文件顶层属性引用返回类型采集）" \
  mutate "$TMP/mut261f" \
  '/def _lookup_callable_ref_cands/,/def _unwrap_paren_callee/s/if rname in source\.declarations\.value_member_names\.get(-1, ()):/if False:/'
BIN="$TMP/mut261f/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vF ":17 " "$TMP/b41a_expected" > "$TMP/mut261f_expected"
check "变异 261f 被发现：TierPropertyMiss ::labelProp41 第 17 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261f_expected" "$TMP/out"

check "变异 261g 改动了守卫（_lookup_callable_ref_cands 撤销接收者绑定成员引用分支）" \
  mutate "$TMP/mut261g" \
  '/def _lookup_callable_ref_cands/,/def _unwrap_paren_callee/s/if (ref_hi - 3 > ref_lo and tokens\[ref_hi - 3\]\[0\] == ":"/if (False and tokens[ref_hi - 3][0] == ":"/'
BIN="$TMP/mut261g/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vE ":(19|21) " "$TMP/b41a_expected" > "$TMP/mut261g_expected"
check "变异 261g 被发现：l::lbl41 与 l::lblFun41 第 19/21 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261g_expected" "$TMP/out"

check "变异 261h 改动了守卫（parse_declarations 撤销非扩展函数表达式体标量返回类型推导）" \
  mutate "$TMP/mut261h" \
  '/if not extension and declared is not None:/,/if stack and stack\[-1\] is not None/s/elif sig_tail_end < total and tokens\[sig_tail_end\]\[0\] == "="/elif False and tokens[sig_tail_end][0] == "="/'
BIN="$TMP/mut261h/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vF ":23 " "$TMP/b41a_expected" > "$TMP/mut261h_expected"
check "变异 261h 被发现：private fun infRet41() = \"s\" 第 23 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261h_expected" "$TMP/out"

check "变异 261i 改动了守卫（_callable_matches_expected 放行 suspend 引用进入普通函数槽位）" \
  mutate "$TMP/mut261i" \
  '/^def _callable_matches_expected/,/^def /s/if sig\.get("_is_suspend") and not exp_suspend:/if False:/'
BIN="$TMP/mut261i/architecture_guard.sh" guard "$RB41A" --strict; BIN=
grep -vF ":26 " "$TMP/b41a_expected" > "$TMP/mut261i_expected"
check "变异 261i 被发现（正例）：suspend ::suspLbl41 进入 ()->String 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261i_expected" "$TMP/out"
BIN="$TMP/mut261i/architecture_guard.sh" guard "$RB41AC" --strict; BIN=
printf 'R7 %s:19 → %s.spPick41\n' "$B41ACUSE" "$DBGP" > "$TMP/mut261i_ctrl_expected"
check "变异 261i 被发现（对照）：TierSuspendToPlainReference 精确新增第 19 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut261i_ctrl_expected" "$TMP/out"

RB42A=$(new_repo b3b42-a)
register "$RB42A"
kt "$RB42A" "$DBG" "$DBGP" \
  'fun litBs42(x: String) = 2' \
  'fun litUbs42(x: String) = 2' \
  'fun facMix42(x: String) = 2' \
  'fun facList42(x: String) = 2' \
  'fun facProj42(x: String) = 2' \
  'fun facLam42(x: String) = 2' \
  'fun facTrLam42(x: String) = 2' \
  'fun facBody42(x: String) = 2' \
  'fun facExpLam42(x: String) = 2' \
  'fun ctorInterMiss42(x: String) = 2' \
  'fun witNested42(a: Any, b: Any) = 2' \
  'fun witSpread42(a: Any, vararg b: Any) = 2' \
  'fun witNamedVa42(a: Any, vararg b: Any) = 2' \
  'fun refUnbGen42(x: Int) = 2' \
  'fun refUnbQual42(x: Int) = 2' \
  'fun refComp42(x: Int) = 2' \
  'fun refNestFld42(x: Int) = 2' \
  'fun refBndExt42(x: Int) = 2' \
  'fun refBndExtProp42(x: Int) = 2' \
  'fun refUnbExt42(x: Int) = 2' \
  'fun refThisInh42(x: Int) = 2' \
  'fun refPrivExtFb42(x: Int) = 2' \
  'fun refExpParam42(x: Int) = 2' \
  'fun refExpOrd42(x: Int) = 2' \
  'fun refExpCall42(x: Int) = 2' \
  'fun refLocParam42(x: Int) = 2' \
  'fun refLocExp42(x: Int) = 2' \
  'fun refPlainVarSusp42(x: Int) = 2' \
  'fun refPropSusp42(x: Int) = 2' \
  'fun refImpMem42(x: Int) = 2' \
  'suspend fun privSuspPick42(x: Int) = 2'
B42AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB342A.kt"
kt "$RB42A" "$B42AUSE" "$DBGP" \
  'class Wrong42' \
  'class BoxBs42 private constructor() { companion object { operator fun invoke(x: Byte): (String) -> Int = { 1 }; operator fun invoke(x: Short): Wrong42 = Wrong42() } }' \
  'fun useBs42(): Int { val litBs42 = BoxBs42(1); return litBs42("x") }' \
  'class BoxUbs42 private constructor() { companion object { operator fun invoke(x: UByte): (String) -> Int = { 1 }; operator fun invoke(x: UShort): Wrong42 = Wrong42() } }' \
  'fun useUbs42(): Int { val litUbs42 = BoxUbs42(1u); return litUbs42("x") }' \
  'class BoxMix42 private constructor() { companion object { operator fun <A, B> invoke(a: A, b: B): (B) -> Int = { 1 } } }' \
  'fun useMix42(): Int { val facMix42 = BoxMix42(a = "pad", 1); return facMix42("x") }' \
  'class BoxList42 private constructor() { companion object { operator fun <T> invoke(a: List<T>): (T) -> Int = { 1 } } }' \
  'fun useList42(a: ArrayList<Int>): Int { val facList42 = BoxList42(a); return facList42("x") }' \
  'class BoxProj42 private constructor() { companion object { operator fun <T> invoke(a: MutableList<out T>): (T) -> Int = { 1 } } }' \
  'fun useProj42(a: MutableList<out Int>): Int { val facProj42 = BoxProj42(a); return facProj42("x") }' \
  'class BoxLam42 private constructor() { companion object { operator fun <T> invoke(a: () -> T): (T) -> Int = { 1 } } }' \
  'fun useLam42(): Int { val facLam42 = BoxLam42({ 1 }); return facLam42("x") }' \
  'fun useTrLam42(): Int { val facTrLam42 = BoxLam42 { 1 }; return facTrLam42("x") }' \
  'class BoxBody42 private constructor() { companion object { operator fun <T> invoke(x: T) = x } }' \
  'fun useBody42(): Int { val facBody42 = BoxBody42(1); return facBody42("x") }' \
  'class BoxExpLam42 private constructor() { companion object { operator fun <T> invoke(x: T) = { _: T -> 1 } } }' \
  'fun useExpLam42(): Int { val facExpLam42 = BoxExpLam42(1); return facExpLam42("x") }' \
  'interface Tag42; interface Holder42<out T>; class Both42 : Holder42<String>, Tag42' \
  'class CtorInterMiss42<T : Number, U>(a: T, b: U) where U : Holder42<T>, U : Tag42 { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: Both42): Unit = Unit } }' \
  'fun useCtorInterMiss42(b: Both42): Int { val ctorInterMiss42 = CtorInterMiss42(1, b); return ctorInterMiss42("x") }' \
  'interface Wit42<T>; open class WitBase42 : Wit42<WitBase42>; class WitChild42 : WitBase42(); class WitOther42 : Wit42<WitOther42>; interface Pack42<out T>' \
  'class TwoBox42 { operator fun <T : Wit42<T>> invoke(a: Pack42<T>, b: Pack42<T>) = 1; operator fun <T : Wit42<T>> invoke(vararg a: T) = 1; operator fun <T : Wit42<T>> invoke(a: T, vararg b: T) = 1 }' \
  'fun useWitNested42(a: Pack42<WitChild42>, b: Pack42<WitOther42>): Int { val witNested42 = TwoBox42(); return witNested42(a, b) }' \
  'fun useWitSpread42(a: WitChild42, b: Array<WitOther42>): Int { val witSpread42 = TwoBox42(); return witSpread42(a, *b) }' \
  'fun useWitNamedVa42(a: WitChild42, b: Array<WitOther42>): Int { val witNamedVa42 = TwoBox42(); return witNamedVa42(a = a, b = b) }' \
  'class Tier42A { fun call(a: (String) -> Int, b: (LabelGen42<String>) -> Int) = 1; val call: ((Int) -> Int, (LabelGen42<String>) -> String) -> Int = { _, _ -> 1 } }' \
  'class LabelGen42<T>(val label: T); private fun refUnbGen42(x: String) = 1' \
  'fun useRefUnbGen42(c: Tier42A) = c.call(::refUnbGen42, LabelGen42<String>::label)' \
  'class Tier42B { fun call(a: (String) -> Int, b: (LabelQual42) -> Int) = 1; val call: ((Int) -> Int, (LabelQual42) -> String) -> Int = { _, _ -> 1 } }' \
  'class LabelQual42(val label: String); private fun refUnbQual42(x: String) = 1' \
  'fun useRefUnbQual42(c: Tier42B) = c.call(::refUnbQual42, com.saschl.cameragps.debug.LabelQual42::label)' \
  'class Tier42C { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'class LabelComp42 { companion object { val label = "s" } }; private fun refComp42(x: String) = 1' \
  'fun useRefComp42(c: Tier42C) = c.call(::refComp42, LabelComp42.Companion::label)' \
  'class Wrap42(val inner: LabelQual42); private fun refNestFld42(x: String) = 1' \
  'fun useRefNestFld42(c: Tier42C, w: Wrap42) = c.call(::refNestFld42, w.inner::label)' \
  'class LabelExt42 { private fun privExtFallback(): Int = 1 }; private fun LabelExt42.extFun42(): String = "s"; private val LabelExt42.extProp42: String get() = "s"; private fun LabelExt42.privExtFallback(): String = "s"' \
  'class Tier42D { fun call(a: (String) -> Int, b: (LabelExt42) -> Int) = 1; val call: ((Int) -> Int, (LabelExt42) -> String) -> Int = { _, _ -> 1 } }' \
  'private fun refBndExt42(x: String) = 1; private fun refBndExtProp42(x: String) = 1; private fun refUnbExt42(x: String) = 1; private fun refPrivExtFb42(x: String) = 1' \
  'fun useRefBndExt42(c: Tier42C, l: LabelExt42) = c.call(::refBndExt42, l::extFun42)' \
  'fun useRefBndExtProp42(c: Tier42C, l: LabelExt42) = c.call(::refBndExtProp42, l::extProp42)' \
  'fun useRefUnbExt42(c: Tier42D) = c.call(::refUnbExt42, LabelExt42::extFun42)' \
  'fun useRefPrivExtFb42(c: Tier42C, l: LabelExt42) = c.call(::refPrivExtFb42, l::privExtFallback)' \
  'open class Root42(val label: String); private fun refThisInh42(x: String) = 1' \
  'class ChildThis42 : Root42("s") { fun use(c: Tier42C) = c.call(::refThisInh42, this::label) }' \
  'class Tier42E { fun call(a: (String) -> Int, b: (String) -> Int) = 1; val call: ((Int) -> Int, (String) -> String) -> Int = { _, _ -> 1 } }' \
  'private fun <T> id42(x: T) = x; private fun ord42(x: String) = x; private fun back42(): String = "s"; private fun callRet42() = back42()' \
  'private fun refExpParam42(x: String) = 1; private fun refExpOrd42(x: String) = 1; private fun refExpCall42(x: String) = 1' \
  'fun useRefExpParam42(c: Tier42E) = c.call(::refExpParam42, ::id42)' \
  'fun useRefExpOrd42(c: Tier42E) = c.call(::refExpOrd42, ::ord42)' \
  'fun useRefExpCall42(c: Tier42C) = c.call(::refExpCall42, ::callRet42)' \
  'private fun refLocParam42(x: String) = 1; private fun refLocExp42(x: String) = 1' \
  'fun useRefLocParam42(c: Tier42E): Int { fun loc42(x: String) = x' \
  '  return c.call(::refLocParam42, ::loc42) }' \
  'fun useRefLocExp42(c: Tier42E): Int { fun locExp42(x: String): String = x' \
  '  return c.call(::refLocExp42, ::locExp42) }' \
  'class Tier42S { fun call(a: (String) -> Int, b: suspend () -> Int) = 1; val call: ((Int) -> Int, suspend () -> String) -> Int = { _, _ -> 1 } }' \
  'private val pvSusp42: () -> String = { "s" }; private fun refPlainVarSusp42(x: String) = 1' \
  'fun useRefPlainVarSusp42(c: Tier42S) = c.call(::refPlainVarSusp42, pvSusp42)' \
  'class Tier42PS { fun call(a: (String) -> Int, b: suspend () -> String) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'private val propSusp42: String = "s"; private fun refPropSusp42(x: String) = 1' \
  'fun useRefPropSusp42(c: Tier42PS) = c.call(::refPropSusp42, ::propSusp42)' \
  'private fun refImpMem42(x: String) = 1' \
  'class Mem42(val mprop: String) { fun use(c: Tier42C) = c.call(::refImpMem42, ::mprop) }' \
  'private fun privSuspPick42(x: Number) = 1; fun takeSusp42(cb: suspend (Int) -> Int) = 1' \
  'fun useRefSuspPriv42() = takeSusp42(::privSuspPick42)'
guard "$RB42A" --strict; W42A=$RC; cp "$TMP/out" "$TMP/w42a_out"
commit "$RB42A" "fixture b3b42-a"
{ echo "R7 $B42AUSE:4 → $DBGP.litBs42"
  echo "R7 $B42AUSE:6 → $DBGP.litUbs42"
  echo "R7 $B42AUSE:8 → $DBGP.facMix42"
  echo "R7 $B42AUSE:10 → $DBGP.facList42"
  echo "R7 $B42AUSE:12 → $DBGP.facProj42"
  echo "R7 $B42AUSE:14 → $DBGP.facLam42"
  echo "R7 $B42AUSE:15 → $DBGP.facTrLam42"
  echo "R7 $B42AUSE:17 → $DBGP.facBody42"
  echo "R7 $B42AUSE:19 → $DBGP.facExpLam42"
  echo "R7 $B42AUSE:22 → $DBGP.ctorInterMiss42"
  echo "R7 $B42AUSE:25 → $DBGP.witNested42"
  echo "R7 $B42AUSE:26 → $DBGP.witSpread42"
  echo "R7 $B42AUSE:27 → $DBGP.witNamedVa42"
  echo "R7 $B42AUSE:30 → $DBGP.refUnbGen42"
  echo "R7 $B42AUSE:33 → $DBGP.refUnbQual42"
  echo "R7 $B42AUSE:36 → $DBGP.refComp42"
  echo "R7 $B42AUSE:38 → $DBGP.refNestFld42"
  echo "R7 $B42AUSE:42 → $DBGP.refBndExt42"
  echo "R7 $B42AUSE:43 → $DBGP.refBndExtProp42"
  echo "R7 $B42AUSE:44 → $DBGP.refUnbExt42"
  echo "R7 $B42AUSE:45 → $DBGP.refPrivExtFb42"
  echo "R7 $B42AUSE:47 → $DBGP.refThisInh42"
  echo "R7 $B42AUSE:51 → $DBGP.refExpParam42"
  echo "R7 $B42AUSE:52 → $DBGP.refExpOrd42"
  echo "R7 $B42AUSE:53 → $DBGP.refExpCall42"
  echo "R7 $B42AUSE:56 → $DBGP.refLocParam42"
  echo "R7 $B42AUSE:58 → $DBGP.refLocExp42"
  echo "R7 $B42AUSE:61 → $DBGP.refPlainVarSusp42"
  echo "R7 $B42AUSE:64 → $DBGP.refPropSusp42"
  echo "R7 $B42AUSE:66 → $DBGP.refImpMem42"
  echo "R7 $B42AUSE:68 → $DBGP.privSuspPick42"
} > "$TMP/b42a_expected"
guard "$RB42A" --strict --git-ref HEAD
R42A=$RC; cp "$TMP/out" "$TMP/r42a_out"
check "B3-B42A 成对字面量/混合命名与集合Lambda工厂/投影交集上界/嵌套展开见证/全场景callable_ref与suspend转换精确命中 31 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W42A" "$R42A" "$TMP/b42a_expected" "$TMP/w42a_out" "$TMP/r42a_out"

RB42AC=$(new_repo b3b42-controls)
register "$RB42AC"
kt "$RB42AC" "$DBG" "$DBGP" \
  'fun litBsOk42(x: String) = 2' \
  'fun litBsRevOk42(x: String) = 2' \
  'fun litNullBsOk42(x: String) = 2' \
  'fun litNegBsOk42(x: String) = 2' \
  'fun litUbsOk42(x: String) = 2' \
  'fun litUbsRevOk42(x: String) = 2' \
  'fun facMixOk42(x: String) = 2' \
  'fun facSelfOk42(x: Base42) = 2' \
  'fun ctorProjOk42(x: String) = 2' \
  'fun ctorInterOk42(x: String) = 2' \
  'fun witNestedOk42(a: Any, b: Any) = 2' \
  'suspend fun privSuspOk42(x: Int) = 2'
B42ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB342AC.kt"
kt "$RB42AC" "$B42ACUSE" "$DBGP" \
  'class Wrong42; open class Base42' \
  'class BoxBsOk42 private constructor() { companion object { operator fun invoke(x: Short): (String) -> Int = { 1 }; operator fun invoke(x: Byte): Wrong42 = Wrong42() } }' \
  'fun useBsOk42(): Int { val litBsOk42 = BoxBsOk42(1); return litBsOk42("x") }' \
  'class BoxBsRevOk42 private constructor() { companion object { operator fun invoke(x: Byte): Wrong42 = Wrong42(); operator fun invoke(x: Short): (String) -> Int = { 1 } } }' \
  'fun useBsRevOk42(): Int { val litBsRevOk42 = BoxBsRevOk42(1); return litBsRevOk42("x") }' \
  'class BoxNullBsOk42 private constructor() { companion object { operator fun invoke(x: Byte?): Wrong42 = Wrong42(); operator fun invoke(x: Short): (String) -> Int = { 1 } } }' \
  'fun useNullBsOk42(): Int { val litNullBsOk42 = BoxNullBsOk42(1); return litNullBsOk42("x") }' \
  'fun useNegBsOk42(): Int { val litNegBsOk42 = BoxBsRevOk42(-1); return litNegBsOk42("x") }' \
  'class BoxUbsOk42 private constructor() { companion object { operator fun invoke(x: UShort): (String) -> Int = { 1 }; operator fun invoke(x: UByte): Wrong42 = Wrong42() } }' \
  'fun useUbsOk42(): Int { val litUbsOk42 = BoxUbsOk42(1u); return litUbsOk42("x") }' \
  'class BoxUbsRevOk42 private constructor() { companion object { operator fun invoke(x: UByte): Wrong42 = Wrong42(); operator fun invoke(x: UShort): (String) -> Int = { 1 } } }' \
  'fun useUbsRevOk42(): Int { val litUbsRevOk42 = BoxUbsRevOk42(1u); return litUbsRevOk42("x") }' \
  'class BoxMixOk42 private constructor() { companion object { operator fun <T> invoke(a: T, pad: String): (T) -> Int = { 1 } } }' \
  'fun useMixOk42(): Int { val facMixOk42 = BoxMixOk42(a = 1, "pad"); return facMixOk42(2) }' \
  'interface Wit42C<T>; open class WitBaseC42 : Wit42C<WitBaseC42>; class WitChildC42 : WitBaseC42(); interface PackC42<out T>' \
  'class BoxSelfOk42 private constructor() { companion object { operator fun <T : Wit42C<T>> invoke(x: T): (T) -> Int = { 1 } } }' \
  'fun useSelfOk42(a: WitChildC42, b: WitBaseC42): Int { val facSelfOk42 = BoxSelfOk42(a); return facSelfOk42(b) }' \
  'interface TagC42; interface HolderC42<out T>; class BothC42 : HolderC42<String>, TagC42' \
  'class CtorProjOk42<T, U : HolderC42<out T>>(a: T, b: U) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: HolderC42<out String>): Unit = Unit } }' \
  'fun useCtorProjOk42(b: HolderC42<out String>): Int { val ctorProjOk42 = CtorProjOk42(1, b); return ctorProjOk42("x") }' \
  'class CtorInterOk42<T, U>(a: T, b: U) where U : HolderC42<T>, U : TagC42 { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: BothC42): Unit = Unit } }' \
  'fun useCtorInterOk42(b: BothC42): Int { val ctorInterOk42 = CtorInterOk42(1, b); return ctorInterOk42("x") }' \
  'class TwoBoxOk42 { operator fun <T : Wit42C<T>> invoke(a: PackC42<T>, b: PackC42<T>) = 1 }' \
  'fun useWitNestedOk42(a: PackC42<WitChildC42>, b: PackC42<WitBaseC42>): Int { val witNestedOk42 = TwoBoxOk42(); return witNestedOk42(a, b) }' \
  'private fun privSuspOk42(x: Number) = 1; fun takePlain42(cb: (Int) -> Int) = cb(1)' \
  'fun usePlainCtrl42() = takePlain42(::privSuspOk42)'
guard "$RB42AC" --strict; W42AC=$RC
commit "$RB42AC" "fixture b3b42-controls"
guard "$RB42AC" --strict --git-ref HEAD; R42AC=$RC
check "B3-B42 正向对照全部放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W42AC" "$R42AC"

check "变异 262a1 改动了守卫（_SCALAR_LITERAL_BEATS 仅颠倒 signed Byte/Short 成对次序）" \
  mutate "$TMP/mut262a1" \
  '/^_SCALAR_LITERAL_BEATS =/,/^}/s/("Short", "Byte")/("Byte", "Short")/'
BIN="$TMP/mut262a1/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":4 " "$TMP/b42a_expected" > "$TMP/mut262a1_expected"
check "变异 262a1 被发现（正例）：signed Byte/Short 颠倒后第 4 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262a1_expected" "$TMP/out"
BIN="$TMP/mut262a1/architecture_guard.sh" guard "$RB42AC" --strict; BIN=
{ echo "R7 $B42ACUSE:4 → $DBGP.litBsOk42"
  echo "R7 $B42ACUSE:6 → $DBGP.litBsRevOk42"
  echo "R7 $B42ACUSE:8 → $DBGP.litNullBsOk42"
  echo "R7 $B42ACUSE:9 → $DBGP.litNegBsOk42"
} > "$TMP/mut262a1_ctrl_expected"
check "变异 262a1 被发现（对照）：signed Byte/Short 对照精确新增第 4/6/8/9 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262a1_ctrl_expected" "$TMP/out"

check "变异 262a2 改动了守卫（_SCALAR_LITERAL_BEATS 仅颠倒 unsigned UByte/UShort 成对次序）" \
  mutate "$TMP/mut262a2" \
  '/^_SCALAR_LITERAL_BEATS =/,/^}/s/("UShort", "UByte")/("UByte", "UShort")/'
BIN="$TMP/mut262a2/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":6 " "$TMP/b42a_expected" > "$TMP/mut262a2_expected"
check "变异 262a2 被发现（正例）：unsigned UByte/UShort 颠倒后第 6 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262a2_expected" "$TMP/out"
BIN="$TMP/mut262a2/architecture_guard.sh" guard "$RB42AC" --strict; BIN=
{ echo "R7 $B42ACUSE:11 → $DBGP.litUbsOk42"
  echo "R7 $B42ACUSE:13 → $DBGP.litUbsRevOk42"
} > "$TMP/mut262a2_ctrl_expected"
check "变异 262a2 被发现（对照）：unsigned UByte/UShort 对照精确新增第 11/13 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262a2_ctrl_expected" "$TMP/out"

check "变异 262b 改动了守卫（_extract_generic_bindings 撤销 out/in 投影兼容提取）" \
  mutate "$TMP/mut262b" \
  '/def _extract_generic_bindings/,/def _extract_mvar_bindings/s/if pp == ap or (pp in ("out", "in") and ap == "")/if (pp == "" and ap == "")/'
BIN="$TMP/mut262b/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":12 " "$TMP/b42a_expected" > "$TMP/mut262b_expected"
check "变异 262b 被发现（正例）：MutableList<out Int> 提取失败第 12 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262b_expected" "$TMP/out"
BIN="$TMP/mut262b/architecture_guard.sh" guard "$RB42AC" --strict; BIN=
printf 'R7 %s:21 → %s.ctorProjOk42\n' "$B42ACUSE" "$DBGP" > "$TMP/mut262b_ctrl_expected"
check "变异 262b 被发现（对照）：CtorNestedProjected 第 21 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262b_ctrl_expected" "$TMP/out"

check "变异 262c 改动了守卫（_extract_generic_bindings 撤销内建集合超类型泛型提取）" \
  mutate "$TMP/mut262c" \
  '/def _extract_generic_bindings/,/def _extract_mvar_bindings/s/pb in _SINGLE_ARG_COLLECTION_SUPERS\.get(ab, ())/False/'
BIN="$TMP/mut262c/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":10 " "$TMP/b42a_expected" > "$TMP/mut262c_expected"
check "变异 262c 被发现：ArrayList<Int>→List<T> 第 10 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262c_expected" "$TMP/out"

check "变异 262d 改动了守卫（_infer_ctor_or_object_rhs_key 撤销工厂尾随 lambda 解析）" \
  mutate "$TMP/mut262d" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if probe_tr < rh and tokens\[probe_tr\]\[0\] == "{"/if False/'
BIN="$TMP/mut262d/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":15 " "$TMP/b42a_expected" > "$TMP/mut262d_expected"
check "变异 262d 被发现：Box { 1 } 尾随 lambda 工厂第 15 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262d_expected" "$TMP/out"

check "变异 262e 改动了守卫（_infer_ctor_or_object_rhs_key 撤销伴生工厂自引用上界见证提升）" \
  mutate "$TMP/mut262e" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if m_tp in res_win_m and _bounds_has_mvar_ref(m_bs, m_tp):/if False:/'
BIN="$TMP/mut262e/architecture_guard.sh" guard "$RB42AC" --strict; BIN=
printf 'R7 %s:18 → %s.facSelfOk42\n' "$B42ACUSE" "$DBGP" > "$TMP/mut262e_ctrl_expected"
check "变异 262e 被发现：BoxSelfOk42(Child) 第 18 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262e_ctrl_expected" "$TMP/out"

check "变异 262f 改动了守卫（_infer_ctor_or_object_rhs_key 撤销交集依赖上界拆分）" \
  mutate "$TMP/mut262f" \
  '/_infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/tb_items = tb\[1\] if tb\[0\] == "intersection" else (tb,)/tb_items = (tb,)/'
BIN="$TMP/mut262f/architecture_guard.sh" guard "$RB42AC" --strict; BIN=
printf 'R7 %s:23 → %s.ctorInterOk42\n' "$B42ACUSE" "$DBGP" > "$TMP/mut262f_ctrl_expected"
check "变异 262f 被发现：CtorNestedIntersection 第 23 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262f_ctrl_expected" "$TMP/out"

check "变异 262g1 改动了守卫（_collect_mvar_witness_constraints 仅撤销声明类型嵌套泛型见证递归）" \
  mutate "$TMP/mut262g1" \
  '/def _collect_mvar_witness_constraints/,/def _arg_to_type_key/s/if eff_p\[0\] == "declared" and eff_a\[0\] == "declared":/if False:/'
BIN="$TMP/mut262g1/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":25 " "$TMP/b42a_expected" > "$TMP/mut262g1_expected"
check "变异 262g1 被发现：Pack<Child>, Pack<Other> 第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262g1_expected" "$TMP/out"

check "变异 262h1 改动了守卫（_matches_sig 仅撤销命名 vararg 数组实参见证收集）" \
  mutate "$TMP/mut262h1" \
  '/if params\[slot\]\[2\]:/,/filled\.add(slot)/s/elem_k = _vararg_array_elem_key(/elem_k = None; #/'
BIN="$TMP/mut262h1/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":27 " "$TMP/b42a_expected" > "$TMP/mut262h1_expected"
check "变异 262h1 被发现：命名 vararg 数组 第 27 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262h1_expected" "$TMP/out"

check "变异 262h2 改动了守卫（_matches_sig 仅撤销位置 spread vararg 数组实参见证收集）" \
  mutate "$TMP/mut262h2" \
  '/if params\[next_pos\]\[2\] and is_spread:/,/filled\.add(next_pos)/s/elem_k = _vararg_array_elem_key(/elem_k = None; #/'
BIN="$TMP/mut262h2/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":26 " "$TMP/b42a_expected" > "$TMP/mut262h2_expected"
check "变异 262h2 被发现：位置 spread vararg 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262h2_expected" "$TMP/out"

check "变异 262i 改动了守卫（_lookup_callable_ref_cands 撤销 Type::member 未绑定接收者）" \
  mutate "$TMP/mut262i" \
  '/def _lookup_callable_ref_cands/,/def _unwrap_paren_callee/s/res_m = _collect_recv_member_cands(q_k, mname, unbound=not is_obj)/res_m = _collect_recv_member_cands(q_k, mname, unbound=False)/'
BIN="$TMP/mut262i/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vE ":(30|33|44) " "$TMP/b42a_expected" > "$TMP/mut262i_expected"
check "变异 262i 被发现：Label<String>::/pkg.Label::/Label::ext 第 30/33/44 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262i_expected" "$TMP/out"

check "变异 262j 改动了守卫（_infer_expr_type 撤销链式成员字段接收者类型推导）" \
  mutate "$TMP/mut262j" \
  '/def _infer_expr_type/,/def _collect_recv_member_cands/s/return _lookup_member_prop_type(sub_recv, name(tokens\[dot_idx + 1\]\[0\]))/return None/'
BIN="$TMP/mut262j/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":38 " "$TMP/b42a_expected" > "$TMP/mut262j_expected"
check "变异 262j 被发现：w.inner::label 第 38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262j_expected" "$TMP/out"

check "变异 262k 改动了守卫（_collect_recv_member_cands 撤销扩展引用回退采集）" \
  mutate "$TMP/mut262k" \
  '/def _collect_recv_member_cands/,/def _unwrap_paren_callee/s/ext_m = _collect_ext_ref_cands(eff_k, mname, unbound=unbound)/ext_m = ()/'
BIN="$TMP/mut262k/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vE ":(42|43|44|45) " "$TMP/b42a_expected" > "$TMP/mut262k_expected"
check "变异 262k 被发现：扩展函数/属性与私有阴影回退 第 42/43/44/45 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262k_expected" "$TMP/out"

check "变异 262l 改动了守卫（_lookup_callable_ref_cands 仅撤销类成员隐式 ::prop 采集）" \
  mutate "$TMP/mut262l" \
  '/def _lookup_callable_ref_cands/,/def _unwrap_paren_callee/s/if entry\.get("kind") != "file" and rname in entry\.get("value_member_names", ()):/if False:/'
BIN="$TMP/mut262l/architecture_guard.sh" guard "$RB41A" --strict; BIN=
check "变异 262l 不影响 RB41A 文件顶层属性基线" bash -c '[ "$1" -eq 1 ] && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/b41a_expected" "$TMP/out"
BIN="$TMP/mut262l/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":66 " "$TMP/b42a_expected" > "$TMP/mut262l_expected"
check "变异 262l 被发现：类成员隐式 ::mprop 第 66 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262l_expected" "$TMP/out"

check "变异 262m 改动了守卫（_br_var_lookup 撤销函数形参用于表达式体返回类型推导）" \
  mutate "$TMP/mut262m" \
  '/def _br_var_lookup/,/def _br_is_owner/s/if sig_param_types and ident in sig_param_types:/if False:/'
BIN="$TMP/mut262m/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vE ":(17|51|52) " "$TMP/b42a_expected" > "$TMP/mut262m_expected"
check "变异 262m 被发现：形参表达式返回 第 17/51/52 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262m_expected" "$TMP/out"

check "变异 262n 改动了守卫（_resolve_decl_types 撤销表达式体函数调用返回类型推导）" \
  mutate "$TMP/mut262n" \
  '/def _br_lookup_call_ret/,/br_ctor_fn =/s/return _resolve_call_expr_ret_key(/return None if True else _resolve_call_expr_ret_key(/'
BIN="$TMP/mut262n/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":53 " "$TMP/b42a_expected" > "$TMP/mut262n_expected"
check "变异 262n 被发现：::callRet42 调用返回推导第 53 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262n_expected" "$TMP/out"

check "变异 262o 改动了守卫（_arg_shape_compatible 撤销普通函数值转 suspend 函数槽位）" \
  mutate "$TMP/mut262o" \
  '/def _arg_shape_compatible/,/def _vararg_array_compatible/s/if param_type\[0\] == "suspend_fn" and lit_kind\[0\] == "fn":/if False:/'
BIN="$TMP/mut262o/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":61 " "$TMP/b42a_expected" > "$TMP/mut262o_expected"
check "变异 262o 被发现：普通函数值 pvSusp42 传 suspend 槽第 61 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262o_expected" "$TMP/out"

check "变异 262p 改动了守卫（_callable_matches_expected 撤销属性引用对 suspend 期望的拒绝）" \
  mutate "$TMP/mut262p" \
  '/def _callable_matches_expected/,/def _ctor_matches_expected/s/if sig\.get("property_reference") and exp_suspend:/if False:/'
BIN="$TMP/mut262p/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":64 " "$TMP/b42a_expected" > "$TMP/mut262p_expected"
check "变异 262p 被发现：::propSusp42 进入 suspend 槽拒绝失效第 64 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262p_expected" "$TMP/out"

check "变异 262q 改动了守卫（_scan_range 撤销局部函数显式返回类型登记）" \
  mutate "$TMP/mut262q" \
  '/local_fun_sig_obj = l_sig/,/assign_expected_fn_at\[sig_end\]/s/if local_fun_sig_obj is not None and cur < sig_end and tokens\[cur\]\[0\] == ":":/if False:/'
BIN="$TMP/mut262q/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":58 " "$TMP/b42a_expected" > "$TMP/mut262q_expected"
check "变异 262q 被发现：局部 fun locExp42(): String 第 58 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262q_expected" "$TMP/out"

check "变异 262r 改动了守卫（_scan_range 撤销局部函数形参用于表达式体返回类型推导）" \
  mutate "$TMP/mut262r" \
  '/local_fun_sig_obj = l_sig/,/assign_expected_fn_at\[sig_end\]/s/out_type_key=l_ret_k, extra_var_types=p_value_types,/out_type_key=l_ret_k, extra_var_types=None,/'
BIN="$TMP/mut262r/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":56 " "$TMP/b42a_expected" > "$TMP/mut262r_expected"
check "变异 262r 被发现：局部 fun loc42(x: String) = x 第 56 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262r_expected" "$TMP/out"

check "变异 262s 改动了守卫（is_shadowed 撤销同包 private 与 debug 悬停函数引用特异性胜出检验）" \
  mutate "$TMP/mut262s" \
  '/def _ref_beats/,/if not dbg_beat:/s/if any(all(_ref_beats(ds, ps) for ps in prod_refs) for ds in dbg_cands_f):/if False:/'
BIN="$TMP/mut262s/architecture_guard.sh" guard "$RB42A" --strict; BIN=
grep -vF ":68 " "$TMP/b42a_expected" > "$TMP/mut262s_expected"
check "变异 262s 被发现：::privSuspPick42 选出 debug suspend 重载第 68 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262s_expected" "$TMP/out"

RB43A=$(new_repo b3b43-a)
register "$RB43A"
kt "$RB43A" "$DBG" "$DBGP" \
  'fun litIntShort43(x: String) = 2' \
  'fun facNva43(x: Array<Int>) = 2' \
  'fun facLamP43(x: String) = 2' \
  'fun facLamC43(x: String) = 2' \
  'fun facProjInv43(x: String) = 2' \
  'fun facProjIn43(x: String) = 2' \
  'fun facDeque43(x: String) = 2' \
  'fun ctorImpUnit43(x: String) = 2' \
  'fun ctorContra43(x: String) = 2' \
  'fun witBuiltin43(a: Any, b: Any) = 2' \
  'fun refBndBuilt43(x: Int) = 2' \
  'fun refUnbBuilt43(x: Int) = 2' \
  'fun refNullExt43(x: Int) = 2' \
  'fun refAliasExt43(x: Int) = 2' \
  'fun refQualThis43(x: Int) = 2' \
  'fun refCtorRecv43(x: Int) = 2' \
  'fun refCallRecv43(x: Int) = 2' \
  'fun refExtThis43(x: Int) = 2' \
  'fun refMemExt43(x: Int) = 2' \
  'fun refCrossCall43(x: Int) = 2' \
  'fun refExpGen43(x: Int) = 2' \
  'fun suspPrivMore43(x: Int) = 2' \
  'suspend fun suspPrivDef43(x: Int) = 2'
kt "$RB43A" "app/src/main/java/com/saschl/cameragps/library/LibB343A.kt" "com.saschl.cameragps.library" \
  'import com.saschl.cameragps.debug.LblNull43' \
  'fun LblNull43.labelExt43(): String = "s"'
kt "$RB43A" "app/src/main/java/com/saschl/cameragps/debug/BackB343A.kt" "$DBGP" \
  'fun crossBack43(): String = "s"'
B43AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB343A.kt"
kt "$RB43A" "$B43AUSE" "$DBGP" \
  'import com.saschl.cameragps.library.labelExt43 as labelAlias43' \
  'class Wrong43' \
  'class BoxIntShort43 private constructor() { companion object { operator fun invoke(x: Short): (String) -> Int = { 1 }; operator fun invoke(x: Int): Wrong43 = Wrong43() } }' \
  'fun useIntShort43(): Int { val litIntShort43 = BoxIntShort43(1); return litIntShort43("x") }' \
  'class BoxNva43 private constructor() { companion object { operator fun <T> invoke(vararg values: T): (T) -> Int = { 1 } } }' \
  'fun useNva43(v: Array<Int>): Int { val facNva43 = BoxNva43(values = v); return facNva43(v) }' \
  'class BoxLamP43 private constructor() { companion object { operator fun <T> invoke(cb: (T) -> Int): (T) -> Int = { 1 } } }' \
  'fun useLamP43(): Int { val facLamP43 = BoxLamP43 { _: Int -> 1 }; return facLamP43("x") }' \
  'private fun backInt43(): Int = 1; class BoxLamC43 private constructor() { companion object { operator fun <T> invoke(cb: () -> T): (T) -> Int = { 1 } } }' \
  'fun useLamC43(): Int { val facLamC43 = BoxLamC43 { backInt43() }; return facLamC43("x") }' \
  'class BoxProjInv43 private constructor() { companion object { operator fun <T> invoke(xs: MutableList<T>): (T) -> Int = { 1 } } }' \
  'fun useProjInv43(xs: MutableList<out Int>): Int { val facProjInv43 = BoxProjInv43(xs); return facProjInv43("x") }' \
  'class BoxProjIn43 private constructor() { companion object { operator fun <T> invoke(xs: MutableList<in T>): (T) -> Int = { 1 } } }' \
  'fun useProjIn43(xs: MutableList<in Int>): Int { val facProjIn43 = BoxProjIn43(xs); return facProjIn43("x") }' \
  'class BoxDeque43 private constructor() { companion object { operator fun <T> invoke(a: List<T>): (String) -> Int = { 1 }; operator fun <T> invoke(a: Collection<T>): Wrong43 = Wrong43() } }' \
  'fun useDeque43(a: java.util.ArrayDeque<Int>): Int { val facDeque43 = BoxDeque43(a); return facDeque43("x") }' \
  'interface BoxLike43<out T>; interface Mid43<out T> : BoxLike43<T>; interface Tag43; class Payload43 : Mid43<String>, Tag43' \
  'class CtorImpUnit43<T : Number, U>(a: T, b: U) where U : BoxLike43<T>, U : Tag43 { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: Payload43) = Unit } }' \
  'fun useCtorImpUnit43(p: Payload43): Int { val ctorImpUnit43 = CtorImpUnit43(1, p); return ctorImpUnit43("x") }' \
  'interface ContraHolder43<in T>' \
  'class CtorContra43<T, U : ContraHolder43<T>>(a: T, b: U) { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: ContraHolder43<String>) = Unit } }' \
  'fun useCtorContra43(p: ContraHolder43<String>): Int { val ctorContra43 = CtorContra43(1, p); return ctorContra43("x") }' \
  'interface Wit43<T>; open class WitBase43 : Wit43<WitBase43>; class WitChild43 : WitBase43(); class WitOther43 : Wit43<WitOther43>' \
  'class WitListBox43 { operator fun <T : Wit43<T>> invoke(a: List<T>, b: List<T>) = 1 }' \
  'fun useWitBuiltin43(a: List<WitChild43>, b: List<WitOther43>): Int { val witBuiltin43 = WitListBox43(); return witBuiltin43(a, b) }' \
  'class Tier43C { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'class Tier43S { fun call(a: (String) -> Int, b: (String) -> Int) = 1; val call: ((Int) -> Int, (String) -> String) -> Int = { _, _ -> 1 } }' \
  'private fun String.extStr43(): String = this; private fun refBndBuilt43(x: String) = 1; private fun refUnbBuilt43(x: String) = 1' \
  'fun useBndBuilt43(c: Tier43C, v: String) = c.call(::refBndBuilt43, v::extStr43)' \
  'fun useUnbBuilt43(c: Tier43S) = c.call(::refUnbBuilt43, String::extStr43)' \
  'class LblNull43(val label: String = "s"); private fun LblNull43.nullExt43(): Int = 1; private fun LblNull43?.nullExt43(): String = "s"; private fun refNullExt43(x: String) = 1' \
  'fun useNullExt43(c: Tier43C, v: LblNull43?) = c.call(::refNullExt43, v::nullExt43)' \
  'private fun refAliasExt43(x: String) = 1; fun useAliasExt43(c: Tier43C, l: LblNull43) = c.call(::refAliasExt43, l::labelAlias43)' \
  'private fun refQualThis43(x: String) = 1; private fun refCtorRecv43(x: String) = 1' \
  'open class OuterBase43(val label: String); class Outer43 : OuterBase43("s") { inner class Inner43 { fun use(c: Tier43C) = c.call(::refQualThis43, this@Outer43::label) } }' \
  'fun useCtorRecv43(c: Tier43C) = c.call(::refCtorRecv43, LblNull43()::label)' \
  'private fun backLbl43(): LblNull43 = LblNull43(); private fun refCallRecv43(x: String) = 1; private fun refExtThis43(x: String) = 1' \
  'fun useCallRecv43(c: Tier43C) = c.call(::refCallRecv43, backLbl43()::label)' \
  'private fun LblNull43.extSelf43(): String = "s"; fun LblNull43.useExt43(c: Tier43C) = c.call(::refExtThis43, this::extSelf43)' \
  'class LblAr43 { fun memOrExt43(x: Int): Int = x }; private fun LblAr43.memOrExt43(): String = "s"; private fun refMemExt43(x: String) = 1' \
  'fun useMemExt43(c: Tier43C, x: LblAr43) = c.call(::refMemExt43, x::memOrExt43)' \
  'private fun callCross43() = crossBack43(); private fun refCrossCall43(x: String) = 1' \
  'fun useCrossCall43(c: Tier43C) = c.call(::refCrossCall43, ::callCross43)' \
  'private fun <T> genBack43(): T = error("never"); private fun callGen43() = genBack43<String>(); private fun refExpGen43(x: String) = 1' \
  'fun useExpGen43(c: Tier43C) = c.call(::refExpGen43, ::callGen43)' \
  'private suspend fun suspPrivMore43(x: Number) = 1; fun takeSusp43(cb: suspend (Int) -> Int) = 1' \
  'fun useSuspPrivMore43() = takeSusp43(::suspPrivMore43)' \
  'private fun suspPrivDef43(x: Int, y: Int = 1) = y' \
  'fun useSuspPrivDef43() = takeSusp43(::suspPrivDef43)'
guard "$RB43A" --strict; W43A=$RC; cp "$TMP/out" "$TMP/w43a_out"
commit "$RB43A" "fixture b3b43-a"
{ echo "R7 $B43AUSE:5 → $DBGP.litIntShort43"
  echo "R7 $B43AUSE:7 → $DBGP.facNva43"
  echo "R7 $B43AUSE:9 → $DBGP.facLamP43"
  echo "R7 $B43AUSE:11 → $DBGP.facLamC43"
  echo "R7 $B43AUSE:13 → $DBGP.facProjInv43"
  echo "R7 $B43AUSE:15 → $DBGP.facProjIn43"
  echo "R7 $B43AUSE:17 → $DBGP.facDeque43"
  echo "R7 $B43AUSE:20 → $DBGP.ctorImpUnit43"
  echo "R7 $B43AUSE:23 → $DBGP.ctorContra43"
  echo "R7 $B43AUSE:26 → $DBGP.witBuiltin43"
  echo "R7 $B43AUSE:30 → $DBGP.refBndBuilt43"
  echo "R7 $B43AUSE:31 → $DBGP.refUnbBuilt43"
  echo "R7 $B43AUSE:33 → $DBGP.refNullExt43"
  echo "R7 $B43AUSE:34 → $DBGP.refAliasExt43"
  echo "R7 $B43AUSE:36 → $DBGP.refQualThis43"
  echo "R7 $B43AUSE:37 → $DBGP.refCtorRecv43"
  echo "R7 $B43AUSE:39 → $DBGP.refCallRecv43"
  echo "R7 $B43AUSE:40 → $DBGP.refExtThis43"
  echo "R7 $B43AUSE:42 → $DBGP.refMemExt43"
  echo "R7 $B43AUSE:44 → $DBGP.refCrossCall43"
  echo "R7 $B43AUSE:46 → $DBGP.refExpGen43"
  echo "R7 $B43AUSE:48 → $DBGP.suspPrivMore43"
  echo "R7 $B43AUSE:50 → $DBGP.suspPrivDef43"
} > "$TMP/b43a_expected"
guard "$RB43A" --strict --git-ref HEAD
R43A=$RC; cp "$TMP/out" "$TMP/r43a_out"
check "B3-B43A 命名vararg与lambda/投影/队列/隐式Unit/内建见证/全场景接收者与跨文件/适配suspend精确命中 23 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W43A" "$R43A" "$TMP/b43a_expected" "$TMP/w43a_out" "$TMP/r43a_out"

RB43AC=$(new_repo b3b43-controls)
register "$RB43AC"
kt "$RB43AC" "$DBG" "$DBGP" \
  'fun litIntShortOk43(x: Int) = 2' \
  'fun facNvaOk43(x: Int) = 2' \
  'fun witBuiltinOk43(a: Any, b: Any) = 2' \
  'fun ctorImpUnitOk43(x: String) = 2' \
  'fun refExtScopeOk43(x: Int) = 2' \
  'suspend fun suspCtrlProd43(x: Number) = 2' \
  'suspend fun suspCtrlLess43(x: Number) = 2' \
  'fun suspCtrlOrd43(x: Number) = 2'
B43ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB343AC.kt"
kt "$RB43AC" "$B43ACUSE" "$DBGP" \
  'class Wrong43C' \
  'class BoxIntShortOk43 private constructor() { companion object { operator fun invoke(x: Short): Wrong43C = Wrong43C(); operator fun invoke(x: Int): (Int) -> Int = { 1 } } }' \
  'fun useIntShortOk43(): Int { val litIntShortOk43 = BoxIntShortOk43(1); return litIntShortOk43(2) }' \
  'class BoxNvaOk43 private constructor() { companion object { operator fun <T> invoke(vararg values: T): (T) -> Int = { 1 } } }' \
  'fun useNvaOk43(v: Array<Int>): Int { val facNvaOk43 = BoxNvaOk43(values = v); return facNvaOk43(1) }' \
  'interface Wit43C<T>; open class WitBase43C : Wit43C<WitBase43C>; class WitChild43C : WitBase43C()' \
  'class WitListBoxOk43 { operator fun <T : Wit43C<T>> invoke(a: List<T>, b: List<T>) = 1 }' \
  'fun useWitBuiltinOk43(a: List<WitChild43C>, b: List<WitBase43C>): Int { val witBuiltinOk43 = WitListBoxOk43(); return witBuiltinOk43(a, b) }' \
  'interface BoxLike43C<out T>; interface Mid43C<out T> : BoxLike43C<T>; interface Tag43C; class Payload43C : Mid43C<String>, Tag43C' \
  'class CtorImpUnitOk43<T, U>(a: T, b: U) where U : BoxLike43C<T>, U : Tag43C { operator fun invoke(x: String) = 1; companion object { operator fun invoke(a: Int, b: Payload43C) = Unit } }' \
  'fun useCtorImpUnitOk43(p: Payload43C): Int { val ctorImpUnitOk43 = CtorImpUnitOk43(1, p); return ctorImpUnitOk43("x") }' \
  'class LblExt43C; private fun Any.extSc43(): String = "s"; private fun LblExt43C.extSc43(): Int = 1; private fun refExtScopeOk43(x: String) = 1' \
  'class Tier43CC { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 1 } }' \
  'fun useExtScopeOk43(c: Tier43CC, x: LblExt43C) = c.call(::refExtScopeOk43, x::extSc43)' \
  'fun takeSusp43C(cb: suspend (Int) -> Int) = 1' \
  'private suspend fun suspCtrlProd43(x: Int) = 1; fun useSuspCtrlProd43() = takeSusp43C(::suspCtrlProd43)' \
  'private fun suspCtrlLess43(x: Int) = 1; fun useSuspCtrlLess43() = takeSusp43C(::suspCtrlLess43)' \
  'private suspend fun suspCtrlOrd43(x: Int) = 1; fun useSuspCtrlOrd43() = takeSusp43C(::suspCtrlOrd43)'
guard "$RB43AC" --strict; W43AC=$RC
commit "$RB43AC" "fixture b3b43-controls"
guard "$RB43AC" --strict --git-ref HEAD; R43AC=$RC
check "B3-B43 正向对照全部放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W43AC" "$R43AC"

check "变异 262a3 改动了守卫（_SCALAR_LITERAL_BEATS 仅颠倒 Int 与 Short 成对次序）" \
  mutate "$TMP/mut262a3" \
  '/^_SCALAR_LITERAL_BEATS =/,/^}/s/("Int", "Short")/("Short", "Int")/'
BIN="$TMP/mut262a3/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":5 " "$TMP/b43a_expected" > "$TMP/mut262a3_expected"
check "变异 262a3 被发现（正例）：Int vs Short 第 5 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262a3_expected" "$TMP/out"
BIN="$TMP/mut262a3/architecture_guard.sh" guard "$RB43AC" --strict; BIN=
printf 'R7 %s:4 → %s.litIntShortOk43\n' "$B43ACUSE" "$DBGP" > "$TMP/mut262a3_ctrl_expected"
check "变异 262a3 被发现（对照）：Int vs Short 正向对照第 4 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262a3_ctrl_expected" "$TMP/out"

check "变异 262g2 改动了守卫（_collect_mvar_witness_constraints 仅撤销内建集合嵌套泛型见证递归）" \
  mutate "$TMP/mut262g2" \
  '/elif eff_p\[0\] == "ext" and eff_p\[1\]/,/def _arg_to_type_key/s/if not pa:/if True:/'
BIN="$TMP/mut262g2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":26 " "$TMP/b43a_expected" > "$TMP/mut262g2_expected"
check "变异 262g2 被发现：List<Child>, List<Other> 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut262g2_expected" "$TMP/out"

check "变异 263a 改动了守卫（_extract_from_slots 撤销命名 vararg 槽元素类型提取）" \
  mutate "$TMP/mut263a" \
  '/def _extract_from_slots/,/^def _reduce_inferred_tp_map/s/if is_spread or is_va_named:/if is_spread:/'
BIN="$TMP/mut263a/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":7 " "$TMP/b43a_expected" > "$TMP/mut263a_expected"
check "变异 263a 被发现（正例）：BoxNva43(values = v) 第 7 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263a_expected" "$TMP/out"
BIN="$TMP/mut263a/architecture_guard.sh" guard "$RB43AC" --strict; BIN=
printf 'R7 %s:6 → %s.facNvaOk43\n' "$B43ACUSE" "$DBGP" > "$TMP/mut263a_ctrl_expected"
check "变异 263a 被发现（对照）：BoxNvaOk43 第 6 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263a_ctrl_expected" "$TMP/out"

check "变异 263b 改动了守卫（_slot_accepts_lambda 撤销 lambda 显式形参对 mvar 的合一检查）" \
  mutate "$TMP/mut263b" \
  '/def _slot_accepts_lambda/,/def _ext_split/s/if ep\[0\] == "mvar":/if False:/'
BIN="$TMP/mut263b/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":9 " "$TMP/b43a_expected" > "$TMP/mut263b_expected"
check "变异 263b 被发现：BoxLamP43 { _: Int -> 1 } 第 9 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263b_expected" "$TMP/out"

check "变异 263c 改动了守卫（_classify_arg_shape 撤销 lambda 内调用返回推导）" \
  mutate "$TMP/mut263c" \
  '/def _classify_arg_shape/,/def _arg_spec/s/if lookup_call_ret_fn is not None:/if False:/'
BIN="$TMP/mut263c/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":11 " "$TMP/b43a_expected" > "$TMP/mut263c_expected"
check "变异 263c 被发现：lambda 内调用返回推导 第 11 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263c_expected" "$TMP/out"

check "变异 263d1a 改动了守卫（_extract_generic_bindings 撤销 out/in 投影捕获提取）" \
  mutate "$TMP/mut263d1a" \
  '/def _extract_generic_bindings/,/def _extract_mvar_bindings/s/elif pp == "" and ap in ("out", "in") and pak_is_tp:/elif False:/'
BIN="$TMP/mut263d1a/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":13 " "$TMP/b43a_expected" > "$TMP/mut263d1a_expected"
check "变异 263d1a 被发现：MutableList<out Int> 提取撤销后第 13 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263d1a_expected" "$TMP/out"

check "变异 263d1b 改动了守卫（_type_args_compatible 撤销 out/in 投影与 mvar 类型实参兼容放行）" \
  mutate "$TMP/mut263d1b" \
  '/def _type_args_compatible/,/def _type_compatible/s/ and not (a_proj in ("out", "in") and r_key is not None and r_key\[0\] == "mvar")//'
BIN="$TMP/mut263d1b/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":13 " "$TMP/b43a_expected" > "$TMP/mut263d1b_expected"
check "变异 263d1b 被发现：MutableList<out Int> 类型兼容撤销后第 13 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263d1b_expected" "$TMP/out"

check "变异 263d2 改动了守卫（_type_args_compatible 撤销逆变槽 mvar 合一检查）" \
  mutate "$TMP/mut263d2" \
  '/elif r_proj == "in"/,/else:/s/if r_key is not None and r_key\[0\] == "mvar":/if False:/'
BIN="$TMP/mut263d2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":15 " "$TMP/b43a_expected" > "$TMP/mut263d2_expected"
check "变异 263d2 被发现：MutableList<in Int>→MutableList<in T> 第 15 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263d2_expected" "$TMP/out"

check "变异 263e 改动了守卫（_SINGLE_ARG_COLLECTION_SUPERS 让 java.util.ArrayDeque 误充当 List）" \
  mutate "$TMP/mut263e" \
  '/"java.util.ArrayDeque": frozenset(/s/"MutableCollection"/"MutableList", "List", "MutableCollection"/'
BIN="$TMP/mut263e/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":17 " "$TMP/b43a_expected" > "$TMP/mut263e_expected"
check "变异 263e 被发现：java.util.ArrayDeque 第 17 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263e_expected" "$TMP/out"

check "变异 263f 改动了守卫（_classify_arg_shape 撤销 = Unit 单例返回类型识别）" \
  mutate "$TMP/mut263f" \
  '/def _classify_arg_shape/,/def _arg_spec/s/if first == "Unit":/if False:/'
BIN="$TMP/mut263f/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vE ":(20|23) " "$TMP/b43a_expected" > "$TMP/mut263f_expected"
check "变异 263f 被发现：伴生 invoke 隐式 = Unit 第 20/23 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263f_expected" "$TMP/out"

check "变异 263g1 改动了守卫（_collect_recv_member_cands 仅拒绝非 declared 接收者）" \
  mutate "$TMP/mut263g1" \
  '/def _collect_recv_member_cands/,/def _unwrap_paren_callee/s/if eff_k is None:/if eff_k is None or eff_k[0] != "declared":/'
BIN="$TMP/mut263g1/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vE ":(30|31) " "$TMP/b43a_expected" > "$TMP/mut263g1_expected"
check "变异 263g1 被发现：非 declared 收集器撤销后 v::extStr43 与 String::extStr43 第 30/31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263g1_expected" "$TMP/out"

check "变异 263g2 改动了守卫（_lookup_callable_ref_cands 仅撤销未绑定 ext 接收者入口）" \
  mutate "$TMP/mut263g2" \
  '/def _collect_recv_member_cands/,/def _unwrap_paren_callee/s/if q_k is not None and q_k\[0\] in ("declared", "ext"):/if q_k is not None and q_k[0] == "declared":/'
BIN="$TMP/mut263g2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":31 " "$TMP/b43a_expected" > "$TMP/mut263g2_expected"
check "变异 263g2 被发现：未绑定 ext 入口撤销后 String::extStr43 第 31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263g2_expected" "$TMP/out"

check "变异 263h 改动了守卫（_collect_recv_member_cands 剥离接收者可空性）" \
  mutate "$TMP/mut263h" \
  '/def _collect_recv_member_cands/,/def _unwrap_paren_callee/s/eff_k = recv_k$/eff_k = (recv_k[0], recv_k[1], False) if recv_k is not None else None/'
BIN="$TMP/mut263h/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":33 " "$TMP/b43a_expected" > "$TMP/mut263h_expected"
check "变异 263h 被发现：v: LblNull43? 可空扩展 第 33 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263h_expected" "$TMP/out"

check "变异 263i 改动了守卫（_collect_ext_ref_cands 撤销跨文件别名扩展查找）" \
  mutate "$TMP/mut263i" \
  '/def _collect_ext_ref_cands/,/def _resolve_this_receiver_key/s/if mname in imported_aliases and len(imported_aliases\[mname\]) >= 2:/if False:/'
BIN="$TMP/mut263i/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":34 " "$TMP/b43a_expected" > "$TMP/mut263i_expected"
check "变异 263i 被发现：l::labelAlias43 别名扩展第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263i_expected" "$TMP/out"

check "变异 263j1 改动了守卫（_resolve_this_receiver_key 撤销扩展隐式 this 接收者）" \
  mutate "$TMP/mut263j1" \
  '/def _resolve_this_receiver_key/,/def _infer_expr_type/s/recs = _active_receivers()/recs = []/'
BIN="$TMP/mut263j1/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":40 " "$TMP/b43a_expected" > "$TMP/mut263j1_expected"
check "变异 263j1 被发现：Lbl.use this::extSelf 第 40 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263j1_expected" "$TMP/out"

check "变异 263j2 改动了守卫（_resolve_this_receiver_key 撤销 this@Outer 限定标签查找）" \
  mutate "$TMP/mut263j2" \
  '/def _resolve_this_receiver_key/,/def _infer_expr_type/s/for entry in reversed(scope_stack):/for entry in ():/'
BIN="$TMP/mut263j2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":36 " "$TMP/b43a_expected" > "$TMP/mut263j2_expected"
check "变异 263j2 被发现：this@Outer::label 第 36 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263j2_expected" "$TMP/out"

check "变异 263k 改动了守卫（_infer_expr_type 撤销构造表达式 ::label 接收者推导）" \
  mutate "$TMP/mut263k" \
  '/def _infer_expr_type/,/def _collect_recv_member_cands/s/c_k = _infer_ctor_range(lo, hi)/c_k = None/'
BIN="$TMP/mut263k/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":37 " "$TMP/b43a_expected" > "$TMP/mut263k_expected"
check "变异 263k 被发现：LblNull43()::label 构造接收者第 37 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263k_expected" "$TMP/out"

check "变异 263k2 改动了守卫（_infer_expr_type 撤销函数调用 ::label 接收者推导）" \
  mutate "$TMP/mut263k2" \
  '/def _infer_expr_type/,/def _collect_recv_member_cands/s/cr_k = _lookup_call_ret(lo, hi)/cr_k = None/'
BIN="$TMP/mut263k2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":39 " "$TMP/b43a_expected" > "$TMP/mut263k2_expected"
check "变异 263k2 被发现：backLbl43()::label 函数调用接收者第 39 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263k2_expected" "$TMP/out"

check "变异 263l 改动了守卫（_collect_recv_member_cands 有成员时不合并扩展候选）" \
  mutate "$TMP/mut263l" \
  '/def _collect_recv_member_cands/,/def _unwrap_paren_callee/s/if out_m and ext_m:/if False:/'
BIN="$TMP/mut263l/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":42 " "$TMP/b43a_expected" > "$TMP/mut263l_expected"
check "变异 263l 被发现：异形成员与 0 参扩展并存第 42 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263l_expected" "$TMP/out"

check "变异 263m1 改动了守卫（base_pt 撤销跨文件顶层函数签名收集）" \
  mutate "$TMP/mut263m1" \
  '/^    base_pt = {/,/^    }/s/"prod_top_fun_sigs": prod_top_fun_sigs,/"prod_top_fun_sigs": {},/'
BIN="$TMP/mut263m1/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":44 " "$TMP/b43a_expected" > "$TMP/mut263m1_expected"
check "变异 263m1 被发现：跨文件表达式调用返回第 44 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263m1_expected" "$TMP/out"

check "变异 263m2 改动了守卫（_resolve_call_expr_ret_key 撤销显式泛型调用实参代入）" \
  mutate "$TMP/mut263m2" \
  '/^def _resolve_call_expr_ret_key/,/^def _parse_parens_call_args/s/if exp_targs:/if False:/'
BIN="$TMP/mut263m2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":46 " "$TMP/b43a_expected" > "$TMP/mut263m2_expected"
check "变异 263m2 被发现：genBack43<String>() 显式泛型返回第 46 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263m2_expected" "$TMP/out"

check "变异 263n1 改动了守卫（_ref_beats 允许原生 suspend 淘汰参数更特化的普通函数）" \
  mutate "$TMP/mut263n1" \
  '/def _ref_beats/,/if not dbg_beat:/s/if not all(cf_r/if (not (bool(da.get("_is_suspend")) == bool(exp_susp_f)) and (bool(pb.get("_is_suspend")) == bool(exp_susp_f))) or not all(cf_r/'
BIN="$TMP/mut263n1/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":48 " "$TMP/b43a_expected" > "$TMP/mut263n1_expected"
check "变异 263n1 被发现：普通 debug 更特化胜出 第 48 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263n1_expected" "$TMP/out"

check "变异 263n2 改动了守卫（_ref_beats 仅撤销未适配形参长度胜出默认参数适配）" \
  mutate "$TMP/mut263n2" \
  '/def _ref_beats/,/if not dbg_beat:/s/if len(da_pts) < exp_n_f or len(pb_pts) < exp_n_f:/if len(da_pts) != len(pb_pts):/'
BIN="$TMP/mut263n2/architecture_guard.sh" guard "$RB43A" --strict; BIN=
grep -vF ":50 " "$TMP/b43a_expected" > "$TMP/mut263n2_expected"
check "变异 263n2 被发现：默认参数适配第 50 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263n2_expected" "$TMP/out"

RB44A=$(new_repo b3b44-a)
register "$RB44A"
kt "$RB44A" "$DBG" "$DBGP" \
  'fun capOut44(x: Int) = 2' \
  'fun topNva44(x: Array<Int>) = 2' \
  'fun topLam44(x: String) = 2' \
  'fun refExtLbl44(x: Int) = 2' \
  'fun refStrLit44(x: Int) = 2' \
  'fun refNullType44(x: Int) = 2' \
  'fun refStarExpr44(x: Int) = 2' \
  'fun refFqnExpr44(x: Int) = 2' \
  'fun refImpBeats44(x: Int) = 2' \
  'fun facLamAlias44(x: Int) = 2' \
  'fun ctorUnitStar44(x: String) = 2' \
  'fun refFourChain44(x: Int) = 2' \
  'fun refTwoChain44(x: Int) = 2' \
  'fun suspSpecDef44(x: Int, y: Int = 1) = 2' \
  'suspend fun suspDefCnt44(x: Int, y: Int = 1) = 2'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/library/LibB344A.kt" "com.saschl.cameragps.library" \
  'fun starBack44() = "s"' \
  'fun fqnBack44() = "s"' \
  'fun impBack44() = "s"' \
  'fun starUnit44() = kotlin.Unit'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/LocalB344A.kt" "$DBGP" \
  'fun impAlias44(): Int = 1'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/Step1B44.kt" "$DBGP" \
  'fun step1_44() = step2_44()'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/Step2B44.kt" "$DBGP" \
  'fun step2_44() = step3_44()'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/Step3B44.kt" "$DBGP" \
  'fun step3_44() = step4_44()'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/Step4B44.kt" "$DBGP" \
  'fun step4_44() = "s"'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/TwoStep1B44.kt" "$DBGP" \
  'fun twoStep1_44() = twoStep2_44()'
kt "$RB44A" "app/src/main/java/com/saschl/cameragps/debug/TwoStep2B44.kt" "$DBGP" \
  'fun twoStep2_44() = "s"'
B44AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB344A.kt"
kt "$RB44A" "$B44AUSE" "$DBGP" \
  'import com.saschl.cameragps.library.impBack44 as impAlias44' \
  'import com.saschl.cameragps.library.*' \
  'private fun refStarExpr44(x: String) = 1' \
  'private fun lblStar44() = starBack44()' \
  'class Tier44C { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'class Tier44N { fun call(a: (String) -> Int, b: (LblNull44?) -> Int) = 1; val call: ((Int) -> Int, (LblNull44?) -> String) -> Int = { _, _ -> 2 } }' \
  'class BoxCapOut44 private constructor() { companion object { operator fun <T> invoke(xs: MutableList<T>): (T) -> Int = { 1 } } }' \
  'fun useCapOut44(xs: MutableList<out Int>): Int { val capOut44 = BoxCapOut44(xs); return capOut44(1) }' \
  'private fun <T> topFactoryNva44(vararg values: T): (T) -> Int = { 1 }' \
  'fun useTopNva44(v: Array<Int>): Int { val topNva44 = topFactoryNva44(values = v); return topNva44(v) }' \
  'private fun <T> topFactoryLam44(f: () -> T): (T) -> Int = { 1 }' \
  'fun useTopLam44(): Int { val topLam44 = topFactoryLam44 { 1 }; return topLam44("s") }' \
  'class LblExt44; private fun LblExt44.lbl44(): String = "s"; private fun refExtLbl44(x: String) = 1' \
  'fun LblExt44.useExtLbl44(c: Tier44C) = c.call(::refExtLbl44, this@useExtLbl44::lbl44)' \
  'private fun String.strLbl44(): String = this; private fun refStrLit44(x: String) = 1' \
  'fun useStrLit44(c: Tier44C) = c.call(::refStrLit44, "s"::strLbl44)' \
  'class LblNull44; private fun LblNull44?.nullExt44(): String = "s"; private fun refNullType44(x: String) = 1' \
  'fun useNullType44(c: Tier44N) = c.call(::refNullType44, LblNull44?::nullExt44)' \
  'fun useStarExpr44(c: Tier44C) = c.call(::refStarExpr44, ::lblStar44)' \
  'private fun lblFqn44() = com.saschl.cameragps.library.fqnBack44(); private fun refFqnExpr44(x: String) = 1' \
  'fun useFqnExpr44(c: Tier44C) = c.call(::refFqnExpr44, ::lblFqn44)' \
  'private fun lblImp44() = impAlias44(); private fun refImpBeats44(x: String) = 1' \
  'fun useImpBeats44(c: Tier44C) = c.call(::refImpBeats44, ::lblImp44)' \
  'private fun facLamAlias44(x: String) = 1; class BoxLamAlias44 private constructor() { companion object { operator fun <T> invoke(f: () -> T): (T) -> Int = { 1 } } }' \
  'fun useLamAlias44(): Int { val facLamAlias44 = BoxLamAlias44 { impAlias44() }; return facLamAlias44(1) }' \
  'interface HolderU44<in T>; class CtorUnitStar44<T, U : HolderU44<T>>(x: T, y: U) { operator fun invoke(s: String) = 1; companion object { operator fun invoke(x: Int, y: HolderU44<String>) = starUnit44() } }' \
  'fun useUnitStar44(xs: HolderU44<String>): Int { val ctorUnitStar44 = CtorUnitStar44(1, xs); return ctorUnitStar44("x") }' \
  'private fun lblFour44() = step1_44(); private fun refFourChain44(x: String) = 1' \
  'fun useFourChain44(c: Tier44C) = c.call(::refFourChain44, ::lblFour44)' \
  'private fun lblTwo44() = twoStep1_44(); private fun refTwoChain44(x: String) = 1' \
  'fun useTwoChain44(c: Tier44C) = c.call(::refTwoChain44, ::lblTwo44)' \
  'fun takeSusp44(cb: suspend (Int) -> Int) = 1' \
  'private suspend fun suspSpecDef44(x: Number) = 1; fun useSuspSpecDef44() = takeSusp44(::suspSpecDef44)' \
  'private suspend fun suspDefCnt44(x: Int, y: Int = 1, z: Int = 2) = 1; fun useSuspDefCnt44() = takeSusp44(::suspDefCnt44)'
guard "$RB44A" --strict; W44A=$RC; cp "$TMP/out" "$TMP/w44a_out"
commit "$RB44A" "fixture b3b44-a"
{ echo "R7 $B44AUSE:9 → $DBGP.capOut44"
  echo "R7 $B44AUSE:11 → $DBGP.topNva44"
  echo "R7 $B44AUSE:13 → $DBGP.topLam44"
  echo "R7 $B44AUSE:15 → $DBGP.refExtLbl44"
  echo "R7 $B44AUSE:17 → $DBGP.refStrLit44"
  echo "R7 $B44AUSE:19 → $DBGP.refNullType44"
  echo "R7 $B44AUSE:20 → $DBGP.refStarExpr44"
  echo "R7 $B44AUSE:22 → $DBGP.refFqnExpr44"
  echo "R7 $B44AUSE:24 → $DBGP.refImpBeats44"
  echo "R7 $B44AUSE:26 → $DBGP.facLamAlias44"
  echo "R7 $B44AUSE:28 → $DBGP.ctorUnitStar44"
  echo "R7 $B44AUSE:30 → $DBGP.refFourChain44"
  echo "R7 $B44AUSE:32 → $DBGP.refTwoChain44"
  echo "R7 $B44AUSE:34 → $DBGP.suspSpecDef44"
  echo "R7 $B44AUSE:35 → $DBGP.suspDefCnt44"
} > "$TMP/b44a_expected"
guard "$RB44A" --strict --git-ref HEAD
R44A=$RC; cp "$TMP/out" "$TMP/r44a_out"
check "B3-B44A 捕获方向/普通泛型槽/标签与字面量与可空类型引用/星号与FQN与别名优先/四步链与默认参数数量精确命中 15 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W44A" "$R44A" "$TMP/b44a_expected" "$TMP/w44a_out" "$TMP/r44a_out"

RB44AC=$(new_repo b3b44-controls)
register "$RB44AC"
kt "$RB44AC" "$DBG" "$DBGP" \
  'fun capInOk44(x: String) = 2' \
  'fun topNvaOk44(x: String) = 2' \
  'fun dequeQueueOk44(x: String) = 2' \
  'fun refQualMemOk44(x: Int) = 2' \
  'suspend fun suspWiderOk44(x: Number) = 2' \
  'suspend fun suspMoreDefOk44(x: Int, y: Int = 1, z: Int = 2) = 2'
B44ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB344AC.kt"
kt "$RB44AC" "$B44ACUSE" "$DBGP" \
  'class Wrong44' \
  'class BoxCapInOk44 private constructor() { companion object { operator fun <T> invoke(xs: MutableList<T>): (T) -> Int = { 1 } } }' \
  'fun useCapInOk44(xs: MutableList<in Int>): Int { val capInOk44 = BoxCapInOk44(xs); return capInOk44(1) }' \
  'private fun <T> topFactoryNvaOk44(vararg values: T): (T) -> Int = { 1 }' \
  'fun useTopNvaOk44(v: Array<Int>): Int { val topNvaOk44 = topFactoryNvaOk44(values = v); return topNvaOk44(1) }' \
  'class BoxDequeOk44 private constructor() { companion object { operator fun <T> invoke(a: java.util.Queue<T>): (String) -> Int = { 1 }; operator fun <T> invoke(a: Collection<T>): Wrong44 = Wrong44() } }' \
  'fun useDequeOk44(a: java.util.ArrayDeque<Int>): Int { val dequeQueueOk44 = BoxDequeOk44(a); return dequeQueueOk44("x") }' \
  'class Tier44CC { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'private fun qualBack44(): String = "s"; object HolderQ44 { fun qualBack44(): Int = 1 }' \
  'private fun lblQualOk44() = HolderQ44.qualBack44(); private fun refQualMemOk44(x: String) = 1' \
  'fun useQualMemOk44(c: Tier44CC) = c.call(::refQualMemOk44, ::lblQualOk44)' \
  'fun takeSusp44C(cb: suspend (Int) -> Int) = 1' \
  'private fun suspWiderOk44(x: Int, y: Int = 1) = 1; fun useSuspWiderOk44() = takeSusp44C(::suspWiderOk44)' \
  'private suspend fun suspMoreDefOk44(x: Int, y: Int = 1) = 1; fun useSuspMoreDefOk44() = takeSusp44C(::suspMoreDefOk44)'
guard "$RB44AC" --strict; W44AC=$RC
commit "$RB44AC" "fixture b3b44-controls"
guard "$RB44AC" --strict --git-ref HEAD; R44AC=$RC
check "B3-B44 正向对照全部放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W44AC" "$R44AC"

check "变异 263f2 改动了守卫（_classify_arg_shape 撤销 kotlin.Unit 全限定单例识别）" \
  mutate "$TMP/mut263f2" \
  '/def _classify_arg_shape/,/def _arg_spec/s/tokens\[lo\]\[0\] == "kotlin"/False/'
BIN="$TMP/mut263f2/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":28 " "$TMP/b44a_expected" > "$TMP/mut263f2_expected"
check "变异 263f2 被发现：= kotlin.Unit 第 28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263f2_expected" "$TMP/out"

check "变异 263m3 改动了守卫（_build_project_types 将多轮收敛降为单遍解析）" \
  mutate "$TMP/mut263m3" \
  '/^def _build_project_types/,/^def scan/s/while True:/for _re_once in range(1):/'
BIN="$TMP/mut263m3/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vE ":(30|32) " "$TMP/b44a_expected" > "$TMP/mut263m3_expected"
check "变异 263m3 被发现：单遍解析丢失两跳与四跳链第 30/32 行" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut263m3_expected" "$TMP/out"

check "变异 264a 改动了守卫（_arg_shape_compatible 放行标量字面量进入 captured_out 槽）" \
  mutate "$TMP/mut264a" \
  '/def _arg_shape_compatible/,/def _vararg_array_compatible/s/if p_kind == "captured_out":/if False:/'
BIN="$TMP/mut264a/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":9 " "$TMP/b44a_expected" > "$TMP/mut264a_expected"
check "变异 264a 被发现：BoxCapOut44(xs)(1) 第 9 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264a_expected" "$TMP/out"

check "变异 264b 改动了守卫（_resolve_call_expr_ret_key 退回忽略普通函数命名 vararg 与 lambda 槽）" \
  mutate "$TMP/mut264b" \
  '/^def _extract_from_slots/,/^def _reduce_inferred_tp_map/s/if is_spread or is_va_named:/if is_spread:/'
BIN="$TMP/mut264b/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":11 " "$TMP/b44a_expected" > "$TMP/mut264b_expected"
check "变异 264b 被发现（正例）：topFactoryNva44(values = v) 第 11 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264b_expected" "$TMP/out"
BIN="$TMP/mut264b/architecture_guard.sh" guard "$RB44AC" --strict; BIN=
printf 'R7 %s:6 → %s.topNvaOk44\n' "$B44ACUSE" "$DBGP" > "$TMP/mut264b_ctrl_expected"
check "变异 264b 被发现（对照）：topFactoryNvaOk44 第 6 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264b_ctrl_expected" "$TMP/out"

check "变异 264b2 改动了守卫（_extract_from_slots 撤销尾随 lambda 实参绑定提取）" \
  mutate "$TMP/mut264b2" \
  '/^def _extract_from_slots/,/^def _reduce_inferred_tp_map/s/arg_k = _lambda_arg_to_fn_key(has_lambda_val, p_t)/arg_k = None/'
BIN="$TMP/mut264b2/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vE ":(13|26) " "$TMP/b44a_expected" > "$TMP/mut264b2_expected"
check "变异 264b2 被发现：topFactoryLam44 与 BoxLamAlias44 第 13/26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264b2_expected" "$TMP/out"

check "变异 264c 改动了守卫（_SINGLE_ARG_COLLECTION_SUPERS 仅撤销 ArrayDeque 的 Queue/Deque 继承）" \
  mutate "$TMP/mut264c" \
  '/^_SINGLE_ARG_COLLECTION_SUPERS =/,/^}/s/\("java\.util\.ArrayDeque": frozenset({\)"java\.util\.Deque", "java\.util\.Queue", "Deque", "Queue", /\1/'
BIN="$TMP/mut264c/architecture_guard.sh" guard "$RB44AC" --strict; BIN=
printf 'R7 %s:8 → %s.dequeQueueOk44\n' "$B44ACUSE" "$DBGP" > "$TMP/mut264c_ctrl_expected"
check "变异 264c 被发现：ArrayDeque<Int> 匹配 Queue 撤销后第 8 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264c_ctrl_expected" "$TMP/out"

check "变异 264d 改动了守卫（_resolve_this_receiver_key 撤销扩展函数体 brace_label 接收者）" \
  mutate "$TMP/mut264d" \
  '/def _resolve_this_receiver_key/,/def _is_object_canon/s/if entry\.get("brace_label") == label and entry\.get("implicit_receiver") is not None:/if False:/'
BIN="$TMP/mut264d/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":15 " "$TMP/b44a_expected" > "$TMP/mut264d_expected"
check "变异 264d 被发现：this@useExtLbl44::lbl44 第 15 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264d_expected" "$TMP/out"

check "变异 264e 改动了守卫（_infer_expr_type 撤销字面量 ::ext 接收者推导）" \
  mutate "$TMP/mut264e" \
  '/def _infer_expr_type/,/def _collect_recv_member_cands/s/first_tk in ("<literal>", "true", "false")/False/'
BIN="$TMP/mut264e/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":17 " "$TMP/b44a_expected" > "$TMP/mut264e_expected"
check "变异 264e 被发现：\"s\"::strLbl44 第 17 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264e_expected" "$TMP/out"

check "变异 264f 改动了守卫（_lookup_callable_ref_cands 撤销未绑定可空类型 ? 后缀接受）" \
  mutate "$TMP/mut264f" \
  '/while pos_t < lhs_hi and tokens\[pos_t\]\[0\] == "?":/s/tokens\[pos_t\]\[0\] == "?"/False/'
BIN="$TMP/mut264f/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":19 " "$TMP/b44a_expected" > "$TMP/mut264f_expected"
check "变异 264f 被发现：LblNull44?::nullExt44 第 19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264f_expected" "$TMP/out"

check "变异 264g 改动了守卫（parse_declarations 撤销 start_index 跳过 import .* 文件头边界）" \
  mutate "$TMP/mut264g" \
  '/def parse_declarations/,/def current_container_names/s/stmt_boundary_by_depth = {0: start_index}/stmt_boundary_by_depth = {0: 0}/'
BIN="$TMP/mut264g/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":20 " "$TMP/b44a_expected" > "$TMP/mut264g_expected"
check "变异 264g 被发现：import .* 紧跟 private fun 第 20 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264g_expected" "$TMP/out"

check "变异 264h 改动了守卫（_dotted_pkg_top_fun_cands 撤销包全限定表达式体调用查找）" \
  mutate "$TMP/mut264h" \
  '/^def _dotted_pkg_top_fun_cands/,/^def _resolve_call_expr_ret_key/s/out = list(project_types\.get("prod_top_fun_sigs", {})\.get(f"{lhs_p}\.{fname}", ())) if project_types else \[\]/out = []/'
BIN="$TMP/mut264h/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":22 " "$TMP/b44a_expected" > "$TMP/mut264h_expected"
check "变异 264h 被发现：com.saschl.cameragps.library.fqnBack44() 第 22 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264h_expected" "$TMP/out"

check "变异 264i 改动了守卫（_prod_top_fun_cands 撤销显式别名导入优于同包同名函数）" \
  mutate "$TMP/mut264i" \
  '/^def _prod_top_fun_cands/,/^def _dotted_pkg_top_fun_cands/s/if call_spec is not None:/if False:/'
BIN="$TMP/mut264i/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":26 " "$TMP/b44a_expected" > "$TMP/mut264i_expected"
check "变异 264i 被发现：_prod_top_fun_cands 优先级撤销后 Box { impAlias44() } 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264i_expected" "$TMP/out"

check "变异 264j 改动了守卫（_br_cands 允许点号限定调用混入未限定顶层同名候选）" \
  mutate "$TMP/mut264j" \
  '/def _br_cands/,/return _resolve_call_expr_ret_key/s/if c_idx == bl:/if True:/'
BIN="$TMP/mut264j/architecture_guard.sh" guard "$RB44AC" --strict; BIN=
printf 'R7 %s:12 → %s.refQualMemOk44\n' "$B44ACUSE" "$DBGP" > "$TMP/mut264j_ctrl_expected"
check "变异 264j 被发现：HolderQ44.qualBack44() 回退顶层同名第 12 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264j_ctrl_expected" "$TMP/out"

check "变异 264k 改动了守卫（_build_project_types 将收敛上限降为 2 遍，截断四文件调用链）" \
  mutate "$TMP/mut264k" \
  '/^def _build_project_types/,/^def scan/s/while True:/for _re_two in range(2):/'
BIN="$TMP/mut264k/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":30 " "$TMP/b44a_expected" > "$TMP/mut264k_expected"
check "变异 264k 被发现：四文件链第 30 行漏报而两文件链第 32 行保留" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264k_expected" "$TMP/out"

check "变异 264l1 改动了守卫（_ref_beats 撤销先于默认参数数比较的参数特化优先）" \
  mutate "$TMP/mut264l1" \
  '/def _ref_beats/,/if not dbg_beat:/s/if len(da_pts) < exp_n_f or len(pb_pts) < exp_n_f:/if len(da_pts) < exp_n_f or len(pb_pts) < exp_n_f or (len(da_pts) > exp_n_f and len(pb_pts) == exp_n_f):/'
BIN="$TMP/mut264l1/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":34 " "$TMP/b44a_expected" > "$TMP/mut264l1_expected"
check "变异 264l1 被发现：debug 更特化但带默认参数第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264l1_expected" "$TMP/out"

check "变异 264l2 改动了守卫（_ref_beats 撤销默认参数使用数比较）" \
  mutate "$TMP/mut264l2" \
  '/def _ref_beats/,/if not dbg_beat:/s/if len(da_pts) < len(pb_pts):/if len(da_pts) == exp_n_f and len(pb_pts) > exp_n_f:/'
BIN="$TMP/mut264l2/architecture_guard.sh" guard "$RB44A" --strict; BIN=
grep -vF ":35 " "$TMP/b44a_expected" > "$TMP/mut264l2_expected"
check "变异 264l2 被发现：默认参数数量 1 vs 2 第 35 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264l2_expected" "$TMP/out"

check "单测 B3-B45 _subst_mvar_ref 与 _subst_type_key 对 captured_out/captured_in 自引用替换为无异常准确结果" \
  env PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$HERE" python3 -c '
import architecture_guard as ag
t_ref = ("captured_out", ("declared", ("Node", (("", ("mvar_ref", "T", False)),)), False), False)
s1 = ag._subst_mvar_ref(t_ref, "T", ("declared", "Leaf", False))
assert s1 == ("captured_out", ("declared", ("Node", (("", ("declared", "Leaf", False)),)), False), False), s1
t_sub = ("captured_out", ("declared", ("Node", (("", ("ext", ("U",), False)),)), False), False)
s2 = ag._subst_type_key(t_sub, {"U": ("", ("ext", ("Int",), True))})
assert s2 == ("captured_out", ("declared", ("Node", (("", ("ext", ("Int",), True)),)), False), False), s2
s3 = ag._subst_type_key(("captured_in", ("ext", ("U",), False), False), {"U": ("", ("ext", ("Int",), True))})
assert s3 == ("captured_in", ("ext", ("Int",), True), True), s3
'

RB45A=$(new_repo b3b45-a)
register "$RB45A"
kt "$RB45A" "$DBG" "$DBGP" \
  'fun srcSelfHit45(x: String) = 2' \
  'fun outNullWriteHit45(x: String) = 2' \
  'fun outNullReadHit45(x: String) = 2' \
  'fun inNullHit45(x: String) = 2' \
  'fun keepCapHit45(x: String) = 2' \
  'fun aliasLocalFunHit45(x: String) = 2' \
  'fun aliasLocalValHit45(x: String) = 2' \
  'fun foreignObjHit45(x: String) = 2' \
  'fun foreignCompHit45(x: String) = 2' \
  'fun memberPkgHit45(x: String) = 2' \
  'fun memberDirectHit45(x: String) = 2' \
  'fun chain17Hit45(x: String) = 2'
kt "$RB45A" "app/src/main/java/com/saschl/cameragps/library/LibB345A.kt" "com.saschl.cameragps.library" \
  'fun impAlias45(): String = "lib"' \
  'fun backing45(): String = "lib"' \
  'object ForeignObj45 { fun hold45(): String = "lib" }' \
  'class ForeignComp45 { companion object { fun compHold45(): String = "lib" } }'
for step_i in $(seq 1 17); do
  nxt_s='"s"'
  if [ "$step_i" -lt 17 ]; then
    nxt_s=$(printf 'step%02d_45()' $((step_i + 1)))
  fi
  kt "$RB45A" "$(printf 'app/src/main/java/com/saschl/cameragps/debug/Step%02dB45.kt' "$step_i")" "$DBGP" \
    "$(printf 'fun step%02d_45() = %s' "$step_i" "$nxt_s")"
done
kt "$RB45A" "app/src/main/java/com/saschl/cameragps/debug/CycleB45.kt" "$DBGP" \
  'fun cycA45(): Int = cycB45()' \
  'fun cycB45(): Int = cycA45()'
B45AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB345A.kt"
kt "$RB45A" "$B45AUSE" "$DBGP" \
  'import com.saschl.cameragps.library.impAlias45 as hidden45' \
  'import com.saschl.cameragps.library.ForeignObj45' \
  'import com.saschl.cameragps.library.ForeignComp45' \
  'class TierS45 { fun call(a: (Int) -> Int, b: () -> String) = 1; val call: ((String) -> Int, () -> Int) -> Int = { _, _ -> 2 } }' \
  'class TierI45 { fun call(a: (Int) -> Int, b: () -> Int) = 1; val call: ((String) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'class TierV45 { fun call(a: (Int) -> Int, v: String) = 1; val call: ((String) -> Int, Int) -> Int = { _, _ -> 2 } }' \
  'interface Self45<T : Self45<T>>; interface Source45<T : Self45<T>> { fun get(i: Int): T }; class Sub45 : Self45<Sub45>' \
  'private fun srcSelfHit45(x: Int) = 1' \
  'class TierSelf45 { fun call(a: (String) -> Int, b: (Source45<out Sub45>, Int) -> Self45<out Sub45>) = 1; val call: ((Int) -> Int, (Source45<out Sub45>, Int) -> String) -> Int = { _, _ -> 2 } }' \
  'fun useSelf45(c: TierSelf45) = c.call(::srcSelfHit45, Source45<out Sub45>::get)' \
  'private fun outNullWriteHit45(x: Int) = 1; private fun outNullReadHit45(x: Int) = 1' \
  'private fun <T> mkSink45(xs: MutableList<T>): (T) -> Int = { 1 }; private fun <T> peekOut45(xs: MutableList<T>): T = xs[0]' \
  'class TierNullS45 { fun call(a: (Int) -> Int, b: (Nothing?) -> Int) = 1; val call: ((String) -> Int, (Nothing) -> Int) -> Int = { _, _ -> 2 } }' \
  'class TierNullR45 { fun call(a: (Int) -> Int, x: Int) = 1; val call: ((String) -> Int, Int?) -> Int = { _, _ -> 2 } }' \
  'fun useOutNullWrite45(c: TierNullS45, xs: MutableList<out Int?>) = c.call(::outNullWriteHit45, mkSink45(xs))' \
  'fun useOutNullRead45(c: TierNullR45, xs: MutableList<out Int?>) = c.call(::outNullReadHit45, peekOut45(xs))' \
  'private fun inNullHit45(x: Int) = 1' \
  'class TierNullIn45 { fun call(a: (String) -> Int, b: (Nothing?) -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'fun useInNull45(c: TierNullIn45, xs: MutableList<in Int?>) = c.call(::inNullHit45, mkSink45(xs))' \
  'private fun keepCapHit45(x: Int) = 1; private fun <T> keep45(f: (T) -> Int): (T) -> Int = f' \
  'class TierKeep45 { fun call(a: (Int) -> Int, b: () -> String) = 1; val call: ((String) -> Int, (Nothing) -> Int) -> Int = { _, _ -> 2 } }' \
  'fun useKeep45(c: TierKeep45, xs: MutableList<out Int>) = c.call(::keepCapHit45, keep45(mkSink45(xs)))' \
  'private fun aliasLocalFunHit45(x: Int) = 1' \
  'fun useAliasLocalFun45(c: TierV45): Int {' \
  '    fun hidden45(): Int = 1' \
  '    return c.call(::aliasLocalFunHit45, hidden45())' \
  '}' \
  'private fun aliasLocalValHit45(x: Int) = 1; fun useAliasLocalVal45(c: TierV45): Int { val hidden45: () -> Int = { 1 }; return c.call(::aliasLocalValHit45, hidden45()) }' \
  'private fun foreignObjHit45(x: Int) = 1; private fun lblForeignObj45() = ForeignObj45.hold45(); fun useForeignObj45(c: TierI45) = c.call(::foreignObjHit45, ::lblForeignObj45)' \
  'private fun foreignCompHit45(x: Int) = 1; private fun lblForeignComp45() = ForeignComp45.compHold45(); fun useForeignComp45(c: TierI45) = c.call(::foreignCompHit45, ::lblForeignComp45)' \
  'private fun memberPkgHit45(x: Int) = 1; private fun memberDirectHit45(x: Int) = 1' \
  'class Leaf45 { fun backing45(): Int = 1 }; class Inner45(val library: Leaf45); class Mid45(val cameragps: Inner45); class Root45(val saschl: Mid45)' \
  'private val com = Root45(Mid45(Inner45(Leaf45())))' \
  'private fun lblMemberPkg45() = com.saschl.cameragps.library.backing45()' \
  'fun useMemberPkg45(c: TierS45) = c.call(::memberPkgHit45, ::lblMemberPkg45)' \
  'fun useMemberDirect45(c: TierV45) = c.call(::memberDirectHit45, com.saschl.cameragps.library.backing45())' \
  'private fun chain17Hit45(x: Int) = 1; private fun lbl17_45() = step01_45(); fun use17_45(c: TierI45) = c.call(::chain17Hit45, ::lbl17_45)'
guard "$RB45A" --strict; W45A=$RC; cp "$TMP/out" "$TMP/w45a_out"
commit "$RB45A" "fixture b3b45-a"
{ echo "R7 $B45AUSE:11 → $DBGP.srcSelfHit45"
  echo "R7 $B45AUSE:16 → $DBGP.outNullWriteHit45"
  echo "R7 $B45AUSE:17 → $DBGP.outNullReadHit45"
  echo "R7 $B45AUSE:20 → $DBGP.inNullHit45"
  echo "R7 $B45AUSE:23 → $DBGP.keepCapHit45"
  echo "R7 $B45AUSE:27 → $DBGP.aliasLocalFunHit45"
  echo "R7 $B45AUSE:29 → $DBGP.aliasLocalValHit45"
  echo "R7 $B45AUSE:30 → $DBGP.foreignObjHit45"
  echo "R7 $B45AUSE:31 → $DBGP.foreignCompHit45"
  echo "R7 $B45AUSE:36 → $DBGP.memberPkgHit45"
  echo "R7 $B45AUSE:37 → $DBGP.memberDirectHit45"
  echo "R7 $B45AUSE:38 → $DBGP.chain17Hit45"
} > "$TMP/b45a_expected"
guard "$RB45A" --strict --git-ref HEAD
R45A=$RC; cp "$TMP/out" "$TMP/r45a_out"
check "B3-B45A 自引用捕获/捕获可空性/泛型透传/局部遮蔽别名/跨文件静态与成员路径/17 文件链精确命中 12 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W45A" "$R45A" "$TMP/b45a_expected" "$TMP/w45a_out" "$TMP/r45a_out"

RB45AC=$(new_repo b3b45-controls)
register "$RB45AC"
kt "$RB45AC" "$DBG" "$DBGP" \
  'fun inNonNullCtrlHit45(x: String) = 2' \
  'fun inAnyCtrlHit45(x: String) = 2' \
  'fun aliasTopCtrlHit45(x: String) = 2' \
  'fun lubDequeOk45(x: String) = 2' \
  'fun shadowUnkOk45(x: String) = 2'
kt "$RB45AC" "app/src/main/java/com/saschl/cameragps/library/LibB345AC.kt" "com.saschl.cameragps.library" \
  'fun impAlias45(): String = "lib"' \
  'fun shadowBack45(): String = "lib"'
kt "$RB45AC" "app/src/main/java/com/saschl/cameragps/debug/SiblingB45AC.kt" "$DBGP" \
  'fun topHidden45(): Int = 1'
B45ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB345AC.kt"
kt "$RB45AC" "$B45ACUSE" "$DBGP" \
  'import com.saschl.cameragps.library.impAlias45 as topHidden45' \
  'class Wrong45' \
  'class TierIC45 { fun call(a: (Int) -> Int, b: () -> String) = 1; val call: ((String) -> Int, () -> Int) -> Int = { _, _ -> 2 } }' \
  'private fun <T> mkSinkC45(xs: MutableList<T>): (T) -> Int = { 1 }; private fun <T> peekInC45(xs: MutableList<T>): T = xs[0]' \
  'private fun inNonNullCtrlHit45(x: Int) = 1' \
  'class TierInNonNullC45 { fun call(a: (String) -> Int, b: (Nothing?) -> Int) = 1; val call: ((Int) -> Int, (Nothing) -> Int) -> Int = { _, _ -> 2 } }' \
  'fun useInNonNullCtrl45(c: TierInNonNullC45, xs: MutableList<in Int>) = c.call(::inNonNullCtrlHit45, mkSinkC45(xs))' \
  'private fun inAnyCtrlHit45(x: Int) = 1' \
  'class TierInAnyC45 { fun call(a: (String) -> Int, x: Any) = 1; val call: ((Int) -> Int, Any?) -> Int = { _, _ -> 2 } }' \
  'fun useInAnyCtrl45(c: TierInAnyC45, xs: MutableList<in Int>) = c.call(::inAnyCtrlHit45, peekInC45(xs))' \
  'private fun aliasTopCtrlHit45(x: Int) = 1; fun useAliasTopCtrl45(c: TierIC45) = c.call(::aliasTopCtrlHit45, ::topHidden45)' \
  'class BoxLubOk45 private constructor() { companion object { operator fun <T> invoke(a: java.util.Queue<T>): (String) -> Int = { 1 }; operator fun <T> invoke(a: Collection<T>): Wrong45 = Wrong45() } }' \
  'fun useLubDequeOk45(flag: Boolean, a: java.util.ArrayDeque<Int>, b: java.util.LinkedList<Int>): Int { val lubDequeOk45 = BoxLubOk45(if (flag) a else b); return lubDequeOk45("x") }' \
  'interface LeafS45 { fun shadowBack45(): Int }; interface InnerS45 { val library: LeafS45 }; interface MidS45 { val cameragps: InnerS45 }; interface RootS45 { val saschl: MidS45 }' \
  'private fun shadowUnkOk45(x: Int) = 1; private val unkSrc45: Any = Any(); private fun fake45(): Any = unkSrc45' \
  'class TierShad45 { fun call(a: (Int) -> Int, v: Int) = 1; val call: ((String) -> Int, String) -> Int = { _, _ -> 2 } }' \
  'fun useShadowUnkOk45(c: TierShad45, r: RootS45): Int { val com = fake45(); return if (com is RootS45) c.call(::shadowUnkOk45, com.saschl.cameragps.library.shadowBack45()) else 0 }'
guard "$RB45AC" --strict; W45AC=$RC
commit "$RB45AC" "fixture b3b45-controls"
guard "$RB45AC" --strict --git-ref HEAD; R45AC=$RC
check "B3-B45 正向对照全部放行（0 命中）" bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W45AC" "$R45AC"

check "变异 264c2 改动了守卫（_BUILTIN_SUPERTYPES 撤销 ArrayDeque 的 Deque/Queue 边）" \
  mutate "$TMP/mut264c2" \
  '/^_BUILTIN_SUPERTYPES =/,/^}/s/"java.util.ArrayDeque": frozenset({"java.util.AbstractCollection", "java.util.Deque", "java.util.Queue", "Deque", "Queue",/"java.util.ArrayDeque": frozenset({"java.util.AbstractCollection",/'
BIN="$TMP/mut264c2/architecture_guard.sh" guard "$RB45AC" --strict; BIN=
printf 'R7 %s:14 → %s.lubDequeOk45\n' "$B45ACUSE" "$DBGP" > "$TMP/mut264c2_ctrl_expected"
check "变异 264c2 被发现：ArrayDeque+LinkedList LUB 失配第 14 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264c2_ctrl_expected" "$TMP/out"

check "变异 264j2 改动了守卫（_cands_fn 撤销带包名点号调用的词法根变量拦截）" \
  mutate "$TMP/mut264j2" \
  '/def _cands_fn/,/def _lookup_callable_ref_cands/s/if tokens\[bl\]\[0\] == "this" or (is_identifier(tokens\[bl\]\[0\]) and _has_lexical_value(name(tokens\[bl\]\[0\]))):/if False:/'
BIN="$TMP/mut264j2/architecture_guard.sh" guard "$RB45AC" --strict; BIN=
printf 'R7 %s:18 → %s.shadowUnkOk45\n' "$B45ACUSE" "$DBGP" > "$TMP/mut264j2_ctrl_expected"
check "变异 264j2 被发现：_cands_fn 回退包全限定同名导致第 18 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264j2_ctrl_expected" "$TMP/out"

check "变异 265a1 改动了守卫（_cap_leaf 对 captured_out 撤销外层 NonNull）" \
  mutate "$TMP/mut265a1" \
  '/def _cap_leaf/,/return base_b/s/return _wrap_captured_key(f"captured_{cap_proj}", base_b, False)/return ("captured_out", base_b, base_b[2]) if cap_proj == "out" else _wrap_captured_key(f"captured_{cap_proj}", base_b, False)/'
BIN="$TMP/mut265a1/architecture_guard.sh" guard "$RB45A" --strict; BIN=
grep -vE ":16 " "$TMP/b45a_expected" > "$TMP/mut265a1_expected"
check "变异 265a1 被发现：OutNullableNull 第 16 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut265a1_expected" "$TMP/out"

check "变异 265a2 改动了守卫（_cap_leaf 对 captured_in 撤销外层 NonNull）" \
  mutate "$TMP/mut265a2" \
  '/def _cap_leaf/,/return base_b/s/return _wrap_captured_key(f"captured_{cap_proj}", base_b, False)/return ("captured_in", base_b, False) if cap_proj == "in" else _wrap_captured_key(f"captured_{cap_proj}", base_b, False)/'
BIN="$TMP/mut265a2/architecture_guard.sh" guard "$RB45A" --strict; BIN=
grep -vE ":20 " "$TMP/b45a_expected" > "$TMP/mut265a2_expected"
check "变异 265a2 被发现：InNullableNull 第 20 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut265a2_expected" "$TMP/out"

check "变异 265b 改动了守卫（_type_compatible 撤销 fn 参数 contravariant mvar 统一）" \
  mutate "$TMP/mut265b" \
  '/if a_kind in ("fn", "suspend_fn")/,/return _type_compatible(a_ret/s/if (rp is not None and rp\[0\] == "mvar")/if False/'
BIN="$TMP/mut265b/architecture_guard.sh" guard "$RB45A" --strict; BIN=
grep -vF ":23 " "$TMP/b45a_expected" > "$TMP/mut265b_expected"
check "变异 265b 被发现：keep45(mkSink45(xs)) 第 23 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut265b_expected" "$TMP/out"

check "变异 265c 改动了守卫（_cands_fn 撤销局部定义优于显式别名导入）" \
  mutate "$TMP/mut265c" \
  '/def _cands_fn/,/def _lookup_callable_ref_cands/s/if inner_c and _effective_matched_sigs(inner_c, cs, act_r):/if False:/'
BIN="$TMP/mut265c/architecture_guard.sh" guard "$RB45A" --strict; BIN=
grep -vE ":(27|29) " "$TMP/b45a_expected" > "$TMP/mut265c_expected"
check "变异 265c 被发现：局部 fun 与局部 val 遮蔽别名第 27/29 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut265c_expected" "$TMP/out"

check "变异 265d 改动了守卫（_build_project_types 撤销 base_pt 的 static_fun_sigs）" \
  mutate "$TMP/mut265d" \
  '/base_pt = {/,/}/s/"static_fun_sigs": static_fun_sigs,/"static_fun_sigs": {},/'
BIN="$TMP/mut265d/architecture_guard.sh" guard "$RB45A" --strict; BIN=
grep -vF ":31 " "$TMP/b45a_expected" > "$TMP/mut265d_expected"
check "变异 265d 被发现：ForeignComp45.compHold45() 第 31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut265d_expected" "$TMP/out"

check "变异 265e 改动了守卫（_build_project_types 撤销 17 步收敛，改回 16 步上限）" \
  mutate "$TMP/mut265e" \
  '/^def _build_project_types/,/^def scan/s/while True:/for _re_cap16 in range(16):/'
BIN="$TMP/mut265e/architecture_guard.sh" guard "$RB45A" --strict; BIN=
grep -vF ":38 " "$TMP/b45a_expected" > "$TMP/mut265e_expected"
check "变异 265e 被发现：17 文件链第 38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut265e_expected" "$TMP/out"

echo "变异 265e 被发现（留位结束），继续 B3-B46 复审回归" >/dev/null
RB46A=$(new_repo b3b46-a)
register "$RB46A"
kt "$RB46A" "$DBG" "$DBGP" \
  'fun contraNumAny46(x: String) = 2' \
  'fun contraNumNull46(x: Int?) = 2' \
  'fun contraIntNum46(x: Double) = 2' \
  'fun contraCharAny46(x: Int) = 2' \
  'fun compPropRef46(x: Int) = 2' \
  'fun compMixDir46(x: Int) = 2' \
  'fun objLam46(x: Int) = 2' \
  'fun compFac46(x: Int) = 2' \
  'fun memFbVal46(x: Int) = 2' \
  'fun chain49_46(x: Int) = 2' \
  'fun ctorNes46(x: Int) = 2'
kt "$RB46A" "app/src/main/java/com/saschl/cameragps/library/LibB346A.kt" "com.saschl.cameragps.library" \
  'class HolderComp46 { companion object { val backing: () -> String = { "s" } } }' \
  'class HolderMixed46 { companion object { fun backing(x: Int) = 1; val backing: () -> String = { "s" } } }' \
  'object ObjLam46 { val backing = { "s" } }' \
  'class CompFac46 { companion object { private fun make(): () -> String = { "s" }; val backing = make() } }'
for _s in $(seq -w 1 48); do
  _nx=$(printf "%02d" $((10#$_s + 1)))
  kt "$RB46A" "app/src/main/java/com/saschl/cameragps/library/Chain46_${_s}.kt" "com.saschl.cameragps.library" \
    "fun step${_s}_46() = step${_nx}_46()"
done
kt "$RB46A" "app/src/main/java/com/saschl/cameragps/library/Chain46_49.kt" "com.saschl.cameragps.library" \
  'fun step49_46() = "s"'
B46AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB346A.kt"
kt "$RB46A" "$B46AUSE" "$DBGP" \
  'import com.saschl.cameragps.library.*' \
  'private fun <T : Number> keepNum46(f: (T) -> Int): (T) -> Int = f; private fun supAny46(): (Any) -> Int = { 1 }' \
  'fun useContraNumAny46(): Int { val contraNumAny46 = keepNum46(supAny46()); return contraNumAny46("s") }' \
  'private fun supAnyNull46(): (Any?) -> Int = { 1 }' \
  'fun useContraNumNull46(): Int { val contraNumNull46 = keepNum46(supAnyNull46()); return contraNumNull46(null) }' \
  'private fun <T : Int> keepInt46(f: (T) -> Int): (T) -> Int = f; private fun supNum46(): (Number) -> Int = { 1 }' \
  'fun useContraIntNum46(): Int { val contraIntNum46 = keepInt46(supNum46()); return contraIntNum46(1.5) }' \
  'private fun <T : CharSequence> keepChar46(f: (T) -> Int): (T) -> Int = f' \
  'fun useContraCharAny46(): Int { val contraCharAny46 = keepChar46(supAny46()); return contraCharAny46(1) }' \
  'class Tier46 { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'class TierD46 { fun call(a: (String) -> Int, b: Int) = 1; val call: ((Int) -> Int, String) -> Int = { _, _ -> 2 } }' \
  'private fun compPropRef46(x: String) = 1; private fun lblComp46() = HolderComp46.backing(); fun useComp46(t: Tier46) = t.call(::compPropRef46, ::lblComp46)' \
  'private fun compMixDir46(x: String) = 1; fun useCompMix46(t: TierD46) = t.call(::compMixDir46, HolderMixed46.backing())' \
  'private fun objLam46(x: String) = 1; private fun lblObjLam46() = ObjLam46.backing(); fun useObjLam46(t: Tier46) = t.call(::objLam46, ::lblObjLam46)' \
  'private fun compFac46(x: String) = 1; private fun lblCompFac46() = CompFac46.backing(); fun useCompFac46(t: Tier46) = t.call(::compFac46, ::lblCompFac46)' \
  'class LeafMem46 { fun backing(x: String) = 1; val backing: (Int) -> String = { "s" } }; private val rootMem46 = LeafMem46()' \
  'private fun memFbVal46(x: String) = 1; private fun lblMemFb46() = rootMem46.backing(1); fun useMemFb46(t: Tier46) = t.call(::memFbVal46, ::lblMemFb46)' \
  'private fun chain49_46(x: String) = 1; private fun lblChain49_46() = step01_46(); fun useChain49_46(t: Tier46) = t.call(::chain49_46, ::lblChain49_46)' \
  'class LeafNes46 { fun backing() = "s" }; class MidNes46<T>(val m: T); class InnerNes46<T>(val i: T); class RootNes46<T>(val r: T)' \
  'private val nes46 = RootNes46(InnerNes46(MidNes46(LeafNes46())))' \
  'private fun ctorNes46(x: String) = 1; private fun lblNes46() = nes46.r.i.m.backing(); fun useNes46(t: Tier46) = t.call(::ctorNes46, ::lblNes46)'
guard "$RB46A" --strict; W46A=$RC; cp "$TMP/out" "$TMP/w46a_out"
commit "$RB46A" "fixture b3b46-a"
{ echo "R7 $B46AUSE:4 → $DBGP.contraNumAny46"
  echo "R7 $B46AUSE:6 → $DBGP.contraNumNull46"
  echo "R7 $B46AUSE:8 → $DBGP.contraIntNum46"
  echo "R7 $B46AUSE:10 → $DBGP.contraCharAny46"
  echo "R7 $B46AUSE:13 → $DBGP.compPropRef46"
  echo "R7 $B46AUSE:14 → $DBGP.compMixDir46"
  echo "R7 $B46AUSE:15 → $DBGP.objLam46"
  echo "R7 $B46AUSE:16 → $DBGP.compFac46"
  echo "R7 $B46AUSE:18 → $DBGP.memFbVal46"
  echo "R7 $B46AUSE:19 → $DBGP.chain49_46"
  echo "R7 $B46AUSE:22 → $DBGP.ctorNes46"
} > "$TMP/b46a_expected"
guard "$RB46A" --strict --git-ref HEAD; R46A=$RC; cp "$TMP/out" "$TMP/r46a_out"
check "B3-B46A 逆变上界/伴生去重/无标注属性/成员适用回退/49文件链/嵌套泛型构造精确命中 11 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W46A" "$R46A" "$TMP/b46a_expected" "$TMP/w46a_out" "$TMP/r46a_out"

RB46AC=$(new_repo b3b46-controls)
register "$RB46AC"
kt "$RB46AC" "$DBG" "$DBGP" \
  'fun linkedQueueOk46(x: String) = 2' \
  'fun contraNumOk46(x: Int) = 2' \
  'fun ownValAliasOk46(x: Int) = 2' \
  'fun ovrPropOk46(x: Int) = 2' \
  'fun starRootOk46(x: Int) = 2' \
  'fun starRootDirOk46(x: Int) = 2' \
  'fun aliasSafeOk46(x: Int) = 2'
kt "$RB46AC" "app/src/main/java/com/saschl/cameragps/library/Safe46.kt" "com.saschl.cameragps.library" \
  'val safe46: () -> Int = { 1 }; fun backingOk46() = "s"'
kt "$RB46AC" "app/src/main/java/com/saschl/cameragps/library/Ovr46.kt" "com.saschl.cameragps.library" \
  'interface BaseLeaf46 { fun backing(x: Int = 0): String }; class LeafOvr46 : BaseLeaf46 { override fun backing(x: Int) = "b"; fun backing() = 1 }' \
  'interface AlphaMid46 { val library: BaseLeaf46 }; class ZetaMid46(override val library: LeafOvr46) : AlphaMid46' \
  'class InnerOvr46(val cameragps: ZetaMid46); class RootOvr46(val saschl: InnerOvr46)'
kt "$RB46AC" "app/src/main/java/com/saschl/cameragps/librarystar/StarRoot46.kt" "com.saschl.cameragps.librarystar" \
  'class LeafStar46 { fun backingStar() = 1 }; class MidStar46<T>(val librarystar: T)' \
  'class InnerStar46<T>(val cameragps: MidStar46<T>); class RootStar46<T>(val saschl: InnerStar46<T>)' \
  'val com = RootStar46(InnerStar46(MidStar46(LeafStar46())))'
kt "$RB46AC" "app/src/main/java/com/saschl/cameragps/librarystar/BackingStar46.kt" "com.saschl.cameragps.librarystar" \
  'fun backingStar() = "s"'
kt "$RB46AC" "app/src/main/java/com/saschl/cameragps/debug/Other46.kt" "$DBGP" \
  'import com.saschl.cameragps.library.safe46 as loop46' \
  'class Hold46<T>(val x: T); fun <T> hold46(x: T): Hold46<T> = Hold46(x); fun other46() = hold46(loop46())' \
  'private fun lblSafe46() = loop46(); fun safeStr46() = lblSafe46()'
kt "$RB46AC" "app/src/main/java/com/saschl/cameragps/debug/Owner46.kt" "$DBGP" \
  'import com.saschl.cameragps.library.backingOk46 as hidden46' \
  'class Owner46 { private val hidden46: () -> Int = { 1 }; fun label() = hidden46() }'
B46ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB346AC.kt"
kt "$RB46AC" "$B46ACUSE" "$DBGP" \
  'import com.saschl.cameragps.library.InnerOvr46; import com.saschl.cameragps.library.LeafOvr46' \
  'import com.saschl.cameragps.library.RootOvr46; import com.saschl.cameragps.library.ZetaMid46' \
  'import com.saschl.cameragps.librarystar.*' \
  'fun loop46() = "s"' \
  'class Wrong46; class BoxQ46 private constructor() { companion object { operator fun <T> invoke(a: java.util.Queue<T>): (String) -> Int = { 1 }; operator fun <T> invoke(a: Collection<T>): Wrong46 = Wrong46() } }' \
  'fun useLinkedQueueOk46(a: java.util.LinkedList<Int>): Int { val linkedQueueOk46 = BoxQ46(a); return linkedQueueOk46("x") }' \
  'private fun <T : Number> keepNumOk46(f: (T) -> Int): (T) -> Int = f; private fun supAnyOk46(): (Any) -> Int = { 1 }' \
  'fun useContraNumOk46(): Int { val contraNumOk46 = keepNumOk46(supAnyOk46()); return contraNumOk46(1) }' \
  'class TierC46 { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'class TierDC46 { fun call(a: (String) -> Int, b: Int) = 1; val call: ((Int) -> Int, String) -> Int = { _, _ -> 2 } }' \
  'private fun ownValAliasOk46(x: String) = 1; fun useOwnValAliasOk46(t: TierC46, o: Owner46) = t.call(::ownValAliasOk46, o::label)' \
  'private val rootOvr46 = RootOvr46(InnerOvr46(ZetaMid46(LeafOvr46()))); private fun ovrPropOk46(x: String) = 1' \
  'private fun lblOvr46() = rootOvr46.saschl.cameragps.library.backing(); fun useOvrOk46(t: TierC46) = t.call(::ovrPropOk46, ::lblOvr46)' \
  'private fun starRootOk46(x: String) = 1; private fun lblStarRoot46() = com.saschl.cameragps.librarystar.backingStar(); fun useStarOk46(t: TierC46) = t.call(::starRootOk46, ::lblStarRoot46)' \
  'private fun starRootDirOk46(x: String) = 1; fun useStarDirOk46(t: TierDC46) = t.call(::starRootDirOk46, com.saschl.cameragps.librarystar.backingStar())' \
  'private fun aliasSafeOk46(x: String) = 1; class TierH46 { fun call(a: (Int) -> Int, b: Hold46<String>) = 1; val call: ((String) -> Int, Hold46<Int>) -> Int = { _, _ -> 2 } }; fun useAliasSafeOk46(t: TierH46) = t.call(::aliasSafeOk46, other46())'
guard "$RB46AC" --strict; W46AC=$RC
commit "$RB46AC" "fixture b3b46-controls"
guard "$RB46AC" --strict --git-ref HEAD; R46AC=$RC
check "B3-B46 正向对照全部放行（含导入别名防递归与 LinkedList/Queue，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W46AC" "$R46AC"

RB46CYC=$(new_repo b3b46-cyclic)
register "$RB46CYC"
kt "$RB46CYC" "$DBG" "$DBGP" 'fun cycOk46() = 2'
kt "$RB46CYC" "app/src/main/java/com/saschl/cameragps/debug/CycA46.kt" "$DBGP" \
  'class HoldCyc46<T>(val x: T); fun <T> holdCyc46(x: T): HoldCyc46<T> = HoldCyc46(x); fun loopCyc46() = otherCyc46()'
kt "$RB46CYC" "app/src/main/java/com/saschl/cameragps/debug/CycB46.kt" "$DBGP" \
  'fun otherCyc46() = holdCyc46(loopCyc46())'
guard "$RB46CYC" --strict; W46CYC=$RC
commit "$RB46CYC" "fixture b3b46-cyclic"
guard "$RB46CYC" --strict --git-ref HEAD; R46CYC=$RC
check "无类型跨文件相互递归收敛且不报 RecursionError（退出码非 2）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W46CYC" "$R46CYC"

check "变异 264c3 改动了守卫（_SINGLE_ARG_COLLECTION_SUPERS 仅撤销 LinkedList 的 Queue/Deque 边）" \
  mutate "$TMP/mut264c3" \
  '/^_SINGLE_ARG_COLLECTION_SUPERS =/,/^}/s/\("java\.util\.LinkedList": frozenset({"MutableList", "List", \)"java\.util\.Deque", "java\.util\.Queue", "Deque", "Queue", /\1/'
BIN="$TMP/mut264c3/architecture_guard.sh" guard "$RB46AC" --strict; BIN=
printf 'R7 %s:7 → %s.linkedQueueOk46\n' "$B46ACUSE" "$DBGP" > "$TMP/mut264c3_expected"
check "变异 264c3 被发现：LinkedList<Int> 匹配 Queue 撤销后第 7 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut264c3_expected" "$TMP/out"

check "变异 266a 改动了守卫（_build_project_types 仅撤销循环增长次数冻结门卫）" \
  mutate "$TMP/mut266a" \
  '/^def _build_project_types/,/^def scan/s/if sk in cyclic_slots and slot_grows\.get(sk, 0) >= 6:/if sk in cyclic_slots and False:/'
BIN="$TMP/mut266a/architecture_guard.sh" guard "$RB46CYC" --strict; BIN=
check "变异 266a 被发现：无类型递归触发 RecursionError（rc=2）" \
  rc_err 2 "RecursionError"

check "变异 266a2 改动了守卫（_br_cands 撤销显式导入可调用属性值解析）" \
  mutate "$TMP/mut266a2" \
  '/def _br_cands/,/def _br_static_obj_sigs/s/pt_vals\.get(imp_fqn), all_braces=br_braces/None, all_braces=br_braces/'
BIN="$TMP/mut266a2/architecture_guard.sh" guard "$RB46AC" --strict; BIN=
printf 'R7 %s:17 → %s.aliasSafeOk46\n' "$B46ACUSE" "$DBGP" > "$TMP/mut266a2_expected"
check "变异 266a2 被发现：safe46 as loop46 回退同包 fun 导致第 17 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266a2_expected" "$TMP/out"

check "变异 266d2 改动了守卫（_resolve_decl_types 撤销无箭头 lambda 属性返回值推导）" \
  mutate "$TMP/mut266d2" \
  '/def _resolve_decl_types/,/found\.companion_owner =/s/inf_k = (inf_k\[0\], (inf_k\[1\]\[0\], val_parsed\[0\]\[3\]\[3\]), inf_k\[2\])/pass/'
BIN="$TMP/mut266d2/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vF ":15 " "$TMP/b46a_expected" > "$TMP/mut266d2_expected"
check "变异 266d2 被发现：无标注 ObjLam46.backing 第 15 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266d2_expected" "$TMP/out"

check "变异 266b 改动了守卫（_extract_generic_bindings 撤销函数实参位置逆变开关）" \
  mutate "$TMP/mut266b" \
  '/def _extract_generic_bindings/,/def _extract_mvar_bindings/s/contra_map=contra_map, is_contra=not is_contra,/contra_map=contra_map, is_contra=is_contra,/'
BIN="$TMP/mut266b/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vE ":(4|6|8|10) " "$TMP/b46a_expected" > "$TMP/mut266b_expected"
check "变异 266b 被发现：四组高阶逆变上界约束第 4/6/8/10 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266b_expected" "$TMP/out"

check "变异 266c 改动了守卫（check_file 跨文件分支撤销限定路径 _from_val_prop 占位过滤）" \
  mutate "$TMP/mut266c" \
  '/if qual_canon is not None:/,/if c_name == "invoke":/{/elif project_types:/,/if c_name == "invoke":/s/q_funs\.extend(s for s in sf_list if not s\.get("_from_val_prop"))/q_funs.extend(sf_list)/;}'
BIN="$TMP/mut266c/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vF ":14 " "$TMP/b46a_expected" > "$TMP/mut266c_expected"
check "变异 266c 被发现：伴生属性占位重复竞争导致第 14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266c_expected" "$TMP/out"

check "变异 266d 改动了守卫（_infer_ctor_or_object_rhs_key 撤销多层嵌套泛型构造实参递归）" \
  mutate "$TMP/mut266d" \
  '/def _infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/) if _depth < 128 else None/) if _depth < 0 else None/'
BIN="$TMP/mut266d/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vF ":22 " "$TMP/b46a_expected" > "$TMP/mut266d_expected"
check "变异 266d 被发现：四层嵌套泛型构造 RootNes46 第 22 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266d_expected" "$TMP/out"

check "变异 266e 改动了守卫（_br_cands 撤销所属类可调用属性与成员适用回退）" \
  mutate "$TMP/mut266e" \
  '/def _br_cands/,/return _resolve_call_expr_ret_key(/s/return _br_pick_first_tier((bf, bv))/return tuple(bf) if bf else tuple(bv)/'
BIN="$TMP/mut266e/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vF ":18 " "$TMP/b46a_expected" > "$TMP/mut266e_expected"
check "变异 266e 被发现：LeafMem46 不适用函数未回退可调用属性第 18 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266e_expected" "$TMP/out"

check "变异 266e2 改动了守卫（_br_cands 撤销所属类可调用属性列于显式导入别名之前）" \
  mutate "$TMP/mut266e2" \
  '/def _br_cands/,/def _br_static_obj_sigs/s/if m_vals:/if False:/'
BIN="$TMP/mut266e2/architecture_guard.sh" guard "$RB46AC" --strict; BIN=
printf 'R7 %s:12 → %s.ownValAliasOk46\n' "$B46ACUSE" "$DBGP" > "$TMP/mut266e2_expected"
check "变异 266e2 被发现：Owner46 private val 丢失遮蔽显式别名第 12 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266e2_expected" "$TMP/out"

check "变异 266f 改动了守卫（_resolve_member_prop_key 撤销子类覆盖属性最具体筛选）" \
  mutate "$TMP/mut266f" \
  '/def _resolve_member_prop_key/,/def _walk_member_prop_chain/s/min_c = _minimal_declaring_classes(/min_c = {c for c, _ in prop_hits[:1]} or _minimal_declaring_classes(/'
BIN="$TMP/mut266f/architecture_guard.sh" guard "$RB46AC" --strict; BIN=
printf 'R7 %s:14 → %s.ovrPropOk46\n' "$B46ACUSE" "$DBGP" > "$TMP/mut266f_expected"
check "变异 266f 被发现：ZetaMid.library 退回 AlphaMid.library 第 14 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266f_expected" "$TMP/out"

check "变异 266g 改动了守卫（_lookup_project_top_value 撤销星号导入顶层值解析）" \
  mutate "$TMP/mut266g" \
  '/def _lookup_project_top_value/,/def _subst_mvar_map/s/for spkg in sorted(star_imports or ()):/for spkg in ():/'
BIN="$TMP/mut266g/architecture_guard.sh" guard "$RB46AC" --strict; BIN=
printf 'R7 %s:15 → %s.starRootOk46\nR7 %s:16 → %s.starRootDirOk46\n' \
  "$B46ACUSE" "$DBGP" "$B46ACUSE" "$DBGP" > "$TMP/mut266g_expected"
check "变异 266g 被发现：星号导入值接收者 com 回退包全限定第 15/16 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut266g_expected" "$TMP/out"

RB47A=$(new_repo b3b47-a)
register "$RB47A"
kt "$RB47A" "$DBG" "$DBGP" \
  'fun wrap8_47(x: Int) = 2' \
  'fun wrap17_47(x: Int) = 2' \
  'fun hoOver47(x: String) = 2' \
  'fun hoInfeas47(x: String) = 2' \
  'fun hoSpec47(x: String) = 2' \
  'fun compExp1_47(x: String) = 2' \
  'fun compExp2_47(x: String) = 2' \
  'fun compExp3_47(x: String) = 2' \
  'fun compExp4_47(x: String) = 2' \
  'fun compExp5_47(x: String) = 2' \
  'fun sameCompMixDir47(x: Int) = 2' \
  'fun starValAnn47(x: Int) = 2' \
  'fun starParamAnn47(x: Int) = 2' \
  'fun starTaAnn47(x: Int) = 2' \
  'fun deepCtor11_47(x: String) = 2' \
  'fun nestedCtor47(x: Int) = 2' \
  'fun aliasCtor47(x: Int) = 2' \
  'fun flipCtor47(x: Int) = 2' \
  'fun tierInst47(x: String) = 2' \
  'fun samInvoke47(x: String) = 2'
kt "$RB47A" "app/src/main/java/com/saschl/cameragps/library/LibB347.kt" "com.saschl.cameragps.library" \
  'class Wrong47' \
  'class Hold47<T>(val x: T); fun <T> wrap47(x: T): Hold47<T> = Hold47(x)' \
  'class Leaf47 { fun backing() = "s" }; class LeafB47 { fun backing() = 1 }; class Box47<T>(val x: T)' \
  'object Types47 { class Holder<T>(val x: T); class Pair<A, B>(val a: A, val b: B) }' \
  'typealias Alias47<T> = Types47.Holder<T>; typealias Flip47<A, B> = Types47.Pair<B, A>' \
  'fun interface Callable47 { fun apply(x: Int): Wrong47; operator fun invoke(x: Int): Wrong47 = apply(x) }'
kt "$RB47A" "app/src/main/java/com/saschl/cameragps/lib47ta/Ta47.kt" "com.saschl.cameragps.lib47ta" \
  'import com.saschl.cameragps.library.*' \
  'typealias StarAlias47<T> = Box47<T>' \
  'typealias StarFnAlias47<T> = (Box47<T>) -> com.saschl.cameragps.library.Wrong47'
kt "$RB47A" "app/src/main/java/com/saschl/cameragps/lib47comp/Comp47.kt" "com.saschl.cameragps.lib47comp" \
  'class WrongC47' \
  'class H1_47 { companion object { fun backing(): (String) -> Int = { 1 }; fun bad(): WrongC47 = WrongC47(); fun directOk(x: String) = 1 } }' \
  'class H2_47 { companion object Named { fun backing(): WrongC47 = WrongC47() } }'
for _i in 1 2 3 4 5 6 7; do
  _s=$(printf "%02d" $_i)
  _nx=$(printf "%02d" $((_i + 1)))
  kt "$RB47A" "app/src/main/java/com/saschl/cameragps/library/Wrap8_${_s}.kt" "com.saschl.cameragps.library" \
    "fun s${_s}_47() = wrap47(s${_nx}_47())"
done
kt "$RB47A" "app/src/main/java/com/saschl/cameragps/library/Wrap8_08.kt" "com.saschl.cameragps.library" \
  'fun s08_47() = "s"'
for _s in $(seq -w 1 16); do
  _nx=$(printf "%02d" $((10#$_s + 1)))
  kt "$RB47A" "app/src/main/java/com/saschl/cameragps/library/Wrap17_${_s}.kt" "com.saschl.cameragps.library" \
    "fun w${_s}_47() = wrap47(w${_nx}_47())"
done
kt "$RB47A" "app/src/main/java/com/saschl/cameragps/library/Wrap17_17.kt" "com.saschl.cameragps.library" \
  'fun w17_47() = "s"'
B47AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB347A.kt"
kt "$RB47A" "$B47AUSE" "$DBGP" \
  'import com.saschl.cameragps.library.*' \
  'import com.saschl.cameragps.lib47ta.*' \
  'import com.saschl.cameragps.lib47comp.H1_47' \
  'import com.saschl.cameragps.lib47comp.H2_47' \
  'import com.saschl.cameragps.lib47comp.H1_47.Companion as C1_47' \
  'open class Base47; class Sub47 : Base47()' \
  'class TierWrap8_47 { fun call(a: (String) -> Int, b: Int) = 1; val call: ((Int) -> Int, Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<String>>>>>>>) -> Int = { _, _ -> 2 } }' \
  'class TierWrap17_47 { fun call(a: (String) -> Int, b: Int) = 1; val call: ((Int) -> Int, Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<String>>>>>>>>>>>>>>>>) -> Int = { _, _ -> 2 } }' \
  'class TierD47 { fun call(a: (String) -> Int, b: Int) = 1; val call: ((Int) -> Int, String) -> Int = { _, _ -> 2 } }; class Tier47 { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'private fun wrap8_47(x: String) = 1; fun useWrap8_47(t: TierWrap8_47) = t.call(::wrap8_47, s01_47())' \
  'private fun wrap17_47(x: String) = 1; fun useWrap17_47(t: TierWrap17_47) = t.call(::wrap17_47, w01_47())' \
  'private fun <T : Number> keepOver47(f: (T) -> Int, b: T): (T) -> Int = f; private fun keepOver47(f: Any, b: Number): (String) -> Int = { 1 }; private fun supInt47(): (Int) -> Int = { 1 }' \
  'fun useHoOver47(v: Int): Int { val hoOver47 = keepOver47(supInt47(), v); return hoOver47("s") }' \
  'private fun <T : Number> keepInfeas47(f: (T) -> Int, b: T): (String) -> Int = { 1 }; private fun keepInfeas47(f: Any, b: Number): (Int) -> Int = { 1 }' \
  'fun useHoInfeas47(v: Double): Int { val hoInfeas47 = keepInfeas47(supInt47(), v); return hoInfeas47("s") }' \
  'private fun spec47(f: (Base47) -> Unit): Wrong47 = Wrong47(); private fun spec47(f: (Sub47) -> Unit): (String) -> Int = { 1 }; private fun takeAny47(x: Any) = Unit' \
  'fun useHoSpec47(): Any { val hoSpec47 = spec47(::takeAny47); return hoSpec47("a") }' \
  'fun badComp1_47(): Any { val compExp1_47 = H1_47.Companion.bad(); return compExp1_47("a") }' \
  'fun badComp2_47(): Any { val compExp2_47 = H2_47.Named.backing(); return compExp2_47("a") }' \
  'fun badComp3_47(): Any { val compExp3_47 = C1_47.bad(); return compExp3_47("a") }' \
  'fun badComp4_47(): Any { val c = H1_47.Companion; val compExp4_47 = c.bad(); return compExp4_47("a") }' \
  'fun badComp5_47(): Any { val n = H2_47.Named; val compExp5_47 = n.backing(); return compExp5_47("a") }' \
  'class HolderMixedSame47 { companion object { fun backing(x: Int) = 1; val backing: () -> String = { "s" } } }; private fun sameCompMixDir47(x: String) = 1; fun useSameCompMix47(t: TierD47) = t.call(::sameCompMixDir47, HolderMixedSame47.backing())' \
  'private lateinit var rootAnn47: Box47<Leaf47>' \
  'private fun lblStarVal47() = rootAnn47.x.backing()' \
  'private fun starValAnn47(x: String) = 1; fun badStarVal47(t: Tier47) = t.call(::starValAnn47, ::lblStarVal47)' \
  'private fun declStar47(r: Box47<Leaf47>) = r.x.backing()' \
  'private fun lblStarParam47() = declStar47(rootAnn47); private fun starParamAnn47(x: String) = 1; fun badStarParam47(t: Tier47) = t.call(::starParamAnn47, ::lblStarParam47)' \
  'private lateinit var taStarVal47: StarAlias47<Leaf47>' \
  'private fun lblStarTa47() = taStarVal47.x.backing(); private fun starTaAnn47(x: String) = 1; fun badStarTa47(t: Tier47) = t.call(::starTaAnn47, ::lblStarTa47)' \
  'class LLeaf47; class N0_47<T>(val v: T); class N1_47<T>(val v: T); class N2_47<T>(val v: T); class N3_47<T>(val v: T); class N4_47<T>(val v: T); class N5_47<T>(val v: T); class N6_47<T>(val v: T); class N7_47<T>(val v: T); class N8_47<T>(val v: T); class N9_47<T>(val v: T); class N10_47<T>(val v: T)' \
  'fun pickDeep47(x: N0_47<N1_47<N2_47<N3_47<N4_47<N5_47<N6_47<N7_47<N8_47<N9_47<N10_47<LLeaf47>>>>>>>>>>>): Wrong47 = Wrong47(); fun pickDeep47(x: Any): (String) -> Int = { 1 }' \
  'fun tDeep11_47(): Any { val deepCtor11_47 = pickDeep47(N0_47(N1_47(N2_47(N3_47(N4_47(N5_47(N6_47(N7_47(N8_47(N9_47(N10_47(LLeaf47())))))))))))); return deepCtor11_47("a") }' \
  'private val hNested47 = Types47.Holder(Leaf47()); private val hAlias47 = Alias47(Leaf47())' \
  'private val hFlip47 = Flip47(Leaf47(), LeafB47())' \
  'private fun lblNested47() = hNested47.x.backing(); private fun nestedCtor47(x: String) = 1; fun tNested47(t: Tier47) = t.call(::nestedCtor47, ::lblNested47)' \
  'private fun lblAlias47() = hAlias47.x.backing(); private fun aliasCtor47(x: String) = 1; fun tAlias47(t: Tier47) = t.call(::aliasCtor47, ::lblAlias47)' \
  'private fun lblFlip47() = hFlip47.a.backing(); private fun flipCtor47(x: String) = 1; fun tFlip47(t: Tier47) = t.call(::flipCtor47, ::lblFlip47)' \
  'class Owner47 { class W; val hidden: (String) -> W = { W() }; companion object { fun hidden(x: String): (String) -> Int = { 1 } }; fun badInst() = hidden("a") }' \
  'fun tTier47(): Any { val tierInst47 = Owner47().badInst(); return tierInst47("a") }' \
  'private val cSam47 = Callable47 { Wrong47() }; fun badSam47() = cSam47(0)' \
  'fun tSam47(): Any { val samInvoke47 = badSam47(); return samInvoke47("a") }'
guard "$RB47A" --strict; W47A=$RC; cp "$TMP/out" "$TMP/w47a_out"
commit "$RB47A" "fixture b3b47-a"
{ echo "R7 $B47AUSE:11 → $DBGP.wrap8_47"
  echo "R7 $B47AUSE:12 → $DBGP.wrap17_47"
  echo "R7 $B47AUSE:14 → $DBGP.hoOver47"
  echo "R7 $B47AUSE:16 → $DBGP.hoInfeas47"
  echo "R7 $B47AUSE:18 → $DBGP.hoSpec47"
  echo "R7 $B47AUSE:19 → $DBGP.compExp1_47"
  echo "R7 $B47AUSE:20 → $DBGP.compExp2_47"
  echo "R7 $B47AUSE:21 → $DBGP.compExp3_47"
  echo "R7 $B47AUSE:22 → $DBGP.compExp4_47"
  echo "R7 $B47AUSE:23 → $DBGP.compExp5_47"
  echo "R7 $B47AUSE:24 → $DBGP.sameCompMixDir47"
  echo "R7 $B47AUSE:27 → $DBGP.starValAnn47"
  echo "R7 $B47AUSE:29 → $DBGP.starParamAnn47"
  echo "R7 $B47AUSE:31 → $DBGP.starTaAnn47"
  echo "R7 $B47AUSE:34 → $DBGP.deepCtor11_47"
  echo "R7 $B47AUSE:37 → $DBGP.nestedCtor47"
  echo "R7 $B47AUSE:38 → $DBGP.aliasCtor47"
  echo "R7 $B47AUSE:39 → $DBGP.flipCtor47"
  echo "R7 $B47AUSE:41 → $DBGP.tierInst47"
  echo "R7 $B47AUSE:43 → $DBGP.samInvoke47"
} > "$TMP/b47a_expected"
guard "$RB47A" --strict --git-ref HEAD; R47A=$RC; cp "$TMP/out" "$TMP/r47a_out"
check "B3-B47A 无环包装链/逆变重载排序/显式伴生/星号声明与别名/深嵌套与别名构造/分层与SAM精确命中 20 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W47A" "$R47A" "$TMP/b47a_expected" "$TMP/w47a_out" "$TMP/r47a_out"

RB47AC=$(new_repo b3b47-controls)
register "$RB47AC"
kt "$RB47AC" "$DBG" "$DBGP" \
  'fun wrapOk47(x: Int) = 2' \
  'fun hoOk47(x: String) = 2' \
  'fun compOk47(x: String) = 2' \
  'fun sameMixFunOk47(x: String) = 2' \
  'fun starTaFnOk47(x: Int) = 2' \
  'fun flipOk47(x: Int) = 2' \
  'fun tierInstOk47(x: Int) = 2' \
  'fun tierParamOk47(x: Int) = 2' \
  'fun samOk47(x: Int) = 2'
kt "$RB47AC" "app/src/main/java/com/saschl/cameragps/library/LibB347C.kt" "com.saschl.cameragps.library" \
  'class Wrong47; class Leaf47; class LeafB47; class Box47<T>(val x: T)' \
  'class Hold47<T>(val x: T); fun <T> wrap47(x: T): Hold47<T> = Hold47(x)' \
  'object Types47 { class Pair<A, B>(val a: A, val b: B) }' \
  'typealias Flip47<A, B> = Types47.Pair<B, A>' \
  'class H1_47 { companion object { fun backing(): (String) -> Int = { 1 }; fun directOk(x: String) = 1 } }' \
  'fun interface CallableOk47 { operator fun invoke(): Int }'
kt "$RB47AC" "app/src/main/java/com/saschl/cameragps/lib47ta/Ta47C.kt" "com.saschl.cameragps.lib47ta" \
  'import com.saschl.cameragps.library.*' \
  'typealias StarFnAlias47<T> = (Box47<T>) -> com.saschl.cameragps.library.Wrong47'
for _i in 1 2 3 4 5 6 7; do
  _s=$(printf "%02d" $_i)
  _nx=$(printf "%02d" $((_i + 1)))
  kt "$RB47AC" "app/src/main/java/com/saschl/cameragps/library/Wrap8C_${_s}.kt" "com.saschl.cameragps.library" \
    "fun s${_s}_47() = wrap47(s${_nx}_47())"
done
kt "$RB47AC" "app/src/main/java/com/saschl/cameragps/library/Wrap8C_08.kt" "com.saschl.cameragps.library" \
  'fun s08_47() = "s"'
B47ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB347AC.kt"
kt "$RB47AC" "$B47ACUSE" "$DBGP" \
  'import com.saschl.cameragps.library.*' \
  'import com.saschl.cameragps.lib47ta.*' \
  'import com.saschl.cameragps.library.H1_47.Companion as C1_47' \
  'class SameName47; open class Base47; class Sub47 : Base47()' \
  'class TierWrapOk47 { fun call(a: (String) -> Int, b: Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<Hold47<String>>>>>>>) = 1; val call: ((Int) -> Int, Int) -> Int = { _, _ -> 2 } }' \
  'private fun wrapOk47(x: String) = 1; fun useWrapOk47(t: TierWrapOk47) = t.call(::wrapOk47, s01_47())' \
  'private fun <T : Number> keepOver47(f: (T) -> Int, b: T): (T) -> Int = f; private fun keepOver47(f: Any, b: Number): (String) -> Int = { 1 }; private fun supInt47(): (Int) -> Int = { 1 }' \
  'fun useHoOk1_47(): Int { val hoOk47 = keepOver47(supInt47(), 42); return hoOk47(1) }' \
  'private fun spec47(f: (Base47) -> Unit): Wrong47 = Wrong47(); private fun spec47(f: (Sub47) -> Unit): (String) -> Int = { 1 }; private fun takeSub47(x: Sub47) = Unit' \
  'fun useHoOk2_47(): Any { val hoOk47 = spec47(::takeSub47); return hoOk47("a") }' \
  'fun okComp1_47(): Any { val compOk47 = H1_47.Companion.backing(); return compOk47("a") }' \
  'fun okComp2_47(): Any { val compOk47 = C1_47.backing(); return compOk47("a") }' \
  'fun okComp3_47() = H1_47.Companion.directOk("a")' \
  'class HolderSameFunOk47 { companion object { fun backing() = 1; val backing: () -> String = { "s" } } }; class TierOk47 { fun call(a: (Int) -> Int, b: Int) = 1; val call: ((String) -> Int, String) -> Int = { _, _ -> 2 } }; private fun sameMixFunOk47(x: Int) = 1; fun useSameMixFunOk47(t: TierOk47) = t.call(::sameMixFunOk47, HolderSameFunOk47.backing())' \
  'fun okStarTaFn47(): Any { val x: StarFnAlias47<SameName47> = { Wrong47() }; return 1 }' \
  'fun pickP47(x: Types47.Pair<Leaf47, LeafB47>): Wrong47 = Wrong47(); fun pickP47(x: Any): (String) -> Int = { 1 }' \
  'fun okFlip47(): Any { val flipOk47 = pickP47(Flip47(LeafB47(), Leaf47())); return flipOk47("a") }' \
  'class TierInstOk47 { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'class OwnerOk47 { private val hidden: () -> Int = { 1 }; companion object { fun hidden() = "s" }; fun label() = hidden() }' \
  'private fun tierInstOk47(x: String) = 1; fun useTierInstOk47(t: TierInstOk47, o: OwnerOk47) = t.call(::tierInstOk47, o::label)' \
  'class OwnerParamOk47 { fun hidden() = "s"; fun label(hidden: () -> Int = { 1 }) = hidden() }' \
  'private fun tierParamOk47(x: String) = 1; fun useTierParamOk47(t: TierInstOk47, o: OwnerParamOk47) = t.call(::tierParamOk47, o::label)' \
  'private val samValOk47 = CallableOk47 { 1 }; private fun lblSamOk47() = samValOk47(); private fun samOk47(x: String) = 1; fun useSamOk47(t: TierInstOk47) = t.call(::samOk47, ::lblSamOk47)'
guard "$RB47AC" --strict; W47AC=$RC
commit "$RB47AC" "fixture b3b47-controls"
guard "$RB47AC" --strict --git-ref HEAD; R47AC=$RC
check "B3-B47 正向对照全部放行（无环对照/逆变对照/伴生函数与别名/跨包别名上下文/分层与SAM，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W47AC" "$R47AC"

check "变异 267a1 改动了守卫（_build_project_types 撤销返回类型循环判断仅保留增长次数）" \
  mutate "$TMP/mut267a1" \
  '/^def _build_project_types/,/^def scan/s/if sk in cyclic_slots and slot_grows\.get(sk, 0) >= 6:/if True and slot_grows.get(sk, 0) >= 6:/'
BIN="$TMP/mut267a1/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vE ":(11|12) " "$TMP/b47a_expected" > "$TMP/mut267a1_expected"
check "变异 267a1 被发现：8/17 文件无环包装链第 11/12 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267a1_expected" "$TMP/out"

check "变异 267a2 改动了守卫（_cyclic_nodes 破坏栈上回边检测）" \
  mutate "$TMP/mut267a2" \
  '/def _cyclic_nodes/,/^def _build_project_types/s/elif nxt in on_stack:/elif False:/'
BIN="$TMP/mut267a2/architecture_guard.sh" guard "$RB46CYC" --strict; BIN=
check "变异 267a2 被发现：无类型相互递归失控触发 RecursionError（rc=2）" \
  rc_err 2 "RecursionError"

check "变异 267b1 改动了守卫（_matches_sig 撤销高阶逆变与声明上界联合求解）" \
  mutate "$TMP/mut267b1" \
  '/def _matches_sig/,/def _matches_arity/s/ok_tp, _ = _solve_tp_subst_checked(sig, m_cov, m_contra, cs_fn, cfn, match_kw=mk)/ok_tp = True/'
BIN="$TMP/mut267b1/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vF ":16 " "$TMP/b47a_expected" > "$TMP/mut267b1_expected"
check "变异 267b1 被发现：Double <: T <: Int 无解重载未剔除导致第 16 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267b1_expected" "$TMP/out"

check "变异 267b2 改动了守卫（_pick_most_specific_sig 撤销原始签名上界比较）" \
  mutate "$TMP/mut267b2" \
  '/def _raw_param_compat/,/def _le_map/s/return bool(bs_a) and any(cfn(ba, tb) for ba in bs_a)/return False/'
BIN="$TMP/mut267b2/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vF ":14 " "$TMP/b47a_expected" > "$TMP/mut267b2_expected"
check "变异 267b2 被发现：高阶逆变与协同约束重载排序失败导致第 14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267b2_expected" "$TMP/out"

check "变异 267c_same 改动了守卫（check_file 同文件分支撤销限定路径 _from_val_prop 占位过滤）" \
  mutate "$TMP/mut267c_same" \
  '/if qual_canon is not None:/,/elif project_types:/s/q_funs\.extend(s for s in sf_list if not s\.get("_from_val_prop"))/q_funs.extend(sf_list)/'
BIN="$TMP/mut267c_same/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vF ":24 " "$TMP/b47a_expected" > "$TMP/mut267c_same_expected"
check "变异 267c_same 被发现：同文件伴生属性直接实参第 24 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267c_same_expected" "$TMP/out"

check "变异 267c_decl_cross 改动了守卫（_br_static_obj_sigs 跨文件分支撤销 _from_val_prop 占位过滤）" \
  mutate "$TMP/mut267c_decl_cross" \
  '/def _br_static_obj_sigs/,/is_ident_chain =/{/elif project_types:/,/is_ident_chain =/s/st_funs\.extend(s for s in st_all if not s\.get("_from_val_prop"))/st_funs.extend(st_all)/;}'
BIN="$TMP/mut267c_decl_cross/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vF ":13 " "$TMP/b46a_expected" > "$TMP/mut267c_decl_cross_expected"
check "变异 267c_decl_cross 被发现：声明阶段跨文件伴生属性第 13 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267c_decl_cross_expected" "$TMP/out"

check "变异 267c_fac 改动了守卫（_resolve_decl_types 撤销无标注工厂属性 _br_lookup_call_ret 回退）" \
  mutate "$TMP/mut267c_fac" \
  '/def _resolve_decl_types/,/found\.companion_owner =/s/inf_k = _br_lookup_call_ret(r_s, r_e)/pass/'
BIN="$TMP/mut267c_fac/architecture_guard.sh" guard "$RB46A" --strict; BIN=
grep -vF ":16 " "$TMP/b46a_expected" > "$TMP/mut267c_fac_expected"
check "变异 267c_fac 被发现：无标注工厂伴生属性 CompFac46 第 16 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267c_fac_expected" "$TMP/out"

check "变异 267c_comp 改动了守卫（_build_project_types 撤销非私有伴生对象纳入 object_names）" \
  mutate "$TMP/mut267c_comp" \
  '/^def _build_project_types/,/ctor_sigs = {}/s/for ob in d\.object_names:/for ob in (x for x in d.object_names if x not in d.companion_canons.values()):/'
BIN="$TMP/mut267c_comp/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vE ":(19|20|21|22|23) " "$TMP/b47a_expected" > "$TMP/mut267c_comp_expected"
check "变异 267c_comp 被发现：显式伴生接收者调用第 19-23 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267c_comp_expected" "$TMP/out"

check "变异 267d1_val 改动了守卫（_resolve_decl_types 成员值解析撤销星号导入传入）" \
  mutate "$TMP/mut267d1_val" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/for owner_b, v_name/,/_, v_has_rec =/s/star_imports=star_imports,/star_imports=(),/;}'
BIN="$TMP/mut267d1_val/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vE ":(27|31) " "$TMP/b47a_expected" > "$TMP/mut267d1_val_expected"
check "变异 267d1_val 被发现：声明阶段星号导入成员值标注第 27/31 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267d1_val_expected" "$TMP/out"

check "变异 267d1_param 改动了守卫（_resolve_decl_types 形参解析撤销星号导入传入）" \
  mutate "$TMP/mut267d1_param" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/sig\["param_types"\] = tuple(/,/fn_exps = \[\]/s/star_imports=star_imports,/star_imports=(),/;}'
BIN="$TMP/mut267d1_param/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vF ":29 " "$TMP/b47a_expected" > "$TMP/mut267d1_param_expected"
check "变异 267d1_param 被发现：声明阶段星号导入形参第 29 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267d1_param_expected" "$TMP/out"

check "变异 267e1 改动了守卫（_infer_ctor_or_object_rhs_key 将嵌套构造递归深度退回 9）" \
  mutate "$TMP/mut267e1" \
  '/def _infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/) if _depth < 128 else None/) if _depth < 9 else None/'
BIN="$TMP/mut267e1/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vF ":34 " "$TMP/b47a_expected" > "$TMP/mut267e1_expected"
check "变异 267e1 被发现：11 层嵌套构造 deepCtor11_47 第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267e1_expected" "$TMP/out"

check "变异 267e2 改动了守卫（_infer_ctor_or_object_rhs_key 撤销省略类型实参的泛型 typealias 构造展开）" \
  mutate "$TMP/mut267e2" \
  '/def _infer_ctor_or_object_rhs_key/,/^def _extract_type_param_decls/s/if ta_info is not None:/if False:/'
BIN="$TMP/mut267e2/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vE ":(38|39) " "$TMP/b47a_expected" > "$TMP/mut267e2_expected"
check "变异 267e2 被发现：省略泛型实参的 Alias47/Flip47 构造第 38/39 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267e2_expected" "$TMP/out"

check "变异 267e3 改动了守卫（_build_project_types 撤销具名嵌套类构造器导出）" \
  mutate "$TMP/mut267e3" \
  '/def _refresh_re_pass_dicts/,/for hc, cs_list/s/for parent_b, cmap in d\.nested_ctor_arities\.items():/for parent_b, cmap in ((-1, d.nested_ctor_arities[-1]),) if -1 in d.nested_ctor_arities else ():/'
BIN="$TMP/mut267e3/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vE ":(37|38|39) " "$TMP/b47a_expected" > "$TMP/mut267e3_expected"
check "变异 267e3 被发现：跨文件具名嵌套类构造第 37-39 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267e3_expected" "$TMP/out"

check "变异 267f1 改动了守卫（_br_cands 撤销实例可调用属性先于伴生函数分层）" \
  mutate "$TMP/mut267f1" \
  '/def _br_cands/,/def _br_static_obj_sigs/{/if m_vals:/,/tiers\.append(tuple(st_funs))/{s/tiers\.append(tuple(m_vals))/pass/;};}'
BIN="$TMP/mut267f1/architecture_guard.sh" guard "$RB47AC" --strict; BIN=
printf 'R7 %s:21 → %s.tierInstOk47\n' "$B47ACUSE" "$DBGP" > "$TMP/mut267f1_expected"
check "变异 267f1 被发现：实例私有可调用属性被伴生函数抢占导致第 21 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267f1_expected" "$TMP/out"

check "变异 267f2 改动了守卫（_br_cands 撤销函数形参可调用候选最前层）" \
  mutate "$TMP/mut267f2" \
  '/def _br_cands/,/def _br_static_obj_sigs/s/if sig_param_types and c_fn_br in sig_param_types:/if False:/'
BIN="$TMP/mut267f2/architecture_guard.sh" guard "$RB47AC" --strict; BIN=
printf 'R7 %s:23 → %s.tierParamOk47\n' "$B47ACUSE" "$DBGP" > "$TMP/mut267f2_expected"
check "变异 267f2 被发现：形参 hidden() 第 23 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267f2_expected" "$TMP/out"

check "变异 267f3 改动了守卫（_val_sigs_for 撤销 declared/SAM operator invoke 收集）" \
  mutate "$TMP/mut267f3" \
  '/def _val_sigs_for/,/def _make_br_ctx/s/if eff_vt\[0\] == "declared":/if False:/'
BIN="$TMP/mut267f3/architecture_guard.sh" guard "$RB47A" --strict; BIN=
grep -vF ":43 " "$TMP/b47a_expected" > "$TMP/mut267f3_expected"
check "变异 267f3 被发现：fun interface Callable47 SAM invoke 第 43 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267f3_expected" "$TMP/out"

# ── B3-B48 专项：特化顺序 / 循环不崩 / 同文件私有宿主 / 星号上界 / 默认导入 / 交集见证 / SAM与泛型界 / 直接后缀链 / star_imports 覆盖 ──
RB48A=$(new_repo b3b48-a)
register "$RB48A"
kt "$RB48A" "$DBG" "$DBGP" \
  'fun specPlain48(x: String) = 2' \
  'fun specBound48(x: String) = 2' \
  'fun specHigher48(x: String) = 2' \
  'fun privObj48(x: Int) = 2' \
  'fun privHost48(x: Int) = 2' \
  'fun privCompNested48(x: Int) = 2' \
  'fun ctorTop48(x: Int) = 2' \
  'fun ctorNest48(x: Int) = 2' \
  'fun ctorImm48(x: Int) = 2' \
  'fun funBound48(x: Int) = 2' \
  'fun starPairCall48(x: Int) = 2' \
  'fun isectVar48(x: String) = 2' \
  'fun isectRef48(x: String) = 2' \
  'fun isectUnary48(x: String) = 2' \
  'fun samOverride48(x: Int) = 2' \
  'fun clsOverride48(x: Int) = 2' \
  'fun genParamInv48(x: Int) = 2' \
  'fun genParamMem48(x: Int) = 2' \
  'fun chainAlias48(x: Int) = 2' \
  'fun chainStatic48(x: Int) = 2' \
  'fun chainInline48(x: Int) = 2' \
  'fun chainParen48(x: Int) = 2' \
  'fun chainDirectArg48(x: Int) = 2' \
  'fun chainParenArg48(x: Int) = 2' \
  'fun chainStmt48(x: String) = 2' \
  'fun starExtRec48(x: Int) = 2' \
  'fun starCompVal48(x: Int) = 2' \
  'fun starClsSuper48(x: Int) = 2' \
  'fun starClsBound48(x: Int) = 2'
kt "$RB48A" "app/src/main/java/com/saschl/cameragps/bounds48/Bounds48.kt" "com.saschl.cameragps.bounds48" \
  'interface Bound48; class IsBound48 : Bound48; class Other48' \
  'typealias CsBound48 = CharSequence' \
  'open class StarBase48 { fun backing() = "s" }'
kt "$RB48A" "app/src/main/java/com/saschl/cameragps/library/LibB348.kt" "com.saschl.cameragps.library" \
  'import com.saschl.cameragps.bounds48.*' \
  'class WrongCtor48 { operator fun invoke(x: String): Int = 2 }' \
  'class TierHold48 { fun call(a: (String) -> Int, b: String) = 1 }' \
  'class Holder48<T : Bound48>(val v: T) { operator fun invoke(x: String): String = "s"; companion object { operator fun invoke(x: Any): WrongCtor48 = WrongCtor48() } }' \
  'object Outer48 { class Holder<T : Bound48>(val v: T) { operator fun invoke(x: String): String = "s"; companion object { operator fun invoke(x: Any): WrongCtor48 = WrongCtor48() } } }' \
  'fun <T : Bound48> wrapBound48(x: T): String = "s"; fun wrapBound48(x: Any): Int = 2' \
  'class Leaf48 { fun backing() = "s" }; class Box48<T>(val x: T)' \
  'fun <T> passThrough48(x: T): T = x' \
  'object Factory48 { fun <T> pass(x: T): T = x }'
kt "$RB48A" "app/src/main/java/com/saschl/cameragps/alia48/Alia48.kt" "com.saschl.cameragps.alia48" \
  'import com.saschl.cameragps.library.*' \
  'typealias Chosen48<T> = Box48<T>' \
  'typealias StarStrFn48 = () -> String' \
  'class Pair<A, B>(val a: A, val b: B)'
kt "$RB48A" "app/src/main/java/com/saschl/cameragps/librec48/Rec48.kt" "com.saschl.cameragps.librec48" \
  'class LeafRec48' \
  'typealias LeafRecFn48 = LeafRec48.() -> String'
B48AUSE="app/src/main/java/com/saschl/cameragps/debug/UseB348A.kt"
kt "$RB48A" "$B48AUSE" "$DBGP" \
  'import com.saschl.cameragps.bounds48.*' \
  'import com.saschl.cameragps.library.*' \
  'import com.saschl.cameragps.alia48.*' \
  'import com.saschl.cameragps.librec48.*' \
  'class Wrong48; interface I48; interface J48; class Both48 : I48, J48; private val leaf48 = Leaf48()' \
  'class TierD48 { fun call(a: (String) -> Int, b: Int) = 1; val call: ((Int) -> Int, String) -> Int = { _, _ -> 2 } }; class Tier48 { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'private fun <T> sPlain48(x: T): (String) -> Int = { 1 }; private fun sPlain48(x: Number): Wrong48 = Wrong48()' \
  'fun useSpecPlain48(n48: Int): Any { val specPlain48 = sPlain48(n48); return specPlain48("a") }' \
  'private fun <T : Number> sBound48(x: T): (String) -> Int = { 1 }; private fun sBound48(x: Number): Wrong48 = Wrong48()' \
  'fun useSpecBound48(n48: Int): Any { val specBound48 = sBound48(n48); return specBound48("a") }' \
  'private fun fnInt48(x: Int) = 1; private fun <T : Number> sHi48(f: (T) -> Int, b: T): (String) -> Int = { 1 }; private fun sHi48(f: (Int) -> Int, b: Number): Wrong48 = Wrong48()' \
  'fun useSpecHi48(n48: Int): Any { val specHigher48 = sHi48(::fnInt48, n48); return specHigher48("a") }' \
  'private object PrivObj48 { fun backing() = "s" }; private fun lblPrivObj48() = PrivObj48.backing(); private fun privObj48(x: String) = 1' \
  'fun usePrivObj48(t: Tier48) = t.call(::privObj48, ::lblPrivObj48)' \
  'private class PrivHost48 { companion object { fun backing() = "s" } }; private fun lblPrivHost48() = PrivHost48.backing(); private fun privHost48(x: String) = 1' \
  'fun usePrivHost48(t: Tier48) = t.call(::privHost48, ::lblPrivHost48)' \
  'class OuterPrivC48 { private companion object { fun backing() = "s" }; class Nested { fun label() = OuterPrivC48.Companion.backing() } }; private fun lblCompNest48() = OuterPrivC48.Nested().label(); private fun privCompNested48(x: String) = 1' \
  'fun usePrivCompNest48(t: Tier48) = t.call(::privCompNested48, ::lblCompNest48)' \
  'private fun ctorTop48(x: String) = 1; fun useCtorTop48(): Int { val h = Holder48(Other48()); return ctorTop48(h("s")) }' \
  'private fun ctorNest48(x: String) = 1; fun useCtorNest48(): Int { val h = Outer48.Holder(Other48()); return ctorNest48(h("s")) }' \
  'private fun ctorImm48(x: String) = 1; fun useCtorImm48() = ctorImm48(Outer48.Holder(Other48())("s"))' \
  'private fun funBound48(x: String) = 1; fun useFunBound48() = funBound48(wrapBound48(Other48()))' \
  'private val starPair48: Pair<Int, Int> = Pair(1, 2); private fun actPair48(x: kotlin.Pair<Int, Int>): Int = 1; private fun actPair48(x: com.saschl.cameragps.alia48.Pair<Int, Int>): String = "s"; private fun lblPair48() = actPair48(starPair48); private fun starPairCall48(x: String) = 1' \
  'fun useStarPair48(t: Tier48) = t.call(::starPairCall48, ::lblPair48)' \
  'private fun <T : I48> selI48(f: (T) -> Int, b: T): Wrong48 = Wrong48(); private fun selI48(f: Any, b: I48): (String) -> Int = { 1 }; private fun giveJ48(): (J48) -> Int = { 1 }; private fun takeJ48(t: J48) = 1' \
  'fun useIsectVar48(both: Both48): Any { val isectVar48 = selI48(giveJ48(), both); return isectVar48("a") }' \
  'fun useIsectRef48(both: Both48): Any { val isectRef48 = selI48(::takeJ48, both); return isectRef48("a") }' \
  'private fun <T : I48> selUnary48(f: (T) -> Int): Wrong48 = Wrong48(); private fun selUnary48(f: Any): (String) -> Int = { 1 }' \
  'fun useIsectUnary48(): Any { val isectUnary48 = selUnary48(giveJ48()); return isectUnary48("a") }' \
  'interface InvA48 { operator fun invoke(): Any }; fun interface InvB48 : InvA48 { override operator fun invoke(): String }; private val invB48 = InvB48 { "s" }; private fun lblSamOv48() = invB48(); private fun samOverride48(x: String) = 1' \
  'fun useSamOv48(t: Tier48) = t.call(::samOverride48, ::lblSamOv48)' \
  'open class ClsA48 { open operator fun invoke(): Any = 1 }; class ClsB48 : ClsA48() { override operator fun invoke() = "s" }; private val clsB48 = ClsB48(); private fun lblClsOv48() = clsB48(); private fun clsOverride48(x: String) = 1' \
  'fun useClsOv48(t: Tier48) = t.call(::clsOverride48, ::lblClsOv48)' \
  'private fun <T : InvB48> runInvB48(b: T) = b(); private fun lblGenInv48() = runInvB48(invB48); private fun genParamInv48(x: String) = 1' \
  'fun useGenInv48(t: Tier48) = t.call(::genParamInv48, ::lblGenInv48)' \
  'interface HasB48 { fun backing(): String }; private val hasB48 = object : HasB48 { override fun backing() = "s" }; private fun <T : HasB48> runHasB48(b: T) = b.backing(); private fun lblGenMem48() = runHasB48(hasB48); private fun genParamMem48(x: String) = 1' \
  'fun useGenMem48(t: Tier48) = t.call(::genParamMem48, ::lblGenMem48)' \
  'private fun lblChAlias48() = passThrough48<Chosen48<Leaf48>>(Box48(leaf48)).x.backing(); private fun chainAlias48(x: String) = 1' \
  'fun useChAlias48(t: Tier48) = t.call(::chainAlias48, ::lblChAlias48)' \
  'private fun lblChStatic48() = Factory48.pass<Chosen48<Leaf48>>(Box48(leaf48)).x.backing(); private fun chainStatic48(x: String) = 1' \
  'fun useChStatic48(t: Tier48) = t.call(::chainStatic48, ::lblChStatic48)' \
  'private fun lblChInline48() = passThrough48<Leaf48>(leaf48).backing(); private fun chainInline48(x: String) = 1' \
  'fun useChInline48(t: Tier48) = t.call(::chainInline48, ::lblChInline48)' \
  'private fun lblChParen48() = (passThrough48<Chosen48<Leaf48>>(Box48(leaf48)).x).backing(); private fun chainParen48(x: String) = 1' \
  'fun useChParen48(t: Tier48) = t.call(::chainParen48, ::lblChParen48)' \
  'private fun chainDirectArg48(x: String) = 1' \
  'fun useChDirect48(t: TierD48) = t.call(::chainDirectArg48, passThrough48<Chosen48<Leaf48>>(Box48(leaf48)).x.backing())' \
  'private fun chainParenArg48(x: String) = 1' \
  'fun useChParenDirect48(t: TierD48) = t.call(::chainParenArg48, (passThrough48<Chosen48<Leaf48>>(Box48(leaf48)).x).backing())' \
  'private fun chainStmt48(x: Int) = 1' \
  'fun useChStmt48(h: TierHold48): Int { val dummy = 1; return dummy + passThrough48<Chosen48<TierHold48>>(Box48(h)).x.call(::chainStmt48, "s") }' \
  'fun LeafRec48.fn48() = 1; class HolderRec48 { val fn48: LeafRecFn48 = { "s" }; private fun starExtRec48(x: String) = 1; fun use(lr: LeafRec48, t: TierD48) = t.call(::starExtRec48, lr.fn48()) }' \
  'class CompStarHolder48 { companion object { val backing: StarStrFn48 = { "s" } } }; private fun lblStarCompVal48() = CompStarHolder48.backing(); private fun starCompVal48(x: String) = 1' \
  'fun useStarCompVal48(t: Tier48) = t.call(::starCompVal48, ::lblStarCompVal48)' \
  'class SubStarSuper48 : StarBase48(); private lateinit var subStar48: SubStarSuper48; private fun lblStarClsSuper48() = subStar48.backing(); private fun starClsSuper48(x: String) = 1' \
  'fun useStarClsSuper48(t: Tier48) = t.call(::starClsSuper48, ::lblStarClsSuper48)' \
  'class GenStarCsCtor48<T : CsBound48>(val v: T) { operator fun invoke(x: String): String = "s"; companion object { operator fun invoke(x: Any): WrongCtor48 = WrongCtor48() } }; private fun starClsBound48(x: String) = 1' \
  'fun useStarClsBound48() = starClsBound48(GenStarCsCtor48(42)("s"))'
guard "$RB48A" --strict; W48A=$RC; cp "$TMP/out" "$TMP/w48a_out"
commit "$RB48A" "fixture b3b48-a"
{ echo "R7 $B48AUSE:9 → $DBGP.specPlain48"
  echo "R7 $B48AUSE:11 → $DBGP.specBound48"
  echo "R7 $B48AUSE:13 → $DBGP.specHigher48"
  echo "R7 $B48AUSE:15 → $DBGP.privObj48"
  echo "R7 $B48AUSE:17 → $DBGP.privHost48"
  echo "R7 $B48AUSE:19 → $DBGP.privCompNested48"
  echo "R7 $B48AUSE:20 → $DBGP.ctorTop48"
  echo "R7 $B48AUSE:21 → $DBGP.ctorNest48"
  echo "R7 $B48AUSE:22 → $DBGP.ctorImm48"
  echo "R7 $B48AUSE:23 → $DBGP.funBound48"
  echo "R7 $B48AUSE:25 → $DBGP.starPairCall48"
  echo "R7 $B48AUSE:27 → $DBGP.isectVar48"
  echo "R7 $B48AUSE:28 → $DBGP.isectRef48"
  echo "R7 $B48AUSE:30 → $DBGP.isectUnary48"
  echo "R7 $B48AUSE:32 → $DBGP.samOverride48"
  echo "R7 $B48AUSE:34 → $DBGP.clsOverride48"
  echo "R7 $B48AUSE:36 → $DBGP.genParamInv48"
  echo "R7 $B48AUSE:38 → $DBGP.genParamMem48"
  echo "R7 $B48AUSE:40 → $DBGP.chainAlias48"
  echo "R7 $B48AUSE:42 → $DBGP.chainStatic48"
  echo "R7 $B48AUSE:44 → $DBGP.chainInline48"
  echo "R7 $B48AUSE:46 → $DBGP.chainParen48"
  echo "R7 $B48AUSE:48 → $DBGP.chainDirectArg48"
  echo "R7 $B48AUSE:50 → $DBGP.chainParenArg48"
  echo "R7 $B48AUSE:52 → $DBGP.chainStmt48"
  echo "R7 $B48AUSE:53 → $DBGP.starExtRec48"
  echo "R7 $B48AUSE:55 → $DBGP.starCompVal48"
  echo "R7 $B48AUSE:57 → $DBGP.starClsSuper48"
  echo "R7 $B48AUSE:59 → $DBGP.starClsBound48"
} > "$TMP/b48a_expected"
guard "$RB48A" --strict --git-ref HEAD; R48A=$RC; cp "$TMP/out" "$TMP/r48a_out"
check "B3-B48A 特化顺序/同文件私有宿主/星号上界/Pair遮蔽/交集见证/SAM与泛型界/后缀链/star_imports 精确命中 29 条" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W48A" "$R48A" "$TMP/b48a_expected" "$TMP/w48a_out" "$TMP/r48a_out"

RB48CYC=$(new_repo b3b48-cycles)
register "$RB48CYC"
kt "$RB48CYC" "app/src/main/java/com/saschl/cameragps/debug/Cyc48.kt" "$DBGP" \
  'class Box48<T>(val x: T); fun <T> wrap48(x: T): Box48<T> = Box48(x)' \
  'fun selfQual48() = wrap48(com.saschl.cameragps.debug.selfQual48())' \
  'val cycVal48 = wrap48(cycVal48)' \
  'class MemH48 { val x = { loopMem48() } }; private val mh48 = MemH48(); fun loopMem48() = wrap48(mh48.x())'
guard "$RB48CYC" --strict; W48CYC=$RC
commit "$RB48CYC" "fixture b3b48-cycles"
guard "$RB48CYC" --strict --git-ref HEAD; R48CYC=$RC
check "B3-B48 自环包名限定/直环属性/成员可调用环不崩且 0 命中" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W48CYC" "$R48CYC"

RB48AC=$(new_repo b3b48-controls)
register "$RB48AC"
kt "$RB48AC" "$DBG" "$DBGP" \
  'fun okSpec48(x: Int) = 2' \
  'fun okBound48(x: Int) = 2' \
  'fun okHigher48(x: Int) = 2' \
  'fun okPrivOut48(x: Int) = 2' \
  'fun okCtorBound48(x: Int) = 2' \
  'fun okFunBound48(x: Int) = 2' \
  'fun okTarget48(x: Int) = 2' \
  'fun okAnnTarget48(x: Int) = 2' \
  'fun okIsect48(x: Int) = 2'
kt "$RB48AC" "app/src/main/java/com/saschl/cameragps/bounds48/Bounds48C.kt" "com.saschl.cameragps.bounds48" \
  'interface Bound48; class IsBound48 : Bound48'
kt "$RB48AC" "app/src/main/java/com/saschl/cameragps/library/LibB348C.kt" "com.saschl.cameragps.library" \
  'import com.saschl.cameragps.bounds48.*' \
  'class WrongCtor48 { operator fun invoke(x: String): Int = 2 }' \
  'class Holder48<T : Bound48>(val v: T) { operator fun invoke(x: String): String = "s"; companion object { operator fun invoke(x: Any): WrongCtor48 = WrongCtor48() } }' \
  'object Outer48 { class Holder<T : Bound48>(val v: T) { operator fun invoke(x: String): String = "s"; companion object { operator fun invoke(x: Any): WrongCtor48 = WrongCtor48() } } }' \
  'fun <T : Bound48> wrapBound48(x: T): String = "s"; fun wrapBound48(x: Any): Int = 2'
kt "$RB48AC" "app/src/main/java/com/saschl/cameragps/alia48/Alia48C.kt" "com.saschl.cameragps.alia48" \
  'class Target { fun tgtBack48() = "s" }; class AnnotationTarget { fun annBack48() = "s" }'
B48ACUSE="app/src/main/java/com/saschl/cameragps/debug/UseB348AC.kt"
kt "$RB48AC" "$B48ACUSE" "$DBGP" \
  'import com.saschl.cameragps.bounds48.*' \
  'import com.saschl.cameragps.library.*' \
  'import com.saschl.cameragps.alia48.*' \
  'class Wrong48; interface I48; interface J48; class Both48 : I48, J48' \
  'class Tier48 { fun call(a: (String) -> Int, b: () -> Int) = 1; val call: ((Int) -> Int, () -> String) -> Int = { _, _ -> 2 } }' \
  'private fun <T> sOk48(x: T): Wrong48 = Wrong48(); private fun sOk48(x: Int): (String) -> Int = { 1 }' \
  'fun useOkSpec48(): Any { val okSpec48 = sOk48(1); return okSpec48("a") }' \
  'private fun <T : Number> bOk48(x: T): Wrong48 = Wrong48(); private fun bOk48(x: Int): (String) -> Int = { 1 }' \
  'fun useOkBound48(): Any { val okBound48 = bOk48(1); return okBound48("a") }' \
  'private fun fnInt48(x: Int) = 1; private fun <T : Number> hOk48(f: (T) -> Int, b: T): Wrong48 = Wrong48(); private fun hOk48(f: (Int) -> Int, b: Int): (String) -> Int = { 1 }' \
  'fun useOkHi48(): Any { val okHigher48 = hOk48(::fnInt48, 1); return okHigher48("a") }' \
  'class OuterPrivOut48 { private companion object { fun backing() = "s" }; class Nested }; private fun backing() = 1; private fun lblPrivOut48() = backing(); private fun okPrivOut48(x: String) = 1' \
  'fun useOkPrivOut48(t: Tier48) = t.call(::okPrivOut48, ::lblPrivOut48)' \
  'private fun okCtorBound48(x: String) = 1; fun useOkCtor48() = okCtorBound48(Outer48.Holder(IsBound48())("s")) + okCtorBound48(Holder48(IsBound48())("s"))' \
  'private fun okFunBound48(x: String) = 1; fun useOkFun48() = okFunBound48(wrapBound48(IsBound48()))' \
  'fun Any.tgtBack48() = 1; private lateinit var starTgt48: Target; private fun lblTgt48() = starTgt48.tgtBack48(); private fun okTarget48(x: String) = 1' \
  'fun useOkTgt48(t: Tier48) = t.call(::okTarget48, ::lblTgt48)' \
  'fun Any.annBack48() = 1; private lateinit var starAnnT48: AnnotationTarget; private fun lblAnn48() = starAnnT48.annBack48(); private fun okAnnTarget48(x: String) = 1' \
  'fun useOkAnn48(t: Tier48) = t.call(::okAnnTarget48, ::lblAnn48)' \
  'private fun <T : I48> selOk48(f: (T) -> Int, b: T): (String) -> Int = { 1 }; private fun selOk48(f: Any, b: I48): Wrong48 = Wrong48(); private fun giveJ48(): (J48) -> Int = { 1 }; private fun takeJ48(t: J48) = 1' \
  'fun useOkIsect48(both: Both48): Any { val okIsect48 = selOk48(giveJ48(), both); return okIsect48("a") }'
guard "$RB48AC" --strict; W48AC=$RC
commit "$RB48AC" "fixture b3b48-controls"
guard "$RB48AC" --strict --git-ref HEAD; R48AC=$RC
check "B3-B48 正向对照全部放行（特化顺序/private companion边界/星号Bound/默认导入/交集逆变，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W48AC" "$R48AC"

check "变异 267d1_extrec 改动了守卫（_resolve_decl_types 成员函数属性带接收者解析撤销星号导入传入）" \
  mutate "$TMP/mut267d1_extrec" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/for owner_b, v_name/,/if v_has_rec:/s/with_rec_flag=True, star_imports=star_imports,/with_rec_flag=True, star_imports=(),/;}'
BIN="$TMP/mut267d1_extrec/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vF ":53 " "$TMP/b48a_expected" > "$TMP/mut267d1_extrec_expected"
check "变异 267d1_extrec 被发现：星号导入带接收者函数 typealias 第 53 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut267d1_extrec_expected" "$TMP/out"

check "变异 268a1 改动了守卫（_pick_most_specific_sig 颠倒原签名与实例化比较顺序）" \
  mutate "$TMP/mut268a1" \
  '/def _strictly_better/,/pa = _penalty/s/orig_pts_map, _raw_param_compat/inst_pts_map, cfn/'
BIN="$TMP/mut268a1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(9|11|13) " "$TMP/b48a_expected" > "$TMP/mut268a1_expected"
check "变异 268a1 被发现：泛型与非泛型重载特化第 9/11/13 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268a1_expected" "$TMP/out"

check "变异 268b1 改动了守卫（_rec_dep 恢复过滤不同槽位的自循环依赖记录）" \
  mutate "$TMP/mut268b1" \
  '/def _rec_dep/,/def _br_is_top_or_comp/s/if slot_deps is not None and active_slot is not None and dep_slot is not None:/if slot_deps is not None and active_slot is not None and dep_slot is not None and dep_slot != active_slot:/'
BIN="$TMP/mut268b1/architecture_guard.sh" guard "$RB48CYC" --strict; BIN=
check "变异 268b1 被发现：自循环无类型调用触发 RecursionError（rc=2）" \
  rc_err 2 "RecursionError"

check "变异 268c1 改动了守卫（_local_static_receiver_hidden 放过同文件私有 object 拦截）" \
  mutate "$TMP/mut268c1" \
  '/def _local_static_receiver_hidden/,/def _resolve_member_prop_key/s/if qb in decls\.private_class_canons and "\." in qb:/if qb in decls.private_class_canons:/'
BIN="$TMP/mut268c1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(15|17) " "$TMP/b48a_expected" > "$TMP/mut268c1_expected"
check "变异 268c1 被发现：同文件顶层 private object/class 第 15/17 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268c1_expected" "$TMP/out"

check "变异 268c2 改动了守卫（_local_static_receiver_hidden 放过外层 private companion 权限校验）" \
  mutate "$TMP/mut268c2" \
  '/def _local_static_receiver_hidden/,/def _resolve_member_prop_key/s/and decls\.companion_owner\.get(l_canon) not in all_braces:/:/'
BIN="$TMP/mut268c2/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vF ":19 " "$TMP/b48a_expected" > "$TMP/mut268c2_expected"
check "变异 268c2 被发现：嵌套类访问外层 private companion 第 19 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268c2_expected" "$TMP/out"

check "变异 268d1 改动了守卫（_refresh_re_pass_dicts 撤销每轮清空并重建 type_param_bounds）" \
  mutate "$TMP/mut268d1" \
  '/def _refresh_re_pass_dicts/,/for hc, cs_list/s/type_param_bounds\[f"{pkg}\.{k}"\] = tuple/if False: type_param_bounds[f"{pkg}.{k}"] = tuple/'
BIN="$TMP/mut268d1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(20|21|22) " "$TMP/b48a_expected" > "$TMP/mut268d1_expected"
check "变异 268d1 被发现：星号导入上界构造器回退第 20-22 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268d1_expected" "$TMP/out"

check "变异 268e1 改动了守卫（_resolve_parts_key 撤销 Kotlin 默认导入短名优先于星号导入）" \
  mutate "$TMP/mut268e1" \
  '/def _resolve_parts_key/,/def _resolve_alias_target/s/and not (len(dot_parts) == 1 and rel in _KOTLIN_BUILTIN_SHORT_NAMES)//'
BIN="$TMP/mut268e1/architecture_guard.sh" guard "$RB48AC" --strict; BIN=
printf 'R7 %s:18 → %s.okTarget48\nR7 %s:20 → %s.okAnnTarget48\n' \
  "$B48ACUSE" "$DBGP" "$B48ACUSE" "$DBGP" > "$TMP/mut268e1_expected"
check "变异 268e1 被发现：星号导入误遮蔽 Target/AnnotationTarget 第 18/20 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268e1_expected" "$TMP/out"

check "变异 268f1 改动了守卫（_mvar_unifiable_with 撤销高阶逆变接口交集与公共子类型判断）" \
  mutate "$TMP/mut268f1" \
  '/def _mvar_unifiable_with/,/def _slot_accepts_lambda/s/return _can_form_structural_intersection(bounds_t, eff_t, mv_null, comp_kw)/return False/'
BIN="$TMP/mut268f1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(27|28|30) " "$TMP/b48a_expected" > "$TMP/mut268f1_expected"
check "变异 268f1 被发现：高阶逆变与接口交集见证第 27/28/30 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268f1_expected" "$TMP/out"

check "变异 268g1 改动了守卫（_collect_declared_invoke_sigs 撤销按覆盖最小类过滤超类 invoke）" \
  mutate "$TMP/mut268g1" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/min_sigs = \[isig for c, isig in grp if c in min_c\]/min_sigs = [isig for c, isig in grp]/'
BIN="$TMP/mut268g1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(32|34|36) " "$TMP/b48a_expected" > "$TMP/mut268g1_expected"
check "变异 268g1 被发现：子类覆盖 operator fun invoke 第 32/34/36 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268g1_expected" "$TMP/out"

check "变异 268g2 改动了守卫（_mvar_bound_candidates 撤销受限泛型形参上界解引用）" \
  mutate "$TMP/mut268g2" \
  '/def _mvar_bound_candidates/,/def _resolve_chained_receiver_key/s/if eff_k is None or eff_k\[0\] != "mvar":/if True:/'
BIN="$TMP/mut268g2/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(36|38) " "$TMP/b48a_expected" > "$TMP/mut268g2_expected"
check "变异 268g2 被发现：受限泛型形参 T:HasB 调用 invoke/成员 第 36/38 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268g2_expected" "$TMP/out"

check "变异 268h1 改动了守卫（_resolve_chained_receiver_key 撤销函数返回值接 .prop.method() 链式解析）" \
  mutate "$TMP/mut268h1" \
  '/def _resolve_chained_receiver_key/,/def _find_chain_expr_start/s/base_k = call_ret_fn(lo, cur_hi)/base_k = None/'
BIN="$TMP/mut268h1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(40|42|44|46|48|50|52) " "$TMP/b48a_expected" > "$TMP/mut268h1_expected"
check "变异 268h1 被发现：调用返回后接 .prop.method() 与直接实参第 40/42/44/46/48/50/52 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268h1_expected" "$TMP/out"

check "变异 268h2 改动了守卫（_find_chain_expr_start 撤销逆向识别语句中直接调用后缀链起点）" \
  mutate "$TMP/mut268h2" \
  '/def _lookup_callee_sigs_at/,/r_pos = hi - 1/s/lo = expr_lo if expr_lo is not None else _find_chain_expr_start(/lo = expr_lo if expr_lo is not None else start; _unused = (/'
BIN="$TMP/mut268h2/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vF ":52 " "$TMP/b48a_expected" > "$TMP/mut268h2_expected"
check "变异 268h2 被发现：语句中后缀链直接调用第 52 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268h2_expected" "$TMP/out"

check "变异 268i1 改动了守卫（_resolve_decl_types 伴生属性撤销星号导入）" \
  mutate "$TMP/mut268i1" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/for host_b, declared, t_s, t_e, t_cn in pending_companion_val_types:/,/for owner_b, v_name, t_s, t_e, v_cn/s/star_imports=star_imports,/star_imports=(),/;}'
BIN="$TMP/mut268i1/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vF ":55 " "$TMP/b48a_expected" > "$TMP/mut268i1_expected"
check "变异 268i1 被发现：伴生对象属性星号导入第 55 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268i1_expected" "$TMP/out"

check "变异 268i2 改动了守卫（_resolve_decl_types 类泛型上界撤销星号导入）" \
  mutate "$TMP/mut268i2" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/elif len(b_list) == 1:/,/else:/s/star_imports=star_imports,/star_imports=(),/;}'
BIN="$TMP/mut268i2/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vE ":(20|21|22|59) " "$TMP/b48a_expected" > "$TMP/mut268i2_expected"
check "变异 268i2 被发现：类泛型上界星号导入第 20-22/59 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268i2_expected" "$TMP/out"

check "变异 268i3 改动了守卫（_resolve_decl_types 类继承父类撤销星号导入）" \
  mutate "$TMP/mut268i3" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/for cls_canon, s_list in raw_supers\.items():/,/for sig in pending_sigs:/s/star_imports=star_imports,/star_imports=(),/;}'
BIN="$TMP/mut268i3/architecture_guard.sh" guard "$RB48A" --strict; BIN=
grep -vF ":57 " "$TMP/b48a_expected" > "$TMP/mut268i3_expected"
check "变异 268i3 被发现：类继承父类星号导入第 57 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268i3_expected" "$TMP/out"

RB49A=$(new_repo b3b49-a)
register "$RB49A"
kt "$RB49A" "$DBG" "$DBGP" \
  'fun projCross49(x: Int) = 2' \
  'fun listCov49(x: Int) = 2' \
  'fun viewOut49(x: Int) = 2' \
  'fun dblContra49(x: Int) = 2' \
  'fun interVar49(x: Int) = 2' \
  'fun interRef49(x: Int) = 2' \
  'fun interOpen49(x: Int) = 2' \
  'fun invSam49(x: Int) = 2' \
  'fun invCls49(x: Int) = 2' \
  'fun invBound49(x: Int) = 2' \
  'fun invMix49(x: Int) = 2' \
  'fun invNonOpMix49(x: Any) = 2' \
  'fun invProt49(x: Int) = 2' \
  'fun parenLocal49(x: Int) = 2' \
  'fun parenProp49(x: Int) = 2' \
  'fun parenDbl49(x: Int) = 2' \
  'fun parenNest49(x: Int) = 2' \
  'fun parenRet49(x: Int) = 2' \
  'fun parenComp49(x: Int) = 2' \
  'fun ctorMStar49(x: Int) = 2'
kt "$RB49A" "app/src/main/java/com/saschl/cameragps/lib49m/Bounds49.kt" "com.saschl.cameragps.lib49m" \
  'interface Left49M' \
  'interface Right49M' \
  'class Half49M : Left49M' \
  'class Full49M : Left49M, Right49M'
B49AUSE=$APP_MAIN/debug/UseB349.kt
kt "$RB49A" "$B49AUSE" "$DBGP" \
  'import com.saschl.cameragps.lib49m.*' \
  'class Tier49D { fun call(fn: (Int) -> Int, arg: Int) = fn(arg); fun call(fn: (String) -> Int, arg: String) = fn(arg) }' \
  'class Tier49A { fun call(fn: (Any) -> Int, arg: Any) = fn(arg); fun call(fn: (String) -> Int, arg: String) = fn(arg) }' \
  'class Hold49<E>(val v: E); class View49<out E>(val v: E)' \
  'private fun <T : Number> selProj49(f: Hold49<out T>, v: T): Int = 1; private fun selProj49(f: Hold49<out Number>, v: Any): String = "s"' \
  'private fun projCross49(x: String) = 1' \
  'fun useProjCross49(n: Int, t: Tier49D) = t.call(::projCross49, selProj49(Hold49(n), n))' \
  'private fun <T : Number> selList49(f: List<T>, v: T): Int = 1; private fun selList49(f: List<Number>, v: Any): String = "s"' \
  'private fun listCov49(x: String) = 1' \
  'fun useListCov49(n: Int, t: Tier49D) = t.call(::listCov49, selList49(listOf(n), n))' \
  'private fun <T : Number> selView49(f: View49<T>, v: T): Int = 1; private fun selView49(f: View49<Number>, v: Any): String = "s"' \
  'private fun viewOut49(x: String) = 1' \
  'fun useViewOut49(n: Int, t: Tier49D) = t.call(::viewOut49, selView49(View49(n), n))' \
  'private fun <T : Number> selDbl49(f: ((T) -> Int) -> Int, v: T): Int = 1; private fun selDbl49(f: ((Number) -> Int) -> Int, v: Any): String = "s"; private fun supDbl49(): ((Int) -> Int) -> Int = { g -> g(1) }' \
  'private fun dblContra49(x: String) = 1' \
  'fun useDblContra49(n: Int, t: Tier49D) = t.call(::dblContra49, selDbl49(supDbl49(), n))' \
  'interface Left49; interface Right49; open class Open49' \
  'private fun <T> pickInter49(f: (T) -> Unit, g: (T) -> Unit): Int where T : Left49, T : Right49 = 1; private fun pickInter49(f: Any, g: Any): String = "s"' \
  'private fun interVar49(x: String) = 1' \
  'fun useInterVar49(t: Tier49D): Int { val fl: (Left49) -> Unit = {}; val fr: (Right49) -> Unit = {}; return t.call(::interVar49, pickInter49(fl, fr)) }' \
  'private fun accL49(x: Left49) {}; private fun accR49(x: Right49) {}' \
  'private fun interRef49(x: String) = 1' \
  'fun useInterRef49(t: Tier49D) = t.call(::interRef49, pickInter49(::accL49, ::accR49))' \
  'private fun <T> pickOpen49(f: (T) -> Unit, g: (T) -> Unit): Int where T : Open49, T : Right49 = 1; private fun pickOpen49(f: Any, g: Any): String = "s"' \
  'private fun interOpen49(x: String) = 1' \
  'fun useInterOpen49(t: Tier49D): Int { val fl: (Open49) -> Unit = {}; val fr: (Right49) -> Unit = {}; return t.call(::interOpen49, pickOpen49(fl, fr)) }' \
  'fun interface InvSamBase49 { operator fun invoke(x: Int): Any }; class InvSamSub49 : InvSamBase49 { override fun invoke(x: Int): Int = 1 }' \
  'private fun invSam49(x: String) = 1' \
  'fun useInvSam49(inv: InvSamSub49, t: Tier49D) = t.call(::invSam49, inv(1))' \
  'open class InvClsBase49 { open operator fun invoke(x: Int): Any = 0 }; open class InvClsSub49 : InvClsBase49() { override fun invoke(x: Int): Int = 1 }' \
  'private fun invCls49(x: String) = 1; private fun invBound49(x: String) = 1' \
  'fun useInvCls49(inv: InvClsSub49, t: Tier49D) = t.call(::invCls49, inv(1))' \
  'fun <T : InvClsSub49> useInvBound49(inv: T, t: Tier49D) = t.call(::invBound49, inv(1))' \
  'open class InvMixBase49 { open operator fun invoke(x: Int): Any = 0; open fun invoke(x: String): String = x }; class InvMixSub49 : InvMixBase49() { override fun invoke(x: Int): Int = 1; override fun invoke(x: String): String = "x" }' \
  'private fun invMix49(x: String) = 1' \
  'fun useInvMix49(inv: InvMixSub49, t: Tier49D) = t.call(::invMix49, inv(1))' \
  'open class InvMixOpBase49 { open fun invoke(x: Int): String = "s"; open operator fun invoke(x: Number): Any = 1 }; class InvMixOpSub49 : InvMixOpBase49() { override fun invoke(x: Int): String = "s"; override fun invoke(x: Number): Any = 2 }' \
  'private fun invNonOpMix49(x: String) = 1' \
  'fun useInvNonOpMix49(inv: InvMixOpSub49, t: Tier49A) = t.call(::invNonOpMix49, inv(1))' \
  'open class InvProtBase49 { protected open operator fun invoke(x: Int): Any = 0 }; class InvProtSub49 : InvProtBase49() { public override fun invoke(x: Int): Int = 1 }' \
  'private fun invProt49(x: String) = 1' \
  'fun useInvProt49(inv: InvProtSub49, t: Tier49D) = t.call(::invProt49, inv(1))' \
  'class Leaf49 { fun read(): Int = 1; val v: Leaf49 get() = this }; class Box49(val v: Leaf49); class CompHost49 { companion object { fun call(fn: (Int) -> Int, arg: Int) = fn(arg); fun call(fn: (String) -> Int, arg: String) = fn(arg) } }' \
  'private fun parenLocal49(x: String) = 1; private fun parenProp49(x: String) = 1; private fun parenDbl49(x: String) = 1; private fun parenNest49(x: String) = 1; private fun parenRet49(x: String) = 1; private fun parenComp49(x: String) = 1' \
  'fun useParenLocal49(l: Leaf49, t: Tier49D) = t.call(::parenLocal49, (l).read())' \
  'fun useParenProp49(b: Box49, t: Tier49D) = t.call(::parenProp49, (b.v).read())' \
  'fun useParenDbl49(b: Box49, t: Tier49D) = t.call(::parenDbl49, ((b.v)).read())' \
  'fun useParenNest49(l: Leaf49, t: Tier49D) = t.call(::parenNest49, ((l).v).read())' \
  'private fun helperParen49(b: Box49) = (b.v).read()' \
  'fun useParenRet49(b: Box49, t: Tier49D) = t.call(::parenRet49, helperParen49(b))' \
  'fun useParenComp49() = (CompHost49).call(::parenComp49, 1)' \
  'class WrongGate49 { operator fun invoke(x: Int): Int = 1 }; class Gate49<T>(val item: T) where T : Left49M, T : Right49M { operator fun invoke(x: Int): String = "s"; companion object { operator fun invoke(x: Any): WrongGate49 = WrongGate49() } }' \
  'private fun ctorMStar49(x: String) = 1' \
  'fun useCtorMStar49(h: Half49M, t: Tier49D) = t.call(::ctorMStar49, Gate49(h)(0))'
guard "$RB49A" --strict; W49A=$RC; cp "$TMP/out" "$TMP/w49a_out"
commit "$RB49A" "fixture b3b49-a"
{ echo "R7 $B49AUSE:8 → $DBGP.projCross49"
  echo "R7 $B49AUSE:11 → $DBGP.listCov49"
  echo "R7 $B49AUSE:14 → $DBGP.viewOut49"
  echo "R7 $B49AUSE:17 → $DBGP.dblContra49"
  echo "R7 $B49AUSE:21 → $DBGP.interVar49"
  echo "R7 $B49AUSE:24 → $DBGP.interRef49"
  echo "R7 $B49AUSE:27 → $DBGP.interOpen49"
  echo "R7 $B49AUSE:30 → $DBGP.invSam49"
  echo "R7 $B49AUSE:33 → $DBGP.invCls49"
  echo "R7 $B49AUSE:34 → $DBGP.invBound49"
  echo "R7 $B49AUSE:37 → $DBGP.invMix49"
  echo "R7 $B49AUSE:40 → $DBGP.invNonOpMix49"
  echo "R7 $B49AUSE:43 → $DBGP.invProt49"
  echo "R7 $B49AUSE:46 → $DBGP.parenLocal49"
  echo "R7 $B49AUSE:47 → $DBGP.parenProp49"
  echo "R7 $B49AUSE:48 → $DBGP.parenDbl49"
  echo "R7 $B49AUSE:49 → $DBGP.parenNest49"
  echo "R7 $B49AUSE:51 → $DBGP.parenRet49"
  echo "R7 $B49AUSE:52 → $DBGP.parenComp49"
  echo "R7 $B49AUSE:55 → $DBGP.ctorMStar49"
} > "$TMP/b49a_expected"
guard "$RB49A" --strict --git-ref HEAD; R49A=$RC
check "B3-B49 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W49A" "$R49A" "$TMP/b49a_expected" "$TMP/w49a_out" "$TMP/out"

RB49AC=$(new_repo b3b49-controls)
register "$RB49AC"
kt "$RB49AC" "$DBG" "$DBGP" \
  'fun projFlip49(x: Int) = 2' \
  'fun dblFlip49(x: Int) = 2' \
  'fun interFlipVar49(x: Int) = 2' \
  'fun interFlipRef49(x: Int) = 2' \
  'fun interFinalNeg49(x: Int) = 2' \
  'fun ctorMStarFlip49(x: Int) = 2'
kt "$RB49AC" "app/src/main/java/com/saschl/cameragps/lib49mc/Bounds49C.kt" "com.saschl.cameragps.lib49mc" \
  'interface Left49MC' \
  'interface Right49MC' \
  'class Full49MC : Left49MC, Right49MC'
B49ACUSE=$APP_MAIN/debug/ControlsB349.kt
kt "$RB49AC" "$B49ACUSE" "$DBGP" \
  'import com.saschl.cameragps.lib49mc.*' \
  'class Tier49D { fun call(fn: (Int) -> Int, arg: Int) = fn(arg); fun call(fn: (String) -> Int, arg: String) = fn(arg) }' \
  'class Hold49C<E>(val v: E)' \
  'private fun <T : Number> selProjFlip49(f: Hold49C<out T>, v: T): String = "s"; private fun selProjFlip49(f: Hold49C<out Number>, v: Any): Int = 1' \
  'private fun projFlip49(x: String) = 1' \
  'fun useProjFlip49(n: Int, t: Tier49D) = t.call(::projFlip49, selProjFlip49(Hold49C(n), n))' \
  'private fun <T : Number> selDblFlip49(f: ((T) -> Int) -> Int, v: T): String = "s"; private fun selDblFlip49(f: ((Number) -> Int) -> Int, v: Any): Int = 1; private fun supDblFlip49(): ((Int) -> Int) -> Int = { g -> g(1) }' \
  'private fun dblFlip49(x: String) = 1' \
  'fun useDblFlip49(n: Int, t: Tier49D) = t.call(::dblFlip49, selDblFlip49(supDblFlip49(), n))' \
  'interface Left49C; interface Right49C; class FinalCls49C' \
  'private fun <T> pickFlip49(f: (T) -> Unit, g: (T) -> Unit): String where T : Left49C, T : Right49C = "s"; private fun pickFlip49(f: Any, g: Any): Int = 1' \
  'private fun interFlipVar49(x: String) = 1' \
  'fun useInterFlipVar49(t: Tier49D): Int { val fl: (Left49C) -> Unit = {}; val fr: (Right49C) -> Unit = {}; return t.call(::interFlipVar49, pickFlip49(fl, fr)) }' \
  'private fun accLC49(x: Left49C) {}; private fun accRC49(x: Right49C) {}' \
  'private fun interFlipRef49(x: String) = 1' \
  'fun useInterFlipRef49(t: Tier49D) = t.call(::interFlipRef49, pickFlip49(::accLC49, ::accRC49))' \
  'private fun <T : Right49C> pickFin49(f: (T) -> Unit, v: FinalCls49C): Int = 1; private fun pickFin49(f: Any, v: FinalCls49C): String = "s"' \
  'private fun interFinalNeg49(x: String) = 1' \
  'fun useInterFinalNeg49(t: Tier49D, x: FinalCls49C): Int { val fl: (FinalCls49C) -> Unit = {}; return t.call(::interFinalNeg49, pickFin49(fl, x)) }' \
  'class WrongGate49C { operator fun invoke(x: Int): Int = 1 }; class Gate49C<T>(val item: T) where T : Left49MC, T : Right49MC { operator fun invoke(x: Int): String = "s"; companion object { operator fun invoke(x: Any): WrongGate49C = WrongGate49C() } }' \
  'private fun ctorMStarFlip49(x: String) = 1' \
  'fun useCtorMStarFlip49(f: Full49MC, t: Tier49D) = t.call(::ctorMStarFlip49, Gate49C(f)(0))'
guard "$RB49AC" --strict; W49AC=$RC
commit "$RB49AC" "fixture b3b49-controls"
guard "$RB49AC" --strict --git-ref HEAD; R49AC=$RC
check "B3-B49 对照全部放行（投影反转/交集反转/final交集否定/多上界满足，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W49AC" "$R49AC"

check "变异 268i4 改动了守卫（_resolve_decl_types 多上界星号导入撤销传入）" \
  mutate "$TMP/mut268i4" \
  '/def _resolve_decl_types/,/def _make_br_ctx/{/parts_b = tuple(/,/for b_sl in b_list/s/star_imports=star_imports,/star_imports=(),/;}'
BIN="$TMP/mut268i4/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vF ":55 " "$TMP/b49a_expected" > "$TMP/mut268i4_expected"
check "变异 268i4 被发现：多上界星号导入 ctorMStar49 第 55 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut268i4_expected" "$TMP/out"

check "变异 269a1 改动了守卫（_freeze_lhs_arg 跳过外侧带投影实参特化）" \
  mutate "$TMP/mut269a1" \
  '/def _freeze_lhs_arg/,/def _freeze_lhs_mvars/s/if p == "\*":/if p != "":/'
BIN="$TMP/mut269a1/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vF ":8 " "$TMP/b49a_expected" > "$TMP/mut269a1_expected"
check "变异 269a1 被发现：Hold<out T> 投影特化第 8 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269a1_expected" "$TMP/out"
BIN="$TMP/mut269a1/architecture_guard.sh" guard "$RB49AC" --strict; BIN=
printf 'R7 %s:7 → %s.projFlip49\n' "$B49ACUSE" "$DBGP" > "$TMP/mut269a1_ctrl_expected"
check "变异 269a1 对照被发现：Hold<out T> 投影反转第 7 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269a1_ctrl_expected" "$TMP/out"

check "变异 269b1 改动了守卫（_can_form_structural_intersection 撤销无具名类的一元高阶逆变结构交集判断）" \
  mutate "$TMP/mut269b1" \
  '/def _can_form_structural_intersection/,/def _find_common_subtype_witness/s/return class_count <= 1/return False/'
BIN="$TMP/mut269b1/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vE ":(21|24|27) " "$TMP/b49a_expected" > "$TMP/mut269b1_expected"
check "变异 269b1 被发现：无具名实现结构交集第 21/24/27 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269b1_expected" "$TMP/out"
BIN="$TMP/mut269b1/architecture_guard.sh" guard "$RB49AC" --strict; BIN=
printf 'R7 %s:14 → %s.interFlipVar49\nR7 %s:17 → %s.interFlipRef49\n' \
  "$B49ACUSE" "$DBGP" "$B49ACUSE" "$DBGP" > "$TMP/mut269b1_ctrl_expected"
check "变异 269b1 对照被发现：交集反转第 14/17 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269b1_ctrl_expected" "$TMP/out"

check "变异 269c1 改动了守卫（_collect_declared_invoke_sigs 撤销继承 operator invoke 覆盖）" \
  mutate "$TMP/mut269c1" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/if gk in anc_op_keys and gk not in exp_here:/if False:/'
BIN="$TMP/mut269c1/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vE ":(30|33|34|37|43) " "$TMP/b49a_expected" > "$TMP/mut269c1_expected"
check "变异 269c1 被发现：继承 operator invoke 覆盖第 30/33/34/37/43 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269c1_expected" "$TMP/out"

check "变异 269c2 改动了守卫（register_param_defaults 撤销函数泛型参数类型环境传入）" \
  mutate "$TMP/mut269c2" \
  '/def register_param_defaults/,/def scan_supertype_header/s/out_type_key=out_tk, extra_type_env=extra_type_env/out_type_key=out_tk/'
BIN="$TMP/mut269c2/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vF ":34 " "$TMP/b49a_expected" > "$TMP/mut269c2_expected"
check "变异 269c2 被发现：受限泛型 inv(1) 第 34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269c2_expected" "$TMP/out"

check "变异 269d1 改动了守卫（_lookup_callee_sigs_at 撤销单层括号宿主接收者解包）" \
  mutate "$TMP/mut269d1" \
  '/def _lookup_callee_sigs_at/,/r_pos = hi - 1/s/if open_g < lo or (/if open_g <= lo or (/'
BIN="$TMP/mut269d1/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vF ":52 " "$TMP/b49a_expected" > "$TMP/mut269d1_expected"
check "变异 269d1 被发现：括号宿主 (CompHost49).call 第 52 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269d1_expected" "$TMP/out"

check "变异 269d2 改动了守卫（_resolve_chained_receiver_key 撤销内层括号变量链起点）" \
  mutate "$TMP/mut269d2" \
  '/def _resolve_chained_receiver_key/,/def _find_chain_expr_start/s/elif expr_ident_fn is not None:/elif False and expr_ident_fn is not None:/'
BIN="$TMP/mut269d2/architecture_guard.sh" guard "$RB49A" --strict; BIN=
grep -vE ":(46|47|48|49|51) " "$TMP/b49a_expected" > "$TMP/mut269d2_expected"
check "变异 269d2 被发现：括号接收者 (l)/(b.v)/((b.v))/((l).v) 第 46-49/51 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut269d2_expected" "$TMP/out"

RB50A=$(new_repo b3b50-a)
register "$RB50A"
kt "$RB50A" "$DBG" "$DBGP" \
  'fun thisParenHit50(x: Int) = x' \
  'fun thisPropHit50(x: Int) = x' \
  'fun thisOuterHit50(x: Int) = x' \
  'fun thisDirectHit50(x: Int) = x' \
  'fun invOpMix50(x: Int) = x' \
  'fun invExpNum50(x: Int) = x' \
  'fun invFnExp50(x: Int) = x' \
  'fun invGenNoOp50(x: Int) = x' \
  'fun invGenWithOp50(x: Int) = x' \
  'fun invGenCls50(x: Int) = x' \
  'fun invGenCross50(x: Int) = x' \
  'fun contraFlip50(x: Int) = x' \
  'fun negFlip50(x: Int) = x' \
  'fun contraG50(x: Int) = x'
B50AUSE=$APP_MAIN/debug/UseB350.kt
kt "$RB50A" "$B50AUSE" "$DBGP" \
  'private fun pass50(f: (Int) -> Int, x: Int) = f(x); private fun pass50(f: (String) -> Int, x: String) = f(x)' \
  'private fun thisDirectHit50(x: String) = 1' \
  'class Leaf50 { fun read(): Int = 7; val v: Leaf50 get() = this; fun value() = (this).read(); fun propVal() = ((this).v).read(); fun directArg() = pass50(::thisDirectHit50, (this).read()) }' \
  'class Outer50 { fun read(): Int = 7; inner class Inner { fun value() = (this@Outer50).read() } }' \
  'private fun thisParenHit50(x: String) = 1; private fun thisPropHit50(x: String) = 1; private fun thisOuterHit50(x: String) = 1' \
  'fun useThisParen50(l: Leaf50) = pass50(::thisParenHit50, l.value())' \
  'fun useThisProp50(l: Leaf50) = pass50(::thisPropHit50, l.propVal())' \
  'fun useThisOuter50(i: Outer50.Inner) = pass50(::thisOuterHit50, i.value())' \
  'open class M50 { open fun invoke(x: Int): String = "t"; open operator fun invoke(x: Number): Any = 9 }' \
  'class Child50 : M50() { override fun invoke(x: Int): String = "t"; override fun invoke(x: Number): Int = 9 }' \
  'private fun invOpMix50(x: String) = 1; private fun invExpNum50(x: String) = 1; private fun invFnExp50(x: String) = 1' \
  'fun useInvImplicit50(f: Child50) = pass50(::invOpMix50, f(1))' \
  'fun useInvExpNum50(f: Child50, n: Number) = pass50(::invExpNum50, f.invoke(n))' \
  'fun useInvFnExp50(fn: (Int) -> Int) = pass50(::invFnExp50, fn.invoke(1))' \
  'interface GenP50 { operator fun <From : CharSequence> invoke(x: From): Any }' \
  'class GenC50 : GenP50 { override fun <To : CharSequence> invoke(x: To): Int = x.length }' \
  'class GenCOp50 : GenP50 { override operator fun <To : CharSequence> invoke(x: To): Int = x.length }' \
  'interface ClsGenP50<E> { operator fun <From : E> invoke(x: From): Any }' \
  'class ClsGenC50 : ClsGenP50<CharSequence> { override fun <To : CharSequence> invoke(x: To): Int = x.length }' \
  'open class Base50; class SubA50 : Base50(); class SubB50 : Base50()' \
  'interface DualGenP50 { operator fun <From : Base50, B : List<From>> invoke(a: From, b: B): Any; operator fun <A : Base50, B : List<SubB50>> invoke(a: A, b: B): String }' \
  'class DualGenC50 : DualGenP50 { override fun <To : Base50, Y : List<To>> invoke(a: To, b: Y): Int = 1; override fun <X : Base50, Z : List<SubB50>> invoke(a: X, b: Z): String = "s" }' \
  'private fun invGenNoOp50(x: String) = 1; private fun invGenWithOp50(x: String) = 1; private fun invGenCls50(x: String) = 1; private fun invGenCross50(x: String) = 1' \
  'fun useGenNoOp50(f: GenC50) = pass50(::invGenNoOp50, f("z"))' \
  'fun useGenWithOp50(f: GenCOp50) = pass50(::invGenWithOp50, f("z"))' \
  'fun useGenCls50(f: ClsGenC50) = pass50(::invGenCls50, f("z"))' \
  'fun useGenCross50(f: DualGenC50, s: SubA50, bs: List<SubA50>) = pass50(::invGenCross50, f(s, bs))' \
  'interface Sink50<in X>; interface Shell50<X>' \
  'private fun <T : Number> viaContraFlip50(a: Sink50<T>, p: T): String = ""; private fun viaContraFlip50(a: Sink50<Int>, p: Any): Int = 1' \
  'private fun <T : Number> viaNegFlip50(a: Shell50<in T>, p: T): String = ""; private fun viaNegFlip50(a: Shell50<in Int>, p: Any): Int = 1' \
  'private fun <T : Number> gVsG50(a: Sink50<T>, p: T): Int = 1; private fun <U : Any> gVsG50(a: Sink50<U>, p: U): String = ""' \
  'private fun contraFlip50(x: String) = 1; private fun negFlip50(x: String) = 1; private fun contraG50(x: String) = 1' \
  'fun useContraFlip50(a: Sink50<Number>, x: Int) = pass50(::contraFlip50, viaContraFlip50(a, x))' \
  'fun useNegFlip50(a: Shell50<Number>, x: Int) = pass50(::negFlip50, viaNegFlip50(a, x))' \
  'fun useContraG50(a: Sink50<Number>, x: Int) = pass50(::contraG50, gVsG50(a, x))'
guard "$RB50A" --strict; W50A=$RC; cp "$TMP/out" "$TMP/w50a_out"
commit "$RB50A" "fixture b3b50-a"
{ echo "R7 $B50AUSE:4 → $DBGP.thisDirectHit50"
  echo "R7 $B50AUSE:7 → $DBGP.thisParenHit50"
  echo "R7 $B50AUSE:8 → $DBGP.thisPropHit50"
  echo "R7 $B50AUSE:9 → $DBGP.thisOuterHit50"
  echo "R7 $B50AUSE:13 → $DBGP.invOpMix50"
  echo "R7 $B50AUSE:14 → $DBGP.invExpNum50"
  echo "R7 $B50AUSE:15 → $DBGP.invFnExp50"
  echo "R7 $B50AUSE:25 → $DBGP.invGenNoOp50"
  echo "R7 $B50AUSE:26 → $DBGP.invGenWithOp50"
  echo "R7 $B50AUSE:27 → $DBGP.invGenCls50"
  echo "R7 $B50AUSE:28 → $DBGP.invGenCross50"
  echo "R7 $B50AUSE:34 → $DBGP.contraFlip50"
  echo "R7 $B50AUSE:35 → $DBGP.negFlip50"
  echo "R7 $B50AUSE:36 → $DBGP.contraG50"
} > "$TMP/b50a_expected"
guard "$RB50A" --strict --git-ref HEAD; R50A=$RC
check "B3-B50 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W50A" "$R50A" "$TMP/b50a_expected" "$TMP/w50a_out" "$TMP/out"

RB50AC=$(new_repo b3b50-controls)
register "$RB50AC"
kt "$RB50AC" "$DBG" "$DBGP" \
  'fun expSafe50(x: Int) = x' \
  'fun contraOk50(x: Int) = x' \
  'fun negOk50(x: Int) = x' \
  'fun invOk50(x: Int) = x'
B50ACUSE=$APP_MAIN/debug/ControlsB350.kt
kt "$RB50AC" "$B50ACUSE" "$DBGP" \
  'private fun pass50(f: (Int) -> Int, x: Int) = f(x); private fun pass50(f: (String) -> Int, x: String) = f(x)' \
  'class Leaf50Safe { fun read(): Int = 7; fun value() = (this).read() }; fun uiSafe50(l: Leaf50Safe) = l.value()' \
  'open class M50C { open fun invoke(x: Int): String = "t"; open operator fun invoke(x: Number): Any = 9 }' \
  'class Child50C : M50C() { override fun invoke(x: Int): String = "t"; override fun invoke(x: Number): Int = 9 }' \
  'private fun expSafe50(x: String) = 1' \
  'fun useExplicitOnly50(f: Child50C) = pass50(::expSafe50, f.invoke(1))' \
  'interface Sink50C<in X>; interface Shell50C<X>; interface Hold50C<E>' \
  'private fun <T : Number> viaContra50(a: Sink50C<T>, p: T): Int = 1; private fun viaContra50(a: Sink50C<Int>, p: Any): String = ""' \
  'private fun <T : Number> viaNeg50(a: Shell50C<in T>, p: T): Int = 1; private fun viaNeg50(a: Shell50C<in Int>, p: Any): String = ""' \
  'private fun <T : Number> viaInv50(a: Hold50C<T>, p: T): Int = 1; private fun viaInv50(a: Hold50C<Int>, p: Any): String = ""' \
  'private fun contraOk50(x: String) = 1; private fun negOk50(x: String) = 1; private fun invOk50(x: String) = 1' \
  'fun useContraOk50(a: Sink50C<Number>, x: Int) = pass50(::contraOk50, viaContra50(a, x))' \
  'fun useNegOk50(a: Shell50C<Number>, x: Int) = pass50(::negOk50, viaNeg50(a, x))' \
  'fun useInvOk50(a: Hold50C<Int>, x: Int) = pass50(::invOk50, viaInv50(a, x))'
guard "$RB50AC" --strict; W50AC=$RC
commit "$RB50AC" "fixture b3b50-controls"
guard "$RB50AC" --strict --git-ref HEAD; R50AC=$RC
check "B3-B50 对照全部放行（(this).read() 最小合法/显式.invoke/声明与使用逆变+不变，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W50AC" "$R50AC"

check "变异 270a1 改动了守卫（_br_ident_chain_expr 将 this 退回原始段元组）" \
  mutate "$TMP/mut270a1" \
  '/def _br_ident_chain_expr/,/def _br_is_owner/s/return ("declared", "\."\.join(br_cn), False) if br_cn else None/return ("declared", br_cn, False) if br_cn else None/'
BIN="$TMP/mut270a1/architecture_guard.sh" guard "$RB50AC" --strict; BIN=
check "变异 270a1 被发现：最小合法 (this).read() 触发 IndexError（rc=2）" \
  rc_err 2 "IndexError"

check "变异 270a2 改动了守卫（_ch_expr_ident 撤销 (this) 接收者查找）" \
  mutate "$TMP/mut270a2" \
  '/def _ch_expr_ident/,/def _pick_first_tier/s/if tk_e == "this":/if False:/'
BIN="$TMP/mut270a2/architecture_guard.sh" guard "$RB50A" --strict; BIN=
grep -vF ":4 " "$TMP/b50a_expected" > "$TMP/mut270a2_expected"
check "变异 270a2 被发现：直接实参 (this).read() 第 4 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut270a2_expected" "$TMP/out"

check "变异 270b1 改动了守卫（_lookup_callee_sigs_at 恢复对声明型 .invoke 提前走 operator 过滤）" \
  mutate "$TMP/mut270b1" \
  '/if c_name == "invoke":/,/return _pick_first_tier/s/if eff_key\[0\] in ("fn", "suspend_fn") or (/if True or (/'
BIN="$TMP/mut270b1/architecture_guard.sh" guard "$RB50AC" --strict; BIN=
printf 'R7 %s:7 → %s.expSafe50\n' "$B50ACUSE" "$DBGP" > "$TMP/mut270b1_expected"
check "变异 270b1 被发现：显式 f.invoke(1) 错选 operator 重载导致第 7 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut270b1_expected" "$TMP/out"

check "变异 270b2 改动了守卫（_lookup_declared_member_sigs 撤销成员重写最小 declaring class 去重）" \
  mutate "$TMP/mut270b2" \
  '/def _lookup_declared_member_sigs/,/def _collect_declared_invoke_sigs/s/min_f_c = _minimal_declaring_classes(/min_f_c = {c for c, _ in grp} or _minimal_declaring_classes(/'
BIN="$TMP/mut270b2/architecture_guard.sh" guard "$RB50A" --strict; BIN=
grep -vF ":14 " "$TMP/b50a_expected" > "$TMP/mut270b2_expected"
check "变异 270b2 被发现：显式 f.invoke(n: Number) 协变覆盖第 14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut270b2_expected" "$TMP/out"

check "变异 270c1 改动了守卫（_sig_override_group_key 撤销方法级泛型形参位置归一化）" \
  mutate "$TMP/mut270c1" \
  '/def _sig_override_group_key/,/def _lookup_declared_member_sigs/s/if tp_n in tp_pos:/if False:/'
BIN="$TMP/mut270c1/architecture_guard.sh" guard "$RB50A" --strict; BIN=
grep -vE ":(25|26|27|28) " "$TMP/b50a_expected" > "$TMP/mut270c1_expected"
check "变异 270c1 被发现：重命名泛型 operator invoke 第 25-28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut270c1_expected" "$TMP/out"

check "变异 270d1 改动了守卫（_type_compatible 放行具体类型赋值给 lhs_tp）" \
  mutate "$TMP/mut270d1" \
  '/def _type_compatible/,/def _type_args_compatible/{/if r_kind == "lhs_tp":/{n;s/return False/return True/;};}'
BIN="$TMP/mut270d1/architecture_guard.sh" guard "$RB50A" --strict; BIN=
grep -vE ":(34|35) " "$TMP/b50a_expected" > "$TMP/mut270d1_expected"
check "变异 270d1 被发现：逆变特化反转第 34/35 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut270d1_expected" "$TMP/out"
BIN="$TMP/mut270d1/architecture_guard.sh" guard "$RB50AC" --strict; BIN=
printf 'R7 %s:13 → %s.contraOk50\nR7 %s:14 → %s.negOk50\n' \
  "$B50ACUSE" "$DBGP" "$B50ACUSE" "$DBGP" > "$TMP/mut270d1_ctrl_expected"
check "变异 270d1 对照被发现：声明/使用逆变第 13/14 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut270d1_ctrl_expected" "$TMP/out"

RB51A=$(new_repo b3b51-a)
register "$RB51A"
kt "$RB51A" "$DBG" "$DBGP" \
  'fun direct51(x: Int) = x' \
  'fun labelled51(x: Int) = x' \
  'fun typed51(x: Int) = x' \
  'fun extMemInt51(x: Int) = x' \
  'fun extInvSame51(x: Int) = x' \
  'fun extInvFallback51(x: Int) = x' \
  'fun extNonOpSame51(x: Int) = x' \
  'fun extCrossOp51(x: Int) = x' \
  'fun extCrossNonOp51(x: Int) = x' \
  'fun extFnFallback51(x: Int) = x' \
  'fun ovBoundSug51(x: Int) = x' \
  'fun ovBoundExp51(x: Int) = x' \
  'fun ovBoundRead51(x: Int) = x' \
  'fun ovBoundOp51(x: Int) = x' \
  'fun defMixIm51(x: Int) = x' \
  'fun defMixEx51(x: Int) = x' \
  'fun defMixRd51(x: Int) = x' \
  'fun defZeroIm51(x: Int) = x' \
  'fun defZeroEx51(x: Int) = x' \
  'fun defZeroRd51(x: Int) = x'
kt "$RB51A" "$APP_MAIN/debug/TargetsB351.kt" "$DBGP" \
  'class CrossExt51; class CrossNonOp51' \
  'operator fun CrossExt51.invoke(x: Int): Int = 7' \
  'fun CrossNonOp51.invoke(x: Int): Int = 7'
B51AUSE=$APP_MAIN/debug/UseB351.kt
kt "$RB51A" "$B51AUSE" "$DBGP" \
  'private fun pass51(f: (Int) -> Int, x: Int) = f(x); private fun pass51(f: (String) -> Int, x: String) = f(x)' \
  'private fun direct51(x: String) = 1; private fun labelled51(x: String) = 1; private fun typed51(x: String) = 1; private fun extMemInt51(x: String) = 1' \
  'class Direct51 { fun read(): Int = 7 }; class Labelled51 { fun read(): Int = 7 }; class Typed51 { fun read(): Int = 7 }' \
  'private operator fun Direct51.invoke() = (((this))).read()' \
  'private operator fun Labelled51.invoke() = (((this@invoke))).read()' \
  'private operator fun Typed51.invoke(): Int = (((this))).read()' \
  'fun useDirect51(a: Direct51) = pass51(::direct51, a())' \
  'fun useLabelled51(a: Labelled51) = pass51(::labelled51, a())' \
  'fun useTyped51(a: Typed51) = pass51(::typed51, a())' \
  'class IntLeaf51 { fun read(): Int = 7 }; class TextHost51 { fun read(): String = ""; operator fun IntLeaf51.invoke() = (((this))).read(); fun positive(a: IntLeaf51) = pass51(::extMemInt51, a()) }' \
  'private fun extInvSame51(x: String) = 1; private fun extInvFallback51(x: String) = 1; private fun extNonOpSame51(x: String) = 1; private fun extCrossOp51(x: String) = 1; private fun extCrossNonOp51(x: String) = 1; private fun extFnFallback51(x: String) = 1' \
  'class Empty51; class Plain51 { fun invoke(x: Int): String = ""; fun invoke(x: Number): Int = 9 }; class NonOp51' \
  'private operator fun Empty51.invoke(x: Int): Int = 7; private operator fun Plain51.invoke(x: String): Int = 7; private fun NonOp51.invoke(x: Int): Int = 1' \
  'typealias F0_51 = () -> String; private operator fun F0_51.invoke(x: Int): Int = 1' \
  'fun useExtInvSame51(e: Empty51) = pass51(::extInvSame51, e.invoke(1))' \
  'fun useExtInvFallback51(p: Plain51) = pass51(::extInvFallback51, p.invoke("x"))' \
  'fun useExtNonOpSame51(n: NonOp51) = pass51(::extNonOpSame51, n.invoke(1))' \
  'fun useExtCrossOp51(c: CrossExt51) = pass51(::extCrossOp51, c.invoke(1))' \
  'fun useExtCrossNonOp51(c: CrossNonOp51) = pass51(::extCrossNonOp51, c.invoke(1))' \
  'fun useExtFnFallback51(f: F0_51) = pass51(::extFnFallback51, f.invoke(1))' \
  'private fun ovBoundSug51(x: String) = 1; private fun ovBoundExp51(x: String) = 1; private fun ovBoundRead51(x: String) = 1; private fun ovBoundOp51(x: String) = 1' \
  'interface L51 { fun l(): Int }; interface R51; class Both51 : L51, R51 { override fun l() = 9 }' \
  'interface Parent51 { operator fun <A> invoke(x: A): Any where A : L51, A : R51; fun <A> read(x: A): Any where A : L51, A : R51 }' \
  'class Child51 : Parent51 { override fun <B> invoke(x: B): Int where B : R51, B : L51 = x.l(); override fun <B> read(x: B): Int where B : R51, B : L51 = x.l() }' \
  'class ChildOp51 : Parent51 { override operator fun <B> invoke(x: B): Int where B : R51, B : L51 = x.l(); override fun <B> read(x: B): Int where B : R51, B : L51 = x.l() }' \
  'fun useOvBoundSug51(c: Child51, x: Both51) = pass51(::ovBoundSug51, c(x))' \
  'fun useOvBoundExp51(c: Child51, x: Both51) = pass51(::ovBoundExp51, c.invoke(x))' \
  'fun useOvBoundRead51(c: Child51, x: Both51) = pass51(::ovBoundRead51, c.read(x))' \
  'fun useOvBoundOp51(c: ChildOp51, x: Both51) = pass51(::ovBoundOp51, c(x))' \
  'private fun defMixIm51(x: String) = 1; private fun defMixEx51(x: String) = 1; private fun defMixRd51(x: String) = 1; private fun defZeroIm51(x: String) = 1; private fun defZeroEx51(x: String) = 1; private fun defZeroRd51(x: String) = 1' \
  'interface PMix51 { operator fun invoke(a: Number = 1, b: String): Any; fun read(a: Number = 1, b: String): Any }' \
  'class CMix51 : PMix51 { override fun invoke(a: Number, b: String): Int = 7; override fun read(a: Number, b: String): Int = 7 }' \
  'interface PZero51 { operator fun invoke(x: Number = 1): Any; fun zeroRead(x: Number = 1): Any }' \
  'class CZero51 : PZero51 { override fun invoke(x: Number): Int = 7; override fun zeroRead(x: Number): Int = 7 }' \
  'fun useDefMixIm51(c: CMix51) = pass51(::defMixIm51, c(b = ""))' \
  'fun useDefMixEx51(c: CMix51) = pass51(::defMixEx51, c.invoke(b = ""))' \
  'fun useDefMixRd51(c: CMix51) = pass51(::defMixRd51, c.read(b = ""))' \
  'fun useDefZeroIm51(c: CZero51) = pass51(::defZeroIm51, c())' \
  'fun useDefZeroEx51(c: CZero51) = pass51(::defZeroEx51, c.invoke())' \
  'fun useDefZeroRd51(c: CZero51) = pass51(::defZeroRd51, c.zeroRead())'
guard "$RB51A" --strict; W51A=$RC; cp "$TMP/out" "$TMP/w51a_out"
commit "$RB51A" "fixture b3b51-a"
{ echo "R7 $B51AUSE:8 → $DBGP.direct51"
  echo "R7 $B51AUSE:9 → $DBGP.labelled51"
  echo "R7 $B51AUSE:10 → $DBGP.typed51"
  echo "R7 $B51AUSE:11 → $DBGP.extMemInt51"
  echo "R7 $B51AUSE:16 → $DBGP.extInvSame51"
  echo "R7 $B51AUSE:17 → $DBGP.extInvFallback51"
  echo "R7 $B51AUSE:18 → $DBGP.extNonOpSame51"
  echo "R7 $B51AUSE:19 → $DBGP.extCrossOp51"
  echo "R7 $B51AUSE:20 → $DBGP.extCrossNonOp51"
  echo "R7 $B51AUSE:21 → $DBGP.extFnFallback51"
  echo "R7 $B51AUSE:27 → $DBGP.ovBoundSug51"
  echo "R7 $B51AUSE:28 → $DBGP.ovBoundExp51"
  echo "R7 $B51AUSE:29 → $DBGP.ovBoundRead51"
  echo "R7 $B51AUSE:30 → $DBGP.ovBoundOp51"
  echo "R7 $B51AUSE:36 → $DBGP.defMixIm51"
  echo "R7 $B51AUSE:37 → $DBGP.defMixEx51"
  echo "R7 $B51AUSE:38 → $DBGP.defMixRd51"
  echo "R7 $B51AUSE:39 → $DBGP.defZeroIm51"
  echo "R7 $B51AUSE:40 → $DBGP.defZeroEx51"
  echo "R7 $B51AUSE:41 → $DBGP.defZeroRd51"
} > "$TMP/b51a_expected"
guard "$RB51A" --strict --git-ref HEAD; R51A=$RC
check "B3-B51 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W51A" "$R51A" "$TMP/b51a_expected" "$TMP/w51a_out" "$TMP/out"

RB51AC=$(new_repo b3b51-controls)
register "$RB51AC"
kt "$RB51AC" "$DBG" "$DBGP" \
  'fun safeMemText51(x: Int) = x' \
  'fun safeNonOp51(x: Int) = x' \
  'fun safeFnExp51(x: Int) = x' \
  'fun safeFnImp51(x: Int) = x' \
  'fun safeBoundDiff51(x: Int) = x' \
  'fun safeDefLong51(x: Int) = x'
B51ACUSE=$APP_MAIN/debug/ControlsB351.kt
kt "$RB51AC" "$B51ACUSE" "$DBGP" \
  'private fun pass51(f: (Int) -> Int, x: Int) = f(x); private fun pass51(f: (String) -> Int, x: String) = f(x)' \
  'private fun safeMemText51(x: String) = 1; private fun safeNonOp51(x: String) = 1; private fun safeFnExp51(x: String) = 1; private fun safeFnImp51(x: String) = 1; private fun safeBoundDiff51(x: String) = 1; private fun safeDefLong51(x: String) = 1' \
  'class TextLeaf51C { fun read(): String = "" }; class IntHost51C { fun read(): Int = 9; operator fun TextLeaf51C.invoke() = (((this))).read(); fun safe(a: TextLeaf51C) = pass51(::safeMemText51, a()) }' \
  'class Text51C; private fun Text51C.invoke(x: Int): String = ""; fun useSafeNonOp51(t: Text51C) = pass51(::safeNonOp51, t.invoke(1))' \
  'typealias F51C = (Number) -> String; private operator fun F51C.invoke(x: Int): Int = 1; private fun idF51C(f: F51C): F51C = f' \
  'fun useSafeFnExp51(f: F51C, n: Int) = pass51(::safeFnExp51, f.invoke(n))' \
  'fun useSafeFnImp51(f: F51C, n: Int) = pass51(::safeFnImp51, idF51C(f)(n))' \
  'interface L51C { fun l(): Int }; interface R51C; interface S51C; class BothS51C : L51C, S51C { override fun l() = 9 }' \
  'interface P51C { operator fun <A> invoke(x: A): Any where A : L51C, A : R51C }; class C51C : P51C { override fun <B> invoke(x: B): Int where B : R51C, B : L51C = x.l(); operator fun <B> invoke(x: B): String where B : L51C, B : S51C = "" }' \
  'fun useSafeBoundDiff51(c: C51C, x: BothS51C) = pass51(::safeBoundDiff51, c(x))' \
  'interface PDef51C { operator fun invoke(a: Number = 1, b: String): Any }; class CDef51C : PDef51C { override fun invoke(a: Number, b: String): Int = 7; fun invoke(a: Long): String = "" }' \
  'fun useSafeDefLong51(c: CDef51C) = pass51(::safeDefLong51, c.invoke(1L))'
guard "$RB51AC" --strict; W51AC=$RC
commit "$RB51AC" "fixture b3b51-controls"
guard "$RB51AC" --strict --git-ref HEAD; R51AC=$RC
check "B3-B51 对照全部放行（扩展成员宿主歧义对照/非operator扩展/函数成员优先/多上界不同组/Long实重载，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W51AC" "$R51AC"

check "变异 271a1 改动了守卫（_br_this_receiver_key 忽略扩展接收者）" \
  mutate "$TMP/mut271a1" \
  '/def _br_this_receiver_key/,/def _br_is_top_or_comp/{/if label is None:/{n;s/if sig_rec_type is not None:/if False and sig_rec_type is not None:/;};}'
BIN="$TMP/mut271a1/architecture_guard.sh" guard "$RB51A" --strict; BIN=
grep -vE ":(8|11) " "$TMP/b51a_expected" > "$TMP/mut271a1_expected"
check "变异 271a1 被发现：扩展声明无标签括号 this 第 8/11 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271a1_expected" "$TMP/out"
BIN="$TMP/mut271a1/architecture_guard.sh" guard "$RB51AC" --strict; BIN=
printf 'R7 %s:4 → %s.safeMemText51\n' "$B51ACUSE" "$DBGP" > "$TMP/mut271a1_ctrl_expected"
check "变异 271a1 对照被发现：扩展误解析分派宿主 IntHost51C 第 4 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271a1_ctrl_expected" "$TMP/out"

check "变异 271a2 改动了守卫（_br_this_receiver_key 撤销函数名标签 this@invoke 查找）" \
  mutate "$TMP/mut271a2" \
  '/def _br_this_receiver_key/,/def _br_is_top_or_comp/s/if sig_rec_type is not None and sig_fun_label == label:/if False:/'
BIN="$TMP/mut271a2/architecture_guard.sh" guard "$RB51A" --strict; BIN=
grep -vF ":9 " "$TMP/b51a_expected" > "$TMP/mut271a2_expected"
check "变异 271a2 被发现：括号 this@invoke 第 9 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271a2_expected" "$TMP/out"

check "变异 271b1 改动了守卫（_lookup_callee_sigs_at 撤销显式成员调用的通用扩展查找）" \
  mutate "$TMP/mut271b1" \
  '/def _lookup_callee_sigs_at/,/def _unwrap_paren_callee/s/fun_ext_tiers = _active_ext_fun_tiers(eff_key, c_name, val_ext_cands=val_file_cands, allow_val_exts=bool(scope_ext_cands))/fun_ext_tiers = ()/'
BIN="$TMP/mut271b1/architecture_guard.sh" guard "$RB51A" --strict; BIN=
grep -vE ":(16|17|18|19|20) " "$TMP/b51a_expected" > "$TMP/mut271b1_expected"
check "变异 271b1 被发现：同/跨文件 operator 与非 operator 显式 .invoke 扩展第 16-20 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271b1_expected" "$TMP/out"

check "变异 271b2 改动了守卫（_lookup_callee_sigs_at 混同函数类型成员 invoke 与扩展层）" \
  mutate "$TMP/mut271b2" \
  '/def _lookup_callee_sigs_at/,/def _unwrap_paren_callee/s/return _pick_first_tier((fn_mem_sigs, (), \*fn_ext_tiers))/return [*fn_mem_sigs, *(s for t in fn_ext_tiers for s in t)]/'
BIN="$TMP/mut271b2/architecture_guard.sh" guard "$RB51AC" --strict; BIN=
printf 'R7 %s:7 → %s.safeFnExp51\n' "$B51ACUSE" "$DBGP" > "$TMP/mut271b2_ctrl_expected"
check "变异 271b2 对照被发现：显式 f.invoke(n) 被 F51C.invoke 抢占导致第 7 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271b2_ctrl_expected" "$TMP/out"

check "变异 271b3 改动了守卫（_resolve_call_expr_ret_key 取消显式/隐式调用非扩展优先于扩展）" \
  mutate "$TMP/mut271b3" \
  '/def _resolve_call_expr_ret_key/,/def _parse_parens_call_args/s/if any(not s\.get("_is_ext_invoke") for s in matched):/if False:/'
BIN="$TMP/mut271b3/architecture_guard.sh" guard "$RB51AC" --strict; BIN=
printf 'R7 %s:8 → %s.safeFnImp51\n' "$B51ACUSE" "$DBGP" > "$TMP/mut271b3_ctrl_expected"
check "变异 271b3 对照被发现：隐式 f(n) 被 F51C.invoke 抢占导致第 8 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271b3_ctrl_expected" "$TMP/out"

check "变异 271c1 改动了守卫（_sig_override_group_key 撤销泛型多上界书写顺序归一化）" \
  mutate "$TMP/mut271c1" \
  '/def _sig_override_group_key/,/def _merge_override_defaults/s/norm_bounds\.append(tuple(sorted({_norm_tp_key(bk) for bk in mv\[1\]\[1\] if bk is not None}, key=repr)))/norm_bounds.append(tuple(_norm_tp_key(bk) for bk in mv[1][1] if bk is not None))/'
BIN="$TMP/mut271c1/architecture_guard.sh" guard "$RB51A" --strict; BIN=
grep -vE ":(27|28|29|30) " "$TMP/b51a_expected" > "$TMP/mut271c1_expected"
check "变异 271c1 被发现：换序多上界泛型覆盖第 27-30 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271c1_expected" "$TMP/out"

check "变异 271d1 改动了守卫（_merge_override_defaults 撤销父声明默认参数继承）" \
  mutate "$TMP/mut271d1" \
  '/def _merge_override_defaults/,/def _lookup_declared_member_sigs/s/if not def_bits or not any(def_bits):/if True:/'
BIN="$TMP/mut271d1/architecture_guard.sh" guard "$RB51A" --strict; BIN=
grep -vE ":(36|37|38|39|40|41) " "$TMP/b51a_expected" > "$TMP/mut271d1_expected"
check "变异 271d1 被发现：覆盖方法继承默认实参第 36-41 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut271d1_expected" "$TMP/out"

RB52A=$(new_repo b3b52-a)
register "$RB52A"
kt "$RB52A" "$DBG" "$DBGP" \
  'fun nestedSafe52(x: Int) = x' \
  'fun nestedAfter52(x: Int) = x' \
  'fun exprLocal52(x: Int) = x' \
  'fun importFallback52(x: Int) = x' \
  'fun starFallback52(x: Int) = x' \
  'fun fnImpFallback52(x: Int) = x' \
  'fun wrapFb52Hit(x: Int) = x' \
  'fun wrapImp52Hit(x: Int) = x' \
  'fun wrapRet52Hit(x: Int) = x' \
  'fun addsOpSugar52(x: Int) = x' \
  'fun ifaceSugar52(x: Int) = x'
kt "$RB52A" "$APP_MAIN/java/com/saschl/cameragps/debug/Targets52.kt" "$DBGP" \
  'class ImportFallback52; class StarFallback52' \
  'fun ImportFallback52.invoke(x: Int): Int = 7'
kt "$RB52A" "$APP_MAIN/java/com/saschl/cameragps/alt52/Ext52.kt" "com.saschl.cameragps.alt52" \
  "import $DBGP.ImportFallback52" \
  'fun ImportFallback52.invoke(x: String): String = ""'
kt "$RB52A" "$APP_MAIN/java/com/saschl/cameragps/star52/Ext52.kt" "com.saschl.cameragps.star52" \
  "import $DBGP.StarFallback52" \
  'fun StarFallback52.invoke(x: Int): Int = 7'
B52AUSE=$APP_MAIN/debug/UseB352.kt
kt "$RB52A" "$B52AUSE" "$DBGP" \
  'import com.saschl.cameragps.alt52.invoke' \
  'import com.saschl.cameragps.star52.*' \
  'private fun pass52(f: (Int) -> Int, x: Int) = f(x); private fun pass52(f: (String) -> Int, x: String) = f(x)' \
  'private fun nestedAfter52(x: String) = 1; private fun nestedSafe52(x: String) = 1; private fun exprLocal52(x: String) = 1; private fun importFallback52(x: String) = 1; private fun starFallback52(x: String) = 1' \
  'class Nested52; class ExprLocal52 { fun read(): Int = 7 }' \
  'private fun StarFallback52.invoke(x: String): String = ""' \
  'fun useImportFallback52(a: ImportFallback52) = pass52(::importFallback52, a.invoke(1))' \
  'fun useStarFallback52(a: StarFallback52) = pass52(::starFallback52, a.invoke(1))' \
  'fun useNestedAfter52(e: Nested52) {' \
  '  fun Nested52.invoke(x: Int): Int = 7' \
  '  if (true) {' \
  '    fun Nested52.invoke(x: Number): String = ""' \
  '    pass52(::nestedSafe52, e.invoke(1))' \
  '  }' \
  '  pass52(::nestedAfter52, e.invoke(1))' \
  '}' \
  'fun useExprLocal52(e: ExprLocal52) {' \
  '  fun ExprLocal52.invoke() = (((this))).read()' \
  '  pass52(::exprLocal52, e.invoke())' \
  '}' \
  'private fun fnImpFallback52(x: String) = 1; private fun wrapFb52Hit(x: String) = 1; private fun wrapImp52Hit(x: String) = 1; private fun wrapRet52Hit(x: String) = 1' \
  'typealias F0_52 = () -> String; private operator fun F0_52.invoke(x: Int): Int = 7; private fun idF0_52(f: F0_52): F0_52 = f' \
  'private fun wrapFb52(f: F0_52, n: Int) = f.invoke(n); private fun wrapImp52(f: F0_52, n: Int) = f(n); private fun wrapRet52(f: F0_52, n: Int) = idF0_52(f)(n)' \
  'fun useFnImpFallback52(f: F0_52, n: Int) = pass52(::fnImpFallback52, f(n))' \
  'fun useWrapFb52(f: F0_52, n: Int) = pass52(::wrapFb52Hit, wrapFb52(f, n))' \
  'fun useWrapImp52(f: F0_52, n: Int) = pass52(::wrapImp52Hit, wrapImp52(f, n))' \
  'fun useWrapRet52(f: F0_52, n: Int) = pass52(::wrapRet52Hit, wrapRet52(f, n))' \
  'private fun addsOpSugar52(x: String) = 1; private fun ifaceSugar52(x: String) = 1' \
  'open class DefParent52 { open fun invoke(x: Number = 1): Any = x }; class AddsOp52 : DefParent52() { override operator fun invoke(x: Number): Int = 7 }' \
  'interface HasOp52 { operator fun invoke(x: Number): Any }; interface HasDef52 { fun invoke(x: Number = 1): Any }; class MixIf52 : HasOp52, HasDef52 { override fun invoke(x: Number): Int = 7 }' \
  'fun useAddsOpSugar52(a: AddsOp52) = pass52(::addsOpSugar52, a())' \
  'fun useIfaceSugar52(m: MixIf52) = pass52(::ifaceSugar52, m())'
guard "$RB52A" --strict; W52A=$RC; cp "$TMP/out" "$TMP/w52a_out"
commit "$RB52A" "fixture b3b52-a"
{ echo "R7 $B52AUSE:8 → $DBGP.importFallback52"
  echo "R7 $B52AUSE:9 → $DBGP.starFallback52"
  echo "R7 $B52AUSE:16 → $DBGP.nestedAfter52"
  echo "R7 $B52AUSE:20 → $DBGP.exprLocal52"
  echo "R7 $B52AUSE:25 → $DBGP.fnImpFallback52"
  echo "R7 $B52AUSE:26 → $DBGP.wrapFb52Hit"
  echo "R7 $B52AUSE:27 → $DBGP.wrapImp52Hit"
  echo "R7 $B52AUSE:28 → $DBGP.wrapRet52Hit"
  echo "R7 $B52AUSE:32 → $DBGP.addsOpSugar52"
  echo "R7 $B52AUSE:33 → $DBGP.ifaceSugar52"
} > "$TMP/b52a_expected"
guard "$RB52A" --strict --git-ref HEAD; R52A=$RC
check "B3-B52 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W52A" "$R52A" "$TMP/b52a_expected" "$TMP/w52a_out" "$TMP/out"

RB52AC=$(new_repo b3b52-controls)
register "$RB52AC"
kt "$RB52AC" "$DBG" "$DBGP" \
  'fun safeImpPrio52(x: Int) = x' \
  'fun safeStarLoses52(x: Int) = x' \
  'fun safeLocalWins52(x: Int) = x' \
  'fun safeNestedInner52(x: Int) = x'
kt "$RB52AC" "$APP_MAIN/java/com/saschl/cameragps/debug/Targets52C.kt" "$DBGP" \
  'class ImportPrio52C; class StarLoses52C' \
  'fun ImportPrio52C.invoke(x: Int): Int = 7'
kt "$RB52AC" "$APP_MAIN/java/com/saschl/cameragps/alt52c/Ext52C.kt" "com.saschl.cameragps.alt52c" \
  "import $DBGP.ImportPrio52C" \
  'fun ImportPrio52C.invoke(x: Number): String = ""'
kt "$RB52AC" "$APP_MAIN/java/com/saschl/cameragps/star52c/Ext52C.kt" "com.saschl.cameragps.star52c" \
  "import $DBGP.StarLoses52C" \
  'fun StarLoses52C.invoke(x: Int): Int = 7'
B52ACUSE=$APP_MAIN/debug/ControlsB352.kt
kt "$RB52AC" "$B52ACUSE" "$DBGP" \
  'import com.saschl.cameragps.alt52c.invoke' \
  'import com.saschl.cameragps.star52c.*' \
  'private fun pass52(f: (Int) -> Int, x: Int) = f(x); private fun pass52(f: (String) -> Int, x: String) = f(x)' \
  'private fun safeImpPrio52(x: String) = 1; private fun safeStarLoses52(x: String) = 1; private fun safeLocalWins52(x: String) = 1; private fun safeNestedInner52(x: String) = 1' \
  'class Both52C; class Nested52C' \
  'private fun StarLoses52C.invoke(x: Number): String = ""' \
  'fun useSafeImpPrio52(e: ImportPrio52C) = pass52(::safeImpPrio52, e.invoke(1))' \
  'fun useSafeStarLoses52(e: StarLoses52C) = pass52(::safeStarLoses52, e.invoke(1))' \
  'class Host52C {' \
  '  fun Both52C.invoke(x: Int): Int = 7' \
  '  fun localWins(e: Both52C) {' \
  '    fun Both52C.invoke(x: Number): String = ""' \
  '    pass52(::safeLocalWins52, e.invoke(1))' \
  '  }' \
  '}' \
  'fun useSafeNestedInner52(e: Nested52C) {' \
  '  fun Nested52C.invoke(x: Int): Int = 7' \
  '  if (true) {' \
  '    fun Nested52C.invoke(x: Number): String = ""' \
  '    pass52(::safeNestedInner52, e.invoke(1))' \
  '  }' \
  '}'
guard "$RB52AC" --strict; W52AC=$RC
commit "$RB52AC" "fixture b3b52-controls"
guard "$RB52AC" --strict --git-ref HEAD; R52AC=$RC
check "B3-B52 对照全部放行（显式导入胜同包/同包胜星号/局部胜成员/内块胜外块，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W52AC" "$R52AC"

check "变异 272a1 改动了守卫（_collect_top_ext_import_tiers 合并显式导入、同包与星号导入层）" \
  mutate "$TMP/mut272a1" \
  '/def _collect_top_ext_import_tiers/,/def _dotted_pkg_top_fun_cands/s/return \[tier for tier in (imp_tier, pkg_tier, star_tier) if tier\]/return [[*imp_tier, *pkg_tier, *star_tier]]/'
BIN="$TMP/mut272a1/architecture_guard.sh" guard "$RB52AC" --strict; BIN=
printf 'R7 %s:8 → %s.safeImpPrio52\nR7 %s:9 → %s.safeStarLoses52\n' \
  "$B52ACUSE" "$DBGP" "$B52ACUSE" "$DBGP" > "$TMP/mut272a1_ctrl_expected"
check "变异 272a1 对照被发现：合并包与导入层导致第 8/9 行误报（局部第 14/21 行仍放行）" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272a1_ctrl_expected" "$TMP/out"

check "变异 272a2 改动了守卫（_lookup_callee_sigs_at 合并全部分层扩展候选）" \
  mutate "$TMP/mut272a2" \
  '/for ext_t in fun_ext_tiers:/,/return _pick_first_tier/{s/if ext_t and (call_spec_here is None or any(_matches_sig(call_spec_here, s, compat_fn=cf_ext, match_kw=match_kw) for s in ext_t)):/if False:/;}'
BIN="$TMP/mut272a2/architecture_guard.sh" guard "$RB52AC" --strict; BIN=
printf 'R7 %s:8 → %s.safeImpPrio52\nR7 %s:9 → %s.safeStarLoses52\nR7 %s:14 → %s.safeLocalWins52\nR7 %s:21 → %s.safeNestedInner52\n' \
  "$B52ACUSE" "$DBGP" "$B52ACUSE" "$DBGP" "$B52ACUSE" "$DBGP" "$B52ACUSE" "$DBGP" > "$TMP/mut272a2_ctrl_expected"
check "变异 272a2 对照被发现：混淆局部、成员与包级扩展层导致第 8/9/14/21 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272a2_ctrl_expected" "$TMP/out"

check "变异 272b1 改动了守卫（body 扫描撤销局部扩展签名返回类型回填接入）" \
  mutate "$TMP/mut272b1" \
  '/l_sig\["receiver_type"\] = l_rec_k/,/scope_stack\[-1\]\.setdefault/s/local_fun_sig_obj = l_sig/pass/'
BIN="$TMP/mut272b1/architecture_guard.sh" guard "$RB52A" --strict; BIN=
grep -vE ":(16|20) " "$TMP/b52a_expected" > "$TMP/mut272b1_expected"
check "变异 272b1 被发现：局部扩展返回标注与表达式体第 16/20 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272b1_expected" "$TMP/out"

check "变异 272c1 改动了守卫（_classify_value_binding 撤销函数标注直接调用糖扩展回退）" \
  mutate "$TMP/mut272c1" \
  '/def _classify_value_binding/,/def _cur_expected_fn_context/{/if t_key is not None and not t_key\[2\]:/{n;s/mem_exts, pkg_exts = _active_ext_invoke_sigs(t_key)/mem_exts, pkg_exts = (), ()/;};}'
BIN="$TMP/mut272c1/architecture_guard.sh" guard "$RB52A" --strict; BIN=
grep -vF ":25 " "$TMP/b52a_expected" > "$TMP/mut272c1_expected"
check "变异 272c1 被发现：函数值显式标注直接调用糖扩展回退第 25 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272c1_expected" "$TMP/out"

check "变异 272c2 改动了守卫（_val_sigs_for 撤销声明阶段函数值隐式扩展回退）" \
  mutate "$TMP/mut272c2" \
  '/def _val_sigs_for/,/def _make_br_ctx/s/if include_exts:/if False:/'
BIN="$TMP/mut272c2/architecture_guard.sh" guard "$RB52A" --strict; BIN=
grep -vE ":(27|28) " "$TMP/b52a_expected" > "$TMP/mut272c2_expected"
check "变异 272c2 被发现：表达式体 wrapImp52/wrapRet52 第 27/28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272c2_expected" "$TMP/out"

check "变异 272c3 改动了守卫（_br_cands 撤销声明阶段显式点调用扩展层查找）" \
  mutate "$TMP/mut272c3" \
  '/def _br_cands/,/if not is_ident_chain:/s/ext_tiers_b = _br_active_ext_tiers(recv_k_b, c_fn_br, br_cn=br_cn, br_braces=br_braces, inst_ancestors=br_inst_anc)/ext_tiers_b = ()/'
BIN="$TMP/mut272c3/architecture_guard.sh" guard "$RB52A" --strict; BIN=
grep -vF ":26 " "$TMP/b52a_expected" > "$TMP/mut272c3_expected"
check "变异 272c3 被发现：表达式体 wrapFb52 第 26 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272c3_expected" "$TMP/out"

check "变异 272d1 改动了守卫（_collect_declared_invoke_sigs 撤销普通祖先默认参数收录）" \
  mutate "$TMP/mut272d1" \
  '/def _collect_declared_invoke_sigs/,/def _type_args_compatible/s/nonop_anc_invs = \[ms for ms in decls\.member_fun_specs\.get(b_idx, {})\.get("invoke", ()) if not ms\.get("_is_private")\]/nonop_anc_invs = ()/'
BIN="$TMP/mut272d1/architecture_guard.sh" guard "$RB52A" --strict; BIN=
grep -vE ":(32|33) " "$TMP/b52a_expected" > "$TMP/mut272d1_expected"
check "变异 272d1 被发现：隐式调用继承普通祖先默认值第 32/33 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut272d1_expected" "$TMP/out"

RB53A=$(new_repo b3b53-a)
register "$RB53A"
kt "$RB53A" "$DBG" "$DBGP" \
  'fun compFallback53(x: Int) = x' \
  'fun compRead53(x: Int) = x' \
  'fun ovExt53(x: Int) = x' \
  'fun localParamSugar53(x: Int) = x' \
  'fun localParamRet53(x: Int) = x' \
  'fun localVarSugar53(x: Int) = x'
B53AUSE=$APP_MAIN/debug/UseB353.kt
kt "$RB53A" "$B53AUSE" "$DBGP" \
  'private fun pass53(f: (Int) -> Int, x: Int) = f(x); private fun pass53(f: (String) -> Int, x: String) = f(x)' \
  'private fun compFallback53(x: String) = 1; private fun compRead53(x: String) = 1; private fun ovExt53(x: String) = 1; private fun localParamSugar53(x: String) = 1; private fun localParamRet53(x: String) = 1; private fun localVarSugar53(x: String) = 1' \
  'class D53; class E53' \
  'class CompHost53 {' \
  '  companion object {' \
  '    operator fun D53.invoke(x: Int): Int = 7' \
  '    fun D53.read53(x: Int): Int = 7' \
  '  }' \
  '  fun callComp(d: D53) = pass53(::compFallback53, d(1))' \
  '  fun callCompRead(d: D53) = pass53(::compRead53, d.read53(1))' \
  '}' \
  'open class BaseExtOv53 { open operator fun E53.invoke(x: Int): Any = x }' \
  'class SubExtOv53 : BaseExtOv53() {' \
  '  override operator fun E53.invoke(x: Int): Int = 7' \
  '  fun callOv(e: E53) = pass53(::ovExt53, e.invoke(1))' \
  '}' \
  'typealias F0_53 = () -> String; private fun idF0_53(f: F0_53): F0_53 = f' \
  'fun callLocalParam53(f: F0_53) {' \
  '  operator fun F0_53.invoke(x: Int): Int = 7' \
  '  pass53(::localParamSugar53, f(1))' \
  '  pass53(::localParamRet53, idF0_53(f)(1))' \
  '}' \
  'fun callLocalVar53(f: F0_53) {' \
  '  val g: F0_53 = f' \
  '  operator fun F0_53.invoke(x: Int): Int = 7' \
  '  pass53(::localVarSugar53, g(1))' \
  '}'
guard "$RB53A" --strict; W53A=$RC; cp "$TMP/out" "$TMP/w53a_out"
commit "$RB53A" "fixture b3b53-a"
{ echo "R7 $B53AUSE:10 → $DBGP.compFallback53"
  echo "R7 $B53AUSE:11 → $DBGP.compRead53"
  echo "R7 $B53AUSE:16 → $DBGP.ovExt53"
  echo "R7 $B53AUSE:21 → $DBGP.localParamSugar53"
  echo "R7 $B53AUSE:22 → $DBGP.localParamRet53"
  echo "R7 $B53AUSE:27 → $DBGP.localVarSugar53"
} > "$TMP/b53a_expected"
guard "$RB53A" --strict --git-ref HEAD; R53A=$RC
check "B3-B53 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W53A" "$R53A" "$TMP/b53a_expected" "$TMP/w53a_out" "$TMP/out"

RB53AC=$(new_repo b3b53-controls)
register "$RB53AC"
kt "$RB53AC" "$DBG" "$DBGP" \
  'fun safeMemBeforeComp53(x: Int) = x' \
  'fun safePkgBeforeStar53(x: Int) = x' \
  'fun safePkgRet53(x: Int) = x' \
  'fun safeVarAfter53(x: Int) = x' \
  'fun safeWrapExp53(x: Int) = x' \
  'fun safeWrapImp53(x: Int) = x' \
  'fun safeWrapRet53(x: Int) = x' \
  'fun safeWrapInImp53(x: Int) = x' \
  'fun safeWrapInRet53(x: Int) = x'
kt "$RB53AC" "$APP_MAIN/java/com/saschl/cameragps/debug/Targets53C.kt" "$DBGP" \
  'class C53C' \
  'open class ParentComp53C { companion object { fun C53C.read(x: Int): Int = 7 } }' \
  'typealias F0Pkg53C = () -> String' \
  'operator fun F0Pkg53C.invoke(x: Number): String = ""' \
  'typealias F0Wrap53C = () -> String'
kt "$RB53AC" "$APP_MAIN/java/com/saschl/cameragps/star53c/Ext53C.kt" "com.saschl.cameragps.star53c" \
  "import $DBGP.F0Pkg53C" \
  'operator fun F0Pkg53C.invoke(x: Int): Int = 7'
kt "$RB53AC" "$APP_MAIN/java/com/saschl/cameragps/wrap53c/Ext53C.kt" "com.saschl.cameragps.wrap53c" \
  "import $DBGP.F0Wrap53C" \
  'operator fun F0Wrap53C.invoke(x: Number): String = ""'
B53ACUSE=$APP_MAIN/debug/ControlsB353.kt
kt "$RB53AC" "$B53ACUSE" "$DBGP" \
  'import com.saschl.cameragps.star53c.*' \
  'import com.saschl.cameragps.wrap53c.invoke' \
  'private fun pass53(f: (Int) -> Int, x: Int) = f(x); private fun pass53(f: (String) -> Int, x: String) = f(x)' \
  'private fun safeMemBeforeComp53(x: String) = 1; private fun safePkgBeforeStar53(x: String) = 1; private fun safePkgRet53(x: String) = 1; private fun safeVarAfter53(x: String) = 1' \
  'private fun safeWrapExp53(x: String) = 1; private fun safeWrapImp53(x: String) = 1; private fun safeWrapRet53(x: String) = 1; private fun safeWrapInImp53(x: String) = 1; private fun safeWrapInRet53(x: String) = 1' \
  'class SubComp53C : ParentComp53C() {' \
  '  fun C53C.read(x: Number): String = ""' \
  '  fun callMem(c: C53C) { pass53(::safeMemBeforeComp53, c.read(1)) }' \
  '}' \
  'private fun idPkg53C(f: F0Pkg53C): F0Pkg53C = f' \
  'fun callPkgSugar53C(f: F0Pkg53C) { pass53(::safePkgBeforeStar53, f(1)) }' \
  'fun callPkgRet53C(f: F0Pkg53C) { pass53(::safePkgRet53, idPkg53C(f)(1)) }' \
  'fun callAfterBlock53C(f: F0Pkg53C) {' \
  '  val g: F0Pkg53C = f' \
  '  if (true) {' \
  '    operator fun F0Pkg53C.invoke(x: Int): Int = 7' \
  '  }' \
  '  pass53(::safeVarAfter53, g(1))' \
  '}' \
  'private typealias LocalFn53C = () -> String' \
  'private operator fun LocalFn53C.invoke(x: Int): Int = 7' \
  'private fun idWrap53C(f: () -> String): () -> String = f' \
  'private fun wrapExp53C(f: () -> String) = f.invoke(1)' \
  'private fun wrapImp53C(f: () -> String) = f(1)' \
  'private fun wrapRet53C(f: () -> String) = idWrap53C(f)(1)' \
  'private inline fun wrapInImp53C(noinline f: () -> String) = f(1)' \
  'private inline fun wrapInRet53C(noinline f: () -> String) = idWrap53C(f)(1)' \
  'fun useWrapCtrls53C(f: () -> String) {' \
  '  pass53(::safeWrapExp53, wrapExp53C(f))' \
  '  pass53(::safeWrapImp53, wrapImp53C(f))' \
  '  pass53(::safeWrapRet53, wrapRet53C(f))' \
  '  pass53(::safeWrapInImp53, wrapInImp53C(f))' \
  '  pass53(::safeWrapInRet53, wrapInRet53C(f))' \
  '}'
guard "$RB53AC" --strict; W53AC=$RC
commit "$RB53AC" "fixture b3b53-controls"
guard "$RB53AC" --strict --git-ref HEAD; R53AC=$RC
check "B3-B53 对照全部放行（成员压过父伴生/同包压过星号/局部变量退块外/跨文件接收者别名收敛+声明隐式层级，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W53AC" "$R53AC"

check "变异 273a1 改动了守卫（_active_ext_fun_tiers 撤销宿主类对自身伴生扩展回退）" \
  mutate "$TMP/mut273a1" \
  '/def _active_ext_fun_tiers/,/def _lookup_callee_sigs_at/s/if comp_host_b == eb and comp_b != eb:/if comp_host_b == eb and comp_b in all_braces:/'
BIN="$TMP/mut273a1/architecture_guard.sh" guard "$RB53A" --strict; BIN=
grep -vF ":11 " "$TMP/b53a_expected" > "$TMP/mut273a1_expected"
check "变异 273a1 被发现：同文件伴生扩展回退第 11 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut273a1_expected" "$TMP/out"

check "变异 273a2 改动了守卫（_active_ext_fun_tiers 将跨文件父类伴生扩展混入实例成员层）" \
  mutate "$TMP/mut273a2" \
  '/def _active_ext_fun_tiers/,/def _lookup_callee_sigs_at/s/esig, anc_comp_tier, qual_t_key, cf_local,/esig, cls_tier, qual_t_key, cf_local,/'
BIN="$TMP/mut273a2/architecture_guard.sh" guard "$RB53AC" --strict; BIN=
printf 'R7 %s:9 → %s.safeMemBeforeComp53\n' "$B53ACUSE" "$DBGP" > "$TMP/mut273a2_ctrl_expected"
check "变异 273a2 对照被发现：父类伴生扩展与实例成员混层导致第 9 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut273a2_ctrl_expected" "$TMP/out"

check "变异 273b1 改动了守卫（_filter_ext_override_winners 撤销成员扩展重写最小声明类筛选）" \
  mutate "$TMP/mut273b1" \
  '/def _filter_ext_override_winners/,/def _match_append_ext_sig/s/min_c = _minimal_declaring_classes(c_names, type_supers=type_supers, type_param_names=type_param_names)/min_c = c_names/'
BIN="$TMP/mut273b1/architecture_guard.sh" guard "$RB53A" --strict; BIN=
grep -vF ":16 " "$TMP/b53a_expected" > "$TMP/mut273b1_expected"
check "变异 273b1 被发现：成员扩展协变覆盖第 16 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut273b1_expected" "$TMP/out"

check "变异 273c1 改动了守卫（_lookup_call_sigs 撤销调用点新增局部扩展 invoke 查找）" \
  mutate "$TMP/mut273c1" \
  '/^    def _lookup_call_sigs/,/^    def /s/late_exts = _active_ext_invoke_sigs(local_vt, local_only=True)\[0\] if local_vt is not None else ()/late_exts = ()/'
BIN="$TMP/mut273c1/architecture_guard.sh" guard "$RB53A" --strict; BIN=
grep -vE ":(21|27) " "$TMP/b53a_expected" > "$TMP/mut273c1_expected"
check "变异 273c1 被发现：形参与局部变量在声明后才可见的局部扩展第 21/27 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut273c1_expected" "$TMP/out"

check "变异 273c2 改动了守卫（_resolve_call_expr_ret_key 撤销函数值隐式调用扩展分层收敛）" \
  mutate "$TMP/mut273c2" \
  '/def _resolve_call_expr_ret_key/,/def _parse_parens_call_args/s/if matched and any(s\.get("_ext_tier") is not None for s in matched):/if False:/'
BIN="$TMP/mut273c2/architecture_guard.sh" guard "$RB53AC" --strict; BIN=
printf 'R7 %s:12 → %s.safePkgBeforeStar53\nR7 %s:13 → %s.safePkgRet53\nR7 %s:19 → %s.safeVarAfter53\nR7 %s:31 → %s.safeWrapImp53\nR7 %s:32 → %s.safeWrapRet53\nR7 %s:33 → %s.safeWrapInImp53\nR7 %s:34 → %s.safeWrapInRet53\n' \
  "$B53ACUSE" "$DBGP" "$B53ACUSE" "$DBGP" "$B53ACUSE" "$DBGP" "$B53ACUSE" "$DBGP" "$B53ACUSE" "$DBGP" "$B53ACUSE" "$DBGP" "$B53ACUSE" "$DBGP" > "$TMP/mut273c2_ctrl_expected"
check "变异 273c2 对照被发现：调用点与声明包装隐式扩展未分层导致第 12/13/19/31-34 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut273c2_ctrl_expected" "$TMP/out"

RB53D=$(new_repo b3b53-d)
register "$RB53D"
kt "$RB53D" "$DBG" "$DBGP" 'fun safeWrapD53(x: Int) = x'
kt "$RB53D" "$APP_MAIN/java/com/saschl/cameragps/debug/AliasD53.kt" "$DBGP" 'typealias F0D53 = () -> String'
kt "$RB53D" "$APP_MAIN/java/com/saschl/cameragps/wrapd53/ExtD53.kt" "com.saschl.cameragps.wrapd53" \
  "import $DBGP.F0D53" \
  'operator fun F0D53.invoke(x: Number): String = ""'
B53DUSE=$APP_MAIN/debug/UseD53.kt
kt "$RB53D" "$B53DUSE" "$DBGP" \
  'import com.saschl.cameragps.wrapd53.invoke' \
  'private fun passD53(f: (Int) -> Int, x: Int): Int = f(x)' \
  'private fun passD53(f: (String) -> Int, x: String): Int = f(x)' \
  'private fun safeWrapD53(x: String): Int = 1' \
  'private typealias LocalF0D53 = () -> String' \
  'private operator fun LocalF0D53.invoke(x: Int): Int = 7' \
  'private fun wrapD53(f: () -> String) = f.invoke(1)' \
  'fun useD53(f: () -> String) { passD53(::safeWrapD53, wrapD53(f)) }'
guard "$RB53D" --strict; W53D=$RC
commit "$RB53D" "fixture b3b53-d"
guard "$RB53D" --strict --git-ref HEAD; R53D=$RC
check "B3-B53 跨文件扩展接收者别名二次收敛独立对照放行（0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W53D" "$R53D"

check "变异 273d1 改动了守卫（_prod_ret_snapshot 撤销扩展函数接收者类型收敛快照）" \
  mutate "$TMP/mut273d1" \
  '/def _prod_ret_snapshot/,/slot_prev = {}/s/for en, el in sorted(ed\.items()))) for bi, ed in sorted(src_r\.declarations\.ext_fun_specs\.items())),/for en, el in sorted(ed.items()))) for bi, ed in ()),/'
BIN="$TMP/mut273d1/architecture_guard.sh" guard "$RB53D" --strict; BIN=
printf 'R7 %s:9 → %s.safeWrapD53\n' "$B53DUSE" "$DBGP" > "$TMP/mut273d1_ctrl_expected"
check "变异 273d1 对照被发现：跨文件扩展接收者别名解析未触发二次收敛导致第 9 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut273d1_ctrl_expected" "$TMP/out"

RB54A=$(new_repo b3b54-a)
register "$RB54A"
kt "$RB54A" "$DBG" "$DBGP" \
  'fun farExp54(x: Int) = x' 'fun farSu54(x: Int) = x' 'fun farWEx54(x: Int) = x' 'fun farWSu54(x: Int) = x' \
  'fun privWEx54(x: Int) = x' 'fun privWSu54(x: Int) = x' \
  'fun ovFnEx54(x: Int) = x' 'fun ovFnSu54(x: Int) = x' 'fun ovFnLoc54(x: Int) = x' 'fun ovFnWr54(x: Int) = x'
kt "$RB54A" "$APP_MAIN/java/com/saschl/cameragps/debug/Parents54.kt" "$DBGP" \
  'typealias F0_54 = () -> String' \
  'open class Far54 { companion object { operator fun A54.invoke(x: Int): Int = 7 } }' \
  'open class OvOpBase54 { open operator fun F0_54.invoke(x: Int, y: Int = 1): Any = x + y }'
B54AUSE=$APP_MAIN/debug/UseB354.kt
kt "$RB54A" "$B54AUSE" "$DBGP" \
  'private fun pass54(f: (Int) -> Int, x: Int) = f(x); private fun pass54(f: (String) -> Int, x: String) = f(x)' \
  'private fun farExp54(x: String) = 1; private fun farSu54(x: String) = 1; private fun farWEx54(x: String) = 1; private fun farWSu54(x: String) = 1' \
  'private fun privWEx54(x: String) = 1; private fun privWSu54(x: String) = 1' \
  'private fun ovFnEx54(x: String) = 1; private fun ovFnSu54(x: String) = 1; private fun ovFnLoc54(x: String) = 1; private fun ovFnWr54(x: String) = 1' \
  'class A54' \
  'class Inherits54 : Far54() {' \
  '  private fun wEx(a: A54) = a.invoke(1)' \
  '  private fun wSu(a: A54) = a(1)' \
  '  fun use(a: A54) {' \
  '    pass54(::farExp54, a.invoke(1))' \
  '    pass54(::farSu54, a(1))' \
  '    pass54(::farWEx54, wEx(a))' \
  '    pass54(::farWSu54, wSu(a))' \
  '  }' \
  '}' \
  'typealias F0_54L = F0_54' \
  'class HostPriv54 {' \
  '  private companion object { operator fun F0_54.invoke(n: Int): Int = n }' \
  '  private fun wrEx(f: F0_54) = f.invoke(1)' \
  '  private fun wrSu(f: F0_54) = f(1)' \
  '  fun use(f: F0_54) {' \
  '    pass54(::privWEx54, wrEx(f))' \
  '    pass54(::privWSu54, wrSu(f))' \
  '  }' \
  '}' \
  'class OvOpSub54 : OvOpBase54() {' \
  '  override fun F0_54.invoke(x: Int, y: Int): Int = x + y' \
  '  private fun wr(f: F0_54) = f(1)' \
  '  fun use(f: F0_54) {' \
  '    val g: F0_54 = f' \
  '    pass54(::ovFnEx54, f.invoke(1))' \
  '    pass54(::ovFnSu54, f(1))' \
  '    pass54(::ovFnLoc54, g(1))' \
  '    pass54(::ovFnWr54, wr(f))' \
  '  }' \
  '}'
guard "$RB54A" --strict; W54A=$RC; cp "$TMP/out" "$TMP/w54a_out"
commit "$RB54A" "fixture b3b54-a"
{ echo "R7 $B54AUSE:11 → $DBGP.farExp54"
  echo "R7 $B54AUSE:12 → $DBGP.farSu54"
  echo "R7 $B54AUSE:13 → $DBGP.farWEx54"
  echo "R7 $B54AUSE:14 → $DBGP.farWSu54"
  echo "R7 $B54AUSE:23 → $DBGP.privWEx54"
  echo "R7 $B54AUSE:24 → $DBGP.privWSu54"
  echo "R7 $B54AUSE:32 → $DBGP.ovFnEx54"
  echo "R7 $B54AUSE:33 → $DBGP.ovFnSu54"
  echo "R7 $B54AUSE:34 → $DBGP.ovFnLoc54"
  echo "R7 $B54AUSE:35 → $DBGP.ovFnWr54"
} > "$TMP/b54a_expected"
guard "$RB54A" --strict --git-ref HEAD; R54A=$RC
check "B3-B54 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W54A" "$R54A" "$TMP/b54a_expected" "$TMP/w54a_out" "$TMP/out"

RB54AC=$(new_repo b3b54-controls)
register "$RB54AC"
kt "$RB54AC" "$DBG" "$DBGP" \
  'fun safeNearEx54(x: Int) = x' 'fun safeNearSu54(x: Int) = x' 'fun safeNearWEx54(x: Int) = x' 'fun safeNearWSu54(x: Int) = x' \
  'fun safePrivChildEx54(x: Int) = x' 'fun safePrivChildSu54(x: Int) = x' \
  'fun safeStaticCutEx54(x: Int) = x' 'fun safeStaticCutSu54(x: Int) = x' \
  'fun safeNonOp54(x: Int) = x'
kt "$RB54AC" "$APP_MAIN/java/com/saschl/cameragps/debug/Parents54C.kt" "$DBGP" \
  'class A54C' \
  'typealias F0_54C = () -> String' \
  'open class Far54C { companion object { operator fun A54C.invoke(x: Int): Int = 7 } }' \
  'open class Near54C : Far54C() { companion object { operator fun A54C.invoke(x: Number): String = "" } }'
kt "$RB54AC" "$APP_MAIN/java/com/saschl/cameragps/star54c/Star54C.kt" "com.saschl.cameragps.star54c" \
  "import $DBGP.F0_54C" \
  'operator fun F0_54C.invoke(n: Number): String = ""'
B54ACUSE=$APP_MAIN/debug/ControlsB354.kt
kt "$RB54AC" "$B54ACUSE" "$DBGP" \
  'import com.saschl.cameragps.star54c.*' \
  'private fun pass54(f: (Int) -> Int, x: Int) = f(x); private fun pass54(f: (String) -> Int, x: String) = f(x)' \
  'private fun safeNearEx54(x: String) = 1; private fun safeNearSu54(x: String) = 1; private fun safeNearWEx54(x: String) = 1; private fun safeNearWSu54(x: String) = 1' \
  'private fun safePrivChildEx54(x: String) = 1; private fun safePrivChildSu54(x: String) = 1' \
  'private fun safeStaticCutEx54(x: String) = 1; private fun safeStaticCutSu54(x: String) = 1' \
  'private fun safeNonOp54(x: String) = 1' \
  'class NearSub54C : Near54C() {' \
  '  private fun wEx(a: A54C) = a.invoke(1)' \
  '  private fun wSu(a: A54C) = a(1)' \
  '  fun use(a: A54C) {' \
  '    pass54(::safeNearEx54, a.invoke(1))' \
  '    pass54(::safeNearSu54, a(1))' \
  '    pass54(::safeNearWEx54, wEx(a))' \
  '    pass54(::safeNearWSu54, wSu(a))' \
  '  }' \
  '}' \
  'open class ParentPriv54C {' \
  '  private companion object { operator fun F0_54C.invoke(n: Int): Int = n }' \
  '}' \
  'class ChildPriv54C : ParentPriv54C() {' \
  '  fun use(f: F0_54C) {' \
  '    pass54(::safePrivChildEx54, f.invoke(1))' \
  '    pass54(::safePrivChildSu54, f(1))' \
  '  }' \
  '}' \
  'class Outer54C {' \
  '  operator fun F0_54C.invoke(n: Int): Int = n' \
  '  companion object { operator fun F0_54C.invoke(n: Number): String = "" }' \
  '  class Static {' \
  '    private fun wEx(f: F0_54C) = f.invoke(1)' \
  '    private fun wSu(f: F0_54C) = f(1)' \
  '    fun use(f: F0_54C) {' \
  '      pass54(::safeStaticCutEx54, wEx(f))' \
  '      pass54(::safeStaticCutSu54, wSu(f))' \
  '    }' \
  '  }' \
  '}' \
  'open class OvNonOpBase54C { open fun F0_54C.invoke(x: Int, y: Int = 1): Any = x }' \
  'class OvNonOpSub54C : OvNonOpBase54C() {' \
  '  override fun F0_54C.invoke(x: Int, y: Int): Int = x' \
  '  private fun wr(f: F0_54C) = f(1)' \
  '  fun use(f: F0_54C) { pass54(::safeNonOp54, wr(f)) }' \
  '}'
guard "$RB54AC" --strict; W54AC=$RC
commit "$RB54AC" "fixture b3b54-controls"
guard "$RB54AC" --strict --git-ref HEAD; R54AC=$RC
check "B3-B54 对照全部放行（近祖先伴生/同文件子类不越权看私有伴生/静态嵌套截断外部实例/非operator覆盖不获得operator，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W54AC" "$R54AC"

check "变异 274a1 改动了守卫（_active_ext_invoke_sigs 撤销跨文件伴生扩展接收者限定键匹配）" \
  mutate "$TMP/mut274a1" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/_append_matched_ext(esig, anc_c, cand_canons\[anc_c\], comp_cands, ext_tier=c_tier, match_k=qual_t_key)/_append_matched_ext(esig, anc_c, cand_canons[anc_c], comp_cands, ext_tier=c_tier)/'
BIN="$TMP/mut274a1/architecture_guard.sh" guard "$RB54A" --strict; BIN=
grep -vF ":12 " "$TMP/b54a_expected" > "$TMP/mut274a1_expected"
check "变异 274a1 被发现：跨文件父伴生隐式调用第 12 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274a1_expected" "$TMP/out"

check "变异 274a2 改动了守卫（_build_project_types 撤销声明重算前置 companion_canons）" \
  mutate "$TMP/mut274a2" \
  '/^def _build_project_types/,/def _iter_prod_ret_slots/s/"companion_canons": companion_canons,/"companion_canons": {},/'
BIN="$TMP/mut274a2/architecture_guard.sh" guard "$RB54A" --strict; BIN=
grep -vE ":(13|14) " "$TMP/b54a_expected" > "$TMP/mut274a2_expected"
check "变异 274a2 被发现：声明包装调用跨文件父伴生第 13/14 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274a2_expected" "$TMP/out"

check "变异 274b1 改动了守卫（_declared_ancestor_distances 压平祖先继承深度）" \
  mutate "$TMP/mut274b1" \
  '/def _declared_ancestor_distances/,/def _filter_ext_override_winners/s/dists\[sup_c\] = nd/dists[sup_c] = 1/'
BIN="$TMP/mut274b1/architecture_guard.sh" guard "$RB54AC" --strict; BIN=
printf 'R7 %s:12 → %s.safeNearEx54\nR7 %s:13 → %s.safeNearSu54\nR7 %s:14 → %s.safeNearWEx54\nR7 %s:15 → %s.safeNearWSu54\n' \
  "$B54ACUSE" "$DBGP" "$B54ACUSE" "$DBGP" "$B54ACUSE" "$DBGP" "$B54ACUSE" "$DBGP" > "$TMP/mut274b1_ctrl_expected"
check "变异 274b1 对照被发现：远祖伴生抢占近祖伴生导致第 12-15 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274b1_ctrl_expected" "$TMP/out"

check "变异 274c1 改动了守卫（_active_ext_invoke_sigs 撤销同文件私有伴生归属检查）" \
  mutate "$TMP/mut274c1" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/s/comp_host_b in all_braces or comp_host_b not in source\.declarations\.host_private_companions/True/'
BIN="$TMP/mut274c1/architecture_guard.sh" guard "$RB54AC" --strict; BIN=
printf 'R7 %s:24 → %s.safePrivChildSu54\n' "$B54ACUSE" "$DBGP" > "$TMP/mut274c1_ctrl_expected"
check "变异 274c1 对照被发现：子类越权调用同文件父类私有伴生第 24 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274c1_ctrl_expected" "$TMP/out"

check "变异 274c2 改动了守卫（_br_active_ext_tiers 撤销宿主私有伴生声明查找）" \
  mutate "$TMP/mut274c2" \
  '/def _br_active_ext_tiers/,/def _val_sigs_for/s/if _chb == hb_idx and _cb != hb_idx:/if False:/'
BIN="$TMP/mut274c2/architecture_guard.sh" guard "$RB54A" --strict; BIN=
grep -vE ":(23|24) " "$TMP/b54a_expected" > "$TMP/mut274c2_expected"
check "变异 274c2 被发现：宿主包装调用自身私有伴生第 23/24 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274c2_expected" "$TMP/out"

check "变异 274d1 改动了守卫（_br_active_ext_tiers 撤销静态嵌套对外部实例扩展截断）" \
  mutate "$TMP/mut274d1" \
  '/def _br_active_ext_tiers/,/own_comp_tier = \[\]/s/if not (br_rec_cut and not is_obj_host):/if True:/'
BIN="$TMP/mut274d1/architecture_guard.sh" guard "$RB54AC" --strict; BIN=
printf 'R7 %s:34 → %s.safeStaticCutEx54\nR7 %s:35 → %s.safeStaticCutSu54\n' "$B54ACUSE" "$DBGP" "$B54ACUSE" "$DBGP" > "$TMP/mut274d1_ctrl_expected"
check "变异 274d1 对照被发现：静态嵌套包装误用外部实例扩展导致第 34/35 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274d1_ctrl_expected" "$TMP/out"

check "变异 274e1 改动了守卫（DeclarationScanner 撤销成员扩展覆盖的 ext_invoke_sigs 收录）" \
  mutate "$TMP/mut274e1" \
  '/if extension and declared is not None:/,/if not extension and declared is not None:/s/if declared == "invoke" and ("operator" in mod_set or (ext_owner != -1 and "override" in mod_set)):/if declared == "invoke" and "operator" in mod_set:/'
BIN="$TMP/mut274e1/architecture_guard.sh" guard "$RB54A" --strict; BIN=
grep -vE ":(33|34) " "$TMP/b54a_expected" > "$TMP/mut274e1_expected"
check "变异 274e1 被发现：省略 operator 的成员扩展覆盖正文隐式调用第 33/34 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274e1_expected" "$TMP/out"

check "变异 274e2 改动了守卫（_br_active_ext_tiers 分组前即丢弃非显式 operator 扩展覆盖）" \
  mutate "$TMP/mut274e2" \
  '/def _br_active_ext_tiers/,/elif project_types:/s/if operator_only and not (es\.get("_is_operator") or es\.get("_is_override")):/if operator_only and not es.get("_is_operator"):/'
BIN="$TMP/mut274e2/architecture_guard.sh" guard "$RB54A" --strict; BIN=
grep -vF ":35 " "$TMP/b54a_expected" > "$TMP/mut274e2_expected"
check "变异 274e2 被发现：声明包装省略 operator 的成员扩展覆盖第 35 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut274e2_expected" "$TMP/out"

# B3-B55（F-A07 第 52 轮）：跨文件伴生实参限定键、祖先伴生排除接口、静态边界保留外类祖先伴生与外层具名对象、同派发层覆盖合并、伴生自身继承链
RB55A=$(new_repo b3b55-a)
register "$RB55A"
kt "$RB55A" "$DBG" "$DBGP" \
  'fun argEx55(x: Int) = x' 'fun argSu55(x: Int) = x' 'fun argWEx55(x: Int) = x' 'fun argWSu55(x: Int) = x' \
  'fun ancEx55(x: Int) = x' 'fun ancSu55(x: Int) = x' 'fun ancWEx55(x: Int) = x' 'fun ancWSu55(x: Int) = x' \
  'fun objEx55(x: Int) = x' 'fun objSu55(x: Int) = x' 'fun objWEx55(x: Int) = x' 'fun objWSu55(x: Int) = x' \
  'fun ciIn55(x: Int) = x' 'fun ciStEx55(x: Int) = x' 'fun ciStSu55(x: Int) = x' 'fun ciStWEx55(x: Int) = x' 'fun ciStWSu55(x: Int) = x' \
  'fun ciHostEx55(x: Int) = x' 'fun ciHostSu55(x: Int) = x' 'fun ciHostWEx55(x: Int) = x' 'fun ciHostWSu55(x: Int) = x'
kt "$RB55A" "$APP_MAIN/java/com/saschl/cameragps/debug/Parents55.kt" "$DBGP" \
  'open class ParentArg55 { companion object { operator fun ArgRec55.invoke(n: ArgVal55): Int = 1 } }' \
  'open class FarAnc55 { companion object { operator fun A55.invoke(n: Int): Int = n } }' \
  'open class Provider55 { operator fun A55.invoke(n: Int): Int = n }'
B55AUSE=$APP_MAIN/debug/UseB355.kt
kt "$RB55A" "$B55AUSE" "$DBGP" \
  'private fun pass55(f: (Int) -> Int, x: Int) = f(x); private fun pass55(f: (String) -> Int, x: String) = f(x)' \
  'private fun argEx55(x: String) = 1; private fun argSu55(x: String) = 1; private fun argWEx55(x: String) = 1; private fun argWSu55(x: String) = 1' \
  'private fun ancEx55(x: String) = 1; private fun ancSu55(x: String) = 1; private fun ancWEx55(x: String) = 1; private fun ancWSu55(x: String) = 1' \
  'private fun objEx55(x: String) = 1; private fun objSu55(x: String) = 1; private fun objWEx55(x: String) = 1; private fun objWSu55(x: String) = 1' \
  'private fun ciIn55(x: String) = 1; private fun ciStEx55(x: String) = 1; private fun ciStSu55(x: String) = 1; private fun ciStWEx55(x: String) = 1; private fun ciStWSu55(x: String) = 1' \
  'private fun ciHostEx55(x: String) = 1; private fun ciHostSu55(x: String) = 1; private fun ciHostWEx55(x: String) = 1; private fun ciHostWSu55(x: String) = 1' \
  'class A55; class ArgRec55; class ArgVal55; typealias Fn0_55 = () -> String' \
  'operator fun ArgRec55.invoke(n: Any): String = ""; operator fun A55.invoke(n: Number): String = ""' \
  'class ChildArg55 : ParentArg55() {' \
  '  private fun wEx(a: ArgRec55, n: ArgVal55) = a.invoke(n)' \
  '  private fun wSu(a: ArgRec55, n: ArgVal55) = a(n)' \
  '  fun use(a: ArgRec55, n: ArgVal55) {' \
  '    pass55(::argEx55, a.invoke(n))' \
  '    pass55(::argSu55, a(n))' \
  '    pass55(::argWEx55, wEx(a, n))' \
  '    pass55(::argWSu55, wSu(a, n))' \
  '  }' \
  '}' \
  'class HostAnc55 : FarAnc55() {' \
  '  class Static {' \
  '    private fun wEx(a: A55) = a.invoke(1)' \
  '    private fun wSu(a: A55) = a(1)' \
  '    fun use(a: A55) {' \
  '      pass55(::ancEx55, a.invoke(1))' \
  '      pass55(::ancSu55, a(1))' \
  '      pass55(::ancWEx55, wEx(a))' \
  '      pass55(::ancWSu55, wSu(a))' \
  '    }' \
  '  }' \
  '}' \
  'object OuterObj55 {' \
  '  operator fun Fn0_55.invoke(n: Int): Int = n' \
  '  class Static {' \
  '    private fun wEx(a: Fn0_55) = a.invoke(1)' \
  '    private fun wSu(a: Fn0_55) = a(1)' \
  '    fun use(a: Fn0_55) {' \
  '      pass55(::objEx55, a.invoke(1))' \
  '      pass55(::objSu55, a(1))' \
  '      pass55(::objWEx55, wEx(a))' \
  '      pass55(::objWSu55, wSu(a))' \
  '    }' \
  '  }' \
  '}' \
  'class HostCompInh55 {' \
  '  companion object : Provider55() { fun inside(a: A55) = pass55(::ciIn55, a(1)) }' \
  '  class Static {' \
  '    private fun wEx(a: A55) = a.invoke(1)' \
  '    private fun wSu(a: A55) = a(1)' \
  '    fun use(a: A55) {' \
  '      pass55(::ciStEx55, a.invoke(1))' \
  '      pass55(::ciStSu55, a(1))' \
  '      pass55(::ciStWEx55, wEx(a))' \
  '      pass55(::ciStWSu55, wSu(a))' \
  '    }' \
  '  }' \
  '  private fun wEx(a: A55) = a.invoke(1)' \
  '  private fun wSu(a: A55) = a(1)' \
  '  fun use(a: A55) {' \
  '    pass55(::ciHostEx55, a.invoke(1))' \
  '    pass55(::ciHostSu55, a(1))' \
  '    pass55(::ciHostWEx55, wEx(a))' \
  '    pass55(::ciHostWSu55, wSu(a))' \
  '  }' \
  '}'
guard "$RB55A" --strict; W55A=$RC; cp "$TMP/out" "$TMP/w55a_out"
commit "$RB55A" "fixture b3b55-a"
{ echo "R7 $B55AUSE:14 → $DBGP.argEx55"
  echo "R7 $B55AUSE:15 → $DBGP.argSu55"
  echo "R7 $B55AUSE:16 → $DBGP.argWEx55"
  echo "R7 $B55AUSE:17 → $DBGP.argWSu55"
  echo "R7 $B55AUSE:25 → $DBGP.ancEx55"
  echo "R7 $B55AUSE:26 → $DBGP.ancSu55"
  echo "R7 $B55AUSE:27 → $DBGP.ancWEx55"
  echo "R7 $B55AUSE:28 → $DBGP.ancWSu55"
  echo "R7 $B55AUSE:38 → $DBGP.objEx55"
  echo "R7 $B55AUSE:39 → $DBGP.objSu55"
  echo "R7 $B55AUSE:40 → $DBGP.objWEx55"
  echo "R7 $B55AUSE:41 → $DBGP.objWSu55"
  echo "R7 $B55AUSE:46 → $DBGP.ciIn55"
  echo "R7 $B55AUSE:51 → $DBGP.ciStEx55"
  echo "R7 $B55AUSE:52 → $DBGP.ciStSu55"
  echo "R7 $B55AUSE:53 → $DBGP.ciStWEx55"
  echo "R7 $B55AUSE:54 → $DBGP.ciStWSu55"
  echo "R7 $B55AUSE:60 → $DBGP.ciHostEx55"
  echo "R7 $B55AUSE:61 → $DBGP.ciHostSu55"
  echo "R7 $B55AUSE:62 → $DBGP.ciHostWEx55"
  echo "R7 $B55AUSE:63 → $DBGP.ciHostWSu55"
} > "$TMP/b55a_expected"
guard "$RB55A" --strict --git-ref HEAD; R55A=$RC
check "B3-B55 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W55A" "$R55A" "$TMP/b55a_expected" "$TMP/w55a_out" "$TMP/out"

RB55AC=$(new_repo b3b55-controls)
register "$RB55AC"
kt "$RB55AC" "$DBG" "$DBGP" \
  'fun safeOtherEx55(x: Int) = x' 'fun safeOtherSu55(x: Int) = x' 'fun safeOtherWEx55(x: Int) = x' 'fun safeOtherWSu55(x: Int) = x' \
  'fun safeJoinEx55(x: Int) = x' 'fun safeJoinSu55(x: Int) = x' 'fun safeJoinWEx55(x: Int) = x' 'fun safeJoinWSu55(x: Int) = x' \
  'fun safeSubEx55(x: Int) = x' 'fun safeSubSu55(x: Int) = x' 'fun safeSubWEx55(x: Int) = x' 'fun safeSubWSu55(x: Int) = x' \
  'fun safeMixEx55(x: Int) = x' 'fun safeMixSu55(x: Int) = x' 'fun safeMixWEx55(x: Int) = x' 'fun safeMixWSu55(x: Int) = x' \
  'fun safeUnrelOpSu55(x: Int) = x' 'fun safeUnrelOpLoc55(x: Int) = x' 'fun safeUnrelOpWr55(x: Int) = x' \
  'fun safeUnrelDefSu55(x: Int) = x' 'fun safeUnrelDefWr55(x: Int) = x'
kt "$RB55AC" "$APP_MAIN/java/com/saschl/cameragps/other55/OtherArg55.kt" "com.saschl.cameragps.other55" \
  'class ArgVal55'
kt "$RB55AC" "$APP_MAIN/java/com/saschl/cameragps/debug/Parents55C.kt" "$DBGP" \
  'import com.saschl.cameragps.other55.ArgVal55 as OtherArg55' \
  'open class ParentArg55C { companion object { operator fun ArgRec55C.invoke(n: ArgVal55): Int = 1; operator fun ArgRec55C.invoke(n: OtherArg55): String = "" } }' \
  'interface RootIf55 { companion object { operator fun A55C.invoke(n: Int): Int = n } }' \
  'interface LeftIf55 : RootIf55' \
  'interface RightIf55 : RootIf55 { companion object { operator fun A55C.invoke(n: Int): Int = n } }' \
  'open class FarCls55C { companion object { operator fun A55C.invoke(n: Int): Int = n } }' \
  'open class NearCls55C : FarCls55C() { companion object { operator fun A55C.invoke(n: Number): String = "" } }' \
  'open class NonOpParent55C { open fun Fn0_55C.invoke(n: Int, y: Int = 1): Any = n + y }'
B55ACUSE=$APP_MAIN/debug/ControlsB355.kt
kt "$RB55AC" "$B55ACUSE" "$DBGP" \
  'import com.saschl.cameragps.other55.ArgVal55 as OtherArg55' \
  'private fun pass55(f: (Int) -> Int, x: Int) = f(x); private fun pass55(f: (String) -> Int, x: String) = f(x)' \
  'private fun safeOtherEx55(x: String) = 1; private fun safeOtherSu55(x: String) = 1; private fun safeOtherWEx55(x: String) = 1; private fun safeOtherWSu55(x: String) = 1' \
  'private fun safeJoinEx55(x: String) = 1; private fun safeJoinSu55(x: String) = 1; private fun safeJoinWEx55(x: String) = 1; private fun safeJoinWSu55(x: String) = 1' \
  'private fun safeSubEx55(x: String) = 1; private fun safeSubSu55(x: String) = 1; private fun safeSubWEx55(x: String) = 1; private fun safeSubWSu55(x: String) = 1' \
  'private fun safeMixEx55(x: String) = 1; private fun safeMixSu55(x: String) = 1; private fun safeMixWEx55(x: String) = 1; private fun safeMixWSu55(x: String) = 1' \
  'private fun safeUnrelOpSu55(x: String) = 1; private fun safeUnrelOpLoc55(x: String) = 1; private fun safeUnrelOpWr55(x: String) = 1' \
  'private fun safeUnrelDefSu55(x: String) = 1; private fun safeUnrelDefWr55(x: String) = 1' \
  'class A55C; class ArgRec55C; class ArgVal55; typealias Fn0_55C = () -> String' \
  'operator fun A55C.invoke(n: Number): String = ""' \
  'operator fun Fn0_55C.invoke(n: Number): String = ""' \
  'class ChildOtherArg55C : ParentArg55C() {' \
  '  private fun wEx(a: ArgRec55C, n: OtherArg55) = a.invoke(n)' \
  '  private fun wSu(a: ArgRec55C, n: OtherArg55) = a(n)' \
  '  fun use(a: ArgRec55C, n: OtherArg55) {' \
  '    pass55(::safeOtherEx55, a.invoke(n))' \
  '    pass55(::safeOtherSu55, a(n))' \
  '    pass55(::safeOtherWEx55, wEx(a, n))' \
  '    pass55(::safeOtherWSu55, wSu(a, n))' \
  '  }' \
  '}' \
  'class JoinIf55C : LeftIf55, RightIf55 {' \
  '  private fun wEx(a: A55C) = a.invoke(1)' \
  '  private fun wSu(a: A55C) = a(1)' \
  '  fun use(a: A55C) {' \
  '    pass55(::safeJoinEx55, a.invoke(1))' \
  '    pass55(::safeJoinSu55, a(1))' \
  '    pass55(::safeJoinWEx55, wEx(a))' \
  '    pass55(::safeJoinWSu55, wSu(a))' \
  '  }' \
  '}' \
  'interface SubIf55C : RootIf55 {' \
  '  private fun wEx(a: A55C) = a.invoke(1)' \
  '  private fun wSu(a: A55C) = a(1)' \
  '  fun use(a: A55C) {' \
  '    pass55(::safeSubEx55, a.invoke(1))' \
  '    pass55(::safeSubSu55, a(1))' \
  '    pass55(::safeSubWEx55, wEx(a))' \
  '    pass55(::safeSubWSu55, wSu(a))' \
  '  }' \
  '}' \
  'class JoinMix55C : NearCls55C(), LeftIf55, RightIf55 {' \
  '  private fun wEx(a: A55C) = a.invoke(1)' \
  '  private fun wSu(a: A55C) = a(1)' \
  '  fun use(a: A55C) {' \
  '    pass55(::safeMixEx55, a.invoke(1))' \
  '    pass55(::safeMixSu55, a(1))' \
  '    pass55(::safeMixWEx55, wEx(a))' \
  '    pass55(::safeMixWSu55, wSu(a))' \
  '  }' \
  '}' \
  'class OuterUnrelOp55C {' \
  '  operator fun Fn0_55C.invoke(n: Int, y: Int = 1): String = ""' \
  '  inner class Inner : NonOpParent55C() {' \
  '    override fun Fn0_55C.invoke(n: Int, y: Int): Int = n + y' \
  '    private fun wr(f: Fn0_55C) = f(1)' \
  '    fun use(f: Fn0_55C) {' \
  '      val g: Fn0_55C = f' \
  '      pass55(::safeUnrelOpSu55, f(1))' \
  '      pass55(::safeUnrelOpLoc55, g(1))' \
  '      pass55(::safeUnrelOpWr55, wr(f))' \
  '    }' \
  '  }' \
  '}' \
  'class OuterUnrelDef55C {' \
  '  operator fun Fn0_55C.invoke(n: Int, y: Int = 1): String = ""' \
  '  inner class Inner {' \
  '    operator fun Fn0_55C.invoke(n: Int, y: Int): Int = n + y' \
  '    private fun wr(f: Fn0_55C) = f(1)' \
  '    fun use(f: Fn0_55C) {' \
  '      pass55(::safeUnrelDefSu55, f(1))' \
  '      pass55(::safeUnrelDefWr55, wr(f))' \
  '    }' \
  '  }' \
  '}'
guard "$RB55AC" --strict; W55AC=$RC
commit "$RB55AC" "fixture b3b55-controls"
guard "$RB55AC" --strict --git-ref HEAD; R55AC=$RC
check "B3-B55 对照全部放行（同名异包实参/接口伴生不继承/类+接口取类链/无关外内层不串operator与默认位，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W55AC" "$R55AC"

check "变异 275a1 改动了守卫（_qualify_declared_if_in_project 撤销调用实参跨文件限定键规整）" \
  mutate "$TMP/mut275a1" \
  '/def _qualify_declared_if_in_project/,/def _type_args_compatible/s/if key is None or not pkg_prefix or not local_types or not project_declared:/if True:/'
BIN="$TMP/mut275a1/architecture_guard.sh" guard "$RB55A" --strict; BIN=
grep -vE ":(14|15|16|17) " "$TMP/b55a_expected" > "$TMP/mut275a1_expected"
check "变异 275a1 被发现：跨文件伴生实参限定键规整失效导致第 14-17 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275a1_expected" "$TMP/out"

check "变异 275b1 改动了守卫（_is_interface_canon 撤销祖先伴生遍历的接口排除）" \
  mutate "$TMP/mut275b1" \
  '/def _is_interface_canon/,/def _collect_companion_super_ext_hits/s/if not canon or not type_kinds_map:/if True:/'
BIN="$TMP/mut275b1/architecture_guard.sh" guard "$RB55AC" --strict; BIN=
{ printf 'R7 %s:27 → %s.safeJoinEx55\nR7 %s:28 → %s.safeJoinSu55\nR7 %s:29 → %s.safeJoinWEx55\nR7 %s:30 → %s.safeJoinWSu55\n' "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
  printf 'R7 %s:37 → %s.safeSubEx55\nR7 %s:38 → %s.safeSubSu55\nR7 %s:39 → %s.safeSubWEx55\nR7 %s:40 → %s.safeSubWSu55\n' "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
  printf 'R7 %s:47 → %s.safeMixEx55\nR7 %s:48 → %s.safeMixSu55\nR7 %s:49 → %s.safeMixWEx55\nR7 %s:50 → %s.safeMixWSu55\n' "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
} > "$TMP/mut275b1_ctrl_expected"
check "变异 275b1 对照被发现：继承错纳入接口伴生导致接口/混入对照第 27-30/37-40/47-50 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275b1_ctrl_expected" "$TMP/out"

check "变异 275b2 改动了守卫（_build_project_types 撤销 base_pt 前置 type_kinds）" \
  mutate "$TMP/mut275b2" \
  '/^def _build_project_types/,/def _iter_prod_ret_slots/s/"type_kinds": type_kinds,/"type_kinds": {},/'
BIN="$TMP/mut275b2/architecture_guard.sh" guard "$RB55AC" --strict; BIN=
{ printf 'R7 %s:29 → %s.safeJoinWEx55\nR7 %s:30 → %s.safeJoinWSu55\n' "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
  printf 'R7 %s:39 → %s.safeSubWEx55\nR7 %s:40 → %s.safeSubWSu55\n' "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
  printf 'R7 %s:49 → %s.safeMixWEx55\nR7 %s:50 → %s.safeMixWSu55\n' "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
} > "$TMP/mut275b2_ctrl_expected"
check "变异 275b2 对照被发现：声明重算缺少跨文件接口种类导致包装第 29/30/39/40/49/50 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275b2_ctrl_expected" "$TMP/out"

check "变异 275c1 改动了守卫（_br_active_ext_tiers 静态嵌套误截断外类祖先伴生）" \
  mutate "$TMP/mut275c1" \
  '/def _br_active_ext_tiers/,/def _val_sigs_for/{/own_comp_tier = \[\]/,/if hb_idx is not None and hb_idx in found\.static_boundary_braces:/s/if anc_c == host_c or _is_interface_canon(anc_c, br_pkg, m_tkinds_br):/if anc_c == host_c or (br_rec_cut and not is_obj_host) or _is_interface_canon(anc_c, br_pkg, m_tkinds_br):/;}'
BIN="$TMP/mut275c1/architecture_guard.sh" guard "$RB55A" --strict; BIN=
grep -vE ":(27|28) " "$TMP/b55a_expected" > "$TMP/mut275c1_expected"
check "变异 275c1 被发现：静态嵌套丢失外类祖先伴生导致包装第 27/28 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275c1_expected" "$TMP/out"

check "变异 275d1 改动了守卫（_active_class_ctx 静态边界排除外层具名对象实例）" \
  mutate "$TMP/mut275d1" \
  '/def _active_class_ctx/,/if entry\.get("cuts_outer_receiver"):/s/allow_inst = (not rec_cut) or entry\.get("kind") == "object"/allow_inst = not rec_cut/'
BIN="$TMP/mut275d1/architecture_guard.sh" guard "$RB55A" --strict; BIN=
grep -vF ":39 " "$TMP/b55a_expected" > "$TMP/mut275d1_expected"
check "变异 275d1 被发现：静态嵌套丢失外层具名对象隐式 invoke 第 39 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275d1_expected" "$TMP/out"

check "变异 275e1 改动了守卫（_active_ext_invoke_sigs 将不同派发层实例候选并桶合并覆盖资格）" \
  mutate "$TMP/mut275e1" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/{/if inst_hits:/,/if comp_cands:/s/inst_by_tier\.setdefault(hit_s\.get("_ext_tier"), \[\])/inst_by_tier.setdefault(0, [])/;}'
BIN="$TMP/mut275e1/architecture_guard.sh" guard "$RB55AC" --strict; BIN=
{ printf 'R7 %s:60 → %s.safeUnrelOpSu55\nR7 %s:61 → %s.safeUnrelOpLoc55\nR7 %s:72 → %s.safeUnrelDefSu55\n' \
    "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP" "$B55ACUSE" "$DBGP"
} > "$TMP/mut275e1_ctrl_expected"
check "变异 275e1 对照被发现：无关派发层共享 operator 与默认位导致第 60/61/72 行误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275e1_ctrl_expected" "$TMP/out"

check "变异 275f1 改动了守卫（_collect_companion_super_ext_hits 撤销伴生对象自身继承链扩展查找）" \
  mutate "$TMP/mut275f1" \
  '/def _collect_companion_super_ext_hits/,/def _match_append_ext_sig/s/if not comp_canon:/if True:/'
BIN="$TMP/mut275f1/architecture_guard.sh" guard "$RB55A" --strict; BIN=
grep -vE ":(51|52|53|54|60|61|62|63) " "$TMP/b55a_expected" > "$TMP/mut275f1_expected"
check "变异 275f1 被发现：伴生对象继承扩展在宿主与静态嵌套第 51-54/60-63 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut275f1_expected" "$TMP/out"

# B3-B56（F-A07 第 53 轮）：无类体伴生对象继承、跨文件同包相对嵌套宿主/实参、同祖先按派发接收者与层级保留泛型实例化、命名伴生继承链路
RB56A=$(new_repo b3b56-a)
register "$RB56A"
kt "$RB56A" "$DBG" "$DBGP" \
  'fun bodylessEx56(x: Int) = x' 'fun bodylessSu56(x: Int) = x' 'fun bodylessWEx56(x: Int) = x' 'fun bodylessWSu56(x: Int) = x' \
  'fun nHostEx56(x: Int) = x' 'fun nHostSu56(x: Int) = x' 'fun nHostWEx56(x: Int) = x' 'fun nHostWSu56(x: Int) = x' \
  'fun nArgEx56(x: Int) = x' 'fun nArgSu56(x: Int) = x' 'fun nArgWEx56(x: Int) = x' 'fun nArgWSu56(x: Int) = x' \
  'fun swEx56(x: Int) = x' 'fun swSu56(x: Int) = x' 'fun swWEx56(x: Int) = x' 'fun swWSu56(x: Int) = x' \
  'fun factEx56(x: Int) = x' 'fun factSu56(x: Int) = x' 'fun factWEx56(x: Int) = x' 'fun factWSu56(x: Int) = x'
kt "$RB56A" "$APP_MAIN/java/com/saschl/cameragps/debug/Parents56.kt" "$DBGP" \
  'open class ProviderGen56<T> { operator fun A56.invoke(n: T): Int = 1 }' \
  'open class ProviderVal56<T>(private val value: T) { operator fun A56.invoke(n: Number): T = value }' \
  'open class ProviderFact56 { operator fun A56.invoke(n: Int): Int = n }' \
  'open class ParentFactory56 { companion object Factory : ProviderFact56() {} }' \
  'class Types56 { class Arg }' \
  'class Container56 { open class Parent { companion object { operator fun A56.invoke(n: Int): Int = 1; operator fun A56.invoke(n: Types56.Arg): Int = 1 } } }'
B56AUSE=$APP_MAIN/debug/UseB356.kt
kt "$RB56A" "$B56AUSE" "$DBGP" \
  'private fun pass56(f: (Int) -> Int, x: Int) = f(x); private fun pass56(f: (String) -> Int, x: String) = f(x)' \
  'private fun bodylessEx56(x: String) = 1; private fun bodylessSu56(x: String) = 1; private fun bodylessWEx56(x: String) = 1; private fun bodylessWSu56(x: String) = 1' \
  'private fun nHostEx56(x: String) = 1; private fun nHostSu56(x: String) = 1; private fun nHostWEx56(x: String) = 1; private fun nHostWSu56(x: String) = 1' \
  'private fun nArgEx56(x: String) = 1; private fun nArgSu56(x: String) = 1; private fun nArgWEx56(x: String) = 1; private fun nArgWSu56(x: String) = 1' \
  'private fun swEx56(x: String) = 1; private fun swSu56(x: String) = 1; private fun swWEx56(x: String) = 1; private fun swWSu56(x: String) = 1' \
  'private fun factEx56(x: String) = 1; private fun factSu56(x: String) = 1; private fun factWEx56(x: String) = 1; private fun factWSu56(x: String) = 1' \
  'class A56' \
  'operator fun A56.invoke(n: Any): String = ""' \
  'class HostBodyless56 { companion object : ProviderGen56<String>()' \
  '  class Static { inner class Deep {' \
  '    private fun wEx(a: A56, n: String) = a.invoke(n)' \
  '    private fun wSu(a: A56, n: String) = a(n)' \
  '    fun use(a: A56, n: String) {' \
  '      pass56(::bodylessEx56, a.invoke(n))' \
  '      pass56(::bodylessSu56, a(n))' \
  '      pass56(::bodylessWEx56, wEx(a, n))' \
  '      pass56(::bodylessWSu56, wSu(a, n))' \
  '    }' \
  '  } }' \
  '}' \
  'class ChildNested56 : Container56.Parent() { class Static {' \
  '  private fun wEx(a: A56) = a.invoke(1)' \
  '  private fun wSu(a: A56) = a(1)' \
  '  private fun wArgEx(a: A56, n: Types56.Arg) = a.invoke(n)' \
  '  private fun wArgSu(a: A56, n: Types56.Arg) = a(n)' \
  '  fun use(a: A56, n: Types56.Arg) {' \
  '    pass56(::nHostEx56, a.invoke(1))' \
  '    pass56(::nHostSu56, a(1))' \
  '    pass56(::nHostWEx56, wEx(a))' \
  '    pass56(::nHostWSu56, wSu(a))' \
  '    pass56(::nArgEx56, a.invoke(n))' \
  '    pass56(::nArgSu56, a(n))' \
  '    pass56(::nArgWEx56, wArgEx(a, n))' \
  '    pass56(::nArgWSu56, wArgSu(a, n))' \
  '  }' \
  '} }' \
  'object OuterSwap56 : ProviderVal56<String>("") { class Inner : ProviderVal56<Int>(1) {' \
  '  private fun wEx(a: A56) = a.invoke(1)' \
  '  private fun wSu(a: A56) = a(1)' \
  '  fun use(a: A56) {' \
  '    pass56(::swEx56, a.invoke(1))' \
  '    pass56(::swSu56, a(1))' \
  '    pass56(::swWEx56, wEx(a))' \
  '    pass56(::swWSu56, wSu(a))' \
  '  }' \
  '} }' \
  'class ChildFactory56 : ParentFactory56() {' \
  '  private fun wEx(a: A56) = a.invoke(1)' \
  '  private fun wSu(a: A56) = a(1)' \
  '  fun use(a: A56) {' \
  '    pass56(::factEx56, a.invoke(1))' \
  '    pass56(::factSu56, a(1))' \
  '    pass56(::factWEx56, wEx(a))' \
  '    pass56(::factWSu56, wSu(a))' \
  '  }' \
  '}'
guard "$RB56A" --strict; W56A=$RC; cp "$TMP/out" "$TMP/w56a_out"
commit "$RB56A" "fixture b3b56-a"
{ echo "R7 $B56AUSE:15 → $DBGP.bodylessEx56"
  echo "R7 $B56AUSE:16 → $DBGP.bodylessSu56"
  echo "R7 $B56AUSE:17 → $DBGP.bodylessWEx56"
  echo "R7 $B56AUSE:18 → $DBGP.bodylessWSu56"
  echo "R7 $B56AUSE:28 → $DBGP.nHostEx56"
  echo "R7 $B56AUSE:29 → $DBGP.nHostSu56"
  echo "R7 $B56AUSE:30 → $DBGP.nHostWEx56"
  echo "R7 $B56AUSE:31 → $DBGP.nHostWSu56"
  echo "R7 $B56AUSE:32 → $DBGP.nArgEx56"
  echo "R7 $B56AUSE:33 → $DBGP.nArgSu56"
  echo "R7 $B56AUSE:34 → $DBGP.nArgWEx56"
  echo "R7 $B56AUSE:35 → $DBGP.nArgWSu56"
  echo "R7 $B56AUSE:42 → $DBGP.swEx56"
  echo "R7 $B56AUSE:43 → $DBGP.swSu56"
  echo "R7 $B56AUSE:44 → $DBGP.swWEx56"
  echo "R7 $B56AUSE:45 → $DBGP.swWSu56"
  echo "R7 $B56AUSE:52 → $DBGP.factEx56"
  echo "R7 $B56AUSE:53 → $DBGP.factSu56"
  echo "R7 $B56AUSE:54 → $DBGP.factWEx56"
  echo "R7 $B56AUSE:55 → $DBGP.factWSu56"
} > "$TMP/b56a_expected"
guard "$RB56A" --strict --git-ref HEAD; R56A=$RC
check "B3-B56 新回归正例工作树与 --git-ref 命中集合完全一致" \
  bash -c '[ "$1" -eq 1 ] && [ "$2" -eq 1 ] && diff -u "$3" <(grep "^R7 " "$4") && diff -u "$3" <(grep "^R7 " "$5")' \
  _ "$W56A" "$R56A" "$TMP/b56a_expected" "$TMP/w56a_out" "$TMP/out"

RB56AC=$(new_repo b3b56-controls)
register "$RB56AC"
kt "$RB56AC" "$DBG" "$DBGP" \
  'fun safePrivCompEx56(x: Int) = x' 'fun safePrivCompSu56(x: Int) = x' \
  'fun safeAliasNestedEx56(x: Int) = x' 'fun safeAliasNestedSu56(x: Int) = x' 'fun safeAliasNestedWEx56(x: Int) = x' 'fun safeAliasNestedWSu56(x: Int) = x' \
  'fun safeObjGenEx56(x: Int) = x' 'fun safeObjGenSu56(x: Int) = x' 'fun safeObjGenWEx56(x: Int) = x' 'fun safeObjGenWSu56(x: Int) = x' \
  'fun safeClsGenEx56(x: Int) = x' 'fun safeClsGenSu56(x: Int) = x' 'fun safeClsGenWEx56(x: Int) = x' 'fun safeClsGenWSu56(x: Int) = x'
kt "$RB56AC" "$APP_MAIN/java/com/saschl/cameragps/other56/Types56.kt" "com.saschl.cameragps.other56" \
  'class Types56 { class Arg }'
kt "$RB56AC" "$APP_MAIN/java/com/saschl/cameragps/debug/Parents56C.kt" "$DBGP" \
  'import com.saschl.cameragps.other56.Types56 as OtherTypes56' \
  'open class ProviderGen56C<T> { operator fun A56C.invoke(n: T): Int = 1 }' \
  'open class ProviderVal56C<T>(private val value: T) { operator fun A56C.invoke(n: Number): T = value }' \
  'open class SubSpecInt56C : ProviderVal56C<Int>(1) { operator fun A56C.invoke(n: Int): Int = n }' \
  'class Types56C { class Arg }' \
  'open class ParentAliasNested56C { companion object { operator fun A56C.invoke(n: Types56C.Arg): Int = 1; operator fun A56C.invoke(n: OtherTypes56.Arg): String = "" } }' \
  'open class HostPrivBodyless56C { private companion object : ProviderGen56C<String>() }'
B56ACUSE=$APP_MAIN/debug/ControlsB356.kt
kt "$RB56AC" "$B56ACUSE" "$DBGP" \
  'import com.saschl.cameragps.other56.Types56 as OtherTypes56' \
  'private fun pass56(f: (Int) -> Int, x: Int) = f(x); private fun pass56(f: (String) -> Int, x: String) = f(x)' \
  'private fun safePrivCompEx56(x: String) = 1; private fun safePrivCompSu56(x: String) = 1' \
  'private fun safeAliasNestedEx56(x: String) = 1; private fun safeAliasNestedSu56(x: String) = 1; private fun safeAliasNestedWEx56(x: String) = 1; private fun safeAliasNestedWSu56(x: String) = 1' \
  'private fun safeObjGenEx56(x: String) = 1; private fun safeObjGenSu56(x: String) = 1; private fun safeObjGenWEx56(x: String) = 1; private fun safeObjGenWSu56(x: String) = 1' \
  'private fun safeClsGenEx56(x: String) = 1; private fun safeClsGenSu56(x: String) = 1; private fun safeClsGenWEx56(x: String) = 1; private fun safeClsGenWSu56(x: String) = 1' \
  'class A56C' \
  'operator fun A56C.invoke(n: Any): String = ""' \
  'class ChildPrivBodyless56C : HostPrivBodyless56C() {' \
  '  fun use(a: A56C, n: String) {' \
  '    pass56(::safePrivCompEx56, a.invoke(n))' \
  '    pass56(::safePrivCompSu56, a(n))' \
  '  }' \
  '}' \
  'class ChildAliasNested56C : ParentAliasNested56C() {' \
  '  private fun wEx(a: A56C, n: OtherTypes56.Arg) = a.invoke(n)' \
  '  private fun wSu(a: A56C, n: OtherTypes56.Arg) = a(n)' \
  '  fun use(a: A56C, n: OtherTypes56.Arg) {' \
  '    pass56(::safeAliasNestedEx56, a.invoke(n))' \
  '    pass56(::safeAliasNestedSu56, a(n))' \
  '    pass56(::safeAliasNestedWEx56, wEx(a, n))' \
  '    pass56(::safeAliasNestedWSu56, wSu(a, n))' \
  '  }' \
  '}' \
  'object OuterObjGen56C : SubSpecInt56C() { class Inner : ProviderVal56C<String>("") {' \
  '  private fun wEx(a: A56C) = a.invoke(1)' \
  '  private fun wSu(a: A56C) = a(1)' \
  '  fun use(a: A56C) {' \
  '    pass56(::safeObjGenEx56, a.invoke(1))' \
  '    pass56(::safeObjGenSu56, a(1))' \
  '    pass56(::safeObjGenWEx56, wEx(a))' \
  '    pass56(::safeObjGenWSu56, wSu(a))' \
  '  }' \
  '} }' \
  'open class OuterClsGen56C : SubSpecInt56C() { inner class Inner : ProviderVal56C<String>("") {' \
  '  private fun wEx(a: A56C) = a.invoke(1)' \
  '  private fun wSu(a: A56C) = a(1)' \
  '  fun use(a: A56C) {' \
  '    pass56(::safeClsGenEx56, a.invoke(1))' \
  '    pass56(::safeClsGenSu56, a(1))' \
  '    pass56(::safeClsGenWEx56, wEx(a))' \
  '    pass56(::safeClsGenWSu56, wSu(a))' \
  '  }' \
  '} }'
guard "$RB56AC" --strict; W56AC=$RC
commit "$RB56AC" "fixture b3b56-controls"
guard "$RB56AC" --strict --git-ref HEAD; R56AC=$RC
check "B3-B56 对照全部放行（无类体私有伴生不泄露/异包别名嵌套参数/具名单例与普通外类泛型祖先按内层 String，0 命中）" \
  bash -c '[ "$1" -eq 0 ] && [ "$2" -eq 0 ]' _ "$W56AC" "$R56AC"

check "变异 276a1 改动了守卫（DeclarationScanner 跳过无类体伴生对象的宿主与规范名登记）" \
  mutate "$TMP/mut276a1" \
  '/has_obj_body = header_end < total/,/index = cursor/s/if parent_brace is not None and companion:/if has_obj_body and parent_brace is not None and companion:/'
BIN="$TMP/mut276a1/architecture_guard.sh" guard "$RB56A" --strict; BIN=
grep -vE ":(15|16|17|18) " "$TMP/b56a_expected" > "$TMP/mut276a1_expected"
check "变异 276a1 被发现：无类体泛型伴生对象第 15-18 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut276a1_expected" "$TMP/out"

check "变异 276b1 改动了守卫（_resolve_parts_key 撤销跨文件同包多段嵌套名拼接）" \
  mutate "$TMP/mut276b1" \
  '/if alias_expanded:/,/for spkg in sorted(star_imports):/s/if package_parts:/if len(dot_parts) == 1 and package_parts:/'
BIN="$TMP/mut276b1/architecture_guard.sh" guard "$RB56A" --strict; BIN=
grep -vE ":(28|29|30|31|32|33|34|35) " "$TMP/b56a_expected" > "$TMP/mut276b1_expected"
check "变异 276b1 被发现：跨文件同包嵌套宿主与嵌套实参第 28-35 行漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut276b1_expected" "$TMP/out"

check "变异 276c1 改动了守卫（_active_ext_invoke_sigs 撤销跨文件泛型实例按接收者与层级分层）" \
  mutate "$TMP/mut276c1" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/{/for tier_i, _eb_iv, dr_iv in inst_tier_entries:/,/for anc_c in sorted(cand_canons):/s/ext_tier=tier_i,/ext_tier=1,/;}'
BIN="$TMP/mut276c1/architecture_guard.sh" guard "$RB56AC" --strict; BIN=
{ printf 'R7 %s:31 → %s.safeObjGenSu56\nR7 %s:41 → %s.safeClsGenSu56\n' \
    "$B56ACUSE" "$DBGP" "$B56ACUSE" "$DBGP"
} > "$TMP/mut276c1_ctrl_expected"
check "变异 276c1 对照被发现：外层单例与普通外类泛型祖先并桶第 31/41 行隐式 invoke 误报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut276c1_ctrl_expected" "$TMP/out"

check "变异 276d1 改动了守卫（_active_ext_invoke_sigs 撤销跨文件伴生加入可见超类扩展查找）" \
  mutate "$TMP/mut276d1" \
  '/def _active_ext_invoke_sigs/,/def _classify_type_key_binding/{/cand_canons\.setdefault(comp_c, set())/,/if mem_ext_map:/s/if comp_c not in local_fqn_canons:/if False:/;}'
BIN="$TMP/mut276d1/architecture_guard.sh" guard "$RB56A" --strict; BIN=
grep -vF ":53 " "$TMP/b56a_expected" > "$TMP/mut276d1_expected"
check "变异 276d1 被发现：跨文件命名伴生继承扩展第 53 行隐式 invoke 漏报" \
  bash -c '[ "$1" -eq 1 ] && grep -q "^architecture-guard: FAIL" "$3" && diff -u "$2" <(grep "^R7 " "$3")' _ "$RC" "$TMP/mut276d1_expected" "$TMP/out"

echo "architecture_guard_test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
