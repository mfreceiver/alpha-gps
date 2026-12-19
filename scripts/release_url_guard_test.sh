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

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
