"""架构守卫（docs/audit-2026-12-plan.md F-A07）：按源集、Kotlin package 与引用目标检查依赖方向。

只读四个生产源集（app/src/main、app/src/debug、sharednew/src/commonMain、sharednew/src/androidMain）里
被 git 跟踪或新建且未被忽略的 *.kt；这四个源集里出现 *.java 时直接报错（守卫不认识 Java，不静默跳过）。
逐词读取 package、import（含 as 别名与 * 星号导入）和代码里的全限定名（含字符串模板里的代码）；注释、KDoc、
字符串不读。每条命中一行：

    <规则 ID> <源集>/<文件路径>:<行号> → <目标完整限定符>

命中与基线 docs/architecture-guard-baseline.txt 做多重集合逐键比对，键 =
规则 ID | 源集 | 文件路径 | 目标完整限定符 | 次数。出现新键或次数增长即失败；--strict 另要求基线里
没有已消失或计数下降的键；--update-baseline 只做差集和减计数。基线相对 HEAD 里已提交的版本按
（规则, 目标）合计只降不升：手改基线放行新越界会在提交前被拒绝；旧文件的键换到新文件（疑似挪用）同样拒绝，
只有核对得上的文件改名才放行；提交之后才出现的增量只能靠复审提交差异发现。

基线只认仓库里的那一份：路径解析后跑出仓库的报错；HEAD 里没有基线（登记过又被提交删除的也算）时 --strict 与
--update-baseline 拒绝，初始登记走 --init-baseline；只看不比对的模式（默认、不带 --strict 的 --git-ref）照常扫描。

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
SOURCE_SUFFIXES = (".kt",)  # 守卫只认识 Kotlin
FOREIGN_SUFFIXES = (".java",)  # 受管源集里出现 Java 源码时直接报错，不静默跳过
# 路径里出现这些目录名的不扫：构建产物目录。第三方代码目前不在四个源集里，出现时在这里显式登记。
EXCLUDED_DIRS = ("build",)
DEFAULT_BASELINE = "docs/architecture-guard-baseline.txt"
BASELINE_HEADER = (
    "# architecture_guard.sh 基线：规则 ID | 源集 | 文件路径（相对源集） | 目标完整限定符 | 次数。",
    "# 只允许下降：修好一处就下调或删掉对应行；新越界不得加行（按单键对比 HEAD 基线，仅可核对的文件改名转移额度）。",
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
    ("R7", "应用的 main 源集、公共库", "只在 app/src/debug 源集声明的类型与包"),
)
RULE_INDEX = {rule: index for index, (rule, _, _) in enumerate(RULES)}
SET_INDEX = {source_set: index for index, source_set in enumerate(SOURCE_SETS)}
# R7 收集的声明关键字：类、对象、接口、类型别名。嵌套在里面的类型只经外层名字引用，不单独收集。
DECLARATION_KEYWORDS = ("class", "interface", "object", "typealias")
# import 在 Kotlin 里不是硬关键字：同一行里紧跟在别的词后面时它多半是普通名字（val import = 1、a.import）。
# 只有分号之后例外（package p; import a.b）；上一条 package / import 指令自己的最后一个词由调用方放行
# （package p import a.b、import a.b import c.d 都能编译，分号可省）。编译器拒绝右括号、字符串之后同一行的 import。
DIRECTIVE_ENDERS = (";",)
NO_HEAD, REGISTERED, UNREGISTERED, DELETED = "no-head", "registered", "unregistered", "deleted"

# 与 scripts/ui_motion_guard.sh 相同的 Kotlin 词法规则：注释、字符串（含多美元前缀）、字符字面量、反引号名单独成词。
TOKEN = re.compile(r'//[^\n]*|/\*|\$+"""|\$+"|"""|"|\'(?:\\u[\da-fA-F]{4}|\\[^\n]|[^\'\\\n])\'|'
                   r'`[^`\n]+`|\w+|->|\S')
COMMENT_EDGE = re.compile(r"/\*|\*/")
IDENTIFIER = re.compile(r"[^\W\d]\w*")
# 限定符的每一段是普通标识符，或反引号包住的名字（里面可以有空格；不能有 | 和换行，基线一行才能按 | 拆回键）。
SEGMENT = r"(?:`[^`|\n]+`|[^\W\d]\w*)"
QUALIFIED = re.compile(SEGMENT + r"(?:\." + SEGMENT + r")*(?:\.\*)?")
COUNT = re.compile(r"[1-9]\d*")
STRING_EDGE_CACHE = {}


def string_edges(quote, dollars):
    """字符串内部界定：普通字符串识别转义、结束引号与插值头；三引号原始字符串不识别反斜杠转义。

    插值头是 dollars 个 $ 紧跟 {：字符串开头有 N 个 $ 时（Kotlin 多美元字符串），一段连续的 $ 里只有最后 N 个
    接着 { 才开始插值，所以正则不加前后顾，最左匹配自然落在最后 N 个上。
    """
    key = (quote, dollars)
    if key not in STRING_EDGE_CACHE:
        if quote == '"""':
            STRING_EDGE_CACHE[key] = re.compile(r'"{3,}|' + r"\$" * dollars + r"\{")
        else:
            STRING_EDGE_CACHE[key] = re.compile(r'\\[\s\S]|"|' + r"\$" * dollars + r"\{")
    return STRING_EDGE_CACHE[key]


def report(message):
    """诊断信息走 stderr；先刷新 stdout，重定向到同一个文件时行序才与发生顺序一致。"""
    sys.stdout.flush()
    print(message, file=sys.stderr)


class Tokens:
    """把源码切成 (token, 物理行号, 逻辑行号)：注释丢掉，块注释内的换行不增加逻辑行号，字符串记作 <literal>。"""

    def __init__(self, source):
        self.source = source
        self.index = 0
        self.line = 1
        self.logic_line = 1

    def advance(self, end, logical=True):
        newlines = self.source.count("\n", self.index, end)
        self.line += newlines
        if logical:
            self.logic_line += newlines
        self.index = end

    def skip_comment(self):
        depth = 1
        for edge in COMMENT_EDGE.finditer(self.source, self.index):
            depth += 1 if edge[0] == "/*" else -1
            if depth == 0:
                self.advance(edge.end(), logical=False)
                return
        raise ValueError(f"第 {self.line} 行的块注释未结束")

    def string_code(self, quote, dollars):
        edges, head = string_edges(quote, dollars), "$" * dollars + "{"
        while edge := edges.search(self.source, self.index):
            self.advance(edge.end())
            if edge[0] == head:  # 转义与结束引号之外的边界只有这一种写法
                yield "{", self.line, self.logic_line
                yield from self.code(in_template=True)  # 模板收尾的 } 由 code() 产出来，花括号在 token 流里才是平衡的
            elif edge[0].startswith('"'):
                return
        raise ValueError(f"第 {self.line} 行的字符串未结束")

    def code(self, in_template=False):
        braces = 0
        while match := TOKEN.search(self.source, self.index):
            self.advance(match.start())
            token, line, logic = match[0], self.line, self.logic_line
            self.advance(match.end())
            if token.startswith("//"):
                continue
            if token == "/*":
                self.skip_comment()
                continue
            if token[0] in '"$':  # 字符串开头可能带着若干 $（多美元字符串）；一个 $ 都没有的普通字符串按 1 个 $ 算
                quote = '"""' if token.endswith('"""') else '"'
                yield "<literal>", line, logic
                yield from self.string_code(quote, max(1, len(token) - len(quote)))
                yield "<literal>", self.line, self.logic_line
                continue
            if token.startswith("'"):
                token = "<literal>"
            yield token, line, logic
            if in_template:
                if token == "{":
                    braces += 1
                elif token == "}":
                    if braces == 0:
                        return
                    braces -= 1
        if in_template:
            raise ValueError(f"第 {self.line} 行的字符串模板未结束")


def backticked(token):
    return len(token) > 2 and token.startswith("`") and token.endswith("`")


def name(token):
    """名字的规范写法：反引号包住的普通标识符去掉反引号；带空格等字符的保留反引号（基线按这个写法登记，能原样解析回来）。"""
    if backticked(token):
        inner = token[1:-1]
        return inner if IDENTIFIER.fullmatch(inner) else token
    return token


def is_identifier(token):
    return backticked(token) or IDENTIFIER.fullmatch(token) is not None


def starts_upper(part):
    content = part[1:-1] if backticked(part) else part
    return bool(content) and content[0].isupper()


def parse_directive(tokens, start):
    """tokens[start] 是 package 或 import；返回 (限定符, 结束下标)。import 的 as 别名不进目标。

    与 Kotlin 规则一致：按逻辑行判断换行（块注释内部换行不切断指令）；关键字之后、点号之后、as 之后
    不能有语法换行，点号之前与 as 之前可以换行，诊断报告物理行号。
    """
    keyword, line, logic = tokens[start]
    index = start + 1

    def head():
        return tokens[index] if index < len(tokens) else ("<end>", -1, -1)

    def take_name(after_logic):
        """取一个名字；它必须与上一个符号（after_logic 是逻辑行号）在同一语法行。"""
        nonlocal index
        token, _, token_logic = head()
        if token_logic != after_logic or not is_identifier(token):
            raise ValueError(f"第 {line} 行的 {keyword} 无法解析")
        index += 1
        return name(token)

    parts = [take_name(logic)]
    star = False
    while head()[0] == "." and not star:
        dot_logic = head()[2]
        index += 1
        if keyword == "import" and head()[0] == "*" and head()[2] == dot_logic:
            parts.append("*")
            star = True
            index += 1
        else:
            parts.append(take_name(dot_logic))
    token, _, token_logic = head()
    if keyword == "import" and token == "as":
        if star:
            raise ValueError(f"第 {line} 行的 import 无法解析")
        index += 1
        take_name(token_logic)
    return ".".join(parts), index


def skip_balanced(tokens, index, opening, closing):
    """tokens[index] 是 opening；跳过配对的 opening..closing 并返回结束后的下标。"""
    depth = 0
    total = len(tokens)
    while index < total:
        token = tokens[index][0]
        if token == opening:
            depth += 1
        elif token == closing:
            depth -= 1
            if depth == 0:
                return index + 1
        index += 1
    return index


def qualified_names(tokens, skip):
    """产出代码里写出来的点分名字 (行号, 目标, 整条链)，例如 a.b.C.member。

    目标默认截到第一个以大写字母开头的成分；整条链留给后续按已声明类型与 R7 解析。
    """
    index = 0
    total = len(tokens)
    while index < total:
        token, line, _ = tokens[index]
        member = (index in skip or not is_identifier(token)
                  or (index >= 2 and tokens[index - 1][0] == "." and is_identifier(tokens[index - 2][0])))
        if member:
            index += 1
            continue
        chain = [name(token)]
        cursor = index + 1
        while (cursor + 1 < total and tokens[cursor][0] == "." and is_identifier(tokens[cursor + 1][0])
               and cursor not in skip and cursor + 1 not in skip):
            chain.append(name(tokens[cursor + 1][0]))
            cursor += 2
        if len(chain) > 1:
            cut = next((position for position, part in enumerate(chain) if starts_upper(part)), len(chain) - 1)
            yield line, ".".join(chain[:cut + 1]), ".".join(chain)
        index = cursor


def declared_types(tokens):
    """收集顶层声明类型（R7）与包含嵌套具名类型的全部声明路径（用于精确分辨嵌套类型与枚举常量）。"""
    top_level, all_types = [], []
    depth = paren = 0
    stack = []
    pending_type = None
    total = len(tokens)
    for index, (token, _, _) in enumerate(tokens):
        if token == "(":
            paren += 1
        elif token == ")":
            paren = max(paren - 1, 0)
        elif token == "{":
            depth += 1
            if paren == 0 and pending_type is not None:
                stack.append((depth, pending_type))
            else:
                stack.append((depth, None))
            pending_type = None
        elif token == "}":
            if stack and stack[-1][0] == depth:
                stack.pop()
            depth = max(depth - 1, 0)
            pending_type = None
        elif paren == 0 and token in DECLARATION_KEYWORDS:
            pending_type = None
            in_type_scope = all(owner is not None for _, owner in stack)
            is_kclass = token == "class" and index >= 2 and tokens[index - 1][0] == ":" and tokens[index - 2][0] == ":"
            if in_type_scope and not is_kclass and index + 1 < total and is_identifier(tokens[index + 1][0]):
                declared = name(tokens[index + 1][0])
                prefix = [owner for _, owner in stack]
                qualified = ".".join([*prefix, declared])
                all_types.append(qualified)
                if not prefix:
                    top_level.append(declared)
                if token != "typealias":
                    pending_type = declared
        elif paren == 0 and token in ("fun", "val", "var", "=", ";"):
            pending_type = None
    return top_level, all_types


class SourceFile:
    __slots__ = ("source_set", "path", "package", "references", "declarations", "all_types", "r5_exempt")

    def __init__(self, source_set, path, package, references, declarations, all_types):
        self.source_set = source_set
        self.path = path
        self.package = package
        self.references = references
        self.declarations = declarations
        self.all_types = all_types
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
    total = len(tokens)
    while index < total:  # 只在文件头（文件注解 / package / import）解析指令，正文里的软关键字 import 不再误判
        token, line, _ = tokens[index]
        start = index
        try:
            if token == ";":
                index += 1
                continue
            if token == "@" and index + 2 < total and tokens[index + 1][0] == "file" and tokens[index + 2][0] == ":":
                index += 3
                if index < total and tokens[index][0] == "[":
                    index = skip_balanced(tokens, index, "[", "]")
                else:
                    if index < total and is_identifier(tokens[index][0]):
                        index += 1
                    while index + 1 < total and tokens[index][0] == "." and is_identifier(tokens[index + 1][0]):
                        index += 2
                    if index < total and tokens[index][0] == "<":
                        index = skip_balanced(tokens, index, "<", ">")
                    if index < total and tokens[index][0] == "(":
                        index = skip_balanced(tokens, index, "(", ")")
                continue
            if token == "package":
                if package is not None:
                    raise ValueError(f"第 {line} 行出现第二个 package")
                package, index = parse_directive(tokens, index)
            elif token == "import":
                target, index = parse_directive(tokens, index)
                if not QUALIFIED.fullmatch(target):
                    raise ValueError(f"第 {line} 行的 import 无法解析：{target}")
                imports.append((line, target, target))
            else:
                break
        except ValueError as error:
            raise ValueError(f"{where}：{error}") from None
        skip.update(range(start, index))
    if package is None:
        raise ValueError(f"{where}：没有 package 声明，无法按包归类")
    if not QUALIFIED.fullmatch(package):
        raise ValueError(f"{where}：package 无法解析：{package}")
    in_lib = under(package, LIB_PACKAGE)
    if in_lib != (source_set in LIB_SOURCE_SETS) or not (in_lib or under(package, APP_PACKAGE)):
        expected = LIB_PACKAGE if source_set in LIB_SOURCE_SETS else APP_PACKAGE
        raise ValueError(f"{where}：package {package} 与所在模块不符（应以 {expected} 开头）")
    top_level, all_types = declared_types(tokens)
    return SourceFile(source_set, path, package, sorted(imports + list(qualified_names(tokens, skip))),
                      top_level, all_types)


def containing_package(name, packages):
    """name 所在的包：它的各级前缀里最长、确实有文件声明的那个；没有返回 None。"""
    prefix = name
    while prefix is not None:
        if prefix in packages:
            return prefix
        prefix = prefix.rpartition(".")[0] if "." in prefix else None
    return None


def debug_reference(target, full, debug_types, packages):
    """main 或公共库对调试专属类型的引用：返回要登记的目标，没有返回 None。

    目标（import，或截到类的全限定名）落在调试专属类型之下即命中，登记的是这个类型的完整限定名；全限定名被截短时
    （…DebugOnly.preview.Probe 截成 …DebugOnly）再看整条链。目标落在只在 debug 声明的包里也算：所在包取整条链
    最长的、确实有文件声明的包前缀（在所有源集里找，不只看 debug 的），所以 debug 包的生产子包（com.x.feature.prod）
    不算。
    """
    star = target.endswith(".*")
    name_ = target[:-2] if star else target
    chain = name_ if star else full
    for declared in debug_types:
        if under(name_, declared) or under(chain, declared):
            return declared
    package = containing_package(chain, packages)
    if package is None or not packages[package]:
        return None
    member = chain[len(package) + 1:] if len(chain) > len(package) else ""
    if star or not member:
        return target if star else package
    return package + "." + member.split(".")[0]


def resolve_target(target, full, all_types):
    """把代码里的点分链解析到已声明的具名类型（含嵌套类型）；enum 常量等非类型后缀不扩出，未收录的沿用 target。"""
    if full == target:
        return target
    prefix = full
    while prefix:
        if prefix in all_types:
            return prefix
        dot = prefix.rfind(".")
        if dot < 0:
            break
        prefix = prefix[:dot]
    return target


def rule_for(source, target, full, debug_types, packages, all_types):
    """返回 (第一条命中的规则 ID, 登记的目标)，没有返回 None。"""
    resolved = resolve_target(target, full, all_types)
    name_ = resolved[:-2] if resolved.endswith(".*") else resolved
    is_app = under(name_, APP_PACKAGE)
    app_ui = under(name_, APP_PACKAGE + ".ui")
    lib_ui = under(name_, LIB_PACKAGE + ".ui")
    if source.source_set != DEBUG_SOURCE_SET:
        leaked = debug_reference(target, full, debug_types, packages)
        if leaked is not None:
            return "R7", leaked
    if source.source_set in APP_SOURCE_SETS:
        if under(source.package, APP_PACKAGE + ".service") and (app_ui or lib_ui):
            return "R1", resolved
        if under(source.package, APP_PACKAGE + ".ui") and (under(name_, "android.bluetooth")
                                                           or under(name_, "android.companion")):
            return "R6", resolved
        return None
    if under(source.package, LIB_PACKAGE + ".remote.wifi"):
        if under(name_, LIB_PACKAGE + ".bluetooth") or lib_ui or under(name_, COMPOSE_PACKAGE) or is_app:
            return "R2", resolved
    if under(source.package, LIB_PACKAGE + ".bluetooth") and under(name_, LIB_PACKAGE + ".remote.wifi"):
        return "R3", resolved
    if is_app:
        return "R4", resolved
    if is_platform(resolved):  # 公共库引用平台包；豁免的文件（androidMain / *.android.kt）在 scan 里只计数
        return "R5", resolved
    return None


def is_platform(target):
    root = target[:-2] if target.endswith(".*") else target
    return root in PLATFORM_ROOTS or target.startswith(PLATFORM_PACKAGES)


def debug_only_symbols(analyzed):
    """只在 debug 源集出现的类型（包名.简单名），以及各个已声明的包 → 是否只在 debug 声明。

    同一个限定名或包在别的源集里也出现过就不算调试专属。
    """
    types, packages = {}, {}
    for source in analyzed:
        debug = source.source_set == DEBUG_SOURCE_SET
        packages[source.package] = packages.get(source.package, True) and debug
        for declared in source.declarations:
            types.setdefault(f"{source.package}.{declared}", set()).add(debug)
    return {symbol for symbol, owners in types.items() if owners == {True}}, packages


def scan(files):
    """files：[(源集, 相对路径, 文本)]；返回 (命中, R5 豁免计数)。命中按规则、源集、路径、行号排序。"""
    analyzed = [analyze(source_set, path, text) for source_set, path, text in files]
    debug_types, packages = debug_only_symbols(analyzed)
    all_types = {f"{source.package}.{decl}" for source in analyzed for decl in source.all_types}
    hits = []
    exempt = Counter()
    for source in analyzed:
        for line, target, full in source.references:
            found = rule_for(source, target, full, debug_types, packages, all_types)
            if found is None:
                continue
            rule, listed = found
            if not QUALIFIED.fullmatch(listed):
                raise ValueError(f"{source.source_set}/{source.path}:{line}：目标包含无法写进基线的字符：{listed}")
            if rule == "R5" and source.r5_exempt:  # 豁免的文件（androidMain / *.android.kt）只计数
                exempt[(source.source_set, source.path)] += 1
            else:
                hits.append((rule, source.source_set, source.path, line, listed))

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
    """仓库相对路径 → (源集, 相对源集的路径)；不在四个源集里或落在排除目录里的返回 None。"""
    parts = path.split("/")
    if len(parts) < 4 or "/".join(parts[:3]) not in SOURCE_SETS:
        return None
    if any(part in EXCLUDED_DIRS for part in parts):
        return None
    return "/".join(parts[:3]), "/".join(parts[3:])


def reject_java(where):
    raise ValueError(f"{where}：受管源集里有 Java 源码，守卫还不认识它；要么先把守卫扩展到 Java，"
                     "要么不要在这个源集放 Java")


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
        if located is None or mode not in (b"100644", b"100755"):  # 跳过符号链接与子模块
            continue
        if raw_path.endswith(b".java"):
            reject_java(f"{ref} 的 {os.fsdecode(raw_path)}")
        if not raw_path.endswith(b".kt"):
            continue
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
        if file.is_symlink() or not os.path.lexists(file):  # 跳过符号链接与已删除待提交的文件
            continue
        if path.endswith(FOREIGN_SUFFIXES):  # 源集根下的清单与资源文件不是源码；Java 是守卫不认识的源码，不能静默跳过
            reject_java(path)
        if not path.endswith(SOURCE_SUFFIXES):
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
            or not path.endswith(SOURCE_SUFFIXES)
            or locate(source_set + "/" + path) != (source_set, path)):
        raise ValueError(f"{where}第 {number} 行的文件路径无效（应为相对源集的 Kotlin 源码路径）：{path!r}")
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


def baseline_relative(root, baseline):
    """固定只认仓库里 DEFAULT_BASELINE 那一份：跑出仓库、符号链接或换到别的相对路径一律报错。"""
    try:
        relative = baseline.resolve().relative_to(root).as_posix()
    except ValueError:
        raise ValueError(f"基线必须放在仓库里（{root} 之内），现在指向仓库之外：{baseline}") from None
    if os.path.islink(baseline) or relative != DEFAULT_BASELINE:
        raise ValueError(f"基线必须固定使用 {DEFAULT_BASELINE}（当前指向 {relative}）")
    return relative


def committed_baseline(root, relative):
    """HEAD 里的基线：返回 (状态, 条目或 None, 说明)。

    状态：registered（HEAD 里有）；unregistered（仓库有提交，但这个路径从未登记过）；deleted（登记过，后来被删除，
    提交删除之后不能再重建）；no-head（仓库还没有提交）。查找用仓库相对路径，查不到就如实报告，不信工作区。
    """
    if subprocess.run(["git", "-C", str(root), "rev-parse", "--verify", "-q", "HEAD"],
                      stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
        return NO_HEAD, None, "仓库还没有提交"
    shown = subprocess.run(["git", "-C", str(root), "show", f"HEAD:{relative}"], stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    if shown.returncode == 0:
        return REGISTERED, read_baseline(shown.stdout.decode("utf-8", "replace"), "HEAD 里的基线"), None
    touched = git(root, "rev-list", "--count", "HEAD", "--", relative).decode("utf-8", "replace").strip()
    if touched != "0":
        return DELETED, None, f"{relative} 在历史里登记过，后来被删除"
    return UNREGISTERED, None, f"HEAD 里还没有 {relative}"


def effective_baseline(work, quota):
    """按单键额度把工作区基线压到不超过 HEAD 允许的上限（仅核对过的文件改名转移过额度）。"""
    result = {}
    for key, count in work.items():
        keep = min(count, quota.get(key, 0))
        if keep > 0:
            result[key] = keep
    return result


def file_sets(entries):
    """{(源集, 路径): {(规则, 目标, 次数)}}"""
    result = {}
    for (rule, source_set, path, target), count in entries.items():
        result.setdefault((source_set, path), set()).add((rule, target, count))
    return result


def baseline_moves(root, work, head):
    """工作区基线相对 HEAD 的文件级变化：返回 (已核对的改名 [(旧键, 新键)], 疑似挪用 [(旧键, 新键)])。

    同一条（规则, 目标）下旧文件键消失、新文件键出现时，只有「可核对的改名」才放行：旧路径在工作区已不存在、
    新路径在 HEAD 里不存在、旧文件在 HEAD 的（规则, 目标, 次数）集合与新文件在工作区的集合完全相同。
    其余一律算挪用：新文件的越界不能拿旧文件的例外抵账。
    """
    old_files, new_files = file_sets(head), file_sets(work)
    gone = {path: keys for path, keys in old_files.items() if path not in new_files}
    fresh = {path: keys for path, keys in new_files.items() if path not in old_files}
    head_paths = {}

    def in_head(source_set, path):
        if source_set not in head_paths:
            listed = git(root, "ls-tree", "-r", "-z", "HEAD", "--", source_set)
            head_paths[source_set] = {os.fsdecode(record.split(b"\t", 1)[1])[len(source_set) + 1:]
                                      for record in listed.split(b"\0") if record}
        return path in head_paths[source_set]

    pairs = {}
    for new in sorted(fresh):
        for old in sorted(gone):
            if old in pairs or old[0] != new[0] or old_files[old] != new_files[new]:
                continue
            if os.path.lexists(root / old[0] / old[1]) or in_head(new[0], new[1]):
                continue
            pairs[old] = new
            break
    verified, suspected = [], []
    for old_key in sorted(head, key=key_order):  # 逐条打印迁移了什么：旧文件的每一行各自对应到新文件
        new_file = pairs.get((old_key[1], old_key[2]))
        if new_file is not None:
            verified.append((old_key, (old_key[0], new_file[0], new_file[1], old_key[3])))
    for new_key in sorted(work, key=key_order):
        if new_key in head or (new_key[1], new_key[2]) in pairs.values():
            continue
        for old_key in sorted(head, key=key_order):
            if (old_key not in work and (old_key[0], old_key[3]) == (new_key[0], new_key[3])
                    and (old_key[1], old_key[2]) not in pairs):
                suspected.append((old_key, new_key))
                break
    return verified, suspected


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
    这一行在复审时单独过目；改了路径之后由「可核对的改名」再核对一次。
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
                       f"{new[1]}/{new[2]}；确认后手改基线里的路径（次数先保持不变），这一行单独评审")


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
    relative = baseline_relative(root, baseline_path)  # 先定路径再扫描：基线放在仓库外的，扫得再干净也不算
    files = load_ref(root, args.git_ref) if args.git_ref else load_working_tree(root)
    if not files:
        raise ValueError("扫描了 0 个文件（四个源集里没有可扫描的 *.kt），不能当作通过")
    hits, exempt = scan(files)
    for rule, source_set, path, line, target in hits:
        print(f"{rule} {source_set}/{path}:{line} → {target}")
    summarize(hits, len(files), exempt, args.git_ref)
    current = Counter((rule, source_set, path, target) for rule, source_set, path, _, target in hits)
    exists = os.path.lexists(baseline_path)
    work = read_baseline(read_source(baseline_path, baseline_path), str(baseline_path)) if exists else {}
    state, head, reason = committed_baseline(root, relative)
    if args.init_baseline:
        if exists:
            raise ValueError(f"基线文件已存在：{baseline_path}；--init-baseline 只在没有基线时可用，"
                             f"要下调或删除条目请用 --update-baseline")
        if state == REGISTERED:
            raise ValueError(f"基线文件不存在但 HEAD 里有：{baseline_path}。请用 git 还原；删除后重建等于全量重置")
        if state == DELETED:
            raise ValueError(f"HEAD 里没有基线，而 {reason}：提交删除之后不能重建或重新登记，"
                             f"请用 git 还原到最后一次登记的版本")
        write_baseline(baseline_path, bootstrap_text(current))
        print(f"{LABEL}: 基线已首次建立（{len(current)} 条 / 共 {sum(current.values())} 处）；提交之后才参与 --strict")
        return 0
    if state == REGISTERED and not exists:
        raise ValueError(f"基线文件不存在但 HEAD 里有：{baseline_path}。请用 git 还原；删除后重建等于全量重置")
    if state == DELETED and (args.strict or args.update_baseline):  # 只看不比对的模式（含不带 --strict 的 --git-ref）照常扫描
        raise ValueError(f"HEAD 里没有基线，而 {reason}：提交删除之后不能重建或重新登记，"
                         f"请用 git 还原到最后一次登记的版本")
    if not exists and (args.strict or args.update_baseline):
        raise ValueError(f"基线文件不存在，{reason}：初始登记请用 --init-baseline")
    if exists and state != REGISTERED and (args.strict or args.update_baseline):
        raise ValueError(f"基线还没有提交到 HEAD（{reason}）：{baseline_path} 先提交，再运行 --strict 或 --update-baseline")
    grown = False
    renamed, suspected = [], []  # renamed：核对得上的文件改名 [(旧键, 新键)]；suspected：疑似挪用 [(旧键, 新键)]
    quota = dict(head) if head is not None else dict(work)
    if head is None:
        if work or state == DELETED:
            report(f"note {NAME}: 不与 HEAD 比对基线（{reason}）")
    else:
        work_totals, head_totals = totals(work), totals(head)
        for pair in sorted(work_totals, key=lambda pair: (RULE_INDEX[pair[0]], pair[1])):
            if work_totals[pair] > head_totals.get(pair, 0):
                grown = True
                report(f"FAIL {NAME}: 基线只能下降：{pair[0]} | {pair[1]} | 工作区合计 {work_totals[pair]} > "
                       f"HEAD {head_totals.get(pair, 0)}（新越界不能靠改基线放行）")
        renamed, suspected = baseline_moves(root, work, head)
        for old_key, new_key in renamed:
            quota[new_key] = quota.pop(old_key)
        for key in sorted(work, key=key_order):
            allowed = quota.get(key, 0)
            if work[key] > allowed:
                grown = True
                report(f"FAIL {NAME}: 基线只能下降：{' | '.join(key)} | 工作区 {work[key]} > HEAD {allowed}"
                       "（单键额度不能从别的键或未核对的迁移挪用）")
    for old, new in suspected:
        report(f"FAIL {NAME}: 疑似挪用：{old[0]} | {old[1]}/{old[2]} → {new[1]}/{new[2]} | {new[3]}：旧键消失的同时出现了"
               "同规则同目标的新键，新文件的越界不能拿旧文件的例外抵账。确认是原样改名（旧文件已不存在、新文件在 "
               "HEAD 里没有、规则 / 目标 / 次数与 HEAD 完全相同）后再手改路径；否则删掉新行，保持红灯")
    for old, new in renamed:
        report(f"note {NAME}: 已核对的文件改名：{old[1]}/{old[2]} → {new[1]}/{new[2]}"
               f"（{old[0]} | {old[3]} | {work[new]}，规则、目标与次数和 HEAD 相同）")
    effective = effective_baseline(work, quota) if head is not None else work
    if args.update_baseline:
        outside, _ = compare(current, effective, work, False)
        if grown:
            report(f"{NAME}: 基线相对 HEAD 有新增或上升，拒绝更新")
            print(f"{LABEL}: FAIL (拒绝更新基线：基线相对 HEAD 有新增或上升)")
            return 1
        if suspected:
            report(f"{NAME}: 拒绝更新基线：疑似挪用 {len(suspected)} 条")
            print(f"{LABEL}: FAIL (拒绝更新基线：疑似挪用 {len(suspected)} 条)")
            return 1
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
    outside, stale = compare(current, effective, work, args.strict)
    if outside or grown or suspected or (stale and args.strict):
        if stale:
            migration_hint(current, effective, listed=work)
        verdict = f"基线外 {outside} 处，过期键 {stale} 条"
        print(f"{LABEL}: FAIL ({f'疑似挪用 {len(suspected)} 条；' if suspected else ''}{verdict})")
        return 1
    print(f"{LABEL}: PASS ({len(hits)} 处 / {len({(hit[1], hit[2]) for hit in hits})} 文件，基线外 0 处)")
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="architecture_guard.sh", description="架构守卫（F-A07）：按源集、Kotlin package 与引用目标检查依赖方向。",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="规则（一条命中只记第一条符合的规则）：\n"
               + "\n".join(f"  {rule} {source} → 禁止 {forbidden}" for rule, source, forbidden in RULES)
               + "\n退出码：0 通过；1 违规（基线外、严格模式下的过期键、基线相对 HEAD 只增不减、疑似挪用、拒绝更新）；"
                 "2 用法 / 配置 / 扫描错误。")
    parser.add_argument("--strict", action="store_true",
                        help="另要求基线与当前扫描一致：已修好的键要同步删除或下调；基线必须已提交到 HEAD")
    parser.add_argument("--update-baseline", action="store_true",
                        help="只做差集和减计数（注释行原样保留）；有新键、次数增长或疑似挪用时拒绝并且不写文件；"
                             "基线必须已提交到 HEAD")
    parser.add_argument("--init-baseline", action="store_true",
                        help="初始登记：把当前全部命中写成基线；只在 HEAD 里没有（也从未有过）基线、工作区也没有"
                             "这个文件时可用，登记之后先提交再运行 --strict")
    parser.add_argument("--git-ref", metavar="提交", help="读这个提交里的源码而不是工作区（不检出），用于复核历史版本")
    args = parser.parse_args(argv)
    if args.git_ref is not None and args.git_ref.startswith("-"):
        parser.error("--git-ref 的值不能以 - 开头")
    if args.git_ref is not None and (args.update_baseline or args.init_baseline):
        parser.error("--git-ref 不能与 --update-baseline、--init-baseline 同用（历史版本的命中不属于当前基线）")
    if args.init_baseline and (args.strict or args.update_baseline):
        parser.error("--init-baseline 不能与 --strict、--update-baseline 同用（登记的是当前全部命中，没有可比对的基线）")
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
