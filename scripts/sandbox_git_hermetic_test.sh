#!/usr/bin/env bash
# 离线自测：发版自测共用的沙箱 git 隔离（scripts/release_test_pass_stub.sh 的 sb_git_hermetic / sb_git_init）。
# 宿主环境里的命令级配置（GIT_CONFIG_PARAMETERS）、配置文件覆盖（GIT_CONFIG）、模板目录（GIT_TEMPLATE_DIR）
# 与成对的环境配置（GIT_CONFIG_KEY_n / VALUE_n）会压过或绕开夹具写进沙箱仓库的配置：这里用合成的
# 「宿主来源」逐条守住（沙箱既不被宿主改写，也不改写宿主文件）。所有内容都是合成的，只在临时目录里运行，
# 不访问网络，不读真实仓库。
# 运行：bash scripts/sandbox_git_hermetic_test.sh
set -uo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=release_test_pass_stub.sh
source "$HERE/release_test_pass_stub.sh"
TMP=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-sandbox-git-test.XXXXXX") || { echo "sandbox_git_hermetic_test: 无法创建临时目录" >&2; exit 2; }
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0
check() { # check <描述> <命令...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

# 合成的宿主来源：全局忽略规则、指定给 git config 的文件、带钩子的模板目录
HOST=$TMP/host
mkdir -p "$HOST/tpl/hooks"
printf 'leak-*\n' > "$HOST/ignore"
: > "$HOST/gitconfig"
printf '#!/bin/sh\nexit 1\n' > "$HOST/tpl/hooks/pre-commit"; chmod +x "$HOST/tpl/hooks/pre-commit"

sb_case() { # sb_case <名>：sb_git_hermetic + sb_git_init 后核对沙箱仓库，任一条不成立返回非零
  local repo=$TMP/repo-$1
  rm -rf -- "$repo"
  sb_git_hermetic
  sb_git_init "$repo" || { echo "    sb_git_init 失败" >&2; return 1; }
  [[ $(git -C "$repo" config --local --get core.hooksPath) == /dev/null ]] \
    || { echo "    仓库级 core.hooksPath 没有写进沙箱仓库" >&2; return 1; }
  [[ $(git -C "$repo" config --get core.hooksPath) == /dev/null ]] \
    || { echo "    生效的 core.hooksPath 不是沙箱仓库里的值：$(git -C "$repo" config --get core.hooksPath)" >&2; return 1; }
  [[ $(git -C "$repo" config --get-all core.excludesFile | sort -u) == /dev/null ]] \
    || { echo "    生效的 core.excludesFile 不只来自夹具：$(git -C "$repo" config --get-all core.excludesFile | tr '\n' ' ')" >&2; return 1; }
  [[ ! -e "$repo/.git/hooks/pre-commit" ]] || { echo "    宿主模板的钩子被复制进了沙箱仓库" >&2; return 1; }
  printf 'leak-note\n' > "$repo/leak-note.txt"
  git -C "$repo" add -A || return 1
  git -C "$repo" ls-files --error-unmatch leak-note.txt > /dev/null 2>&1 \
    || { echo "    沙箱文件被宿主的忽略规则忽略" >&2; return 1; }
  [[ ! -s "$HOST/gitconfig" ]] || { echo "    沙箱往宿主的配置文件里写了内容" >&2; return 1; }
}
in_hostile() { # in_hostile <名> <环境赋值...>：在子 shell 里导出宿主注入的变量后再跑 sb_case
  local name=$1; shift
  ( export "$@"; sb_case "$name" )
}

echo "== 场景 1: 无宿主注入（基线） =="
check "基线：sb_git_hermetic + sb_git_init 的沙箱仓库自洽" sb_case base
echo "== 场景 2: 宿主命令级配置（GIT_CONFIG_PARAMETERS） =="
check "GIT_CONFIG_PARAMETERS 指向宿主的忽略规则与钩子目录：不影响沙箱" in_hostile params \
  "GIT_CONFIG_PARAMETERS='core.excludesFile=$HOST/ignore' 'core.hooksPath=$HOST/tpl/hooks'"
echo "== 场景 3: 宿主配置文件覆盖（GIT_CONFIG） =="
check "GIT_CONFIG 指向宿主文件：仓库级配置仍写进沙箱仓库，宿主文件不被改写" in_hostile cfgfile "GIT_CONFIG=$HOST/gitconfig"
echo "== 场景 4: 宿主模板目录（GIT_TEMPLATE_DIR） =="
check "GIT_TEMPLATE_DIR 指向带钩子的模板：钩子不进沙箱仓库" in_hostile tpl "GIT_TEMPLATE_DIR=$HOST/tpl"
echo "== 场景 5: 成对的环境配置（GIT_CONFIG_KEY_n / VALUE_n） =="
check "宿主的 GIT_CONFIG_COUNT 条目：条目 0 被夹具覆盖、其余条目被丢弃" in_hostile pairs \
  "GIT_CONFIG_COUNT=3" "GIT_CONFIG_KEY_0=core.excludesFile" "GIT_CONFIG_VALUE_0=$HOST/ignore" \
  "GIT_CONFIG_KEY_1=core.hooksPath" "GIT_CONFIG_VALUE_1=$HOST/tpl/hooks" \
  "GIT_CONFIG_KEY_2=init.templateDir" "GIT_CONFIG_VALUE_2=$HOST/tpl"
echo "== 场景 6: 三种来源同时注入 =="
check "GIT_CONFIG_PARAMETERS + GIT_CONFIG + GIT_TEMPLATE_DIR 同时注入：沙箱仍自洽" in_hostile all \
  "GIT_CONFIG_PARAMETERS='core.excludesFile=$HOST/ignore' 'core.hooksPath=$HOST/tpl/hooks'" \
  "GIT_CONFIG=$HOST/gitconfig" "GIT_TEMPLATE_DIR=$HOST/tpl"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
