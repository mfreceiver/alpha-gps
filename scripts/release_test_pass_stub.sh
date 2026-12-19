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
  git -c init.defaultBranch="$branch" init -q "${bare[@]}" "$dir" || return 1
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
# 配置时（如 credential store）由调用方显式传 GIT_CONFIG_GLOBAL=<沙箱文件> 或写仓库级配置。
# 顺序是「先清掉宿主注入的来源，再设夹具自己的变量」：命令级与配置文件覆盖会压过仓库级配置，
# 不清掉的话夹具写的 hooksPath / excludesFile 会被宿主环境改写。
sb_git_hermetic() {
  # GIT_CONFIG_PARAMETERS 是 git -c 在子进程间传参的内部变量：宿主若导出过，就等于给沙箱里的每条
  # git 命令附加了参数（例如换掉 core.excludesFile）。GIT_CONFIG 让不带 --file 的 git config 读写
  # 别的文件（sb_git_init 的仓库级配置会写进宿主文件，而仓库里什么都没有）。
  unset GIT_CONFIG_PARAMETERS GIT_CONFIG
  # 模板目录只用 git 自带的默认值：宿主自定义的模板会把它的钩子/配置样本复制进每个沙箱仓库
  unset GIT_TEMPLATE_DIR
  export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
  # 系统级 gitattributes（如 /etc/gitattributes）同样不属于沙箱
  export GIT_ATTR_NOSYSTEM=1
  # 全局忽略规则还有一个与配置无关的默认来源（$XDG_CONFIG_HOME/git/ignore），显式指到 /dev/null 关掉
  export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.excludesFile GIT_CONFIG_VALUE_0=/dev/null
  # 身份与 sb_git_init 一致（t <t@t>）：不带域名后缀的占位邮箱不会被指纹扫描器的通用邮箱模式命中
  export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t
  export GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t
}
