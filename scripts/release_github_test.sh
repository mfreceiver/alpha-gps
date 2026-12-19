#!/usr/bin/env bash
# GitHub 发布步骤自测（唯一发布目的地）：纯函数（scripts/release_lib.sh rl_gh_*）+ release_build.sh 接线。
# 全程无网络：沙箱 git 仓库 + 本地 bare 仓库充当 GitHub 远端 + fake curl（python，模拟
# api/uploads/github.com、CDN 302）+ fake git（PATH 垫片：仅传输层 ls-remote/push 把公开 URL
# 字面量换成本地 bare、其它网络目的地/按远端名传输一律拒绝并记录；其余全部透传真实 git）+ git
# credential store（沙箱 HOME）。**沙箱里 GitHub 远端的 url 就是真实公开 URL，不用 insteadOf 改写**
# （否则会被目的地校验正确拒绝）；生产校验不留任何测试后门。不会对真实 GitHub 做任何请求。
# 沙箱仓库一律经 sb_git_init（release_test_pass_stub.sh）创建：仓库级关闭钩子、固定身份、不签名，
# 不随宿主全局 git 配置变化（不加 --no-verify）。
#   场景 1  rl_gh_url_allowed：api/upload/download 合法主机放行
#   场景 2  拒绝：'@' 旁路 / 子域 / 后缀拼接 / 端口 / 大小写 / http 降级 / 类别串用 / 控制字符 /
#           反斜杠 / 空白 / fragment / 空 / 未知类别 / 裸 githubusercontent.com / raw 子域
#   场景 3  变异验证：netloc 后缀匹配、去掉 scheme 校验的弱实现必须放行对应坏输入
#   场景 4  rl_gh_location_from_headers：大小写、缺失、重复、多响应块取最后一块、无状态行
#   场景 5  rl_gh_remote_url_ok / rl_gh_curl_config（token 形态/头注入）/ rl_gh_release_field
#   场景 6  --publish-only 全链成功：建 release、上传、推 tag + 当前分支（默认）、token 不进 argv、
#           带凭据请求只去 api/uploads、下载两跳匿名且无 -L、历史公开提示、成功输出
#   场景 7  幂等重跑：不再上传、不新建 release，同 tag 同 commit 同 sha 跳过
#   场景 8  同名资产不同内容中止（size 不同 / digest 不同 / 无 digest 但内容被篡改）→ 退出码 1
#   场景 9  GitHub 失败 → 退出码 1，报告已完成部分不回滚并给出 --publish-only 重跑提示（无 DELETE）
#   场景 9b GitHub 错误响应体（含合成敏感标记）不写进日志：查询 500 / 创建 422 / 上传 500
#   场景 10 重定向策略：evil 主机 / http 降级 / '@' 旁路 / 相对 Location / 二次重定向 / 内容篡改
#           → 全部中止且从不请求恶意主机；objects.githubusercontent.com 与 release-assets 均放行
#   场景 11 前置检查：缺 GitHub 远端 / 远端 url 非 github.com/mfreceiver/alpha-gps / 缺凭据 →
#           退出码 1 且尚未发起任何请求（构建+tag 模式同样需要远端）；自定义远端名
#   场景 12 GitHub 远端 tag 已存在于不同 commit → 中止；同 commit → 跳过
#   场景 13 默认推 tag + 当前分支；--tag-only 只推 tag
#   场景 14 选项互斥/适用性校验与 --help（不再出现已退役选项）
#   场景 15 --publish-only 前置：本地 tag 缺失/归档 sha 被改/tag 之后的提交改了 scripts/ 之外/脏树 → 退出码 1；只有 scripts/ 提交 → 通过
#   场景 15b HEAD 领先 tag 的门禁逐提交核对：scripts/ 外的文件挪进 scripts/、加了又删、合并提交夹带的
#           scripts/ 外改动、git diff-tree 失败 → 退出码 1 且零请求零传输；scripts/ 上的正常合并 → 通过
#   场景 15c 退出码只有 0 / 1：不在 git 工作区、未受保护的 git 命令以 42 失败、发布临时目录建不出来
#           （mktemp -d 失败 → 零传输零请求）
#   场景 16 脚本变异验证：去掉重定向白名单校验 / 改成跟随重定向 / 放过第二跳 3xx（第二跳 302 带着与本地
#           完全相同的字节也必须失败，不靠哈希兜底）→ 必须检出
#   场景 17 GitHub 推送目的地校验：规范化函数、URL 净化、真实 git 配置矩阵（split fetch/push、pushurl、insteadOf、
#           pushInsteadOf、多 URL、别名+字面量改写、env 注入配置）+ 库级变异
#   场景 18 脚本级目的地：上述绕过 → 退出码 1 且零请求零传输；传输钉定到 URL 字面量（wire 日志不变量、
#           followTags=false、无 force）；前置检查之后被改 pushurl → 发布步骤重验证拒绝；生产默认值
#           不可被环境变量绕过 + 变异
#   场景 19 错误日志不回显 URL 内嵌令牌（假 token）+ 变异
#   场景 20 `bash -x` / SHELLOPTS=xtrace 下 stderr 不含假口令/假 token（各层防护独立有效）+ 变异
#   场景 21 GitHub 推送前指纹扫描：历史、注解 tag、分支、路径例外及配置不可用
#   场景 22 指纹扫描失败：不推送、不创建也不改动远端已有的 tag / 分支 / release（私钥头规则）；
#           Markdown 源码引用（新后缀）照常发布，同一行出现敏感地址仍拦截
#   场景 23 grafts 过时提示回归：控制探针（诚实跳过）、--publish-only（推分支+幂等跳推、双语）无提示、固定对象三变量不丢
#   场景 24 --publish 从构建走到发布：假 gradlew 产出 APK，同一事件流里 构建 → 推 tag → 推分支 → 建 release → 上传
#   场景 24b 脚本变异：砍掉 --publish 的发布调用 / 分支 push 挪到建 release 之后，两条断言都必须检出
#   （场景 25–29 见各段标题：重定向白名单、资产表校验、历史视图、版本唯一性、不是 git 工作区）
#   场景 30 git 网络命令（ls-remote / push）与凭据助手的原始诊断不进日志：失败说明只有阶段、退出码、类别与行数
#   场景 31 复用已有 release 的进度不回显服务端的 release ID（先输出进度、随后才失败的整次运行也在扫描之内）
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
source "$HERE/release_test_pass_stub.sh"
sb_git_hermetic   # 测试进程内的 git 也不读宿主全局/系统配置（沙箱脚本经 rb 的 GIT_CONFIG_GLOBAL 取沙箱文件）
LIB=$HERE/release_lib.sh
# shellcheck source=release_lib.sh
source "$LIB"

TMP=$(mktemp -d)
# 兜底：镜像本脚本自身的 stderr（结束时原样回显，不吞）。shell 展开错误（bad substitution 等）
# 发生在 check 的参数展开阶段，不进 PASS/FAILED 计数，脚本会假绿（2026-11 曾出现
# ${#"$(...)"} 写法导致断言静默丢失）。退出前核对镜像文件，发现此类错误一律判失败。
# 方案：同步把 stderr 重定向到文件（无异步 tee / 进程替换，无竞态），原 stderr 保存在 FD3；
# EXIT trap 里把镜像一次性回显到 FD3 后再清理 TMP。取舍：脚本运行期间 stderr 内容不再
# 实时可见，只在结束时统一回显（本脚本无用例依赖实时 stderr）。2026-11 的 ${#"$(...)"} 事故
# 即由此兜底捕获目标而来。
SELF_STDERR=$TMP/self_stderr.log
exec 3>&2 2>"$SELF_STDERR"
trap 'cat -- "$SELF_STDERR" >&3 2>/dev/null || true; rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0
check() { # check <desc> <expr...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

unset ALPHAGPS_GITHUB_REMOTE ALPHAGPS_FINGERPRINTS_FILE   # 配置只来自沙箱 scripts/release.local.env 与显式 env

# ══ 纯函数 ═════════════════════════════════════════════════════════════════
allow() { # allow <kind> <url>
  local k=$1 u=$2
  rl_gh_url_allowed "$k" "$u" >/dev/null 2>"$TMP/err"; local rc=$?
  check "放行[$k]: $u" test "$rc" -eq 0
}
deny() { # deny <kind> <url>
  local k=$1 u=$2
  rl_gh_url_allowed "$k" "$u" >/dev/null 2>"$TMP/err"; local rc=$?
  check "拒绝[$k]: $(printf '%q' "$u")" test "$rc" -ne 0
  check "拒绝[$k]: stderr 含 FAIL" grep -q FAIL "$TMP/err"
}

echo "== 场景 1: rl_gh_url_allowed 合法主机 =="
allow api "https://api.github.com/repos/mfreceiver/alpha-gps/releases"
allow upload "https://uploads.github.com/repos/mfreceiver/alpha-gps/releases/1/assets?name=x.apk"
allow download "https://github.com/mfreceiver/alpha-gps/releases/download/v1/x.apk"
allow download "https://objects.githubusercontent.com/github-production-release-asset-2e65be/1/abc?X-Amz-Signature=s&x=1"
allow download "https://release-assets.githubusercontent.com/github-production-release-asset/1/abc?sp=r"

echo "== 场景 2: rl_gh_url_allowed 拒绝清单 =="
deny api "https://api.github.com@evil.com/x"
deny api "https://evil.com@api.github.com/x"
deny api "https://api.github.com:443@evil.com/x"
deny api "https://evil.api.github.com/x"
deny api "https://api.github.com.evil.com/x"
deny api "https://api.github.com:443/x"
deny api "https://api.github.com:8443/x"
deny api "https://API.GITHUB.COM/x"
deny api "http://api.github.com/x"
deny api "HTTPS://api.github.com/x"
deny api "ftp://api.github.com/x"
deny api "//api.github.com/x"
deny api "/relative/path"
deny api "https://api.github.com./x"
deny api "https://api.github.com/x#frag"
deny api "https://api.github.com/x"$'\n'
deny api "https://api.github.com/x"$'\r'
deny api "https://api.github.com/"$'\t'"x"
deny api "https://api.github.com/ x"
deny api "https://api.github.com\\@evil.com/x"
deny api ""
deny api "https://uploads.github.com/x"            # 类别串用：upload 主机不是 api
deny upload "https://api.github.com/x"             # 类别串用：api 主机不是 upload
deny upload "https://github.com/x"
deny api "https://objects.githubusercontent.com/x"
deny download "https://api.github.com/x"           # 下载白名单不含 api/uploads
deny download "https://uploads.github.com/x"
deny download "https://githubusercontent.com/x"    # 裸域不在白名单
deny download "https://raw.githubusercontent.com/x"
deny download "https://evilobjects.githubusercontent.com/x"
deny download "https://objects.githubusercontent.com.evil.com/x"
deny download "https://evil.objects.githubusercontent.com/x"
deny download "https://github.com.evil.com/x"
deny download "https://evil-github.com/x"
deny download "https://github.com:443/x"
deny download "https://release-assets.githubusercontent.com:8443/x"
deny download "https://gıthub.com/x"               # 非 ASCII 同形主机
rl_gh_url_allowed bogus "https://github.com/x" >/dev/null 2>"$TMP/err"; rc=$?
check "未知类别 → 非零" test "$rc" -ne 0

echo "== 场景 3: 白名单变异验证 =="
MUTLIB=$TMP/lib_mut.sh
sed 's/if p\.netloc not in hosts:/if not any(p.netloc.endswith(h) for h in hosts):/' "$LIB" > "$MUTLIB"
bash -c 'source "$1"; rl_gh_url_allowed download "https://evil.objects.githubusercontent.com/x"' _ "$MUTLIB" >/dev/null 2>&1; rc=$?
check "变异A（netloc 后缀匹配）放行子域主机（rc=0 才证明用例有效）" test "$rc" -eq 0
sed -e 's/if not url\.startswith("https:\/\/"):/if False:/' -e 's/if p\.scheme != "https":/if False:/' "$LIB" > "$MUTLIB"
bash -c 'source "$1"; rl_gh_url_allowed download "http://github.com/x"' _ "$MUTLIB" >/dev/null 2>&1; rc=$?
check "变异B（去掉 https 校验）放行 http 降级（rc=0）" test "$rc" -eq 0
sed 's/if "@" in url:/if False:/' "$LIB" > "$MUTLIB"
bash -c 'source "$1"; rl_gh_url_allowed api "https://api.github.com@evil.com/x"' _ "$MUTLIB" >/dev/null 2>&1; rc=$?
check "仅删 '@' 检查时 netloc 精确匹配仍拦截旁路（纵深防御）" test "$rc" -ne 0
sed -e 's/if "@" in url:/if False:/' -e 's/if p\.username is not None or p\.password is not None:/if False:/' -e 's/if p\.netloc not in hosts:/if not p.netloc.startswith(hosts[0]):/' "$LIB" > "$MUTLIB"
bash -c 'source "$1"; rl_gh_url_allowed api "https://api.github.com@evil.com/x"' _ "$MUTLIB" >/dev/null 2>&1; rc=$?
check "变异C（删 '@'/userinfo 检查 + netloc 前缀匹配）放行 userinfo 旁路（rc=0）" test "$rc" -eq 0
rl_gh_url_allowed download "http://github.com/x" >/dev/null 2>&1; rc=$?
check "真实库仍拒绝 http 降级" test "$rc" -ne 0

echo "== 场景 4: rl_gh_location_from_headers =="
hdr() { printf "$1" > "$TMP/h.txt"; }
hdr 'HTTP/2 302 \r\nlocation: https://release-assets.githubusercontent.com/a?b=1\r\ncontent-length: 0\r\n\r\n'
OUT=$(rl_gh_location_from_headers "$TMP/h.txt" 2>/dev/null); rc=$?
check "小写 location 头" test "$rc" -eq 0 -a "$OUT" == "https://release-assets.githubusercontent.com/a?b=1"
hdr 'HTTP/1.1 302 Found\r\nLOCATION: https://x.example/p\r\n\r\n'
OUT=$(rl_gh_location_from_headers "$TMP/h.txt" 2>/dev/null); rc=$?
check "大写 LOCATION 头（大小写不敏感）" test "$rc" -eq 0 -a "$OUT" == "https://x.example/p"
hdr 'HTTP/2 302 \r\ncontent-length: 0\r\n\r\n'
rl_gh_location_from_headers "$TMP/h.txt" >/dev/null 2>"$TMP/err"; rc=$?
check "无 Location → 非零" test "$rc" -ne 0
hdr 'HTTP/2 302 \r\nlocation: https://a.example/1\r\nlocation: https://b.example/2\r\n\r\n'
rl_gh_location_from_headers "$TMP/h.txt" >/dev/null 2>"$TMP/err"; rc=$?
check "两个 Location → 非零" test "$rc" -ne 0
hdr 'HTTP/1.1 100 Continue\r\nlocation: https://stale.example/\r\n\r\nHTTP/2 302 \r\nlocation: https://last.example/z\r\n\r\n'
OUT=$(rl_gh_location_from_headers "$TMP/h.txt" 2>/dev/null); rc=$?
check "多响应块只看最后一块" test "$rc" -eq 0 -a "$OUT" == "https://last.example/z"
hdr 'location: https://a.example/\r\n\r\n'
rl_gh_location_from_headers "$TMP/h.txt" >/dev/null 2>"$TMP/err"; rc=$?
check "无 HTTP 状态行 → 非零" test "$rc" -ne 0
rl_gh_location_from_headers "$TMP/nonexistent" >/dev/null 2>"$TMP/err"; rc=$?
check "头文件缺失 → 非零" test "$rc" -ne 0

echo "== 场景 5: remote url / curl 配置 / release JSON =="
for u in "https://github.com/mfreceiver/alpha-gps" "https://github.com/mfreceiver/alpha-gps.git"; do
  rl_gh_remote_url_ok "$u"; check "远端 url 放行: $u" test $? -eq 0
done
for u in "https://github.com/mfreceiver/alpha-gps.git/" "http://github.com/mfreceiver/alpha-gps.git" \
         "git@github.com:mfreceiver/alpha-gps.git" "https://github.com.evil.com/mfreceiver/alpha-gps.git" \
         "https://github.com/Saschl/alpha-gps.git" "https://github.com/mfreceiver/alpha-gps2.git" \
         "https://user@github.com/mfreceiver/alpha-gps.git" "/tmp/some/local.git" "" "https://github.com/mfreceiver/alpha-gps.git "; do
  rl_gh_remote_url_ok "$u"; check "远端 url 拒绝: '$u'" test $? -ne 0
done
OUT=$(printf '%s' 'ghp_AbC123-_.x' | rl_gh_curl_config 2>/dev/null); rc=$?
check "合法 token 生成配置（含 Authorization: Bearer）" test "$rc" -eq 0 -a "$(grep -c 'Authorization: Bearer ghp_AbC123-_.x' <<<"$OUT")" -eq 1
for t in $'abc\nX-Evil: 1' 'abc def' 'abc"def' '' 'abc;def' $'abc\r'; do
  printf '%s' "$t" | rl_gh_curl_config >/dev/null 2>"$TMP/err"; rc=$?
  check "非法 token 形态拒绝: $(printf '%q' "$t")" test "$rc" -ne 0
done
cat > "$TMP/rel.json" <<'JSON'
{"id": 21, "assets": [
 {"name": "a.apk", "size": 5, "digest": "sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "state": "uploaded", "browser_download_url": "https://github.com/o/r/releases/download/v1/a.apk"},
 {"name": "b.apk", "size": 6, "digest": null, "state": "starter", "browser_download_url": "https://github.com/o/r/releases/download/v1/b.apk"}]}
JSON
OUT=$(rl_gh_release_field "$TMP/rel.json" id 2>/dev/null); check "release id=21" test "$OUT" == "21"
OUT=$(rl_gh_release_field "$TMP/rel.json" assets 2>/dev/null)
check "assets: digest 小写化并取 sha256 / null → '-' / state 保留" \
  test "$(head -1 <<<"$OUT" | cut -f3)" == "$(printf 'a%.0s' $(seq 1 64))" -a "$(sed -n 2p <<<"$OUT" | cut -f3,4)" == $'-\tstarter'
echo '{"id": "21"}' > "$TMP/rel2.json"; rl_gh_release_field "$TMP/rel2.json" id >/dev/null 2>&1; check "id 非整数 → 非零" test $? -ne 0
echo '{"id": 0}' > "$TMP/rel2.json"; rl_gh_release_field "$TMP/rel2.json" id >/dev/null 2>&1; check "id=0 → 非零" test $? -ne 0
echo 'not json' > "$TMP/rel2.json"; rl_gh_release_field "$TMP/rel2.json" assets >/dev/null 2>&1; check "非 JSON → 非零" test $? -ne 0
echo '{"assets": {"a":1}}' > "$TMP/rel2.json"; rl_gh_release_field "$TMP/rel2.json" assets >/dev/null 2>&1; check "assets 非列表 → 非零" test $? -ne 0

# ══ 接线：沙箱 + fake curl ═══════════════════════════════════════════════════
SHIM=$TMP/shim; mkdir -p "$SHIM"
cat > "$SHIM/curl" <<'PYEOF'
#!/usr/bin/env python3
# fake curl：模拟 api.github.com / uploads.github.com / github.com 下载 302 / CDN。
import hashlib, json, os, re, sys
from urllib.parse import urlsplit, parse_qs

D = os.environ["FAKE_DIR"]
LOG = os.environ["FAKE_LOG"]
ST = os.path.join(D, "state.json")
argv = sys.argv[1:]
VALOPTS = {"-o", "-w", "-X", "-d", "-H", "-m", "-D", "-K", "--data-binary", "--proto",
           "--proto-redir", "--max-filesize", "--url", "-F", "-u", "--user"}
o, flags, url, i = {}, set(), None, 0
while i < len(argv):
    a = argv[i]
    if a in VALOPTS:
        o.setdefault(a, []).append(argv[i + 1]); i += 2
    elif a.startswith("-"):
        flags.add(a); i += 1
    else:
        url = a; i += 1
if "--url" in o:
    url = o["--url"][-1]
with open(os.path.join(D, "argv.log"), "a") as f:
    f.write(" ".join(argv) + "\n")
cfg = ""
if o.get("-K") == ["-"]:
    cfg = sys.stdin.read()
follow = bool(flags & {"-L", "--location"})
state = json.load(open(ST)) if os.path.exists(ST) else {}
state.setdefault("gh", None)
method = (o.get("-X") or [None])[-1] or ("POST" if ({"-d", "--data-binary", "-F"} & set(o)) else "GET")

def log(u, m):
    with open(LOG, "a") as f:
        f.write(json.dumps({"method": m, "url": u, "cfg": bool(cfg), "auth": "Authorization: Bearer" in cfg,
                            "follow": follow, "no_location": "--no-location" in flags,
                            "proto_redir": (o.get("--proto-redir") or [""])[-1]}) + "\n")
    # 与 fake git / 假 gradlew 共用的事件流：追加写短行（O_APPEND），行序即真实调用顺序
    with open(os.path.join(D, "events.log"), "a") as f:
        uu = urlsplit(u)
        f.write("curl %s %s%s\n" % (m, uu.netloc, uu.path))

def body_path():
    for k in ("--data-binary", "-F"):
        for v in o.get(k, []):
            mm = re.search(r"@(.+)$", v)
            if mm:
                return mm.group(1)
    return None

def body_file():
    for v in o.get("-d", []):
        if v.startswith("@"):
            return v[1:]
    raise SystemExit("no body")

def j(obj): return json.dumps(obj).encode()

def err_body(default):
    # FAKE_GH_ERR_BODY：错误响应体（模拟服务端回显请求细节的任意内容；脚本不得把它写进日志）
    v = os.environ.get("FAKE_GH_ERR_BODY")
    return v.encode() if v else default

def grel(r):
    dm = os.environ.get("FAKE_GH_DIGEST", "")
    out = []
    for a in r["assets"]:
        d = {"name": a["name"], "size": a["size"], "state": a.get("state", "uploaded"),
             "browser_download_url": "https://github.com/mfreceiver/alpha-gps/releases/download/%s/%s" % (r["tag"], a["name"])}
        if os.environ.get("FAKE_GH_BAD_URL"):
            d["browser_download_url"] = "https://evil.example.org/mfreceiver/alpha-gps/releases/download/%s/%s" % (r["tag"], a["name"])
        # FAKE_GH_URL_PATH_MARK：browser_download_url 的路径段来自服务端，这里换成带合成标记的路径（同源校验必须
        # 拒绝，且不把路径写进日志）
        if os.environ.get("FAKE_GH_URL_PATH_MARK"):
            d["browser_download_url"] = "https://github.com/mfreceiver/alpha-gps/releases/download/%s/URLPATH-MARKER-7f3a" % (r["tag"])
        # FAKE_GH_BAD_URL=nfkc：browser_download_url 的主机段带全角 '@'（ASCII 的 '@' 检查拦不住），urlsplit 对它做
        # NFKC 归一化时抛 ValueError，异常文本原样带着主机段。脚本只报「无法解析」，不回显。
        if os.environ.get("FAKE_GH_BAD_URL") == "nfkc":
            d["browser_download_url"] = "https://github.com\uff20NFKC-MARKER-5d2e.example.org/mfreceiver/alpha-gps/releases/download/%s/%s" % (r["tag"], a["name"])
        # FAKE_GH_ASSET_ECHO：往资产表的服务端字段里塞合成标记——state / size 对全部资产生效；
        # after 只作用于本次运行新建的 release（上传后复查资产表那一步）。脚本不得把这些字段写进日志。
        echo = os.environ.get("FAKE_GH_ASSET_ECHO", "")
        if echo == "state" or (echo == "after" and r.get("fresh")):
            d["state"] = "STATE-MARKER-7f3a"
        elif echo == "surrogate":
            d["state"] = "\ud800"   # 孤立代理项：JSON 文本合法，却写不成 UTF-8（脚本只报固定说明，不抛异常）
        elif echo == "size":
            d["size"] = "SIZE-MARKER-7f3a"
        if dm == "none":
            pass
        elif dm == "wrong":
            d["digest"] = "sha256:" + "0" * 64
        else:
            d["digest"] = "sha256:" + a["sha"]
        out.append(d)
    return {"id": r["id"], "tag_name": r["tag"], "assets": out}

def handle(u, m):
    sp = urlsplit(u); host, path = sp.netloc, sp.path
    q = parse_qs(sp.query)
    env = os.environ
    GH = "/repos/mfreceiver/alpha-gps"
    if host == "api.github.com":
        if re.fullmatch(GH + r"/releases/tags/(.+)", path) and m == "GET":
            if env.get("FAKE_GH_TAG_STATUS"):
                return int(env["FAKE_GH_TAG_STATUS"]), {}, err_body(b'{"message":"x"}')
            r = state["gh"]
            return (200, {}, j(grel(r))) if r else (404, {}, b'{"message":"Not Found"}')
        if path == GH + "/releases" and m == "POST":
            if env.get("FAKE_GH_FAIL") == "create":
                return 422, {}, err_body(b'{"message":"Validation Failed"}')
            state["gh"] = {"id": 21, "tag": json.loads(open(body_file(), "rb").read())["tag_name"], "assets": [], "fresh": True}
            return 201, {}, j(grel(state["gh"]))
        mm = re.fullmatch(GH + r"/releases/(\d+)", path)   # 资产表 / 上传都按 state 里的 release ID 匹配（不写死 21）
        if mm and m == "GET" and state.get("gh") and int(mm.group(1)) == state["gh"]["id"]:
            return 200, {}, j(grel(state["gh"]))
        return 599, {}, b"UNHANDLED api " + u.encode()
    if host == "uploads.github.com":
        mm = re.fullmatch(GH + r"/releases/(\d+)/assets", path)
        if mm and m == "POST" and state.get("gh") and int(mm.group(1)) == state["gh"]["id"]:
            if env.get("FAKE_GH_FAIL") == "upload":
                return 500, {}, err_body(b'{"message":"upload boom"}')
            p = body_path(); name = q["name"][0]
            os.makedirs(os.path.join(D, "blobs"), exist_ok=True)
            data = open(p, "rb").read()
            open(os.path.join(D, "blobs", name), "wb").write(data)
            state["gh"]["assets"].append({"name": name, "size": len(data), "sha": hashlib.sha256(data).hexdigest(), "state": "uploaded"})
            return 201, {}, b"{}"
        return 599, {}, b"UNHANDLED upload " + u.encode()
    if host == "github.com":
        mm = re.fullmatch(r"/mfreceiver/alpha-gps/releases/download/([^/]+)/([^/]+)", path)
        if mm:
            if env.get("FAKE_GH_REDIR_LOCATION"):
                loc = env["FAKE_GH_REDIR_LOCATION"]
            else:
                loc = "https://%s/github-production-release-asset/1/%s?X-Amz-Signature=zzz" % (
                    env.get("FAKE_GH_REDIR_HOST", "release-assets.githubusercontent.com"), mm.group(2))
            return 302, {"location": loc}, b""
        return 599, {}, b"UNHANDLED github.com " + u.encode()
    if path.startswith("/github-production-release-asset/"):   # CDN（任意主机都会服务，便于检出误请求）
        name = path.rsplit("/", 1)[1]
        p = os.path.join(D, "blobs", name)
        if env.get("FAKE_GH_DOUBLE") and not q.get("again"):
            # FAKE_GH_DOUBLE_BODY：第二跳 302 同时携带与本地完全相同的字节（哈希兜底无法区分，只能靠状态码）
            same = open(p, "rb").read() if (env.get("FAKE_GH_DOUBLE_BODY") and os.path.exists(p)) else b""
            return 302, {"location": "https://%s%s?again=1" % (host, path)}, same
        if not os.path.exists(p):
            return 404, {}, b""
        data = open(p, "rb").read()
        if env.get("FAKE_GH_TAMPER"):
            data = bytes([data[0] ^ 1]) + data[1:]
        return 200, {}, data
    return 599, {}, b"UNHANDLED " + u.encode()

cur, m = url, method
log(cur, m)
# FAKE_GH_CURL_RC=<阶段>：这一次请求像 curl 连接失败一样以 6 退出（不写 HTTP 码、不写响应文件）。
# assets = 资产表查询，download = 资产下载首跳。脚本的失败诊断必须同时留下 curl 退出码与 HTTP 码（此时 n/a）。
def curl_rc_hit(c):
    st = os.environ.get("FAKE_GH_CURL_RC", "")
    return (st == "assets" and c.startswith("https://api.github.com/") and re.search(r"/releases/\d+(\?|$)", c) is not None) \
        or (st == "download" and c.startswith("https://github.com/mfreceiver/alpha-gps/releases/download/")) \
        or (st == "download2" and "/github-production-release-asset/" in c and not c.startswith("https://github.com/"))
if curl_rc_hit(cur):
    # FAKE_GH_CURL_STDERR=1：像真的 curl 一样把失败诊断写到 stderr（带着本次请求的主机与整条 URL）；
    # FAKE_GH_CURL_W000=1 时再把 -w 的结果打成 000（连接失败时 curl 仍写 http_code=000）。脚本不得把 stderr 原样进日志。
    if os.environ.get("FAKE_GH_CURL_STDERR"):
        sys.stderr.write("curl: (6) Could not resolve host: %s STDERR-MARKER-5d2e %s\n" % (urlsplit(cur).netloc, cur))
    if os.environ.get("FAKE_GH_CURL_W000") and "-w" in o and "%{http_code}" in o["-w"][-1]:
        sys.stdout.write("000")
    sys.exit(6)
code, hdrs, body = handle(cur, m)
hops = 0
while follow and 300 <= code < 400 and "location" in hdrs and hops < 5:   # -L：跟随并记录（供检出违规）
    cur, m = hdrs["location"], "GET"; log(cur, m); code, hdrs, body = handle(cur, m); hops += 1
json.dump(state, open(ST, "w"))
if "-D" in o:
    with open(o["-D"][-1], "wb") as f:
        f.write(("HTTP/2 %d \r\n" % code + "".join("%s: %s\r\n" % kv for kv in hdrs.items()) + "\r\n").encode())
out = (o.get("-o") or [None])[-1]
if out and out != "/dev/null":
    with open(out, "wb") as f:
        f.write(body)
if "-w" in o and "%{http_code}" in o["-w"][-1]:
    sys.stdout.write(str(code))
sys.exit(0 if code != 599 else 6)
PYEOF
chmod +x "$SHIM/curl"

# fake git：传输层（ls-remote/push/fetch/pull/clone，且非 --get-url）按目的地处理，其余命令全部透传。
#   目的地 == 公开规范 URL 字面量 → 换成沙箱本地 bare（FAKE_GH_BARE）；
#   目的地是 github 远端名(github/gh)或含 '://' '@' 的其它网络地址 → 拒绝（exit 97）并记 BLOCKED（测试绝不触网）；
#   其余（本地路径）原样透传。每次传输调用把原始 argv 记入 $FAKE_DIR/gitwire.log。
cat > "$SHIM/git" <<'GITSHIM'
#!/usr/bin/env bash
real=${FAKE_REAL_GIT:?}
CANON=https://github.com/mfreceiver/alpha-gps.git
args=("$@"); i=0; sub=""
while (( i < ${#args[@]} )); do
  case "${args[i]}" in
    -c|-C) i=$((i+2)) ;;
    -*) i=$((i+1)) ;;
    *) sub=${args[i]}; break ;;
  esac
done
case "$sub" in
  ls-remote|push|fetch|pull|clone)
    getu=0; for a in "${args[@]}"; do [[ "$a" == --get-url ]] && getu=1; done
    if (( ! getu )); then
      j=$((i+1)); di=-1
      while (( j < ${#args[@]} )); do
        case "${args[j]}" in -*) ;; *) di=$j; break ;; esac
        j=$((j+1))
      done
      dest=""; (( di >= 0 )) && dest=${args[di]}
      echo "ARGV: $*" >> "${FAKE_DIR:?}/gitwire.log"
      if [[ "$dest" == "$CANON" ]]; then
        echo "git $sub $dest ${args[di+1]:-}" >> "$FAKE_DIR/events.log"   # 共用事件流（见 fake curl）
        args[di]=${FAKE_GH_BARE:?}
        # FAKE_GIT_LSREMOTE_RAW=1：发布步骤里带 `^{}` 剥壳模式的那次 ls-remote 不透传，直接返回一行非对象 ID 的输出
        if [[ -n "${FAKE_GIT_LSREMOTE_RAW:-}" ]]; then
          for a in "${args[@]}"; do
            [[ "$a" == refs/tags/*'^{}' ]] && { printf 'NOT-AN-OID-MARKER\trefs/tags/v0.1.2\n'; exit 0; }
          done
        fi
      else
        case "$dest" in
          github|gh|*://*|*@*) echo "BLOCKED $sub dest=$dest" >> "$FAKE_DIR/gitwire.log"
                               echo "fake git: 拒绝非钉定/网络传输目的地: $dest" >&2; exit 97 ;;
        esac
      fi
    fi ;;
esac
if [[ -n "${FAKE_GIT_ENV_LOG:-}" ]]; then
  # FAKE_GIT_ENV_GCC=1：再记两列 GIT_CONFIG_COUNT / GIT_CONFIG_KEY_8（发版脚本追加自己的命令级配置之后的值）
  printf '%s\t%s\t%s\t%s' "${sub:-_}" "${GIT_NO_REPLACE_OBJECTS:-}" "${GIT_NO_LAZY_FETCH:-}" "${GIT_GRAFT_FILE:-}" >> "$FAKE_GIT_ENV_LOG"
  if [[ -n "${FAKE_GIT_ENV_GCC:-}" ]]; then printf '\t%s\t%s' "${GIT_CONFIG_COUNT:-}" "${GIT_CONFIG_KEY_8:-}" >> "$FAKE_GIT_ENV_LOG"; fi
  printf '\n' >> "$FAKE_GIT_ENV_LOG"
fi
# FAKE_GIT_FAIL_SUB=<子命令>：该子命令一律以 42 失败（验证脚本把 git 命令失败当作「读不到」而不是「没有改动」）
if [[ -n "${FAKE_GIT_FAIL_SUB:-}" && "$sub" == "$FAKE_GIT_FAIL_SUB" ]]; then
  # FAKE_GIT_FAIL_STDERR：命中时先写到 stderr 的原文（模拟 git / 远端的原始诊断：诱饵主机、账号、remote: 行）
  [[ -z "${FAKE_GIT_FAIL_STDERR:-}" ]] || printf '%s\n' "$FAKE_GIT_FAIL_STDERR" >&2
  echo "fake git: 模拟 git $sub 失败（rc=42）" >&2; exit 42
fi
# FAKE_GIT_CRED_FAIL=<诱饵账号>：credential fill 以 128 失败，stderr 带凭据助手的提示
if [[ "$sub" == credential && -n "${FAKE_GIT_CRED_FAIL:-}" ]]; then
  printf '%s\n' "fatal: could not read Password from '/dev/tty': No such device or address" \
    "helper: pass show github.com/${FAKE_GIT_CRED_FAIL}: gpg: decryption failed: No secret key" >&2
  exit 128
fi
# FAKE_GIT_PUSH_STDERR / FAKE_GIT_LSREMOTE_STDERR / FAKE_GIT_LSREMOTE_STDERR_TAG：push / ls-remote 成功时追加到 stderr 的原文
# （git 的进度、remote: 行）；带 _TAG 的只给带 --tags 的那次 ls-remote（发布步骤的远端 tag 查询）
if [[ -z "${FAKE_GIT_PUSH_STDERR:-}${FAKE_GIT_LSREMOTE_STDERR:-}${FAKE_GIT_LSREMOTE_STDERR_TAG:-}" ]]; then exec "$real" "${args[@]}"; fi
"$real" "${args[@]}"; rc=$?
if (( rc == 0 )); then
  [[ "$sub" != push || -z "${FAKE_GIT_PUSH_STDERR:-}" ]] || printf '%s\n' "$FAKE_GIT_PUSH_STDERR" >&2
  if [[ "$sub" == ls-remote ]]; then
    [[ " ${args[*]} " != *" --tags "* || -z "${FAKE_GIT_LSREMOTE_STDERR_TAG:-}" ]] || printf '%s\n' "$FAKE_GIT_LSREMOTE_STDERR_TAG" >&2
    [[   " ${args[*]} " == *" --tags "* || -z "${FAKE_GIT_LSREMOTE_STDERR:-}"   ]] || printf '%s\n' "$FAKE_GIT_LSREMOTE_STDERR" >&2
  fi
fi
exit "$rc"
GITSHIM
chmod +x "$SHIM/git"
REAL_GIT=$(command -v git)

# fake mktemp：FAKE_MKTEMP_FAIL=1 时让 `mktemp -d` 以 73 失败，其余调用透传——验证发布临时目录建不出来时
# 脚本以 1 退出、零传输、零 API 请求（不带着空变量继续往下走）。
REAL_MKTEMP=$(command -v mktemp)
cat > "$SHIM/mktemp" <<'MKSHIM'
#!/usr/bin/env bash
if [[ "${FAKE_MKTEMP_FAIL:-}" == 1 && "${1:-}" == -d ]]; then
  echo "fake mktemp: 模拟 mktemp -d 失败" >&2; exit 73
fi
exec "${FAKE_REAL_MKTEMP:?}" "$@"
MKSHIM
chmod +x "$SHIM/mktemp"

# fake awk：FAKE_AWK_FAIL_TAG=1 时让远端 tag 解析那一次调用（`awk -v t=refs/tags/<tag> …`）以 42 失败，其余调用透传——
# 验证发布子 shell 里未受保护的命令失败会立即中止（退出码 1、不推送、不发请求），而不是带着空变量继续发布。
REAL_AWK=$(command -v awk)
cat > "$SHIM/awk" <<'AWKSHIM'
#!/usr/bin/env bash
if [[ "${FAKE_AWK_FAIL_TAG:-}" == 1 ]]; then
  prev=""
  for a in "$@"; do
    if [[ "$prev" == -v && "$a" == t=refs/tags/* ]]; then
      echo "fake awk: 模拟远端 tag 解析失败（rc=42）" >&2; exit 42
    fi
    prev=$a
  done
fi
exec "${FAKE_REAL_AWK:?}" "$@"
AWKSHIM
chmod +x "$SHIM/awk"

cat > "$TMP/logq.py" <<'PYEOF'
import json, sys
from urllib.parse import urlsplit
for line in open(sys.argv[1]):
    r = json.loads(line); u = urlsplit(r["url"])
    print("%s %s %s auth=%d cfg=%d follow=%d noloc=%d pr=%s" % (r["method"], u.netloc, u.path, r["auth"], r["cfg"],
          r["follow"], r["no_location"], r["proto_redir"]))
PYEOF

FIXTURE_CODE=3; FIXTURE_NAME=0.1.2; TAGV=v0.1.2; APKN=alpha-gps-0.1.2.apk
GH_TOKEN_VALUE=ghp_FAKEtoken123

make_sb() { # $1=名称 → $TMP/$1（沙箱仓库）；同时建 $TMP/$1-github.git 充当 GitHub 远端
  local SB=$TMP/$1
  rm -rf -- "$SB" "$SB-primary.git" "$SB-github.git"
  mkdir -p "$SB/scripts" "$SB/app" "$SB/home/jdk/bin" "$SB/home/.gradle" "$SB/home/.config/alphagps/signing" \
           "$SB/sdk/build-tools/33.0.0" "$SB/release"
  cp -- "$HERE/release_build.sh" "$HERE/release_version_inject.sh" "$HERE/release_lib.sh" "$HERE/release_assert_apk.sh" "$SB/scripts/"
  cp -- "$HERE/release_fingerprint_scan.py" "$SB/scripts/"
  printf '/home/\n/scripts/release.fingerprints\n' > "$SB/.gitignore"
  printf 'org.gradle.jvmargs=-Xmx1m\nalphagps.versionCode=%s\n' "$FIXTURE_CODE" > "$SB/gradle.properties"
  printf '        applicationId = "cn.vectory.alphagps"\n        versionName = "%s"\n' "$FIXTURE_NAME" > "$SB/app/build.gradle.kts"
  printf '#!/usr/bin/env bash\nexit 0\n' > "$SB/home/jdk/bin/java"; chmod +x "$SB/home/jdk/bin/java"
  local pin sha_col
  pin=$(sed -nE 's/^PINNED_CERT_SHA256="([0-9a-fA-F]+)"$/\1/p' "$SB/scripts/release_build.sh")
  [[ ${#pin} -eq 64 ]] || { echo "test-setup: 无法提取 PINNED_CERT_SHA256"; exit 2; }
  sha_col=$(sed 's/../&:/g; s/:$//' <<<"$pin")
  printf '#!/usr/bin/env bash\nif [[ "${1:-}" == -list ]]; then printf "  SHA256: %%s\\n" "%s"; exit 0; fi\nexit 1\n' \
    "$sha_col" > "$SB/home/jdk/bin/keytool"; chmod +x "$SB/home/jdk/bin/keytool"
  printf '#!/usr/bin/env bash\nif [[ "${1:-} ${2:-}" == "verify --print-certs" ]]; then printf "Signer #1 certificate DN: CN=release\\nSigner #1 certificate SHA-256 digest: %s\\n" "%s"; exit 0; fi\n[[ "${1:-}" == verify ]] && exit 0\nexit 1\n' \
    "$pin" > "$SB/sdk/build-tools/33.0.0/apksigner"; chmod +x "$SB/sdk/build-tools/33.0.0/apksigner"
  cat > "$SB/sdk/build-tools/33.0.0/aapt" <<'AAPT'
#!/usr/bin/env bash
if [[ "${1:-} ${2:-}" == "dump badging" ]]; then
  # 测试钩子（场景 18）：aapt 在前置检查之后、发布步骤之前运行，用来改动本机配置
  [[ -z "${FAKE_AAPT_HOOK:-}" ]] || eval "$FAKE_AAPT_HOOK"
  printf "package: name='cn.vectory.alphagps' versionCode='%s' versionName='v%s'\n" "${AAPT_CODE:?}" "${AAPT_VNAME:?}"
  printf "uses-permission: name='android.permission.INTERNET'\n"
fi
exit 0
AAPT
  chmod +x "$SB/sdk/build-tools/33.0.0/aapt"
  printf 'sdk.dir=%s\n' "$SB/sdk" > "$SB/local.properties"
  make_test_pass "$SB/home/jdk/bin" "$SB/home"
  printf 'placeholder\n' > "$SB/home/.config/alphagps/signing/release.jks"
  printf 'https://ghuser:%s@github.com\n' "$GH_TOKEN_VALUE" > "$SB/home/.git-credentials"
  printf '[credential]\n\thelper = store --file=%s/home/.git-credentials\n' "$SB" > "$SB/home/.gitconfig"
  ( cd "$SB" && sb_git_init . && git add -A . && git commit -qm init && git tag v0.1.1 )
  local CR=assets/composeResources/cameragps.sharednew.generated.resources
  python3 -c 'import zipfile; z=zipfile.ZipFile("'"$SB"'/release/'"$APKN"'","w"); z.writestr("AndroidManifest.xml",""); z.writestr("lib/arm64-v8a/libsqliteJni.so",b"\x7fELF"); z.writestr("'"$CR"'/values/strings.cvr",b"en"); z.writestr("'"$CR"'/values-zh-rCN/strings.cvr",b"zh")'
  ( cd "$SB" && sha256sum "release/$APKN" > release/SHA256SUMS && git add -A . \
      && git -c user.email=t@t -c user.name=t commit -qm archive && git tag "$TAGV" )
  sb_git_init --bare "$SB-github.git"
  ( cd "$SB" && git remote add github https://github.com/mfreceiver/alpha-gps.git )   # 真实公开 URL；传输由 fake git 垫片换成本地 bare
  LSHA=$(sha256sum "$SB/release/$APKN" | awk '{print $1}')
}

fake_reset() { FAKE_DIR=$TMP/fake; rm -rf -- "$FAKE_DIR"; mkdir -p "$FAKE_DIR"; FAKE_LOG=$FAKE_DIR/req.jsonl; : > "$FAKE_LOG"; export FAKE_DIR FAKE_LOG; }
fake_clear_env() { unset FAKE_GH_FAIL FAKE_GH_DIGEST FAKE_GH_REDIR_HOST FAKE_GH_REDIR_LOCATION FAKE_GH_DOUBLE FAKE_GH_TAMPER FAKE_GH_BAD_URL FAKE_GH_URL_PATH_MARK FAKE_GH_CURL_RC FAKE_GH_TAG_STATUS FAKE_GH_DOUBLE_BODY FAKE_GH_ERR_BODY FAKE_AAPT_HOOK FAKE_GIT_FAIL_SUB FAKE_MKTEMP_FAIL \
  FAKE_GH_ASSET_ECHO FAKE_GIT_LSREMOTE_RAW FAKE_AWK_FAIL_TAG FAKE_GIT_FAIL_STDERR FAKE_GIT_CRED_FAIL FAKE_GIT_PUSH_STDERR FAKE_GIT_LSREMOTE_STDERR FAKE_GIT_LSREMOTE_STDERR_TAG; }

rb() { # rb <SB> <输出文件> <release_build.sh 参数...>   （FAKE_* 由调用方 export 或前缀传入）
  # 沙箱内 git 的全局配置 = 沙箱 HOME/.gitconfig（只含凭据 store），不读宿主全局/系统配置。
  local SB=$1 out=$2; shift 2
  : > "$FAKE_LOG"; : > "$FAKE_DIR/gitwire.log"; : > "$FAKE_DIR/events.log"
  local -a envu=(GIT_CONFIG_NOSYSTEM=1 "GIT_CONFIG_GLOBAL=$SB/home/.gitconfig")
  [[ -n "${RB_SHELLOPTS:-}" ]] && envu+=(SHELLOPTS=xtrace)   # 以 SHELLOPTS=xtrace 启动（含子 shell 继承）
  # 去掉测试进程为夹具固定的三个历史视图变量：发版脚本要靠自己的全局固定看到真实历史（只靠宿主环境的
  # 旧脚本会漏检），不能让夹具的环境替它补上。
  # RB_BASH_FLAGS（如 -x）：用 `bash -x scripts/release_build.sh` 启动
  # shellcheck disable=SC2086
  # RB_ENVU：调用方点名去掉的其它变量（空格分隔），如夹具经 sb_git_hermetic 导出的 GIT_CONFIG_VALUE_0
  local -a unsets=(GIT_NO_REPLACE_OBJECTS GIT_NO_LAZY_FETCH GIT_GRAFT_FILE)
  local v; for v in ${RB_ENVU:-}; do unsets+=("$v"); done
  local -a uopts=(); for v in "${unsets[@]}"; do uopts+=(-u "$v"); done
  ( cd "$SB" && env "${uopts[@]}" "${envu[@]}" \
      PATH="$SHIM:$SB/home/jdk/bin:$PATH" HOME="$SB/home" JAVA_HOME="$SB/home/jdk" \
      FAKE_GH_BARE="$SB-github.git" FAKE_REAL_GIT="$REAL_GIT" FAKE_REAL_MKTEMP="$REAL_MKTEMP" FAKE_REAL_AWK="$REAL_AWK" \
      DSH_KEYSTORE_PASSWORD=x DSH_KEY_PASSWORD=x AAPT_CODE=$FIXTURE_CODE AAPT_VNAME=$FIXTURE_NAME \
      timeout 120 bash ${RB_BASH_FLAGS:-} scripts/release_build.sh 0.1.2 "$@" ) > "$out" 2>&1
}
summ() { python3 "$TMP/logq.py" "$FAKE_LOG"; }
has_sum() { summ | grep -q -E -- "$1"; }
no_sum() { ! summ | grep -q -E -- "$1"; }
gh_tags() { git -C "$1" for-each-ref --format='%(refname)' refs/tags; }
gh_heads() { git -C "$1" for-each-ref --format='%(refname)' refs/heads; }
no_evil_requests() { ! grep -q -E 'evil|attacker' "$FAKE_LOG"; }
retag() { ( cd "$1" && git -c user.email=t@t -c user.name=t commit -qam mutate && git tag -d "$TAGV" >/dev/null && git tag "$TAGV" ); }
# 事件流 $FAKE_DIR/events.log：fake git 的传输、fake curl 的请求、假 gradlew 的构建按真实调用顺序各记一行。
# order_is <events.log> <正则...>：各模式首次出现的行号严格递增（缺任何一条也算不成立）。
order_is() {
  local f=$1; shift
  local prev=0 n pat
  for pat in "$@"; do
    n=$(grep -n -m1 -E -- "$pat" "$f" | cut -d: -f1); [[ -n "$n" ]] || return 1
    (( n > prev )) || return 1
    prev=$n
  done
}
order_broken() { ! order_is "$@"; }
ORDER_PATS=( 'gradlew assembleRelease' 'git push .*:refs/tags/v0\.1\.2$' 'git push .*:refs/heads/main$' \
             '^curl POST api\.github\.com/repos/mfreceiver/alpha-gps/releases$' '^curl POST uploads\.github\.com/' )
make_build_sb() { # make_build_sb <名>：把归档夹具退回到「还没构建」（去掉 release/ 产物与 tag），装上假 gradlew
  local SB=$TMP/$1
  ( cd "$SB" && git tag -d "$TAGV" > /dev/null && git rm -q -- "release/$APKN" release/SHA256SUMS \
      && git -c user.email=t@t -c user.name=t commit -qm unarchive ) || { echo "test-setup: make_build_sb 失败" >&2; exit 2; }
  # 假 gradlew：不构建，只产出与归档夹具同内容的 APK（产物断言照常跑），并在事件流里记一笔
  cat > "$SB/gradlew" <<GRADLEW
#!/usr/bin/env bash
echo "gradlew assembleRelease" >> "\${FAKE_DIR:?}/events.log"
mkdir -p "$SB/app/build/outputs/apk/release"
python3 -c 'import zipfile; z=zipfile.ZipFile("$SB/app/build/outputs/apk/release/app-release.apk","w"); z.writestr("AndroidManifest.xml",""); z.writestr("lib/arm64-v8a/libsqliteJni.so",b"\\x7fELF"); z.writestr("assets/composeResources/cameragps.sharednew.generated.resources/values/strings.cvr",b"en"); z.writestr("assets/composeResources/cameragps.sharednew.generated.resources/values-zh-rCN/strings.cvr",b"zh")'
GRADLEW
  chmod +x "$SB/gradlew"
  ( cd "$SB" && git add -- gradlew && git -c user.email=t@t -c user.name=t commit -qm gradlew )
}

echo "== 场景 6: --publish-only 全链成功（推 tag + 当前分支 → 建 release → 上传 → 对账） =="
make_sb s6; fake_reset; fake_clear_env
rb "$TMP/s6" "$TMP/s6.log" --publish-only; RC=$?
check "退出码 0" test "$RC" -eq 0
summ > "$TMP/s6.sum"
check "GitHub: 建 release（POST）" grep -q '^POST api.github.com /repos/mfreceiver/alpha-gps/releases ' "$TMP/s6.sum"
check "GitHub: 上传到 uploads.github.com" grep -q '^POST uploads.github.com /repos/mfreceiver/alpha-gps/releases/21/assets ' "$TMP/s6.sum"
check "GitHub: 下载首跳 github.com + 第二跳 release-assets.githubusercontent.com（共 2 次下载）" \
  test "$(grep -c -E '^GET (github.com /mfreceiver/alpha-gps/releases/download/|release-assets.githubusercontent.com /github-production-release-asset/)' "$TMP/s6.sum")" -eq 2
check "带凭据请求只发往 api.github.com / uploads.github.com" \
  bash -c '! grep -E "auth=1" "$1" | grep -v -E "^[A-Z]+ (api|uploads)\.github\.com " | grep -q -E "github"' _ "$TMP/s6.sum"
check "下载两跳均无凭据配置（cfg=0）" bash -c '! grep -E "^GET (github.com|release-assets)" "$1" | grep -q "cfg=1"' _ "$TMP/s6.sum"
cp -- "$TMP/s6.sum" "$TMP/s6.gh.sum"
check "GitHub 侧请求有 ≥6 条（防空过滤）" test "$(wc -l < "$TMP/s6.gh.sum")" -ge 6
check "GitHub 侧所有请求 --no-location 且无 -L（follow=0 noloc=1）" bash -c '! grep -q -E "follow=1|noloc=0" "$1"' _ "$TMP/s6.gh.sum"
check "GitHub 侧所有请求 proto-redir 均为 =https（未放开）" bash -c '! grep -v "pr==https" "$1" | grep -q .' _ "$TMP/s6.gh.sum"
check "token 不在任何 curl argv 中" bash -c '! grep -q "$2" "$1/argv.log"' _ "$FAKE_DIR" "$GH_TOKEN_VALUE"
check "token 不在脚本输出中" bash -c '! grep -q "$2" "$1"' _ "$TMP/s6.log" "$GH_TOKEN_VALUE"
BR6=$(git -C "$TMP/s6" rev-parse --abbrev-ref HEAD)
check "GitHub 远端收到 tag 与当前分支（默认）" test "$(gh_tags "$TMP/s6-github.git")" == "refs/tags/$TAGV" -a "$(gh_heads "$TMP/s6-github.git")" == "refs/heads/$BR6"
check "输出提示当前分支一并公开" grep -q "与当前分支" "$TMP/s6.log"
check "推送先于建 release：同一事件流里 推 tag → 推分支 → 建 release → 上传 顺序成立" \
  order_is "$FAKE_DIR/events.log" "${ORDER_PATS[@]:1}"
check "输出含『历史对公开可见』提示" grep -q "历史对公开可见" "$TMP/s6.log"
check "输出含 GitHub release 公开链接" grep -q "https://github.com/mfreceiver/alpha-gps/releases/tag/$TAGV" "$TMP/s6.log"
check "输出含资产对账通过（GitHub）" grep -q "GitHub 资产对账通过" "$TMP/s6.log"
check "GitHub 上存的资产与本地 sha 一致" test "$(sha256sum "$FAKE_DIR/blobs/$APKN" | awk '{print $1}')" == "$LSHA"

echo "== 场景 7: --publish-only 幂等重跑（同 tag 同 commit 同 sha 跳过） =="
rb "$TMP/s6" "$TMP/s7.log" --publish-only; RC=$?
check "退出码 0" test "$RC" -eq 0
summ > "$TMP/s7.sum"
check "未再次上传（无 uploads.github.com 请求）" bash -c '! grep -q "uploads.github.com" "$1"' _ "$TMP/s7.sum"
check "未再次建 release（复用，无 POST api.github.com）" bash -c '! grep -q "^POST api.github.com" "$1"' _ "$TMP/s7.sum"
check "日志说明跳过上传并对账通过" bash -c 'grep -q "跳过上传" "$1" && grep -q "GitHub 资产对账通过" "$1"' _ "$TMP/s7.log"
check "日志说明远端 tag 同 commit 跳过 push" grep -q "跳过 tag push" "$TMP/s7.log"
check "日志说明远端分支同 commit 跳过分支 push" grep -q "跳过分支 push" "$TMP/s7.log"
check "输出为 --publish-only 完成" grep -q -- "--publish-only 完成" "$TMP/s7.log"

echo "== 场景 8: 同名资产不同内容 → 中止（退出码 1，不上传） =="
seed_gh_asset() { # $1=same|diff  $2=可选覆盖 size
  rm -rf "$FAKE_DIR/blobs" "$FAKE_DIR/state.json"; mkdir -p "$FAKE_DIR/blobs"
  local f=$FAKE_DIR/blobs/$APKN
  cp "$TMP/s6/release/$APKN" "$f"
  if [[ "$1" != same ]]; then printf '\x00' | dd of="$f" bs=1 seek=0 count=1 conv=notrunc 2>/dev/null; fi
  python3 - "$f" "$FAKE_DIR/state.json" "${2:-}" <<'PY'
import hashlib, json, sys
data = open(sys.argv[1], "rb").read()
size = int(sys.argv[3]) if sys.argv[3] else len(data)
json.dump({"gh": {"id": 21, "tag": "v0.1.2", "assets": [
    {"name": "alpha-gps-0.1.2.apk", "size": size, "sha": hashlib.sha256(data).hexdigest(), "state": "uploaded"}]}},
    open(sys.argv[2], "w"))
PY
}
fake_reset; fake_clear_env
seed_gh_asset diff 999999
rb "$TMP/s6" "$TMP/s8a.log" --publish-only; RC=$?
check "size 不同 → 退出码 1" test "$RC" -eq 1
check "报告内容不一致，并给出 --publish-only 重跑提示" bash -c 'grep -q "内容不一致" "$1" && grep -q -- "--publish-only" "$1"' _ "$TMP/s8a.log"
check "未上传" no_sum "uploads.github.com"
seed_gh_asset diff
rb "$TMP/s6" "$TMP/s8b.log" --publish-only; RC=$?
check "同 size、远端 digest ≠ 本地 sha → 退出码 1" test "$RC" -eq 1
check "报告 sha256 不一致" grep -q "sha256 不一致" "$TMP/s8b.log"
seed_gh_asset same
FAKE_GH_DIGEST=wrong rb "$TMP/s6" "$TMP/s8c.log" --publish-only; RC=$?
check "digest 明确不等于本地 → 退出码 1" test "$RC" -eq 1
seed_gh_asset diff
FAKE_GH_DIGEST=none rb "$TMP/s6" "$TMP/s8d.log" --publish-only; RC=$?
check "无 digest、同 size、内容被改 → 下载重算对账不一致 → 退出码 1" test "$RC" -eq 1
check "报告下载重算不一致" grep -q "下载重算 sha256 不一致" "$TMP/s8d.log"
check "该路径未上传" no_sum "uploads.github.com"
seed_gh_asset same
FAKE_GH_DIGEST=none rb "$TMP/s6" "$TMP/s8e.log" --publish-only; RC=$?
check "无 digest、内容相同 → 下载对账通过，退出码 0（跳过上传）" test "$RC" -eq 0
# 资产表的服务端字段（state / size）不进日志：失败诊断只写本地值与固定措辞（字段值可能被服务端回显成任意内容）
seed_gh_asset same
FAKE_GH_ASSET_ECHO=state rb "$TMP/s6" "$TMP/s8f.log" --publish-only; RC=$?
check "远端资产 state 不是 uploaded → 退出码 1" test "$RC" -eq 1
check "报告状态不是 uploaded，且不回显服务端 state" bash -c 'grep -q "状态不是 uploaded" "$1" && ! grep -q "MARKER" "$1"' _ "$TMP/s8f.log"
check "该路径未上传" no_sum "uploads.github.com"
seed_gh_asset same
FAKE_GH_ASSET_ECHO=size rb "$TMP/s6" "$TMP/s8g.log" --publish-only; RC=$?
check "远端资产 size 与本地不同 → 退出码 1，且不回显服务端 size" \
  bash -c '[[ "$1" -eq 1 ]] && grep -q "内容不一致" "$2" && ! grep -q "MARKER" "$2"' _ "$RC" "$TMP/s8g.log"
check "该路径未上传" no_sum "uploads.github.com"
seed_gh_asset same
FAKE_GH_ASSET_ECHO=surrogate rb "$TMP/s6" "$TMP/s8i.log" --publish-only; RC=$?
check "资产字段是孤立代理项（写不成 UTF-8）→ 退出码 1，只有固定的解析失败说明，没有 Traceback" \
  bash -c '[[ "$1" -eq 1 ]] && grep -q "FAIL GitHub release JSON: 资产字段不是合法的 UTF-8 文本" "$2" && ! grep -q -e Traceback -e UnicodeEncodeError "$2"' _ "$RC" "$TMP/s8i.log"
check "该路径未上传" no_sum "uploads.github.com"
make_sb s8h; fake_reset; fake_clear_env   # 新建 release + 上传后的资产表复查
FAKE_GH_ASSET_ECHO=after rb "$TMP/s8h" "$TMP/s8h.log" --publish-only; RC=$?
check "上传后资产 state 异常 → 退出码 1，且不回显服务端 state" \
  bash -c '[[ "$1" -eq 1 ]] && grep -q "上传后资产状态或 size 与本地不一致" "$2" && ! grep -q "MARKER" "$2"' _ "$RC" "$TMP/s8h.log"
check "该路径已经上传过一次（失败发生在上传之后的复查）" bash -c 'grep -q "POST uploads.github.com" "$1"' _ <(summ)
# 资产 URL 的路径来自服务端：同源校验失败时不回显 URL（路径可能被回显成任意内容），只报失败项与本地资产名
fake_reset; fake_clear_env; seed_gh_asset same   # 沿用场景 6 的沙箱（归档与远端同名资产内容相同）
FAKE_GH_URL_PATH_MARK=1 rb "$TMP/s6" "$TMP/s8i.log" --publish-only; RC=$?
check "资产 URL 路径与期望不符 → 退出码 1，且不回显服务端 URL 路径" \
  bash -c '[[ "$1" -eq 1 ]] && grep -q "未通过同源校验" "$2" && ! grep -q "MARKER" "$2"' _ "$RC" "$TMP/s8i.log"
check "该路径未上传" no_sum "uploads.github.com"
# 资产表查询本身连接失败（curl 退出码 6、没有 HTTP 码）：诊断必须留下 curl 退出码
make_sb s8j; fake_reset; fake_clear_env
FAKE_GH_CURL_RC=assets rb "$TMP/s8j" "$TMP/s8j.log" --publish-only; RC=$?
check "资产表查询 curl 失败 → 退出码 1" test "$RC" -eq 1
check "诊断同时给出 curl 退出码 6 与 HTTP n/a" grep -q '资产表查询失败.*rc=6.*HTTP=n/a' "$TMP/s8j.log"

echo "== 场景 9: GitHub 失败 → 退出码 1，已完成部分不回滚，提示重跑 =="
make_sb s10; fake_reset; fake_clear_env
FAKE_GH_FAIL=upload rb "$TMP/s10" "$TMP/s10.log" --publish-only; RC=$?
check "退出码 1" test "$RC" -eq 1
check "输出『GitHub 发布步骤失败』" grep -q "GitHub 发布步骤失败" "$TMP/s10.log"
check "输出给出重跑命令 scripts/release_build.sh 0.1.2 --publish-only" grep -q -- "scripts/release_build.sh 0.1.2 --publish-only" "$TMP/s10.log"
summ > "$TMP/s10.sum"
check "未回滚：没有任何 DELETE 请求" bash -c '! grep -q "^DELETE" "$1"' _ "$TMP/s10.sum"
check "已完成部分保留：tag 与分支已推送，远端 bare 不被回退" \
  test -n "$(gh_tags "$TMP/s10-github.git")" -a -n "$(gh_heads "$TMP/s10-github.git")"
check "GitHub 上传失败详情已输出" grep -q "GitHub 资产上传失败" "$TMP/s10.log"
make_sb s10b; fake_reset; fake_clear_env
FAKE_GH_FAIL=create rb "$TMP/s10b" "$TMP/s10b.log" --publish-only; RC=$?
check "release 创建失败 → 1，且报告 release 创建失败" test "$RC" -eq 1 -a "$(grep -c "GitHub release 创建失败" "$TMP/s10b.log")" -ge 1
make_sb s10c; fake_reset; fake_clear_env
FAKE_GH_TAG_STATUS=500 rb "$TMP/s10c" "$TMP/s10c.log" --publish-only; RC=$?
check "release 查询 500（非 200/404）→ fail-closed（退出码 1，而不是当作 404 新建）" test "$RC" -eq 1
check "该路径没有创建 GitHub release" no_sum "^POST api.github.com"

echo "== 场景 9b: GitHub 错误响应体不进日志（服务端返回的内容可能回显请求细节） =="
ERR_MARK='SYNTH-SECRET-7b1f0c-reflected-request-details'   # 合成标记：只放进假服务端的错误响应体
a4_case() { # a4_case <名> <应出现的失败文案> <使哪一步失败的 FAKE_ 赋值...>
  local name=$1 want=$2; shift 2
  make_sb "s9b-$name"; fake_reset; fake_clear_env
  ( export "$@" FAKE_GH_ERR_BODY="$ERR_MARK"; rb "$TMP/s9b-$name" "$TMP/s9b-$name.log" --publish-only ); RC=$?
  check "$name：退出码 1 且仍报告失败阶段" test "$RC" -eq 1 -a "$(grep -c -- "$want" "$TMP/s9b-$name.log")" -ge 1
  check "$name：输出注明响应体不打印" grep -q "不打印" "$TMP/s9b-$name.log"
  check "$name：错误响应体里的合成敏感标记没有写进输出" bash -c '! grep -q -- "$2" "$1"' _ "$TMP/s9b-$name.log" "$ERR_MARK"
}
a4_case query "GitHub release 查询失败: HTTP 500" FAKE_GH_TAG_STATUS=500
a4_case create "GitHub release 创建失败" FAKE_GH_FAIL=create
a4_case upload "GitHub 资产上传失败" FAKE_GH_FAIL=upload

echo "== 场景 10: 重定向策略 =="
redir_case() { # redir_case <desc> <期望rc> <FAKE_ 环境赋值...>
  local desc=$1 want=$2; shift 2
  make_sb s11; fake_reset; fake_clear_env
  ( export "$@"; rb "$TMP/s11" "$TMP/s11.log" --publish-only ); RC=$?
  check "$desc → 退出码 $want" test "$RC" -eq "$want"
}
redir_case "重定向到 evil 主机" 1 FAKE_GH_REDIR_HOST=evil.example.org
check "从未请求 evil 主机" no_evil_requests
check "报告重定向目标未通过白名单" grep -q "未通过 https+主机白名单校验" "$TMP/s11.log"
redir_case "Location 为 http:// 降级" 1 FAKE_GH_REDIR_LOCATION=http://release-assets.githubusercontent.com/github-production-release-asset/1/x
check "未发起 http 请求" bash -c '! grep -q "\"url\": \"http://" "$FAKE_LOG"'
redir_case "Location '@' 旁路" 1 'FAKE_GH_REDIR_LOCATION=https://release-assets.githubusercontent.com@evil.example.org/github-production-release-asset/1/x'
check "从未请求 evil 主机（@ 旁路）" no_evil_requests
redir_case "Location 相对路径" 1 FAKE_GH_REDIR_LOCATION=/github-production-release-asset/1/x
redir_case "Location 子域伪装 release-assets.githubusercontent.com.evil.example.org" 1 FAKE_GH_REDIR_HOST=release-assets.githubusercontent.com.evil.example.org
check "从未请求子域伪装主机" no_evil_requests
redir_case "Location 带端口" 1 FAKE_GH_REDIR_HOST=release-assets.githubusercontent.com:8443
redir_case "二次重定向（白名单主机再 302）" 1 FAKE_GH_DOUBLE=1
check "报告第二跳仍重定向" grep -q "第二跳仍重定向" "$TMP/s11.log"
check "二次重定向只发起 2 次下载请求（不跟随第三跳）" test "$(summ | grep -c -E '^GET (github.com|release-assets)')" -eq 2
redir_case "下载内容被篡改（sha 不一致）" 1 FAKE_GH_TAMPER=1
check "报告下载重算不一致" grep -q "下载重算 sha256 不一致" "$TMP/s11.log"
redir_case "browser_download_url 指向 evil 主机（同源校验）" 1 FAKE_GH_BAD_URL=1
check "同源校验拦截" grep -q "同源校验" "$TMP/s11.log"
check "从未请求 evil.example.org" no_evil_requests
redir_case "旧域名 objects.githubusercontent.com 也放行" 0 FAKE_GH_REDIR_HOST=objects.githubusercontent.com
check "第二跳确实发往 objects.githubusercontent.com" has_sum "^GET objects.githubusercontent.com "
redir_case "release-assets.githubusercontent.com 放行（默认）" 0 FAKE_GH_REDIR_HOST=release-assets.githubusercontent.com

echo "== 场景 11: 前置检查（先于任何对外动作） =="
make_sb s12; fake_reset; fake_clear_env
git -C "$TMP/s12" remote remove github
rb "$TMP/s12" "$TMP/s12a.log" --publish-only; RC=$?
check "缺 GitHub 远端 → 退出码 1" test "$RC" -eq 1
check "提示 git remote add github https://github.com/mfreceiver/alpha-gps.git" \
  grep -q "git remote add github https://github.com/mfreceiver/alpha-gps.git" "$TMP/s12a.log"
check "尚未发起任何请求" test ! -s "$FAKE_LOG"
check "脚本没有自动创建远端" test -z "$(git -C "$TMP/s12" remote | grep -x github)"
rb "$TMP/s12" "$TMP/s12b.log"; RC=$?
check "构建+tag 模式缺 GitHub 远端 → 同样退出码 1，无请求（版本唯一性要查远端 tag）" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
check "构建+tag 模式同样给出 git remote add 提示" grep -q "git remote add github https://github.com/mfreceiver/alpha-gps.git" "$TMP/s12b.log"
make_sb s12c; fake_reset
git -C "$TMP/s12c" remote set-url github https://github.com/Saschl/alpha-gps.git
rb "$TMP/s12c" "$TMP/s12c.log" --publish-only; RC=$?
check "GitHub 远端 url 指向别的仓库 → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
make_sb s12d; fake_reset
git -C "$TMP/s12d" remote set-url github "$TMP/s12d-github.git"
rb "$TMP/s12d" "$TMP/s12d.log" --publish-only; RC=$?
check "GitHub 远端 url 是本地路径 → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
make_sb s12e; fake_reset
printf 'https://puser:ppw@other.example.org\n' > "$TMP/s12e/home/.git-credentials"   # 凭据库里没有 github.com 条目
rb "$TMP/s12e" "$TMP/s12e.log" --publish-only; RC=$?
check "缺 github.com 凭据 → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
check "报告 GitHub 凭据缺失" grep -q "GitHub 凭据" "$TMP/s12e.log"
make_sb s12f; fake_reset
ALPHAGPS_GITHUB_REMOTE=nosuch rb "$TMP/s12f" "$TMP/s12f.log" --publish-only; RC=$?
check "ALPHAGPS_GITHUB_REMOTE 指向不存在的远端 → 退出码 1，无请求，提示用该名字添加" \
  test "$RC" -eq 1 -a ! -s "$FAKE_LOG" -a "$(grep -c "git remote add nosuch https://github.com/mfreceiver/alpha-gps.git" "$TMP/s12f.log")" -ge 1
make_sb s12g; fake_reset; git -C "$TMP/s12g" remote rename github gh >/dev/null 2>&1
ALPHAGPS_GITHUB_REMOTE=gh rb "$TMP/s12g" "$TMP/s12g.log" --publish-only; RC=$?
check "ALPHAGPS_GITHUB_REMOTE=gh 自定义远端名生效 → 退出码 0" test "$RC" -eq 0
check "自定义远端收到 tag" test "$(gh_tags "$TMP/s12g-github.git")" == "refs/tags/$TAGV"

echo "== 场景 12: GitHub 远端 tag 已存在 =="
make_sb s13; fake_reset; fake_clear_env
( cd "$TMP/s13" && git -c user.email=t@t -c user.name=t commit -q --allow-empty -m other \
    && git push -q "$TMP/s13-github.git" HEAD:refs/tags/$TAGV 2>/dev/null; git reset -q --hard HEAD~1 )
check "预置：GitHub 远端 tag 指向另一个 commit" test "$(git -C "$TMP/s13-github.git" rev-parse "$TAGV^{commit}")" != "$(git -C "$TMP/s13" rev-parse "$TAGV^{commit}")"
rb "$TMP/s13" "$TMP/s13.log" --publish-only; RC=$?
check "tag 指向不同 commit → 退出码 1（禁止移动已发布 tag）" test "$RC" -eq 1
check "报告 tag 指向不一致" grep -q "禁止移动已发布 tag" "$TMP/s13.log"
check "未发起 release 请求" test ! -s "$FAKE_LOG"
make_sb s13b; fake_reset
git -C "$TMP/s13b" push -q "$TMP/s13b-github.git" "$TAGV" 2>/dev/null
rb "$TMP/s13b" "$TMP/s13b.log" --publish-only; RC=$?
check "tag 已存在且同 commit → 跳过 push，退出码 0" test "$RC" -eq 0
check "日志含『跳过 tag push』" grep -q "跳过 tag push" "$TMP/s13b.log"

echo "== 场景 13: 分支推送（默认推当前分支；--tag-only 只推 tag）=="
make_sb s14; fake_reset; fake_clear_env
rb "$TMP/s14" "$TMP/s14.log" --publish-only --tag-only; RC=$?
check "--tag-only：退出码 0" test "$RC" -eq 0
check "--tag-only：GitHub 远端只有 tag、无分支" test "$(gh_tags "$TMP/s14-github.git")" == "refs/tags/$TAGV" -a -z "$(gh_heads "$TMP/s14-github.git")"
check "--tag-only：输出不提当前分支" bash -c '! grep -q "与当前分支" "$1"' _ "$TMP/s14.log"
make_sb s14b; fake_reset
rb "$TMP/s14b" "$TMP/s14b.log" --publish-only; RC=$?
check "默认：退出码 0" test "$RC" -eq 0
BR=$(git -C "$TMP/s14b" rev-parse --abbrev-ref HEAD)
check "默认：GitHub 远端有当前分支 $BR" test "$(gh_heads "$TMP/s14b-github.git")" == "refs/heads/$BR"
check "默认：输出提示分支一并公开" grep -q "与当前分支" "$TMP/s14b.log"
make_sb s14c; fake_reset
git -C "$TMP/s14c" checkout -q --detach
rb "$TMP/s14c" "$TMP/s14c.log" --publish-only; RC=$?
check "游离 HEAD 且默认推分支 → 退出码 1，无推送、无请求" test "$RC" -eq 1 -a -z "$(gh_tags "$TMP/s14c-github.git")" -a ! -s "$FAKE_LOG"
check "游离 HEAD 提示用 --tag-only" grep -q -- "--tag-only" "$TMP/s14c.log"

echo "== 场景 14: 选项互斥/适用性 =="
make_sb s15; fake_reset; fake_clear_env
for combo in "--publish-only --publish" "--publish --publish-only" "--publish --allow-dirty" "--publish-only --allow-dirty" \
             "--tag-only" "--tag-only --allow-dirty" "--publish-only --publish --tag-only"; do
  # shellcheck disable=SC2086
  rb "$TMP/s15" "$TMP/s15.log" $combo; RC=$?
  check "组合 '$combo' → 退出码 1 且无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
done
( cd "$TMP/s15" && bash scripts/release_build.sh --help ) > "$TMP/help.log" 2>&1; RC=$?
check "--help 退出 0" test "$RC" -eq 0
check "--help 列出全部选项、配置键与退出码说明" \
  bash -c 'for k in --publish --publish-only --allow-dirty --tag-only "退出码: 0 成功 | 1 失败" ALPHAGPS_GITHUB_REMOTE ALPHAGPS_SIGNING_KEYSTORE ALPHAGPS_SIGNING_ALIAS; do grep -q -- "$k" "$1" || exit 1; done' _ "$TMP/help.log"
check "--help 含『历史对公开可见』" grep -q "历史对公开可见" "$TMP/help.log"
check "--help 不再出现已退役的选项与配置键" bash -c '! grep -q -E -- "publish-github-only|no-github|github-tag-only|github-push-branch|ALPHAGPS_PRIMARY|主仓库" "$1"' _ "$TMP/help.log"

echo "== 场景 15: --publish-only 前置（本地 tag/归档） =="
make_sb s16; fake_reset; fake_clear_env
git -C "$TMP/s16" tag -d "$TAGV" >/dev/null
rb "$TMP/s16" "$TMP/s16a.log" --publish-only; RC=$?
check "本地 tag 缺失 → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
check "报告本地 tag 不存在" grep -q "本地 tag $TAGV 不存在" "$TMP/s16a.log"
make_sb s16b; fake_reset
printf 'tampered' >> "$TMP/s16b/release/$APKN"
( cd "$TMP/s16b" && git -c user.email=t@t -c user.name=t commit -qam tamper && git tag -d "$TAGV" >/dev/null && git tag "$TAGV" )
rb "$TMP/s16b" "$TMP/s16b.log" --publish-only; RC=$?
check "归档与 SHA256SUMS 不符 → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
check "报告 SHA256SUMS 校验失败" grep -q "SHA256SUMS 校验失败" "$TMP/s16b.log"
make_sb s16c; fake_reset
printf 'changed\n' > "$TMP/s16c/app/config"
( cd "$TMP/s16c" && git add -- app/config && git -c user.email=t@t -c user.name=t commit -qm later )
rb "$TMP/s16c" "$TMP/s16c.log" --publish-only; RC=$?
check "tag 不在 HEAD → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
check "tag 之后改了 scripts/ 之外的文件 → 报告具体路径" bash -c 'grep -q "scripts/ 之外的文件（app/config）" "$1"' _ "$TMP/s16c.log"
make_sb s16c2; fake_reset
TAG_COMMIT=$(git -C "$TMP/s16c2" rev-parse "$TAGV^{commit}")
printf '# tooling note\n' > "$TMP/s16c2/scripts/fixture_test.sh"
( cd "$TMP/s16c2" && git add -- scripts/fixture_test.sh && git -c user.email=t@t -c user.name=t commit -qm tooling \
  && git -c user.email=t@t -c user.name=t commit -q --allow-empty -m empty )
HEAD_COMMIT=$(git -C "$TMP/s16c2" rev-parse HEAD)
[[ "$TAG_COMMIT" != "$HEAD_COMMIT" ]]
rb "$TMP/s16c2" "$TMP/s16c2.log" --publish-only; RC=$?
check "tag 之后只有 scripts/ 提交 → 照常发布" test "$RC" -eq 0
check "推送的是 tag 所指提交，不是 HEAD" test "$(git -C "$TMP/s16c2-github.git" rev-parse --verify "refs/tags/$TAGV")" == "$TAG_COMMIT"
check "HEAD 领先 tag 时分支（含 scripts/ 提交）一并推送" test -n "$(git -C "$TMP/s16c2-github.git" for-each-ref refs/heads)"
check "日志说明 HEAD 领先 tag 仍按 tag 发布" grep -q "HEAD 领先 tag 仍按 tag 发布" "$TMP/s16c2.log"
make_sb s16d; fake_reset
echo dirty >> "$TMP/s16d/gradle.properties"
rb "$TMP/s16d" "$TMP/s16d.log" --publish-only; RC=$?
check "脏树 → 退出码 1，无请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"

sb_commit() { ( cd "$1" && shift && git -c user.email=t@t -c user.name=t "$@" ); }   # 沙箱仓库内提交（固定身份）
fail_closed() { # fail_closed <rc>：退出码 1、零 git 传输、零 API 请求
  [[ "$1" -eq 1 ]] && ! grep -q -E 'ls-remote|push|BLOCKED' "$FAKE_DIR/gitwire.log" && test ! -s "$FAKE_LOG"
}
no_push_no_api() { # 允许只读的 ls-remote 发生过，但不推送、不拒绝、零 API 请求
  ! grep -q -E 'push|BLOCKED' "$FAKE_DIR/gitwire.log" && test ! -s "$FAKE_LOG"
}
pinned_env() { # pinned_env <FAKE_GIT_ENV_LOG 文件> <必须出现的子命令,逗号分隔>：日志里每一次 git 调用都带
  # GIT_NO_REPLACE_OBJECTS=1 GIT_NO_LAZY_FETCH=1 GIT_GRAFT_FILE=/dev/null（门禁、扫描、推送看到同一份历史）
  python3 - "$1" "$2" <<'PY'
import sys
rows = [line.rstrip("\n").split("\t") for line in open(sys.argv[1])]
assert rows, "no git calls logged"
bad = [r for r in rows if r[1:] != ["1", "1", "/dev/null"]]
assert not bad, f"history view not pinned: {bad}"
subs = {r[0] for r in rows}
missing = {s for s in sys.argv[2].split(",") if s} - subs
assert not missing, f"missing subcmds: {sorted(missing)} in {sorted(subs)}"
PY
}

echo "== 场景 15b: HEAD 领先 tag 的门禁逐提交核对（挪动 / 加了又删 / 合并 / git 失败） =="
make_sb s16e; fake_reset; fake_clear_env
# scripts/ 外的文件挪进 scripts/：重命名折叠后两端树只剩 scripts/ 下的新路径，被删掉的旧路径也必须拦下
( cd "$TMP/s16e" && git mv app/build.gradle.kts scripts/sandbox-build.gradle.kts && git -c user.email=t@t -c user.name=t commit -qm move )
rb "$TMP/s16e" "$TMP/s16e.log" --publish-only; RC=$?
check "scripts/ 外的文件挪进 scripts/ → 退出码 1，零请求零传输" fail_closed "$RC"
check "报告被挪走的旧路径（app/build.gradle.kts）" bash -c 'grep -q "scripts/ 之外的文件（app/build.gradle.kts）" "$1"' _ "$TMP/s16e.log"
make_sb s16f; fake_reset; fake_clear_env
# 加了又删：tag 与 HEAD 两端的树没有差异，但中间那笔提交同样会被推出去
printf 'note\n' > "$TMP/s16f/root-note.txt"
sb_commit "$TMP/s16f" add -- root-note.txt && sb_commit "$TMP/s16f" commit -qm add-note \
  && sb_commit "$TMP/s16f" rm -q -- root-note.txt && sb_commit "$TMP/s16f" commit -qm drop-note
FAKE_GIT_ENV_LOG="$TMP/s16f.env" rb "$TMP/s16f" "$TMP/s16f.log" --publish-only; RC=$?
check "根目录文件加了又删（两端树无差异）→ 退出码 1，零请求零传输" fail_closed "$RC"
check "门禁的 rev-list / diff-tree 与推送看到同一份历史（全部 git 调用都带三个固定对象变量）" \
  pinned_env "$TMP/s16f.env" rev-list,diff-tree
check "报告中途提交触碰的根目录文件（root-note.txt）" bash -c 'grep -q "scripts/ 之外的文件（root-note.txt）" "$1"' _ "$TMP/s16f.log"
merge_sides() { # merge_sides <沙箱> <evil|空>：从 tag 拉两条只改 scripts/ 的分支并做 --no-ff 合并；evil 时合并提交夹带 scripts/ 外的改动
  local SB=$1 evil=$2
  ( cd "$SB" && git checkout -q -b side "$TAGV" && printf '# side\n' > scripts/side_tool.sh && git add -- scripts/side_tool.sh \
      && git -c user.email=t@t -c user.name=t commit -qm side \
    && git checkout -q main && printf '# main\n' > scripts/main_tool.sh && git add -- scripts/main_tool.sh \
      && git -c user.email=t@t -c user.name=t commit -qm main \
    && git -c user.email=t@t -c user.name=t merge -q --no-ff --no-commit side \
    && { [[ -z "$evil" ]] || { printf 'smuggled\n' > app/smuggled.txt && git add -- app/smuggled.txt; }; } \
    && git -c user.email=t@t -c user.name=t commit -qm merge-side )
}
make_sb s16g; fake_reset; fake_clear_env
merge_sides "$TMP/s16g" evil   # 合并提交自己夹带 scripts/ 外的改动（git 默认不显示合并提交的差异）
rb "$TMP/s16g" "$TMP/s16g.log" --publish-only; RC=$?
check "合并提交夹带 scripts/ 外的改动 → 退出码 1，零请求零传输" fail_closed "$RC"
check "报告合并提交夹带的路径（app/smuggled.txt）" bash -c 'grep -q "scripts/ 之外的文件（app/smuggled.txt）" "$1"' _ "$TMP/s16g.log"
make_sb s16h; fake_reset; fake_clear_env
merge_sides "$TMP/s16h" ""     # 只在 scripts/ 上的正常合并：相对两个父提交都只动 scripts/
rb "$TMP/s16h" "$TMP/s16h.log" --publish-only; RC=$?
check "scripts/ 上的正常合并 → 照常发布（退出码 0）" test "$RC" -eq 0
check "合并后的分支已推送" test -n "$(gh_heads "$TMP/s16h-github.git")"
make_sb s16i; fake_reset; fake_clear_env
printf '# tooling note\n' > "$TMP/s16i/scripts/fixture_tool.sh"
sb_commit "$TMP/s16i" add -- scripts/fixture_tool.sh && sb_commit "$TMP/s16i" commit -qm tooling
FAKE_GIT_FAIL_SUB=diff-tree rb "$TMP/s16i" "$TMP/s16i.log" --publish-only; RC=$?
check "读不到领先提交的改动清单（git diff-tree 失败）→ 退出码 1，零请求零传输" fail_closed "$RC"
check "报告改动清单读取失败（fail-closed）" grep -q "改动清单失败" "$TMP/s16i.log"

# 历史视图：仓库自带 grafts / 替换引用时，门禁与推送必须看到同一份（对象库里的真实）历史，中途提交不能被藏掉
add_drop() { # add_drop <沙箱>：tag 之后根目录文件加了又删
  local SB=$1
  printf 'note\n' > "$SB/root-note.txt"
  sb_commit "$SB" add -- root-note.txt && sb_commit "$SB" commit -qm add-note \
    && sb_commit "$SB" rm -q -- root-note.txt && sb_commit "$SB" commit -qm drop-note
}
view_paths() { # view_paths <env -u 的变量> <沙箱>：去掉该固定变量后的历史视图里，tag 之后各提交的改动清单
  # 按旧门禁的读法（逐提交 diff-tree，不加 --root）；输出为空表示这种视图把「加了又删」的提交藏干净了
  local c
  env -u "$1" git -C "$2" rev-list "$TAGV..HEAD" 2>/dev/null | while IFS= read -r c; do
    env -u "$1" git -C "$2" diff-tree --no-commit-id --name-only --no-renames -r -m "$c" 2>/dev/null
  done
}
pinned_paths() { # pinned_paths <沙箱>：固定视图（测试进程导出的三个变量）下 tag 之后各提交的改动清单
  local c
  git -C "$1" rev-list "$TAGV..HEAD" 2>/dev/null | while IFS= read -r c; do
    git -C "$1" diff-tree --no-commit-id --name-only --no-renames -r -m "$c" 2>/dev/null
  done
}
see_note() { # see_note <改动清单>：清单里有 root-note.txt
  [[ -n "$1" ]] && grep -q "root-note.txt" <<<"$1"
}
make_sb s16n; fake_reset; fake_clear_env
add_drop "$TMP/s16n"
mkdir -p "$TMP/s16n/.git/info"
printf '%s %s\n' "$(git -C "$TMP/s16n" rev-parse HEAD)" "$(git -C "$TMP/s16n" rev-parse "$TAGV")" > "$TMP/s16n/.git/info/grafts"
VH=$(view_paths GIT_GRAFT_FILE "$TMP/s16n")
if [[ -z "$VH" ]]; then
  PP=$(pinned_paths "$TMP/s16n")
  check "控制探针：固定视图下能看到这笔提交的改动（root-note.txt）" see_note "$PP"
  rb "$TMP/s16n" "$TMP/s16n.log" --publish-only; RC=$?
  check "带 info/grafts（把加了又删的提交从历史里接掉）→ 退出码 1，零请求零传输" fail_closed "$RC"
  check "报告被 grafts 藏掉的那笔提交改了根目录文件（root-note.txt）" \
    bash -c 'grep -q "scripts/ 之外的文件（root-note.txt）" "$1"' _ "$TMP/s16n.log"
  check "日志没有 grafts 过时提示" bash -c '! grep -Eq "^[[:space:]]*(提示：|hint:).*(info/grafts|graftFileDeprecated)" "$1"' _ "$TMP/s16n.log"
else
  echo "SKIP - info/grafts 场景: 当前 git（$("$REAL_GIT" --version)）不再按 grafts 改写历史（改动清单 ${#VH} 字节非空），跳过"
fi
make_sb s16p; fake_reset; fake_clear_env
add_drop "$TMP/s16p"
# 替换引用把「加了又删」的第一笔提交换成一笔同树的无害提交（父提交与树都与 tag 相同）：门禁看到的两笔提交都没有差异
SUB=$(git -C "$TMP/s16p" commit-tree "$(git -C "$TMP/s16p" rev-parse "$TAGV^{tree}")" -p "$TAGV" -m substitute)
git -C "$TMP/s16p" replace "$(git -C "$TMP/s16p" rev-parse HEAD~1)" "$SUB"
VR=$(view_paths GIT_NO_REPLACE_OBJECTS "$TMP/s16p")
check "控制探针：启用替换引用后 tag 之后各提交的改动清单为空（旧门禁看不到 root-note.txt）" test -z "$VR"
PP=$(pinned_paths "$TMP/s16p")
check "控制探针：固定视图下能看到这笔提交的改动（root-note.txt）" see_note "$PP"
FAKE_GIT_ENV_LOG="$TMP/s16p.env" rb "$TMP/s16p" "$TMP/s16p.log" --publish-only; RC=$?
check "带替换引用（refs/replace/… 把加了又删的提交换成 tag）→ 退出码 1，零请求零传输" fail_closed "$RC"
check "报告被替换引用藏掉的那笔提交改了根目录文件（root-note.txt）" \
  bash -c 'grep -q "scripts/ 之外的文件（root-note.txt）" "$1"' _ "$TMP/s16p.log"
check "门禁与推送的全部 git 调用都带三个固定对象变量" pinned_env "$TMP/s16p.env" rev-list,diff-tree
# 树内容与 tag 相同的无关根提交被合并进来：它没有父提交，diff-tree 不加 --root 时改动清单为空
make_sb s16q; fake_reset; fake_clear_env
BR=$(git -C "$TMP/s16q" symbolic-ref --short HEAD)
( cd "$TMP/s16q" && git checkout -q --orphan alien "$TAGV" && git -c user.email=t@t -c user.name=t commit -qm alien-root \
    && git checkout -q "$BR" && git -c user.email=t@t -c user.name=t merge -q --no-ff --no-edit --allow-unrelated-histories alien )
rb "$TMP/s16q" "$TMP/s16q.log" --publish-only; RC=$?
check "合并进树内容相同的无关根提交 → 退出码 1，零请求零传输" fail_closed "$RC"
check "报告该根提交整棵树里的 scripts/ 外文件（.gitignore）" grep -q "scripts/ 之外的文件（.gitignore）" "$TMP/s16q.log"

echo "== 场景 15c: 退出码只有 0 / 1 =="
make_sb s16j; fake_reset; fake_clear_env
rm -rf -- "$TMP/s16j/.git"
rb "$TMP/s16j" "$TMP/s16j.log" --allow-dirty; RC=$?
check "不在 git 工作区（--allow-dirty）→ 退出码 1，不泄漏 git 的 128" test "$RC" -eq 1
check "报告不是 git 工作区" grep -q "不是 git 工作区" "$TMP/s16j.log"
make_sb s16k; fake_reset; fake_clear_env
FAKE_GIT_FAIL_SUB=status rb "$TMP/s16k" "$TMP/s16k.log" --publish-only; RC=$?
check "未受保护的 git 命令以 42 失败 → 退出码仍是 1" test "$RC" -eq 1
check "该失败零传输零请求" fail_closed "$RC"
make_sb s16m; fake_reset; fake_clear_env
FAKE_MKTEMP_FAIL=1 rb "$TMP/s16m" "$TMP/s16m.log" --publish-only; RC=$?
check "发布临时目录建不出来（mktemp -d 失败）→ 退出码 1" test "$RC" -eq 1
check "输出『GitHub 发布步骤失败』" grep -q "GitHub 发布步骤失败" "$TMP/s16m.log"
check "临时目录失败时零传输零请求" fail_closed "$RC"
make_sb s16r; fake_reset; fake_clear_env
FAKE_GIT_LSREMOTE_RAW=1 rb "$TMP/s16r" "$TMP/s16r.log" --publish-only; RC=$?   # 远端 tag 查询返回一行非对象 ID
check "ls-remote 返回非对象 ID → 退出码 1" test "$RC" -eq 1
check "不推送、不发 API 请求" no_push_no_api
check "报告远端 tag 值不是对象 ID，且不回显该值" bash -c 'grep -q "不是对象 ID" "$1" && ! grep -q "MARKER" "$1"' _ "$TMP/s16r.log"
make_sb s16s; fake_reset; fake_clear_env
FAKE_AWK_FAIL_TAG=1 rb "$TMP/s16s" "$TMP/s16s.log" --publish-only; RC=$?
check "发布子 shell 里未受保护的命令失败（远端 tag 解析 awk rc=42）→ 退出码 1" test "$RC" -eq 1
check "失败后不推送、不发 API 请求" no_push_no_api
check "输出『GitHub 发布步骤失败』并带子步骤 rc=42" bash -c 'grep -q "GitHub 发布步骤失败（子步骤 rc=42" "$1"' _ "$TMP/s16s.log"

echo "== 场景 16: 脚本变异验证（证明重定向用例能检出弱实现） =="
make_sb mutA; fake_reset; fake_clear_env
sed -i 's/^      rl_gh_url_allowed download "\$loc" >&2 \\$/      true \\/' "$TMP/mutA/scripts/release_build.sh"
check "变异A 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/mutA/scripts/release_build.sh"
retag "$TMP/mutA"
( export FAKE_GH_REDIR_HOST=evil.example.org; rb "$TMP/mutA" "$TMP/mutA.log" --publish-only ); RC=$?
check "变异A（删重定向白名单校验）：evil 重定向被放行（rc=0 且请求了 evil 主机）" bash -c '[[ "$1" -eq 0 ]] && grep -q evil "$2"' _ "$RC" "$FAKE_LOG"
make_sb mutB; fake_reset; fake_clear_env
sed -i "s/--no-location --proto '=https' --proto-redir '=https' \\\\\$/--location --proto '=https' --proto-redir '=https' \\\\/" "$TMP/mutB/scripts/release_build.sh"
check "变异B 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/mutB/scripts/release_build.sh"
retag "$TMP/mutB"
( rb "$TMP/mutB" "$TMP/mutB.log" --publish-only ); RC=$?
summ > "$TMP/mutB.sum"
check "变异B（改为跟随重定向）：不变量『所有请求 follow=0 noloc=1』被检出违规" bash -c 'grep -q -E "follow=1|noloc=0" "$1"' _ "$TMP/mutB.sum"
make_sb mutC; fake_reset; fake_clear_env
sed -i 's/^        30\[12378\]) gh_err .*$/        30[12378]) : ;;/' "$TMP/mutC/scripts/release_build.sh"
check "变异C 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/mutC/scripts/release_build.sh"
retag "$TMP/mutC"
( export FAKE_GH_DOUBLE=1; rb "$TMP/mutC" "$TMP/mutC.log" --publish-only ); RC=$?
check "变异C（放过第二跳 3xx）：二次重定向用例不再报『第二跳仍重定向』（用例能区分）" bash -c '! grep -q "第二跳仍重定向" "$1"' _ "$TMP/mutC.log"
# 加强：第二跳 302 携带与本地**完全相同**的字节——哈希对账无法区分，必须靠状态码判定（退出码，而非错误文本）
make_sb mutC2; fake_reset; fake_clear_env
cp -- "$TMP/mutC/scripts/release_build.sh" "$TMP/mutC2/scripts/release_build.sh"
retag "$TMP/mutC2"
( export FAKE_GH_DOUBLE=1 FAKE_GH_DOUBLE_BODY=1; rb "$TMP/mutC2" "$TMP/mutC2.log" --publish-only ); RC=$?
check "变异C + 第二跳 302 携带相同字节：哈希兜底下被当作成功（rc=0，证明该用例能暴露状态漏洞）" test "$RC" -eq 0
check "变异C + 同字节：对账确实通过（哈希相同）" grep -q "GitHub 资产对账通过" "$TMP/mutC2.log"
make_sb realC2; fake_reset; fake_clear_env
retag "$TMP/realC2"
( export FAKE_GH_DOUBLE=1 FAKE_GH_DOUBLE_BODY=1; rb "$TMP/realC2" "$TMP/realC2.log" --publish-only ); RC=$?
check "真实脚本：第二跳 302 携带与本地完全相同字节仍必须退出 1" test "$RC" -eq 1
check "真实脚本：报告第二跳仍重定向（而非靠哈希不一致）" bash -c 'grep -q "第二跳仍重定向" "$1" && ! grep -q "对账通过" "$1"' _ "$TMP/realC2.log"
fake_clear_env

echo "== 场景 17: GitHub 推送目的地校验（规范化函数 + URL 净化 + 真实 git 配置矩阵 + 库级变异） =="
CANON=https://github.com/mfreceiver/alpha-gps.git
FAKE_TOK=ghp_FAKEleak999
OUT=$(rl_gh_canon_url "${CANON%.git}" 2>/dev/null); check "规范化: 无 .git 后缀 → 规范形式（带 .git）" test "$OUT" == "$CANON"
OUT=$(rl_gh_canon_url "$CANON" 2>/dev/null); check "规范化: 带 .git 后缀 → 原样" test "$OUT" == "$CANON"
for u in "$CANON/" "${CANON%.git}/" "http://github.com/mfreceiver/alpha-gps.git" "https://github.com/MFreceiver/alpha-gps.git" \
         "https://GitHub.com/mfreceiver/alpha-gps.git" "https://github.com:443/mfreceiver/alpha-gps.git" \
         "https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git" "$CANON?x=1" "$CANON#f" " $CANON" "$CANON " \
         "$CANON"$'\n'"$CANON" "$CANON.git" "git@github.com:mfreceiver/alpha-gps.git" \
         "ssh://git@github.com/mfreceiver/alpha-gps.git" "/tmp/x.git" "file:///tmp/x.git" ""; do
  rl_gh_canon_url "$u" >"$TMP/o" 2>/dev/null; rc=$?
  check "规范化拒绝（无输出）: $(printf '%q' "${u//$FAKE_TOK/<tok>}")" test "$rc" -ne 0 -a ! -s "$TMP/o"
done
# URL 净化（错误日志里打印 URL 之前必经）
disp() { printf '%s' "$1" | rl_gh_url_display; }
check "净化: userinfo(token) 被去掉" test "$(disp "https://$FAKE_TOK@github.com/a/b.git")" == "https://github.com/a/b.git"
check "净化: user:token + query + fragment 全去掉" test "$(disp "https://x-access-token:$FAKE_TOK@github.com/a/b.git?k=$FAKE_TOK#f")" == "https://github.com/a/b.git"
check "净化: query 里的 token 被去掉" test "$(disp "$CANON?token=$FAKE_TOK")" == "$CANON"
check "净化: scp 形式 user@host:path 去掉 user" test "$(disp "git@github.com:a/b.git")" == "github.com:a/b.git"
check "净化: 控制字符 → '?'" test "$(disp $'https://github.com/a\x01b')" == "https://github.com/a?b"
OUT783=$(disp "https://github.com/$(printf 'a%.0s' $(seq 1 200))")
check "净化: 超长截断（≤63 字符）" test "${#OUT783}" -le 63
check "净化: 超长截断后非空（防空输出碰巧通过）" test "${#OUT783}" -gt 0
check "净化: 路径里的 '@' 之前内容也丢弃（保守）" bash -c '! grep -q "$2" <<<"$1"' _ "$(disp "https://github.com/x/$FAKE_TOK@y")" "$FAKE_TOK"

VR_DIR=$TMP/vr; VR_LIB=$LIB
vr() { # vr <setup 片段(在新建的沙箱仓库里 eval)> [ENV=val ...] → VR_RC / VR_OUT / $TMP/vr.err / $TMP/vr.out
      # （git 配置隔离：无全局/系统配置）VR_OUT = stdout 里不是提示行（不以 ">>> " 开头）的部分
  local setup=$1; shift
  rm -rf -- "$VR_DIR"; sb_git_init "$VR_DIR"
  ( cd "$VR_DIR" && git remote add github "$CANON" && eval "$setup" ) >/dev/null 2>&1
  ( cd "$VR_DIR" && env GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 "$@" \
      bash -c 'source "$1"; rl_gh_verify_remote github && echo "PIN=$RL_GH_PINNED_URL"' _ "$VR_LIB" 2>"$TMP/vr.err" ) >"$TMP/vr.out"; VR_RC=$?
  VR_OUT=$(grep -v '^>>> ' "$TMP/vr.out")
}
vr_ok() { vr "$2" "${@:3}"; check "目的地放行: $1" test "$VR_RC" -eq 0 -a "$VR_OUT" == "PIN=$CANON"; }
vr_bad() { # vr_bad <desc> <setup> <stderr 需含的正则> [ENV...]
  vr "$2" "${@:4}"
  check "目的地拒绝: $1" test "$VR_RC" -ne 0 -a -z "$VR_OUT"
  check "目的地拒绝: $1 → 错误含 /$3/" grep -q -E -- "$3" "$TMP/vr.err"
  check "目的地拒绝: $1 → 错误不含令牌" bash -c '! grep -q "$2" "$1"' _ "$TMP/vr.err" "$FAKE_TOK"
  # stderr 上的白名单 URL 只留主机（完整地址只在 stdout 的提示行里）
  check "目的地拒绝: $1 → stderr 里的白名单 URL 只留主机（路径换成 … 或 […]）" bash -c '! grep -o -E "https://[a-z.]*github\.com/(\[…\]|…|[^ …）)\[]*)" "$1" | grep -v -x -E "https://[a-z.]*github\.com/(\[…\]|…)"' _ "$TMP/vr.err"
  check "目的地拒绝: $1 → stderr 不含期望的公开地址" bash -c '! grep -q -F -- "$1" "$2"' _ "$CANON" "$TMP/vr.err"
  check "目的地拒绝: $1 → stdout 提示行给出期望的公开地址" bash -c 'grep -q -E -- "^>>> 期望的 GitHub 远端 .github.：.*必须精确为 $1" "$2"' _ "$CANON" "$TMP/vr.out"
}
vr_ok "基线：url/pushurl 均为公开 URL（无 pushurl）" ':'
vr_ok "url 无 .git 后缀（规范等价）" 'git config remote.github.url "${CANON%.git}"'
vr_ok "显式 pushurl 等于公开 URL" 'git config remote.github.pushurl "$CANON"'
vr_ok "显式 pushurl 无 .git 后缀" 'git config remote.github.pushurl "${CANON%.git}"'
vr_ok "remote.github.push/mirror 配置不影响目的地（传输钉死字面量后不参与）" 'git config remote.github.push "+refs/*:refs/*"; git config remote.github.mirror true'
vr_bad "split：fetch=公开，pushurl=别的主机" 'git config remote.github.pushurl https://example.invalid/x.git' 'push\(github\).*必须精确为'
vr_bad "split：pushurl=本地 bare 路径" 'git config remote.github.pushurl "$TMP/evil.git"' 'push\(github\).*必须精确为'
vr_bad "split：pushurl http 降级" 'git config remote.github.pushurl http://github.com/mfreceiver/alpha-gps.git' 'push\(github\).*必须精确为'
vr_bad "split：pushurl ssh" 'git config remote.github.pushurl git@github.com:mfreceiver/alpha-gps.git' 'push\(github\).*必须精确为'
vr_bad "scp 形态的地址：stderr 只列主机" 'git config remote.github.pushurl "git@remote.fixture.invalid:PATH-MARKER-7b2/repo.git"' 'push\(github\).*实际只列主机: remote\.fixture\.invalid'
check "目的地拒绝: scp 形态 → stderr 不含路径与账号" bash -c '! grep -q -e PATH-MARKER-7b2 -e "git@" "$1"' _ "$TMP/vr.err"
vr_bad "相对路径的地址：原值不进 stderr" 'git config remote.github.pushurl "RELMARK-7b2/repo.git"' 'push\(github\).*必须精确为'
check "目的地拒绝: 相对路径 → stderr 不含原值，只写固定占位" bash -c 'grep -q "非网络地址" "$1" && ! grep -q RELMARK-7b2 "$1"' _ "$TMP/vr.err"
# 按 Git 的地址语法取主机（第八轮复核 A3）：第一个冒号之前没有斜杠、没有 scheme 的都是本地路径——首段带点也不例外；
# 主机只认主机名形态与方括号里的 IPv6 字面量，认不出的授权部分不回显
vr_bad "首段带点的相对路径：不是网络地址" 'git config remote.github.pushurl "RELMARK-7b2.invalid/repo.git"' 'push\(github\).*必须精确为'
check "目的地拒绝: 首段带点的相对路径 → 只写固定占位，不当作主机" bash -c 'grep -q "非网络地址" "$1" && ! grep -q RELMARK-7b2 "$1"' _ "$TMP/vr.err"
vr_bad "授权部分认不出主机的 URL" 'git config remote.github.pushurl "https://[AUTH-MARKER-7b2 x]/PATH-MARKER-7b2/repo.git"' 'push\(github\).*必须精确为'
check "目的地拒绝: 认不出主机的 URL → 只写固定占位，不回显任何片段" bash -c 'grep -q "非网络地址" "$1" && ! grep -q -e AUTH-MARKER-7b2 -e "PATH-MARKER-7b2" "$1"' _ "$TMP/vr.err"
hd() { printf '%s' "$1" | rl_gh_url_host_display; }   # hd <地址> → stdout 只留能确认的主机
check "主机展示: scp 形态只列主机" test "$(hd 'git@remote.fixture.invalid:PATH-MARKER-7b2/repo.git')" = "remote.fixture.invalid"
check "主机展示: 不带 user 的 scp 形态" test "$(hd 'github.com:owner/repo.git')" = "github.com"
check "主机展示: 首段带点的相对路径不是网络地址" test "$(hd 'RELMARK-7b2.invalid/repo.git')" = "非网络地址"
check "主机展示: 盘符路径不是网络地址" test "$(hd 'C:\Users\x')" = "非网络地址"
check "主机展示: 绝对路径不是网络地址" test "$(hd '/srv/x.git')" = "非网络地址"
check "主机展示: file:// 是本地路径" test "$(hd 'file:///srv/x.git')" = "非网络地址"
check "主机展示: 方括号里不是 IPv6 的授权部分" test "$(hd 'https://[AUTH-MARKER-7b2 x]/p')" = "非网络地址"
check "主机展示: IPv6 字面量（带端口）" test "$(hd 'https://[2001:db8::1]:8443/p')" = "https://[2001:db8::1]"
check "主机展示: scp 形态的 IPv6" test "$(hd 'git@[2001:db8::1]:p')" = "[2001:db8::1]"
check "主机展示: 带端口与 userinfo 的授权部分" test "$(hd 'ssh://user:pw@host.example:22/p')" = "ssh://host.example"
check "主机展示: 端口不是数字" test "$(hd 'https://github.com:abc/x')" = "非网络地址"
check "主机展示: 主机里有空格" test "$(hd 'https://auth marker.github.com/x')" = "非网络地址"
vr_bad "split：fetch=别处，pushurl=公开" 'git config remote.github.url https://example.invalid/x.git; git config remote.github.pushurl "$CANON"' 'fetch\(github\).*必须精确为'
vr_bad "多 fetch URL（第二个是别处）" 'git config --add remote.github.url https://example.invalid/x.git' '2 个'
vr_bad "多 fetch URL（两个都是公开 URL，仍拒绝：必须恰好一个）" 'git config --add remote.github.url "$CANON"' '2 个'
vr_bad "多 pushurl（两个都是公开 URL）" 'git config --add remote.github.pushurl "$CANON"; git config --add remote.github.pushurl "$CANON"' 'push\(github\).*2 个'
vr_bad "多 pushurl（第一个别处、第二个公开）" 'git config --add remote.github.pushurl https://example.invalid/x.git; git config --add remote.github.pushurl "$CANON"' 'push\(github\).*2 个'
vr_bad "insteadOf 把公开 URL 改写到本地 bare（旧测试沙箱的做法）" 'git config "url.$TMP/evil.git.insteadOf" "$CANON"' 'fetch\(github\)'
vr_bad "insteadOf 前缀整站改写" 'git config url.https://example.invalid/.insteadOf https://github.com/' 'fetch\(github\)'
vr_bad "pushInsteadOf 只改写 push 侧（fetch 侧仍是公开 URL）" 'git config "url.$TMP/evil.git.pushInsteadOf" "$CANON"' 'push\(github\)'
vr_bad "别名 url + insteadOf→公开，另有 pushInsteadOf 会改写公开 URL 字面量" \
  'git config remote.github.url gh:x; git config "url.$CANON.insteadOf" gh:x; git config url.https://example.invalid/.pushInsteadOf https://github.com/' '改写公开 URL'
check "改写规则的说明写的是规则值的主机（带 scheme 的规则值取 scheme 之后），不写 scheme、不带路径" \
  bash -c 'grep -q "pushInsteadOf(值的主机 .github.com.)" "$1" && ! grep -q -e "值的主机 .https:" -e "github.com/" "$1"' _ "$TMP/vr.err"
vr_bad "别名 url + 值为空的 insteadOf 规则（保守拒绝）" \
  'git config remote.github.url gh:x; git config "url.$CANON.insteadOf" gh:x; git config url.https://example.invalid/.insteadOf ""' '改写公开 URL'
vr_bad "环境变量注入 GIT_CONFIG_COUNT insteadOf" ':' 'fetch\(github\)' GIT_CONFIG_COUNT=1 "GIT_CONFIG_KEY_0=url.$TMP/evil.git.insteadOf" "GIT_CONFIG_VALUE_0=$CANON"
vr_bad "url 内嵌令牌（userinfo）" 'git config remote.github.url "https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git"' '必须精确为'
vr_bad "url 内嵌 user:token + query" 'git config remote.github.url "https://x-access-token:$FAKE_TOK@github.com/mfreceiver/alpha-gps.git?t=$FAKE_TOK"' '必须精确为'
vr_bad "pushurl 内嵌令牌" 'git config remote.github.pushurl "https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git"' 'push\(github\)'
vr_bad "多个 pushurl 均含令牌" 'git config --add remote.github.pushurl "https://$FAKE_TOK@evil.example/a"; git config --add remote.github.pushurl "https://u:$FAKE_TOK@evil.example/b"' '2 个'
vr_bad "url 末尾斜杠" 'git config remote.github.url "$CANON/"' '必须精确为'
vr_bad "url 大小写主机" 'git config remote.github.url https://GitHub.com/mfreceiver/alpha-gps.git' '必须精确为'
vr_bad "url 指向上游 Saschl" 'git config remote.github.url https://github.com/Saschl/alpha-gps.git' '必须精确为'
( cd "$VR_DIR" && env GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 bash -c 'source "$1"; rl_gh_verify_remote nosuch' _ "$LIB" ) >"$TMP/vr.out" 2>"$TMP/vr.err"; rc=$?
check "远端不存在 → 非零，提示 git remote add nosuch $CANON（stdout 提示行）" bash -c '[[ "$1" -ne 0 ]] && grep -q ">>> GitHub 远端 .nosuch. 不存在.*git remote add nosuch $2" "$3"' _ "$rc" "$CANON" "$TMP/vr.out"
check "远端不存在 → stderr 只有固定说明、不含公开地址" bash -c 'grep -q "GitHub 远端 .nosuch. 不存在" "$1" && ! grep -q "github.com/" "$1"' _ "$TMP/vr.err"

# 库级变异：弱实现必须放过对应绕过（证明矩阵用例有效）
MV=$TMP/lib_mv.sh
mvlib() { # mvlib <sed 表达式...> → 生成变异库并断言确实改动
  sed "$@" "$LIB" > "$MV"
  check "库变异前置：sed 确实改动了 release_lib.sh" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$LIB" "$MV"
}
mvlib -e '/cp=\$(rl_gh_single_canon "push(\$remote)"/d' -e '/\[\[ "\$cf" == "\$cp" \]\] ||/d'
VR_LIB=$MV; vr 'git config remote.github.pushurl https://example.invalid/x.git'
check "变异V1（只验 fetch 侧 = 原缺陷）放行 split pushurl（rc=0 才证明用例有效）" test "$VR_RC" -eq 0
mvlib -e 's/if \[\[ "\$n" != 1 \]\]; then/if false; then/' -e 's/canon=\$(rl_gh_canon_url "\$list")/canon=$(rl_gh_canon_url "$(head -1 <<<"$list")")/'
VR_LIB=$MV; vr 'git config --add remote.github.pushurl "$CANON"; git config --add remote.github.pushurl https://example.invalid/x.git'
check "变异V2（只看第一条、无数量检查）放行多 pushurl（rc=0）" test "$VR_RC" -eq 0
mvlib -e '/rl_gh_url_unrewritten "\$cf"/d'
VR_LIB=$MV; vr 'git config remote.github.url gh:x; git config "url.$CANON.insteadOf" gh:x; git config url.https://example.invalid/.pushInsteadOf https://github.com/'
check "变异V3（不检查字面量改写规则）放行别名+pushInsteadOf（rc=0）" test "$VR_RC" -eq 0
mvlib -e 's/^rl_gh_canon_url() {$/rl_gh_canon_url() { case "${1-}" in "https:\/\/github.com\/mfreceiver\/"*) printf "%s\\n" "$RL_GH_CANON_URL"; return 0;; esac/'
VR_LIB=$MV; vr 'git config remote.github.pushurl https://github.com/mfreceiver/other.git'
check "变异V4（规范化只比对前缀）放行同账号其它仓库（rc=0）" test "$VR_RC" -eq 0
VR_LIB=$LIB; vr 'git config remote.github.pushurl https://github.com/mfreceiver/other.git'
check "真实库拒绝同账号其它仓库 pushurl" test "$VR_RC" -ne 0

echo "== 场景 18: 脚本级目的地：绕过全部被拒 / 传输钉定到字面量 / 前置后被改配置 / 生产默认不可被环境变量绕过 =="
no_gh_transport() { ! grep -q -E 'ls-remote|push|BLOCKED' "$FAKE_DIR/gitwire.log"; }
dest_case() { # dest_case <名> <desc> <setup 片段(cwd=沙箱；$EVIL=诱饵 bare)> [VAR=val ...]
  local n=$1 desc=$2 setup=$3; shift 3
  make_sb "$n"; fake_reset; fake_clear_env
  local SB=$TMP/$n EVIL=$TMP/$n-evil.git
  sb_git_init --bare "$EVIL"
  ( cd "$SB" && eval "$setup" ) >/dev/null 2>&1
  ( for kv in "$@"; do export "$kv"; done; rb "$SB" "$TMP/$n.log" --publish-only ); RC=$?
  check "$desc → 退出码 1（前置阶段拒绝）" test "$RC" -eq 1
  check "$desc → 零 HTTP 请求" test ! -s "$FAKE_LOG"
  check "$desc → 零 git 传输调用（未 ls-remote/push，更无 BLOCKED）" no_gh_transport
  check "$desc → 诱饵与 GitHub bare 均无任何 ref" test -z "$(git -C "$EVIL" for-each-ref)$(git -C "$SB-github.git" for-each-ref)"
}
dest_case d1 "pushurl 指向诱饵仓库(split fetch/push)" 'git config remote.github.pushurl "$EVIL"'
dest_case d2 "insteadOf 把公开 URL 改写到本地 bare（旧测试的做法）" 'git config "url.$SB-github.git.insteadOf" "$CANON"'
dest_case d3 "pushInsteadOf 把 push 改写到诱饵" 'git config "url.$EVIL.pushInsteadOf" "$CANON"'
dest_case d4 "两个 fetch URL" 'git config --add remote.github.url "$CANON"'
dest_case d5 "两个 pushurl（均为公开 URL）" 'git config --add remote.github.pushurl "$CANON"; git config --add remote.github.pushurl "$CANON"'
dest_case d6 "GIT_CONFIG_COUNT 环境注入 insteadOf→诱饵" ':' GIT_CONFIG_COUNT=1 "GIT_CONFIG_KEY_0=url.$TMP/d6-evil.git.insteadOf" "GIT_CONFIG_VALUE_0=$CANON"
dest_case d7 "别名 url + pushInsteadOf 改写公开 URL 字面量" 'git config remote.github.url gh:x; git config "url.$CANON.insteadOf" gh:x; git config "url.$EVIL.pushInsteadOf" "$CANON"'
dest_case d8 "生产默认值不可被环境变量绕过（ALPHAGPS_SELFTEST/ALPHAGPS_TEST_*/RL_GH_* 全设为诱饵）" 'git remote set-url github "$EVIL"' \
  ALPHAGPS_SELFTEST=1 "ALPHAGPS_TEST_GITHUB_URL=$TMP/d8-evil.git" "ALPHAGPS_GITHUB_URL=$TMP/d8-evil.git" \
  "ALPHAGPS_GH_ALLOWED_URL=$TMP/d8-evil.git" "RL_GH_REPO=evil/x" "RL_GH_CANON_URL=$TMP/d8-evil.git"

# 生产默认值：常量无条件赋值；库/脚本里没有任何测试覆盖入口
check "库常量 RL_GH_REPO 为字面量无条件赋值" test "$(grep -c '^RL_GH_REPO=mfreceiver/alpha-gps$' "$LIB")" -eq 1
check "库常量 RL_GH_CANON_URL 无条件由 RL_GH_REPO 派生" test "$(grep -c '^RL_GH_CANON_URL="https://github.com/\$RL_GH_REPO.git"$' "$LIB")" -eq 1
check "入库脚本无 SELFTEST/ALPHAGPS_TEST_ 测试后门" bash -c '! grep -n -E "SELFTEST|ALPHAGPS_TEST_|ALLOWED_URL" "$1" "$2"' _ "$HERE/release_build.sh" "$LIB"
OUT=$(RL_GH_REPO=evil/x RL_GH_CANON_URL=https://evil.example/x.git ALPHAGPS_SELFTEST=1 bash -c 'source "$1"; echo "$RL_GH_REPO $RL_GH_CANON_URL"' _ "$LIB")
check "环境变量预置 RL_GH_* 后 source 库：仍是生产常量" test "$OUT" == "mfreceiver/alpha-gps https://github.com/mfreceiver/alpha-gps.git"
sed 's|^RL_GH_REPO=mfreceiver/alpha-gps$|RL_GH_REPO=${RL_GH_REPO:-mfreceiver/alpha-gps}|' "$LIB" > "$TMP/lib_envmut.sh"
OUT=$(RL_GH_REPO=evil/x bash -c 'source "$1"; echo "$RL_GH_REPO"' _ "$TMP/lib_envmut.sh")
check "变异E（常量改成可被环境变量覆盖）：RL_GH_REPO=evil/x 生效（证明上面的免疫用例有效）" test "$OUT" == "evil/x"

# 传输钉定：全链成功后核对 wire 日志不变量
not_wire_ok() { ! wire_pinned_ok; }
CANON_RE=${CANON//./\\.}
wire_pinned_ok() { # 所有指向 GitHub 的传输调用都是 钉定字面量 + 显式 refspec；无 BLOCKED/force/mirror/delete
  local w=$FAKE_DIR/gitwire.log
  ! grep -q BLOCKED "$w" \
  && ! grep -F "$CANON" "$w" | grep -q -E '(^| )(-f|--force|--mirror|--delete|--all|--prune)( |$)| \+refs/' \
  && [[ "$(grep -F "$CANON" "$w" | grep -c ' push ')" -ge 1 ]] \
  && ! grep -F "$CANON" "$w" | grep ' push ' | grep -v -q -E "^ARGV: -c advice\.graftFileDeprecated=false -c push\.followTags=false push --no-recurse-submodules $CANON_RE [0-9a-f]{40,64}:refs/(tags|heads)/[^ :]+\$" \
  && ! grep -F "$CANON" "$w" | grep ' ls-remote ' \
       | grep -v -q -E "^ARGV: ls-remote (--tags $CANON_RE refs/tags/[^ ]+ refs/tags/[^ ]+\^\{\}|$CANON_RE refs/heads/[^ ]+)\$"
}
make_sb s20; fake_reset; fake_clear_env
git -C "$TMP/s20" config push.followTags true                          # 用户全局式配置：本应顺带推送注解 tag
git -C "$TMP/s20" config remote.github.push '+refs/*:refs/*'          # 远端级 push 配置：钉定字面量后不应参与
git -C "$TMP/s20" tag -a extra-annotated -m extra                      # HEAD 上另一个注解 tag（followTags 会带上）
rb "$TMP/s20" "$TMP/s20.log" --publish-only; RC=$?
check "s20 全链（tag + 分支）成功" test "$RC" -eq 0
check "s20 wire：所有 GitHub 传输调用均钉定到字面量 URL + 显式 refspec + followTags=false，无 force" wire_pinned_ok
check "s20 wire：tag push 与 branch push 各一次" test "$(grep -F "$CANON" "$FAKE_DIR/gitwire.log" | grep -c ' push ')" -eq 2
check "s20：GitHub 远端只收到发布 tag（followTags/远端级 push 配置/注解 tag 均未扩大推送集）" \
  test "$(gh_tags "$TMP/s20-github.git")" == "refs/tags/$TAGV"
check "s20：分支 push 只推当前分支" test "$(gh_heads "$TMP/s20-github.git")" == "refs/heads/$(git -C "$TMP/s20" rev-parse --abbrev-ref HEAD)"
# 变异：去掉 followTags=false → 注解 tag 被顺带推上去（证明上面的断言有效）
make_sb mf; fake_reset; fake_clear_env
sed -i 's/ -c push\.followTags=false//' "$TMP/mf/scripts/release_build.sh"   # 推 tag 与推分支两处各去掉这个命令级配置
check "变异F 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/mf/scripts/release_build.sh"
git -C "$TMP/mf" config push.followTags true; git -C "$TMP/mf" tag -a extra-annotated -m extra; retag "$TMP/mf"
rb "$TMP/mf" "$TMP/mf.log" --publish-only --tag-only; RC=$?
check "变异F（去掉 followTags=false）：注解 tag 被顺带推到 GitHub（用例能检出）" bash -c 'grep -q extra-annotated <<<"$1"' _ "$(gh_tags "$TMP/mf-github.git")"
check "变异F：wire 不变量被检出违规" not_wire_ok
# 变异：按远端名传输（原缺陷）→ fake git 记 BLOCKED（wire 不变量违规）
make_sb mn; fake_reset; fake_clear_env
sed -i -e 's/git ls-remote --tags "\$GH_URL"/git ls-remote --tags "$GITHUB_REMOTE"/' \
       -e 's/push --no-recurse-submodules "\$GH_URL"/push --no-recurse-submodules "$GITHUB_REMOTE"/' "$TMP/mn/scripts/release_build.sh"
check "变异N 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/mn/scripts/release_build.sh"
retag "$TMP/mn"
rb "$TMP/mn" "$TMP/mn.log" --publish-only; RC=$?
check "变异N（按远端名传输）：被 fake git 判定为非钉定传输（BLOCKED）且退出 1" bash -c 'grep -q BLOCKED "$1/gitwire.log" && [[ "$2" -eq 1 ]]' _ "$FAKE_DIR" "$RC"
check "变异N：wire 不变量被检出违规" not_wire_ok

# 前置检查之后、发布步骤之前本机配置被改出 pushurl（经 aapt 钩子）→ 发布步骤重验证拒绝，诱饵零 ref
make_sb mid; fake_reset; fake_clear_env
sb_git_init --bare "$TMP/mid-evil.git"
FAKE_AAPT_HOOK="git -C $TMP/mid config remote.github.pushurl $TMP/mid-evil.git" rb "$TMP/mid" "$TMP/mid.log" --publish-only; RC=$?
check "前置之后被加 pushurl：退出码 1（发布步骤重验证拒绝）" test "$RC" -eq 1
check "前置之后被加 pushurl：输出 GitHub 发布步骤失败" grep -q "GitHub 发布步骤失败" "$TMP/mid.log"
check "前置之后被加 pushurl：零 GitHub 传输、诱饵无 ref" bash -c '! grep -q -F -e "$3" -e BLOCKED "$1/gitwire.log" && [[ -z "$(git -C "$2" for-each-ref)" ]]' _ "$FAKE_DIR" "$TMP/mid-evil.git" "$CANON"

echo "== 场景 19: 错误日志不回显 URL 内嵌令牌（假 token） =="
TOKCASES=(
  "userinfo 令牌|remote set-url github https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git"
  "user:token + query|remote set-url github https://x-access-token:$FAKE_TOK@github.com/mfreceiver/alpha-gps.git?t=$FAKE_TOK"
  "query 令牌|remote set-url github https://github.com/mfreceiver/alpha-gps.git?token=$FAKE_TOK"
  "pushurl 令牌|config remote.github.pushurl https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git"
  "多 pushurl 令牌|config --add remote.github.pushurl https://u:$FAKE_TOK@evil.example/a"
)
tok_case() { # tok_case <名> <desc> <git 子命令...>  （LIBOV=追加到沙箱库的覆盖片段）
  local n=$1 desc=$2; shift 2
  make_sb "$n"; fake_reset; fake_clear_env
  git -C "$TMP/$n" "$@"
  [[ "$desc" == 多* ]] && git -C "$TMP/$n" config --add remote.github.pushurl "https://$FAKE_TOK@evil.example/b"
  if [[ -n "${LIBOV:-}" ]]; then printf '%s\n' "$LIBOV" >> "$TMP/$n/scripts/release_lib.sh"; fi
  retag "$TMP/$n"
  rb "$TMP/$n" "$TMP/$n.log" --publish-only; RC=$?
}
ti=0
for tc in "${TOKCASES[@]}"; do
  ti=$((ti+1)); desc=${tc%%|*}; gitcmd=${tc#*|}
  set -f   # URL 含 '?'，禁止 glob
  # shellcheck disable=SC2086
  tok_case "t$ti" "$desc" $gitcmd
  set +f
  check "令牌用例[$desc]: 退出码 1 且零请求" test "$RC" -eq 1 -a ! -s "$FAKE_LOG"
  check "令牌用例[$desc]: 日志含 FAIL 但不含令牌（stdout+stderr）" bash -c 'grep -q FAIL "$1" && ! grep -q "$2" "$1"' _ "$TMP/t$ti.log" "$FAKE_TOK"
  check "令牌用例[$desc]: 无 git 传输调用" no_gh_transport
done
check "令牌用例: 日志里仍能看到期望的公开地址，便于排查（来自 stdout 的提示行）" grep -q -E "^>>> 期望的 GitHub 远端 .*必须精确为 https://github.com/mfreceiver/alpha-gps.git" "$TMP/t1.log"
check "入库脚本不再打印未净化的 \$raw" bash -c '! grep -n -E "实际: \$raw|\$raw" "$1"' _ "$HERE/release_build.sh"
# 变异：净化函数退化为原样输出。日志有两层：rl_gh_url_host_display（调用点，只留主机）与统一日志出口 rl_log_filter（stderr 总出口）。
# 只砍第一层 → 出口仍把带 userinfo 的 URL 换成 https://github.com/[…]，日志里看不到令牌（第一层的用例此时挡不住，
# 但结果仍是安全的）；两层都砍 → 令牌出现在日志中（证明「不含令牌」的断言在两层都失效时能检出）。
LIBOV='rl_gh_url_host_display() { cat; }'
tok_case tm1 "userinfo 令牌" remote set-url github "https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git"
check "变异T1（只砍调用点的净化）：统一日志出口仍把带 userinfo 的 URL 换成 https://github.com/[…]" \
  bash -c '! grep -q "$2" "$1" && grep -qF "https://github.com/[…]" "$1"' _ "$TMP/tm1.log" "$FAKE_TOK"
LIBOV='rl_gh_url_host_display() { cat; }; rl_log_filter() { cat; }'
tok_case tm2 "userinfo 令牌" remote set-url github "https://$FAKE_TOK@github.com/mfreceiver/alpha-gps.git"
check "变异T2（两层都砍）：令牌出现在日志中（用例能检出）" grep -q "$FAKE_TOK" "$TMP/tm2.log"
unset LIBOV

echo "== 场景 20: bash -x / SHELLOPTS=xtrace 下假口令/假 token 不进 stderr =="
SECRETS=(FAKEks_pw_91Zq FAKEkey_pw_72Yp ghp_FAKEleakTOK_55)
xt_sb() { # xt_sb <名> → 沙箱写入假口令/假 token
  make_sb "$1"; fake_reset; fake_clear_env
  printf '%s\n' "${SECRETS[0]}" > "$TMP/$1/home/.fake-pass/store-password"
  printf '%s\n' "${SECRETS[1]}" > "$TMP/$1/home/.fake-pass/key-password"
  printf 'https://ghuser:%s@github.com\n' "${SECRETS[2]}" > "$TMP/$1/home/.git-credentials"
}
leaks() { local f=$1 s n=0; for s in "${SECRETS[@]}"; do grep -q -- "$s" "$f" && n=$((n+1)); done; echo "$n"; }
xt_run() { # xt_run <名> <模式: bashx|shellopts> <release_build 参数...> → RC
  local n=$1 how=$2; shift 2
  if [[ "$how" == bashx ]]; then RB_BASH_FLAGS=-x rb "$TMP/$n" "$TMP/$n.log" "$@"; else RB_SHELLOPTS=1 rb "$TMP/$n" "$TMP/$n.log" "$@"; fi; RC=$?
}
for how in bashx shellopts; do
  xt_sb "xb-$how"; xt_run "xb-$how" "$how" --publish-only
  check "[$how] --publish-only：退出 0，日志不含任何假口令/假 token" test "$RC" -eq 0 -a "$(leaks "$TMP/xb-$how.log")" -eq 0
  xt_sb "xc-$how"; xt_run "xc-$how" "$how" --publish-only --tag-only
  check "[$how] --publish-only --tag-only：退出 0，日志不含任何假口令/假 token" test "$RC" -eq 0 -a "$(leaks "$TMP/xc-$how.log")" -eq 0
done
# 变异：各层防护的有效性
xt_mut() { # xt_mut <名> <sed 表达式...>
  local n=$1; shift
  xt_sb "$n"; sed -i "$@" "$TMP/$n/scripts/release_build.sh"
  check "变异[$n] 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/$n/scripts/release_build.sh"
  retag "$TMP/$n"
  xt_run "$n" bashx --publish-only
}
xt_mut xm1 -e '/{ set +x; } 2>\/dev\/null/d' -e '/^exec {_XTRACE_NULL_FD}/d' -e '/^BASH_XTRACEFD=/d'
check "变异X1（删除全部 xtrace 防护）：bash -x 泄漏全部 3 个假口令/假 token（证明用例有效）" test "$RC" -eq 0 -a "$(leaks "$TMP/xm1.log")" -eq 3
xt_mut xm2 -e '/^  { set +x; } 2>\/dev\/null/d' -e '/^{ set +x; } 2>\/dev\/null   #/d'
check "变异X2（只留入口防护）：bash -x 无泄漏（入口层单独足够）" test "$RC" -eq 0 -a "$(leaks "$TMP/xm2.log")" -eq 0
xt_mut xm3 -e '/^{ set +x; } 2>\/dev\/null$/d' -e '/^exec {_XTRACE_NULL_FD}/d' -e '/^BASH_XTRACEFD=/d'
check "变异X3（只留函数内/签名前防护）：bash -x 无泄漏（函数层单独足够）" test "$RC" -eq 0 -a "$(leaks "$TMP/xm3.log")" -eq 0
xt_mut xm4 -e '/^{ set +x; } 2>\/dev\/null$/d' -e '/^  { set +x; } 2>\/dev\/null/d' -e '/^{ set +x; } 2>\/dev\/null   #/d'
check "变异X4（只留 BASH_XTRACEFD=/dev/null，删所有 set +x）：xtrace 轨迹被丢弃，无泄漏" test "$RC" -eq 0 -a "$(leaks "$TMP/xm4.log")" -eq 0
fake_clear_env

echo "== 场景 21: GitHub 推送前扫描可达 Git 对象 =="
fp_blocked() { # $1=沙箱名 $2=预期日志片段
  local n=$1 expected=$2 rc
  rb "$TMP/$n" "$TMP/$n.log" --publish-only; rc=$?
  check "$n：扫描拒绝（退出码 1），日志包含预期原因" test "$rc" -eq 1 -a "$(grep -Fc -- "$expected" "$TMP/$n.log")" -ge 1
  check "$n：无 HTTP 请求或远端 ref" test ! -s "$FAKE_LOG" -a -z "$(git -C "$TMP/$n-github.git" for-each-ref)"
  check "$n：未调用 GitHub 传输" no_gh_transport
}

wipe_refs() { git -C "$1" for-each-ref --format='%(refname)' | while read -r r; do git -C "$1" update-ref -d "$r"; done; }

make_sb fp_history; fake_reset
FP_PRODUCT='Sandbox Fingerprint Product'
printf 'FINGERPRINT=%s\n' "$FP_PRODUCT" > "$TMP/fp_history/scripts/release.fingerprints"
# 只在历史 blob 中出现，本次 tag 的文件树已删除它。
printf '%s\n' "${FP_PRODUCT,,}" > "$TMP/fp_history/old-artifact"
git -C "$TMP/fp_history" add -- old-artifact
retag "$TMP/fp_history"
git -C "$TMP/fp_history" rm -q -- old-artifact
retag "$TMP/fp_history"
fp_blocked fp_history '配置指纹 命中 (blob'
check "精确指纹值未写入日志" bash -c '! grep -Fiq -- "$1" "$2"' _ "$FP_PRODUCT" "$TMP/fp_history.log"

make_sb fp_clean; fake_reset
printf 'FINGERPRINT=%s\n' "$FP_PRODUCT" > "$TMP/fp_clean/scripts/release.fingerprints"
printf '历史扫描说明：/home/%s/\n' user > "$TMP/fp_clean/AGENTS.md"
printf 'HOME=/home/%s/example\nSDK=$SB/home/jdk/bin\n' user > "$TMP/fp_clean/scripts/fixture_test.sh"
git -C "$TMP/fp_clean" add -- AGENTS.md scripts/fixture_test.sh
retag "$TMP/fp_clean"
git -C "$TMP/fp_clean" -c user.email=t@t -c user.name=t tag -fa "$TAGV" -m 'clean annotation' >/dev/null
FP_TAG_OID=$(git -C "$TMP/fp_clean" rev-parse "refs/tags/$TAGV")
rb "$TMP/fp_clean" "$TMP/fp_clean.log" --publish-only; RC=$?
check "精确路径上的占位内容继续发布，保留干净的注解 tag 对象" \
  test "$RC" -eq 0 -a "$(git -C "$TMP/fp_clean-github.git" rev-parse --verify "refs/tags/$TAGV")" == "$FP_TAG_OID"
check "配置文件存在时扫描两类指纹" grep -q '通用模式 + 本机配置指纹' "$TMP/fp_clean.log"
cp -- "$TMP/fp_clean/scripts/fixture_test.sh" "$TMP/fp_clean/copied-fixture"
git -C "$TMP/fp_clean" add -- copied-fixture
retag "$TMP/fp_clean"
wipe_refs "$TMP/fp_clean-github.git"
fake_reset
fp_blocked fp_clean 'home 命中 (blob'

make_sb fp_generic; fake_reset
# 域名分片拼装：这个自测仓库本身也要能被指纹扫描放行。
FP_DOT='.'; FP_ZONE=internal
FP_ENDPOINT="https://storage${FP_DOT}${FP_ZONE}:19379"
FP_OWNER="release-example@teams${FP_DOT}${FP_ZONE}"
printf 'endpoint=%s\nowner=%s\n' "$FP_ENDPOINT" "$FP_OWNER" > "$TMP/fp_generic/metadata"
git -C "$TMP/fp_generic" add -- metadata
retag "$TMP/fp_generic"
fp_blocked fp_generic 'host:port 命中 (blob'
check "未配文件时仍报告通用模式及邮箱命中" bash -c 'grep -q "仅通用模式" "$1" && grep -q "email 命中 (blob" "$1"' _ "$TMP/fp_generic.log"

make_sb fp_labels; fake_reset
printf 'val a = this@drawWithContent.drawContent()\nval b = super@toAnnotatedString.toString()\n' > "$TMP/fp_labels/Page.kt"
printf "check 'x' error_has 'theme/Other.kt:1:tween'\n" > "$TMP/fp_labels/scripts/fixture_test.sh"
git -C "$TMP/fp_labels" add -- Page.kt scripts/fixture_test.sh
retag "$TMP/fp_labels"
FP_TAG_OID=$(git -C "$TMP/fp_labels" rev-parse "refs/tags/$TAGV")
rb "$TMP/fp_labels" "$TMP/fp_labels.log" --publish-only; RC=$?
check "Kotlin this@标签与源码位置引用不算指纹，照常发布" \
  test "$RC" -eq 0 -a "$(git -C "$TMP/fp_labels-github.git" rev-parse --verify "refs/tags/$TAGV")" == "$FP_TAG_OID"
printf 'endpoint=%s\nowner=%s\n' "$FP_ENDPOINT" "$FP_OWNER" > "$TMP/fp_labels/app/config"
git -C "$TMP/fp_labels" add -- app/config
retag "$TMP/fp_labels"
wipe_refs "$TMP/fp_labels-github.git"
fake_reset
fp_blocked fp_labels 'host:port 命中 (blob'
check "放宽后同一文件里的主机端口与邮箱仍被报告" bash -c 'grep -q "email 命中 (blob" "$1"' _ "$TMP/fp_labels.log"

make_sb fp_escape; fake_reset
# 字符串字面量里紧跟 \n 转义的全限定注解不是邮箱（样式守卫自测的夹具写法）。
printf "printf 'package x\\\\n@androidx.compose.runtime.Composable fun Screen() { val color = Color.White }\\\\n' > out.kt\n" > "$TMP/fp_escape/scripts/fixture_test.sh"
git -C "$TMP/fp_escape" add -- scripts/fixture_test.sh
retag "$TMP/fp_escape"
FP_TAG_OID=$(git -C "$TMP/fp_escape" rev-parse "refs/tags/$TAGV")
rb "$TMP/fp_escape" "$TMP/fp_escape.log" --publish-only; RC=$?
check "紧跟字符串转义的全限定注解不算邮箱，照常发布" \
  test "$RC" -eq 0 -a "$(git -C "$TMP/fp_escape-github.git" rev-parse --verify "refs/tags/$TAGV")" == "$FP_TAG_OID"
check "  夹具里确实含被放行的写法" bash -c 'test "$(grep -Fc -- "$1" "$2")" -eq 1' _ 'x\n@androidx.compose.runtime.Composable fun' "$TMP/fp_escape/scripts/fixture_test.sh"
printf 'owner=%s\n' "$FP_OWNER" >> "$TMP/fp_escape/scripts/fixture_test.sh"
retag "$TMP/fp_escape"
wipe_refs "$TMP/fp_escape-github.git"
fake_reset
fp_blocked fp_escape 'email 命中 (blob'

make_sb fp_note; fake_reset
FP_NOTE_OID=$(printf 'refactor: point at elsewhere/Widget.kt:12 in the summary\n' | \
  git -C "$TMP/fp_note" -c user.email=t@t -c user.name=t commit-tree 'HEAD^{tree}' -p HEAD)
git -C "$TMP/fp_note" update-ref "$(git -C "$TMP/fp_note" symbolic-ref HEAD)" "$FP_NOTE_OID"
retag "$TMP/fp_note"
rb "$TMP/fp_note" "$TMP/fp_note.log" --publish-only; RC=$?
check "提交说明里的源码位置引用不算指纹" test "$RC" -eq 0
check "提交说明扫描在日志里保留通用模式" grep -q '仅通用模式' "$TMP/fp_note.log"

make_sb fp_tag; fake_reset
git -C "$TMP/fp_tag" -c user.email=t@t -c user.name=t tag -fa "$TAGV" \
  -m "artifact=/home/${FP_TEST_USER:-scan-fixture}/config" >/dev/null
fp_blocked fp_tag 'home 命中 (tag'

make_sb fp_branch; fake_reset
FP_BRANCH=$(git -C "$TMP/fp_branch" symbolic-ref HEAD)
FP_BRANCH_OID=$(printf 'endpoint=%s\n' "$FP_ENDPOINT" | \
  git -C "$TMP/fp_branch" commit-tree 'HEAD^{tree}' -p HEAD)
git -C "$TMP/fp_branch" update-ref "$FP_BRANCH" "$FP_BRANCH_OID"   # 分支领先 tag 一个提交：指纹只在待推分支里
rb "$TMP/fp_branch" "$TMP/fp_branch.log" --publish-only; RC=$?
check "只在待推分支中的指纹阻止 tag 与分支一起公开" test "$RC" -eq 1 -a -z "$(git -C "$TMP/fp_branch-github.git" for-each-ref)"
check "分支扫描命中在 GitHub 传输前报告（零 HTTP 请求、零传输）" \
  bash -c 'grep -q "host:port 命中 (commit" "$1" && test ! -s "$2" && ! grep -Fq "$3" "$4"' \
  _ "$TMP/fp_branch.log" "$FAKE_LOG" "$CANON" "$FAKE_DIR/gitwire.log"

make_sb fp_config; fake_reset
ALPHAGPS_FINGERPRINTS_FILE="$TMP/nonexistent-fingerprints" fp_blocked fp_config '指纹配置不存在'
printf 'INVALID_KEY=%s\n' "$FP_PRODUCT" > "$TMP/fp-malformed"
ALPHAGPS_FINGERPRINTS_FILE="$TMP/fp-malformed" fp_blocked fp_config '指纹配置第 1 行格式非法'
check "格式错误日志也不包含本机配置的值" bash -c '! grep -Fq -- "$1" "$2"' _ "$FP_PRODUCT" "$TMP/fp_config.log"

echo "== 场景 22: 指纹扫描失败 → 不推送、不创建也不改动远端；Markdown 源码引用照常发布 =="
# 私钥头与内部地址都用片段拼装：本自测文件自身必须能被指纹扫描放行。
FP_PEM_HEAD='-----BEGIN '; FP_PEM_TAIL=' PRIVATE KEY-----'
make_sb fp_remote; fake_reset
printf '%sRSA%s\n' "$FP_PEM_HEAD" "$FP_PEM_TAIL" > "$TMP/fp_remote/dropped-key.txt"
git -C "$TMP/fp_remote" add -- dropped-key.txt
retag "$TMP/fp_remote"
# 远端已存在：旧 tag、一条分支与一条 release 记录；扫描失败后必须原样保留。
"$REAL_GIT" -C "$TMP/fp_remote" push -q "$TMP/fp_remote-github.git" \
  v0.1.1:refs/tags/v0.1.1 'HEAD~1:refs/heads/main'
printf '{"gh": {"id": 7, "tag": "v0.1.1", "assets": []}}\n' > "$FAKE_DIR/state.json"
FP_REFS=$(git -C "$TMP/fp_remote-github.git" for-each-ref --format='%(refname) %(objectname)')
FP_STATE=$(sha256sum "$FAKE_DIR/state.json")
rb "$TMP/fp_remote" "$TMP/fp_remote.log" --publish-only; RC=$?
check "fp_remote：高确定性私钥头规则命中 blob，扫描未通过" \
  bash -c 'grep -q "private-key 命中 (blob" "$1" && grep -q "GitHub 指纹扫描未通过" "$1"' _ "$TMP/fp_remote.log"
check "fp_remote：扫描失败 → 退出码 1" test "$RC" -eq 1
check "fp_remote：零 HTTP 请求（未创建 release、未上传）" test ! -s "$FAKE_LOG"
check "fp_remote：零 GitHub 传输（没有 ls-remote / push）" no_gh_transport
check "fp_remote：远端已有的 tag 与分支原样保留，没有新增 ref" \
  bash -c 'test -n "$1" && test "$1" = "$2"' _ "$FP_REFS" \
  "$(git -C "$TMP/fp_remote-github.git" for-each-ref --format='%(refname) %(objectname)')"
check "fp_remote：远端 release 状态文件未被改写" test "$FP_STATE" = "$(sha256sum "$FAKE_DIR/state.json")"
check "fp_remote：日志不回显命中的私钥头" \
  bash -c '! grep -Fqi -- "$1" "$2"' _ "${FP_PEM_HEAD}RSA${FP_PEM_TAIL}" "$TMP/fp_remote.log"

# Markdown 里反引号包裹、指向本提交树内受跟踪文件的源码引用（新后缀）不算指纹；同一行出现敏感地址仍拦截。
FP_MD_DOT='.'; FP_MD_ZONE=internal
FP_MD_ENDPOINT="https://storage${FP_MD_DOT}${FP_MD_ZONE}:19379"
make_sb fp_markdown; fake_reset
mkdir -p "$TMP/fp_markdown/docs"
printf 'def tool():\n    pass\n' > "$TMP/fp_markdown/docs/tool.py"
printf '说明见 `docs/tool%s%s`。\n' "$FP_MD_DOT" 'py:1' > "$TMP/fp_markdown/README.md"
git -C "$TMP/fp_markdown" add -- README.md docs/tool.py
retag "$TMP/fp_markdown"
FP_MD_OID=$(git -C "$TMP/fp_markdown" rev-parse "refs/tags/$TAGV")
rb "$TMP/fp_markdown" "$TMP/fp_markdown.log" --publish-only; RC=$?
check "fp_markdown：指向受跟踪文件的 Markdown 源码引用（.py）放行，照常发布" \
  test "$RC" -eq 0 -a "$(git -C "$TMP/fp_markdown-github.git" rev-parse --verify "refs/tags/$TAGV")" == "$FP_MD_OID"
printf '说明见 `docs/tool%s%s`，备选地址 %s。\n' "$FP_MD_DOT" 'py:1' "$FP_MD_ENDPOINT" > "$TMP/fp_markdown/README.md"
retag "$TMP/fp_markdown"
wipe_refs "$TMP/fp_markdown-github.git"
fake_reset
fp_blocked fp_markdown 'host:port 命中 (blob'

echo "== 场景 23: grafts 过时提示回归（控制探针 + 实推/跳推无提示 + 固定对象三变量保留） =="
make_sb s25; fake_reset; fake_clear_env
has_grafts_advice() {
  grep -Eq '^[[:space:]]*(提示：|hint:).*(info/grafts|advice\.graftFileDeprecated)' "$1"
}
no_grafts_advice() {
  ! has_grafts_advice "$1"
}
check_s25_env() {
  local env_file=$1 req_csv=$2 forbid_csv=$3
  python3 - "$env_file" "$req_csv" "$forbid_csv" <<'PY'
import sys
rows = [line.rstrip("\n").split("\t") for line in open(sys.argv[1])]
req = {s for s in sys.argv[2].split(",") if s}
forbid = {s for s in sys.argv[3].split(",") if s}
# publish_release 先调用一次 rl_gh_verify_remote（最后一次 config）；之后的 git 调用全部属于扫描 + 推送阶段
last_cfg = max(i for i, r in enumerate(rows) if r[0] == "config")
tail = rows[last_cfg + 1:]
subs = {r[0] for r in tail}
missing = req - subs
assert not missing, f"missing subcmds: {sorted(missing)} in {subs}"
unexpected = forbid & subs
assert not unexpected, f"unexpected subcmds: {sorted(unexpected)} in {subs}"
bad = [r for r in tail if r[1:] != ["1", "1", "/dev/null"]]
assert not bad, f"env lost on git calls: {bad}"
PY
}
cat > "$TMP/s25_sample_en_full" <<'EOF'
hint: Support for <GIT_DIR>/info/grafts is deprecated
hint: and will be removed in a future Git version.
hint:
hint: Please use "git replace --convert-graft-file"
hint: to convert the grafts into replace refs.
hint:
hint: Turn this message off by running
hint: "git config advice.graftFileDeprecated false"
EOF
cat > "$TMP/s25_sample_zh_full" <<'EOF'
提示： 对 <GIT_DIR>/info/grafts 的支持已过时，并将在
提示： 未来的Git版本中被移除。
提示：
提示： 请使用 "git replace --convert-graft-file" 将
提示： grafts 转换为替换引用。
提示：
提示： 设置 "git config advice.graftFileDeprecated false"
提示： 可关闭本消息
EOF
cat > "$TMP/s25_sample_en_line1" <<'EOF'
hint: Support for <GIT_DIR>/info/grafts is deprecated
EOF
cat > "$TMP/s25_sample_zh_line1" <<'EOF'
提示： 对 <GIT_DIR>/info/grafts 的支持已过时，并将在
EOF
cat > "$TMP/s25_sample_en_last" <<'EOF'
hint: "git config advice.graftFileDeprecated false"
EOF
cat > "$TMP/s25_sample_en_interleaved" <<'EOF'
>>> GitHub 步骤: 推送 tag v0.1.2 + 当前分支 到远端 github（github.com/mfreceiver/alpha-gps）
hint: Support for <GIT_DIR>/info/grafts is deprecated
hint: and will be removed in a future Git version.
hint:
hint: Please use "git replace --convert-graft-file"
hint: to convert the grafts into replace refs.
hint:
hint: Turn this message off by running
hint: "git config advice.graftFileDeprecated false"
OK   GitHub 指纹扫描通过（23 个可达对象）
EOF
cat > "$TMP/s25_sample_unrelated_short" <<'EOF'
hint: unrelated
EOF
cat > "$TMP/s25_sample_unrelated_git" <<'EOF'
hint: Using 'master' as the name for the initial branch.
EOF
cat > "$TMP/s25_sample_empty" <<'EOF'
EOF
cat > "$TMP/s25_sample_normal_log" <<'EOF'
>>> GitHub 步骤: 推送 tag v0.1.2 到远端 github（github.com/mfreceiver/alpha-gps）
OK   GitHub 指纹扫描通过（23 个可达对象）
>>> GitHub 远端 tag v0.1.2 已存在且同 commit → 跳过 tag push
EOF
cat > "$TMP/s25_sample_arg_echo" <<'EOF'
>>> git -c advice.graftFileDeprecated=false rev-parse --verify refs/tags/v0.1.2
EOF
cat > "$TMP/s25_sample_plain_grafts" <<'EOF'
>>> checking .git/info/grafts
EOF
check "s25 样本命中（英文原文 8 行）" has_grafts_advice "$TMP/s25_sample_en_full"
check "s25 样本命中（中文原文 8 行）" has_grafts_advice "$TMP/s25_sample_zh_full"
check "s25 样本命中（仅英文第 1 行）" has_grafts_advice "$TMP/s25_sample_en_line1"
check "s25 样本命中（仅中文第 1 行）" has_grafts_advice "$TMP/s25_sample_zh_line1"
check "s25 样本命中（仅英文最后一行）" has_grafts_advice "$TMP/s25_sample_en_last"
check "s25 样本命中（日志行夹杂英文 8 行）" has_grafts_advice "$TMP/s25_sample_en_interleaved"
check "s25 样本不命中（仅一行 hint: unrelated）" no_grafts_advice "$TMP/s25_sample_unrelated_short"
check "s25 样本不命中（无关 git 提示）" no_grafts_advice "$TMP/s25_sample_unrelated_git"
check "s25 样本不命中（空文件）" no_grafts_advice "$TMP/s25_sample_empty"
check "s25 样本不命中（仅普通日志行）" no_grafts_advice "$TMP/s25_sample_normal_log"
check "s25 样本不命中（仅参数回显含 advice.graftFileDeprecated=false）" no_grafts_advice "$TMP/s25_sample_arg_echo"
check "s25 样本不命中（仅普通日志行含 info/grafts）" no_grafts_advice "$TMP/s25_sample_plain_grafts"
PROBE_REV=$(git -C "$TMP/s25" rev-parse --verify "refs/tags/$TAGV")
# 探针在 advice 打开的条件下跑（去掉测试进程为夹具关提示用的成对配置），如实反映当前 git 的默认行为
( cd "$TMP/s25" && env -u GIT_CONFIG_COUNT HOME="$TMP/s25/home" GIT_GRAFT_FILE=/dev/null "$REAL_GIT" rev-parse --verify "$PROBE_REV^{commit}" ) >/dev/null 2>"$TMP/s25_probe.err"
PROBE_LINES=$(wc -l < "$TMP/s25_probe.err" | tr -d ' ')
echo "控制探针: GIT_GRAFT_FILE=/dev/null git rev-parse <rev>^{commit} → stderr=${PROBE_LINES} 行 (git=$("$REAL_GIT" --version))"
if (( PROBE_LINES > 0 )) && has_grafts_advice "$TMP/s25_probe.err"; then
  # 25a: 未推送过 tag +（覆盖 :440/:444/:463/:467 全部会触发提示的调用）
  FAKE_GIT_ENV_LOG="$TMP/s25_push.env" rb "$TMP/s25" "$TMP/s25_push.log" --publish-only; RC=$?
  check "s25a（推 tag+分支）：退出码 0" test "$RC" -eq 0
  check "s25a（推 tag+分支）：日志无 grafts 过时提示（默认 locale）" no_grafts_advice "$TMP/s25_push.log"
  # 25b: 幂等重跑（tag 已在远端，跳过 tag push，仅走 :440；固定 LC_ALL=C 覆盖英文提示）
  FAKE_GIT_ENV_LOG="$TMP/s25_idem.env" LC_ALL=C rb "$TMP/s25" "$TMP/s25_idem.log" --publish-only; RC=$?
  check "s25b（幂等跳推，LC_ALL=C）：退出码 0 且跳过 tag push" bash -c '[[ "$1" -eq 0 ]] && grep -q "跳过 tag push" "$2"' _ "$RC" "$TMP/s25_idem.log"
  check "s25b（幂等跳推，LC_ALL=C）：日志无 grafts 过时提示" no_grafts_advice "$TMP/s25_idem.log"
  OBJ_PUSH=$(sed -nE 's/^OK   GitHub 指纹扫描通过（([0-9]+) 个可达对象）$/\1/p' "$TMP/s25_push.log")
  OBJ_IDEM=$(sed -nE 's/^OK   GitHub 指纹扫描通过（([0-9]+) 个可达对象）$/\1/p' "$TMP/s25_idem.log")
  check "s25：扫描可达对象数非空且前后一致" test -n "$OBJ_PUSH" -a "$OBJ_PUSH" = "$OBJ_IDEM"
  # 25c: 核对发布步骤内进入扫描与推送后的全部 git 调用均带着三个固定对象变量（推送路径与幂等路径分别检查）
  check "s25c（推送路径）：扫描与推送全部 git 调用仍带 GIT_NO_REPLACE_OBJECTS=1 GIT_NO_LAZY_FETCH=1 GIT_GRAFT_FILE=/dev/null" \
    check_s25_env "$TMP/s25_push.env" "rev-parse,symbolic-ref,rev-list,cat-file,ls-remote,push" ""
  check "s25c（幂等路径）：扫描、远端查询与分支登记的全部 git 调用仍带 GIT_NO_REPLACE_OBJECTS=1 GIT_NO_LAZY_FETCH=1 GIT_GRAFT_FILE=/dev/null" \
    check_s25_env "$TMP/s25_idem.env" "rev-parse,rev-list,symbolic-ref,cat-file,ls-remote" "push"
  # 25d：历史视图在脚本开头全局固定——前置检查与门禁阶段（最后一次 config 之前）的 git 调用与推送看到同一份历史
  check "s25d：前置与门禁阶段的全部 git 调用同样带三个固定对象变量（门禁与推送同一份历史视图）" \
    pinned_env "$TMP/s25_push.env" ""
else
  echo "SKIP - 场景 23: 当前 git 未对 GIT_GRAFT_FILE=/dev/null 打印 grafts 过时提示（控制探针 stderr=${PROBE_LINES} 行），跳过 grafts 回归断言"
fi

echo "== 场景 24: --publish 从构建走到发布（接线 + 同一事件流里的顺序） =="
make_sb s24; fake_reset; fake_clear_env; make_build_sb s24
rb "$TMP/s24" "$TMP/s24.log" --publish; RC=$?
check "--publish 构建后确实走到发布：退出码 0" test "$RC" -eq 0
check "输出『发版完成』（不是只构建归档的提示）" grep -q "发版完成" "$TMP/s24.log"
check "同一事件流里的顺序：构建 → 推 tag → 推分支 → 建 release → 上传" order_is "$FAKE_DIR/events.log" "${ORDER_PATS[@]}"
check "构建产物已归档并打 tag" bash -c 'test -s "$1/release/$2" && git -C "$1" rev-parse -q --verify "refs/tags/$3" > /dev/null' _ "$TMP/s24" "$APKN" "$TAGV"
check "上传到 GitHub 的就是归档的那份 APK" test "$(sha256sum "$FAKE_DIR/blobs/$APKN" | awk '{print $1}')" == "$(sha256sum "$TMP/s24/release/$APKN" | awk '{print $1}')"

echo "== 场景 24b: 脚本变异验证（证明接线与顺序断言能检出弱实现） =="
# 变异 W：--publish 构建后不再调用发布步骤（接线被砍，构建归档照常成功）
make_sb s24w; fake_reset; fake_clear_env; make_build_sb s24w
sed 's/^if (( PUBLISH )); then$/if (( 0 )); then  # MUTANT: 发布接线被砍/' "$TMP/s24w/scripts/release_build.sh" > "$TMP/s24w/scripts/release_build.sh.mut" \
  && mv "$TMP/s24w/scripts/release_build.sh.mut" "$TMP/s24w/scripts/release_build.sh"
cmp -s -- "$HERE/release_build.sh" "$TMP/s24w/scripts/release_build.sh" && { echo "test-setup: 变异 W 没有生效"; exit 2; }
sb_commit "$TMP/s24w" commit -qam mutant   # 变异后的脚本要进提交，否则过不了干净树门禁
rb "$TMP/s24w" "$TMP/s24w.log" --publish; RC=$?
check "变异W（砍掉 --publish 的发布调用）：构建归档仍成功（退出码 0）" test "$RC" -eq 0
check "变异W 被检出：顺序断言失败（没有任何推送）" order_broken "$FAKE_DIR/events.log" "${ORDER_PATS[@]}"
check "变异W 确实一次都没推" bash -c '! grep -q "git push" "$1"' _ "$FAKE_DIR/events.log"
# 变异 O：分支 push 挪到 release 查询/创建之后（其余步骤不变，功能上仍全部完成）
make_sb s24o; fake_reset; fake_clear_env
python3 - "$TMP/s24o/scripts/release_build.sh" <<'PYMUT'
import sys
p = sys.argv[1]; s = open(p, encoding="utf-8").read()
a = s.index("  if (( PUSH_BRANCH )); then\n    # 幂等重跑")
b = s.index("\n  fi\n", a) + len("\n  fi\n")
block = s[a:b]; s = s[:a] + s[b:]
c = s.index("  # ④ 对账")
s = s[:c] + block + "\n" + s[c:]
open(p, "w", encoding="utf-8").write(s)
PYMUT
cmp -s -- "$HERE/release_build.sh" "$TMP/s24o/scripts/release_build.sh" && { echo "test-setup: 变异 O 没有生效"; exit 2; }
sb_commit "$TMP/s24o" commit -qam mutant
rb "$TMP/s24o" "$TMP/s24o.log" --publish-only; RC=$?
check "变异O（分支 push 挪到建 release 之后）：其余步骤照常完成（退出码 0）" test "$RC" -eq 0
check "变异O 确实推了 tag 与分支两次" test "$(grep -c 'git push' "$FAKE_DIR/events.log")" -eq 2
check "变异O 被检出：顺序断言失败（推分支晚于建 release）" order_broken "$FAKE_DIR/events.log" "${ORDER_PATS[@]:1}"
# 反向锚点：真实脚本在同一断言下成立
make_sb s24r; fake_reset; fake_clear_env
rb "$TMP/s24r" "$TMP/s24r.log" --publish-only; RC=$?
check "真实脚本：退出码 0 且顺序断言成立" bash -c 'test "$1" -eq 0' _ "$RC" && order_is "$FAKE_DIR/events.log" "${ORDER_PATS[@]:1}"

echo "== 场景 25: 宿主带着前导零的 GIT_CONFIG_COUNT（08）时追加命令级配置 =="
# git 按十进制读 GIT_CONFIG_COUNT（08 = 已有 8 对）；脚本的算术展开若把 08 当八进制，会以 1 退出（第三轮复捡出的回归）
make_sb s26; fake_reset; fake_clear_env
# git 要求 0..7 每一对都完整（中间缺键名会直接报错），0 / 1 两对沿用夹具自己的值
GIT_CONFIG_COUNT=08 GIT_CONFIG_KEY_2=x.k2 GIT_CONFIG_VALUE_2=v2 GIT_CONFIG_KEY_3=x.k3 GIT_CONFIG_VALUE_3=v3 \
  GIT_CONFIG_KEY_4=x.k4 GIT_CONFIG_VALUE_4=v4 GIT_CONFIG_KEY_5=x.k5 GIT_CONFIG_VALUE_5=v5 GIT_CONFIG_KEY_6=x.k6 GIT_CONFIG_VALUE_6=v6 \
  GIT_CONFIG_KEY_7=advice.detachedHead GIT_CONFIG_VALUE_7=false FAKE_GIT_ENV_LOG="$TMP/s26.env" FAKE_GIT_ENV_GCC=1 \
  rb "$TMP/s26" "$TMP/s26.log" --publish-only; RC=$?
check "GIT_CONFIG_COUNT=08 → 正常发布，退出码 0" test "$RC" -eq 0
check "子进程 git 看到 GIT_CONFIG_COUNT=9 且第 8 项是 advice.graftFileDeprecated（08 按十进制）" \
  awk -F'\t' '$5 != "9" || $6 != "advice.graftFileDeprecated" { bad = 1 } END { exit (bad || NR == 0) }' "$TMP/s26.env"


echo "== 场景 26: 失败诊断的四个来源都不回显服务端字段（熔断后 Astra 前提 2：统一日志出口） =="
# 第四轮复核证伪的入口：① urlsplit() 对畸形 netloc 抛的 ValueError 文本带着主机段；② 重定向目标的白名单
# 拒绝说明回显了主机；③ curl 的 stderr 原样进日志（-sS 下失败诊断带着本次请求的主机与 URL）；④ 下载失败的
# 诊断丢了 curl 退出码与 HTTP 码。合成的服务端标记一律以 MARKER 命名，日志里出现任何一个即失败。
no_mark() { ! grep -q -E 'MARKER|Traceback' -- "$1"; }      # no_mark <日志文件>
has_diag() { grep -q -E -- "$2" "$1"; }                    # has_diag <日志文件> <正则>（只读这一个文件：多写一个 -- 会连名为 -- 的文件一起读）

# ① 畸形资产 URL：主机段带全角 '@'（ASCII '@' 检查拦不住），urlsplit 做 NFKC 归一化时抛 ValueError
make_sb s26a; fake_reset; fake_clear_env
FAKE_GH_BAD_URL=nfkc rb "$TMP/s26a" "$TMP/s26a.log" --publish-only; RC=$?
check "① 畸形资产 URL → 退出码 1" test "$RC" -eq 1
check "① 日志点名资产 URL 校验失败" has_diag "$TMP/s26a.log" "资产 URL 校验失败"
check "① 日志没有异常文本里的主机标记，也没有 Traceback" no_mark "$TMP/s26a.log"

# ② 重定向目标落在白名单外的主机：拒绝说明只说「不在白名单」
make_sb s26b; fake_reset; fake_clear_env
FAKE_GH_REDIR_HOST=REDIR-MARKER-5d2e.example.org rb "$TMP/s26b" "$TMP/s26b.log" --publish-only; RC=$?
check "② 重定向到白名单外主机 → 退出码 1" test "$RC" -eq 1
check "② 日志点名重定向目标未通过白名单校验" grep -qF "未通过 https+主机白名单校验" "$TMP/s26b.log"
check "② 日志不含重定向主机标记" no_mark "$TMP/s26b.log"

# ③④ 下载首跳连接失败：curl 退出码 6，stderr 里带着主机与整条 URL；-w 的结果在连接失败时是 000
make_sb s26c; fake_reset; fake_clear_env
FAKE_GH_CURL_RC=download FAKE_GH_CURL_STDERR=1 FAKE_GH_CURL_W000=1 rb "$TMP/s26c" "$TMP/s26c.log" --publish-only; RC=$?
check "③ 下载首跳 curl 失败 → 退出码 1" test "$RC" -eq 1
check "④ 首跳诊断给出阶段、curl 退出码与 HTTP 000" bash -c 'grep -q "阶段: 资产下载首跳" "$1" && grep -q "curl rc=6" "$1" && grep -q "HTTP 000" "$1"' _ "$TMP/s26c.log"
check "③ curl 的 stderr 没有原样进日志" no_mark "$TMP/s26c.log"
check "③ 这一轮没有第二跳请求" no_sum "github-production-release-asset"

# ③④ 下载第二跳连接失败（最靠近成功的一步：tag 已推、release 已建、资产已上传）
make_sb s26d; fake_reset; fake_clear_env
FAKE_GH_CURL_RC=download2 FAKE_GH_CURL_STDERR=1 FAKE_GH_CURL_W000=1 rb "$TMP/s26d" "$TMP/s26d.log" --publish-only; RC=$?
check "③ 下载第二跳 curl 失败 → 退出码 1" test "$RC" -eq 1
check "④ 第二跳诊断给出阶段、curl 退出码与 HTTP 000" bash -c 'grep -q "阶段: 资产下载第二跳" "$1" && grep -q "curl rc=6" "$1" && grep -q "HTTP 000" "$1"' _ "$TMP/s26d.log"
check "③ curl 的 stderr（含第二跳的整条 URL）没有进日志" no_mark "$TMP/s26d.log"
check "失败发生在上传之后（tag 已推、资产已上传，不回滚）" bash -c 'grep -q "git push" "$1" && grep -q "POST uploads.github.com" "$1"' _ "$FAKE_DIR/events.log"
check "提示用 --publish-only 重跑" has_diag "$TMP/s26d.log" "--publish-only"

# ③ 资产表查询连接失败：原有的退出码 / HTTP 诊断保持，另加 curl 的 stderr 不回显
make_sb s26e; fake_reset; fake_clear_env
FAKE_GH_CURL_RC=assets FAKE_GH_CURL_STDERR=1 rb "$TMP/s26e" "$TMP/s26e.log" --publish-only; RC=$?
check "③ 资产表查询 curl 失败 → 退出码 1" test "$RC" -eq 1
check "④ 诊断保持 curl 退出码 6 与 HTTP n/a" has_diag "$TMP/s26e.log" "资产表查询失败.*rc=6.*HTTP=n/a"
check "③ curl 的 stderr 没有进日志" no_mark "$TMP/s26e.log"

# 反向：重定向目标在白名单主机上、路径与 query 带标记——照常下载成功，日志只出现主机
make_sb s26f; fake_reset; fake_clear_env
FAKE_GH_REDIR_LOCATION="https://release-assets.githubusercontent.com/github-production-release-asset/PATH-MARKER-5d2e/$APKN?X-Amz-Signature=QUERY-MARKER-5d2e" \
  rb "$TMP/s26f" "$TMP/s26f.log" --publish-only; RC=$?
check "白名单主机上的重定向目标 → 退出码 0" test "$RC" -eq 0
check "日志记录了重定向一跳的主机" has_diag "$TMP/s26f.log" "资产下载重定向一跳 → release-assets.githubusercontent.com"
check "日志没有重定向目标的路径 / query 标记" no_mark "$TMP/s26f.log"

echo "== 场景 27: 全流程日志扫描（stdout 与 stderr 分开落盘）=="
# rb_split：两条流分开写（rb 是合并的）。夹具里所有服务端可控的字段同时带标记，失败落在最后一步（对账下载）：
# 从发布前检查到失败为止的全部输出里不得出现任何标记，也不得出现 Traceback。
rb_split() { # rb_split <SB> <stdout 文件> <stderr 文件> <release_build.sh 参数...>
  local SB=$1 so=$2 se=$3; shift 3
  : > "$FAKE_LOG"; : > "$FAKE_DIR/gitwire.log"; : > "$FAKE_DIR/events.log"
  ( cd "$SB" && env -u GIT_NO_REPLACE_OBJECTS -u GIT_NO_LAZY_FETCH -u GIT_GRAFT_FILE \
      GIT_CONFIG_NOSYSTEM=1 "GIT_CONFIG_GLOBAL=$SB/home/.gitconfig" \
      PATH="$SHIM:$SB/home/jdk/bin:$PATH" HOME="$SB/home" JAVA_HOME="$SB/home/jdk" \
      FAKE_GH_BARE="$SB-github.git" FAKE_REAL_GIT="$REAL_GIT" FAKE_REAL_MKTEMP="$REAL_MKTEMP" FAKE_REAL_AWK="$REAL_AWK" \
      DSH_KEYSTORE_PASSWORD=x DSH_KEY_PASSWORD=x AAPT_CODE=$FIXTURE_CODE AAPT_VNAME=$FIXTURE_NAME \
      timeout 120 bash scripts/release_build.sh 0.1.2 "$@" ) > "$so" 2> "$se"
}
make_sb s27; fake_reset; fake_clear_env
FAKE_GH_CURL_RC=download2 FAKE_GH_CURL_STDERR=1 FAKE_GH_CURL_W000=1 FAKE_GH_ERR_BODY=BODY-MARKER-5d2e \
FAKE_GH_REDIR_LOCATION="https://release-assets.githubusercontent.com/github-production-release-asset/PATH-MARKER-5d2e/$APKN?X-Amz-Signature=QUERY-MARKER-5d2e" \
  rb_split "$TMP/s27" "$TMP/s27.out" "$TMP/s27.err" --publish-only; RC=$?
check "全流程在最后一步失败 → 退出码 1" test "$RC" -eq 1
check "stdout 走完了发布前置检查（远端与凭据）" grep -q "GitHub 前置检查通过" "$TMP/s27.out"
check "stdout 没有任何标记与 Traceback" no_mark "$TMP/s27.out"
check "stderr 带着阶段、curl 退出码与 HTTP 000 的诊断" bash -c 'grep -q "阶段: 资产下载第二跳" "$1" && grep -q "curl rc=6" "$1" && grep -q "HTTP 000" "$1"' _ "$TMP/s27.err"
check "stderr 没有任何标记与 Traceback" no_mark "$TMP/s27.err"
check "失败诊断写在 stderr，stdout 只有进度行" bash -c 'grep -q "^FAIL" "$1" && ! grep -q "^FAIL" "$2"' _ "$TMP/s27.err" "$TMP/s27.out"
check "脚本的最后几行诊断在进程退出前已经落盘（出口进程排空）" grep -q "FATAL release_build: GitHub 发布步骤失败" "$TMP/s27.err"

echo "== 场景 28: GIT_CONFIG_* 成对配置不完整 / 超范围：第一条 git 命令之前就拒绝 =="
# 宿主的 GIT_CONFIG_COUNT 与实际存在的键值对不一致时，git 对所有子命令以 128 退出；旧版脚本会把它
# 说成「GitHub 远端不存在」或「不是 git 工作区」。现在只缺一半就在动 git 之前拒绝，并点名缺的那一项。
no_git_ran() { [[ ! -s "$1" ]]; }                              # no_git_ran <FAKE_GIT_ENV_LOG 文件>
make_sb s28a; fake_reset; fake_clear_env
GIT_CONFIG_COUNT=3 GIT_CONFIG_KEY_0=x.k0 GIT_CONFIG_VALUE_0=v0 GIT_CONFIG_KEY_1=x.k1 GIT_CONFIG_VALUE_1=v1 GIT_CONFIG_VALUE_2=v2 \
  FAKE_GIT_ENV_LOG="$TMP/s28a.env" rb "$TMP/s28a" "$TMP/s28a.log" --publish-only; RC=$?
check "缺 GIT_CONFIG_KEY_2 → 退出码 1" test "$RC" -eq 1
check "点名缺的键名" has_diag "$TMP/s28a.log" "GIT_CONFIG_KEY_2 未设置"
check "没有执行任何 git 命令（没有传输、没有查询远端）" no_git_ran "$TMP/s28a.env"
check "不再冒充「远端不存在」或「不是 git 工作区」" bash -c '! grep -q -E "远端.*不存在|不是 git 工作区" "$1"' _ "$TMP/s28a.log"
check "没有发任何请求" no_sum "."
make_sb s28b; fake_reset; fake_clear_env
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=x.k0 FAKE_GIT_ENV_LOG="$TMP/s28b.env" RB_ENVU=GIT_CONFIG_VALUE_0 \
  rb "$TMP/s28b" "$TMP/s28b.log" --publish-only; RC=$?
check "缺 GIT_CONFIG_VALUE_0 → 退出码 1" test "$RC" -eq 1
check "点名缺的值项" has_diag "$TMP/s28b.log" "GIT_CONFIG_VALUE_0 未设置"
check "没有执行任何 git 命令" no_git_ran "$TMP/s28b.env"
make_sb s28c; fake_reset; fake_clear_env
GIT_CONFIG_COUNT=99999999 FAKE_GIT_ENV_LOG="$TMP/s28c.env" rb "$TMP/s28c" "$TMP/s28c.log" --publish-only; RC=$?
check "GIT_CONFIG_COUNT 超出支持范围 → 退出码 1" test "$RC" -eq 1
check "点名超出支持范围（不算术展开：不溢出回绕成小数）" has_diag "$TMP/s28c.log" "GIT_CONFIG_COUNT=99999999 超出支持范围"
check "没有执行任何 git 命令" no_git_ran "$TMP/s28c.env"
make_sb s28d; fake_reset; fake_clear_env
GIT_CONFIG_COUNT=18446744073709551616 FAKE_GIT_ENV_LOG="$TMP/s28d.env" rb "$TMP/s28d" "$TMP/s28d.log" --publish-only; RC=$?
check "GIT_CONFIG_COUNT 超过 64 位 → 退出码 1" test "$RC" -eq 1
check "点名超出支持范围" has_diag "$TMP/s28d.log" "超出支持范围"
make_sb s28e; fake_reset; fake_clear_env
GIT_CONFIG_COUNT=-1 FAKE_GIT_ENV_LOG="$TMP/s28e.env" rb "$TMP/s28e" "$TMP/s28e.log" --publish-only; RC=$?
check "GIT_CONFIG_COUNT 不是十进制非负整数 → 退出码 1" test "$RC" -eq 1
check "点名不是十进制非负整数" has_diag "$TMP/s28e.log" "GIT_CONFIG_COUNT 不是十进制非负整数"
check "没有执行任何 git 命令" no_git_ran "$TMP/s28e.env"
# 合法形态照常发布：值为空的一对（git 允许）——08 按十进制是 8 对，追加的是第 8 对
make_sb s28f; fake_reset; fake_clear_env
GIT_CONFIG_COUNT=08 GIT_CONFIG_KEY_2=x.k2 GIT_CONFIG_VALUE_2=v2 GIT_CONFIG_KEY_3=x.k3 GIT_CONFIG_VALUE_3=v3 \
  GIT_CONFIG_KEY_4=x.k4 GIT_CONFIG_VALUE_4=v4 GIT_CONFIG_KEY_5=x.k5 GIT_CONFIG_VALUE_5=v5 GIT_CONFIG_KEY_6=x.k6 GIT_CONFIG_VALUE_6=v6 \
  GIT_CONFIG_KEY_7=advice.detachedHead GIT_CONFIG_VALUE_7= FAKE_GIT_ENV_LOG="$TMP/s28f.env" FAKE_GIT_ENV_GCC=1 \
  rb "$TMP/s28f" "$TMP/s28f.log" --publish-only; RC=$?
check "第 7 对的值为空 → 正常发布，退出码 0" test "$RC" -eq 0
check "子进程 git 看到 COUNT=9，追加的是第 8 对" \
  awk -F'\t' '$5 != "9" || $6 != "advice.graftFileDeprecated" { bad = 1 } END { exit (bad || NR == 0) }' "$TMP/s28f.env"
make_sb s28g; fake_reset; fake_clear_env
GIT_CONFIG_COUNT= rb "$TMP/s28g" "$TMP/s28g.log" --publish-only; RC=$?
check "GIT_CONFIG_COUNT 为空串 → 当作没有配置，正常发布" test "$RC" -eq 0

echo "== 场景 29: 「不是 git 工作区」只用于真的不在仓库里 =="
make_sb s29a; fake_reset; fake_clear_env
rm -rf -- "$TMP/s29a/.git"
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=x.k0 GIT_CONFIG_VALUE_0=v0 rb "$TMP/s29a" "$TMP/s29a.log" --allow-dirty; RC=$?
check "不在仓库里（带着合法的命令级配置）→ 退出码 1" test "$RC" -eq 1
check "仍报告不是 git 工作区" has_diag "$TMP/s29a.log" "不是 git 工作区"
make_sb s29b; fake_reset; fake_clear_env
echo 'this is not a config line' >> "$TMP/s29b/home/.gitconfig"      # 仓库在，但 git 自己读配置就出错
rb "$TMP/s29b" "$TMP/s29b.log" --allow-dirty; RC=$?
check "仓库在、git 配置损坏 → 退出码 1" test "$RC" -eq 1
check "报告 git 无法读取当前工作区，不冒充不是 git 工作区" bash -c 'grep -q "git 无法读取当前工作区" "$1" && ! grep -q "不是 git 工作区" "$1"' _ "$TMP/s29b.log"
check "退出码归一为 1（不泄漏 git 的 128）" test "$RC" -eq 1

echo "== 场景 30: git 网络命令与凭据助手的原始诊断不进日志 =="
# git / 远端 / 凭据助手的 stderr 可能夹带服务端文本、主机、账号（remote: …、helper 提示、进度行）。发版脚本把它们
# 整段写进一次性文件：失败只留阶段 / git 退出码 / 固定类别 / 远端消息行数，成功时也不继承 git 的进度输出。
ACCT=srv-acct-9Qx7; EVH=git.internal.example.org
gn_diag() { grep -qF "git 网络命令失败（阶段: $1；git rc=$2；类别: $3；远端消息 $4 行" "$5"; }   # gn_diag <阶段> <rc> <类别> <行数> <日志>
no_raw() { ! grep -q -F -e "remote:" -e "$ACCT" -e "$EVH" -e "could not read" -e "[new tag]" "$1"; }   # no_raw <日志>
# rc_no_raw <退出码> <期望> <日志>：退出码与「原文不进日志」记成同一条受计数的断言（写成 `check … test … && no_raw` 的话，
# && 之后的 no_raw 在 check 返回之后才跑，结果不计入失败数）
rc_no_raw() { [[ "$1" -eq "$2" ]] && no_raw "$3"; }
push_fail="To https://github.com/mfreceiver/alpha-gps.git"$'\n'"remote: Permission to mfreceiver/alpha-gps.git denied to $ACCT."$'\n'"fatal: unable to access 'https://$EVH/repos/x/y.git/': The requested URL returned error: 403"
make_sb s30a; fake_reset; fake_clear_env
FAKE_GIT_FAIL_SUB=push FAKE_GIT_FAIL_STDERR=$push_fail rb "$TMP/s30a" "$TMP/s30a.log" --publish-only; RC=$?
check "push 失败（认证/权限）：退出码 1" test "$RC" -eq 1
check "push 失败：日志不含 remote: 文本 / 账号 / 诱饵主机（stdout+stderr）" no_raw "$TMP/s30a.log"
check "push 失败：只留阶段 / git 退出码 / 固定类别 / 远端消息行数" gn_diag "推 tag" 42 "认证/权限被拒" 1 "$TMP/s30a.log"
check "push 失败：脚本自己的失败说明仍在" grep -q "FAIL git push github $TAGV 失败" "$TMP/s30a.log"
check "push 失败：零 API 请求、未上传（GitHub 步骤在推送处中止）" test ! -s "$FAKE_LOG" -a ! -e "$FAKE_DIR/blobs/$APKN"
net_fail="fatal: unable to access 'https://$EVH/repos/x/y.git/': Could not resolve host: $EVH"
make_sb s30b; fake_reset; fake_clear_env
FAKE_GIT_FAIL_SUB=push FAKE_GIT_FAIL_STDERR=$net_fail rb "$TMP/s30b" "$TMP/s30b.log" --publish-only; RC=$?
check "push 失败（解析不了主机）：退出码 1，原文不进日志" rc_no_raw "$RC" 1 "$TMP/s30b.log"
check "push 失败（解析不了主机）：类别 网络/连接失败，远端消息 0 行" gn_diag "推 tag" 42 "网络/连接失败" 0 "$TMP/s30b.log"
rej_fail="To https://github.com/mfreceiver/alpha-gps.git"$'\n'" ! [remote rejected] $TAGV -> $TAGV (protected tag"$'\n'"remote: error: GH008: block"$'\n'"error: failed to push some refs to 'https://$EVH/x.git'"
make_sb s30c; fake_reset; fake_clear_env
FAKE_GIT_FAIL_SUB=push FAKE_GIT_FAIL_STDERR=$rej_fail rb "$TMP/s30c" "$TMP/s30c.log" --publish-only; RC=$?
check "push 失败（远端拒绝）：退出码 1，原文不进日志" rc_no_raw "$RC" 1 "$TMP/s30c.log"
check "push 失败（远端拒绝）：类别 远端拒绝，远端消息 1 行" gn_diag "推 tag" 42 "远端拒绝（非快进或受保护）" 1 "$TMP/s30c.log"
odd_fail="fatal: weird thing happened near https://$EVH/zzz"$'\n'"remote: a"$'\n'"remote: b"
make_sb s30d; fake_reset; fake_clear_env
FAKE_GIT_FAIL_SUB=push FAKE_GIT_FAIL_STDERR=$odd_fail rb "$TMP/s30d" "$TMP/s30d.log" --publish-only; RC=$?
check "push 失败（类别未知）：退出码 1，原文不进日志" rc_no_raw "$RC" 1 "$TMP/s30d.log"
check "push 失败（类别未知）：类别 其它，远端消息 2 行" gn_diag "推 tag" 42 "其它" 2 "$TMP/s30d.log"
push_ok="To https://github.com/mfreceiver/alpha-gps.git"$'\n'" * [new tag]         $TAGV -> $TAGV"$'\n'"remote: Support for password authentication was removed on August 13, 2021."$'\n'"remote: hello $ACCT"
make_sb s30e; fake_reset; fake_clear_env
FAKE_GIT_PUSH_STDERR=$push_ok rb "$TMP/s30e" "$TMP/s30e.log" --publish-only; RC=$?
check "push 成功：退出码 0，git 的进度与 remote: 文本不进日志" rc_no_raw "$RC" 0 "$TMP/s30e.log"
check "push 成功：推送确实发生、资产已上传（断言不是因为没走到推送）" bash -c 'grep -q "git push $2" "$1/events.log" && test -s "$1/blobs/$3"' _ "$FAKE_DIR" "$CANON" "$APKN"
# 版本唯一性的远端 tag 查询（构建 + tag 模式）：ls-remote 的 stderr 同样不继承
lsr_fail="remote: GH008: whisper $ACCT"$'\n'"fatal: unable to access 'https://$EVH/x.git/': The requested URL returned error: 503"
make_sb s30f; fake_reset; fake_clear_env; make_build_sb s30f
FAKE_GIT_FAIL_SUB=ls-remote FAKE_GIT_FAIL_STDERR=$lsr_fail rb "$TMP/s30f" "$TMP/s30f.log"; RC=$?
check "构建 + tag 模式查询远端 tag 失败：退出码 1，原文不进日志" rc_no_raw "$RC" 1 "$TMP/s30f.log"
check "查询远端 tag 失败：固定说明 + 类别 网络/连接失败 + 远端消息 1 行" bash -c 'grep -q "FAIL 查询远端 tag 失败（网络/权限），fail-closed 拒绝发版" "$1" && grep -qF "阶段: 版本唯一性：查询远端 tag；git rc=42；类别: 网络/连接失败；远端消息 1 行" "$1"' _ "$TMP/s30f.log"
check "查询远端 tag 失败：没有构建、零 API 请求" bash -c '! grep -q gradlew "$1/events.log" && [[ ! -s "$2" ]]' _ "$FAKE_DIR" "$FAKE_LOG"
# ls-remote 成功时 git / 远端写到 stderr 的诊断：不参与引用解析（形似引用记录也一样），也不进日志
make_sb s30h; fake_reset; fake_clear_env
# 分支查询的 stderr 是一条形似分支的引用记录（oid 取当前分支的真实值）：参与解析就会误判「远端分支已同 commit」而不推送；
# tag 查询的 stderr 是一条带标记、形似 tag 的引用记录：并进解析输入会把标记行当成远端 tag，直接进日志则会泄漏
FAKE_GIT_LSREMOTE_STDERR="$(git -C "$TMP/s30h" rev-parse HEAD)	refs/heads/main" \
  FAKE_GIT_LSREMOTE_STDERR_TAG="MARKER-LSREMOTE-5e1	refs/tags/$TAGV" rb "$TMP/s30h" "$TMP/s30h.log" --publish-only; RC=$?
check "ls-remote 的 stderr 形似引用记录：不参与解析，发布成功（退出码 0）" test "$RC" -eq 0
check "ls-remote 的 stderr 诊断不进日志" bash -c '! grep -q MARKER-LSREMOTE "$1"' _ "$TMP/s30h.log"
check "ls-remote 的 stderr 确实落进一次性文件（两次查询各 1 行，说明里只有行数）" bash -c '[[ "$(grep -c "^>>> git 网络查询成功（阶段: .*；git 的 stderr 1 行已落一次性文件，不回显）$" "$1")" -eq 2 ]]' _ "$TMP/s30h.log"
# 变异：gh_git_query 把 git 的 stderr 丢到 /dev/null → 落盘行数变 0（上面的断言在代码明显有错时会红）
make_sb s30i; fake_reset; fake_clear_env
python3 - "$TMP/s30i/scripts/release_build.sh" <<'PYM'
import sys
p = sys.argv[1]; s = open(p, encoding="utf-8").read()
a = '2> "$out.stderr"; } || rc=$?'                      # gh_git_query 里的落盘重定向（恰好一处）
assert s.count(a) == 1
open(p, "w", encoding="utf-8").write(s.replace(a, "2> /dev/null; } || rc=$?"))
PYM
check "变异H 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/s30i/scripts/release_build.sh"
retag "$TMP/s30i"
FAKE_GIT_LSREMOTE_STDERR="$(git -C "$TMP/s30i" rev-parse HEAD)	refs/heads/main" \
  FAKE_GIT_LSREMOTE_STDERR_TAG="MARKER-LSREMOTE-5e1	refs/tags/$TAGV" rb "$TMP/s30i" "$TMP/s30i.log" --publish-only; RC=$?
check "变异H（查询的 stderr 被丢弃）：发布照常成功，但落盘行数不再是 1" bash -c '[[ "$1" -eq 0 && "$(grep -c "git 的 stderr 1 行已落一次性文件" "$2")" -eq 0 ]]' _ "$RC" "$TMP/s30i.log"
check "tag 与分支都按正常流程推送" bash -c '[[ "$(grep -c "^git push " "$1/events.log")" -eq 2 ]]' _ "$FAKE_DIR"
# 凭据助手：credential fill 失败时 git / 助手的 stderr 不进日志（固定说明仍在）
make_sb s30g; fake_reset; fake_clear_env
FAKE_GIT_CRED_FAIL=$ACCT rb "$TMP/s30g" "$TMP/s30g.log" --publish-only; RC=$?
check "credential fill 失败：退出码 1，零 API 请求、零传输" test "$RC" -eq 1 -a ! -s "$FAKE_LOG" && no_gh_transport
check "credential fill 失败：助手提示（账号、tty 行）不进日志，固定说明仍在" bash -c 'no_raw() { ! grep -q -F -e "$2" -e "could not read" -e "pass show" "$1"; }; no_raw "$1" "$2" && grep -q "FAIL GitHub 凭据缺失/超时" "$1" && grep -qF "git 与凭据助手的原始输出不回显" "$1"' _ "$TMP/s30g.log" "$ACCT"
# 变异：gh_git_net 改回继承 git 的 stderr（> "$out" 2>&1 → 2>&1）→ 诱饵出现在日志里（断言能检出）
make_sb s30m; fake_reset; fake_clear_env
sed -i 's|{ timeout "$secs" git "$@" > "$out" 2>\&1; } \|\| rc=$?|{ timeout "$secs" git "$@" 2>\&1; } \|\| rc=$?|' "$TMP/s30m/scripts/release_build.sh"
check "变异G 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/s30m/scripts/release_build.sh"
retag "$TMP/s30m"
FAKE_GIT_FAIL_SUB=push FAKE_GIT_FAIL_STDERR=$push_fail rb "$TMP/s30m" "$TMP/s30m.log" --publish-only; RC=$?
# 三项分开查：`grep -e A -e B -e C` 任一命中就算过的话，少了一项也看不出来
check "变异G（git 网络命令的 stderr 重新继承）：远端文本出现在日志里" grep -q -F "remote:" "$TMP/s30m.log"
check "变异G：账号出现在日志里" grep -q -F "$ACCT" "$TMP/s30m.log"
check "变异G：诱饵主机出现在日志里" grep -q -F "$EVH" "$TMP/s30m.log"
# 变异：credential fill 重新继承 stderr（去掉 2> "$tmp"）→ 助手提示出现在日志里
make_sb s30n; fake_reset; fake_clear_env
sed -i 's#| timeout 15 git credential fill 2> "$tmp" )"#| timeout 15 git credential fill )"#' "$TMP/s30n/scripts/release_build.sh"
check "变异H 前置：sed 确实改动了脚本" bash -c '! diff -q "$1" "$2" >/dev/null' _ "$HERE/release_build.sh" "$TMP/s30n/scripts/release_build.sh"
retag "$TMP/s30n"
FAKE_GIT_CRED_FAIL=$ACCT rb "$TMP/s30n" "$TMP/s30n.log" --publish-only; RC=$?
check "变异H（credential fill 重新继承 stderr）：助手提示出现在日志里（用例能检出）" grep -q "pass show github.com/$ACCT" "$TMP/s30n.log"
unset ACCT EVH

echo "== 场景 31: 复用已有 release 的进度不回显服务端的 release ID（先输出进度、随后才失败的整次运行也在扫描之内） =="
# release ID 是合法的响应字段，曾经经脚本自己的 stdout（不是 stderr，出口管不到）进入失败运行的日志。
# 远端已有同 tag 的 release（合成的大号 ID 当标记）→ 复用 → 资产表查询失败：进度与失败说明都不留 ID
make_sb s31; fake_reset; fake_clear_env
python3 - "$FAKE_DIR/state.json" <<'PY'
import json, sys
json.dump({"gh": {"id": 693418270563, "tag": "v0.1.2", "assets": []}}, open(sys.argv[1], "w"))
PY
FAKE_GH_CURL_RC=assets rb "$TMP/s31" "$TMP/s31.log" --publish-only; RC=$?
check "复用路径上资产表查询失败：退出码 1" test "$RC" -eq 1
check "进度说明是「已有 release → 复用」" grep -q "已有 tag $TAGV 的 release → 复用" "$TMP/s31.log"
check "进度与失败说明都不含 release ID（stdout+stderr；「id=」字样也不出现）" bash -c '! grep -q -e "$2" -e "id=" "$1"' _ "$TMP/s31.log" 693418270563
check "失败说明带阶段与 curl 退出码（HTTP n/a）" has_diag "$TMP/s31.log" "资产表查询失败.*rc=6.*HTTP=n/a"
check "没有上传、没有改动远端 release 的资产表" bash -c '! grep -q "uploads.github.com" "$1" && test ! -e "$2/blobs/$3"' _ "$FAKE_LOG" "$FAKE_DIR" "$APKN"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
# 兜底核对（见文件头注释）：先恢复原 stderr，再扫描自身 stderr 镜像（此时扫描不会被本脚本的
# xtrace 写入镜像文件污染）。grep 退出码只允许 0/1：>=2 是读取失败，fail-closed。
exec 2>&3
SHELL_ERR=$(grep -Ec 'bad substitution|unbound variable|syntax error|division by 0|bad array subscript' "$SELF_STDERR"); SHELL_RC=$?
if [[ "$SHELL_RC" -ge 2 ]]; then
  echo "FATAL: 无法读取自身 stderr 镜像 $SELF_STDERR（grep rc=$SHELL_RC）" >&2
  exit 1
fi
if [[ "$SHELL_ERR" -ne 0 ]]; then
  echo "FATAL: 自身 stderr 出现 $SHELL_ERR 处 shell 展开错误（bad substitution/unbound/syntax），断言计数不可信" >&2
  exit 1
fi
[[ "$FAILED" -eq 0 ]]
