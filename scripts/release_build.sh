#!/usr/bin/env bash
# alpha-gps 发版脚本（fail-closed）：
#   - 版本注入：app/build.gradle.kts 的 versionName 硬编码（无 v 前缀，如 "0.1.0"），构建前
#     sed 改写、构建后（含失败）自动还原；versionCode 实际值来自产物 manifest，
#     预期值来自仓库根 gradle.properties 的 alphagps.versionCode（平面文件严格解析，
#     不再解析 Kotlin 源码）
#   - 产物 app/build/outputs/apk/release/app-release.apk（签名可用时）归档为
#     release/alpha-gps-<版本>.apk；release/ 只留最新版，SHA256SUMS 每次全量重生成
#   - 断言：构建后必须调用 scripts/release_assert_apk.sh（签名者/证书钉定/包名/版本/权限）
#   - 发布（--publish / --publish-only）只有一个目的地：公开仓库 github.com/mfreceiver/alpha-gps
#     （常量，见 release_lib.sh RL_GH_*）。步骤：推送前扫描可达 Git 对象指纹 → 推 tag（默认连同
#     当前分支）到本机 GitHub 远端 → api.github.com 建/复用 release → uploads.github.com 上传 →
#     手动走一跳重定向下载重算 sha256 对账。任一步失败即中止、不回滚；幂等，排查后用
#     --publish-only 重跑（同 tag 同 commit 跳过推送，同名同 sha256 资产跳过上传）。
#   - 本机配置不入库：scripts/release.local.env（或同名环境变量，见 scripts/release.local.env.example）
#     只含可选键——GitHub 远端名、签名 keystore 路径/alias；文件缺失时全部取默认值
#   - 签名凭据来自 pass android/release-shared/*；keystore 路径/alias 可由
#     ALPHAGPS_SIGNING_KEYSTORE / ALPHAGPS_SIGNING_ALIAS 覆盖（值校验见 release_lib.sh；口令仅经 env 传递）
#   - 硬红线：release 资产只上传本次 APK；任何 *.jks/*.keystore/*.p12/*.pass/*.key
#     绝不上传；签名口令经环境变量传递、发布凭据经 stdin/curl 配置流传递，绝不进 argv/日志
#   - GitHub 推送目的地：验证远端的**全部**有效目的地（fetch 与 push 两侧、含 insteadOf/pushurl/
#     pushInsteadOf 重写后，且各恰好一个）都等于公开 URL，之后 ls-remote/push 直接对已验证的
#     URL 字面量执行（见 release_lib.sh rl_gh_verify_remote）；日志里的 URL 一律净化（无 userinfo/query）

# 第一条命令即关闭 xtrace（`bash -x scripts/release_build.sh` / SHELLOPTS=xtrace 也一样），先于读取
# 任何配置/签名口令/token；并把 BASH_XTRACEFD 指向 /dev/null，即使之后某处误开 set -x，
# 轨迹也不会落到 stderr。敏感函数内再各自 `set +x` 做纵深防御。
{ set +x; } 2>/dev/null
exec {_XTRACE_NULL_FD}>/dev/null
BASH_XTRACEFD=$_XTRACE_NULL_FD
set -euo pipefail

fail() { echo "FAIL $1" >&2; exit 1; }
log()  { echo ">>> $1"; }
warn() { echo "WARN $1" >&2; }
pass() { echo "OK   $1"; }

# 退出码只有 0 / 1（见 --help）。未受保护的命令失败时，set -e 会带着那条命令自己的状态退出
# （git 128、timeout 124 等）；EXIT trap 把 0 / 1 以外的状态一律归一为 1。版本注入的还原责任
# 也挂在这里：EXIT_RESTORE 非空时先还原再按原状态退出（还原失败由还原函数自己以 1 终止）。
EXIT_RESTORE=""
on_exit() {
  local rc=$? restore=$EXIT_RESTORE
  EXIT_RESTORE=""
  [[ -z "$restore" ]] || "$restore"
  (( rc == 0 || rc == 1 )) || rc=1
  # 收回统一日志出口（见下）：日志在脚本进程结束前排空，至多等 5 秒。不改退出码。
  rl_log_filter_stop
  exit "$rc"
}
trap on_exit EXIT

# 历史视图固定为对象库里的真实图：领先提交核对、指纹扫描、推送看的是同一份历史。仓库里的替换引用
# （refs/replace、宿主另设的 GIT_REPLACE_REF_BASE）与 grafts（info/grafts、GIT_GRAFT_FILE）都能把
# 「改了又改回去」的提交从 rev-list / diff-tree 里藏掉，让核对对着被改写的历史放行、推送却发真实对象。
# 两个变量对之后的每条 git 命令（含扫描器的子进程）生效。
SCRIPT_REAL=$(readlink -f -- "${BASH_SOURCE[0]}")
REPO_ROOT=$(cd "$(dirname "$SCRIPT_REAL")/.." && pwd)
cd "$REPO_ROOT"

source "$REPO_ROOT/scripts/release_lib.sh"   # rl_log_filter / parse_version_code_props / expected_code_for_tag / assert_code_monotonic

# 统一日志出口：从这一行起，脚本自己和它启动的每个程序（git / python / curl / keytool …）的 stderr 都先经
# rl_log_filter 再到真正的 stderr（原 stderr 只留在出口进程手里，子程序拿不到绕过出口的旁路）。失败说明只由脚本自己的固定文案
# 与本地已知值组成；程序原样打出的 URL / 主机在这里打码，任何单条调用点都不必再各自记得「先净化再打印」。
# 出口起在子进程里（rl_log_filter_start），EXIT trap（on_exit）退出前收回（rl_log_filter_stop）。
rl_log_filter_start || exit 1

export GIT_NO_REPLACE_OBJECTS=1 GIT_NO_LAZY_FETCH=1 GIT_GRAFT_FILE=/dev/null
# 新版 git 只要读到 grafts 文件（包括上面的 /dev/null，仓库自己没有 grafts 时也一样）就往 stderr 打过时提示，
# 每条解析提交的命令都会打一遍。用命令级配置全局关掉，不在每次调用上散落 -c advice.graftFileDeprecated=false；
# 宿主已有的 GIT_CONFIG_COUNT 成对配置原样保留，这里只追加一条（只影响这一个 advice 键）。
# 范围与成对完整性先于一切 git 调用核对（这是本脚本的第一条 git 命令之前）：值按十进制读（08 = 已有 8 对；
# bash 算术展开会把带前导零的数当八进制，数太大时还会溢出回绕），已有的 0..n-1 每一对键名与值都必须在——
# 只缺一半时 git 对所有子命令报错并以 128 退出，会被当成「不是 git 工作区」；这里用自己的话说明，键名与值不回显。
GCC_IDX=$(python3 - "${GIT_CONFIG_COUNT:-0}" <<'PY'
import os, sys
raw = sys.argv[1]
def die(msg):
    sys.stderr.write(f"FATAL release_build: {msg}\n"); sys.exit(1)
if not (raw.isascii() and raw.isdigit()):
    die("环境变量 GIT_CONFIG_COUNT 不是十进制非负整数，无法追加命令级配置")
n = int(raw)
if n > 1000000:
    die(f"环境变量 GIT_CONFIG_COUNT={n} 超出支持范围（上限 1000000），无法追加命令级配置")
for i in range(n):
    for side in ("KEY", "VALUE"):
        if f"GIT_CONFIG_{side}_{i}" not in os.environ:
            die(f"环境变量 GIT_CONFIG_COUNT={n} 但 GIT_CONFIG_{side}_{i} 未设置（成对配置不完整，键名与值不回显）")
print(n)
PY
) || exit 1
export "GIT_CONFIG_KEY_${GCC_IDX}=advice.graftFileDeprecated" "GIT_CONFIG_VALUE_${GCC_IDX}=false" GIT_CONFIG_COUNT=$(( GCC_IDX + 1 ))

RELEASE_DIR="$REPO_ROOT/release"
REPO_PROPS="$REPO_ROOT/gradle.properties"
OUT_APK_DIR="$REPO_ROOT/app/build/outputs/apk/release"
BUILD_GRADLE="$REPO_ROOT/app/build.gradle.kts"
# 配置加载只填写显式覆盖；未配置时签名预检使用 pass 中的值。
SIGNING_KEYSTORE_PATH=""
SIGNING_KEY_ALIAS=""
PINNED_CERT_SHA256="a29cedb9af4ff4bbb80704cf60f476539281a3aeb30d3aa2adbcd660a83b0498"
# 本仓库 versionName 硬编码无 v 前缀（如 "0.1.0"），产物内嵌 versionName = v$VERSION_NAME
# 本机可选配置（GitHub 远端名、签名 keystore/alias 覆盖）从不入库：见 scripts/release_lib.sh
# rl_load_release_config；文件缺失取默认值，文件存在但非法 fail-closed。
LOCAL_ENV_FILE="$REPO_ROOT/scripts/release.local.env"

# ─── 参数解析 ────────────────────────────────────────────────────────────
usage() {
  cat <<USAGE
用法: scripts/release_build.sh <X.Y.Z> [模式] [选项]
模式（互斥；缺省=构建+归档+打 tag，不对外发布）:
  --allow-dirty          仅构建验证（跳过归档/tag/发布；不要求干净树；不联网）
  --publish              构建+归档+tag 后立即发布到 GitHub（要求干净树）
  --publish-only         不构建：校验 tag 与 release/ 归档完整后发布到 GitHub（幂等重试）。
                         HEAD 可以领先 tag，但领先部分只能改 scripts/（发版脚本自身的修正）
选项:
  --tag-only             只推 tag，不推当前分支（默认同时推当前分支）
说明: 发布会推送 tag（默认连同当前分支），其可达的全部提交历史对公开可见。
退出码: 0 成功 | 1 失败（用法/配置/前置校验/构建/发布任一步骤；发布中途失败不回滚，用 --publish-only 重跑）
配置: GitHub 远端名默认 github，需先 git remote add github https://github.com/mfreceiver/alpha-gps.git；
      可在 scripts/release.local.env（不入库）用 ALPHAGPS_GITHUB_REMOTE 改远端名
      签名凭据从 pass android/release-shared/* 读取；keystore / alias 如需覆盖，在
      scripts/release.local.env 设 ALPHAGPS_SIGNING_KEYSTORE（绝对路径或 ~/ 开头）/ ALPHAGPS_SIGNING_ALIAS
      （格式见 scripts/release.local.env.example；同名环境变量优先）
      GitHub 推送前扫描可达 Git 对象。可在 scripts/release.fingerprints 添加本机精确指纹
      （格式见 scripts/release.fingerprints.example；ALPHAGPS_FINGERPRINTS_FILE 可指定其它文件）。
$RL_CFG_EXAMPLE
USAGE
}
ALLOW_DIRTY=0; PUBLISH=0; PUBLISH_ONLY=0; TAG_ONLY=0; VERSION_NAME=""
for arg in "$@"; do
  case "$arg" in
    --allow-dirty)          ALLOW_DIRTY=1 ;;
    --publish)              PUBLISH=1 ;;
    --publish-only)         PUBLISH_ONLY=1 ;;
    --tag-only)             TAG_ONLY=1 ;;
    -h|--help)              usage; exit 0 ;;
    *)
      if [[ -z "$VERSION_NAME" ]]; then VERSION_NAME=$arg
      else fail "无法识别的参数: $arg（见 $0 --help）"; fi ;;
  esac
done
[[ -n "$VERSION_NAME" ]] || { echo "用法: $0 <X.Y.Z> [--allow-dirty|--publish|--publish-only] （详见 --help）" >&2; exit 1; }
(( PUBLISH + PUBLISH_ONLY <= 1 )) || fail "--publish / --publish-only 互斥"
(( ALLOW_DIRTY + PUBLISH + PUBLISH_ONLY <= 1 )) || fail "--allow-dirty 仅限构建验证，不能与发布模式组合"
(( ! TAG_ONLY || PUBLISH || PUBLISH_ONLY )) || fail "--tag-only 仅可与 --publish / --publish-only 组合"
[[ "$VERSION_NAME" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] \
  || fail "版本号必须是 X.Y.Z 语义化格式（如 1.7.3），当前: '${VERSION_NAME}'"

# 本机可选配置：文件缺失取默认值，文件存在或环境变量非法则 fail-closed（-h/--help 已在上面
# 提前退出）。GITHUB_REMOTE（本机 GitHub 远端名，默认 github）同在此解析。
rl_load_release_config "$LOCAL_ENV_FILE" || exit 1

# GitHub 发布常量（公开仓库，见 release_lib.sh RL_GH_*）
GITHUB_REPO=$RL_GH_REPO
GH_WEB_HOST=github.com
GH_API="https://api.github.com/repos/$GITHUB_REPO"
GH_UPLOAD="https://uploads.github.com/repos/$GITHUB_REPO"
GH_TOKEN=""
GH_WORK=""

EMBED_NAME="v$VERSION_NAME"          # 产物 manifest 期望 versionName（仓库惯例带 v）
TAG_NAME="v$VERSION_NAME"
APK_NAME="alpha-gps-$VERSION_NAME.apk"

# 正文必须来自即将发布的提交；发布前校验，避免推送后才发现遗漏。
if (( PUBLISH || PUBLISH_ONLY )); then
  NOTES_REF=HEAD
  (( PUBLISH_ONLY )) && NOTES_REF="refs/tags/$TAG_NAME"
  RELEASE_NOTES=$(git show "$NOTES_REF:release-notes/$TAG_NAME.md" 2>/dev/null) \
    || fail "缺少 $NOTES_REF 的 release-notes/$TAG_NAME.md"
  python3 -c 'import re,sys; s=sys.stdin.read().strip(); sys.exit(0 if s and re.search(r"[\w\u4e00-\u9fff]", s) and not re.fullmatch(r"(?is)(?:todo|tbd|待补充|占位|alpha-?gps[\s-]*v?[0-9.]+)[.!。\s]*", s) else 1)' <<<"$RELEASE_NOTES" \
    || fail "版本说明为空或仅含占位文字"
fi


# ─── 环境兜底 ────────────────────────────────────────────────────────────
DSH_JAVA_HOME="${HOME}/jdk/jdk-21.0.12+8"
if [[ -z "${JAVA_HOME:-}" || ! -x "${JAVA_HOME:-}/bin/java" ]] && [[ -x "$DSH_JAVA_HOME/bin/java" ]]; then
  export JAVA_HOME=$DSH_JAVA_HOME
  export PATH="$JAVA_HOME/bin:$PATH"
fi
export GIT_TERMINAL_PROMPT=0 GIT_ASKPASS=true

# ─── aapt 发现（local.properties → ANDROID_HOME → ~/Android/Sdk）─────────
find_aapt() {
  local sdk_dir="" bt_dir=""
  [[ -f "$REPO_ROOT/local.properties" ]] && sdk_dir=$(sed -nE 's/^sdk\.dir=(.*)$/\1/p' "$REPO_ROOT/local.properties" | head -1)
  [[ -z "$sdk_dir" && -n "${ANDROID_HOME:-}" ]] && sdk_dir=$ANDROID_HOME
  [[ -z "$sdk_dir" ]] && sdk_dir=$HOME/Android/Sdk
  bt_dir=$(ls -d "$sdk_dir"/build-tools/* 2>/dev/null | sort -V | tail -1)
  [[ -n "$bt_dir" && -x "$bt_dir/aapt" ]] || fail "未找到 aapt（SDK 发现链: local.properties → ANDROID_HOME → ~/Android/Sdk）"
  AAPT=$bt_dir/aapt
}
apk_version_name() { sed -nE "s/^package: name='[^']+'.*versionName='([^']+)'.*$/\1/p" <<< "$(head -1 < <("$AAPT" dump badging "$1" 2>/dev/null))"; }
apk_version_code() { sed -nE "s/^package:.*versionCode='([0-9]+)'.*$/\1/p" <<< "$(head -1 < <("$AAPT" dump badging "$1" 2>/dev/null))"; }

# ─── GitHub 发布步骤（唯一发布目的地）────────────────────────────────────────
# 公开仓库 github.com/mfreceiver/alpha-gps（常量，见 release_lib.sh RL_GH_*）。
# 凭据：git credential fill（protocol=https host=github.com，15s 超时），token 只存在于 shell
# 变量 GH_TOKEN（不 export），经 stdin→curl -K - 配置流传递，绝不进 argv/日志；整个步骤在
# set +x 下运行。带 token 的请求只发往 api.github.com / uploads.github.com（rl_gh_url_allowed
# 白名单硬校验，且 --no-location 不跟随重定向）。
# 对账下载是匿名的（release 公开）：首跳 browser_download_url（先过 assert_asset_url_trusted
# 同源校验）不跟随、读 Location，须 https 且主机在下载白名单；第二跳（无凭据、仍不跟随）必须
# 直接 200，再遇重定向或主机不在白名单 → 中止。绝不放开 --proto-redir / -L。
# 失败语义：整个 publish_release 跑在开启 errexit 的子 shell，任何失败 → 子 shell 非零 → 脚本以 1 退出（不回滚）。
# 失败诊断只含阶段 / HTTP 码 / curl 退出码 / 响应体字节数；响应体本身不打印（服务端返回的内容可能
# 回显请求细节，不进日志）。
gh_err() { echo "FAIL $1" >&2; }
gh_resp_note() { # <响应体文件>：替代响应体本身的摘要（只报字节数）
  local n='?'
  [[ -f "$1" ]] && n=$(wc -c < "$1")
  printf '响应体 %s 字节，不打印' "$n"
}
# 服务端返回的字段（ls-remote 输出、release / 资产表的 id、state、size、digest）不进日志：失败诊断只写
# 本地已知值与固定文案；HTTP 码只回显三位数字（来自 curl 的 -w 输出），其它形态一律 n/a。
gh_http_note() { [[ "${1:-}" =~ ^[0-9]{3}$ ]] && printf '%s' "$1" || printf 'n/a'; }

# gh_preflight：本地前置检查（在构建/任何对外动作之前执行；失败 = 尚未发布任何东西的普通失败）
gh_preflight() {
  { set +x; } 2>/dev/null
  local CRED rc=0
  # 校验远端的全部有效目的地（fetch+push、含重写，各恰好一个且等于公开 URL）；错误信息由库净化后输出
  rl_gh_verify_remote "$GITHUB_REMOTE" || exit 1
  # git 与凭据助手的 stderr 写进一次性临时文件（子 shell 内 trap 清理），不进日志；失败只留固定类别
  CRED="$( tmp=$(mktemp "${TMPDIR:-/tmp}/rlcred.XXXXXX") || exit 97; trap 'rm -f -- "$tmp"' EXIT
          printf 'protocol=https\nhost=github.com\n\n' | timeout 15 git credential fill 2> "$tmp" )" || rc=$?
  if (( rc != 0 )); then
    gh_err "git credential fill 失败（git rc=$rc；git 与凭据助手的原始输出不回显）"
    fail "GitHub 凭据缺失/超时（git credential fill 15s 内未非交互返回 github.com 凭据）"
  fi
  GH_TOKEN="$(printf '%s' "$CRED" | sed -n 's/^password=//p')"
  CRED=""
  [[ -n "$GH_TOKEN" ]] || fail "GitHub 凭据不完整（password/token 缺失）"
  printf '%s' "$GH_TOKEN" | rl_gh_curl_config > /dev/null || fail "GitHub token 形态非法"
  pass "GitHub 前置检查通过（远端 $GITHUB_REMOTE → github.com/$GITHUB_REPO；凭据已取得，不回显）"
}

# gh_api <api|upload> <输出文件> <curl 参数...> <URL>  → stdout=HTTP 码；rc=curl/白名单失败
gh_api() {
  local kind=$1 out=$2; shift 2
  local url=${!#} rc=0 http
  rl_gh_url_allowed "$kind" "$url" || return 97
  # curl 的 stderr（-sS 下只有失败诊断，可能带着服务端选定的主机/URL）写进 GH_WORK 里的文件，不进日志；
  # 失败时由 gh_curl_diag 留下阶段 / 退出码 / HTTP 码 / 响应体字节数。HTTP 码即使 curl 失败也原样带回
  # （连接失败时 curl 打印 000），调用方用 gh_http_note 只放行三位数字。
  http="$(printf '%s' "$GH_TOKEN" | rl_gh_curl_config \
    | curl -q -K - -sS -m 60 --no-location --proto '=https' --proto-redir '=https' \
        -o "$out" -w '%{http_code}' "$@" 2> "$GH_WORK/last_curl.stderr")" || rc=$?
  printf '%s' "$http"
  (( rc == 0 )) || gh_curl_diag "$kind 请求" "$rc" "$http" "$out"
  return "$rc"
}

# gh_curl_diag <阶段> <curl 退出码> <HTTP 码输出> <响应体文件>：curl 失败时的唯一诊断行——
# 阶段、curl 退出码、HTTP 码（只放行三位数字，其余 n/a）、响应体字节数；curl 的 stderr 与响应体都不回显。
gh_curl_diag() {
  gh_err "GitHub curl 请求失败（阶段: $1；curl rc=$2；HTTP $(gh_http_note "${3:-}")；$(gh_resp_note "${4:-}")；curl 的 stderr 不回显）"
}

# gh_git_net <阶段> <秒> <输出文件> <git 参数...>：网络类 git 命令（ls-remote / push）的唯一出口。git 与远端的
# 原始输出（远端返回的 remote: 文本、凭据助手的提示、git 自己的诊断）整段写进 <输出文件>，不进日志；失败时
# 只留阶段、git 退出码（timeout 的 124 原样带回）与固定类别（gh_git_diag）。stdout 是 git 的 stdout。
gh_git_net() {
  local stage=$1 secs=$2 out=$3 rc=0; shift 3
  [[ "$secs" =~ ^[0-9]+$ && -n "$out" ]] || { gh_err "gh_git_net: 参数错误（内部错误）"; return 97; }
  { timeout "$secs" git "$@" > "$out" 2>&1; } || rc=$?
  (( rc == 0 )) || gh_err "git 网络命令失败（阶段: $stage；git rc=$rc；$(gh_git_diag "$out")；git 与远端的原始输出不回显）"
  return "$rc"
}

# gh_git_query <阶段> <秒> <stdout 文件> <git 参数...>：只读的网络查询（ls-remote）。git 的 stdout 写进 <stdout 文件>
# 供调用方解析，stderr 整段写进 <stdout 文件>.stderr（GH_WORK 内，退出时一并删除），不进日志；失败说明同 gh_git_net。
# 引用解析只读 stdout：git 或远端写到 stderr 的诊断（形似引用记录也一样）不参与解析。
# 成功时在 stderr 上记一行固定说明与落盘的 stderr 行数（只有本地已知值）。
gh_git_query() {
  local stage=$1 secs=$2 out=$3 rc=0; shift 3
  [[ "$secs" =~ ^[0-9]+$ && -n "$out" ]] || { gh_err "gh_git_query: 参数错误（内部错误）"; return 97; }
  { timeout "$secs" git "$@" > "$out" 2> "$out.stderr"; } || rc=$?
  (( rc == 0 )) || { gh_err "git 网络查询失败（阶段: $stage；git rc=$rc；$(gh_git_diag "$out.stderr")；git 与远端的原始输出不回显）"; return "$rc"; }
  local n
  n="$(wc -l < "$out.stderr" 2>/dev/null || true)"; [[ "$n" =~ ^[0-9]+$ ]] || n='?'
  echo ">>> git 网络查询成功（阶段: $stage；git 的 stderr $n 行已落一次性文件，不回显）" >&2
  return "$rc"
}

# gh_git_diag <输出文件>：git 失败时的固定类别——只按关键字归类并数远端消息的行数，不回显原文。
gh_git_diag() {
  local c
  c="$(grep -c '^remote:' "$1" 2>/dev/null || true)"
  [[ "$c" =~ ^[0-9]+$ ]] || c=0
  if grep -qiE 'authentication failed|access denied|could not read (username|password)|[[:space:]]40[13]([[:space:]]|$)' "$1" 2>/dev/null; then
    printf '类别: 认证/权限被拒'
  elif grep -qiE 'non-fast-forward|fetch first|\[(remote )?rejected\]|protected (branch|tag)|pre-receive hook' "$1" 2>/dev/null; then
    printf '类别: 远端拒绝（非快进或受保护）'
  elif grep -qiE 'could not resolve host|connection (refused|reset|timed out)|timed out|network is unreachable|unable to access|ssl' "$1" 2>/dev/null; then
    printf '类别: 网络/连接失败'
  else
    printf '类别: 其它'
  fi
  printf '；远端消息 %s 行' "$c"
}

# gh_fetch_noredirect <阶段> <url> <输出文件> <头文件> → stdout=HTTP 码。匿名、不跟随重定向。
# curl 的 stderr 落在 GH_WORK/last_curl.stderr（GH_WORK 内，退出时一并删除），不进日志。
gh_fetch_noredirect() {
  local stage=$1 url=$2 out=$3 hdr=$4 rc=0 http
  http="$(curl -q -sS -m 300 --max-filesize 209715200 --no-location --proto '=https' --proto-redir '=https' \
    -D "$hdr" -o "$out" -w '%{http_code}' --url "$url" 2> "$GH_WORK/last_curl.stderr")" || rc=$?
  printf '%s' "$http"
  (( rc == 0 )) || gh_curl_diag "$stage" "$rc" "$http" "$out"
  return "$rc"
}

# gh_remote_sha256 <资产名> <browser_download_url> → stdout=下载内容 sha256（手动走一跳重定向）
gh_remote_sha256() {
  local name=$1 url=$2 dl="$GH_WORK/asset_dl.bin" code loc lochost
  assert_asset_url_trusted "$url" "$GH_WEB_HOST" "$GITHUB_REPO" "$TAG_NAME" "$name" >&2 \
    || { gh_err "GitHub 资产 URL 未通过同源校验: $name"; return 1; }
  rm -f "$dl" "$GH_WORK/hop1.hdr" "$GH_WORK/hop2.hdr" "$GH_WORK/hop1.hdr.stderr" "$GH_WORK/hop2.hdr.stderr"
  code="$(gh_fetch_noredirect "资产下载首跳" "$url" "$dl" "$GH_WORK/hop1.hdr")" \
    || { gh_err "GitHub 资产下载首跳失败（curl 错误）: $name"; return 1; }
  case "$code" in
    200) ;;   # 无重定向直接返回字节（不预期，但安全：来源是 assert_asset_url_trusted 通过的 github.com URL）
    301|302|303|307|308)
      loc="$(rl_gh_location_from_headers "$GH_WORK/hop1.hdr")" \
        || { gh_err "GitHub 资产下载：首跳 $code 但 Location 头不可用"; return 1; }
      rl_gh_url_allowed download "$loc" >&2 \
        || { gh_err "GitHub 资产下载：重定向目标未通过 https+主机白名单校验（不跟随）"; return 1; }
      lochost=${loc#https://}; lochost=${lochost%%[/?#]*}
      echo ">>> 资产下载重定向一跳 → $lochost（白名单内；第二跳匿名、不跟随）" >&2
      rm -f "$dl"
      code="$(gh_fetch_noredirect "资产下载第二跳" "$loc" "$dl" "$GH_WORK/hop2.hdr")" \
        || { gh_err "GitHub 资产下载第二跳失败（curl 错误）: $lochost"; return 1; }
      case "$code" in
        200) ;;
        30[12378]) gh_err "GitHub 资产下载：第二跳仍重定向（HTTP $code），中止（只允许走一跳）"; return 1 ;;
        *) gh_err "GitHub 资产下载第二跳 HTTP $code"; return 1 ;;
      esac ;;
    *) gh_err "GitHub 资产下载首跳 HTTP $code（期望 200 或 3xx）"; return 1 ;;
  esac
  sha256sum "$dl" | awk '{print $1}'
  rm -f "$dl"
}

publish_release() {
  { set +x; } 2>/dev/null
  GH_WORK=$(mktemp -d) || fail "无法创建 GitHub 步骤的临时目录（mktemp -d 失败）"
  trap 'rm -rf -- "$GH_WORK"' EXIT
  [[ -n "$GH_TOKEN" ]] || fail "GitHub token 未就绪（内部错误）"
  # 推送前重新验证并钉定目的地：后续 ls-remote/push 只对该 URL 字面量执行
  rl_gh_verify_remote "$GITHUB_REMOTE" || exit 1
  local GH_URL=$RL_GH_PINNED_URL
  local PUSH_BRANCH=$(( ! TAG_ONLY ))
  log "GitHub 步骤: 推送 tag $TAG_NAME$( (( PUSH_BRANCH )) && echo ' + 当前分支' ) 到远端 $GITHUB_REMOTE（github.com/$GITHUB_REPO）"
  warn "GitHub 步骤会推送 tag$( (( PUSH_BRANCH )) && echo ' 与当前分支' )，其可达的全部提交历史对公开可见"

  local lsha lsize branch_ref branch_oid tag_ref tag_oid LOCAL_SHA REMOTE_OUT REMOTE_SHA
  lsha="$(awk -v f="release/$APK_NAME" '$2==f{print $1}' "$RELEASE_DIR/SHA256SUMS")" \
    || fail "GitHub 对账：读取 release/SHA256SUMS 失败"
  [[ -n "$lsha" ]] || fail "GitHub 对账：release/$APK_NAME 无本地 SHA256SUMS 条目（fail-closed）"
  lsize="$(wc -c < "$RELEASE_DIR/$APK_NAME" | tr -d ' ')" \
    || fail "GitHub 对账：读取 release/$APK_NAME 大小失败"

  # 先固定待推送对象（含 annotated tag 本体），扫描与推送使用同一批对象 ID。
  # 历史视图（GIT_NO_REPLACE_OBJECTS / GIT_NO_LAZY_FETCH / GIT_GRAFT_FILE）已在脚本开头全局固定。
  tag_ref="refs/tags/$TAG_NAME"
  tag_oid="$(git rev-parse --verify "$tag_ref")" || fail "本地 tag $TAG_NAME 不可解析"
  LOCAL_SHA="$(git -c advice.graftFileDeprecated=false rev-parse --verify "$tag_oid^{commit}")" || fail "本地 tag $TAG_NAME 未指向 commit"
  local -a scan_roots=("$tag_oid")
  if (( PUSH_BRANCH )); then
    branch_ref="$(git symbolic-ref --quiet HEAD)" || fail "当前是游离 HEAD，无分支可推（只发 tag 请加 --tag-only）"
    branch_oid="$(git -c advice.graftFileDeprecated=false rev-parse --verify "$branch_ref^{commit}")" || fail "当前分支不可解析"
    scan_roots+=("$branch_oid")
  fi
  timeout 120 python3 "$REPO_ROOT/scripts/release_fingerprint_scan.py" "${scan_roots[@]}" \
    || fail "GitHub 指纹扫描未通过"

  # ① 远端 tag：已存在且同 commit → 跳过 push；不一致 → 中止（禁止移动已发布 tag）
  gh_git_query "远端 tag 查询" 30 "$GH_WORK/ls_tag.out" ls-remote --tags "$GH_URL" "refs/tags/$TAG_NAME" "refs/tags/$TAG_NAME^{}" \
    || fail "GitHub 远端 tag 查询失败（$GITHUB_REMOTE 不可达/网络错误，fail-closed）"
  REMOTE_OUT="$(cat "$GH_WORK/ls_tag.out")"
  REMOTE_SHA="$(awk -v t="refs/tags/$TAG_NAME" -v p="refs/tags/$TAG_NAME^{}" '
    $2 == p { peeled = $1 }
    $2 == t { plain = $1 }
    END { if (peeled != "") print peeled; else if (plain != "") print plain }' <<<"$REMOTE_OUT")"
  if [[ -n "$REMOTE_SHA" ]]; then
    [[ "$REMOTE_SHA" =~ ^[0-9a-f]{40}([0-9a-f]{24})?$ ]] \
      || fail "GitHub 远端 tag 查询返回的 $TAG_NAME 不是对象 ID（ls-remote 输出异常，不回显；fail-closed）"
    [[ "$REMOTE_SHA" == "$LOCAL_SHA" ]] \
      || fail "GitHub 远端 tag $TAG_NAME 指向别的提交（本地 $LOCAL_SHA；远端值不回显；禁止移动已发布 tag）"
    log "GitHub 远端 tag $TAG_NAME 已存在且同 commit → 跳过 tag push"
  else
    gh_git_net "推 tag" 120 "$GH_WORK/push_tag.out" -c advice.graftFileDeprecated=false -c push.followTags=false \
        push --no-recurse-submodules "$GH_URL" "$tag_oid:$tag_ref" \
      || fail "git push $GITHUB_REMOTE $TAG_NAME 失败"
  fi
  if (( PUSH_BRANCH )); then
    # 幂等重跑：远端分支已在目标 commit（上次推送成功、后续步骤失败）就不再 push。
    local REMOTE_BRANCH=""
    gh_git_query "远端分支查询" 120 "$GH_WORK/ls_branch.out" ls-remote "$GH_URL" "$branch_ref" \
      || fail "git ls-remote $GITHUB_REMOTE $branch_ref 失败"
    REMOTE_BRANCH="$(awk '{print $1}' "$GH_WORK/ls_branch.out")"
    if [[ "$REMOTE_BRANCH" == "$branch_oid" ]]; then
      log "GitHub 远端分支 ${branch_ref#refs/heads/} 已同 commit → 跳过分支 push"
    else
      gh_git_net "推分支" 120 "$GH_WORK/push_branch.out" -c advice.graftFileDeprecated=false -c push.followTags=false \
          push --no-recurse-submodules "$GH_URL" "$branch_oid:$branch_ref" \
        || fail "git push $GITHUB_REMOTE $branch_ref 失败"
    fi
  fi

  # ② release：按 tag 查询——200 复用 / 404 新建 / 其它 fail-closed
  log "GitHub release"
  local REL_ID="" HTTP RC=0 GETF="$GH_WORK/rel_get.json" RESPF="$GH_WORK/rel_resp.json" BODYF="$GH_WORK/rel_body.json"
  HTTP="$(gh_api api "$GETF" "$GH_API/releases/tags/$TAG_NAME")" || RC=$?
  [[ "$RC" -eq 0 ]] || fail "GitHub release 查询失败（rc=$RC, HTTP=$(gh_http_note "$HTTP")）"
  if [[ "$HTTP" == "200" ]]; then
    REL_ID="$(rl_gh_release_field "$GETF" id)" || fail "GitHub release 查询响应无有效 id"
    log "GitHub 已有 tag $TAG_NAME 的 release → 复用并做资产对账"   # 服务端返回的 release ID 不进日志
  elif [[ "$HTTP" != "404" ]]; then
    fail "GitHub release 查询失败: HTTP $(gh_http_note "$HTTP")（$(gh_resp_note "$GETF")）"
  else
    log "GitHub 无 tag $TAG_NAME 的 release → 新建"
    python3 -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[1], "body": sys.stdin.read().rstrip()}))' "$TAG_NAME" <<<"$RELEASE_NOTES" > "$BODYF" || fail "GitHub release 请求体生成失败"
    RC=0
    HTTP="$(gh_api api "$RESPF" -X POST -H 'Content-Type: application/json' -d @"$BODYF" "$GH_API/releases")" || RC=$?
    [[ "$RC" -eq 0 && "$HTTP" == "201" ]] \
      || fail "GitHub release 创建失败（rc=$RC, HTTP=$(gh_http_note "$HTTP")；$(gh_resp_note "$RESPF")）"
    REL_ID="$(rl_gh_release_field "$RESPF" id)" || fail "GitHub release 创建响应无有效 id"
  fi

  # ③ 资产：同名存在 → 先快检（state/size/digest）；同名不同内容中止；缺失 → 上传
  local VF="$GH_WORK/rel_assets.json" ASSET_LINE
  fetch_asset_line() { # 重新枚举 release，输出本次 APK 资产行（0/1 行）
    RC=0
    HTTP="$(gh_api api "$VF" "$GH_API/releases/$REL_ID")" || RC=$?
    [[ "$RC" -eq 0 && "$HTTP" == "200" ]] || { gh_err "GitHub release 资产表查询失败（rc=$RC, HTTP=$(gh_http_note "$HTTP")）"; return 1; }
    local all; all="$(rl_gh_release_field "$VF" assets)" || { gh_err "GitHub 资产表解析失败"; return 1; }
    awk -F'\t' -v n="$APK_NAME" '$1==n' <<<"$all"
  }
  ASSET_LINE="$(fetch_asset_line)" || fail "GitHub 资产枚举失败（fail-closed）"
  if [[ -n "$ASSET_LINE" ]]; then
    [[ "$(wc -l <<<"$ASSET_LINE")" -eq 1 ]] || fail "GitHub 资产表同名资产出现多次: $APK_NAME"
    local a_size a_sha a_state
    a_size=$(cut -f2 <<<"$ASSET_LINE"); a_sha=$(cut -f3 <<<"$ASSET_LINE"); a_state=$(cut -f4 <<<"$ASSET_LINE")
    # 以下失败分支不回显服务端字段（state / size / digest 原样进日志等于让响应体内容绕过「不打印响应体」）
    [[ "$a_state" == uploaded ]] \
      || fail "GitHub 资产 $APK_NAME 在远端的状态不是 uploaded（服务端 state 不回显；疑似残缺上传）；请在 GitHub release 页手工删除后重跑"
    [[ "$a_size" == "$lsize" ]] \
      || fail "GitHub 远端资产同名但内容不一致: $APK_NAME（远端 size 与本地 $lsize 字节不同，远端值不回显），中止"
    if [[ "$a_sha" != "-" && "$a_sha" != "$lsha" ]]; then
      fail "GitHub 远端资产同名但 sha256 不一致: $APK_NAME（与本地 $lsha 不同，远端 digest 不回显），中止"
    fi
    log "GitHub 已存在同名资产且 size/digest 一致: $APK_NAME → 跳过上传，进入下载对账"
  else
    local UPF="$GH_WORK/asset_resp.json"
    RC=0
    HTTP="$(gh_api upload "$UPF" -m 600 -X POST -H 'Content-Type: application/vnd.android.package-archive' \
      --data-binary @"$RELEASE_DIR/$APK_NAME" "$GH_UPLOAD/releases/$REL_ID/assets?name=$APK_NAME")" || RC=$?
    [[ "$RC" -eq 0 && "$HTTP" == "201" ]] \
      || fail "GitHub 资产上传失败: $APK_NAME（rc=$RC, HTTP=$(gh_http_note "$HTTP")；$(gh_resp_note "$UPF")）"
    pass "GitHub 资产上传 OK: $APK_NAME（HTTP $(gh_http_note "$HTTP")）"
    ASSET_LINE="$(fetch_asset_line)" || fail "GitHub 上传后资产枚举失败（fail-closed）"
    [[ -n "$ASSET_LINE" ]] || fail "GitHub 上传后资产表中找不到 $APK_NAME（fail-closed）"
    [[ "$(cut -f4 <<<"$ASSET_LINE")" == uploaded && "$(cut -f2 <<<"$ASSET_LINE")" == "$lsize" ]] \
      || fail "GitHub 上传后资产状态或 size 与本地不一致: $APK_NAME（本地 $lsize 字节；服务端 state / size 不回显）"
  fi

  # ④ 对账：下载 browser_download_url（手动走一跳）重算 sha256
  local a_url rsha
  a_url=$(cut -f5 <<<"$ASSET_LINE")
  [[ -n "$a_url" ]] || fail "GitHub 资产无 browser_download_url（fail-closed）"
  rsha="$(gh_remote_sha256 "$APK_NAME" "$a_url")" || fail "GitHub 资产下载对账失败: $APK_NAME"
  [[ "$rsha" == "$lsha" ]] \
    || fail "GitHub 资产对账：$APK_NAME 下载重算 sha256 不一致（远端 $rsha ≠ 本地 $lsha）"
  pass "GitHub 资产对账通过: $APK_NAME sha256 一致"
  log "GitHub release: https://github.com/$GITHUB_REPO/releases/tag/$TAG_NAME"
}

# run_publish_step：子 shell 隔离执行；任何失败 → 以 1 退出并明确报告（已完成的子步骤不回滚）。
# 子 shell 不写成 `( … ) || rc=$?`：作为 || 列表的一部分时，函数体内的 errexit 会被整体抑制，
# 未受保护的命令失败后会带着空变量继续往下走。这里先关掉外层 errexit 再启动子 shell、用 $? 取回
# 状态；子 shell 内重新 set -e，任何未受保护的失败都立即中止它。
run_publish_step() {
  local rc=0
  set +e
  ( set -e; publish_release )
  rc=$?
  set -e
  if (( rc != 0 )); then
    echo "FATAL release_build: GitHub 发布步骤失败（子步骤 rc=$rc；已完成的推送/release/资产不回滚）。排查后重跑: scripts/release_build.sh $VERSION_NAME --publish-only（幂等）" >&2
    exit 1
  fi
}

# ─── 签名预检（fail-closed）──────────────────────────────────────────────
{ set +x; } 2>/dev/null   # 纵深防御：下面开始读取/赋值签名口令
log "签名预检"
unset DSH_KEYSTORE DSH_KEYSTORE_PASSWORD DSH_KEY_ALIAS DSH_KEY_PASSWORD
unset SIGNING_STORE_PASSWORD SIGNING_KEY_PASSWORD KS_PASS
PASS_PREFIX=android/release-shared
# pass 是本脚本的日志函数；绕过它调用 PATH 中的 pass 命令。
type -P pass >/dev/null 2>&1 || fail "未找到 pass 命令：签名凭据只能取自 pass $PASS_PREFIX/*"
pass_of() {
  local value
  value=$(command pass show "$PASS_PREFIX/$1" 2>/dev/null) || return 1
  value=${value%%$'\n'*}
  [[ -n "$value" ]] || return 1
  printf '%s' "$value"
}
PASS_KEYSTORE=$(pass_of store-file) || fail "pass $PASS_PREFIX/store-file 不可用或为空（条目缺失或未解锁）"
DSH_KEYSTORE_PASSWORD=$(pass_of store-password) || fail "pass $PASS_PREFIX/store-password 不可用或为空（条目缺失或未解锁）"
PASS_ALIAS=$(pass_of key-alias) || fail "pass $PASS_PREFIX/key-alias 不可用或为空（条目缺失或未解锁）"
DSH_KEY_PASSWORD=$(pass_of key-password) || fail "pass $PASS_PREFIX/key-password 不可用或为空（条目缺失或未解锁）"
SIGNING_KEYSTORE_PATH=${SIGNING_KEYSTORE_PATH:-$PASS_KEYSTORE}
SIGNING_KEY_ALIAS=${SIGNING_KEY_ALIAS:-$PASS_ALIAS}
if [[ "$SIGNING_KEYSTORE_PATH" == "~/"* ]]; then
  [[ "${HOME:-}" == /* ]] || fail "pass keystore 使用 '~/' 展开但 HOME 不是绝对路径"
  SIGNING_KEYSTORE_PATH=${HOME%/}/${SIGNING_KEYSTORE_PATH#"~/"}
fi
rl_cfg_py value ALPHAGPS_SIGNING_ALIAS "$SIGNING_KEY_ALIAS" || fail "签名 alias 非法"
[[ -f "$SIGNING_KEYSTORE_PATH" && -r "$SIGNING_KEYSTORE_PATH" ]] || fail "keystore 不存在或不可读: $SIGNING_KEYSTORE_PATH"

KEYTOOL_OUT=$(mktemp)
export KS_PASS=$DSH_KEYSTORE_PASSWORD   # 口令经 env 传递，绝不进 argv
if ! keytool -list -v -keystore "$SIGNING_KEYSTORE_PATH" -storepass:env KS_PASS -alias "$SIGNING_KEY_ALIAS" \
  > "$KEYTOOL_OUT" 2>&1; then
  rm -f "$KEYTOOL_OUT"
  fail "keytool 校验失败：keystore 不可读 / 口令错误 / alias '$SIGNING_KEY_ALIAS' 不存在"
fi
KEYSTORE_SHA=$(sed -nE 's/^[[:space:]]*SHA256:[[:space:]]*([0-9A-Fa-f:]+)[[:space:]]*$/\1/p' "$KEYTOOL_OUT" \
  | head -1 | tr -d ':' | tr 'A-F' 'a-f')
rm -f "$KEYTOOL_OUT"
[[ -n "$KEYSTORE_SHA" ]] || fail "无法从 keytool 输出提取证书 SHA256"
[[ "$KEYSTORE_SHA" == "$PINNED_CERT_SHA256" ]] \
  || fail "keystore 证书 SHA256 与钉定值不一致（实际 $KEYSTORE_SHA，期望 $PINNED_CERT_SHA256）——签名身份已变，必须人工确认后更新钉定值"
pass "keystore 可读、alias=$SIGNING_KEY_ALIAS、证书 SHA256 与钉定值一致"

# ─── git 门禁 ────────────────────────────────────────────────────────────
log "git 门禁"
# git 的报错按 LC_ALL=C 取固定英文：不是仓库（not a git repository）才说「不是 git 工作区」；仓库在但 git
# 自己出错（环境里的 GIT_CONFIG_* 成对配置不完整、GIT_DIR 指向别处等）另说，不冒充缺少仓库，也不回显 git 的原始报错
WS_ERR=$(LC_ALL=C git rev-parse --is-inside-work-tree 2>&1 >/dev/null) \
  || { grep -q "not a git repository" <<<"$WS_ERR" \
        && fail "当前目录不是 git 工作区（$REPO_ROOT）：发版必须在仓库检出内执行"
     fail "git 无法读取当前工作区（仓库在 $REPO_ROOT，但 git 自身出错：常见原因是环境里的 git 配置有误，如 GIT_CONFIG_* 成对配置不完整；git 的原始报错不回显）"; }
BRANCH=$(git rev-parse --abbrev-ref HEAD)
GIT_STATUS=$(git status --porcelain)
if [[ -n "$GIT_STATUS" ]] && (( PUBLISH || PUBLISH_ONLY )); then
  echo "$GIT_STATUS" | head -5 >&2
  fail "工作树不干净：发布（--publish/--publish-only）不允许脏树（--allow-dirty 仅限构建验证）"
fi
if [[ -n "$GIT_STATUS" ]] && (( ! ALLOW_DIRTY )); then
  echo "$GIT_STATUS" | head -5 >&2
  fail "工作树不干净。--allow-dirty 仅限构建验证（不归档/不打 tag）"
fi
if [[ -n "$GIT_STATUS" ]] && (( ALLOW_DIRTY )); then
  warn "脏树 --allow-dirty 模式：仅构建验证，将跳过归档与 tag"
fi
pass "分支 $BRANCH${GIT_STATUS:+（脏树，--allow-dirty）}"

# ─── GitHub 前置检查（先于构建与一切对外动作；失败 = 尚未发布任何东西的普通失败）────
if (( ALLOW_DIRTY )); then
  :   # 仅构建验证：不联网，不需要 GitHub 远端
elif (( PUBLISH || PUBLISH_ONLY )); then
  log "GitHub 前置检查（远端/凭据；发布会推送 tag$( (( TAG_ONLY )) || echo ' 与当前分支' )，其可达历史对公开可见）"
  gh_preflight
else
  # 构建+归档+打 tag：版本唯一性要查远端 tag，只需要远端配置（不需要凭据）
  rl_gh_verify_remote "$GITHUB_REMOTE" || exit 1
fi

# ─── 版本唯一性（fail-closed；--publish-only 不出新版本、--allow-dirty 不打 tag，均跳过）──
if (( ! PUBLISH_ONLY && ! ALLOW_DIRTY )); then
  log "版本唯一性检查: $VERSION_NAME"
  git rev-parse -q --verify "refs/tags/$TAG_NAME" > /dev/null \
    && fail "本地 tag $TAG_NAME 已存在（重发已归档版本用 --publish-only）"
  # git 的 stdout 与 stderr 分开落一次性临时目录（子 shell 内 trap 清理）：只按 stdout 判断 tag 是否存在，
  # stderr 上形似引用记录的诊断不参与判断；失败只留阶段 / git 退出码 / 固定类别
  REMOTE_TAGS="$( tmpd=$(mktemp -d "${TMPDIR:-/tmp}/rluniq.XXXXXX") || exit 97; trap 'rm -rf -- "$tmpd"' EXIT
                  gh_git_query "版本唯一性：查询远端 tag" 30 "$tmpd/ls_tag.out" ls-remote --tags "$RL_GH_PINNED_URL" "refs/tags/$TAG_NAME" || exit $?
                  cat "$tmpd/ls_tag.out" || exit $? )" \
    || fail "查询远端 tag 失败（网络/权限），fail-closed 拒绝发版"
  [[ -z "$REMOTE_TAGS" ]] || fail "远端已存在 tag $TAG_NAME"
  [[ -e "$RELEASE_DIR/$APK_NAME" ]] && fail "release/ 已有该版本产物: $APK_NAME"
  pass "tag $TAG_NAME 本地/远端均不存在，release/ 无该版本产物"
fi

# ─── --publish-only：不构建，校验 tag 与 release/ 归档完整后发布 ────────────
if (( PUBLISH_ONLY )); then
  MODE_FLAG=--publish-only
  log "$MODE_FLAG：校验归档完整性（不构建）"
  git rev-parse -q --verify "refs/tags/$TAG_NAME" > /dev/null \
    || fail "$MODE_FLAG：本地 tag $TAG_NAME 不存在。发版产物由 release_build.sh 归档时创建，勿手工造 tag 绕门禁"
  TAG_COMMIT=$(git rev-parse --verify "$TAG_NAME^{commit}") \
    || fail "$MODE_FLAG：本地 tag $TAG_NAME 未指向 commit"
  HEAD_COMMIT=$(git rev-parse HEAD) || fail "$MODE_FLAG：HEAD 不可解析"
  if [[ "$TAG_COMMIT" != "$HEAD_COMMIT" ]]; then
    # 只按 tag 发布：HEAD 可以领先 tag，但领先部分只能改 scripts/（发版工具自身，例如指纹
    # 扫描规则的修正；发布中途失败后修脚本再重跑的情形）；应用源码与 tag 不一致时照旧拒绝。
    # 推当前分支时，分支扫描与推送用的是分支当前提交，这些 scripts/ 提交随之公开。
    # 逐个核对领先提交（tag..HEAD 的每一个提交，相对它的每个父提交）：
    #   - 只比 tag 与 HEAD 两端的树会漏掉「改了再改回去」的提交，而这些提交同样会被推出去；
    #   - --no-renames：scripts/ 外的文件挪进 scripts/ 时，被删掉的旧路径也要被拦下；
    #   - -m：合并提交相对任一父提交的改动都算数（默认不显示合并提交的差异）；
    #   - --root：合并进来的无关根提交相对「空树」列出整棵树（不带它时根提交的差异为空，
    #     一份与 tag 的树相同的无关历史会被静默推送公开）；
    #   - git 命令失败 ≠ 没有改动：读不到改动清单就拒绝（fail-closed）。
    # 历史视图（替换引用 / grafts）由脚本开头的全局环境固定为真实图，这里的核对与推送看到同一份历史。
    git -c advice.graftFileDeprecated=false merge-base --is-ancestor "$TAG_COMMIT" HEAD \
      || fail "$MODE_FLAG：tag $TAG_NAME 不在 HEAD 的历史上（切回 tag 所在提交重跑）"
    AHEAD_COMMITS=$(git -c advice.graftFileDeprecated=false rev-list "$TAG_COMMIT..HEAD") \
      || fail "$MODE_FLAG：列不出 tag $TAG_NAME 之后的提交（git rev-list 失败）"
    for c in $AHEAD_COMMITS; do
      AHEAD_RC=0
      AHEAD_PATHS="$(git -c core.quotePath=false -c advice.graftFileDeprecated=false diff-tree --root --no-commit-id --name-only --no-renames -r -m "$c")" \
        || AHEAD_RC=$?
      [[ "$AHEAD_RC" -eq 0 ]] \
        || fail "$MODE_FLAG：读取 tag $TAG_NAME 之后提交 ${c:0:8} 的改动清单失败（git diff-tree rc=$AHEAD_RC），fail-closed"
      # 清单按行核对：含换行的异常路径被拆开后至少有一段不以 scripts/ 开头而被拒绝，不会放过
      while IFS= read -r path; do
        [[ -n "$path" ]] || continue
        [[ "$path" == scripts/* ]] \
          || fail "$MODE_FLAG：tag $TAG_NAME 之后的提交 ${c:0:8} 改了 scripts/ 之外的文件（$path）；HEAD 只能领先发版脚本"
      done <<< "$AHEAD_PATHS"
    done
    log "tag $TAG_NAME 之后只有 scripts/ 的提交（$(git rev-list --count "$TAG_COMMIT"..HEAD) 个），HEAD 领先 tag 仍按 tag 发布"
  fi
  [[ -f "$RELEASE_DIR/$APK_NAME" ]] || fail "$MODE_FLAG：归档缺失 release/$APK_NAME"
  [[ -f "$RELEASE_DIR/SHA256SUMS" ]] || fail "$MODE_FLAG：release/SHA256SUMS 缺失"
  grep -qxF "release/$APK_NAME" <(awk '{print $2}' "$RELEASE_DIR/SHA256SUMS") \
    || fail "$MODE_FLAG：SHA256SUMS 缺当前版本条目: release/$APK_NAME"
  sha256sum -c "$RELEASE_DIR/SHA256SUMS" > /dev/null \
    || fail "$MODE_FLAG：SHA256SUMS 校验失败（归档损坏）"
  # 预期 versionCode 独立来源：被发布 tag 提交的 gradle.properties（LEGACY 表中的历史
  # tag 用表值——其提交的 gradle.properties 尚无该 key），不信任归档 APK 自读值
  # （否则等于自比，APK code 错也会 PASS）。
  # git show 原始字节经临时文件直入 parser（不经 bash 变量——NUL 会被丢弃仅留 warning）。
  EXPECT_CODE=$(expected_code_for_tag "$TAG_NAME") \
    || fail "$MODE_FLAG：无法读取/解析 tag 提交的 gradle.properties 的 versionCode（fail-closed）: $TAG_NAME"
  assert_code_monotonic "$EXPECT_CODE" "$VERSION_NAME" || fail "$MODE_FLAG：versionCode 单调性门禁失败"
  find_aapt
  EMBEDDED_NAME=$(apk_version_name "$RELEASE_DIR/$APK_NAME")
  VERSION_CODE=$(apk_version_code "$RELEASE_DIR/$APK_NAME")
  [[ -n "$EMBEDDED_NAME" && -n "$VERSION_CODE" ]] \
    || fail "$MODE_FLAG：归档 APK 内嵌版本解析失败（fail-closed）: $APK_NAME"
  [[ "$EMBEDDED_NAME" == "$EMBED_NAME" ]] \
    || fail "$MODE_FLAG：归档 APK 内嵌 versionName($EMBEDDED_NAME)与请求版本($EMBED_NAME)不一致"
  "$REPO_ROOT/scripts/release_assert_apk.sh" "$RELEASE_DIR/$APK_NAME" "$EMBED_NAME" "$EXPECT_CODE" "$PINNED_CERT_SHA256" \
    || fail "$MODE_FLAG：归档 APK 断言失败（含 versionCode 与 tag 提交 gradle.properties 期望值比对）"
  pass "归档完整（APK+SHA256SUMS+断言）"
  run_publish_step
  echo
  echo "$MODE_FLAG 完成: $VERSION_NAME (versionCode $VERSION_CODE)  tag: $TAG_NAME"
  exit 0
fi

# ─── versionCode 独立预期（仓库根 gradle.properties 严格解析，先于版本注入）────
log "versionCode 期望值: 从 gradle.properties 严格解析（注入前）"
EXPECT_CODE=$(parse_version_code_props "$REPO_PROPS") \
  || fail "gradle.properties versionCode 解析失败（key 必须恰好一处且整行严格 key=canonical十进制），fail-closed"
assert_code_monotonic "$EXPECT_CODE" "$VERSION_NAME" || fail "versionCode 单调性门禁失败"
pass "gradle.properties versionCode=$EXPECT_CODE（独立预期来源 + 单调性检查）"

# ─── 版本注入（sed 改写 + 构建后还原）────────────────────────────────────
# app/build.gradle.kts 硬编码 versionName = "X.Y.Z"（无 v 前缀，无 env 注入），构建前改写、
# 无论如何（成功/失败/中断经 EXIT trap）还原备份；父层 trap 仅在 inject 成功、
# 还原责任交接完成后激活。备份/还原的 fail-closed 语义
# （备份完整校验后才激活恢复责任；还原失败保留备份并终止）在
# scripts/release_version_inject.sh 中实现，由 scripts/release_test.sh 回归。
log "版本注入: versionName → $EMBED_NAME（构建后还原）"
VERSION_INJECT="$REPO_ROOT/scripts/release_version_inject.sh"
BUILD_GRADLE="$REPO_ROOT/app/build.gradle.kts"
GRADLE_BAK="$BUILD_GRADLE.release-bak"
# 还原失败必须终止后续归档/tag/发布：绝不带着改写过的构建文件继续，也绝不把
# 残缺备份静默盖回去——保留备份、非零退出，人工处理。
restore_gradle() {
  if ! bash "$VERSION_INJECT" restore "$BUILD_GRADLE"; then
    echo "FATAL release_build: 版本注入还原失败，已终止（备份保留在 $GRADLE_BAK，请人工恢复后重试）" >&2
    exit 1
  fi
}
# 先注入、后激活 trap：只有 inject 成功返回（helper 已确认备份完整并把还原责任
# 移交父层）后，父层 EXIT trap 才接管还原。inject 失败（含残留备份拒绝）时父层
# 绝不 mv 未知/残留备份去覆盖源文件——helper 自身的 cp+cmp 门槛与 trap 已保证
# 源文件未被改动或已自动还原。
bash "$VERSION_INJECT" inject "$BUILD_GRADLE" "$EMBED_NAME" || fail "版本注入失败（源文件已还原或未改动；父层不接管残留备份）"
EXIT_RESTORE=restore_gradle   # 还原责任交给 EXIT trap（见 on_exit）

# ─── compose 资源生成残留清理（构建前；只删生成/中间产物，绝不碰源码目录）────
# 增量构建会把已删除语言的 Compose 资源（values-de 等 .cvr）残留在下列生成/中间
# 目录里并再次打进 APK。逐个 realpath 校验位于对应模块 build/ 内且存在才删，
# 空/防误删双保险（${REPO_ROOT:?} 防空变量）。产物侧由 release_assert_apk.sh 的
# 语言断言（rl_check_apk_lang）兜底。
clean_compose_residue() {
  local base=${REPO_ROOT:?} d rp cleaned=0
  for d in \
    "$base/sharednew/build/generated/compose" \
    "$base/sharednew/build/generated/assets/copyAndroidMainComposeResourcesToAndroidAssets" \
    "$base/sharednew/build/generated/supportedLanguages" \
    "$base/sharednew/build/intermediates/assets" \
    "$base/app/build/intermediates/assets" \
    "$base/app/build/intermediates/compressed_assets" \
  ; do
    [[ -n "${d:?}" ]] || { fail "compose 残留清理：目标路径为空（fail-closed）"; }
    [[ -e "$d" ]] || continue
    rp=$(realpath -- "$d") || { fail "compose 残留清理：realpath 失败: $d"; }
    case "$rp" in
      "$base/sharednew/build/generated/"*|"$base/sharednew/build/intermediates/"*|"$base/app/build/intermediates/"*) ;;
      *) fail "compose 残留清理：realpath 越界（不在 sharednew/build 或 app/build 生成/中间目录内）: $rp"; ;;
    esac
    rm -rf -- "$rp" || fail "compose 残留清理：rm 失败: $rp"
    log "清理 compose 资源生成残留: ${rp#"$base"/}"
    cleaned=$((cleaned+1))
  done
  pass "compose 资源生成残留清理完成（清理 $cleaned 个目录；构建将以全新资源重新生成）"
}
clean_compose_residue

# ─── 构建 ────────────────────────────────────────────────────────────────
log "构建 :app:assembleRelease（versionName=$EMBED_NAME）"
export SIGNING_KEYSTORE_PATH SIGNING_KEY_ALIAS
export SIGNING_KEY_PASSWORD=$DSH_KEY_PASSWORD
export SIGNING_STORE_PASSWORD=$DSH_KEYSTORE_PASSWORD
# 构建程序的输出不直接继承到日志：整段写进一次性文件，成功即删；失败只回显经 rl_log_filter 的末尾
# （统一出口只管 stderr，构建程序的 stdout 另有一条通路）
BUILD_LOG=$(mktemp "${TMPDIR:-/tmp}/rlbuild.XXXXXX") || fail "无法创建构建日志的临时文件（mktemp 失败）"
BUILD_RC=0
./gradlew --no-daemon :app:assembleRelease --console=plain >"$BUILD_LOG" 2>&1 || BUILD_RC=$?
if (( BUILD_RC != 0 )); then
  tail -n 60 -- "$BUILD_LOG" | rl_log_filter >&2 || true
  fail "构建失败（gradle 退出码 $BUILD_RC；完整构建日志：$BUILD_LOG）"
fi
rm -f -- "$BUILD_LOG"
restore_gradle || fail "构建成功但版本注入还原失败（备份保留在 $GRADLE_BAK，请人工恢复）"
EXIT_RESTORE=""   # 已还原，EXIT trap 不再负责
# 注入 helper 只注入 versionName；还原后 gradle.properties 的 code 必须与注入前一致
# （构建不改该文件，断言纯防意外改动），否则 fail-closed
EXPECT_CODE_AFTER=$(parse_version_code_props "$REPO_PROPS") \
  || fail "构建后 gradle.properties versionCode 再解析失败（fail-closed）"
[[ "$EXPECT_CODE_AFTER" == "$EXPECT_CODE" ]] \
  || fail "构建前后 gradle.properties versionCode 不一致（$EXPECT_CODE → $EXPECT_CODE_AFTER），fail-closed"

OUT_APK=""
for cand in "$OUT_APK_DIR/app-release.apk" "$OUT_APK_DIR/app-release-unsigned.apk"; do
  [[ -f "$cand" ]] && OUT_APK=$cand && break
done
[[ -n "$OUT_APK" ]] || fail "构建后未找到产物（$OUT_APK_DIR/app-release[.apk|-unsigned.apk]）"
[[ "$OUT_APK" != *-unsigned.apk ]] || warn "产物为 unsigned（签名配置未生效；断言大概率失败）"
pass "构建完成: $OUT_APK"

# ─── 读取构建产物版本（versionCode 实际值 = 产物 manifest；预期值 = 受控源码）──
log "读取构建产物版本"
find_aapt
EMBEDDED_NAME=$(apk_version_name "$OUT_APK")
VERSION_CODE=$(apk_version_code "$OUT_APK")
[[ -n "$EMBEDDED_NAME" && -n "$VERSION_CODE" ]] \
  || fail "构建产物内嵌版本解析失败（fail-closed）: $OUT_APK"
[[ "$EMBEDDED_NAME" == "$EMBED_NAME" ]] \
  || fail "构建产物内嵌 versionName($EMBEDDED_NAME)与请求版本($EMBED_NAME)不一致"
pass "versionName=$EMBEDDED_NAME versionCode=$VERSION_CODE"

# ─── 断言（期望 versionCode = gradle.properties 严格解析的 EXPECT_CODE，非 APK 自读值）──
log "断言产物"
"$REPO_ROOT/scripts/release_assert_apk.sh" "$OUT_APK" "$EMBED_NAME" "$EXPECT_CODE" "$PINNED_CERT_SHA256" \
  || fail "产物断言失败（含 versionCode 与 gradle.properties 期望值比对）"

# ─── --allow-dirty 到此为止（不归档/不打 tag/不发布）──────────────────────
if (( ALLOW_DIRTY )); then
  echo
  echo "========================================================================="
  echo "  构建验证通过（--allow-dirty 脏树模式）"
  echo "  版本: $EMBED_NAME (code $VERSION_CODE)    tag: $TAG_NAME（未打）"
  echo "  产物: $OUT_APK（未归档）"
  echo "  release/ 未做任何变更"
  echo "========================================================================="
  exit 0
fi

# ─── 归档（release/ 只留最新版，SHA256SUMS 全量重生成）────────────────────
log "归档 release/$APK_NAME"
mkdir -p "$RELEASE_DIR"
cp -- "$OUT_APK" "$RELEASE_DIR/$APK_NAME"
# 清理旧版本 APK（只留最新），随后全量重生成 SHA256SUMS
find "$RELEASE_DIR" -maxdepth 1 -type f -name '*.apk' ! -name "$APK_NAME" -delete
( cd "$REPO_ROOT" && sha256sum "release/$APK_NAME" > "$RELEASE_DIR/SHA256SUMS" )
pass "归档完成（release/ 仅保留 $APK_NAME + SHA256SUMS）"

# ─── tag（HEAD 打 tag）──────────────────────────────────────────────────
log "打 tag $TAG_NAME"
git tag "$TAG_NAME" || fail "git tag $TAG_NAME 失败"
pass "tag $TAG_NAME → $(git rev-parse --short HEAD)"

if (( PUBLISH )); then
  run_publish_step
  echo
  echo "========================================================================="
  echo "  发版完成: $EMBED_NAME (code $VERSION_CODE)  tag: $TAG_NAME"
  echo "========================================================================="
  exit 0
fi

echo
echo "构建+归档+tag 完成: $EMBED_NAME (code $VERSION_CODE)  tag: $TAG_NAME"
echo "对外发布: scripts/release_build.sh $VERSION_NAME --publish-only"
