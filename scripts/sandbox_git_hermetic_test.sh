#!/usr/bin/env bash
# 离线自测：发版自测共用的沙箱 git 隔离（scripts/release_test_pass_stub.sh 的 sb_git_root / sb_git_hermetic /
# sb_git_init）。两件事分开守：沙箱不被宿主改写（环境隔离），夹具之外不被写入（位置契约：仓库只能新建在登记的
# 夹具根之下，符号链接 / gitfile / 已有仓库 / 名单外的 GIT_* 一律在动 git 之前拒绝）。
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
trap 'rm -rf -- "$TMP" "${OTHER:-}"' EXIT
sb_git_root "$TMP"   # 可信夹具根：本次 mktemp 的目录；sb_git_init 只在它之下建仓库
OTHER=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-sandbox-git-other.XXXXXX")   # 夹具根之外的目录（登记之外的目标必须被拒）
sb_git_hermetic   # 测试进程里的 git 也不读宿主全局/系统配置；宿主注入的变量由各场景在子 shell 里再显式导出
CALLS=$TMP/git-calls.log
# count_git：给测试进程里的 git 调用计数（替身函数记一行再透传真实 git）；git_calls：读计数
count_git() { : > "$CALLS"; git() { echo "$*" >> "$CALLS"; command git "$@"; }; }
git_calls() { if [[ -f "$CALLS" ]]; then wc -l < "$CALLS"; else echo 0; fi; }
# run_case <日志> [VAR=val ...] -- <sb_git_init 参数...>：子 shell 里先 count_git、导出环境，再调 sb_git_init
run_case() {
  local log=$1; shift
  ( count_git
    while (( $# )) && [[ "$1" != -- ]]; do export "$1"; shift; done
    [[ "${1:-}" == -- ]] && shift
    sb_git_init "$@" ) >"$log" 2>&1
}
# refused <日志> <夹具外目录>：一次 git 都没有调用、失败说明点名「没有建在夹具目录」、夹具外目录树完整快照与 $BEFORE 一致
refused() {
  [[ $(git_calls) -eq 0 ]] || { echo "    git 被调用了 $(git_calls) 次" >&2; return 1; }
  grep -q '没有建在夹具目录' "$1" || { echo "    失败说明没有点名夹具目录" >&2; return 1; }
  [[ "${BEFORE:-}" == "$(sb_tree_snapshot "$2")" ]] || { echo "    夹具外的目录树变了" >&2; return 1; }
}
# refused_rc <退出码> <日志> <夹具外目录>：以 1 失败 + refused 的三条（零 git 调用、点名夹具目录、目录树快照不变），
# 四件事记成一条受计数的断言——「零 git 调用」只写在描述里、不进判定的话，删掉拒绝也照样全绿
# refused_case <退出码> <日志> <夹具外目录> <说明正则> [不该存在的路径]：上面四条 + 失败说明匹配 + 可选的「没有被建出来」
refused_rc() { [[ "$1" -eq 1 ]] && refused "$2" "$3"; }
refused_case() { grep -qE "$4" "$2" && { [[ $# -lt 5 ]] || [[ ! -e "$5" ]]; } && refused_rc "$1" "$2" "$3"; }
# pinned_case <退出码> <日志> <被点名的变量名正则> <不该存在的仓库> <不得出现在日志里的值>：场景 12 用——失败说明点名
# 变量、说出「不是 sb_git_hermetic 设的值」或 GIT_CONFIG_GLOBAL 的规则，被改过的值本身不进日志
pinned_case() {
  grep -qE "名单里的 $3不是 sb_git_hermetic 设的值|$3" "$2" && grep -q '没有建在夹具目录' "$2" \
    && ! grep -q -F -- "$5" "$2" && [[ ! -e "$4" ]] && refused "$2" "$HOST"
}
sb_digest() { find "$1" -type f -print0 | sort -z | xargs -0 cat | sha256sum | cut -d' ' -f1; }   # 旧观察者：只比对文件内容
# same_tree <目录> <之前的快照>：目录树完整快照前后一致；empty_dir <目录>：目录不存在或为空
same_tree() { [[ "$(sb_tree_snapshot "$1")" == "$2" ]]; }
empty_dir() { [[ ! -e "$1" || -z "$(ls -A -- "$1" 2>/dev/null)" ]]; }
no_local_hooks_path() { local d; for d in "$@"; do [[ -z "$(git -C "$d" config --local --get core.hooksPath)" ]] || return 1; done; }

PASS=0; FAILED=0
check() { # check <描述> <命令...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

# 合成的宿主来源：全局忽略规则、指定给 git config 的文件、带钩子的模板目录
HOST=$TMP/host
EXT=$HOST/elsewhere   # 场景 7 起：被链接或变量指向的「夹具之外」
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
# 以下各条都是「动 git 之前就拒绝」：rc=1、一次 git 都不调用、被指向的夹具外目录树完整快照前后一致。
# EXT = 「夹具之外」：模拟被链接、被变量指向的别处目录（仍在本次 mktemp 的临时根里，结束时一并删除）。
# OLD = 夹具里的 .git 是指向别处的 gitfile（环境干净）：夹具里已经有 .git 就只新建、不接管 → 拒绝
mkdir -p "$EXT/gitfile-target"; ( sb_git_hermetic; sb_git_init --bare "$EXT/gitfile-target" )
mkdir -p "$TMP/repo-gitfile"; printf 'gitdir: %s\n' "$EXT/gitfile-target" > "$TMP/repo-gitfile/.git"
BEFORE=$(sb_tree_snapshot "$EXT/gitfile-target")
run_case "$TMP/gitfile.out" -- "$TMP/repo-gitfile"; RC=$?
check "夹具里的 .git 是指向夹具外的 gitfile：sb_git_init 以 1 失败" test "$RC" -eq 1
check "gitfile：失败说明点名夹具目录与 sb_git_hermetic" grep -q '没有建在夹具目录.*sb_git_hermetic' "$TMP/gitfile.out"
check "gitfile：一次 git 都没有调用，夹具外的裸仓库没有被写入" refused "$TMP/gitfile.out" "$EXT/gitfile-target"
# 第四轮复核的三个样本：.git 是目录符号链接 / .git/objects 是符号链接 / bare 夹具路径本身是符号链接。
# git 顺着链接往夹具之外写，而且是在任何事后核对之前写——旧的「init 之后核对位置」拦不住前两个的写入、
# 第三个根本不报错。
mkdir -p "$EXT/a/target" "$TMP/repo-link"; ln -s "$EXT/a/target" "$TMP/repo-link/.git"
BEFORE=$(sb_tree_snapshot "$EXT/a"); run_case "$TMP/link.out" -- "$TMP/repo-link"; RC=$?
check "样本 1（.git 是指向夹具外的符号链接）：以 1 失败" test "$RC" -eq 1
check "样本 1：零 git 调用，夹具外的目标目录没有被写入" refused "$TMP/link.out" "$EXT/a"
check "样本 1：失败说明点名符号链接" grep -q '符号链接' "$TMP/link.out"
mkdir -p "$TMP/repo-obj/.git" "$EXT/b"; ln -s "$EXT/b" "$TMP/repo-obj/.git/objects"
BEFORE=$(sb_tree_snapshot "$EXT/b"); run_case "$TMP/obj.out" -- "$TMP/repo-obj"; RC=$?
check "样本 2（.git/objects 是指向夹具外的符号链接）：以 1 失败、零 git 调用、夹具外没有被写入" refused_rc "$RC" "$TMP/obj.out" "$EXT/b"
check "样本 2：链接指向的目录仍然是空的" empty_dir "$EXT/b"
check "样本 2：失败说明点名符号链接" grep -q '符号链接' "$TMP/obj.out"
mkdir -p "$EXT/c"; ln -s "$EXT/c" "$TMP/repo-c.git"
BEFORE=$(sb_tree_snapshot "$EXT/c"); run_case "$TMP/barelink.out" -- --bare "$TMP/repo-c.git"; RC=$?
check "样本 3（bare 夹具路径本身是符号链接）：以 1 失败、零 git 调用、链接指向的目录没有被写入" refused_rc "$RC" "$TMP/barelink.out" "$EXT/c"
check "样本 3：链接指向的目录仍然是空的" empty_dir "$EXT/c"
check "样本 3：失败说明点名符号链接" grep -q '符号链接' "$TMP/barelink.out"
# bare 的悬空链接：git 会顺着链接把目标目录建出来
ln -s "$EXT/missing" "$TMP/repo-c2.git"
BEFORE=$(sb_tree_snapshot "$EXT"); run_case "$TMP/dangling.out" -- --bare "$TMP/repo-c2.git"; RC=$?
check "bare 夹具是指向不存在路径的悬空链接：以 1 失败、零 git 调用、目标没有被建出来" \
  refused_case "$RC" "$TMP/dangling.out" "$EXT" '符号链接' "$EXT/missing"
check "悬空链接：整棵夹具外目录树与拒绝前一致" same_tree "$EXT" "$BEFORE"
# 夹具路径的中间一级是符号链接：绝对路径与「cd 进去再 init .」（逻辑路径 ≠ 物理路径）两种写法都拒绝
mkdir -p "$EXT/d"; ln -s "$EXT/d" "$TMP/alias-d"
BEFORE=$(sb_tree_snapshot "$EXT/d"); run_case "$TMP/alias1.out" -- "$TMP/alias-d/repo"; RC=$?
check "夹具路径的中间一级是符号链接（绝对路径写法）：以 1 失败、零 git 调用、链接指向的目录里没有被建出仓库" \
  refused_case "$RC" "$TMP/alias1.out" "$EXT/d" '符号链接' "$EXT/d/repo"
( cd "$TMP/alias-d" && count_git && sb_git_init . ) >"$TMP/alias2.out" 2>&1; RC=$?
check "中间一级是符号链接（cd 进去再 init .）：以 1 失败、零 git 调用、失败说明点名符号链接、链接目标目录树不变" \
  refused_case "$RC" "$TMP/alias2.out" "$EXT/d" '没有建在夹具目录.*符号链接'
# 别名指向夹具根之内、但别名本身在夹具根之外：从别名进去之后逻辑路径不在夹具根之下 → 拒绝
mkdir -p "$TMP/real-e"; ln -s "$TMP/real-e" "$OTHER/alias-e"
BEFORE=$(sb_tree_snapshot "$TMP/real-e")
( cd "$OTHER/alias-e" && count_git && sb_git_init . ) >"$TMP/alias3.out" 2>&1; RC=$?
alias3_case() { [[ -z "$(ls -A -- "$TMP/real-e")" ]] && refused_rc "$RC" "$TMP/alias3.out" "$TMP/real-e"; }
check "从夹具根之外的别名目录进去 init .：以 1 失败、零 git 调用、没有被建出任何东西" alias3_case
# 目标在登记的夹具根之外（绝对路径、bare 两种写法）：拒绝，夹具根之外的目录树不变
BEFORE=$(sb_tree_snapshot "$OTHER")
run_case "$TMP/outside1.out" -- "$OTHER/direct"; RC1=$?
run_case "$TMP/outside2.out" -- --bare "$OTHER/direct.git"; RC2=$?
check "目标在登记的夹具根之外（普通 / bare）：都以 1 失败" test "$RC1" -eq 1 -a "$RC2" -eq 1
check "夹具根之外：两份失败说明都点名夹具根" bash -c \
  'grep -q "没有建在夹具目录.*夹具根" "$1" && grep -q "没有建在夹具目录.*夹具根" "$2"' _ "$TMP/outside1.out" "$TMP/outside2.out"
check "夹具根之外：两次都是零 git 调用、失败说明点名夹具目录、整棵目录树与之前一致" \
  refused "$TMP/outside1.out" "$OTHER" && refused "$TMP/outside2.out" "$OTHER"
outside_msg() { ! grep -F -e "$OTHER/direct" "$1" "$2" && grep -q -F "没有建在夹具目录 $TMP 里" "$1" && grep -q -F "没有建在夹具目录 $TMP 里" "$2"; }
check "夹具根之外：失败说明只点名登记的夹具根，不回显夹具根之外的目标路径（两种拼法）" \
  outside_msg "$TMP/outside1.out" "$TMP/outside2.out"
# 下面两条看的「夹具外目录」用 $HOST：日志文件写在 $TMP 里，拿 $TMP 做快照会被自己的日志改掉
BEFORE=$(sb_tree_snapshot "$HOST")
( unset SB_ROOT; count_git; sb_git_init "$TMP/repo-noroot" ) >"$TMP/noroot.out" 2>&1; RC=$?
check "没有登记夹具根（忘了调 sb_git_root）：以 1 失败、零 git 调用、没有建出任何东西" \
  refused_case "$RC" "$TMP/noroot.out" "$HOST" '（未登记）.*sb_git_root' "$TMP/repo-noroot"
# 路径里带 ..：规范化后可能落到夹具根之外，一律拒绝（夹具路径不跨目录回溯）；失败说明同样不回显目标拼法
run_case "$TMP/dotdot.out" -- "$TMP/repo-x/../../$OTHER/dotdot"; RC=$?
dotdot_case() { ! grep -F -e "$OTHER/dotdot" "$TMP/dotdot.out" && refused_case "$RC" "$TMP/dotdot.out" "$HOST" '无法规范化' "$OTHER/dotdot"; }
check "路径里带 ..：以 1 失败、零 git 调用、没有建出任何东西、失败说明不回显目标拼法" dotdot_case
# 已有仓库只新建、不接管（环境干净）：普通仓库、bare 仓库各初始化一次之后再调 → 以 1 失败，仓库树一个字节不变。
# bare 仓库本身就是 git 目录——只检查「有没有 .git」会把一个现成的 bare 仓库接管掉。
sb_git_hermetic; sb_git_init "$TMP/repo-again" && sb_git_init --bare "$TMP/repo-again.git" || { echo "test-setup: 正常初始化失败" >&2; exit 2; }
BEFORE=$(sb_tree_snapshot "$TMP/repo-again"); run_case "$TMP/again.out" -- "$TMP/repo-again"; RC1=$?
BEFORE_1=$BEFORE; BEFORE=$(sb_tree_snapshot "$TMP/repo-again.git"); run_case "$TMP/again-bare.out" -- --bare "$TMP/repo-again.git"; RC2=$?
BEFORE_2=$BEFORE
BEFORE=$BEFORE_1
check "已有的普通仓库再初始化：以 1 失败、零 git 调用、仓库树完整快照不变" refused_rc "$RC1" "$TMP/again.out" "$TMP/repo-again"
BEFORE=$BEFORE_2
check "已有的 bare 仓库再初始化：以 1 失败、零 git 调用、仓库树完整快照不变" refused_rc "$RC2" "$TMP/again-bare.out" "$TMP/repo-again.git"
# 事后核对留着兜底（用替身让 rev-parse 报错位置 / 查询失败，模拟没被事前检查覆盖到的定位异常）：不写任何配置
( git() { [[ "$*" == *"rev-parse --absolute-git-dir" ]] && { echo "$EXT/elsewhere/.git"; return 0; }; command git "$@"; }
  sb_git_init "$TMP/repo-post1" ) >"$TMP/post1.out" 2>&1; RC=$?
( git() { [[ "$*" == *"rev-parse --absolute-git-dir" ]] && return 128; command git "$@"; }
  sb_git_init "$TMP/repo-post2" ) >"$TMP/post2.out" 2>&1; RC2=$?
check "init 之后核对：实际 git 目录在别处 / 查询失败 → 都以 1 失败并点名夹具目录" bash -c \
  '[[ "$1" -eq 1 && "$2" -eq 1 ]] && grep -q "没有建在夹具目录" "$3" && grep -q "没有建在夹具目录" "$4"' _ "$RC" "$RC2" "$TMP/post1.out" "$TMP/post2.out"
check "事后核对失败时不写任何配置（仓库级 core.hooksPath 为空）" no_local_hooks_path "$TMP/repo-post1" "$TMP/repo-post2"
LOC=$HOST/loc-target   # 定位类变量指向的目录（事先不存在）
in_hostile loc "GIT_DIR=$LOC/.git" "GIT_WORK_TREE=$LOC" "GIT_INDEX_FILE=$LOC/index" \
  "GIT_OBJECT_DIRECTORY=$LOC/objects" "GIT_ALTERNATE_OBJECT_DIRECTORIES=$LOC/objs2" \
  "GIT_COMMON_DIR=$LOC/common" "GIT_NAMESPACE=hostns" >"$TMP/loc.out" 2>&1
check "定位类变量同时指向夹具之外（先 sb_git_hermetic 清掉）：沙箱仓库仍建在夹具目录里且自洽" test $? -eq 0
sed 's/^/       /' "$TMP/loc.out" | grep -v '^ok' | head -n 3
check "定位类变量指向的宿主目录没有被写入任何东西" test ! -e "$LOC"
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
echo "== 场景 9: 正常用法不被误拒（非空夹具 / 新 bare 与预建空目录 / 相对路径与尾斜杠 / 指定分支） =="
# sb_git_init 的调用方都先往夹具里放脚本、配置、SDK 替身再 init（夹具非空是常态），不能要求空目录
mkdir -p "$TMP/ok1/scripts" "$TMP/ok1/app"; echo 'placeholder' > "$TMP/ok1/app/build.gradle.kts"; echo '/home/' > "$TMP/ok1/.gitignore"
BEFORE=$(sb_tree_snapshot "$EXT"); sb_git_hermetic
( cd "$TMP/ok1" && sb_git_init . && git add -A && git commit -qm init ) >"$TMP/ok1.out" 2>&1; RC=$?
check "非空夹具 + cd 进去 init .：rc=0，能直接提交" test "$RC" -eq 0
check "非空夹具：仓库级配置写进了夹具里的仓库，实际 git 目录就是夹具里的 .git" bash -c \
  '[[ "$(git -C "$1" config --get core.hooksPath)" == /dev/null && "$(git -C "$1" rev-parse --absolute-git-dir)" == "$(cd "$1" && pwd -P)/.git" ]]' _ "$TMP/ok1"
sb_git_init --bare "$TMP/ok2.git" && sb_git_init --bare "$TMP/ok3.git" && sb_git_init -b other "$TMP/ok4"; RC=$?
check "新建 bare / 预建的空目录 bare / 指定分支：rc=0，bare 仓库的 git 目录就是夹具目录本身" bash -c \
  '[[ "$1" -eq 0 && "$(git -C "$2" rev-parse --absolute-git-dir)" == "$(cd "$2" && pwd -P)" && "$(git -C "$3" symbolic-ref HEAD)" == refs/heads/other ]]' _ \
  "$RC" "$TMP/ok2.git" "$TMP/ok4"
check "正常初始化只写夹具之内：夹具外目录树不变" test "$BEFORE" = "$(sb_tree_snapshot "$EXT")"
( export "SB_ROOT=$TMP/" SB=$TMP/ok5; mkdir -p "$SB/sub"; cd "$SB" && sb_git_init sub/./ok5 && git -C sub/ok5 rev-parse --is-inside-work-tree ) >"$TMP/ok5.out" 2>&1
check "夹具根带尾斜杠登记 + 相对路径 sub/./ok5：rc=0" grep -qx true "$TMP/ok5.out"
echo "== 场景 10: 观察者自检（目录树完整快照能看出只新建空目录；旧的文件内容摘要看不出） =="
mkdir -p "$EXT/o"; BEFORE=$(sb_tree_snapshot "$EXT/o"); OLD_BEFORE=$(sb_digest "$EXT/o")
mkdir -p "$EXT/o/a" "$EXT/o/a/b"; : > "$EXT/o/empty"
check "只新建空目录与空文件：完整快照前后不同" test "$BEFORE" != "$(sb_tree_snapshot "$EXT/o")"
check "同一种改动，旧的文件内容摘要前后相同（只比对文件内容证明不了没有写入）" test "$OLD_BEFORE" = "$(sb_digest "$EXT/o")"

echo "== 场景 11: 登记的夹具根自己就在符号链接上（根是链接 / 根的上级是链接 / 登记之后被换成链接）: 登记 refused；无视登记的退出码直接设 SB_ROOT，照样在调用 git 之前拒绝 =="
# 登记根此前只看「是不是目录」：根自己或它的上级是符号链接时，git 顺着链接把仓库建到夹具之外（git 自己解析链接，
# init 之后再核对已经晚了）。登记时查一遍；调用时从 / 到目标再查一遍（登记之后根被换成链接同样拒绝）
R2=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-sandbox-git-root.XXXXXX") || { echo "test-setup: 无法创建临时目录" >&2; exit 2; }
R3=$(mktemp -d "${TMPDIR:-/tmp}/alphagps-sandbox-git-root.XXXXXX") || { echo "test-setup: 无法创建临时目录" >&2; exit 2; }
trap 'rm -rf -- "$TMP" "${OTHER:-}" "${R2:-}" "${R3:-}"' EXIT
mkdir -p "$EXT/root-real/sub" "$EXT/parent-real/child" "$EXT/gone"
ln -s "$EXT/root-real" "$R2/root-link"; ln -s "$EXT/parent-real" "$R2/parent-link"
BEFORE=$(sb_tree_snapshot "$EXT")
# root_refused <退出码> <日志> <被点名的那一级链接>：sb_git_root 以 2 失败 + 点名符号链接 + 零 git 调用 + 链接目标目录树不变
root_refused() { [[ "$1" -eq 2 ]] && grep -q "符号链接" "$2" && grep -q -F "$3" "$2" && [[ $(git_calls) -eq 0 ]] \
  && test "$BEFORE" = "$(sb_tree_snapshot "$EXT")"; }
( count_git; sb_git_root "$R2/root-link" ) >"$TMP/root-link.out" 2>&1; RC=$?
check "登记一个符号链接当夹具根：sb_git_root 以 2 失败、点名符号链接、零 git 调用、链接指向的目录树不变" \
  root_refused "$RC" "$TMP/root-link.out" root-link
( count_git; sb_git_root "$R2/parent-link/child" ) >"$TMP/parent-link.out" 2>&1; RC=$?
check "登记的夹具根的上级是符号链接：sb_git_root 以 2 失败、点名那一级链接、零 git 调用、链接指向的目录树不变" \
  root_refused "$RC" "$TMP/parent-link.out" parent-link
# 调用方无视 sb_git_root 的退出码、直接把链接设成 SB_ROOT：调用 git 之前仍然拒绝（两条都是 refused 的三条）
sb_git_hermetic
( export "SB_ROOT=$R2/root-link"; count_git; sb_git_init "$R2/root-link/sub/repo" ) >"$TMP/bypass1.out" 2>&1; RC=$?
check "绕过登记、把符号链接设成夹具根：以 1 失败、零 git 调用、链接指向的目录里没有被建出仓库" \
  refused_case "$RC" "$TMP/bypass1.out" "$EXT" '符号链接' "$EXT/root-real/sub/repo"
( export "SB_ROOT=$R2/parent-link/child"; count_git; sb_git_init "$R2/parent-link/child/repo" ) >"$TMP/bypass2.out" 2>&1; RC=$?
check "绕过登记、夹具根的上级是符号链接：以 1 失败、零 git 调用、链接指向的目录里没有被建出仓库" \
  refused_case "$RC" "$TMP/bypass2.out" "$EXT" '符号链接' "$EXT/parent-real/child/repo"
# 规规矩矩登记一个真目录，登记之后目录被换成符号链接：调用时从 / 查到这一级就拒绝
( sb_git_root "$R3" && printf '%s' "$SB_ROOT" >"$TMP/r3.path" ) || { echo "test-setup: 登记真目录失败" >&2; exit 2; }
rmdir -- "$R3" && ln -s "$EXT/gone" "$R3"
BEFORE=$(sb_tree_snapshot "$EXT")
( export "SB_ROOT=$(cat "$TMP/r3.path")"; count_git; sb_git_init "$R3/repo" ) >"$TMP/gone.out" 2>&1; RC=$?
check "登记之后夹具根被换成符号链接：以 1 失败、零 git 调用、链接指向的目录树不变、没有建出仓库" \
  refused_case "$RC" "$TMP/gone.out" "$EXT" '符号链接' "$EXT/gone/repo"
echo "== 场景 12: 隔离之后又被改过的 GIT_* 值（换掉成对配置 / 缺一个值 / 多出成对的键 / 夹具根之外的 GIT_CONFIG_GLOBAL）: 只看变量名不够，调用 git 之前按值拒绝 =="
# sb_git_hermetic 清过一遍之后，宿主或测试自己再注入 GIT_CONFIG_COUNT=1 + core.hooksPath → 变量名都在名单里，
# 值却不是隔离设的那一组；不按值拒绝的话，带钩子的模板就这样进了 git init
sb_git_hermetic
BEFORE=$(sb_tree_snapshot "$HOST")
( export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.hooksPath "GIT_CONFIG_VALUE_0=$HOST/tpl/hooks"; count_git; sb_git_init "$TMP/repo-pin1" ) >"$TMP/pairs.out" 2>&1; RC=$?
check "隔离之后换成宿主的成对配置（GIT_CONFIG_COUNT=1 + core.hooksPath 指向带钩子的模板）：以 1 失败、零 git 调用、没有建出仓库" \
  pinned_case "$RC" "$TMP/pairs.out" 'GIT_CONFIG_(COUNT|KEY_0|VALUE_0) ' "$TMP/repo-pin1" "$HOST/tpl/hooks"
( export "GIT_CONFIG_VALUE_0=x =y z"; count_git; sb_git_init "$TMP/repo-eq" ) >"$TMP/eq.out" 2>&1; RC=$?
check "成对配置的值里带等号和空格：以 1 失败、零 git 调用、没有建出仓库、失败说明不回显那个值" \
  pinned_case "$RC" "$TMP/eq.out" 'GIT_CONFIG_VALUE_0 ' "$TMP/repo-eq" 'x =y z'
( unset GIT_CONFIG_VALUE_1; count_git; sb_git_init "$TMP/repo-missing" ) >"$TMP/missing.out" 2>&1; RC=$?
check "成对配置缺一个值（GIT_CONFIG_VALUE_1 没导出）：以 1 失败、零 git 调用、没有建出仓库、失败说明点这个名字" \
  pinned_case "$RC" "$TMP/missing.out" 'GIT_CONFIG_VALUE_1 ' "$TMP/repo-missing" none
( export GIT_CONFIG_KEY_2=init.templateDir GIT_CONFIG_VALUE_2="$HOST/tpl"; count_git; sb_git_init "$TMP/repo-extra" ) >"$TMP/extra.out" 2>&1; RC=$?
check "隔离之后多出一对配置（GIT_CONFIG_KEY_2 / VALUE_2）：以 1 失败、零 git 调用、没有建出仓库" \
  pinned_case "$RC" "$TMP/extra.out" 'GIT_CONFIG_KEY_2 ' "$TMP/repo-extra" "$HOST/tpl"
( export "GIT_CONFIG_GLOBAL=$OTHER/gitconfig"; count_git; sb_git_init "$TMP/repo-global" ) >"$TMP/global.out" 2>&1; RC=$?
check "GIT_CONFIG_GLOBAL 换成夹具根之外的文件：以 1 失败、零 git 调用、没有建出仓库、失败说明不回显那个路径" \
  pinned_case "$RC" "$TMP/global.out" 'GIT_CONFIG_GLOBAL 只能是' "$TMP/repo-global" "$OTHER/gitconfig"
: > "$TMP/sandbox.gitconfig"
( export "GIT_CONFIG_GLOBAL=$TMP/sandbox.gitconfig"; count_git; sb_git_init "$TMP/repo-ok-global" && git -C "$TMP/repo-ok-global" rev-parse --is-inside-work-tree ) >"$TMP/ok-global.out" 2>&1
check "GIT_CONFIG_GLOBAL 指向夹具根之下的文件（测试自己写的沙箱配置）：rc=0、不误拒、夹具外目录树不变" \
  grep -qx true "$TMP/ok-global.out" && test "$BEFORE" = "$(sb_tree_snapshot "$HOST")"
no_pin_repo() { local d; for d in pin1 eq missing extra global; do [[ ! -e "$TMP/repo-$d" ]] || return 1; done; }
check "场景 12：五次拒绝都没有在夹具里建出仓库" no_pin_repo

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
