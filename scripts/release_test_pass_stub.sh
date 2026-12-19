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
# 契约：仓库只能新建在可信夹具根之下，被拒时夹具之外一个字节都不写。git 自己解析符号链接与 gitfile，
# 写入发生在任何事后核对之前，所以保证全部放在动 git 之前——下面任一条不成立就以 1 失败，且一次 git 都不调用：
#   ① 环境里没有名单之外的 GIT_*（定位类 GIT_DIR / GIT_WORK_TREE / GIT_INDEX_FILE / GIT_OBJECT_DIRECTORY…、
#      命令级配置等宿主注入的变量）；
#   ② 目标在 sb_git_root 登记的夹具根之下，且从根到目标的每一级都不是符号链接（夹具路径本身是链接时
#      git 会把仓库建到链接指向的地方并返回 0）；
#   ③ 目标之下没有任何符号链接（.git 或 .git/objects 是链接时，git 顺着链接往夹具之外写）；
#   ④ 普通仓库：夹具里不得已有 .git（目录、文件、悬空链接都算；只新建、不接管旧仓库，旧配置里的
#      hooksPath / fsmonitor 也就进不来）；bare 仓库：目标必须是新的，或是夹具建好的空目录
#      （bare 仓库本身就是 git 目录，只看「有没有 .git」会接管一个现成的仓库）。
# init 之后再核对 rev-parse --absolute-git-dir 就是夹具里的那个目录（查询失败或位置不符以 1 失败，
# 不写任何配置）。名单 = sb_git_hermetic 自己设的那一组。调用方先调 sb_git_root 与 sb_git_hermetic。
# 可信边界 = 本次测试自己建的那棵夹具树（没有别的写入者）。
sb_git_root() { # sb_git_root <目录>：登记可信夹具根
  [[ $# == 1 && -n "$1" && -d "$1" ]] \
    || { echo "sb_git_root: 可信夹具根不是一个目录（用法：sb_git_root <本次 mktemp 的目录>）" >&2; return 2; }
  SB_ROOT=$1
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

sb_git_refuse() { # sb_git_refuse <目录> <原因>：统一的拒绝说明（一次 git 都没有调用）
  echo "sb_git_init: 仓库没有建在夹具目录 $1 里：$2（一次 git 都没有调用；先调 sb_git_hermetic 清掉宿主注入的变量，仓库只能新建在 sb_git_root 登记的夹具根之下）" >&2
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
    sb_git_refuse "$dir" "环境里还有名单之外的 GIT_*（$stray）"
    return 1
  fi
  # ② 目标在登记的夹具根之下，且从根到目标的每一级都不是符号链接
  [[ -n "${SB_ROOT:-}" ]] || { sb_git_refuse "$dir" "没有登记可信夹具根（先调 sb_git_root <本次 mktemp 的目录>）"; return 1; }
  local root target rel=''
  root=$(sb_normpath "${SB_ROOT:?}") || { sb_git_refuse "$dir" "夹具根路径无法规范化"; return 1; }
  if [[ "$dir" == /* ]]; then target=$(sb_normpath "$dir") || { sb_git_refuse "$dir" "目标路径无法规范化（路径里不要用 ..）"; return 1; }
  else target=$(sb_normpath "$PWD/$dir") || { sb_git_refuse "$dir" "目标路径无法规范化（路径里不要用 ..）"; return 1; }
  fi
  if [[ "$target" != "$root" ]]; then
    [[ "$target" == "$root"/* ]] || { sb_git_refuse "$dir" "目标不在登记的夹具根之下"; return 1; }
    rel=${target#"$root"/}
  fi
  local -a comps; local c p=$root
  IFS=/ read -r -a comps <<< "$rel"
  for c in "${comps[@]}"; do
    p=$p/$c
    [[ -L "$p" ]] && { sb_git_refuse "$dir" "夹具路径里有一级是符号链接（$c）"; return 1; }
  done
  # ③ 目标之下没有任何符号链接；④ 已有仓库只新建、不接管
  local links=''
  if [[ -e "$target" || -L "$target" ]]; then
    [[ -d "$target" && ! -L "$target" ]] || { sb_git_refuse "$dir" "目标不是目录"; return 1; }
    links=$(find "$target" -type l -print 2>/dev/null) || { sb_git_refuse "$dir" "无法检查目标目录"; return 1; }
    [[ -z "$links" ]] || { local l1=${links%%$'\n'*}; sb_git_refuse "$dir" "夹具里有符号链接（${l1#"$target"/}）"; return 1; }
  fi
  if (( ${#bare[@]} )); then
    if [[ -e "$target" ]]; then
      [[ -d "$target" && -z "$(ls -A -- "$target" 2>/dev/null)" ]] \
        || { sb_git_refuse "$dir" "bare 夹具不是新建的空目录（已有仓库或已有内容；只新建、不接管旧仓库）"; return 1; }
    fi
  else
    [[ ! -e "$target/.git" && ! -L "$target/.git" ]] \
      || { sb_git_refuse "$dir" "夹具里已经有 .git（文件、目录或悬空链接都算；只新建、不接管旧仓库）"; return 1; }
  fi
  git -c init.defaultBranch="$branch" init -q "${bare[@]}" "$target" || { sb_git_refuse "$dir" "git init 失败"; return 1; }
  # 事后核对：实际 git 目录就是夹具里的那个（查询失败或位置不符 → 不写任何配置）
  local want got=''
  want="$(cd -- "$target" && pwd -P)" || { sb_git_refuse "$dir" "init 之后进不去夹具目录"; return 1; }
  (( ${#bare[@]} )) || want="$want/.git"
  got="$(git -C "$target" rev-parse --absolute-git-dir 2>/dev/null)" || got=''
  [[ -n "$got" && "$got" == "$want" ]] \
    || { sb_git_refuse "$dir" "init 之后核对，实际 git 目录不在夹具里（查询失败或位置不符），不写任何配置"; return 1; }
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
