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
    # 高确定性的私钥头，以及供应方前缀、字符集、结构都明确的 token。各规则先在全部可达
    # 历史上本地试扫过零误命中。不做「任意 password=」或高熵即拒绝的规则：构建配置引用
    # 密码环境变量本来就合法，随机二进制也会命中；已知的敏感精确文本及 GitLab 自定义前缀、
    # 非固定结构凭据由本机名单负责。
    # 规则按前缀与最小有效载荷/结构匹配（不设尾部分隔符上限，对更长变体保守拦截）；
    # 以字面前缀起始、前导起始边界在 generic_matches 里判断，扫描全部历史才够快。
    # 新增规则必须同时加专用负例，并重新对全部可达历史试扫。
    "private-key": re.compile(rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----"),
    "github-token": re.compile(rb"gh[pousr]_[A-Za-z0-9]{36}"),
    "github-installation-token": re.compile(
        rb"ghs_[0-9]+_[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}"
    ),
    "github-fine-grained-token": re.compile(
        rb"github_pat_[A-Za-z0-9]{22}_[A-Za-z0-9]{59}"
    ),
    "gitlab-token": re.compile(rb"glpat-[A-Za-z0-9_-]{20}"),
    "aws-access-key-id": re.compile(rb"A[KS]IA[0-9A-Z]{16}(?![A-Z0-9])"),
    "google-api-key": re.compile(rb"AIza[0-9A-Za-z_-]{35}"),
    "stripe-live-key": re.compile(rb"s[rk]_live_[0-9A-Za-z]{24}"),
    "npm-token": re.compile(rb"npm_[A-Za-z0-9]{36}"),
    "sendgrid-key": re.compile(rb"SG\.[A-Za-z0-9_-]{22}\.[A-Za-z0-9_-]{43}"),
    "openai-key": re.compile(
        rb"sk-(?:[A-Za-z0-9]{20}T3BlbkFJ[A-Za-z0-9]{20}|"
        rb"(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,}T3BlbkFJ[A-Za-z0-9_-]{20,})"
    ),
}
# token 规则的起始边界：匹配的前一个字节不得是这些字符，否则只是更长标识符的一部分。
TOKEN_PRECEDING = {
    "github-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_",
    "github-installation-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_",
    "github-fine-grained-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_",
    "gitlab-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_",
    "aws-access-key-id": b"ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789",
    "google-api-key": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_-",
    "stripe-live-key": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    "npm-token": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_",
    "sendgrid-key": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    "openai-key": b"abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_-",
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
# 相机端口测试和二进制误命中，v0.8.1 新增的相机 loopback 端口测试字面量，
# 以及 0842c54f 历史版本中 architecture_guard_test.sh 含 Legacy.java 第 2 行的测试输出断言（55eb1a10）。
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
        55eb1a102b742570ded4ee93aafcb38900e4a55c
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
            if category in TOKEN_PRECEDING and match.start() and data[match.start() - 1:match.start()] in TOKEN_PRECEDING[category]:
                continue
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


# Markdown 独立源码引用允许的文件后缀：上面的历史后缀，加本次需要的有限集合。
# 不向 source_location_reference 的裸后缀表追加；新后缀只走下面的严格语法加树内解析。
MARKDOWN_SOURCE_SUFFIXES = (
    b".kt", b".md", b".xml", b".properties",
    b".kts", b".toml", b".txt", b".py", b".sh", b".cpp", b".cmake",
)
MARKDOWN_REFERENCE_SEGMENT = re.compile(rb"[a-z0-9._+-]+", re.I)
FENCE_OPEN_RE = re.compile(rb"^ {0,3}(`{3,}|~{3,})(.*)$")
ATX_HEADING_RE = re.compile(rb"^ {0,3}#{1,6}(?:[ \t]+|[ \t]*$)")
SETEXT_RE = re.compile(rb"^ {0,3}(?:=+|-+)[ \t]*$")
THEMATIC_RE = re.compile(rb"^ {0,3}(?:\*(?:[ \t]*\*){2,}|-(?:[ \t]*-){2,}|_(?:[ \t]*_){2,})[ \t]*$")
HTML_OPEN_COMMENT_RE = re.compile(rb"^ {0,3}<!--")
HTML_OPEN_RAW_RE = re.compile(rb"^ {0,3}<(?:pre|script|style|textarea)(?:[ \t>]|$)", re.I)
HTML_CLOSE_RAW_RE = re.compile(rb"</(?:pre|script|style|textarea)>", re.I)
LIST_MARKER_RE = re.compile(rb"^( {0,3})(?:[-+*]|[0-9]{1,9}[.)])(?:[ \t]+|[ \t]*$)")
BLOCKQUOTE_RE = re.compile(rb"^ {0,3}> ?")
ASCII_PUNCTUATION = frozenset(b"!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~")


def _leading_columns(raw):
    cols = idx = 0
    while idx < len(raw) and raw[idx] in (32, 9):
        cols = cols + (4 - cols % 4) if raw[idx] == 9 else cols + 1
        idx += 1
    return cols, idx


def _strip_blockquotes(raw):
    offset = 0
    while m := BLOCKQUOTE_RE.match(raw, offset):
        offset = m.end()
    return offset


def _advance_columns(raw, max_cols):
    cols = idx = 0
    while idx < len(raw) and cols < max_cols and raw[idx] in (32, 9):
        step = (4 - cols % 4) if raw[idx] == 9 else 1
        if cols + step > max_cols:
            break
        cols += step
        idx += 1
    return idx


def markdown_code_spans(data):
    """按 CommonMark 块与行内优先级提取可独立成跨度的内联代码内容区间 {(end, start)}。

    围栏代码块（含引用块 / 列表项内围栏）、4 空格缩进代码块、HTML 注释块（`<!-- … -->`）
    与原始 HTML 块（`<pre>` 等）一律不作内联解析；ATX 标题单独成块且各自闭合，不与上段未闭合
    反引号跨块配对；行内左起扫描同时跳过 `<!-- … -->` 注释与奇偶反斜杠转义；外层更长反引号串
    内的内层反引号作为字面文本保留。
    """
    blocks = []
    block_start = None
    pos = 0
    fence_char = None
    fence_len = 0
    fence_max_close = 3
    in_html_comment = False
    in_html_raw = False
    list_col = 0

    def flush(end_pos):
        nonlocal block_start
        if block_start is not None:
            blocks.append((block_start, end_pos))
            block_start = None

    for line in data.splitlines(keepends=True):
        line_end = pos + len(line)
        stripped = line.rstrip(b"\r\n")
        bq_off = _strip_blockquotes(stripped)
        seg = stripped[bq_off:]
        if in_html_comment:
            flush(pos)
            if b"-->" in stripped:
                in_html_comment = False
            pos = line_end
            continue
        if in_html_raw:
            flush(pos)
            if HTML_CLOSE_RAW_RE.search(stripped):
                in_html_raw = False
            pos = line_end
            continue
        if fence_char is not None:
            cols, lead_idx = _leading_columns(seg)
            rest = seg[lead_idx:]
            if cols <= fence_max_close and rest.startswith(fence_char * fence_len):
                after_marker = rest.lstrip(fence_char)
                if after_marker == b"" or after_marker.strip(b" \t") == b"":
                    fence_char = None
                    fence_len = 0
                    fence_max_close = 3
            pos = line_end
            continue
        if not seg.strip(b" \t"):
            flush(pos)
            if bq_off > 0:
                list_col = 0
            pos = line_end
            continue
        cols, _ = _leading_columns(seg)
        if cols < list_col and LIST_MARKER_RE.match(seg) is None:
            list_col = 0
        if block_start is None and cols >= list_col + 4:
            pos = line_end
            continue
        container_indent = list_col
        list_skip = _advance_columns(seg, list_col) if list_col else 0
        lm = LIST_MARKER_RE.match(seg, list_skip) if cols < list_col + 4 else None
        if lm is not None:
            flush(pos)
            marker_end = lm.end()
            marker_cols = cols + (marker_end - lm.start())
            list_col = marker_cols
            container_indent = marker_cols
            tail = seg[marker_end:]
            tail_off = bq_off + marker_end
        else:
            tail = seg[list_skip:]
            tail_off = bq_off + list_skip
        tail_start = pos + tail_off
        if not tail.strip(b" \t"):
            flush(pos)
            pos = line_end
            continue
        if cm := HTML_OPEN_COMMENT_RE.match(tail):
            flush(pos)
            if b"-->" not in tail[cm.end():]:
                in_html_comment = True
            pos = line_end
            continue
        if HTML_OPEN_RAW_RE.match(tail):
            flush(pos)
            if not HTML_CLOSE_RAW_RE.search(tail):
                in_html_raw = True
            pos = line_end
            continue
        if fm := FENCE_OPEN_RE.match(tail):
            marker, info = fm.group(1), fm.group(2)
            if not (marker.startswith(b"`") and b"`" in info):
                flush(pos)
                fence_char = marker[:1]
                fence_len = len(marker)
                fence_max_close = container_indent + 3
                pos = line_end
                continue
        if am := ATX_HEADING_RE.match(tail):
            flush(pos)
            blocks.append((tail_start + am.end(), line_end))
            pos = line_end
            continue
        if THEMATIC_RE.match(tail):
            flush(pos)
            pos = line_end
            continue
        if block_start is not None and SETEXT_RE.match(tail):
            blocks.append((block_start, line_end))
            block_start = None
            pos = line_end
            continue
        if block_start is None:
            block_start = tail_start
        pos = line_end
    flush(len(data))

    spans = {}
    for start, end in blocks:
        index = start
        while index < end:
            byte = data[index]
            if byte == 92:  # '\\'
                if index + 1 < end and data[index + 1] in ASCII_PUNCTUATION:
                    index += 2
                else:
                    index += 1
                continue
            if byte == 60 and data.startswith(b"<!--", index):
                close_comment = data.find(b"-->", index + 4, end)
                if close_comment != -1:
                    index = close_comment + 3
                    continue
            if byte == 96:  # '`'
                open_end = index + 1
                while open_end < end and data[open_end] == 96:
                    open_end += 1
                need = open_end - index
                cursor = open_end
                matched_end = None
                while cursor < end:
                    if data[cursor] == 96:
                        close_end = cursor + 1
                        while close_end < end and data[close_end] == 96:
                            close_end += 1
                        if close_end - cursor == need:
                            matched_end = close_end
                            spans[cursor] = open_end
                            break
                        cursor = close_end
                    else:
                        cursor += 1
                index = matched_end if matched_end is not None else open_end
                continue
            index += 1
    return spans


def markdown_reference(data, start, end, spans):
    """Markdown blob 里完整代码跨度独占的源码引用：返回相对仓库根的字节路径，不满足返 None。

    spans 为 {跨度结束字节偏移: 跨度起始字节偏移}；先按 end 查出整段代码跨度（须完整覆盖
    当前匹配且在闭合反引号处结束），再对整段跨度内容校验路径与行号，从而拒绝前缀夹带
    https://、外层更长反引号裹住内层引号、围栏代码块、奇偶反斜杠转义等非独立引用。路径
    须以 `./` 或仓库目录加斜线起始，行号为 1..99999，后缀落在 MARKDOWN_SOURCE_SUFFIXES 内。
    """
    span_start = spans.get(end)
    if span_start is None or span_start > start:
        return None
    path, sep, line = data[span_start:end].rpartition(b":")
    if not sep or not re.fullmatch(rb"[1-9][0-9]{0,4}", line):
        return None
    explicit = path.startswith(b"./")
    if explicit:
        path = path[2:]
    parts = path.split(b"/")
    if (
        any(part in (b"", b".", b"..") or not MARKDOWN_REFERENCE_SEGMENT.fullmatch(part) for part in parts)
        or len(parts) < (1 if explicit else 2)
        or not path.lower().endswith(MARKDOWN_SOURCE_SUFFIXES)
    ):
        return None
    return path


def tracked_file(trees, root, path, cache):
    """path 是否是 root 这棵树里受跟踪的普通文件。只读已扫描到的树对象，不看工作区。"""
    key = (root, path)
    if key not in cache:
        entries = trees.get(root, ())
        for part in path.split(b"/")[:-1]:
            child = next(
                (child for mode, name, child in entries if mode == b"40000" and name == part), None
            )
            entries = trees.get(child, ()) if child else ()
        leaf = path.rsplit(b"/", 1)[-1]
        cache[key] = any(
            mode in (b"100644", b"100755") and name == leaf for mode, name, _ in entries
        )
    return cache[key]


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
                md_spans = None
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
                        # 每次出现单独携带上下文：同一值的 Markdown 引用不能抵消
                        # 另一处 URL 或普通文本，按偏移绑定后随候选进入全路径检查。
                        reference = None
                        if category == "host:port":
                            if md_spans is None:
                                md_spans = markdown_code_spans(data)
                            reference = markdown_reference(data, offset, offset + len(value), md_spans)
                        blob_candidates.setdefault(oid, set()).add(
                            (category, value, is_url, reference)
                        )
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
    # 只有所有出现路径均满足例外条件时才放行该 blob。路径上的检查只看
    # （tree, 目录前缀），走一次即可；Markdown 源码引用须在包含该出现的每棵
    # 根树下解析到受跟踪的普通文件，因此含引用子树在所有根树下都必须展开。
    reference_blobs = {
        oid for oid, candidates in blob_candidates.items()
        if any(reference is not None for _, _, _, reference in candidates)
    }
    reference_trees = set()
    if reference_blobs:
        holds = {}

        def holds_reference(oid):
            # 不短路遍历整棵子树：任意一条分支含引用 blob 都必须标记所有兄弟分支所在的子树，
            # 否则不同根或不同哈希种子遍历顺序下会漏进 reference_trees。
            if oid not in holds:
                has_ref = False
                for mode, _, child in trees[oid]:
                    if mode == b"40000":
                        if holds_reference(child):
                            has_ref = True
                    elif child in reference_blobs:
                        has_ref = True
                holds[oid] = has_ref
            return holds[oid]

        for oid in sorted(root_trees):
            holds_reference(oid)
        reference_trees = {oid for oid, value in holds.items() if value}

    seen = set()
    expanded = set()
    located = set()
    tracked = {}
    stack = [(oid, b"", oid) for oid in sorted(root_trees)]
    while stack:
        oid, prefix, root = stack.pop()
        if (oid, prefix, root) in seen:
            continue
        seen.add((oid, prefix, root))
        first = (oid, prefix) not in expanded
        if not first and oid not in reference_trees:
            continue
        expanded.add((oid, prefix))
        for mode, name, child in trees[oid]:
            path = prefix + name
            if first:
                lowered = path.lower() if fingerprints else b""
                if any(value in lowered for value in fingerprints):
                    findings.add((oid, b"tree", "配置指纹"))
                for category, _, _ in generic_matches(path):
                    findings.add((oid, b"tree", category))
            if mode == b"40000":
                if first or child in reference_trees:
                    stack.append((child, path + b"/", root))
            elif child in blob_candidates and mode != b"160000":
                if first:
                    located.add(child)
                    for category, value, is_url, reference in blob_candidates[child]:
                        if reference is None and not allowed_blob_match(path, category, value, is_url):
                            findings.add((child, b"blob", category))
                if child in reference_blobs:
                    is_regular_md = mode in (b"100644", b"100755") and path.endswith(b".md")
                    for category, value, is_url, reference in blob_candidates[child]:
                        if reference is None or allowed_blob_match(path, category, value, is_url):
                            continue
                        if not is_regular_md or not tracked_file(trees, root, reference, tracked):
                            findings.add((child, b"blob", category))
    for oid in blob_candidates.keys() - located:
        for category, _, _, _ in blob_candidates[oid]:
            findings.add((oid, b"blob", category))
    if {oid for oid, _, _ in seen} != trees.keys():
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
