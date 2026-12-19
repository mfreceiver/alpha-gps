#!/usr/bin/env bash
# 离线自测：发版自测共用的沙箱 git 隔离（scripts/release_test_pass_stub.sh 的 sb_git_hermetic / sb_git_init）。
# 宿主环境里的命令级配置（GIT_CONFIG_PARAMETERS）、配置文件覆盖（GIT_CONFIG）、模板目录（GIT_TEMPLATE_DIR）
# 与成对的环境配置（GIT_CONFIG_KEY_n / VALUE_n）会压过或绕开夹具写进沙箱仓库的配置；定位类变量（GIT_DIR、
# GIT_WORK_TREE、GIT_INDEX_FILE、GIT_OBJECT_DIRECTORY…）会让 git 把仓库建到夹具之外；宿主另设的 grafts
# （GIT_GRAFT_FILE）与替换引用（refs/replace、GIT_REPLACE_REF_BASE）会改写沙箱看到的历史：这里用合成的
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

echo "== 场景 7: 宿主的定位类变量（GIT_DIR / GIT_WORK_TREE / GIT_INDEX_FILE / GIT_OBJECT_DIRECTORY…） =="
mkdir -p "$HOST/elsewhere"
# sb_git_init 自己的核对：没先调 sb_git_hermetic、宿主又设了 GIT_DIR 时，仓库建到了别处 → 以 1 失败并点名
( export "GIT_DIR=$HOST/elsewhere/stray.git"
  sb_git_init "$TMP/repo-stray" ) >"$TMP/stray.out" 2>&1; STRAY_RC=$?
check "没先隔离：GIT_DIR 指向夹具之外时 sb_git_init 以 1 失败" test "$STRAY_RC" -eq 1
check "没先隔离：失败说明点名夹具目录与 sb_git_hermetic" grep -q '没有建在夹具目录.*sb_git_hermetic' "$TMP/stray.out"
check "没先隔离：夹具之外没有被建出任何东西（动 git 之前就拒绝）" test ! -e "$HOST/elsewhere/stray.git"
rm -rf -- "$HOST/elsewhere"
# 夹具目录里已经有一个旧 .git 时，只看「.git/HEAD 存在」的核对会被骗过（git init 返回 0）：合成一个夹具外的
# 裸仓库，夹具里放一个只有 HEAD / objects 的旧 .git，再只设 GIT_DIR 调 sb_git_init → 必须失败，裸仓库前后摘要一致
sb_digest() { find "$1" -type f -print0 | sort -z | xargs -0 cat | sha256sum | cut -d' ' -f1; }
( sb_git_hermetic; git init -q --bare "$HOST/elsewhere/stray.git" )
STALE_BEFORE=$(sb_digest "$HOST/elsewhere")
mkdir -p "$TMP/repo-stale/.git/objects"; echo 'ref: refs/heads/main' > "$TMP/repo-stale/.git/HEAD"
( export "GIT_DIR=$HOST/elsewhere/stray.git"; sb_git_init "$TMP/repo-stale" ) >"$TMP/stale.out" 2>&1; STALE_RC=$?
check "夹具里已有旧 .git + 宿主 GIT_DIR：sb_git_init 以 1 失败并点名 sb_git_hermetic" \
  bash -c '[[ "$1" -eq 1 ]] && grep -q "没有建在夹具目录.*sb_git_hermetic" "$2"' _ "$STALE_RC" "$TMP/stale.out"
check "夹具外的裸仓库没有被写入（前后摘要一致）" test "$STALE_BEFORE" = "$(sb_digest "$HOST/elsewhere")"
# 环境干净、但夹具里的 .git 是指向别处的 gitfile：init 之后核对实际 git 目录不在夹具里 → 以 1 失败
mkdir -p "$TMP/repo-gitfile"; printf 'gitdir: %s\n' "$HOST/elsewhere/stray.git" > "$TMP/repo-gitfile/.git"
( sb_git_hermetic; sb_git_init "$TMP/repo-gitfile" ) >"$TMP/gitfile.out" 2>&1; GITFILE_RC=$?
check "夹具里的 .git 文件指向夹具之外：sb_git_init 以 1 失败并点名夹具目录" \
  bash -c '[[ "$1" -eq 1 ]] && grep -q "没有建在夹具目录" "$2"' _ "$GITFILE_RC" "$TMP/gitfile.out"
check "裸仓库仍未被写入" test "$STALE_BEFORE" = "$(sb_digest "$HOST/elsewhere")"
rm -rf -- "$HOST/elsewhere"
in_hostile loc "GIT_DIR=$HOST/elsewhere/.git" "GIT_WORK_TREE=$HOST/elsewhere" "GIT_INDEX_FILE=$HOST/elsewhere/index" \
  "GIT_OBJECT_DIRECTORY=$HOST/elsewhere/objects" "GIT_ALTERNATE_OBJECT_DIRECTORIES=$HOST/elsewhere/objs2" \
  "GIT_COMMON_DIR=$HOST/elsewhere/common" "GIT_NAMESPACE=hostns" >"$TMP/loc.out" 2>&1
check "定位类变量同时指向夹具之外：沙箱仓库仍建在夹具目录里且自洽" test $? -eq 0
sed 's/^/       /' "$TMP/loc.out" | grep -v '^ok' | head -n 3
check "定位类变量指向的宿主目录没有被写入任何东西" test ! -e "$HOST/elsewhere"
echo "== 场景 8: 宿主另设的 grafts 与替换引用（GIT_GRAFT_FILE / GIT_REPLACE_REF_BASE / 仓库里的 info/grafts 与 refs/replace） =="
view_case() { # view_case <环境赋值...>：三提交历史 T → X（加 note）→ Y（删 note），四条改写历史的渠道都布下，
  # 沙箱隔离后 rev-list / diff-tree 仍看到真实历史（X 的改动可见）
  local repo=$TMP/repo-view T X Y
  rm -rf -- "$repo" "$HOST/elsewhere"
  ( (( $# )) && export "$@"
    sb_git_hermetic
    sb_git_init "$repo" || return 1
    echo base > "$repo/f"; git -C "$repo" add f; git -C "$repo" commit -qm base; T=$(git -C "$repo" rev-parse HEAD)
    echo x > "$repo/note"; git -C "$repo" add note; git -C "$repo" commit -qm x; X=$(git -C "$repo" rev-parse HEAD)
    git -C "$repo" rm -q note; git -C "$repo" commit -qm y; Y=$(git -C "$repo" rev-parse HEAD)
    mkdir -p "$HOST/elsewhere"
    printf '%s %s\n' "$Y" "$T" > "$repo/.git/info/grafts"   # Y 的父提交改成 T：X 从 rev-list 里消失
    printf '%s %s\n' "$Y" "$T" > "$HOST/elsewhere/graftfile"
    # 布下 grafts 之后 git 2.47+ 每次解析对象都打印过时提示，这里只关提示（不影响 grafts 是否生效）
    vg() { git -c advice.graftFileDeprecated=false "$@"; }
    vg -C "$repo" update-ref "refs/replace/$X" "$T"          # X 换成 T：Y 的差异变空
    vg -C "$repo" update-ref "refs/replace-host/$X" "$T"
    [[ $(vg -C "$repo" rev-list "$T..HEAD" | wc -l) -eq 2 ]] \
      || { echo "    改写历史的渠道生效了：rev-list 只看到 $(vg -C "$repo" rev-list "$T..HEAD" | wc -l) 个提交" >&2; return 1; }
    [[ "$(vg -C "$repo" diff-tree --no-commit-id --name-only --no-renames -r -m "$Y")" == note ]] \
      || { echo "    改写历史的渠道生效了：Y 相对父提交的差异为空" >&2; return 1; }
    [[ "$(vg -C "$repo" diff-tree --no-commit-id --name-only --no-renames -r -m "$X")" == note ]] || return 1
    rm -rf -- "$HOST/elsewhere"
  )
}
check "仓库里的 info/grafts 与 refs/replace：沙箱仍看到真实历史" view_case
check "宿主的 GIT_GRAFT_FILE 与 GIT_REPLACE_REF_BASE：沙箱仍看到真实历史" \
  view_case "GIT_GRAFT_FILE=$HOST/elsewhere/graftfile" "GIT_REPLACE_REF_BASE=refs/replace-host"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
