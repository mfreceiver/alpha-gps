#!/usr/bin/env bash
# Offline tests in disposable repository layouts.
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
PASS=0
FAILED=0

check() {
  local description=$1
  shift
  if "$@"; then
    PASS=$((PASS + 1))
    echo "ok   - $description"
  else
    FAILED=$((FAILED + 1))
    echo "FAIL - $description"
    cat "$TMP/out" "$TMP/err"
  fi
}

guard() {
  local root=$1
  shift
  UI_MOTION_GUARD_ROOT=$root UI_MOTION_GUARD_BASELINE=$root/$BASELINE \
    "$GUARD" "$@" >"$TMP/out" 2>"$TMP/err"
  RC=$?
}

rc_is() { test "$RC" -eq "$1"; }
error_has() { grep -qF -- "$1" "$TMP/err"; }
output_has() { grep -qF -- "$1" "$TMP/out"; }
baseline_has() { grep -qxF -- "$1" "$R/$BASELINE"; }

guard "$HERE/.."
check '真实仓库通过默认模式' rc_is 0

R=$TMP/repo
mkdir -p "$R/$SHARED/ui/theme" "$R/$SHARED/ui/components/motion" "$R/$APP_UI" "$R/$DEBUG_UI" "$R/$ANDROID" "$R/docs"
printf '# empty\n' > "$R/$BASELINE"
guard "$R" --strict
check '空扫描返回 2' rc_is 2
check '空扫描有诊断' error_has '扫描了 0 个文件'

printf 'package x\nval enabled = true\n' > "$R/$FIXTURE"
guard "$R" --strict
check '干净骨架通过严格模式' rc_is 0
rm -r "$R/$APP_UI"
guard "$R"
check 'UI 目录缺失返回 2' rc_is 2
check '报告缺失目录' error_has "$APP_UI"
mkdir -p "$R/$APP_UI"

cat > "$R/$FIXTURE" <<'KT'
package x
fun samples() {
    tween(120); tween(200)
    spring(stiffness = 1f)
    CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
    keyframes { durationMillis = 30 }
    snap(delayMillis = 10)
    Modifier.animateContentSize()
    expandVertically()
    shrinkVertically()
    tween /* split call */ <Float>
        (durationMillis = 120)
    androidx.compose.animation.core.spring
        (stiffness = 1f)
}
KT
guard "$R" --strict
check '严格模式拒绝 8 种写法' rc_is 1
for hit in '3:tween' '4:spring' '5:CubicBezierEasing' '6:keyframes' '7:snap' \
    '8:animateContentSize' '9:expandVertically' '10:shrinkVertically' '11:tween' '13:spring'; do
  check "报告违规文件和行：$hit" error_has "$FIXTURE:$hit"
done
check '同一行的两次调用分别计数' test "$(grep -cxF "$FIXTURE:3:tween" "$TMP/err")" -eq 2
check '跨行、类型参数及命名参数均计入总数' error_has '违规 11 > 基线 0'

cat > "$R/$FIXTURE" <<'KT'
package x
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
/** Historical example tween(220) and expandVertically(). */
// spring(120); snap()
/* tween(120) /* nested: keyframes {} */ shrinkVertically() */
val escaped = "\"spring(12)\" and /* and \${tween(120)}"
val raw = """
    animateContentSize(); CubicBezierEasing(0f, 0f, 0f, 0f)
"""
val quote = '"'
val template = "${"tween(120)"}"
val unrelated = longtween(120)
KT
guard "$R" --strict
check '跳过导入、嵌套注释、转义、原始字符串和模板里的字符串字面量' rc_is 0
printf '%s\n' 'val executable = "${tween(120)}"' >> "$R/$FIXTURE"
guard "$R" --strict
check '字符串模板内的可执行调用仍受管' rc_is 1
check '报告字符串模板内的调用行' error_has "$FIXTURE:14:tween"

printf 'val clean = true\n' > "$R/$FIXTURE"
for path in "$SHARED/ui/theme/MotionTokens.kt" "$SHARED/ui/components/motion/AlphaMotion.kt"; do
  printf 'val spec = tween(120)\n' > "$R/$path"
done
printf 'val nonUi = tween(120)\n' > "$R/$SHARED/Model.kt"
guard "$R" --strict
check '豁免 token 和列出的动效原语，普通非 UI 源文件不受管' rc_is 0
printf 'val spec = tween(120)\n' > "$R/$SHARED/ui/theme/Other.kt"
printf 'val spec = tween(120)\n' > "$R/$SHARED/ui/components/motion/Adapter.kt"
printf 'val spec = snap()\n' > "$R/$APP_UI/Other.kt"
printf '@androidx.compose.runtime.Composable\nfun Page() = spring()\n' > "$R/$ANDROID/Page.kt"
guard "$R" --strict
check '白名单外的 motion 文件受管' error_has 'motion/Adapter.kt:1:tween'
rm "$R/$SHARED/ui/components/motion/Adapter.kt"
check '其余 theme 文件受管' error_has 'theme/Other.kt:1:tween'
check 'app UI 文件受管' error_has 'ui/Other.kt:1:snap'
check 'UI 目录外的 @Composable 文件受管' error_has "$ANDROID/Page.kt:2:spring"
rm "$R/$SHARED/ui/theme/Other.kt" "$R/$APP_UI/Other.kt" "$R/$ANDROID/Page.kt"

rm "$R/$BASELINE"
printf 'val existing = tween(120) to tween(200)\n' > "$R/$FIXTURE"
guard "$R" --update-baseline
check '首次建立基线' rc_is 0
check '基线按出现次数记录' baseline_has "2 $FIXTURE"
guard "$R"
check '与基线相同可通过默认模式' rc_is 0
guard "$R" --strict
check '严格模式接受与扫描一致的基线' rc_is 0
printf 'val added = spring()\n' >> "$R/$FIXTURE"
guard "$R" --update-baseline
check '基线禁止上调' rc_is 1
check '拒绝上调后基线保留原计数' baseline_has "2 $FIXTURE"

printf 'val existing = tween(120)\n' > "$R/$FIXTURE"
printf 'val added = spring()\n' > "$R/$APP_UI/New.kt"
guard "$R" --update-baseline
check '禁止用另一文件的下降抵销新增违规' rc_is 1
rm "$R/$APP_UI/New.kt"
guard "$R" --update-baseline
check '允许下调基线' rc_is 0
check '基线写入下调后的计数' baseline_has "1 $FIXTURE"
printf 'val clean = true\n' > "$R/$FIXTURE"
guard "$R" --strict
check '严格模式要求清理过期基线' rc_is 1
guard "$R" --update-baseline
check '移除已清零文件' rc_is 0
guard "$R" --strict
check '清零后通过严格模式' rc_is 0

cat > "$R/$FIXTURE" <<'KT'
package x
import androidx.compose.animation.core.animateFloatAsState
val implicit = animateFloatAsState(0f)
val nestedNamed = animateDpAsState(
    targetValue = value(animationSpec = something),
    label = "animateDpAsState(0.dp)",
)
val explicitNamed = animateFloatAsState(
    targetValue = 0f, animationSpec = MotionTokens.spec(Pace.Short),
)
val explicitPositional = animateFloatAsState(if (a < 0) 0f else 1f, spec())
val implicitGeneric = animateValueAsState<Pair<Int, String>>(
    targetValue = target, typeConverter = converter, label = "sample",
)
val explicitGeneric = animateValueAsState(target, converter, spec())
val implicitConverter = animateValueAsState(make<Pair<Int, String>>(1, ""), converter)
val explicitWithLambda = animateFloatAsState(run { f(1, 2) }, spec()) { finished() }
val comparison = animateFloatAsState(if (a == b) 0f else 1f, label = "comparison")
KT
cp "$R/$BASELINE" "$TMP/baseline"
guard "$R" --strict --list-implicit-springs
check '严格模式把省略 animationSpec 的调用判为失败' rc_is 1
check '失败原因点名隐式 spring' error_has '--strict 要求没有省略 animationSpec 的 animate*AsState（仍有 5 处）'
for hit in '3:animateFloatAsState' '4:animateDpAsState' '12:animateValueAsState' '16:animateValueAsState' '18:animateFloatAsState'; do
  check "清单定位隐式 spring：$hit" output_has "$FIXTURE:$hit"
done
check '显式 spec、导入和字面量不出现在清单' test "$(grep -cF "$FIXTURE:" "$TMP/out")" -eq 5
guard "$R"
check '默认模式不因隐式 spring 失败' rc_is 0
check '统计隐式 spring 数量' output_has '隐式 spring 5 处'
guard "$R" --update-baseline
check '更新基线时也不计入隐式 spring' cmp -s "$R/$BASELINE" "$TMP/baseline"
guard "$R"
check '默认模式汇总隐式 spring 数量' output_has '隐式 spring 5 处'
check '默认模式不列明细' test "$(grep -cF "$FIXTURE:" "$TMP/out")" -eq 0

cat > "$R/$FIXTURE" <<'KT'
package x
import androidx.compose.animation.core.animate as animateFloat
import androidx.compose.animation.core.tween as eased
import androidx.compose.animation.AnimatedVisibility as Reveal
import androidx.compose.animation.core.Animatable as Driver
fun page() {
    Animatable<Float>(0f)
    animateFloat(0f, 1f, animationSpec = spec()) { _, _ -> }
    androidx.compose.animation.core.animate(0f, 1f) { _, _ -> }
    AnimatedVisibility(visible = true) {}
    AnimatedVisibility(visible = true, enter = fadeIn(spec())) {}
    Reveal(visible = true) {}
    Reveal(visible = true, enter = fadeIn(spec())) {}
    Driver<Float>(0f)
    eased(120)
    AnimatedContent(targetState = state) {}
    Crossfade(state, label = "state") {}
    fadeIn()
    fadeOut(initialAlpha = 0.5f)
    slideIn { it }
    slideOutHorizontally(targetOffsetX = { it })
}
KT
printf 'val fade = slideOutVertically { height -> height }\n' > "$R/$DEBUG_UI/Debug.kt"
guard "$R" --strict --list
check '拒绝页面裸动效和隐式过渡' rc_is 1
for hit in '7:Animatable' '8:animateFloat' '9:animate' '10:AnimatedVisibility' '11:AnimatedVisibility' \
    '12:AnimatedVisibility' '14:Animatable' '15:tween' '16:AnimatedContent' '17:Crossfade' '18:fadeIn' \
    '19:fadeOut' '20:slideIn' '21:slideOutHorizontally'; do
  check "报告页面动效位置：$hit" output_has "$FIXTURE:$hit"
done
check 'debug UI 的动效也受管' output_has "$DEBUG_UI/Debug.kt:1:slideOutVertically"
rm "$R/$DEBUG_UI/Debug.kt"
cat > "$R/$FIXTURE" <<'KT'
package x
fun animate() = Unit
fun page() {
    // Animatable(0f); AnimatedVisibility(true) {}; Crossfade(state) {}
    val description = "fadeIn(); slideOut()"
    animate()
    controller.animate()
    withFrameNanos { scrollBy(delta) }
    AnimatedVisibility(true, Modifier, fadeIn(spec()), fadeOut(animationSpec = spec())) {}
    AnimatedVisibility(visible = true, enter = EnterTransition.None, exit = ExitTransition.None) {}
    AnimatedContent(state, transitionSpec = { enter togetherWith exit }) {}
    AnimatedContent(state, Modifier, { enter togetherWith exit }) {}
    Crossfade(state, Modifier, spec()) {}
    Crossfade(targetState = state, animationSpec = spec()) {}
    slideInVertically(spec()) { it }
    slideOut(animationSpec = spec()) { it }
}
KT
guard "$R" --strict
check '业务 animate、跟手滚动、注释和显式过渡均不误报' rc_is 0
cat > "$R/$FIXTURE" <<'KT'
package x
import androidx.compose.animation.core.*
fun animate() = Unit
fun page() {
    animate()
}
KT
guard "$R" --strict
check '通配导入下的同名 animate 仍按受管调用报告' rc_is 1
check '  报告 animate 的位置' error_has "$FIXTURE:5:animate"

printf 'bad-count %s\n' "$FIXTURE" > "$R/$BASELINE"
guard "$R"
check '无效基线返回 2' rc_is 2
guard "$R" --bogus
check '未知参数返回 2' rc_is 2

echo "ui_motion_guard_test: $PASS passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
