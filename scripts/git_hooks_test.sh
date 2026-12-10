#!/usr/bin/env bash
# scripts/git-hooks/commit-msg 的自测：在临时目录里真实地跑 git commit、--amend、merge，确认署名尾注被拒、
# 干净说明照常提交；最后核对本检出里钩子的入库形态与启用情况（只读，不在本检出里提交）。不联网。
#
# 场景（每行一个 check）：
#   S1  三种署名尾注（Co-Authored-By / Assisted-By / Generated-By）的提交被拒，HEAD 不动，说明点名行号
#   S2  忽略大小写、键与冒号之间有空白、行首缩进、冒号后没有空白的变体同样被拒
#   S3  干净说明照常提交且原文不变；说明中间提到这几个词、或以列表项开头，不算尾注
#   S4  被拒后暂存区保留；删掉那一行，同一份改动可以提交
#   S5  --amend 与 git merge 这两条路同样经过钩子；干净的合并照常
#   S6  git commit -v 附在说明下面的差异不核对：直接调用钩子与真实提交都不误拒；剪刀线之上的尾注仍被拒
#   S7  变异：钩子换成一律放行、或去掉可执行位，带尾注的提交就成功（S1–S6 的拒绝来自这个钩子和它的可执行位）
#   S8  本检出：钩子以 100755 入库且可执行；生效的钩子目录是本检出的 scripts/git-hooks（未启用或指向别处时失败）
set -euo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
REPO=$(cd -- "$HERE/.." && pwd)
HOOK_DIR="$REPO/scripts/git-hooks"
HOOK="$HOOK_DIR/commit-msg"
SCISSORS='# ------------------------ >8 ------------------------'

PASS=0
FAILED=0
SCENARIOS=0
SEEN=' '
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

g() { # 沙箱里的 git：不读本机的全局与系统配置，不交互
  GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 GIT_TERMINAL_PROMPT=0 git "$@"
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

# S6 git commit -v：剪刀线下面是差异，不核对
printf '标题\n\n正文\n\n%s\nCo-Authored-By: 差异里的上下文行\n' "$SCISSORS" >"$SB/msg-with-diff.txt"
"$HOOK" "$SB/msg-with-diff.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 '直接调用：剪刀线之下的同名行不拒' test "$RC" -eq 0
printf '标题\n\nCo-Authored-By: 剪刀线之上\n\n%s\n差异\n' "$SCISSORS" >"$SB/msg-trailer-above.txt"
"$HOOK" "$SB/msg-trailer-above.txt" >"$SB/out" 2>&1 && RC=0 || RC=$?
check S6 '直接调用：剪刀线之上的尾注被拒' test "$RC" -ne 0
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

# S8 本检出（只读）
tracked_exec() { git -C "$REPO" ls-files -s -- scripts/git-hooks/commit-msg | grep -q '^100755 '; }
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
check S8 '钩子以 100755 入库' tracked_exec
check S8 '工作树里的钩子可执行' test -x "$HOOK"
check S8 '本检出已启用入库钩子（git config core.hooksPath scripts/git-hooks）' hook_dir_is
check S8 '变异：钩子目录指向 .git/hooks 时判为未启用' elsewhere
check S8 '变异：core.hooksPath 为空时判为未启用' unset_elsewhere

if [ "$FAILED" -ne 0 ]; then
  printf '\n有断言失败。本检出启用钩子：git config core.hooksPath scripts/git-hooks（在仓库根目录执行；配置不入库）。\n'
fi
printf '\n结果: %s 场景 / %s 断言: PASS=%s FAIL=%s\n' "$SCENARIOS" "$((PASS + FAILED))" "$PASS" "$FAILED"
[[ "$FAILED" -eq 0 ]]
