#!/usr/bin/env bash
# 离线自测：发版自测共用的沙箱 git 隔离（scripts/release_test_pass_stub.sh 的 sb_git_hermetic / sb_git_init）。
# 守两件事：沙箱仓库不被宿主注入的 git 配置改写（全局 / 系统配置、命令级配置、成对的环境配置、模板目录里的
# 钩子、定位类变量都不生效），以及只新建、不接管已有的仓库。宿主来源全部是合成的，只在临时目录里运行，
# 不访问网络，不读真实仓库。
# 运行：bash scripts/sandbox_git_hermetic_test.sh
set -uo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=release_test_pass_stub.sh
source "$HERE/release_test_pass_stub.sh"
TMP=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-sandbox-git-test.XXXXXX") || { echo "sandbox_git_hermetic_test: 无法创建临时目录" >&2; exit 2; }
trap 'rm -rf -- "$TMP"' EXIT
PASS=0; FAILED=0
check() { # check <描述> <命令...>：命令成功记一次通过
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"; else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

# 合成的「宿主来源」：全局配置文件、命令级配置、成对的环境配置都把 core.precomposeUnicode 设成 true 并指向一个
# 会留下标记文件的钩子目录；模板目录里也有同一个钩子；GIT_DIR 等定位类变量指向别处。
HOST=$TMP/host
mkdir -p "$HOST/tpl/hooks"
cat > "$HOST/tpl/hooks/pre-commit" <<'HOOK'
#!/bin/sh
: > "$HOOK_MARKER"
HOOK
chmod +x "$HOST/tpl/hooks/pre-commit"
printf '[core]\n\thooksPath = %s/tpl/hooks\n\tprecomposeUnicode = true\n' "$HOST" > "$HOST/gitconfig"

echo "== 场景 1: 宿主注入的配置、钩子与定位变量不进沙箱 =="
(
  export HOOK_MARKER="$TMP/hook-ran"
  export "GIT_CONFIG_GLOBAL=$HOST/gitconfig" "GIT_CONFIG_SYSTEM=$HOST/gitconfig"
  export GIT_CONFIG_PARAMETERS="'core.precomposeUnicode=true'"
  export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.precomposeUnicode GIT_CONFIG_VALUE_0=true
  export "GIT_TEMPLATE_DIR=$HOST/tpl" "GIT_DIR=$HOST/elsewhere" "GIT_WORK_TREE=$HOST"
  sb_git_init "$TMP/repo" >"$TMP/s1.out" 2>&1; RC=$?; echo "init_rc=$RC" >"$TMP/s1.rc"
  R="git -C $TMP/repo"
  $R config --show-origin --list >"$TMP/s1.cfg" 2>&1
  {
    echo "dotgit_dir=$([[ -d "$TMP/repo/.git" ]] && echo yes || echo no)"
    echo "gitdir_env=${GIT_DIR-unset}"
    echo "precompose=$($R config --get core.precomposeUnicode)"
    echo "hooks=$($R config --show-origin --get core.hooksPath)"
    echo "excludes=$($R config --show-origin --get core.excludesFile)"
    echo "nosystem=${GIT_CONFIG_NOSYSTEM-unset} global=${GIT_CONFIG_GLOBAL-unset}"
    echo "ident=${GIT_AUTHOR_NAME:-}/${GIT_AUTHOR_EMAIL:-}/${GIT_COMMITTER_NAME:-}/${GIT_COMMITTER_EMAIL:-}"
    echo "hook_marker_after_init=$([[ -e "$HOOK_MARKER" ]] && echo yes || echo no)"
    : > "$TMP/repo/f"; $R add f; $R commit -qm init; echo "commit_rc=$?"
    echo "hook_marker_after_commit=$([[ -e "$HOOK_MARKER" ]] && echo yes || echo no)"
    echo "elsewhere=$([[ -e "$HOST/elsewhere" ]] && echo yes || echo no)"
    echo "tpl_hook_copied=$([[ -e "$TMP/repo/.git/hooks/pre-commit" ]] && echo yes || echo no)"
  } >>"$TMP/s1.rc"
)
check "sb_git_init 在宿主注入下照常成功，.git 是目标下的目录（GIT_DIR 被清掉）" grep -qx 'init_rc=0' "$TMP/s1.rc"
check "仓库建在目标之下" grep -qx 'dotgit_dir=yes' "$TMP/s1.rc"
check "sb_git_init 之后 GIT_DIR 已不在环境里" grep -qx 'gitdir_env=unset' "$TMP/s1.rc"
check "定位变量指向的别处没有被建出任何东西" grep -qx 'elsewhere=no' "$TMP/s1.rc"
check "生效配置里没有任何一条来自宿主文件（全局 / 系统 / 命令级 / 成对配置都被清掉）" bash -c '! grep -qF -- "$1" "$2"' _ "$HOST" "$TMP/s1.cfg"
check "宿主注入的 core.precomposeUnicode 不生效" grep -qx 'precompose=' "$TMP/s1.rc"
check "core.hooksPath 只来自仓库配置、等于 /dev/null" grep -qxE 'hooks=file:\s*\.git/config\s*/dev/null' "$TMP/s1.rc"
check "全局忽略规则只来自固定值 /dev/null" grep -qxE 'excludes=command line:\s*/dev/null' "$TMP/s1.rc"
check "隔离后不再读宿主的全局 / 系统配置文件" grep -qx 'nosystem=1 global=/dev/null' "$TMP/s1.rc"
check "环境里的作者与提交者身份是固定值（不靠仓库级配置兜底）" grep -qx 'ident=t/t@t/t/t@t' "$TMP/s1.rc"
check "宿主模板目录里的钩子没有被复制进仓库" grep -qx 'tpl_hook_copied=no' "$TMP/s1.rc"
check "提交成功，且宿主钩子一次都没有跑" bash -c 'grep -qx "commit_rc=0" "$1" && grep -qx "hook_marker_after_commit=no" "$1" && grep -qx "hook_marker_after_init=no" "$1"' _ "$TMP/s1.rc"

echo "== 场景 2: 只新建、不接管已有的仓库 =="
mkdir -p "$TMP/old/.git"; echo stale > "$TMP/old/.git/stale-file"
( sb_git_init "$TMP/old" ) >"$TMP/s2.out" 2>&1; RC=$?
check "目标已有 .git → 以 1 失败" test "$RC" -eq 1
check "失败说明：只新建、不接管" grep -q '只新建、不接管' "$TMP/s2.out"
check "旧的 .git 原样保留、没有被初始化" bash -c '[[ -f "$1/.git/stale-file" && ! -e "$1/.git/HEAD" ]]' _ "$TMP/old"
sb_git_init --bare "$TMP/b.git" >/dev/null 2>&1; RC0=$?
( sb_git_init --bare "$TMP/b.git" ) >"$TMP/s2b.out" 2>&1; RC=$?
check "bare 目标已是仓库 → 以 1 失败（第一次新建成功）" test "$RC0" -eq 0 -a "$RC" -eq 1
mkdir -p "$TMP/empty-bare.git"
check "bare 目标是夹具建好的空目录 → 照常新建" sb_git_init --bare "$TMP/empty-bare.git"

echo "== 场景 3: 分支与仓库级固定配置 =="
sb_git_init "$TMP/main" && sb_git_init -b other "$TMP/other"
check "未给 -b 时分支是 main" bash -c '[[ "$(git -C "$1" symbolic-ref --short HEAD)" == main ]]' _ "$TMP/main"
check "-b other 指定分支" bash -c '[[ "$(git -C "$1" symbolic-ref --short HEAD)" == other ]]' _ "$TMP/other"
check "签名全关、身份固定（提交不依赖宿主的 gpg 与身份）" bash -c '
  r=$(git -C "$1" config --get commit.gpgsign; git -C "$1" config --get tag.gpgsign; git -C "$1" config --get push.gpgsign; git -C "$1" config --get user.name; git -C "$1" config --get user.email)
  [[ "$r" == "false
false
false
t
t@t" ]]' _ "$TMP/main"
( sb_git_init ) >"$TMP/s3.out" 2>&1; RC=$?
check "不带目录 → 用法错误，以 1 失败" test "$RC" -eq 1
check "用法说明里写着调用方式" grep -q 'sb_git_init \[--bare\] \[-b' "$TMP/s3.out"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
