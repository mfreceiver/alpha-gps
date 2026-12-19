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
#   sb_git_init [--bare] [-b <分支>] <目录>
# 等价于 git init（未给 -b 时分支固定 main），随后写入仓库级配置：core.hooksPath=/dev/null
# （不跑任何钩子，包括宿主全局 hooksPath 指向的 pre-commit；不加 --no-verify）、
# commit/tag/push.gpgsign=false、user.name/user.email（提交不依赖宿主身份）。
# 仓库必须建在 <目录> 里，分两道：① 动 git 之前先看环境——只要还有名单之外的 GIT_*（定位类 GIT_DIR /
# GIT_WORK_TREE / GIT_INDEX_FILE / GIT_OBJECT_DIRECTORY…、命令级配置等宿主注入的变量）就以 1 失败，
# 夹具之外一个字节都不写（没先调 sb_git_hermetic 时 git init 会把仓库建到别处并返回 0；夹具里已有旧 .git
# 时事后只看文件是否存在会被骗过；夹具里的 .git 是指向别处的 gitfile 时也在这里拒绝）；② init 之后用
# rev-parse --absolute-git-dir 核对实际 git 目录就是夹具里的那个。名单 = sb_git_hermetic 自己设的那一组。调用方先调
# sb_git_hermetic。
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
  local v stray=''
  while IFS= read -r v; do stray=$v; done < <(compgen -e | grep '^GIT_' \
    | grep -vE '^GIT_(CONFIG_NOSYSTEM|CONFIG_GLOBAL|ATTR_NOSYSTEM|CONFIG_COUNT|CONFIG_KEY_[0-9]+|CONFIG_VALUE_[0-9]+|NO_REPLACE_OBJECTS|NO_LAZY_FETCH|GRAFT_FILE|TERMINAL_PROMPT|MERGE_AUTOEDIT|AUTHOR_NAME|AUTHOR_EMAIL|COMMITTER_NAME|COMMITTER_EMAIL)$' \
    || true)
  if [[ -n "$stray" ]]; then
    echo "sb_git_init: 仓库没有建在夹具目录 $dir 里就先被拦下：环境里还有名单之外的 GIT_*（$stray），先调 sb_git_hermetic 清掉宿主注入的变量" >&2
    return 1
  fi
  # 夹具里的 .git 是一个文件（gitfile）时，init 会去重新初始化它指向的那个别处的仓库：同样在动 git 之前拒绝
  if [[ -f "$dir/.git" ]]; then
    echo "sb_git_init: 仓库没有建在夹具目录 $dir 里：夹具里的 .git 是指向别处的文件（gitfile），不是本目录自己的仓库" >&2
    return 1
  fi
  git -c init.defaultBranch="$branch" init -q "${bare[@]}" "$dir" || return 1
  local want got=''
  want="$(cd "$dir" && pwd -P)" || return 1
  (( ${#bare[@]} )) || want="$want/.git"
  got="$(git -C "$dir" rev-parse --absolute-git-dir 2>/dev/null)" || got=''
  [[ "$got" == "$want" ]] \
    || { echo "sb_git_init: 仓库没有建在夹具目录 $dir 里（实际 git 目录在别处；先调 sb_git_hermetic，并检查夹具里的 .git 不是指向别处的文件）" >&2; return 1; }
  (( ${#bare[@]} )) && return 0
  git -C "$dir" config core.hooksPath /dev/null || return 1
  git -C "$dir" config commit.gpgsign false || return 1
  git -C "$dir" config tag.gpgsign false || return 1
  git -C "$dir" config push.gpgsign false || return 1
  git -C "$dir" config user.name t || return 1
  git -C "$dir" config user.email t@t || return 1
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
