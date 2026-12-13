#!/usr/bin/env bash
# 架构守卫（方案 F-A07）：按源集、Kotlin package 与引用目标检查依赖方向，并要求调试源集与生产源集的包互斥。
# 规则一条命中输出一行「<规则 ID> <源集>/<文件路径>:<行号> → <目标完整限定符>」，一条命中只记第一条符合的规则：
#   R1 应用的 service 包         → 应用的 ui 包、公共库的 ui 包
#   R2 公共库的 remote/wifi 包    → 公共库的 bluetooth、公共库的 ui 包、界面框架 androidx.compose、应用
#   R3 公共库的 bluetooth 包      → 公共库的 remote/wifi
#   R4 公共库（全部）             → 应用
#   R5 公共库                    → android. / java. / javax.（androidMain 源集与 *.android.kt 不计）
#   R6 应用的 ui 包               → android.bluetooth、android.companion
#   R7 应用的 main 源集、公共库    → 调试保留根（com.saschl.cameragps.debug、com.saschl.cameragps.ui.preview）；
#                                    只对写出的路径做完整词段比对：显式导入（含 as 别名）、星号导入（登记包路径，
#                                    不带 .*）与全限定名。不解析绑定、不推断包归属（D-041）
#
# 保留根布局（D-041，先于其它检查）：app/src/debug 的文件必须声明保留根内的包；生产源集（app/src/main、
# sharednew/src/commonMain、sharednew/src/androidMain）不得声明保留根内的包。违反时每个文件输出一行
# 「LAYOUT root: <源集>/<文件> package <包>（<说明>）」并以退出码 1 结束，布局违规不进基线（--init-baseline /
# --update-baseline 拒绝）。
# 包互斥：app/src/debug 里声明的包不得出现在 app/src/main、sharednew/src/commonMain、sharednew/src/androidMain 里
# （commonMain 与 androidMain 同包是 expect / actual，合法）。有冲突时每个包输出一行
# 「LAYOUT app: <包> <生产侧文件> ↔ app/src/debug/<文件>」并以退出码 1 结束。包互斥成立时生产文件只能经显式导入或
# 全限定名引用到调试专属符号，R7 只做词法检查，不解析绑定与类型。
# 只读 Kotlin：扫描 app/src/main、app/src/debug、sharednew/src/commonMain、sharednew/src/androidMain 里被 git 跟踪
# 或新建（未被忽略）的 *.kt，读 package、import（含 as 别名、* 星号）和代码里的全限定名（含字符串模板里），
# 不读注释与字符串。声明按轻量结构解析（嵌套类型、companion、顶层函数与属性）。这四个源集里出现 *.java 时直接报错
# （守卫不认识 Java，不静默跳过）；出现符号链接或子模块（gitlink）时同样直接报错，既不跟随也不跳过。源码统一按
# 严格 UTF-8 解码（去掉开头的 BOM），CR、CRLF 规范成 LF，工作区与 --git-ref 读到的行号一致。
# 基线 docs/architecture-guard-baseline.txt，每行「规则 ID | 源集 | 文件路径 | 目标完整限定符 | 次数」：
#   - 出现新键或次数增长 → 失败；基线里的键只允许删除或下调次数。
#   - 基线相对 HEAD 里已提交的版本按单键锁定额度：手改基线放行新越界、删减旧键换到已有键或新文件（疑似挪用）
#     同样拒绝，只有核对得上的整文件原样改名才放行并逐条打印。
#   - 基线只按 \n 拆行，每一行都要能原样读回同一组键：写不进基线的源码路径（含 | 、反斜杠、控制字符、
#     Unicode 行分隔符、首尾空白）在扫描入口就拒绝；写基线之前先断言新内容能原样读回，否则不写。
#   - 基线固定只认仓库根下的 docs/architecture-guard-baseline.txt；换路径、路径上有符号链接，或 HEAD 里的 docs
#     与基线不是普通的目录与文件（符号链接、子模块等），或 HEAD 里没有基线（含提交删除）时 --strict 与
#     --update-baseline 拒绝，初始登记走 --init-baseline。
# 选项：
#   --strict           另要求基线与当前扫描一致（已修好的键要同步删除或下调）
#   --update-baseline  只做差集和减计数（注释行原样保留）；有新键、次数增长或疑似挪用时拒绝并且不写文件
#   --init-baseline    初始登记：把当前全部命中写成基线；只在 HEAD 里没有（也从未有过）基线、工作区也没有这个文件时可用
#   --git-ref <提交>    读那个提交里的源码（不检出），用于复核历史版本；不能与 --update-baseline、--init-baseline 同用
# 环境变量：ARCHITECTURE_GUARD_ROOT（仓库根，默认脚本上级目录；自测用）、
#           ARCHITECTURE_GUARD_BASELINE（默认 <根>/docs/architecture-guard-baseline.txt；必须解析到同一固定文件）。
# 退出码：0 通过；1 违规（包互斥、基线外、严格模式下的过期键、基线相对 HEAD 只增不减、疑似挪用、拒绝更新）；
#         2 用法 / 配置 / 扫描错误（含基线不在固定位置、HEAD 里没有基线、受管源集里有 Java 源码、符号链接或子模块、
#            源码不是 UTF-8、源码路径写不进基线）。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)

for arg in "$@"; do
  case $arg in
    -h|--help) sed -n '2,40p' "$0"; exit 0 ;;
  esac
done
if ! command -v python3 >/dev/null 2>&1; then
  echo "architecture-guard: 需要 python3（仅标准库）" >&2
  exit 2
fi
exec python3 "$HERE/architecture_guard.py" "$@"
