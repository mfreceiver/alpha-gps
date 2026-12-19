#!/usr/bin/env bash
# assert_asset_url_trusted（scripts/release_lib.sh）自测：纯离线、无网络、
# 无 git 仓库依赖。校验资产下载 URL 的同源约束（astra P2-1）：release_build.sh 在 GitHub release
# 资产对账下载的首跳之前调用它；函数按参数通用，这里的主机/仓库用占位
# forge.example.com:443 / owner/alphagps（纯占位，不对应任何真实仓库）。
#   场景 1  合法 URL（精确 host:port / repo / tag / 资产名）→ 放行
#   场景 2  http scheme → 拒绝
#   场景 3  错误 host（缺端口 / 期望无端口却带 :443）→ 拒绝
#   场景 4  错误端口（:8443 / :4443）→ 拒绝
#   场景 5  userinfo（https://a:b@host:port/..）→ 拒绝
#   场景 6  '@' 旁路（https://forge.example.com:443@evil.com/..）→ 拒绝
#   场景 7  '..' 路径穿越 → 拒绝
#   场景 8  '%2e%2e' 编码穿越 → 拒绝
#   场景 9  控制字符（\n / \r / \t / \x01）→ 拒绝
#   场景 10 空 URL / 缺参数 → 拒绝
#   场景 11 错误 repo 路径 → 拒绝
#   场景 12 错误 tag 路径 → 拒绝
#   场景 13 空白 / 反斜杠 / 查询串 / fragment / 前缀拼接 host → 拒绝
#   场景 14 大小写 host（HTTPS://FORGE.EXAMPLE.COM:443/..）→ 拒绝（netloc 精确比较）
#   场景 15 变异验证：弱实现（netloc 后缀匹配 / path 前缀匹配）必须被子域 host、
#           path 前缀拼接等用例区分——这些输入不含 '@'，能穿过其余守卫，
#           仅被“精确 netloc/path 匹配”拦截
#   场景 16  拒绝说明不回显 URL 里的主机 / 路径
#   场景 17  统一日志出口 rl_log_filter（release_build.sh 的全部 stderr 经它出去）
#   场景 18  rl_gh_url_allowed 的拒绝说明不回显 URL 片段；畸形 netloc 不抛异常
#   场景 19  rl_log_filter_start / rl_log_filter_stop：收回时日志已排空；后台子进程攥着 stderr 时至多等 5 秒
#   场景 20  出口运行期间子程序拿不到通向原 stderr 的旁路 fd（本 shell 不保存原 stderr 的副本）；收回后不再有输出
#   （场景 16–19 与 release_github_test.sh 场景 26–29 是同一份修复的单元面与接线面）
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
LIB=$HERE/release_lib.sh
# shellcheck source=release_lib.sh
source "$LIB"

TMP=$(mktemp -d)
trap 'rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0
check() { # check <desc> <expr...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

H=forge.example.com:443          # 占位主机（期望 netloc）
RP=owner/alphagps                # 占位仓库路径
TAG=v0.1.2
ASSET=alpha-gps-0.1.2.apk
P="/$RP/releases/download/$TAG/$ASSET"

accept() { # accept <desc> <url>（期望 rc=0）
  local desc=$1 url=$2 out rc
  out=$(assert_asset_url_trusted "$url" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
  check "接受: $desc" test "$rc" -eq 0
}
reject() { # reject <desc> <url>（期望 rc≠0 且 stderr 有 FAIL）
  local desc=$1 url=$2 out rc
  out=$(assert_asset_url_trusted "$url" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
  check "拒绝: $desc" test "$rc" -ne 0
  check "拒绝: $desc → stderr 含 FAIL" grep -q "FAIL" "$TMP/err"
}

echo "== 场景 1: 合法 URL → 放行 =="
accept "合法 URL（host:port/repo/tag/asset 精确匹配）" "https://$H$P"

echo "== 场景 2: http scheme → 拒绝 =="
reject "http://（明文）" "http://$H$P"

echo "== 场景 3: 错误 host（缺端口）→ 拒绝 =="
reject "host 无端口 forge.example.com" "https://forge.example.com$P"
out=$(assert_asset_url_trusted "https://forge.example.com:443$P" "forge.example.com" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "期望无端口时带显式 :443 → 拒绝（netloc 精确比较）" test "$rc" -ne 0

echo "== 场景 4: 错误端口 → 拒绝 =="
reject "端口 8443" "https://forge.example.com:8443$P"
reject "端口 4443" "https://forge.example.com:4443$P"

echo "== 场景 5: userinfo → 拒绝 =="
reject "userinfo a:b@host" "https://a:b@$H$P"

echo "== 场景 6: '@' 旁路 → 拒绝 =="
reject "'@' 旁路（host:port@evil.com）" "https://forge.example.com:443@evil.com$P"
reject "'@' 旁路（host:port@evil.com:443）" "https://forge.example.com:443@evil.com:443$P"

echo "== 场景 7: '..' 路径穿越 → 拒绝 =="
reject "tag 段 '..' 穿越" "https://$H/$RP/releases/download/../v0.1.1/$ASSET"
reject "repo 段 '..' 穿越" "https://$H/../other/releases/download/$TAG/$ASSET"

echo "== 场景 8: '%2e%2e' 编码穿越 → 拒绝 =="
reject "tag 段 %2e%2e" "https://$H/$RP/releases/download/%2e%2e/v0.1.1/$ASSET"
reject "资产名 %2e%2e 前缀" "https://$H$P/%2e%2e%2F$ASSET"

echo "== 场景 9: 控制字符 → 拒绝 =="
reject "URL 尾部 \\n" "https://$H$P"$'\n'
reject "URL 尾部 \\r" "https://$H$P"$'\r'
reject "URL 中间 \\t" "https://$H"$'\t'"$P"
reject "URL 中间 \\x01" "https://$H"$'\x01'"$P"

echo "== 场景 10: 空 URL / 缺参数 → 拒绝 =="
reject "空 URL" ""
out=$(assert_asset_url_trusted "https://$H$P" "" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "缺 host 参数 → 非零" test "$rc" -ne 0

echo "== 场景 11: 错误 repo 路径 → 拒绝 =="
reject "错误 repo（evil/alphagps）" "https://$H/evil/alphagps/releases/download/$TAG/$ASSET"
reject "repo 少一层（仅 alphagps）" "https://$H/alphagps/releases/download/$TAG/$ASSET"

echo "== 场景 12: 错误 tag 路径 → 拒绝 =="
reject "错误 tag（v0.1.1）" "https://$H/$RP/releases/download/v0.1.1/$ASSET"
reject "tag 前缀拼接（v0.1.2x）" "https://$H/$RP/releases/download/${TAG}x/$ASSET"
reject "错误资产名" "https://$H/$RP/releases/download/$TAG/alpha-gps-0.1.1.apk"

echo "== 场景 13: 空白/反斜杠/查询串/fragment → 拒绝 =="
reject "URL 内空格" "https://$H$P x"
reject "URL 内反斜杠" "https://$H\\$P"
reject "带查询串 ?x=1" "https://$H$P?x=1"
reject "带 fragment #f" "https://$H$P#f"

echo "== 场景 14: host 大小写 → 拒绝（netloc 精确比较） =="
reject "大写 host" "https://FORGE.EXAMPLE.COM:443$P"
reject "大写 scheme" "HTTPS://$H$P"

echo "== 场景 15: 变异验证——仅被精确 netloc/path 匹配拦截的输入 =="
# 子域 / 后缀拼接 host 与 path 前缀拼接：不含 '@'、无控制字符、scheme 正确，
# 穿过其余所有守卫，只能靠精确相等拦截。
reject "子域 host evil.forge.example.com:443" "https://evil.forge.example.com:443$P"
reject "后缀拼接 host forge.example.com:443.evil.com" "https://forge.example.com:443.evil.com$P"
reject "path 前缀拼接（资产名后接 /x）" "https://$H$P/x"
MUTLIB=$TMP/release_lib_weak.sh
# mutant A：netloc 精确比较 → 后缀匹配（子域旁路的典型弱实现）。
# 该 mutant 必须放行子域用例（rc=0），才能证明此用例能捕获弱实现。
sed 's/if p\.netloc != host:/if not p.netloc.endswith(host):/' "$LIB" > "$MUTLIB"
out=$(bash -c "source '$MUTLIB'; assert_asset_url_trusted 'https://evil.forge.example.com:443$P' '$H' '$RP' '$TAG' '$ASSET'" 2>/dev/null); rc=$?
check "变异A（netloc 后缀匹配）放行子域用例（rc=0 才证明用例有效）" test "$rc" -eq 0
# mutant B：path 精确相等 → 前缀匹配（路径拼接旁路的典型弱实现）。
sed 's/if p\.path != expected_path:/if not p.path.startswith(expected_path):/' "$LIB" > "$MUTLIB"
out=$(bash -c "source '$MUTLIB'; assert_asset_url_trusted 'https://$H$P/x' '$H' '$RP' '$TAG' '$ASSET'" 2>/dev/null); rc=$?
check "变异B（path 前缀匹配）放行前缀拼接用例（rc=0 才证明用例有效）" test "$rc" -eq 0
# 反向锚点：真实库仍放行合法 URL。
accept "真实库再次放行合法 URL" "https://$H$P"

echo "== 场景 16: 拒绝说明不回显 URL 里的主机 / 路径（服务端返回的内容不进日志） =="
# 资产 URL 由服务端返回：失败说明只报哪一项不满足，不回显实际的主机 / 路径 / scheme（可能被回显成任意内容）
out=$(assert_asset_url_trusted "https://$H/$RP/releases/download/$TAG/PATH-MARKER-9c1e" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "拒绝: 路径带标记（与期望的资产名不符）" test "$rc" -ne 0
check "拒绝说明点名 path 一项，且不含路径标记" bash -c 'grep -q "path" "$1" && ! grep -q "PATH-MARKER" "$1"' _ "$TMP/err"
out=$(assert_asset_url_trusted "https://HOST-MARKER-9c1e$P" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "拒绝: 主机带标记" test "$rc" -ne 0
check "拒绝说明点名 host 一项，且不含主机标记" bash -c 'grep -q "host" "$1" && ! grep -q "HOST-MARKER" "$1"' _ "$TMP/err"
out=$(assert_asset_url_trusted "HTTP-MARKER-9c1e://$H$P" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "拒绝: scheme 不是 https" test "$rc" -ne 0
check "拒绝说明不含 URL 开头的原文" bash -c '! grep -q "MARKER" "$1"' _ "$TMP/err"


echo "== 场景 17: 统一日志出口 rl_log_filter（stderr 里的 URL / 网络主机打码；行数、文件名、字节原样） =="
# release_build.sh 把自己的全部 stderr（含 git / python / curl 的原样输出）接到这里再出去。合成标记一律以
# MARKER 命名：输出里出现任何一个即失败。
lf() { bash -c "source '$LIB'; rl_log_filter"; }              # stdin → stdout
printf '%s\n' 'curl: (6) Could not resolve host: HOST-MARKER-9c1e.example.org' \
  'Connected to release-assets.githubusercontent.com port 443' \
  "netloc 'NFKC-MARKER-9c1e.example.org' contains invalid characters under NFKC normalization" \
  "fatal: unable to access 'https://URL-MARKER-9c1e.example.org/a/b?token=TOKEN-MARKER-9c1e'" \
  'GET https://github.com/mfreceiver/alpha-gps/releases/download/PATH-MARKER-9c1e/x.apk?X-Amz-Signature=QUERY-MARKER-9c1e -> 200' \
  'FAIL 读取 gradle.properties 失败: app-release.apk release.jks local.env v0.17.1' \
  'GET https://github.com/org/PATH2-MARKER-9c1e/x.apk -> 200' \
  'x https://uploads.github.com/repos/PATH3-MARKER-9c1e' \
  'plain line without anything' \
  'FAIL GitHub 远端不存在：git remote add github https://github.com/mfreceiver/alpha-gps.git' > "$TMP/lf.in"
lf < "$TMP/lf.in" > "$TMP/lf.out"; rc=$?
check "退出码 0" test "$rc" -eq 0
check "行数不变" test "$(wc -l < "$TMP/lf.in")" -eq "$(wc -l < "$TMP/lf.out")"
check "输出不含任何标记" bash -c '! grep -q "MARKER" "$1"' _ "$TMP/lf.out"
check "curl 的 resolve host 行：主机换成 [host]" grep -qxF 'curl: (6) Could not resolve host: [host]' "$TMP/lf.out"
check "白名单主机的 Connected to 行原样" grep -qxF 'Connected to release-assets.githubusercontent.com port 443' "$TMP/lf.out"
check "Python 的 netloc 行：主机换成 [host]，其余文字保留" grep -qF "netloc '[host]' contains invalid characters under NFKC normalization" "$TMP/lf.out"
check "非白名单 URL 整个换成 [url]（query 里的 token 一并消失）" grep -qxF "fatal: unable to access '[url]'" "$TMP/lf.out"
check "白名单主机的 URL 只留主机，路径与 query 换成省略号" grep -qxF 'GET https://github.com/[…] -> 200' "$TMP/lf.out"
check "没有网络提示词的文件名、版本号原样" grep -qxF 'FAIL 读取 gradle.properties 失败: app-release.apk release.jks local.env v0.17.1' "$TMP/lf.out"
check "普通行原样" grep -qxF 'plain line without anything' "$TMP/lf.out"
check "白名单主机上没有 userinfo / query / fragment 的 URL：同样只留主机（路径可能是服务端选定的内容）" \
  grep -qxF 'FAIL GitHub 远端不存在：git remote add github https://github.com/[…]' "$TMP/lf.out"
check "白名单主机、只有路径没有 query 的 URL：路径换成省略号" grep -qxF 'GET https://github.com/[…] -> 200' "$TMP/lf.out"
check "uploads 主机只有路径的 URL：同样只留主机" grep -qxF 'x https://uploads.github.com/[…]' "$TMP/lf.out"
# 网络提示词后跟 to / from / via（curl 的 "Connected to X"）：非白名单主机换成 [host]，白名单主机原样；
# URL 路径中间的右括号（后面还有路径字符）属于 URL，句子末尾括住的右括号不属于 URL
printf '%s\n' 'Connected to CONNECT-MARKER-9c1e.example.org port 443' \
  'Connected to uploads.github.com port 443' \
  'GET https://PAREN-MARKER-9c1e.example.org/part)PATH-MARKER-9c1e/resource' \
  'GET https://api.github.com/part)PATH-MARKER-9c1e/resource' \
  'see (https://PAREN-MARKER-9c1e.example.org/a) end' | lf > "$TMP/lf.out"
check "Connected to 的非白名单主机换成 [host]" grep -qxF 'Connected to [host] port 443' "$TMP/lf.out"
check "Connected to 的白名单主机原样" grep -qxF 'Connected to uploads.github.com port 443' "$TMP/lf.out"
check "路径中间带右括号的非白名单 URL 整个换成 [url]" grep -qxF 'GET [url]' "$TMP/lf.out"
check "路径中间带右括号的白名单 URL 只留主机" grep -qxF 'GET https://api.github.com/[…]' "$TMP/lf.out"
check "句子末尾括住的右括号不属于 URL" grep -qxF 'see ([url]) end' "$TMP/lf.out"
check "本组输出不含任何标记" bash -c '! grep -q "MARKER" "$1"' _ "$TMP/lf.out"
# URL 段在段内不找结尾：连续右括号、问号与 query 都跟着 URL 一起打码（不在段内找结尾就不存在「截断点之后泄漏」）；
# 引号开头的 URL 延长到同一种闭合引号（空白也在段内），没有闭合引号就到行尾；段末尾不属于 URL 的句末标点与
# 配不平的右括号还回句子（旧版 `see ([url]).` 的行为保留）
printf '%s\n' \
  'GET https://PAREN-MARKER-9c1e.example.org/(x(y))PATH-MARKER-9c1e?value=QUERY-MARKER-9c1e' \
  'GET https://api.github.com/(x(y))PATH-MARKER-9c1e?value=QUERY-MARKER-9c1e' \
  'see (https://PAREN-MARKER-9c1e.example.org/a).' \
  "fatal: unable to access 'https://PAREN-MARKER-9c1e.example.org/a b?x=QUERY-MARKER-9c1e': The requested URL returned error: 404" \
  "y 'https://github.com/a b?x=QUERY-MARKER-9c1e'." \
  'x https://api.github.com/(x(y))p?q=1).' \
  'w "https://PAREN-MARKER-9c1e.example.org/a'"'"'b' \
  "u 'https://PAREN-MARKER-9c1e.example.org/x y" | lf > "$TMP/lf.out"
check "连续右括号与其后的路径、query 跟着 URL 一起打码" grep -qxF 'GET [url]' "$TMP/lf.out"
check "白名单主机上同样的后缀也只留主机" grep -qxF 'GET https://api.github.com/[…]' "$TMP/lf.out"
check "句末的右括号与句点不属于 URL（旧版行为保留）" grep -qxF 'see ([url]).' "$TMP/lf.out"
check "引号里的 URL 含空白：整段打码，闭合引号与其后的文字保留" grep -qxF "fatal: unable to access '[url]': The requested URL returned error: 404" "$TMP/lf.out"
check "引号里的白名单 URL 含空白：只留主机，闭合引号与句点保留" grep -qxF "y 'https://github.com/[…]'." "$TMP/lf.out"
check "段末尾配不平的右括号与句点还回句子" grep -qxF 'x https://api.github.com/[…]).' "$TMP/lf.out"
check "双引号开头、没有闭合引号的 URL 打码到行尾" grep -qxF 'w "[url]' "$TMP/lf.out"
check "单引号开头、没有闭合引号的 URL 打码到行尾" grep -qxF "u '[url]" "$TMP/lf.out"
check "本组输出不含任何标记" bash -c '! grep -q "MARKER" "$1"' _ "$TMP/lf.out"
printf 'no trailing newline, host: TRAIL-MARKER-9c1e.example.org' | lf > "$TMP/lf.out"
check "末尾没有换行的输入：输出也没有换行" test "$(wc -c < "$TMP/lf.out")" -eq "$(printf 'no trailing newline, host: [host]' | wc -c)"
printf '' | lf > "$TMP/lf.out"; rc=$?
check "空输入 → 空输出，退出码 0" bash -c 'test "$1" -eq 0 && [[ ! -s "$2" ]]' _ "$rc" "$TMP/lf.out"
printf 'bin\xff\xfe line\nnext\n' | lf > "$TMP/lf.out"; rc=$?
check "非 UTF-8 字节原样保留" bash -c 'cmp -s <(printf "bin\xff\xfe line\nnext\n") "$1"' _ "$TMP/lf.out"
# 一块里塞 3000 行、每行都带标记：逐块处理不丢行、不串行
{ for i in $(seq 1 3000); do printf 'host: H-MARKER-%d.example.org | tail %d\n' "$i" "$i"; done; } > "$TMP/lf.in"
lf < "$TMP/lf.in" > "$TMP/lf.out"; rc=$?
check "3000 行：行数不变、无标记、每行的尾部对应同一行号" bash -c '[[ "$(wc -l < "$1")" -eq 3000 ]] && ! grep -q MARKER "$1" && [[ "$(sed -n 1500p "$1")" == "host: [host] | tail 1500" ]]' _ "$TMP/lf.out"

echo "== 场景 18: rl_gh_url_allowed / assert_asset_url_trusted 的拒绝说明不回显 URL 片段；畸形 URL 不抛异常 =="
# URL 来自服务端（下载重定向的 Location / 资产表的 browser_download_url）。
ua() { rl_gh_url_allowed "$1" "$2" > "$TMP/out" 2> "$TMP/err"; }   # ua <类别> <URL> → rc
HOST_MARK_URL_NETLOC="HOST-MARKER-9c1e.example.org"
ua download "https://$HOST_MARK_URL_NETLOC/x"; rc=$?
check "白名单外主机 → 拒绝" test "$rc" -ne 0
check "拒绝说明不含主机标记" bash -c '! grep -q "MARKER" "$1"' _ "$TMP/err"
NETLOC_LEN=${#HOST_MARK_URL_NETLOC}
check "拒绝说明点名白名单（本地常量）与实际 netloc 的长度（不回显 netloc 本身）" \
  bash -c 'grep -q "主机不在白名单" "$1" && grep -q "长度 $2" "$1"' _ "$TMP/err" "$NETLOC_LEN"
ua download "SCHEME-MARKER-9c1e://github.com/x"; rc=$?
check "不以小写 https:// 开头 → 拒绝" test "$rc" -ne 0
check "拒绝说明不含 scheme 标记" bash -c '! grep -q "MARKER" "$1"' _ "$TMP/err"
ua download "https://[BRACKET-MARKER-9c1e/x"; rc=$?
check "方括号不配对的 netloc → 拒绝（不抛异常）" test "$rc" -ne 0
check "拒绝说明只报无法解析与异常类型，不含 Traceback 与标记" bash -c 'grep -q "URL 无法解析（ValueError）" "$1" && ! grep -q -E "MARKER|Traceback" "$1"' _ "$TMP/err"
ua download "https://github.com$(printf '\uff20')NFKC-MARKER-9c1e.example.org/x"; rc=$?
check "NFKC 归一化后变形的 netloc → 拒绝（不抛异常）" test "$rc" -ne 0
check "拒绝说明不含 Traceback 与标记" bash -c '! grep -q -E "MARKER|Traceback" "$1"' _ "$TMP/err"
out=$(assert_asset_url_trusted "https://[BRACKET-MARKER-9c1e$P" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "资产 URL 校验：方括号不配对 → 拒绝（不抛异常）" test "$rc" -ne 0
check "资产 URL 校验：说明不含 Traceback 与标记" bash -c 'grep -q "URL 无法解析（ValueError）" "$1" && ! grep -q -E "MARKER|Traceback" "$1"' _ "$TMP/err"
out=$(assert_asset_url_trusted "https://$H$(printf '\uff20')NFKC-MARKER-9c1e.example.org$P" "$H" "$RP" "$TAG" "$ASSET" 2>"$TMP/err"); rc=$?
check "资产 URL 校验：NFKC 归一化后变形 → 拒绝（不抛异常）" test "$rc" -ne 0
check "资产 URL 校验：说明不含 Traceback 与标记" bash -c '! grep -q -E "MARKER|Traceback" "$1"' _ "$TMP/err"


echo "== 场景 19: rl_log_filter_start / rl_log_filter_stop：收回时日志已排空；后台子进程攥着 stderr 时至多等 5 秒 =="
# 小脚本：起出口 → 一个继承 stderr 的后台子进程（holder）→ 脚本自己与外部程序各写一行带主机的 stderr → 收回 → 退出
cat > "$TMP/mini.sh" <<'MINI'
set -uo pipefail
source "$1"; holder=$2; rc_want=$3
rl_log_filter_start || exit 9
bash -c "$holder" &
echo "script: could not resolve host: MINI-MARKER-9c1e.example.org" >&2
bash -c 'echo "child: Could not resolve host: MINI-MARKER-9c1e.example.org" >&2'
rl_log_filter_stop
exit "$rc_want"
MINI
run_mini() { # run_mini <desc> <holder 命令> <期望退出码> <用时上限（秒）>
  local t0=$SECONDS rc
  bash "$TMP/mini.sh" "$LIB" "$2" "$3" > "$TMP/mini.out" 2>&1; rc=$?
  check "mini（$1）: 退出码 $3（收回出口不改退出码）" test "$rc" -eq "$3"
  check "mini（$1）: 用时不超过 $4 秒（实际 $(( SECONDS - t0 )) 秒）" test $(( SECONDS - t0 )) -le "$4"
  check "mini（$1）: 脚本自己与外部程序的两行 stderr 都在输出里" \
    bash -c 'grep -qxF "script: could not resolve host: [host]" "$1" && grep -qxF "child: Could not resolve host: [host]" "$1"' _ "$TMP/mini.out"
  check "mini（$1）: 输出不含主机标记" bash -c '! grep -q MARKER "$1"' _ "$TMP/mini.out"
}
run_mini "后台子进程立刻退出 → 出口读到 EOF" 'exit 0' 0 4
run_mini "后台子进程攥着 stderr 不放（sleep 8）→ 等 5 秒后照常退出" 'sleep 8' 0 7
run_mini "非 0 退出码原样传出" 'exit 0' 7 4
( source "$LIB"; rl_log_filter_stop ); rc=$?
check "没有启动过出口时 rl_log_filter_stop 什么都不做（rc=0）" test "$rc" -eq 0

echo "== 场景 20: 出口运行期间子程序拿不到通向原 stderr 的旁路 fd；收回后不再有输出 =="
# 原 stderr 曾经留在 fd 9 上：exec 出去的子程序（git / curl / python）继承得到一条绕过出口的旁路。
# 现在本 shell 不保存它的副本——子程序看到的 fd 集合与没起出口时完全一样，写 9 号也写不进去
base_fds=$(bash -c 'ls /proc/self/fd | sort')
cat > "$TMP/fds.sh" <<'FDS'
source "$1"
rl_log_filter_start || exit 9
bash -c 'ls /proc/self/fd | sort' > "$2"
python3 -c 'import os; print("\n".join(sorted(os.listdir("/proc/self/fd"))))' > "$3"
bash -c 'echo leak >&9' 2>/dev/null; echo "write9=$?" > "$4"
echo "before-stop: Could not resolve host: GUARD-MARKER-7d2b.example.net" >&2
rl_log_filter_stop
echo "after-stop: MUST-NOT-APPEAR" >&2
FDS
bash "$TMP/fds.sh" "$LIB" "$TMP/fds.bash" "$TMP/fds.python" "$TMP/fds.w9" >"$TMP/fds.out" 2>&1; rc=$?
check "起出口 → 子程序看 fd → 收回：rc=0" test "$rc" -eq 0
check "出口运行期间 exec 出去的 bash 看到的 fd 集合与没起出口时相同（没有旁路 fd）" test "$base_fds" = "$(cat "$TMP/fds.bash")"
check "出口运行期间 exec 出去的 python 看到的 fd 集合与没起出口时相同（没有旁路 fd）" test "$base_fds" = "$(cat "$TMP/fds.python")"
check "子程序往 9 号 fd 写：写不进去（出口运行期间不存在这条旁路）" grep -qx write9=1 "$TMP/fds.w9"
check "收回之前的 stderr 经出口打码" grep -qxF 'before-stop: Could not resolve host: [host]' "$TMP/fds.out"
check "收回之后 stderr 丢弃：之后写的行不出现" bash -c '! grep -q MUST-NOT-APPEAR "$1"' _ "$TMP/fds.out"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
