#!/usr/bin/env bash
# scripts/git-hooks/ 下两个钩子的精简自测（无网络，沙箱 git 仓库）。
# 覆盖：commit-msg 拒收署名尾注并放行干净说明；pre-push 指纹命中/扫描器缺失或出错拒绝、
#       干净推送与仅远端历史命中放行、只删除引用跳过扫描；两钩子 100755 入库与本检出 core.hooksPath。
set -euo pipefail

HERE=$(cd -- "$(dirname -- "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
REPO=$(cd -- "$HERE/.." && pwd)
HOOK_DIR="$REPO/scripts/git-hooks"
# 合成敏感值用变量拼接，避免本文件原始字节触发指纹扫描。
SLASH='/'; DOT='.'
FP_HOME="/home${SLASH}alphagps-owner"
FP_MAIL="ops${DOT}release${DOT}bot@builds${DOT}internal"

while IFS= read -r v; do unset "$v"; done < <(compgen -e | grep '^GIT_' || true)
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null GIT_ATTR_NOSYSTEM=1
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.excludesFile GIT_CONFIG_VALUE_0=/dev/null
export GIT_TERMINAL_PROMPT=0 GIT_MERGE_AUTOEDIT=no

SB=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-git-hooks-test.XXXXXX")
trap 'rm -rf -- "$SB"' EXIT
PASS=0; FAILED=0; DIR=''; REMOTE=''; RC=0

check() {
  local desc=$1; shift
  if "$@" >"$SB/check.out" 2>&1; then PASS=$((PASS + 1)); printf 'ok   - %s\n' "$desc"
  else FAILED=$((FAILED + 1)); printf 'FAIL - %s\n' "$desc"; sed 's/^/       /' "$SB/check.out" | head -n 3; fi
}
new_repo() {
  DIR="$SB/$1"; git init -q -b main "$DIR"
  git -C "$DIR" config user.name tester; git -C "$DIR" config user.email someone@forge.example.com
  git -C "$DIR" config commit.gpgsign false; git -C "$DIR" config core.hooksPath "$HOOK_DIR"
  printf 'line\n' >"$DIR/file.txt"; git -C "$DIR" add file.txt
}
head_of() { git -C "$DIR" rev-parse --verify HEAD 2>/dev/null || echo none; }
remote_main() { git -C "$REMOTE" rev-parse --verify -q refs/heads/main || echo none; }
commit_more() { printf '%s\n' "$2" >"$DIR/$1"; git -C "$DIR" add "$1"; git -C "$DIR" commit -q -m "$3"; }
push() { git -C "$DIR" push -q origin "${@:-main}" >"$SB/out" 2>&1 && RC=0 || RC=$?; }

PUSH_HOOKS="$SB/tools/hooks"
mkdir -p "$PUSH_HOOKS"
cp "$HOOK_DIR/commit-msg" "$HOOK_DIR/pre-push" "$PUSH_HOOKS/"
cp "$REPO/scripts/release_fingerprint_scan.py" "$SB/tools/release_fingerprint_scan.py"

new_push() {
  REMOTE="$SB/$1-remote.git"; DIR="$SB/$1"
  git init -q --bare -b main "$REMOTE"
  git clone -q "file://$REMOTE" "$DIR" 2>/dev/null
  git -C "$DIR" config user.name tester; git -C "$DIR" config user.email someone@forge.example.com
  git -C "$DIR" config commit.gpgsign false; git -C "$DIR" config core.hooksPath "${2:-$PUSH_HOOKS}"
  commit_more file.txt 'line' 'chore: 初始提交'; push
}

# commit-msg：拒收三种署名尾注，干净说明放行
for key in Co-Authored-By Assisted-By Generated-By; do
  new_repo "cm-$key"
  git -C "$DIR" commit -q -m 'fix(example): 标题' -m "$key: Someone <someone@forge.example.com>" >"$SB/out" 2>&1 && RC=0 || RC=$?
  check "commit-msg 拒收 $key 尾注且 HEAD 不动" bash -c '[ "$1" -ne 0 ] && [ "$2" = none ]' _ "$RC" "$(head_of)"
done
new_repo cm-clean
git -C "$DIR" commit -q -m 'fix(example): 干净提交' >"$SB/out" 2>&1 && RC=0 || RC=$?
check "commit-msg 放行干净说明" test "$RC" -eq 0

# pre-push：干净推送通过
new_push pp-clean
check "pre-push 放行干净推送并更新远端" bash -c '[ "$1" -eq 0 ] && [ "$2" = "$3" ]' _ "$RC" "$(remote_main)" "$(head_of)"

# pre-push：文件 / 提交说明命中即拒绝，远端不动且不回显合成值
BASE_REMOTE=$(remote_main)
commit_more notes.txt "路径 ${FP_HOME}/notes.txt" 'docs: 带绝对路径的笔记'
push
check "pre-push 拒收新增文件指纹命中且不回显敏感值" \
  bash -c '[ "$1" -ne 0 ] && [ "$2" = "$3" ] && ! grep -qF -- "$4" "$5"' _ "$RC" "$(remote_main)" "$BASE_REMOTE" "$FP_HOME" "$SB/out"
git -C "$DIR" reset -q --hard HEAD~1
git -C "$DIR" commit -q --allow-empty -m "联系 ${FP_MAIL}"
push
check "pre-push 拒收提交说明邮箱命中且不回显敏感值" \
  bash -c '[ "$1" -ne 0 ] && [ "$2" = "$3" ] && ! grep -qF -- "$4" "$5"' _ "$RC" "$(remote_main)" "$BASE_REMOTE" "$FP_MAIL" "$SB/out"

# pre-push：命中只在远端已有历史里时放行新提交
mkdir -p "$SB/nohooks"
new_push pp-history "$SB/nohooks"
commit_more old.txt "路径 ${FP_HOME}/old.txt" 'docs: 历史命中'
push
git -C "$DIR" config core.hooksPath "$PUSH_HOOKS"
commit_more new.txt 'plain' 'docs: 干净新提交'
push
check "pre-push 放行远端已有历史命中时的干净新提交" bash -c '[ "$1" -eq 0 ] && [ "$2" = "$3" ]' _ "$RC" "$(remote_main)" "$(head_of)"

# pre-push：只删除远端引用跳过扫描（先确认 tag 真的推到了远端）
git -C "$DIR" tag -a -m '发布说明' clean-tag
push clean-tag
check "pre-push 放行注解 tag 并建到远端" bash -c '[ "$1" -eq 0 ] && [ -n "$(git -C "$2" rev-parse -q --verify refs/tags/clean-tag)" ]' _ "$RC" "$REMOTE"
git -C "$DIR" push -q origin ":refs/tags/clean-tag" >"$SB/out" 2>&1 && RC=0 || RC=$?
check "pre-push 删除远端引用跳过扫描并成功" bash -c '[ "$1" -eq 0 ] && ! grep -q "指纹扫描" "$2"' _ "$RC" "$SB/out"

# pre-push：注解 tag 的消息里命中同样拒绝；新增的 Python 字节码按路径拒绝
git -C "$DIR" tag -a -m "联系 ${FP_MAIL}" leak-tag
push leak-tag
check "pre-push 拒收注解 tag 消息里的指纹，远端无此 tag" \
  bash -c '[ "$1" -ne 0 ] && [ -z "$(git -C "$2" rev-parse -q --verify refs/tags/leak-tag)" ] && ! grep -qF -- "$3" "$4"' _ "$RC" "$REMOTE" "$FP_MAIL" "$SB/out"
git -C "$DIR" tag -d leak-tag >/dev/null
BASE_HEAD=$(head_of)
commit_more mod.pyc 'bin' 'chore: 加字节码'
push
check "pre-push 拒收新增的 Python 字节码，远端不动" \
  bash -c '[ "$1" -ne 0 ] && [ "$2" = "$3" ]' _ "$RC" "$(remote_main)" "$BASE_HEAD"
git -C "$DIR" reset -q --hard HEAD~1

# pre-push：扫描器缺失或自身出错一律拒绝（fail-closed）
mkdir -p "$SB/noscanner" "$SB/badscanner/hooks"
cp "$HOOK_DIR/commit-msg" "$HOOK_DIR/pre-push" "$SB/noscanner/"
new_push pp-noscanner "$SB/noscanner"
check "pre-push 找不到扫描器时拒绝推送" bash -c '[ "$1" -ne 0 ] && [ "$2" = none ]' _ "$RC" "$(remote_main)"
cp "$HOOK_DIR/commit-msg" "$HOOK_DIR/pre-push" "$SB/badscanner/hooks/"
printf 'raise SystemExit(3)\n' >"$SB/badscanner/release_fingerprint_scan.py"
new_push pp-badscanner "$SB/badscanner/hooks"
check "pre-push 扫描器出错时拒绝推送" bash -c '[ "$1" -ne 0 ] && [ "$2" = none ]' _ "$RC" "$(remote_main)"

# 本检出：两个钩子以 100755 入库、可执行，且 core.hooksPath 指向 scripts/git-hooks
tracked_exec() { git -C "$REPO" ls-files -s -- "scripts/git-hooks/$1" | grep -q '^100755 '; }
hook_dir_is() {
  local want got
  want=$(realpath -- "$HOOK_DIR" 2>/dev/null) || return 1
  got=$(git -C "$REPO" rev-parse --path-format=absolute --git-path hooks 2>/dev/null) || return 1
  [ "$want" = "$(realpath -- "$got" 2>/dev/null)" ]
}
for h in commit-msg pre-push; do
  check "$h 以 100755 入库" tracked_exec "$h"
  check "$h 工作树可执行" test -x "$HOOK_DIR/$h"
done
check "本检出 core.hooksPath 指向 scripts/git-hooks" hook_dir_is
check "pre-push 找得到同仓扫描器" test -r "$HOOK_DIR/../release_fingerprint_scan.py"

printf 'git_hooks_test: PASS=%s FAIL=%s\n' "$PASS" "$FAILED"
[ "$FAILED" -eq 0 ]
