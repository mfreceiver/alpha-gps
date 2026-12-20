#!/usr/bin/env bash
# ui_style_guard.sh 精简自测：离线最小骨架，由 scripts/verify_ui.sh 无参调用。
# 覆盖：每类被禁写法检出、豁免/合法写法通过、--strict 基线一致性一正一反、真实仓库通过。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
GUARD=$HERE/ui_style_guard.sh
TMP=$(mktemp -d) || exit 2
trap 'rm -rf -- "$TMP"' EXIT

SN=sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew
APPUI=app/src/main/java/com/saschl/cameragps/ui
DEBUGUI=app/src/debug/java/com/saschl/cameragps/ui
BASE=docs/ui-style-guard-baseline.txt
PASS=0; FAILED=0; RC=0

check() { local d=$1; shift; if "$@"; then PASS=$((PASS+1)); echo "ok   - $d"; else FAILED=$((FAILED+1)); echo "FAIL - $d (rc=$RC)"; cat "$TMP/err"; fi; }
new_repo() {
  local r=$TMP/$1
  mkdir -p "$r/sharednew/src/androidMain/kotlin" "$r/$SN/ui/theme" "$r/$SN/ui/page" "$r/$APPUI" "$r/$DEBUGUI" "$r/docs"
  printf 'package x\nval Ok = AlphaType.Body\n' >"$r/$SN/ui/page/Clean.kt"
  printf 'package x\nval Hi = Color.White\n' >"$r/$SN/ui/theme/Tokens.kt"
  printf '# empty\n' >"$r/$BASE"
  echo "$r"
}
guard() { local r=$1; shift; UI_STYLE_GUARD_ROOT=$r "$GUARD" "$@" >"$TMP/out" 2>"$TMP/err" </dev/null; RC=$?; }

"$GUARD" >"$TMP/out" 2>"$TMP/err" </dev/null; RC=$?
check "真实仓库默认模式通过" test "$RC" -eq 0

# 每类被禁写法各一条检出：排版 / 字号 / 颜色字面量 / M3 控件 / 颜色别名
i=0
for snippet in \
  'Text("a", fontSize = custom)' \
  'val s = MaterialTheme.typography.bodyLarge' \
  'val c = Color.White' 'val c = Color.Black' 'val c = Color(0x80FFFFFF)' \
  'val d = 14.sp' 'val l = letterSpacing' 'val h = style.lineHeight' \
  'Button {}' 'val e = AlphaTheme.colors.error' 'val m = MaterialTheme.colorScheme.onSurface'; do
  i=$((i+1)); R=$(new_repo "bad$i")
  printf 'package x\n@Composable fun Screen() { %s }\n' "$snippet" >"$R/$SN/ui/page/Page.kt"
  guard "$R"; check "拦截被禁写法：$snippet" test "$RC" -eq 1
done

# 合法写法：token 目录豁免、注释/字符串/AlphaType 层级/普通属性不误报
R=$(new_repo ok)
printf 'package x\nval W = Color.White\nval S = TextStyle(fontSize = 22.sp)\n' >"$R/$SN/ui/theme/Glass.kt"
printf 'package x\n@Composable fun Screen() {\n  // Color.White; Button {}\n  val s = "Color(0xFF000000)"\n  val t = AlphaType.Label.lineHeight.toDp()\n  val r = Role.Button\n}\n' >"$R/$APPUI/Screen.kt"
guard "$R" --strict; check "合法写法与 ui/theme/ 豁免通过 --strict" test "$RC" -eq 0

# --strict 基线一致性：一正一反
R=$(new_repo strict)
printf 'package x\nval a = Color.White\n' >"$R/$SN/ui/page/Legacy.kt"
printf '2 %s\n' "$SN/ui/page/Legacy.kt" >"$R/$BASE"
guard "$R" --strict; check "--strict 反例：基线计数高于现状被拒" test "$RC" -eq 1
printf '1 %s\n' "$SN/ui/page/Legacy.kt" >"$R/$BASE"
guard "$R" --strict; check "--strict 正例：基线计数与现状一致通过" test "$RC" -eq 0

# 扫描到 0 个受管文件视为失败（退出码 2），不因「没有可扫对象」而通过
R=$(new_repo empty); find "$R" -type f -name '*.kt' -delete
guard "$R"; check "空目录 → 退出码 2（扫描了 0 个文件）" bash -c '[ "$1" -eq 2 ] && grep -q "扫描了 0 个文件" "$2"' _ "$RC" "$TMP/err"

echo "ui_style_guard_test: $PASS passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
