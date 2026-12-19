#!/usr/bin/env bash
# scripts/git-hooks/ 下两个钩子的自测。commit-msg（S1–S8、S15）：在临时目录里真实地跑 git commit、--amend、merge、-F，
# 确认署名尾注被拒、干净说明照常提交。pre-push（S9–S14、S16）：在沙箱里的裸远端与克隆之间真实地推送，确认新增提交里的
# 指纹命中被拒、命中只在远端已有的历史里时放行、出错一律拒绝。最后核对本检出里钩子的入库形态与启用情况
# （只读：不在本检出里提交，也不推送）。不联网。
#
# 场景（每行一个 check）：
#   S1  三种署名尾注（Co-Authored-By / Assisted-By / Generated-By）的提交被拒，HEAD 不动，说明点名行号
#   S2  忽略大小写、键与冒号之间有空白、行首缩进、冒号后没有空白的变体同样被拒
#   S3  干净说明照常提交且原文不变；说明中间提到这几个词、或以列表项开头，不算尾注
#   S4  被拒后暂存区保留；删掉那一行，同一份改动可以提交
#   S5  --amend 与 git merge 这两条路同样经过钩子；干净的合并照常
#   S6  git commit -v 附在说明下面的差异不核对：差异段里的上下文行不误拒；剪刀线之上的尾注、差异段里顶格写的尾注仍被拒
#   S7  变异：钩子换成一律放行、或去掉可执行位，带尾注的提交就成功（S1–S6、S15 的拒绝来自这个钩子和它的可执行位）
#   S8  本检出：钩子以 100755 入库且可执行；生效的钩子目录是本检出的 scripts/git-hooks（未启用或指向别处时失败）
#   S9  新增提交的文件里有指纹命中：推送被拒，远端引用与本地提交都不动，输出点名类别且不回显合成值
#   S10 命中只在远端已有的历史里：新提交照常推送；新提交改出带命中的新 blob 时被拒
#   S11 提交说明、注解 tag 消息里的命中同样被拒；消息干净的 tag 照常；只删除远端引用的推送不扫描
#   S12 找不到扫描器、扫描器自己出错：一律拒绝（fail-closed）
#   S13 变异：pre-push 换成一律放行、或去掉可执行位，带命中的提交就推上去（S9–S12 的拒绝来自这个钩子和它的可执行位）
#   S14 本检出：pre-push 以 100755 入库且可执行，按自己所在位置找得到扫描器；已在远端的历史提交放行
#   S15 剪刀线不等于正文结束：不经过编辑器的提交流程（-F，三种 cleanup）会把剪刀线之下的尾注保存下来，同样被拒
#   S16 推送清单逐行严格解析：缺换行、字段数不对、对象 ID 格式或长度不对、全零却不是删除行、夹空行、带回车，一律拒绝；
#       拆字段不按当前目录展开通配符
set -euo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
REPO=$(cd -- "$HERE/.." && pwd)
HOOK_DIR="$REPO/scripts/git-hooks"
HOOK="$HOOK_DIR/commit-msg"
SCISSORS='# ------------------------ >8 ------------------------'
# 合成的敏感值由变量拼出：本自测的原始字节里没有完整的绝对路径或邮箱字面量，否则真实仓库的扫描会命中本自测。
SLASH='/'
DOT='.'
FP_HOME="/home${SLASH}alphagps-owner"
FP_MAIL="ops${DOT}release${DOT}bot@builds${DOT}internal"

PASS=0
FAILED=0
SCENARIOS=0
SEEN=' '
# 宿主导出的 GIT_*（命令级配置 GIT_CONFIG_PARAMETERS、配置文件覆盖 GIT_CONFIG、成对的 GIT_CONFIG_KEY_n、
# 模板目录 GIT_TEMPLATE_DIR、定位类 GIT_DIR 等）按前缀整体从本测试进程里摘掉：沙箱里的 git、被直接调用的
# 两个钩子（钩子内部也调 git）、读本检出的那几条命令看到的是同一份不读宿主全局/系统配置的环境。本测试按需
# 在单次调用上显式给 GIT_EDITOR，所以它不在清除之列。
while IFS= read -r v; do [[ "$v" == GIT_EDITOR ]] || unset "$v"; done < <(compgen -e | grep '^GIT_' || true)
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null GIT_ATTR_NOSYSTEM=1
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.excludesFile GIT_CONFIG_VALUE_0=/dev/null
export GIT_TERMINAL_PROMPT=0 GIT_MERGE_AUTOEDIT=no
SB=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-git-hooks-test.XXXXXX")
trap 'rm -rf -- "$SB"' EXIT

check() { # check <场景> <描述> <命令…>：通过计数，失败也计数并继续
  local scen=$1 desc=$2
  shift 2
  case "$SEEN" in *" $scen "*) ;; *) SEEN="$SEEN $scen "; SCENARIOS=$((SCENARIOS + 1)) ;; esac
  if "$@" >"$SB/check.out" 2>&1; then
    PASS=$((PASS + 1))
    printf 'ok   - %s %s\n' "$scen" "$desc"
  else
    FAILED=$((FAILED + 1))
    printf 'FAIL - %s %s\n' "$scen" "$desc"
    sed 's/^/       /' "$SB/check.out" | head -n 3
  fi
}

g() { # 沙箱里的 git：环境已在文件开头整体隔离（不读宿主的全局/系统配置与忽略规则，不交互），等价于 git
  git "$@"
}

DIR=''
RC=0
new_repo() { # new_repo <名称> [钩子目录]：沙箱里的空仓库，暂存一个文件；身份与钩子目录写在它自己的配置里
  local hooks=${2:-$HOOK_DIR}
  DIR="$SB/$1"
  g init -q -b main "$DIR"
  g -C "$DIR" config user.name tester
  g -C "$DIR" config user.email someone@forge.example.com
  g -C "$DIR" config commit.gpgsign false
  g -C "$DIR" config core.hooksPath "$hooks"
  printf 'line\n' >"$DIR/file.txt"
  g -C "$DIR" add file.txt
}

attempt() { # attempt [尾注段]：改一行并真实提交（带尾注时尾注是第 5 行）；退出码留在 RC，输出留在 $SB/out
  local trailer=$1
  printf 'change\n' >>"$DIR/file.txt"
  g -C "$DIR" add file.txt
  if [ -n "$trailer" ]; then
    g -C "$DIR" commit -q -m 'fix(example): 标题' -m '正文。' -m "$trailer" >"$SB/out" 2>&1 && RC=0 || RC=$?
  else
    g -C "$DIR" commit -q -m 'fix(example): 标题' -m '正文。' >"$SB/out" 2>&1 && RC=0 || RC=$?
  fi
}

head_of() { g -C "$DIR" rev-parse --verify HEAD 2>/dev/null || echo none; }
last_message() { g -C "$DIR" log -1 --format=%B; }
staged_kept() { ! g -C "$DIR" diff --cached --quiet; }

# S1 三种尾注
for key in Co-Authored-By Assisted-By Generated-By; do
  new_repo "s1-$key" "$HOOK_DIR"
  attempt "$key: Someone <someone@forge.example.com>"
  check S1 "$key 尾注被拒" test "$RC" -ne 0
  check S1 "$key：被拒后 HEAD 不动" test "$(head_of)" = none
  check S1 "$key：说明点名署名尾注" grep -q '署名尾注' "$SB/out"
  check S1 "$key：说明给出尾注所在行（第 5 行）" grep -q '第 5 行' "$SB/out"
done

# S2 变体
for variant in 'co-authored-by: 小写' 'Co-Authored-By : 键与冒号之间有空格' '  Generated-By: 行首缩进' 'ASSISTED-BY:没有空格'; do
  new_repo "s2-$SCENARIOS-$RANDOM" "$HOOK_DIR"
  attempt "$variant"
  check S2 "「$variant」被拒" test "$RC" -ne 0
  check S2 "「$variant」：HEAD 不动" test "$(head_of)" = none
done

# S3 干净说明
new_repo s3-clean "$HOOK_DIR"
attempt ''
check S3 '干净的说明照常提交' test "$RC" -eq 0
check S3 '提交说明原文不变' test "$(last_message)" = "$(printf 'fix(example): 标题\n\n正文。')"
attempt '说明里提到 Co-Authored-By 这个词，但它不在行首。'
check S3 '说明中间提到这几个词不算尾注' test "$RC" -eq 0
attempt '- Co-Authored-By: 以列表项开头的一行'
check S3 '以列表项开头的一行不算尾注' test "$RC" -eq 0
attempt 'Generated with the help of a tool.'
check S3 '相近的措辞不误拒' test "$RC" -eq 0

# S4 被拒后改好再提交
new_repo s4-retry "$HOOK_DIR"
attempt 'Co-Authored-By: Someone'
check S4 '带尾注被拒' test "$RC" -ne 0
check S4 '被拒后暂存区保留' staged_kept
attempt ''
check S4 '删掉尾注后同一份改动提交成功' test "$RC" -eq 0
check S4 '提交上去的说明没有尾注' bash -c '! printf "%s" "$(git -C "$1" log -1 --format=%B)" | grep -qiE "co-authored"' _ "$DIR"

# S5 --amend 与 merge
new_repo s5-amend "$HOOK_DIR"
attempt ''
BEFORE=$(head_of)
g -C "$DIR" commit --amend -q -m '改写后的标题' -m 'Co-Authored-By: Someone' >"$SB/out" 2>&1 && RC=0 || RC=$?
check S5 '--amend 加尾注被拒' test "$RC" -ne 0
check S5 '--amend 被拒后 HEAD 不动' test "$(head_of)" = "$BEFORE"
check S5 '--amend 被拒后原说明不变' test "$(last_message)" = "$(printf 'fix(example): 标题\n\n正文。')"

new_repo s5-merge "$HOOK_DIR"
attempt ''
MAIN=$(head_of)
g -C "$DIR" checkout -q -b topic
g -C "$DIR" commit -q --allow-empty -m '分支上的提交'
g -C "$DIR" checkout -q main
g -C "$DIR" merge --no-ff -q -m 'Merge topic' -m 'Co-Authored-By: Someone' topic >"$SB/out" 2>&1 && RC=0 || RC=$?
check S5 'merge 带尾注被拒' test "$RC" -ne 0
check S5 'merge 被拒后 HEAD 仍在原提交上' test "$(head_of)" = "$MAIN"
g -C "$DIR" merge --abort >/dev/null 2>&1 || true
g -C "$DIR" merge --no-ff -q -m 'Merge topic' topic >"$SB/out" 2>&1 && RC=0 || RC=$?
check S5 '干净的合并照常' test "$RC" -eq 0

# S6 git commit -v：剪刀线下面是 git 附着的差异（提交前会整段去掉），其中的上下文行不核对
# 夹具按 git 实际写出的布局：剪刀线、以 # 开头的状态行、空行、diff --git 头、文件头、以一个空格开头的上下文行。
printf '%s\n' '标题' '' '正文' '' "$SCISSORS" '# On branch main' '# 请输入提交说明……' '' \
  'diff --git a/file.txt b/file.txt' 'index 1111111..2222222 100644' '--- a/file.txt' '+++ b/file.txt' '@@ -1 +1 @@' \
  ' Co-Authored-By: 差异里的上下文行' '   Co-Authored-By: 文件里缩进过的上下文行' '+Co-Authored-By: 差异里新增的行' \
  >"$SB/msg-with-diff.txt"
check S6 '前置：夹具有 16 行，差异头在第 9 行、上下文行在第 14 行' test "$(wc -l <"$SB/msg-with-diff.txt") $(sed -n '9p' "$SB/msg-with-diff.txt")" = '16 diff --git a/file.txt b/file.txt'
"$HOOK" "$SB/msg-with-diff.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 '直接调用：剪刀线之下、差异段里的上下文行不拒' test "$RC" -eq 0
printf '标题\n\nCo-Authored-By: 剪刀线之上\n\n%s\n差异\n' "$SCISSORS" >"$SB/msg-trailer-above.txt"
"$HOOK" "$SB/msg-trailer-above.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 '直接调用：剪刀线之上的尾注被拒' test "$RC" -ne 0
printf '%s\n' '标题' '' '正文' '' "$SCISSORS" '# On branch main' '' 'diff --git a/file.txt b/file.txt' 'index 1111111..2222222 100644' \
  ' Co-Authored-By: 差异里的上下文行' '' 'Co-Authored-By: 差异段后面顶格写的尾注' >"$SB/msg-below-diff.txt"
"$HOOK" "$SB/msg-below-diff.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 '直接调用：剪刀线之下、差异段里顶格写的尾注被拒（第 12 行）' sh -c '[ "$1" -ne 0 ] && grep -q "署名尾注" "$2" && grep -q "第 12 行" "$2"' _ "$RC" "$SB/out"
printf '%s\n' '#!/bin/sh' 'sed -i "1s/$/（已修改）/" "$1"' >"$SB/editor.sh" # 编辑器只改标题：说明与模板不同，提交继续往下走
chmod 755 "$SB/editor.sh"
new_repo s6-verbose "$HOOK_DIR"
printf 'Co-Authored-By: 文件里的上下文行\n' >>"$DIR/file.txt"
attempt '' # 先把带这一行的文件提交进去
sed -i '1s/^line$/changed/' "$DIR/file.txt" # 再改它的上一行：差异里这一行是前面带一个空格的上下文行
g -C "$DIR" add file.txt
g -C "$DIR" diff --cached | grep -q '^ Co-Authored-By: 文件里的上下文行$' >"$SB/out" 2>&1
check S6 '前置：暂存的差异里确实有这一行上下文' test "$?" -eq 0
printf '来自模板的标题\n' >"$SB/template.txt"
GIT_EDITOR="$SB/editor.sh" g -C "$DIR" commit -v -q -t "$SB/template.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 'git commit -v：说明下面附着的差异里有同名行时不误拒' test "$RC" -eq 0
check S6 '这次提交确实发生，说明里没有差异' test "$(last_message)" = '来自模板的标题（已修改）'
printf '来自模板的标题\n\nCo-Authored-By: 模板里的尾注\n' >"$SB/template.txt"
GIT_EDITOR="$SB/editor.sh" g -C "$DIR" commit -v -q --allow-empty -t "$SB/template.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 'git commit -v：尾注在说明里时被拒' sh -c '[ "$1" -ne 0 ] && grep -q "署名尾注" "$2"' _ "$RC" "$SB/out"
printf '%s\n' '#!/bin/sh' 'printf "Co-Authored-By: 差异末尾之后加的一行\n" >>"$1"' >"$SB/editor-below.sh" # 编辑器只在文件末尾（差异之后）追加一行
chmod 755 "$SB/editor-below.sh"
printf '来自模板的标题\n' >"$SB/template.txt"
GIT_EDITOR="$SB/editor-below.sh" g -C "$DIR" commit -v -q --allow-empty -t "$SB/template.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 'git commit -v：在差异之后顶格加的尾注被拒' sh -c '[ "$1" -ne 0 ] && grep -q "署名尾注" "$2"' _ "$RC" "$SB/out"

# S15 剪刀线不等于正文结束：不经过编辑器的提交流程（-F）默认只去行尾空白，剪刀线之下的内容原样保存。
# 说明文件 = 编辑器流程留下的 COMMIT_EDITMSG 这类文件时（剪刀线下面带着尾注），三种 cleanup 都会把它提交上去。
new_repo s15-file "$HOOK_DIR"
printf '标题\n\n正文\n\n%s\nAssisted-By: Someone <someone@forge.example.com>\n' "$SCISSORS" >"$SB/msg-f.txt"
"$HOOK" "$SB/msg-f.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S15 '直接调用：剪刀线之下、没有差异的尾注被拒' sh -c '[ "$1" -ne 0 ] && grep -q "署名尾注" "$2"' _ "$RC" "$SB/out"
check S15 '说明点名尾注所在行（第 6 行）' grep -q '第 6 行' "$SB/out"
refused() { sh -c '[ "$1" -ne 0 ] && grep -q "署名尾注" "$2"' _ "$RC" "$SB/out"; } # 钩子拒绝（不是别的原因让提交失败）
g -C "$DIR" commit -q -F "$SB/msg-f.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S15 'git commit -F：说明文件里的剪刀线不能让尾注漏过去' refused
check S15 '被拒后 HEAD 不动' test "$(head_of)" = none
g -C "$DIR" commit -q --cleanup=strip -F "$SB/msg-f.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S15 'git commit --cleanup=strip -F：同样被拒' refused
g -C "$DIR" commit -q --cleanup=scissors -F "$SB/msg-f.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S15 'git commit --cleanup=scissors -F：同样被拒' refused
check S15 '三种流程被拒后 HEAD 都不动' test "$(head_of)" = none
# 对照：同一份文件去掉尾注后三种流程都照常提交（拒绝的确实是那一行）
sed -i '/^Assisted-By:/d' "$SB/msg-f.txt"
for mode in default strip scissors; do
  if [ "$mode" = default ]; then
    g -C "$DIR" commit -q -F "$SB/msg-f.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
  else
    g -C "$DIR" commit -q --amend "--cleanup=$mode" -F "$SB/msg-f.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
  fi
  check S15 "去掉尾注后 $mode 流程照常提交" test "$RC" -eq 0
done

# S7 变异
rm -rf -- "$SB/permissive"
cp -R "$HOOK_DIR" "$SB/permissive"
printf '#!/bin/sh\nexit 0\n' >"$SB/permissive/commit-msg"
chmod 755 "$SB/permissive/commit-msg"
new_repo s7-permissive "$SB/permissive"
attempt 'Co-Authored-By: Someone'
check S7 '变异：钩子换成一律放行后，带尾注的提交成功' test "$RC" -eq 0
rm -rf -- "$SB/noexec"
cp -R "$HOOK_DIR" "$SB/noexec"
chmod 644 "$SB/noexec/commit-msg"
new_repo s7-noexec "$SB/noexec"
attempt 'Co-Authored-By: Someone'
check S7 '变异：钩子没有可执行位时 git 不运行它，带尾注的提交成功' test "$RC" -eq 0

# ---- pre-push：沙箱裸远端与克隆之间真实推送 ----
# 钩子目录用入库钩子的副本、扫描器用仓库里那份的副本，都放在临时目录（pre-push 按自己所在位置向上一级找扫描器）。
PUSH_HOOKS="$SB/tools/hooks"
PUSH_SCAN="$SB/tools/release_fingerprint_scan.py"
mkdir -p "$PUSH_HOOKS"
cp "$HOOK_DIR/commit-msg" "$HOOK_DIR/pre-push" "$PUSH_HOOKS/"
cp "$REPO/scripts/release_fingerprint_scan.py" "$PUSH_SCAN"
ZERO=0000000000000000000000000000000000000000
REMOTE=''
remote_main() { g -C "$REMOTE" rev-parse --verify -q refs/heads/main || echo none; }
remote_has() { g -C "$REMOTE" rev-parse --verify -q "$1" >/dev/null; }
remote_lacks() { ! remote_has "$1"; }
push() { g -C "$DIR" push -q origin "${@:-main}" >"$SB/out" 2>&1 && RC=0 || RC=$?; } # 退出码留在 RC，输出留在 $SB/out
noecho() { ! grep -qF -- "$1" "$SB/out"; }
commit_more() { # commit_more <文件> <内容> <说明>
  printf '%s\n' "$2" >"$DIR/$1"
  g -C "$DIR" add "$1"
  g -C "$DIR" commit -q -m "$3"
}
new_push() { # new_push <名称> [钩子目录]：沙箱裸远端 + 它的克隆，推上一个干净的提交；身份与钩子目录写在克隆自己的配置里
  local hooks=${2:-$PUSH_HOOKS}
  REMOTE="$SB/$1-remote.git"
  DIR="$SB/$1"
  g init -q --bare -b main "$REMOTE"
  g clone -q "file://$REMOTE" "$DIR" 2>/dev/null
  g -C "$DIR" config user.name tester
  g -C "$DIR" config user.email someone@forge.example.com
  g -C "$DIR" config commit.gpgsign false
  g -C "$DIR" config core.hooksPath "$hooks"
  commit_more file.txt 'line' 'chore: 初始提交'
  push
}

# S9 新增提交的文件里有命中
new_push s9-reject
check S9 '前置：干净提交经 pre-push 照常推送' test "$RC" -eq 0
BASE_REMOTE=$(remote_main)
commit_more notes.txt "路径 ${FP_HOME}/notes.txt" 'docs: 带绝对路径的笔记'
BAD=$(head_of)
push
check S9 '新增提交的文件里有指纹命中：推送被拒' test "$RC" -ne 0
check S9 '被拒后远端引用不动' test "$(remote_main)" = "$BASE_REMOTE"
check S9 '被拒后本地提交还在' test "$(head_of)" = "$BAD"
check S9 '输出说明是 pre-push 拒绝，并提示不要绕过' grep -q '已拒绝推送.*--no-verify' "$SB/out"
check S9 '输出点名命中的类别与对象类型' grep -q 'home 命中 (blob ' "$SB/out"
check S9 '输出不回显合成值' noecho "$FP_HOME"
g -C "$DIR" reset -q --hard HEAD~1
commit_more clean.txt 'plain' 'docs: 干净的笔记'
push
check S9 '去掉命中提交后，干净提交照常推送' test "$RC" -eq 0
check S9 '推送后远端引用跟到新提交' test "$(remote_main)" = "$(head_of)"

# S10 命中只在远端已有的历史里
mkdir -p "$SB/nohooks"
new_push s10-history "$SB/nohooks" # 钩子目录是空目录：先把带命中的提交不经钩子推上去
commit_more old.txt "路径 ${FP_HOME}/old.txt" 'docs: 历史上带绝对路径的笔记'
push
check S10 '前置：不经钩子时带命中的提交能推上去' test "$RC" -eq 0
g -C "$DIR" config core.hooksPath "$PUSH_HOOKS"
commit_more new.txt 'plain again' 'docs: 干净的新提交'
push
check S10 '命中只在远端已有的历史里：新提交照常推送' test "$RC" -eq 0
check S10 '远端引用跟到新提交' test "$(remote_main)" = "$(head_of)"
printf '又一行\n' >>"$DIR/old.txt"
g -C "$DIR" add old.txt
g -C "$DIR" commit -q -m 'docs: 改动带命中的旧文件'
HIT_REMOTE=$(remote_main)
push
check S10 '新提交改出带命中的新 blob：推送被拒' test "$RC" -ne 0
check S10 '被拒后远端引用不动' test "$(remote_main)" = "$HIT_REMOTE"
check S10 '输出点名命中的类别' grep -q 'home 命中 (blob ' "$SB/out"

# S11 提交说明、注解 tag 消息；只删除远端引用的推送
new_push s11-objects
g -C "$DIR" commit -q --allow-empty -m "联系 ${FP_MAIL}"
push
check S11 '新增提交的说明里有邮箱：推送被拒' test "$RC" -ne 0
check S11 '输出点名 email 命中 (commit' grep -q 'email 命中 (commit ' "$SB/out"
check S11 '输出不回显合成邮箱' noecho "$FP_MAIL"
g -C "$DIR" reset -q --hard HEAD~1
g -C "$DIR" tag -a -m "注解里带 ${FP_MAIL}" dirty
push dirty
check S11 '新增注解 tag 的消息里有邮箱：推送 tag 被拒' test "$RC" -ne 0
check S11 '输出点名 email 命中 (tag' grep -q 'email 命中 (tag ' "$SB/out"
check S11 'tag 没有推上去' remote_lacks refs/tags/dirty
g -C "$DIR" tag -a -m '发布说明' clean
push clean
check S11 '消息干净的注解 tag 照常推送' remote_has refs/tags/clean
g -C "$DIR" push -q origin ":refs/tags/clean" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S11 '只删除远端引用的推送不运行扫描，照常成功' sh -c '[ "$1" -eq 0 ] && ! grep -q "指纹扫描" "$2"' _ "$RC" "$SB/out"
check S11 '远端 tag 已删除' remote_lacks refs/tags/clean

# S12 找不到扫描器、扫描器自己出错：一律拒绝
mkdir -p "$SB/hooks-noscanner"
cp "$HOOK_DIR/commit-msg" "$HOOK_DIR/pre-push" "$SB/hooks-noscanner/"
new_push s12-noscanner "$SB/hooks-noscanner"
check S12 '找不到指纹扫描器：推送被拒' test "$RC" -ne 0
check S12 '输出说明找不到扫描器' grep -q '找不到指纹扫描器' "$SB/out"
check S12 '远端引用没被建立' test "$(remote_main)" = none
mkdir -p "$SB/hooks-brokenscanner/hooks"
cp "$HOOK_DIR/commit-msg" "$HOOK_DIR/pre-push" "$SB/hooks-brokenscanner/hooks/"
printf 'raise SystemExit(3)\n' >"$SB/hooks-brokenscanner/release_fingerprint_scan.py"
new_push s12-broken "$SB/hooks-brokenscanner/hooks"
check S12 '扫描器自己出错（退出码 3）：推送被拒并报出退出码' sh -c '[ "$1" -ne 0 ] && grep -q "退出码 3" "$2"' _ "$RC" "$SB/out"

# S13 变异
rm -rf -- "$SB/permissive-push"
cp -R "$PUSH_HOOKS" "$SB/permissive-push"
printf '#!/bin/sh\nexit 0\n' >"$SB/permissive-push/pre-push"
chmod 755 "$SB/permissive-push/pre-push"
new_push s13-permissive "$SB/permissive-push"
commit_more leak.txt "路径 ${FP_HOME}/leak.txt" 'docs: 带绝对路径的笔记'
push
check S13 '变异：pre-push 换成一律放行后，带命中的提交推送成功' test "$RC" -eq 0
check S13 '远端引用跟到带命中的提交' test "$(remote_main)" = "$(head_of)"
rm -rf -- "$SB/noexec-push"
cp -R "$PUSH_HOOKS" "$SB/noexec-push"
chmod 644 "$SB/noexec-push/pre-push"
new_push s13-noexec "$SB/noexec-push"
commit_more leak.txt "路径 ${FP_HOME}/leak.txt" 'docs: 带绝对路径的笔记'
push
check S13 '变异：pre-push 没有可执行位时 git 不运行它，带命中的提交推送成功' test "$RC" -eq 0
check S13 '远端引用跟到带命中的提交' test "$(remote_main)" = "$(head_of)"

# S8 本检出（只读）
tracked_exec() { git -C "$REPO" ls-files -s -- "scripts/git-hooks/$1" | grep -q '^100755 '; }
hook_dir_is() { # hook_dir_is [git 选项…]：生效的钩子目录就是本检出的 scripts/git-hooks
  local want got
  want=$(realpath -- "$HOOK_DIR" 2>/dev/null) || return 1
  got=$(git "$@" -C "$REPO" rev-parse --path-format=absolute --git-path hooks 2>/dev/null) || return 1
  got=$(realpath -- "$got" 2>/dev/null) || return 1
  [ "$want" = "$got" ]
}
elsewhere() { hook_dir_is -c core.hooksPath=.git/hooks && return 1; return 0; }
unset_elsewhere() { hook_dir_is -c core.hooksPath= && return 1; return 0; }
check S8 '本自测运行在 git 检出里' git -C "$REPO" rev-parse --is-inside-work-tree
check S8 '钩子以 100755 入库' tracked_exec commit-msg
check S8 '工作树里的钩子可执行' test -x "$HOOK"
check S8 '本检出已启用入库钩子（git config core.hooksPath scripts/git-hooks）' hook_dir_is
check S8 '变异：钩子目录指向 .git/hooks 时判为未启用' elsewhere
check S8 '变异：core.hooksPath 为空时判为未启用' unset_elsewhere

# S14 本检出的 pre-push（只读：直接给钩子喂推送清单，不真的推送、不写对象）
check S14 'pre-push 以 100755 入库' tracked_exec pre-push
check S14 '工作树里的 pre-push 可执行' test -x "$HOOK_DIR/pre-push"
check S14 'pre-push 按自己所在位置找得到扫描器' test -r "$HOOK_DIR/../release_fingerprint_scan.py"
# 远端跟踪引用的名字不入本自测：取最新且在 HEAD 历史上的那一个
REMOTE_TIP=$(cd "$REPO" && git for-each-ref --sort=-committerdate --format='%(objectname) %(refname)' refs/remotes |
  while read -r oid ref; do
    git merge-base --is-ancestor "$oid" HEAD 2>/dev/null && {
      printf '%s\n' "$oid"
      break
    }
  done
  true)
check S14 '本检出里找得到一个已在远端跟踪引用上的历史提交' test -n "$REMOTE_TIP"
if [ -n "$REMOTE_TIP" ]; then
  printf 'refs/heads/main %s refs/heads/main %s\n' "$REMOTE_TIP" "$ZERO" | (cd "$REPO" && "$HOOK_DIR/pre-push") >"$SB/out" 2>&1 && RC=0 || RC=$?
  check S14 '本检出：待推提交已在远端跟踪引用上时钩子放行（历史命中不重复拦截）' sh -c '[ "$1" -eq 0 ] && grep -q "指纹扫描通过" "$2"' _ "$RC" "$SB/out"
fi
printf '(delete) %s refs/heads/old %s\n' "$ZERO" "$ZERO" | (cd "$REPO" && "$HOOK_DIR/pre-push") >"$SB/out" 2>&1 && RC=0 || RC=$?
check S14 '本检出：只删除远端引用的推送清单不运行扫描' sh -c '[ "$1" -eq 0 ] && ! grep -q "指纹扫描" "$2"' _ "$RC" "$SB/out"

# S16 推送清单逐行严格解析（直接给钩子喂清单，不真的推送）
# 清单来自 git，但钩子不把读不全的一行当成「没有要推的东西」：缺换行、字段数、两个对象 ID 的格式与长度、
# 删除行的形状，任何一处不对都拒绝。对象 ID 要原样交给扫描器，所以先校验、再判断是不是删除行。
new_push s16-parse
check S16 '前置：干净提交照常推送' test "$RC" -eq 0
HEAD_OID=$(head_of)
LONG=$(printf '%064d' 1)
LONG_ZERO=$(printf '%064d' 0)
feed() { printf "$@" | (cd "$DIR" && "$PUSH_HOOKS/pre-push") >"$SB/out" 2>&1 && RC=0 || RC=$?; }
rejected() { sh -c '[ "$1" -ne 0 ] && grep -q "清单" "$2"' _ "$RC" "$SB/out"; } # 拒绝，并说明是清单的问题
passed() { sh -c '[ "$1" -eq 0 ] && grep -q "指纹扫描通过" "$2"' _ "$RC" "$SB/out"; }
skipped() { sh -c '[ "$1" -eq 0 ] && ! grep -q "指纹扫描" "$2"' _ "$RC" "$SB/out"; }
feed 'refs/heads/main %s refs/heads/main %s\n' "$HEAD_OID" "$ZERO"
check S16 '正常的清单照常扫描并放行' passed
feed ''
check S16 '空清单放行，不运行扫描' skipped
feed '(delete) %s refs/heads/old %s\n' "$ZERO" "$ZERO"
check S16 '删除远端引用的清单放行，不运行扫描' skipped
feed 'HEAD %s refs/heads/main %s\n' "$HEAD_OID" "$ZERO"
check S16 'git push origin HEAD：本地引用不是 refs/ 开头也照常' passed
feed 'refs/heads/main %s refs/heads/main %s' "$HEAD_OID" "$ZERO"
check S16 '最后一行缺换行（普通行）：被拒' rejected
feed '(delete) %s refs/heads/old %s' "$ZERO" "$ZERO"
check S16 '最后一行缺换行（删除行）：被拒' rejected
feed '(delete) %s refs/heads/old %s\n' "${ZERO%0}" "$ZERO"
check S16 '少一位的全零对象 ID：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s\n' "${HEAD_OID%?}" "$ZERO"
check S16 '少一位的待推对象 ID：被拒' rejected
feed "refs/heads/main ${HEAD_OID%?}g refs/heads/main %s\n" "$ZERO"
check S16 '待推对象 ID 不是十六进制：被拒' rejected
feed 'refs/heads/main %s refs/heads/main zzz\n' "$HEAD_OID"
check S16 '远端对象 ID 不是十六进制：被拒' rejected
feed 'refs/heads/main %s refs/heads/main\n' "$HEAD_OID"
check S16 '只有 3 个字段：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s extra\n' "$HEAD_OID" "$ZERO"
check S16 '多出一个字段：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s\n\n' "$HEAD_OID" "$ZERO"
check S16 '清单里夹空行：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s\r\n' "$HEAD_OID" "$ZERO"
check S16 '带回车的行：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s\n' "$ZERO" "$ZERO"
check S16 '对象 ID 全零但本地引用不是 (delete)：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s\n' "$LONG" "$ZERO"
check S16 '两个对象 ID 长度不一致：被拒' rejected
feed 'refs/heads/main %s refs/heads/main %s\n' "$LONG" "$LONG_ZERO"
check S16 '64 位对象 ID 格式合法：交给扫描器，因对象不存在被拒' sh -c '[ "$1" -ne 0 ] && ! grep -q "清单" "$2" && grep -q "指纹扫描" "$2"' _ "$RC" "$SB/out"
# 本地引用可以是任意的版本表达式，里面的通配符是它自己的字符：拆字段时不按当前目录展开，结果不随目录里有什么文件而变
mkdir "$DIR/scratch-empty" "$DIR/scratch-two"
: >"$DIR/scratch-two/one" : >"$DIR/scratch-two/two"
feed_in() { local where=$1; shift; printf "$@" | (cd "$where" && "$PUSH_HOOKS/pre-push") >"$SB/out" 2>&1 && RC=0 || RC=$?; }
feed_in "$DIR/scratch-empty" '* %s refs/heads/main %s\n' "$HEAD_OID" "$ZERO"
check S16 '本地引用写成通配符（空目录）：算一个字段，照常交给扫描器' passed
feed_in "$DIR/scratch-two" '* %s refs/heads/main %s\n' "$HEAD_OID" "$ZERO"
check S16 '本地引用写成通配符（目录里有两个文件）：结果与空目录相同' passed
check S16 '以上被拒的清单都没有改动任何提交' test "$(head_of)" = "$HEAD_OID"

if [ "$FAILED" -ne 0 ]; then
  printf '\n有断言失败。本检出启用钩子：git config core.hooksPath scripts/git-hooks（在仓库根目录执行；配置不入库）。\n'
fi
printf '\n结果: %s 场景 / %s 断言: PASS=%s FAIL=%s\n' "$SCENARIOS" "$((PASS + FAILED))" "$PASS" "$FAILED"
[[ "$FAILED" -eq 0 ]]
