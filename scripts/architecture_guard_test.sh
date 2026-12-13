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
#   场景 9  R7 按声明：只在 debug 源集声明的类型（类 / 对象 / 接口 / 类型别名，含嵌套）、debug 包的生产子包、
#           debug 独占包的子包；混包夹具（本身即包互斥违规）里嵌套类型、局部类、匿名 object、::class 不算顶层声明
#   场景 10 基线固定只认仓库默认文件：路径在仓库外、缺失时 --strict、换用替代路径（含已提交）、符号链接、
#           提交删除之后拒绝；按单键锁定额度拒绝部分挪用与同目标加次数，核对得上的整文件改名放行
#   场景 11 R7 调试独占包：显式导入、全限定名、as 别名、星号与扩展导入（同包裸名由包互斥排除，不再识别），
#           导入与正文不重复计数、生产包自己的同名符号不误报、字符串模板里的全限定名照报、真实仓库零误报
#   场景 12 类头按结构解析：构造器默认值 lambda、委托表达式、无体类、companion、枚举常量，各嵌套类型按自己的名字登记
#   场景 13 基线字段必须能原样往返：含 | 或控制字符的源码路径在入口就拒绝、写基线之前先断言能原样读回
#   场景 14 行尾与编码：CR、CRLF、BOM 规范化后两入口行号一致，非法 UTF-8 直接拒绝
#   场景 15 受管源集里的符号链接与子模块一律拒绝（工作区与 --git-ref 两个入口）
#   场景 16 HEAD 基线按完整前缀树校验条目模式，基线路径逐级查符号链接
#   场景 17 变异验证：把守卫改坏一处，对应用例的结论必须翻转
#   场景 18 R7 声明形态（显式导入 / 全限定名）与包互斥的红绿对照；保留的类头 / 源集前缀子模块 / EOF 健壮性变异，
#           以及包互斥与 R7 目标判定各自的变异（绑定解析与类型推断已退役；旧断言的归类见 docs/architecture-guard-test-mapping.md）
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
out_line() { grep -qxF -- "$1" "$TMP/out"; }
out_lacks() { ! grep -qF -- "$1" "$TMP/out"; }
err_has() { grep -qF -- "$1" "$TMP/err"; }
err_lacks() { ! grep -qF -- "$1" "$TMP/err"; }
rc_out() { # 规则命中行（R*/LAYOUT 开头）按整行比对，其余（汇总行、头注释片段）按子串比对
  rc_is "$1" || return 1; shift
  for l in "$@"; do
    case $l in
      R[0-9]*" "*) out_line "$l" || return 1 ;;
      *) out_has "$l" || return 1 ;;
    esac
  done
}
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
  ! cmp -s "$dir/architecture_guard.py" "$HERE/architecture_guard.py" || return 1
  # 变异后的守卫必须能被解释器加载：语法错误会让守卫以 rc=1 退出，与被守住的违规退出码重合，
  # 不能把「解释器启动失败」当成「变异被用例发现」（sol r3 B-1 / astra 分析）。
  python3 -c 'import sys; compile(open(sys.argv[1], encoding="utf-8").read(), sys.argv[1], "exec")' \
    "$dir/architecture_guard.py"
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
check "R7 星号导入调试保留根被拦（登记包路径，不带 .*）" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $PREVIEW_PKG"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.GlassComponentsPreview"
guard "$R"
check "按名字导入调试保留根里的类型 → 命中" \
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
check "-h 打印头注释 → 0" rc_out 0 "调试保留根（com.saschl.cameragps.debug、com.saschl.cameragps.ui.preview）"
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

echo "场景 9：R7 调试保留子树与明写路径（D-041）及 F1–F7 证伪"
DBG=$APP_DEBUG/debug/RuntimeOverrides.kt
DBG_TYPE=com.saschl.cameragps.debug.RuntimeOverrides
SEAM=$APP_MAIN/debug/Seam.kt
R=$(new_repo r7decl)
kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"
check "main 引用调试保留根里的类型被拦" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7nested)
kt "$R" "$DBG" com.saschl.cameragps.debug "class RuntimeOverrides { class Inner }"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE.Inner"
guard "$R"
check "嵌套类型按写出的路径登记" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE.Inner"
R=$(new_repo r7aftertemplate)
kt "$R" "$DBG" com.saschl.cameragps.debug 'val tag = "${1 + 1}"' 'val raw = $$"""$${1}"""' "object RuntimeOverrides"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"
check "字符串模板（含多美元插值）之后的保留根引用照常命中" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7nestedtemplate)
kt "$R" "$DBG" com.saschl.cameragps.debug 'class Holder { val tag = "${1 + 1}"; class Nested }' \
  'val text = "$ tag"'
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debug.Nested"
guard "$R"
check "生产文件落入保留根：同时报包互斥 LAYOUT app: 与保留根 LAYOUT root:" \
  rc_out 1 "LAYOUT app: com.saschl.cameragps.debug app/src/main/java/com/saschl/cameragps/debug/Seam.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
check "按 D-041 明写路径：落入保留根的导入路径同样记为 R7（不依赖声明表）" \
  out_has "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.Nested"
R=$(new_repo r7alias)
kt "$R" "$DBG" com.saschl.cameragps.debug "typealias RuntimeOverrides = Any"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $DBG_TYPE"
guard "$R"
check "类型别名同样命中 R7" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7interface)
kt "$R" "$DBG" com.saschl.cameragps.debug "interface RuntimeOverrides"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val overrides: $DBG_TYPE? = null"
guard "$R"
check "接口全限定名引用命中 R7" rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → $DBG_TYPE"
R=$(new_repo r7libdecl)
kt "$R" "$DBG" com.saschl.cameragps.debug "object RuntimeOverrides"
kt "$R" "$LIB_CM/Core.kt" com.sasch.cameragps.sharednew "val overrides = $DBG_TYPE"
guard "$R"
check "公共库引用调试保留根同样被拦" rc_out 1 "R7 $LIB_CM/Core.kt:2 → $DBG_TYPE"
R=$(new_repo r7local)
kt "$R" "$DBG" com.saschl.cameragps.debug "val c = String::class" "fun make() = object : Runnable { override fun run() {} }" \
  "fun helper() { class Local }"
kt "$R" "$SEAM" com.saschl.cameragps.debug "object Seam"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debug.String" \
  "import com.saschl.cameragps.debug.Runnable" "import com.saschl.cameragps.debug.Local"
guard "$R"
check "混包夹具落入保留根：LAYOUT app: 与 LAYOUT root: 同时拒收" rc_out 1 "LAYOUT app: com.saschl.cameragps.debug app/src/main/java/com/saschl/cameragps/debug/Seam.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
check "按 D-041 明写路径：三处指向保留根的导入都记为 R7" out_has "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.String"
# —— F7 布局先行证伪：调试保留根边界 ——
R=$(new_repo f7-debug-outside)
kt "$R" "$APP_DEBUG/feature/DebugFeature.kt" com.saschl.cameragps.feature "object DebugFeature"
guard "$R"
check "F7：调试文件声明包移出保留根 → LAYOUT root: 拒绝（退出 1）" \
  rc_out 1 "LAYOUT root: app/src/debug/java/com/saschl/cameragps/feature/DebugFeature.kt package com.saschl.cameragps.feature"
guard "$R" --init-baseline
check "F7：调试文件移出保留根不进基线（--init-baseline 拒绝）" bash -c '[ "$1" -eq 1 ] && [ ! -e "$2/$3" ]' _ "$RC" "$R" "$BASE"
commit "$R" f7-debug-out
rm "$R/$APP_DEBUG/feature/DebugFeature.kt"
guard "$R"
check "F7：工作区移回后通过" rc_out 0 "$PASS"
guard "$R" --git-ref HEAD
check "F7：--git-ref HEAD 同样检出历史提交里的保留根布局违规" \
  rc_out 1 "LAYOUT root: app/src/debug/java/com/saschl/cameragps/feature/DebugFeature.kt package com.saschl.cameragps.feature"
R=$(new_repo f7-prod-inside)
kt "$R" "$APP_MAIN/debug/prod/Stable.kt" com.saschl.cameragps.debug.prod "object Stable"
guard "$R"
check "F7：生产文件声明包落入保留根（com.saschl.cameragps.debug.prod）→ LAYOUT root: 拒绝" \
  rc_out 1 "LAYOUT root: app/src/main/java/com/saschl/cameragps/debug/prod/Stable.kt package com.saschl.cameragps.debug.prod"
kt "$R" "$APP_MAIN/debug/prod/Stable.kt" com.saschl.cameragps.ui.preview.sub "object Stable"
guard "$R"
check "F7：生产文件声明包落入第二保留根（com.saschl.cameragps.ui.preview.sub）→ LAYOUT root: 拒绝" \
  rc_out 1 "LAYOUT root: app/src/main/java/com/saschl/cameragps/debug/prod/Stable.kt package com.saschl.cameragps.ui.preview.sub"
R=$(new_repo f7-prod-inside-lib)
kt "$R" "$LIB_CM/debug/prod/Stable.kt" com.saschl.cameragps.debug.prod "object Stable"
guard "$R"
check "F7：commonMain 生产文件声明包落入保留根 → LAYOUT root: 拒绝（优先于模块校验）" \
  rc_out 1 "LAYOUT root: $LIB_CM/debug/prod/Stable.kt package com.saschl.cameragps.debug.prod"
kt "$R" "$LIB_CM/debug/prod/Stable.kt" com.saschl.cameragps.ui.preview.android "object Stable"
guard "$R"
check "F7：androidMain 之外的公共库源集落入第二保留根 → LAYOUT root: 拒绝" \
  rc_out 1 "LAYOUT root: $LIB_CM/debug/prod/Stable.kt package com.saschl.cameragps.ui.preview.android"
rm "$R/$LIB_CM/debug/prod/Stable.kt"
kt "$R" "$LIB_AM/preview/Stable.kt" com.saschl.cameragps.ui.preview.android "object Stable"
guard "$R"
check "F7：androidMain 生产文件声明包落入保留根 → LAYOUT root: 拒绝（不被 check_module 盖过）" \
  rc_out 1 "LAYOUT root: $LIB_AM/preview/Stable.kt package com.saschl.cameragps.ui.preview.android"
guard "$R" --init-baseline
check "F7：保留根布局违规时 --init-baseline 拒绝（退出 1，不写基线）" rc_out 1 "architecture-guard: FAIL (调试保留根布局：共 1 处越界)"
check "F7：拒绝登记时不写基线文件" [ ! -e "$R/docs/architecture-guard-baseline.txt" ]
rm "$R/$LIB_AM/preview/Stable.kt"
R=$(new_repo f7-debug-lib-pkg)
kt "$R" "$APP_DEBUG/debug/C.kt" com.sasch.cameragps.sharednew.debug "object C"
guard "$R"
check "F7：调试文件声明公共库包（不在保留根内）→ LAYOUT root: 拒绝（不被 check_module 盖过）" \
  rc_out 1 "LAYOUT root: $APP_DEBUG/debug/C.kt package com.sasch.cameragps.sharednew.debug"
R=$(new_repo f7-prod-inside-history)
kt "$R" "$APP_MAIN/debug/prod/Stable.kt" com.saschl.cameragps.debug.prod "object Stable"
commit "$R" root-violation
rm "$R/$APP_MAIN/debug/prod/Stable.kt"
guard "$R"
check "F7：工作区干净时通过（历史违规只在提交里）" rc_out 0 "$PASS"
guard "$R" --git-ref HEAD
check "F7：--git-ref HEAD 检出历史提交里生产文件落入保留根 → LAYOUT root: 拒绝" \
  rc_out 1 "LAYOUT root: $APP_MAIN/debug/prod/Stable.kt package com.saschl.cameragps.debug.prod"
R=$(new_repo f7-prod-inside-update)
# 先做一份含可清理旧键、且已提交到 HEAD 的基线：R1 命中登记后删除来源文件，基线留下过期键
kt "$R" "$SVC" com.saschl.cameragps.service "import com.saschl.cameragps.ui.Receipt"
guard "$R" --init-baseline
commit "$R" baseline-with-stale-key
rm "$R/$SVC"
before=$(sha256sum "$R/docs/architecture-guard-baseline.txt" | cut -d' ' -f1)
kt "$R" "$APP_MAIN/debug/prod/Stable.kt" com.saschl.cameragps.debug.prod "object Stable"
guard "$R" --update-baseline
check "F7：仅有保留根布局违规时 --update-baseline 拒绝（同一调用核对退出码与诊断）" \
  rc_out 1 "LAYOUT root: $APP_MAIN/debug/prod/Stable.kt package com.saschl.cameragps.debug.prod" \
  "architecture-guard: FAIL (调试保留根布局：共 1 处越界)"
check "F7：--update-baseline 拒绝时基线字节未变（旧键未被清理）" \
  [ "$(sha256sum "$R/docs/architecture-guard-baseline.txt" | cut -d' ' -f1)" = "$before" ]
R=$(new_repo f7-prod-sibling-ancestor)
kt "$R" "$DBG" com.saschl.cameragps.debug "fun debugOnly() = 0"
kt "$R" "$APP_MAIN/debugger/Stable.kt" com.saschl.cameragps.debugger "object Stable"
kt "$R" "$APP_MAIN/ui/previewer/Stable.kt" com.saschl.cameragps.ui.previewer "object Stable"
kt "$R" "$APP_MAIN/ui/UiRoot.kt" com.saschl.cameragps.ui "object UiRoot"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  "import com.saschl.cameragps.debugger.Stable" \
  "import com.saschl.cameragps.ui.previewer.*" \
  "val u = com.saschl.cameragps.ui.UiRoot"
guard "$R"
check "F7：生产兄弟包（debugger / ui.previewer）与祖先包（cameragps / ui）均合法且不触发 R7" rc_out 0 "$PASS"
# —— F1–F6 证伪（按 D-041 契约预期）——
R=$(new_repo f1-shadow-param)
kt "$R" "$DBG" com.saschl.cameragps.debug.feature "fun leak() = 1"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  'fun runIt(): Int { val feature = 1; return com.saschl.cameragps.debug.feature.leak() + feature }'
guard "$R"
check "F1：正文写出保留根全限定链，即使同名局部变量 feature 存在仍按明写路径命中 R7" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.feature.leak"
R=$(new_repo f2-overload-fqn)
kt "$R" "$DBG" com.saschl.cameragps.debug.feature "fun pick(x: Int) = 1" "fun pick(x: Long) = 2L"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  'val chosen = com.saschl.cameragps.debug.feature.pick(1L)'
guard "$R"
check "F2：正文写出保留根全限定调用，按明写路径命中 R7（不解析重载实参）" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.feature.pick"
R=$(new_repo f3-upper-segment)
kt "$R" "$APP_DEBUG/UpperDebug.kt" com.saschl.cameragps.debug.ReviewDebug "fun settings() = 0" "val shortcut = 5"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  "val read = com.saschl.cameragps.debug.ReviewDebug.settings() + com.saschl.cameragps.debug.ReviewDebug.shortcut"
guard "$R"
check "F3：保留根下带大写路径段的全限定链按写出路径命中两处" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.ReviewDebug.settings" \
  "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.ReviewDebug.shortcut"
R=$(new_repo f4-prop-member)
kt "$R" "$DBG" com.saschl.cameragps.debug.feature "val shortcut = \"dbg\""
kt "$R" "$APP_MAIN/debugger/Stable.kt" com.saschl.cameragps.debugger "val shortcut = \"stable\""
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  "val ok = com.saschl.cameragps.debugger.shortcut.length" \
  "val bad = com.saschl.cameragps.debug.feature.shortcut.length"
kt "$R" "$APP_MAIN/prod/Private.kt" com.saschl.cameragps.prod \
  "private val shortcut = \"stable\"" \
  "val len = com.saschl.cameragps.prod.shortcut.length"
guard "$R"
check "F4：兄弟包属性成员访问（.length）不误报，保留根属性成员访问按写出路径命中 R7" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:3 → com.saschl.cameragps.debug.feature.shortcut.length"
check "F4：兄弟包那一行不产生 R7" out_lacks "debugger.shortcut"
check "F4：生产文件按全限定名访问本文件 private 顶层属性不误报 R7（astra 反例）" out_lacks "R7 $APP_MAIN/prod/Private.kt"
R=$(new_repo f5-f6-star-and-ann)
kt "$R" "$DBG" com.saschl.cameragps.debug '@Target(AnnotationTarget.TYPE) annotation class Ann' \
  'fun @Ann String.debugThing() = 1'
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  "import com.saschl.cameragps.debug.debugThing" \
  "import com.saschl.cameragps.debug.*"
guard "$R"
check "F5/F6：保留根的带注解扩展导入与星号导入均命中（星号导入登记包路径不带 .*）" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.debugThing" \
  "R7 $APP_MAIN/AppServices.kt:3 → com.saschl.cameragps.debug"
R=$(new_repo r7subdecl)
kt "$R" "$APP_DEBUG/debugonly/Only.kt" com.saschl.cameragps.debug.only "object Only"
kt "$R" "$APP_DEBUG/debugonly/preview/Probe.kt" com.saschl.cameragps.debug.only.preview "object Probe"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val probe = com.saschl.cameragps.debug.only.preview.Probe"
guard "$R"
check "保留根的子包：全限定名命中 R7" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.only.preview.Probe"
R=$(new_repo r7subfn)
kt "$R" "$APP_DEBUG/debugonly/Only.kt" com.saschl.cameragps.debug.only "object Only"
kt "$R" "$APP_DEBUG/debugonly/preview/Probe.kt" com.saschl.cameragps.debug.only.preview "fun probe() {}"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps \
  "import com.saschl.cameragps.debug.only.preview.probe" \
  "val probe = com.saschl.cameragps.debug.only.preview.probe()"
guard "$R"
check "保留根的子包：import 与顶层函数全限定名分别在第 2、3 行命中" \
  rc_out 1 "R7 $APP_MAIN/AppServices.kt:2 → com.saschl.cameragps.debug.only.preview.probe"
check "保留根的子包：第 3 行全限定名同样命中" \
  out_has "R7 $APP_MAIN/AppServices.kt:3 → com.saschl.cameragps.debug.only.preview.probe"
check "保留根的子包：import 与全限定名各算一处" out_has "architecture-guard: FAIL (基线外 2 处，过期键 0 条)"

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
kt "$R" "$LIB_CM/remote/wifi/WifiA.kt" com.sasch.cameragps.sharednew.remote.wifi "import androidx.compose.ui.graphics.ImageBitmap"
register "$R"
rm "$R/$LIB_CM/remote/wifi/WifiA.kt"
kt "$R" "$LIB_AM/remote/wifi/WifiA.android.kt" com.sasch.cameragps.sharednew.remote.wifi "import androidx.compose.ui.graphics.ImageBitmap"
sed -i 's#^R2 | sharednew/src/commonMain | kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiA\.kt#R2 | sharednew/src/androidMain | kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiA.android.kt#' "$R/$BASE"
guard "$R" --strict
check "跨源集 → 不算改名" rc_err 1 "疑似挪用：R2 | $LIB_CM/remote/wifi/WifiA.kt → $LIB_AM/remote/wifi/WifiA.android.kt | androidx.compose.ui.graphics.ImageBitmap"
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

echo "场景 11：R7 调试保留子树：显式导入、全限定名、as 别名、星号与扩展导入（D-041）"
DBGP=com.saschl.cameragps.debug.kit
USE=$APP_MAIN/debug/DebugKitUse.kt
quiet() { # quiet <根>：把生产侧的使用点文件还原成没有任何引用的样子
  kt "$1" "$USE" com.saschl.cameragps "val quiet = 0"
}
R=$(new_repo r7exclstar)
kt "$R" "$DBG" "$DBGP" "class RuntimeOverrides"
kt "$R" "$USE" com.saschl.cameragps "import $DBGP.*"
guard "$R"
check "星号导入调试保留子包 → 只在 import 行命中，登记目标是包路径（不带 .*）" rc_out 1 "R7 $USE:2 → $DBGP"
check "星号导入调试保留子包：共 1 处" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
check "星号导入调试保留子包：输出里只有一条 R7" bash -c "[ \"\$(grep -c '^R7 ' \"\$1\")\" -eq 1 ]" _ "$TMP/out"
kt "$R" "$DBG" "$DBGP" "fun debugProbe() {}" "val debugFlag = 1" "val latencyPresets = listOf(\"a\")"
kt "$R" "$USE" com.saschl.cameragps "import $DBGP.debugProbe" "fun call() = debugProbe()"
guard "$R"
check "调试保留子包的具名导入：顶层函数 → 命中" rc_out 1 "R7 $USE:2 → $DBGP.debugProbe"
check "具名导入 + 同文件调用只计一次（import 行），正文不双计" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
check "具名导入 + 同文件调用：输出里只有一条 R7" bash -c "[ \"\$(grep -c '^R7 ' \"\$1\")\" -eq 1 ]" _ "$TMP/out"
kt "$R" "$USE" com.saschl.cameragps "fun call() = $DBGP.debugProbe()"
guard "$R"
check "调试保留子包的全限定调用（全小写链）→ 命中" rc_out 1 "R7 $USE:2 → $DBGP.debugProbe"
kt "$R" "$USE" com.saschl.cameragps "import $DBGP.debugProbe as probe" "fun call() = probe()"
guard "$R"
check "as 别名导入：import 行按原名字命中" rc_out 1 "R7 $USE:2 → $DBGP.debugProbe"
check "as 别名导入：正文里的别名不重复计" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
quiet "$R"
kt "$R" "$APP_MAIN/service/Local.kt" com.saschl.cameragps.service "fun debugProbe() {}"
kt "$R" "$USE" com.saschl.cameragps "import com.saschl.cameragps.service.debugProbe" "fun call() = debugProbe()"
guard "$R"
check "生产包自己的同名函数经显式导入 → 不命中" rc_out 0 "$PASS"
kt "$R" "$USE" com.saschl.cameragps "fun debugProbe() {}" "val call = debugProbe()"
guard "$R"
check "生产文件自己声明同名函数、裸名调用 → 不命中" rc_out 0 "$PASS"
kt "$R" "$APP_MAIN/debugger/sub/Child.kt" com.saschl.cameragps.debugger.sub "val child = 1"
guard "$R"
check "与保留根同拼写起头的生产兄弟包（debugger.sub）不命中" rc_out 0 "$PASS"
kt "$R" "$DBG" "$DBGP" "fun settings() = 0" "val shortcut = 5"
kt "$R" "$APP_MAIN/debugger/settings/View.kt" com.saschl.cameragps.debugger.settings "class View"
kt "$R" "$APP_MAIN/debugger/shortcut/Tile.kt" com.saschl.cameragps.debugger.shortcut "class Tile"
kt "$R" "$USE" com.saschl.cameragps "import com.saschl.cameragps.debugger.settings.View" "val imported = View()" "val qualified = com.saschl.cameragps.debugger.shortcut.Tile()"
guard "$R"
check "生产兄弟包里的导入与全限定名不算调试依赖" rc_out 0 "$PASS"
kt "$R" "$USE" com.saschl.cameragps "fun call() = $DBGP.settings() + $DBGP.shortcut"
guard "$R"
check "同一夹具里对调试保留子包的直接引用仍然命中" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
quiet "$R"
kt "$R" "$USE" com.saschl.cameragps "val size = $DBGP.latencyPresets.size"
guard "$R"
check "全小写链后面的成员访问按写出的完整路径登记" rc_out 1 "R7 $USE:2 → $DBGP.latencyPresets.size"
kt "$R" "$USE" com.saschl.cameragps "val first = listOf($DBGP.debugProbe(), $DBGP.debugFlag, $DBGP.latencyPresets)"
guard "$R"
check "一条全限定名算一处（三个符号各一处）" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"
check "命中的是三个不同的调试保留子树路径" bash -c "[ \"\$(grep -c \"→ \$1\\.\" \"\$2\")\" -eq 3 ]" _ "$DBGP" "$TMP/out"
kt "$R" "$DBG" "$DBGP" "fun interface Probe { fun run() }"
kt "$R" "$USE" com.saschl.cameragps "import $DBGP.Probe"
guard "$R"
check "fun interface 显式导入 → 命中" rc_out 1 "R7 $USE:2 → $DBGP.Probe"
quiet "$R"
kt "$R" "$DBG" "$DBGP" "fun <T> identity(item: T): T = item"
kt "$R" "$USE" com.saschl.cameragps "val same = $DBGP.identity(1)"
guard "$R"
check "带泛型的非扩展顶层函数：全限定名 → 命中" rc_out 1 "R7 $USE:2 → $DBGP.identity"
quiet "$R"
kt "$R" "$DBG" "$DBGP" "val String.label: CharSequence get() = this" "fun <T> List<T>.second(): T = this[1]"
kt "$R" "$USE" com.saschl.cameragps "import $DBGP.label"
guard "$R"
check "扩展属性经显式导入 → 命中" rc_out 1 "R7 $USE:2 → $DBGP.label"
kt "$R" "$USE" com.saschl.cameragps "import $DBGP.second"
guard "$R"
check "扩展函数经显式导入 → 命中" rc_out 1 "R7 $USE:2 → $DBGP.second"
kt "$R" "$DBG" "$DBGP" "var counter = 0" "    private set" "fun helper() {}"
kt "$R" "$USE" com.saschl.cameragps "val once = $DBGP.helper()"
guard "$R"
check "private set 之后的保留子包全限定调用 → 命中" rc_out 1 "R7 $USE:2 → $DBGP.helper"
kt "$R" "$DBG" "$DBGP" "class Outer {" "    val nested = 1" "    fun member() {}" "}" \
  'class `Back Tick`' "object Named { val x = 1 }"
kt "$R" "$USE" com.saschl.cameragps "val m = $DBGP.Outer.member()" "val n = host.nested"
guard "$R"
check "全限定链按写出的路径登记（Outer.member）" rc_out 1 "R7 $USE:2 → $DBGP.Outer.member"
check "成员访问 host.nested 不是对保留根的引用" rc_out 1 "FAIL (基线外 1 处，过期键 0 条)"
kt "$R" "$USE" com.saschl.cameragps "val a = $DBGP.Outer()" "val b = $DBGP.Named()" 'val c = '"$DBGP"'.`Back Tick`()'
guard "$R"
check "类型（含反引号名）的全限定名 → 各命中一次" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"
out_has "R7 $USE:4 → $DBGP.\`Back Tick\`"
check "反引号类型名的全限定名也登记" [ "$?" -eq 0 ]
kt "$R" "$USE" com.saschl.cameragps "val a = $DBGP.Named.x" "val b = $DBGP.Outer.member()"
guard "$R"
check "对象与类后面的成员访问按写出路径登记" rc_out 1 "R7 $USE:2 → $DBGP.Named.x"
out_has "R7 $USE:3 → $DBGP.Outer.member"
check "两行分别是 Named.x 与 Outer.member" [ "$?" -eq 0 ]
quiet "$R"
kt "$R" "$DBG" "$DBGP" "object RuntimeOverrides" "val debugFlag = true" "fun debugProbe() {}"
kt "$R" "$USE" com.saschl.cameragps "val kind = $DBGP.RuntimeOverrides::class" "val java = $DBGP.RuntimeOverrides::class.java"
guard "$R"
check "::class 引用的是类型（不是名叫 class 的声明）→ 两处都命中" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
out_has "R7 $USE:2 → $DBGP.RuntimeOverrides"
out_has "R7 $USE:3 → $DBGP.RuntimeOverrides"
check "两行都是 RuntimeOverrides" [ "$?" -eq 0 ]
kt "$R" "$USE" com.saschl.cameragps "val range = 1..$DBGP.debugFlag" "val until = 1 until $DBGP.debugFlag"
guard "$R"
check "区间运算符（两个点）不是成员访问；两个位置的全限定名都命中" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
out_has "R7 $USE:2 → $DBGP.debugFlag"
out_has "R7 $USE:3 → $DBGP.debugFlag"
check "第 2、3 行各一处" [ "$?" -eq 0 ]
kt "$R" "$USE" com.saschl.cameragps "val typed: (Int) -> $DBGP.RuntimeOverrides? = null" \
  "val bare: () -> $DBGP.RuntimeOverrides? = null" \
  "fun <T> bound(t: T) where T : () -> $DBGP.RuntimeOverrides? = null"
guard "$R"
check "函数类型里的返回类型是引用 → 三处" rc_out 1 "FAIL (基线外 3 处，过期键 0 条)"
out_has "R7 $USE:2 → $DBGP.RuntimeOverrides"
out_has "R7 $USE:3 → $DBGP.RuntimeOverrides"
out_has "R7 $USE:4 → $DBGP.RuntimeOverrides"
check "第 2、3、4 行各一处" [ "$?" -eq 0 ]
kt "$R" "$USE" com.saschl.cameragps "val quoted = \"probe=\${$DBGP.debugProbe()} flag=\${$DBGP.debugFlag}\"" \
  "val plain = \"see $DBGP.debugFlag in prose\"" "val single = 'x'"
guard "$R"
check "字符串模板里的全限定名照报，普通字符串里的同名字样不报" rc_out 1 "FAIL (基线外 2 处，过期键 0 条)"
out_has "R7 $USE:2 → $DBGP.debugProbe"
out_has "R7 $USE:2 → $DBGP.debugFlag"
check "两条都在第 2 行" [ "$?" -eq 0 ]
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
R=$(new_repo mut-root-boundary)
kt "$R" "$DBG" com.saschl.cameragps.debug "object DebugOnly"
kt "$R" "$APP_MAIN/debugger/Stable.kt" com.saschl.cameragps.debugger "object Stable"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.debugger.Stable"
check "变异 16 改动了守卫（保留根比对去掉词段边界，只做字符串前缀匹配）" \
  mutate "$TMP/mut16" 's/return any(under(name, root) for root in DEBUG_ROOTS)/return any(name.startswith(root) for root in DEBUG_ROOTS)/'
BIN="$TMP/mut16/architecture_guard.sh" guard "$R"
BIN=
check "变异 16 被发现：生产兄弟包 debugger 被误判为调试保留根（绿例变红）" rc_is 1
R=$(new_repo mut-drop-layout)
kt "$R" "$APP_DEBUG/feature/DebugFeature.kt" com.saschl.cameragps.feature "object DebugFeature"
check "变异 16b 改动了守卫（跳过调试保留根布局检查）" \
  mutate "$TMP/mut16b" 's/^def debug_root_layout(analyzed):$/def debug_root_layout(analyzed):\n    return []/'
BIN="$TMP/mut16b/architecture_guard.sh" guard "$R"
BIN=
check "变异 16b 被发现：调试文件移出保留根后不再报 LAYOUT root:（红例变绿）" rc_out 0 "$PASS"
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
check "变异 24 改动了守卫（星号导入不去掉 .*，导致登记目标带 .*）" \
  mutate "$TMP/mut24" 's/written = target\[:-2\] if star else full/written = full/'
BIN="$TMP/mut24/architecture_guard.sh" guard "$R"
BIN=
check "变异 24 被发现：星号导入登记成了带 .* 的目标" out_has "R7 $APP_MAIN/AppServices.kt:2 → $PREVIEW_PKG.*"
R=$(new_repo mut-template-decl)
kt "$R" "$APP_MAIN/ui/Names.kt" com.saschl.cameragps.ui 'val tag = "${1 + 1}"' "class Names { class A }"
kt "$R" "$SVC" com.saschl.cameragps.service "val x: com.saschl.cameragps.ui.Names.A? = null"
guard "$R"
check "字符串模板之后声明的类型照常收集：嵌套类型登记完整的 Names.A" rc_out 1 "R1 $SVC:2 → com.saschl.cameragps.ui.Names.A"
check "变异 25 改动了守卫（模板收尾的 } 不再产出）" \
  mutate "$TMP/mut25" 's/^            yield self\._emit(token, line, logic, tight=tight)$/            if not (in_template and token == "}" and braces == 0):\n                yield self._emit(token, line, logic, tight=tight)/'
BIN="$TMP/mut25/architecture_guard.sh" guard "$R"
BIN=
check "变异 25 被发现：字符串模板之后声明的类型没被收集，Names.A 被截成 Names" out_lacks "→ com.saschl.cameragps.ui.Names.A"
R=$(r1_sample mut-newline-import "import" "com.saschl.cameragps.ui.Receipt")
check "变异 26 改动了守卫（import 之后另起一行不再报错）" \
  mutate "$TMP/mut26" 's/        if token_logic != after_logic or not is_identifier(token):/        if not is_identifier(token):/'
BIN="$TMP/mut26/architecture_guard.sh" guard "$R"
BIN=
check "变异 26 被发现：关键字后换行的写坏 import 不再报扫描错误" mutation_caught_without 2 "import 无法解析"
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

kt "$R" "$APP_MAIN/ui/Names.kt" com.saschl.cameragps.ui "interface I" 'class Lazy : I by lazy { Impl() } { class `A B` }' \
  "class Impl : I"
kt "$R" "$SVC" com.saschl.cameragps.service 'val x: com.saschl.cameragps.ui.Lazy.`A B`? = null'
guard "$R"
check "委托表达式的尾随 lambda 不是类体：Lazy 的嵌套类型照常登记" rc_out 1 'R1 app/src/main/java/com/saschl/cameragps/service/Svc.kt:2 → com.saschl.cameragps.ui.Lazy.`A B`'
check "变异 33 改动了守卫（委托表达式里的尾随 lambda 被当成类体）" \
  mutate "$TMP/mut33" 's/if not allow_trailing_brace and not continues_expression(tokens, after):/if True:/'
BIN="$TMP/mut33/architecture_guard.sh" guard "$R"
BIN=
check "变异 33 被发现：Lazy 的嵌套类型不再登记成 Lazy.\`A B\`" \
  out_lacks 'R1 app/src/main/java/com/saschl/cameragps/service/Svc.kt:2 → com.saschl.cameragps.ui.Lazy.`A B`'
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
SHA=$(git -C "$TMP/other-repo" rev-parse HEAD)
git -C "$R" update-index --add --cacheinfo "160000,$SHA,$GITLINK"
guard "$R"
check "变异 50 的正例：索引里的子模块被拒绝" rc_err 2 "工作区的 $GITLINK：受管源集里有子模块（gitlink）"
check "变异 50 改动了守卫（工作区入口不再按索引核对条目模式）" \
  mutate "$TMP/mut50" 's/if mode not in FILE_MODES and locate(path) is not None:/if False:/'
BIN="$TMP/mut50/architecture_guard.sh" guard "$R"
BIN=
check "变异 50 被发现：没检出的子模块被静默跳过" rc_out 0 "$PASS"
echo "场景 18：R7 声明形态、包互斥与保留根布局（D-041）"
DBGPKG=com.saschl.cameragps.debug
hits_at() { # hits_at <文件> <目标> <行号>…：这些行都登记为指向 <目标> 的 R7
  local f=$1 t=$2
  shift 2
  local n
  for n in "$@"; do
    grep -qF -- "R7 $f:$n → $t" "$TMP/out" || return 1
  done
}
R7_COUNT() { # R7_COUNT <条数>：输出里的 R7 行恰好 <条数> 条
  [ "$(grep -c '^R7 ' "$TMP/out")" -eq "$1" ]
}
# —— 声明形态（调试保留子包 + 显式导入 / 全限定名）——
USE=$APP_MAIN/prod/UseDecl.kt
R=$(new_repo s18-decl)
kt "$R" "$DBG" "$DBGP" "class Plain" "object Singleton" "interface Contract" "typealias Alias = Plain" \
  "class Outer {" "    class Nested" "    companion object {" "        const val TAG = 1" "    }" "}" \
  "fun topLevel()" "val topProp = 1" "var topVar = 2"
kt "$R" "$USE" com.saschl.cameragps.prod "import $DBGP.Plain" "import $DBGP.Singleton" "import $DBGP.Contract" \
  "import $DBGP.Alias" "import $DBGP.Outer" "import $DBGP.Outer.Nested" "import $DBGP.Outer.Companion" \
  "import $DBGP.Outer.Companion.TAG" "import $DBGP.topLevel" "import $DBGP.topProp" "import $DBGP.topVar" \
  "val a = $DBGP.Plain()" "val b = $DBGP.Singleton" "val c: $DBGP.Contract? = null" "val d: $DBGP.Alias? = null" \
  "val e = $DBGP.Outer.Nested()" "val f = $DBGP.Outer.Companion.TAG" "val g = $DBGP.topLevel()" \
  "val h = $DBGP.topProp" "val i = $DBGP.topVar" "val j = $DBGP.Plain::class"
guard "$R"
check "声明形态：类 / 对象 / 接口 / 类型别名的导入与全限定名各命中一次" rc_out 1 "FAIL (基线外 21 处，过期键 0 条)"
check "类 Plain：导入（第 2 行）、全限定名（第 13 行）与 ::class 引用（第 22 行）" hits_at "$USE" "$DBGP.Plain" 2 13 22
check "对象 Singleton：导入（3）与全限定名（14）" hits_at "$USE" "$DBGP.Singleton" 3 14
check "接口 Contract：导入（4）与类型位置的全限定名（15）" hits_at "$USE" "$DBGP.Contract" 4 15
check "类型别名 Alias：导入（5）与类型位置的全限定名（16）" hits_at "$USE" "$DBGP.Alias" 5 16
check "类 Outer：导入（6）" hits_at "$USE" "$DBGP.Outer" 6
check "嵌套类型与 companion 按写出的路径登记：Outer.Nested（7、17）、Outer.Companion（8）、Outer.Companion.TAG（9、18）" \
  bash -c 'grep -qF "R7 $1:7 → $2.Outer.Nested" "$3" && grep -qF "R7 $1:17 → $2.Outer.Nested" "$3" && grep -qF "R7 $1:8 → $2.Outer.Companion" "$3" && grep -qF "R7 $1:9 → $2.Outer.Companion.TAG" "$3" && grep -qF "R7 $1:18 → $2.Outer.Companion.TAG" "$3"' _ "$USE" "$DBGP" "$TMP/out"
check "顶层函数 topLevel：导入（10）与全限定调用（19）" hits_at "$USE" "$DBGP.topLevel" 10 19
check "顶层属性 topProp / topVar：导入（11、12）与全限定名（20、21）" hits_at "$USE" "$DBGP.topProp" 11 20
check "顶层属性 topVar：导入（12）与全限定名（21）" hits_at "$USE" "$DBGP.topVar" 12 21
check "声明形态：合计 21 处，没有别的 R7" R7_COUNT 21
# —— 混包夹具（D-041：调试文件声明应用根包，同时触发包互斥与保留根布局违规，非保留根导入不报 R7）——
R=$(new_repo s18-mixed)
kt "$R" "$DBG" com.saschl.cameragps "private fun hidden() {}" "private val secret = 1" "val c = String::class to 1" \
  "fun make() = object : Runnable { override fun run() {} }" "fun helper() { class Local }" \
  "class Visible { fun member() {} }" "fun visibleFn() {}" "val visibleProp = 1"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.hidden" "import com.saschl.cameragps.secret" \
  "import com.saschl.cameragps.Local" "import com.saschl.cameragps.member" "import com.saschl.cameragps.Visible" \
  "import com.saschl.cameragps.visibleFn" "import com.saschl.cameragps.visibleProp" "import com.saschl.cameragps.to"
guard "$R"
check "混包夹具：包互斥 LAYOUT app: 与保留根 LAYOUT root: 同时拒收，非保留根导入不产生 R7" \
  bash -c '[ "$1" -eq 1 ] && grep -qF "LAYOUT app: com.saschl.cameragps app/src/main/java/com/saschl/cameragps/AppServices.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt" "$2" && grep -qF "LAYOUT root: app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt package com.saschl.cameragps" "$2" && ! grep -q "^R7 " "$2"' _ "$RC" "$TMP/out"
check "非保留根的导入均不报 R7" \
  bash -c '! grep -E "→ com\.saschl\.cameragps\.(hidden|secret|Local|String|Runnable|to|member|Visible|visibleFn|visibleProp)$" "$1"' _ "$TMP/out"
R=$(new_repo s18-mixed-star)
kt "$R" "$DBG" com.saschl.cameragps "val debugFlag = 1"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import com.saschl.cameragps.*" "val own = 1"
guard "$R"
check "混包夹具：星号导入自己所在的共有包不产生 R7，混包与越根布局由 LAYOUT 拒绝" \
  bash -c '[ "$1" -eq 1 ] && grep -qF "LAYOUT app: com.saschl.cameragps app/src/main/java/com/saschl/cameragps/AppServices.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt" "$2" && ! grep -q "^R7 " "$2"' _ "$RC" "$TMP/out"
# —— 包互斥的红绿对照 ——
R=$(new_repo mutex-app)
register "$R"
kt "$R" "$APP_MAIN/ui/panel/Panel.kt" com.saschl.cameragps.debug.ui "class Panel"
kt "$R" "$DBG" com.saschl.cameragps.debug.ui "object Panel"
guard "$R"
check "包互斥（app）：main 与 debug 同在 com.saschl.cameragps.debug.ui → 退出 1，列出两侧见证文件" rc_out 1 "LAYOUT app: com.saschl.cameragps.debug.ui app/src/main/java/com/saschl/cameragps/ui/panel/Panel.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
check "包互斥：失败原因写明冲突包的个数" out_has "包互斥：app/src/debug 与生产源集声明了 1 个同名的包"
check "包互斥：LAYOUT 行是第一行输出" bash -c '[ "$(head -n 1 "$1")" = "$2" ]' _ "$TMP/out" "LAYOUT app: com.saschl.cameragps.debug.ui app/src/main/java/com/saschl/cameragps/ui/panel/Panel.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
cp "$R/$BASE" "$TMP/base-before"
guard "$R" --update-baseline
check "包互斥不进基线：--update-baseline 同样拒绝" rc_is 1
check "包互斥不进基线：基线文件字节不变" cmp -s "$TMP/base-before" "$R/$BASE"
guard "$R" --init-baseline
check "包互斥不进基线：--init-baseline 也拒绝" rc_is 1
check "包互斥不进基线：--init-baseline 不改写已有基线" cmp -s "$TMP/base-before" "$R/$BASE"
R=$(new_repo mutex-init)
kt "$R" "$APP_MAIN/ui/panel/Panel.kt" "$DBGPKG" "class Panel"
guard "$R" --init-baseline
check "包互斥不进基线：没有基线的仓库 --init-baseline 拒绝且不创建基线" bash -c '[ "$1" -eq 1 ] && [ ! -e "$2/$3" ]' _ "$RC" "$R" "$BASE"
R=$(new_repo mutex-two)
kt "$R" "$APP_MAIN/ui/panel/Panel.kt" com.saschl.cameragps.debug.ui "class Panel"
kt "$R" "$DBG" com.saschl.cameragps.debug.ui "object Panel"
kt "$R" "$APP_DEBUG/kit/Other.kt" com.saschl.cameragps.ui.preview.kit "object Other"
kt "$R" "$APP_MAIN/other/Other.kt" com.saschl.cameragps.ui.preview.kit "object Other"
guard "$R"
check "两个冲突包各一行，按包名排序；同一侧有两个文件时取排序最前的那个" \
  bash -c '[ "$(grep -c "^LAYOUT app: " "$1")" -eq 2 ] && diff -u <(printf "%s\n" "$2" "$3") <(grep "^LAYOUT app: " "$1")' _ "$TMP/out" \
  "LAYOUT app: com.saschl.cameragps.debug.ui app/src/main/java/com/saschl/cameragps/ui/panel/Panel.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt" \
  "LAYOUT app: com.saschl.cameragps.ui.preview.kit app/src/main/java/com/saschl/cameragps/other/Other.kt ↔ app/src/debug/java/com/saschl/cameragps/kit/Other.kt"
check "两个冲突包：个数是 2" out_has "声明了 2 个同名的包"
R=$(new_repo mutex-lib)
kt "$R" "$LIB_CM/debugkit/Prod.kt" com.sasch.cameragps.sharednew.debugkit "class Probe"
guard "$R"
check "公共库的包没有与 debug 撞包时通过" rc_out 0 "$PASS"
kt "$R" "$DBG" com.sasch.cameragps.sharednew.debugkit "object Probe"
guard "$R"
check "包互斥（commonMain）：debug 声明了公共库的包 → 退出 1，见证文件是 commonMain 的那一个" rc_out 1 "LAYOUT app: com.sasch.cameragps.sharednew.debugkit sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/debugkit/Prod.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
rm "$R/$LIB_CM/debugkit/Prod.kt"
kt "$R" "$LIB_AM/debugkit/Prod.android.kt" com.sasch.cameragps.sharednew.debugkit "class Probe"
guard "$R"
check "包互斥（androidMain）：撞包的是 androidMain 时见证文件换成它的" rc_out 1 "LAYOUT app: com.sasch.cameragps.sharednew.debugkit sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/debugkit/Prod.android.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
R=$(new_repo mutex-ref)
kt "$R" "$APP_MAIN/ui/panel/Panel.kt" com.saschl.cameragps.debug.ui "class Panel"
kt "$R" "$DBG" com.saschl.cameragps.debug.ui "object Panel"
commit "$R" mixed
rm "$R/$APP_MAIN/ui/panel/Panel.kt"
guard "$R"
check "包互斥（工作区）：冲突只在历史提交里、工作树已分开 → 通过" rc_out 0 "$PASS"
guard "$R" --git-ref HEAD
check "包互斥（--git-ref）：只存在于那个提交里的混包同样被拒" rc_out_err 1 "LAYOUT app: com.saschl.cameragps.debug.ui app/src/main/java/com/saschl/cameragps/ui/panel/Panel.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt" "（HEAD）"
R=$(new_repo mutex-test)
kt "$R" app/src/test/java/com/saschl/cameragps/debug/RuntimeOverridesTest.kt "$DBGPKG" "class RuntimeOverridesTest"
guard "$R"
check "测试源集不受管：app/src/test 与 debug 同包不报" rc_out 0 "$PASS"
R=$(new_repo mutex-expect)
kt "$R" "$LIB_CM/platform/Expect.kt" com.sasch.cameragps.sharednew.platform "expect fun platformName(): String"
kt "$R" "$LIB_AM/platform/Expect.android.kt" com.sasch.cameragps.sharednew.platform 'actual fun platformName(): String = "android"'
guard "$R"
check "commonMain 与 androidMain 同包（expect / actual）合法，不算冲突" rc_out 0 "$PASS"
R=$(new_repo rebind)
kt "$R" "$DBG" com.saschl.cameragps.decision "fun pick(x: Int) = 1"
kt "$R" "$APP_MAIN/decision/Pick.kt" com.saschl.cameragps.decision "fun pick(x: Number) = 2" "val chosen = pick(1)"
guard "$R"
check "双成功改绑（混包形态）：main 的 pick(Number) 与 debug 的 pick(Int) 同包 → 包互斥拒绝，两个文件都点名" rc_out 1 "LAYOUT app: com.saschl.cameragps.decision app/src/main/java/com/saschl/cameragps/decision/Pick.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt"
kt "$R" "$DBG" "$DBGP.decision" "fun pick(x: Int) = 1"
guard "$R"
check "双成功改绑（分包对照）：各在各的包、main 调自己的 pick → 通过（重载选择交给编译器）" rc_out 0 "$PASS"
kt "$R" "$APP_MAIN/decision/Pick.kt" com.saschl.cameragps.decision "import $DBGP.decision.pick" "fun pick(x: Number) = 2" "val chosen = pick(1)"
guard "$R"
check "双成功改绑（分包 + 显式导入）：import 行由 R7 报出，不再解析重载" rc_out 1 "R7 $APP_MAIN/decision/Pick.kt:2 → $DBGP.decision.pick"
R=$(new_repo b57-alias-fqn)
kt "$R" "$DBG" "$DBGP" "object Types" "class Probe"
kt "$R" "$APP_MAIN/prod/UseB57.kt" com.saschl.cameragps.prod "import $DBGP.Types as Probe" "val byAlias: Probe? = null" \
  "val byName = $DBGP.Types" "val real: $DBGP.Probe? = null"
guard "$R"
check "B57：同名 as 别名的导入（第 2 行）与显式全限定名（第 4 行）都报，各记到 Types" hits_at "$APP_MAIN/prod/UseB57.kt" "$DBGP.Types" 2 4
check "B57：正文里的别名不是引用，全限定名 Probe（第 5 行）记到 Probe" hits_at "$APP_MAIN/prod/UseB57.kt" "$DBGP.Probe" 5
check "B57：合计 3 处" R7_COUNT 3
# —— 保留的变异（退役后仍然有效）——
# —— 原样保留（4e7f3d20 场景 18 的旧 2129–2206、2208–2255、2316–2325 行）：类头结构解析（含变异 55）、
#    基线写入拒绝 CR / BOM（含变异 57）、测试源集不受管 —— 以下逐字拷贝自旧脚本 ——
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
R=$(new_repo mut56-prefix)
commit "$R" clean
git -C "$R" rm -rq --cached app >/dev/null 2>&1 || true
rm -rf "$R/app"
git -C "$TMP/other-repo" rev-parse HEAD >/dev/null 2>&1 || { git init -q "$TMP/other-repo" && git -C "$TMP/other-repo" -c user.email=t@t -c user.name=t commit -q --allow-empty -m other; }
SHA=$(git -C "$TMP/other-repo" rev-parse HEAD)
git -C "$R" update-index --add --cacheinfo "160000,$SHA,app"
check "变异 56 改动了守卫（工作区不再检查 SOURCE_SET_PREFIXES）" \
  mutate "$TMP/mut56" 's/^        if path in SOURCE_SET_PREFIXES:$/        if False:/'
BIN="$TMP/mut56/architecture_guard.sh" guard "$R"
BIN=
check "变异 56 被发现：工作区 app 挂载子模块时退化成缺源集而不是点名 gitlink" err_lacks "工作区的 app：受管源集里有子模块"
R=$(new_repo mut123-try-eof)
kt "$R" "$DBG" "$DBGP" "fun debugProbe() {}" 'val eofCatch = try { 1 } finally {} catch (2)'
kt "$R" "$APP_MAIN/prod/UseProbe.kt" com.saschl.cameragps.prod "import $DBGP.debugProbe"
guard "$R"
check "try / finally {} / catch (2) 落在文件末尾：不崩溃，照常报出 R7" rc_out 1 "R7 $APP_MAIN/prod/UseProbe.kt:2 → $DBGP.debugProbe"
check "变异 123 改动了守卫（skip_try_body 在 finally {} 后继续循环且未核对 after_p < total）" \
  mutate "$TMP/mut123" \
  '/^def skip_try_body/,/^def /s/while index + 1 < total and tokens\[index\]\[0\] == "catch" and tokens\[index + 1\]\[0\] == "(":/while index + 1 < total and tokens[index][0] in ("catch", "finally"):/' \
  '/^def skip_try_body/,/^def /s/after_p = skip_balanced(tokens, index + 1, "(", ")")/after_p = skip_balanced(tokens, index + 1, "(", ")") if tokens[index + 1][0] == "(" else index + 1/' \
  '/^def skip_try_body/,/^def /s/if after_p >= total or tokens\[after_p\]\[0\] != "{":/if False:/' \
  '/^def skip_try_body/,/^def /s/index = skip_balanced(tokens, after_p, "{", "}")/index = skip_balanced(tokens, after_p, "{", "}") if tokens[after_p][0] == "{" else after_p/' \
  '/^def skip_try_body/,/^def /s/if index + 1 < total and tokens\[index\]\[0\] == "finally" and tokens\[index + 1\]\[0\] == "{":/if False:/'
BIN="$TMP/mut123/architecture_guard.sh" guard "$R"
BIN=
check "变异 123 被发现：try finally {} 末尾 catch (2) 触发 IndexError 退出 2" rc_err 2 "IndexError: list index out of range"
R=$(new_repo mut129-catch-eof)
kt "$R" "$DBG" "$DBGP" 'val unusedDebugSym = 1' 'val incomplete = try { 1 } catch (e: Exception) { 2 } catch (3)'
kt "$R" "$APP_MAIN/prod/UseProbe.kt" com.saschl.cameragps.prod "import $DBGP.unusedDebugSym"
guard "$R"
check "文件末尾未闭合的 catch (3)：不崩溃，照常报出 R7" rc_out 1 "R7 $APP_MAIN/prod/UseProbe.kt:2 → $DBGP.unusedDebugSym"
check "变异 129 改动了守卫（仅撤销 catch 循环里的 after_p >= total 越界检查）" \
  mutate "$TMP/mut129" \
  '/^def skip_try_body/,/^def /s/if after_p >= total or tokens\[after_p\]\[0\] != "{":/if tokens[after_p][0] != "{":/'
BIN="$TMP/mut129/architecture_guard.sh" guard "$R"
BIN=
check "变异 129 被发现：末尾 catch (3) 单独触发 IndexError 退出 2" rc_err 2 "IndexError: list index out of range"
# —— 新契约的变异：包互斥、保留根比对与「只看首个大写段」各有用例守住 ——
check "变异 101 改动了守卫（package_mutex 永远返回没有冲突）" \
  mutate "$TMP/mut101" 's/if package in witnesses\["production"\]\]/if False]/'
R=$(new_repo mut-mutex)
kt "$R" "$APP_MAIN/ui/panel/Panel.kt" com.saschl.cameragps.debug.ui "class Panel"
kt "$R" "$DBG" com.saschl.cameragps.debug.ui "object Panel"
BIN="$TMP/mut101/architecture_guard.sh" guard "$R"
BIN=
check "变异 101 被发现：工作区里的 app 混包不再输出包互斥 LAYOUT app:" out_lacks "LAYOUT app:"
commit "$R" mixed
rm "$R/$APP_MAIN/ui/panel/Panel.kt"
BIN="$TMP/mut101/architecture_guard.sh" guard "$R" --git-ref HEAD
BIN=
check "变异 101 被发现：只存在于提交里的混包不再输出包互斥 LAYOUT app:" out_lacks "LAYOUT app:"
check "变异 102 改动了守卫（删除保留根比对，R7 永不命中）" \
  mutate "$TMP/mut102" 's/if not in_debug_root(written):/if True:/'
R=$(new_repo mut-r7)
kt "$R" "$DBG" "$DBGP" "fun debugProbe() {}"
kt "$R" "$APP_MAIN/prod/UseProbe.kt" com.saschl.cameragps.prod "import $DBGP.debugProbe"
BIN="$TMP/mut102/architecture_guard.sh" guard "$R"
BIN=
check "变异 102 被发现：显式导入调试保留子树不再被 R7 拦下" rc_is 0
kt "$R" "$APP_MAIN/prod/UseProbe.kt" com.saschl.cameragps.prod "import $DBGP.*"
BIN="$TMP/mut102/architecture_guard.sh" guard "$R"
BIN=
check "变异 102 被发现：星号导入调试保留子树不再被 R7 拦下" rc_is 0
kt "$R" "$APP_MAIN/prod/UseProbe.kt" com.saschl.cameragps.prod "val call = $DBGP.debugProbe()"
BIN="$TMP/mut102/architecture_guard.sh" guard "$R"
BIN=
check "变异 102 被发现：全限定名引用调试保留子树不再被 R7 拦下" rc_is 0
check "变异 103 改动了守卫（R7 只看首个大写段截短的 target，不看写出的完整路径 full）" \
  mutate "$TMP/mut103" 's/written = target\[:-2\] if star else full/written = target[:-2] if star else target/'
R=$(new_repo mut-r7-upper)
kt "$R" "$APP_DEBUG/UpperDebug.kt" com.saschl.cameragps.debug.ReviewDebug "fun settings() = 0"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "val read = com.saschl.cameragps.debug.ReviewDebug.settings()"
BIN="$TMP/mut103/architecture_guard.sh" guard "$R"
BIN=
check "变异 103 被发现：大写段后的成员被截断，不再按写出路径登记 settings" out_lacks "→ com.saschl.cameragps.debug.ReviewDebug.settings"
check "变异 104 改动了守卫（DEBUG_ROOTS 丢掉 ui.preview 第二个保留根）" \
  mutate "$TMP/mut104" 's/(APP_PACKAGE + ".debug", APP_PACKAGE + ".ui.preview")/(APP_PACKAGE + ".debug",)/'
R=$(new_repo mut-r7-preview)
kt "$R" "$PREVIEW" "$PREVIEW_PKG"
kt "$R" "$APP_MAIN/AppServices.kt" com.saschl.cameragps "import $PREVIEW_PKG.GlassComponentsPreview"
BIN="$TMP/mut104/architecture_guard.sh" guard "$R"
BIN=
check "变异 104 被发现：ui.preview 调试文件被当成越界布局（LAYOUT root:）" rc_out 1 "LAYOUT root: $PREVIEW"
echo "architecture_guard_test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
