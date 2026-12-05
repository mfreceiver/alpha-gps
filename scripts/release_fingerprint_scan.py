"""Scan the Git objects selected for a GitHub release. Uses only local Git plumbing."""

import os
from pathlib import Path
import re
import stat
import subprocess
import sys


GENERIC = {
    "home": re.compile(rb"(?<![a-z0-9_}.-])/home/[a-z0-9_][a-z0-9_.-]*(?=/|[\s'\x22`]|$)", re.I),
    "email": re.compile(
        rb"(?<![a-z0-9._%+\[\]-])[a-z0-9._%+\[\]-]+"
        rb"@(?:[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}|local)"
        rb"(?![a-z0-9_-]|\.[a-z0-9_-])", re.I
    ),
    "host:port": re.compile(
        rb"(?<![a-z0-9_.-])(?:[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}"
        rb"|(?:[0-9]{1,3}\.){3}[0-9]{1,3}|localhost|\[[a-f0-9:.]+:[a-f0-9:.]+\]"
        rb"|(?<=://)[a-z0-9-]+):[0-9]{1,5}(?![a-z0-9_-]|\.[a-z0-9_-])", re.I
    ),
}
GIT_ENV = {
    **os.environ,
    "GIT_NO_REPLACE_OBJECTS": "1",
    "GIT_NO_LAZY_FETCH": "1",
    "GIT_GRAFT_FILE": os.devnull,
}

# 已发布 v0.7.0 的不可变提交。只豁免其历史中已经公开的作者与协作者元数据，
# 提交正文、其他对象和配置里的精确指纹仍照常扫描。
PUBLISHED_V070 = b"8b6989594cd7c713e80bf43cd6b56cd447d277e1"
# v0.7.0 中已核对的上游公开联系地址、旧 Sentry DSN、语言语法、
# 相机端口测试和二进制误命中，以及 v0.8.1 新增的相机 loopback 端口测试字面量。
# 仅对应类别和不可变 blob，精确指纹优先。
HISTORICAL_BLOBS = {
    "email": frozenset(b"""
        0bc8d7523a71ae8e504c3853b2b2b246a71bd212
        1b5d7a854717313fa63ea5394370d47e1e86a0fa
        20e22f01b94d91449953d1b539e3233ce154adb6
        2560039f2cfb5e6451f9e78593894770c26eceaa
        3008aec049927cd13ede7b6e5b22815f39e5791d
        35a0c605f73958a7382e51f062855dc51418aa19
        377b5415c022fe8f1823b9eed8d40f2b8f78e77c
        3c67dceb79b7b655155c2fbe01ecf1d2eecf27c7
        3f2f62dc6b90623bc52798c9bbda7e531e9f5f17
        4154a1b5c11f4ff9f92563a15364f914ca5f29aa
        4f7e1af1cbb57988c2062237d253074d481fa5a4
        55d3fec833a83be9f9ed5007a86063416b86e396
        63f998d95d08fe5e9c0318dc7f2a3546f501094e
        647cb87b29c2ee0a3196487b3b214695907c2524
        6618c03efa4e2ecb767f7ede02e9dee0c1a2181e
        68841f000cf5ced2aeef671cb9fab722ff4db91e
        6dd4a100dfc09eab6184d0ccf6735e392e124b5d
        71b97f1b40ea001490790386f4e61da291d36a3c
        7bb0693882c62dc176fd1c38345d01c732e77e9f
        809c5cf3059feae8fb6f51a82dfbdcd26577f06c
        8b80c120a8b918467e55e81975d7fe2313f8c58a
        993e822eaccaf9dafd4a64f6bfe33da293e0b247
        9b09941ab4c6df6c34edccea4a38f35d06b27171
        9b55df35d6854ab9f368c9d6944a1749c582195e
        9e92786a6a0ea23aada9527b03ef2e386bf216d2
        a19333743c79e56581da33891e31616e3c7106df
        a4f67f674d77f300390825e86e9238a12eb829d8
        b3ce191f6d7ef0aa74bdab2bcafc6d3af4b39bf8
        b7e66ac0eafc0c5121e43ee238bae29a562cf8e0
        b9b50cc282eb8d7052406798cba0f6a46f175c23
        bcc644a727318433c9cd7f14b73df1b7a0cc363e
        c103b989644ab8eb3ae3aa2fc2b7c6092ad940f0
        c5006bf109d75cb0c09cf84dddfcf41d0f7583c5
        cbf2ba18fa7a5684098f04d906360f04d90fea33
        e4f1eb116d40e4c3d4cbb7d360cfb9ce237ab498
        eb57d13ac7568a342ece6cf1e55c492c75247c27
        f43c992759f0f736fa5eb24f12ecafcdd96b98ff
        fae93d65ff6ab789da3f1a9ebff0f83b644ea119
        fb061542289e8884525e8e8e04add77a50e34f67
        fbdc367e33311f8a39043ef47a195261f620fc74
    """.split()),
    "host:port": frozenset(b"""
        202b7f1ae1e4c5c6ce0b152ea1741254b4d5e482
        21932a62b96d3c2ac90e287f5b9c009ae06e8782
        82b6ffafff1f39ce6ef0a87ea6667d08607b2008
        90360fac8b3389ee777d0d301ead098b3b301d78
        9739a16c125ddecf388193286f344d826257e79b
    """.split()),
}
HOME_PLACEHOLDER = b"/home/" + b"user"
EXAMPLE_DOMAIN = re.compile(rb"(?:^|\.)(?:example\.(?:com|net|org)|example|invalid)$")
GITHUB_TEST_HOSTS = {
    (b"api.github.com", b"443"), (b"api.github.com", b"8443"),
    (b"github.com", b"443"), (b"release-assets.githubusercontent.com", b"8443"),
}
GITHUB_TEST_ADDRESSES = {
    (b"%s", b"github.com"), (b"fake_tok", b"github.com"), (b"git", b"github.com"),
    (b"user", b"github.com"), (b"evil.com", b"api.github.com"),
    (b"443", b"evil.com"), (b"api.github.com", b"evil.com"),
}


class ScanError(Exception):
    pass


def load_fingerprints(default_file):
    override = os.environ.get("ALPHAGPS_FINGERPRINTS_FILE")
    if override is not None and not override:
        raise ScanError("ALPHAGPS_FINGERPRINTS_FILE 为空")
    path = Path(override) if override is not None else default_file
    try:
        if not stat.S_ISREG(path.stat().st_mode):
            raise ScanError("指纹配置须为普通文件")
        raw = path.read_bytes()
    except FileNotFoundError:
        if override is None and not path.is_symlink():
            return ()
        raise ScanError("指纹配置不存在") from None
    except OSError:
        raise ScanError("指纹配置不可读") from None

    if b"\r" in raw or b"\0" in raw:
        raise ScanError("指纹配置含 CR 或 NUL")
    try:
        lines = raw.decode("utf-8").split("\n")
    except UnicodeDecodeError:
        raise ScanError("指纹配置须使用 UTF-8") from None

    fingerprints = set()
    for number, line in enumerate(lines, 1):
        if not line or line.startswith("#"):
            continue
        key, sep, value = line.partition("=")
        if (key != "FINGERPRINT" or not sep or not value or value != value.strip()
                or not value.isprintable() or any(char in value for char in "'\"`$\\")
                or value.encode().lower() in fingerprints):
            raise ScanError(f"指纹配置第 {number} 行格式非法或值重复")
        fingerprints.add(value.encode().lower())
    if not fingerprints:
        raise ScanError("指纹配置没有有效值")
    return tuple(sorted(fingerprints))


def git_output(*args):
    return subprocess.check_output(
        ("git", *args), env=GIT_ENV, stderr=subprocess.DEVNULL
    ).splitlines()


def read_object(batch, oid):
    batch.stdin.write(oid + b"\n")
    batch.stdin.flush()
    header = batch.stdout.readline().split()
    if len(header) != 3 or header[0] != oid:
        raise ScanError(f"Git 对象不可读 ({oid.decode()})")
    size = int(header[2])
    data = batch.stdout.read(size)
    if len(data) != size or batch.stdout.read(1) != b"\n":
        raise ScanError("Git 对象数据不完整")
    return header[1], data


def tree_entries(data, hash_width):
    offset = 0
    while offset < len(data):
        end = data.index(b"\0", offset)
        mode, sep, name = data[offset:end].partition(b" ")
        child = data[end + 1:end + 1 + hash_width]
        if not sep or not name or b"/" in name or len(child) != hash_width:
            raise ScanError("Git tree 数据非法")
        yield mode, name, child.hex().encode()
        offset = end + 1 + hash_width


def generic_matches(data):
    for category, pattern in GENERIC.items():
        for match in pattern.finditer(data):
            value = match[0].lower()
            if category == "email":
                local, domain = value.rsplit(b"@", 1)
                # Kotlin 的 this@标签.成员 不是邮箱
                if local in (b"this", b"super"):
                    continue
                # 字符串字面量里紧跟换行等转义的全限定注解（\n@androidx.compose.runtime.Composable）不是邮箱
                if local in (b"n", b"t", b"r") and data[match.start() - 1:match.start()] == b"\\":
                    continue
                if domain == b"users.noreply.github.com" or EXAMPLE_DOMAIN.search(domain):
                    continue
            if category == "host:port":
                host, port = value.rsplit(b":", 1)
                if EXAMPLE_DOMAIN.search(host) or not 1 <= int(port) <= 65535:
                    continue
            yield category, value, match.start()


def source_location_reference(value, is_url):
    """源码位置引用（theme/Other.kt:1）不是主机端口。"""
    return (
        not is_url
        and value.rsplit(b":", 1)[0].endswith((b".kt", b".md", b".xml", b".properties"))
    )


PRIVATE_NETWORK_HOST = re.compile(
    rb"^(?:10\.\d{1,3}\.\d{1,3}\.\d{1,3}"
    rb"|192\.168\.\d{1,3}\.\d{1,3}"
    rb"|172\.(?:1[6-9]|2[0-9]|3[01])\.\d{1,3}\.\d{1,3})$"
)
TEST_SOURCE_PATH = re.compile(
    rb"^(?:app|sharednew)/src/(?:test|androidTest|commonTest|androidHostTest)/"
)


def private_network_test_fixture(path, category, value):
    """测试源码里的 RFC 1918 字面量是相机地址等夹具，不是本机私有主机。"""
    if category != "host:port" or not TEST_SOURCE_PATH.match(path):
        return False
    host, _ = value.rsplit(b":", 1)
    return bool(PRIVATE_NETWORK_HOST.match(host))


def allowed_blob_match(path, category, value, is_url):
    if category == "home":
        return value == HOME_PLACEHOLDER and (
            path in (b"AGENTS.md", b"docs/todo.md", b"scripts/release_build.sh")
            or re.fullmatch(rb"scripts/[^/]+_test\.sh", path)
        )
    if path == b"scripts/release_github_test.sh":
        if category == "host:port" and tuple(value.rsplit(b":", 1)) in GITHUB_TEST_HOSTS:
            return True
        if category == "email" and tuple(value.rsplit(b"@", 1)) in GITHUB_TEST_ADDRESSES:
            return True
    if path == b"scripts/release_url_guard_test.sh":
        if category == "host:port" and value.rsplit(b":", 1) == [b"evil.com", b"443"]:
            return True
        if category == "email" and value.rsplit(b"@", 1) in ([b"443", b"evil.com"], [b"port", b"evil.com"]):
            return True
    if category == "host:port":
        return source_location_reference(value, is_url) or private_network_test_fixture(path, category, value)
    return False


def published_identity(data, header_end, offset):
    line_start = data.rfind(b"\n", 0, offset) + 1
    before_address = data[line_start:offset]
    return before_address.endswith(b"<") and (
        (offset < header_end and before_address.startswith((b"author ", b"committer ")))
        or (offset > header_end and before_address.lower().startswith(b"co-authored-by: "))
    )


def check_objects(object_ids, roots, fingerprints):
    public_commits = set(git_output("rev-list", PUBLISHED_V070)) if PUBLISHED_V070 in object_ids else set()
    trees = {}
    root_trees = set()
    blob_candidates = {}
    findings = set()

    with subprocess.Popen(
        ("git", "cat-file", "--batch"), env=GIT_ENV, stdin=subprocess.PIPE,
        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL
    ) as batch:
        try:
            for oid in object_ids:
                kind, data = read_object(batch, oid)
                if kind == b"tree":
                    trees[oid] = tuple(tree_entries(data, len(oid) // 2))
                    if oid in roots:
                        root_trees.add(oid)
                    continue
                if kind == b"commit":
                    tree_header = data.split(b"\n", 1)[0]
                    if not tree_header.startswith(b"tree "):
                        raise ScanError("Git commit 缺少 tree")
                    root_trees.add(tree_header[5:])
                elif kind == b"tag":
                    headers = data.split(b"\n\n", 1)[0].split(b"\n")
                    if b"type tree" in headers:
                        root_trees.add(headers[0].partition(b" ")[2])
                elif kind != b"blob":
                    raise ScanError("未知 Git 对象类型")

                lowered = data.lower() if fingerprints else b""
                if any(value in lowered for value in fingerprints):
                    findings.add((oid, kind, "配置指纹"))
                identity_end = data.find(b"\n\n") if oid in public_commits else -1
                for category, value, offset in generic_matches(data):
                    if category == "email" and identity_end >= 0 and published_identity(
                        data, identity_end, offset
                    ):
                        continue
                    if kind == b"blob" and oid in HISTORICAL_BLOBS.get(category, ()):
                        continue
                    is_url = offset >= 3 and data[offset - 3:offset] == b"://"
                    if category == "host:port" and source_location_reference(value, is_url):
                        continue
                    if kind == b"blob":
                        blob_candidates.setdefault(oid, set()).add((category, value, is_url))
                    else:
                        findings.add((oid, kind, category))
        except BaseException:
            batch.kill()
            raise
        finally:
            batch.stdin.close()
        if batch.wait() != 0:
            raise ScanError("Git 对象读取失败")

    # rev-list 只为共享 blob 报告一个路径。按 tree 与目录组合走一遍，
    # 只有所有出现路径均满足例外条件时才放行该 blob。
    seen = set()
    located = set()
    stack = [(oid, b"") for oid in root_trees]
    while stack:
        oid, prefix = stack.pop()
        if (oid, prefix) in seen:
            continue
        seen.add((oid, prefix))
        for mode, name, child in trees[oid]:
            path = prefix + name
            lowered = path.lower() if fingerprints else b""
            if any(value in lowered for value in fingerprints):
                findings.add((oid, b"tree", "配置指纹"))
            for category, _, _ in generic_matches(path):
                findings.add((oid, b"tree", category))
            if mode == b"40000":
                stack.append((child, path + b"/"))
            elif child in blob_candidates and mode != b"160000":
                located.add(child)
                for category, value, is_url in blob_candidates[child]:
                    if not allowed_blob_match(path, category, value, is_url):
                        findings.add((child, b"blob", category))
    for oid in blob_candidates.keys() - located:
        for category, _, _ in blob_candidates[oid]:
            findings.add((oid, b"blob", category))
    if {oid for oid, _ in seen} != trees.keys():
        raise ScanError("可达 Git tree 路径枚举不完整")
    return findings


def main():
    fingerprints = load_fingerprints(Path(__file__).with_name("release.fingerprints"))
    coverage = "通用模式 + 本机配置指纹" if fingerprints else "仅通用模式（未配置本机指纹文件）"
    print(f">>> GitHub 指纹扫描：{coverage}", flush=True)
    if git_output("rev-parse", "--is-shallow-repository") != [b"false"]:
        raise ScanError("浅克隆无法扫描全部可达历史")
    roots = sys.argv[1:]
    if not roots or any(not re.fullmatch(r"[a-f0-9]{40}|[a-f0-9]{64}", oid) for oid in roots):
        raise ScanError("待推送 Git 对象 ID 非法")
    object_ids = git_output("rev-list", "--objects", "--no-object-names", "--missing=error", *roots)
    findings = check_objects(object_ids, {oid.encode() for oid in roots}, fingerprints)
    if findings:
        for oid, kind, category in sorted(findings)[:20]:
            print(f"FAIL GitHub 指纹扫描：{category} 命中 ({kind.decode()} {oid.decode()})", file=sys.stderr)
        raise ScanError(f"发现 {len(findings)} 处对象类别命中，停止 GitHub 推送")
    print(f"OK   GitHub 指纹扫描通过（{len(object_ids)} 个可达对象）")


if __name__ == "__main__":
    try:
        main()
    except ScanError as error:
        sys.exit(f"FAIL GitHub 指纹扫描：{error}")
    except (OSError, ValueError, KeyError, subprocess.SubprocessError):
        sys.exit("FAIL GitHub 指纹扫描：无法完整读取配置或 Git 对象")
