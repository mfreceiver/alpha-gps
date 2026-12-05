#!/usr/bin/env bash
# UI 样式守卫（0.3.0 B0）：UI 代码不得绕过主题 token 硬编码字号/颜色。
#
# 扫描范围（*.kt）：
#   sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/
#   app/src/main/java/com/saschl/cameragps/ui/
#   app/src/debug 的 UI 文件
#   app 和 sharednew 生产源码其它目录中含 @Composable 的文件
# 豁免：token 文件目录 sharednew/.../ui/theme/（Type.kt / Color.kt / Glass.kt …，唯一允许写色值与字号的地方）。
# 违规按行计数。检查硬编码排版和色值、受限控件与业务 UI 的颜色别名。
#
# 基线：docs/ui-style-guard-baseline.txt，每行 "<违规行数> <相对路径>"（# 开头为注释）。
#   - 不在基线里的文件：必须 0 违规；
#   - 基线里的文件：违规数只能 ≤ 基线值（迁移后应同步下调/删除该行）；
#   - 基线行对应文件已 0 违规或已删除：提示可清理（严格模式要求清理）。
# 选项：
#   --strict           额外要求基线与当前计数一致（已修复的条目需同步下调/删除）
#   --update-baseline  按当前扫描结果重写基线（仅限迁移后下调；脚本拒绝使任何文件计数上升）
#   --list             打印当前所有违规行
# 环境变量：UI_STYLE_GUARD_ROOT（仓库根，默认脚本上级目录；自测用）、
#           UI_STYLE_GUARD_BASELINE（基线路径，默认 $ROOT/docs/ui-style-guard-baseline.txt）。
# 退出码：0 通过；1 违规；2 用法/配置/扫描错误（根或扫描目录缺失、受管文件为 0、扫描出错）。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
ROOT=${UI_STYLE_GUARD_ROOT:-$(cd "$HERE/.." && pwd)}
BASELINE=${UI_STYLE_GUARD_BASELINE:-$ROOT/docs/ui-style-guard-baseline.txt}

SCAN_DIRS=(
  "sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui"
  "app/src/main/java/com/saschl/cameragps/ui"
)
COMPOSABLE_DIRS=(
  "sharednew/src/commonMain/kotlin"
  "sharednew/src/androidMain/kotlin"
  "app/src/main/java"
  "app/src/debug"
)
EXEMPT_PREFIX="sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/"
PATTERN='\bfontSize =|\bMaterialTheme \. typography\b|\bColor \. White\b|\bColor \( (color = )?0[xX][0-9a-fA-F]|\bColor \. Black\b|\. sp\b|\bletterSpacing\b|\blineHeight =|(?<!AlphaType \. Title )(?<!AlphaType \. Heading )(?<!AlphaType \. Body )(?<!AlphaType \. Label )(?<!AlphaType \. Caption )(?<!AlphaType \. Tag )(?<!AlphaType \. Mono )\. lineHeight\b'

STRICT=0; UPDATE=0; LIST=0
for arg in "$@"; do
  case $arg in
    --strict) STRICT=1 ;;
    --update-baseline) UPDATE=1 ;;
    --list) LIST=1 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    *) echo "ui_style_guard: 未知参数 $arg" >&2; exit 2 ;;
  esac
done

# 扫描必须真实发生：根或任一扫描目录缺失、受管文件为 0、扫描出错（如文件不可读）都是
# 配置/扫描错误（rc=2），不能当作"无违规"放行。带 "# mut:" 标记的行由自测做删行变异验证。
if [ ! -d "$ROOT" ]; then echo "ui_style_guard: 仓库根不是目录：$ROOT" >&2; exit 2; fi # mut:root
for dir in "${SCAN_DIRS[@]}" "${COMPOSABLE_DIRS[@]}"; do
  if [ ! -d "$ROOT/$dir" ]; then echo "ui_style_guard: 扫描目录缺失：$ROOT/$dir" >&2; exit 2; fi # mut:dirs
done

# UI 目录全部受管。其它生产目录只加入带 @Composable 的文件，避免扩展到非 UI 代码。
if ! LISTED=$(cd "$ROOT" && find "${COMPOSABLE_DIRS[@]}" -type f -name '*.kt' -print | LC_ALL=C sort); then
  echo "ui_style_guard: 列举生产源码失败" >&2; exit 2
fi
FILES=()
OTHER=()
while IFS= read -r f; do
  [ -n "$f" ] || continue
  case $f in
    "$EXEMPT_PREFIX"*) continue ;;
    "${SCAN_DIRS[0]}/"*|"${SCAN_DIRS[1]}/"*|app/src/debug/java/com/saschl/cameragps/ui/*|app/src/debug/kotlin/com/saschl/cameragps/ui/*) FILES+=("$f") ;;
    *) OTHER+=("$f") ;;
  esac
done <<< "$LISTED"
if [ "${#OTHER[@]}" -gt 0 ]; then
  COMPOSABLES=$(cd "$ROOT" && grep -lE -e '(^|[[:space:]])@(androidx\.compose\.runtime\.)?Composable([[:space:](]|$)' -- "${OTHER[@]}" < /dev/null)
  COMPOSABLE_RC=$?
  if [ "$COMPOSABLE_RC" -gt 1 ]; then
    echo "ui_style_guard: grep 检查 @Composable 出错（rc=$COMPOSABLE_RC）" >&2; exit 2
  fi
  while IFS= read -r f; do
    [ -n "$f" ] && FILES+=("$f")
  done <<< "$COMPOSABLES"
fi
SCANNED=${#FILES[@]}
if [ "$SCANNED" -eq 0 ]; then echo "ui_style_guard: 扫描了 0 个文件（$ROOT 下没有受管的 *.kt），视为失败" >&2; exit 2; fi # mut:zero

# 当前违规行 "<path>:<line>:<text>"，共用动效守卫的 Kotlin 词法分析器。
HITS=$(cd "$ROOT" && "$HERE/ui_motion_guard.sh" --scan-style "$PATTERN" "${FILES[@]}")
SCAN_RC=$?
if [ "$SCAN_RC" -ne 0 ]; then echo "ui_style_guard: 样式扫描出错（rc=$SCAN_RC），结果不可信" >&2; exit 2; fi # mut:scan
if [ "$LIST" -eq 1 ] && [ -n "$HITS" ]; then printf '%s\n' "$HITS"; fi
CURRENT=$(printf '%s\n' "$HITS" | sed -n 's/^\([^:]*\):.*/\1/p' | sort | uniq -c | awk '{print $1" "$2}')

declare -A BASE=()
if [ -f "$BASELINE" ]; then
  while read -r count path rest; do
    case $count in ''|'#'*) continue ;; esac
    if ! [[ $count =~ ^[0-9]+$ ]] || [ -z "$path" ] || [ -n "${rest:-}" ]; then
      echo "ui_style_guard: 基线格式错误：'$count $path ${rest:-}'" >&2; exit 2
    fi
    BASE[$path]=$count
  done < "$BASELINE"
fi

declare -A CUR=()
while read -r count path; do
  [ -n "${count:-}" ] || continue
  CUR[$path]=$count
done <<< "$CURRENT"

FAIL=0
BOOTSTRAP=0
if [ "$UPDATE" -eq 1 ] && [ ! -f "$BASELINE" ]; then BOOTSTRAP=1; fi
for path in "${!CUR[@]}"; do
  [ "$BOOTSTRAP" -eq 1 ] && continue
  n=${CUR[$path]}
  if [ -z "${BASE[$path]+x}" ]; then
    echo "FAIL ui-style: $path 新增 $n 处样式违规（不在基线中，必须为 0）" >&2
    FAIL=1
  elif [ "$n" -gt "${BASE[$path]}" ]; then
    echo "FAIL ui-style: $path 违规 $n > 基线 ${BASE[$path]}（只允许下降）" >&2
    FAIL=1
  elif [ "$n" -lt "${BASE[$path]}" ]; then
    echo "note ui-style: $path 违规 $n < 基线 ${BASE[$path]}，请下调基线" >&2
    if [ "$STRICT" -eq 1 ] && [ "$UPDATE" -eq 0 ]; then FAIL=1; fi
  fi
done
for path in "${!BASE[@]}"; do
  if [ -z "${CUR[$path]+x}" ]; then
    echo "note ui-style: $path 已无违规（或已删除），请从基线移除" >&2
    if [ "$STRICT" -eq 1 ] && [ "$UPDATE" -eq 0 ]; then FAIL=1; fi
  fi
done

if [ "$UPDATE" -eq 1 ]; then
  # 首次建立基线（基线文件不存在）时允许把现状写入；之后只允许下降。
  if [ "$FAIL" -ne 0 ]; then
    echo "ui_style_guard: 存在新增/上升的违规，拒绝更新基线" >&2; exit 1
  fi
  {
    echo "# ui_style_guard.sh 基线：<违规行数> <路径>。只允许下降；迁移完一个文件就删掉它的行。"
    echo "# --strict 要求基线与当前计数一致，清零后移除对应文件条目。"
    [ -n "$CURRENT" ] && printf '%s\n' "$CURRENT" | sort -k2
  } > "$BASELINE"
  echo "ui_style_guard: 扫描了 $SCANNED 个文件，基线已更新（$(printf '%s\n' "$CURRENT" | grep -c . ) 个文件）"
  exit 0
fi

if [ "$FAIL" -ne 0 ]; then exit 1; fi
total=0; for path in "${!CUR[@]}"; do total=$((total + CUR[$path])); done
echo "ok ui-style: 扫描了 $SCANNED 个文件；${#CUR[@]} 个基线文件共 $total 处待迁移，无新增违规"
exit 0
