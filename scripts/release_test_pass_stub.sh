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

# 仅供离线自测：新建沙箱 git 仓库，不随宿主的全局 / 系统 git 配置变化。
#   sb_git_hermetic                   在当前 shell 里清掉宿主注入的全部 GIT_*，再设一组固定值（见函数体）
#   sb_git_init [--bare] [-b <分支>] <目录>
# 等价于 git init（未给 -b 时分支固定 main；先在内部调一次 sb_git_hermetic），随后写入仓库级配置：
# core.hooksPath=/dev/null（不跑任何钩子，包括宿主全局 hooksPath 指向的 pre-commit；不加 --no-verify）、
# commit/tag/push.gpgsign=false、user.name/user.email（提交不依赖宿主身份）。
# 只新建、不接管：目标里已有 .git（bare 目标已是仓库）以 1 失败，不动它。所有操作都在测试自己的临时目录里进行。
sb_git_init() {
  local bare=() branch=main
  [[ ${1-} == --bare ]] && { bare=(--bare); shift; }
  [[ ${1-} == -b ]] && { branch=${2-}; shift 2; }
  local dir=${1-}
  [[ -n "$dir" && $# == 1 ]] || { echo "sb_git_init: 用法：sb_git_init [--bare] [-b <分支>] <目录>" >&2; return 1; }
  if [[ -e "$dir/.git" || ( ${#bare[@]} -gt 0 && -e "$dir/HEAD" ) ]]; then
    echo "sb_git_init: 目标已是仓库，只新建、不接管" >&2; return 1
  fi
  sb_git_hermetic
  git init -q "${bare[@]}" -b "$branch" "$dir" || return 1
  git -C "$dir" config core.hooksPath /dev/null
  git -C "$dir" config commit.gpgsign false
  git -C "$dir" config tag.gpgsign false
  git -C "$dir" config push.gpgsign false
  git -C "$dir" config user.name t
  git -C "$dir" config user.email t@t
}

# sb_git_hermetic：测试进程与它启动的沙箱脚本里的 git 都不读宿主的全局 / 系统 git 配置，也不受宿主注入的
# GIT_* 影响。宿主环境里的命令级配置（GIT_CONFIG_PARAMETERS）、配置文件覆盖（GIT_CONFIG / GIT_CONFIG_SYSTEM）、
# 模板目录（GIT_TEMPLATE_DIR，里面可能有会跑的钩子）、成对的环境配置（GIT_CONFIG_COUNT / KEY_n / VALUE_n）会
# 压过或绕开夹具写进沙箱仓库的配置；定位类变量（GIT_DIR、GIT_WORK_TREE、GIT_INDEX_FILE、GIT_OBJECT_DIRECTORY…）
# 会让 git 把仓库、索引或对象建到别处。按前缀整体清除而不是逐个列举：宿主新设的 GIT_* 不会漏。
# 沙箱脚本自己要「全局」配置时（如沙箱 HOME 下的 .gitconfig），由调用方在启动脚本时显式设 GIT_CONFIG_GLOBAL。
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
  # 历史视图与发版脚本一致：夹具里的替换引用 / grafts 不改变 rev-list / diff-tree 看到的历史
  export GIT_NO_REPLACE_OBJECTS=1 GIT_NO_LAZY_FETCH=1 GIT_GRAFT_FILE=/dev/null
  export GIT_TERMINAL_PROMPT=0 GIT_MERGE_AUTOEDIT=no
  # 身份与 sb_git_init 一致（t <t@t>）：不带域名后缀的占位邮箱不会被指纹扫描器的通用邮箱模式命中
  export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t
  export GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t
}
