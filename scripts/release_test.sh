#!/usr/bin/env bash
# 发版脚本离线自测（无网络、沙箱 git + 本地 bare + fake curl/git）：
#   1. --publish-only 全链成功（推 tag+分支、建 release、上传、下载对账）+ 幂等重跑
#   2. GitHub 远端缺失或非规范公开地址 → 退出码 1，零传输零请求
#   3. 工作树不干净且无 --allow-dirty → 退出码 1，不构建
#   4. versionCode 未递增或非 canonical 正整数 → 拒绝
#   5. 指纹扫描命中 → 不推送、不建 release，远端保持原样
#   6. 远端同名 tag 指向不同提交 → 拒绝移动；构建模式下远端已有同名 tag → 构建前拒绝
#      （含对照：stderr 有干扰行、stdout 为空 → 视为不存在；查询失败 → 退出码 1）
#   7. 口令与假 token 不进 stdout/stderr（含 bash -x），也不进任何 curl 参数
#   8. 发布 APK 只含 arm64-v8a（release_assert_apk.sh 一正一反）
#   9. 版本注入：成功改写并还原；失败不留半截改动
#  10. release.local.env：远端名、keystore/alias 覆盖键的白名单校验
#  11. git 网络命令或凭据助手失败 → 退出码 1，日志只有固定说明，不回显原始输出
#  12. 下载重定向到非白名单主机 / 第二跳仍重定向 / API 错误体不回显 / 同名不同 sha 资产 /
#      HEAD 领先 tag：只改 scripts/ 放行，「加了又删」scripts/ 外的文件拒绝
#  13. 指纹扫描器（合成 token、绝对路径、字节码路径）与 rl_log_filter 打码
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
source "$HERE/release_test_pass_stub.sh"
sb_git_hermetic
# shellcheck source=release_lib.sh
source "$HERE/release_lib.sh"

TMP=$(mktemp -d) || { echo "release_test: 无法创建临时目录（mktemp -d 失败），中止" >&2; exit 2; }
SELF_STDERR=$TMP/self_stderr.log
exec 3>&2 2>"$SELF_STDERR"
trap 'cat -- "$SELF_STDERR" >&3 2>/dev/null || true; rm -rf -- "$TMP"' EXIT

PASS=0; FAILED=0
check() {
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

unset ALPHAGPS_GITHUB_REMOTE ALPHAGPS_FINGERPRINTS_FILE ALPHAGPS_SIGNING_KEYSTORE ALPHAGPS_SIGNING_ALIAS

# ── fake curl / fake git（夹具从原 release_github_test.sh 精简搬入）────────────
SHIM=$TMP/shim; mkdir -p "$SHIM"
cat > "$SHIM/curl" <<'PYEOF'
#!/usr/bin/env python3
import hashlib, json, os, re, sys
from urllib.parse import urlsplit, parse_qs

D, LOG = os.environ["FAKE_DIR"], os.environ["FAKE_LOG"]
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
cfg = sys.stdin.read() if o.get("-K") == ["-"] else ""
state = json.load(open(ST)) if os.path.exists(ST) else {}
state.setdefault("gh", None)
method = (o.get("-X") or [None])[-1] or ("POST" if ({"-d", "--data-binary", "-F"} & set(o)) else "GET")

def log(u, m):
    uu = urlsplit(u)
    with open(LOG, "a") as f:
        f.write(json.dumps({"method": m, "url": u, "auth": "Authorization: Bearer" in cfg}) + "\n")
    with open(os.path.join(D, "events.log"), "a") as f:
        f.write("curl %s %s%s\n" % (m, uu.netloc, uu.path))

def body_path():
    for v in o.get("--data-binary", []):
        mm = re.search(r"@(.+)$", v)
        if mm:
            return mm.group(1)
    return None

def body_file():
    for v in o.get("-d", []):
        if v.startswith("@"):
            return v[1:]
    raise SystemExit("no body")

def grel(r):
    out = [{"name": a["name"], "size": a["size"], "state": a.get("state", "uploaded"),
            "digest": "sha256:" + a["sha"],
            "browser_download_url": "https://github.com/mfreceiver/alpha-gps/releases/download/%s/%s" % (r["tag"], a["name"])}
           for a in r["assets"]]
    return {"id": r["id"], "tag_name": r["tag"], "assets": out}

def handle(u, m):
    sp = urlsplit(u); host, path, q = sp.netloc, sp.path, parse_qs(sp.query)
    GH = "/repos/mfreceiver/alpha-gps"
    if host == "api.github.com" and m == "GET" and os.environ.get("FAKE_GH_API_ERROR"):
        return 500, {}, ("SERVER-ONLY " + os.environ["FAKE_GH_API_ERROR"]).encode()
    if host == "api.github.com":
        if re.fullmatch(GH + r"/releases/tags/(.+)", path) and m == "GET":
            r = state["gh"]
            return (200, {}, json.dumps(grel(r)).encode()) if r else (404, {}, b'{"message":"Not Found"}')
        if path == GH + "/releases" and m == "POST":
            payload = json.loads(open(body_file(), "rb").read())
            state["gh"] = {"id": 21, "tag": payload["tag_name"], "body": payload["body"], "assets": []}
            return 201, {}, json.dumps(grel(state["gh"])).encode()
        mm = re.fullmatch(GH + r"/releases/(\d+)", path)
        if mm and m == "GET" and state.get("gh") and int(mm.group(1)) == state["gh"]["id"]:
            return 200, {}, json.dumps(grel(state["gh"])).encode()
    if host == "uploads.github.com":
        mm = re.fullmatch(GH + r"/releases/(\d+)/assets", path)
        if mm and m == "POST" and state.get("gh") and int(mm.group(1)) == state["gh"]["id"]:
            data = open(body_path(), "rb").read(); name = q["name"][0]
            os.makedirs(os.path.join(D, "blobs"), exist_ok=True)
            open(os.path.join(D, "blobs", name), "wb").write(data)
            state["gh"]["assets"].append({"name": name, "size": len(data), "sha": hashlib.sha256(data).hexdigest(), "state": "uploaded"})
            return 201, {}, b"{}"
    if host == "github.com":
        mm = re.fullmatch(r"/mfreceiver/alpha-gps/releases/download/([^/]+)/([^/]+)", path)
        if mm:
            if os.environ.get("FAKE_GH_REDIRECT"):
                return 302, {"location": "https://%s/%s" % (os.environ["FAKE_GH_REDIRECT"], mm.group(2))}, b""
            return 302, {"location": "https://release-assets.githubusercontent.com/github-production-release-asset/1/%s?X-Amz-Signature=zzz" % mm.group(2)}, b""
    if path.startswith("/github-production-release-asset/"):
        if os.environ.get("FAKE_GH_HOP2"):
            return 302, {"location": "https://release-assets.githubusercontent.com/again"}, b""
        p = os.path.join(D, "blobs", path.rsplit("/", 1)[1])
        return (200, {}, open(p, "rb").read()) if os.path.exists(p) else (404, {}, b"")
    return 599, {}, b"UNHANDLED " + u.encode()

log(url, method)
code, hdrs, body = handle(url, method)
json.dump(state, open(ST, "w"))
if "-D" in o:
    with open(o["-D"][-1], "wb") as f:
        f.write(("HTTP/2 %d \r\n" % code + "".join("%s: %s\r\n" % kv for kv in hdrs.items()) + "\r\n").encode())
out = (o.get("-o") or [None])[-1]
if out and out != "/dev/null":
    open(out, "wb").write(body)
if "-w" in o and "%{http_code}" in o["-w"][-1]:
    sys.stdout.write(str(code))
sys.exit(0 if code != 599 else 6)
PYEOF
chmod +x "$SHIM/curl"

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
        echo "git $sub $dest ${args[di+1]:-}" >> "$FAKE_DIR/events.log"
        args[di]=${FAKE_GH_BARE:?}
      else
        case "$dest" in
          github|gh|*://*|*@*) echo "BLOCKED $sub dest=$dest" >> "$FAKE_DIR/gitwire.log"
                               echo "fake git: 拒绝非钉定/网络传输目的地: $dest" >&2; exit 97 ;;
        esac
      fi
    fi ;;
esac
if [[ -n "${FAKE_GIT_FAIL_SUB:-}" && "$sub" == "$FAKE_GIT_FAIL_SUB" ]]; then
  [[ -z "${FAKE_GIT_FAIL_STDERR:-}" ]] || printf '%s\n' "$FAKE_GIT_FAIL_STDERR" >&2
  exit 42
fi
if [[ "$sub" == credential && -n "${FAKE_GIT_CRED_FAIL:-}" ]]; then
  printf '%s\n' "fatal: could not read Password" "helper: pass show github.com/${FAKE_GIT_CRED_FAIL}: decryption failed" >&2
  exit 128
fi
if [[ -z "${FAKE_GIT_LSREMOTE_STDERR_TAG:-}" ]]; then exec "$real" "${args[@]}"; fi
"$real" "${args[@]}"; rc=$?
if (( rc == 0 )) && [[ "$sub" == ls-remote && " ${args[*]} " == *" --tags "* ]]; then
  printf '%s\n' "$FAKE_GIT_LSREMOTE_STDERR_TAG" >&2
fi
exit "$rc"
GITSHIM
chmod +x "$SHIM/git"
REAL_GIT=$(command -v git)

# ── 沙箱助手 ────────────────────────────────────────────────────────────────
FIXTURE_CODE=3; FIXTURE_NAME=0.1.2; TAGV=v0.1.2; APKN=alpha-gps-0.1.2.apk
GH_TOKEN_VALUE="ghp_""FAKEtoken123"
CR=assets/composeResources/cameragps.sharednew.generated.resources
PIN=$(sed -nE 's/^PINNED_CERT_SHA256="([0-9a-fA-F]+)"$/\1/p' "$HERE/release_build.sh")
[[ ${#PIN} -eq 64 ]] || { echo "test-setup: 无法提取 PINNED_CERT_SHA256" >&2; exit 2; }

mkapk() { # mkapk <路径> [额外条目...]
  python3 - "$1" "$CR" "${@:2}" <<'PY'
import sys, zipfile
out, cr, extra = sys.argv[1], sys.argv[2], sys.argv[3:]
with zipfile.ZipFile(out, "w") as z:
    z.writestr("AndroidManifest.xml", "")
    z.writestr("lib/arm64-v8a/libsqliteJni.so", b"\x7fELF")
    z.writestr(f"{cr}/values/strings.cvr", b"en")
    z.writestr(f"{cr}/values-zh-rCN/strings.cvr", b"zh")
    for e in extra:
        z.writestr(e, b"\x7fELF")
PY
}

make_sb() {
  local SB=$TMP/$1 sha_col
  [[ -d "$TMP" && "$SB" == "$TMP/"?* ]] || { echo "test-setup: 沙箱目录不在夹具根之下，中止" >&2; exit 2; }
  rm -rf -- "$SB" "$SB-github.git"
  mkdir -p "$SB/scripts" "$SB/app" "$SB/home/jdk/bin" "$SB/home/.gradle" "$SB/home/.config/alphagps/signing" \
           "$SB/sdk/build-tools/33.0.0" "$SB/release" "$SB/release-notes"
  cp -- "$HERE/release_build.sh" "$HERE/release_version_inject.sh" "$HERE/release_lib.sh" \
        "$HERE/release_assert_apk.sh" "$HERE/release_fingerprint_scan.py" "$SB/scripts/"
  printf '%s\n' '修复相机连接后的位置同步。' > "$SB/release-notes/v0.1.2.md"
  printf '/home/\n/scripts/release.fingerprints\n' > "$SB/.gitignore"
  printf 'org.gradle.jvmargs=-Xmx1m\nalphagps.versionCode=%s\n' "$FIXTURE_CODE" > "$SB/gradle.properties"
  printf '        applicationId = "cn.vectory.alphagps"\n        versionName = "%s"\n' "$FIXTURE_NAME" > "$SB/app/build.gradle.kts"
  printf '#!/usr/bin/env bash\nexit 0\n' > "$SB/home/jdk/bin/java"; chmod +x "$SB/home/jdk/bin/java"
  sha_col=$(sed 's/../&:/g; s/:$//' <<<"$PIN")
  printf '#!/usr/bin/env bash\nif [[ "${1:-}" == -list ]]; then printf "  SHA256: %%s\\n" "%s"; exit 0; fi\nexit 1\n' \
    "$sha_col" > "$SB/home/jdk/bin/keytool"; chmod +x "$SB/home/jdk/bin/keytool"
  printf '#!/usr/bin/env bash\nif [[ "${1:-} ${2:-}" == "verify --print-certs" ]]; then printf "Signer #1 certificate DN: CN=release\\nSigner #1 certificate SHA-256 digest: %s\\n" "%s"; exit 0; fi\n[[ "${1:-}" == verify ]] && exit 0\nexit 1\n' \
    "$PIN" > "$SB/sdk/build-tools/33.0.0/apksigner"; chmod +x "$SB/sdk/build-tools/33.0.0/apksigner"
  printf '#!/usr/bin/env bash\nif [[ "${1:-} ${2:-}" == "dump badging" ]]; then printf "package: name=\x27cn.vectory.alphagps\x27 versionCode=\x27%%s\x27 versionName=\x27v%%s\x27\\nuses-permission: name=\x27android.permission.INTERNET\x27\\n" "${AAPT_CODE:?}" "${AAPT_VNAME:?}"; fi\nexit 0\n' \
    > "$SB/sdk/build-tools/33.0.0/aapt"; chmod +x "$SB/sdk/build-tools/33.0.0/aapt"
  printf 'sdk.dir=%s\n' "$SB/sdk" > "$SB/local.properties"
  make_test_pass "$SB/home/jdk/bin" "$SB/home"
  printf 'placeholder\n' > "$SB/home/.config/alphagps/signing/release.jks"
  printf 'https://ghuser:%s%sgithub.com\n' "$GH_TOKEN_VALUE" '@' > "$SB/home/.git-credentials"
  printf '[credential]\n\thelper = store --file=%s/home/.git-credentials\n' "$SB" > "$SB/home/.gitconfig"
  ( cd "$SB" && sb_git_init . && git add -A . && git commit -qm init && git tag v0.1.1 )
  mkapk "$SB/release/$APKN"
  ( cd "$SB" && sha256sum "release/$APKN" > release/SHA256SUMS && git add -A . \
      && git -c user.email=t@t -c user.name=t commit -qm archive && git tag "$TAGV" )
  sb_git_init --bare "$SB-github.git"
  ( cd "$SB" && git remote add github https://github.com/mfreceiver/alpha-gps.git )
  LSHA=$(sha256sum "$SB/release/$APKN" | awk '{print $1}')
}

make_build_sb() {
  local SB=$TMP/$1
  ( cd "$SB" && git tag -d "$TAGV" > /dev/null && git rm -q -- "release/$APKN" release/SHA256SUMS \
      && git -c user.email=t@t -c user.name=t commit -qm unarchive ) || { echo "test-setup: make_build_sb 失败" >&2; exit 2; }
  cat > "$SB/gradlew" <<GRADLEW
#!/usr/bin/env bash
echo "gradlew assembleRelease" >> "\${FAKE_DIR:?}/events.log"
mkdir -p "$SB/app/build/outputs/apk/release"
python3 -c 'import zipfile; z=zipfile.ZipFile("$SB/app/build/outputs/apk/release/app-release.apk","w"); z.writestr("AndroidManifest.xml",""); z.writestr("lib/arm64-v8a/libsqliteJni.so",b"\\x7fELF"); z.writestr("$CR/values/strings.cvr",b"en"); z.writestr("$CR/values-zh-rCN/strings.cvr",b"zh")'
GRADLEW
  chmod +x "$SB/gradlew"
  ( cd "$SB" && git add -- gradlew && git -c user.email=t@t -c user.name=t commit -qm gradlew )
}

fake_reset() { FAKE_DIR=$TMP/fake; rm -rf -- "$FAKE_DIR"; mkdir -p "$FAKE_DIR"; FAKE_LOG=$FAKE_DIR/req.jsonl; : > "$FAKE_LOG"; export FAKE_DIR FAKE_LOG; }
fake_clear() { unset FAKE_GIT_FAIL_SUB FAKE_GIT_FAIL_STDERR FAKE_GIT_CRED_FAIL FAKE_GIT_LSREMOTE_STDERR_TAG RB_BASH_FLAGS; }

rb() {
  local SB=$1 out=$2; shift 2
  : > "$FAKE_LOG"; : > "$FAKE_DIR/gitwire.log"; : > "$FAKE_DIR/events.log"
  ( cd "$SB" && env -u GIT_NO_REPLACE_OBJECTS -u GIT_NO_LAZY_FETCH -u GIT_GRAFT_FILE \
      GIT_CONFIG_NOSYSTEM=1 "GIT_CONFIG_GLOBAL=$SB/home/.gitconfig" \
      PATH="$SHIM:$SB/home/jdk/bin:$PATH" HOME="$SB/home" JAVA_HOME="$SB/home/jdk" \
      FAKE_GH_BARE="$SB-github.git" FAKE_REAL_GIT="$REAL_GIT" \
      DSH_KEYSTORE_PASSWORD=x DSH_KEY_PASSWORD=x AAPT_CODE=$FIXTURE_CODE AAPT_VNAME=$FIXTURE_NAME \
      timeout 120 bash ${RB_BASH_FLAGS:-} scripts/release_build.sh 0.1.2 "$@" ) > "$out" 2>&1
}
gh_tags() { git -C "$1" for-each-ref --format='%(refname)' refs/tags; }
gh_heads() { git -C "$1" for-each-ref --format='%(refname)' refs/heads; }
retag() { ( cd "$1" && git -c user.email=t@t -c user.name=t commit -qam mutate && git tag -d "$TAGV" >/dev/null && git tag "$TAGV" ); }

# ── 1. 全链路成功 + 幂等重跑 ────────────────────────────────────────────────
echo "== 1. --publish-only 全链路成功与幂等重跑 =="
make_sb s1; fake_reset; fake_clear
rb "$TMP/s1" "$TMP/s1.log" --publish-only; RC=$?
check "全链路退出码 0" test "$RC" -eq 0
check "发布正文来自版本说明" python3 -c 'import json,sys; assert json.load(open(sys.argv[1]))["gh"]["body"] == "修复相机连接后的位置同步。"' "$FAKE_DIR/state.json"
check "远端收到 tag 与 main 分支" test "$(gh_tags "$TMP/s1-github.git")" == "refs/tags/$TAGV" -a "$(gh_heads "$TMP/s1-github.git")" == "refs/heads/main"
check "建 release 且上传到 uploads.github.com" bash -c 'grep -q "curl POST api.github.com/repos/mfreceiver/alpha-gps/releases$" "$1" && grep -q "curl POST uploads.github.com/" "$1"' _ "$FAKE_DIR/events.log"
check "下载对账通过且资产 sha256 一致" bash -c 'grep -q "GitHub 资产对账通过" "$1" && [[ "$(sha256sum "$2" | awk "{print \$1}")" == "$3" ]]' _ "$TMP/s1.log" "$FAKE_DIR/blobs/$APKN" "$LSHA"
check "下载对账请求确实发出（首跳 github.com、二跳 CDN）" bash -c 'grep -q "curl GET github.com/mfreceiver/alpha-gps/releases/download/" "$1" && grep -q "curl GET release-assets.githubusercontent.com/" "$1"' _ "$FAKE_DIR/events.log"
rb "$TMP/s1" "$TMP/s1r.log" --publish-only; RC=$?
check "幂等重跑退出码 0" test "$RC" -eq 0
check "幂等重跑跳过 push/建 release/上传" bash -c 'grep -q "跳过 tag push" "$1" && grep -q "跳过分支 push" "$1" && grep -q "跳过上传" "$1" && ! grep -q "POST api.github.com/repos/mfreceiver/alpha-gps/releases$" "$2" && ! grep -q "uploads.github.com" "$2" && ! grep -q "^git push " "$2"' _ "$TMP/s1r.log" "$FAKE_DIR/events.log"

# 版本说明缺失或占位时，不得发生网络操作。
make_sb notes_missing; fake_reset; fake_clear
git -C "$TMP/notes_missing" rm -q release-notes/v0.1.2.md
retag "$TMP/notes_missing"
rb "$TMP/notes_missing" "$TMP/notes_missing.log" --publish-only; RC=$?
check "缺失版本说明 → 发布前拒绝" test "$RC" -eq 1 -a ! -s "$FAKE_DIR/gitwire.log" -a ! -s "$FAKE_LOG"
make_sb notes_placeholder; fake_reset; fake_clear
printf 'TODO\n' > "$TMP/notes_placeholder/release-notes/v0.1.2.md"
retag "$TMP/notes_placeholder"
rb "$TMP/notes_placeholder" "$TMP/notes_placeholder.log" --publish-only; RC=$?
check "占位版本说明 → 发布前拒绝" test "$RC" -eq 1 -a ! -s "$FAKE_DIR/gitwire.log" -a ! -s "$FAKE_LOG"

# ── 2. GitHub 远端不存在 / 地址不规范 ───────────────────────────────────────
echo "== 2. GitHub 远端缺失或非规范地址 =="
make_sb s2a; fake_reset; fake_clear
git -C "$TMP/s2a" remote remove github
rb "$TMP/s2a" "$TMP/s2a.log" --publish-only; RC=$?
check "远端不存在 → 退出码 1 且零传输零请求" test "$RC" -eq 1 -a ! -s "$FAKE_DIR/gitwire.log" -a ! -s "$FAKE_LOG"
make_sb s2b; fake_reset; fake_clear
git -C "$TMP/s2b" remote set-url github http://github.com/mfreceiver/alpha-gps.git
rb "$TMP/s2b" "$TMP/s2b.log" --publish-only; RC=$?
check "非规范地址(http) → 退出码 1 且零传输零请求" test "$RC" -eq 1 -a ! -s "$FAKE_DIR/gitwire.log" -a ! -s "$FAKE_LOG"
make_sb s2c; fake_reset; fake_clear
git -C "$TMP/s2c" remote set-url --push github https://github.com/other/alpha-gps.git
rb "$TMP/s2c" "$TMP/s2c.log" --publish-only; RC=$?
check "pushurl 非规范 → 退出码 1 且零传输零请求" test "$RC" -eq 1 -a ! -s "$FAKE_DIR/gitwire.log" -a ! -s "$FAKE_LOG"

# ── 3. 工作树不干净且无 --allow-dirty ──────────────────────────────────────
echo "== 3. 脏树无 --allow-dirty =="
make_sb s3; make_build_sb s3; fake_reset; fake_clear
echo dirty >> "$TMP/s3/gradle.properties"
rb "$TMP/s3" "$TMP/s3.log"; RC=$?
check "脏树退出码 1 且不构建" bash -c '[[ "$1" -eq 1 ]] && grep -q "工作树不干净" "$2" && ! grep -q "gradlew" "$3"' _ "$RC" "$TMP/s3.log" "$FAKE_DIR/events.log"

# ── 4. versionCode 单调性与格式 ─────────────────────────────────────────────
echo "== 4. versionCode 未递增或非 canonical =="
make_sb s4; fake_reset; fake_clear
check "递增正例(v0.1.2=3 > v0.1.1=2) 放行" bash -c 'cd "$1" && source "$2" && assert_code_monotonic 3 0.1.2' _ "$TMP/s4" "$HERE/release_lib.sh"
assert_mono_fail() { ( cd "$TMP/s4" && assert_code_monotonic "$1" "$2" ) >/dev/null 2>&1; }
assert_mono_fail 2 0.1.2; check "未递增(v0.1.2=2 <= v0.1.1=2) 拒绝" test $? -ne 0
printf 'alphagps.versionCode=03\n' > "$TMP/p_lead0"; parse_version_code_props "$TMP/p_lead0" >/dev/null 2>&1
check "前导零 03 拒绝" test $? -ne 0
printf 'alphagps.versionCode = 3\n' > "$TMP/p_space"; parse_version_code_props "$TMP/p_space" >/dev/null 2>&1
check "等号带空格拒绝" test $? -ne 0
printf '# alphagps.versionCode=9\nalphagps.versionCode=3\n' > "$TMP/p_dup"; parse_version_code_props "$TMP/p_dup" >/dev/null 2>&1
check "注释含 key 名(2行) 拒绝" test $? -ne 0
printf 'org.gradle.jvmargs=-Xmx1m\n' > "$TMP/p_miss"; parse_version_code_props "$TMP/p_miss" >/dev/null 2>&1
check "缺 key 拒绝" test $? -ne 0

# ── 5. 指纹扫描命中 ────────────────────────────────────────────────────────
echo "== 5. 指纹扫描命中不推送不建 release =="
make_sb s5; fake_reset; fake_clear
PEM_HEAD='-----BEGIN '; PEM_TAIL='PRIVATE KEY-----'
printf '%s%s\n' "$PEM_HEAD" "$PEM_TAIL" > "$TMP/s5/leak.txt"
( cd "$TMP/s5" && git add leak.txt ); retag "$TMP/s5"
rb "$TMP/s5" "$TMP/s5.log" --publish-only; RC=$?
check "指纹命中退出码 1 且报指纹扫描未通过" bash -c '[[ "$1" -eq 1 ]] && grep -q "指纹扫描未通过" "$2"' _ "$RC" "$TMP/s5.log"
check "远端无 tag/分支且零 API 请求" test -z "$(gh_tags "$TMP/s5-github.git")" -a -z "$(gh_heads "$TMP/s5-github.git")" -a ! -s "$FAKE_LOG"

# ── 6. 远端同名 tag 冲突 + 构建模式唯一性回归 ───────────────────────────────
echo "== 6. 远端同名 tag 冲突与构建模式唯一性 =="
make_sb s6a; fake_reset; fake_clear
( cd "$TMP/s6a" && git push -q "$TMP/s6a-github.git" "$TAGV" )
S6A_OID=$(git -C "$TMP/s6a-github.git" rev-parse "refs/tags/$TAGV")
echo change >> "$TMP/s6a/README.md"
( cd "$TMP/s6a" && git add README.md ); retag "$TMP/s6a"
rb "$TMP/s6a" "$TMP/s6a.log" --publish-only; RC=$?
check "publish-only 远端同名 tag 指向不同提交 → 拒绝移动" bash -c '[[ "$1" -eq 1 ]] && grep -q "禁止移动已发布 tag" "$2" && ! grep -q "POST " "$3"' _ "$RC" "$TMP/s6a.log" "$FAKE_DIR/events.log"
check "拒绝移动后远端 tag 未动、分支未推、零 push" bash -c '[ "$(git -C "$1" rev-parse "refs/tags/$3")" = "$2" ] && [ -z "$(git -C "$1" for-each-ref refs/heads)" ] && ! grep -q "^git push " "$4"' _ "$TMP/s6a-github.git" "$S6A_OID" "$TAGV" "$FAKE_DIR/events.log"

make_sb s6b; make_build_sb s6b; fake_reset; fake_clear
( cd "$TMP/s6b" && git push -q "$TMP/s6b-github.git" "HEAD:refs/tags/$TAGV" )
rb "$TMP/s6b" "$TMP/s6b.log"; RC=$?
check "构建模式远端已有同名 tag → 退出码 1 且构建前拒绝" bash -c '[[ "$1" -eq 1 ]] && grep -q "远端已存在 tag" "$2" && ! grep -q "gradlew" "$3"' _ "$RC" "$TMP/s6b.log" "$FAKE_DIR/events.log"

make_sb s6c; make_build_sb s6c; fake_reset; fake_clear
FAKE_GIT_LSREMOTE_STDERR_TAG="0123456789abcdef0123456789abcdef01234567	refs/tags/$TAGV" rb "$TMP/s6c" "$TMP/s6c.log"; RC=$?
check "对照：stderr 干扰行、stdout 为空 → 正常构建" bash -c '[[ "$1" -eq 0 ]] && grep -q "gradlew" "$2" && ! grep -q "远端已存在 tag" "$3"' _ "$RC" "$FAKE_DIR/events.log" "$TMP/s6c.log"

make_sb s6d; make_build_sb s6d; fake_reset; fake_clear
FAKE_GIT_FAIL_SUB=ls-remote rb "$TMP/s6d" "$TMP/s6d.log"; RC=$?
check "构建模式查询远端 tag 失败 → 退出码 1 且固定说明" bash -c '[[ "$1" -eq 1 ]] && grep -q "查询远端 tag 失败" "$2" && ! grep -q "gradlew" "$3"' _ "$RC" "$TMP/s6d.log" "$FAKE_DIR/events.log"

# ── 7. 口令与假 token 不进日志（含 bash -x）────────────────────────────────
echo "== 7. 口令与假 token 不进 stdout/stderr（含 bash -x） =="
fake_clear
RB_BASH_FLAGS=-x rb "$TMP/s1" "$TMP/s7.log" --publish-only; RC=$?
check "bash -x 下全流程退出码 0" test "$RC" -eq 0
check "正常日志不含口令与假 token" bash -c '! grep -qE "fake-store-password|fake-key-password|$2" "$1"' _ "$TMP/s1.log" "$GH_TOKEN_VALUE"
check "bash -x 日志不含口令与假 token" bash -c '! grep -qE "fake-store-password|fake-key-password|$2" "$1"' _ "$TMP/s7.log" "$GH_TOKEN_VALUE"
check "口令与假 token 不进任何 curl 参数" bash -c '! grep -qE "fake-store-password|fake-key-password|$2" "$1"' _ "$FAKE_DIR/argv.log" "$GH_TOKEN_VALUE"
check "认证只经 -K - 配置流（curl 参数里没有 -u / Authorization）" bash -c '! grep -qE "(^| )-u |Authorization:|Bearer " "$1" && grep -q -- "-K -" "$1"' _ "$FAKE_DIR/argv.log"
check "下载对账请求不带 Authorization" python3 - "$FAKE_LOG" <<'PY'
import json, sys
rows = [json.loads(line) for line in open(sys.argv[1]) if line.strip()]
downloads = [r for r in rows if "/releases/download/" in r["url"] or "release-assets.githubusercontent.com" in r["url"]]
sys.exit(0 if len(downloads) >= 2 and not any(r["auth"] for r in downloads) else 1)
PY

# ── 8. 发布 APK 只含 arm64-v8a ──────────────────────────────────────────────
echo "== 8. release_assert_apk ABI 检查 =="
mkapk "$TMP/s1/good.apk"
mkapk "$TMP/s1/bad.apk" "lib/x86_64/libbad.so"
( cd "$TMP/s1" && AAPT_CODE=$FIXTURE_CODE AAPT_VNAME=$FIXTURE_NAME bash scripts/release_assert_apk.sh good.apk "v$FIXTURE_NAME" "$FIXTURE_CODE" "$PIN" ) >/dev/null 2>&1
check "仅 arm64-v8a → release_assert_apk 退出码 0" test $? -eq 0
( cd "$TMP/s1" && AAPT_CODE=$FIXTURE_CODE AAPT_VNAME=$FIXTURE_NAME bash scripts/release_assert_apk.sh bad.apk "v$FIXTURE_NAME" "$FIXTURE_CODE" "$PIN" ) >"$TMP/s8.err" 2>&1; RC=$?
check "含 x86_64 → release_assert_apk 非零且报 ABI 错误" bash -c '[[ "$1" -ne 0 ]] && grep -qE "x86_64|BAD_ABI|arm64-v8a" "$2"' _ "$RC" "$TMP/s8.err"
mkapk "$TMP/s1/lang.apk" "$CR/values-de/strings.cvr"
( cd "$TMP/s1" && AAPT_CODE=$FIXTURE_CODE AAPT_VNAME=$FIXTURE_NAME bash scripts/release_assert_apk.sh lang.apk "v$FIXTURE_NAME" "$FIXTURE_CODE" "$PIN" ) >"$TMP/s8lang.err" 2>&1; RC=$?
check "含第三种语言 → release_assert_apk 非零且报语言目录" bash -c '[[ "$1" -ne 0 ]] && grep -q "已移除语言" "$2"' _ "$RC" "$TMP/s8lang.err"

# ── 9. 版本注入（inject / restore / 失败自动还原）──────────────────────────
echo "== 9. 版本注入成功还原与失败不留半截改动 =="
WG=$TMP/inj.gradle.kts; ORIG=$TMP/inj.orig.kts
printf '    versionName = "0.1.2"\n' > "$WG"; cp -- "$WG" "$ORIG"
bash "$HERE/release_version_inject.sh" inject "$WG" v9.9.9
check "inject 改写成功且保留备份" bash -c 'grep -q "versionName = \"v9.9.9\"" "$1" && [[ -f "$1.release-bak" ]]' _ "$WG"
bash "$HERE/release_version_inject.sh" restore "$WG"
check "restore 逐字节还原且删备份" bash -c 'cmp -s "$1" "$2" && [[ ! -e "$2.release-bak" ]]' _ "$ORIG" "$WG"
mkdir -p "$TMP/badshim"
printf '#!/usr/bin/env bash\nexit 1\n' > "$TMP/badshim/sed"; chmod +x "$TMP/badshim/sed"
PATH="$TMP/badshim:$PATH" bash "$HERE/release_version_inject.sh" inject "$WG" v9.9.9 >/dev/null 2>&1; RC=$?
check "sed 失败 → 非零退出、源文件逐字节还原、无残留备份" bash -c '[[ "$1" -ne 0 ]] && cmp -s "$2" "$3" && [[ ! -e "$3.release-bak" ]]' _ "$RC" "$ORIG" "$WG"
cp -- "$ORIG" "$WG.release-bak"
bash "$HERE/release_version_inject.sh" inject "$WG" v9.9.9 >/dev/null 2>&1; RC=$?
check "残留备份 → inject 拒绝、源文件不动、备份仍在" bash -c '[[ "$1" -ne 0 ]] && cmp -s "$2" "$3" && [[ -f "$3.release-bak" ]]' _ "$RC" "$ORIG" "$WG"
printf '#!/usr/bin/env bash\nexit 1\n' > "$TMP/badshim/mv"; chmod +x "$TMP/badshim/mv"
PATH="$TMP/badshim:$PATH" bash "$HERE/release_version_inject.sh" restore "$WG" >"$TMP/inj.err" 2>&1; RC=$?
check "还原失败（mv 失败）→ 非零退出、备份保留、提示人工恢复" bash -c '[[ "$1" -ne 0 ]] && [[ -f "$2.release-bak" ]] && grep -q "备份已保留" "$3"' _ "$RC" "$WG" "$TMP/inj.err"
rm -f -- "$WG.release-bak"

# ── 10. release.local.env 白名单校验 ───────────────────────────────────────
echo "== 10. release.local.env 读取与白名单校验 =="
load_cfg() {
  local f=$1; shift
  env -u ALPHAGPS_GITHUB_REMOTE -u ALPHAGPS_SIGNING_KEYSTORE -u ALPHAGPS_SIGNING_ALIAS "$@" \
    bash -c 'source "$1"; rl_load_release_config "$2" || exit 1; printf "%s|%s|%s\n" "$GITHUB_REMOTE" "${SIGNING_KEYSTORE_PATH-}" "${SIGNING_KEY_ALIAS-}"' _ "$HERE/release_lib.sh" "$f"
}
cat > "$TMP/ok.env" <<'EOF'
ALPHAGPS_GITHUB_REMOTE=mygh
ALPHAGPS_SIGNING_KEYSTORE=~/keys/rel.jks
ALPHAGPS_SIGNING_ALIAS=mykey.1
EOF
OUT=$(HOME=/tmp/h load_cfg "$TMP/ok.env" 2>/dev/null); RC=$?
check "合法 env 读取远端名/keystore(~/ 展开)/alias" test "$RC" -eq 0 -a "$OUT" == "mygh|/tmp/h/keys/rel.jks|mykey.1"
for bad in 'EVIL=1' 'ALPHAGPS_GITHUB_REMOTE=a;b' 'ALPHAGPS_SIGNING_KEYSTORE=rel/path.jks' 'ALPHAGPS_SIGNING_ALIAS=-opt' 'ALPHAGPS_SIGNING_KEYSTORE=/a/../b.jks'; do
  printf '%s\n' "$bad" > "$TMP/bad.env"
  load_cfg "$TMP/bad.env" >/dev/null 2>&1; RC=$?
  check "非法配置 fail-closed: $bad" test "$RC" -ne 0
done

# ── 11. git 网络命令 / 凭据助手失败不回显原始输出 ───────────────────────────
echo "== 11. git 网络命令与凭据助手失败 =="
make_sb s11a; fake_reset; fake_clear
DECOY="DECOY-SECRET-9f3a"
FAKE_GIT_FAIL_SUB=ls-remote FAKE_GIT_FAIL_STDERR="remote: error $DECOY" rb "$TMP/s11a" "$TMP/s11a.log" --publish-only; RC=$?
check "ls-remote 失败 → 退出码 1、固定说明、不回显原文" bash -c '[[ "$1" -eq 1 ]] && grep -q "原始输出不回显" "$2" && ! grep -q "$3" "$2"' _ "$RC" "$TMP/s11a.log" "$DECOY"
make_sb s11b; fake_reset; fake_clear
FAKE_GIT_CRED_FAIL="$DECOY" rb "$TMP/s11b" "$TMP/s11b.log" --publish-only; RC=$?
check "credential fill 失败 → 退出码 1、固定说明、不回显原文" bash -c '[[ "$1" -eq 1 ]] && grep -q "git credential fill 失败" "$2" && ! grep -q "$3" "$2"' _ "$RC" "$TMP/s11b.log" "$DECOY"

# ── 12. 下载重定向 / API 错误体 / 同名资产 / HEAD 领先 tag ─────────────────────
echo "== 12. 下载重定向、API 错误体、同名资产与 HEAD 领先 tag =="
MARK="SERVER-ONLY-MARKER-7c1e"
make_sb s12a; fake_reset; fake_clear
FAKE_GH_REDIRECT=cdn.fixture.invalid rb "$TMP/s12a" "$TMP/s12a.log" --publish-only; RC=$?
check "重定向到非白名单主机 → 退出码 1、不跟随、不回显主机" bash -c '[[ "$1" -eq 1 ]] && grep -q "重定向目标未通过" "$2" && ! grep -q "cdn.fixture.invalid" "$2" && ! grep -q "重定向一跳" "$2"' _ "$RC" "$TMP/s12a.log"
make_sb s12b; fake_reset; fake_clear
FAKE_GH_HOP2=1 rb "$TMP/s12b" "$TMP/s12b.log" --publish-only; RC=$?
check "第二跳仍重定向 → 退出码 1 且中止" bash -c '[[ "$1" -eq 1 ]] && grep -q "第二跳仍重定向" "$2"' _ "$RC" "$TMP/s12b.log"
make_sb s12c; fake_reset; fake_clear
printf '{"gh": {"id": 21, "tag": "%s", "assets": [{"name": "%s", "size": %s, "sha": "%064d", "state": "uploaded"}]}}\n' \
  "$TAGV" "$APKN" "$(wc -c < "$TMP/s12c/release/$APKN")" 0 > "$FAKE_DIR/state.json"
rb "$TMP/s12c" "$TMP/s12c.log" --publish-only; RC=$?
check "同名不同 sha256 的远端资产 → 退出码 1 且不上传" bash -c '[[ "$1" -eq 1 ]] && grep -q "sha256 不一致" "$2" && ! grep -q "curl POST uploads" "$3"' _ "$RC" "$TMP/s12c.log" "$FAKE_DIR/events.log"
make_sb s12d; fake_reset; fake_clear
FAKE_GH_API_ERROR="$MARK" rb "$TMP/s12d" "$TMP/s12d.log" --publish-only; RC=$?
check "release 查询 HTTP 500 → 退出码 1、不回显响应体" bash -c '[[ "$1" -eq 1 ]] && grep -q "release 查询失败" "$2" && ! grep -q "$3" "$2"' _ "$RC" "$TMP/s12d.log" "$MARK"
make_sb s12e; fake_reset; fake_clear
( cd "$TMP/s12e" && printf '# scripts-only fix\n' >> scripts/release_build.sh && git add -A . && git -c user.email=t@t -c user.name=t commit -qm "scripts fix" )
rb "$TMP/s12e" "$TMP/s12e.log" --publish-only; RC=$?
check "HEAD 领先 tag 但只改 scripts/ → 放行" test "$RC" -eq 0
make_sb s12f; fake_reset; fake_clear
( cd "$TMP/s12f" && echo x > app/Extra.kt && git add -A . && git -c user.email=t@t -c user.name=t commit -qm add \
    && git rm -q app/Extra.kt && git -c user.email=t@t -c user.name=t commit -qm remove )
rb "$TMP/s12f" "$TMP/s12f.log" --publish-only; RC=$?
check "HEAD 领先 tag 且「加了又删」scripts/ 外的文件 → 退出码 1、零 push" bash -c '[[ "$1" -eq 1 ]] && grep -q "改了 scripts/ 之外的文件" "$2" && ! grep -q "^git push " "$3"' _ "$RC" "$TMP/s12f.log" "$FAKE_DIR/events.log"

# ── 13. 指纹扫描器规则与 rl_log_filter 打码 ───────────────────────────────────
echo "== 13. 指纹扫描器规则与 rl_log_filter 打码 =="
SCAN=$TMP/scan; mkdir -p "$SCAN/scripts"; cp -- "$HERE/release_fingerprint_scan.py" "$SCAN/scripts/"
sb_git_init "$SCAN" >/dev/null
scan_head() { ( cd "$SCAN" && PYTHONDONTWRITEBYTECODE=1 python3 scripts/release_fingerprint_scan.py "$(git rev-parse HEAD)" ) >"$TMP/scan.out" 2>&1; }
scan_commit() { ( cd "$SCAN" && git add -A . && git -c user.email=t@t -c user.name=t commit -qm "$1" ); }
echo clean > "$SCAN/f.txt"; scan_commit clean; scan_head
check "干净提交 → 扫描通过" test $? -eq 0
printf 'token %s\n' "ghp_""$(printf 'A%.0s' {1..36})" > "$SCAN/tok.txt"; scan_commit tok; scan_head; RC=$?
check "合成 GitHub token → github-token 命中" bash -c '[[ "$1" -ne 0 ]] && grep -q "github-token 命中" "$2"' _ "$RC" "$TMP/scan.out"
git -C "$SCAN" reset -q --hard HEAD~1
printf 'path %s/x\n' "/ho""me/fixture-owner" > "$SCAN/path.txt"; scan_commit path; scan_head; RC=$?
check "绝对路径 → home 命中" bash -c '[[ "$1" -ne 0 ]] && grep -q "home 命中" "$2"' _ "$RC" "$TMP/scan.out"
git -C "$SCAN" reset -q --hard HEAD~1
mkdir -p "$SCAN/scripts/__pycache__"; head -c 64 /dev/zero > "$SCAN/scripts/__pycache__/x.cpython-313.pyc"; scan_commit bytecode; scan_head; RC=$?
check "字节码路径 → bytecode 命中" bash -c '[[ "$1" -ne 0 ]] && grep -q "bytecode 命中" "$2"' _ "$RC" "$TMP/scan.out"
git -C "$SCAN" reset -q --hard HEAD~1
log_filter_masks() { # 在当前 shell 里跑：函数来自本文件 source 的 release_lib.sh
  local got
  got=$(printf '%s\n' "GET https://build.fixture.invalid/part)PATH-MARKER/resource" "Connected to build.fixture.invalid" | rl_log_filter)
  [[ "$got" == *"GET [url]"* && "$got" == *"Connected to [host]"* && "$got" != *PATH-MARKER* && "$got" != *fixture.invalid* ]]
}
check "rl_log_filter：普通 URL 与网络提示主机打码" log_filter_masks

echo
TOTAL=$((PASS+FAILED))
echo "结果: ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
