#!/usr/bin/env bash
# 仅供离线自测：在沙箱内创建 pass 替身与虚构凭据，绝不调用系统 pass。
make_test_pass() { # <bin目录> <沙箱 HOME>
  local bin=$1 home=$2
  mkdir -p "$bin" "$home/.fake-pass"
  printf '%s\n' '~/.config/alphagps/signing/release.jks' > "$home/.fake-pass/store-file"
  printf '%s\n' release > "$home/.fake-pass/key-alias"
  printf '%s\n' fake-store-password > "$home/.fake-pass/store-password"
  printf '%s\n' fake-key-password > "$home/.fake-pass/key-password"
  cat > "$bin/pass" <<'STUB'
#!/usr/bin/env bash
[[ $# == 2 && $1 == show && $2 == android/release-shared/* ]] || exit 1
name=${2#android/release-shared/}
case "$name" in store-file|store-password|key-alias|key-password) ;; *) exit 1 ;; esac
[[ -f "$HOME/.fake-pass/$name" ]] || exit 1
exec cat "$HOME/.fake-pass/$name"
STUB
  chmod +x "$bin/pass"
}

# 仅供离线自测：新建自带隔离配置的沙箱 git 仓库，不随宿主全局/系统 git 配置变化。
#   sb_git_root <目录>              登记本次测试的可信夹具根（自己 mktemp -d 出来的那个目录），导出给子 shell
#   sb_git_init [--bare] [-b <分支>] <目录>
# 等价于 git init（未给 -b 时分支固定 main），随后写入仓库级配置：core.hooksPath=/dev/null
# （不跑任何钩子，包括宿主全局 hooksPath 指向的 pre-commit；不加 --no-verify）、
# commit/tag/push.gpgsign=false、user.name/user.email（提交不依赖宿主身份）。
# 契约：仓库只能新建在可信夹具根之下，被拒时夹具之外一个字节都不写；失败说明只点名登记的夹具根与固定的
# 原因，不回显目标路径。git 自己解析符号链接与 gitfile，写入发生在任何事后核对之前，所以保证全部放在
# 动 git 之前——下面任一条不成立就以 1 失败，且一次 git 都不调用：
#   ① 环境里没有名单之外的 GIT_*（定位类 GIT_DIR / GIT_WORK_TREE / GIT_INDEX_FILE / GIT_OBJECT_DIRECTORY…、
#      命令级配置等宿主注入的变量）；名单里的变量只能是 sb_git_hermetic 设的那一组值（隔离之后又被改过的
#      成对配置、文件覆盖在调用 git 之前拒绝；名单之外的下标同样拒绝），GIT_CONFIG_GLOBAL 另可以是夹具根
#      之下的文件（沙箱自己要「全局」配置时）；
#   ② 目标在 sb_git_root 登记的夹具根之下；
#   ③ 从 / 到目标的每一级都不是符号链接——夹具根自己、它的上级、根到目标的中间级都算（夹具路径是链接时
#      git 会把仓库建到链接指向的地方并返回 0）；sb_git_root 登记时查一遍，调用时再查一遍（登记之后根被
#      换成链接同样拒绝）；
#   ④ 目标之下没有任何符号链接（.git 或 .git/objects 是链接时，git 顺着链接往夹具之外写）；
#   ⑤ 普通仓库：夹具里不得已有 .git（目录、文件、悬空链接都算；只新建、不接管旧仓库，旧配置里的
#      hooksPath / fsmonitor 也就进不来）；bare 仓库：目标必须是新的，或是夹具建好的空目录
#      （bare 仓库本身就是 git 目录，只看「有没有 .git」会接管一个现成的仓库）。
# init 之后再核对 rev-parse --absolute-git-dir 就是夹具里的那个目录（查询失败或位置不符以 1 失败，
# 不写任何配置）。名单 = sb_git_hermetic 自己设的那一组。调用方先调 sb_git_root 与 sb_git_hermetic。
# 可信边界 = 本次测试自己建的那棵夹具树（没有别的写入者）。
sb_git_root() { # sb_git_root <目录>：登记可信夹具根（从 / 到它的每一级都不能是符号链接；不是 → rc=2）
  [[ $# == 1 && -n "$1" && -d "$1" ]] \
    || { echo "sb_git_root: 可信夹具根不是一个目录（用法：sb_git_root <本次 mktemp 的目录>）" >&2; return 2; }
  local root bad
  [[ "$1" == /* ]] && root=$1 || root=$PWD/$1
  root=$(sb_normpath "$root") || { echo "sb_git_root: 可信夹具根路径无法规范化（不要用 ..）" >&2; return 2; }
  if bad=$(sb_first_symlink "$root"); then
    echo "sb_git_root: 可信夹具根的路径上有一级是符号链接（$bad）：换一个路径上没有链接的目录" >&2
    return 2
  fi
  SB_ROOT=$root
  export SB_ROOT
}

sb_normpath() { # <绝对路径> → 去掉空段与「.」的规范形式；遇到「..」返回 3（夹具路径不跨目录回溯）
  [[ $1 == /* ]] || return 3
  local -a parts; local c out=''
  IFS=/ read -r -a parts <<< "$1"
  for c in "${parts[@]}"; do
    [[ -z "$c" || "$c" == . ]] && continue
    [[ "$c" == .. ]] && return 3
    out+="/$c"
  done
  printf '%s\n' "${out:-/}"
}

sb_first_symlink() { # <绝对规范路径>：从 / 到它的每一级里的第一个符号链接（有 → rc=0 并输出那一级的名字；
  # 没有 → rc=1、无输出）。只看路径本身、不解析链接目标：夹具路径上不该有链接。
  local -a parts; local c p=''
  IFS=/ read -r -a parts <<< "$1"
  for c in "${parts[@]}"; do
    [[ -z "$c" ]] && continue
    p+="/$c"
    [[ -L "$p" ]] && { printf '%s\n' "$c"; return 0; }
  done
  return 1
}

sb_git_refuse() { # sb_git_refuse <原因>：统一的拒绝说明（一次 git 都没有调用）。只点名登记的夹具根，
  # 不回显目标路径：被拒的目标可能在夹具之外（宿主给的路径），它的拼法不进日志
  echo "sb_git_init: 仓库没有建在夹具目录 ${SB_ROOT:-（未登记）} 里：$1（一次 git 都没有调用；先调 sb_git_hermetic 清掉宿主注入的变量，仓库只能新建在 sb_git_root 登记的夹具根之下）" >&2
}

sb_git_init() {
  local bare=() branch=main dir=""
  while (( $# )); do
    case "$1" in
      --bare) bare=(--bare) ;;
      -b) branch=$2; shift ;;
      *) dir=$1 ;;
    esac
    shift
  done
  [[ -n "$dir" ]] || { echo "sb_git_init: 缺目录" >&2; return 2; }
  # ① 环境：名单之外的 GIT_* 一律先拒绝
  local v stray=''
  while IFS= read -r v; do stray=$v; done < <(compgen -e | grep '^GIT_' \
    | grep -vE '^GIT_(CONFIG_NOSYSTEM|CONFIG_GLOBAL|ATTR_NOSYSTEM|CONFIG_COUNT|CONFIG_KEY_[0-9]+|CONFIG_VALUE_[0-9]+|NO_REPLACE_OBJECTS|NO_LAZY_FETCH|GRAFT_FILE|TERMINAL_PROMPT|MERGE_AUTOEDIT|AUTHOR_NAME|AUTHOR_EMAIL|COMMITTER_NAME|COMMITTER_EMAIL)$' \
    || true)
  if [[ -n "$stray" ]]; then
    sb_git_refuse "环境里还有名单之外的 GIT_*（$stray）"
    return 1
  fi
  # ② 目标在登记的夹具根之下
  [[ -n "${SB_ROOT:-}" ]] || { sb_git_refuse "没有登记可信夹具根（先调 sb_git_root <本次 mktemp 的目录>）"; return 1; }
  local root target=''
  root=$(sb_normpath "${SB_ROOT:?}") || { sb_git_refuse "夹具根路径无法规范化"; return 1; }
  if [[ "$dir" == /* ]]; then target=$(sb_normpath "$dir") || { sb_git_refuse "目标路径无法规范化（路径里不要用 ..）"; return 1; }
  else target=$(sb_normpath "$PWD/$dir") || { sb_git_refuse "目标路径无法规范化（路径里不要用 ..）"; return 1; }
  fi
  if [[ "$target" != "$root" ]]; then
    [[ "$target" == "$root"/* ]] || { sb_git_refuse "目标不在登记的夹具根之下"; return 1; }
  fi
  # ①' 名单里的变量只能是 sb_git_hermetic 设的那一组值：隔离之后又被改过的成对配置、文件覆盖在这里拒绝
  #    （只看变量名不够：改过的值同样会把夹具写的配置压掉）。GIT_CONFIG_GLOBAL 另可以是夹具根之下的文件。
  #    只看导出的变量（git 只读环境）；没导出的 shell 变量 git 看不到，不用管
  local -A pinned=(
    [GIT_CONFIG_NOSYSTEM]=1 [GIT_ATTR_NOSYSTEM]=1 [GIT_CONFIG_COUNT]=2
    [GIT_CONFIG_KEY_0]=core.excludesFile [GIT_CONFIG_VALUE_0]=/dev/null
    [GIT_CONFIG_KEY_1]=advice.graftFileDeprecated [GIT_CONFIG_VALUE_1]=false
    [GIT_NO_REPLACE_OBJECTS]=1 [GIT_NO_LAZY_FETCH]=1 [GIT_GRAFT_FILE]=/dev/null
    [GIT_TERMINAL_PROMPT]=0 [GIT_MERGE_AUTOEDIT]=no
    [GIT_AUTHOR_NAME]=t [GIT_AUTHOR_EMAIL]=t@t [GIT_COMMITTER_NAME]=t [GIT_COMMITTER_EMAIL]=t@t
  )
  local n g
  while IFS= read -r n; do
    [[ -n "${pinned[$n]+x}" ]] || { sb_git_refuse "名单里的 $n 不是 sb_git_hermetic 设的值（隔离之后又被改过）"; return 1; }
  done < <(compgen -e | grep -E '^GIT_CONFIG_(KEY|VALUE)_[0-9]+$')
  for n in "${!pinned[@]}"; do
    g=$(printenv "$n") || g=''
    [[ "$g" == "${pinned[$n]}" ]] || { sb_git_refuse "名单里的 $n 不是 sb_git_hermetic 设的值（先调 sb_git_hermetic；隔离之后又被改过的值在调用 git 之前拒绝）"; return 1; }
  done
  g=$(printenv GIT_CONFIG_GLOBAL) || g=''
  if [[ "$g" != /dev/null ]]; then
    [[ "$g" == "$root"/* && -z "$(sb_first_symlink "$g")" ]] \
      || { sb_git_refuse "GIT_CONFIG_GLOBAL 只能是 /dev/null 或夹具根之下的文件（路径上不能有符号链接）"; return 1; }
  fi
  # ③ 从 / 到目标的每一级都不是符号链接（夹具根自己、它的上级、根到目标的中间级）
  local bad
  if bad=$(sb_first_symlink "$target"); then
    sb_git_refuse "夹具根到目标的路径上有一级是符号链接（$bad）"
    return 1
  fi
  # ④ 目标之下没有任何符号链接；⑤ 已有仓库只新建、不接管
  local links=''
  if [[ -e "$target" || -L "$target" ]]; then
    [[ -d "$target" && ! -L "$target" ]] || { sb_git_refuse "目标不是目录"; return 1; }
    links=$(find "$target" -type l -print 2>/dev/null) || { sb_git_refuse "无法检查目标目录"; return 1; }
    [[ -z "$links" ]] || { local l1=${links%%$'\n'*}; sb_git_refuse "夹具里有符号链接（${l1#"$target"/}）"; return 1; }
  fi
  if (( ${#bare[@]} )); then
    if [[ -e "$target" ]]; then
      [[ -d "$target" && -z "$(ls -A -- "$target" 2>/dev/null)" ]] \
        || { sb_git_refuse "bare 夹具不是新建的空目录（已有仓库或已有内容；只新建、不接管旧仓库）"; return 1; }
    fi
  else
    [[ ! -e "$target/.git" && ! -L "$target/.git" ]] \
      || { sb_git_refuse "夹具里已经有 .git（文件、目录或悬空链接都算；只新建、不接管旧仓库）"; return 1; }
  fi
  git -c init.defaultBranch="$branch" init -q "${bare[@]}" "$target" || { sb_git_refuse "git init 失败"; return 1; }
  # 事后核对：实际 git 目录就是夹具里的那个（查询失败或位置不符 → 不写任何配置）
  local want got=''
  want="$(cd -- "$target" && pwd -P)" || { sb_git_refuse "init 之后进不去夹具目录"; return 1; }
  (( ${#bare[@]} )) || want="$want/.git"
  got="$(git -C "$target" rev-parse --absolute-git-dir 2>/dev/null)" || got=''
  [[ -n "$got" && "$got" == "$want" ]] \
    || { sb_git_refuse "init 之后核对，实际 git 目录不在夹具里（查询失败或位置不符），不写任何配置"; return 1; }
  (( ${#bare[@]} )) && return 0
  git -C "$target" config core.hooksPath /dev/null || return 1
  git -C "$target" config commit.gpgsign false || return 1
  git -C "$target" config tag.gpgsign false || return 1
  git -C "$target" config push.gpgsign false || return 1
  git -C "$target" config user.name t || return 1
  git -C "$target" config user.email t@t || return 1
}

# sb_git_hermetic：让当前测试进程及其启动的沙箱脚本里的 git 不读宿主全局/系统配置（钩子、忽略规则、
# insteadOf 改写、凭据助手、签名设置都只来自沙箱自己），并显式给出提交/打 tag 身份。沙箱里需要「全局」
# 配置时（如 credential store）由调用方在调用本函数之后显式传 GIT_CONFIG_GLOBAL=<沙箱文件> 或写仓库级配置。
# 顺序是「先清掉宿主注入的全部 GIT_* 来源，再设夹具自己的变量」：命令级与配置文件覆盖会压过仓库级配置，
# 不清掉的话夹具写的 hooksPath / excludesFile 会被宿主环境改写；定位类变量（GIT_DIR、GIT_WORK_TREE、
# GIT_INDEX_FILE、GIT_OBJECT_DIRECTORY、GIT_ALTERNATE_OBJECT_DIRECTORIES、GIT_COMMON_DIR…）会让 git
# 把仓库、索引或对象建到夹具之外。按前缀整体清除而不是逐个列举：宿主新设的 GIT_* 不会漏。
sb_git_hermetic() {
  local v
  while IFS= read -r v; do unset "$v"; done < <(compgen -e | grep '^GIT_' || true)
  export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
  # 系统级 gitattributes（如 /etc/gitattributes）同样不属于沙箱
  export GIT_ATTR_NOSYSTEM=1
  # 全局忽略规则还有一个与配置无关的默认来源（$XDG_CONFIG_HOME/git/ignore），显式指到 /dev/null 关掉
  # 条目 1：git 读到 grafts 文件（下面设的 /dev/null）会打过时提示，关掉它，免得混进夹具的输出
  export GIT_CONFIG_COUNT=2 GIT_CONFIG_KEY_0=core.excludesFile GIT_CONFIG_VALUE_0=/dev/null \
    GIT_CONFIG_KEY_1=advice.graftFileDeprecated GIT_CONFIG_VALUE_1=false
  # 历史视图与发版脚本一致：夹具里的替换引用 / grafts（宿主另设的 GIT_GRAFT_FILE、仓库的 info/grafts）
  # 不改变 rev-list / diff-tree 看到的历史
  export GIT_NO_REPLACE_OBJECTS=1 GIT_NO_LAZY_FETCH=1 GIT_GRAFT_FILE=/dev/null
  export GIT_TERMINAL_PROMPT=0 GIT_MERGE_AUTOEDIT=no
  # 身份与 sb_git_init 一致（t <t@t>）：不带域名后缀的占位邮箱不会被指纹扫描器的通用邮箱模式命中
  export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t
  export GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t
}

# sb_tree_snapshot <目录>：目录树的完整快照（每一项的相对路径 + 类型 + 链接目标，普通文件另带内容摘要），
# 目录与空文件也算；目录不存在输出 ABSENT。用来证明「被拒的输入没有往夹具之外写任何东西」——只比对
# 文件内容的摘要证明不了（新建两个空目录前后摘要不变）。
sb_tree_snapshot() {
  local d=$1
  [[ -d "$d" ]] || { printf 'ABSENT\n'; return 0; }
  ( cd -- "$d" && find . -mindepth 1 -printf '%y %p %l\n' | LC_ALL=C sort \
      && find . -type f -print0 | LC_ALL=C sort -z | xargs -0 -r sha256sum | LC_ALL=C sort )
}
