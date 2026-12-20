"""Scan the Git objects selected for a GitHub release. Uses only local Git plumbing.

用法：
    release_fingerprint_scan.py <对象 ID>...            发版用：全部可达对象上的命中都拦截
    release_fingerprint_scan.py --new-only <对象 ID>...  推送钩子用：只拦截新增 Git 对象上的命中
"""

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
    # [2001:db8::1] 是 RFC 3849 文档地址，只出现在已删除的旧发版自测的历史 blob 里
    (b"[2001:db8::1]", b"8443"),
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
HTML_OPEN_PI_RE = re.compile(rb"^ {0,3}<\?")
HTML_OPEN_DECL_RE = re.compile(rb"^ {0,3}<![A-Za-z]")
HTML_OPEN_CDATA_RE = re.compile(rb"^ {0,3}<!\[CDATA\[")
HTML_OPEN_RAW_RE = re.compile(rb"^ {0,3}<(?:pre|script|style|textarea)(?:[ \t>]|$)", re.I)
HTML_CLOSE_RAW_RE = re.compile(rb"</(?:pre|script|style|textarea)>", re.I)
HTML_TYPE6_RE = re.compile(
    rb"^ {0,3}</?(?:address|article|aside|base|basefont|blockquote|body|caption|center|"
    rb"col|colgroup|dd|details|dialog|dir|div|dl|dt|fieldset|figcaption|figure|footer|"
    rb"form|frame|frameset|h1|h2|h3|h4|h5|h6|head|header|hr|html|iframe|legend|li|link|"
    rb"main|menu|menuitem|nav|noframes|ol|optgroup|option|p|param|search|section|summary|"
    rb"table|tbody|td|tfoot|th|thead|title|tr|track|ul)(?:[ \t>]|/>|$)",
    re.I,
)
HTML_TAG_ATTR = rb"(?:[ \t\r\n]+[a-zA-Z_:][a-zA-Z0-9_.:-]*(?:[ \t\r\n]*=[ \t\r\n]*(?:[^\s\"'=<>`]+|'[^']*'|\"[^\"]*\"))?)"
HTML_TYPE7_RE = re.compile(
    rb"^ {0,3}(?:<[a-zA-Z][a-zA-Z0-9-]*" + HTML_TAG_ATTR + rb"*[ \t\r\n]*/?>|"
    rb"</[a-zA-Z][a-zA-Z0-9-]*[ \t\r\n]*>)[ \t]*$"
)
INLINE_HTML_RE = re.compile(
    rb"<!-->|<!--->|<!--[\s\S]*?-->|<\?[\s\S]*?\?>|<![A-Za-z][^>]*>|<!\[CDATA\[[\s\S]*?\]\]>|"
    rb"<[a-zA-Z][a-zA-Z0-9+.-]{1,31}:[^\x00-\x20<>]*>|"
    rb"<[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*>|"
    rb"<[a-zA-Z][a-zA-Z0-9-]*" + HTML_TAG_ATTR + rb"*[ \t\r\n]*/?>|"
    rb"</[a-zA-Z][a-zA-Z0-9-]*[ \t\r\n]*>"
)
LIST_MARKER_RE = re.compile(rb"^( {0,3})([-+*]|([0-9]{1,9})([.)]))")
ASCII_PUNCTUATION = frozenset(b"!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~")


class _LineCursor:
    """带虚拟列展开的 CommonMark 单行光标：处理 Tab 停止位及 `>` / 列表标记部分吞掉的 Tab 列。"""

    def __init__(self, raw, base_pos):
        self.raw = raw
        self.base_pos = base_pos
        self.idx = 0
        self.col = 0
        self.vspaces = 0

    def peek_indent(self):
        cols = self.vspaces
        i = self.idx
        c = self.col + self.vspaces
        while i < len(self.raw):
            b = self.raw[i]
            if b == 32:
                cols += 1
                c += 1
            elif b == 9:
                w = 4 - (c % 4)
                cols += w
                c += w
            else:
                break
            i += 1
        return cols

    def consume_columns(self, target):
        taken = 0
        while taken < target:
            if self.vspaces > 0:
                use = min(self.vspaces, target - taken)
                self.vspaces -= use
                self.col += use
                taken += use
            elif self.idx < len(self.raw) and self.raw[self.idx] in (32, 9):
                b = self.raw[self.idx]
                w = 1 if b == 32 else 4 - (self.col % 4)
                self.idx += 1
                if taken + w <= target:
                    self.col += w
                    taken += w
                else:
                    use = target - taken
                    self.col += use
                    self.vspaces = w - use
                    taken += use
            else:
                return False
        return True

    def consume_ws(self):
        while self.idx < len(self.raw) and self.raw[self.idx] in (32, 9):
            if self.raw[self.idx] == 32:
                self.col += 1
            else:
                self.col += 4 - (self.col % 4)
            self.idx += 1
        self.vspaces = 0

    def is_blank(self):
        return self.idx >= len(self.raw) or not self.raw[self.idx:].strip(b" \t")

    def rest(self):
        return (b" " * self.vspaces) + self.raw[self.idx:]

    def content_start(self):
        # 虚拟空格仅作缩进占位，真实字节正文从 idx 开始（若整段由虚拟空格填充则指向 idx）。
        return self.base_pos + self.idx

    def save(self):
        return (self.idx, self.col, self.vspaces)

    def restore(self, state):
        self.idx, self.col, self.vspaces = state


def _match_blockquote(cur):
    indent = cur.peek_indent()
    if indent > 3:
        return False
    saved = cur.save()
    cur.consume_columns(indent)
    if cur.idx < len(cur.raw) and cur.raw[cur.idx] == 62:  # '>'
        cur.idx += 1
        cur.col += 1
        if cur.idx < len(cur.raw) and cur.raw[cur.idx] in (32, 9):
            cur.consume_columns(1)
        return True
    cur.restore(saved)
    return False


def _match_list_marker(cur, in_paragraph):
    indent = cur.peek_indent()
    if indent > 3:
        return None
    saved = cur.save()
    cur.consume_columns(indent)
    m = re.match(rb"^([-+*]|([0-9]{1,9})([.)]))", cur.raw[cur.idx:])
    if not m:
        cur.restore(saved)
        return None
    marker_len = len(m.group(0))
    num = m.group(2)
    cur.idx += marker_len
    cur.col += marker_len
    spaces_after = cur.peek_indent()
    is_eol = cur.is_blank()
    if spaces_after == 0 and not is_eol:
        cur.restore(saved)
        return None
    if in_paragraph and ((num is not None and int(num) != 1) or is_eol):
        cur.restore(saved)
        return None
    if is_eol or spaces_after >= 5:
        padding = 1 if spaces_after > 0 else 0
        if padding:
            cur.consume_columns(padding)
        req_indent = cur.col if is_eol else (cur.col - (spaces_after - 1))
        # 上面已把 col 移到首个空白之后，实际列表内容缩进为标记宽 + 1
        req_indent = indent + marker_len + 1
    else:
        cur.consume_columns(spaces_after)
        req_indent = indent + marker_len + spaces_after
    return req_indent


def _html_stop_condition(tail, in_paragraph):
    if HTML_OPEN_COMMENT_RE.match(tail):
        return ("comment", b"-->" in tail[4:])
    if HTML_OPEN_PI_RE.match(tail):
        return ("pi", b"?>" in tail[2:])
    if HTML_OPEN_DECL_RE.match(tail):
        return ("decl", b">" in tail[2:])
    if HTML_OPEN_CDATA_RE.match(tail):
        return ("cdata", b"]]>" in tail[9:])
    if HTML_OPEN_RAW_RE.match(tail):
        return ("raw", bool(HTML_CLOSE_RAW_RE.search(tail)))
    if HTML_TYPE6_RE.match(tail):
        return ("blank", False)
    if not in_paragraph and HTML_TYPE7_RE.match(tail):
        return ("blank", False)
    return None


def _html_line_closes(kind, raw_line):
    if kind == "comment":
        return b"-->" in raw_line
    if kind == "pi":
        return b"?>" in raw_line
    if kind == "decl":
        return b">" in raw_line
    if kind == "cdata":
        return b"]]>" in raw_line
    if kind == "raw":
        return bool(HTML_CLOSE_RAW_RE.search(raw_line))
    return False


def _match_valid_fence_open(line):
    fm = FENCE_OPEN_RE.match(line)
    if fm and not (fm.group(1).startswith(b"`") and b"`" in fm.group(2)):
        return fm
    return None


def _skip_opt_ws_one_nl(buf, pos):
    n = len(buf)
    start = pos
    while pos < n and buf[pos] in (32, 9):
        pos += 1
    had_nl = False
    if pos < n and buf[pos] in (10, 13):
        had_nl = True
        pos += 2 if buf[pos : pos + 2] == b"\r\n" else 1
        while pos < n and buf[pos] in (32, 9):
            pos += 1
    return pos, had_nl, pos > start


def _match_line_end(buf, pos):
    n = len(buf)
    while pos < n and buf[pos] in (32, 9):
        pos += 1
    if pos == n:
        return pos
    if buf[pos] == 13:
        return pos + 2 if pos + 1 < n and buf[pos + 1] == 10 else pos + 1
    if buf[pos] == 10:
        return pos + 1
    return None


def _normalize_label(raw):
    return re.sub(r"[ \t\r\n]+", " ", raw.decode("utf-8", "surrogateescape").strip(" \t\r\n")).casefold()


def _utf8_char_step(buf, i):
    b = buf[i]
    if b < 0x80 or b < 0xC2:
        return 1
    n = len(buf)
    width = 2 if b < 0xE0 else (3 if b < 0xF0 else (4 if b < 0xF5 else 1))
    if i + width <= n and all(0x80 <= buf[j] <= 0xBF for j in range(i + 1, i + width)):
        return width
    return 1


def _parse_link_label(buf, pos):
    n = len(buf)
    if pos >= n or buf[pos] != 91:
        return None
    i = pos + 1
    chars = 0
    has_non_ws = False
    while i < n and chars <= 999:
        b = buf[i]
        if b == 92 and i + 1 < n:
            chars += 1
            if buf[i + 1] not in (10, 13):
                has_non_ws = True
            step = _utf8_char_step(buf, i + 1)
            chars += 1
            if chars > 999:
                return None
            i += 1 + step
            continue
        if b == 91:
            return None
        if b == 93:
            if not has_non_ws:
                return None
            return i + 1, _normalize_label(buf[pos + 1 : i])
        step = _utf8_char_step(buf, i)
        chars += 1
        if chars > 999:
            return None
        if b not in (32, 9, 10, 13):
            has_non_ws = True
        i += step
    return None


def _parse_link_dest(buf, pos, allow_empty=False):
    n = len(buf)
    if pos >= n:
        return pos if allow_empty else None
    if buf[pos] == 60:  # '<'
        i = pos + 1
        while i < n:
            b = buf[i]
            if b == 92 and i + 1 < n and buf[i + 1] not in (10, 13):
                i += 2
                continue
            if b in (60, 10, 13):
                return None
            if b == 62:
                return i + 1
            i += 1
        return None
    i = pos
    parens = 0
    while i < n:
        b = buf[i]
        if b <= 32 or b == 127:
            break
        if b == 92 and i + 1 < n and buf[i + 1] in ASCII_PUNCTUATION:
            i += 2
            continue
        if b == 40:
            parens += 1
            if parens > 32:
                return None
        elif b == 41:
            if parens == 0:
                break
            parens -= 1
        i += 1
    if parens != 0:
        return None
    if i == pos and not allow_empty:
        return None
    return i


def _parse_link_title(buf, pos):
    n = len(buf)
    if pos >= n or buf[pos] not in (34, 39, 40):
        return None
    close_b = 41 if buf[pos] == 40 else buf[pos]
    i = pos + 1
    while i < n:
        b = buf[i]
        if b == 92 and i + 1 < n and buf[i + 1] in ASCII_PUNCTUATION:
            i += 2
            continue
        if close_b == 41 and b == 40:
            return None
        if b == close_b:
            return i + 1
        i += 1
    return None


def _match_link_ref_def(buf, pos):
    n = len(buf)
    if pos >= n or (pos > 0 and buf[pos - 1] not in (10, 13)):
        return None
    spaces = 0
    while spaces < 3 and pos < n and buf[pos] == 32:
        spaces += 1
        pos += 1
    lbl = _parse_link_label(buf, pos)
    if lbl is None:
        return None
    after_lbl, norm = lbl
    if after_lbl >= n or buf[after_lbl] != 58:  # ':'
        return None
    after_ws, _, _ = _skip_opt_ws_one_nl(buf, after_lbl + 1)
    dest_end = _parse_link_dest(buf, after_ws, allow_empty=False)
    if dest_end is None:
        return None
    eol_after_dest = _match_line_end(buf, dest_end)
    ws_end, _, had_ws = _skip_opt_ws_one_nl(buf, dest_end)
    if had_ws and ws_end < n and buf[ws_end] in (34, 39, 40):
        title_end = _parse_link_title(buf, ws_end)
        if title_end is not None:
            eol_after_title = _match_line_end(buf, title_end)
            if eol_after_title is not None:
                return eol_after_title, norm
    if eol_after_dest is not None:
        return eol_after_dest, norm
    return None


def _parse_inline_link_tail(buf, pos):
    n = len(buf)
    if pos >= n or buf[pos] != 40:  # '('
        return None
    cur, _, _ = _skip_opt_ws_one_nl(buf, pos + 1)
    if cur < n and buf[cur] == 41:
        return cur + 1
    dest_end = _parse_link_dest(buf, cur, allow_empty=False)
    if dest_end is None:
        return None
    ws_end, _, had_ws = _skip_opt_ws_one_nl(buf, dest_end)
    if ws_end < n and buf[ws_end] == 41:
        return ws_end + 1
    if had_ws and ws_end < n and buf[ws_end] in (34, 39, 40):
        title_end = _parse_link_title(buf, ws_end)
        if title_end is None:
            return None
        after_title, _, _ = _skip_opt_ws_one_nl(buf, title_end)
        if after_title < n and buf[after_title] == 41:
            return after_title + 1
    return None


def markdown_code_spans(data):
    """按 CommonMark 块级容器栈与行内左起优先级提取真实内联代码跨度 {(end, start)}。

    依次维护引用块 `>` 与列表容器栈（含缩进与标记后 >=5 空格缩进代码规则）、容器内/顶层围栏、
    HTML 块类型 1–7、ATX 标题、Setext 下划线（仅同容器非惰性续行）与主题分割线；段落按去容器
    前缀后的字节块映射回原始偏移，行内左起等优先级处理反斜杠转义、HTML 标签/注释/PI/CDATA/
    自动链接与反引号跨度。
    """
    inline_blocks = []  # [list[(start_byte, end_byte)]]
    containers = []     # [{"kind": "bq"|"list", "indent": int}]
    leaf = None         # None | {"kind": "para", "chunks": [...], "owner": int} | {"kind": "fence", ...} | {"kind": "html", ...}
    pos = 0

    def close_leaf():
        nonlocal leaf
        if leaf is not None and leaf["kind"] == "para" and leaf["chunks"]:
            inline_blocks.append((True, leaf["chunks"]))
        leaf = None

    def close_to(depth):
        nonlocal containers
        if leaf is not None and leaf["owner"] > depth:
            close_leaf()
        containers = containers[:depth]

    for line in data.splitlines(keepends=True):
        line_end = pos + len(line)
        stripped = line.rstrip(b"\r\n")
        cur = _LineCursor(stripped, pos)

        # 1. 匹配既有容器栈（如果正在开放围栏或类型 1-5 HTML 块内，仅匹配到其所属容器深度之外？不，
        #    仍需匹配所有已打开容器以检查容器是否继续存在；但若内部多出 `>` 不能在围栏内新建容器）。
        matched = 0
        for frame in containers:
            if frame["kind"] == "bq":
                if not _match_blockquote(cur):
                    break
            else:
                if cur.is_blank():
                    cur.consume_ws()
                    matched += 1
                    continue
                if cur.peek_indent() < frame["indent"]:
                    break
                cur.consume_columns(frame["indent"])
            matched += 1

        all_matched = matched == len(containers)

        # 如果仍在类型 1-5 HTML 块或围栏中：容器退出则同步关闭叶块；否则在所属容器内按原始行判断是否闭合
        if leaf is not None and leaf["kind"] == "html" and leaf["sub"] != "blank":
            if not all_matched:
                close_to(matched)
            else:
                if _html_line_closes(leaf["sub"], cur.rest()):
                    leaf = None
                pos = line_end
                continue

        if leaf is not None and leaf["kind"] == "fence":
            if not all_matched:
                close_to(matched)
            else:
                indent = cur.peek_indent()
                saved = cur.save()
                if indent <= 3:
                    cur.consume_columns(indent)
                    rem = cur.rest()
                    if rem.startswith(leaf["char"] * leaf["len"]) and rem.lstrip(leaf["char"]).strip(b" \t") == b"":
                        leaf = None
                        pos = line_end
                        continue
                cur.restore(saved)
                pos = line_end
                continue

        # 空行结束段落、type 6/7 HTML 块，并回退仅由空行切开的无关惰性状态
        if cur.is_blank():
            close_to(matched)
            if leaf is not None and (leaf["kind"] == "para" or (leaf["kind"] == "html" and leaf["sub"] == "blank")):
                close_leaf()
            pos = line_end
            continue

        # 2. 如果不在未匹配容器的段落惰性续行上（或先试探新容器/叶块打开），关闭未匹配容器的边界按叶类型分流
        #    检查能否在 cur 处开启新容器或中断段落的叶块：
        if leaf is not None and leaf["kind"] == "html" and leaf["sub"] == "blank":
            if not all_matched:
                close_to(matched)
            else:
                pos = line_end
                continue

        # 先尝试容器闭合前的新容器/叶块（在 CommonMark 中，任何能打开的容器或中断段落的叶块都会结束惰性段落）
        in_para = leaf is not None and leaf["kind"] == "para"
        new_containers = []
        scan_cur = _LineCursor(stripped, pos)
        scan_cur.idx, scan_cur.col, scan_cur.vspaces = cur.save()
        opened_new_container = False
        while True:
            if scan_cur.peek_indent() >= 4:
                break
            if _match_blockquote(scan_cur):
                new_containers.append({"kind": "bq", "indent": 0})
                opened_new_container = True
                continue
            if scan_cur.peek_indent() < 4 and THEMATIC_RE.match(scan_cur.rest()):
                break
            li = _match_list_marker(scan_cur, in_paragraph=(in_para and not opened_new_container))
            if li is not None:
                new_containers.append({"kind": "list", "indent": li})
                opened_new_container = True
                continue
            break

        if not all_matched:
            # 没有开启新容器且正在段落中：查看剩下的 tail 是否中断段落（有效围栏、ATX、主题线、HTML 1-6）
            tail = scan_cur.rest() if opened_new_container else cur.rest()
            t_indent = scan_cur.peek_indent() if opened_new_container else cur.peek_indent()
            interrupts = opened_new_container or (
                t_indent <= 3 and (
                    _match_valid_fence_open(tail) is not None
                    or bool(ATX_HEADING_RE.match(tail))
                    or bool(THEMATIC_RE.match(tail))
                    or _html_stop_condition(tail, in_paragraph=True) is not None
                )
            )
            if in_para and not interrupts:
                # 真正的惰性续行：保留在当前段落里（不能做 Setext 下划线、不改容器栈）
                cur.consume_columns(min(cur.peek_indent(), 3))
                leaf["chunks"].append((cur.content_start(), line_end))
                pos = line_end
                continue
            close_to(matched)
            in_para = leaf is not None and leaf["kind"] == "para"

        if opened_new_container:
            close_leaf()
            in_para = False
            containers.extend(new_containers)
            cur = scan_cur

        tail = cur.rest()
        t_indent = cur.peek_indent()

        if cur.is_blank():
            close_leaf()
            pos = line_end
            continue

        # 缩进代码块（>=4 列，不中断段落）
        if t_indent >= 4:
            if in_para:
                cur.consume_columns(t_indent)
                leaf["chunks"].append((cur.content_start(), line_end))
            pos = line_end
            continue

        # 在 0..3 缩进内匹配叶块
        if fm := _match_valid_fence_open(tail):
            marker = fm.group(1)
            close_leaf()
            leaf = {"kind": "fence", "char": marker[:1], "len": len(marker), "owner": len(containers)}
            pos = line_end
            continue

        if ATX_HEADING_RE.match(tail):
            close_leaf()
            cur.consume_columns(t_indent)
            hm = re.match(rb"^#{1,6}(?:[ \t]+|[ \t]*$)", cur.raw[cur.idx:])
            if hm:
                inline_blocks.append((False, [(cur.content_start() + hm.end(), line_end)]))
            pos = line_end
            continue

        if in_para and SETEXT_RE.match(tail):
            # 同容器非惰性续行 Setext 标题下划线（注意：如果同时符合 thematic break，在 CommonMark 中 Setext 优先）
            leaf["chunks"].append((line_end, line_end))
            close_leaf()
            pos = line_end
            continue

        if THEMATIC_RE.match(tail):
            close_leaf()
            pos = line_end
            continue

        if hc := _html_stop_condition(tail, in_paragraph=in_para):
            close_leaf()
            sub, already_closed = hc
            if not already_closed:
                leaf = {"kind": "html", "sub": sub, "owner": len(containers)}
            pos = line_end
            continue

        cur.consume_columns(t_indent)
        chunk = (cur.content_start(), line_end)
        if not in_para:
            leaf = {"kind": "para", "chunks": [chunk], "owner": len(containers)}
        else:
            leaf["chunks"].append(chunk)
        pos = line_end

    close_leaf()

    defined_labels = set()
    paragraphs = []
    for allow_ref_defs, chunks in inline_blocks:
        if len(chunks) == 1:
            s0, e0 = chunks[0]
            buf = data[s0:e0]
            offsets = None
        else:
            buf = b"".join(data[s:e] for s, e in chunks)
            offsets = [i for s, e in chunks for i in range(s, e)]
            s0 = 0
        trim = 0
        if allow_ref_defs:
            while (ref_def := _match_link_ref_def(buf, trim)) is not None:
                trim, norm = ref_def
                defined_labels.add(norm)
        if trim:
            buf = buf[trim:]
            if offsets is None:
                s0 += trim
            else:
                offsets = offsets[trim:]
        if buf:
            paragraphs.append((buf, s0, offsets))

    spans = {}
    for buf, s0, offsets in paragraphs:
        end = len(buf)
        index = 0
        brackets = []
        while index < end:
            byte = buf[index]
            if byte == 92:  # '\\'
                if index + 1 < end and buf[index + 1] in ASCII_PUNCTUATION:
                    index += 2
                else:
                    index += 1
                continue
            if byte == 60:  # '<' 行内 HTML 注释 / PI / 声明 / CDATA / 自动链接 / 标签
                if hm := INLINE_HTML_RE.match(buf, index):
                    index = hm.end()
                    continue
            if byte == 33 and index + 1 < end and buf[index + 1] == 91:  # '!['
                brackets.append({"is_image": True, "active": True, "pos": index + 1})
                index += 2
                continue
            if byte == 91:  # '['
                brackets.append({"is_image": False, "active": True, "pos": index})
                index += 1
                continue
            if byte == 93:  # ']'
                if brackets:
                    opener = brackets.pop()
                    if opener["active"]:
                        matched_end = None
                        try_shortcut = True
                        if index + 1 < end and buf[index + 1] == 40:  # '(...)' 行内链接/图片
                            matched_end = _parse_inline_link_tail(buf, index + 1)
                        elif index + 1 < end and buf[index + 1] == 91:  # '[...]' 完整或折叠引用链接
                            if index + 2 < end and buf[index + 2] == 93:  # '[]' 折叠引用
                                self_lbl = _parse_link_label(buf, opener["pos"])
                                if self_lbl is not None and self_lbl[0] == index + 1 and self_lbl[1] in defined_labels:
                                    matched_end = index + 3
                                try_shortcut = False
                            else:
                                ref_lbl = _parse_link_label(buf, index + 1)
                                if ref_lbl is not None:
                                    try_shortcut = False
                                    if ref_lbl[1] in defined_labels:
                                        matched_end = ref_lbl[0]
                        if matched_end is None and try_shortcut:  # 简写引用（含行内尾解析失败后的回退；语法有效但未定义第二标签阻止回退）
                            self_lbl = _parse_link_label(buf, opener["pos"])
                            if self_lbl is not None and self_lbl[0] == index + 1 and self_lbl[1] in defined_labels:
                                matched_end = index + 1
                        if matched_end is not None:
                            if not opener["is_image"]:
                                for frame in brackets:
                                    if not frame["is_image"]:
                                        frame["active"] = False
                            index = matched_end
                            continue
                index += 1
                continue
            if byte == 96:  # '`'
                open_end = index + 1
                while open_end < end and buf[open_end] == 96:
                    open_end += 1
                need = open_end - index
                cursor = open_end
                matched_end = None
                while cursor < end:
                    if buf[cursor] == 96:
                        close_end = cursor + 1
                        while close_end < end and buf[close_end] == 96:
                            close_end += 1
                        if close_end - cursor == need:
                            matched_end = close_end
                            if offsets is None:
                                spans[s0 + cursor] = s0 + open_end
                            elif cursor > open_end:
                                spans[offsets[cursor]] = offsets[open_end]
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
# Python 字节码（*.pyc / *.pyo，或 __pycache__/ 目录下的任何文件）里嵌着导入时的检出绝对路径，
# 前面恰好是长度字节，「/home/」规则看不到边界；内容又是二进制，所以按路径整类拦下（D-059）。
BYTECODE_PATH = re.compile(rb"(?:^|/)__pycache__/|[^/]*\.py[co]\Z")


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


def check_objects(object_ids, roots, fingerprints, content_ids=None, path_hits=None):
    # content_ids 给定时只对这些对象的内容跑模式（推送钩子用：历史对象上的命中已在远端，
    # 只报新增对象）。树仍全部展开，路径放行判断与完整性核对不变。
    # path_hits 给定时写入 {tree 对象 ID: {(路径, 类别)}}，供调用方判断树路径命中是不是新增的。
    public_commits = set(git_output("rev-list", PUBLISHED_V070)) if PUBLISHED_V070 in object_ids else set()
    trees = {}
    tree_hits = {}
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

                scan_content = content_ids is None or oid in content_ids
                lowered = (data.lower() if fingerprints else b"") if scan_content else b""
                if any(value in lowered for value in fingerprints):
                    findings.add((oid, kind, "配置指纹"))
                identity_end = data.find(b"\n\n") if oid in public_commits else -1
                md_spans = None
                for category, value, offset in generic_matches(data) if scan_content else ():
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
                    tree_hits.setdefault(oid, set()).add((path, "配置指纹"))
                if BYTECODE_PATH.search(path):
                    findings.add((oid, b"tree", "bytecode"))
                    tree_hits.setdefault(oid, set()).add((path, "bytecode"))
                for category, _, _ in generic_matches(path):
                    findings.add((oid, b"tree", category))
                    tree_hits.setdefault(oid, set()).add((path, category))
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
    if path_hits is not None:
        path_hits.update(tree_hits)
    return findings


def historical_paths():
    """远端跟踪引用可达的历史里出现过的全部路径：每个文件路径和它的每一级上级目录（字节集合）。

    与「新增对象」用同一组引用（--remotes）：推送钩子运行时远端跟踪引用还是推送前的状态。
    """
    data = subprocess.check_output(
        ("git", "log", "--remotes", "-m", "--format=", "--name-only", "-z", "--no-renames"),
        env=GIT_ENV, stderr=subprocess.DEVNULL,
    )
    paths = set()
    for name in data.split(b"\0"):
        while name:
            paths.add(name)
            name = name.rpartition(b"/")[0]
    return paths


def main():
    fingerprints = load_fingerprints(Path(__file__).with_name("release.fingerprints"))
    coverage = "通用模式 + 本机配置指纹" if fingerprints else "仅通用模式（未配置本机指纹文件）"
    print(f">>> GitHub 指纹扫描：{coverage}", flush=True)
    if git_output("rev-parse", "--is-shallow-repository") != [b"false"]:
        raise ScanError("浅克隆无法扫描全部可达历史")
    roots = sys.argv[1:]
    new_only = bool(roots) and roots[0] == "--new-only"
    if new_only:
        roots = roots[1:]
        print(">>> 只把新增 Git 对象上的命中算数（推送钩子；历史命中已在远端，只给说明）", flush=True)
    if not roots or any(not re.fullmatch(r"[a-f0-9]{40}|[a-f0-9]{64}", oid) for oid in roots):
        raise ScanError("待推送 Git 对象 ID 非法")
    rev_list = ("rev-list", "--objects", "--no-object-names", "--missing=error", *roots)
    object_ids = git_output(*rev_list)
    # 新增对象：从待推提交可达、但不可从任何远端跟踪引用到达。推送钩子运行时远端跟踪引用
    # 仍是推送前的状态。
    new_ids = set(git_output(*rev_list, "--not", "--remotes")) if new_only else set()
    if not new_ids <= set(object_ids):
        raise ScanError("新增对象不在可达范围内")
    tree_hits = {}
    findings = check_objects(
        object_ids, {oid.encode() for oid in roots}, fingerprints,
        new_ids if new_only else None, tree_hits,
    )
    if new_only:
        # 树路径命中按完整路径判断新旧：新提交的根树会原样带着远端已有的路径，不算新增。路径以远端跟踪
        # 引用可达的全部历史为准，不看 tree 对象的新旧——远端已有的子树被挪到新目录下时，对象还是旧的，
        # 完整路径却是新的。对象新旧只用于 blob / commit / tag。
        old_paths = None

        def is_new(finding):
            nonlocal old_paths
            oid, kind, category = finding
            if kind == b"tree":
                if old_paths is None:
                    old_paths = historical_paths()
                if not any(pair[0] not in old_paths for pair in tree_hits.get(oid, ()) if pair[1] == category):
                    return False
                return True
            return oid in new_ids

        fresh = sorted(finding for finding in findings if is_new(finding))
        known = len(findings) - len(fresh)
        for oid, kind, category in fresh[:20]:
            print(f"FAIL GitHub 指纹扫描：{category} 命中 ({kind.decode()} {oid.decode()})", file=sys.stderr)
        if fresh:
            raise ScanError(f"发现 {len(fresh)} 处新增对象类别命中，拒绝推送")
        print(f"OK   GitHub 指纹扫描通过（{len(object_ids)} 个可达对象，其中 {len(new_ids)} 个新增对象）")
        if known:
            print(f"NOTE GitHub 指纹扫描：历史对象里另有 {known} 处命中已在远端，本次不重复报告")
        return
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
