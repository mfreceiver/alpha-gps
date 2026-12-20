#!/usr/bin/env bash
# ui_motion_guard.sh 精简自测：离线最小骨架，由 scripts/verify_ui.sh 无参调用。
# 覆盖：每类被禁写法检出、豁免/合法写法通过、--strict 基线一致性一正一反、真实仓库通过。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
GUARD=$HERE/ui_motion_guard.sh
TMP=$(mktemp -d) || exit 2
trap 'rm -rf -- "$TMP"' EXIT

SHARED=sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew
APP_UI=app/src/main/java/com/saschl/cameragps/ui
DEBUG_UI=app/src/debug/java/com/saschl/cameragps/ui
ANDROID=sharednew/src/androidMain/kotlin
FIXTURE=$SHARED/ui/Legacy.kt
BASELINE=docs/ui-motion-guard-baseline.txt
PASS=0; FAILED=0; RC=0

check() { local d=$1; shift; if "$@"; then PASS=$((PASS+1)); echo "ok   - $d"; else FAILED=$((FAILED+1)); echo "FAIL - $d (rc=$RC)"; cat "$TMP/err"; fi; }
guard() {
  local root=$1; shift
  UI_MOTION_GUARD_ROOT=$root UI_MOTION_GUARD_BASELINE=$root/$BASELINE "$GUARD" "$@" >"$TMP/out" 2>"$TMP/err"
  RC=$?
}

guard "$HERE/.."; check "真实仓库默认模式通过" test "$RC" -eq 0

R=$TMP/repo
mkdir -p "$R/$SHARED/ui/theme" "$R/$SHARED/ui/components/motion" "$R/$APP_UI" "$R/$DEBUG_UI" "$R/$ANDROID" "$R/docs"
printf '# empty\n' >"$R/$BASELINE"

# 每类被禁写法各一条检出：动画曲线/spec、布局动画、页面裸动效/隐式过渡、隐式 spring
for snippet in \
  'tween(120)' 'spring(stiffness = 1f)' 'CubicBezierEasing(0.4f, 0f, 0.2f, 1f)' \
  'keyframes { durationMillis = 30 }' 'snap()' \
  'Modifier.animateContentSize()' 'expandVertically()' 'shrinkVertically()' \
  'Animatable<Float>(0f)' 'AnimatedVisibility(visible = true) {}' 'Crossfade(state) {}' \
  'fadeIn()' 'slideOut { it }'; do
  printf 'package x\nfun f() { %s }\n' "$snippet" >"$R/$FIXTURE"
  guard "$R" --strict; check "拦截被禁写法：$snippet" test "$RC" -eq 1
done

printf 'package x\nval a = animateFloatAsState(0f)\n' >"$R/$FIXTURE"
guard "$R" --strict; check "拦截隐式 spring：animateFloatAsState 缺 animationSpec" test "$RC" -eq 1

# 合法写法：豁免 token/动效原语文件、注释/字符串/显式 spec 不误报
printf 'val spec = tween(120)\n' >"$R/$SHARED/ui/theme/MotionTokens.kt"
printf 'val spec = tween(120)\n' >"$R/$SHARED/ui/components/motion/AlphaMotion.kt"
cat >"$R/$FIXTURE" <<'KT'
package x
fun page() {
  // tween(120); AnimatedVisibility(true) {}
  val s = "spring(1f); fadeIn()"
  val a = animateFloatAsState(0f, animationSpec = spec())
  AnimatedVisibility(true, enter = fadeIn(spec()), exit = fadeOut(spec())) {}
}
KT
guard "$R" --strict; check "豁免文件、注释字符串与显式 spec 通过 --strict" test "$RC" -eq 0

# --strict 基线一致性：一正一反
printf 'val existing = tween(120)\n' >"$R/$FIXTURE"
printf '2 %s\n' "$FIXTURE" >"$R/$BASELINE"
guard "$R" --strict; check "--strict 反例：基线计数高于现状被拒" test "$RC" -eq 1
printf '1 %s\n' "$FIXTURE" >"$R/$BASELINE"
guard "$R" --strict; check "--strict 正例：基线计数与现状一致通过" test "$RC" -eq 0

# 扫描到 0 个受管文件视为失败（退出码 2），不因「没有可扫对象」而通过
E=$TMP/empty; mkdir -p "$E/$SHARED/ui/theme" "$E/$SHARED/ui/components/motion" "$E/$APP_UI" "$E/$DEBUG_UI" "$E/$ANDROID" "$E/docs"
guard "$E" --strict; check "空目录 → 退出码 2（扫描了 0 个文件）" bash -c '[ "$1" -eq 2 ] && grep -q "扫描了 0 个文件" "$2"' _ "$RC" "$TMP/err"

echo "ui_motion_guard_test: $PASS passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
