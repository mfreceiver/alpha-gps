"""架构守卫（docs/audit-2026-12-plan.md F-A07）：按源集、Kotlin package 与引用目标检查依赖方向。

只读四个生产源集（app/src/main、app/src/debug、sharednew/src/commonMain、sharednew/src/androidMain）里
被 git 跟踪或新建且未被忽略的 *.kt / *.java。逐词读取 package、import（含 as 别名与 * 星号导入）和
代码里的全限定名（含字符串模板里的代码）；注释、KDoc、字符串不读。每条命中一行：

    <规则 ID> <源集>/<文件路径>:<行号> → <目标完整限定符>

命中与基线 docs/architecture-guard-baseline.txt 做多重集合逐键比对，键 =
规则 ID | 源集 | 文件路径 | 目标完整限定符 | 次数。出现新键或次数增长即失败；--strict 另要求基线里
没有已消失或计数下降的键；--update-baseline 只做差集和减计数。基线相对 HEAD 里已提交的版本按
（规则, 目标）合计只降不升：手改基线放行新越界会在提交前被拒绝；提交之后才出现的增量只能靠复审
提交差异发现。

守卫是源码层面的约束，不解析类型：同包内的引用、经别的对象转发的依赖、反射与回调时序都不在范围内。
"""
import argparse
from collections import Counter
import os
from pathlib import Path
import re
import subprocess
import sys

NAME = "architecture_guard"
LABEL = "architecture-guard"
MAIN_SOURCE_SET = "app/src/main"
DEBUG_SOURCE_SET = "app/src/debug"
APP_SOURCE_SETS = (MAIN_SOURCE_SET, DEBUG_SOURCE_SET)
LIB_SOURCE_SETS = ("sharednew/src/commonMain", "sharednew/src/androidMain")
SOURCE_SETS = APP_SOURCE_SETS + LIB_SOURCE_SETS
APP_PACKAGE = "com.saschl.cameragps"
LIB_PACKAGE = "com.sasch.cameragps.sharednew"  # 公共库的包不在应用包之下，两者是并列的
COMPOSE_PACKAGE = "androidx.compose"
PLATFORM_PACKAGES = ("android.", "java.", "javax.")
PLATFORM_ROOTS = tuple(package[:-1] for package in PLATFORM_PACKAGES)  # 星号导入 android.* 的目标只剩包名
SOURCE_SUFFIXES = (".kt", ".java")
# 路径里出现这些目录名的不扫：构建产物目录。第三方代码目前不在四个源集里，出现时在这里显式登记。
EXCLUDED_DIRS = ("build",)
DEFAULT_BASELINE = "docs/architecture-guard-baseline.txt"
BASELINE_HEADER = (
    "# architecture_guard.sh 基线：规则 ID | 源集 | 文件路径（相对源集） | 目标完整限定符 | 次数。",
    "# 只允许下降：修好一处就下调或删掉对应行；新越界不得加行（脚本按（规则, 目标）合计与 HEAD 里已提交的基线比对）。",
    "# --strict 要求基线与当前扫描一致；--update-baseline 只做差集和减计数，注释行原样保留。",
)
# 一条命中只记第一个符合的规则，顺序：R7 → R1 → R2 → R3 → R4 → R5 → R6。
RULES = (
    ("R1", "应用的 service 包", "应用的 ui 包、公共库的 ui 包"),
    ("R2", "公共库的 remote/wifi 包", "公共库的 bluetooth、公共库的 ui 包、界面框架 androidx.compose、应用"),
    ("R3", "公共库的 bluetooth 包", "公共库的 remote/wifi"),
    ("R4", "公共库（全部）", "应用"),
    ("R5", "公共库", "Android 平台 API（android.、java.、javax.）；androidMain 源集与 *.android.kt 不计"),
    ("R6", "应用的 ui 包", "android.bluetooth、android.companion"),
    ("R7", "应用的 main 源集、公共库", "只存在于 app/src/debug 源集的包"),
)
RULE_INDEX = {rule: index for index, (rule, _, _) in enumerate(RULES)}
SET_INDEX = {source_set: index for index, source_set in enumerate(SOURCE_SETS)}

# 与 scripts/ui_motion_guard.sh 相同的 Kotlin 词法规则：注释、字符串、字符字面量、反引号名单独成词。
TOKEN = re.compile(r'//[^\n]*|/\*|"""|"|\'(?:\\u[\da-fA-F]{4}|\\[^\n]|[^\'\\\n])\'|'
                   r'`[^`\n]+`|\w+|->|\S')
COMMENT_EDGE = re.compile(r"/\*|\*/")
STRING_EDGES = {'"': re.compile(r'\\[\s\S]|"|\$\{'), '"""': re.compile(r'"{3,}|\$\{')}
IDENTIFIER = re.compile(r"[^\W\d]\w*")
QUALIFIED = re.compile(r"[^\W\d]\w*(?:\.[^\W\d]\w*)*(?:\.\*)?")
COUNT = re.compile(r"[1-9]\d*")


def report(message):
    """诊断信息走 stderr；先刷新 stdout，重定向到同一个文件时行序才与发生顺序一致。"""
    sys.stdout.flush()
    print(message, file=sys.stderr)


class Tokens:
    """把源码切成 (token, 行号)：注释丢掉，字符串与字符字面量记作 <literal>，模板里的代码照常产出。"""

    def __init__(self, source):
        self.source = source
        self.index = 0
        self.line = 1

    def advance(self, end):
        self.line += self.source.count("\n", self.index, end)
        self.index = end

    def skip_comment(self):
        depth = 1
        for edge in COMMENT_EDGE.finditer(self.source, self.index):
            depth += 1 if edge[0] == "/*" else -1
            if depth == 0:
                self.advance(edge.end())
                return
        raise ValueError(f"第 {self.line} 行的块注释未结束")

    def string_code(self, quote):
        edges = STRING_EDGES[quote]
        while edge := edges.search(self.source, self.index):
            self.advance(edge.end())
            if edge[0].startswith('"'):
                return
            if edge[0] == "${":
                yield "{", self.line
                yield from self.code(in_template=True)
        raise ValueError(f"第 {self.line} 行的字符串未结束")

    def code(self, in_template=False):
        braces = 0
        while match := TOKEN.search(self.source, self.index):
            self.advance(match.start())
            token, line = match[0], self.line
            self.advance(match.end())
            if token.startswith("//"):
                continue
            if token == "/*":
                self.skip_comment()
                continue
            if token in STRING_EDGES:
                yield "<literal>", line
                yield from self.string_code(token)
                yield "<literal>", self.line
                continue
            if token.startswith("'"):
                token = "<literal>"
            yield token, line
            if in_template:
                if token == "{":
                    braces += 1
                elif token == "}":
                    if braces == 0:
                        return
                    braces -= 1
        if in_template:
            raise ValueError(f"第 {self.line} 行的字符串模板未结束")


def word(token):
    """反引号包住的名字去掉反引号，其它原样。"""
    if len(token) > 2 and token.startswith("`") and token.endswith("`"):
        return token[1:-1]
    return token


def is_identifier(token):
    return IDENTIFIER.fullmatch(word(token)) is not None


def parse_directive(tokens, start):
    """tokens[start] 是 package 或 import；返回 (限定符, 结束下标)。import 的 as 别名不进目标。"""
    keyword = tokens[start][0]
    line = tokens[start][1]
    index = start + 1

    def current():
        return tokens[index] if index < len(tokens) else ("<end>", -1)

    def take_name():
        nonlocal index
        token, token_line = current()
        if token_line != line or not is_identifier(token):
            raise ValueError(f"第 {line} 行的 {keyword} 无法解析")
        index += 1
        return word(token)

    parts = [take_name()]
    star = False
    while current()[0] == "." and current()[1] == line and not star:
        index += 1
        if keyword == "import" and current()[0] == "*" and current()[1] == line:
            parts.append("*")
            star = True
            index += 1
        else:
            parts.append(take_name())
    if keyword == "import" and current()[0] == "as" and current()[1] == line:
        if star:
            raise ValueError(f"第 {line} 行的 import 无法解析")
        index += 1
        take_name()
    if current()[0] == ";" and current()[1] == line:
        index += 1
    return ".".join(parts), index


def qualified_names(tokens, skip):
    """产出代码里写出来的点分名字 (行号, 目标)，例如 a.b.C.member。

    目标截到第一个以大写字母开头的成分：它之前是包名，它是类，再往后是成员。
    """
    index = 0
    total = len(tokens)
    while index < total:
        token, line = tokens[index]
        member = (index in skip or not is_identifier(token)
                  or (index >= 2 and tokens[index - 1][0] == "." and is_identifier(tokens[index - 2][0])))
        if member:
            index += 1
            continue
        chain = [word(token)]
        cursor = index + 1
        while (cursor + 1 < total and tokens[cursor][0] == "." and is_identifier(tokens[cursor + 1][0])
               and cursor not in skip and cursor + 1 not in skip):
            chain.append(word(tokens[cursor + 1][0]))
            cursor += 2
        if len(chain) > 1:
            cut = next((position for position, part in enumerate(chain) if part[0].isupper()), len(chain) - 1)
            yield line, ".".join(chain[:cut + 1])
        index = cursor


class SourceFile:
    __slots__ = ("source_set", "path", "package", "references", "r5_exempt")

    def __init__(self, source_set, path, package, references):
        self.source_set = source_set
        self.path = path
        self.package = package
        self.references = references
        self.r5_exempt = source_set == LIB_SOURCE_SETS[1] or path.endswith(".android.kt")


def under(name, prefix):
    """name 是 prefix 本身或它的子包 / 成员。"""
    return name == prefix or name.startswith(prefix + ".")


def analyze(source_set, path, text):
    where = f"{source_set}/{path}"
    try:
        tokens = list(Tokens(text).code())
    except ValueError as error:  # 词法错误要带上文件，否则无从排查
        raise ValueError(f"{where}：{error}") from None
    package = None
    imports = []
    skip = set()
    index = 0
    while index < len(tokens):
        token, line = tokens[index]
        start = index
        if token == "package":
            if package is not None:
                raise ValueError(f"{where}：第 {line} 行出现第二个 package")
            package, index = parse_directive(tokens, index)
        elif token == "import":
            target, index = parse_directive(tokens, index)
            if not QUALIFIED.fullmatch(target):
                raise ValueError(f"{where}：第 {line} 行的 import 无法解析：{target}")
            imports.append((line, target))
        else:
            index += 1
            continue
        skip.update(range(start, index))
    if package is None:
        raise ValueError(f"{where}：没有 package 声明，无法按包归类")
    if not QUALIFIED.fullmatch(package):
        raise ValueError(f"{where}：package 无法解析：{package}")
    in_lib = under(package, LIB_PACKAGE)
    if in_lib != (source_set in LIB_SOURCE_SETS) or not (in_lib or under(package, APP_PACKAGE)):
        expected = LIB_PACKAGE if source_set in LIB_SOURCE_SETS else APP_PACKAGE
        raise ValueError(f"{where}：package {package} 与所在模块不符（应以 {expected} 开头）")
    return SourceFile(source_set, path, package, sorted(imports + list(qualified_names(tokens, skip))))


def rule_for(source, target, debug_packages):
    """返回第一条命中的规则 ID，没有返回 None。"""
    name = target[:-2] if target.endswith(".*") else target
    is_app = under(name, APP_PACKAGE)
    app_ui = under(name, APP_PACKAGE + ".ui")
    lib_ui = under(name, LIB_PACKAGE + ".ui")
    if source.source_set != DEBUG_SOURCE_SET and any(under(name, package) for package in debug_packages):
        return "R7"
    if source.source_set in APP_SOURCE_SETS:
        if under(source.package, APP_PACKAGE + ".service") and (app_ui or lib_ui):
            return "R1"
        if under(source.package, APP_PACKAGE + ".ui") and (under(name, "android.bluetooth")
                                                           or under(name, "android.companion")):
            return "R6"
        return None
    if under(source.package, LIB_PACKAGE + ".remote.wifi"):
        if under(name, LIB_PACKAGE + ".bluetooth") or lib_ui or under(name, COMPOSE_PACKAGE) or is_app:
            return "R2"
    if under(source.package, LIB_PACKAGE + ".bluetooth") and under(name, LIB_PACKAGE + ".remote.wifi"):
        return "R3"
    if is_app:
        return "R4"
    if is_platform(target):  # 公共库引用平台包；豁免的文件（androidMain / *.android.kt）在 scan 里只计数
        return None if source.r5_exempt else "R5"
    return None


def is_platform(target):
    root = target[:-2] if target.endswith(".*") else target
    return root in PLATFORM_ROOTS or target.startswith(PLATFORM_PACKAGES)


def scan(files):
    """files：[(源集, 相对路径, 文本)]；返回 (命中, R5 豁免计数)。命中按规则、源集、路径、行号排序。"""
    analyzed = [analyze(source_set, path, text) for source_set, path, text in files]
    debug_packages = {source.package for source in analyzed if source.source_set == DEBUG_SOURCE_SET}
    debug_packages -= {source.package for source in analyzed if source.source_set != DEBUG_SOURCE_SET}
    hits = []
    exempt = Counter()
    for source in analyzed:
        for line, target in source.references:
            rule = rule_for(source, target, debug_packages)
            if rule is not None:
                hits.append((rule, source.source_set, source.path, line, target))
            elif source.r5_exempt and source.source_set in LIB_SOURCE_SETS and is_platform(target):
                exempt[(source.source_set, source.path)] += 1

    def order(hit):
        return (RULE_INDEX[hit[0]], SET_INDEX[hit[1]], hit[2], hit[3], hit[4])

    return sorted(hits, key=order), exempt


def git(root, *args):
    process = subprocess.run(["git", "-C", str(root), *args], stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if process.returncode:
        detail = process.stderr.decode("utf-8", "replace").strip().splitlines()
        raise ValueError(f"git {args[0]} 失败：{detail[-1] if detail else process.returncode}")
    return process.stdout


def locate(path):
    """仓库相对路径 → (源集, 相对源集的路径)；不在扫描范围内的返回 None。"""
    parts = path.split("/")
    if len(parts) < 4 or "/".join(parts[:3]) not in SOURCE_SETS:
        return None
    if not path.endswith(SOURCE_SUFFIXES) or any(part in EXCLUDED_DIRS for part in parts):
        return None
    return "/".join(parts[:3]), "/".join(parts[3:])


def order_files(files):
    return sorted(files, key=lambda item: (SET_INDEX[item[0]], item[1]))


def read_blobs(root, oids):
    """一次 ``git cat-file --batch`` 读出全部对象。请求与应答各走一根管道，必须一边写一边读：
    先把请求写完再去读应答，git 会停在读请求上等它的应答管道被排空，两边互相等。"""
    requests = b"".join(oid + b"\n" for oid in oids)
    completed = subprocess.run(["git", "-C", str(root), "cat-file", "--batch"],
                               input=requests, capture_output=True, check=False)
    if completed.returncode:
        reason = completed.stderr.decode("utf-8", "replace").strip()
        raise ValueError("git cat-file 读取失败" + (f"：{reason}" if reason else ""))
    answers = completed.stdout
    texts = []
    position = 0
    for oid in oids:
        end_of_header = answers.find(b"\n", position)
        header = [] if end_of_header < 0 else answers[position:end_of_header].split()
        if len(header) != 3 or header[0] != oid or header[1] != b"blob":
            raise ValueError(f"无法读取 git 对象 {oid.decode('utf-8', 'replace')}")
        size = int(header[2])
        start = end_of_header + 1
        data = answers[start:start + size]
        if len(data) != size or answers[start + size:start + size + 1] != b"\n":
            raise ValueError(f"git 对象数据不完整：{oid.decode('utf-8', 'replace')}")
        try:
            texts.append(data.decode("utf-8"))
        except UnicodeDecodeError as error:
            raise ValueError(f"git 对象不是 UTF-8：{oid.decode('utf-8', 'replace')}") from error
        position = start + size + 1
    if position != len(answers):
        raise ValueError("git cat-file 返回了没有请求的数据")
    return texts


def load_ref(root, ref):
    """读某个提交里的源码，不检出。"""
    listed = git(root, "ls-tree", "-r", "-z", ref, "--", *SOURCE_SETS)
    blobs = []
    for record in listed.split(b"\0"):
        if not record:
            continue
        meta, _, raw_path = record.partition(b"\t")
        mode, _, oid = meta.split()
        located = locate(os.fsdecode(raw_path))
        if located is not None and mode in (b"100644", b"100755"):  # 跳过符号链接与子模块
            blobs.append((oid, located))
    files = [(source_set, path, text)
             for (_, (source_set, path)), text in zip(blobs, read_blobs(root, [oid for oid, _ in blobs]))]
    for source_set in SOURCE_SETS:
        if not any(found == source_set for found, _, _ in files):
            raise ValueError(f"{ref} 的 {source_set} 里没有可扫描的源码")
    return order_files(files)


def read_source(file, path):
    try:
        return file.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError) as error:
        raise ValueError(f"无法读取 {path}：{error}") from None


def load_working_tree(root):
    for source_set in SOURCE_SETS:
        if not (root / source_set).is_dir():
            raise ValueError(f"扫描目录缺失：{root / source_set}")
    listed = git(root, "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", *SOURCE_SETS)
    files = []
    for raw_path in dict.fromkeys(listed.split(b"\0")):
        if not raw_path:
            continue
        path = os.fsdecode(raw_path)
        located = locate(path)
        if located is None:
            continue
        file = root / path
        if file.is_symlink() or not os.path.lexists(file):
            continue
        files.append((located[0], located[1], read_source(file, path)))
    return order_files(files)


def parse_row(row, number, where):
    """基线的一行 → (规则, 源集, 路径, 目标, 次数)；注释与空行返回 None。格式不符抛 ValueError。"""
    if not row.strip() or row.lstrip().startswith("#"):
        return None
    fields = row.split("|")
    if len(fields) != 5:
        raise ValueError(f"{where}第 {number} 行应为 5 个字段：{row!r}")
    rule, source_set, path, target, count = (field.strip() for field in fields)
    if rule not in RULE_INDEX:
        raise ValueError(f"{where}第 {number} 行的规则 ID 无效：{rule!r}")
    if source_set not in SET_INDEX:
        raise ValueError(f"{where}第 {number} 行的源集无效：{source_set!r}")
    if (not path or path.startswith("/") or ".." in path.split("/") or "\\" in path
            or "/".join(path.split("/")[:3]) in SOURCE_SETS
            or locate(source_set + "/" + path) != (source_set, path)):
        raise ValueError(f"{where}第 {number} 行的文件路径无效（应为相对源集的源码路径）：{path!r}")
    if not QUALIFIED.fullmatch(target):
        raise ValueError(f"{where}第 {number} 行的目标无效：{target!r}")
    if not COUNT.fullmatch(count):
        raise ValueError(f"{where}第 {number} 行的次数应为正整数：{count!r}")
    return rule, source_set, path, target, int(count)


def read_baseline(text, where="基线"):
    """基线文本 → {键: 次数}，键 = (规则, 源集, 路径, 目标)。"""
    entries = {}
    for number, row in enumerate(text.splitlines(), 1):
        parsed = parse_row(row, number, where)
        if parsed is None:
            continue
        rule, source_set, path, target, count = parsed
        key = (rule, source_set, path, target)
        if key in entries:
            raise ValueError(f"{where}第 {number} 行重复：{' | '.join(key)}")
        entries[key] = count
    return entries


def key_order(key):
    return (RULE_INDEX[key[0]], SET_INDEX[key[1]], key[2], key[3])


def totals(entries):
    """按（规则, 目标）合计次数，不看文件：文件改名或把例外挪到别的文件不改变合计。"""
    result = Counter()
    for (rule, _, _, target), count in entries.items():
        result[(rule, target)] += count
    return result


def committed_baseline(root, baseline):
    """HEAD 里的基线；返回 (条目或 None, 不做核对的原因)。"""
    if subprocess.run(["git", "-C", str(root), "rev-parse", "--verify", "-q", "HEAD"],
                      stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
        return None, "仓库还没有提交"
    try:
        relative = baseline.resolve().relative_to(root.resolve()).as_posix()
    except ValueError:
        return None, "基线不在仓库里"
    shown = subprocess.run(["git", "-C", str(root), "show", f"HEAD:{relative}"], stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    if shown.returncode:
        return None, f"HEAD 里还没有 {relative}"
    return read_baseline(shown.stdout.decode("utf-8", "replace"), "HEAD 里的基线"), None


def effective_baseline(work, head):
    """工作区基线压到不超过 HEAD 的合计：多出来的部分视为不在基线里。"""
    room = totals(head)
    result = {}
    for key, count in work.items():
        pair = (key[0], key[3])
        keep = min(count, room.get(pair, 0))
        room[pair] = room.get(pair, 0) - keep
        if keep > 0:
            result[key] = keep
    return result


def compare(current, baseline, listed, strict):
    """current 对 baseline 比出基线外（新键或次数增长）；listed（工作区基线原文）比出过期键。"""
    outside = 0
    for key in sorted(current, key=key_order):
        limit = baseline.get(key, 0)
        if current[key] > limit:
            outside += current[key] - limit
            if key not in listed:
                kind = "新增键"
            elif limit == 0:
                kind = "新增键（HEAD 里没有这一行，不计入）"
            else:
                kind = "次数增长"
            report(f"FAIL {NAME}: 基线外{kind}：{' | '.join(key)} | 当前 {current[key]}，基线 {limit}")
    stale = 0
    for key in sorted(listed, key=key_order):
        count = current.get(key, 0)
        if count < listed[key]:
            stale += 1
            advice = "已消失，删除这一行" if count == 0 else f"把 {listed[key]} 改为 {count}"
            report(f"{'FAIL' if strict else 'note'} {NAME}: 过期键（{advice}）：{' | '.join(key)}")
    return outside, stale


def migration_hint(current, effective, listed):
    """新键与已消失的旧键在（规则, 目标, 次数）上正好对上：多半是文件改名，或者把违规原样挪到了别的文件。

    守卫分不清这两种情况（基线按文件记，棘轮只看合计），所以点名列出，要求确认是原样迁移后手改基线里的路径，
    这一行在复审时单独过目。
    """
    fresh, gone = {}, {}
    for key, count in current.items():
        room = effective.get(key, 0)
        if count > room:
            fresh.setdefault((key[0], key[3], count - room), []).append(key)
    for key, count in listed.items():
        if current.get(key, 0) == 0:
            gone.setdefault((key[0], key[3], count), []).append(key)
    for signature in sorted(fresh.keys() & gone.keys(), key=lambda item: (RULE_INDEX[item[0]], item[1], item[2])):
        for old in gone[signature]:
            for new in fresh[signature]:
                report(f"note {NAME}: 疑似文件改名或原样迁移（规则、目标与次数都相同）：{old[1]}/{old[2]} → "
                       f"{new[1]}/{new[2]}；确认后手改基线里的路径，这一行单独评审")


def rewrite(text, current):
    """就地改写基线：命中为 0 的行删除、次数下调，注释与顺序原样保留。"""
    kept = []
    removed = lowered = 0
    for number, row in enumerate(text.split("\n"), 1):
        parsed = parse_row(row, number, "基线")
        if parsed is None:
            kept.append(row)
            continue
        count = current.get(parsed[:4], 0)
        if count == 0:
            removed += 1
        elif count < parsed[4]:
            lowered += 1
            kept.append(row.rpartition("|")[0] + "| " + str(count))
        else:
            kept.append(row)
    if kept and kept[-1] != "":
        kept.append("")
    return "\n".join(kept), removed, lowered


def bootstrap_text(current):
    rows = list(BASELINE_HEADER)
    for rule, source, forbidden in RULES:
        keys = sorted((key for key in current if key[0] == rule), key=key_order)
        if keys:
            rows.append(f"# {rule} {source} → {forbidden}")
            rows.extend(" | ".join(key) + f" | {current[key]}" for key in keys)
    return "\n".join(rows) + "\n"


def write_baseline(path, text):
    temporary = path.parent / f".{path.name}.{os.getpid()}.tmp"  # 先写同目录的临时文件再替换，写失败不损坏旧基线
    try:
        temporary.write_text(text, encoding="utf-8")
        os.replace(temporary, path)
    except OSError as error:
        temporary.unlink(missing_ok=True)
        raise ValueError(f"无法写入基线 {path}：{error}") from None


def summarize(hits, scanned, exempt, ref):
    cells = []
    for rule, _, _ in RULES:
        mine = [hit for hit in hits if hit[0] == rule]
        cell = f"{rule} {len(mine)} 处 / {len({(hit[1], hit[2]) for hit in mine})} 文件"
        cells.append(cell + f"（豁免 {sum(exempt.values())} 处 / {len(exempt)} 文件）" if rule == "R5" else cell)
    report(f"{NAME}: 扫描了 {scanned} 个文件{f'（{ref}）' if ref else ''}；" + "，".join(cells))


def run(args, root, baseline_path):
    if not root.is_dir():
        raise ValueError(f"仓库根不存在或不是目录：{root}")
    files = load_ref(root, args.git_ref) if args.git_ref else load_working_tree(root)
    if not files:
        raise ValueError("扫描了 0 个文件（四个源集里没有可扫描的 *.kt / *.java），不能当作通过")
    hits, exempt = scan(files)
    for rule, source_set, path, line, target in hits:
        print(f"{rule} {source_set}/{path}:{line} → {target}")
    summarize(hits, len(files), exempt, args.git_ref)
    current = Counter((rule, source_set, path, target) for rule, source_set, path, _, target in hits)
    exists = baseline_path.exists()
    work = read_baseline(read_source(baseline_path, baseline_path), str(baseline_path)) if exists else {}
    head, reason = committed_baseline(root, baseline_path)
    if not exists and head is not None:
        raise ValueError(f"基线文件不存在但 HEAD 里有：{baseline_path}。请用 git 还原；删除后重建等于全量重置")
    if work and head is None:
        report(f"note {NAME}: 不与 HEAD 比对基线（{reason}）")
    grown = False
    if head is not None:
        work_totals, head_totals = totals(work), totals(head)
        for pair in sorted(work_totals, key=lambda pair: (RULE_INDEX[pair[0]], pair[1])):
            if work_totals[pair] > head_totals.get(pair, 0):
                grown = True
                report(f"FAIL {NAME}: 基线只能下降：{pair[0]} | {pair[1]} | 工作区合计 {work_totals[pair]} > "
                       f"HEAD {head_totals.get(pair, 0)}（新越界不能靠改基线放行）")
    if args.update_baseline:
        if grown:
            report(f"{NAME}: 基线相对 HEAD 有新增或上升，拒绝更新")
            print(f"{LABEL}: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)")
            return 1
        if not exists:  # 走到这里说明 HEAD 里也没有基线（见上），整份现状作为起点
            write_baseline(baseline_path, bootstrap_text(current))
            print(f"{LABEL}: 基线已首次建立（{len(current)} 条 / 共 {sum(current.values())} 处）")
            return 0
        outside, _ = compare(current, work, {}, False)
        if outside:
            report(f"{NAME}: 存在基线外的键或次数增长，拒绝更新基线")
            print(f"{LABEL}: FAIL (基线外 {outside} 处；拒绝更新基线)")
            return 1
        text, removed, lowered = rewrite(read_source(baseline_path, baseline_path), current)
        if removed or lowered:
            write_baseline(baseline_path, text)
            print(f"{LABEL}: 基线已更新（移除 {removed} 条，下调 {lowered} 条；"
                  f"余 {len(current)} 条 / 共 {sum(current.values())} 处）")
        else:
            print(f"{LABEL}: 基线无需更新（{len(work)} 条 / 共 {sum(work.values())} 处）")
        return 0
    effective = effective_baseline(work, head) if head is not None else work
    outside, stale = compare(current, effective, work, args.strict)
    if outside or grown or (stale and args.strict):
        if stale:
            migration_hint(current, effective, listed=work)
        print(f"{LABEL}: FAIL (基线外 {outside} 处，过期键 {stale} 条)")
        return 1
    print(f"{LABEL}: PASS ({len(hits)} 处 / {len({(hit[1], hit[2]) for hit in hits})} 文件，基线外 0 处)")
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="architecture_guard.sh", description="架构守卫（F-A07）：按源集、Kotlin package 与引用目标检查依赖方向。",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="规则（一条命中只记第一条符合的规则）：\n"
               + "\n".join(f"  {rule} {source} → 禁止 {forbidden}" for rule, source, forbidden in RULES)
               + "\n退出码：0 通过；1 违规（基线外、严格模式下的过期键、基线相对 HEAD 只增不减、拒绝更新）；"
                 "2 用法 / 配置 / 扫描错误。")
    parser.add_argument("--strict", action="store_true",
                        help="另要求基线与当前扫描一致：已修好的键要同步删除或下调")
    parser.add_argument("--update-baseline", action="store_true",
                        help="只做差集和减计数；有新键或次数增长时拒绝并且不写文件；基线不存在时才允许首次建立")
    parser.add_argument("--git-ref", metavar="提交", help="读这个提交里的源码而不是工作区（不检出），用于复核历史版本")
    args = parser.parse_args(argv)
    if args.git_ref is not None and args.git_ref.startswith("-"):
        parser.error("--git-ref 的值不能以 - 开头")
    if args.git_ref is not None and args.update_baseline:
        parser.error("--git-ref 不能与 --update-baseline 同用（历史版本的命中不属于当前基线）")
    try:
        root = Path(os.environ.get("ARCHITECTURE_GUARD_ROOT") or Path(__file__).resolve().parent.parent).resolve()
        baseline = Path(os.environ.get("ARCHITECTURE_GUARD_BASELINE") or root / DEFAULT_BASELINE)
        return run(args, root, baseline)
    except ValueError as error:
        report(f"{NAME}: {error}")
    except OSError as error:
        report(f"{NAME}: {error}")
    except Exception as error:  # 没预料到的情况也按扫描错误处理，绝不当作通过
        report(f"{NAME}: 扫描出错（{type(error).__name__}: {error}）")
    return 2


if __name__ == "__main__":
    sys.exit(main())
