"""架构守卫（docs/audit-2026-12-plan.md F-A07）：按源集、Kotlin package 与引用目标检查依赖方向。

只读四个生产源集（app/src/main、app/src/debug、sharednew/src/commonMain、sharednew/src/androidMain）里
被 git 跟踪或新建且未被忽略的 *.kt；这四个源集里出现 *.java 时直接报错（守卫不认识 Java，不静默跳过），
源集路径上出现符号链接（文件、目录、断链；历史里对应 120000 / 160000 条目）同样直接报错（kotlinc 会编译它，
守卫不跟随）。逐词读取 package、import（含 as 别名与 * 星号导入）和代码里的全限定名（含字符串模板里的代码）；
注释、KDoc、字符串不读。每条命中一行：

    <规则 ID> <源集>/<文件路径>:<行号> → <目标完整限定符>

命中与基线 docs/architecture-guard-baseline.txt 做多重集合逐键比对，键 =
规则 ID | 源集 | 文件路径 | 目标完整限定符 | 次数。出现新键或次数增长即失败；--strict 另要求基线里
没有已消失或计数下降的键；--update-baseline 只做差集和减计数。基线相对 HEAD 里已提交的版本按单键锁定额度
（同一个键的次数不能超过 HEAD，别的键、合计相同都不算数）：手改基线放行新越界会在提交前被拒绝；旧文件的键
换到新文件（疑似挪用）同样拒绝，只有核对得上的整文件改名才随文件转移；提交之后才出现的增量只能靠复审提交
差异发现。

基线只认仓库里的那一份：按词法归一化之后必须是仓库里那一条相对路径，路径上任一分量是符号链接（含指向同一
文件的父目录别名）都报错；HEAD 里的父目录与基线条目本身必须是普通的目录与文件。写基线之前先断言写出的文本
能原样读回同一组键；源码路径等字段写不进「 | 」分隔的一行时直接报错，不留下坏基线。HEAD 里没有基线（登记过
又被提交删除的也算）时 --strict 与 --update-baseline 拒绝，初始登记走 --init-baseline；只看不比对的模式
（默认、不带 --strict 的 --git-ref）照常扫描。工作区源码、git blob 与 HEAD 里的基线都经同一个入口解码：严格
UTF-8、去掉 BOM、CRLF / CR / LF 统一成 LF，同一个文件在工作区和历史里得到同一个行号。

守卫是源码层面的约束，不解析类型：R1–R6 只看写出来的 import 与全限定名，经别的对象转发的依赖、反射与回调
时序都不在范围内。R7 按声明收集只在 debug 源集出现的非 private 顶层类型、函数与属性，覆盖显式导入、全限定
调用，以及星号导入 / 同包作用域里对非扩展符号的裸名引用；扩展成员只经显式导入拦截，同名的局部声明会遮蔽
裸名引用。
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
# 每个源集路径的每一级前缀（app、app/src、app/src/main …）：读取之前先逐级确认它们不是符号链接。
SOURCE_SET_PREFIXES = tuple(dict.fromkeys(
    "/".join(source_set.split("/")[:size]) for source_set in SOURCE_SETS for size in (1, 2, 3)))
APP_PACKAGE = "com.saschl.cameragps"
LIB_PACKAGE = "com.sasch.cameragps.sharednew"  # 公共库的包不在应用包之下，两者是并列的
COMPOSE_PACKAGE = "androidx.compose"
PLATFORM_PACKAGES = ("android.", "java.", "javax.")
PLATFORM_ROOTS = tuple(package[:-1] for package in PLATFORM_PACKAGES)  # 星号导入 android.* 的目标只剩包名
SOURCE_SUFFIXES = (".kt",)  # 守卫只认识 Kotlin
FOREIGN_SUFFIXES = (".java",)  # 受管源集里出现 Java 源码时直接报错，不静默跳过
# 路径里出现这些目录名的不扫：构建产物目录。第三方代码目前不在四个源集里，出现时在这里显式登记。
EXCLUDED_DIRS = ("build",)
FILE_MODES = (b"100644", b"100755")  # git 里普通文件的 mode；120000（符号链接）、160000（子模块）、040000（目录）都不算
TREE_MODE = b"040000"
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
    ("R7", "应用的 main 源集、公共库", "只在 app/src/debug 源集声明的类型、顶层函数与属性，以及只在 debug 声明的包"),
)
RULE_INDEX = {rule: index for index, (rule, _, _) in enumerate(RULES)}
SET_INDEX = {source_set: index for index, source_set in enumerate(SOURCE_SETS)}
# R7 收集的顶层声明：类型（类、对象、接口、类型别名）与成员（函数、属性）。嵌套在里面的声明只经外层名字引用，不单独收集。
DECLARATION_KEYWORDS = ("class", "interface", "object", "typealias")
MEMBER_KEYWORDS = ("fun", "val", "var")
# 可见性修饰符：类头里主构造器之前只有后面确实是 constructor 时才算这个类头的一部分；类型位置与表达式操作数里不出现。
VISIBILITY_MODIFIERS = ("private", "protected", "internal", "public")
KOTLIN_HARD_KEYWORDS = frozenset((
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun",
    "if", "in", "interface", "is", "null", "object", "package", "return",
    "super", "this", "throw", "true", "try", "typealias", "typeof",
    "val", "var", "when", "while",
))
# 注解的使用处目标：@file:JvmName(...)、@get:Ann。
USE_SITE_TARGETS = ("file", "property", "field", "get", "set", "param", "setparam", "receiver", "delegate")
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
# 限定符的每一段是普通标识符，或反引号包住的名字（里面可以有空格）。反引号里不能有 | 、换行、其它控制字符与
# Unicode 行分隔符（\x85、\u2028、\u2029）：基线按 | 拆字段、按 \n 拆行，这些字符写进去就拆不回原来的键。
SEGMENT = r"(?:`[^`|\x00-\x1f\x7f\x85\u2028\u2029]+`|[^\W\d]\w*)"
QUALIFIED = re.compile(SEGMENT + r"(?:\." + SEGMENT + r")*(?:\.\*)?")
COUNT = re.compile(r"[1-9][0-9]*")
# 源码路径里写进基线就拆不回原样的字符：| 是字段分隔符；控制字符与 Unicode 行分隔符会改变按行拆分的结果；
# 反斜杠、首尾空白与 .. 分量在 source_path_problem 里同样拒绝。代理项来自非 UTF-8 的文件名（os.fsdecode 的
# surrogateescape），写不回 UTF-8 文本。
BAD_PATH_CHARACTER = re.compile(r"[\|\x00-\x1f\x7f\x85\u2028\u2029\ud800-\udfff\\]")
STRING_EDGE_CACHE = {}


def string_edges(quote, dollars):
    """字符串内部界定：普通字符串识别转义、结束引号与插值头；三引号原始字符串不识别反斜杠转义。

    插值头支持 `dollars` 个 $ 紧跟 `{`（`${expr}`）或紧跟标识符（`$name` / `$$name`）；
    连续 $ 里只有最后 `dollars` 个参与插值，所以正则不加前后顾，最左匹配自然落在最后 N 个上。
    """
    key = (quote, dollars)
    if key not in STRING_EDGE_CACHE:
        interp = r"\$" * dollars + r"(?:\{|`[^`\n]+`|[^\W\d]\w*)"
        if quote == '"""':
            STRING_EDGE_CACHE[key] = re.compile(r'"{3,}|' + interp)
        else:
            STRING_EDGE_CACHE[key] = re.compile(r'\\[\s\S]|"|' + interp)
    return STRING_EDGE_CACHE[key]


def report(message):
    """诊断信息走 stderr；先刷新 stdout，重定向到同一个文件时行序才与发生顺序一致。"""
    sys.stdout.flush()
    print(message, file=sys.stderr)


class TokenList(list):
    """带紧贴 `@` 与紧贴运算符位置集合的 token 列表；其余行为与普通 list 完全一致。"""

    def __init__(self, iterable, tight_at=(), tight_ops=()):
        super().__init__(iterable)
        self.tight_at = frozenset(tight_at)
        self.tight_ops = frozenset(tight_ops)


def _is_tight_at(tokens, at_index):
    tight_at = getattr(tokens, "tight_at", None)
    if tight_at is not None:
        return at_index in tight_at
    return at_index > 0 and tokens[at_index][2] == tokens[at_index - 1][2]


def _is_tight_op(tokens, op_index):
    tight_ops = getattr(tokens, "tight_ops", None)
    if tight_ops is not None:
        return op_index in tight_ops
    return op_index > 0 and tokens[op_index][2] == tokens[op_index - 1][2]


class Tokens:
    """把源码切成 (token, 物理行号, 逻辑行号)：注释丢掉，块注释内的换行不增加逻辑行号，字符串记作 <literal>。"""

    def __init__(self, source):
        self.source = source
        self.index = 0
        self.line = 1
        self.logic_line = 1
        self.emitted = 0
        self.last_token_end = -1
        self.tight_at = set()
        self.tight_ops = set()

    def _emit(self, token, line, logic, tight=False):
        idx = self.emitted
        self.emitted += 1
        if tight:
            if token == "@":
                self.tight_at.add(idx)
            elif token in ("+", "-", "!"):
                self.tight_ops.add(idx)
        return token, line, logic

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
                self.last_token_end = -1
                yield self._emit("{", self.line, self.logic_line)
                yield from self.code(in_template=True)  # 模板收尾的 } 由 code() 产出来，花括号在 token 流里才是平衡的
            elif edge[0].startswith('"'):
                self.last_token_end = -1
                return
            elif edge[0].startswith("$"):
                self.last_token_end = -1
                yield self._emit("{", self.line, self.logic_line)
                yield self._emit(edge[0][dollars:], self.line, self.logic_line)
                yield self._emit("}", self.line, self.logic_line)
        raise ValueError(f"第 {self.line} 行的字符串未结束")

    def code(self, in_template=False):
        braces = 0
        while match := TOKEN.search(self.source, self.index):
            self.advance(match.start())
            token, line, logic = match[0], self.line, self.logic_line
            tight = match.start() == self.last_token_end
            self.advance(match.end())
            if token.startswith("//"):
                continue
            if token == "/*":
                self.skip_comment()
                continue
            if token[0] in '"$':  # 字符串开头可能带着若干 $（多美元字符串）；一个 $ 都没有的普通字符串按 1 个 $ 算
                quote = '"""' if token.endswith('"""') else '"'
                yield self._emit("<literal>", line, logic)
                yield from self.string_code(quote, max(1, len(token) - len(quote)))
                self.last_token_end = -1
                yield self._emit("<literal>", self.line, self.logic_line)
                continue
            if token.startswith("'"):
                token = "<literal>"
                tight = False
            self.last_token_end = self.index
            yield self._emit(token, line, logic, tight=tight)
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
    nested_pairs = {"(": ")", "[": "]", "{": "}"}
    while index < total:
        token = tokens[index][0]
        if opening == "<" and token in nested_pairs:
            index = skip_balanced(tokens, index, token, nested_pairs[token])
            continue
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


# Kotlin 里能写在 class / fun / val / var 前面的修饰符（硬关键字与软关键字都在）。往回找 private 时只跨过它们与注解，
# 遇到别的 token 就停：前面那条声明的尾巴（var x: Int private set 之后的 set）不算这一条的修饰符。
DECLARATION_MODIFIERS = ("private", "protected", "public", "internal", "abstract", "final", "open", "annotation",
                         "enum", "sealed", "inner", "value", "data", "override", "lateinit", "const", "inline",
                         "suspend", "operator", "infix", "tailrec", "external", "expect", "actual", "companion",
                         "fun")


class Declarations:
    """一个文件里按结构读出来的声明。"""

    def __init__(self):
        self.top_level = []  # 顶层非 private 的声明 [(简单名, 是否扩展成员)]：类型、函数、属性
        self.all_types = []  # 具名类型的完整路径 Outer.Nested；函数体、匿名块、枚举项里的局部类不算
        self.all_types_set = set()  # 文件内具名类型完整路径集合
        self.resolved_aliases = {}  # 文件内 typealias 规范名 → 解析后的目标类型键
        self.alias_defs = {}  # 文件内 typealias 规范名 → (rhs_start, rhs_end, container_names)
        self.names = set()  # 文件里声明过的全部简单名（向后兼容保留）
        self.top_level_names = set()  # 文件顶层声明的非扩展简单名（不含局部与类成员）
        self.top_level_types = set()  # 文件顶层声明的类型简单名（class / interface / object / typealias）
        self.top_fun_sigs = {}  # 顶层非扩展函数签名 {名: [sig, ...]}
        self.class_members = {}  # 类体 { 的 token 下标 → 该类直接成员及主构造参数简单名集合
        self.class_types = {}  # 类体 { 的 token 下标 → 该类直接嵌套类型简单名集合
        self.enum_entries = {}  # 枚举体 { 的 token 下标 → 该枚举的常量名集合
        self.class_own_names = {}  # 具名类型 { 的 token 下标 → 该类型自身简单名
        self.class_canonical_names = {}  # 具名类型 { 的 token 下标 → 文件内完整规范名 Outer.Nested
        self.types_with_supertypes = set()  # 声明头带有显式 : 超类型 的类/接口/对象 { 下标
        self.type_supers = {}  # 规范名 Outer.Nested → 解析后的直接超类型键列表
        self.type_variances = {}  # 规范名 Outer.Nested → 声明处型变元组 ('out' | 'in' | '', ...)
        self.type_kinds = {}  # 规范名 Outer.Nested → 'interface' | 'open_class' | 'class'
        self.type_param_names = {}  # 规范名 Outer.Nested → 类型参数名元组 ('T', ...)
        self.type_param_bounds = {}  # 规范名 Outer.Nested → 类型参数声明上界键元组
        self.imported_aliases = {}  # 文件头显式 import 引入的简单名/别名 → 完整限定名段元组
        self.invokable_types = set()  # 文件内声明了 operator fun invoke 或为 fun interface 的类型规范名集合
        self.functional_interfaces = set()  # 文件内 fun interface 的规范名集合
        self.self_call_sigs = {}  # 类型 { 的 token 下标 → 类型自身范围内可见的构造、伴生 invoke 与对象 invoke 签名
        self.self_ctor_sigs = {}  # 类体 { 的 token 下标 → 类自身范围内可见的可实例化构造器签名（用于 ::Class 引用）
        self.has_companion = set()  # 拥有 companion object 的类型 { 的 token 下标
        self.non_type_members = {}  # 类/对象 { 下标 → 非类型成员（函数/属性/参数属性）简单名集合
        self.member_fun_specs = {}  # 类/对象 { 下标 → 直接非扩展 fun 签名 {名: [sig, ...]}
        self.value_member_names = {}  # 类/对象 { 下标 → 直接 val/var/主构造属性 简单名集合
        self.value_member_types = {}  # 类/对象/-1 下标 → {简单名: 解析后的成员值类型键}
        self.value_member_has_rec = {}  # 类/对象/-1 下标 → 外层函数带接收者的成员值简单名集合
        self.nested_classifiers = {}  # 类/对象 { 下标 → 直接非 inner 嵌套 class/interface/object 简单名集合
        self.nested_ctor_meta = {}  # 类/对象 { 下标 → {嵌套构造类名: (规范名, 是否有超类型)}
        self.static_ctor_meta = {}  # 类体 { 下标 → {伴生嵌套构造类名: (规范名, 是否有超类型)}
        self.static_header_cuts = []  # [(起点下标, header_end)]：嵌套静态类型类头（含前缀注解）切断外层实例接收者
        self.static_boundary_braces = set()  # 切断外层实例接收者的静态嵌套类/接口/object 体 { 下标集合
        self.static_value_names = {}  # 类体 { 的 token 下标 → companion object 值/属性/子 object 简单名集合
        self.static_value_types_map = {}  # 类体 { 的 token 下标 → companion object 属性简单名 → 解析后的类型键
        self.static_fun_specs = {}  # 类体 { 的 token 下标 → companion object 可调用签名 {名: [sig, ...]}
        self.static_types = {}  # 类体 { 的 token 下标 → companion object 直接嵌套类型简单名集合
        self.static_ctor_arities = {}  # 类体 { 的 token 下标 → companion object 嵌套类构造/单例 invoke 签名
        self.static_pure_ctor_names = {}  # 类体 { 下标 → companion object 直接嵌套类/SAM 接口名集合（不含单例对象）
        self.static_value_types = {}  # 类体 { 的 token 下标 → 可作值引用的直接嵌套类型（object / 含可见 companion 的类）
        self.nested_ctor_arities = {}  # 类体/-1 { 的 token 下标 → {直接非 inner 嵌套类/SAM 接口: [sig, ...]}
        self.invoke_arities = {}  # 类/枚举/object 体 { 的 token 下标 → 公开 operator fun invoke 签名列表
        self.private_invoke_arities = {}  # 类/枚举/object 体 { 的 token 下标 → private operator fun invoke 签名列表
        self.protected_invoke_arities = {}  # 类/枚举/object 体 { 的 token 下标 → protected operator fun invoke 签名列表
        self.companion_owner = {}  # companion object 体 { 下标 → 宿主类体 { 下标
        self.private_value_members = {}  # 类/对象/-1 下标 → private val/var 简单名集合
        self.protected_value_members = {}  # 类/对象/-1 下标 → protected val/var 简单名集合
        self.ext_invoke_sigs = []  # [(所属类体/-1 下标, 是否 private, 是否 protected, sig), ...]：扩展 operator fun T.invoke
        self.ext_fun_specs = {}  # 类体/-1 下标 → {扩展函数简单名: [sig, ...]}
        self.ext_val_specs = {}  # 类体/-1 下标 → {扩展属性简单名: [(is_priv, is_prot, rec_k, ret_k, tp_names), ...]}
        self.imported_invoke_pkgs = set()  # 文件头显式 import a.b.invoke 的包名集合
        self.companion_invoke_canons = set()  # 伴生对象声明了 operator fun invoke 的类规范名集合
        self.companion_invoke_sigs = {}  # 类规范名 → 伴生对象 operator fun invoke 签名列表
        self.companion_canons = {}  # 宿主类规范名 → 非 private 伴生对象规范名
        self.private_companions = set()  # private companion object 的类体 { 下标集合
        self.host_private_companions = set()  # 拥有 private companion object 的宿主类体 { 下标集合
        self.private_class_canons = set()  # private class / object 规范名集合（不导出构造/对象名到跨文件表）
        self.object_names = set()  # 文件内 object 规范名集合（用于 val c = Impl 推断）
        self.star_imports = ()  # 文件头星号导入包列表
        self.nested_value_invoke_arities = {}  # 类体 { 的 token 下标 → {嵌套值类型: [sig, ...]}
        self._re_resolve = None  # scan 建好 project_types 后原地重解析全部 raw 声明类型的钩子


def _parens_hold_function_type(tokens, open_p, end_p):
    """(@Ann (...)) 中的括号是否实际是函数类型（含内层注解/可空/suspend 包装），而非注解构造实参。"""
    total = len(tokens)
    if end_p < total and tokens[end_p][0] in ("->", "?"):
        return True
    lo, hi = open_p + 1, end_p - 1
    while lo < hi:
        if tokens[hi - 1][0] == "?":
            return True
        if tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == hi:
            lo += 1
            hi -= 1
            continue
        paren = bracket = brace = angle = 0
        pos = lo
        while pos < hi:
            tok = tokens[pos][0]
            if tok == "->":
                if paren == 0 and bracket == 0 and brace == 0 and angle == 0:
                    return True
            elif tok == "(":
                paren += 1
            elif tok == ")" and paren > 0:
                paren -= 1
            elif tok == "[":
                bracket += 1
            elif tok == "]" and bracket > 0:
                bracket -= 1
            elif tok == "{":
                brace += 1
            elif tok == "}" and brace > 0:
                brace -= 1
            elif tok == "<":
                angle += 1
            elif tok == ">" and angle > 0:
                angle -= 1
            pos += 1
        if tokens[lo][0] == "suspend":
            lo += 1
            continue
        if tokens[lo][0] == "@":
            next_lo = lo + 1
            if next_lo < hi and tokens[next_lo][0] == "[":
                next_lo = skip_balanced(tokens, next_lo, "[", "]")
            else:
                if next_lo + 1 < hi and tokens[next_lo][0] in USE_SITE_TARGETS and tokens[next_lo + 1][0] == ":":
                    next_lo += 2
                if next_lo < hi and is_identifier(tokens[next_lo][0]):
                    next_lo += 1
                    while next_lo + 1 < hi and tokens[next_lo][0] == "." and is_identifier(tokens[next_lo + 1][0]):
                        next_lo += 2
                    if next_lo < hi and tokens[next_lo][0] == "<":
                        next_lo = skip_balanced(tokens, next_lo, "<", ">")
                    if next_lo < hi and tokens[next_lo][0] == "(":
                        p_end = skip_balanced(tokens, next_lo, "(", ")")
                        if p_end < hi:
                            next_lo = p_end
            if next_lo > lo:
                lo = next_lo
                continue
        break
    return False


def skip_annotation(tokens, index):
    """tokens[index] 是注解的 @：跳过 @[...]、@use-site:Name<...>(...)，返回之后的下标。"""
    total = len(tokens)
    index += 1
    if index < total and tokens[index][0] == "[":
        return skip_balanced(tokens, index, "[", "]")
    if index + 1 < total and tokens[index][0] in USE_SITE_TARGETS and tokens[index + 1][0] == ":":
        index += 2
    if index < total and not is_identifier(tokens[index][0]):
        return index
    index += 1
    while index + 1 < total and tokens[index][0] == "." and is_identifier(tokens[index + 1][0]):
        index += 2
    if index < total and tokens[index][0] == "<":
        index = skip_balanced(tokens, index, "<", ">")
    if index < total and tokens[index][0] == "(":
        end_p = skip_balanced(tokens, index, "(", ")")
        if not _parens_hold_function_type(tokens, index, end_p):
            index = end_p
    return index


# Kotlin 类型位置只排除硬关键字；private/get/set/where/by/constructor/init 等软关键字与修饰符均可作类型名。
NOT_A_TYPE_NAME = KOTLIN_HARD_KEYWORDS


def is_type_name(token):
    return is_identifier(token) and token not in NOT_A_TYPE_NAME


def _skip_dotted_type_name(tokens, index):
    """tokens[index] 是类型名：跳过带点分限定与泛型实参的类型名序列，返回之后的下标。"""
    total = len(tokens)
    while True:
        index += 1
        while index + 1 < total and tokens[index][0] == "." and is_type_name(tokens[index + 1][0]):
            index += 2
        if index < total and tokens[index][0] == "<":
            index = skip_balanced(tokens, index, "<", ">")
        if index + 1 < total and tokens[index][0] == "." and is_type_name(tokens[index + 1][0]):
            index += 1
            continue
        break
    return index


def _is_suspend_type_prefix(tokens, index):
    """tokens[index] 是 `suspend`：仅当后面确实起始函数类型（`(...)`、`@Ann ...` 或 `Receiver.(`）时视为修饰符。"""
    total = len(tokens)
    nxt = index + 1
    if nxt >= total:
        return False
    if tokens[nxt][0] in ("@", "("):
        return True
    if not is_type_name(tokens[nxt][0]):
        return False
    probe = _skip_dotted_type_name(tokens, nxt)
    while probe < total and tokens[probe][0] == "?":
        probe += 1
    return probe + 1 < total and tokens[probe][0] == "." and tokens[probe + 1][0] == "("


def skip_type(tokens, index):
    """跳过一个类型写法（前导注解、点分名、泛型参数、可空标、函数类型的 -> 与 suspend），停在类型之后的下标。

    只在类型起始与 `->` 之后跳过前导注解；遇到完整类型名之后如果不再是 `.`/`<`/`?`/`->`，
    立即停止，避免吞掉下一条声明上的 `@Ann`。
    """
    total = len(tokens)
    while index < total:
        while index < total and (tokens[index][0] == "@" or (
            tokens[index][0] == "suspend" and _is_suspend_type_prefix(tokens, index)
        )):
            index = skip_annotation(tokens, index) if tokens[index][0] == "@" else index + 1
        if index < total and tokens[index][0] == "(":
            index = skip_balanced(tokens, index, "(", ")")
            was_parens = True
        elif index < total and is_type_name(tokens[index][0]):
            was_parens = False
            index = _skip_dotted_type_name(tokens, index)
        else:
            break
        while index < total and tokens[index][0] == "?":
            index += 1
            was_parens = False
        if index + 1 < total and tokens[index][0] == "." and tokens[index + 1][0] == "(":
            index += 1
            continue
        if was_parens and index < total and tokens[index][0] == "->":
            index += 1
            continue
        break
    return index


# 表达式里一个操作数之后还能接的二目运算与关键字运算（Elvis 的 ? 归在后缀里，剩下冒号；as / is / in 后面是类型或操作数）。
EXPRESSION_OPERATORS = (":", "+", "-", "*", "/", "%", "&", "|", "=", "<", ">", "as", "is", "in")
# 尾随 lambda 的 { … } 之后还能接的 token。类体 { … } 之后只会是文件尾、下一条声明或外层的右花括号，
# 所以块后面是这些 token 就说明它是表达式里的 lambda，而不是类体。
EXPRESSION_CONTINUES = EXPRESSION_OPERATORS + (".", "?", "!", "(", "[", "{", ",", "where")


_CONTINUATION_BEFORE_DECL = frozenset((
    "=", "by", ":", ".", "::", "->", ",", "(", "[", "+", "-", "*", "/", "%", "&", "|", "<", ">",
    "as", "is", "in", "return", "throw", "else", "!", "?:", "..", "..<",
    "==", "!=", "===", "!==", "<=", ">=", "&&", "||",
))
_NON_DECL_BEFORE_MODIFIER = _CONTINUATION_BEFORE_DECL - frozenset(("(", ",", "!", ">"))


def _starts_declaration_at(tokens, index, allow_param=False, min_index=0):
    """tokens[index]（连同前面的修饰符与注解）是否处在声明或类成员起点，而非接在 `=` 或上一条表达式后面。"""
    _, hdr_start = _preceding_modifier_scan(tokens, index, min_index=min_index)
    if hdr_start <= min_index:
        return True
    prev_tok = tokens[hdr_start - 1][0]
    if prev_tok in ("{", "}", ";"):
        return True
    if allow_param and prev_tok in ("(", ","):
        return True
    if prev_tok == "!" and hdr_start >= min_index + 2 and tokens[hdr_start - 2][0] == "!" and _is_tight_op(tokens, hdr_start - 1):
        return tokens[hdr_start][2] != tokens[hdr_start - 1][2]
    return tokens[hdr_start][2] != tokens[hdr_start - 1][2] and prev_tok not in _CONTINUATION_BEFORE_DECL


def _is_visibility_modifier_at(tokens, index, min_index=0):
    """tokens[index] 是可见性关键字：仅当在声明边界修饰声明/修饰符序列时视为修饰符；类头与类内 constructor 另由结构登记。"""
    total = len(tokens)
    if index < 0 or index >= total or tokens[index][0] not in VISIBILITY_MODIFIERS:
        return False
    cur = index + 1
    while cur < total and (
        tokens[cur][0] == "@"
        or (tokens[cur][0] in DECLARATION_MODIFIERS and tokens[cur][0] not in VISIBILITY_MODIFIERS and tokens[cur][0] != "fun")
    ):
        cur = skip_annotation(tokens, cur) if tokens[cur][0] == "@" else cur + 1
    if cur >= total or tokens[cur][0] not in DECLARATION_KEYWORDS + MEMBER_KEYWORDS:
        return False
    return _starts_declaration_at(tokens, index, allow_param=(tokens[cur][0] in MEMBER_KEYWORDS), min_index=min_index)


def _is_non_infix_clause(tokens, index):
    """tokens[index] 是标识符：在表达式位置是否属于硬关键字、修饰符或 where 约束（非中缀函数调用）。"""
    tok = tokens[index][0]
    if tok in KOTLIN_HARD_KEYWORDS:
        return True
    total = len(tokens)
    next_tok = tokens[index + 1][0] if index + 1 < total else ""
    return (
        _is_visibility_modifier_at(tokens, index - 1)
        or _is_visibility_modifier_at(tokens, index)
        or (tok == "where" and index + 2 < total and is_identifier(next_tok) and tokens[index + 2][0] == ":")
    )


def continues_expression(tokens, index):
    if index >= len(tokens):
        return False
    token = tokens[index][0]
    if token in EXPRESSION_CONTINUES:
        return True
    return (is_identifier(token) and not _is_non_infix_clause(tokens, index)
            and index > 0 and tokens[index][2] == tokens[index - 1][2])


TYPE_ARG_STOPPERS = frozenset((
    ":", "=", ";", "{", "}", "==", "!=", "<=", ">=", "&&", "||", "+", "-", "/", "%",
    "return", "throw", "if", "else", "for", "while", "when", "do", "val", "var", "fun",
    "class", "interface", "object", "typealias",
))


def _skip_trailing_lambda_prefix(tokens, probe):
    total = len(tokens)
    while probe < total:
        if tokens[probe][0] == "@":
            probe = skip_annotation(tokens, probe)
        elif (is_identifier(tokens[probe][0]) and tokens[probe][0] not in KOTLIN_HARD_KEYWORDS
              and probe + 1 < total and tokens[probe + 1][0] == "@"
              and _is_tight_at(tokens, probe + 1)):
            probe += 2
        else:
            break
    return probe


def _paren_prefix_token(tokens, close_idx):
    """tokens[close_idx] 是 `)`：返回匹配 `(` 之前的紧邻 token（超出边界返回空串）。"""
    depth, cursor = 1, close_idx - 1
    while cursor >= 0 and depth > 0:
        tok = tokens[cursor][0]
        if tok == ")":
            depth += 1
        elif tok == "(":
            depth -= 1
        cursor -= 1
    return tokens[cursor][0] if depth == 0 and cursor >= 0 else ""


def find_type_args_end(tokens, index):
    """若 tokens[index] (`<`) 是表达式里的泛型实参 `f<A, B>(...)` / `f<A> { ... }` / `T<A>::m`，返回 `>` 后下标，否则 None。"""
    total = len(tokens)
    if index >= total or tokens[index][0] != "<":
        return None
    depth = paren = bracket = brace = 0
    cursor = index
    while cursor < total:
        tok = tokens[cursor][0]
        if tok == "<" and paren == 0 and bracket == 0 and brace == 0:
            depth += 1
        elif tok == ">" and paren == 0 and bracket == 0 and brace == 0:
            depth -= 1
            if depth == 0:
                nxt = tokens[cursor + 1][0] if cursor + 1 < total else ""
                nxt2 = tokens[cursor + 2][0] if cursor + 2 < total else ""
                if nxt in ("(", "{") or (nxt == ":" and nxt2 == ":"):
                    return cursor + 1
                probe = _skip_trailing_lambda_prefix(tokens, cursor + 1)
                if probe > cursor + 1 and probe < total and tokens[probe][0] == "{":
                    return cursor + 1
                return None
        elif tok == "(":
            paren += 1
        elif tok == ")":
            if paren == 0:
                return None
            paren -= 1
        elif tok == "[":
            bracket += 1
        elif tok == "]":
            if bracket == 0:
                return None
            bracket -= 1
        elif tok == "{":
            brace += 1
        elif tok == "}":
            if brace == 0:
                return None
            brace -= 1
        elif paren == 0 and bracket == 0 and brace == 0 and tok in TYPE_ARG_STOPPERS:
            return None
        cursor += 1
    return None


def _skip_jump_expression(tokens, index, allow_trailing_brace=True, same_line_callable=False):
    total = len(tokens)
    tok, _, jump_line = tokens[index]
    index += 1
    if tok == "return" and index + 1 < total and tokens[index][0] == "@" and _is_tight_at(tokens, index) and is_identifier(tokens[index + 1][0]):
        index += 2
    same_line_ok = tok == "throw" or (index < total and tokens[index][2] == jump_line)
    if index < total and same_line_ok and tokens[index][0] not in ("}", ";", "else", ")", ",", "]"):
        return skip_delegation(tokens, index, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
    return index


def skip_expression_term(tokens, index, allow_trailing_brace=False, same_line_callable=False):
    """读一个操作数连同它的后缀（成员访问、调用、下标、泛型实参、尾随 lambda、!! 与可空标），返回之后的下标。

    读不了操作数时原样返回下标。类头委托中（allow_trailing_brace=False），尾随 `{ … }` 之后还须接
    表达式才算 lambda，否则留作类体；普通表达式中（allow_trailing_brace=True）尾随 `{ … }` 直接纳入。
    """
    total = len(tokens)
    if index >= total:
        return index
    token = tokens[index][0]
    callable_head = False
    trailing_lambda_newline_ok = False
    if token == "@":
        return skip_expression_term(tokens, skip_annotation(tokens, index), allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
    if token in ("this", "super"):
        index += 3 if index + 2 < total and tokens[index + 1][0] == "@" and _is_tight_at(tokens, index + 1) and is_identifier(tokens[index + 2][0]) else 1
        callable_head = True
    elif token in ("break", "continue"):
        index += 1
        if index + 1 < total and tokens[index][0] == "@" and _is_tight_at(tokens, index) and is_identifier(tokens[index + 1][0]):
            index += 2
        return index
    elif token in ("return", "throw"):
        return _skip_jump_expression(tokens, index, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
    elif (is_identifier(token) and token not in KOTLIN_HARD_KEYWORDS
          and index + 1 < total and tokens[index + 1][0] == "@"
          and _is_tight_at(tokens, index + 1)):  # 标签：label@{ … }、label@ impl
        return skip_expression_term(tokens, index + 2, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
    elif token == ":" and index + 2 < total and tokens[index + 1][0] == ":" and is_identifier(tokens[index + 2][0]):
        index += 3
        callable_head = True
    elif token in ("+", "-", "!"):
        return skip_expression_term(tokens, index + 1, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
    elif token == "." and index + 1 < total and tokens[index + 1][0][0].isdigit():
        index += 2
        callable_head = True
    elif token[0].isdigit():
        index += 1
        callable_head = True
    elif token in ("(", "["):
        index = skip_balanced(tokens, index, token, ")" if token == "(" else "]")
        callable_head = True
    elif token == "<literal>":
        while index < total and tokens[index][0] == "<literal>":  # 字符串模板：字面量与 { … } 交替
            index += 1
            if index < total and tokens[index][0] == "{":
                index = skip_balanced(tokens, index, "{", "}")
        callable_head = True
    elif token == "object":
        index += 2 if index + 1 < total and tokens[index + 1][0] == ":" else 1
        index = skip_supertypes(tokens, index)  # 匿名对象：object : 超类型列表
        if index < total and tokens[index][0] == "{":
            index = skip_balanced(tokens, index, "{", "}")
        callable_head = True
    elif token in ("if", "when", "try"):
        index += 1
        if index < total and tokens[index][0] == "(" and token != "try":
            index = skip_balanced(tokens, index, "(", ")")
        if token == "if":
            index = skip_delegation(tokens, index, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
            if index < total and tokens[index][0] == "else":
                index = skip_delegation(tokens, index + 1, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
        elif token == "when":
            index = skip_when_body(tokens, index)
        else:
            index = skip_try_body(tokens, index)
    elif token == "{":
        index = skip_balanced(tokens, index, "{", "}")
        callable_head = True
    elif token == "fun" and not (index + 1 < total and tokens[index + 1][0] == "interface"):
        cur = index + 1
        if cur < total and tokens[cur][0] == "<":
            cur = skip_balanced(tokens, cur, "<", ">")
        _, _, cur = declared_member(tokens, cur)
        if cur < total and tokens[cur][0] == ".":
            cur += 1
        if cur < total and tokens[cur][0] == "(":
            cur = skip_balanced(tokens, cur, "(", ")")
        sig_end = _member_sig_tail(tokens, cur)
        if sig_end < total and tokens[sig_end][0] == "{":
            index = skip_balanced(tokens, sig_end, "{", "}")
            callable_head = True
        elif sig_end < total and tokens[sig_end][0] == "=":
            return skip_delegation(tokens, sig_end + 1, allow_trailing_brace=True, same_line_callable=same_line_callable)
        else:
            index = sig_end
            callable_head = True
    elif token in ("true", "false", "null"):
        index += 1
        callable_head = True
    elif is_identifier(token) and token not in KOTLIN_HARD_KEYWORDS:
        index += 1
        callable_head = True
    else:
        return index
    while index < total:
        token = tokens[index][0]
        if token == "." and index + 1 < total and (
            is_identifier(tokens[index + 1][0]) or tokens[index + 1][0][0].isdigit()
        ):
            index += 2
            callable_head = True
            trailing_lambda_newline_ok = False
        elif (token == ":" and index + 2 < total and tokens[index + 1][0] == ":"
              and is_identifier(tokens[index + 2][0])
              and (not same_line_callable or tokens[index][2] == tokens[index - 1][2])):
            index += 3
            callable_head = True
            trailing_lambda_newline_ok = False
        elif token in ("?", "!"):
            index += 1
            trailing_lambda_newline_ok = False
        elif token in ("(", "["):
            index = skip_balanced(tokens, index, token, ")" if token == "(" else "]")
            callable_head = True
            trailing_lambda_newline_ok = token == "("
        elif token == "<":
            end_gt = find_type_args_end(tokens, index)
            if end_gt is None:
                break
            index = end_gt
            callable_head = True
            trailing_lambda_newline_ok = True
        elif callable_head and (
            token == "{"
            or token == "@"
            or (
                is_identifier(token) and token not in KOTLIN_HARD_KEYWORDS
                and index + 1 < total and tokens[index + 1][0] == "@"
                and _is_tight_at(tokens, index + 1)
            )
        ) and (trailing_lambda_newline_ok or (index > 0 and tokens[index][2] == tokens[index - 1][2])):
            probe = _skip_trailing_lambda_prefix(tokens, index)
            if probe >= total or tokens[probe][0] != "{":
                break
            after = skip_balanced(tokens, probe, "{", "}")
            if not allow_trailing_brace and not continues_expression(tokens, after):
                break
            index = after
            callable_head = True
            trailing_lambda_newline_ok = False
        else:
            break
    return index


def skip_when_body(tokens, index):
    """when 的分支花括号结构：{ … }，返回之后的下标。"""
    total = len(tokens)
    if index < total and tokens[index][0] == "(" and index + 1 < total and tokens[index + 1][0] == "{":
        index = skip_balanced(tokens, index, "(", ")")
    if index < total and tokens[index][0] == "{":
        index = skip_balanced(tokens, index, "{", "}")
    return index


def skip_try_body(tokens, index, clause_indices=None):
    """try 的花括号结构：{ … }、成对的 catch (…) { … } 与至多一个终结 finally { … }，返回之后的下标。"""
    total = len(tokens)
    if index < total and tokens[index][0] == "{":
        index = skip_balanced(tokens, index, "{", "}")
    while index + 1 < total and tokens[index][0] == "catch" and tokens[index + 1][0] == "(":
        after_p = skip_balanced(tokens, index + 1, "(", ")")
        if after_p >= total or tokens[after_p][0] != "{":
            break
        if clause_indices is not None:
            clause_indices.add(index)
        index = skip_balanced(tokens, after_p, "{", "}")
    if index + 1 < total and tokens[index][0] == "finally" and tokens[index + 1][0] == "{":
        if clause_indices is not None:
            clause_indices.add(index)
        index = skip_balanced(tokens, index + 1, "{", "}")
    return index


def _consume_binary_operator(tokens, index):
    """若 tokens[index] 是二目运算符（含 ==/!=/<=/>=/&&/||/!in/!is/../..< 等多 token 形式），返回 (类型运算符否, 后继下标)。"""
    total = len(tokens)
    tok = tokens[index][0]
    nxt = tokens[index + 1][0] if index + 1 < total else ""
    nxt2 = tokens[index + 2][0] if index + 2 < total else ""
    if tok in ("as", "is"):
        return True, index + (2 if tok == "as" and nxt == "?" else 1)
    if tok == "in":
        return False, index + 1
    if tok == "!" and nxt in ("in", "is"):
        return nxt == "is", index + 2
    three = tok + nxt + nxt2
    if three in ("===", "!==", "..<"):
        return False, index + 3
    two = tok + nxt
    if two in ("==", "!=", "<=", ">=", "&&", "||", "?:", ".."):
        return False, index + 2
    if tok in EXPRESSION_OPERATORS:
        return False, index + 1
    return None


def skip_delegation(tokens, index, allow_trailing_brace=False, same_line_callable=False):
    """tokens[index] 是委托或初始化表达式的第一 token：读到表达式结束，返回之后的下标。

    一个操作数连同后缀由 skip_expression_term 读；之后只要还是二目运算符（Elvis、as / is、算术、逻辑与比较）或
    同逻辑行中缀调用（a choose b），就接着读下一个操作数。停在 , where、下一条声明与读不出操作数的地方。
    """
    total = len(tokens)
    index = skip_expression_term(tokens, index, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
    while index < total:
        tok = tokens[index][0]
        op = _consume_binary_operator(tokens, index)
        if op is not None:
            is_type_op, after_op = op
            if is_type_op:
                index = skip_type(tokens, after_op)
            else:
                after = skip_expression_term(tokens, after_op, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
                if after == after_op:
                    break
                index = after
        elif (is_identifier(tok) and not _is_non_infix_clause(tokens, index)
              and index > 0 and tokens[index][2] == tokens[index - 1][2]):
            after = skip_expression_term(tokens, index + 1, allow_trailing_brace=allow_trailing_brace, same_line_callable=same_line_callable)
            if after == index + 1:
                break
            index = after
        else:
            break
    return index


def skip_supertypes(tokens, index, on_ctor_args=None, on_delegation=None):
    """tokens[index] 是超类型列表的第一项（冒号之后）：跳到列表结束，返回之后的下标。"""
    total = len(tokens)
    while index < total:
        index = skip_type(tokens, index)
        if index < total and tokens[index][0] == "(":  # 超类构造参数
            end_arg = skip_balanced(tokens, index, "(", ")")
            if on_ctor_args is not None:
                on_ctor_args(index + 1, end_arg - 1)
            index = end_arg
        if index < total and tokens[index][0] == "by":
            by_pos = index
            end_del = skip_delegation(tokens, index + 1)
            if on_delegation is not None:
                on_delegation(by_pos, end_del)
            index = end_del
        if index < total and tokens[index][0] == ",":  # 超类型列表项必须以逗号分隔
            index += 1
            continue
        break
    return index


def skip_where(tokens, index):
    """tokens[index] 是 where：跳过「类型参数 : 上界」的逗号列表，返回之后的下标。"""
    total = len(tokens)
    index += 1
    while index < total:
        if not is_identifier(tokens[index][0]):
            break
        index = skip_type(tokens, index)
        if index < total and tokens[index][0] == ":":
            index = skip_type(tokens, index + 1)
        if index < total and tokens[index][0] == ",":
            index += 1
            continue
        break
    return index


def skip_statement(tokens, index):
    """读一条语句或控制流分支（for/while/do/if/{...}/return/表达式），用于无花括号循环作用域界定。"""
    total = len(tokens)
    while index < total:
        if tokens[index][0] == "@":
            index = skip_annotation(tokens, index)
        elif (is_identifier(tokens[index][0]) and tokens[index][0] not in KOTLIN_HARD_KEYWORDS
              and index + 1 < total and tokens[index + 1][0] == "@"
              and _is_tight_at(tokens, index + 1)):
            index += 2
        else:
            break
    if index >= total:
        return index
    tok = tokens[index][0]
    if tok == "{":
        return skip_balanced(tokens, index, "{", "}")
    if tok in ("for", "while"):
        index += 1
        if index < total and tokens[index][0] == "(":
            index = skip_balanced(tokens, index, "(", ")")
        return skip_statement(tokens, index)
    if tok == "do":
        index = skip_statement(tokens, index + 1)
        if index < total and tokens[index][0] == "while":
            index += 1
            if index < total and tokens[index][0] == "(":
                index = skip_balanced(tokens, index, "(", ")")
        return index
    if tok == "if":
        index += 1
        if index < total and tokens[index][0] == "(":
            index = skip_balanced(tokens, index, "(", ")")
        index = skip_statement(tokens, index)
        if index < total and tokens[index][0] == "else":
            index = skip_statement(tokens, index + 1)
        return index
    if tok in ("break", "continue"):
        index += 1
        if index + 1 < total and tokens[index][0] == "@" and _is_tight_at(tokens, index) and is_identifier(tokens[index + 1][0]):
            index += 2
        return index
    if tok in ("return", "throw"):
        return _skip_jump_expression(tokens, index, allow_trailing_brace=True, same_line_callable=True)
    return skip_delegation(tokens, index, allow_trailing_brace=True, same_line_callable=True)


def skip_ctor_prefix(tokens, index):
    """类头里类型名之后到主构造器 `(` 之前的偏移（跳过泛型与修饰符/注解）。"""
    total = len(tokens)
    if index < total and tokens[index][0] == "<":
        index = skip_balanced(tokens, index, "<", ">")
    while index < total and tokens[index][0] == "@":
        index = skip_annotation(tokens, index)
    cursor = index
    while cursor < total and (tokens[cursor][0] in DECLARATION_MODIFIERS or tokens[cursor][0] == "@"):
        cursor = skip_annotation(tokens, cursor) if tokens[cursor][0] == "@" else cursor + 1
    if cursor < total and tokens[cursor][0] == "constructor":
        index = cursor + 1
    return index


def skip_class_header(tokens, index):
    """tokens[index] 是类型名之后：跳过泛型参数、主构造器（连同它前面的注解与修饰符）、超类型列表与 where 约束。

    返回类体 { 的下标；无体类型返回它之后第一个 token 的下标，调用方据此决定是否压栈。主构造器的参数列表整体
    跳过，默认值里的 lambda（= { … }）不会被当成交付给调用方的花括号；构造器前的注解与修饰符只有后面确实是
    constructor 时才属于这个类头，否则那是下一条声明的开始。
    """
    total = len(tokens)
    index = skip_ctor_prefix(tokens, index)
    if index < total and tokens[index][0] == "(":
        index = skip_balanced(tokens, index, "(", ")")
    if index < total and tokens[index][0] == ":":
        index = skip_supertypes(tokens, index + 1)
    if index < total and tokens[index][0] == "where":
        index = skip_where(tokens, index)
    return index


def declared_member(tokens, index):
    """fun [<泛型>] / val / var 之后的声明名：返回 (名字或 None, 是否扩展成员, 之后的下标)。

    接收者前面可以带注解或 suspend，可以带泛型与可空标：@Ann Receiver<T>?.name；函数类型的接收者整体
    括起来：((A) -> B).name 或 (A) -> B.name。点分之后最后一个名字是声明的成员，前面都是接收者。
    """
    total = len(tokens)
    while index < total and tokens[index][0] == "@":
        index = skip_annotation(tokens, index)
    if index >= total:
        return None, False, index
    declared, extension = None, False
    if tokens[index][0] == "(":
        end_p = skip_balanced(tokens, index, "(", ")")
        probe = end_p
        while probe < total and tokens[probe][0] == "?":
            probe += 1
        if probe >= total or tokens[probe][0] not in ("->", "."):
            return None, False, index  # 匿名函数 fun(x: Int) 自己的参数表，不是函数类型接收者
        index = probe
        if tokens[index][0] == "->":
            index += 1
            while index < total and (tokens[index][0] == "@" or (tokens[index][0] == "suspend" and _is_suspend_type_prefix(tokens, index))):
                index = skip_annotation(tokens, index) if tokens[index][0] == "@" else index + 1
            if index < total and tokens[index][0] == "(":
                index = skip_balanced(tokens, index, "(", ")")
            elif index < total and is_identifier(tokens[index][0]):
                index += 1
            if index < total and tokens[index][0] == "<":
                index = skip_balanced(tokens, index, "<", ">")
            while index < total and tokens[index][0] in ("?", "->"):
                index += 1
                while index < total and tokens[index][0] == "@":
                    index = skip_annotation(tokens, index)
                if index < total and tokens[index][0] == "(":
                    index = skip_balanced(tokens, index, "(", ")")
                elif index < total and is_identifier(tokens[index][0]):
                    index += 1
    elif is_identifier(tokens[index][0]):
        declared = tokens[index][0]
        index += 1
        if index < total and tokens[index][0] == "<":
            index = skip_balanced(tokens, index, "<", ">")
        if index < total and tokens[index][0] == "?":
            index += 1
    else:
        return None, False, index
    while index + 1 < total and tokens[index][0] == "." and is_identifier(tokens[index + 1][0]):
        index += 2
        declared, extension = tokens[index - 1][0], True
        if index < total and tokens[index][0] == "<":
            index = skip_balanced(tokens, index, "<", ">")
        if index < total and tokens[index][0] == "?":
            index += 1
    if index < total and tokens[index][0] == ".":
        declared = None  # fun String.(x: Int) -> Unit：带接收者的匿名函数没有名字
    if declared is None:
        return None, extension, index
    return name(declared), extension, index


def _extract_param_specs(tokens, start, end, out_type_spans=None):
    """参数表 tokens[start:end] 中的 (token 下标, 简单名, 默认值区间或 None, 是否 vararg) 列表。"""
    details = []
    paren = bracket = brace = angle = 0
    after_colon = in_default = is_vararg = False
    last_ident = None
    type_start = None
    type_end = None
    default_start = None
    index = start
    while index < end:
        tok = tokens[index][0]
        depth_zero = paren == 0 and bracket == 0 and brace == 0 and angle == 0
        if depth_zero and not in_default and tok == "@":
            index = skip_annotation(tokens, index)
            continue
        if tok in ("(", "[", "{"):
            if tok == "(":
                paren += 1
            elif tok == "[":
                bracket += 1
            else:
                brace += 1
            if depth_zero and not after_colon:
                last_ident = None
        elif tok in (")", "]", "}"):
            if tok == ")" and paren > 0:
                paren -= 1
            elif tok == "]" and bracket > 0:
                bracket -= 1
            elif tok == "}" and brace > 0:
                brace -= 1
        elif tok == "<":
            if paren == 0 and bracket == 0 and brace == 0 and not in_default and after_colon:
                angle += 1
            elif in_default and paren == 0 and bracket == 0 and brace == 0:
                end_gt = find_type_args_end(tokens, index)
                if end_gt is not None:
                    index = end_gt
                    continue
        elif tok == ">" and paren == 0 and bracket == 0 and brace == 0 and not in_default and angle > 0:
            angle -= 1
        elif depth_zero and tok == ":" and not after_colon:
            after_colon = True
            type_start = index + 1
            type_end = None
        elif depth_zero and tok == "=" and not in_default:
            after_colon = True
            in_default = True
            type_end = index
            default_start = index + 1
        elif depth_zero and tok == ",":
            if last_ident is not None:
                details.append((last_ident[0], last_ident[1], (default_start, index) if in_default else None, is_vararg))
                if out_type_spans is not None:
                    t_end = type_end if type_end is not None else index
                    out_type_spans.append((type_start, t_end) if type_start is not None and type_start < t_end else None)
            last_ident = None
            type_start = None
            type_end = None
            default_start = None
            after_colon = False
            in_default = False
            is_vararg = False
        elif (depth_zero and not after_colon and tok == "vararg"
              and index + 1 < end and tokens[index + 1][0] not in (":", ",", "=")):
            is_vararg = True
        elif (depth_zero and not after_colon and is_identifier(tok)
              and ((index + 1 < end and tokens[index + 1][0] in (":", ",", "="))
                   or index + 1 == end
                   or (tok not in DECLARATION_MODIFIERS and tok not in ("val", "var", "vararg", "crossinline", "noinline")))):
            last_ident = (index, name(tok))
        index += 1
    if last_ident is not None:
        details.append((last_ident[0], last_ident[1], (default_start, end) if in_default else None, is_vararg))
        if out_type_spans is not None:
            t_end = type_end if type_end is not None else end
            out_type_spans.append((type_start, t_end) if type_start is not None and type_start < t_end else None)
    return details


def extract_param_details(tokens, start, end):
    """参数表 tokens[start:end] 中的 (token 下标, 简单名, 默认值区间或 None) 列表。"""
    return [(idx, ident, default_span) for idx, ident, default_span, _ in _extract_param_specs(tokens, start, end)]


def _count_comma_items(tokens, start, end):
    """统计 tokens[start:end] 内顶层（括号/方括号/花括号/角括号平衡且跳过注解）逗号分隔项数。"""
    paren = bracket = brace = angle = 0
    count = 0
    has_item = False
    index = start
    while index < end:
        tok = tokens[index][0]
        if tok == "@" and paren == 0 and bracket == 0 and brace == 0 and angle == 0:
            index = skip_annotation(tokens, index)
            continue
        if tok == "(":
            paren += 1
            has_item = True
        elif tok == ")" and paren > 0:
            paren -= 1
        elif tok == "[":
            bracket += 1
            has_item = True
        elif tok == "]" and bracket > 0:
            bracket -= 1
        elif tok == "{":
            brace += 1
            has_item = True
        elif tok == "}" and brace > 0:
            brace -= 1
        elif tok == "<":
            angle += 1
            has_item = True
        elif tok == ">" and angle > 0:
            angle -= 1
        elif paren == 0 and bracket == 0 and brace == 0 and angle == 0 and tok == ",":
            if has_item:
                count += 1
                has_item = False
        else:
            has_item = True
        index += 1
    if has_item:
        count += 1
    return count


def _split_comma_slices(tokens, start, end, in_type=False):
    """按顶层逗号切分 tokens[start:end] 为 [(seg_start, seg_end), ...] 区间。"""
    paren = bracket = brace = angle = 0
    slices = []
    seg_start = start
    has_item = False
    index = start
    while index < end:
        tok = tokens[index][0]
        depth_zero = paren == 0 and bracket == 0 and brace == 0 and angle == 0
        if tok == "(":
            paren += 1
            has_item = True
        elif tok == ")" and paren > 0:
            paren -= 1
        elif tok == "[":
            bracket += 1
            has_item = True
        elif tok == "]" and bracket > 0:
            bracket -= 1
        elif tok == "{":
            brace += 1
            has_item = True
        elif tok == "}" and brace > 0:
            brace -= 1
        elif in_type and tok == "<":
            angle += 1
            has_item = True
        elif in_type and tok == ">" and angle > 0:
            angle -= 1
        elif depth_zero and tok == "<":
            end_gt = find_type_args_end(tokens, index)
            if end_gt is not None:
                has_item = True
                index = end_gt
                continue
        elif depth_zero and tok == ",":
            if has_item and seg_start < index:
                slices.append((seg_start, index))
            seg_start = index + 1
            has_item = False
        else:
            has_item = True
        index += 1
    if has_item and seg_start < end:
        slices.append((seg_start, end))
    return tuple(slices)


def _build_sig(params, type_param_count=0, receiver_type=None, without_receiver_sig=None, param_types=()):
    name_to_idx = {}
    for idx, (p_name, _, _) in enumerate(params):
        if p_name is not None and p_name not in name_to_idx:
            name_to_idx[p_name] = idx
    min_args = sum(1 for _, has_def, is_var in params if not has_def and not is_var)
    has_vararg = any(is_var for _, _, is_var in params)
    return {
        "params": params,
        "name_to_idx": name_to_idx,
        "min_args": min_args,
        "max_args": None if has_vararg else len(params),
        "type_param_count": type_param_count,
        "receiver_type": receiver_type,
        "without_receiver_sig": without_receiver_sig,
        "param_types": param_types,
    }


def _make_callable_sig(tokens, open_p, close_p, type_param_count=0, container_names=(), pending_sigs=None):
    """从形参括号对构造可调用签名字典（含形参类型区间、命名索引、vararg 与泛型参数数）。"""
    type_spans = [] if pending_sigs is not None else None
    specs = _extract_param_specs(tokens, open_p + 1, close_p - 1, out_type_spans=type_spans)
    params = tuple((p_name, default_span is not None, is_vararg) for _, p_name, default_span, is_vararg in specs)
    sig = _build_sig(params, type_param_count=type_param_count)
    if pending_sigs is not None and type_spans is not None:
        sig["_raw_param_types"] = tuple((span, container_names) if span is not None else None for span in type_spans)
        pending_sigs.append(sig)
    return sig


def _make_fixed_sig(min_args, max_args, type_param_count=0, named_single=None, receiver_type=None, pending_sigs=None):
    """构造无命名形参的定参签名（函数类型、默认构造、或具名 SAM 参数 function）。"""
    if named_single is not None:
        return _build_sig(((named_single, False, False),), type_param_count=type_param_count)
    without_rec = None
    if receiver_type is not None and min_args >= 1:
        without_rec = _make_fixed_sig(
            min_args - 1,
            (max_args - 1) if max_args is not None else None,
            type_param_count=type_param_count,
        )
    params = tuple((None, i >= min_args, False) for i in range(max_args if max_args is not None else min_args))
    sig = _build_sig(params, type_param_count=type_param_count, receiver_type=receiver_type, without_receiver_sig=without_rec)
    if pending_sigs is not None and receiver_type is not None and isinstance(receiver_type, tuple) and len(receiver_type) == 3 and isinstance(receiver_type[0], int):
        sig["_raw_receiver_type"] = receiver_type
        sig["receiver_type"] = None
        pending_sigs.append(sig)
    return sig


_SCALAR_TARGET_BY_LITERAL = {
    "IntLiteral": frozenset({"Int", "Long", "Short", "Byte", "Number", "Comparable", "Any"}),
    "ComputedSigned": frozenset({"Int", "Long", "Number", "Comparable", "Any"}),
    "Byte": frozenset({"Byte", "Number", "Comparable", "Any"}),
    "Short": frozenset({"Short", "Number", "Comparable", "Any"}),
    "Int": frozenset({"Int", "Number", "Comparable", "Any"}),
    "UIntLiteral": frozenset({"UInt", "ULong", "UShort", "UByte", "Comparable", "Any"}),
    "ComputedUnsigned": frozenset({"UInt", "ULong", "Comparable", "Any"}),
    "UByte": frozenset({"UByte", "Comparable", "Any"}),
    "UShort": frozenset({"UShort", "Comparable", "Any"}),
    "UInt": frozenset({"UInt", "Comparable", "Any"}),
    "Long": frozenset({"Long", "Number", "Comparable", "Any"}),
    "ULong": frozenset({"ULong", "Comparable", "Any"}),
    "Float": frozenset({"Float", "Number", "Comparable", "Any"}),
    "Double": frozenset({"Double", "Number", "Comparable", "Any"}),
    "Boolean": frozenset({"Boolean", "Comparable", "Any"}),
    "Char": frozenset({"Char", "Comparable", "Any"}),
    "String": frozenset({"String", "CharSequence", "Comparable", "Any"}),
}
_NUMERIC_LITERAL_RANKS = {
    "IntLiteral": 0,
    "ComputedSigned": 0,
    "Int": 0,
    "Long": 1,
    "UIntLiteral": 0,
    "ComputedUnsigned": 0,
    "UInt": 0,
    "ULong": 1,
    "Float": 2,
    "Double": 3,
}
_UNSIGNED_SCALAR_KINDS = frozenset({"UIntLiteral", "ComputedUnsigned", "UInt", "ULong"})
_SCALAR_RESULT_TYPE_NAMES = {
    "IntLiteral": "Int",
    "ComputedSigned": "Int",
    "Byte": "Byte",
    "Short": "Short",
    "Int": "Int",
    "UIntLiteral": "UInt",
    "ComputedUnsigned": "UInt",
    "UByte": "UByte",
    "UShort": "UShort",
    "UInt": "UInt",
    "Long": "Long",
    "ULong": "ULong",
    "Float": "Float",
    "Double": "Double",
    "Boolean": "Boolean",
    "Char": "Char",
    "String": "String",
}
_FIXED_SCALAR_TYPE_NAMES = frozenset(_SCALAR_RESULT_TYPE_NAMES.values())


def _default_scalar_type_name(lit_kind):
    if lit_kind is None:
        return None
    cat, val = lit_kind
    if cat == "IntLiteral" and val is not None:
        lo_i, hi_i = _INT_LITERAL_BOUNDS["Int"]
        return "Int" if lo_i <= val <= hi_i else "Long"
    if cat == "UIntLiteral" and val is not None:
        lo_u, hi_u = _INT_LITERAL_BOUNDS["UInt"]
        return "UInt" if lo_u <= val <= hi_u else "ULong"
    return _SCALAR_RESULT_TYPE_NAMES.get(cat)
_INT_LITERAL_BOUNDS = {
    "Byte": (-128, 127),
    "Short": (-32768, 32767),
    "Int": (-2147483648, 2147483647),
    "Long": (-9223372036854775808, 9223372036854775807),
    "UByte": (0, 255),
    "UShort": (0, 65535),
    "UInt": (0, 4294967295),
    "ULong": (0, 18446744073709551615),
}
_FLOAT_EXP_RE = re.compile(r"^\d[\d_]*[eE]\d[\d_]*([fFdD]?)$")
_FLOAT_EXP_SIGN_HEAD_RE = re.compile(r"^\d[\d_]*[eE]$")
_FLOAT_EXP_TAIL_RE = re.compile(r"^\d[\d_]*([fFdD]?)$")
_FLOAT_DOT_TAIL_RE = re.compile(r"^\d[\d_]*(?:[eE]\d[\d_]*)?([fFdD]?)$")


def _matching_open_paren(tokens, open_lo, close_end):
    d = 0
    for pos in range(close_end - 1, open_lo - 1, -1):
        tk = tokens[pos][0]
        if tk == ")":
            d += 1
        elif tk == "(":
            d -= 1
            if d == 0:
                return pos
    return None


def _call_site_end(tokens, c_idx):
    """返回 tokens[c_idx] 起完整调用（可选类型实参、(...)、尾随 lambda）的结束下标；不构成调用则返回 None。"""
    total = len(tokens)
    cur = c_idx + 1
    if cur < total and tokens[cur][0] == "<":
        gt_end = find_type_args_end(tokens, cur)
        if gt_end is None:
            return None
        cur = gt_end
    has_p = False
    if cur < total and tokens[cur][0] == "(":
        cur = skip_balanced(tokens, cur, "(", ")")
        has_p = True
    probe = _skip_trailing_lambda_prefix(tokens, cur)
    if probe < total and tokens[probe][0] == "{":
        cur = skip_balanced(tokens, probe, "{", "}")
        has_p = True
    return cur if has_p else None


def _prod_top_fun_cands(pkg_parts, fname, imported_aliases, star_imports, project_types, call_spec=None, match_kw=None):
    """按 Kotlin 作用域优先级收集跨文件非私有顶层函数候选：显式导入/别名 > 同包 > 星号导入。"""
    if not project_types:
        return ()
    pf_map = project_types.get("prod_top_fun_sigs", {})
    mk = match_kw or {}
    cf = lambda a, r: _type_compatible(a, r, **mk)
    tiers = []
    imp_fqn = ".".join(imported_aliases[fname]) if (imported_aliases and fname in imported_aliases) else None
    same_fqn = f"{'.'.join(pkg_parts)}.{fname}" if pkg_parts else fname
    if imp_fqn:
        imp_c = tuple(pf_map.get(imp_fqn, ()))
        if imp_c:
            tiers.append(imp_c)
    same_c = tuple(pf_map.get(same_fqn, ())) if same_fqn != imp_fqn else ()
    if same_c:
        tiers.append(same_c)
    star_c = []
    for spkg in sorted(star_imports or ()):
        sfqn = f"{spkg}.{fname}"
        if sfqn != imp_fqn and sfqn != same_fqn:
            star_c.extend(pf_map.get(sfqn, ()))
    if star_c:
        tiers.append(tuple(star_c))
    if call_spec is not None:
        for tier in tiers:
            if any(_matches_sig(call_spec, s, compat_fn=cf, match_kw=mk) for s in tier):
                return tier
    out = []
    for tier in tiers:
        out.extend(tier)
    return tuple(out)


def _sig_identity(sig):
    return sig.get("_src_sig_id") or id(sig)


def _extend_unique_sigs(dest, extra):
    seen = {_sig_identity(s) for s in dest}
    for s in extra:
        sid = _sig_identity(s)
        if sid not in seen:
            seen.add(sid)
            dest.append(s)


def _declared_ancestor_distances(start_canon, type_supers):
    """返回继承图从 start_canon 到各可达祖先的层级深度（子先于父，同层并列）。"""
    if not start_canon:
        return {}
    ts_map = type_supers or {}
    reach, _ = _reach_declared_supers(start_canon, (), type_supers=ts_map)
    nodes = list(reach.keys())
    dists = {start_canon: 0}
    max_d = max(1, len(nodes))
    for _ in range(len(nodes)):
        changed = False
        for cur_c in nodes:
            if cur_c not in dists:
                continue
            nd = dists[cur_c] + 1
            if nd > max_d:
                continue
            for sup_k in ts_map.get(cur_c, ()):
                if sup_k[0] == "declared":
                    sup_c, _ = _declared_split(sup_k[1])
                    if sup_c and sup_c in reach and nd > dists.get(sup_c, -1):
                        dists[sup_c] = nd
                        changed = True
        if not changed:
            break
    return dists


def _filter_ext_override_winners(hits, source_pkg, all_types_set, type_supers, type_param_names, require_operator=False):
    """在同层扩展候选池中按重写分组键消解父子覆盖，保留最小声明类、operator 资格与默认参数合并结果。"""
    if len(hits) <= 1:
        out_single = []
        _extend_unique_sigs(out_single, (s for _, s in hits if (not require_operator) or s.get("_is_operator")))
        return out_single
    groups = {}
    for decl_c, sig in hits:
        qual_s = _qualify_sig(sig, source_pkg, all_types_set) if source_pkg else sig
        groups.setdefault((sig.get("_fun_name"), _sig_override_group_key(qual_s)), []).append((decl_c, sig))
    winners = []
    for _gk, grp in groups.items():
        group_has_op = any(s.get("_is_operator") for _, s in grp)
        if require_operator and not group_has_op:
            continue
        if len(grp) == 1:
            s0 = grp[0][1]
            _extend_unique_sigs(winners, (s0,))
            continue
        c_names = {c for c, _ in grp if c}
        if len(c_names) <= 1:
            chosen = [s for _, s in grp]
        else:
            min_c = _minimal_declaring_classes(c_names, type_supers=type_supers, type_param_names=type_param_names)
            chosen = _merge_override_defaults([s for c, s in grp if (not c) or (c in min_c)], grp)
        if group_has_op:
            chosen = [
                s if s.get("_is_operator") else dict(s, _is_operator=True, _src_sig_id=_sig_identity(s))
                for s in chosen
            ]
        _extend_unique_sigs(winners, chosen)
    return winners


def _is_interface_canon(canon, pkg, type_kinds_map):
    if not canon or not type_kinds_map:
        return False
    if type_kinds_map.get(canon) == "interface":
        return True
    if pkg and not canon.startswith(f"{pkg}."):
        return type_kinds_map.get(f"{pkg}.{canon}") == "interface"
    return False


def _collect_companion_super_ext_hits(
    comp_canon, host_in_braces, t_key, qual_t_key, compat_fn,
    decls, by_name, all_braces, local_fqn_canons, project_types, pkg,
    m_supers, m_pnames, fn_name=None, operator_only=False, mark_ext_invoke=False,
    ext_tier=None, local_ext_invoke_by_owner=None,
):
    """沿伴生对象自身继承链收集父类/父接口声明的适用扩展（排除自身直属体）。"""
    if not comp_canon:
        return []
    comp_dr, _ = _reach_declared_supers(comp_canon, (), type_supers=m_supers, type_param_names=m_pnames)
    hits = []
    all_decl_proj = project_types.get("all_declared", ()) if project_types else ()
    for ca_anc in sorted(comp_dr):
        if ca_anc == comp_canon:
            continue
        ia_set = comp_dr.get(ca_anc)
        b_ca = by_name.get(ca_anc)
        if b_ca is not None:
            in_b_ca = b_ca in all_braces
            if fn_name is None:
                items = (local_ext_invoke_by_owner or {}).get(b_ca, ())
            else:
                items = (
                    (bool(es.get("_is_private")), bool(es.get("_is_protected")), es)
                    for es in decls.ext_fun_specs.get(b_ca, {}).get(fn_name, ())
                )
            for is_priv, is_prot, esig in items:
                if is_priv and not in_b_ca:
                    continue
                if is_prot and not host_in_braces and not in_b_ca:
                    continue
                if operator_only and not (esig.get("_is_operator") or esig.get("_is_override")):
                    continue
                tmp = []
                _match_append_ext_sig(
                    esig, tmp, t_key, compat_fn, canon_key=ca_anc, ia_set=ia_set,
                    type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                    mark_ext_invoke=(True if fn_name is None else mark_ext_invoke), ext_tier=ext_tier,
                )
                for hs in tmp:
                    hits.append((ca_anc, hs))
        elif project_types:
            fq_ca = ca_anc if (not pkg or ca_anc in all_decl_proj) else f"{pkg}.{ca_anc}"
            if fq_ca in local_fqn_canons:
                continue
            if fn_name is None:
                proj_items = project_types.get("member_ext_invoke_sigs", ()).get(fq_ca, ())
            else:
                proj_items = project_types.get("member_ext_fun_sigs", {}).get(fq_ca, {}).get(fn_name, ())
            for is_prot, esig in proj_items:
                if is_prot and not host_in_braces:
                    continue
                if operator_only and not (esig.get("_is_operator") or esig.get("_is_override")):
                    continue
                tmp = []
                _match_append_ext_sig(
                    esig, tmp, qual_t_key, compat_fn, canon_key=ca_anc, ia_set=ia_set,
                    type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                    mark_ext_invoke=(True if fn_name is None else mark_ext_invoke), ext_tier=ext_tier,
                )
                for hs in tmp:
                    hits.append((ca_anc, hs))
    return hits


def _match_append_ext_sig(
    esig, out_dest, match_k, compat_fn, canon_key=None, ia_set=None, type_param_names_map=None,
    type_supers=None, project_types=None, extra_pkg_flag=None, mark_ext_invoke=False, ext_tier=None,
):
    """按接收者兼容性、泛化接收者与类型形参代换将扩展签名加入候选池，并保留唯一标识。"""
    c_pnames = (type_param_names_map or {}).get(canon_key, ()) if canon_key else ()
    ia_list = sorted(ia_set, key=repr) if (ia_set and c_pnames) else ((),)
    for ia in ia_list:
        subst_map = {tp: ak for tp, ak in zip(c_pnames, ia) if tp} if (c_pnames and ia) else None
        sub_es = _subst_sig_with_map(esig, subst_map) if subst_map else esig
        if sub_es is None:
            continue
        rec_t = sub_es.get("receiver_type")
        if rec_t is None or not compat_fn(match_k, rec_t):
            continue
        e_tps = sub_es.get("_tp_names", ())
        if e_tps:
            e_inf = {}
            _extract_mvar_bindings(
                rec_t, match_k, {t for t in e_tps if t}, e_inf,
                type_supers=type_supers, type_param_names=type_param_names_map, project_types=project_types,
            )
            rmap = {k_t: ks[0] for k_t, ks in e_inf.items() if len(ks) == 1}
            if rmap:
                ss = dict(sub_es)
                ss["_src_sig_id"] = _sig_identity(sub_es)
                if "param_types" in ss:
                    ss["param_types"] = tuple(_subst_mvar_map(pt, rmap) for pt in ss["param_types"])
                if "return_type" in ss:
                    ss["return_type"] = _subst_mvar_map(ss["return_type"], rmap)
                sub_es = ss
        base_s = sub_es.get("without_receiver_sig") or sub_es
        marked_s = dict(base_s, _src_sig_id=_sig_identity(base_s))
        if mark_ext_invoke:
            marked_s["_is_ext_invoke"] = True
        if extra_pkg_flag is not None:
            marked_s["_from_pkg_ext"] = extra_pkg_flag
        if ext_tier is not None:
            marked_s["_ext_tier"] = ext_tier
        _extend_unique_sigs(out_dest, (marked_s,))


def _collect_top_ext_import_tiers(
    t_key, qual_t_key, fn_name, decls, source_pkg, star_imports, imported_aliases,
    project_types, compat_fn, type_param_names_map=None, type_supers=None,
    operator_only=False, mark_ext_invoke=False, include_local_vals=(),
):
    """按 显式单符号导入 -> 本文件/同包 -> 星号导入 分层收集顶层扩展候选。"""
    inv_pkgs = getattr(decls, "imported_invoke_pkgs", ()) or ()
    imp_tier = []
    pkg_tier = []
    star_tier = []
    pt_ext_funs = project_types.get("ext_fun_sigs", {}) if project_types else {}

    def _ok_op(es):
        return (not operator_only) or bool(es.get("_is_operator"))

    if pt_ext_funs:
        imp_specs = []
        if fn_name in (imported_aliases or {}) and len(imported_aliases[fn_name]) >= 2:
            imp_parts = imported_aliases[fn_name]
            imp_specs.append((".".join(imp_parts[:-1]), imp_parts[-1]))
        if fn_name == "invoke":
            for ipkg in sorted(inv_pkgs):
                if (ipkg, "invoke") not in imp_specs:
                    imp_specs.append((ipkg, "invoke"))
        for e_pkg, e_name in imp_specs:
            for esig in pt_ext_funs.get(e_pkg, {}).get(e_name, ()):
                if _ok_op(esig):
                    _match_append_ext_sig(
                        esig, imp_tier, qual_t_key, compat_fn,
                        type_param_names_map=type_param_names_map, type_supers=type_supers,
                        project_types=project_types, extra_pkg_flag="explicit", mark_ext_invoke=mark_ext_invoke,
                        ext_tier=(1_000_000 if mark_ext_invoke else None),
                    )
    local_pkg_flag = "explicit" if (fn_name == "invoke" and source_pkg in inv_pkgs) else True
    local_tier_rank = 1_000_000 if local_pkg_flag == "explicit" else 2_000_000
    for esig in decls.ext_fun_specs.get(-1, {}).get(fn_name, ()):
        if _ok_op(esig):
            _match_append_ext_sig(
                esig, pkg_tier, t_key, compat_fn,
                type_param_names_map=type_param_names_map, type_supers=type_supers,
                project_types=project_types, extra_pkg_flag=local_pkg_flag, mark_ext_invoke=mark_ext_invoke,
                ext_tier=(local_tier_rank if mark_ext_invoke else None),
            )
    for ws in include_local_vals:
        ws_item = dict(ws, _ext_tier=2_000_000, _src_sig_id=_sig_identity(ws)) if mark_ext_invoke else ws
        _extend_unique_sigs(pkg_tier, (ws_item,))
    if pt_ext_funs and source_pkg:
        for esig in pt_ext_funs.get(source_pkg, {}).get(fn_name, ()):
            if _ok_op(esig):
                _match_append_ext_sig(
                    esig, pkg_tier, qual_t_key, compat_fn,
                    type_param_names_map=type_param_names_map, type_supers=type_supers,
                    project_types=project_types, extra_pkg_flag=True, mark_ext_invoke=mark_ext_invoke,
                    ext_tier=(2_000_000 if mark_ext_invoke else None),
                )
    if pt_ext_funs:
        for spkg in sorted(star_imports or ()):
            if spkg == source_pkg:
                continue
            for esig in pt_ext_funs.get(spkg, {}).get(fn_name, ()):
                if _ok_op(esig):
                    _match_append_ext_sig(
                        esig, star_tier, qual_t_key, compat_fn,
                        type_param_names_map=type_param_names_map, type_supers=type_supers,
                        project_types=project_types, extra_pkg_flag=True, mark_ext_invoke=mark_ext_invoke,
                        ext_tier=(3_000_000 if mark_ext_invoke else None),
                    )
    return [tier for tier in (imp_tier, pkg_tier, star_tier) if tier]


def _dotted_pkg_top_fun_cands(tokens, bl, c_idx, fname, pkg_parts, top_fun_sigs, project_types):
    lhs_sl = tokens[bl:c_idx - 1]
    if not (lhs_sl and len(lhs_sl) % 2 == 1 and all(
        (tk[0] == "." if k % 2 else (is_identifier(tk[0]) and tk[0] not in KOTLIN_HARD_KEYWORDS))
        for k, tk in enumerate(lhs_sl)
    )):
        return ()
    lhs_p = ".".join(name(lhs_sl[k][0]) for k in range(0, len(lhs_sl), 2))
    out = list(project_types.get("prod_top_fun_sigs", {}).get(f"{lhs_p}.{fname}", ())) if project_types else []
    if pkg_parts and lhs_p == ".".join(pkg_parts):
        _extend_unique_sigs(out, top_fun_sigs.get(fname, ()))
    return tuple(out)


def _lambda_arg_to_fn_key(l_info, param_t):
    if not (isinstance(l_info, tuple) and len(l_info) == 4 and l_info[0] == "lambda_sig"):
        return None
    _, a_arity, a_pkeys, a_ret = l_info
    if a_ret is None and not a_pkeys:
        return None
    if a_arity is None and param_t is not None and param_t[0] in ("fn", "suspend_fn") and isinstance(param_t[1], tuple) and len(param_t[1]) == 2:
        exp_ps = param_t[1][0]
        return (param_t[0], (exp_ps, a_ret), False)
    fn_k = param_t[0] if (param_t is not None and param_t[0] in ("fn", "suspend_fn")) else "fn"
    return (fn_k, (a_pkeys, a_ret), False)


def _vararg_boxed_slots_for_sig(sig):
    boxed = set(sig.get("_boxed_vararg_slots", ()))
    pts = sig.get("param_types", ())
    for idx_p, (_, _, is_va) in enumerate(sig.get("params", ())):
        if is_va and idx_p < len(pts):
            orig_pt = pts[idx_p]
            if (orig_pt is None or orig_pt[0] != "ext"
                    or not orig_pt[1] or len(orig_pt[1]) != 1
                    or orig_pt[1][0] not in _PRIMITIVE_SCALAR_TYPES or orig_pt[2]):
                boxed.add(idx_p)
    return frozenset(boxed)


def _extract_from_slots(call_spec, target_sig, boxed_slots_set, target_tp_set, match_mvar=True, match_kw=None, contra_map=None):
    out_inf = {}
    mk = match_kw or {}
    pts_s = target_sig.get("param_types", ())
    paren_args = call_spec[0]
    has_lambda_val = call_spec[1]
    for arg_i, slot, _ in _call_arg_slots(call_spec, target_sig):
        if slot is None or slot >= len(pts_s) or pts_s[slot] is None:
            continue
        p_t = pts_s[slot]
        arg_k = None
        if arg_i is None:
            arg_k = _lambda_arg_to_fn_key(has_lambda_val, p_t)
        else:
            arg_name_i, is_spread, arg_shape, lit_kind = paren_args[arg_i]
            is_va_named = arg_name_i is not None and slot < len(target_sig["params"]) and target_sig["params"][slot][2]
            if is_spread or is_va_named:
                arg_k = _vararg_array_elem_key(lit_kind, p_t, boxed_elem=(slot in boxed_slots_set)) if arg_shape == "type_key" else None
            elif arg_shape == "lambda":
                arg_k = _lambda_arg_to_fn_key(lit_kind, p_t)
            else:
                arg_k = _arg_to_type_key(arg_shape, lit_kind)
        if arg_k is not None:
            _extract_generic_bindings(
                p_t, arg_k, target_tp_set, out_inf, match_mvar=match_mvar,
                type_supers=mk.get("type_supers"), type_variances=mk.get("type_variances"),
                type_param_names=mk.get("type_param_names"), project_types=mk.get("project_types"),
                contra_map=contra_map,
            )
    return out_inf


def _reduce_inferred_tp_map(inf_map, common_super_fn):
    res = {}
    for tp_k, k_list in inf_map.items():
        nn = [k for k in k_list if not (k[0] == "ext" and k[1] == ("Nothing",))]
        any_null = any(k[2] for k in k_list)
        if not nn:
            res[tp_k] = ("ext", ("Nothing",), any_null)
        elif all((k[0], k[1], False) == (nn[0][0], nn[0][1], False) for k in nn[1:]):
            res[tp_k] = (nn[0][0], nn[0][1], any_null)
        else:
            cs_tp = common_super_fn(nn, any_null)
            res[tp_k] = cs_tp if cs_tp is not None else ("ext", ("Any",), any_null)
    return res


def _solve_tp_subst_checked(sig, cov_map, contra_map, common_super_fn, compat_fn, check_decl_bounds=True, match_kw=None):
    """综合协变下界、逆变上界与声明上界求解泛型参数代换，返回 (是否联合可行, 代换映射)。"""
    cov_rmap = _reduce_inferred_tp_map(cov_map, common_super_fn) if cov_map else {}
    decl_bounds = {}
    for mv in sig.get("_tp_mvars", ()):
        if mv is not None and mv[0] == "mvar":
            tp_n, bounds_t = mv[1]
            decl_bounds[tp_n] = [bk for bk in bounds_t if bk is not None]
    if not contra_map:
        if check_decl_bounds:
            for tp, low_k in cov_rmap.items():
                for bk in decl_bounds.get(tp, ()):
                    sub_bk = _subst_mvar_map(bk, cov_rmap)
                    if sub_bk is not None and not _bounds_has_mvar_ref(sub_bk, tp) and not _key_has_type_name(sub_bk, tp):
                        if not compat_fn(low_k, sub_bk):
                            return False, {}
        return True, cov_rmap
    res = dict(cov_rmap)
    for tp in list(dict.fromkeys([*cov_rmap.keys(), *contra_map.keys()])):
        uppers = list(contra_map.get(tp, ()))
        for bk in decl_bounds.get(tp, ()):
            sub_bk = _subst_mvar_map(bk, res)
            if sub_bk is not None and not _bounds_has_mvar_ref(sub_bk, tp) and not _key_has_type_name(sub_bk, tp):
                uppers.append(sub_bk)
        if tp in res:
            low_k = res[tp]
            if not uppers or all(compat_fn(low_k, uk) for uk in uppers):
                continue
            if low_k[1] != ("Nothing",):
                return False, {}
        if not contra_map.get(tp) or not uppers:
            continue
        cands = list(uppers)
        if any(not u[2] for u in uppers):
            cands.extend((u[0], u[1], False) for u in uppers if u[2])
        feasible = []
        for c in cands:
            if c not in feasible and all(compat_fn(c, uk) for uk in uppers):
                feasible.append(c)
        if not feasible and len(uppers) > 1 and match_kw:
            w_sub = _find_common_subtype_witness(uppers, None, False, {**match_kw, "compat_fn": compat_fn})
            if w_sub is not None:
                feasible.append(w_sub)
        if feasible:
            best = feasible[0]
            for cand in feasible[1:]:
                if compat_fn(best, cand) and not compat_fn(cand, best):
                    best = cand
            res[tp] = best
        else:
            uniq_u = []
            for u in uppers:
                if u not in uniq_u:
                    uniq_u.append(u)
            minimal_u = [
                u for i, u in enumerate(uniq_u)
                if not any(i != j and compat_fn(uj, u) and not compat_fn(u, uj) for j, uj in enumerate(uniq_u))
            ]
            if len(minimal_u) == 1:
                res[tp] = minimal_u[0]
            elif minimal_u:
                if len(minimal_u) > 1 and match_kw and not _can_form_structural_intersection(
                    minimal_u, None, all(u[2] for u in minimal_u), {**match_kw, "compat_fn": compat_fn},
                ):
                    return False, {}
                res[tp] = ("intersection", tuple(minimal_u), all(u[2] for u in minimal_u))
            else:
                return False, {}
        if not all(compat_fn(res[tp], uk) for uk in uppers):
            return False, {}
        if tp in cov_rmap and not compat_fn(cov_rmap[tp], res[tp]):
            return False, {}
    return True, res


def _solve_tp_subst(sig, cov_map, contra_map, common_super_fn, compat_fn):
    """综合协变下界、逆变上界与声明上界求解泛型参数代换映射。"""
    return _solve_tp_subst_checked(sig, cov_map, contra_map, common_super_fn, compat_fn, check_decl_bounds=False)[1]


def _resolve_call_expr_ret_key(
    tokens, bl, bh, lookup_cands_fn, resolve_type_fn=None, lookup_var_type_fn=None,
    common_super_fn=None, infer_ctor_fn=None, lookup_callable_ref_fn=None,
    lookup_call_ret_fn=None, match_kw=None, active_receivers=(), skip_sig=None,
    record_sig_dep=None, lookup_invoke_sigs_fn=None,
):
    """解析表达式区间 tokens[bl:bh] 顶部调用的胜出候选并返回实例化后的 return_type。"""
    while bl < bh and tokens[bl][0] == "(" and skip_balanced(tokens, bl, "(", ")") == bh:
        bl += 1
        bh -= 1
    if bl >= bh:
        return None
    c_idx = None
    if bl + 2 < bh and tokens[bl][0] == "this" and tokens[bl + 1][0] == "." and is_identifier(tokens[bl + 2][0]):
        c_idx = bl + 2
    elif _call_site_end(tokens, bl) == bh and is_identifier(tokens[bl][0]) and tokens[bl][0] not in KOTLIN_HARD_KEYWORDS:
        c_idx = bl
    else:
        p = br = b = 0
        dot_pos = None
        for idx_d in range(bl, bh):
            tk_d = tokens[idx_d][0]
            if tk_d == "(":
                p += 1
            elif tk_d == ")" and p > 0:
                p -= 1
            elif tk_d == "[":
                br += 1
            elif tk_d == "]" and br > 0:
                br -= 1
            elif tk_d == "{":
                b += 1
            elif tk_d == "}" and b > 0:
                b -= 1
            elif tk_d == "." and p == 0 and br == 0 and b == 0 and idx_d > bl and idx_d + 1 < bh:
                dot_pos = idx_d
        if dot_pos is not None and is_identifier(tokens[dot_pos + 1][0]) and _call_site_end(tokens, dot_pos + 1) == bh:
            c_idx = dot_pos + 1
    cands = None
    cs = None
    if (c_idx is None or _call_site_end(tokens, c_idx) != bh):
        if lookup_invoke_sigs_fn is not None and tokens[bh - 1][0] == ")":
            open_p = _matching_open_paren(tokens, bl, bh)
            if open_p is not None and open_p > bl:
                inv_recv_k = infer_ctor_fn(bl, open_p) if infer_ctor_fn is not None else None
                if inv_recv_k is None and lookup_call_ret_fn is not None:
                    inv_recv_k = lookup_call_ret_fn(bl, open_p)
                if inv_recv_k is not None:
                    cands = lookup_invoke_sigs_fn(inv_recv_k)
                    if cands:
                        cs = _parse_call_site(
                            tokens, open_p - 1, allow_newline_parens=True, explicit_parens=(open_p, bh),
                            resolve_type_fn=resolve_type_fn, lookup_var_type_fn=lookup_var_type_fn,
                            common_super_fn=common_super_fn, infer_ctor_fn=infer_ctor_fn,
                            lookup_callable_ref_fn=lookup_callable_ref_fn, lookup_call_ret_fn=lookup_call_ret_fn,
                        )
        if cs is None or not cands:
            return None
    else:
        cs = _parse_call_site(
            tokens, c_idx, allow_newline_parens=True,
            resolve_type_fn=resolve_type_fn, lookup_var_type_fn=lookup_var_type_fn,
            common_super_fn=common_super_fn, infer_ctor_fn=infer_ctor_fn,
            lookup_callable_ref_fn=lookup_callable_ref_fn, lookup_call_ret_fn=lookup_call_ret_fn,
        )
        if cs is None:
            return None
        cands = lookup_cands_fn(c_idx, bl, cs)
        if not cands:
            return None
    mk = match_kw or {}
    cf = lambda a, r: _type_compatible(a, r, **mk)
    matched = [s for s in cands if s is not skip_sig and _matches_sig(cs, s, compat_fn=cf, match_kw=mk)]
    if any(not s.get("_is_ext_invoke") for s in matched):
        matched = [s for s in matched if not s.get("_is_ext_invoke")]
    if matched and any(s.get("_ext_tier") is not None for s in matched):
        best_tier = min(s["_ext_tier"] for s in matched if s.get("_ext_tier") is not None)
        matched = [s for s in matched if s.get("_ext_tier") is None or s.get("_ext_tier") == best_tier]
    winner = _pick_most_specific_sig(matched, cs, compat_fn=cf, match_kw=mk) if matched else None
    if winner is None or winner is skip_sig:
        return None
    if record_sig_dep is not None:
        record_sig_dep(winner)
    if winner.get("return_type") is None:
        return None
    exp_targs = cs[3]
    if exp_targs:
        ok_exp, sub_w = _bind_explicit_sig_type_args(winner, exp_targs, compat_fn=cf)
        return sub_w.get("return_type") if ok_exp else None
    w_rt = winner["return_type"]
    if winner.get("_tp_names"):
        w_tps = {t for t in winner["_tp_names"] if t}
        w_contra = {}
        w_inf = _extract_from_slots(
            cs, winner, _vararg_boxed_slots_for_sig(winner), w_tps,
            match_mvar=True, match_kw=mk, contra_map=w_contra,
        )
        if w_inf or w_contra:
            cs_fn = common_super_fn or (lambda ks, hn: _compute_common_super_key(ks, hn, **mk))
            w_rmap = _solve_tp_subst(winner, w_inf, w_contra, cs_fn, cf)
            w_rt = _subst_mvar_map(w_rt, w_rmap)
    return w_rt


def _parse_parens_call_args(tokens, start, end, resolve_type_fn=None, lookup_var_type_fn=None, common_super_fn=None, infer_ctor_fn=None, lookup_callable_ref_fn=None, lookup_call_ret_fn=None):
    """解析调用括号内 tokens[start:end] 的 (命名或 None, 是否 * 展开, 实参形态, 细类或解析键) 元组。"""
    paren = bracket = brace = 0
    args = []
    has_item = False
    item_start = None

    def _is_bound_or_qual_callable_ref(lo, hi):
        if hi - 3 < lo or tokens[hi - 3][0] != ":" or tokens[hi - 2][0] != ":" or not is_identifier(tokens[hi - 1][0]):
            return False
        pos = lo
        while pos < hi - 3:
            tk = tokens[pos][0]
            if tk == "(":
                pos = skip_balanced(tokens, pos, "(", ")")
            elif tk == "[":
                pos = skip_balanced(tokens, pos, "[", "]")
            elif tk == "{":
                pos = skip_balanced(tokens, pos, "{", "}")
            elif tk == "<":
                gt_end = find_type_args_end(tokens, pos)
                if gt_end is None:
                    return False
                pos = gt_end
            elif tk == "@":
                pos += 2 if pos + 1 < hi - 3 else 1
            elif (tk in (".", "this", "super", "?", "<literal>", "true", "false", "null")
                  or (tk and tk[0].isdigit())
                  or is_identifier(tk)):
                pos += 1
            else:
                return False
        return pos == hi - 3

    def _parse_int_val(body):
        clean = body.replace("_", "")
        if not clean:
            return None
        try:
            if clean.startswith(("0x", "0X")):
                return int(clean[2:], 16)
            if clean.startswith(("0b", "0B")):
                return int(clean[2:], 2)
            return int(clean, 10)
        except ValueError:
            return None

    def _classify_numeric_tok(tok_text, suffix_text=None):
        if suffix_text is not None:
            last = suffix_text[-1]
            kind = "Float" if last in ("f", "F") else "Double"
            return kind, None
        lower = tok_text.lower()
        is_hex_or_bin = lower.startswith("0x") or lower.startswith("0b")
        if lower.endswith("ul"):
            return "ULong", _parse_int_val(lower[:-2])
        if lower.endswith("l"):
            return "Long", _parse_int_val(lower[:-1])
        if lower.endswith("u"):
            return "UIntLiteral", _parse_int_val(lower[:-1])
        if not is_hex_or_bin:
            if _FLOAT_EXP_RE.match(lower):
                return ("Float" if lower.endswith("f") else "Double"), None
            if lower.endswith("f"):
                return "Float", None
        return "IntLiteral", _parse_int_val(lower)

    def _lookup_scalar_ident(ident):
        if lookup_var_type_fn is None:
            return None
        tk = lookup_var_type_fn(ident)
        if tk is not None and not tk[2] and tk[0] == "ext" and tk[1] and len(tk[1]) == 1 and tk[1][0] in _FIXED_SCALAR_TYPE_NAMES:
            return tk[1][0]
        return None

    def _eval_const_scalar_kind(lo, hi):
        while lo < hi and tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == hi:
            lo += 1
            hi -= 1
        if lo >= hi:
            return None
        # 纯字面量 / 已知标量变量（含符号前缀、科学计数法、前导点浮点、小数与字符串模板）
        lit_pos = lo
        sign_ops = []
        while lit_pos < hi and tokens[lit_pos][0] in ("+", "-", "!"):
            sign_ops.append(tokens[lit_pos][0])
            lit_pos += 1
        if lit_pos + 1 == hi:
            tk = tokens[lit_pos][0]
            if tk == "null" and not sign_ops:
                return ("Null", None)
            if tk in ("true", "false") and all(op == "!" for op in sign_ops):
                return ("Boolean", None)
            if tk == "<literal>" and not sign_ops:
                return ("Char", None)
            if tk and tk[0].isdigit() and all(op in ("+", "-") for op in sign_ops):
                k, val = _classify_numeric_tok(tk)
                if k is not None:
                    neg = sum(1 for op in sign_ops if op == "-") % 2 == 1
                    if neg and k in ("UIntLiteral", "ULong"):
                        return None
                    return (k, (-val if neg and val is not None else val))
            if is_identifier(tk) and tk not in KOTLIN_HARD_KEYWORDS:
                sc_ident = _lookup_scalar_ident(name(tk))
                if sc_ident is not None:
                    if not sign_ops:
                        return (sc_ident, None)
                    if all(op in ("+", "-") for op in sign_ops) and sc_ident in _NUMERIC_LITERAL_RANKS and sc_ident not in _UNSIGNED_SCALAR_KINDS:
                        return ("Int" if sc_ident in ("Byte", "Short") else sc_ident, None)
                    if all(op == "!" for op in sign_ops) and sc_ident == "Boolean":
                        return ("Boolean", None)
        if all(op in ("+", "-") for op in sign_ops):
            # 1.5 / 1.5e2 / 1e-2 / .5 / .5e-2
            if lit_pos + 3 == hi and tokens[lit_pos][0] and tokens[lit_pos][0][0].isdigit() and tokens[lit_pos + 1][0] == "." and _FLOAT_DOT_TAIL_RE.match(tokens[lit_pos + 2][0]):
                return _classify_numeric_tok(tokens[lit_pos][0], tokens[lit_pos + 2][0])
            if lit_pos + 5 == hi and tokens[lit_pos][0] and tokens[lit_pos][0][0].isdigit() and tokens[lit_pos + 1][0] == "." and _FLOAT_EXP_SIGN_HEAD_RE.match(tokens[lit_pos + 2][0]) and tokens[lit_pos + 3][0] in ("+", "-") and _FLOAT_EXP_TAIL_RE.match(tokens[lit_pos + 4][0]):
                return _classify_numeric_tok(tokens[lit_pos][0], tokens[lit_pos + 4][0])
            if lit_pos + 3 == hi and _FLOAT_EXP_SIGN_HEAD_RE.match(tokens[lit_pos][0]) and tokens[lit_pos + 1][0] in ("+", "-") and _FLOAT_EXP_TAIL_RE.match(tokens[lit_pos + 2][0]):
                return _classify_numeric_tok(tokens[lit_pos][0], tokens[lit_pos + 2][0])
            if lit_pos + 2 == hi and tokens[lit_pos][0] == "." and _FLOAT_DOT_TAIL_RE.match(tokens[lit_pos + 1][0]):
                return _classify_numeric_tok("0", tokens[lit_pos + 1][0])
            if lit_pos + 4 == hi and tokens[lit_pos][0] == "." and _FLOAT_EXP_SIGN_HEAD_RE.match(tokens[lit_pos + 1][0]) and tokens[lit_pos + 2][0] in ("+", "-") and _FLOAT_EXP_TAIL_RE.match(tokens[lit_pos + 3][0]):
                return _classify_numeric_tok("0", tokens[lit_pos + 3][0])
        if lit_pos + 1 < hi and tokens[lit_pos][0] == "<literal>" and tokens[hi - 1][0] == "<literal>" and not sign_ops:
            cur_s = lit_pos + 1
            pure_str = True
            while cur_s < hi - 1:
                if tokens[cur_s][0] == "{":
                    cur_s = skip_balanced(tokens, cur_s, "{", "}")
                else:
                    pure_str = False
                    break
            if pure_str:
                return ("String", None)
        # 纯常量二目组合（如 1 + 2、"a" + "b"、true && false）
        p = b = br = 0
        split_idx = None
        split_op = None
        for idx in range(lo, hi):
            tk = tokens[idx][0]
            if tk == "(":
                p += 1
            elif tk == ")" and p > 0:
                p -= 1
            elif tk == "[":
                b += 1
            elif tk == "]" and b > 0:
                b -= 1
            elif tk == "{":
                br += 1
            elif tk == "}" and br > 0:
                br -= 1
            elif p == 0 and b == 0 and br == 0 and idx > lo and idx + 1 < hi:
                if tk in ("&&", "||", "+", "-", "*", "/", "%", "shl", "shr", "ushr", "and", "or", "xor"):
                    if tk in ("+", "-") and (
                        tokens[idx - 1][0] in ("+", "-", "*", "/", "%", "&&", "||", "(", "shl", "shr", "ushr", "and", "or", "xor")
                        or _FLOAT_EXP_SIGN_HEAD_RE.match(tokens[idx - 1][0])
                    ):
                        continue
                    split_idx = idx
                    split_op = tk
                    if tk in ("&&", "||"):
                        break
        if split_idx is None:
            return None
        lhs = _eval_const_scalar_kind(lo, split_idx)
        rhs = _eval_const_scalar_kind(split_idx + 1, hi)
        if lhs is None or rhs is None:
            return None
        lk, lv = lhs
        rk, rv = rhs
        if split_op in ("&&", "||"):
            return ("Boolean", None) if (lk == "Boolean" and rk == "Boolean") else None
        if split_op == "+" and lk == "String":
            return ("String", None)
        if lk in _NUMERIC_LITERAL_RANKS and rk in _NUMERIC_LITERAL_RANKS:
            if split_op in ("shl", "shr", "ushr"):
                if lk in ("Float", "Double") or rk not in ("IntLiteral", "ComputedSigned", "Int"):
                    return None
                if lk == "UIntLiteral":
                    return ("ULong" if _default_scalar_type_name(lhs) == "ULong" else "ComputedUnsigned", None)
                if lk == "IntLiteral":
                    return ("Long" if _default_scalar_type_name(lhs) == "Long" else "ComputedSigned", None)
                return (lk, None)
            if split_op in ("and", "or", "xor"):
                if lk in ("Float", "Double") or rk in ("Float", "Double"):
                    return None
            if (lk in _UNSIGNED_SCALAR_KINDS) != (rk in _UNSIGNED_SCALAR_KINDS):
                return None
            if _NUMERIC_LITERAL_RANKS[lk] != _NUMERIC_LITERAL_RANKS[rk]:
                out_k = lk if _NUMERIC_LITERAL_RANKS[lk] > _NUMERIC_LITERAL_RANKS[rk] else rk
            elif "Int" in (lk, rk):
                out_k = "Int"
            elif "UInt" in (lk, rk):
                out_k = "UInt"
            elif lk in ("UIntLiteral", "ComputedUnsigned") or rk in ("UIntLiteral", "ComputedUnsigned"):
                out_k = "ComputedUnsigned"
            else:
                out_k = "ComputedSigned"
            return (out_k, None)
        return None

    def _finalize_iife_result(res_shape, res_lit):
        if res_shape == "scalar_literal" and res_lit is not None:
            def_name = _default_scalar_type_name(res_lit)
            if def_name is not None:
                return "scalar_literal", (def_name, None)
        return res_shape, res_lit

    def _shape_to_type_key(res_shape, res_lit):
        if res_shape == "type_key":
            return res_lit
        if res_shape == "scalar_literal" and res_lit is not None:
            cat, _ = res_lit
            if cat == "Null":
                return ("ext", ("Nothing",), True)
            def_name = _default_scalar_type_name(res_lit) or (cat if cat in _FIXED_SCALAR_TYPE_NAMES else None)
            if def_name is not None:
                return ("ext", (def_name,), False)
        return None

    def _lub_shapes(shape_list):
        if not shape_list:
            return "other", None
        if len(shape_list) == 1:
            return _finalize_iife_result(*shape_list[0])
        if any(sh not in ("scalar_literal", "type_key") or lk is None for sh, lk in shape_list):
            return "other", None
        # 整数未定型字面量（在 Long/ULong 范围兼容分支中向目标宽化）
        keys = [_shape_to_type_key(sh, lk) for sh, lk in shape_list]
        if any(k is None for k in keys):
            return "other", None
        non_nothing = [k for k in keys if not (k[0] == "ext" and k[1] == ("Nothing",))]
        has_null = any(k[2] for k in keys)
        if not non_nothing:
            return "type_key", ("ext", ("Nothing",), has_null)
        # 若其中既有未定型 IntLiteral（处于 Int 范围内）又有 Long，则同 1 else 2L 按 Long 推断
        if all(k[0] == "ext" and len(k[1]) == 1 and k[1][0] in ("Int", "Long") for k in non_nothing) and any(
            k[1][0] == "Long" for k in non_nothing
        ) and all(
            (sh == "scalar_literal" and lk[0] == "IntLiteral") or (k[1][0] == "Long")
            for (sh, lk), k in zip(shape_list, keys) if not (k[0] == "ext" and k[1] == ("Nothing",))
        ):
            return "type_key", ("ext", ("Long",), has_null)
        base0 = (non_nothing[0][0], non_nothing[0][1], False)
        if all((k[0], k[1], False) == base0 for k in non_nothing[1:]):
            return "type_key", (base0[0], base0[1], has_null)
        if common_super_fn is not None and len(non_nothing) > 1:
            cs_key = common_super_fn(non_nothing, has_null)
            if cs_key is not None:
                return "type_key", cs_key
        return "type_key", ("ext", ("Any",), has_null)

    def _scalar_from_type_span(ret_span):
        if ret_span is None:
            return None
        r_lo, r_hi = ret_span
        if resolve_type_fn is not None:
            t_key = resolve_type_fn(r_lo, r_hi)
            if t_key is not None:
                return "type_key", t_key
            return None
        while r_lo < r_hi and tokens[r_lo][0] == "@":
            r_lo = skip_annotation(tokens, r_lo)
        while r_lo < r_hi and tokens[r_lo][0] == "(" and skip_balanced(tokens, r_lo, "(", ")") == r_hi:
            r_lo += 1
            r_hi -= 1
        if r_lo + 2 < r_hi and tokens[r_lo][0] == "kotlin" and tokens[r_lo + 1][0] == ".":
            r_lo += 2
        if r_lo + 1 == r_hi and tokens[r_lo][0] in _FIXED_SCALAR_TYPE_NAMES:
            return "scalar_literal", (tokens[r_lo][0], None)
        return None

    def _split_if_expr(lo, hi):
        if lo + 2 >= hi or tokens[lo][0] != "if" or tokens[lo + 1][0] != "(":
            return None
        cond_end = skip_balanced(tokens, lo + 1, "(", ")")
        if cond_end >= hi:
            return None
        p = b = br = 0
        else_pos = None
        for idx in range(cond_end, hi):
            tk = tokens[idx][0]
            if tk == "(":
                p += 1
            elif tk == ")" and p > 0:
                p -= 1
            elif tk == "[":
                b += 1
            elif tk == "]" and b > 0:
                b -= 1
            elif tk == "{":
                br += 1
            elif tk == "}" and br > 0:
                br -= 1
            elif p == 0 and b == 0 and br == 0 and tk == "else" and idx > cond_end:
                else_pos = idx
                break
        if else_pos is None or else_pos + 1 >= hi:
            return cond_end, else_pos, None
        return cond_end, else_pos, (else_pos + 1, hi)

    def _classify_expr_or_block_shape(s_pos, e_pos, locals_map=None):
        while s_pos < e_pos and tokens[s_pos][0] == "(" and skip_balanced(tokens, s_pos, "(", ")") == e_pos:
            s_pos += 1
            e_pos -= 1
        if s_pos >= e_pos:
            return "other", None
        if tokens[s_pos][0] == "{" and skip_balanced(tokens, s_pos, "{", "}") == e_pos:
            return _classify_lambda_iife_body(s_pos, e_pos, outer_locals=locals_map)
        if s_pos + 1 == e_pos and is_identifier(tokens[s_pos][0]) and tokens[s_pos][0] not in KOTLIN_HARD_KEYWORDS:
            ident = name(tokens[s_pos][0])
            if locals_map is not None and ident in locals_map:
                return locals_map[ident]
            if lookup_var_type_fn is not None:
                v_tk = lookup_var_type_fn(ident)
                if v_tk is not None:
                    return "type_key", v_tk
        return _classify_arg_shape(s_pos, e_pos, outer_locals=locals_map)

    def _collect_early_returns(b_lo, b_hi, target_label, locals_map, out_returns):
        cur = b_lo
        diverged = False
        last_shape = None
        while cur < b_hi:
            while cur < b_hi and tokens[cur][0] == ";":
                cur += 1
            if cur >= b_hi:
                break
            if tokens[cur][0] in ("val", "var"):
                vp = cur + 1
                if vp < b_hi and tokens[vp][0] == "<":
                    vp = skip_balanced(tokens, vp, "<", ">")
                if vp < b_hi and is_identifier(tokens[vp][0]) and tokens[vp][0] not in KOTLIN_HARD_KEYWORDS:
                    v_name = name(tokens[vp][0])
                    p_after = vp + 1
                    v_span = None
                    if p_after < b_hi and tokens[p_after][0] == ":":
                        t_end = min(b_hi, skip_type(tokens, p_after + 1))
                        v_span = (p_after + 1, t_end)
                        p_after = t_end
                    if p_after < b_hi and tokens[p_after][0] == "=":
                        rhs_s = p_after + 1
                        rhs_e = min(b_hi, skip_delegation(tokens, rhs_s, allow_trailing_brace=True))
                        if rhs_e > rhs_s:
                            v_shape = _scalar_from_type_span(v_span) if v_span is not None else None
                            if v_shape is None and v_span is None:
                                v_shape = _finalize_iife_result(*_classify_expr_or_block_shape(rhs_s, rhs_e, locals_map))
                            locals_map[v_name] = v_shape if v_shape is not None else ("other", None)
                            last_shape = ("other", None)
                            diverged = False
                            cur = rhs_e
                            continue
                return False, None
            if tokens[cur][0] == "return":
                ret_e = min(b_hi, skip_delegation(tokens, cur, allow_trailing_brace=True))
                matches_ret = False
                expr_s = cur + 1
                if cur + 2 < ret_e and tokens[cur + 1][0] == "@" and tokens[cur + 2][0] == target_label:
                    matches_ret = True
                    expr_s = cur + 3
                elif target_label == "<fun>" and not (cur + 1 < ret_e and tokens[cur + 1][0] == "@"):
                    matches_ret = True
                if matches_ret:
                    if expr_s >= ret_e:
                        out_returns.append(("type_key", ("ext", ("Unit",), False)))
                    else:
                        out_returns.append(_classify_expr_or_block_shape(expr_s, ret_e, locals_map))
                    diverged = True
                    cur = ret_e
                    continue
            if tokens[cur][0] == "throw":
                ret_e = min(b_hi, skip_delegation(tokens, cur, allow_trailing_brace=True))
                diverged = True
                last_shape = ("type_key", ("ext", ("Nothing",), False))
                cur = ret_e
                continue
            stmt_e = min(b_hi, skip_delegation(tokens, cur, allow_trailing_brace=True))
            if stmt_e <= cur:
                return False, None
            if tokens[cur][0] == "if" and cur + 1 < stmt_e and tokens[cur + 1][0] == "(":
                if_split = _split_if_expr(cur, stmt_e)
                if if_split is not None:
                    cond_end, else_pos, else_span = if_split
                    then_s = cond_end
                    then_e = else_pos if else_pos is not None else stmt_e
                    t_sub = []
                    t_div = False
                    if then_s < then_e and tokens[then_s][0] == "{" and skip_balanced(tokens, then_s, "{", "}") == then_e:
                        t_div, t_last = _collect_early_returns(then_s + 1, then_e - 1, target_label, dict(locals_map), t_sub)
                    else:
                        t_div, t_last = _collect_early_returns(then_s, then_e, target_label, dict(locals_map), t_sub)
                    out_returns.extend(t_sub)
                    if else_span is not None:
                        e_sub = []
                        es, ee = else_span
                        if es < ee and tokens[es][0] == "{" and skip_balanced(tokens, es, "{", "}") == ee:
                            e_div, e_last = _collect_early_returns(es + 1, ee - 1, target_label, dict(locals_map), e_sub)
                        else:
                            e_div, e_last = _collect_early_returns(es, ee, target_label, dict(locals_map), e_sub)
                        out_returns.extend(e_sub)
                        if t_div and e_div:
                            diverged = True
                            cur = stmt_e
                            continue
                        last_candidates = []
                        if not t_div and t_last is not None:
                            last_candidates.append(t_last)
                        if not e_div and e_last is not None:
                            last_candidates.append(e_last)
                        last_shape = _lub_shapes(last_candidates) if last_candidates else ("other", None)
                        diverged = False
                        cur = stmt_e
                        continue
                    diverged = False
                    last_shape = ("other", None)
                    cur = stmt_e
                    continue
            last_shape = _finalize_iife_result(*_classify_expr_or_block_shape(cur, stmt_e, locals_map))
            diverged = False
            cur = stmt_e
        return diverged, last_shape

    def _classify_lambda_iife_body(brace_pos, brace_end, target_label=None, outer_locals=None):
        if brace_end - brace_pos <= 2:
            return "other", None
        locals_map = dict(outer_locals) if outer_locals else {}
        arrow = lambda_arrow_index(tokens, brace_pos)
        if arrow is not None:
            lp_s, lp_e = brace_pos + 1, arrow
            if lp_s < lp_e and tokens[lp_s][0] == "(" and skip_balanced(tokens, lp_s, "(", ")") == lp_e:
                lp_s += 1
                lp_e -= 1
            p_spans = []
            p_specs = _extract_param_specs(tokens, lp_s, lp_e, out_type_spans=p_spans)
            for (_, p_n, _, _), p_sp in zip(p_specs, p_spans):
                if p_n:
                    p_sh = _scalar_from_type_span(p_sp) if p_sp is not None else None
                    locals_map[p_n] = p_sh if p_sh is not None else ("other", None)
        body_lo = (arrow + 1) if arrow is not None else (brace_pos + 1)
        body_hi = brace_end - 1
        if body_lo >= body_hi:
            return "other", None
        early_returns = []
        diverged, last_shape = _collect_early_returns(body_lo, body_hi, target_label, locals_map, early_returns)
        if early_returns:
            all_paths = list(early_returns)
            if not diverged and last_shape is not None:
                all_paths.append(last_shape)
            return _lub_shapes(all_paths)
        return last_shape if last_shape is not None else ("other", None)

    def _lambda_arrow_info(brace_pos):
        brace_end = skip_balanced(tokens, brace_pos, "{", "}")
        arrow = lambda_arrow_index(tokens, brace_pos)
        ret_shape, ret_lit = _classify_lambda_iife_body(brace_pos, brace_end, outer_locals=None)
        ret_k = _shape_to_type_key(ret_shape, ret_lit)
        if arrow is None:
            return ("lambda_sig", None, (), ret_k)
        lp_s, lp_e = brace_pos + 1, arrow
        if lp_s < lp_e and tokens[lp_s][0] == "(" and skip_balanced(tokens, lp_s, "(", ")") == lp_e:
            lp_s += 1
            lp_e -= 1
        p_spans = []
        p_specs = _extract_param_specs(tokens, lp_s, lp_e, out_type_spans=p_spans)
        p_keys = tuple(
            resolve_type_fn(sp[0], sp[1]) if (sp is not None and resolve_type_fn is not None) else None
            for sp in p_spans
        )
        return ("lambda_sig", len(p_specs), p_keys, ret_k)

    def _classify_arg_shape(val_start, seg_end, outer_locals=None):
        lo, hi = val_start, seg_end
        while lo < hi and tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == hi:
            lo += 1
            hi -= 1
        if lo >= hi:
            return "other", None
        first = tokens[lo][0]
        if (lo + 1 < hi and first == ":" and tokens[lo + 1][0] == ":") or _is_bound_or_qual_callable_ref(lo, hi):
            if lookup_callable_ref_fn is not None:
                return "callable_ref", lookup_callable_ref_fn(lo, hi)
            return "callable_ref", None
        if first == "{" or (lo + 2 < hi and is_identifier(first) and tokens[lo + 1][0] == "@" and tokens[lo + 2][0] == "{"):
            lbl_n = name(first) if first != "{" else None
            brace_pos = lo if first == "{" else lo + 2
            brace_end = skip_balanced(tokens, brace_pos, "{", "}")
            if brace_end == hi:
                return "lambda", _lambda_arrow_info(brace_pos)
            if brace_end < hi and tokens[brace_end][0] == "(" and skip_balanced(tokens, brace_end, "(", ")") == hi:
                return _classify_lambda_iife_body(brace_pos, brace_end, target_label=lbl_n, outer_locals=outer_locals)
            if brace_end + 2 < hi and tokens[brace_end][0] == "." and name(tokens[brace_end + 1][0]) == "invoke" and tokens[brace_end + 2][0] == "(" and skip_balanced(tokens, brace_end + 2, "(", ")") == hi:
                return _classify_lambda_iife_body(brace_pos, brace_end, target_label=lbl_n, outer_locals=outer_locals)
            return "other", None
        if first == "if":
            if_split = _split_if_expr(lo, hi)
            if if_split is not None and if_split[2] is not None:
                cond_end, else_pos, (es, ee) = if_split
                ts, te = cond_end, else_pos
                return _lub_shapes([
                    _classify_expr_or_block_shape(ts, te, outer_locals),
                    _classify_expr_or_block_shape(es, ee, outer_locals),
                ])
        if first == "fun":
            fn_p = lo + 1
            while fn_p < hi and tokens[fn_p][0] != "{":
                if tokens[fn_p][0] == "=":
                    return "lambda", None
                fn_p += 1
            if fn_p < hi and tokens[fn_p][0] == "{" and skip_balanced(tokens, fn_p, "{", "}") == hi:
                return "lambda", None
            if hi <= lo or tokens[hi - 1][0] != ")":
                return "other", None
        if hi >= lo + 2 and tokens[hi - 1][0] == ")":
            call_open = _matching_open_paren(tokens, lo, hi)
            if call_open is not None and call_open > lo:
                c_lo, c_hi = lo, call_open
                if c_hi - 2 >= c_lo and tokens[c_hi - 2][0] == "." and name(tokens[c_hi - 1][0]) == "invoke":
                    c_hi -= 2
                while c_lo < c_hi and tokens[c_lo][0] == "(" and skip_balanced(tokens, c_lo, "(", ")") == c_hi:
                    c_lo += 1
                    c_hi -= 1
                if c_lo < c_hi:
                    c_first = tokens[c_lo][0]
                    if c_first == "{" or (c_lo + 2 < c_hi and is_identifier(c_first) and tokens[c_lo + 1][0] == "@" and tokens[c_lo + 2][0] == "{"):
                        lbl_n = name(c_first) if c_first != "{" else None
                        brace_pos = c_lo if c_first == "{" else c_lo + 2
                        if skip_balanced(tokens, brace_pos, "{", "}") == c_hi:
                            return _classify_lambda_iife_body(brace_pos, c_hi, target_label=lbl_n, outer_locals=outer_locals)
                    elif c_first == "fun":
                        fn_p = c_lo + 1
                        while fn_p < c_hi and tokens[fn_p][0] == "@":
                            fn_p = skip_annotation(tokens, fn_p)
                        if fn_p < c_hi and tokens[fn_p][0] == "(":
                            end_rp = skip_balanced(tokens, fn_p, "(", ")")
                            probe = end_rp
                            while probe < c_hi and tokens[probe][0] == "?":
                                probe += 1
                            if probe + 1 < c_hi and tokens[probe][0] == "." and tokens[probe + 1][0] == "(":
                                fn_p = skip_balanced(tokens, probe + 1, "(", ")")
                            else:
                                fn_p = end_rp
                        elif fn_p < c_hi and is_type_name(tokens[fn_p][0]):
                            probe = _skip_dotted_type_name(tokens, fn_p)
                            while probe < c_hi and tokens[probe][0] == "?":
                                probe += 1
                            if probe + 1 < c_hi and tokens[probe][0] == "." and tokens[probe + 1][0] == "(":
                                fn_p = skip_balanced(tokens, probe + 1, "(", ")")
                        ret_span = None
                        if fn_p < c_hi and tokens[fn_p][0] == ":":
                            ret_end = skip_type(tokens, fn_p + 1)
                            ret_span = (fn_p + 1, ret_end)
                            fn_p = ret_end
                        if fn_p + 1 < c_hi and tokens[fn_p][0] == "=":
                            if ret_span is None:
                                return _finalize_iife_result(*_classify_arg_shape(fn_p + 1, c_hi, outer_locals=outer_locals))
                            sc = _scalar_from_type_span(ret_span)
                            return sc if sc is not None else ("other", None)
                        if fn_p < c_hi and tokens[fn_p][0] == "{":
                            if ret_span is not None:
                                sc = _scalar_from_type_span(ret_span)
                                return sc if sc is not None else ("other", None)
                            if skip_balanced(tokens, fn_p, "{", "}") == c_hi:
                                return _classify_lambda_iife_body(fn_p, c_hi, target_label="<fun>", outer_locals=outer_locals)
        lit_info = _eval_const_scalar_kind(lo, hi)
        if lit_info is not None:
            return "scalar_literal", lit_info
        if lo + 1 == hi and is_identifier(first) and first not in KOTLIN_HARD_KEYWORDS:
            ident = name(first)
            if outer_locals is not None and ident in outer_locals:
                return outer_locals[ident]
            if lookup_var_type_fn is not None:
                v_tk = lookup_var_type_fn(ident)
                if v_tk is not None:
                    return "type_key", v_tk
            if first == "Unit":
                return "type_key", ("ext", ("Unit",), False)
        if lo + 3 == hi and tokens[lo][0] == "kotlin" and tokens[lo + 1][0] == "." and tokens[lo + 2][0] == "Unit":
            return "type_key", ("ext", ("Unit",), False)
        if infer_ctor_fn is not None and is_type_name(first):
            c_k = infer_ctor_fn(lo, hi)
            if c_k is not None:
                return "type_key", c_k
        if lookup_call_ret_fn is not None:
            ret_c = lookup_call_ret_fn(lo, hi)
            if ret_c is not None:
                return "type_key", ret_c
        return "other", None

    def _arg_spec(seg_end):
        if item_start is not None and item_start < seg_end:
            val_start = item_start
            arg_name = None
            if (item_start + 1 < seg_end
                    and is_identifier(tokens[item_start][0])
                    and tokens[item_start][0] not in KOTLIN_HARD_KEYWORDS
                    and tokens[item_start + 1][0] == "="
                    and (item_start + 2 >= seg_end or tokens[item_start + 2][0] != "=")):
                arg_name = name(tokens[item_start][0])
                val_start = item_start + 2
            is_spread = val_start < seg_end and tokens[val_start][0] == "*"
            val_pos = val_start + 1 if is_spread else val_start
            arg_shape, lit_kind = _classify_arg_shape(val_pos, seg_end)
            return (arg_name, is_spread, arg_shape, lit_kind)
        return (None, False, "other", None)

    index = start
    while index < end:
        tok = tokens[index][0]
        depth_zero = paren == 0 and bracket == 0 and brace == 0
        if tok == "(":
            if depth_zero and not has_item:
                item_start = index
            paren += 1
            has_item = True
        elif tok == ")" and paren > 0:
            paren -= 1
        elif tok == "[":
            if depth_zero and not has_item:
                item_start = index
            bracket += 1
            has_item = True
        elif tok == "]" and bracket > 0:
            bracket -= 1
        elif tok == "{":
            if depth_zero and not has_item:
                item_start = index
            brace += 1
            has_item = True
        elif tok == "}" and brace > 0:
            brace -= 1
        elif depth_zero:
            if tok == "<":
                end_gt = find_type_args_end(tokens, index)
                if end_gt is not None:
                    if not has_item:
                        item_start = index
                    has_item = True
                    index = end_gt
                    continue
            if tok == ",":
                if has_item:
                    args.append(_arg_spec(index))
                    has_item = False
                    item_start = None
            else:
                if not has_item:
                    item_start = index
                has_item = True
        index += 1
    if has_item:
        args.append(_arg_spec(end))
    return tuple(args)


def _parse_call_site(tokens, name_idx, allow_newline_parens=True, explicit_parens=None, explicit_brace=None, resolve_type_fn=None, lookup_var_type_fn=None, common_super_fn=None, infer_ctor_fn=None, lookup_callable_ref_fn=None, lookup_call_ret_fn=None):
    """若 tokens[name_idx] 后跟调用实参（(...) 与/或尾随 lambda），返回调用特征元组；否则返回 None。"""
    total = len(tokens)
    type_arg_count = 0
    exp_targs = ()
    paren_args = ()
    has_parens = False

    def _trailing_lambda_info(b_idx):
        b_end = skip_balanced(tokens, b_idx, "{", "}")
        parsed_b = _parse_parens_call_args(
            tokens, b_idx, b_end,
            resolve_type_fn=resolve_type_fn, lookup_var_type_fn=lookup_var_type_fn,
            common_super_fn=common_super_fn, infer_ctor_fn=infer_ctor_fn,
            lookup_callable_ref_fn=lookup_callable_ref_fn, lookup_call_ret_fn=lookup_call_ret_fn,
        )
        if len(parsed_b) == 1 and parsed_b[0][2] == "lambda" and parsed_b[0][3] is not None:
            return parsed_b[0][3]
        return True

    if explicit_parens is not None or explicit_brace is not None:
        if explicit_parens is not None:
            has_parens = True
            paren_open, paren_close = explicit_parens
            paren_args = _parse_parens_call_args(tokens, paren_open + 1, paren_close - 1, resolve_type_fn=resolve_type_fn, lookup_var_type_fn=lookup_var_type_fn, common_super_fn=common_super_fn, infer_ctor_fn=infer_ctor_fn, lookup_callable_ref_fn=lookup_callable_ref_fn, lookup_call_ret_fn=lookup_call_ret_fn)
        has_lambda = _trailing_lambda_info(explicit_brace) if explicit_brace is not None else False
        if not has_parens and not has_lambda:
            return None
        return paren_args, has_lambda, type_arg_count, exp_targs
    cur = name_idx + 1
    if cur < total and tokens[cur][0] == "<":
        gt_end = find_type_args_end(tokens, cur)
        if gt_end is None:
            return None
        type_arg_count = _count_comma_items(tokens, cur + 1, gt_end - 1)
        if resolve_type_fn is not None:
            exp_targs = tuple(
                resolve_type_fn(s_i, e_i)
                for s_i, e_i in _split_comma_slices(tokens, cur + 1, gt_end - 1, in_type=True)
            )
        cur = gt_end
    if cur < total and tokens[cur][0] == "(" and (allow_newline_parens or tokens[cur][2] == tokens[cur - 1][2]):
        has_parens = True
        close_p = skip_balanced(tokens, cur, "(", ")")
        paren_args = _parse_parens_call_args(tokens, cur + 1, close_p - 1, resolve_type_fn=resolve_type_fn, lookup_var_type_fn=lookup_var_type_fn, common_super_fn=common_super_fn, infer_ctor_fn=infer_ctor_fn, lookup_callable_ref_fn=lookup_callable_ref_fn, lookup_call_ret_fn=lookup_call_ret_fn)
        cur = close_p
    probe = _skip_trailing_lambda_prefix(tokens, cur)
    has_lambda = _trailing_lambda_info(probe) if (probe < total and tokens[probe][0] == "{") else False
    if not has_parens and not has_lambda:
        return None
    return paren_args, has_lambda, type_arg_count, exp_targs


_NON_FUNCTION_BUILTIN_TYPES = frozenset({
    "Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char", "String",
    "Unit", "Nothing", "UInt", "ULong", "UShort", "UByte", "IntArray", "LongArray",
    "ShortArray", "ByteArray", "FloatArray", "DoubleArray", "BooleanArray", "CharArray",
    "UIntArray", "ULongArray", "UShortArray", "UByteArray", "Number", "Pair", "Triple",
    "Throwable", "Array", "List", "MutableList", "Set", "MutableSet", "Map", "MutableMap",
    "Map.Entry", "MutableMap.MutableEntry", "Collection", "MutableCollection",
    "Iterable", "MutableIterable", "Sequence", "Iterator", "ListIterator",
    "MutableIterator", "MutableListIterator",
    "Lazy", "Result", "CharSequence", "Comparable",
    "ArrayList", "LinkedList", "ArrayDeque", "HashSet", "LinkedHashSet", "HashMap", "LinkedHashMap",
    "java.util.ArrayList", "java.util.LinkedList", "java.util.ArrayDeque", "java.util.HashSet", "java.util.LinkedHashSet",
    "java.util.TreeSet", "java.util.HashMap", "java.util.LinkedHashMap", "java.util.TreeMap",
    "java.util.Queue", "java.util.Deque", "Queue", "Deque",
})
_FINAL_BUILTIN_CLASS_TYPES = frozenset({
    "Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char", "String",
    "Nothing", "UInt", "ULong", "UShort", "UByte", "IntArray", "LongArray", "ShortArray",
    "ByteArray", "FloatArray", "DoubleArray", "BooleanArray", "CharArray", "UIntArray",
    "ULongArray", "UShortArray", "UByteArray", "Array", "Pair", "Triple", "List",
    "MutableList", "Set", "MutableSet", "Map", "MutableMap",
})
_BUILTIN_SUPERTYPES = {
    "Int": frozenset({"Number", "Comparable", "java.io.Serializable", "Any"}),
    "Long": frozenset({"Number", "Comparable", "java.io.Serializable", "Any"}),
    "Short": frozenset({"Number", "Comparable", "java.io.Serializable", "Any"}),
    "Byte": frozenset({"Number", "Comparable", "java.io.Serializable", "Any"}),
    "Float": frozenset({"Number", "Comparable", "java.io.Serializable", "Any"}),
    "Double": frozenset({"Number", "Comparable", "java.io.Serializable", "Any"}),
    "String": frozenset({"CharSequence", "Comparable", "java.io.Serializable", "Any"}),
    "Boolean": frozenset({"Comparable", "java.io.Serializable", "Any"}),
    "Char": frozenset({"Comparable", "java.io.Serializable", "Any"}),
    "UInt": frozenset({"Comparable", "Any"}),
    "ULong": frozenset({"Comparable", "Any"}),
    "UShort": frozenset({"Comparable", "Any"}),
    "UByte": frozenset({"Comparable", "Any"}),
    "MutableList": frozenset({"List", "MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "List": frozenset({"Collection", "Iterable", "Any"}),
    "MutableSet": frozenset({"Set", "MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "Set": frozenset({"Collection", "Iterable", "Any"}),
    "MutableMap": frozenset({"Map", "Any"}),
    "MutableMap.MutableEntry": frozenset({"Map.Entry", "Any"}),
    "Map.Entry": frozenset({"Any"}),
    "MutableCollection": frozenset({"Collection", "MutableIterable", "Iterable", "Any"}),
    "Collection": frozenset({"Iterable", "Any"}),
    "MutableIterable": frozenset({"Iterable", "Any"}),
    "ArrayList": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "LinkedList": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "ArrayDeque": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "HashSet": frozenset({"MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "LinkedHashSet": frozenset({"HashSet", "MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "HashMap": frozenset({"MutableMap", "Map", "java.io.Serializable", "Any"}),
    "LinkedHashMap": frozenset({"HashMap", "MutableMap", "Map", "java.io.Serializable", "Any"}),
    "java.util.ArrayList": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "java.util.LinkedList": frozenset({"MutableList", "List", "java.util.Deque", "java.util.Queue", "Deque", "Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "java.util.ArrayDeque": frozenset({"java.util.AbstractCollection", "java.util.Deque", "java.util.Queue", "Deque", "Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "java.util.Deque": frozenset({"java.util.Queue", "Deque", "Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "java.util.Queue": frozenset({"Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "Deque": frozenset({"Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "Queue": frozenset({"MutableCollection", "Collection", "MutableIterable", "Iterable", "Any"}),
    "java.util.HashSet": frozenset({"MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "java.util.LinkedHashSet": frozenset({"HashSet", "MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "java.util.TreeSet": frozenset({"MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable", "java.io.Serializable", "Any"}),
    "java.util.HashMap": frozenset({"MutableMap", "Map", "java.io.Serializable", "Any"}),
    "java.util.LinkedHashMap": frozenset({"HashMap", "MutableMap", "Map", "java.io.Serializable", "Any"}),
    "java.util.TreeMap": frozenset({"MutableMap", "Map", "java.io.Serializable", "Any"}),
    "Sequence": frozenset({"Any"}),
    "Iterator": frozenset({"Any"}),
    "MutableIterator": frozenset({"Iterator", "Any"}),
    "ListIterator": frozenset({"Iterator", "Any"}),
    "MutableListIterator": frozenset({"ListIterator", "MutableIterator", "Iterator", "Any"}),
    "Number": frozenset({"java.io.Serializable", "Any"}),
    "Pair": frozenset({"java.io.Serializable", "Any"}),
    "Triple": frozenset({"java.io.Serializable", "Any"}),
    "Unit": frozenset({"Any"}),
}
_STDLIB_PREFIXES = (
    ("kotlin", "collections"), ("kotlin", "ranges"), ("kotlin", "text"),
    ("kotlin", "sequences"), ("kotlin", "reflect"), ("kotlin", "annotation"), ("kotlin",),
)
_KOTLIN_BUILTIN_SHORT_NAMES = frozenset({
    "Any", "Unit", "Nothing", "Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char",
    "String", "CharSequence", "Number", "Comparable", "Throwable", "Enum", "Annotation",
    "Array", "BooleanArray", "ByteArray", "ShortArray", "IntArray", "LongArray",
    "FloatArray", "DoubleArray", "CharArray", "UInt", "ULong", "UShort", "UByte",
    "UIntArray", "ULongArray", "UShortArray", "UByteArray",
    "List", "MutableList", "Set", "MutableSet", "Map", "MutableMap",
    "Collection", "MutableCollection", "Iterable", "MutableIterable",
    "Iterator", "MutableIterator", "ListIterator", "MutableListIterator", "Sequence",
    "Target", "AnnotationTarget", "Retention", "AnnotationRetention",
    "Repeatable", "MustBeDocumented", "Deprecated", "DeprecationLevel", "ReplaceWith", "Suppress",
})
_STDLIB_NESTED_TYPE_MAP = {
    ("Map", "Entry"): "Map.Entry",
    ("MutableMap", "MutableEntry"): "MutableMap.MutableEntry",
    ("kotlin", "collections", "Map", "Entry"): "Map.Entry",
    ("kotlin", "collections", "MutableMap", "MutableEntry"): "MutableMap.MutableEntry",
}
_EXTERNAL_SUPERTYPES = {
    "java.io.FileInputStream": ("java.io.InputStream",),
    "java.io.ByteArrayInputStream": ("java.io.InputStream",),
    "java.io.FilterInputStream": ("java.io.InputStream",),
    "java.io.BufferedInputStream": ("java.io.FilterInputStream", "java.io.InputStream"),
    "java.io.DataInputStream": ("java.io.FilterInputStream", "java.io.InputStream", "java.io.DataInput"),
    "java.io.InputStream": ("java.io.Closeable", "java.lang.AutoCloseable", "Any"),
    "java.io.FileOutputStream": ("java.io.OutputStream",),
    "java.io.ByteArrayOutputStream": ("java.io.OutputStream",),
    "java.io.FilterOutputStream": ("java.io.OutputStream",),
    "java.io.BufferedOutputStream": ("java.io.FilterOutputStream", "java.io.OutputStream"),
    "java.io.DataOutputStream": ("java.io.FilterOutputStream", "java.io.OutputStream", "java.io.DataOutput"),
    "java.io.PrintStream": ("java.io.FilterOutputStream", "java.io.OutputStream", "java.lang.Appendable"),
    "java.io.OutputStream": ("java.io.Closeable", "java.lang.AutoCloseable", "java.io.Flushable", "Any"),
    "java.io.FileReader": ("java.io.InputStreamReader", "java.io.Reader"),
    "java.io.InputStreamReader": ("java.io.Reader",),
    "java.io.BufferedReader": ("java.io.Reader",),
    "java.io.StringReader": ("java.io.Reader",),
    "java.io.Reader": ("java.io.Closeable", "java.lang.AutoCloseable", "java.lang.Readable", "Any"),
    "java.io.FileWriter": ("java.io.OutputStreamWriter", "java.io.Writer"),
    "java.io.OutputStreamWriter": ("java.io.Writer",),
    "java.io.BufferedWriter": ("java.io.Writer",),
    "java.io.StringWriter": ("java.io.Writer",),
    "java.io.PrintWriter": ("java.io.Writer",),
    "java.io.Writer": ("java.io.Closeable", "java.lang.AutoCloseable", "java.lang.Appendable", "java.io.Flushable", "Any"),
    "java.io.Closeable": ("java.lang.AutoCloseable", "Any"),
    "java.lang.AutoCloseable": ("Any",),
    "java.lang.Readable": ("Any",),
    "java.lang.Appendable": ("Any",),
    "java.io.File": ("java.io.Serializable", "Comparable", "Any"),
    "java.io.IOException": ("java.lang.Exception",),
    "java.lang.RuntimeException": ("java.lang.Exception",),
    "java.lang.Exception": ("java.lang.Throwable",),
    "java.lang.Error": ("java.lang.Throwable",),
    "java.lang.Throwable": ("java.io.Serializable", "Any"),
    "java.lang.Number": ("java.io.Serializable", "Any"),
    "java.io.Serializable": ("Any",),
    "kotlin.coroutines.AbstractCoroutineContextElement": ("kotlin.coroutines.CoroutineContext.Element",),
    "kotlin.coroutines.CoroutineContext.Element": ("kotlin.coroutines.CoroutineContext",),
    "kotlin.coroutines.EmptyCoroutineContext": ("kotlin.coroutines.CoroutineContext",),
    "kotlin.coroutines.CoroutineContext": ("Any",),
}
_EXTERNAL_GENERIC_SUPERS = {
    ("java.io.File", "Comparable"): (("", ("ext", ("java.io.File",), False)),),
}
_EXTERNAL_CLOSED_TYPES = frozenset(_EXTERNAL_SUPERTYPES) | frozenset({
    "java.io.Flushable", "java.io.DataInput", "java.io.DataOutput",
})


def _external_is_subtype(a_base, r_base):
    if a_base not in _EXTERNAL_CLOSED_TYPES and r_base not in _EXTERNAL_CLOSED_TYPES:
        return None
    if a_base in _EXTERNAL_SUPERTYPES:
        seen = set()
        stack = [a_base]
        while stack:
            cur = stack.pop()
            if cur in seen:
                continue
            seen.add(cur)
            if cur == r_base:
                return True
            stack.extend(_EXTERNAL_SUPERTYPES.get(cur, ()))
        return False
    if a_base in _FINAL_BUILTIN_CLASS_TYPES and r_base in _EXTERNAL_CLOSED_TYPES:
        return r_base in _BUILTIN_SUPERTYPES.get(a_base, ())
    # r_base 是已知外部基类（如 FileInputStream），但 a_base 未声明继承它
    if a_base in _EXTERNAL_CLOSED_TYPES:
        return False
    return None
_SCALAR_CHECKED_PARAM_TYPES = _NON_FUNCTION_BUILTIN_TYPES | frozenset({"Comparable", "CharSequence"})


_BUILTIN_INTERFACE_NAMES = frozenset({
    "Any", "CharSequence", "Comparable", "Iterable", "Collection", "List", "MutableList",
    "Set", "MutableSet", "Map", "MutableMap", "Sequence", "Function", "KCallable",
    "KFunction", "KMutableProperty", "KProperty", "Serializable", "Closeable", "AutoCloseable",
    "Appendable", "Cloneable", "Comparator", "Iterator", "MutableIterator", "ListIterator", "Map.Entry",
})
_BUILTIN_OPEN_CLASS_NAMES = frozenset({
    "Number", "Throwable", "Exception", "RuntimeException", "Error",
    "AbstractList", "AbstractSet", "AbstractMap", "AbstractCollection",
})


def _can_form_structural_intersection(bounds_t, eff_t, mv_null, comp_kw):
    """判断 bounds_t 与 eff_t（若非 None）在无法定名公共子类时，能否合法构成匿名结构化交集（例如两接口或多接口 + 至多一个可继承类）。"""
    cfn = comp_kw.get("compat_fn")
    if cfn is None:
        sub_kw = {k: v for k, v in comp_kw.items() if k != "compat_fn"}
        cfn = lambda a, r: _type_compatible(a, r, **sub_kw)
    if _find_common_subtype_witness(bounds_t, eff_t, mv_null, comp_kw) is not None:
        return True
    reqs = [rk for rk in bounds_t if rk is not None]
    if eff_t is not None:
        reqs.append(eff_t)
    if not reqs:
        return False
    uniq = []
    for rk in reqs:
        if rk not in uniq:
            uniq.append(rk)
    minimal = [
        ri for i, ri in enumerate(uniq)
        if not any(i != j and cfn(rj, ri) for j, rj in enumerate(uniq))
    ]
    if len(minimal) <= 1:
        return True
    tk_map = {**(comp_kw.get("type_kinds") or {}), **((comp_kw.get("project_types") or {}).get("type_kinds") or {})}
    class_count = 0
    for rk in minimal:
        knd, val, _ = rk
        if knd in ("fn", "suspend_fn", "mvar"):
            continue
        if knd == "declared":
            db, _ = _declared_split(val)
            ck = tk_map.get(db)
            if ck == "interface":
                continue
            if ck == "open_class":
                class_count += 1
                continue
            return False
        if knd == "ext" and val:
            eb, _ = _ext_split(val)
            s_name = eb.rsplit(".", 1)[-1]
            if eb in _BUILTIN_INTERFACE_NAMES or s_name in _BUILTIN_INTERFACE_NAMES:
                continue
            if eb in _BUILTIN_OPEN_CLASS_NAMES or s_name in _BUILTIN_OPEN_CLASS_NAMES:
                class_count += 1
                continue
            if eb in _NON_FUNCTION_BUILTIN_TYPES:
                return False
            continue
    return class_count <= 1


def _find_common_subtype_witness(bounds_t, eff_t, mv_null, comp_kw):
    """查找同时兼容 eff_t（若非 None）与 bounds_t 全部上界的已声明公共子类型。"""
    pt = comp_kw.get("project_types")
    all_ts = {**(comp_kw.get("type_supers") or {}), **((pt or {}).get("type_supers") or {})}
    if not all_ts:
        return None
    cfn = comp_kw.get("compat_fn")
    reqs = [bk for bk in bounds_t if bk is not None]
    if eff_t is not None:
        reqs.append(eff_t)
    if not reqs:
        return None
    if cfn is None:
        sub_kw = {k: v for k, v in comp_kw.items() if k != "compat_fn"}
        cfn = lambda a, r: _type_compatible(a, r, **sub_kw)
    matches = []
    for c_name in sorted(all_ts):
        cand_k = ("declared", c_name, mv_null)
        if all(cfn(cand_k, rk) for rk in reqs):
            matches.append(cand_k)
    if not matches:
        return None
    if len(matches) == 1:
        return matches[0]
    best = matches[0]
    for cand in matches[1:]:
        if cfn(best, cand) and not cfn(cand, best):
            best = cand
    return best


def _mvar_unifiable_with(mv_key, target_key, comp_kw, contravariant=False):
    """未实例化的泛型形参 mvar 是否存在满足上界（含自引用见证与接口交集）且与 target_key 兼容的代入。"""
    if mv_key is None or target_key is None:
        return True
    _, (tp_n, bounds_t), mv_null = mv_key
    if mv_null and not target_key[2]:
        return False
    eff_t = (target_key[0], target_key[1], False) if mv_null else target_key
    if _bounds_has_mvar_ref(bounds_t, tp_n):
        return any(
            (_type_compatible(eff_t, w, **comp_kw) or (contravariant and _type_compatible(w, eff_t, **comp_kw)))
            and all(
                _type_compatible(w, _subst_mvar_ref((bk[0], bk[1], bk[2] or mv_null), tp_n, w), **comp_kw)
                for bk in bounds_t if bk is not None
            )
            for w in _self_ref_witness_candidates(
                eff_t,
                **{k: comp_kw[k] for k in ("type_supers", "type_param_names", "project_types") if k in comp_kw},
            )
        )
    if all(
        _type_compatible(eff_t, bk, **comp_kw)
        or (contravariant and bk is not None and _type_compatible(bk, eff_t, **comp_kw))
        for bk in bounds_t if bk is not None
    ):
        return True
    if contravariant:
        return _can_form_structural_intersection(bounds_t, eff_t, mv_null, comp_kw)
    return False


def _slot_accepts_lambda(param_type, lambda_info=None, has_rec=False, compat_fn=None, match_kw=None):
    if param_type is None:
        return True
    kind, val, _ = param_type
    if kind == "ext" and val and val[0] in _NON_FUNCTION_BUILTIN_TYPES:
        return False
    if lambda_info is not None and kind in ("fn", "suspend_fn") and isinstance(val, tuple) and len(val) == 2 and isinstance(val[0], tuple):
        p_keys = val[0]
        if len(lambda_info) == 2:
            arrow_arity, arrow_ptypes = lambda_info
        else:
            arrow_arity, arrow_ptypes = lambda_info[1], lambda_info[2]
        eff_params = p_keys[1:] if (has_rec and len(p_keys) >= 1) else p_keys
        if arrow_arity is not None:
            if len(eff_params) != arrow_arity:
                return False
            mk = match_kw or {}
            c_fn = compat_fn or (lambda a, r: _type_compatible(a, r, **mk))
            for ap, ep in zip(arrow_ptypes, eff_params):
                if ap is not None and ep is not None:
                    if ep[0] == "mvar":
                        if not _mvar_unifiable_with(ep, ap, mk):
                            return False
                    elif not (c_fn(ap, ep) and c_fn(ep, ap)):
                        return False
    return True


def _ext_split(val):
    if len(val) == 3 and val[1] == "<" and isinstance(val[2], tuple):
        return val[0], val[2]
    return val[0], ()


def _declared_split(val):
    if isinstance(val, tuple):
        return val[0], val[1]
    return val, ()


def _key_has_type_name(key, tp_name):
    """类上界类型键中是否出现扩展占位形式的类型形参名 tp_name（如 Witness<T>）。"""
    if key is None:
        return False
    kk, kv, _ = key
    if kk == "ext" and kv:
        eb, ea = _ext_split(kv)
        if not ea and eb == tp_name:
            return True
        return any(_key_has_type_name(ak, tp_name) for p, ak in ea if p != "*" and ak is not None)
    if kk == "declared":
        _, da = _declared_split(kv)
        return any(_key_has_type_name(ak, tp_name) for p, ak in da if p != "*" and ak is not None)
    if kk == "intersection":
        return any(_key_has_type_name(bk, tp_name) for bk in kv)
    if kk in ("fn", "suspend_fn") and isinstance(kv, tuple) and len(kv) == 2 and isinstance(kv[0], tuple):
        return any(_key_has_type_name(pk, tp_name) for pk in kv[0]) or _key_has_type_name(kv[1], tp_name)
    return False


def _extract_generic_bindings(
    p_type, arg_k, tp_set, out_map, match_mvar=True,
    type_supers=None, type_variances=None, type_param_names=None, project_types=None,
    cap_proj=None, contra_map=None, is_contra=False,
):
    """统一提取类型形参绑定（支持方法泛型 mvar/mvar_ref、投影兼容与捕获、逆变收集、交集及内建/声明超类型链）。"""
    if p_type is None or arg_k is None:
        return
    pk, pv, p_null = p_type

    def _cap_leaf(ak):
        base_b = (ak[0], ak[1], False if (p_null and ak[2]) else ak[2])
        if cap_proj in ("out", "in"):
            return _wrap_captured_key(f"captured_{cap_proj}", base_b, False)
        return base_b

    def _rec_leaf(tp_n, ak):
        leaf = _cap_leaf(ak)
        if is_contra and contra_map is not None:
            contra_map.setdefault(tp_n, []).append(leaf)
        else:
            out_map.setdefault(tp_n, []).append(leaf)

    if match_mvar and pk == "mvar" and pv[0] in tp_set:
        _rec_leaf(pv[0], arg_k)
        return
    if match_mvar and pk == "mvar_ref" and pv in tp_set:
        _rec_leaf(pv, arg_k)
        return
    if pk == "ext" and pv and len(pv) == 1 and pv[0] in tp_set:
        _rec_leaf(pv[0], arg_k)
        return

    def _match_args(pa, aa, decl_vars=()):
        if len(pa) != len(aa):
            return
        for idx_a, ((pp, pak), (ap, aak)) in enumerate(zip(pa, aa)):
            if ap == "*":
                continue
            dvar = decl_vars[idx_a] if idx_a < len(decl_vars) else ""
            next_contra = (not is_contra) if (pp == "in" or (pp == "" and dvar == "in")) else is_contra
            pak_is_tp = pak is not None and (
                (match_mvar and ((pak[0] == "mvar" and pak[1][0] in tp_set) or (pak[0] == "mvar_ref" and pak[1] in tp_set)))
                or (pak[0] == "ext" and pak[1] and len(pak[1]) == 1 and pak[1][0] in tp_set)
            )
            if pp == ap or (pp in ("out", "in") and ap == ""):
                _extract_generic_bindings(
                    pak, aak, tp_set, out_map, match_mvar=match_mvar,
                    type_supers=type_supers, type_variances=type_variances,
                    type_param_names=type_param_names, project_types=project_types,
                    contra_map=contra_map, is_contra=next_contra,
                )
            elif pp == "" and ap in ("out", "in") and pak_is_tp:
                _extract_generic_bindings(
                    pak, aak, tp_set, out_map, match_mvar=match_mvar,
                    type_supers=type_supers, type_variances=type_variances,
                    type_param_names=type_param_names, project_types=project_types,
                    cap_proj=ap, contra_map=contra_map, is_contra=next_contra,
                )

    eff_p = p_type
    eff_a = arg_k
    m_vars = {**(type_variances or {}), **((project_types or {}).get("type_variances") or {})}
    if project_types:
        p_decl = project_types.get("all_declared", ())
        if eff_p[0] == "ext" and eff_p[1]:
            eb, ea = _ext_split(eff_p[1])
            if eb in p_decl:
                eff_p = ("declared", (eb, ea) if ea else eb, eff_p[2])
        if eff_a[0] == "ext" and eff_a[1]:
            eb, ea = _ext_split(eff_a[1])
            if eb in p_decl:
                eff_a = ("declared", (eb, ea) if ea else eb, eff_a[2])
        if project_types.get("type_supers"):
            type_supers = {**(type_supers or {}), **project_types["type_supers"]}
        if project_types.get("type_param_names"):
            type_param_names = {**(type_param_names or {}), **project_types["type_param_names"]}

    epk, epv, _ = eff_p
    eak, eav, _ = eff_a
    if epk == "declared" and eak == "declared":
        pb, pa = _declared_split(epv)
        ab, aa = _declared_split(eav)
        pb_vars = m_vars.get(pb, ())
        if pb == ab:
            _match_args(pa, aa, pb_vars)
        elif pa:
            dec_reach, _ = _reach_declared_supers(ab, aa, type_supers=type_supers, type_param_names=type_param_names)
            for inst_args in dec_reach.get(pb, ()):
                _match_args(pa, inst_args, pb_vars)
    elif epk == "ext" and epv:
        pb, pa = _ext_split(epv)
        pb_vars = _BUILTIN_TYPE_VARIANCES.get(pb, ())
        if eak == "ext" and eav:
            ab, aa = _ext_split(eav)
            if pb == ab or (pa and (
                pb in _SINGLE_ARG_COLLECTION_SUPERS.get(ab, ())
                or (ab, pb) in _TWO_ARG_COLLECTION_SUPERS
            )):
                _match_args(pa, aa, pb_vars)
            elif pa and (ab, pb) in _EXTERNAL_GENERIC_SUPERS:
                _match_args(pa, _EXTERNAL_GENERIC_SUPERS[(ab, pb)], pb_vars)
        elif eak == "declared" and pa:
            ab, aa = _declared_split(eav)
            _, ext_hits = _reach_declared_supers(ab, aa, type_supers=type_supers, type_param_names=type_param_names)
            if pb in ext_hits:
                for inst_args in ext_hits[pb]:
                    _match_args(pa, inst_args, pb_vars)
            else:
                for eh_b, eh_set in ext_hits.items():
                    if pb in _SINGLE_ARG_COLLECTION_SUPERS.get(eh_b, ()) or (eh_b, pb) in _TWO_ARG_COLLECTION_SUPERS:
                        for inst_args in eh_set:
                            _match_args(pa, inst_args, pb_vars)
    elif epk in ("fn", "suspend_fn") and eak == epk and isinstance(epv, tuple) and len(epv) == 2 and isinstance(eav, tuple) and len(eav) == 2:
        if isinstance(epv[0], tuple) and isinstance(eav[0], tuple) and len(epv[0]) == len(eav[0]):
            for ppk, apk in zip(epv[0], eav[0]):
                _extract_generic_bindings(
                    ppk, apk, tp_set, out_map, match_mvar=match_mvar,
                    type_supers=type_supers, type_variances=type_variances,
                    type_param_names=type_param_names, project_types=project_types,
                    contra_map=contra_map, is_contra=not is_contra,
                )
            _extract_generic_bindings(
                epv[1], eav[1], tp_set, out_map, match_mvar=match_mvar,
                type_supers=type_supers, type_variances=type_variances,
                type_param_names=type_param_names, project_types=project_types,
                contra_map=contra_map, is_contra=is_contra,
            )


def _extract_mvar_bindings(p_type, arg_k, tp_set, out_map, type_supers=None, type_param_names=None, project_types=None):
    return _extract_generic_bindings(
        p_type, arg_k, tp_set, out_map, match_mvar=True,
        type_supers=type_supers, type_param_names=type_param_names, project_types=project_types,
    )


_SCALAR_LITERAL_BEATS = {
    "Int": frozenset({("Int", "Byte"), ("Int", "Short"), ("Int", "Long"), ("Short", "Byte")}),
    "UInt": frozenset({("UInt", "UByte"), ("UInt", "UShort"), ("UInt", "ULong"), ("UShort", "UByte")}),
    "Double": frozenset({("Double", "Float")}),
}
_SCALAR_LITERAL_TARGETS_BY_DEF = {
    "Int": frozenset({"Int", "Byte", "Short", "Long"}),
    "Long": frozenset({"Long"}),
    "UInt": frozenset({"UInt", "UByte", "UShort", "ULong"}),
    "ULong": frozenset({"ULong"}),
    "Double": frozenset({"Double", "Float"}),
    "Float": frozenset({"Float"}),
}


def _scalar_literal_le(lit_kind, ta, tb):
    """ta 对字面量 lit_kind 的 Kotlin 成对特异性是否 >= tb（Short 胜于 Byte；Byte/Short 与 Long 不可比）。"""
    if lit_kind is None or ta is None or tb is None:
        return False
    if ta[0] != "ext" or tb[0] != "ext" or not ta[1] or not tb[1] or len(ta[1]) != 1 or len(tb[1]) != 1:
        return False
    dn = _default_scalar_type_name(lit_kind)
    if dn is None:
        return False
    allowed = _SCALAR_LITERAL_TARGETS_BY_DEF.get(dn, (dn,))
    ta_name, tb_name = ta[1][0], tb[1][0]
    if ta_name not in allowed or tb_name not in allowed:
        return False
    if ta_name == tb_name:
        return (not ta[2]) or tb[2]
    return (ta_name, tb_name) in _SCALAR_LITERAL_BEATS.get(dn, ())


def _wrap_captured_key(kind, inner_k, outer_null):
    """按 captured_out（外层为下界 Nothing 可空性）与 captured_in（外层含下界可空性）规范重建捕获类型键。"""
    if inner_k is None:
        return None
    if kind == "captured_out":
        return ("captured_out", inner_k, outer_null)
    return ("captured_in", inner_k, inner_k[2] or outer_null)


def _type_key_shape(key):
    """迭代计算类型键的 (最大嵌套深度, 节点总数)，用于带环依赖收敛判定。"""
    if key is None:
        return (0, 0)
    max_d = 0
    nodes = 0
    stack = [(key, 1)]
    while stack:
        cur, d = stack.pop()
        if cur is None:
            continue
        nodes += 1
        if d > max_d:
            max_d = d
        if not isinstance(cur, tuple) or len(cur) != 3 or not isinstance(cur[0], str):
            continue
        kk, kv, _ = cur
        if kk == "mvar" and isinstance(kv, tuple) and len(kv) == 2:
            for bk in kv[1]:
                if bk is not None:
                    stack.append((bk, d + 1))
        elif kk == "intersection" and isinstance(kv, tuple):
            for bk in kv:
                if bk is not None:
                    stack.append((bk, d + 1))
        elif kk in ("fn", "suspend_fn") and isinstance(kv, tuple) and len(kv) == 2:
            if isinstance(kv[0], tuple):
                for pk in kv[0]:
                    if pk is not None:
                        stack.append((pk, d + 1))
            if kv[1] is not None:
                stack.append((kv[1], d + 1))
        elif kk == "declared":
            _, da = _declared_split(kv)
            for p, ak in da:
                if p != "*" and ak is not None:
                    stack.append((ak, d + 1))
        elif kk == "ext" and kv:
            _, ea = _ext_split(kv)
            for p, ak in ea:
                if p != "*" and ak is not None:
                    stack.append((ak, d + 1))
        elif kk in ("captured_out", "captured_in"):
            stack.append((kv, d + 1))
    return (max_d, nodes)


def _lookup_project_top_value(ident, pt_vals, imp_aliases, pkg_str, star_imports=(), pt_val_names=()):
    """按显式导入 -> 同包 -> 星号导入顺序解析工程顶层生产值，返回 (是否找到, 类型键或 None)。"""
    if imp_aliases and ident in imp_aliases:
        imp_fqn = ".".join(imp_aliases[ident])
        if imp_fqn in pt_vals:
            return True, pt_vals[imp_fqn]
        if imp_fqn in pt_val_names:
            return True, None
    if pkg_str:
        same_fqn = f"{pkg_str}.{ident}"
        if same_fqn in pt_vals:
            return True, pt_vals[same_fqn]
        if same_fqn in pt_val_names:
            return True, None
    for spkg in sorted(star_imports or ()):
        star_fqn = f"{spkg}.{ident}"
        if star_fqn in pt_vals:
            return True, pt_vals[star_fqn]
        if star_fqn in pt_val_names:
            return True, None
    return False, None


def _subst_mvar_map(key, repl_map):
    """将类型键中的显式泛型参数占位 (mvar / mvar_ref) 按 repl_map 替换。"""
    if key is None or not repl_map:
        return key
    kk, kv, kn = key
    if kk == "mvar" and kv[0] in repl_map:
        rk = repl_map[kv[0]]
        return (rk[0], rk[1], rk[2] or kn) if rk is not None else None
    if kk == "mvar_ref" and kv in repl_map:
        rk = repl_map[kv]
        return (rk[0], rk[1], rk[2] or kn) if rk is not None else None
    if kk == "mvar":
        return ("mvar", (kv[0], tuple(_subst_mvar_map(bk, repl_map) for bk in kv[1])), kn)
    if kk == "intersection":
        return ("intersection", tuple(_subst_mvar_map(bk, repl_map) for bk in kv), kn)
    if kk in ("fn", "suspend_fn") and isinstance(kv, tuple) and len(kv) == 2 and isinstance(kv[0], tuple):
        return (kk, (tuple(_subst_mvar_map(pk, repl_map) for pk in kv[0]), _subst_mvar_map(kv[1], repl_map)), kn)
    if kk == "declared":
        db, da = _declared_split(kv)
        if da:
            return ("declared", (db, tuple(("*", None) if p == "*" else (p, _subst_mvar_map(ak, repl_map)) for p, ak in da)), kn)
    if kk == "ext" and kv:
        eb, ea = _ext_split(kv)
        if ea:
            return ("ext", (eb, "<", tuple(("*", None) if p == "*" else (p, _subst_mvar_map(ak, repl_map)) for p, ak in ea)), kn)
    if kk in ("captured_out", "captured_in"):
        return _wrap_captured_key(kk, _subst_mvar_map(kv, repl_map), kn)
    return key


def _bounds_has_mvar_ref(key, tp_name):
    """类型键中是否包含指向 tp_name 自身的 mvar_ref 占位。"""
    if key is None:
        return False
    if isinstance(key, tuple) and (len(key) != 3 or not isinstance(key[0], str)):
        return any(_bounds_has_mvar_ref(item, tp_name) for item in key)
    kk, kv, _ = key
    if kk == "mvar_ref":
        return kv == tp_name
    if kk == "mvar":
        return any(_bounds_has_mvar_ref(bk, tp_name) for bk in kv[1])
    if kk == "intersection":
        return any(_bounds_has_mvar_ref(bk, tp_name) for bk in kv)
    if kk in ("fn", "suspend_fn") and isinstance(kv, tuple) and len(kv) == 2 and isinstance(kv[0], tuple):
        return any(_bounds_has_mvar_ref(pk, tp_name) for pk in kv[0]) or _bounds_has_mvar_ref(kv[1], tp_name)
    if kk == "declared":
        _, da = _declared_split(kv)
        return any(_bounds_has_mvar_ref(ak, tp_name) for p, ak in da if p != "*" and ak is not None)
    if kk == "ext" and kv:
        _, ea = _ext_split(kv)
        return any(_bounds_has_mvar_ref(ak, tp_name) for p, ak in ea if p != "*" and ak is not None)
    return False


def _self_ref_witness_candidates(actual_key, type_supers=None, type_param_names=None, project_types=None):
    """枚举 actual_key 及其全部已知超类型（含直接与传递超类/接口）作为自引用泛型上界见证候选。"""
    if actual_key is None:
        return ()
    m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
    m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
    null_flag = actual_key[2]
    out = []
    seen = set()

    def _add(cand):
        if cand is not None and cand not in seen:
            seen.add(cand)
            out.append(cand)

    def _collect_ext(eb, ea):
        q = [(eb, ea)]
        vis_ext = set()
        steps = 0
        while q and steps < 64:
            steps += 1
            cur_b, cur_a = q.pop(0)
            if (cur_b, cur_a) in vis_ext:
                continue
            vis_ext.add((cur_b, cur_a))
            _add(("ext", (cur_b, "<", cur_a) if cur_a else (cur_b,), null_flag))
            for sup in _EXTERNAL_SUPERTYPES.get(cur_b, ()):
                if sup == "Any":
                    continue
                if (cur_b, sup) in _EXTERNAL_GENERIC_SUPERS:
                    n_a = _EXTERNAL_GENERIC_SUPERS[(cur_b, sup)]
                elif sup == "Comparable" and cur_b in _BUILTIN_SUPERTYPES:
                    n_a = (("", ("ext", (cur_b,), False)),)
                else:
                    n_a = ()
                q.append((sup, n_a))
            for sup in _BUILTIN_SUPERTYPES.get(cur_b, ()):
                if sup == "Any":
                    continue
                if sup in _SINGLE_ARG_COLLECTION_SUPERS.get(cur_b, ()) or (cur_b, sup) in _TWO_ARG_COLLECTION_SUPERS:
                    n_a = cur_a
                elif sup == "Comparable" and not cur_a:
                    n_a = (("", ("ext", (cur_b,), False)),)
                else:
                    n_a = ()
                q.append((sup, n_a))

    def _collect_one(k_item):
        _add(k_item)
        kk, kv, _ = k_item
        if kk == "captured_out":
            _collect_one((kv[0], kv[1], k_item[2] or kv[2]))
            return
        if kk == "captured_in":
            return
        if kk == "intersection":
            for sub in kv:
                if sub is not None:
                    _collect_one((sub[0], sub[1], null_flag or sub[2]))
            return
        if kk == "ext" and kv and project_types:
            eb, ea = _ext_split(kv)
            if eb in project_types.get("all_declared", ()):
                kk, kv = "declared", (eb, ea) if ea else eb
        if kk == "declared":
            db, da = _declared_split(kv)
            dr, eh = _reach_declared_supers(db, da, type_supers=m_supers, type_param_names=m_pnames)
            for sc in sorted(dr):
                for sa in sorted(dr[sc], key=repr):
                    _add(("declared", (sc, sa) if sa else sc, null_flag))
            for eb in sorted(eh):
                for ea in sorted(eh[eb], key=repr):
                    _collect_ext(eb, ea)
        elif kk == "ext" and kv:
            eb, ea = _ext_split(kv)
            _collect_ext(eb, ea)

    _collect_one(actual_key)
    return tuple(out)


def _bind_explicit_sig_type_args(sig, exp_targs, compat_fn=None):
    """校验显式方法泛型实参是否满足声明上界，并返回代入参数与返回类型后的签名副本。"""
    if not exp_targs:
        return True, sig
    c_tp = sig.get("_tp_names", ())
    if not c_tp or len(exp_targs) != len(c_tp):
        return True, sig
    repl_map = {tn: ak for tn, ak in zip(c_tp, exp_targs) if tn and ak is not None}
    if not repl_map:
        return True, sig
    cfn = compat_fn if compat_fn is not None else _type_compatible
    for mv in sig.get("_tp_mvars", ()):
        if mv is not None and mv[0] == "mvar":
            tp_n, bounds_t = mv[1]
            if tp_n in repl_map:
                ak = repl_map[tp_n]
                for bk in bounds_t:
                    if bk is not None and not cfn(ak, _subst_mvar_map(bk, repl_map)):
                        return False, sig
    sub_sig = dict(sig)
    if "param_types" in sub_sig:
        sub_sig["param_types"] = tuple(_subst_mvar_map(pt, repl_map) for pt in sub_sig["param_types"])
    if "return_type" in sub_sig:
        sub_sig["return_type"] = _subst_mvar_map(sub_sig["return_type"], repl_map)
    if "receiver_type" in sub_sig:
        sub_sig["receiver_type"] = _subst_mvar_map(sub_sig["receiver_type"], repl_map)
    return True, sub_sig


def _call_arg_slots(call_spec, sig):
    """按调用特征映射每个实参对应的 (调用实参序号或 None, 形参下标, 是否 vararg) 元组列表。"""
    paren_args = call_spec[0]
    has_lambda = call_spec[1]
    params = sig["params"]
    name_to_idx = sig["name_to_idx"]
    slots = []
    next_pos = 0
    allow_pos = True
    for arg_i, (arg_name, _, _, _) in enumerate(paren_args):
        if arg_name is not None:
            slot = name_to_idx.get(arg_name)
            if slot is None:
                return ()
            slots.append((arg_i, slot, params[slot][2]))
            if allow_pos and slot == next_pos:
                next_pos += 1
            else:
                allow_pos = False
        else:
            if not allow_pos or next_pos >= len(params):
                return ()
            is_va = params[next_pos][2]
            slots.append((arg_i, next_pos, is_va))
            if not is_va:
                next_pos += 1
    if has_lambda:
        last_slot = len(params) - 1
        slots.append((None, last_slot, params[last_slot][2]))
    return tuple(slots)


def _pick_most_specific_sig(matched_sigs, call_spec, compat_fn=None, match_kw=None):
    """从多个已匹配的重载签名中选择唯一最特化的胜出签名；平局或空返回 None。"""
    if not matched_sigs:
        return None
    if len(matched_sigs) == 1:
        return matched_sigs[0]
    mk = match_kw or {}
    cfn = compat_fn if compat_fn is not None else (lambda a, r: _type_compatible(a, r, **mk))
    paren_args = call_spec[0]
    exp_targs = call_spec[3] if len(call_spec) >= 4 else ()
    slot_cache = {id(s): _call_arg_slots(call_spec, s) for s in matched_sigs}
    orig_pts_map = {id(s): s.get("param_types", ()) for s in matched_sigs}
    inst_pts_map = {}
    cs_fn = lambda ks, hn: _compute_common_super_key(ks, hn, **mk)
    for s in matched_sigs:
        pts_s = s.get("param_types", ())
        if not exp_targs and s.get("_tp_names") and pts_s:
            w_tps = {t for t in s["_tp_names"] if t}
            if w_tps:
                w_contra = {}
                w_cov = _extract_from_slots(
                    call_spec, s, _vararg_boxed_slots_for_sig(s), w_tps,
                    match_mvar=True, match_kw=mk, contra_map=w_contra,
                )
                if w_cov or w_contra:
                    ok_tp, w_rmap = _solve_tp_subst_checked(s, w_cov, w_contra, cs_fn, cfn, match_kw=mk)
                    if ok_tp and w_rmap:
                        inst_pts_map[id(s)] = tuple(_subst_mvar_map(pt, w_rmap) for pt in pts_s)
                        continue
        inst_pts_map[id(s)] = pts_s

    tv_map = dict(mk.get("type_variances") or {})
    if mk.get("project_types") and mk["project_types"].get("type_variances"):
        tv_map.update(mk["project_types"]["type_variances"])

    def _freeze_lhs_arg(p, ak, d_vars, idx, in_contra):
        if p == "*":
            return ak
        v_dir = p or (d_vars[idx] if idx < len(d_vars) else "")
        if v_dir == "out":
            return _freeze_lhs_mvars(ak, in_contra=in_contra)
        if v_dir == "in":
            return _freeze_lhs_mvars(ak, in_contra=not in_contra)
        return _freeze_lhs_mvars(ak, in_contra=True)

    def _freeze_lhs_mvars(t_k, in_contra=False):
        if t_k is None:
            return None
        tk, tv, tnul = t_k
        if tk == "mvar":
            tp_n, bs = tv
            if in_contra:
                return ("lhs_tp", (tp_n, bs), tnul)
            non_n = [bk for bk in bs if bk is not None]
            return non_n[0] if len(non_n) == 1 else (("intersection", tuple(non_n), tnul) if non_n else ("ext", ("Any",), True))
        if tk in ("fn", "suspend_fn") and isinstance(tv, tuple) and len(tv) == 2 and isinstance(tv[0], tuple):
            return (tk, (tuple(_freeze_lhs_mvars(pk, in_contra=not in_contra) for pk in tv[0]), _freeze_lhs_mvars(tv[1], in_contra=in_contra)), tnul)
        if tk == "declared":
            db, da = _declared_split(tv)
            if da:
                d_vars = tv_map.get(db, ())
                return ("declared", (db, tuple((p, _freeze_lhs_arg(p, ak, d_vars, idx, in_contra)) for idx, (p, ak) in enumerate(da))), tnul)
        if tk == "ext" and tv:
            eb, ea = _ext_split(tv)
            if ea:
                e_vars = _BUILTIN_TYPE_VARIANCES.get(eb, ())
                return ("ext", (eb, "<", tuple((p, _freeze_lhs_arg(p, ak, e_vars, idx, in_contra)) for idx, (p, ak) in enumerate(ea))), tnul)
        return t_k

    def _raw_param_compat(ta, tb):
        if ta[0] == "mvar":
            if ta[2] and not tb[2]:
                return False
            bs_a = [bk for bk in ta[1][1] if bk is not None]
            if tb[0] == "mvar":
                bs_b = [bk for bk in tb[1][1] if bk is not None]
                return bool(bs_a) and all(any(cfn(ba, bb) for ba in bs_a) for bb in bs_b)
            return bool(bs_a) and any(cfn(ba, tb) for ba in bs_a)
        return cfn(_freeze_lhs_mvars(ta), tb)

    def _le_map(sig_a, sig_b, pts_map, cmp_fn):
        sa_slots = slot_cache[id(sig_a)]
        sb_slots = slot_cache[id(sig_b)]
        if len(sa_slots) != len(sb_slots):
            return False
        pts_a = pts_map[id(sig_a)]
        pts_b = pts_map[id(sig_b)]
        for (arg_i, ia, _), (_, ib, _) in zip(sa_slots, sb_slots):
            ta = pts_a[ia] if ia < len(pts_a) else None
            tb = pts_b[ib] if ib < len(pts_b) else None
            if ta is None and tb is not None:
                return False
            if ta is not None and tb is not None and not cmp_fn(ta, tb):
                if arg_i is not None and arg_i < len(paren_args):
                    _, _, a_shape, a_lit = paren_args[arg_i]
                    if a_shape == "scalar_literal" and a_lit is not None and _scalar_literal_le(a_lit, ta, tb):
                        continue
                return False
        return True

    def _penalty(sig_x):
        s_slots = slot_cache[id(sig_x)]
        any_va = 1 if any(va for _, _, va in s_slots) else 0
        is_gen = 1 if sig_x.get("type_param_count", 0) > 0 else 0
        omitted = max(0, len(sig_x.get("params", ())) - len(s_slots))
        return (any_va, is_gen, omitted)

    def _strictly_better(sig_a, sig_b):
        rab = _le_map(sig_a, sig_b, orig_pts_map, _raw_param_compat)
        rba = _le_map(sig_b, sig_a, orig_pts_map, _raw_param_compat)
        if rab and not rba:
            return True
        if not rab and rba:
            return False
        pa = _penalty(sig_a)
        pb = _penalty(sig_b)
        if pa != pb:
            return pa < pb
        ab = _le_map(sig_a, sig_b, inst_pts_map, cfn)
        ba = _le_map(sig_b, sig_a, inst_pts_map, cfn)
        if ab and not ba:
            return True
        return False

    winners = [
        s for i, s in enumerate(matched_sigs)
        if not any(_strictly_better(other, s) for j, other in enumerate(matched_sigs) if i != j)
    ]
    if len(winners) == 1:
        return winners[0]
    if winners and all(w.get("return_type") == winners[0].get("return_type") for w in winners[1:]):
        return winners[0]
    return None


def _subst_mvar_ref(key, tp_name, repl_key):
    """将上界中的自引用占位 mvar_ref(tp_name) 替换为当前检验的实参类型。"""
    if key is None:
        return None
    kind, val, nullable = key
    if kind == "mvar_ref" and val == tp_name:
        if repl_key is None:
            return None
        return (repl_key[0], repl_key[1], repl_key[2] or nullable)
    if kind == "mvar":
        if val[0] == tp_name:
            return key
        return ("mvar", (val[0], tuple(_subst_mvar_ref(bk, tp_name, repl_key) for bk in val[1])), nullable)
    if kind == "intersection":
        return ("intersection", tuple(_subst_mvar_ref(bk, tp_name, repl_key) for bk in val), nullable)
    if kind in ("fn", "suspend_fn") and isinstance(val, tuple) and len(val) == 2 and isinstance(val[0], tuple):
        return (
            kind,
            (tuple(_subst_mvar_ref(pk, tp_name, repl_key) for pk in val[0]), _subst_mvar_ref(val[1], tp_name, repl_key)),
            nullable,
        )
    if kind == "ext" and val:
        base, args = _ext_split(val)
        if args:
            new_args = tuple(("*", None) if p == "*" else (p, _subst_mvar_ref(ak, tp_name, repl_key)) for p, ak in args)
            return ("ext", (base, "<", new_args), nullable)
    if kind == "declared":
        base, args = _declared_split(val)
        if args:
            new_args = tuple(("*", None) if p == "*" else (p, _subst_mvar_ref(ak, tp_name, repl_key)) for p, ak in args)
            return ("declared", (base, new_args), nullable)
    if kind in ("captured_out", "captured_in"):
        return _wrap_captured_key(kind, _subst_mvar_ref(val, tp_name, repl_key), nullable)
    return key


def _arg_shape_compatible(arg_shape, param_type, lit_kind=None, compat_fn=None, param_has_rec=False, match_kw=None):
    if param_type is None:
        return True
    cfn = compat_fn if compat_fn is not None else _type_compatible
    mk = match_kw or {}
    if param_type[0] == "mvar":
        tp_n, bounds_tuple = param_type[1]
        repl_k = None
        if arg_shape == "type_key":
            repl_k = lit_kind
        elif arg_shape == "scalar_literal" and lit_kind is not None:
            if lit_kind[0] == "Null":
                repl_k = ("ext", ("Nothing",), True)
            else:
                dn = _default_scalar_type_name(lit_kind)
                if dn is not None:
                    repl_k = ("ext", (dn,), False)
        if repl_k is not None and _bounds_has_mvar_ref(bounds_tuple, tp_n):
            cands = _self_ref_witness_candidates(
                repl_k,
                type_supers=mk.get("type_supers"),
                type_param_names=mk.get("type_param_names"),
                project_types=mk.get("project_types"),
            )
            return any(
                all(
                    cfn(
                        (w[0], w[1], False if param_type[2] else w[2]),
                        _subst_mvar_ref(
                            (b_k[0], b_k[1], b_k[2] or param_type[2]),
                            tp_n,
                            (w[0], w[1], False if param_type[2] else w[2]),
                        ),
                    )
                    for b_k in bounds_tuple
                    if b_k is not None
                )
                for w in cands
            )
        return all(
            _arg_shape_compatible(
                arg_shape,
                _subst_mvar_ref((b_k[0], b_k[1], b_k[2] or param_type[2]), tp_n, repl_k),
                lit_kind, compat_fn=compat_fn, param_has_rec=param_has_rec, match_kw=match_kw,
            )
            for b_k in bounds_tuple
            if b_k is not None
        )
    if param_type[0] == "intersection":
        return all(
            _arg_shape_compatible(
                arg_shape, (b_k[0], b_k[1], b_k[2] or param_type[2]), lit_kind,
                compat_fn=compat_fn, param_has_rec=param_has_rec, match_kw=match_kw,
            )
            for b_k in param_type[1]
            if b_k is not None
        )
    if arg_shape == "lambda":
        return _slot_accepts_lambda(param_type, lambda_info=lit_kind, has_rec=param_has_rec, compat_fn=compat_fn, match_kw=match_kw)
    if arg_shape == "callable_ref":
        if param_type[0] == "ext" and param_type[1] and param_type[1][0] in _NON_FUNCTION_BUILTIN_TYPES:
            return False
        if lit_kind is not None and param_type[0] in ("fn", "suspend_fn"):
            if isinstance(param_type[1], tuple) and len(param_type[1]) == 2 and isinstance(param_type[1][0], tuple):
                exp_fn = _key_to_fn_expectation(param_type)
                for c in lit_kind:
                    ok_c = (
                        _ctor_matches_expected(c[1], c[2], c[3], exp_fn, compat_fn=compat_fn, **mk)
                        if c[0] == "ctor"
                        else _fun_matches_expected(c[1], exp_fn, compat_fn=compat_fn, **mk)
                    )
                    if ok_c:
                        return True
                return False
        return True
    if arg_shape == "type_key":
        if lit_kind is None:
            return True
        if param_type[0] == "suspend_fn" and lit_kind[0] == "fn":
            conv_k = ("suspend_fn", lit_kind[1], lit_kind[2])
            return compat_fn(conv_k, param_type) if compat_fn is not None else _type_compatible(conv_k, param_type)
        return compat_fn(lit_kind, param_type) if compat_fn is not None else _type_compatible(lit_kind, param_type)
    if arg_shape == "scalar_literal":
        if param_type[0] in ("fn", "suspend_fn"):
            return False
        if lit_kind is None:
            return True
        lit_cat, lit_val = lit_kind
        p_kind, p_val, p_null = param_type
        if lit_cat == "Null":
            return bool(p_null)
        if p_kind == "captured_out":
            return False
        if p_kind == "captured_in":
            return _arg_shape_compatible(
                "scalar_literal", (p_val[0], p_val[1], p_null or p_val[2]), lit_kind,
                compat_fn=compat_fn, param_has_rec=param_has_rec, match_kw=match_kw,
            )
        if p_kind == "declared":
            return False
        if p_kind == "ext" and p_val:
            p_base, p_args = _ext_split(p_val)
            if p_base == "Comparable" and len(p_args) == 1 and p_args[0][0] != "*":
                return _arg_shape_compatible("scalar_literal", p_args[0][1], lit_kind, compat_fn=compat_fn)
            if p_base in _SCALAR_CHECKED_PARAM_TYPES or p_base == "Any":
                if p_base not in _SCALAR_TARGET_BY_LITERAL.get(lit_cat, ()):
                    return False
                if lit_val is not None and p_base in _INT_LITERAL_BOUNDS:
                    lo_b, hi_b = _INT_LITERAL_BOUNDS[p_base]
                    return lo_b <= lit_val <= hi_b
                return True
        return True
    return True


_PRIMITIVE_ARRAY_ELEM = {
    "BooleanArray": "Boolean", "ByteArray": "Byte", "ShortArray": "Short", "IntArray": "Int",
    "LongArray": "Long", "FloatArray": "Float", "DoubleArray": "Double", "CharArray": "Char",
    "UByteArray": "UByte", "UShortArray": "UShort", "UIntArray": "UInt", "ULongArray": "ULong",
}
_PRIMITIVE_SCALAR_TYPES = frozenset(_PRIMITIVE_ARRAY_ELEM.values())


def _vararg_array_compatible(lit_kind, p_type, compat_fn=None, boxed_elem=False):
    if lit_kind is None:
        return True
    if lit_kind[2]:
        return False
    if lit_kind[0] == "ext" and lit_kind[1]:
        ab, aa = _ext_split(lit_kind[1])
        cfn = compat_fn if compat_fn is not None else _type_compatible
        if ab in _PRIMITIVE_ARRAY_ELEM:
            if boxed_elem:
                return False
            elem_name = _PRIMITIVE_ARRAY_ELEM[ab]
            return p_type is None or (p_type[0] == "ext" and p_type[1] == (elem_name,) and not p_type[2])
        if ab == "Array" and len(aa) == 1:
            if aa[0][0] in ("*", "in") or aa[0][1] is None:
                return False
            if p_type is None:
                return True
            if (not boxed_elem and p_type[0] == "ext" and p_type[1]
                    and len(p_type[1]) == 1 and p_type[1][0] in _PRIMITIVE_SCALAR_TYPES and not p_type[2]):
                return False
            return cfn(aa[0][1], p_type)
    return False


def _vararg_array_elem_key(lit_kind, p_type, boxed_elem=False):
    if lit_kind is None or lit_kind[2] or lit_kind[0] != "ext" or not lit_kind[1]:
        return None
    ab, aa = _ext_split(lit_kind[1])
    if ab in _PRIMITIVE_ARRAY_ELEM and not boxed_elem:
        return ("ext", (_PRIMITIVE_ARRAY_ELEM[ab],), False)
    if ab == "Array" and len(aa) == 1 and aa[0][0] not in ("*", "in") and aa[0][1] is not None:
        if (not boxed_elem and p_type is not None and p_type[0] == "ext" and p_type[1]
                and len(p_type[1]) == 1 and p_type[1][0] in _PRIMITIVE_SCALAR_TYPES and not p_type[2]):
            return None
        return aa[0][1]
    return None


def _collect_mvar_witness_constraints(p_type, arg_k, out_map, match_kw=None):
    """递归收集自引用泛型形参（含协变/不变泛型参数嵌套）与实参的见证约束。"""
    if p_type is None or arg_k is None:
        return
    mk = match_kw or {}
    type_supers = mk.get("type_supers")
    type_variances = mk.get("type_variances")
    type_param_names = mk.get("type_param_names")
    project_types = mk.get("project_types")
    if project_types:
        type_supers = {**(type_supers or {}), **(project_types.get("type_supers") or {})}
        type_variances = {**(type_variances or {}), **(project_types.get("type_variances") or {})}
        type_param_names = {**(type_param_names or {}), **(project_types.get("type_param_names") or {})}
    if p_type[0] == "mvar" and _bounds_has_mvar_ref(p_type[1][1], p_type[1][0]):
        out_map.setdefault(p_type[1], []).append((p_type[2], arg_k))
        return
    eff_p = p_type
    eff_a = arg_k
    if project_types:
        p_decl = project_types.get("all_declared", ())
        if eff_p[0] == "ext" and eff_p[1]:
            eb, ea = _ext_split(eff_p[1])
            if eb in p_decl:
                eff_p = ("declared", (eb, ea) if ea else eb, eff_p[2])
        if eff_a[0] == "ext" and eff_a[1]:
            eb, ea = _ext_split(eff_a[1])
            if eb in p_decl:
                eff_a = ("declared", (eb, ea) if ea else eb, eff_a[2])
    if eff_p[0] == "declared" and eff_a[0] == "declared":
        pb, pa = _declared_split(eff_p[1])
        ab, aa = _declared_split(eff_a[1])
        if not pa:
            return
        d_vars = (type_variances or {}).get(pb, ())
        if pb == ab:
            inst_list = (aa,)
        else:
            dec_reach, _ = _reach_declared_supers(ab, aa, type_supers=type_supers, type_param_names=type_param_names)
            inst_list = tuple(dec_reach.get(pb, ()))
        for inst_a in inst_list:
            if len(inst_a) != len(pa):
                continue
            for idx_v, ((pp, pak), (ap, aak)) in enumerate(zip(pa, inst_a)):
                if ap == "*" or aak is None:
                    continue
                dv = d_vars[idx_v] if idx_v < len(d_vars) else ""
                eff_var = pp or dv
                if eff_var == "in":
                    continue
                if pp == ap or (pp in ("out", "") and ap == ""):
                    _collect_mvar_witness_constraints(pak, aak, out_map, match_kw=match_kw)
    elif eff_p[0] == "ext" and eff_p[1] and eff_a[0] == "ext" and eff_a[1]:
        pb, pa = _ext_split(eff_p[1])
        ab, aa = _ext_split(eff_a[1])
        if not pa:
            return
        d_vars = _BUILTIN_TYPE_VARIANCES.get(pb, ())
        if pb == ab or pb in _SINGLE_ARG_COLLECTION_SUPERS.get(ab, ()) or (ab, pb) in _TWO_ARG_COLLECTION_SUPERS:
            if len(pa) == len(aa):
                for idx_v, ((pp, pak), (ap, aak)) in enumerate(zip(pa, aa)):
                    if ap == "*" or aak is None:
                        continue
                    dv = d_vars[idx_v] if idx_v < len(d_vars) else ""
                    eff_var = pp or dv
                    if eff_var == "in":
                        continue
                    if pp == ap or (pp in ("out", "") and ap == ""):
                        _collect_mvar_witness_constraints(pak, aak, out_map, match_kw=match_kw)


def _arg_to_type_key(arg_shape, lit_kind):
    if arg_shape == "type_key":
        return lit_kind
    if arg_shape == "scalar_literal" and lit_kind is not None:
        if lit_kind[0] == "Null":
            return ("ext", ("Nothing",), True)
        dn = _default_scalar_type_name(lit_kind)
        if dn is not None:
            return ("ext", (dn,), False)
    return None


def _matches_sig(call_spec, sig, compat_fn=None, match_kw=None):
    """单个调用点特征是否满足单个可调用签名的有序实参、命名、展开符、已知实参兼容性、vararg、必填形参与显式泛型约束。"""
    if len(call_spec) >= 4:
        paren_args, has_lambda, type_arg_count, exp_targs = call_spec
    else:
        paren_args, has_lambda, type_arg_count = call_spec
        exp_targs = ()
    total_args = len(paren_args) + (1 if has_lambda else 0)
    if type_arg_count > 0 and type_arg_count != sig["type_param_count"]:
        return False
    if exp_targs:
        bounds_ok, sig = _bind_explicit_sig_type_args(sig, exp_targs, compat_fn=compat_fn)
        if not bounds_ok:
            return False
    if sig["max_args"] is not None and total_args > sig["max_args"]:
        return False
    params = sig["params"]
    param_types = sig.get("param_types", ())
    param_has_rec = sig.get("param_fn_has_rec", ())
    boxed_slots = sig.get("_boxed_vararg_slots", ())
    name_to_idx = sig["name_to_idx"]
    filled = set()
    next_pos = 0
    allow_positional = True
    mvar_bound_args = {}
    for arg_name, is_spread, arg_shape, lit_kind in paren_args:
        if arg_name is not None:
            slot = name_to_idx.get(arg_name)
            if slot is None or slot in filled:
                return False
            if slot is not None:
                p_type = param_types[slot] if slot < len(param_types) else None
                p_rec = param_has_rec[slot] if slot < len(param_has_rec) else False
                if is_spread and not params[slot][2]:
                    return False
                if params[slot][2]:
                    if arg_shape in ("scalar_literal", "lambda", "callable_ref"):
                        return False
                    if arg_shape == "type_key" and not _vararg_array_compatible(
                        lit_kind, p_type, compat_fn=compat_fn, boxed_elem=(slot in boxed_slots),
                    ):
                        return False
                    if not exp_targs and arg_shape == "type_key":
                        elem_k = _vararg_array_elem_key(lit_kind, p_type, boxed_elem=(slot in boxed_slots))
                        _collect_mvar_witness_constraints(p_type, elem_k, mvar_bound_args, match_kw=match_kw)
                else:
                    if not _arg_shape_compatible(arg_shape, p_type, lit_kind, compat_fn=compat_fn, param_has_rec=p_rec, match_kw=match_kw):
                        return False
                    if not exp_targs:
                        ak_m = _arg_to_type_key(arg_shape, lit_kind)
                        _collect_mvar_witness_constraints(p_type, ak_m, mvar_bound_args, match_kw=match_kw)
            filled.add(slot)
            if allow_positional and slot == next_pos:
                next_pos += 1
            else:
                allow_positional = False
        else:
            if not allow_positional or next_pos >= len(params):
                return False
            if is_spread and not params[next_pos][2]:
                return False
            p_type = param_types[next_pos] if next_pos < len(param_types) else None
            p_rec = param_has_rec[next_pos] if next_pos < len(param_has_rec) else False
            if params[next_pos][2] and is_spread:
                if arg_shape in ("scalar_literal", "lambda", "callable_ref"):
                    return False
                if arg_shape == "type_key" and not _vararg_array_compatible(
                    lit_kind, p_type, compat_fn=compat_fn, boxed_elem=(next_pos in boxed_slots),
                ):
                    return False
                if not exp_targs and arg_shape == "type_key":
                    elem_k = _vararg_array_elem_key(lit_kind, p_type, boxed_elem=(next_pos in boxed_slots))
                    _collect_mvar_witness_constraints(p_type, elem_k, mvar_bound_args, match_kw=match_kw)
            else:
                if not _arg_shape_compatible(arg_shape, p_type, lit_kind, compat_fn=compat_fn, param_has_rec=p_rec, match_kw=match_kw):
                    return False
                if not is_spread and not exp_targs:
                    ak_m = _arg_to_type_key(arg_shape, lit_kind)
                    _collect_mvar_witness_constraints(p_type, ak_m, mvar_bound_args, match_kw=match_kw)
            filled.add(next_pos)
            if not params[next_pos][2]:
                next_pos += 1
    if has_lambda:
        if not params:
            return False
        last_slot = len(params) - 1
        if last_slot in filled or params[last_slot][2]:
            return False
        last_type = param_types[last_slot] if last_slot < len(param_types) else None
        last_rec = param_has_rec[last_slot] if last_slot < len(param_has_rec) else False
        lambda_info = has_lambda if isinstance(has_lambda, tuple) else None
        if not _slot_accepts_lambda(last_type, lambda_info=lambda_info, has_rec=last_rec, compat_fn=compat_fn, match_kw=match_kw):
            return False
        filled.add(last_slot)
    for idx in range(len(params)):
        _, has_def, is_var = params[idx]
        if not has_def and not is_var and idx not in filled:
            return False
    if mvar_bound_args and not exp_targs:
        mk = match_kw or {}
        cfn = compat_fn if compat_fn is not None else _type_compatible
        for (tp_n, bounds_t), b_items in mvar_bound_args.items():
            if len(b_items) < 2:
                continue
            arg_ks = [ak for _, ak in b_items]
            allow_null = all(rn for rn, _ in b_items)
            any_r_null = any(rn for rn, _ in b_items)
            any_a_null = any(ak[2] for ak in arg_ks)
            w_null = False if allow_null else any_a_null
            cand_lists = [
                _self_ref_witness_candidates(
                    (ak[0], ak[1], False),
                    type_supers=mk.get("type_supers"),
                    type_param_names=mk.get("type_param_names"),
                    project_types=mk.get("project_types"),
                )
                for ak in arg_ks
            ]
            common_set = set(cand_lists[0])
            for cl in cand_lists[1:]:
                common_set &= set(cl)
            w_cands = [(w[0], w[1], w_null) for w in cand_lists[0] if w in common_set]
            lub_w = _compute_common_super_key(
                arg_ks, any_a_null,
                type_supers=mk.get("type_supers"),
                type_param_names=mk.get("type_param_names"),
                type_variances=mk.get("type_variances"),
                project_types=mk.get("project_types"),
            )
            if lub_w is not None:
                lub_norm = (lub_w[0], lub_w[1], w_null)
                if lub_norm not in w_cands:
                    w_cands.append(lub_norm)
            if not any(
                all(cfn(ak, wc) for ak in arg_ks)
                and all(
                    cfn(wc, _subst_mvar_ref((bk[0], bk[1], bk[2] or any_r_null), tp_n, wc))
                    for bk in bounds_t
                    if bk is not None
                )
                for wc in w_cands
            ):
                return False
    if not exp_targs and sig.get("_tp_names"):
        w_tps = {t for t in sig["_tp_names"] if t}
        if w_tps:
            mk = match_kw or {}
            cfn = compat_fn if compat_fn is not None else (lambda a, r: _type_compatible(a, r, **mk))
            m_contra = {}
            m_cov = _extract_from_slots(
                call_spec, sig, _vararg_boxed_slots_for_sig(sig), w_tps,
                match_mvar=True, match_kw=mk, contra_map=m_contra,
            )
            if m_contra:
                cs_fn = lambda ks, hn: _compute_common_super_key(ks, hn, **mk)
                ok_tp, _ = _solve_tp_subst_checked(sig, m_cov, m_contra, cs_fn, cfn, match_kw=mk)
                if not ok_tp:
                    return False
    return True


def _matches_arity(call_spec, sigs, active_receivers=(), type_supers=None, type_variances=None, type_param_names=None, type_param_bounds=None, project_types=None, type_kinds=None, local_pkg=None, local_types=None):
    """调用特征是否命中重载签名列表之一（含显式声明的隐式接收者满足函数值接收者参数）。"""
    if call_spec is None:
        return False
    comp_kw = dict(
        type_supers=type_supers, type_variances=type_variances,
        type_param_names=type_param_names, type_param_bounds=type_param_bounds,
        project_types=project_types, type_kinds=type_kinds,
        local_pkg=local_pkg, local_types=local_types,
    )
    c_fn = lambda a, r: _type_compatible(a, r, **comp_kw)
    for sig in sigs:
        if _matches_sig(call_spec, sig, compat_fn=c_fn, match_kw=comp_kw):
            return True
        rec_type = sig.get("receiver_type")
        if rec_type is not None and sig.get("without_receiver_sig") is not None:
            if any(c_fn(act_rec, rec_type) for act_rec in active_receivers):
                if _matches_sig(call_spec, sig["without_receiver_sig"], compat_fn=c_fn, match_kw=comp_kw):
                    return True
    return False


_BUILTIN_TYPE_VARIANCES = {
    "List": ("out",),
    "Collection": ("out",),
    "Iterable": ("out",),
    "Set": ("out",),
    "Sequence": ("out",),
    "Iterator": ("out",),
    "MutableIterator": ("out",),
    "ListIterator": ("out",),
    "MutableListIterator": ("",),
    "Lazy": ("out",),
    "Result": ("out",),
    "Comparable": ("in",),
    "Map": ("", "out"),
    "Map.Entry": ("out", "out"),
    "Entry": ("out", "out"),
    "Pair": ("out", "out"),
    "Triple": ("out", "out", "out"),
    "MutableList": ("",),
    "MutableSet": ("",),
    "MutableCollection": ("",),
    "MutableIterable": ("",),
    "MutableMap": ("", ""),
    "MutableMap.MutableEntry": ("", ""),
    "Array": ("",),
    "ArrayList": ("",),
    "LinkedList": ("",),
    "ArrayDeque": ("",),
    "HashSet": ("",),
    "LinkedHashSet": ("",),
    "HashMap": ("", ""),
    "LinkedHashMap": ("", ""),
    "java.util.ArrayList": ("",),
    "java.util.LinkedList": ("",),
    "java.util.ArrayDeque": ("",),
    "java.util.Deque": ("",),
    "java.util.Queue": ("",),
    "Deque": ("",),
    "Queue": ("",),
    "java.util.HashSet": ("",),
    "java.util.LinkedHashSet": ("",),
    "java.util.TreeSet": ("",),
    "java.util.HashMap": ("", ""),
    "java.util.LinkedHashMap": ("", ""),
    "java.util.TreeMap": ("", ""),
}
_SINGLE_ARG_COLLECTION_SUPERS = {
    "ArrayList": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "LinkedList": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "ArrayDeque": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "HashSet": frozenset({"MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "LinkedHashSet": frozenset({"HashSet", "MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.ArrayList": frozenset({"MutableList", "List", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.LinkedList": frozenset({"MutableList", "List", "java.util.Deque", "java.util.Queue", "Deque", "Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.ArrayDeque": frozenset({"java.util.Deque", "java.util.Queue", "Deque", "Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.Deque": frozenset({"java.util.Queue", "Deque", "Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.Queue": frozenset({"Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "Deque": frozenset({"Queue", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "Queue": frozenset({"MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.HashSet": frozenset({"MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.LinkedHashSet": frozenset({"HashSet", "MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "java.util.TreeSet": frozenset({"MutableSet", "Set", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "MutableList": frozenset({"List", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "List": frozenset({"Collection", "Iterable"}),
    "MutableSet": frozenset({"Set", "MutableCollection", "Collection", "MutableIterable", "Iterable"}),
    "Set": frozenset({"Collection", "Iterable"}),
    "MutableCollection": frozenset({"Collection", "MutableIterable", "Iterable"}),
    "Collection": frozenset({"Iterable"}),
    "MutableIterable": frozenset({"Iterable"}),
    "MutableIterator": frozenset({"Iterator"}),
    "MutableListIterator": frozenset({"ListIterator", "MutableIterator", "Iterator"}),
    "ListIterator": frozenset({"Iterator"}),
}
_TWO_ARG_COLLECTION_SUPERS = {
    ("MutableMap", "Map"),
    ("HashMap", "MutableMap"),
    ("HashMap", "Map"),
    ("LinkedHashMap", "HashMap"),
    ("LinkedHashMap", "MutableMap"),
    ("LinkedHashMap", "Map"),
    ("java.util.HashMap", "MutableMap"),
    ("java.util.HashMap", "Map"),
    ("java.util.LinkedHashMap", "HashMap"),
    ("java.util.LinkedHashMap", "MutableMap"),
    ("java.util.LinkedHashMap", "Map"),
    ("java.util.TreeMap", "MutableMap"),
    ("java.util.TreeMap", "Map"),
    ("MutableMap.MutableEntry", "Map.Entry"),
}


def _parts_split_commas(parts):
    slices = []
    p = b = a = 0
    seg_start = 0
    for idx, tk in enumerate(parts):
        if tk == "(":
            p += 1
        elif tk == ")" and p > 0:
            p -= 1
        elif tk == "[":
            b += 1
        elif tk == "]" and b > 0:
            b -= 1
        elif tk == "<":
            a += 1
        elif tk == ">" and a > 0:
            a -= 1
        elif tk == "," and p == 0 and b == 0 and a == 0:
            if seg_start < idx:
                slices.append(parts[seg_start:idx])
            seg_start = idx + 1
    if seg_start < len(parts):
        slices.append(parts[seg_start:])
    return slices


def _parts_find_gt(parts, lt_idx):
    depth = 1
    pos = lt_idx + 1
    while pos < len(parts):
        if parts[pos] == "<":
            depth += 1
        elif parts[pos] == ">":
            depth -= 1
            if depth == 0:
                return pos + 1
        pos += 1
    return len(parts)


def _parts_find_rp(parts, lp_idx):
    depth = 1
    pos = lp_idx + 1
    while pos < len(parts):
        if parts[pos] == "(":
            depth += 1
        elif parts[pos] == ")":
            depth -= 1
            if depth == 0:
                return pos + 1
        pos += 1
    return len(parts)


def _parts_has_top_arrow(parts):
    p = b = a = 0
    for tk in parts:
        if tk == "(":
            p += 1
        elif tk == ")" and p > 0:
            p -= 1
        elif tk == "[":
            b += 1
        elif tk == "]" and b > 0:
            b -= 1
        elif tk == "<":
            a += 1
        elif tk == ">" and a > 0:
            a -= 1
        elif tk == "->" and p == 0 and b == 0 and a == 0:
            return True
    return False


def _qualify_env(env, pkg_parts, all_types_set):
    if not env:
        return {}
    if not pkg_parts:
        return dict(env)
    pkg_pfx = ".".join(pkg_parts)
    return {k: _qualify_declared_key(v, pkg_pfx, all_types_set) for k, v in env.items()}


def _resolve_parts_key(parts, container_names=(), all_types_set=(), package_parts=(), typealiases=None, imported_aliases=None, _type_env=None, tokens=None, alias_defs=None, _visited_aliases=(), project_types=None, star_imports=()):
    if not parts:
        return None
    nullable = False
    while parts:
        if len(parts) > 2 and parts[0] == "(" and _parts_find_rp(parts, 0) == len(parts):
            parts = parts[1:-1]
            continue
        if parts[-1] == "?":
            if len(parts) > 2 and parts[0] == "(" and _parts_find_rp(parts, 0) == len(parts) - 1:
                nullable = True
                parts = parts[1:-2]
                continue
            if not _parts_has_top_arrow(parts):
                nullable = True
                parts = parts[:-1]
                continue
        break
    if not parts:
        return None
    core = parts
    rec_kw = dict(
        imported_aliases=imported_aliases, _type_env=_type_env,
        tokens=tokens, alias_defs=alias_defs, _visited_aliases=_visited_aliases, project_types=project_types,
        star_imports=star_imports,
    )
    if _parts_has_top_arrow(core):
        p = b = a = 0
        arrow_idx = None
        for idx, tk in enumerate(core):
            if tk == "(":
                p += 1
            elif tk == ")" and p > 0:
                p -= 1
            elif tk == "[":
                b += 1
            elif tk == "]" and b > 0:
                b -= 1
            elif tk == "<":
                a += 1
            elif tk == ">" and a > 0:
                a -= 1
            elif tk == "->" and p == 0 and b == 0 and a == 0:
                arrow_idx = idx
                break
        if arrow_idx is not None and 0 < arrow_idx < len(core) - 1:
            lhs = core[:arrow_idx]
            is_suspend = False
            while lhs and lhs[0] == "suspend":
                is_suspend = True
                lhs = lhs[1:]
            param_keys = []
            parsed_lhs = False
            if lhs and lhs[-1] == ")":
                d = 0
                open_p = None
                for pos in range(len(lhs) - 1, -1, -1):
                    if lhs[pos] == ")":
                        d += 1
                    elif lhs[pos] == "(":
                        d -= 1
                        if d == 0:
                            open_p = pos
                            break
                if open_p is not None:
                    if open_p == 0:
                        parsed_lhs = True
                    elif open_p >= 2 and lhs[open_p - 1] == ".":
                        rec_key = _resolve_parts_key(
                            lhs[:open_p - 1], container_names, all_types_set, package_parts, typealiases, **rec_kw,
                        )
                        param_keys.append(rec_key)
                        parsed_lhs = True
                    if parsed_lhs:
                        for p_slice in _parts_split_commas(lhs[open_p + 1:-1]):
                            if len(p_slice) >= 2 and is_identifier(p_slice[0]) and p_slice[1] == ":" and not (len(p_slice) >= 3 and p_slice[2] == ":"):
                                p_slice = p_slice[2:]
                            param_keys.append(_resolve_parts_key(
                                p_slice, container_names, all_types_set, package_parts, typealiases, **rec_kw,
                            ))
            if parsed_lhs:
                ret_key = _resolve_parts_key(
                    core[arrow_idx + 1:], container_names, all_types_set, package_parts, typealiases, **rec_kw,
                )
                return ("suspend_fn" if is_suspend else "fn", (tuple(param_keys), ret_key), nullable)
        return ("fn", core, nullable)
    if len(core) == 1 and _type_env and core[0] in _type_env:
        repl = _type_env[core[0]]
        if repl is not None:
            return (repl[0], repl[1], nullable or repl[2])
    gen_idx = core.index("<") if "<" in core else len(core)
    gt_end = _parts_find_gt(core, gen_idx) if gen_idx < len(core) else len(core)
    if gt_end != len(core):
        return ("ext", core, nullable)
    head_toks = core[:gen_idx]
    gen_toks = core[gen_idx:]
    resolved_args = ()
    if len(gen_toks) >= 2 and gen_toks[0] == "<" and gen_toks[-1] == ">":
        arg_list = []
        for arg_parts in _parts_split_commas(gen_toks[1:-1]):
            if arg_parts == ("*",):
                arg_list.append(("*", None))
            elif len(arg_parts) > 1 and arg_parts[0] in ("in", "out"):
                arg_key = _resolve_parts_key(arg_parts[1:], container_names, all_types_set, package_parts, typealiases, **rec_kw)
                arg_list.append((arg_parts[0], arg_key))
            else:
                arg_key = _resolve_parts_key(arg_parts, container_names, all_types_set, package_parts, typealiases, **rec_kw)
                arg_list.append(("", arg_key))
        resolved_args = tuple(arg_list)

    def _finish_local(resolved):
        hops = 0
        while typealiases and resolved in typealiases and hops < 4:
            alias_t = typealiases[resolved]
            hops += 1
            if alias_t is not None and not resolved_args:
                return (alias_t[0], alias_t[1], nullable or alias_t[2])
            break
        if (tokens is not None and alias_defs and resolved in alias_defs
                and resolved not in _visited_aliases and len(resolved_args) == len(alias_defs[resolved][3])):
            ta_s, ta_e, ta_cnames, ta_params = alias_defs[resolved]
            new_env = dict(_type_env) if _type_env else {}
            for tp_name, (a_proj, a_key) in zip(ta_params, resolved_args):
                if tp_name and a_proj == "" and a_key is not None:
                    new_env[tp_name] = a_key
            res = _resolve_type_key(
                tokens, ta_s, ta_e, ta_cnames, all_types_set, package_parts, typealiases,
                imported_aliases=imported_aliases, _type_env=new_env or None,
                alias_defs=alias_defs, _visited_aliases=(*_visited_aliases, resolved),
                project_types=project_types, star_imports=star_imports,
            )
            if res is not None:
                return (res[0], res[1], nullable or res[2])
        if resolved_args:
            return ("declared", (resolved, resolved_args), nullable)
        return ("declared", resolved, nullable)

    dot_parts = tuple(t for t in head_toks if t != ".")
    if len(dot_parts) * 2 - 1 == len(head_toks) and dot_parts:
        if package_parts and len(dot_parts) > len(package_parts) and dot_parts[:len(package_parts)] == package_parts:
            dot_parts = dot_parts[len(package_parts):]
        rel = ".".join(dot_parts)
        for k in range(len(container_names), 0, -1):
            cand = ".".join((*container_names[:k], rel))
            if cand in all_types_set:
                return _finish_local(cand)
        if imported_aliases and dot_parts[0] in imported_aliases:
            expanded = (*imported_aliases[dot_parts[0]], *dot_parts[1:])
            if package_parts and len(expanded) > len(package_parts) and expanded[:len(package_parts)] == package_parts:
                exp_rel = ".".join(expanded[len(package_parts):])
                if exp_rel in all_types_set:
                    return _finish_local(exp_rel)
            dot_parts = expanded
        elif rel in all_types_set:
            return _finish_local(rel)
        if dot_parts in _STDLIB_NESTED_TYPE_MAP:
            nested_std = _STDLIB_NESTED_TYPE_MAP[dot_parts]
            if resolved_args:
                return ("ext", (nested_std, "<", resolved_args), nullable)
            return ("ext", (nested_std,), nullable)
        for pref in _STDLIB_PREFIXES:
            if len(dot_parts) == len(pref) + 1 and dot_parts[:len(pref)] == pref and not dot_parts[-1].islower():
                if resolved_args:
                    return ("ext", (dot_parts[-1], "<", resolved_args), nullable)
                return ("ext", (dot_parts[-1],), nullable)
        if len(dot_parts) > 1 or (project_types and (package_parts or star_imports)):
            fqns_to_try = []
            if len(dot_parts) > 1 or (imported_aliases and dot_parts[0] in imported_aliases):
                fqns_to_try.append(".".join(dot_parts))
            elif package_parts:
                fqns_to_try.append(f"{'.'.join(package_parts)}.{rel}")
            if star_imports and not (imported_aliases and dot_parts[0] in imported_aliases) and not (len(dot_parts) == 1 and rel in _KOTLIN_BUILTIN_SHORT_NAMES):
                for spkg in sorted(star_imports):
                    sfqn = f"{spkg}.{rel}"
                    if sfqn not in fqns_to_try:
                        fqns_to_try.append(sfqn)
            all_decl = project_types.get("all_declared", ()) if project_types else ()
            for fqn in fqns_to_try:
                if fqn in all_decl:
                    proj_alias_defs = project_types.get("alias_defs", {})
                    if (fqn in proj_alias_defs and fqn not in _visited_aliases):
                        pa_tokens, ta_s, ta_e, ta_cnames, ta_params, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star = proj_alias_defs[fqn]
                        if len(resolved_args) == len(ta_params):
                            new_env = {}
                            pkg_pfx_cur = ".".join(package_parts) if package_parts else ""
                            for tp_name, (a_proj, a_key) in zip(ta_params, resolved_args):
                                if tp_name and a_proj == "" and a_key is not None:
                                    new_env[tp_name] = _qualify_declared_key(a_key, pkg_pfx_cur, all_types_set) if pkg_pfx_cur else a_key
                            res = _resolve_type_key(
                                pa_tokens, ta_s, ta_e, ta_cnames, ta_all_ts, ta_pkg_p, ta_res_al,
                                imported_aliases=ta_imp_al, _type_env=new_env or None,
                                alias_defs=None, _visited_aliases=(*_visited_aliases, fqn),
                                project_types=project_types, star_imports=ta_star,
                            )
                            if res is not None:
                                if ta_pkg_p:
                                    res = _qualify_declared_key(res, ".".join(ta_pkg_p), ta_all_ts)
                                return (res[0], res[1], nullable or res[2])
                    if resolved_args:
                        return ("declared", (fqn, resolved_args), nullable)
                    return ("declared", fqn, nullable)
            if len(dot_parts) > 1:
                fqn = ".".join(dot_parts)
                if resolved_args:
                    return ("ext", (fqn, "<", resolved_args), nullable)
                return ("ext", (fqn,), nullable)
    if resolved_args and len(head_toks) == 1:
        return ("ext", (head_toks[0], "<", resolved_args), nullable)
    return ("ext", core, nullable)


def _resolve_type_key(tokens, type_start, end_pos, container_names=(), all_types_set=(), package_parts=(), typealiases=None, imported_aliases=None, _type_env=None, alias_defs=None, _visited_aliases=(), project_types=None, star_imports=()):
    """将类型区间解析为规范键 ('declared'|'ext'|'fn'|'suspend_fn', 值, 是否可空)，区分同名嵌套类、泛型实参与 kotlin.*。"""
    parts = _normalize_type_key(tokens, type_start, end_pos)
    return _resolve_parts_key(
        parts, container_names, all_types_set, package_parts, typealiases,
        imported_aliases=imported_aliases, _type_env=_type_env,
        tokens=tokens, alias_defs=alias_defs, _visited_aliases=_visited_aliases, project_types=project_types,
        star_imports=star_imports,
    )


def _subst_type_key(key, subst):
    if key is None or not subst:
        return key
    kind, val, nullable = key
    if kind in ("fn", "suspend_fn") and isinstance(val, tuple) and len(val) == 2 and isinstance(val[0], tuple):
        p_keys, r_key = val
        return (kind, (tuple(_subst_type_key(pk, subst) for pk in p_keys), _subst_type_key(r_key, subst)), nullable)
    if kind == "ext":
        base, args = _ext_split(val)
        if not args and base in subst:
            proj, repl = subst[base]
            if proj == "*" or repl is None:
                return None
            return (repl[0], repl[1], repl[2] or nullable)
        if args:
            new_args = []
            for p, ak in args:
                if p == "*":
                    new_args.append(("*", None))
                else:
                    sk = _subst_type_key(ak, subst)
                    new_args.append((p, sk))
            return ("ext", (base, "<", tuple(new_args)), nullable)
        return key
    if kind == "mvar_ref":
        return key
    if kind == "mvar":
        tp_n, bounds_tuple = val
        sub_inner = {k: v for k, v in subst.items() if k != tp_n}
        if not sub_inner:
            return key
        return ("mvar", (tp_n, tuple(_subst_type_key(bk, sub_inner) for bk in bounds_tuple)), nullable)
    if kind in ("captured_out", "captured_in"):
        return _wrap_captured_key(kind, _subst_type_key(val, subst), nullable)
    if kind == "intersection":
        return ("intersection", tuple(_subst_type_key(bk, subst) for bk in val), nullable)
    if kind == "declared":
        base, args = _declared_split(val)
        if args:
            new_args = tuple(
                ("*", None) if p == "*" else (p, _subst_type_key(ak, subst))
                for p, ak in args
            )
            return ("declared", (base, new_args), nullable)
    return key


def _reach_declared_supers(start_name, start_args=(), type_supers=None, type_param_names=None):
    dec_reach = {}
    ext_hits = {}
    seen_states = set()
    queue = [(start_name, start_args)]
    steps = 0
    while queue and steps < 64:
        steps += 1
        cur, cur_args = queue.pop()
        state = (cur, cur_args)
        if state in seen_states:
            continue
        seen_states.add(state)
        dec_reach.setdefault(cur, set()).add(cur_args)
        tp_names = (type_param_names or {}).get(cur, ())
        subst = {
            tp_names[idx]: cur_args[idx]
            for idx in range(min(len(tp_names), len(cur_args)))
        } if cur_args and tp_names else {}
        for sup in (type_supers or {}).get(cur, ()):
            sub_sup = _subst_type_key(sup, subst)
            if sub_sup is None:
                continue
            s_kind, s_val, _ = sub_sup
            if s_kind == "declared":
                s_base, s_args = _declared_split(s_val)
                if (s_base, s_args) not in seen_states:
                    queue.append((s_base, s_args))
            elif s_kind == "ext" and s_val:
                e_base, e_args = _ext_split(s_val)
                ext_hits.setdefault(e_base, set()).add(e_args)
    return dec_reach, ext_hits


def _minimal_declaring_classes(matched_cnames, type_supers=None, type_param_names=None):
    """过滤被后代声明覆盖的祖先类，只保留继承链中最具体的声明类集合。"""
    if len(matched_cnames) <= 1:
        return matched_cnames
    c_set = set(matched_cnames)
    anc_cache = {
        c: _reach_declared_supers(c, (), type_supers=type_supers, type_param_names=type_param_names)[0]
        for c in c_set
    }
    return {
        c for c in c_set
        if not any(other != c and c in anc_cache[other] for other in c_set)
    }


def _mvar_bound_candidates(eff_k):
    if eff_k is None or eff_k[0] != "mvar":
        return ()
    return tuple(
        (bk[0], bk[1], eff_k[2] or bk[2])
        for bk in eff_k[1][1]
        if bk is not None and bk[0] != "mvar_ref"
    )


def _resolve_chained_receiver_key(tokens, lo, hi, walk_prop_fn, ctor_fn, call_ret_fn, expr_ident_fn=None, _depth=0):
    """解析调用返回值 / 括号表达式 / 变量属性链后接 .prop 属性链的成员接收者类型键。"""
    if lo >= hi or _depth >= 8:
        return None
    if tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == hi:
        return _resolve_chained_receiver_key(
            tokens, lo + 1, hi - 1, walk_prop_fn, ctor_fn, call_ret_fn, expr_ident_fn=expr_ident_fn, _depth=_depth + 1,
        )
    prop_indices = []
    cur_hi = hi
    while (cur_hi - 2 >= lo and is_identifier(tokens[cur_hi - 1][0])
           and tokens[cur_hi - 1][0] not in KOTLIN_HARD_KEYWORDS and tokens[cur_hi - 2][0] == "."):
        prop_indices.append(cur_hi - 1)
        cur_hi -= 2
    if cur_hi <= lo:
        return None
    base_k = None
    if tokens[cur_hi - 1][0] == ")":
        if prop_indices and tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == cur_hi:
            base_k = _resolve_chained_receiver_key(
                tokens, lo + 1, cur_hi - 1, walk_prop_fn, ctor_fn, call_ret_fn, expr_ident_fn=expr_ident_fn, _depth=_depth + 1,
            )
        if base_k is None:
            base_k = ctor_fn(lo, cur_hi)
        if base_k is None:
            base_k = call_ret_fn(lo, cur_hi)
    elif expr_ident_fn is not None:
        base_k = expr_ident_fn(lo, cur_hi)
    if base_k is None:
        return None
    if prop_indices:
        return walk_prop_fn(base_k, tuple(reversed(prop_indices)))
    return base_k


def _find_chain_expr_start(tokens, limit_lo, hi, paren_open_at_close, type_args_start_by_end):
    """从接收者右端 hi 逆向扫描后缀链，返回当前表达式起点索引。"""
    pos = hi
    while pos > limit_lo:
        if pos - 2 >= limit_lo and tokens[pos - 1][0] == "!" and tokens[pos - 2][0] == "!":
            pos -= 2
            continue
        tk = tokens[pos - 1][0]
        if tk == ")" and (pos - 1) in paren_open_at_close:
            open_p = paren_open_at_close[pos - 1]
            if open_p < limit_lo:
                break
            if open_p > limit_lo and tokens[open_p - 1][0] == ">" and (open_p - 1) in type_args_start_by_end:
                t_start = type_args_start_by_end[open_p - 1]
                if t_start >= limit_lo:
                    pos = t_start
                    continue
            if open_p > limit_lo and (
                tokens[open_p - 1][0] == ")"
                or (is_identifier(tokens[open_p - 1][0]) and tokens[open_p - 1][0] not in KOTLIN_HARD_KEYWORDS)
            ):
                pos = open_p
                continue
            return open_p
        if is_identifier(tk) and (tk not in KOTLIN_HARD_KEYWORDS or tk in ("this", "super")):
            if pos - 2 >= limit_lo and tokens[pos - 2][0] == ".":
                if pos - 3 >= limit_lo and tokens[pos - 3][0] == "?":
                    pos -= 3
                else:
                    pos -= 2
                continue
            return pos - 1
        if tk in ("<literal>", "true", "false") or (tk and tk[0].isdigit()):
            return pos - 1
        break
    return pos


def _local_static_receiver_hidden(l_canon, qb, decls, local_canon_by_name, all_braces):
    if l_canon in decls.private_companions and l_canon not in all_braces and decls.companion_owner.get(l_canon) not in all_braces:
        return True
    if qb in decls.private_class_canons and "." in qb:
        enc_b = local_canon_by_name.get(qb.rsplit(".", 1)[0])
        if enc_b is not None and enc_b not in all_braces:
            return True
    return False


def _resolve_member_prop_key(
    recv_k, prop_name, decls, project_types, local_canon_by_name,
    type_supers=None, type_param_names=None, all_braces=(), inst_ancestors=None,
    record_dep=None, _visited=(),
):
    """沿着成员属性与父类实例化链路，把接收者类型 recv_k 上的 prop_name 解析为最具体可见成员值类型键。"""
    if recv_k is None:
        return None
    eff_k = recv_k
    if eff_k[0] == "ext" and eff_k[1] and project_types:
        eb, ea = _ext_split(eff_k[1])
        if eb in project_types.get("all_declared", ()):
            eff_k = ("declared", (eb, ea) if ea else eb, eff_k[2])
    if eff_k[0] == "mvar" and eff_k not in _visited:
        next_vis = (*_visited, eff_k)
        for bk in _mvar_bound_candidates(eff_k):
            hit = _resolve_member_prop_key(
                bk, prop_name, decls, project_types, local_canon_by_name,
                type_supers=type_supers, type_param_names=type_param_names,
                all_braces=all_braces, inst_ancestors=inst_ancestors,
                record_dep=record_dep, _visited=next_vis,
            )
            if hit is not None:
                return hit
        return None
    if eff_k[0] != "declared":
        return None
    d_base, d_args = _declared_split(eff_k[1])
    m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
    m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
    dec_reach, _ = _reach_declared_supers(d_base, d_args, type_supers=m_supers, type_param_names=m_pnames)
    inst_anc = inst_ancestors or {}
    prop_hits = []
    for cname in sorted(dec_reach):
        inst_set = dec_reach[cname]
        inst_args = next(iter(sorted(inst_set, key=repr)), ()) if inst_set else ()
        c_pnames = m_pnames.get(cname, ())
        b_idx = local_canon_by_name.get(cname)
        in_owner = b_idx is not None and b_idx in all_braces
        prot_ok = in_owner or any(cname in ancs and act_c in dec_reach for act_c, ancs in inst_anc.items())
        vm_t = None
        dep_slot = None
        if b_idx is not None:
            val_vis = in_owner or (
                prop_name not in decls.private_value_members.get(b_idx, ())
                and (prot_ok or prop_name not in decls.protected_value_members.get(b_idx, ()))
            )
            if val_vis:
                if prop_name in decls.value_member_names.get(b_idx, ()):
                    dep_slot = ("val", id(decls.value_member_types), b_idx, prop_name)
                vm_t = decls.value_member_types.get(b_idx, {}).get(prop_name)
        elif project_types:
            if prot_ok or prop_name not in project_types.get("protected_value_members", {}).get(cname, ()):
                dep_slot = project_types.get("value_member_slots", {}).get(cname, {}).get(prop_name)
                vm_t = project_types.get("value_member_types", {}).get(cname, {}).get(prop_name)
        if record_dep is not None and dep_slot is not None:
            record_dep(dep_slot)
        if vm_t is not None:
            if c_pnames and inst_args:
                vm_t = _subst_type_key(vm_t, {p_n: ak for p_n, ak in zip(c_pnames, inst_args) if p_n})
            prop_hits.append((cname, vm_t))
    if not prop_hits:
        return None
    min_c = _minimal_declaring_classes(
        {c for c, _ in prop_hits}, type_supers=m_supers, type_param_names=m_pnames,
    )
    cand_hits = [(c, t) for c, t in prop_hits if c in min_c]
    if len(cand_hits) == 1:
        return cand_hits[0][1]
    best_c, best_t = cand_hits[0]
    for cname, vm_t in cand_hits[1:]:
        if _type_compatible(vm_t, best_t, type_supers=m_supers, type_param_names=m_pnames, project_types=project_types) and not _type_compatible(
            best_t, vm_t, type_supers=m_supers, type_param_names=m_pnames, project_types=project_types,
        ):
            best_c, best_t = cname, vm_t
    return best_t


def _walk_member_prop_chain(
    head_k, tokens, prop_indices, decls, project_types, local_canon_by_name,
    type_supers=None, type_param_names=None, all_braces=(), inst_ancestors=None,
    record_dep=None,
):
    cur_k = head_k
    for p_idx in prop_indices:
        if cur_k is None:
            return None
        cur_k = _resolve_member_prop_key(
            cur_k, name(tokens[p_idx][0]), decls, project_types, local_canon_by_name,
            type_supers=type_supers, type_param_names=type_param_names,
            all_braces=all_braces, inst_ancestors=inst_ancestors, record_dep=record_dep,
        )
    return cur_k


def _sig_override_group_key(sig):
    """按方法级泛型形参位置与归一化约束生成重写分组键（忽略类型形参拼写差异）。"""
    tp_names = sig.get("_tp_names", ())
    tp_mvars = sig.get("_tp_mvars", ())
    tp_pos = {tn: idx for idx, tn in enumerate(tp_names) if tn}

    def _norm_tp_key(t_k):
        if t_k is None:
            return t_k
        tk, tv, tnul = t_k
        if tk == "mvar":
            tp_n, _ = tv
            if tp_n in tp_pos:
                return ("__mtp", tp_pos[tp_n], tnul)
            return t_k
        if tk == "mvar_ref":
            if tv in tp_pos:
                return ("__mtp", tp_pos[tv], tnul)
            return t_k
        if tk in ("fn", "suspend_fn") and isinstance(tv, tuple) and len(tv) == 2 and isinstance(tv[0], tuple):
            return (tk, (tuple(_norm_tp_key(pk) for pk in tv[0]), _norm_tp_key(tv[1])), tnul)
        if tk == "declared":
            db, da = _declared_split(tv)
            if da:
                return ("declared", (db, tuple((p, _norm_tp_key(ak)) for p, ak in da)), tnul)
            return t_k
        if tk == "ext" and tv:
            eb, ea = _ext_split(tv)
            if ea:
                return ("ext", (eb, "<", tuple((p, _norm_tp_key(ak)) for p, ak in ea)), tnul)
            if len(tv) == 1 and tv[0] in tp_pos:
                return ("__mtp", tp_pos[tv[0]], tnul)
            return t_k
        if tk == "intersection":
            return ("intersection", tuple(sorted({_norm_tp_key(bk) for bk in tv if bk is not None}, key=repr)), tnul)
        return t_k

    norm_bounds = []
    for idx in range(len(tp_names)):
        mv = tp_mvars[idx] if idx < len(tp_mvars) else None
        if mv is not None and mv[0] == "mvar":
            norm_bounds.append(tuple(sorted({_norm_tp_key(bk) for bk in mv[1][1] if bk is not None}, key=repr)))
        else:
            norm_bounds.append(())
    return (
        bool(sig.get("_is_suspend")),
        tuple(norm_bounds),
        tuple(p[2] for p in sig["params"]),
        tuple(_norm_tp_key(pt) for pt in sig.get("param_types", ())),
        _norm_tp_key(sig.get("receiver_type")),
    )


def _merge_override_defaults(winners, grp, extra_anc_sigs=()):
    """将同组父声明上的默认参数位与重算后的 min_args 并入最小声明类签名。"""
    if not winners or (len(grp) <= 1 and not extra_anc_sigs):
        return winners
    def_bits = None
    for s in (*(ms for _, ms in grp), *extra_anc_sigs):
        ps = s.get("params")
        if not ps:
            continue
        if def_bits is None:
            def_bits = [hd for _, hd, _ in ps]
        else:
            for idx_d in range(min(len(def_bits), len(ps))):
                if ps[idx_d][1]:
                    def_bits[idx_d] = True
    if not def_bits or not any(def_bits):
        return winners
    out = []
    for ws in winners:
        wps = ws.get("params", ())
        if any(def_bits[i] and not wps[i][1] for i in range(min(len(def_bits), len(wps)))):
            new_ps = tuple(
                (pn, hd or (i < len(def_bits) and def_bits[i]), iv)
                for i, (pn, hd, iv) in enumerate(wps)
            )
            merged = dict(ws)
            merged["params"] = new_ps
            merged["min_args"] = sum(1 for _, hd, iv in new_ps if not hd and not iv)
            if "_src_sig_id" not in merged:
                merged["_src_sig_id"] = _sig_identity(ws)
            out.append(merged)
        else:
            out.append(ws)
    return out


def _lookup_declared_member_sigs(
    recv_k, member_name, decls, project_types, local_canon_by_name,
    type_supers=None, type_param_names=None, all_braces=(), inst_ancestors=None, classify_fn=None,
    record_dep=None, _visited=(),
):
    """查找声明类型 recv_k（含泛型实例化与继承链）的可见成员函数与可调用成员属性签名。"""
    if recv_k is None:
        return (), ()
    eff_k = recv_k
    if eff_k[0] == "ext" and eff_k[1] and project_types:
        eb, ea = _ext_split(eff_k[1])
        if eb in project_types.get("all_declared", ()):
            eff_k = ("declared", (eb, ea) if ea else eb, eff_k[2])
    if eff_k[0] == "mvar" and not eff_k[2] and eff_k not in _visited:
        next_vis = (*_visited, eff_k)
        f_agg, v_agg = [], []
        for bk in _mvar_bound_candidates(eff_k):
            bf, bv = _lookup_declared_member_sigs(
                bk, member_name, decls, project_types, local_canon_by_name,
                type_supers=type_supers, type_param_names=type_param_names,
                all_braces=all_braces, inst_ancestors=inst_ancestors, classify_fn=classify_fn,
                record_dep=record_dep, _visited=next_vis,
            )
            f_agg.extend(bf)
            v_agg.extend(bv)
        return f_agg, v_agg
    if eff_k[0] != "declared":
        return (), ()
    d_base, d_args = _declared_split(eff_k[1])
    m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
    m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
    dec_reach, _ = _reach_declared_supers(d_base, d_args, type_supers=m_supers, type_param_names=m_pnames)
    inst_anc = inst_ancestors or {}
    fun_hits = []
    prot_fun_ancs = {}
    val_hits = []
    cf_bind = classify_fn if classify_fn is not None else (
        lambda tk, has_receiver=False, src_val_slot=None: (((dict(s, _src_val_slot=src_val_slot) if src_val_slot is not None else s) for s in ((_sig_from_fn_key(tk, has_receiver=has_receiver),) if _sig_from_fn_key(tk, has_receiver=has_receiver) is not None else ())), False)
    )
    for cname, inst_set in sorted(dec_reach.items()):
        inst_args = next(iter(sorted(inst_set, key=repr)), ()) if inst_set else ()
        c_pnames = m_pnames.get(cname, ())
        subst = {p_n: ak for p_n, ak in zip(c_pnames, inst_args) if p_n} if (c_pnames and inst_args) else None
        b_idx = local_canon_by_name.get(cname)
        in_owner = b_idx is not None and b_idx in all_braces
        prot_ok = in_owner or any(cname in ancs and act_c in dec_reach for act_c, ancs in inst_anc.items())
        if b_idx is not None:
            for ms in decls.member_fun_specs.get(b_idx, {}).get(member_name, ()):
                if ms.get("_is_private") and not in_owner:
                    continue
                sub_ms = _subst_sig_with_map(ms, subst) if subst else ms
                if sub_ms is None:
                    continue
                if ms.get("_is_protected") and not prot_ok:
                    prot_fun_ancs.setdefault(_sig_override_group_key(sub_ms), []).append(sub_ms)
                    continue
                fun_hits.append((cname, sub_ms))
            val_vis = in_owner or (
                member_name not in decls.private_value_members.get(b_idx, ())
                and (prot_ok or member_name not in decls.protected_value_members.get(b_idx, ()))
            )
            if val_vis:
                v_slot = ("val", id(decls.value_member_types), b_idx, member_name)
                if record_dep is not None and member_name in decls.value_member_names.get(b_idx, ()):
                    record_dep(v_slot)
                vm_t = decls.value_member_types.get(b_idx, {}).get(member_name)
                if vm_t is not None:
                    vm_sigs, _ = cf_bind(
                        vm_t, has_receiver=(member_name in decls.value_member_has_rec.get(b_idx, ())),
                        src_val_slot=v_slot,
                    )
                    sub_vs_list = []
                    for vs in (vm_sigs or ()):
                        sub_vs = _subst_sig_with_map(vs, subst) if subst else vs
                        if sub_vs is not None:
                            sub_vs_list.append(sub_vs)
                    if sub_vs_list:
                        val_hits.append((cname, sub_vs_list))
        elif project_types:
            for ms in project_types.get("member_fun_sigs", {}).get(cname, {}).get(member_name, ()):
                sub_ms = _subst_sig_with_map(ms, subst) if subst else ms
                if sub_ms is None:
                    continue
                if ms.get("_is_protected") and not prot_ok:
                    prot_fun_ancs.setdefault(_sig_override_group_key(sub_ms), []).append(sub_ms)
                    continue
                fun_hits.append((cname, sub_ms))
            if prot_ok or member_name not in project_types.get("protected_value_members", {}).get(cname, ()):
                v_slot = project_types.get("value_member_slots", {}).get(cname, {}).get(member_name)
                if record_dep is not None and v_slot is not None:
                    record_dep(v_slot)
                vm_t = project_types.get("value_member_types", {}).get(cname, {}).get(member_name)
                if vm_t is not None:
                    vm_sigs, _ = cf_bind(
                        vm_t, has_receiver=(member_name in project_types.get("value_member_has_rec", {}).get(cname, ())),
                        src_val_slot=v_slot,
                    )
                    sub_vs_list = []
                    for vs in (vm_sigs or ()):
                        sub_vs = _subst_sig_with_map(vs, subst) if subst else vs
                        if sub_vs is not None:
                            sub_vs_list.append(sub_vs)
                    if sub_vs_list:
                        val_hits.append((cname, sub_vs_list))
    fun_groups = {}
    for cname, ms in fun_hits:
        fun_groups.setdefault(_sig_override_group_key(ms), []).append((cname, ms))
    fun_sigs = []
    for gk_f, grp in fun_groups.items():
        min_f_c = _minimal_declaring_classes(
            {c for c, _ in grp}, type_supers=m_supers, type_param_names=m_pnames,
        )
        fun_sigs.extend(_merge_override_defaults([ms for c, ms in grp if c in min_f_c], grp, extra_anc_sigs=prot_fun_ancs.get(gk_f, ())))
    val_sigs = []
    if val_hits:
        min_v_c = _minimal_declaring_classes(
            {c for c, _ in val_hits}, type_supers=m_supers, type_param_names=m_pnames,
        )
        for cname, vs_list in val_hits:
            if cname in min_v_c:
                val_sigs.extend(vs_list)
    return fun_sigs, val_sigs


def _collect_declared_invoke_sigs(
    d_base, d_args, decls, project_types, local_canon_by_name,
    type_supers=None, type_param_names=None, all_braces=(), inst_ancestors=None,
):
    m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
    m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
    dec_reach, ext_hits = _reach_declared_supers(
        d_base, d_args, type_supers=m_supers, type_param_names=m_pnames,
    )
    def _inv_group_key(isig):
        return _sig_override_group_key(isig)

    inst_anc = inst_ancestors or {}
    inv_hits = []
    explicit_by_cname = {}
    inherit_op_by_cname = {}
    inherit_op_sigs = {}
    for cname, inst_set in dec_reach.items():
        inst_args = next(iter(sorted(inst_set, key=repr)), ()) if inst_set else ()
        b_idx = local_canon_by_name.get(cname)
        raw_invs = []
        inh_invs = []
        prot_allowed = (b_idx is not None and b_idx in all_braces) or any(
            cname in ancs and act_c in dec_reach
            for act_c, ancs in inst_anc.items()
        )
        if b_idx is not None:
            raw_invs.extend(decls.invoke_arities.get(b_idx, ()))
            inh_invs.extend(decls.invoke_arities.get(b_idx, ()))
            inh_invs.extend(decls.protected_invoke_arities.get(b_idx, ()))
            nonop_anc_invs = [ms for ms in decls.member_fun_specs.get(b_idx, {}).get("invoke", ()) if not ms.get("_is_private")]
            if b_idx in all_braces:
                raw_invs.extend(decls.private_invoke_arities.get(b_idx, ()))
            if prot_allowed:
                raw_invs.extend(decls.protected_invoke_arities.get(b_idx, ()))
        elif project_types:
            nonop_anc_invs = list(project_types.get("member_fun_sigs", {}).get(cname, {}).get("invoke", ()))
            if cname in project_types.get("invoke_sigs", ()):
                raw_invs.extend(project_types["invoke_sigs"][cname])
                inh_invs.extend(project_types["invoke_sigs"][cname])
            if cname in project_types.get("protected_invoke_sigs", ()):
                inh_invs.extend(project_types["protected_invoke_sigs"][cname])
            if prot_allowed and cname in project_types.get("protected_invoke_sigs", ()):
                raw_invs.extend(project_types["protected_invoke_sigs"][cname])
        else:
            nonop_anc_invs = ()
        c_pnames = m_pnames.get(cname, ())
        subst = {p_n: ak for p_n, ak in zip(c_pnames, inst_args) if p_n} if (c_pnames and inst_args) else None
        for isig in raw_invs:
            sub_isig = _subst_sig_with_map(isig, subst) if subst else isig
            if sub_isig is not None:
                inv_hits.append((cname, sub_isig))
                explicit_by_cname.setdefault(cname, set()).add(_inv_group_key(sub_isig))
        for isig in inh_invs:
            sub_isig = _subst_sig_with_map(isig, subst) if subst else isig
            if sub_isig is not None:
                igk = _inv_group_key(sub_isig)
                inherit_op_by_cname.setdefault(cname, set()).add(igk)
                inherit_op_sigs.setdefault(igk, []).append(sub_isig)
        for ms in nonop_anc_invs:
            sub_ms = _subst_sig_with_map(ms, subst) if subst else ms
            if sub_ms is not None:
                inherit_op_sigs.setdefault(_inv_group_key(sub_ms), []).append(sub_ms)
    if inherit_op_by_cname:
        for cname, inst_set in dec_reach.items():
            inst_args = next(iter(sorted(inst_set, key=repr)), ()) if inst_set else ()
            b_idx = local_canon_by_name.get(cname)
            prot_allowed = (b_idx is not None and b_idx in all_braces) or any(
                cname in ancs and act_c in dec_reach
                for act_c, ancs in inst_anc.items()
            )
            ov_raw = []
            if b_idx is not None:
                in_b = b_idx in all_braces
                for ms in decls.member_fun_specs.get(b_idx, {}).get("invoke", ()):
                    if ms.get("_is_override"):
                        if ms.get("_is_private") and not in_b:
                            continue
                        if ms.get("_is_protected") and not prot_allowed:
                            continue
                        ov_raw.append(ms)
            elif project_types:
                for ms in project_types.get("member_fun_sigs", {}).get(cname, {}).get("invoke", ()):
                    if ms.get("_is_override"):
                        if ms.get("_is_protected") and not prot_allowed:
                            continue
                        ov_raw.append(ms)
            if not ov_raw:
                continue
            c_ancs, _ = _reach_declared_supers(cname, inst_args, type_supers=m_supers, type_param_names=m_pnames)
            anc_op_keys = set()
            for ac in c_ancs:
                if ac != cname and ac in inherit_op_by_cname:
                    anc_op_keys.update(inherit_op_by_cname[ac])
            if not anc_op_keys:
                continue
            c_pnames = m_pnames.get(cname, ())
            subst = {p_n: ak for p_n, ak in zip(c_pnames, inst_args) if p_n} if (c_pnames and inst_args) else None
            exp_here = explicit_by_cname.get(cname, ())
            for ms in ov_raw:
                sub_ms = _subst_sig_with_map(ms, subst) if subst else ms
                if sub_ms is not None:
                    gk = _inv_group_key(sub_ms)
                    if gk in anc_op_keys and gk not in exp_here:
                        inv_hits.append((cname, sub_ms))
    inv_groups = {}
    for cname, isig in inv_hits:
        inv_groups.setdefault(_inv_group_key(isig), []).append((cname, isig))
    inv_list = []
    for gk_i, grp in inv_groups.items():
        min_c = _minimal_declaring_classes({c for c, _ in grp}, type_supers=m_supers, type_param_names=m_pnames)
        min_sigs = [isig for c, isig in grp if c in min_c]
        inv_list.extend(_merge_override_defaults(min_sigs, grp, extra_anc_sigs=inherit_op_sigs.get(gk_i, ())))
    return inv_list, dec_reach, ext_hits


def _qualify_declared_if_in_project(key, pkg_prefix, local_types, project_declared):
    """在跨文件比对上下文中将本文件声明且已收录于 project_declared 的类型键规整为全限定键。"""
    if key is None or not pkg_prefix or not local_types or not project_declared:
        return key
    kind, val, nullable = key
    if kind == "declared":
        base, args = _declared_split(val)
        q_base = f"{pkg_prefix}.{base}" if (base in local_types and f"{pkg_prefix}.{base}" in project_declared) else base
        if args:
            q_args = tuple(
                ("*", None) if p == "*" else (p, _qualify_declared_if_in_project(ak, pkg_prefix, local_types, project_declared))
                for p, ak in args
            )
            return ("declared", (q_base, q_args), nullable)
        return ("declared", q_base, nullable)
    if kind == "mvar":
        tp_n, bounds_tuple = val
        return ("mvar", (tp_n, tuple(_qualify_declared_if_in_project(bk, pkg_prefix, local_types, project_declared) for bk in bounds_tuple)), nullable)
    if kind in ("captured_out", "captured_in"):
        return (kind, _qualify_declared_if_in_project(val, pkg_prefix, local_types, project_declared), nullable)
    if kind == "intersection":
        return ("intersection", tuple(_qualify_declared_if_in_project(bk, pkg_prefix, local_types, project_declared) for bk in val), nullable)
    if kind in ("fn", "suspend_fn") and isinstance(val, tuple) and len(val) == 2 and isinstance(val[0], tuple):
        p_keys, r_key = val
        return (
            kind,
            (
                tuple(_qualify_declared_if_in_project(pk, pkg_prefix, local_types, project_declared) for pk in p_keys),
                _qualify_declared_if_in_project(r_key, pkg_prefix, local_types, project_declared),
            ),
            nullable,
        )
    if kind == "ext" and val:
        base, args = _ext_split(val)
        if args:
            q_args = tuple(
                ("*", None) if p == "*" else (p, _qualify_declared_if_in_project(ak, pkg_prefix, local_types, project_declared))
                for p, ak in args
            )
            return ("ext", (base, "<", q_args), nullable)
    return key


def _type_args_compatible(a_args, r_args, variances=(), type_supers=None, type_variances=None, type_param_names=None, a_bounds=(), type_param_bounds=None, a_param_names=(), project_types=None, local_pkg=None, local_types=None):
    if not r_args:
        return True
    if not a_args or len(a_args) != len(r_args):
        return len(a_args) == 0 and all(p == "*" for p, _ in r_args)
    a_subst = {}
    if a_param_names and a_args:
        for i in range(min(len(a_param_names), len(a_args))):
            p_n = a_param_names[i]
            if not p_n:
                continue
            raw_b = a_bounds[i] if i < len(a_bounds) else ("ext", ("Any",), True)
            res_b = _subst_type_key(raw_b, a_subst) or ("ext", ("Any",), True)
            ap, ak = a_args[i]
            a_subst[p_n] = ("", res_b) if (ap in ("*", "in") or ak is None) else (ap, ak)
    comp_kw = dict(
        type_supers=type_supers, type_variances=type_variances,
        type_param_names=type_param_names, type_param_bounds=type_param_bounds,
        project_types=project_types, local_pkg=local_pkg, local_types=local_types,
    )
    for idx, ((a_proj, a_key), (r_proj, r_key)) in enumerate(zip(a_args, r_args)):
        if r_proj == "*":
            continue
        decl_var = variances[idx] if idx < len(variances) else ""
        if r_proj == "out" or (r_proj == "" and decl_var == "out"):
            if a_proj in ("*", "in"):
                upper_b = a_bounds[idx] if idx < len(a_bounds) else ("ext", ("Any",), True)
                if a_subst:
                    upper_b = _subst_type_key(upper_b, a_subst) or ("ext", ("Any",), True)
                if not _type_compatible(upper_b, r_key, **comp_kw):
                    return False
                continue
            if not _type_compatible(a_key, r_key, **comp_kw):
                return False
        elif r_proj == "in" or (r_proj == "" and decl_var == "in"):
            if a_proj == "*":
                if not _type_compatible(r_key, ("ext", ("Nothing",), False), **comp_kw):
                    return False
                continue
            if a_proj == "out":
                return False
            if r_key is not None and r_key[0] == "mvar":
                if not _mvar_unifiable_with(r_key, a_key, comp_kw):
                    return False
            elif not _type_compatible(r_key, a_key, **comp_kw):
                return False
        else:
            if a_proj != "" and not (a_proj in ("out", "in") and r_key is not None and r_key[0] == "mvar"):
                return False
            if r_key is not None and r_key[0] == "mvar":
                check_ak = ("captured_in", a_key, False) if (a_proj == "in" and a_key is not None) else a_key
                if not _type_compatible(check_ak, r_key, **comp_kw):
                    return False
            elif a_key != r_key:
                if not (_type_compatible(a_key, r_key, **comp_kw) and _type_compatible(r_key, a_key, **comp_kw)):
                    return False
    return True


def _type_compatible(actual_key, required_key, type_supers=None, allow_unit=False, type_variances=None, type_param_names=None, type_param_bounds=None, project_types=None, type_kinds=None, local_pkg=None, local_types=None):
    """已知源码类型 actual_key 能否赋值给 required_key（含可空性、同包/跨文件嵌套身份与内建/显式泛型子类型及型变）。"""
    if actual_key is None or required_key is None:
        return True
    if project_types and local_pkg and local_types:
        p_decl_l = project_types.get("all_declared", ())
        actual_key = _qualify_declared_if_in_project(actual_key, local_pkg, local_types, p_decl_l)
        required_key = _qualify_declared_if_in_project(required_key, local_pkg, local_types, p_decl_l)
    a_kind, a_val, a_null = actual_key
    r_kind, r_val, r_null = required_key
    if a_kind == "mvar_ref" or r_kind == "mvar_ref":
        return True
    if r_kind == "mvar":
        tp_n, bounds_tuple = r_val
        subst_a = (a_kind, a_val, False) if r_null else actual_key
        if _bounds_has_mvar_ref(bounds_tuple, tp_n):
            cands = _self_ref_witness_candidates(
                subst_a,
                type_supers=type_supers,
                type_param_names=type_param_names,
                project_types=project_types,
            )
            return any(
                all(
                    _type_compatible(
                        w, _subst_mvar_ref((b_k[0], b_k[1], b_k[2] or r_null), tp_n, w),
                        type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
                        type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
                        local_pkg=local_pkg, local_types=local_types,
                    )
                    for b_k in bounds_tuple
                    if b_k is not None
                )
                for w in cands
            )
        return all(
            _type_compatible(
                actual_key, _subst_mvar_ref((b_k[0], b_k[1], b_k[2] or r_null), tp_n, subst_a),
                type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
                type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
                local_pkg=local_pkg, local_types=local_types,
            )
            for b_k in bounds_tuple
            if b_k is not None
        )
    if r_kind == "intersection":
        return all(
            _type_compatible(
                actual_key, (b_k[0], b_k[1], b_k[2] or r_null),
                type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
                type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
                local_pkg=local_pkg, local_types=local_types,
            )
            for b_k in r_val
            if b_k is not None
        )
    if allow_unit and r_kind == "ext" and r_val == ("Unit",):
        return True
    if a_null and not r_null:
        return False
    if r_kind == "captured_out":
        return (a_kind == "ext" and a_val == ("Nothing",)) or (a_kind == "captured_out" and a_val == r_val)
    if a_kind == "captured_out":
        return _type_compatible(
            (a_val[0], a_val[1], a_null or a_val[2]), required_key,
            type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
            type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
            local_pkg=local_pkg, local_types=local_types,
        )
    if r_kind == "captured_in":
        return _type_compatible(
            actual_key, (r_val[0], r_val[1], r_null or r_val[2]),
            type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
            type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
            local_pkg=local_pkg, local_types=local_types,
        )
    if a_kind == "captured_in":
        return (r_kind == "ext" and r_val == ("Any",) and r_null) or (r_kind == "captured_in" and a_val == r_val)
    if a_kind == "intersection":
        if r_kind == "ext" and r_val == ("Any",):
            return True
        return any(
            _type_compatible(
                (t_i[0], t_i[1], a_null or t_i[2]), required_key,
                type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
                type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
                local_pkg=local_pkg, local_types=local_types,
            )
            for t_i in a_val
            if t_i is not None
        )
    if a_kind == "ext" and a_val == ("Nothing",):
        return True
    if r_kind == "ext" and r_val == ("Any",):
        return True
    if a_kind == r_kind and a_val == r_val:
        return True
    if r_kind == "lhs_tp":
        return False
    if a_kind == "lhs_tp":
        bs_a = [bk for bk in a_val[1] if bk is not None]
        return bool(bs_a) and any(
            _type_compatible(
                (ba[0], ba[1], a_null or ba[2]), required_key,
                type_supers=type_supers, allow_unit=allow_unit, type_variances=type_variances,
                type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types,
                type_kinds=type_kinds, local_pkg=local_pkg, local_types=local_types,
            )
            for ba in bs_a
        )
    if a_kind in ("fn", "suspend_fn") and r_kind in ("fn", "suspend_fn"):
        if a_kind != r_kind:
            return False
        if (isinstance(a_val, tuple) and len(a_val) == 2 and isinstance(a_val[0], tuple)
                and isinstance(r_val, tuple) and len(r_val) == 2 and isinstance(r_val[0], tuple)):
            a_params, a_ret = a_val
            r_params, r_ret = r_val
            if len(a_params) != len(r_params):
                return False
            if not all(
                (
                    _mvar_unifiable_with(rp, ap, dict(type_supers=type_supers, type_variances=type_variances, type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types, type_kinds=type_kinds, local_pkg=local_pkg, local_types=local_types), contravariant=True)
                    if (rp is not None and rp[0] == "mvar")
                    else _type_compatible(rp, ap, type_supers=type_supers, type_variances=type_variances, type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types, type_kinds=type_kinds, local_pkg=local_pkg, local_types=local_types)
                )
                for ap, rp in zip(a_params, r_params)
            ):
                return False
            return _type_compatible(a_ret, r_ret, type_supers=type_supers, allow_unit=False, type_variances=type_variances, type_param_names=type_param_names, type_param_bounds=type_param_bounds, project_types=project_types, local_pkg=local_pkg, local_types=local_types)
        return False
    if a_kind == "ext" and a_val == ("Any",):
        return False
    if project_types:
        p_decl = project_types.get("all_declared", ())
        if a_kind == "ext" and a_val:
            ab, aa = _ext_split(a_val)
            if ab in p_decl:
                a_kind, a_val = "declared", (ab, aa) if aa else ab
        if r_kind == "ext" and r_val:
            rb, ra = _ext_split(r_val)
            if rb in p_decl:
                r_kind, r_val = "declared", (rb, ra) if ra else rb
        if project_types.get("type_supers"):
            type_supers = {**(type_supers or {}), **project_types["type_supers"]}
        if project_types.get("type_variances"):
            type_variances = {**(type_variances or {}), **project_types["type_variances"]}
        if project_types.get("type_param_names"):
            type_param_names = {**(type_param_names or {}), **project_types["type_param_names"]}
        if project_types.get("type_param_bounds"):
            type_param_bounds = {**(type_param_bounds or {}), **project_types["type_param_bounds"]}
    comp_kw = dict(
        type_supers=type_supers, type_variances=type_variances,
        type_param_names=type_param_names, type_param_bounds=type_param_bounds,
        project_types=project_types, local_pkg=local_pkg, local_types=local_types,
    )
    if a_kind == "ext" and r_kind == "ext":
        a_base, a_args = _ext_split(a_val)
        r_base, r_args = _ext_split(r_val)
        if a_base == "Nothing":
            return True
        if a_base == r_base:
            if a_args or r_args:
                return _type_args_compatible(
                    a_args, r_args, _BUILTIN_TYPE_VARIANCES.get(a_base, ()), **comp_kw,
                )
            if "*" in a_val or "*" in r_val or "out" in a_val or "in" in a_val or "out" in r_val or "in" in r_val:
                return True
            return a_val == r_val
        if r_base in _BUILTIN_SUPERTYPES.get(a_base, ()) and ("<" not in r_val) and not r_args:
            return True
        if r_base == "Comparable" and r_args and not a_args and r_base in _BUILTIN_SUPERTYPES.get(a_base, ()):
            return _type_args_compatible(
                (("", ("ext", (a_base,), False)),), r_args, _BUILTIN_TYPE_VARIANCES.get("Comparable", ()), **comp_kw,
            )
        if (r_base in _SINGLE_ARG_COLLECTION_SUPERS.get(a_base, ()) or (a_base, r_base) in _TWO_ARG_COLLECTION_SUPERS) and a_args and r_args:
            return _type_args_compatible(
                a_args, r_args, _BUILTIN_TYPE_VARIANCES.get(r_base, ()), **comp_kw,
            )
        if a_base in _NON_FUNCTION_BUILTIN_TYPES and r_base in _NON_FUNCTION_BUILTIN_TYPES:
            return False
        if a_base in _FINAL_BUILTIN_CLASS_TYPES and r_base in _BUILTIN_SUPERTYPES:
            return False
        ext_sub = _external_is_subtype(a_base, r_base)
        if ext_sub is not None:
            if ext_sub and r_args and (a_base, r_base) in _EXTERNAL_GENERIC_SUPERS:
                return _type_args_compatible(
                    _EXTERNAL_GENERIC_SUPERS[(a_base, r_base)], r_args,
                    _BUILTIN_TYPE_VARIANCES.get(r_base, ()), **comp_kw,
                )
            return ext_sub
        if ("." in a_base or "." in r_base) and (
            a_base in _NON_FUNCTION_BUILTIN_TYPES or r_base in _NON_FUNCTION_BUILTIN_TYPES
        ):
            return False
        return True
    if a_kind == "ext" and r_kind == "declared":
        if a_val and a_val[0] == "Nothing":
            return True
        if a_val and (a_val[0] in _NON_FUNCTION_BUILTIN_TYPES or "." in a_val[0]):
            return False
        return True
    if a_kind == "declared":
        a_base, a_args = _declared_split(a_val)
        dec_reach, ext_hits = _reach_declared_supers(a_base, a_args, type_supers=type_supers, type_param_names=type_param_names)
        if r_kind == "declared":
            r_base, r_args = _declared_split(r_val)
            if r_base not in dec_reach:
                return False
            if r_args:
                variances = (type_variances or {}).get(r_base, ())
                r_bounds = (type_param_bounds or {}).get(r_base, ())
                r_pnames = (type_param_names or {}).get(r_base, ())
                return any(
                    _type_args_compatible(
                        inst_args, r_args, variances,
                        a_bounds=r_bounds, a_param_names=r_pnames, **comp_kw,
                    )
                    for inst_args in dec_reach[r_base]
                )
            return True
        if r_kind == "ext" and r_val:
            r_base, r_args = _ext_split(r_val)
            if r_base in ext_hits:
                if not r_args:
                    return True
                return any(
                    _type_args_compatible(
                        inst_args, r_args, _BUILTIN_TYPE_VARIANCES.get(r_base, ()), **comp_kw,
                    )
                    for inst_args in ext_hits[r_base]
                )
            for eh, eh_args_set in ext_hits.items():
                if r_base in _BUILTIN_SUPERTYPES.get(eh, ()):
                    if not r_args:
                        return True
                    if r_base in _SINGLE_ARG_COLLECTION_SUPERS.get(eh, ()) or (eh, r_base) in _TWO_ARG_COLLECTION_SUPERS:
                        if any(
                            _type_args_compatible(
                                inst_args, r_args, _BUILTIN_TYPE_VARIANCES.get(r_base, ()), **comp_kw,
                            )
                            for inst_args in eh_args_set
                        ):
                            return True
                    if r_base == "Comparable" and not eh_args_set and _type_args_compatible(
                        (("", ("ext", (eh,), False)),), r_args, _BUILTIN_TYPE_VARIANCES.get("Comparable", ()), **comp_kw,
                    ):
                        return True
                ext_sub = _external_is_subtype(eh, r_base)
                if ext_sub:
                    if r_args and (eh, r_base) in _EXTERNAL_GENERIC_SUPERS:
                        if _type_args_compatible(
                            _EXTERNAL_GENERIC_SUPERS[(eh, r_base)], r_args,
                            _BUILTIN_TYPE_VARIANCES.get(r_base, ()), **comp_kw,
                        ):
                            return True
                    elif not r_args:
                        return True
            if r_base in _FINAL_BUILTIN_CLASS_TYPES or r_base in _NON_FUNCTION_BUILTIN_TYPES or "." in r_base:
                return False
            if not (type_supers or {}).get(a_base):
                return True
        return True
    return False


def _strip_fn_param_name(tokens, s, e):
    cur = s
    while cur < e and tokens[cur][0] == "@":
        cur = skip_annotation(tokens, cur)
    if cur + 1 < e and is_identifier(tokens[cur][0]) and tokens[cur + 1][0] == ":" and not (cur + 2 < e and tokens[cur + 2][0] == ":"):
        return cur + 2
    return s


def _resolve_alias_target(tokens, cur, hi, container_names=(), all_types_set=(), package_parts=(), alias_defs=None, allow_nullable=True, imported_aliases=None, typealiases=None, project_types=None, star_imports=()):
    if cur >= hi or not is_type_name(tokens[cur][0]):
        return None
    pos = _skip_dotted_type_name(tokens, cur)
    end_probe = pos
    is_null = False
    while end_probe < hi and tokens[end_probe][0] == "?":
        is_null = True
        end_probe += 1
    if end_probe != hi or (is_null and not allow_nullable):
        return None
    head_end = cur + 1
    while head_end + 1 < pos and tokens[head_end][0] == ".":
        head_end += 2
    if head_end < pos:
        if tokens[head_end][0] != "<" or skip_balanced(tokens, head_end, "<", ">") != pos:
            return None
        arg_slices = _split_comma_slices(tokens, head_end + 1, pos - 1, in_type=True)
    else:
        arg_slices = ()
    dot_parts = tuple(name(tokens[k][0]) for k in range(cur, head_end, 2))
    raw_dot_parts = dot_parts
    if package_parts and len(dot_parts) > len(package_parts) and dot_parts[:len(package_parts)] == package_parts:
        dot_parts = dot_parts[len(package_parts):]
    rel = ".".join(dot_parts)
    if alias_defs:
        for k in range(len(container_names), -1, -1):
            cand = ".".join((*container_names[:k], rel)) if k > 0 else rel
            if cand in alias_defs:
                ta_s, ta_e, ta_cnames, ta_params = alias_defs[cand]
                if len(arg_slices) == len(ta_params):
                    return cand, tokens, ta_s, ta_e, ta_cnames, ta_params, arg_slices, all_types_set, package_parts, imported_aliases, typealiases, star_imports
    if project_types and project_types.get("alias_defs"):
        p_defs = project_types["alias_defs"]
        fqns = []
        if imported_aliases and raw_dot_parts[0] in imported_aliases:
            fqns.append(".".join((*imported_aliases[raw_dot_parts[0]], *raw_dot_parts[1:])))
        elif len(raw_dot_parts) > 1:
            fqns.append(".".join(raw_dot_parts))
        else:
            if package_parts:
                fqns.append(f"{'.'.join(package_parts)}.{rel}")
            for spkg in sorted(star_imports or ()):
                sfqn = f"{spkg}.{rel}"
                if sfqn not in fqns:
                    fqns.append(sfqn)
        for fqn in fqns:
            if fqn in p_defs and rel not in all_types_set:
                pa_toks, ta_s, ta_e, ta_cnames, ta_params, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star = p_defs[fqn]
                if len(arg_slices) == len(ta_params):
                    return fqn, pa_toks, ta_s, ta_e, ta_cnames, ta_params, arg_slices, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star
    return None


def _function_type_expectation(tokens, type_start, end_pos, container_names=(), all_types_set=(), package_parts=(), typealiases=None, alias_defs=None, _visited_aliases=(), _type_env=None, imported_aliases=None, project_types=None, with_rec_flag=False, star_imports=()):
    """提取期望函数/KFunctionN 类型的 (形参类型键元组, 返回类型键)；支持命名参数与同文件/跨文件泛型 typealias 展开。"""
    def _ret(res, has_rec=False):
        if with_rec_flag:
            return (res, has_rec) if res is not None else (None, False)
        return res

    cur, hi = type_start, end_pos
    is_suspend = False
    while cur < hi:
        while cur < hi and (tokens[cur][0] == "@" or (tokens[cur][0] == "suspend" and _is_suspend_type_prefix(tokens, cur))):
            if tokens[cur][0] == "suspend" and _is_suspend_type_prefix(tokens, cur):
                is_suspend = True
            cur = skip_annotation(tokens, cur) if tokens[cur][0] == "@" else cur + 1
        if cur < hi and tokens[cur][0] == "(":
            close_p = skip_balanced(tokens, cur, "(", ")")
            if close_p == hi:
                cur += 1
                hi -= 1
                continue
            if close_p + 1 == hi and tokens[close_p][0] == "?":
                cur += 1
                hi -= 2
                continue
        break
    if cur >= hi:
        return _ret(None)
    res_p = lambda s, e: _resolve_type_key(
        tokens, s, e, container_names, all_types_set, package_parts, typealiases,
        imported_aliases=imported_aliases, _type_env=_type_env, alias_defs=alias_defs,
        project_types=project_types, star_imports=star_imports,
    )
    if tokens[cur][0] == "(":
        close_p = skip_balanced(tokens, cur, "(", ")")
        if close_p < hi and tokens[close_p][0] == "->":
            param_slices = _split_comma_slices(tokens, cur + 1, close_p - 1, in_type=True)
            return _ret((tuple(res_p(_strip_fn_param_name(tokens, s, e), e) for s, e in param_slices), res_p(close_p + 1, hi), is_suspend), False)
        rec_dot = close_p
        while rec_dot < hi and tokens[rec_dot][0] == "?":
            rec_dot += 1
        if rec_dot + 1 < hi and tokens[rec_dot][0] == "." and tokens[rec_dot + 1][0] == "(":
            rec_p = rec_dot + 1
            close_p2 = skip_balanced(tokens, rec_p, "(", ")")
            if close_p2 < hi and tokens[close_p2][0] == "->":
                param_slices = _split_comma_slices(tokens, rec_p + 1, close_p2 - 1, in_type=True)
                return _ret(((res_p(cur, rec_dot), *(res_p(_strip_fn_param_name(tokens, s, e), e) for s, e in param_slices)), res_p(close_p2 + 1, hi), is_suspend), True)
    elif is_type_name(tokens[cur][0]):
        pos = _skip_dotted_type_name(tokens, cur)
        while pos < hi and tokens[pos][0] == "?":
            pos += 1
        if pos + 1 < hi and tokens[pos][0] == "." and tokens[pos + 1][0] == "(":
            rec_p = pos + 1
            close_p2 = skip_balanced(tokens, rec_p, "(", ")")
            if close_p2 < hi and tokens[close_p2][0] == "->":
                param_slices = _split_comma_slices(tokens, rec_p + 1, close_p2 - 1, in_type=True)
                return _ret(((res_p(cur, pos), *(res_p(_strip_fn_param_name(tokens, s, e), e) for s, e in param_slices)), res_p(close_p2 + 1, hi), is_suspend), True)
        base_end = cur
        while base_end + 1 < pos and tokens[base_end][0] != "<":
            base_end += 1
        base_tok = tokens[base_end][0] if tokens[base_end][0] != "<" else tokens[base_end - 1][0]
        if (base_tok.startswith("KFunction") and base_tok[9:].isdigit()) or (base_tok.startswith("KSuspendFunction") and base_tok[16:].isdigit()):
            lt_pos = next((k for k in range(cur, pos) if tokens[k][0] == "<"), None)
            if lt_pos is not None:
                gt_end = skip_balanced(tokens, lt_pos, "<", ">")
                targs = _split_comma_slices(tokens, lt_pos + 1, gt_end - 1, in_type=True)
                if targs:
                    return _ret((tuple(res_p(s, e) for s, e in targs[:-1]), res_p(targs[-1][0], targs[-1][1]), is_suspend or base_tok.startswith("KSuspendFunction")), False)
        alias_hit = _resolve_alias_target(
            tokens, cur, hi, container_names, all_types_set, package_parts, alias_defs,
            allow_nullable=True, imported_aliases=imported_aliases, typealiases=typealiases,
            project_types=project_types, star_imports=star_imports,
        )
        if alias_hit is not None and alias_hit[0] not in _visited_aliases:
            cand, ta_toks, ta_s, ta_e, ta_cnames, ta_params, arg_slices, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star = alias_hit
            is_foreign = ta_toks is not tokens
            new_env = _qualify_env(_type_env, package_parts, all_types_set) if is_foreign else (dict(_type_env) if _type_env else {})
            pkg_pfx_cur = ".".join(package_parts) if (is_foreign and package_parts) else ""
            for tp_name, (a_s, a_e) in zip(ta_params, arg_slices):
                if tp_name:
                    ak_arg = res_p(a_s, a_e)
                    new_env[tp_name] = _qualify_declared_key(ak_arg, pkg_pfx_cur, all_types_set) if pkg_pfx_cur else ak_arg
            sub_res, sub_rec = _function_type_expectation(
                ta_toks, ta_s, ta_e, ta_cnames, ta_all_ts, ta_pkg_p,
                ta_res_al, alias_defs=alias_defs if not is_foreign else None,
                _visited_aliases=(*_visited_aliases, cand),
                _type_env=new_env or None, imported_aliases=ta_imp_al, project_types=project_types,
                with_rec_flag=True, star_imports=ta_star,
            )
            if sub_res is not None:
                if is_foreign and ta_pkg_p:
                    ta_pfx = ".".join(ta_pkg_p)
                    sub_res = (
                        tuple(_qualify_declared_key(pk, ta_pfx, ta_all_ts) for pk in sub_res[0]),
                        _qualify_declared_key(sub_res[1], ta_pfx, ta_all_ts),
                        sub_res[2],
                    )
                if is_suspend and not sub_res[2]:
                    sub_res = (sub_res[0], sub_res[1], True)
            return _ret(sub_res, sub_rec)
    return _ret(None)


def _key_to_fn_expectation(key):
    if key is not None and key[0] in ("fn", "suspend_fn") and isinstance(key[1], tuple) and len(key[1]) == 2 and isinstance(key[1][0], tuple):
        return (key[1][0], key[1][1], key[0] == "suspend_fn")
    return None


def _attach_sig_expectations(sig, exp_fn, has_rec_list=None):
    if sig is None or exp_fn is None:
        return sig
    exp_params = exp_fn[0]
    sig["param_fn_expectations"] = tuple(_key_to_fn_expectation(k) for k in exp_params)
    if has_rec_list is not None:
        sig["param_fn_has_rec"] = tuple(has_rec_list)
    if not sig.get("param_types") and len(exp_params) == len(sig["params"]):
        sig["param_types"] = tuple(exp_params)
    without_sig = sig.get("without_receiver_sig")
    if without_sig is not None and len(exp_params) >= 1:
        without_sig["param_fn_expectations"] = tuple(_key_to_fn_expectation(k) for k in exp_params[1:])
        if has_rec_list is not None and len(has_rec_list) >= 1:
            without_sig["param_fn_has_rec"] = tuple(has_rec_list[1:])
        if not without_sig.get("param_types") and len(exp_params) - 1 == len(without_sig["params"]):
            without_sig["param_types"] = tuple(exp_params[1:])
    return sig


def _sig_from_fn_key(type_key, has_receiver=False):
    if type_key is None or type_key[2] or type_key[0] not in ("fn", "suspend_fn"):
        return None
    if not (isinstance(type_key[1], tuple) and len(type_key[1]) == 2 and isinstance(type_key[1][0], tuple)):
        return None
    p_keys, ret_key = type_key[1]
    argc = len(p_keys)
    rec_key = p_keys[0] if (has_receiver and argc >= 1) else None
    sig = _make_fixed_sig(argc, argc, receiver_type=rec_key)
    sig["param_types"] = p_keys
    sig["param_fn_expectations"] = tuple(_key_to_fn_expectation(k) for k in p_keys)
    if ret_key is not None:
        sig["return_type"] = ret_key
    ws = sig.get("without_receiver_sig")
    if ws is not None and argc >= 1:
        ws["param_types"] = p_keys[1:]
        ws["param_fn_expectations"] = tuple(_key_to_fn_expectation(k) for k in p_keys[1:])
        if ret_key is not None:
            ws["return_type"] = ret_key
    return sig


def _inferred_callable_fn_key(tokens, rhs_start, rhs_end, container_names=(), all_types_set=(), package_parts=(), typealiases=None, alias_defs=None, imported_aliases=None, project_types=None, with_rec_flag=False, _type_env=None, star_imports=()):
    """从无显式类型标注的 lambda / 匿名函数初始化式推导函数类型键 ('fn', (param_keys, ret_key), False)。"""
    def _ret(res, has_rec=False):
        return (res, has_rec) if with_rec_flag else res

    lo = _skip_trailing_lambda_prefix(tokens, rhs_start)
    hi = rhs_end
    while lo < hi and tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == hi:
        lo = _skip_trailing_lambda_prefix(tokens, lo + 1)
        hi -= 1
    if lo >= hi:
        return _ret(None)
    spans = None
    has_untyped_param = False
    rec_sp = None
    if tokens[lo][0] == "{" and skip_balanced(tokens, lo, "{", "}") == hi:
        arrow = lambda_arrow_index(tokens, lo)
        if arrow is None:
            return _ret(("fn", ((), None), False), False)
        p_s, p_e = lo + 1, arrow
        if p_s < p_e and tokens[p_s][0] == "(" and skip_balanced(tokens, p_s, "(", ")") == p_e:
            p_s += 1
            p_e -= 1
        spans = []
        specs = _extract_param_specs(tokens, p_s, p_e, out_type_spans=spans)
        if any(sp is None for sp in spans) and specs:
            has_untyped_param = True
    elif tokens[lo][0] == "fun":
        fp = lo + 1
        while fp < hi and tokens[fp][0] == "@":
            fp = skip_annotation(tokens, fp)
        if fp < hi and tokens[fp][0] == "(":
            c_fp = skip_balanced(tokens, fp, "(", ")")
            probe = c_fp
            while probe < hi and tokens[probe][0] == "?":
                probe += 1
            if probe + 1 < hi and tokens[probe][0] == "." and tokens[probe + 1][0] == "(":
                rec_sp = (fp, probe)
                fp = probe + 1
        elif fp < hi and is_type_name(tokens[fp][0]):
            r_start = fp
            probe = _skip_dotted_type_name(tokens, fp)
            while probe < hi and tokens[probe][0] == "?":
                probe += 1
            if probe + 1 < hi and tokens[probe][0] == "." and tokens[probe + 1][0] == "(":
                rec_sp = (r_start, probe)
                fp = probe + 1
        if fp < hi and tokens[fp][0] == "(":
            fp_end = skip_balanced(tokens, fp, "(", ")")
            spans = []
            if rec_sp is not None:
                spans.append(rec_sp)
            _extract_param_specs(tokens, fp + 1, fp_end - 1, out_type_spans=spans)
    if spans is None or has_untyped_param:
        return _ret(None)
    p_keys = tuple(
        _resolve_type_key(
            tokens, sp[0], sp[1], container_names, all_types_set, package_parts,
            typealiases, imported_aliases=imported_aliases, _type_env=_type_env,
            alias_defs=alias_defs, project_types=project_types, star_imports=star_imports,
        ) if sp is not None else None
        for sp in spans
    )
    return _ret(("fn", (p_keys, None), False), rec_sp is not None)


def _callable_matches_expected(sig, ret_key, strict_builtin_ret, expected_fn, type_supers=None, type_variances=None, type_param_names=None, type_param_bounds=None, project_types=None, compat_fn=None, type_kinds=None, local_pkg=None, local_types=None):
    """可调用签名与结果类型是否满足期望函数类型 (exp_params, exp_ret)（或重载期望候选列表之一）。"""
    cands = expected_fn if isinstance(expected_fn, list) else (expected_fn,)
    comp_kw = dict(
        type_supers=type_supers, type_variances=type_variances,
        type_param_names=type_param_names, type_param_bounds=type_param_bounds,
        project_types=project_types, type_kinds=type_kinds,
        local_pkg=local_pkg, local_types=local_types,
    )
    cfn = compat_fn if compat_fn is not None else (lambda a, r: _type_compatible(a, r, **comp_kw))
    for raw_item in cands:
        exp_item = raw_item[0] if (isinstance(raw_item, tuple) and len(raw_item) == 2 and isinstance(raw_item[1], bool)) else raw_item
        exp_params, exp_ret = exp_item[0], exp_item[1]
        exp_suspend = exp_item[2] if len(exp_item) >= 3 else False
        if sig.get("_is_suspend") and not exp_suspend:
            continue
        if sig.get("property_reference") and exp_suspend:
            continue
        params = sig["params"]
        param_types = sig.get("param_types", ())
        n = len(exp_params)
        if n < sig["min_args"]:
            continue
        if sig["max_args"] is not None and n > sig["max_args"]:
            continue
        ok = True
        tp_names = sig.get("_tp_names", ())
        tp_set = {t for t in tp_names if t}
        inf_m = {}
        for idx, exp_p in enumerate(exp_params):
            p_idx = idx if idx < len(params) else len(params) - 1
            if p_idx < 0:
                ok = False
                break
            _, _, is_var = params[p_idx]
            p_type = param_types[p_idx] if p_idx < len(param_types) else None
            p_ok = (
                _mvar_unifiable_with(exp_p, p_type, comp_kw, contravariant=True)
                if (exp_p is not None and exp_p[0] == "mvar")
                else cfn(exp_p, p_type)
            )
            if not is_var:
                if not p_ok:
                    ok = False
                    break
                if tp_set and p_type is not None and exp_p is not None:
                    _extract_mvar_bindings(
                        p_type, exp_p, tp_set, inf_m,
                        type_supers=type_supers, type_param_names=type_param_names, project_types=project_types,
                    )
            else:
                if p_type is not None and not p_ok:
                    # vararg 形参在期望类型中也可能是 IntArray / Array<T> 等数组整体传入
                    if not (exp_p[0] == "ext" and exp_p[1] and (exp_p[1][0].endswith("Array"))):
                        ok = False
                        break
        if not ok:
            continue
        eff_ret_k = ret_key
        if tp_set and eff_ret_k is not None and inf_m:
            repl_m = {}
            for m_tp, m_ks in inf_m.items():
                m_nn = [k for k in m_ks if not (k[0] == "ext" and k[1] == ("Nothing",))]
                m_null = any(k[2] for k in m_ks)
                if not m_nn:
                    repl_m[m_tp] = ("ext", ("Nothing",), m_null)
                elif all((k[0], k[1], False) == (m_nn[0][0], m_nn[0][1], False) for k in m_nn[1:]):
                    repl_m[m_tp] = (m_nn[0][0], m_nn[0][1], m_null)
                else:
                    cs_m = _compute_common_super_key(
                        m_nn, m_null, type_supers=type_supers, type_param_names=type_param_names,
                        type_variances=type_variances, project_types=project_types,
                    )
                    repl_m[m_tp] = cs_m if cs_m is not None else ("ext", ("Any",), m_null)
            eff_ret_k = _subst_mvar_map(eff_ret_k, repl_m)
        if eff_ret_k is not None and exp_ret is not None:
            allow_u = not sig.get("property_reference")
            if not (allow_u and exp_ret[0] == "ext" and exp_ret[1] == ("Unit",)) and not cfn(eff_ret_k, exp_ret):
                continue
            if strict_builtin_ret and exp_ret[0] == "ext" and exp_ret[1] not in (("Any",), ("Unit",)):
                r_base = exp_ret[1][0]
                if r_base in _NON_FUNCTION_BUILTIN_TYPES or r_base in _BUILTIN_SUPERTYPES:
                    continue
        return True
    return False


def _ctor_matches_expected(ctor_sig, owner_canonical, has_supers, expected_fn, type_supers=None, type_variances=None, type_param_names=None, type_param_bounds=None, project_types=None, compat_fn=None, type_kinds=None, local_pkg=None, local_types=None):
    """构造器签名与所属类规范名是否满足显式期望函数类型 (exp_params, exp_ret)。"""
    owner_key = ("declared", owner_canonical, False) if owner_canonical else None
    return _callable_matches_expected(
        ctor_sig, owner_key, not has_supers, expected_fn,
        type_supers=type_supers, type_variances=type_variances, type_param_names=type_param_names,
        type_param_bounds=type_param_bounds, project_types=project_types, compat_fn=compat_fn,
        type_kinds=type_kinds, local_pkg=local_pkg, local_types=local_types,
    )


def _fun_matches_expected(fun_sig, expected_fn, type_supers=None, type_variances=None, type_param_names=None, type_param_bounds=None, project_types=None, compat_fn=None, type_kinds=None, local_pkg=None, local_types=None):
    """函数签名与可选显式返回类型是否满足显式期望函数类型 (exp_params, exp_ret)。"""
    return _callable_matches_expected(
        fun_sig, fun_sig.get("return_type"), False, expected_fn,
        type_supers=type_supers, type_variances=type_variances, type_param_names=type_param_names,
        type_param_bounds=type_param_bounds, project_types=project_types, compat_fn=compat_fn,
        type_kinds=type_kinds, local_pkg=local_pkg, local_types=local_types,
    )


def _normalize_type_key(tokens, type_start, end_pos):
    """规范化类型令牌序列：剥离类型注解、与函数类型无关的外层分组括号并归一化 `(T)?` 为 `T?`。"""
    cur, hi = type_start, end_pos
    while cur < hi and tokens[cur][0] == "@":
        cur = skip_annotation(tokens, cur)
    if cur >= hi:
        return None

    def _has_top_arrow(lo, stop):
        p = b = a = 0
        pos = lo
        while pos < stop:
            tk = tokens[pos][0]
            if tk == "(":
                p += 1
            elif tk == ")" and p > 0:
                p -= 1
            elif tk == "[":
                b += 1
            elif tk == "]" and b > 0:
                b -= 1
            elif tk == "<":
                a += 1
            elif tk == ">" and a > 0:
                a -= 1
            elif tk == "->" and p == 0 and b == 0 and a == 0:
                return True
            pos += 1
        return False

    trailing_q = 0
    while True:
        while cur < hi and tokens[cur][0] == "@":
            cur = skip_annotation(tokens, cur)
        if cur < hi and tokens[cur][0] == "(" and skip_balanced(tokens, cur, "(", ")") == hi and not _has_top_arrow(cur + 1, hi - 1):
            cur += 1
            hi -= 1
            continue
        if hi - 1 > cur and tokens[hi - 1][0] == "?" and tokens[cur][0] == "(" and skip_balanced(tokens, cur, "(", ")") == hi - 1 and not _has_top_arrow(cur + 1, hi - 2):
            trailing_q += 1
            cur += 1
            hi -= 2
            continue
        break
    parts = []
    pos = cur
    while pos < hi:
        tk = tokens[pos][0]
        if tk == "@":
            pos = skip_annotation(tokens, pos)
            continue
        parts.append(name(tk) if is_identifier(tk) and tk not in KOTLIN_HARD_KEYWORDS else tk)
        pos += 1
    if not parts:
        return None
    while trailing_q > 0:
        parts.append("?")
        trailing_q -= 1
    return tuple(parts)


def _function_type_sig(tokens, type_start, end_pos, container_names=(), pending_sigs=None, all_types_set=(), package_parts=(), typealiases=None, alias_defs=None, _visited_aliases=(), _type_env=None, imported_aliases=None, project_types=None, star_imports=()):
    """若属性外层类型为非空函数类型（含括号包装、可空返回值、suspend、泛型 typealias 与可空 Receiver.()），返回定参签名。"""
    cur, hi = type_start, end_pos
    while cur < hi:
        while cur < hi and (tokens[cur][0] == "@" or (tokens[cur][0] == "suspend" and _is_suspend_type_prefix(tokens, cur))):
            cur = skip_annotation(tokens, cur) if tokens[cur][0] == "@" else cur + 1
        if cur < hi and tokens[cur][0] == "(":
            close_p = skip_balanced(tokens, cur, "(", ")")
            if close_p == hi:
                cur += 1
                hi -= 1
                continue
            if close_p < hi and tokens[close_p][0] == "?":
                after_q = close_p + 1
                while after_q < hi and tokens[after_q][0] == "?":
                    after_q += 1
                if after_q + 1 < hi and tokens[after_q][0] == "." and tokens[after_q + 1][0] == "(":
                    break
                return None
        break
    if cur >= hi:
        return None
    if tokens[cur][0] == "(":
        close_p = skip_balanced(tokens, cur, "(", ")")
        if close_p < hi and tokens[close_p][0] == "->":
            argc = _count_comma_items(tokens, cur + 1, close_p - 1)
            return _make_fixed_sig(argc, argc)
        rec_dot = close_p
        while rec_dot < hi and tokens[rec_dot][0] == "?":
            rec_dot += 1
        if rec_dot + 1 < hi and tokens[rec_dot][0] == "." and tokens[rec_dot + 1][0] == "(":
            rec_key = (
                _resolve_type_key(
                    tokens, cur, rec_dot, container_names, all_types_set, package_parts,
                    typealiases, imported_aliases=imported_aliases, _type_env=_type_env,
                    alias_defs=alias_defs, project_types=project_types, star_imports=star_imports,
                )
                if (_type_env or pending_sigs is None)
                else (cur, rec_dot, container_names)
            )
            rec_p = rec_dot + 1
            close_p2 = skip_balanced(tokens, rec_p, "(", ")")
            if close_p2 < hi and tokens[close_p2][0] == "->":
                argc = 1 + _count_comma_items(tokens, rec_p + 1, close_p2 - 1)
                return _make_fixed_sig(argc, argc, receiver_type=rec_key, pending_sigs=pending_sigs)
    elif is_type_name(tokens[cur][0]):
        pos = _skip_dotted_type_name(tokens, cur)
        while pos < hi and tokens[pos][0] == "?":
            pos += 1
        if pos + 1 < hi and tokens[pos][0] == "." and tokens[pos + 1][0] == "(":
            rec_key = (
                _resolve_type_key(
                    tokens, cur, pos, container_names, all_types_set, package_parts,
                    typealiases, imported_aliases=imported_aliases, _type_env=_type_env,
                    alias_defs=alias_defs, project_types=project_types, star_imports=star_imports,
                )
                if (_type_env or pending_sigs is None)
                else (cur, pos, container_names)
            )
            rec_p = pos + 1
            close_p2 = skip_balanced(tokens, rec_p, "(", ")")
            if close_p2 < hi and tokens[close_p2][0] == "->":
                argc = 1 + _count_comma_items(tokens, rec_p + 1, close_p2 - 1)
                return _make_fixed_sig(argc, argc, receiver_type=rec_key, pending_sigs=pending_sigs)
        alias_hit = _resolve_alias_target(
            tokens, cur, hi, container_names, all_types_set, package_parts, alias_defs,
            allow_nullable=False, imported_aliases=imported_aliases, typealiases=typealiases,
            project_types=project_types, star_imports=star_imports,
        )
        if alias_hit is not None and alias_hit[0] not in _visited_aliases:
            cand, ta_toks, ta_s, ta_e, ta_cnames, ta_params, arg_slices, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star = alias_hit
            is_foreign = ta_toks is not tokens
            new_env = _qualify_env(_type_env, package_parts, all_types_set) if is_foreign else (dict(_type_env) if _type_env else {})
            pkg_pfx_cur = ".".join(package_parts) if (is_foreign and package_parts) else ""
            for tp_name, (a_s, a_e) in zip(ta_params, arg_slices):
                if tp_name:
                    ak_arg = _resolve_type_key(
                        tokens, a_s, a_e, container_names, all_types_set, package_parts,
                        typealiases, imported_aliases=imported_aliases, _type_env=_type_env,
                        alias_defs=alias_defs, project_types=project_types, star_imports=star_imports,
                    )
                    new_env[tp_name] = _qualify_declared_key(ak_arg, pkg_pfx_cur, all_types_set) if pkg_pfx_cur else ak_arg
            res_sig = _function_type_sig(
                ta_toks, ta_s, ta_e, container_names=ta_cnames, pending_sigs=pending_sigs,
                all_types_set=ta_all_ts, package_parts=ta_pkg_p, typealiases=ta_res_al,
                alias_defs=alias_defs if not is_foreign else None,
                _visited_aliases=(*_visited_aliases, cand),
                _type_env=new_env or None, imported_aliases=ta_imp_al, project_types=project_types,
                star_imports=ta_star,
            )
            if res_sig is not None and is_foreign and ta_pkg_p:
                res_sig = _qualify_sig(res_sig, ".".join(ta_pkg_p), ta_all_ts)
            return res_sig
    return None


def extract_param_entries(tokens, start, end):
    """参数表 tokens[start:end] 中的 (token 下标, 简单名) 列表；忽略类型标注与默认值。"""
    return [(idx, ident) for idx, ident, _ in extract_param_details(tokens, start, end)]


def extract_param_names(tokens, start, end):
    """参数表 tokens[start:end] 中的参数简单名；`:` 之后的类型标注与 `=` 之后的默认值均不收作声明。"""
    return {ident for _, ident in extract_param_entries(tokens, start, end)}


def extract_lambda_param_entries(tokens, brace, arrow):
    """lambda 参数区 tokens[brace+1:arrow] 中的 (token 下标, 简单名) 列表（含解构），忽略 `: Type` 里的类型名。"""
    entries = []
    paren = angle = bracket = brace_depth = colon_paren = 0
    after_colon = False
    last_ident = None
    index = brace + 1
    while index < arrow:
        tok = tokens[index][0]
        if tok == "@":
            index = skip_annotation(tokens, index)
            continue
        if tok == "(":
            paren += 1
            if paren <= 1 and not after_colon:
                last_ident = None
        elif tok == ")":
            if angle == 0 and bracket == 0 and brace_depth == 0 and not after_colon and last_ident is not None:
                entries.append(last_ident)
            last_ident = None
            if paren > 0:
                paren -= 1
                if paren < colon_paren:
                    after_colon = False
                    colon_paren = 0
        elif tok == "<" and after_colon and bracket == 0 and brace_depth == 0:
            angle += 1
        elif tok == ">" and angle > 0 and bracket == 0 and brace_depth == 0:
            angle -= 1
        elif tok == "[":
            bracket += 1
        elif tok == "]" and bracket > 0:
            bracket -= 1
        elif tok == "{":
            brace_depth += 1
        elif tok == "}" and brace_depth > 0:
            brace_depth -= 1
        elif angle == 0 and bracket == 0 and brace_depth == 0 and tok == ":" and not after_colon:
            if last_ident is not None:
                entries.append(last_ident)
                last_ident = None
            after_colon = True
            colon_paren = paren
        elif angle == 0 and bracket == 0 and brace_depth == 0 and (not after_colon or paren <= colon_paren) and tok == ",":
            if not after_colon and last_ident is not None:
                entries.append(last_ident)
            last_ident = None
            after_colon = False
            colon_paren = 0
        elif (angle == 0 and bracket == 0 and brace_depth == 0 and paren <= 1 and not after_colon
              and is_identifier(tok) and tok not in ("val", "var")):
            last_ident = (index, name(tok))
        index += 1
    if not after_colon and last_ident is not None:
        entries.append(last_ident)
    return entries


def extract_lambda_params(tokens, brace, arrow):
    """lambda 参数区 tokens[brace+1:arrow] 中的参数简单名（含解构），忽略 `: Type` 里的类型名。"""
    return {ident for _, ident in extract_lambda_param_entries(tokens, brace, arrow)}


def declare_parameters(found, tokens, start, end, out_prop_spans=None, out_priv_props=None, out_prot_props=None):
    """主构造器里用 val / var 声明的属性名（`:` 之后的类型标注与 `=` 之后默认值里的比较 `<` 除外），返回这些属性名集合。"""
    declared = set()
    index = start
    limit = min(end, len(tokens) - 1)
    paren = angle = bracket = brace = 0
    after_colon = in_default = False
    seg_start = start
    pending_prop = None
    type_start = None
    type_end = None

    def _flush_prop(seg_end):
        if pending_prop is not None and out_prop_spans is not None and type_start is not None:
            t_end = type_end if type_end is not None else seg_end
            if type_start < t_end:
                out_prop_spans[pending_prop] = (type_start, t_end)

    while index < limit:
        tok = tokens[index][0]
        depth_zero = paren == 0 and angle == 0 and bracket == 0 and brace == 0
        if depth_zero and not in_default and tok == "@":
            index = skip_annotation(tokens, index)
            continue
        if tok == "(":
            paren += 1
        elif tok == ")" and paren > 0:
            paren -= 1
        elif tok == "<":
            if paren == 0 and bracket == 0 and brace == 0 and not in_default and after_colon:
                angle += 1
            elif in_default and paren == 0 and bracket == 0 and brace == 0:
                end_gt = find_type_args_end(tokens, index)
                if end_gt is not None:
                    index = end_gt
                    continue
        elif tok == ">" and paren == 0 and bracket == 0 and brace == 0 and not in_default and angle > 0:
            angle -= 1
        elif tok == "[":
            bracket += 1
        elif tok == "]" and bracket > 0:
            bracket -= 1
        elif tok == "{":
            brace += 1
        elif tok == "}" and brace > 0:
            brace -= 1
        elif depth_zero and tok == ":" and not after_colon:
            after_colon = True
            type_start = index + 1
            type_end = None
        elif depth_zero and tok == "=" and not in_default:
            after_colon = True
            in_default = True
            type_end = index
        elif depth_zero and tok == ",":
            _flush_prop(index)
            pending_prop = None
            type_start = None
            type_end = None
            after_colon = False
            in_default = False
            seg_start = index + 1
        elif depth_zero and not after_colon and not in_default and tok in ("val", "var"):
            if is_identifier(tokens[index + 1][0]):
                ident = name(tokens[index + 1][0])
                found.names.add(ident)
                declared.add(ident)
                pending_prop = ident
                p_mods, _ = _preceding_modifier_scan(tokens, index, min_index=seg_start)
                p_mod_set = {tokens[m][0] for m in p_mods}
                if out_priv_props is not None and "private" in p_mod_set:
                    out_priv_props.add(ident)
                elif out_prot_props is not None and "protected" in p_mod_set:
                    out_prot_props.add(ident)
        index += 1
    _flush_prop(limit)
    return declared


def _preceding_modifier_scan(tokens, index, min_index=0):
    """声明关键字 tokens[index] 紧前面的修饰符下标列表，以及跳过全部修饰符与注解后的起始下标。"""
    indices = []
    while index > min_index:
        token = tokens[index - 1][0]
        if token in DECLARATION_MODIFIERS:
            cand = index - 1
            if cand > min_index and tokens[cand - 1][0] in _NON_DECL_BEFORE_MODIFIER:
                break
            indices.append(cand)
            index = cand
            continue
        cursor = index - 1
        if token == "]":
            cursor -= 1
            depth = 1
            while cursor >= min_index and depth > 0:
                if tokens[cursor][0] == "]":
                    depth += 1
                elif tokens[cursor][0] == "[":
                    depth -= 1
                cursor -= 1
            if cursor >= min_index + 2 and tokens[cursor][0] == ":" and tokens[cursor - 1][0] in USE_SITE_TARGETS and tokens[cursor - 2][0] == "@":
                index = cursor - 2
                continue
            if cursor >= min_index and tokens[cursor][0] == "@":
                index = cursor
                continue
            break
        if token == ")":
            cursor -= 1
            depth = 1
            while cursor >= min_index and depth > 0:
                if tokens[cursor][0] == ")":
                    depth += 1
                elif tokens[cursor][0] == "(":
                    depth -= 1
                cursor -= 1
        if cursor >= min_index and tokens[cursor][0] == ">":
            cursor -= 1
            depth = 1
            while cursor >= min_index and depth > 0:
                if tokens[cursor][0] == ">":
                    depth += 1
                elif tokens[cursor][0] == "<":
                    depth -= 1
                cursor -= 1
        if cursor < min_index or not is_identifier(tokens[cursor][0]):
            break
        cursor -= 1
        while cursor >= min_index + 1 and tokens[cursor][0] == "." and is_identifier(tokens[cursor - 1][0]):
            cursor -= 2
        if cursor >= min_index + 2 and tokens[cursor][0] == ":" and tokens[cursor - 1][0] in USE_SITE_TARGETS and tokens[cursor - 2][0] == "@":
            index = cursor - 2
        elif cursor >= min_index and tokens[cursor][0] == "@":
            index = cursor
        else:
            break
    return indices, index


def has_private_modifier(tokens, index, min_index=0):
    """声明关键字 tokens[index] 紧前面的修饰符与注解里有没有 private（支持无括号注解 `@Ann`、成组 `@[...]` 与 `@use:...`）。"""
    return any(tokens[i][0] == "private" for i in _preceding_modifier_scan(tokens, index, min_index=min_index)[0])


def _member_sig_tail(tokens, index):
    """fun / val / var 参数或成员名之后可选的 `: Type` 与 `where` 约束，返回之后的下标。"""
    total = len(tokens)
    if index < total and tokens[index][0] == ":":
        index = skip_type(tokens, index + 1)
    if index < total and tokens[index][0] == "where":
        index = skip_where(tokens, index)
    return index


def _scan_property_accessors(tokens, acc_pos):
    """从属性末尾 acc_pos 起识别至多两个访问器，返回 ([(kind, acc_idx, mod_idxs, s_entries, body_kind, body_pos, body_end)], end_pos)。"""
    total = len(tokens)
    found = []
    for _ in range(2):
        if acc_pos < total and tokens[acc_pos][0] == ";":
            acc_pos += 1
        mod_idxs = []
        cur_acc = acc_pos
        while cur_acc < total and (tokens[cur_acc][0] == "@" or tokens[cur_acc][0] in DECLARATION_MODIFIERS):
            if tokens[cur_acc][0] == "@":
                cur_acc = skip_annotation(tokens, cur_acc)
            else:
                if tokens[cur_acc][0] in VISIBILITY_MODIFIERS:
                    mod_idxs.append(cur_acc)
                cur_acc += 1
        if cur_acc < total and tokens[cur_acc][0] == "get":
            if cur_acc + 1 < total and tokens[cur_acc + 1][0] == "(":
                if cur_acc + 2 < total and tokens[cur_acc + 2][0] == ")":
                    body_pos = cur_acc + 3
                    if body_pos < total and tokens[body_pos][0] == ":":
                        body_pos = skip_type(tokens, body_pos + 1)
                    if body_pos < total and tokens[body_pos][0] == "{":
                        acc_pos = skip_balanced(tokens, body_pos, "{", "}")
                        found.append(("get", cur_acc, mod_idxs, (), "{", body_pos, acc_pos))
                    elif body_pos < total and tokens[body_pos][0] == "=":
                        acc_pos = skip_delegation(tokens, body_pos + 1, allow_trailing_brace=True)
                        found.append(("get", cur_acc, mod_idxs, (), "=", body_pos, acc_pos))
                    else:
                        acc_pos = body_pos
                        found.append(("get", cur_acc, mod_idxs, (), None, body_pos, acc_pos))
                    continue
                break
            acc_pos = cur_acc + 1
            found.append(("get", cur_acc, mod_idxs, (), None, acc_pos, acc_pos))
            continue
        if cur_acc < total and tokens[cur_acc][0] == "set":
            if cur_acc + 1 < total and tokens[cur_acc + 1][0] == "(":
                close_s = skip_balanced(tokens, cur_acc + 1, "(", ")")
                s_entries = extract_param_entries(tokens, cur_acc + 2, close_s - 1)
                if close_s < total and tokens[close_s][0] == "{":
                    acc_pos = skip_balanced(tokens, close_s, "{", "}")
                    found.append(("set", cur_acc, mod_idxs, s_entries, "{", close_s, acc_pos))
                elif close_s < total and tokens[close_s][0] == "=":
                    acc_pos = skip_delegation(tokens, close_s + 1, allow_trailing_brace=True)
                    found.append(("set", cur_acc, mod_idxs, s_entries, "=", close_s, acc_pos))
                else:
                    acc_pos = close_s
                    found.append(("set", cur_acc, mod_idxs, s_entries, None, close_s, acc_pos))
                continue
            acc_pos = cur_acc + 1
            found.append(("set", cur_acc, mod_idxs, (), None, acc_pos, acc_pos))
            continue
        break
    return found, acc_pos


def _step_enum_entries(tokens, index, state, on_entry):
    """推进枚举体常量头状态：遇到 `;` 退出，`,` 重置下一项预期，项名后若有 `{` 回调 on_entry(name_idx, brace_idx_or_none)。"""
    tok = tokens[index][0]
    if tok == ";":
        state["in_enum_entries"] = False
        state["expect_enum_entry"] = False
        return "semi"
    if tok == ",":
        state["expect_enum_entry"] = True
        return "comma"
    if state.get("expect_enum_entry") and index >= state.get("enum_ann_end", -1):
        if tok == "@":
            state["enum_ann_end"] = skip_annotation(tokens, index)
        elif is_identifier(tok) and tok not in KOTLIN_HARD_KEYWORDS:
            state["expect_enum_entry"] = False
            entry_cur = index + 1
            if entry_cur < len(tokens) and tokens[entry_cur][0] == "(":
                entry_cur = skip_balanced(tokens, entry_cur, "(", ")")
            brace_idx = entry_cur if entry_cur < len(tokens) and tokens[entry_cur][0] == "{" else None
            on_entry(index, brace_idx)
    return None


def _subst_sig_with_map(sig, subst):
    if not subst:
        return sig
    blocked_tps = {tp for tp, (proj, _) in subst.items() if proj in ("*", "out")}
    if blocked_tps:
        for pt in sig.get("param_types", ()):
            if pt is not None and pt[0] == "ext" and pt[1] and len(pt[1]) == 1 and pt[1][0] in blocked_tps:
                return None
    out = dict(sig)
    if "_src_sig_id" not in out:
        out["_src_sig_id"] = id(sig)
    boxed_varargs = set(sig.get("_boxed_vararg_slots", ()))
    params_s = sig.get("params", ())
    orig_pts = sig.get("param_types", ())
    for idx_p, (_, _, is_va) in enumerate(params_s):
        if is_va and idx_p < len(orig_pts):
            orig_pt = orig_pts[idx_p]
            if (orig_pt is None or orig_pt[0] != "ext"
                    or not orig_pt[1] or len(orig_pt[1]) != 1
                    or orig_pt[1][0] not in _PRIMITIVE_SCALAR_TYPES or orig_pt[2]):
                boxed_varargs.add(idx_p)
    if boxed_varargs:
        out["_boxed_vararg_slots"] = frozenset(boxed_varargs)
    if "param_types" in out:
        out["param_types"] = tuple(_subst_type_key(pt, subst) for pt in out["param_types"])
    if "return_type" in out:
        out["return_type"] = _subst_type_key(out["return_type"], subst)
    if "receiver_type" in out:
        out["receiver_type"] = _subst_type_key(out["receiver_type"], subst)
    if "_tp_mvars" in out:
        out["_tp_mvars"] = tuple(_subst_type_key(mv, subst) for mv in out["_tp_mvars"])
    if "param_fn_expectations" in out:
        out["param_fn_expectations"] = tuple(
            (
                tuple(_subst_type_key(pk, subst) for pk in exp[0]),
                _subst_type_key(exp[1], subst),
                *(exp[2:] if len(exp) >= 3 else ()),
            ) if exp is not None else None
            for exp in out["param_fn_expectations"]
        )
    if out.get("without_receiver_sig") is not None:
        ws_sub = _subst_sig_with_map(out["without_receiver_sig"], subst)
        if ws_sub is None:
            return None
        out["without_receiver_sig"] = ws_sub
    return out


def _extract_tp_arg_bindings(p_type, arg_k, tp_set, out_map, type_supers=None, type_param_names=None, project_types=None):
    return _extract_generic_bindings(
        p_type, arg_k, tp_set, out_map, match_mvar=False,
        type_supers=type_supers, type_param_names=type_param_names, project_types=project_types,
    )


def _compute_common_super_key(keys, has_null, type_supers=None, type_param_names=None, type_variances=None, project_types=None, _depth=0):
    if not keys:
        return None
    m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
    m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
    m_vars = {**(type_variances or {}), **((project_types or {}).get("type_variances") or {})}

    def _ext_ancestors_with_args(start_base, start_args_set):
        out = {}
        seen = set()
        q = [(start_base, a) for a in (start_args_set or {()})]
        steps = 0
        while q and steps < 64:
            steps += 1
            cur, cur_args = q.pop()
            if cur == "Any" or (cur, cur_args) in seen:
                continue
            seen.add((cur, cur_args))
            out.setdefault(("ext", cur), set()).add(cur_args)
            for sup in _EXTERNAL_SUPERTYPES.get(cur, ()):
                if sup == "Any":
                    continue
                if (cur, sup) in _EXTERNAL_GENERIC_SUPERS:
                    n_args = _EXTERNAL_GENERIC_SUPERS[(cur, sup)]
                elif sup == "Comparable" and cur in _BUILTIN_SUPERTYPES:
                    n_args = (("", ("ext", (cur,), False)),)
                else:
                    n_args = ()
                if (sup, n_args) not in seen:
                    q.append((sup, n_args))
            for sup in _BUILTIN_SUPERTYPES.get(cur, ()):
                if sup == "Any":
                    continue
                if sup in _SINGLE_ARG_COLLECTION_SUPERS.get(cur, ()) or (cur, sup) in _TWO_ARG_COLLECTION_SUPERS:
                    n_args = cur_args
                elif sup == "Comparable" and not cur_args:
                    n_args = (("", ("ext", (cur,), False)),)
                else:
                    n_args = ()
                if (sup, n_args) not in seen:
                    q.append((sup, n_args))
        return out

    def _reachable_map(k_item):
        res = {}
        kk, kv, _ = k_item
        if kk == "captured_out":
            return _reachable_map((kv[0], kv[1], k_item[2] or kv[2]))
        if kk == "captured_in":
            return {}
        if kk == "intersection":
            for sub in kv:
                if sub is not None:
                    for node, aset in _reachable_map(sub).items():
                        res.setdefault(node, set()).update(aset)
            return res
        if kk == "declared":
            db, da = _declared_split(kv)
            dr, eh = _reach_declared_supers(db, da, type_supers=m_supers, type_param_names=m_pnames)
            for cname, inst_set in dr.items():
                res.setdefault(("declared", cname), set()).update(inst_set)
            for e_base, e_args_set in eh.items():
                if e_base == "Any":
                    continue
                for enode, easet in _ext_ancestors_with_args(e_base, e_args_set).items():
                    res.setdefault(enode, set()).update(easet)
            return res
        if kk == "ext" and kv:
            eb, ea = _ext_split(kv)
            if eb == "Any":
                return res
            if project_types and eb in project_types.get("all_declared", ()):
                return _reachable_map(("declared", (eb, ea) if ea else eb, k_item[2]))
            return _ext_ancestors_with_args(eb, {ea})
        return res

    r_maps = [_reachable_map(k_item) for k_item in keys]
    if any(not rm for rm in r_maps):
        return None
    common_nodes = set(r_maps[0].keys())
    for rm in r_maps[1:]:
        common_nodes &= rm.keys()
    if not common_nodes:
        return None

    anc_cache = {}

    def _strict_ancestors(node):
        if node in anc_cache:
            return anc_cache[node]
        nk, nb = node
        if nk == "declared":
            dr, eh = _reach_declared_supers(nb, (), type_supers=m_supers, type_param_names=m_pnames)
            ancs = {("declared", c) for c in dr}
            for eb in eh:
                if eb != "Any":
                    ancs.update(_ext_ancestors_with_args(eb, {()}).keys())
        else:
            ancs = set(_ext_ancestors_with_args(nb, {()}).keys())
        ancs.discard(node)
        anc_cache[node] = ancs
        return ancs

    minimal_nodes = sorted(
        node for node in common_nodes
        if not any(node in _strict_ancestors(other) for other in common_nodes if other != node)
    )
    if not minimal_nodes:
        return None

    result_keys = []
    for node in minimal_nodes:
        nk, nb = node
        branch_args = [
            min(rm[node], key=repr) if rm[node] else ()
            for rm in r_maps
        ]
        combined_args = ()
        if branch_args and all(ba for ba in branch_args) and len({len(ba) for ba in branch_args}) == 1:
            arity = len(branch_args[0])
            decl_vars = m_vars.get(nb, ()) if nk == "declared" else _BUILTIN_TYPE_VARIANCES.get(nb, ())
            c_list = []
            for idx in range(arity):
                col = [ba[idx] for ba in branch_args]
                dvar = decl_vars[idx] if idx < len(decl_vars) else ""
                if all(item == col[0] for item in col):
                    c_list.append(col[0])
                elif (dvar == "in" and all(p in ("", "in") and ak is not None for p, ak in col)) or all(p == "in" and ak is not None for p, ak in col):
                    aks = [ak for _, ak in col]
                    best_lb = None
                    for cand in aks:
                        if all(
                            _type_compatible(
                                cand, other, type_supers=m_supers, type_variances=m_vars,
                                type_param_names=m_pnames, project_types=project_types,
                            )
                            for other in aks
                        ):
                            if best_lb is None or (
                                _type_compatible(
                                    best_lb, cand, type_supers=m_supers, type_variances=m_vars,
                                    type_param_names=m_pnames, project_types=project_types,
                                ) and not _type_compatible(
                                    cand, best_lb, type_supers=m_supers, type_variances=m_vars,
                                    type_param_names=m_pnames, project_types=project_types,
                                )
                            ):
                                best_lb = cand
                    if best_lb is not None:
                        lb = best_lb
                    else:
                        flat_aks = []
                        for ak in aks:
                            if ak[0] == "intersection":
                                for sub_ak in ak[1]:
                                    if sub_ak is not None:
                                        flat_aks.append(sub_ak)
                            else:
                                flat_aks.append(ak)
                        uniq_aks = tuple(sorted(set(flat_aks), key=repr))
                        if len(uniq_aks) == 1:
                            lb = uniq_aks[0]
                        elif uniq_aks:
                            lb = ("intersection", uniq_aks, all(ak[2] for ak in aks))
                        else:
                            lb = ("ext", ("Nothing",), all(ak[2] for ak in aks))
                    c_list.append(("" if dvar == "in" else "in", lb))
                elif _depth < 2 and all(p in ("", "out") and ak is not None for p, ak in col):
                    cs_arg = _compute_common_super_key(
                        [ak for _, ak in col], any(ak[2] for _, ak in col),
                        type_supers=m_supers, type_param_names=m_pnames,
                        type_variances=m_vars, project_types=project_types, _depth=_depth + 1,
                    )
                    if cs_arg is not None:
                        c_list.append(("" if dvar == "out" else "out", cs_arg))
                    else:
                        c_list.append(("*", None))
                else:
                    c_list.append(("*", None))
            combined_args = tuple(c_list)
        if nk == "declared":
            result_keys.append(("declared", (nb, combined_args) if combined_args else nb, False))
        else:
            result_keys.append(("ext", (nb, "<", combined_args) if combined_args else (nb,), False))

    result_keys = sorted(set(result_keys), key=repr)
    if len(result_keys) == 1:
        rk = result_keys[0]
        return (rk[0], rk[1], has_null)
    return ("intersection", tuple(result_keys), has_null)


def _infer_ctor_or_object_rhs_key(
    tokens, rhs_s, rhs_e, container_names, all_types_set, package_parts, typealiases,
    alias_defs=None, imported_aliases=None, project_types=None,
    local_ctor_sigs_fn=None, local_tp_names=None, object_names=(),
    companion_invoke_canons=(), is_fun_name_fn=None, lookup_var_type_fn=None,
    local_type_supers=None, local_type_variances=None, local_type_param_bounds=None,
    companion_invoke_sigs=None, is_owner_fn=None, lookup_call_ret_fn=None, _depth=0, star_imports=(),
    local_type_kinds=None,
):
    rl, rh = rhs_s, rhs_e
    while rl < rh and tokens[rl][0] == "(" and skip_balanced(tokens, rl, "(", ")") == rh:
        rl += 1
        rh -= 1
    if rl >= rh or not is_type_name(tokens[rl][0]):
        return None
    t_end = _skip_dotted_type_name(tokens, rl)
    cand_k = _resolve_type_key(
        tokens, rl, t_end, container_names, all_types_set, package_parts, typealiases,
        imported_aliases=imported_aliases, alias_defs=alias_defs, project_types=project_types,
        star_imports=star_imports,
    )
    if cand_k is None or cand_k[0] != "declared":
        return None
    cb, exp_args = _declared_split(cand_k[1])
    pkg_pfx = ".".join(package_parts)
    fqn_cb = f"{pkg_pfx}.{cb}" if pkg_pfx and "." not in cb else cb
    if t_end == rh:
        if not exp_args and (cb in object_names or (project_types and fqn_cb in project_types.get("object_names", ()))):
            return cand_k
        return None
    parens_span = None
    after_p = t_end
    if after_p < rh and tokens[after_p][0] == "(":
        p_close = skip_balanced(tokens, after_p, "(", ")")
        if p_close > rh:
            return None
        parens_span = (after_p + 1, p_close - 1)
        after_p = p_close
    trailing_brace = None
    probe_tr = _skip_trailing_lambda_prefix(tokens, after_p)
    if probe_tr < rh and tokens[probe_tr][0] == "{" and skip_balanced(tokens, probe_tr, "{", "}") == rh:
        trailing_brace = probe_tr
    elif after_p != rh or parens_span is None:
        return None
    if is_fun_name_fn is not None and is_fun_name_fn(rl, t_end):
        return None
    if cb in object_names or (project_types and fqn_cb in project_types.get("object_names", ())):
        return None
    has_comp_inv = cb in companion_invoke_canons or (project_types and fqn_cb in project_types.get("companion_invoke_canons", ()))
    ctor_list = local_ctor_sigs_fn(cb) if local_ctor_sigs_fn is not None else ()
    if not ctor_list and project_types:
        ctor_list = project_types.get("ctor_sigs", {}).get(cb, ())
        if not ctor_list and pkg_pfx and "." not in cb:
            ctor_list = project_types.get("ctor_sigs", {}).get(fqn_cb, ())
    comp_inv_sigs = ()
    if companion_invoke_sigs:
        in_own = is_owner_fn is not None and is_owner_fn(cb)
        comp_inv_sigs = tuple(s for s in companion_invoke_sigs.get(cb, ()) if in_own or not s.get("_is_private"))
    if not comp_inv_sigs and project_types:
        comp_inv_sigs = project_types.get("companion_invoke_sigs", {}).get(cb, ())
        if not comp_inv_sigs and pkg_pfx and "." not in cb:
            comp_inv_sigs = project_types.get("companion_invoke_sigs", {}).get(fqn_cb, ())
    tp_names = (local_tp_names or {}).get(cb, ())
    if not tp_names and project_types:
        tp_names = project_types.get("type_param_names", {}).get(cb, ())
        if not tp_names and pkg_pfx and "." not in cb:
            tp_names = project_types.get("type_param_names", {}).get(fqn_cb, ())
    tp_bounds = (local_type_param_bounds or {}).get(cb, ())
    if not tp_bounds and project_types:
        tp_bounds = project_types.get("type_param_bounds", {}).get(cb, ())
        if not tp_bounds and pkg_pfx and "." not in cb:
            tp_bounds = project_types.get("type_param_bounds", {}).get(fqn_cb, ())
    alias_target_k = None
    if not exp_args and not ctor_list and not has_comp_inv:
        ta_info = None
        if alias_defs and cb in alias_defs and alias_defs[cb][3]:
            ta_s, ta_e, ta_cnames, ta_params = alias_defs[cb]
            ta_info = (cb, tokens, ta_s, ta_e, ta_cnames, ta_params, all_types_set, package_parts, imported_aliases, typealiases, star_imports, alias_defs)
        elif project_types and project_types.get("alias_defs"):
            p_defs = project_types["alias_defs"]
            ta_key = cb if cb in p_defs else (fqn_cb if fqn_cb in p_defs else None)
            if ta_key and p_defs[ta_key][4]:
                pa_toks, ta_s, ta_e, ta_cnames, ta_params, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star = p_defs[ta_key]
                ta_info = (ta_key, pa_toks, ta_s, ta_e, ta_cnames, ta_params, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star, None)
        if ta_info is not None:
            ta_key, ta_toks, ta_s, ta_e, ta_cnames, ta_params, ta_all_ts, ta_pkg_p, ta_imp_al, ta_res_al, ta_star, ta_adefs = ta_info
            ta_env = {tp_n: ("ext", (tp_n,), False) for tp_n in ta_params if tp_n}
            ta_res_k = _resolve_type_key(
                ta_toks, ta_s, ta_e, ta_cnames, ta_all_ts, ta_pkg_p, ta_res_al,
                imported_aliases=ta_imp_al, _type_env=ta_env, alias_defs=ta_adefs,
                _visited_aliases=(ta_key,), project_types=project_types, star_imports=ta_star,
            )
            if ta_res_k is not None and ta_toks is not tokens and ta_pkg_p:
                ta_res_k = _qualify_declared_key(ta_res_k, ".".join(ta_pkg_p), ta_all_ts)
            if ta_res_k is not None and ta_res_k[0] == "declared" and not ta_res_k[2]:
                t_cb, t_args = _declared_split(ta_res_k[1])
                t_fqn = f"{pkg_pfx}.{t_cb}" if pkg_pfx and "." not in t_cb else t_cb
                t_ctors = local_ctor_sigs_fn(t_cb) if local_ctor_sigs_fn is not None else ()
                if not t_ctors and project_types:
                    t_ctors = project_types.get("ctor_sigs", {}).get(t_cb, ())
                    if not t_ctors and t_fqn != t_cb:
                        t_ctors = project_types.get("ctor_sigs", {}).get(t_fqn, ())
                t_tp_names = (local_tp_names or {}).get(t_cb, ())
                if not t_tp_names and project_types:
                    t_tp_names = project_types.get("type_param_names", {}).get(t_cb, ())
                    if not t_tp_names and t_fqn != t_cb:
                        t_tp_names = project_types.get("type_param_names", {}).get(t_fqn, ())
                t_tp_bounds = (local_type_param_bounds or {}).get(t_cb, ())
                if not t_tp_bounds and project_types:
                    t_tp_bounds = project_types.get("type_param_bounds", {}).get(t_cb, ())
                    if not t_tp_bounds and t_fqn != t_cb:
                        t_tp_bounds = project_types.get("type_param_bounds", {}).get(t_fqn, ())
                if t_ctors:
                    ta_sub = {tp_n: ak for tp_n, ak in zip(t_tp_names, t_args) if tp_n}
                    ctor_list = [s for s in (_subst_sig_with_map(cs, ta_sub) for cs in t_ctors) if s is not None]
                    tp_names = ta_params
                    ta_param_set = {t for t in ta_params if t}
                    bounds_by_ta = {}
                    for idx_tb, (_, a_k) in enumerate(t_args):
                        if idx_tb < len(t_tp_bounds) and t_tp_bounds[idx_tb] is not None and a_k is not None and a_k[0] == "ext" and a_k[1] and len(a_k[1]) == 1 and a_k[1][0] in ta_param_set:
                            bounds_by_ta.setdefault(a_k[1][0], _subst_type_key(t_tp_bounds[idx_tb], ta_sub))
                    tp_bounds = tuple(bounds_by_ta.get(t) for t in tp_names)
                    alias_target_k = ta_res_k
    if not ctor_list and not has_comp_inv:
        return None
    tp_set = {t for t in tp_names if t}

    def _mask_tp(tk):
        if tk is None or not tp_set:
            return tk
        k, v, n = tk
        if k == "ext" and v and len(v) == 1 and v[0] in tp_set:
            return None
        if k == "declared":
            _, args = _declared_split(v)
            if args and any(ak is not None and ak[0] == "ext" and ak[1] and ak[1][0] in tp_set for _, ak in args):
                return None
        if k == "ext" and v:
            _, args = _ext_split(v)
            if args and any(ak is not None and ak[0] == "ext" and ak[1] and ak[1][0] in tp_set for _, ak in args):
                return None
        return tk

    resolve_arg_t = lambda s, e: _resolve_type_key(
        tokens, s, e, container_names, all_types_set, package_parts, typealiases,
        imported_aliases=imported_aliases, alias_defs=alias_defs, project_types=project_types,
        star_imports=star_imports,
    )
    common_sup_cb = lambda ks, hn: _compute_common_super_key(
        ks, hn, type_supers=local_type_supers, type_param_names=local_tp_names,
        type_variances=local_type_variances, project_types=project_types,
    )
    sub_ctor_fn = (
        lambda s0, e0: _infer_ctor_or_object_rhs_key(
            tokens, s0, e0, container_names, all_types_set, package_parts, typealiases,
            alias_defs=alias_defs, imported_aliases=imported_aliases, project_types=project_types,
            local_ctor_sigs_fn=local_ctor_sigs_fn, local_tp_names=local_tp_names,
            object_names=object_names, companion_invoke_canons=companion_invoke_canons,
            is_fun_name_fn=is_fun_name_fn, lookup_var_type_fn=lookup_var_type_fn,
            local_type_supers=local_type_supers, local_type_variances=local_type_variances,
            local_type_param_bounds=local_type_param_bounds, companion_invoke_sigs=companion_invoke_sigs,
            is_owner_fn=is_owner_fn, lookup_call_ret_fn=lookup_call_ret_fn,
            _depth=_depth + 1, star_imports=star_imports,
            local_type_kinds=local_type_kinds,
        )
    ) if _depth < 128 else None
    parsed_args = _parse_parens_call_args(
        tokens, parens_span[0], parens_span[1], resolve_type_fn=resolve_arg_t,
        lookup_var_type_fn=lookup_var_type_fn, common_super_fn=common_sup_cb,
        infer_ctor_fn=sub_ctor_fn, lookup_call_ret_fn=lookup_call_ret_fn,
    ) if parens_span is not None else ()
    has_lambda_val = False
    if trailing_brace is not None:
        tb_parsed = _parse_parens_call_args(
            tokens, trailing_brace, rh, resolve_type_fn=resolve_arg_t,
            lookup_var_type_fn=lookup_var_type_fn, common_super_fn=common_sup_cb,
            infer_ctor_fn=sub_ctor_fn, lookup_call_ret_fn=lookup_call_ret_fn,
        )
        has_lambda_val = tb_parsed[0][3] if (len(tb_parsed) == 1 and tb_parsed[0][2] == "lambda" and tb_parsed[0][3] is not None) else True
    ctor_match_kw = dict(
        type_supers=local_type_supers, type_variances=local_type_variances,
        type_param_names=local_tp_names, type_param_bounds=local_type_param_bounds,
        project_types=project_types, type_kinds=local_type_kinds,
    )
    ctor_compat = lambda a, r: _type_compatible(a, r, **ctor_match_kw)
    fake_exp_targs = tuple(ak for p, ak in exp_args) if (exp_args and all(p == "" and ak is not None for p, ak in exp_args)) else ()
    fake_call = (parsed_args, has_lambda_val, len(exp_args) if exp_args else 0, fake_exp_targs)

    def _extract_from_slots_local(target_sig, boxed_slots_set, target_tp_set, match_mvar, contra_map=None):
        return _extract_from_slots(
            fake_call, target_sig, boxed_slots_set, target_tp_set,
            match_mvar=match_mvar, match_kw=ctor_match_kw, contra_map=contra_map,
        )

    def _reduce_inferred(inf_map):
        return _reduce_inferred_tp_map(inf_map, common_sup_cb)

    bound_failed = False
    exp_ok = True
    tp_subst = None
    if exp_args and tp_names:
        if len(exp_args) != len(tp_names):
            exp_ok = False
        elif any(p != "" for p, _ in exp_args):
            exp_ok = False
        else:
            tp_subst = {tp: (p, ak) for tp, (p, ak) in zip(tp_names, exp_args) if tp}
            for idx_b, (_, ak) in enumerate(exp_args):
                if idx_b < len(tp_bounds) and tp_bounds[idx_b] is not None and ak is not None:
                    req_b = _subst_type_key(tp_bounds[idx_b], tp_subst)
                    if not ctor_compat(ak, req_b):
                        exp_ok = False
                        bound_failed = True
                        break
    for csig in (ctor_list if exp_ok else ()):
        masked_sig = dict(csig)
        pts = csig.get("param_types", ())
        if exp_args and tp_subst:
            sub_sig = _subst_sig_with_map(csig, tp_subst)
            if sub_sig is None:
                continue
            masked_sig = sub_sig
        elif pts and not exp_args and tp_set:
            boxed_slots = _vararg_boxed_slots_for_sig(csig)
            if boxed_slots:
                masked_sig["_boxed_vararg_slots"] = boxed_slots
            masked_sig["param_types"] = tuple(_mask_tp(pt) for pt in pts)
        if not _matches_sig(fake_call, masked_sig, compat_fn=ctor_compat, match_kw=ctor_match_kw):
            continue
        if exp_args or not tp_set:
            return alias_target_k or cand_k
        ctor_contra = {}
        inferred_lists = _extract_from_slots_local(
            csig, masked_sig.get("_boxed_vararg_slots", ()), tp_set, match_mvar=False, contra_map=ctor_contra,
        )
        if inferred_lists or ctor_contra:
            pseudo_sig = {
                "_tp_mvars": tuple(
                    ("mvar", (tp, (tp_bounds[idx_b],) if idx_b < len(tp_bounds) and tp_bounds[idx_b] is not None else ()), False)
                    for idx_b, tp in enumerate(tp_names)
                ),
            }
            resolved_tp = _solve_tp_subst(pseudo_sig, inferred_lists, ctor_contra, common_sup_cb, ctor_compat)
            if tp_bounds:
                for _bpass in range(max(1, len(tp_names))):
                    changed_tp = False
                    for idx_b, tp in enumerate(tp_names):
                        if tp not in resolved_tp or idx_b >= len(tp_bounds) or tp_bounds[idx_b] is None:
                            continue
                        tb = tp_bounds[idx_b]
                        cur_subst = {n: ("", resolved_tp[n]) for n in tp_names if n in resolved_tp}
                        req_b = _subst_type_key(tb, cur_subst)
                        if ctor_compat(resolved_tp[tp], req_b):
                            continue
                        extra_deps = {}
                        tb_items = tb[1] if tb[0] == "intersection" else (tb,)
                        for tb_item in tb_items:
                            if tb_item is None:
                                continue
                            if tb_item[0] == "ext" and tb_item[1] and len(tb_item[1]) == 1 and tb_item[1][0] in resolved_tp and tb_item[1][0] != tp:
                                extra_deps.setdefault(tb_item[1][0], []).append(resolved_tp[tp])
                            else:
                                for u_cand in _self_ref_witness_candidates(
                                    resolved_tp[tp], type_supers=local_type_supers,
                                    type_param_names=local_tp_names, project_types=project_types,
                                ):
                                    _extract_tp_arg_bindings(
                                        tb_item, u_cand, tp_set - {tp}, extra_deps,
                                        type_supers=local_type_supers, type_param_names=local_tp_names, project_types=project_types,
                                    )
                        for dep, dep_ks in extra_deps.items():
                            if dep in resolved_tp:
                                widen_k = common_sup_cb([resolved_tp[dep], *dep_ks], resolved_tp[dep][2] or any(k[2] for k in dep_ks))
                                if widen_k is not None and widen_k != resolved_tp[dep]:
                                    resolved_tp[dep] = widen_k
                                    changed_tp = True
                        cur_subst = {n: ("", resolved_tp[n]) for n in tp_names if n in resolved_tp}
                        req_b = _subst_type_key(tb, cur_subst)
                        if not ctor_compat(resolved_tp[tp], req_b) and _key_has_type_name(tb, tp):
                            for w_cand in _self_ref_witness_candidates(
                                resolved_tp[tp], type_supers=local_type_supers,
                                type_param_names=local_tp_names, project_types=project_types,
                            ):
                                w_subst = {**cur_subst, tp: ("", w_cand)}
                                if ctor_compat(w_cand, _subst_type_key(tb, w_subst)):
                                    resolved_tp[tp] = w_cand
                                    changed_tp = True
                                    break
                    if not changed_tp:
                        break
                inferred_subst = {tp: ("", resolved_tp[tp]) for tp in tp_names if tp in resolved_tp}
                bounds_ok = True
                for idx_b, tp in enumerate(tp_names):
                    if tp in resolved_tp and idx_b < len(tp_bounds) and tp_bounds[idx_b] is not None:
                        req_b = _subst_type_key(tp_bounds[idx_b], inferred_subst)
                        if not ctor_compat(resolved_tp[tp], req_b):
                            bounds_ok = False
                            bound_failed = True
                            break
                if not bounds_ok:
                    continue
            resolved_args_list = []
            for tp in tp_names:
                if tp not in resolved_tp:
                    resolved_args_list.append(("*", None))
                elif resolved_tp[tp] is not None and resolved_tp[tp][0] == "intersection":
                    resolved_args_list.append(("out", resolved_tp[tp]))
                else:
                    resolved_args_list.append(("", resolved_tp[tp]))
            inst_args = tuple(resolved_args_list)
            if alias_target_k is not None:
                final_sub = {tp: (("", resolved_tp[tp]) if tp in resolved_tp else ("*", None)) for tp in tp_names if tp}
                return _subst_type_key(alias_target_k, final_sub)
            return ("declared", (cb, inst_args), False)
        return alias_target_k or cand_k
    matched_comp = []
    for cisig in comp_inv_sigs:
        if not _matches_sig(fake_call, cisig, compat_fn=ctor_compat, match_kw=ctor_match_kw):
            continue
        if fake_exp_targs:
            _, eff_cisig = _bind_explicit_sig_type_args(cisig, fake_exp_targs, compat_fn=ctor_compat)
        else:
            eff_cisig = cisig
        matched_comp.append(eff_cisig)
    if matched_comp:
        win_sig = _pick_most_specific_sig(matched_comp, fake_call, compat_fn=ctor_compat, match_kw=ctor_match_kw)
        if win_sig is not None:
            c_rt = win_sig.get("return_type")
            if c_rt is not None and not fake_exp_targs and win_sig.get("_tp_names"):
                win_tps = {t for t in win_sig["_tp_names"] if t}
                win_contra = {}
                win_inf = _extract_from_slots_local(
                    win_sig, win_sig.get("_boxed_vararg_slots", ()), win_tps, match_mvar=True, contra_map=win_contra,
                )
                if win_inf or win_contra:
                    res_win_m = _solve_tp_subst(win_sig, win_inf, win_contra, common_sup_cb, ctor_compat)
                    for mv in win_sig.get("_tp_mvars", ()):
                        if mv is not None and mv[0] == "mvar":
                            m_tp, m_bs = mv[1]
                            if m_tp in res_win_m and _bounds_has_mvar_ref(m_bs, m_tp):
                                w_cands = _self_ref_witness_candidates(
                                    res_win_m[m_tp], type_supers=local_type_supers,
                                    type_param_names=local_tp_names, project_types=project_types,
                                )
                                for w_c in w_cands:
                                    w_map = {**res_win_m, m_tp: w_c}
                                    if all(
                                        bk is None or ctor_compat(w_c, _subst_mvar_map(bk, w_map))
                                        for bk in m_bs
                                    ):
                                        res_win_m[m_tp] = w_c
                                        break
                    c_rt = _subst_mvar_map(c_rt, res_win_m)
            return c_rt
        return None
    if has_comp_inv or bound_failed or ctor_list:
        return None
    return cand_k


def _extract_type_param_decls(tokens, lt_pos):
    end_tp = skip_balanced(tokens, lt_pos, "<", ">")
    tp_names = []
    tp_vars = []
    tp_bounds = []
    for s_i, e_i in _split_comma_slices(tokens, lt_pos + 1, end_tp - 1, in_type=True):
        p = s_i
        var = ""
        while p < e_i:
            tk = tokens[p][0]
            if tk == "@":
                p = skip_annotation(tokens, p)
                continue
            if tk in ("in", "out"):
                var = tk
                p += 1
                continue
            if tk == "reified":
                p += 1
                continue
            break
        tp_names.append(name(tokens[p][0]) if p < e_i and is_identifier(tokens[p][0]) else "")
        tp_vars.append(var)
        b_slices = []
        if p < e_i and p + 1 < e_i and tokens[p + 1][0] == ":":
            b_start = p + 2
            if b_start < e_i:
                b_slices.append((b_start, e_i))
        tp_bounds.append(b_slices)
    return tuple(tp_names), tuple(tp_vars), tp_bounds


def _collect_where_bounds(tokens, scan_start, hdr_end, tp_names, tp_bounds):
    tp_map = {n: i for i, n in enumerate(tp_names) if n}
    pos = scan_start
    while pos < hdr_end:
        tk = tokens[pos][0]
        if tk == "(":
            pos = skip_balanced(tokens, pos, "(", ")")
            continue
        if tk == "where":
            pos += 1
            for s_i, e_i in _split_comma_slices(tokens, pos, hdr_end, in_type=True):
                if s_i + 2 < e_i and is_identifier(tokens[s_i][0]) and tokens[s_i + 1][0] == ":":
                    idx_tp = tp_map.get(name(tokens[s_i][0]))
                    if idx_tp is not None:
                        tp_bounds[idx_tp].append((s_i + 2, e_i))
            break
        pos += 1


def _resolve_mvar_env(tokens, raw_tp, all_types_set, pkg_parts, resolved_aliases, imp_aliases, raw_typealiases, project_types, base_env=None, star_imports=()):
    if raw_tp is None:
        return base_env
    tp_names, tp_bounds, tp_cn = raw_tp
    mvar_env = dict(base_env) if base_env else {}
    for tp_n in tp_names:
        if tp_n and tp_n not in mvar_env:
            mvar_env[tp_n] = ("mvar", (tp_n, ()), False)
    for _pass in range(2):
        for tp_n, b_list in zip(tp_names, tp_bounds):
            if not tp_n:
                continue
            own_env = {**mvar_env, tp_n: ("mvar_ref", tp_n, False)}
            if b_list:
                res_list = []
                for b_sl in b_list:
                    bk = _resolve_type_key(
                        tokens, b_sl[0], b_sl[1], tp_cn, all_types_set, pkg_parts, resolved_aliases,
                        imported_aliases=imp_aliases, alias_defs=raw_typealiases, _type_env=own_env,
                        project_types=project_types, star_imports=star_imports,
                    )
                    if bk is not None and not (bk[0] == "mvar_ref" and bk[1] == tp_n):
                        res_list.append(bk)
                bounds_t = tuple(res_list) if res_list else (("ext", ("Any",), True),)
            else:
                bounds_t = (("ext", ("Any",), True),)
            mvar_env[tp_n] = ("mvar", (tp_n, bounds_t), False)
    return mvar_env


def parse_declarations(tokens, package="", imported_aliases=None, imported_invoke_pkgs=None, star_imports=(), start_index=0):
    """按结构读取声明：类头整体读过之后，紧跟的 { 才是类体。

    - 类头（泛型参数、主构造器连同默认值里的 lambda、超类型、by 委托、where 约束）由 skip_class_header 读过，
      后面紧跟 { 才把它作为类体压栈。无体类型不压栈，后面的 init 块、次构造器、lambda 里的局部类不会挂到它
      名下，也就不会和真正的嵌套类型共享一个键。
    - companion object 记作 Outer.Companion，里面的类型是 Outer.Companion.X；枚举项 A { … } 与匿名对象是匿名块。
    - 顶层非 private 的 class / interface / object / typealias / fun / val / var 是 R7 的收集对象，扩展成员带标记；
      同一限定名只要在别的源集也出现就不算调试专属，这由 debug_only_symbols 判断。
    - 文件里出现过的全部声明名都记下来：裸名引用遇到同名声明（成员、局部变量）时不算对调试符号的引用。
    """
    found = Declarations()
    found.imported_aliases = dict(imported_aliases or {})
    found.imported_invoke_pkgs = set(imported_invoke_pkgs or ())
    found.star_imports = tuple(star_imports or ())
    stack = []  # 具名类型体压入 (简单名, 类体 { 下标)；匿名对象与枚举项压入 (None, { 下标)；其余代码块压入 None
    paren_depth = 0
    paren_floor_stack = [0]
    stmt_boundary_by_depth = {0: start_index}
    stmt_boundary_at = {}
    class_body_meta = {}
    anon_member_braces = set()
    enum_state_by_depth = {}
    companion_owner = {}
    private_companions = set()
    object_parent = {}
    nested_class_parent = {}
    pending_default_ctor = {}
    pending_self_default_ctor = {}
    class_is_instantiable = {}
    inner_instantiable = set()
    class_has_supers = {}
    named_object_braces = set()
    explicit_ctors = {}
    has_explicit_ctor = set()
    primary_ctor_tokens_decl = set()
    pending_sigs = []
    raw_supers = {}  # canonical_name -> [(sup_start, sup_end, container_names), ...]
    raw_type_bounds = {}  # canonical_name -> ([bound_slice_or_none, ...], container_names)
    raw_typealiases = {}  # canonical_name -> (rhs_start, rhs_end, container_names)
    pending_companion_fn_props = []  # [(host_b, declared, type_start, type_end, container_names), ...]
    pending_companion_val_types = []  # [(host_b, declared, type_start, type_end, container_names), ...]
    pending_value_member_types = []  # [(owner_b, declared, type_start, type_end, container_names), ...]
    pending_inferred_callable_vals = []  # [(is_companion, owner_b, declared, rhs_s, rhs_e, c_names), ...]
    pending_ext_val_specs = []  # [(owner_b, declared, tp_names, tp_bounds, rec_span, c_names, type_span, rhs_span, is_priv, is_prot), ...]
    sam_brace_to_sig = {}  # fun interface { 下标 -> SAM constructor sig
    sam_abstract_method = {}  # fun interface { 下标 -> abstract method sig
    companion_fn_prop_sigs = {}  # (host_b, declared) -> static_fun_specs 里占位 sig
    inferred_fn_prop_sigs = {}  # (host_b, declared) -> static_fun_specs 里已创建占位 sig
    class_primary_sigs = {}  # 类体 { 下标 -> 主构造器的 callable sig
    index, total = 0, len(tokens)

    def current_container_names():
        if any(owner is None or owner[0] is None for owner in stack):
            return ()
        return tuple(owner[0] for owner in stack)

    def mark_decl_stmt_end(pos):
        key = (pos, len(stack))
        stmt_boundary_at[key] = max(stmt_boundary_at.get(key, 0), pos)

    def nested(declared):
        return ".".join([*[owner[0] for owner in stack if owner is not None and owner[0] is not None], declared])

    def record(declared, extension, private_declaration, is_type=False):
        found.names.add(declared)
        if not stack:
            if not extension:
                found.top_level_names.add(declared)
            if is_type:
                found.top_level_types.add(declared)
            if not private_declaration:
                found.top_level.append((declared, extension))
        elif stack[-1] is not None and not extension:
            owner_brace = stack[-1][1]
            found.class_members.setdefault(owner_brace, set()).add(declared)
            if is_type:
                found.class_types.setdefault(owner_brace, set()).add(declared)
                if owner_brace in companion_owner:
                    found.static_types.setdefault(companion_owner[owner_brace], set()).add(declared)
            else:
                found.non_type_members.setdefault(owner_brace, set()).add(declared)
        if is_type and all(owner is not None and owner[0] is not None for owner in stack):
            found.all_types.append(nested(declared))

    def _collect_super_slices(colon_pos, hdr_end, c_names, target_canon):
        if not target_canon or colon_pos >= hdr_end or tokens[colon_pos][0] != ":":
            return
        pos = colon_pos + 1
        while pos < hdr_end:
            while pos < hdr_end and tokens[pos][0] == "@":
                pos = skip_annotation(tokens, pos)
            if pos >= hdr_end or tokens[pos][0] == "where":
                break
            if is_type_name(tokens[pos][0]):
                t_s = pos
                pos = _skip_dotted_type_name(tokens, pos)
                raw_supers.setdefault(target_canon, []).append((t_s, pos, c_names))
                if pos < hdr_end and tokens[pos][0] == "(":
                    pos = skip_balanced(tokens, pos, "(", ")")
                if pos < hdr_end and tokens[pos][0] == "by":
                    pos = skip_delegation(tokens, pos + 1, allow_trailing_brace=True)
            else:
                pos += 1
            if pos < hdr_end and tokens[pos][0] == ",":
                pos += 1

    def _record_nested_ctor(parent_b, cls_name, sig, cls_canon=None, has_sup=False):
        found.nested_ctor_arities.setdefault(parent_b, {}).setdefault(cls_name, []).append(sig)
        if cls_canon is not None:
            found.nested_ctor_meta.setdefault(parent_b, {})[cls_name] = (cls_canon, has_sup)
        if parent_b in companion_owner:
            host_b = companion_owner[parent_b]
            found.static_ctor_arities.setdefault(host_b, {}).setdefault(cls_name, []).append(sig)
            found.static_pure_ctor_names.setdefault(host_b, set()).add(cls_name)
            if cls_canon is not None:
                found.static_ctor_meta.setdefault(host_b, {})[cls_name] = (cls_canon, has_sup)

    def _record_nested_value_invoke(parent_b, val_name, sig):
        found.nested_value_invoke_arities.setdefault(parent_b, {}).setdefault(val_name, []).append(sig)
        if parent_b in companion_owner:
            found.static_ctor_arities.setdefault(companion_owner[parent_b], {}).setdefault(val_name, []).append(sig)

    def _on_decl_enum_entry(name_idx, brace_idx):
        enum_brace = enum_state["brace"]
        found.names.add(name(tokens[name_idx][0]))
        found.enum_entries.setdefault(enum_brace, set()).add(name(tokens[name_idx][0]))
        if brace_idx is not None:
            anon_member_braces.add(brace_idx)

    while index < total:
        d_key = (index, len(stack))
        if d_key in stmt_boundary_at:
            depth_now = len(stack)
            stmt_boundary_by_depth[depth_now] = max(stmt_boundary_by_depth.get(depth_now, 0), stmt_boundary_at.pop(d_key))
        token = tokens[index][0]
        enum_state = enum_state_by_depth.get(len(stack))
        if enum_state and enum_state["in_enum_entries"] and paren_depth == enum_state["paren"]:
            step_kind = _step_enum_entries(tokens, index, enum_state, _on_decl_enum_entry)
            if step_kind in ("semi", "comma"):
                depth_now = len(stack)
                stmt_boundary_by_depth[depth_now] = max(stmt_boundary_by_depth.get(depth_now, 0), index + 1)
        if token == "(":
            paren_depth += 1
            index += 1
            continue
        if token == ")":
            if paren_depth > 0:
                paren_depth -= 1
            index += 1
            continue
        if token == ";":
            depth_now = len(stack)
            stmt_boundary_by_depth[depth_now] = max(stmt_boundary_by_depth.get(depth_now, 0), index + 1)
            index += 1
            continue
        if token == "{":
            paren_floor_stack.append(paren_depth)
            if index in class_body_meta:
                declared, ctor_props, is_enum, ctor_prop_spans, ctor_cnames, ctor_priv_ps, ctor_prot_ps = class_body_meta.pop(index)
                found.class_members.setdefault(index, set()).update(ctor_props)
                found.non_type_members.setdefault(index, set()).update(ctor_props)
                found.value_member_names.setdefault(index, set()).update(ctor_props)
                if ctor_priv_ps:
                    found.private_value_members.setdefault(index, set()).update(ctor_priv_ps)
                if ctor_prot_ps:
                    found.protected_value_members.setdefault(index, set()).update(ctor_prot_ps)
                for cp_name, (cp_s, cp_e) in ctor_prop_spans.items():
                    pending_value_member_types.append((index, cp_name, cp_s, cp_e, ctor_cnames))
                stack.append((declared, index))
                stmt_boundary_by_depth[len(stack)] = index + 1
                if is_enum:
                    enum_state_by_depth[len(stack)] = {
                        "brace": index,
                        "in_enum_entries": True,
                        "expect_enum_entry": True,
                        "enum_ann_end": -1,
                        "paren": paren_depth,
                    }
            elif index in anon_member_braces:
                anon_member_braces.discard(index)
                stack.append((None, index))
                stmt_boundary_by_depth[len(stack)] = index + 1
            else:
                stack.append(None)
                stmt_boundary_by_depth[len(stack)] = index + 1
            index += 1
            continue
        if token == "}":
            old_depth = len(stack)
            stmt_boundary_by_depth.pop(old_depth, None)
            enum_state_by_depth.pop(old_depth, None)
            if len(paren_floor_stack) > 1:
                paren_floor_stack.pop()
            if stack:
                closing = stack.pop()
                if closing is not None and closing[0] is not None:
                    c_brace = closing[1]
                    if c_brace in pending_self_default_ctor:
                        tp_cnt = pending_self_default_ctor.pop(c_brace)
                        if c_brace not in has_explicit_ctor:
                            def_sig = _make_fixed_sig(0, 0, type_param_count=tp_cnt)
                            found.self_call_sigs.setdefault(c_brace, []).append(def_sig)
                            found.self_ctor_sigs.setdefault(c_brace, []).append(def_sig)
                    if c_brace in pending_default_ctor:
                        p_brace, c_name, cls_tp_count, cls_canon, cls_sup = pending_default_ctor.pop(c_brace)
                        if c_brace in has_explicit_ctor:
                            ctors = explicit_ctors.pop(c_brace, [])
                        else:
                            ctors = [_make_fixed_sig(0, 0, type_param_count=cls_tp_count)]
                        for ctor_sig in ctors:
                            _record_nested_ctor(p_brace, c_name, ctor_sig, cls_canon=cls_canon, has_sup=cls_sup)
            new_depth = len(stack)
            stmt_boundary_by_depth[new_depth] = max(stmt_boundary_by_depth.get(new_depth, 0), index + 1)
            index += 1
            continue
        if token == "class" and index > 0 and tokens[index - 1][0] == ":":
            index += 1  # Foo::class 的 class 不是声明
            continue
        if (token == "constructor" and index not in primary_ctor_tokens_decl
                and paren_depth == paren_floor_stack[-1]
                and stack and stack[-1] is not None and stack[-1][0] is not None
                and _starts_declaration_at(tokens, index, min_index=stmt_boundary_by_depth.get(len(stack), 0))):
            c_mods, _ = _preceding_modifier_scan(tokens, index, min_index=stmt_boundary_by_depth.get(len(stack), 0))
            sec_priv = any(tokens[m][0] in ("private", "protected") for m in c_mods)
            cls_brace = stack[-1][1]
            has_explicit_ctor.add(cls_brace)
            if index + 1 < total and tokens[index + 1][0] == "(":
                sec_end = skip_balanced(tokens, index + 1, "(", ")")
                tp_cnt = nested_class_parent[cls_brace][2] if cls_brace in nested_class_parent else 0
                sig = _make_callable_sig(tokens, index + 1, sec_end, type_param_count=tp_cnt, container_names=current_container_names(), pending_sigs=pending_sigs)
                if class_is_instantiable.get(cls_brace):
                    found.self_call_sigs.setdefault(cls_brace, []).append(sig)
                    found.self_ctor_sigs.setdefault(cls_brace, []).append(sig)
                elif cls_brace in inner_instantiable:
                    found.self_call_sigs.setdefault(cls_brace, []).append(sig)
                    found.self_ctor_sigs.setdefault(cls_brace, []).append(sig)
                if not sec_priv:
                    if cls_brace in nested_class_parent:
                        p_brace, c_name, _, c_canon, c_sup = nested_class_parent[cls_brace]
                        if cls_brace not in pending_default_ctor:
                            _record_nested_ctor(p_brace, c_name, sig, cls_canon=c_canon, has_sup=c_sup)
                        else:
                            explicit_ctors.setdefault(cls_brace, []).append(sig)
                    else:
                        explicit_ctors.setdefault(cls_brace, []).append(sig)
            index += 1
            continue
        if token not in DECLARATION_KEYWORDS and token not in MEMBER_KEYWORDS:
            index += 1
            continue
        decl_mods, mod_start = _preceding_modifier_scan(tokens, index, min_index=stmt_boundary_by_depth.get(len(stack), 0))
        mod_set = {tokens[m][0] for m in decl_mods}
        private_declaration = "private" in mod_set
        if token in ("class", "interface"):
            if index + 1 >= total or not is_identifier(tokens[index + 1][0]):
                index += 1
                continue
            is_enum = token == "class" and "enum" in mod_set
            is_inner = token == "class" and "inner" in mod_set
            is_fun_interface = token == "interface" and "fun" in mod_set
            declared = name(tokens[index + 1][0])
            record(declared, False, private_declaration, is_type=True)
            cursor = index + 2
            cls_tp_names, cls_tp_vars, cls_tp_bounds = _extract_type_param_decls(tokens, cursor) if cursor < total and tokens[cursor][0] == "<" else ((), (), [])
            cls_tp_count = len(cls_tp_names)
            cls_canon = nested(declared) if all(o is not None and o[0] is not None for o in stack) else None
            if private_declaration and cls_canon is not None:
                found.private_class_canons.add(cls_canon)
            c_names = current_container_names()
            ctor_pos = skip_ctor_prefix(tokens, cursor)
            ctor_props = set()
            ctor_prop_spans = {}
            ctor_priv_props = set()
            ctor_prot_props = set()
            ctor_priv = False
            primary_sig = None
            if ctor_pos > cursor and tokens[ctor_pos - 1][0] == "constructor":
                primary_ctor_tokens_decl.add(ctor_pos - 1)
                k = skip_balanced(tokens, cursor, "<", ">") if cursor < total and tokens[cursor][0] == "<" else cursor
                while k < ctor_pos - 1:
                    if tokens[k][0] == "@":
                        k = skip_annotation(tokens, k)
                        continue
                    if tokens[k][0] in ("private", "protected"):
                        ctor_priv = True
                    k += 1
            if ctor_pos < total and tokens[ctor_pos][0] == "(":
                ctor_end = skip_balanced(tokens, ctor_pos, "(", ")")
                ctor_props = declare_parameters(
                    found, tokens, ctor_pos + 1, ctor_end - 1,
                    out_prop_spans=ctor_prop_spans, out_priv_props=ctor_priv_props, out_prot_props=ctor_prot_props,
                )
                p_cnames = (*c_names, declared) if cls_canon is not None else c_names
                primary_sig = _make_callable_sig(tokens, ctor_pos, ctor_end, type_param_count=cls_tp_count, container_names=p_cnames, pending_sigs=pending_sigs)
                after_ctor_p = ctor_end
            else:
                after_ctor_p = ctor_pos
            header_end = skip_class_header(tokens, cursor)
            if cls_canon is not None and cls_tp_count > 0:
                _collect_where_bounds(tokens, after_ctor_p, header_end, cls_tp_names, cls_tp_bounds)
                found.type_param_names[cls_canon] = cls_tp_names
                found.type_variances[cls_canon] = cls_tp_vars
                raw_type_bounds[cls_canon] = (cls_tp_bounds, (*c_names, declared))
            has_supers = after_ctor_p < header_end and tokens[after_ctor_p][0] == ":"
            if has_supers and cls_canon is not None:
                _collect_super_slices(after_ctor_p, header_end, c_names, cls_canon)
            parent_brace = stack[-1][1] if stack and stack[-1] is not None and stack[-1][0] is not None else (-1 if not stack else None)
            can_instantiate = token == "class" and not is_enum and not is_inner and "abstract" not in mod_set and "sealed" not in mod_set
            is_inner_inst = token == "class" and is_inner and not is_enum and "abstract" not in mod_set and "sealed" not in mod_set
            if cls_canon is not None:
                found.type_kinds[cls_canon] = (
                    "interface" if token == "interface"
                    else ("open_class" if (token == "class" and not is_enum and ("open" in mod_set or "abstract" in mod_set or "sealed" in mod_set)) else "class")
                )
            if stack and stack[-1] is not None and not is_inner and mod_start < header_end:
                found.static_header_cuts.append((mod_start, header_end))
            if parent_brace is not None and is_fun_interface:
                if cls_canon is not None:
                    found.functional_interfaces.add(cls_canon)
                sam_sig = _make_fixed_sig(1, 1, type_param_count=cls_tp_count, named_single="function")
                _record_nested_ctor(parent_brace, declared, sam_sig, cls_canon=cls_canon, has_sup=has_supers)
                if header_end < total and tokens[header_end][0] == "{":
                    sam_brace_to_sig[header_end] = sam_sig
            if parent_brace is not None:
                found.nested_classifiers.setdefault(parent_brace, set()).add(declared)
            if header_end < total and tokens[header_end][0] == "{":  # 只有紧跟类头的 { 才是类体
                if stack and stack[-1] is not None and not is_inner:
                    found.static_boundary_braces.add(header_end)
                class_body_meta[header_end] = (declared, ctor_props, is_enum, ctor_prop_spans, (*c_names, declared), ctor_priv_props, ctor_prot_props)
                if primary_sig is not None:
                    class_primary_sigs[header_end] = primary_sig
                found.class_own_names[header_end] = declared
                if cls_canon is not None:
                    found.class_canonical_names[header_end] = cls_canon
                if has_supers:
                    found.types_with_supertypes.add(header_end)
                class_is_instantiable[header_end] = can_instantiate
                if is_inner_inst:
                    inner_instantiable.add(header_end)
                if can_instantiate or is_inner_inst:
                    if primary_sig is not None:
                        found.self_call_sigs.setdefault(header_end, []).append(primary_sig)
                        found.self_ctor_sigs.setdefault(header_end, []).append(primary_sig)
                    elif ctor_pos >= total or tokens[ctor_pos][0] != "(":
                        pending_self_default_ctor[header_end] = cls_tp_count
                if parent_brace is not None and not is_enum and not is_inner:
                    nested_class_parent[header_end] = (parent_brace, declared, cls_tp_count, cls_canon, has_supers)
                    if can_instantiate:
                        if primary_sig is not None and not ctor_priv:
                            _record_nested_ctor(parent_brace, declared, primary_sig, cls_canon=cls_canon, has_sup=has_supers)
                        elif ctor_pos >= total or tokens[ctor_pos][0] != "(":
                            pending_default_ctor[header_end] = (parent_brace, declared, cls_tp_count, cls_canon, has_supers)
            else:
                mark_decl_stmt_end(header_end)
                if cls_canon is not None:
                    found.class_canonical_names[index] = cls_canon
                    if has_supers:
                        found.types_with_supertypes.add(index)
                if ctor_props:
                    found.class_members.setdefault(index, set()).update(ctor_props)
                    found.non_type_members.setdefault(index, set()).update(ctor_props)
                    found.value_member_names.setdefault(index, set()).update(ctor_props)
                    if ctor_priv_props:
                        found.private_value_members.setdefault(index, set()).update(ctor_priv_props)
                    if ctor_prot_props:
                        found.protected_value_members.setdefault(index, set()).update(ctor_prot_props)
                    for cp_name, (cp_s, cp_e) in ctor_prop_spans.items():
                        pending_value_member_types.append((index, cp_name, cp_s, cp_e, (*c_names, declared)))
                if parent_brace is not None and can_instantiate:
                    if primary_sig is not None and not ctor_priv:
                        _record_nested_ctor(parent_brace, declared, primary_sig, cls_canon=cls_canon, has_sup=has_supers)
                    elif ctor_pos >= total or tokens[ctor_pos][0] != "(":
                        _record_nested_ctor(parent_brace, declared, _make_fixed_sig(0, 0, type_param_count=cls_tp_count), cls_canon=cls_canon, has_sup=has_supers)
            index = cursor  # 继续扫描参数默认值与委托表达式里的匿名对象，类体 { 在 class_body_meta 到达时再压栈
        elif token == "object":
            named = index + 1 < total and is_identifier(tokens[index + 1][0])
            companion = "companion" in mod_set or (index > 0 and tokens[index - 1][0] == "companion")
            if not named and not companion:
                obj_end = skip_supertypes(tokens, index + 2) if index + 1 < total and tokens[index + 1][0] == ":" else index + 1
                if obj_end < total and tokens[obj_end][0] == "{":
                    anon_member_braces.add(obj_end)
                index += 1  # 匿名对象表达式 object : Runnable { … }：花括号作为匿名成员容器压入 (None, {)
                continue
            if named:
                declared, cursor = name(tokens[index + 1][0]), index + 2
            else:
                declared, cursor = "Companion", index + 1
            record(declared, False, private_declaration, is_type=True)
            parent_brace = stack[-1][1] if stack and stack[-1] is not None and stack[-1][0] is not None else (-1 if not stack else None)
            is_nonpublic = "private" in mod_set or "protected" in mod_set
            if parent_brace is not None:
                if companion:
                    found.has_companion.add(parent_brace)
                if companion and not is_nonpublic and parent_brace in nested_class_parent:
                    gp_brace, owner_name, _, _, _ = nested_class_parent[parent_brace]
                    found.static_value_types.setdefault(gp_brace, set()).add(owner_name)
                elif not companion:
                    found.nested_classifiers.setdefault(parent_brace, set()).add(declared)
                    found.static_value_types.setdefault(parent_brace, set()).add(declared)
                    if parent_brace in companion_owner:
                        found.static_value_names.setdefault(companion_owner[parent_brace], set()).add(declared)
            obj_canon = nested(declared) if all(o is not None and o[0] is not None for o in stack) else None
            if private_declaration and obj_canon is not None:
                found.private_class_canons.add(obj_canon)
            if obj_canon is not None:
                found.object_names.add(obj_canon)
                found.type_kinds[obj_canon] = "class"
            c_names = current_container_names()
            header_end = skip_class_header(tokens, cursor)
            has_supers = cursor < header_end and tokens[cursor][0] == ":"
            if has_supers and obj_canon is not None:
                _collect_super_slices(cursor, header_end, c_names, obj_canon)
            if stack and stack[-1] is not None and mod_start < header_end:
                found.static_header_cuts.append((mod_start, header_end))
            if header_end < total and tokens[header_end][0] == "{":
                if stack and stack[-1] is not None:
                    found.static_boundary_braces.add(header_end)
                class_body_meta[header_end] = (declared, set(), False, {}, (*c_names, declared), set(), set())
                found.class_own_names[header_end] = declared
                if obj_canon is not None:
                    found.class_canonical_names[header_end] = obj_canon
                if has_supers:
                    found.types_with_supertypes.add(header_end)
                if not companion:
                    named_object_braces.add(header_end)
                if parent_brace is not None:
                    if companion:
                        companion_owner[header_end] = parent_brace
                        if is_nonpublic:
                            private_companions.add(header_end)
                            found.private_companions.add(header_end)
                        if "private" in mod_set:
                            found.host_private_companions.add(parent_brace)
                        if "private" not in mod_set and obj_canon is not None:
                            host_c = found.class_canonical_names.get(parent_brace)
                            if host_c:
                                found.companion_canons[host_c] = obj_canon
                    else:
                        object_parent[header_end] = (parent_brace, declared)
            else:
                mark_decl_stmt_end(header_end)
            index = cursor
        elif token == "typealias":
            if index + 1 >= total or not is_identifier(tokens[index + 1][0]):
                index += 1
                continue
            t_name = name(tokens[index + 1][0])
            record(t_name, False, private_declaration, is_type=True)
            ta_canon = nested(t_name) if all(o is not None and o[0] is not None for o in stack) else None
            pos = index + 2
            ta_params = ()
            if pos < total and tokens[pos][0] == "<":
                ta_params, _, _ = _extract_type_param_decls(tokens, pos)
                pos = skip_balanced(tokens, pos, "<", ">")
            if pos < total and tokens[pos][0] == "=":
                rhs_end = skip_type(tokens, pos + 1)
                if ta_canon is not None and pos + 1 < rhs_end:
                    raw_typealiases[ta_canon] = (pos + 1, rhs_end, current_container_names(), ta_params)
                mark_decl_stmt_end(rhs_end)
            index += 2
        elif token == "fun":
            if index + 1 < total and tokens[index + 1][0] == "interface":
                index += 1  # fun interface 的 fun 只是修饰符，声明由 interface 分支处理
                continue
            cursor = index + 1
            fn_tp_count = 0
            fn_tp_names = ()
            fn_tp_bounds = []
            if cursor < total and tokens[cursor][0] == "<":
                fn_tp_names, _, fn_tp_bounds = _extract_type_param_decls(tokens, cursor)
                fn_tp_count = len(fn_tp_names)
                cursor = skip_balanced(tokens, cursor, "<", ">")
            fn_rec_start = cursor
            declared, extension, cursor = declared_member(tokens, cursor)
            if declared is not None:
                record(declared, extension, private_declaration)
            index = cursor
            param_pos = cursor + 1 if cursor < total and tokens[cursor][0] == "." else cursor
            sig_pos = param_pos
            if param_pos < total and tokens[param_pos][0] == "(":
                end = skip_balanced(tokens, param_pos, "(", ")")
                declare_parameters(found, tokens, param_pos + 1, end - 1)
                c_names = current_container_names()
                sig_tail_end = _member_sig_tail(tokens, end)
                if fn_tp_names:
                    _collect_where_bounds(tokens, end, sig_tail_end, fn_tp_names, fn_tp_bounds)
                if extension and declared is not None:
                    rec_end = (cursor - 2) if (cursor >= fn_rec_start + 2 and tokens[cursor - 2][0] == ".") else (cursor if cursor < total and tokens[cursor][0] == "." else None)
                    if rec_end is not None and fn_rec_start < rec_end:
                        ext_sig = _make_callable_sig(tokens, param_pos, end, type_param_count=fn_tp_count, container_names=c_names, pending_sigs=pending_sigs)
                        ext_sig["_fun_name"] = declared
                        if "operator" in mod_set:
                            ext_sig["_is_operator"] = True
                        if "override" in mod_set:
                            ext_sig["_is_override"] = True
                        if "private" in mod_set:
                            ext_sig["_is_private"] = True
                        if "protected" in mod_set:
                            ext_sig["_is_protected"] = True
                        if "suspend" in mod_set:
                            ext_sig["_is_suspend"] = True
                        ext_sig["_raw_receiver_type"] = (fn_rec_start, rec_end, c_names)
                        if fn_tp_names:
                            ext_sig["_raw_tp_bounds"] = (fn_tp_names, fn_tp_bounds, c_names)
                        if end < total and tokens[end][0] == ":":
                            ret_end = skip_type(tokens, end + 1)
                            if end + 1 < ret_end:
                                ext_sig["_raw_return_type"] = (end + 1, ret_end, c_names)
                        elif sig_tail_end < total and tokens[sig_tail_end][0] == "=":
                            b_end = skip_delegation(tokens, sig_tail_end + 1, allow_trailing_brace=True)
                            p_ret = _parse_parens_call_args(tokens, sig_tail_end + 1, b_end)
                            if len(p_ret) == 1 and p_ret[0][2] == "scalar_literal" and p_ret[0][3] is not None:
                                if p_ret[0][3][0] == "Null":
                                    ext_sig["return_type"] = ("ext", ("Nothing",), True)
                                else:
                                    r_lit = _default_scalar_type_name(p_ret[0][3])
                                    if r_lit is not None:
                                        ext_sig["return_type"] = ("ext", (r_lit,), False)
                            else:
                                o_b_ret = stack[-1][1] if (stack and stack[-1] is not None and stack[-1][0] is not None) else -1
                                ext_sig["_raw_body_ret"] = (sig_tail_end + 1, b_end, c_names, o_b_ret)
                        if ext_sig not in pending_sigs:
                            pending_sigs.append(ext_sig)
                        if not any(o is None or o[0] is None for o in stack):
                            ext_owner = stack[-1][1] if stack else -1
                            found.ext_fun_specs.setdefault(ext_owner, {}).setdefault(declared, []).append(ext_sig)
                            if declared == "invoke" and ("operator" in mod_set or (ext_owner != -1 and "override" in mod_set)):
                                found.ext_invoke_sigs.append((ext_owner, "private" in mod_set, "protected" in mod_set, ext_sig))
                if not extension and declared is not None:
                    sig = _make_callable_sig(tokens, param_pos, end, type_param_count=fn_tp_count, container_names=c_names, pending_sigs=pending_sigs)
                    sig["_fun_name"] = declared
                    if "private" in mod_set:
                        sig["_is_private"] = True
                    if "protected" in mod_set:
                        sig["_is_protected"] = True
                    if "override" in mod_set:
                        sig["_is_override"] = True
                    if "suspend" in mod_set:
                        sig["_is_suspend"] = True
                    if fn_tp_names:
                        sig["_raw_tp_bounds"] = (fn_tp_names, fn_tp_bounds, c_names)
                        if sig not in pending_sigs:
                            pending_sigs.append(sig)
                    if end < total and tokens[end][0] == ":":
                        ret_end = skip_type(tokens, end + 1)
                        if end + 1 < ret_end:
                            sig["_raw_return_type"] = (end + 1, ret_end, c_names)
                            if sig not in pending_sigs:
                                pending_sigs.append(sig)
                    elif sig_tail_end < total and tokens[sig_tail_end][0] == "=":
                        b_end = skip_delegation(tokens, sig_tail_end + 1, allow_trailing_brace=True)
                        p_ret = _parse_parens_call_args(tokens, sig_tail_end + 1, b_end)
                        if len(p_ret) == 1 and p_ret[0][2] == "scalar_literal" and p_ret[0][3] is not None:
                            if p_ret[0][3][0] == "Null":
                                sig["return_type"] = ("ext", ("Nothing",), True)
                            else:
                                r_lit = _default_scalar_type_name(p_ret[0][3])
                                if r_lit is not None:
                                    sig["return_type"] = ("ext", (r_lit,), False)
                        else:
                            o_b_ret = stack[-1][1] if (stack and stack[-1] is not None and stack[-1][0] is not None) else -1
                            sig["_raw_body_ret"] = (sig_tail_end + 1, b_end, c_names, o_b_ret)
                            if sig not in pending_sigs:
                                pending_sigs.append(sig)
                    if stack and stack[-1] is not None and stack[-1][0] is not None:
                        owner_b = stack[-1][1]
                        found.member_fun_specs.setdefault(owner_b, {}).setdefault(declared, []).append(sig)
                        if owner_b in companion_owner:
                            found.static_fun_specs.setdefault(companion_owner[owner_b], {}).setdefault(declared, []).append(sig)
                        sig_tail_probe = sig_tail_end
                        if (owner_b in sam_brace_to_sig and "private" not in mod_set
                                and owner_b not in sam_abstract_method
                                and (sig_tail_probe >= total or tokens[sig_tail_probe][0] not in ("{", "="))):
                            sam_abstract_method[owner_b] = sig
                        if "operator" in mod_set and declared == "invoke":
                            if owner_b in companion_owner:
                                found.self_call_sigs.setdefault(companion_owner[owner_b], []).append(sig)
                                host_canon = found.class_canonical_names.get(companion_owner[owner_b])
                                if host_canon:
                                    found.companion_invoke_canons.add(host_canon)
                                    found.companion_invoke_sigs.setdefault(host_canon, []).append(sig)
                            elif owner_b in named_object_braces:
                                found.self_call_sigs.setdefault(owner_b, []).append(sig)
                            if "private" in mod_set:
                                found.private_invoke_arities.setdefault(owner_b, []).append(sig)
                            elif "protected" in mod_set:
                                found.protected_invoke_arities.setdefault(owner_b, []).append(sig)
                            else:
                                found.invoke_arities.setdefault(owner_b, []).append(sig)
                                owner_canon = found.class_canonical_names.get(owner_b)
                                if owner_canon:
                                    found.invokable_types.add(owner_canon)
                                if owner_b in object_parent:
                                    p_b, o_name = object_parent[owner_b]
                                    _record_nested_value_invoke(p_b, o_name, sig)
                                if owner_b in companion_owner and owner_b not in private_companions:
                                    host_b = companion_owner[owner_b]
                                    if host_b in nested_class_parent:
                                        gp_b, cls_name, _, _, _ = nested_class_parent[host_b]
                                        _record_nested_value_invoke(gp_b, cls_name, sig)
                    elif not stack:
                        found.top_fun_sigs.setdefault(declared, []).append(sig)
                        found.member_fun_specs.setdefault(-1, {}).setdefault(declared, []).append(sig)
                sig_pos = end
            sig_end = _member_sig_tail(tokens, sig_pos)
            if sig_end < total and tokens[sig_end][0] == "=":
                mark_decl_stmt_end(skip_delegation(tokens, sig_end + 1, allow_trailing_brace=True))
            elif sig_end >= total or tokens[sig_end][0] != "{":
                mark_decl_stmt_end(sig_end)
        else:  # val / var
            if paren_depth > paren_floor_stack[-1]:  # when (val x = ...) 等外层容器内的圆括号局部绑定不计入类或文件成员
                index += 1
                continue
            if index + 1 < total and tokens[index + 1][0] == "(":  # 先分辨 val (a, b) = pair 与 val ((A) -> B).ext
                end = skip_balanced(tokens, index + 1, "(", ")")
                if end >= total or tokens[end][0] not in (".", "->", "?"):
                    for position in range(index + 2, end - 1):
                        part = tokens[position][0]
                        if (is_identifier(part) and (position == index + 2 or tokens[position - 1][0] == ",")
                                and tokens[position + 1][0] in (",", ")", ":")):
                            part_name = name(part)
                            found.names.add(part_name)
                            if not stack:
                                found.top_level_names.add(part_name)
                    if end < total and tokens[end][0] == "=":
                        mark_decl_stmt_end(skip_delegation(tokens, end + 1, allow_trailing_brace=True))
                    else:
                        mark_decl_stmt_end(end)
                    index = end
                    continue
            cursor = index + 1
            val_tp_names, val_tp_bounds = (), []
            if cursor < total and tokens[cursor][0] == "<":  # val <T> List<T>.second: T
                val_tp_names, _, val_tp_bounds = _extract_type_param_decls(tokens, cursor)
                cursor = skip_balanced(tokens, cursor, "<", ">")
            val_rec_start = cursor
            declared, extension, cursor = declared_member(tokens, cursor)
            if declared is not None:
                record(declared, extension, private_declaration)
                owner_id = None
                if not extension and stack and stack[-1] is not None and stack[-1][0] is not None:
                    owner_id = stack[-1][1]
                    found.value_member_names.setdefault(owner_id, set()).add(declared)
                elif not extension and not stack:
                    owner_id = -1
                    found.value_member_names.setdefault(-1, set()).add(declared)
                if owner_id is not None and private_declaration:
                    found.private_value_members.setdefault(owner_id, set()).add(declared)
                elif owner_id is not None and "protected" in mod_set:
                    found.protected_value_members.setdefault(owner_id, set()).add(declared)
            else:
                owner_id = None
            after_sig = _member_sig_tail(tokens, cursor)
            if extension and declared is not None and val_tp_names:
                _collect_where_bounds(tokens, cursor, after_sig, val_tp_names, val_tp_bounds)
            has_init = after_sig < total and tokens[after_sig][0] in ("=", "by")
            prop_end = skip_delegation(tokens, after_sig + 1, allow_trailing_brace=True) if has_init else after_sig
            if extension and declared is not None and not any(o is None or o[0] is None for o in stack):
                val_rec_end = (cursor - 2) if (cursor >= val_rec_start + 2 and tokens[cursor - 2][0] == ".") else None
                if val_rec_end is not None and val_rec_start < val_rec_end:
                    ext_owner_v = stack[-1][1] if stack else -1
                    vt_span = (cursor + 1, after_sig) if (cursor < after_sig and tokens[cursor][0] == ":") else None
                    vr_span = (after_sig + 1, prop_end) if (has_init and tokens[after_sig][0] == "=") else None
                    pending_ext_val_specs.append((
                        ext_owner_v, declared, val_tp_names, val_tp_bounds,
                        (val_rec_start, val_rec_end), current_container_names(),
                        vt_span, vr_span, "private" in mod_set, "protected" in mod_set,
                    ))
            if owner_id is not None:
                val_cnames = current_container_names()
                if cursor < after_sig and tokens[cursor][0] == ":":
                    pending_value_member_types.append((owner_id, declared, cursor + 1, after_sig, val_cnames))
                elif has_init and tokens[after_sig][0] == "=":
                    parsed_val = _parse_parens_call_args(tokens, after_sig + 1, prop_end)
                    if len(parsed_val) == 1 and parsed_val[0][2] == "scalar_literal" and parsed_val[0][3] is not None:
                        if parsed_val[0][3][0] == "Null":
                            found.value_member_types.setdefault(owner_id, {})[declared] = ("ext", ("Nothing",), True)
                        else:
                            lit_name = _default_scalar_type_name(parsed_val[0][3])
                            if lit_name is not None:
                                found.value_member_types.setdefault(owner_id, {})[declared] = ("ext", (lit_name,), False)
                    else:
                        pending_inferred_callable_vals.append((False, owner_id, declared, after_sig + 1, prop_end, val_cnames))
            if (declared is not None and not extension
                    and stack and stack[-1] is not None and stack[-1][1] in companion_owner):
                host_b = companion_owner[stack[-1][1]]
                c_names = current_container_names()
                found.static_value_names.setdefault(host_b, set()).add(declared)
                if cursor < after_sig and tokens[cursor][0] == ":":
                    pending_companion_fn_props.append((host_b, declared, cursor + 1, after_sig, c_names))
                    pending_companion_val_types.append((host_b, declared, cursor + 1, after_sig, c_names))
                elif cursor >= after_sig and has_init and tokens[after_sig][0] == "=":
                    parsed_comp = _parse_parens_call_args(tokens, after_sig + 1, prop_end)
                    if len(parsed_comp) == 1 and parsed_comp[0][2] == "scalar_literal" and parsed_comp[0][3] is not None:
                        if parsed_comp[0][3][0] == "Null":
                            found.static_value_types_map.setdefault(host_b, {})[declared] = ("ext", ("Nothing",), True)
                        else:
                            lit_name = _default_scalar_type_name(parsed_comp[0][3])
                            if lit_name is not None:
                                found.static_value_types_map.setdefault(host_b, {})[declared] = ("ext", (lit_name,), False)
                    pending_inferred_callable_vals.append((True, host_b, declared, after_sig + 1, prop_end, c_names))
                    rhs_end = skip_delegation(tokens, after_sig + 1, allow_trailing_brace=True)
                    rhs = _skip_trailing_lambda_prefix(tokens, after_sig + 1)
                    while rhs < rhs_end and tokens[rhs][0] == "(" and skip_balanced(tokens, rhs, "(", ")") == rhs_end:
                        rhs = _skip_trailing_lambda_prefix(tokens, rhs + 1)
                        rhs_end -= 1
                    if rhs < rhs_end and tokens[rhs][0] == "{":
                        arrow = lambda_arrow_index(tokens, rhs)
                        argc = _count_comma_items(tokens, rhs + 1, arrow) if arrow is not None else 0
                        s_val = dict(_make_fixed_sig(argc, argc), _from_val_prop=True)
                        found.static_fun_specs.setdefault(host_b, {}).setdefault(declared, []).append(s_val)
                        inferred_fn_prop_sigs.setdefault((host_b, declared), []).append(s_val)
                    elif rhs < rhs_end and tokens[rhs][0] == "fun":
                        fp = rhs + 1
                        while fp < rhs_end and tokens[fp][0] == "@":
                            fp = skip_annotation(tokens, fp)
                        has_rec = False
                        rec_key = None
                        if fp < rhs_end and tokens[fp][0] == "(":
                            close_fp = skip_balanced(tokens, fp, "(", ")")
                            probe_fp = close_fp
                            while probe_fp < rhs_end and tokens[probe_fp][0] == "?":
                                probe_fp += 1
                            if probe_fp + 1 < rhs_end and tokens[probe_fp][0] == "." and tokens[probe_fp + 1][0] == "(":
                                has_rec = True
                                rec_key = (fp, probe_fp, c_names)
                                fp = probe_fp + 1
                        elif fp < rhs_end and is_type_name(tokens[fp][0]):
                            rec_start = fp
                            fp = _skip_dotted_type_name(tokens, fp)
                            while fp < rhs_end and tokens[fp][0] == "?":
                                fp += 1
                            if fp + 1 < rhs_end and tokens[fp][0] == "." and tokens[fp + 1][0] == "(":
                                has_rec = True
                                rec_key = (rec_start, fp, c_names)
                                fp += 1
                        if fp < rhs_end and tokens[fp][0] == "(":
                            fp_end = skip_balanced(tokens, fp, "(", ")")
                            fn_sig = _make_callable_sig(tokens, fp, fp_end)
                            min_a = fn_sig["min_args"] + (1 if has_rec else 0)
                            max_a = (fn_sig["max_args"] + 1) if (fn_sig["max_args"] is not None and has_rec) else fn_sig["max_args"]
                            s_val = dict(_make_fixed_sig(min_a, max_a, receiver_type=rec_key, pending_sigs=pending_sigs), _from_val_prop=True)
                            found.static_fun_specs.setdefault(host_b, {}).setdefault(declared, []).append(s_val)
                            inferred_fn_prop_sigs.setdefault((host_b, declared), []).append(s_val)
            mark_decl_stmt_end(prop_end)
            if (not stack) or (stack[-1] is not None):
                accessors, _ = _scan_property_accessors(tokens, prop_end)
                for _, _, _, _, body_kind, _, body_end in accessors:
                    if body_kind != "{":
                        mark_decl_stmt_end(body_end)
            index = cursor
    found.all_types_set = set(found.all_types)
    pkg_parts = tuple(package.split(".")) if package else ()
    imp_aliases = found.imported_aliases
    found.alias_defs = dict(raw_typealiases)

    def _resolve_decl_types(project_types=None, frozen_sigs=None):
        slot_deps = project_types.get("_slot_deps") if project_types else None
        resolved_aliases = {}
        for _ in range(min(4, max(1, len(raw_typealiases)))):
            for ta_name, (ta_s, ta_e, ta_cnames, ta_params) in raw_typealiases.items():
                if not ta_params:
                    resolved_aliases[ta_name] = _resolve_type_key(
                        tokens, ta_s, ta_e, ta_cnames, found.all_types_set, pkg_parts, resolved_aliases,
                        imported_aliases=imp_aliases, alias_defs=raw_typealiases, project_types=project_types,
                        star_imports=star_imports,
                    )
        found.resolved_aliases = resolved_aliases
        for host_b, declared, t_s, t_e, t_cn in pending_companion_fn_props:
            fn_prop_sig = _function_type_sig(
                tokens, t_s, t_e, container_names=t_cn, pending_sigs=None,
                all_types_set=found.all_types_set, package_parts=pkg_parts,
                typealiases=resolved_aliases, alias_defs=raw_typealiases, imported_aliases=imp_aliases,
                project_types=project_types, star_imports=star_imports,
            )
            if fn_prop_sig is not None:
                fn_prop_exp = _function_type_expectation(
                    tokens, t_s, t_e, t_cn, found.all_types_set, pkg_parts,
                    resolved_aliases, alias_defs=raw_typealiases, imported_aliases=imp_aliases,
                    project_types=project_types, star_imports=star_imports,
                )
                _attach_sig_expectations(fn_prop_sig, fn_prop_exp)
                fn_prop_sig["_from_val_prop"] = True
                if (host_b, declared) in companion_fn_prop_sigs:
                    companion_fn_prop_sigs[(host_b, declared)].update(fn_prop_sig)
                else:
                    companion_fn_prop_sigs[(host_b, declared)] = fn_prop_sig
                    found.static_fun_specs.setdefault(host_b, {}).setdefault(declared, []).append(fn_prop_sig)
        for host_b, declared, t_s, t_e, t_cn in pending_companion_val_types:
            found.static_value_types_map.setdefault(host_b, {})[declared] = _resolve_type_key(
                tokens, t_s, t_e, t_cn, found.all_types_set, pkg_parts, resolved_aliases,
                imported_aliases=imp_aliases, alias_defs=raw_typealiases, project_types=project_types,
                star_imports=star_imports,
            )
        for owner_b, v_name, t_s, t_e, v_cn in pending_value_member_types:
            found.value_member_types.setdefault(owner_b, {})[v_name] = _resolve_type_key(
                tokens, t_s, t_e, v_cn, found.all_types_set, pkg_parts, resolved_aliases,
                imported_aliases=imp_aliases, alias_defs=raw_typealiases, project_types=project_types,
                star_imports=star_imports,
            )
            _, v_has_rec = _function_type_expectation(
                tokens, t_s, t_e, v_cn, found.all_types_set, pkg_parts,
                resolved_aliases, alias_defs=raw_typealiases, imported_aliases=imp_aliases,
                project_types=project_types, with_rec_flag=True, star_imports=star_imports,
            )
            if v_has_rec:
                found.value_member_has_rec.setdefault(owner_b, set()).add(v_name)
        found.ext_val_specs.clear()
        for ev_owner, ev_name, ev_tp_names, ev_tp_bounds, (r_s, r_e), ev_cn, vt_sp, vr_sp, ev_priv, ev_prot in pending_ext_val_specs:
            ev_mvar_env = _resolve_mvar_env(
                tokens, (ev_tp_names, ev_tp_bounds, ev_cn) if ev_tp_names else None,
                found.all_types_set, pkg_parts, resolved_aliases, imp_aliases, raw_typealiases, project_types,
                star_imports=star_imports,
            )
            ev_rec_k = _resolve_type_key(
                tokens, r_s, r_e, ev_cn, found.all_types_set, pkg_parts, resolved_aliases,
                imported_aliases=imp_aliases, _type_env=ev_mvar_env, alias_defs=raw_typealiases,
                project_types=project_types, star_imports=star_imports,
            )
            ev_ret_k = None
            if vt_sp is not None:
                ev_ret_k = _resolve_type_key(
                    tokens, vt_sp[0], vt_sp[1], ev_cn, found.all_types_set, pkg_parts, resolved_aliases,
                    imported_aliases=imp_aliases, _type_env=ev_mvar_env, alias_defs=raw_typealiases,
                    project_types=project_types, star_imports=star_imports,
                )
            elif vr_sp is not None:
                p_ev = _parse_parens_call_args(tokens, vr_sp[0], vr_sp[1])
                if len(p_ev) == 1 and p_ev[0][2] == "scalar_literal" and p_ev[0][3] is not None:
                    dn_ev = _default_scalar_type_name(p_ev[0][3])
                    if dn_ev is not None:
                        ev_ret_k = ("ext", (dn_ev,), False)
            if ev_rec_k is not None:
                found.ext_val_specs.setdefault(ev_owner, {}).setdefault(ev_name, []).append(
                    (ev_priv, ev_prot, ev_rec_k, ev_ret_k, ev_tp_names)
                )
        canon_ctor_sigs = {}
        for parent_b, cmap in found.nested_ctor_arities.items():
            for cname, clist in cmap.items():
                meta = found.nested_ctor_meta.get(parent_b, {}).get(cname)
                ck = meta[0] if meta else cname
                canon_ctor_sigs[ck] = clist
        for cls_canon, (b_slices, b_cn) in raw_type_bounds.items():
            resolved_cls_bs = []
            for b_list in b_slices:
                if not b_list:
                    resolved_cls_bs.append(("ext", ("Any",), True))
                elif len(b_list) == 1:
                    resolved_cls_bs.append(_resolve_type_key(
                        tokens, b_list[0][0], b_list[0][1], b_cn, found.all_types_set, pkg_parts, resolved_aliases,
                        imported_aliases=imp_aliases, alias_defs=raw_typealiases, project_types=project_types,
                        star_imports=star_imports,
                    ))
                else:
                    parts_b = tuple(
                        _resolve_type_key(
                            tokens, b_sl[0], b_sl[1], b_cn, found.all_types_set, pkg_parts, resolved_aliases,
                            imported_aliases=imp_aliases, alias_defs=raw_typealiases, project_types=project_types,
                            star_imports=star_imports,
                        )
                        for b_sl in b_list
                    )
                    resolved_cls_bs.append(("intersection", parts_b, False))
            found.type_param_bounds[cls_canon] = tuple(resolved_cls_bs)
        for cls_canon, s_list in raw_supers.items():
            found.type_supers[cls_canon] = [
                _resolve_type_key(
                    tokens, s_i, e_i, c_n, found.all_types_set, pkg_parts, resolved_aliases,
                    imported_aliases=imp_aliases, alias_defs=raw_typealiases, project_types=project_types,
                    star_imports=star_imports,
                )
                for s_i, e_i, c_n in s_list
            ]
        for sig in pending_sigs:
            raw_tp = sig.get("_raw_tp_bounds")
            if raw_tp is not None and raw_tp[0]:
                sig["_tp_names"] = raw_tp[0]
            mvar_env = _resolve_mvar_env(
                tokens, sig.get("_raw_tp_bounds"), found.all_types_set, pkg_parts, resolved_aliases,
                imp_aliases, raw_typealiases, project_types, star_imports=star_imports,
            )
            if mvar_env and sig.get("_tp_names"):
                sig["_tp_mvars"] = tuple(mvar_env.get(tn) for tn in sig["_tp_names"])
            raw_rec = sig.get("_raw_receiver_type")
            if raw_rec is not None:
                r_s, r_e, r_cn = raw_rec
                sig["receiver_type"] = _resolve_type_key(
                    tokens, r_s, r_e, r_cn, found.all_types_set, pkg_parts, resolved_aliases,
                    imported_aliases=imp_aliases, alias_defs=raw_typealiases, _type_env=mvar_env,
                    project_types=project_types, star_imports=star_imports,
                )
            raw_ret = sig.get("_raw_return_type")
            if raw_ret is not None:
                rt_s, rt_e, rt_cn = raw_ret
                sig["return_type"] = _resolve_type_key(
                    tokens, rt_s, rt_e, rt_cn, found.all_types_set, pkg_parts, resolved_aliases,
                    imported_aliases=imp_aliases, alias_defs=raw_typealiases, _type_env=mvar_env,
                    project_types=project_types, star_imports=star_imports,
                )
            raw_pts = sig.get("_raw_param_types")
            if raw_pts is not None:
                sig["param_types"] = tuple(
                    _resolve_type_key(
                        tokens, item[0][0], item[0][1], item[1], found.all_types_set, pkg_parts, resolved_aliases,
                        imported_aliases=imp_aliases, alias_defs=raw_typealiases, _type_env=mvar_env,
                        project_types=project_types, star_imports=star_imports,
                    ) if item is not None else None
                    for item in raw_pts
                )
                fn_exps = []
                fn_recs = []
                for item in raw_pts:
                    if item is not None:
                        ef, hrec = _function_type_expectation(
                            tokens, item[0][0], item[0][1], item[1], found.all_types_set, pkg_parts,
                            resolved_aliases, alias_defs=raw_typealiases, imported_aliases=imp_aliases,
                            _type_env=mvar_env, project_types=project_types, with_rec_flag=True,
                            star_imports=star_imports,
                        )
                        fn_exps.append(ef)
                        fn_recs.append(hrec)
                    else:
                        fn_exps.append(None)
                        fn_recs.append(False)
                sig["param_fn_expectations"] = tuple(fn_exps)
                sig["param_fn_has_rec"] = tuple(fn_recs)
        for owner_b, sam_sig in sam_brace_to_sig.items():
            m_sig = sam_abstract_method.get(owner_b)
            if m_sig is not None:
                m_pts = tuple(m_sig.get("param_types", ()) or (None,) * len(m_sig["params"]))
                m_ret = m_sig.get("return_type")
                sam_exp = (m_pts, m_ret)
                sam_fn_k = ("fn", sam_exp, False)
                sam_sig["param_types"] = (sam_fn_k,)
                sam_sig["param_fn_expectations"] = (sam_exp,)
        br_c_by_name_all = {cn: bi for bi, cn in found.class_canonical_names.items()}

        def _br_active_ext_tiers(t_key, fn_name, br_cn=(), br_braces=(), inst_ancestors=None, operator_only=False, mark_ext_invoke=False):
            if t_key is None:
                return []
            br_mk = dict(
                type_supers=found.type_supers, type_variances=found.type_variances,
                type_param_names=found.type_param_names, type_param_bounds=found.type_param_bounds,
                project_types=project_types, type_kinds=found.type_kinds,
            )
            br_cf = lambda a, r: _type_compatible(a, r, **br_mk)
            m_pnames = {**(found.type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
            m_supers = {**(found.type_supers or {}), **((project_types or {}).get("type_supers") or {})}
            m_tkinds_br = {**(found.type_kinds or {}), **((project_types or {}).get("type_kinds") or {})}
            br_pkg = ".".join(pkg_parts) if pkg_parts else ""
            qual_tk = _qualify_declared_key(t_key, br_pkg, found.all_types_set)
            local_fqn_br = {f"{br_pkg}.{c}" if br_pkg else c for c in br_c_by_name_all}
            inst_anc = inst_ancestors or {}
            tiers = []
            if br_cn:
                br_rec_cut = False
                for step_c, k_c in enumerate(range(len(br_cn), 0, -1)):
                    host_c = ".".join(br_cn[:k_c])
                    hb_idx = br_c_by_name_all.get(host_c)
                    is_obj_host = host_c in found.object_names or (project_types and host_c in project_types.get("object_names", ()))
                    host_dr = inst_anc.get(host_c)
                    if host_dr is None:
                        host_dr, _ = _reach_declared_supers(host_c, (), type_supers=m_supers, type_param_names=m_pnames)
                    anc_dists = _declared_ancestor_distances(host_c, m_supers)
                    if not (br_rec_cut and not is_obj_host):
                        cls_hits = []
                        for anc_c in sorted(host_dr):
                            b_anc = br_c_by_name_all.get(anc_c)
                            if b_anc is not None:
                                in_b = b_anc in br_braces
                                ia_set = host_dr.get(anc_c)
                                for es in found.ext_fun_specs.get(b_anc, {}).get(fn_name, ()):
                                    if operator_only and not (es.get("_is_operator") or es.get("_is_override")):
                                        continue
                                    if es.get("_is_private") and not in_b:
                                        continue
                                    tmp_h = []
                                    _match_append_ext_sig(
                                        es, tmp_h, t_key, br_cf, canon_key=anc_c, ia_set=ia_set,
                                        type_param_names_map=m_pnames, type_supers=m_supers,
                                        project_types=project_types, mark_ext_invoke=mark_ext_invoke,
                                        ext_tier=(10_000 + step_c * 100 if mark_ext_invoke else None),
                                    )
                                    for hs in tmp_h:
                                        cls_hits.append((anc_c, hs))
                            elif project_types:
                                fq_a = f"{br_pkg}.{anc_c}" if (br_pkg and "." not in anc_c) else anc_c
                                for _ip, es in project_types.get("member_ext_fun_sigs", {}).get(fq_a, {}).get(fn_name, ()):
                                    if operator_only and not (es.get("_is_operator") or es.get("_is_override")):
                                        continue
                                    tmp_h = []
                                    _match_append_ext_sig(
                                        es, tmp_h, qual_tk, br_cf, canon_key=anc_c, ia_set=host_dr.get(anc_c),
                                        type_param_names_map=m_pnames, type_supers=m_supers,
                                        project_types=project_types, mark_ext_invoke=mark_ext_invoke,
                                        ext_tier=(10_000 + step_c * 100 if mark_ext_invoke else None),
                                    )
                                    for hs in tmp_h:
                                        cls_hits.append((anc_c, hs))
                        cls_tier = _filter_ext_override_winners(
                            cls_hits, br_pkg, found.all_types_set, m_supers, m_pnames, require_operator=operator_only,
                        )
                        if cls_tier:
                            tiers.append(cls_tier)
                    own_comp_tier = []
                    cb_idx = None
                    if hb_idx is not None:
                        for _cb, _chb in found.companion_owner.items():
                            if _chb == hb_idx and _cb != hb_idx:
                                cb_idx = _cb
                                break
                    if cb_idx is not None:
                        allow_priv = (cb_idx in br_braces) or (hb_idx in br_braces)
                        own_comp_canon = found.class_canonical_names.get(cb_idx)
                        own_comp_hits = []
                        t_own_comp = 10_000 + step_c * 100 + 1 if mark_ext_invoke else None
                        for es in found.ext_fun_specs.get(cb_idx, {}).get(fn_name, ()):
                            if operator_only and not (es.get("_is_operator") or es.get("_is_override")):
                                continue
                            if es.get("_is_private") and not allow_priv:
                                continue
                            tmp_oc = []
                            _match_append_ext_sig(
                                es, tmp_oc, t_key, br_cf, type_param_names_map=m_pnames, type_supers=m_supers,
                                project_types=project_types, mark_ext_invoke=mark_ext_invoke,
                                ext_tier=t_own_comp,
                            )
                            for hs in tmp_oc:
                                own_comp_hits.append((own_comp_canon, hs))
                        if own_comp_canon:
                            own_comp_hits.extend(_collect_companion_super_ext_hits(
                                own_comp_canon, allow_priv, t_key, qual_tk, br_cf,
                                found, br_c_by_name_all, br_braces, local_fqn_br, project_types, br_pkg,
                                m_supers, m_pnames, fn_name=fn_name, operator_only=operator_only,
                                mark_ext_invoke=mark_ext_invoke, ext_tier=t_own_comp,
                            ))
                        own_comp_tier = _filter_ext_override_winners(
                            own_comp_hits, br_pkg, found.all_types_set, m_supers, m_pnames, require_operator=operator_only,
                        )
                    if own_comp_tier:
                        tiers.append(own_comp_tier)
                    anc_comp_by_dist = {}
                    comp_canon_map_br = project_types.get("companion_canons", {}) if project_types else {}
                    for anc_c in sorted(host_dr):
                        if anc_c == host_c or _is_interface_canon(anc_c, br_pkg, m_tkinds_br):
                            continue
                        d_anc = anc_dists.get(anc_c, 90)
                        t_anc = 10_000 + step_c * 100 + 2 + min(d_anc, 90)
                        b_anc = br_c_by_name_all.get(anc_c)
                        if b_anc is not None:
                            acb_idx = None
                            for _cb, _chb in found.companion_owner.items():
                                if _chb == b_anc and _cb != b_anc:
                                    acb_idx = _cb
                                    break
                            if acb_idx is not None and (b_anc in br_braces or b_anc not in found.host_private_companions):
                                anc_comp_c = found.class_canonical_names.get(acb_idx) or anc_c
                                dest_d = anc_comp_by_dist.setdefault(d_anc, {}).setdefault(anc_comp_c, [])
                                for es in found.ext_fun_specs.get(acb_idx, {}).get(fn_name, ()):
                                    if operator_only and not (es.get("_is_operator") or es.get("_is_override")):
                                        continue
                                    if es.get("_is_private") and acb_idx not in br_braces:
                                        continue
                                    tmp_ac = []
                                    _match_append_ext_sig(
                                        es, tmp_ac, t_key, br_cf, type_param_names_map=m_pnames, type_supers=m_supers,
                                        project_types=project_types, mark_ext_invoke=mark_ext_invoke,
                                        ext_tier=(t_anc if mark_ext_invoke else None),
                                    )
                                    for hs in tmp_ac:
                                        dest_d.append((anc_comp_c, hs))
                                if anc_comp_c:
                                    dest_d.extend(_collect_companion_super_ext_hits(
                                        anc_comp_c, (b_anc in br_braces), t_key, qual_tk, br_cf,
                                        found, br_c_by_name_all, br_braces, local_fqn_br, project_types, br_pkg,
                                        m_supers, m_pnames, fn_name=fn_name, operator_only=operator_only,
                                        mark_ext_invoke=mark_ext_invoke, ext_tier=(t_anc if mark_ext_invoke else None),
                                    ))
                        elif project_types:
                            fq_a = f"{br_pkg}.{anc_c}" if (br_pkg and "." not in anc_c) else anc_c
                            comp_c = comp_canon_map_br.get(anc_c) or comp_canon_map_br.get(fq_a)
                            if comp_c:
                                dest_d = anc_comp_by_dist.setdefault(d_anc, {}).setdefault(comp_c, [])
                                for _ip, es in project_types.get("member_ext_fun_sigs", {}).get(comp_c, {}).get(fn_name, ()):
                                    if operator_only and not (es.get("_is_operator") or es.get("_is_override")):
                                        continue
                                    tmp_ac = []
                                    _match_append_ext_sig(
                                        es, tmp_ac, qual_tk, br_cf, type_param_names_map=m_pnames, type_supers=m_supers,
                                        project_types=project_types, mark_ext_invoke=mark_ext_invoke,
                                        ext_tier=(t_anc if mark_ext_invoke else None),
                                    )
                                    for hs in tmp_ac:
                                        dest_d.append((comp_c, hs))
                                dest_d.extend(_collect_companion_super_ext_hits(
                                    comp_c, False, t_key, qual_tk, br_cf,
                                    found, br_c_by_name_all, br_braces, local_fqn_br, project_types, br_pkg,
                                    m_supers, m_pnames, fn_name=fn_name, operator_only=operator_only,
                                    mark_ext_invoke=mark_ext_invoke, ext_tier=(t_anc if mark_ext_invoke else None),
                                ))
                    for _d_k in sorted(anc_comp_by_dist):
                        dist_out = []
                        for _cc_k in sorted(anc_comp_by_dist[_d_k]):
                            _extend_unique_sigs(dist_out, _filter_ext_override_winners(
                                anc_comp_by_dist[_d_k][_cc_k], br_pkg, found.all_types_set, m_supers, m_pnames, require_operator=operator_only,
                            ))
                        if dist_out:
                            tiers.append(dist_out)
                    if hb_idx is not None and hb_idx in found.static_boundary_braces:
                        br_rec_cut = True
            tiers.extend(_collect_top_ext_import_tiers(
                t_key, qual_tk, fn_name, found, br_pkg, star_imports, imp_aliases,
                project_types, br_cf, type_param_names_map=m_pnames, type_supers=m_supers,
                operator_only=operator_only, mark_ext_invoke=mark_ext_invoke,
            ))
            return tiers

        def _val_sigs_for(vt, has_rec=False, all_braces=(), inst_ancestors=None, src_val_slot=None, _visited=(), include_exts=True, br_cn=()):
            if vt is None:
                return ()
            if vt[0] == "intersection":
                out_iv = []
                for sub_k in vt[1]:
                    out_iv.extend(_val_sigs_for(
                        (sub_k[0], sub_k[1], vt[2] or sub_k[2]),
                        has_rec=has_rec, all_braces=all_braces, inst_ancestors=inst_ancestors,
                        src_val_slot=src_val_slot, _visited=_visited, include_exts=include_exts, br_cn=br_cn,
                    ))
                return tuple(out_iv)
            ext_out = []
            if include_exts:
                for et in _br_active_ext_tiers(vt, "invoke", br_cn=br_cn, br_braces=all_braces, inst_ancestors=inst_ancestors, operator_only=True, mark_ext_invoke=True):
                    _extend_unique_sigs(ext_out, et)
            if vt[2]:
                return tuple(ext_out)
            if vt[0] == "mvar" and vt not in _visited:
                next_vis = (*_visited, vt)
                out_mv = []
                for bk in _mvar_bound_candidates(vt):
                    out_mv.extend(_val_sigs_for(
                        bk, has_rec=has_rec, all_braces=all_braces, inst_ancestors=inst_ancestors,
                        src_val_slot=src_val_slot, _visited=next_vis, include_exts=False, br_cn=br_cn,
                    ))
                return (*out_mv, *ext_out)
            sv = _sig_from_fn_key(vt, has_receiver=has_rec)
            if sv is not None:
                if src_val_slot is not None:
                    sv = dict(sv, _src_val_slot=src_val_slot)
                return (sv, *ext_out)
            eff_vt = vt
            if eff_vt[0] == "ext" and eff_vt[1] and project_types:
                eb, ea = _ext_split(eff_vt[1])
                if eb in project_types.get("all_declared", ()):
                    eff_vt = ("declared", (eb, ea) if ea else eb, eff_vt[2])
            if eff_vt[0] == "declared":
                db, da = _declared_split(eff_vt[1])
                inv_s, _, _ = _collect_declared_invoke_sigs(
                    db, da, found, project_types, br_c_by_name_all,
                    type_supers=found.type_supers, type_param_names=found.type_param_names,
                    all_braces=all_braces, inst_ancestors=inst_ancestors,
                )
                return (*inv_s, *ext_out)
            return tuple(ext_out)

        def _make_br_ctx(
            br_ob, br_cn, is_comp_ctx=False, sig_mvar_env=None, sig_param_types=None,
            skip_sig=None, active_slot=None, sig_rec_type=None, sig_fun_label=None,
        ):
            br_c_by_name = br_c_by_name_all
            eff_host_b = found.companion_owner.get(br_ob, br_ob) if is_comp_ctx else br_ob
            eff_comp_b = br_c_by_name.get(".".join(br_cn)) if (is_comp_ctx and br_cn) else br_ob

            def _br_this_receiver_key(label=None):
                if label is None:
                    if sig_rec_type is not None:
                        return sig_rec_type
                    return ("declared", ".".join(br_cn), False) if br_cn else None
                if sig_rec_type is not None and sig_fun_label == label:
                    return sig_rec_type
                if br_cn:
                    for idx_cn in range(len(br_cn) - 1, -1, -1):
                        if br_cn[idx_cn] == label:
                            return ("declared", ".".join(br_cn[:idx_cn + 1]), False)
                return None

            def _rec_dep(dep_slot):
                if slot_deps is not None and active_slot is not None and dep_slot is not None:
                    slot_deps.setdefault(active_slot, set()).add(dep_slot)

            def _br_is_top_or_comp(fs, fe):
                if fs + 1 == fe and is_identifier(tokens[fs][0]):
                    fn = name(tokens[fs][0])
                    if fn in found.top_fun_sigs:
                        return True
                    if eff_comp_b is not None and eff_comp_b >= 0 and fn in found.member_fun_specs.get(eff_comp_b, {}):
                        return True
                    if eff_host_b is not None and eff_host_b >= 0 and any(
                        not s.get("_from_val_prop") for s in found.static_fun_specs.get(eff_host_b, {}).get(fn, ())
                    ):
                        return True
                return False

            def _br_var_lookup(ident):
                if sig_param_types and ident in sig_param_types:
                    return sig_param_types[ident]
                if not is_comp_ctx and eff_host_b >= 0:
                    psig = class_primary_sigs.get(eff_host_b)
                    if psig is not None:
                        for (p_n, _, _), p_tk in zip(psig.get("params", ()), psig.get("param_types", ())):
                            if p_n == ident:
                                return p_tk
                    if eff_host_b in found.value_member_types and ident in found.value_member_types[eff_host_b]:
                        _rec_dep(("val", id(found.value_member_types), eff_host_b, ident))
                        return found.value_member_types[eff_host_b][ident]
                if eff_comp_b is not None and eff_comp_b >= 0 and eff_comp_b in found.value_member_types and ident in found.value_member_types[eff_comp_b]:
                    _rec_dep(("val", id(found.value_member_types), eff_comp_b, ident))
                    return found.value_member_types[eff_comp_b][ident]
                if eff_host_b >= 0 and eff_host_b in found.static_value_types_map and ident in found.static_value_types_map[eff_host_b]:
                    _rec_dep(("sval", id(found.static_value_types_map), eff_host_b, ident))
                    return found.static_value_types_map[eff_host_b][ident]
                if br_cn and len(br_cn) > 1:
                    for k_anc in range(len(br_cn) - 1, 0, -1):
                        anc_b = br_c_by_name_all.get(".".join(br_cn[:k_anc]))
                        if anc_b is not None and anc_b in found.static_value_types_map and ident in found.static_value_types_map[anc_b]:
                            _rec_dep(("sval", id(found.static_value_types_map), anc_b, ident))
                            return found.static_value_types_map[anc_b][ident]
                if ident in found.value_member_types.get(-1, {}):
                    _rec_dep(("val", id(found.value_member_types), -1, ident))
                    return found.value_member_types[-1][ident]
                if project_types:
                    pt_top_slots = project_types.get("prod_top_value_slots", {})
                    pt_vals = project_types.get("prod_top_value_types", {})
                    _, top_vk = _lookup_project_top_value(
                        ident, pt_vals, imp_aliases, ".".join(pkg_parts) if pkg_parts else "", star_imports,
                        pt_val_names=project_types.get("prod_top_value_names", ()),
                    )
                    if top_vk is not None:
                        if ident in imp_aliases:
                            ifqn = ".".join(imp_aliases[ident])
                            if ifqn in pt_top_slots:
                                _rec_dep(pt_top_slots[ifqn])
                        sfqn = f"{'.'.join(pkg_parts)}.{ident}" if pkg_parts else ident
                        if sfqn in pt_top_slots:
                            _rec_dep(pt_top_slots[sfqn])
                        for spkg in sorted(star_imports or ()):
                            st_f = f"{spkg}.{ident}"
                            if st_f in pt_top_slots:
                                _rec_dep(pt_top_slots[st_f])
                        return top_vk
                return None

            def _br_is_owner(cb):
                if eff_host_b < 0 and (eff_comp_b is None or eff_comp_b < 0):
                    return False
                if eff_host_b >= 0 and found.class_canonical_names.get(eff_host_b) == cb:
                    return True
                if eff_comp_b is not None and eff_comp_b >= 0 and found.class_canonical_names.get(eff_comp_b) == cb:
                    return True
                return False

            def _br_ctor_sigs(cb):
                if eff_host_b >= 0 and found.class_canonical_names.get(eff_host_b) == cb and eff_host_b in found.self_ctor_sigs:
                    return found.self_ctor_sigs[eff_host_b]
                if eff_comp_b is not None and eff_comp_b >= 0 and found.class_canonical_names.get(eff_comp_b) == cb and eff_comp_b in found.self_ctor_sigs:
                    return found.self_ctor_sigs[eff_comp_b]
                return canon_ctor_sigs.get(cb, ())

            br_res_fn = lambda s0, e0: _resolve_type_key(
                tokens, s0, e0, br_cn, found.all_types_set, pkg_parts, resolved_aliases,
                imported_aliases=imp_aliases, _type_env=sig_mvar_env, alias_defs=raw_typealiases, project_types=project_types,
                star_imports=star_imports,
            )
            br_cs_fn = lambda ks, hn: _compute_common_super_key(
                ks, hn, type_supers=found.type_supers, type_param_names=found.type_param_names,
                type_variances=found.type_variances, project_types=project_types,
            )
            br_call_depth = [0]

            def _br_lookup_call_ret(c_lo, c_hi):
                if br_call_depth[0] >= 6:
                    return None
                br_call_depth[0] += 1
                try:
                    br_canon = ".".join(br_cn) if br_cn else None
                    br_braces = {b for b in (eff_host_b, eff_comp_b) if b is not None and b >= 0}
                    if br_cn:
                        for k_br in range(1, len(br_cn)):
                            anc_b = br_c_by_name_all.get(".".join(br_cn[:k_br]))
                            if anc_b is not None and anc_b >= 0:
                                br_braces.add(anc_b)
                    br_inst_anc = {}
                    if br_canon:
                        _br_dr, _ = _reach_declared_supers(
                            br_canon, (),
                            type_supers={**found.type_supers, **((project_types or {}).get("type_supers") or {})},
                            type_param_names={**found.type_param_names, **((project_types or {}).get("type_param_names") or {})},
                        )
                        br_inst_anc[br_canon] = _br_dr
                    br_cf_bind = lambda vt_b, has_receiver=False, src_val_slot=None: (
                        _val_sigs_for(vt_b, has_rec=has_receiver, all_braces=br_braces, inst_ancestors=br_inst_anc, src_val_slot=src_val_slot, br_cn=br_cn),
                        False,
                    )

                    def _br_cands(c_idx, bl, _cs):
                        c_fn_br = name(tokens[c_idx][0])
                        br_pkg_c = ".".join(pkg_parts) if pkg_parts else ""
                        br_mk = dict(
                            type_supers=found.type_supers, type_variances=found.type_variances,
                            type_param_names=found.type_param_names, type_param_bounds=found.type_param_bounds,
                            project_types=project_types, type_kinds=found.type_kinds,
                            local_pkg=br_pkg_c, local_types=found.all_types_set,
                        )
                        br_cf = lambda a, r: _type_compatible(a, r, **br_mk)

                        def _br_pick_first_tier(tiers):
                            for tier in tiers:
                                if not tier:
                                    continue
                                if any(_matches_sig(_cs, s, compat_fn=br_cf, match_kw=br_mk) for s in tier):
                                    return tier
                            out_b = []
                            for tier in tiers:
                                out_b.extend(tier)
                            return tuple(out_b)

                        if c_idx == bl:
                            tiers = []
                            if sig_param_types and c_fn_br in sig_param_types:
                                param_v = _val_sigs_for(
                                    sig_param_types[c_fn_br], all_braces=br_braces, inst_ancestors=br_inst_anc, br_cn=br_cn,
                                )
                                if param_v:
                                    tiers.append(param_v)
                            if br_braces:
                                m_funs = []
                                m_vals = []
                                st_funs = []
                                st_vals = []
                                if is_comp_ctx:
                                    if eff_comp_b is not None and eff_comp_b >= 0:
                                        m_funs.extend(found.member_fun_specs.get(eff_comp_b, {}).get(c_fn_br, ()))
                                        m_vals.extend(_val_sigs_for(
                                            found.value_member_types.get(eff_comp_b, {}).get(c_fn_br),
                                            has_rec=(c_fn_br in found.value_member_has_rec.get(eff_comp_b, ())),
                                            all_braces=br_braces, inst_ancestors=br_inst_anc,
                                            src_val_slot=("val", id(found.value_member_types), eff_comp_b, c_fn_br),
                                        ))
                                else:
                                    if br_canon:
                                        bf_m, bv_m = _lookup_declared_member_sigs(
                                            ("declared", br_canon, False), c_fn_br, found, project_types, br_c_by_name,
                                            type_supers=found.type_supers, type_param_names=found.type_param_names,
                                            all_braces=br_braces, inst_ancestors=br_inst_anc, classify_fn=br_cf_bind,
                                            record_dep=_rec_dep,
                                        )
                                        m_funs.extend(bf_m)
                                        m_vals.extend(bv_m)
                                    else:
                                        m_funs.extend(found.member_fun_specs.get(eff_host_b, {}).get(c_fn_br, ()))
                                        m_vals.extend(_val_sigs_for(
                                            found.value_member_types.get(eff_host_b, {}).get(c_fn_br),
                                            has_rec=(c_fn_br in found.value_member_has_rec.get(eff_host_b, ())),
                                            all_braces=br_braces, inst_ancestors=br_inst_anc,
                                            src_val_slot=("val", id(found.value_member_types), eff_host_b, c_fn_br),
                                        ))
                                    st_all = found.static_fun_specs.get(eff_host_b, {}).get(c_fn_br, ())
                                    st_funs.extend(s for s in st_all if not s.get("_from_val_prop"))
                                    st_vt = found.static_value_types_map.get(eff_host_b, {}).get(c_fn_br)
                                    if st_vt is not None:
                                        st_vals.extend(_val_sigs_for(
                                            st_vt, all_braces=br_braces, inst_ancestors=br_inst_anc,
                                            src_val_slot=("sval", id(found.static_value_types_map), eff_host_b, c_fn_br),
                                        ))
                                    else:
                                        st_vals.extend(s for s in st_all if s.get("_from_val_prop"))
                                    if br_cn and len(br_cn) > 1 and not st_funs and not st_vals:
                                        for k_anc in range(len(br_cn) - 1, 0, -1):
                                            anc_b = br_c_by_name_all.get(".".join(br_cn[:k_anc]))
                                            if anc_b is None:
                                                continue
                                            a_st = found.static_fun_specs.get(anc_b, {}).get(c_fn_br, ())
                                            st_funs.extend(s for s in a_st if not s.get("_from_val_prop"))
                                            a_vt = found.static_value_types_map.get(anc_b, {}).get(c_fn_br)
                                            if a_vt is not None:
                                                st_vals.extend(_val_sigs_for(
                                                    a_vt, all_braces=br_braces, inst_ancestors=br_inst_anc,
                                                    src_val_slot=("sval", id(found.static_value_types_map), anc_b, c_fn_br),
                                                ))
                                            else:
                                                st_vals.extend(s for s in a_st if s.get("_from_val_prop"))
                                            if st_funs or st_vals:
                                                break
                                if m_funs:
                                    tiers.append(tuple(m_funs))
                                if m_vals:
                                    tiers.append(tuple(m_vals))
                                if st_funs:
                                    tiers.append(tuple(st_funs))
                                if st_vals:
                                    tiers.append(tuple(st_vals))
                            imp_fqn = ".".join(imp_aliases[c_fn_br]) if (imp_aliases and c_fn_br in imp_aliases) else None
                            same_fqn = f"{'.'.join(pkg_parts)}.{c_fn_br}" if pkg_parts else c_fn_br
                            pf_map = project_types.get("prod_top_fun_sigs", {}) if project_types else {}
                            pt_vals = project_types.get("prod_top_value_types", {}) if project_types else {}
                            pt_vslots = project_types.get("prod_top_value_slots", {}) if project_types else {}
                            if imp_fqn and imp_fqn != same_fqn:
                                imp_c = tuple(pf_map.get(imp_fqn, ()))
                                if imp_c:
                                    tiers.append(imp_c)
                                imp_v = _val_sigs_for(
                                    pt_vals.get(imp_fqn), all_braces=br_braces, inst_ancestors=br_inst_anc,
                                    src_val_slot=pt_vslots.get(imp_fqn),
                                )
                                if imp_v:
                                    tiers.append(imp_v)
                            same_c = list(found.top_fun_sigs.get(c_fn_br, ()))
                            if same_fqn in pf_map:
                                seen_same = {id(s) for s in same_c}
                                same_c.extend(s for s in pf_map[same_fqn] if s.get("_src_sig_id") not in seen_same)
                            if same_c:
                                tiers.append(tuple(same_c))
                            same_v = list(_val_sigs_for(
                                found.value_member_types.get(-1, {}).get(c_fn_br),
                                has_rec=(c_fn_br in found.value_member_has_rec.get(-1, ())),
                                all_braces=br_braces, inst_ancestors=br_inst_anc,
                                src_val_slot=("val", id(found.value_member_types), -1, c_fn_br),
                            ))
                            if same_fqn in pt_vals and c_fn_br not in found.value_member_types.get(-1, {}):
                                same_v.extend(_val_sigs_for(
                                    pt_vals[same_fqn], all_braces=br_braces, inst_ancestors=br_inst_anc,
                                    src_val_slot=pt_vslots.get(same_fqn),
                                ))
                            if same_v:
                                tiers.append(tuple(same_v))
                            star_c = []
                            star_v = []
                            for spkg in sorted(star_imports or ()):
                                sfqn = f"{spkg}.{c_fn_br}"
                                if sfqn != imp_fqn and sfqn != same_fqn:
                                    star_c.extend(pf_map.get(sfqn, ()))
                                    star_v.extend(_val_sigs_for(
                                        pt_vals.get(sfqn), all_braces=br_braces, inst_ancestors=br_inst_anc,
                                        src_val_slot=pt_vslots.get(sfqn),
                                    ))
                            if star_c:
                                tiers.append(tuple(star_c))
                            if star_v:
                                tiers.append(tuple(star_v))
                            return _br_pick_first_tier(tiers)
                        dot_i = c_idx - 1
                        if dot_i < bl or tokens[dot_i][0] != ".":
                            return ()

                        def _br_static_obj_sigs(qb):
                            st_funs = []
                            st_vals = []
                            l_canon = br_c_by_name.get(qb)
                            if l_canon is not None:
                                if _local_static_receiver_hidden(l_canon, qb, found, br_c_by_name, br_braces):
                                    return ()
                                in_q = l_canon in br_braces
                                if in_q or l_canon not in found.host_private_companions:
                                    st_all = [
                                        s for s in found.static_fun_specs.get(l_canon, {}).get(c_fn_br, ())
                                        if in_q or not s.get("_is_private")
                                    ]
                                    st_funs.extend(s for s in st_all if not s.get("_from_val_prop"))
                                    sv_s = _val_sigs_for(
                                        found.static_value_types_map.get(l_canon, {}).get(c_fn_br),
                                        all_braces=br_braces, inst_ancestors=br_inst_anc,
                                        src_val_slot=("sval", id(found.static_value_types_map), l_canon, c_fn_br),
                                    )
                                    if sv_s:
                                        st_vals.extend(sv_s)
                                    else:
                                        st_vals.extend(s for s in st_all if s.get("_from_val_prop"))
                                if qb in found.object_names:
                                    st_funs.extend(
                                        s for s in found.member_fun_specs.get(l_canon, {}).get(c_fn_br, ())
                                        if in_q or not s.get("_is_private")
                                    )
                                    if in_q or (
                                        c_fn_br not in found.private_value_members.get(l_canon, ())
                                        and c_fn_br not in found.protected_value_members.get(l_canon, ())
                                    ):
                                        vm_t = found.value_member_types.get(l_canon, {}).get(c_fn_br)
                                        st_vals.extend(_val_sigs_for(
                                            vm_t, has_rec=(c_fn_br in found.value_member_has_rec.get(l_canon, ())),
                                            all_braces=br_braces, inst_ancestors=br_inst_anc,
                                            src_val_slot=("val", id(found.value_member_types), l_canon, c_fn_br),
                                        ))
                            elif project_types:
                                st_all = project_types.get("static_fun_sigs", {}).get(qb, {}).get(c_fn_br, ())
                                st_funs.extend(s for s in st_all if not s.get("_from_val_prop"))
                                sv_s = _val_sigs_for(
                                    project_types.get("static_value_types", {}).get(qb, {}).get(c_fn_br),
                                    all_braces=br_braces, inst_ancestors=br_inst_anc,
                                    src_val_slot=project_types.get("static_value_slots", {}).get(qb, {}).get(c_fn_br),
                                )
                                if sv_s:
                                    st_vals.extend(sv_s)
                                else:
                                    st_vals.extend(s for s in st_all if s.get("_from_val_prop"))
                                if qb in project_types.get("object_names", ()):
                                    st_funs.extend(project_types.get("member_fun_sigs", {}).get(qb, {}).get(c_fn_br, ()))
                                    if c_fn_br not in project_types.get("protected_value_members", {}).get(qb, ()):
                                        vm_t = project_types.get("value_member_types", {}).get(qb, {}).get(c_fn_br)
                                        st_vals.extend(_val_sigs_for(
                                            vm_t, has_rec=(c_fn_br in project_types.get("value_member_has_rec", {}).get(qb, ())),
                                            all_braces=br_braces, inst_ancestors=br_inst_anc,
                                            src_val_slot=project_types.get("value_member_slots", {}).get(qb, {}).get(c_fn_br),
                                        ))
                            return _br_pick_first_tier((st_funs, st_vals))

                        is_ident_chain = (
                            bl < dot_i
                            and all(
                                ((k == bl and tokens[k][0] == "this") or (is_identifier(tokens[k][0]) and tokens[k][0] not in KOTLIN_HARD_KEYWORDS))
                                and (k + 1 == dot_i or tokens[k + 1][0] == ".")
                                for k in range(bl, dot_i, 2)
                            )
                            and (dot_i - bl) % 2 == 1
                        )
                        if is_ident_chain:
                            head_tok = tokens[bl][0]
                            head_id = name(head_tok) if head_tok != "this" else None
                            head_lex = False
                            head_k = None
                            if head_tok == "this":
                                head_lex = True
                                head_k = _br_this_receiver_key()
                            else:
                                vk = _br_var_lookup(head_id)
                                found_top_v = False
                                if vk is None and project_types:
                                    found_top_v, vk = _lookup_project_top_value(
                                        head_id, project_types.get("prod_top_value_types", {}),
                                        imp_aliases, ".".join(pkg_parts) if pkg_parts else "", star_imports,
                                        pt_val_names=project_types.get("prod_top_value_names", ()),
                                    )
                                in_file_or_cls = (
                                    head_id in found.value_member_names.get(-1, ())
                                    or (not is_comp_ctx and eff_host_b >= 0 and head_id in found.value_member_names.get(eff_host_b, ()))
                                    or (eff_comp_b is not None and eff_comp_b >= 0 and head_id in found.value_member_names.get(eff_comp_b, ()))
                                    or (eff_host_b >= 0 and head_id in found.static_value_names.get(eff_host_b, ()))
                                )
                                if vk is not None or in_file_or_cls or found_top_v:
                                    head_lex = True
                                    head_k = vk
                            if head_lex:
                                recv_k_b = _walk_member_prop_chain(
                                    head_k, tokens, range(bl + 2, dot_i, 2), found, project_types, br_c_by_name,
                                    type_supers=found.type_supers, type_param_names=found.type_param_names,
                                    all_braces=br_braces, inst_ancestors=br_inst_anc, record_dep=_rec_dep,
                                )
                                if recv_k_b is None:
                                    return ()
                                ext_tiers_b = _br_active_ext_tiers(recv_k_b, c_fn_br, br_cn=br_cn, br_braces=br_braces, inst_ancestors=br_inst_anc)
                                if c_fn_br == "invoke" and (
                                    recv_k_b[0] in ("fn", "suspend_fn")
                                    or (recv_k_b[0] == "mvar" and any(bk is not None and bk[0] in ("fn", "suspend_fn") for bk in _mvar_bound_candidates(recv_k_b)))
                                ):
                                    fn_ms_b = _val_sigs_for(recv_k_b, include_exts=False, all_braces=br_braces, inst_ancestors=br_inst_anc, br_cn=br_cn)
                                    if fn_ms_b:
                                        return _br_pick_first_tier((fn_ms_b, *ext_tiers_b))
                                bf, bv = _lookup_declared_member_sigs(
                                    recv_k_b, c_fn_br, found, project_types, br_c_by_name,
                                    type_supers=found.type_supers, type_param_names=found.type_param_names,
                                    all_braces=br_braces, inst_ancestors=br_inst_anc, classify_fn=br_cf_bind,
                                    record_dep=_rec_dep,
                                )
                                m_res_b = _br_pick_first_tier((bf, bv))
                                if not ext_tiers_b or (m_res_b and any(_matches_sig(_cs, s, compat_fn=br_cf, match_kw=br_mk) for s in m_res_b)):
                                    return _br_pick_first_tier((bf, bv))
                                return _br_pick_first_tier((bf, bv, *ext_tiers_b))
                        q_obj = br_res_fn(bl, dot_i)
                        if q_obj is not None and q_obj[0] == "declared":
                            qb, _ = _declared_split(q_obj[1])
                            return _br_static_obj_sigs(qb)
                        if not is_ident_chain:
                            def _br_ident_chain_expr(e_lo, e_hi):
                                if e_hi - e_lo == 3 and tokens[e_lo][0] == "this" and tokens[e_lo + 1][0] == "@" and is_identifier(tokens[e_lo + 2][0]):
                                    return _br_this_receiver_key(name(tokens[e_lo + 2][0]))
                                if e_lo + 1 == e_hi:
                                    ht = tokens[e_lo][0]
                                    if ht == "this":
                                        if sig_rec_type is not None:
                                            return _br_this_receiver_key()
                                        return ("declared", ".".join(br_cn), False) if br_cn else None
                                    if is_identifier(ht) and ht not in KOTLIN_HARD_KEYWORDS:
                                        hid = name(ht)
                                        vk_e = _br_var_lookup(hid)
                                        if vk_e is not None:
                                            return vk_e
                                        if project_types:
                                            ftv, pvk = _lookup_project_top_value(
                                                hid, project_types.get("prod_top_value_types", {}),
                                                imp_aliases, ".".join(pkg_parts) if pkg_parts else "", star_imports,
                                                pt_val_names=project_types.get("prod_top_value_names", ()),
                                            )
                                            if ftv and pvk is not None:
                                                return pvk
                                qo = br_res_fn(e_lo, e_hi)
                                if qo is not None and qo[0] == "declared":
                                    qbo, _ = _declared_split(qo[1])
                                    if qbo in found.object_names or (project_types and qbo in project_types.get("object_names", ())):
                                        return qo
                                return None

                            recv_ch = _resolve_chained_receiver_key(
                                tokens, bl, dot_i,
                                walk_prop_fn=lambda rk, pidxs: _walk_member_prop_chain(
                                    rk, tokens, pidxs, found, project_types, br_c_by_name,
                                    type_supers=found.type_supers, type_param_names=found.type_param_names,
                                    all_braces=br_braces, inst_ancestors=br_inst_anc, record_dep=_rec_dep,
                                ),
                                ctor_fn=br_ctor_fn,
                                call_ret_fn=_br_lookup_call_ret,
                                expr_ident_fn=_br_ident_chain_expr,
                            )
                            if recv_ch is not None:
                                ext_tiers_c = _br_active_ext_tiers(recv_ch, c_fn_br, br_cn=br_cn, br_braces=br_braces, inst_ancestors=br_inst_anc)
                                if c_fn_br == "invoke" and (
                                    recv_ch[0] in ("fn", "suspend_fn")
                                    or (recv_ch[0] == "mvar" and any(bk is not None and bk[0] in ("fn", "suspend_fn") for bk in _mvar_bound_candidates(recv_ch)))
                                ):
                                    fn_ms_c = _val_sigs_for(recv_ch, include_exts=False, all_braces=br_braces, inst_ancestors=br_inst_anc, br_cn=br_cn)
                                    if fn_ms_c:
                                        return _br_pick_first_tier((fn_ms_c, *ext_tiers_c))
                                bf_c, bv_c = _lookup_declared_member_sigs(
                                    recv_ch, c_fn_br, found, project_types, br_c_by_name,
                                    type_supers=found.type_supers, type_param_names=found.type_param_names,
                                    all_braces=br_braces, inst_ancestors=br_inst_anc, classify_fn=br_cf_bind,
                                    record_dep=_rec_dep,
                                )
                                m_res_c = _br_pick_first_tier((bf_c, bv_c))
                                if not ext_tiers_c or (m_res_c and any(_matches_sig(_cs, s, compat_fn=br_cf, match_kw=br_mk) for s in m_res_c)):
                                    return _br_pick_first_tier((bf_c, bv_c))
                                return _br_pick_first_tier((bf_c, bv_c, *ext_tiers_c))
                        return _dotted_pkg_top_fun_cands(tokens, bl, c_idx, c_fn_br, pkg_parts, found.top_fun_sigs, project_types)

                    def _br_rec_sig_dep(w):
                        v_slot = w.get("_src_val_slot")
                        _rec_dep(v_slot if v_slot is not None else ("sig", w.get("_src_sig_id") or id(w)))

                    return _resolve_call_expr_ret_key(
                        tokens, c_lo, c_hi, _br_cands,
                        resolve_type_fn=br_res_fn, lookup_var_type_fn=_br_var_lookup,
                        common_super_fn=br_cs_fn, infer_ctor_fn=br_ctor_fn,
                        lookup_call_ret_fn=_br_lookup_call_ret,
                        match_kw=dict(
                            type_supers=found.type_supers, type_variances=found.type_variances,
                            type_param_names=found.type_param_names, type_param_bounds=found.type_param_bounds,
                            project_types=project_types, type_kinds=found.type_kinds,
                            local_pkg=(".".join(pkg_parts) if pkg_parts else ""), local_types=found.all_types_set,
                        ),
                        skip_sig=skip_sig,
                        record_sig_dep=_br_rec_sig_dep,
                        lookup_invoke_sigs_fn=lambda rk: br_cf_bind(rk)[0],
                    )
                finally:
                    br_call_depth[0] -= 1

            br_ctor_fn = lambda s0, e0: _infer_ctor_or_object_rhs_key(
                tokens, s0, e0, br_cn, found.all_types_set, pkg_parts, resolved_aliases,
                alias_defs=raw_typealiases, imported_aliases=imp_aliases, project_types=project_types,
                local_ctor_sigs_fn=_br_ctor_sigs, local_tp_names=found.type_param_names,
                object_names=found.object_names, companion_invoke_canons=found.companion_invoke_canons,
                is_fun_name_fn=_br_is_top_or_comp, lookup_var_type_fn=_br_var_lookup,
                local_type_supers=found.type_supers, local_type_variances=found.type_variances,
                local_type_param_bounds=found.type_param_bounds, companion_invoke_sigs=found.companion_invoke_sigs,
                is_owner_fn=_br_is_owner, lookup_call_ret_fn=_br_lookup_call_ret, star_imports=star_imports,
                local_type_kinds=found.type_kinds,
            )

            def _br_parsed_items(s0, e0):
                return _parse_parens_call_args(
                    tokens, s0, e0,
                    resolve_type_fn=br_res_fn, lookup_var_type_fn=_br_var_lookup,
                    common_super_fn=br_cs_fn, infer_ctor_fn=br_ctor_fn,
                    lookup_call_ret_fn=_br_lookup_call_ret,
                )

            return _br_lookup_call_ret, br_ctor_fn, _br_parsed_items

        for _br_pass in range(3):
            br_changed = False
            for is_comp, o_b, v_name, r_s, r_e, v_cn in pending_inferred_callable_vals:
                val_slot = (
                    "sval" if is_comp else "val",
                    id(found.static_value_types_map if is_comp else found.value_member_types),
                    o_b, v_name,
                )
                if frozen_sigs and val_slot in frozen_sigs:
                    continue
                _br_lookup_call_ret, br_ctor_fn, _br_parsed_items = _make_br_ctx(o_b, v_cn, is_comp_ctx=is_comp, active_slot=val_slot)
                inf_k, inf_has_rec = _inferred_callable_fn_key(
                    tokens, r_s, r_e, v_cn, found.all_types_set, pkg_parts,
                    resolved_aliases, alias_defs=raw_typealiases, imported_aliases=imp_aliases,
                    project_types=project_types, with_rec_flag=True, star_imports=star_imports,
                )
                if (inf_k is not None and inf_k[0] in ("fn", "suspend_fn")
                        and isinstance(inf_k[1], tuple) and len(inf_k[1]) == 2 and inf_k[1][1] is None):
                    val_parsed = _br_parsed_items(r_s, r_e)
                    if (len(val_parsed) == 1 and val_parsed[0][2] == "lambda"
                            and isinstance(val_parsed[0][3], tuple) and len(val_parsed[0][3]) == 4
                            and val_parsed[0][3][3] is not None):
                        inf_k = (inf_k[0], (inf_k[1][0], val_parsed[0][3][3]), inf_k[2])
                if inf_k is None:
                    inf_k = br_ctor_fn(r_s, r_e)
                if inf_k is None:
                    inf_k = _br_lookup_call_ret(r_s, r_e)
                if inf_k is not None:
                    if is_comp:
                        if found.static_value_types_map.get(o_b, {}).get(v_name) != inf_k:
                            found.static_value_types_map.setdefault(o_b, {})[v_name] = inf_k
                            br_changed = True
                        inf_sig = _sig_from_fn_key(inf_k, has_receiver=inf_has_rec)
                        existing = found.static_fun_specs.get(o_b, {}).get(v_name)
                        if inf_sig is not None and existing:
                            inf_ws = inf_sig.get("without_receiver_sig")
                            for ex_sig in existing:
                                if not ex_sig.get("param_types") and len(inf_sig["params"]) == len(ex_sig["params"]):
                                    ex_sig["param_types"] = inf_sig["param_types"]
                                    ex_sig["param_fn_expectations"] = inf_sig["param_fn_expectations"]
                                ex_ws = ex_sig.get("without_receiver_sig")
                                if inf_ws is not None and ex_ws is not None and not ex_ws.get("param_types") and len(inf_ws["params"]) == len(ex_ws["params"]):
                                    ex_ws["param_types"] = inf_ws["param_types"]
                                    ex_ws["param_fn_expectations"] = inf_ws["param_fn_expectations"]
                    else:
                        if found.value_member_types.get(o_b, {}).get(v_name) != inf_k:
                            found.value_member_types.setdefault(o_b, {})[v_name] = inf_k
                            br_changed = True
                        if inf_has_rec:
                            found.value_member_has_rec.setdefault(o_b, set()).add(v_name)
            for sig in pending_sigs:
                if frozen_sigs and ("sig", id(sig)) in frozen_sigs:
                    continue
                raw_br = sig.get("_raw_body_ret")
                if raw_br is None:
                    continue
                br_s, br_e, br_cn, br_ob = raw_br
                is_comp_br = br_ob in found.companion_owner
                sig_mvar_env = (
                    {tn: mv for tn, mv in zip(sig.get("_tp_names", ()), sig.get("_tp_mvars", ())) if tn and mv is not None}
                    if sig.get("_tp_names") and sig.get("_tp_mvars")
                    else None
                )
                sig_param_types = {}
                for (p_n, _, _), p_tk in zip(sig.get("params", ()), sig.get("param_types", ())):
                    if p_n is not None and p_n not in sig_param_types:
                        sig_param_types[p_n] = p_tk
                _br_lookup_call_ret, _, _br_parsed_items = _make_br_ctx(
                    br_ob, br_cn, is_comp_ctx=is_comp_br,
                    sig_mvar_env=sig_mvar_env, sig_param_types=sig_param_types, skip_sig=sig,
                    active_slot=("sig", id(sig)),
                    sig_rec_type=sig.get("receiver_type"), sig_fun_label=sig.get("_fun_name"),
                )
                br_parsed = _br_parsed_items(br_s, br_e)
                inferred_br = None
                if len(br_parsed) == 1 and br_parsed[0][2] == "type_key" and br_parsed[0][3] is not None:
                    inferred_br = br_parsed[0][3]
                elif len(br_parsed) == 1 and br_parsed[0][2] == "scalar_literal" and br_parsed[0][3] is not None:
                    if br_parsed[0][3][0] == "Null":
                        inferred_br = ("ext", ("Nothing",), True)
                    else:
                        r_lit = _default_scalar_type_name(br_parsed[0][3])
                        if r_lit is not None:
                            inferred_br = ("ext", (r_lit,), False)
                elif len(br_parsed) == 1 and br_parsed[0][2] == "lambda" and isinstance(br_parsed[0][3], tuple) and len(br_parsed[0][3]) == 4:
                    _, l_ar, l_pks, l_rk = br_parsed[0][3]
                    if l_ar is not None or l_rk is not None:
                        inferred_br = ("fn", (l_pks, l_rk), False)
                if inferred_br is None:
                    inferred_br = _br_lookup_call_ret(br_s, br_e)
                if inferred_br is not None and sig.get("return_type") != inferred_br:
                    sig["return_type"] = inferred_br
                    br_changed = True
            if not br_changed:
                break

    found.companion_owner = dict(companion_owner)
    _resolve_decl_types(None)
    found._re_resolve = _resolve_decl_types
    return found


class SourceFile:
    __slots__ = ("source_set", "path", "package", "references", "declarations", "all_types", "names", "r5_exempt",
                 "tokens", "header_end", "star_imports", "explicit_names")

    def __init__(self, source_set, path, package, references, declarations, tokens, header_end, star_imports,
                 explicit_names):
        self.source_set = source_set
        self.path = path
        self.package = package
        self.references = references  # [(行号, 目标, 整条链)]：import 的目标与正文里的全限定名
        self.declarations = declarations
        self.all_types = declarations.all_types
        self.names = declarations.names
        self.r5_exempt = source_set == LIB_SOURCE_SETS[1] or path.endswith(".android.kt")
        self.tokens = tokens
        self.header_end = header_end  # 文件头（package / import）之后的第一个 token：裸名引用从这里开始找
        self.star_imports = star_imports  # 星号导入的包
        self.explicit_names = explicit_names  # 具名导入引进来的简单名（as 别名按别名算）


def under(name, prefix):
    """name 是 prefix 本身或它的子包 / 成员。"""
    return name == prefix or name.startswith(prefix + ".")


def analyze(source_set, path, text):
    where = f"{source_set}/{path}"
    try:
        lexer = Tokens(text)
        tokens = TokenList(lexer.code(), lexer.tight_at, lexer.tight_ops)
    except ValueError as error:  # 词法错误要带上文件，否则无从排查
        raise ValueError(f"{where}：{error}") from None
    package = None
    imports = []
    star_imports = set()
    explicit_names = set()
    explicit_import_aliases = {}
    imported_invoke_pkgs = set()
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
                if target.endswith(".*"):
                    star_imports.add(target[:-2])
                elif tokens[index - 2][0] == "as":  # import a.b.C as D：正文里写的是 D
                    alias_id = name(tokens[index - 1][0])
                    explicit_names.add(alias_id)
                    explicit_import_aliases[alias_id] = tuple(target.split("."))
                else:
                    simple_imp = target.rpartition(".")[2]
                    explicit_names.add(simple_imp)
                    explicit_import_aliases[simple_imp] = tuple(target.split("."))
                    if simple_imp == "invoke" and "." in target:
                        imported_invoke_pkgs.add(target.rpartition(".")[0])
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
    return SourceFile(source_set, path, package, sorted(imports + list(qualified_names(tokens, skip))),
                      parse_declarations(tokens, package=package, imported_aliases=explicit_import_aliases, imported_invoke_pkgs=imported_invoke_pkgs, star_imports=star_imports, start_index=index), tokens, index, star_imports, explicit_names)


def containing_package(name, packages):
    """name 所在的包：它的各级前缀里最长、确实有文件声明的那个；没有返回 None。"""
    prefix = name
    while prefix is not None:
        if prefix in packages:
            return prefix
        prefix = prefix.rpartition(".")[0] if "." in prefix else None
    return None


def debug_reference(target, full, debug_types, packages):
    """main 或公共库对调试专属符号的引用：返回要登记的目标，没有返回 None。

    目标（import，或截到类的全限定名）落在调试专属符号之下即命中，登记的是这个符号的完整限定名；全限定名被截短时
    （…DebugOnly.preview.Probe 截成 …DebugOnly）再看整条链，链上同时压着调试专属的容器与成员时记最长的那个。
    目标落在只在 debug 声明的包里也算：所在包取整条链最长的、确实有文件声明的包前缀（在所有源集里找，不只看
    debug 的），所以 debug 包的生产子包（com.x.feature.prod）不算。
    """
    star = target.endswith(".*")
    name_ = target[:-2] if star else target
    chain = name_ if star else full
    leaked = [declared for declared in debug_types if under(name_, declared) or under(chain, declared)]
    if leaked:
        return max(leaked, key=len)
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


FOR_BOUNDARIES = ("in", "if", "when", "else", "return", "throw", "do", "try", "while", "break", "continue")


def debug_only_symbols(analyzed):
    """只在 debug 源集出现的顶层声明与包，供 R7 使用。

    返回 (only, extensions, packages)：only 是 {完整限定名: 简单名}，含类型与顶层函数 / 属性；extensions 是其中
    扩展成员的完整限定名（裸写的成员访问分不出接收者类型，它们不按裸名算）；packages 是各个已声明的包 →
    是否只在 debug 声明。同一个限定名或包在别的源集里也出现过就不算调试专属。
    """
    symbols, packages = {}, {}  # 完整限定名 → {(是否在 debug 源集, 是否扩展成员)}
    for source in analyzed:
        debug = source.source_set == DEBUG_SOURCE_SET
        packages[source.package] = packages.get(source.package, True) and debug
        for declared, extension in source.declarations.top_level:
            symbols.setdefault(f"{source.package}.{declared}", set()).add((debug, extension))
    only, extensions = {}, set()
    for symbol, owners in symbols.items():
        if all(debug for debug, _ in owners):
            only[symbol] = symbol.rpartition(".")[2]
            if all(extension for _, extension in owners):
                extensions.add(symbol)
    return only, extensions, packages


def declared_in_for(tokens, index):
    """tokens[index] 是 for (x in …) 或 for ((a, b) in …) 里的循环变量。

    往回只经过 (、逗号与名字（以及解构里成对的括号）就要碰到 for；碰到 in、if、return 这类关键字说明它在别的表达式里
    （if (x in y) 不是循环变量）。
    """
    cursor, depth = index - 1, 0
    while cursor > 0:
        token = tokens[cursor][0]
        if token == "for":
            break
        if token == ")" and depth == 0:
            depth += 1
        elif token == "(" and depth > 0:
            depth -= 1
        elif token not in ("(", ",", ")") and not (is_identifier(token) and token not in FOR_BOUNDARIES):
            break
        cursor -= 1
    return depth == 0 and tokens[cursor][0] == "for"


def opens_when(tokens, brace):
    """brace 是 { 的下标：它是 when 的分支块（-> 之前是分支条件），不是 lambda 的参数表。"""
    before = tokens[brace - 1][0] if brace > 0 else ""
    if before == "when":
        return True
    if before == ")":
        opener, depth = brace - 2, 1
        while opener >= 0:
            if tokens[opener][0] == ")":
                depth += 1
            elif tokens[opener][0] == "(":
                depth -= 1
                if depth == 0:
                    break
            opener -= 1
        return opener > 0 and tokens[opener - 1][0] == "when"
    return False


LAMBDA_HEADER_BAD = KOTLIN_HARD_KEYWORDS - {"val", "var"}


def lambda_arrow_index(tokens, brace):
    """若 `{`（tokens[brace]）开出带显式 `->` 参数区的 lambda，返回该 `->` 下标；否则 None。"""
    total = len(tokens)
    index = brace + 1
    paren = 0
    last_ident = None
    can_have_colon = False
    while index < total:
        tok = tokens[index][0]
        if tok == "->" and paren == 0:
            return index
        if tok == "@":
            index = skip_annotation(tokens, index)
            continue
        if tok == ":" and paren <= 1 and can_have_colon and not (index + 1 < total and tokens[index + 1][0] == ":"):
            index = skip_type(tokens, index + 1)
            last_ident = None
            can_have_colon = False
            continue
        if tok == "(":
            if paren >= 1 or last_ident is not None:
                return None
            paren += 1
            can_have_colon = False
        elif tok == ")":
            if paren == 0:
                return None
            paren -= 1
            last_ident = None
            can_have_colon = True
        elif tok == ",":
            last_ident = None
            can_have_colon = False
        elif tok in ("{", "}", ";", "=", "[", "]", ".") or tok in LAMBDA_HEADER_BAD:
            return None
        elif is_identifier(tok):
            if last_ident is not None:
                return None
            last_ident = tok
            can_have_colon = True
        else:
            return None
        index += 1
    return None


def arrow_kind(tokens, index):
    """tokens[index] 是 ->：返回它的归属——"lambda"（之前是 lambda 的参数表）、"when"（分支条件与分支体之间）、
    "type"（函数类型的参数与返回类型之间）。

    往回到没有闭合的那一层括号为止：是花括号就是代码块，再看是不是 when 的分支块且箭头确实属于该 lambda 头；
    是圆括号或方括号则是写在括号里的类型。尖括号不参与配对（它们也是比较运算符）。
    """
    depth, cursor = 0, index - 1
    while cursor >= 0:
        token = tokens[cursor][0]
        if token in (")", "]", "}"):
            depth += 1
        elif token in ("(", "["):
            if depth == 0:
                return "type"
            depth -= 1
        elif token == "{":
            if depth == 0:
                if opens_when(tokens, cursor):
                    return "when"
                return "lambda" if lambda_arrow_index(tokens, cursor) == index else "type"
            depth -= 1
        cursor -= 1
    return "type"


UNBOUND_CALLABLE_PRECEDING = DECLARATION_KEYWORDS + MEMBER_KEYWORDS + (
    "return", "throw", "break", "continue", "else", "in", "is", "as", "when", "if", "try", "while", "do", "for", "yield"
)


def bare_references(source, only, extensions, project_types=None):
    """星号导入或同包作用域里对调试专属符号的裸名引用：[(行号, 完整限定名)]。

    按词法作用域遮蔽同名裸名：文件顶层声明在整个文件作用域生效；类成员在对应类体 `{ … }` 内生效；
    函数参数（含默认值对前序参数的引用与 `where` 约束之后的函数体）、主/次构造器参数（含超类参数、`init` 块
    与属性初始化式）、lambda 参数（自 `->` 起在函数体内生效，不遮蔽参数类型标注）、for 循环变量（含多行无花括号
    控制流分支）、catch 参数与局部声明（从初始化式结束起在当前块内生效）均按实际作用域绑定，不跨函数或块遮蔽。
    字符串模板（含带反引号的 `$` / `$$` 短模板）与 `return@label ::fn` 等均按 Kotlin 语法准确处理。
    """
    if project_types is None:
        project_types = getattr(source.declarations, "_project_types", None)
    scope = {source.package} | set(source.star_imports)
    candidates = {}
    for symbol, simple in only.items():
        if symbol in extensions or simple in source.explicit_names:
            continue
        if symbol.rpartition(".")[0] in scope:
            candidates.setdefault(simple, []).append(symbol)
    if not candidates:
        return []
    tokens = source.tokens
    total = len(tokens)
    start = max(source.header_end, 2)

    scope_stack = [{
        "kind": "file",
        "depth": 0,
        "names": set(source.declarations.top_level_names),
        "types": set(source.declarations.top_level_types),
        "member_fun_specs": dict(source.declarations.member_fun_specs.get(-1, ())),
        "value_member_names": set(source.declarations.value_member_names.get(-1, ())),
        "value_member_types": dict(source.declarations.value_member_types.get(-1, ())),
        "value_member_has_rec": set(source.declarations.value_member_has_rec.get(-1, ())),
        "nested_classifiers": set(source.declarations.nested_classifiers.get(-1, ())),
        "nested_ctor_meta": dict(source.declarations.nested_ctor_meta.get(-1, ())),
        "nested_ctor_arities": dict(source.declarations.nested_ctor_arities.get(-1, ())),
        "static_value_types": set(source.declarations.static_value_types.get(-1, ())),
        "nested_value_invoke_arities": dict(source.declarations.nested_value_invoke_arities.get(-1, ())),
    }]
    pending_brace_names = {}
    pending_brace_value_sigs = {}
    pending_brace_value_types = {}
    pending_brace_noncallable = {}
    pending_brace_lambda_exp = {}
    lambda_arrow_of_brace = {}
    lambda_value_sigs_at_arrow = {}
    lambda_value_types_at_arrow = {}
    lambda_noncallable_at_arrow = {}
    pending_brace_kind = {}
    pending_brace_receivers = {}
    pending_brace_labels = {}
    pending_brace_expected_fn = {}
    brace_owners = {}
    enum_braces = set()
    static_boundary_braces = set()
    ctor_params_by_brace = {}
    lambda_params_at_arrow = {}
    expr_param_start = {}
    header_cut_at = {}
    for cut_start, cut_end in source.declarations.static_header_cuts:
        header_cut_at.setdefault(cut_start, []).append(cut_end)
    self_rec_cut_at = {}
    assign_expected_fn_at = {}
    expr_fun_at = {}
    expr_fun_labels = {}
    expr_for_at = {}
    pkg_parts = tuple(source.package.split(".")) if source.package else ()
    all_types_set = source.declarations.all_types_set
    type_supers = source.declarations.type_supers
    type_variances = source.declarations.type_variances
    type_kinds = source.declarations.type_kinds
    type_param_names = source.declarations.type_param_names
    type_param_bounds = source.declarations.type_param_bounds
    imported_aliases = source.declarations.imported_aliases
    resolved_aliases = source.declarations.resolved_aliases
    alias_defs = source.declarations.alias_defs
    top_fun_sigs = source.declarations.top_fun_sigs
    local_canon_by_name = {cname: idx for idx, cname in source.declarations.class_canonical_names.items()}
    match_kw = dict(
        type_supers=type_supers, type_variances=type_variances,
        type_param_names=type_param_names, type_param_bounds=type_param_bounds,
        project_types=project_types, type_kinds=type_kinds,
    )
    call_mk = dict(match_kw, local_pkg=source.package, local_types=all_types_set)
    expect_start_at = {}
    expect_stack = []
    pending_brace_expected_ret_sig = {}
    type_args_start_by_end = {}
    paren_open_at_close = {}
    grouping_paren_stack = []
    grouping_paren_ends = set()
    deferred_local_at = {}
    deferred_value_sigs_at = {}
    deferred_value_types_at = {}
    deferred_noncallable_at = {}
    deferred_local_types_at = {}
    decl_name_indices = set()
    primary_ctor_tokens = set()
    delim_stack = []
    brace_depth = 0
    stmt_boundary_by_depth = {0: start}
    expr_end_by_depth = {}
    stmt_boundary_at = {}
    expr_span_at = {}
    type_zone_end = -1
    typealias_eq_end = {}
    ann_type_end_at = {}
    suspend_type_zone_at = {}
    restore_type_zone_at = {}
    prefix_ann_ends = {}
    jump_label_ends = set()
    super_type_ends = set()
    type_arg_callable_ends = set()
    delegation_by_indices = set()
    infix_call_indices = set()
    non_infix_clause_indices = set()
    label_at_indices = set()
    classified_at = set()
    found = []

    def classify_at(at_index):
        if at_index in classified_at:
            return
        classified_at.add(at_index)
        prev_tok = tokens[at_index - 1][0] if at_index > 0 else ""
        next_tok = tokens[at_index + 1][0] if at_index + 1 < total else ""
        is_jump_target = _is_tight_at(tokens, at_index) and (
            prev_tok in ("return", "break", "continue", "this", "super") or at_index in super_type_ends
        )
        infix_arg_ann = (
            (at_index - 1) in infix_call_indices
            and next_tok not in ("{", "@")
            and next_tok not in KOTLIN_HARD_KEYWORDS
        )
        is_user_label = (
            _is_tight_at(tokens, at_index) and at_index > 0
            and at_index not in prefix_ann_ends and at_index not in jump_label_ends
            and not infix_arg_ann
            and is_identifier(prev_tok) and prev_tok not in KOTLIN_HARD_KEYWORDS
        )
        if is_jump_target:
            label_at_indices.add(at_index)
            if at_index + 1 < total and is_identifier(tokens[at_index + 1][0]):
                jump_label_ends.add(at_index + 2)
        elif is_user_label:
            label_at_indices.add(at_index)
        else:
            prefix_ann_ends[skip_annotation(tokens, at_index)] = at_index

    for index in range(start, total):
        if tokens[index][0] == "->" and arrow_kind(tokens, index) == "lambda":
            cursor = index - 1
            depth = 0
            while cursor >= start:
                tok = tokens[cursor][0]
                if tok in (")", "]", "}"):
                    depth += 1
                elif tok in ("(", "["):
                    depth -= 1
                elif tok == "{":
                    if depth == 0:
                        entries = extract_lambda_param_entries(tokens, cursor, index)
                        decl_name_indices.update(idx for idx, _ in entries)
                        if entries:
                            lambda_params_at_arrow.setdefault(index, set()).update(ident for _, ident in entries)
                        lp_s, lp_e = cursor + 1, index
                        if lp_s < lp_e and tokens[lp_s][0] == "(" and skip_balanced(tokens, lp_s, "(", ")") == lp_e:
                            lp_s += 1
                            lp_e -= 1
                        l_spans = []
                        l_specs = _extract_param_specs(tokens, lp_s, lp_e, out_type_spans=l_spans)
                        lambda_arrow_of_brace[cursor] = (
                            index,
                            [(l_specs[i][1], l_spans[i]) for i in range(len(l_specs))],
                        )
                        break
                    depth -= 1
                cursor -= 1

    def _common_super_key(keys, has_null):
        return _compute_common_super_key(
            keys, has_null,
            type_supers=type_supers, type_param_names=type_param_names,
            type_variances=type_variances, project_types=project_types,
        )

    def _resolve_in_scope(t_start, t_end):
        return _resolve_type_key(
            tokens, t_start, t_end, cur_container_names(),
            all_types_set, pkg_parts, resolved_aliases,
            imported_aliases=imported_aliases, alias_defs=alias_defs, project_types=project_types,
            star_imports=source.star_imports,
        )

    def _lookup_var_type(ident, with_rec_flag=False):
        def _ret_var(v_t, has_r=False):
            return (v_t, has_r) if with_rec_flag else v_t

        rec_cut = False
        for entry in reversed(scope_stack):
            knd = entry["kind"]
            if knd in ("fun", "block", "expr_param", "expr_fun", "expr_for"):
                vt_map = entry.get("local_value_types_map")
                if vt_map and ident in vt_map:
                    l_sigs = entry.get("local_value_sigs", {}).get(ident, ())
                    l_rec = any(s.get("receiver_type") is not None for s in l_sigs)
                    return _ret_var(vt_map[ident], l_rec)
                if ident in entry.get("names", ()) or ident in entry.get("noncallable_names", ()):
                    return _ret_var(None, False)
            if knd in ("class", "interface", "object", "enum_entry"):
                if not (rec_cut and knd in ("class", "interface")) and not entry.get("in_enum_entries"):
                    if ident in entry.get("value_member_names", ()):
                        return _ret_var(
                            entry.get("value_member_types", {}).get(ident),
                            ident in entry.get("value_member_has_rec", ()),
                        )
                if ident in entry.get("static_value_names", ()):
                    st_funs = entry.get("static_fun_specs", {}).get(ident, ())
                    st_rec = any(s.get("receiver_type") is not None for s in st_funs)
                    return _ret_var(entry.get("static_value_types_map", {}).get(ident), st_rec)
            if knd == "file":
                if ident in entry.get("value_member_names", ()):
                    return _ret_var(
                        entry.get("value_member_types", {}).get(ident),
                        ident in entry.get("value_member_has_rec", ()),
                    )
                if project_types:
                    found_top_v, top_vk = _lookup_project_top_value(
                        ident, project_types.get("prod_top_value_types", {}),
                        imported_aliases, source.package, source.star_imports,
                        pt_val_names=project_types.get("prod_top_value_names", ()),
                    )
                    if found_top_v:
                        return _ret_var(top_vk, False)
            if entry.get("cuts_outer_receiver"):
                rec_cut = True
        return _ret_var(None, False)

    def _has_lexical_value(ident):
        rec_cut = False
        for entry in reversed(scope_stack):
            knd = entry["kind"]
            if knd in ("fun", "block", "expr_param", "expr_fun", "expr_for"):
                if (ident in (entry.get("local_value_types_map") or ())
                        or ident in entry.get("noncallable_names", ())
                        or (ident in entry.get("names", ()) and ident not in entry.get("local_fun_specs", ()))):
                    return True
            if knd in ("class", "interface", "object", "enum_entry"):
                if not (rec_cut and knd in ("class", "interface")) and not entry.get("in_enum_entries"):
                    if ident in entry.get("value_member_names", ()):
                        return True
                if ident in entry.get("static_value_names", ()):
                    return True
            if knd == "file":
                if ident in entry.get("value_member_names", ()):
                    return True
                if project_types:
                    found_top_v, _ = _lookup_project_top_value(
                        ident, project_types.get("prod_top_value_types", {}),
                        imported_aliases, source.package, source.star_imports,
                        pt_val_names=project_types.get("prod_top_value_names", ()),
                    )
                    if found_top_v:
                        return True
            if entry.get("cuts_outer_receiver"):
                rec_cut = True
        return False

    def _subst_sig(sig, tp_names, inst_args):
        if not tp_names or not inst_args:
            return sig
        subst = {
            tp: ak
            for tp, ak in zip(tp_names, inst_args)
            if tp
        }
        return _subst_sig_with_map(sig, subst)

    def _active_class_ctx():
        m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
        m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
        inst_braces = set()
        all_braces = set()
        inst_ancestors = {}
        comp_ancestors = {}
        rec_cut = False
        for entry in reversed(scope_stack):
            allow_inst = (not rec_cut) or entry.get("kind") == "object"
            b_i = entry.get("brace_index")
            if b_i is not None:
                all_braces.add(b_i)
                if allow_inst:
                    inst_braces.add(b_i)
            oc = entry.get("own_canonical")
            if oc and entry.get("kind") in ("class", "interface", "object"):
                dr, _ = _reach_declared_supers(oc, (), type_supers=m_supers, type_param_names=m_pnames)
                comp_ancestors[oc] = dr
                if allow_inst:
                    inst_ancestors[oc] = dr
            if entry.get("cuts_outer_receiver"):
                rec_cut = True
        return inst_braces, all_braces, inst_ancestors, comp_ancestors

    def _is_object_canon(canon):
        if canon in source.declarations.object_names or canon in source.declarations.companion_canons.values():
            return True
        if project_types:
            if canon in project_types.get("object_names", ()) or canon in project_types.get("companion_object_names", ()):
                return True
        return False

    def _has_applicable_direct_debug_fun(simple, call_spec, active_receivers, explicit_only=False):
        if not project_types or call_spec is None:
            return False
        dbg_map = project_types.get("debug_fun_sigs", ())
        cand_fqns = candidates.get(simple, ())
        if not dbg_map or not cand_fqns:
            return False
        direct_fqns = []
        if not explicit_only and source.package:
            sp_fqn = f"{source.package}.{simple}"
            if sp_fqn in cand_fqns:
                direct_fqns.append(sp_fqn)
        if simple in imported_aliases:
            imp_fqn = ".".join(imported_aliases[simple])
            if imp_fqn in cand_fqns and imp_fqn not in direct_fqns:
                direct_fqns.append(imp_fqn)
        for dfqn in direct_fqns:
            dfuns = dbg_map.get(dfqn, ())
            if dfuns and _matches_arity(call_spec, dfuns, active_receivers, **call_mk):
                return True
        return False

    def _sigs_shadow_with_tower(simple, sigs, call_spec, active_receivers):
        if not sigs:
            return False
        non_pkg = [s for s in sigs if not s.get("_from_pkg_ext")]
        if non_pkg and _matches_arity(call_spec, non_pkg, active_receivers, **call_mk):
            return True
        imp_exts = [s for s in sigs if s.get("_from_pkg_ext") == "explicit"]
        if imp_exts and _matches_arity(call_spec, imp_exts, active_receivers, **call_mk):
            return not _has_applicable_direct_debug_fun(simple, call_spec, active_receivers, explicit_only=True)
        pkg_exts = [s for s in sigs if s.get("_from_pkg_ext") and s.get("_from_pkg_ext") != "explicit"]
        if pkg_exts and _matches_arity(call_spec, pkg_exts, active_receivers, **call_mk):
            return not _has_applicable_direct_debug_fun(simple, call_spec, active_receivers)
        return False

    def _active_ext_invoke_sigs(t_key, local_only=False):
        inst_braces, all_braces, inst_ancestors, comp_ancestors = _active_class_ctx()
        m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
        m_supers_iv = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
        m_tkinds_iv = {**(type_kinds or {}), **((project_types or {}).get("type_kinds") or {})}
        qual_t_key = _qualify_declared_key(t_key, source.package, all_types_set)
        inst_args_by_anc = {}
        for dr in inst_ancestors.values():
            for anc_c, ia_set in dr.items():
                inst_args_by_anc.setdefault(anc_c, set()).update(ia_set)
        comp_args_by_anc = {}
        for oc_k, dr in comp_ancestors.items():
            for anc_c, ia_set in dr.items():
                comp_args_by_anc.setdefault(anc_c, set()).update(ia_set)
        brace_inst_tier = {}
        brace_comp_tier = {}
        anc_inst_tier = {}
        anc_comp_tier = {}
        rc_iv = False
        for s_idx, entry_iv in enumerate(reversed(scope_stack)):
            eb_iv = entry_iv.get("brace_index")
            oc_iv = entry_iv.get("own_canonical")
            knd_iv = entry_iv.get("kind")
            if eb_iv is not None:
                brace_comp_tier.setdefault(eb_iv, s_idx * 1000 + 2)
                if not (rc_iv and knd_iv in ("class", "interface")):
                    brace_inst_tier.setdefault(eb_iv, s_idx * 1000 + 1)
            if oc_iv and knd_iv in ("class", "interface", "object"):
                dists_iv = _declared_ancestor_distances(oc_iv, m_supers_iv)
                for a_iv, d_iv in dists_iv.items():
                    if d_iv == 0 or not _is_interface_canon(a_iv, source.package, m_tkinds_iv):
                        tier_c = s_idx * 1000 + 2 + min(d_iv, 900)
                        anc_comp_tier[a_iv] = min(anc_comp_tier.get(a_iv, tier_c), tier_c)
                    if not (rc_iv and knd_iv in ("class", "interface")):
                        tier_i = s_idx * 1000 + 1
                        anc_inst_tier[a_iv] = min(anc_inst_tier.get(a_iv, tier_i), tier_i)
            if entry_iv.get("cuts_outer_receiver"):
                rc_iv = True
        inv_pkgs = source.declarations.imported_invoke_pkgs
        mem_cands = []
        inst_hits = []
        comp_cands = []
        pkg_cands = []

        def _append_matched_ext(esig, canon_key, ia_set, out_list, extra_pkg_flag=None, ext_tier=None, hit_canon=None, match_k=None):
            c_pnames = m_pnames.get(canon_key, ()) if canon_key else ()
            ia_list = sorted(ia_set, key=repr) if (ia_set and c_pnames) else ((),)
            for ia in ia_list:
                sub_esig = _subst_sig(esig, c_pnames, ia)
                if sub_esig is None:
                    continue
                rec_t = sub_esig.get("receiver_type")
                match_ok = False
                if rec_t is not None and match_k is not None:
                    match_ok = _type_compatible(match_k, rec_t, **match_kw)
                else:
                    if rec_t is not None and _type_compatible(t_key, rec_t, **match_kw):
                        match_ok = True
                if match_ok:
                    ws = sub_esig.get("without_receiver_sig")
                    base_s = ws if ws is not None else sub_esig
                    marked_s = dict(base_s, _is_ext_invoke=True, _src_sig_id=_sig_identity(base_s))
                    if hit_canon or canon_key:
                        marked_s["_decl_canon"] = hit_canon or canon_key
                    if extra_pkg_flag is not None:
                        marked_s["_from_pkg_ext"] = extra_pkg_flag
                    if ext_tier is not None:
                        marked_s["_ext_tier"] = ext_tier
                    if hit_canon is not None:
                        out_list.append((hit_canon, marked_s))
                    else:
                        out_list.append(marked_s)

        for scope_idx, entry in enumerate(reversed(scope_stack)):
            for esig in entry.get("local_ext_invoke_sigs", ()):
                _append_matched_ext(esig, None, None, mem_cands, ext_tier=scope_idx * 1000)
        if local_only:
            return mem_cands, pkg_cands
        local_ext_inv_by_owner = {}
        for owner_b, is_priv, _is_prot, esig in source.declarations.ext_invoke_sigs:
            if owner_b != -1:
                local_ext_inv_by_owner.setdefault(owner_b, []).append((is_priv, _is_prot, esig))
            if owner_b == -1:
                pkg_flag = "explicit" if source.package in inv_pkgs else True
                pkg_tier_rank = 1_000_000 if pkg_flag == "explicit" else 2_000_000
                _append_matched_ext(esig, None, None, pkg_cands, extra_pkg_flag=pkg_flag, ext_tier=pkg_tier_rank)
                continue
            owner_canon = source.declarations.class_canonical_names.get(owner_b)
            comp_host_b = source.declarations.companion_owner.get(owner_b)
            comp_host_canon = source.declarations.class_canonical_names.get(comp_host_b) if comp_host_b is not None else None
            if is_priv:
                if owner_b in inst_braces:
                    _append_matched_ext(
                        esig, owner_canon, inst_args_by_anc.get(owner_canon), inst_hits,
                        ext_tier=brace_inst_tier.get(owner_b, 1), hit_canon=owner_canon,
                    )
                elif comp_host_b is not None and (comp_host_b in all_braces or owner_b in all_braces):
                    _append_matched_ext(
                        esig, None, None, comp_cands,
                        ext_tier=brace_comp_tier.get(comp_host_b, 2), hit_canon=owner_canon,
                    )
            else:
                inst_hit = owner_b in inst_braces or (owner_canon is not None and owner_canon in inst_args_by_anc)
                comp_vis_ok = comp_host_b is not None and (
                    comp_host_b in all_braces or comp_host_b not in source.declarations.host_private_companions
                )
                comp_hit = comp_host_b is not None and comp_vis_ok and (
                    comp_host_b in all_braces or (
                        comp_host_canon is not None
                        and comp_host_canon in comp_args_by_anc
                        and comp_host_canon in anc_comp_tier
                    )
                )
                if inst_hit:
                    _append_matched_ext(
                        esig, owner_canon, inst_args_by_anc.get(owner_canon), inst_hits,
                        ext_tier=brace_inst_tier.get(owner_b, anc_inst_tier.get(owner_canon, 1)), hit_canon=owner_canon,
                    )
                elif comp_hit:
                    _append_matched_ext(
                        esig, None, None, comp_cands,
                        ext_tier=anc_comp_tier.get(comp_host_canon, brace_comp_tier.get(comp_host_b, 2)),
                        hit_canon=owner_canon,
                    )
        local_fqn_canons = {
            (f"{source.package}.{c}" if source.package else c)
            for c in local_canon_by_name
        }
        visible_comp_supers = []
        for _cb_s, _chb_s in source.declarations.companion_owner.items():
            if _cb_s == _chb_s:
                continue
            _cc_s = source.declarations.class_canonical_names.get(_cb_s)
            if not _cc_s:
                continue
            if _chb_s in brace_comp_tier:
                visible_comp_supers.append((_cc_s, True, brace_comp_tier[_chb_s]))
            elif _chb_s not in source.declarations.host_private_companions:
                _chc_s = source.declarations.class_canonical_names.get(_chb_s)
                if _chc_s and _chc_s in anc_comp_tier:
                    visible_comp_supers.append((_cc_s, False, anc_comp_tier[_chc_s]))
        if project_types:
            mem_ext_map = project_types.get("member_ext_invoke_sigs", ())
            comp_canon_map = project_types.get("companion_canons", {})
            for anc_c in comp_args_by_anc:
                if anc_c not in anc_comp_tier:
                    continue
                comp_c = comp_canon_map.get(anc_c)
                if not comp_c and source.package and "." not in anc_c:
                    comp_c = comp_canon_map.get(f"{source.package}.{anc_c}")
                if comp_c and comp_c not in local_fqn_canons:
                    visible_comp_supers.append((comp_c, False, anc_comp_tier[anc_c]))
            if mem_ext_map:
                cand_canons = {}
                comp_canon_src = {}
                for anc_c, ia_set in inst_args_by_anc.items():
                    cand_canons[anc_c] = ia_set
                for anc_c in comp_args_by_anc:
                    if anc_c not in anc_comp_tier:
                        continue
                    comp_c = comp_canon_map.get(anc_c)
                    if not comp_c and source.package and "." not in anc_c:
                        comp_c = comp_canon_map.get(f"{source.package}.{anc_c}")
                    if comp_c:
                        cand_canons.setdefault(comp_c, set())
                        comp_canon_src.setdefault(comp_c, anc_c)
                for anc_c in sorted(cand_canons):
                    if anc_c in local_fqn_canons:
                        continue
                    is_comp_cand = anc_c in comp_canon_src
                    c_tier = anc_comp_tier.get(comp_canon_src[anc_c], 3) if is_comp_cand else anc_inst_tier.get(anc_c, 1)
                    for _is_prot, esig in mem_ext_map.get(anc_c, ()):
                        if is_comp_cand:
                            _append_matched_ext(esig, anc_c, cand_canons[anc_c], comp_cands, ext_tier=c_tier, match_k=qual_t_key)
                        else:
                            _append_matched_ext(esig, anc_c, cand_canons[anc_c], inst_hits, ext_tier=c_tier, hit_canon=anc_c, match_k=qual_t_key)
            local_top_ext_ids = {
                _sig_identity(es)
                for ob, _ipr, _ipt, es in source.declarations.ext_invoke_sigs
                if ob == -1
            }
            for e_pkg, esig in project_types.get("ext_invoke_sigs", ()):
                if _sig_identity(esig) in local_top_ext_ids:
                    continue
                in_imp = e_pkg in inv_pkgs
                if e_pkg != source.package and e_pkg not in source.star_imports and not in_imp:
                    continue
                p_tier = 1_000_000 if in_imp else (2_000_000 if e_pkg == source.package else 3_000_000)
                _append_matched_ext(esig, None, None, pkg_cands, extra_pkg_flag=("explicit" if in_imp else True), ext_tier=p_tier, match_k=qual_t_key)
        cf_iv = lambda a, r: _type_compatible(a, r, **match_kw)
        for v_comp_c, v_host_in_b, v_tier in visible_comp_supers:
            for ca_anc, cs_hit in _collect_companion_super_ext_hits(
                v_comp_c, v_host_in_b, t_key, qual_t_key, cf_iv,
                source.declarations, local_canon_by_name, all_braces, local_fqn_canons, project_types, source.package,
                m_supers_iv, m_pnames, fn_name=None, operator_only=False, mark_ext_invoke=True,
                ext_tier=v_tier, local_ext_invoke_by_owner=local_ext_inv_by_owner,
            ):
                comp_cands.append((ca_anc, cs_hit))
        if inst_hits:
            inst_by_tier = {}
            for hit_c, hit_s in inst_hits:
                inst_by_tier.setdefault(hit_s.get("_ext_tier"), []).append((hit_c, hit_s))
            for _tk_iv in sorted(inst_by_tier, key=lambda k: (k is None, k or 0)):
                mem_cands.extend(_filter_ext_override_winners(
                    inst_by_tier[_tk_iv], source.package, all_types_set, m_supers_iv, m_pnames, require_operator=True,
                ))
        if comp_cands:
            comp_by_tier = {}
            for item in comp_cands:
                dc, ds = item if isinstance(item, tuple) else (item.get("_decl_canon"), item)
                comp_by_tier.setdefault(ds.get("_ext_tier"), []).append((dc, ds))
            for _tk_c in sorted(comp_by_tier, key=lambda k: (k is None, k or 0)):
                mem_cands.extend(_filter_ext_override_winners(
                    comp_by_tier[_tk_c], source.package, all_types_set, m_supers_iv, m_pnames, require_operator=True,
                ))
        return mem_cands, pkg_cands

    def _classify_type_key_binding(t_key, has_receiver=False, src_val_slot=None, _visited=()):
        if t_key is None:
            return None, False
        if t_key[0] == "intersection":
            comb_sigs = []
            all_noncall = True
            for sub_k in t_key[1]:
                s_list, s_nc = _classify_type_key_binding((sub_k[0], sub_k[1], t_key[2] or sub_k[2]), has_receiver=has_receiver, _visited=_visited)
                if s_list:
                    comb_sigs.extend(s_list)
                if not s_nc:
                    all_noncall = False
            if comb_sigs:
                return comb_sigs, False
            return (None, True) if all_noncall else (None, False)
        mem_exts, pkg_exts = _active_ext_invoke_sigs(t_key)
        all_exts = [*mem_exts, *pkg_exts]
        if t_key[2]:
            return (all_exts, False) if all_exts else (None, True)
        fn_sig = _sig_from_fn_key(t_key, has_receiver=has_receiver)
        if fn_sig is not None:
            if all_exts:
                return [fn_sig, *all_exts], False
            return [fn_sig], False
        if t_key[0] == "mvar" and t_key not in _visited:
            next_vis = (*_visited, t_key)
            m_sigs = []
            all_nc = True
            for bk in _mvar_bound_candidates(t_key):
                b_sigs, b_nc = _classify_type_key_binding(bk, has_receiver=has_receiver, _visited=next_vis)
                if b_sigs:
                    m_sigs.extend(b_sigs)
                if not b_nc:
                    all_nc = False
            if m_sigs:
                return [*m_sigs, *all_exts] if all_exts else m_sigs, False
            if all_exts:
                return all_exts, False
            return (None, True) if all_nc else (None, False)
        if t_key[0] == "ext" and t_key[1]:
            t_base, t_args = _ext_split(t_key[1])
            if t_base in _NON_FUNCTION_BUILTIN_TYPES or t_base == "Any":
                return (all_exts, False) if all_exts else (None, True)
            if project_types and t_base in project_types.get("all_declared", ()):
                t_key = ("declared", (t_base, t_args) if t_args else t_base, t_key[2])
        if t_key[0] == "declared":
            d_base, d_args = _declared_split(t_key[1])
            _, all_braces, inst_ancestors, _ = _active_class_ctx()
            inv_list, _, ext_hits = _collect_declared_invoke_sigs(
                d_base, d_args, source.declarations, project_types, local_canon_by_name,
                type_supers=type_supers, type_param_names=type_param_names,
                all_braces=all_braces, inst_ancestors=inst_ancestors,
            )
            combined = [*inv_list, *all_exts]
            if combined:
                return combined, False
            is_known_local = d_base in all_types_set
            is_known_proj = bool(project_types and d_base in project_types.get("all_declared", ()))
            has_unk_proj = bool(project_types and project_types.get("has_unknown_supers", {}).get(d_base))
            if (is_known_local or (is_known_proj and not has_unk_proj)) and not ext_hits:
                return None, True
        if all_exts:
            return all_exts, False
        return None, False

    def _is_scope_fun_name(fs, fe):
        if fs + 1 != fe or not is_identifier(tokens[fs][0]):
            return False
        fn = name(tokens[fs][0])
        if fn in top_fun_sigs:
            return True
        for entry in reversed(scope_stack):
            if fn in entry.get("local_fun_specs", ()) or fn in entry.get("member_fun_specs", ()) or fn in entry.get("static_fun_specs", ()):
                return True
        return False

    def _is_owner_canon(cb):
        for entry in reversed(scope_stack):
            if entry.get("own_canonical") == cb:
                return True
            b_i = entry.get("brace_index")
            if b_i in source.declarations.companion_owner:
                h_b = source.declarations.companion_owner[b_i]
                if source.declarations.class_canonical_names.get(h_b) == cb:
                    return True
        return False

    def _local_ctor_sigs_for(cb):
        for entry in reversed(scope_stack):
            if entry.get("own_canonical") == cb and entry.get("self_ctor_sigs"):
                return entry["self_ctor_sigs"]
            b_i = entry.get("brace_index")
            if b_i in source.declarations.companion_owner:
                h_b = source.declarations.companion_owner[b_i]
                if source.declarations.class_canonical_names.get(h_b) == cb and h_b in source.declarations.self_ctor_sigs:
                    return source.declarations.self_ctor_sigs[h_b]
            nc = entry.get("nested_ctor_arities", {}).get(cb)
            if nc:
                return nc
            sc = entry.get("static_ctor_arities", {}).get(cb)
            if sc:
                return sc
        top_nc = source.declarations.nested_ctor_arities.get(-1, {}).get(cb)
        if top_nc:
            return top_nc
        for p_b, cmap in source.declarations.nested_ctor_arities.items():
            for cls_n, clist in cmap.items():
                meta = source.declarations.nested_ctor_meta.get(p_b, {}).get(cls_n)
                if meta and meta[0] == cb:
                    return clist
        return ()

    _ctor_infer_depth = [0]

    def _infer_ctor_range(s_pos, e_pos):
        if _ctor_infer_depth[0] >= 2:
            return None
        _ctor_infer_depth[0] += 1
        try:
            return _infer_ctor_or_object_rhs_key(
                tokens, s_pos, e_pos, cur_container_names(), all_types_set, pkg_parts,
                resolved_aliases, alias_defs=alias_defs, imported_aliases=imported_aliases,
                project_types=project_types, local_ctor_sigs_fn=_local_ctor_sigs_for,
                local_tp_names=type_param_names, object_names=source.declarations.object_names,
                companion_invoke_canons=source.declarations.companion_invoke_canons,
                is_fun_name_fn=_is_scope_fun_name, lookup_var_type_fn=_lookup_var_type,
                local_type_supers=type_supers, local_type_variances=type_variances,
                local_type_param_bounds=type_param_bounds,
                companion_invoke_sigs=source.declarations.companion_invoke_sigs,
                is_owner_fn=_is_owner_canon,
                lookup_call_ret_fn=_lookup_call_ret,
                star_imports=source.star_imports,
                local_type_kinds=type_kinds,
            )
        finally:
            _ctor_infer_depth[0] -= 1

    def _inherited_member_cands(entry, member_name):
        oc = entry.get("own_canonical")
        if not oc:
            return (), (), False
        m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
        m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
        dec_reach, _ = _reach_declared_supers(oc, (), type_supers=m_supers, type_param_names=m_pnames)
        inh_funs = []
        inh_vals = []
        has_noncall = False
        for cname in sorted(dec_reach):
            if cname == oc:
                continue
            inst_set = dec_reach[cname]
            inst_args = next(iter(sorted(inst_set, key=repr)), ()) if inst_set else ()
            c_pnames = m_pnames.get(cname, ())
            b_idx = local_canon_by_name.get(cname)
            if b_idx is not None:
                for ms in source.declarations.member_fun_specs.get(b_idx, {}).get(member_name, ()):
                    if ms.get("_is_private"):
                        continue
                    sub_ms = _subst_sig(ms, c_pnames, inst_args)
                    if sub_ms is not None:
                        inh_funs.append(sub_ms)
                if member_name not in source.declarations.private_value_members.get(b_idx, ()):
                    vm_t = source.declarations.value_member_types.get(b_idx, {}).get(member_name)
                    if vm_t is not None:
                        vm_sigs, vm_noncall = _classify_type_key_binding(
                            vm_t, has_receiver=(member_name in source.declarations.value_member_has_rec.get(b_idx, ())),
                        )
                        for vs in (vm_sigs or ()):
                            sub_vs = _subst_sig(vs, c_pnames, inst_args)
                            if sub_vs is not None:
                                inh_vals.append(sub_vs)
                        if vm_noncall:
                            has_noncall = True
                    elif member_name in source.declarations.value_member_names.get(b_idx, ()):
                        has_noncall = True
            elif project_types:
                for ms in project_types.get("member_fun_sigs", {}).get(cname, {}).get(member_name, ()):
                    sub_ms = _subst_sig(ms, c_pnames, inst_args)
                    if sub_ms is not None:
                        inh_funs.append(sub_ms)
                vm_t = project_types.get("value_member_types", {}).get(cname, {}).get(member_name)
                if vm_t is not None:
                    vm_sigs, vm_noncall = _classify_type_key_binding(
                        vm_t, has_receiver=(member_name in project_types.get("value_member_has_rec", {}).get(cname, ())),
                    )
                    for vs in (vm_sigs or ()):
                        sub_vs = _subst_sig(vs, c_pnames, inst_args)
                        if sub_vs is not None:
                            inh_vals.append(sub_vs)
                    if vm_noncall:
                        has_noncall = True
        return inh_funs, inh_vals, has_noncall

    _val_bind_depth = [0]

    def _classify_value_binding(t_start, t_end, rhs_start=None, rhs_end=None, out_type_key=None, extra_var_types=None, extra_type_env=None):
        def _res_fn(s0, e0):
            return _resolve_type_key(
                tokens, s0, e0, cur_container_names(), all_types_set, pkg_parts,
                resolved_aliases, imported_aliases=imported_aliases, _type_env=extra_type_env,
                alias_defs=alias_defs, project_types=project_types, star_imports=source.star_imports,
            )

        def _v_lookup(ident):
            if extra_var_types and ident in extra_var_types:
                return extra_var_types[ident]
            return _lookup_var_type(ident)

        if t_start is not None and t_end is not None and t_start < t_end:
            c_names = cur_container_names()
            val_sig = _function_type_sig(
                tokens, t_start, t_end, container_names=c_names, all_types_set=all_types_set,
                package_parts=pkg_parts, typealiases=resolved_aliases, alias_defs=alias_defs,
                imported_aliases=imported_aliases, _type_env=extra_type_env, project_types=project_types,
                star_imports=source.star_imports,
            )
            t_key = _res_fn(t_start, t_end)
            if out_type_key is not None:
                out_type_key[0] = t_key
            if val_sig is not None:
                val_exp, val_has_rec = _function_type_expectation(
                    tokens, t_start, t_end, c_names, all_types_set, pkg_parts,
                    resolved_aliases, alias_defs=alias_defs, imported_aliases=imported_aliases,
                    _type_env=extra_type_env, project_types=project_types, with_rec_flag=True,
                    star_imports=source.star_imports,
                )
                _attach_sig_expectations(val_sig, val_exp)
                if (val_sig.get("return_type") is None and t_key is not None and not t_key[2]
                        and t_key[0] in ("fn", "suspend_fn") and isinstance(t_key[1], tuple) and len(t_key[1]) == 2
                        and t_key[1][1] is not None):
                    val_sig["return_type"] = t_key[1][1]
                if t_key is not None and not t_key[2]:
                    mem_exts, pkg_exts = _active_ext_invoke_sigs(t_key)
                    if mem_exts or pkg_exts:
                        return [val_sig, *mem_exts, *pkg_exts], False
                return [val_sig], False
            return _classify_type_key_binding(t_key)
        if rhs_start is not None and rhs_end is not None and rhs_start < rhs_end:
            parsed_rhs = _parse_parens_call_args(
                tokens, rhs_start, rhs_end,
                resolve_type_fn=_res_fn, lookup_var_type_fn=_v_lookup,
                common_super_fn=_common_super_key, lookup_call_ret_fn=_lookup_call_ret,
            )
            if len(parsed_rhs) == 1 and parsed_rhs[0][2] in ("scalar_literal", "type_key") and parsed_rhs[0][3] is not None:
                r_sh, r_lk = parsed_rhs[0][2], parsed_rhs[0][3]
                if r_sh == "type_key":
                    if out_type_key is not None:
                        out_type_key[0] = r_lk
                    return _classify_type_key_binding(r_lk)
                if r_lk[0] == "Null":
                    t_k = ("ext", ("Nothing",), True)
                else:
                    l_n = _default_scalar_type_name(r_lk)
                    t_k = ("ext", (l_n,), False) if l_n else None
                if out_type_key is not None and t_k is not None:
                    out_type_key[0] = t_k
                return None, True
            inf_key, inf_has_rec = _inferred_callable_fn_key(
                tokens, rhs_start, rhs_end, cur_container_names(), all_types_set, pkg_parts,
                resolved_aliases, alias_defs=alias_defs, imported_aliases=imported_aliases,
                project_types=project_types, with_rec_flag=True, _type_env=extra_type_env,
                star_imports=source.star_imports,
            )
            if inf_key is not None:
                if (inf_key[0] in ("fn", "suspend_fn")
                        and isinstance(inf_key[1], tuple) and len(inf_key[1]) == 2 and inf_key[1][1] is None
                        and len(parsed_rhs) == 1 and parsed_rhs[0][2] == "lambda"
                        and isinstance(parsed_rhs[0][3], tuple) and len(parsed_rhs[0][3]) == 4
                        and parsed_rhs[0][3][3] is not None):
                    inf_key = (inf_key[0], (inf_key[1][0], parsed_rhs[0][3][3]), inf_key[2])
                if out_type_key is not None:
                    out_type_key[0] = inf_key
                inf_sig = _sig_from_fn_key(inf_key, has_receiver=inf_has_rec)
                mem_exts, pkg_exts = _active_ext_invoke_sigs(inf_key)
                if inf_sig is not None:
                    return ([inf_sig, *mem_exts, *pkg_exts], False)
                return _classify_type_key_binding(inf_key)
            ctor_k = _infer_ctor_range(rhs_start, rhs_end)
            if ctor_k is not None:
                if out_type_key is not None:
                    out_type_key[0] = ctor_k
                return _classify_type_key_binding(ctor_k)
            if _val_bind_depth[0] < 2:
                _val_bind_depth[0] += 1
                try:
                    r_v = _lookup_call_ret(rhs_start, rhs_end, extra_var_types=extra_var_types, extra_type_env=extra_type_env)
                    if r_v is not None:
                        if out_type_key is not None:
                            out_type_key[0] = r_v
                        return _classify_type_key_binding(r_v)
                finally:
                    _val_bind_depth[0] -= 1
        return None, False

    def _cur_expected_fn_context(name_idx):
        # 检查 ::Class / ::fn 引用是否处于直接显式期望函数类型上下文（= / return / if / when / 直接调用形参，不含 as 强转）
        ref_op = name_idx - 2
        if ref_op < start or tokens[ref_op][0] != ":" or tokens[ref_op + 1][0] != ":":
            return None
        right = name_idx + 1
        left = ref_op - 1
        while left >= start and tokens[left][0] == "(" and right in grouping_paren_ends and right < total and tokens[right][0] == ")":
            left -= 1
            right += 1
        if right < total and tokens[right][0] == "as":
            return None
        for gp_end in reversed(grouping_paren_stack):
            if gp_end is None:
                break
            if gp_end < total and tokens[gp_end][0] == "as":
                return None
        if expect_stack:
            top_exp = expect_stack[-1]
            if brace_depth == top_exp["base_depth"] or brace_depth in top_exp["transparent_depths"]:
                return top_exp["expected"]
        return None

    def _push_expect(s_pos, e_pos, exp_val):
        if e_pos > s_pos:
            expect_start_at.setdefault(s_pos, []).append((e_pos, exp_val))

    def _register_lambda_receiver_rhs(rhs_start, rhs_end, type_sig):
        if type_sig is None or type_sig.get("receiver_type") is None:
            return
        rhs_b = _skip_trailing_lambda_prefix(tokens, rhs_start)
        while rhs_b < rhs_end and tokens[rhs_b][0] == "(" and skip_balanced(tokens, rhs_b, "(", ")") == rhs_end:
            rhs_b = _skip_trailing_lambda_prefix(tokens, rhs_b + 1)
            rhs_end -= 1
        if rhs_b < rhs_end and tokens[rhs_b][0] == "{":
            pending_brace_receivers[rhs_b] = type_sig["receiver_type"]

    def _active_receivers():
        recs = []
        dir_child = None
        cut_next = False
        for entry in reversed(scope_stack):
            in_eh = entry.get("in_enum_entries") and (dir_child is None or dir_child["kind"] != "enum_entry")
            if entry.get("implicit_receiver") is not None:
                recs.append(entry["implicit_receiver"])
            elif not in_eh and entry.get("own_name") and entry["kind"] in ("class", "interface", "object"):
                if cut_next:
                    cut_next = False
                elif entry.get("own_canonical"):
                    recs.append(("declared", entry["own_canonical"], False))
                else:
                    recs.append(("ext", (entry["own_name"],), False))
            if entry.get("cuts_self_receiver"):
                cut_next = True
            if entry.get("cuts_outer_receiver"):
                break
            if entry["kind"] in ALL_CONTAINER_KINDS:
                dir_child = entry
        return recs

    def _lookup_call_sigs(callee_name, call_spec=None, active_receivers=(), inner_only=False):
        rec_cut = False
        for entry in reversed(scope_stack):
            knd = entry["kind"]
            if knd in ("fun", "block", "expr_param", "expr_fun", "expr_for"):
                saw_sig_here = False
                local_s = entry.get("local_fun_specs", {}).get(callee_name)
                if local_s:
                    saw_sig_here = True
                    if call_spec is None or _matches_arity(call_spec, local_s, active_receivers, **call_mk):
                        return local_s
                local_v = entry.get("local_value_sigs", {}).get(callee_name)
                local_vt = (entry.get("local_value_types_map") or {}).get(callee_name)
                if local_v:
                    late_exts = _active_ext_invoke_sigs(local_vt, local_only=True)[0] if local_vt is not None else ()
                    if late_exts:
                        merged_v = []
                        _extend_unique_sigs(merged_v, late_exts)
                        _extend_unique_sigs(merged_v, local_v)
                        local_v = merged_v
                    saw_sig_here = True
                    if call_spec is None or _matches_arity(call_spec, local_v, active_receivers, **call_mk):
                        return local_v
                elif local_vt is not None:
                    late_exts = _active_ext_invoke_sigs(local_vt, local_only=True)[0]
                    if late_exts:
                        saw_sig_here = True
                        if call_spec is None or _matches_arity(call_spec, late_exts, active_receivers, **call_mk):
                            return late_exts
                if not saw_sig_here:
                    if callee_name in entry.get("names", ()):
                        if callee_name not in entry.get("noncallable_names", ()):
                            return ()
            if knd in ("class", "interface", "object", "enum_entry"):
                if not (rec_cut and knd in ("class", "interface")) and not entry.get("in_enum_entries"):
                    saw_m_sig = False
                    m_s = entry.get("member_fun_specs", {}).get(callee_name)
                    if m_s:
                        saw_m_sig = True
                        if call_spec is None or _matches_arity(call_spec, m_s, active_receivers, **call_mk):
                            return m_s
                    if callee_name in entry.get("value_member_names", ()):
                        m_type = entry.get("value_member_types", {}).get(callee_name)
                        if m_type is not None:
                            m_vsigs, m_noncall = _classify_type_key_binding(
                                m_type, has_receiver=(callee_name in entry.get("value_member_has_rec", ())),
                            )
                            if m_vsigs:
                                saw_m_sig = True
                                if call_spec is None or _matches_arity(call_spec, m_vsigs, active_receivers, **call_mk):
                                    return m_vsigs
                            elif m_noncall:
                                saw_m_sig = True
                        if not saw_m_sig:
                            return ()
                    if knd in ("class", "interface"):
                        inh_funs, inh_vals, _ = _inherited_member_cands(entry, callee_name)
                        if inh_funs and (call_spec is None or _matches_arity(call_spec, inh_funs, active_receivers, **call_mk)):
                            return inh_funs
                        if inh_vals and (call_spec is None or _matches_arity(call_spec, inh_vals, active_receivers, **call_mk)):
                            return inh_vals
                st_s = entry.get("static_fun_specs", {}).get(callee_name)
                if st_s:
                    if call_spec is None or _matches_arity(call_spec, st_s, active_receivers, **call_mk):
                        return st_s
                elif callee_name in entry.get("static_value_names", ()):
                    st_type = entry.get("static_value_types_map", {}).get(callee_name)
                    if st_type is not None:
                        st_vsigs, st_noncall = _classify_type_key_binding(st_type)
                        if st_vsigs and (call_spec is None or _matches_arity(call_spec, st_vsigs, active_receivers, **call_mk)):
                            return st_vsigs
                        if not st_noncall:
                            return ()
                    else:
                        return ()
                if callee_name in entry.get("enum_entries", ()) and entry.get("enum_invoke_arities"):
                    if call_spec is None or _matches_arity(call_spec, entry.get("enum_invoke_arities", ()), active_receivers, **call_mk):
                        return entry.get("enum_invoke_arities", ())
                if callee_name in entry.get("nested_classifiers", ()) and entry.get("nested_ctor_arities", {}).get(callee_name):
                    n_c = entry["nested_ctor_arities"][callee_name]
                    if call_spec is None or _matches_arity(call_spec, n_c, **call_mk):
                        return n_c
            if knd == "file":
                if inner_only:
                    return ()
                top_f = top_fun_sigs.get(callee_name)
                if top_f:
                    if call_spec is None or _matches_arity(call_spec, top_f, active_receivers, **call_mk):
                        return top_f
                f_type = entry.get("value_member_types", {}).get(callee_name)
                if f_type is not None:
                    f_vsigs, _ = _classify_type_key_binding(
                        f_type, has_receiver=(callee_name in entry.get("value_member_has_rec", ())),
                    )
                    if f_vsigs and (call_spec is None or _matches_arity(call_spec, f_vsigs, active_receivers, **call_mk)):
                        return f_vsigs
                n_c_top = entry.get("nested_ctor_arities", {}).get(callee_name)
                if n_c_top:
                    if call_spec is None or _matches_arity(call_spec, n_c_top, **call_mk):
                        return n_c_top
                if project_types:
                    # 跨文件显式导入/同包的顶层类构造或 SAM 接口
                    ctor_fqn = None
                    if callee_name in imported_aliases:
                        ctor_fqn = ".".join(imported_aliases[callee_name])
                    elif source.package:
                        ctor_fqn = f"{source.package}.{callee_name}"
                    if ctor_fqn and ctor_fqn in project_types.get("ctor_sigs", ()):
                        p_c = project_types["ctor_sigs"][ctor_fqn]
                        if call_spec is None or _matches_arity(call_spec, p_c, **call_mk):
                            return p_c
            if entry.get("cuts_outer_receiver"):
                rec_cut = True
        return () if inner_only else top_fun_sigs.get(callee_name, ())

    def _fn_member_invoke_sigs(t_key, has_receiver=False, _visited=()):
        if t_key is None or t_key[2]:
            return ()
        fn_s = _sig_from_fn_key(t_key, has_receiver=has_receiver)
        if fn_s is not None:
            return (fn_s,)
        if t_key[0] == "mvar" and t_key not in _visited:
            next_vis = (*_visited, t_key)
            out = []
            for bk in _mvar_bound_candidates(t_key):
                if bk is not None and not bk[2]:
                    out.extend(_fn_member_invoke_sigs(bk, has_receiver=has_receiver, _visited=next_vis))
            return tuple(out)
        return ()

    def _active_ext_fun_tiers(t_key, fn_name, val_ext_cands=(), allow_val_exts=True):
        """按 局部作用域从内到外 -> 宿主类与继承链成员扩展 -> 显式单符号导入 -> 本文件/同包 -> 星号导入 返回分层扩展候选。"""
        inst_braces, all_braces, inst_ancestors, comp_ancestors = _active_class_ctx()
        m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
        m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
        m_tkinds_f = {**(type_kinds or {}), **((project_types or {}).get("type_kinds") or {})}
        cf_local = lambda a, r: _type_compatible(a, r, **match_kw)
        qual_t_key = _qualify_declared_key(t_key, source.package, all_types_set)
        local_fqn_canons = {
            (f"{source.package}.{c}" if source.package else c)
            for c in local_canon_by_name
        }
        tiers = []
        rec_cut = False
        dir_child = None
        for entry in reversed(scope_stack):
            knd = entry["kind"]
            if knd in ("fun", "block", "expr_param", "expr_fun", "expr_for"):
                block_tier = []
                for esig in entry.get("local_ext_fun_specs", {}).get(fn_name, ()):
                    _match_append_ext_sig(
                        esig, block_tier, t_key, cf_local,
                        type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                    )
                for ws in (entry.get("local_value_sigs", {}).get(fn_name, ()) if (allow_val_exts and fn_name) else ()):
                    ws_s = ws.get("without_receiver_sig")
                    rt_s = ws.get("receiver_type")
                    if ws_s is not None and rt_s is not None and cf_local(t_key, rt_s):
                        _extend_unique_sigs(block_tier, (ws_s,))
                if block_tier:
                    tiers.append(block_tier)
            elif knd in ("class", "interface", "object", "enum_entry"):
                in_eh = entry.get("in_enum_entries") and (dir_child is None or dir_child["kind"] != "enum_entry")
                eb = entry.get("brace_index")
                oc = entry.get("own_canonical")
                if not (rec_cut and knd in ("class", "interface")) and not in_eh:
                    cls_hits = []
                    host_dr = inst_ancestors.get(oc, {}) if oc else {}
                    if not host_dr and oc:
                        host_dr, _ = _reach_declared_supers(oc, (), type_supers=m_supers, type_param_names=m_pnames)
                    anc_targets = list(sorted(host_dr)) if host_dr else ([oc] if oc else [])
                    if eb is not None and (not anc_targets or eb not in {local_canon_by_name.get(a) for a in anc_targets}):
                        for esig in source.declarations.ext_fun_specs.get(eb, {}).get(fn_name, ()):
                            if esig.get("_is_private") and eb not in inst_braces:
                                continue
                            tmp_h = []
                            _match_append_ext_sig(
                                esig, tmp_h, t_key, cf_local, canon_key=oc, ia_set=host_dr.get(oc),
                                type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                            )
                            for hs in tmp_h:
                                cls_hits.append((oc, hs))
                    for anc_c in anc_targets:
                        ia_set = host_dr.get(anc_c)
                        b_anc = local_canon_by_name.get(anc_c)
                        if b_anc is not None:
                            for esig in source.declarations.ext_fun_specs.get(b_anc, {}).get(fn_name, ()):
                                if esig.get("_is_private") and b_anc not in inst_braces:
                                    continue
                                tmp_h = []
                                _match_append_ext_sig(
                                    esig, tmp_h, t_key, cf_local, canon_key=anc_c, ia_set=ia_set,
                                    type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                                )
                                for hs in tmp_h:
                                    cls_hits.append((anc_c, hs))
                        elif project_types:
                            fq_a = f"{source.package}.{anc_c}" if (source.package and "." not in anc_c) else anc_c
                            if fq_a not in local_fqn_canons:
                                for _ip, esig in project_types.get("member_ext_fun_sigs", {}).get(fq_a, {}).get(fn_name, ()):
                                    tmp_h = []
                                    _match_append_ext_sig(
                                        esig, tmp_h, qual_t_key, cf_local, canon_key=anc_c, ia_set=ia_set,
                                        type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                                    )
                                    for hs in tmp_h:
                                        cls_hits.append((anc_c, hs))
                    cls_tier = _filter_ext_override_winners(cls_hits, source.package, all_types_set, m_supers, m_pnames)
                    if eb is not None and allow_val_exts:
                        vm_t = entry.get("value_member_types", {}).get(fn_name)
                        if vm_t is not None and fn_name in entry.get("value_member_has_rec", ()):
                            vsigs, _ = _classify_type_key_binding(vm_t, has_receiver=True)
                            for vs in (vsigs or ()):
                                ws_s = vs.get("without_receiver_sig")
                                rt_s = vs.get("receiver_type")
                                if ws_s is not None and rt_s is not None and cf_local(t_key, rt_s):
                                    _extend_unique_sigs(cls_tier, (ws_s,))
                    if cls_tier:
                        tiers.append(cls_tier)
                if not in_eh:
                    own_comp_tier = []
                    if eb is not None:
                        own_comp_hits_f = []
                        for comp_b, comp_host_b in source.declarations.companion_owner.items():
                            if comp_host_b == eb and comp_b != eb:
                                allow_priv = (comp_b in all_braces) or (eb in all_braces)
                                own_comp_c_f = source.declarations.class_canonical_names.get(comp_b)
                                for esig in source.declarations.ext_fun_specs.get(comp_b, {}).get(fn_name, ()):
                                    if esig.get("_is_private") and not allow_priv:
                                        continue
                                    tmp_ocf = []
                                    _match_append_ext_sig(
                                        esig, tmp_ocf, t_key, cf_local,
                                        type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                                    )
                                    for hs in tmp_ocf:
                                        own_comp_hits_f.append((own_comp_c_f, hs))
                                if own_comp_c_f:
                                    own_comp_hits_f.extend(_collect_companion_super_ext_hits(
                                        own_comp_c_f, allow_priv, t_key, qual_t_key, cf_local,
                                        source.declarations, local_canon_by_name, all_braces, local_fqn_canons,
                                        project_types, source.package, m_supers, m_pnames, fn_name=fn_name,
                                    ))
                        own_comp_tier = _filter_ext_override_winners(
                            own_comp_hits_f, source.package, all_types_set, m_supers, m_pnames,
                        )
                    if own_comp_tier:
                        tiers.append(own_comp_tier)
                    if oc and oc in comp_ancestors:
                        anc_dists_f = _declared_ancestor_distances(oc, m_supers)
                        anc_comp_by_dist_f = {}
                        comp_canon_map = project_types.get("companion_canons", {}) if project_types else {}
                        for anc_c in sorted(comp_ancestors[oc]):
                            if anc_c == oc or _is_interface_canon(anc_c, source.package, m_tkinds_f):
                                continue
                            d_anc_f = anc_dists_f.get(anc_c, 90)
                            b_anc = local_canon_by_name.get(anc_c)
                            if b_anc is not None:
                                for comp_b, comp_host_b in source.declarations.companion_owner.items():
                                    if comp_host_b == b_anc and comp_b != b_anc:
                                        if b_anc in source.declarations.host_private_companions and b_anc not in all_braces:
                                            continue
                                        anc_comp_c_f = source.declarations.class_canonical_names.get(comp_b) or anc_c
                                        anc_comp_tier = anc_comp_by_dist_f.setdefault(d_anc_f, {}).setdefault(anc_comp_c_f, [])
                                        for esig in source.declarations.ext_fun_specs.get(comp_b, {}).get(fn_name, ()):
                                            if esig.get("_is_private") and comp_b not in all_braces:
                                                continue
                                            tmp_acf = []
                                            _match_append_ext_sig(
                                                esig, tmp_acf, t_key, cf_local,
                                                type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                                            )
                                            for hs in tmp_acf:
                                                anc_comp_tier.append((anc_comp_c_f, hs))
                                        anc_comp_tier.extend(_collect_companion_super_ext_hits(
                                            anc_comp_c_f, (b_anc in all_braces), t_key, qual_t_key, cf_local,
                                            source.declarations, local_canon_by_name, all_braces, local_fqn_canons,
                                            project_types, source.package, m_supers, m_pnames, fn_name=fn_name,
                                        ))
                            elif project_types:
                                fq_a = f"{source.package}.{anc_c}" if (source.package and "." not in anc_c) else anc_c
                                comp_c = comp_canon_map.get(anc_c) or comp_canon_map.get(fq_a)
                                if comp_c and comp_c not in local_fqn_canons:
                                    anc_comp_tier = []
                                    for _ip, esig in project_types.get("member_ext_fun_sigs", {}).get(comp_c, {}).get(fn_name, ()):
                                        _match_append_ext_sig(
                                            esig, anc_comp_tier, qual_t_key, cf_local,
                                            type_param_names_map=m_pnames, type_supers=m_supers, project_types=project_types,
                                        )
                                    c_grp_f = anc_comp_by_dist_f.setdefault(d_anc_f, {}).setdefault(comp_c, [])
                                    for hs in anc_comp_tier:
                                        c_grp_f.append((comp_c, hs))
                                    c_grp_f.extend(_collect_companion_super_ext_hits(
                                        comp_c, False, t_key, qual_t_key, cf_local,
                                        source.declarations, local_canon_by_name, all_braces, local_fqn_canons,
                                        project_types, source.package, m_supers, m_pnames, fn_name=fn_name,
                                    ))
                        for _d_k in sorted(anc_comp_by_dist_f):
                            dist_out_f = []
                            for _cc_f in sorted(anc_comp_by_dist_f[_d_k]):
                                _extend_unique_sigs(dist_out_f, _filter_ext_override_winners(
                                    anc_comp_by_dist_f[_d_k][_cc_f], source.package, all_types_set, m_supers, m_pnames,
                                ))
                            if dist_out_f:
                                tiers.append(dist_out_f)
            if entry.get("cuts_outer_receiver"):
                rec_cut = True
            if knd in ALL_CONTAINER_KINDS:
                dir_child = entry
        file_vals = []
        for ws in val_ext_cands:
            _extend_unique_sigs(file_vals, (ws,))
        tiers.extend(_collect_top_ext_import_tiers(
            t_key, qual_t_key, fn_name, source.declarations, source.package, source.star_imports,
            imported_aliases, project_types, cf_local,
            type_param_names_map=m_pnames, type_supers=m_supers, include_local_vals=file_vals,
        ))
        return tiers

    def _lookup_callee_sigs_at(callee_idx, call_spec_here, act_recs, expr_lo=None):
        c_name = name(tokens[callee_idx][0])
        before_c = tokens[callee_idx - 1][0] if callee_idx > start else ""
        if before_c != "." or (callee_idx >= start + 2 and tokens[callee_idx - 2][0] == "this"):
            return _lookup_call_sigs(c_name, call_spec=call_spec_here, active_receivers=act_recs)
        dot_i = callee_idx - 1
        is_safe = dot_i - 1 >= start and tokens[dot_i - 1][0] == "?"
        recv_end = dot_i - 1 if is_safe else dot_i
        if recv_end <= start:
            return ()
        r_key, r_has_rec, recv_ident, qual_canon = None, False, None, None
        hi = recv_end
        lo = expr_lo if expr_lo is not None else _find_chain_expr_start(
            tokens, start, hi, paren_open_at_close, type_args_start_by_end,
        )
        saw_bang = False
        while hi > lo:
            if tokens[hi - 1][0] == ")" and (hi - 1) in paren_open_at_close:
                open_g = paren_open_at_close[hi - 1]
                if open_g < lo or (
                    open_g > lo and (
                        is_identifier(tokens[open_g - 1][0]) or tokens[open_g - 1][0] in (">", ")")
                    )
                ):
                    break
                lo = open_g + 1
                hi -= 1
                continue
            if hi - 2 >= lo and tokens[hi - 1][0] == "!" and tokens[hi - 2][0] == "!":
                saw_bang = True
                hi -= 2
                continue
            break
        r_pos = hi - 1
        if r_pos >= lo and is_identifier(tokens[r_pos][0]) and tokens[r_pos][0] not in KOTLIN_HARD_KEYWORDS:
            r_before = tokens[r_pos - 1][0] if r_pos > lo else ""
            if r_before != "." or (r_pos >= lo + 2 and tokens[r_pos - 2][0] == "this"):
                recv_ident = name(tokens[r_pos][0])
                r_key, r_has_rec = _lookup_var_type(recv_ident, with_rec_flag=True)
                if r_key is None:
                    q_k = _resolve_in_scope(r_pos, r_pos + 1)
                    if q_k is not None and q_k[0] == "declared":
                        qual_canon, _ = _declared_split(q_k[1])
            elif r_before == ".":
                chain_s = r_pos
                while chain_s - 2 >= lo and tokens[chain_s - 1][0] == "." and (
                    is_identifier(tokens[chain_s - 2][0]) or tokens[chain_s - 2][0] == "this"
                ):
                    chain_s -= 2
                cb = tokens[chain_s - 1][0] if chain_s > lo else ""
                if cb != ".":
                    _, all_br_c, inst_anc_c, _ = _active_class_ctx()
                    head_tok_c = tokens[chain_s][0]
                    if head_tok_c == "this":
                        act_rec = _resolve_this_receiver_key()
                        if act_rec is not None:
                            r_key = _walk_member_prop_chain(
                                act_rec, tokens, range(chain_s + 2, hi, 2),
                                source.declarations, project_types, local_canon_by_name,
                                type_supers=type_supers, type_param_names=type_param_names,
                                all_braces=all_br_c, inst_ancestors=inst_anc_c,
                            )
                    elif is_identifier(head_tok_c) and head_tok_c not in KOTLIN_HARD_KEYWORDS and _has_lexical_value(name(head_tok_c)):
                        head_k_c, _ = _lookup_var_type(name(head_tok_c), with_rec_flag=True)
                        r_key = _walk_member_prop_chain(
                            head_k_c, tokens, range(chain_s + 2, hi, 2),
                            source.declarations, project_types, local_canon_by_name,
                            type_supers=type_supers, type_param_names=type_param_names,
                            all_braces=all_br_c, inst_ancestors=inst_anc_c,
                        )
                    else:
                        q_k = _resolve_in_scope(chain_s, hi)
                        if q_k is not None and q_k[0] == "declared":
                            qual_canon, _ = _declared_split(q_k[1])
                        else:
                            for sp_i in range(hi - 2, chain_s, -2):
                                q_pref = _resolve_in_scope(chain_s, sp_i)
                                if q_pref is not None and q_pref[0] == "declared":
                                    qb_p, _ = _declared_split(q_pref[1])
                                    p_init = _resolve_member_prop_key(
                                        ("declared", qb_p, False), name(tokens[sp_i + 1][0]),
                                        source.declarations, project_types, local_canon_by_name,
                                        type_supers=type_supers, type_param_names=type_param_names,
                                        all_braces=all_br_c, inst_ancestors=inst_anc_c,
                                    )
                                    if p_init is not None:
                                        r_key = _walk_member_prop_chain(
                                            p_init, tokens, range(sp_i + 3, hi, 2),
                                            source.declarations, project_types, local_canon_by_name,
                                            type_supers=type_supers, type_param_names=type_param_names,
                                            all_braces=all_br_c, inst_ancestors=inst_anc_c,
                                        )
                                    break
        elif r_pos >= lo and tokens[r_pos][0] == ")":
            open_p = _matching_open_paren(tokens, lo, hi)
            if open_p is not None and open_p > lo:
                head_p = open_p
                if tokens[head_p - 1][0] == ">" and (head_p - 1) in type_args_start_by_end:
                    head_p = type_args_start_by_end[head_p - 1]
                chain_s = head_p - 1
                while chain_s - 2 >= lo and tokens[chain_s - 1][0] == "." and is_type_name(tokens[chain_s - 2][0]):
                    chain_s -= 2
                if chain_s >= lo and is_type_name(tokens[chain_s][0]) and (chain_s == lo or tokens[chain_s - 1][0] != "."):
                    ctor_k = _infer_ctor_range(chain_s, hi)
                    if ctor_k is not None:
                        r_key = ctor_k
        elif r_pos >= lo and tokens[r_pos][0] == "<literal>":
            r_key = ("ext", ("String",), False)
        elif r_pos >= lo and (tokens[r_pos][0] in ("true", "false") or (tokens[r_pos][0] and tokens[r_pos][0][0].isdigit())):
            parsed_lit = _parse_parens_call_args(tokens, r_pos, hi, resolve_type_fn=_resolve_in_scope, lookup_var_type_fn=_lookup_var_type)
            if len(parsed_lit) == 1 and parsed_lit[0][2] == "scalar_literal" and parsed_lit[0][3] is not None:
                dn = _default_scalar_type_name(parsed_lit[0][3])
                if dn is not None:
                    r_key = ("ext", (dn,), False)
        if r_key is None and qual_canon is None and hi > lo:
            _, all_br_ch, inst_anc_ch, _ = _active_class_ctx()

            def _ch_expr_ident(e_lo, e_hi):
                if e_lo + 1 == e_hi:
                    tk_e = tokens[e_lo][0]
                    if tk_e == "this":
                        return _resolve_this_receiver_key()
                    if is_identifier(tk_e) and tk_e not in KOTLIN_HARD_KEYWORDS:
                        vk_e, _ = _lookup_var_type(name(tk_e), with_rec_flag=True)
                        if vk_e is not None:
                            return vk_e
                elif e_hi - e_lo == 3 and tokens[e_lo][0] == "this" and tokens[e_lo + 1][0] == "@" and is_identifier(tokens[e_lo + 2][0]):
                    return _resolve_this_receiver_key(name(tokens[e_lo + 2][0]))
                q_e = _resolve_in_scope(e_lo, e_hi)
                if q_e is not None and q_e[0] == "declared":
                    qb_e, _ = _declared_split(q_e[1])
                    if _is_object_canon(qb_e):
                        return q_e
                return None

            r_key = _resolve_chained_receiver_key(
                tokens, lo, hi,
                walk_prop_fn=lambda rk, pidxs: _walk_member_prop_chain(
                    rk, tokens, pidxs, source.declarations, project_types, local_canon_by_name,
                    type_supers=type_supers, type_param_names=type_param_names,
                    all_braces=all_br_ch, inst_ancestors=inst_anc_ch,
                ),
                ctor_fn=_infer_ctor_range,
                call_ret_fn=_lookup_call_ret,
                expr_ident_fn=_ch_expr_ident,
            )

        def _pick_first_tier(tiers):
            for tier_sigs in tiers:
                if not tier_sigs:
                    continue
                if call_spec_here is not None:
                    if _effective_matched_sigs(tier_sigs, call_spec_here, act_recs):
                        return tier_sigs
                else:
                    return tier_sigs
            return ()

        if qual_canon is not None:
            q_funs = []
            q_vals = []
            _, all_braces, _, _ = _active_class_ctx()
            b_idx = local_canon_by_name.get(qual_canon)
            if b_idx is not None:
                if _local_static_receiver_hidden(b_idx, qual_canon, source.declarations, local_canon_by_name, all_braces):
                    return ()
                in_q = b_idx in all_braces
                sf_list = (
                    [
                        s for s in source.declarations.static_fun_specs.get(b_idx, {}).get(c_name, ())
                        if in_q or not s.get("_is_private")
                    ]
                    if (in_q or b_idx not in source.declarations.host_private_companions)
                    else ()
                )
                q_funs.extend(s for s in sf_list if not s.get("_from_val_prop"))
                sv_t = (
                    source.declarations.static_value_types_map.get(b_idx, {}).get(c_name)
                    if (in_q or b_idx not in source.declarations.host_private_companions)
                    else None
                )
                if sv_t is not None:
                    sv_sigs, _ = _classify_type_key_binding(sv_t)
                    if sv_sigs:
                        q_vals.extend(sv_sigs)
                    else:
                        q_vals.extend(s for s in sf_list if s.get("_from_val_prop"))
                else:
                    q_vals.extend(s for s in sf_list if s.get("_from_val_prop"))
                if b_idx in source.declarations.member_fun_specs and qual_canon in source.declarations.object_names:
                    q_funs.extend(
                        s for s in source.declarations.member_fun_specs[b_idx].get(c_name, ())
                        if in_q or not s.get("_is_private")
                    )
                if qual_canon in source.declarations.object_names and (
                    in_q or (
                        c_name not in source.declarations.private_value_members.get(b_idx, ())
                        and c_name not in source.declarations.protected_value_members.get(b_idx, ())
                    )
                ):
                    vm_t = source.declarations.value_member_types.get(b_idx, {}).get(c_name)
                    if vm_t is not None:
                        vm_sigs, _ = _classify_type_key_binding(
                            vm_t, has_receiver=(c_name in source.declarations.value_member_has_rec.get(b_idx, ())),
                        )
                        if vm_sigs:
                            q_vals.extend(vm_sigs)
            elif project_types:
                sf_list = project_types.get("static_fun_sigs", {}).get(qual_canon, {}).get(c_name, ())
                q_funs.extend(s for s in sf_list if not s.get("_from_val_prop"))
                sv_t = project_types.get("static_value_types", {}).get(qual_canon, {}).get(c_name)
                if sv_t is not None:
                    sv_sigs, _ = _classify_type_key_binding(sv_t)
                    if sv_sigs:
                        q_vals.extend(sv_sigs)
                    else:
                        q_vals.extend(s for s in sf_list if s.get("_from_val_prop"))
                else:
                    q_vals.extend(s for s in sf_list if s.get("_from_val_prop"))
                if qual_canon in project_types.get("object_names", ()):
                    q_funs.extend(project_types.get("member_fun_sigs", {}).get(qual_canon, {}).get(c_name, ()))
                    if c_name not in project_types.get("protected_value_members", {}).get(qual_canon, ()):
                        vm_t = project_types.get("value_member_types", {}).get(qual_canon, {}).get(c_name)
                        if vm_t is not None:
                            vm_sigs, _ = _classify_type_key_binding(
                                vm_t, has_receiver=(c_name in project_types.get("value_member_has_rec", {}).get(qual_canon, ())),
                            )
                            if vm_sigs:
                                q_vals.extend(vm_sigs)
            q_ext_tiers = _active_ext_fun_tiers(("declared", qual_canon, False), c_name) if _is_object_canon(qual_canon) else ()
            return _pick_first_tier((q_funs, q_vals, *q_ext_tiers))

        if c_name == "invoke":
            if r_key is not None:
                eff_key = (r_key[0], r_key[1], False) if (is_safe or saw_bang) else r_key
                if eff_key[0] in ("fn", "suspend_fn") or (
                    eff_key[0] == "mvar"
                    and any(bk is not None and bk[0] in ("fn", "suspend_fn") for bk in _mvar_bound_candidates(eff_key))
                ):
                    fn_mem_sigs = _fn_member_invoke_sigs(eff_key, has_receiver=r_has_rec)
                    if fn_mem_sigs:
                        fn_ext_tiers = _active_ext_fun_tiers(eff_key, "invoke")
                        return _pick_first_tier((fn_mem_sigs, (), *fn_ext_tiers))
                    k_sigs, _ = _classify_type_key_binding(eff_key, has_receiver=r_has_rec)
                    if k_sigs:
                        return k_sigs
            else:
                if recv_ident is not None:
                    return _lookup_call_sigs(recv_ident, call_spec=call_spec_here, active_receivers=act_recs)
                return ()
        if r_key is not None:
            eff_key = (r_key[0], r_key[1], False) if (is_safe or saw_bang) else r_key
            if eff_key[0] == "ext" and eff_key[1] and project_types:
                eb, ea = _ext_split(eff_key[1])
                if eb in project_types.get("all_declared", ()):
                    eff_key = ("declared", (eb, ea) if ea else eb, eff_key[2])
            fun_sigs = []
            val_sigs = []
            ext_sigs = []
            if eff_key[0] in ("declared", "mvar"):
                _, all_braces, inst_ancestors, _ = _active_class_ctx()
                fun_sigs, val_sigs = _lookup_declared_member_sigs(
                    eff_key, c_name, source.declarations, project_types, local_canon_by_name,
                    type_supers=type_supers, type_param_names=type_param_names,
                    all_braces=all_braces, inst_ancestors=inst_ancestors,
                    classify_fn=_classify_type_key_binding,
                )
            scope_ext_cands = _lookup_call_sigs(c_name, call_spec=None, active_receivers=[eff_key])
            inner_scope_cands = _lookup_call_sigs(c_name, call_spec=None, active_receivers=[eff_key], inner_only=True) if scope_ext_cands else ()
            val_file_cands = []
            if not inner_scope_cands:
                for es in (scope_ext_cands or ()):
                    ws = es.get("without_receiver_sig")
                    rt = es.get("receiver_type")
                    if ws is not None and rt is not None and _type_compatible(eff_key, rt, **match_kw):
                        val_file_cands.append(ws)
            fun_ext_tiers = _active_ext_fun_tiers(eff_key, c_name, val_ext_cands=val_file_cands, allow_val_exts=bool(scope_ext_cands))
            cf_ext = lambda a, r: _type_compatible(a, r, **call_mk)
            for ext_t in fun_ext_tiers:
                if ext_t and (call_spec_here is None or any(_matches_sig(call_spec_here, s, compat_fn=cf_ext, match_kw=match_kw) for s in ext_t)):
                    ext_sigs = ext_t
                    break
            if not ext_sigs:
                for ext_t in fun_ext_tiers:
                    _extend_unique_sigs(ext_sigs, ext_t)
            return _pick_first_tier((fun_sigs, val_sigs, ext_sigs))

    def _unwrap_paren_callee(pos):
        cur_i = pos
        while cur_i >= start and tokens[cur_i][0] == ")" and cur_i in paren_open_at_close:
            open_wrap = paren_open_at_close[cur_i]
            inner_l = open_wrap + 1
            inner_r = cur_i - 1
            if inner_l == inner_r and is_identifier(tokens[inner_l][0]):
                return inner_l
            if (inner_r - inner_l == 2 and tokens[inner_l][0] == "this"
                    and tokens[inner_l + 1][0] == "." and is_identifier(tokens[inner_r][0])):
                return inner_r
            if (inner_l < inner_r and tokens[inner_l][0] == "(" and tokens[inner_r][0] == ")"
                    and skip_balanced(tokens, inner_l, "(", ")") == inner_r + 1):
                cur_i = inner_r
                continue
            break
        return cur_i

    def _effective_matched_sigs(cand_sigs, call_spec_here, act_recs):
        out = []
        if call_spec_here is None:
            return out
        comp_kw_m = dict(
            type_supers=type_supers, type_variances=type_variances,
            type_param_names=type_param_names, type_param_bounds=type_param_bounds,
            project_types=project_types, type_kinds=type_kinds,
            local_pkg=source.package, local_types=all_types_set,
        )
        c_fn_m = lambda a, r: _type_compatible(a, r, **comp_kw_m)
        for s in cand_sigs:
            if _matches_sig(call_spec_here, s, compat_fn=c_fn_m, match_kw=comp_kw_m):
                out.append(s)
            else:
                ws = s.get("without_receiver_sig")
                rec_t = s.get("receiver_type")
                if ws is not None and rec_t is not None and any(c_fn_m(ar, rec_t) for ar in act_recs):
                    if _matches_sig(call_spec_here, ws, compat_fn=c_fn_m, match_kw=comp_kw_m):
                        out.append(ws)
        if any(not s.get("_is_ext_invoke") for s in out):
            out = [s for s in out if not s.get("_is_ext_invoke")]
        return out

    def _resolve_this_receiver_key(label=None):
        if label is None:
            recs = _active_receivers()
            return recs[0] if recs else None
        for entry in reversed(scope_stack):
            if entry.get("own_name") == label and entry.get("own_canonical"):
                return ("declared", entry["own_canonical"], False)
            if entry.get("brace_label") == label and entry.get("implicit_receiver") is not None:
                return entry["implicit_receiver"]
        return None

    _call_ret_depth = [0]

    def _lookup_call_ret(c_lo, c_hi, extra_var_types=None, extra_type_env=None):
        if _call_ret_depth[0] >= 6:
            return None
        _call_ret_depth[0] += 1
        try:
            def _r_fn(s0, e0):
                return _resolve_type_key(
                    tokens, s0, e0, cur_container_names(), all_types_set, pkg_parts,
                    resolved_aliases, imported_aliases=imported_aliases, _type_env=extra_type_env,
                    alias_defs=alias_defs, project_types=project_types, star_imports=source.star_imports,
                )

            def _v_fn(ident):
                if extra_var_types and ident in extra_var_types:
                    return extra_var_types[ident]
                return _lookup_var_type(ident)

            def _cands_fn(c_idx, bl, cs):
                act_r = _active_receivers()
                fname_c = name(tokens[c_idx][0])
                if c_idx == bl or (c_idx == bl + 2 and tokens[bl][0] == "this" and tokens[bl + 1][0] == "."):
                    inner_c = list(_lookup_call_sigs(fname_c, call_spec=cs, active_receivers=act_r, inner_only=True) or ())
                    if inner_c and _effective_matched_sigs(inner_c, cs, act_r):
                        return inner_c
                    local_c = list(_lookup_callee_sigs_at(c_idx, cs, act_r, expr_lo=bl) or ())
                    if c_idx == bl:
                        cross_c = _prod_top_fun_cands(pkg_parts, fname_c, imported_aliases, source.star_imports, project_types, call_spec=cs, match_kw=call_mk)
                        if fname_c in imported_aliases and ".".join(imported_aliases[fname_c]) != (f"{source.package}.{fname_c}" if source.package else fname_c):
                            if any(_matches_sig(cs, s, compat_fn=lambda a, r: _type_compatible(a, r, **call_mk), match_kw=call_mk) for s in cross_c):
                                return cross_c
                        _extend_unique_sigs(local_c, cross_c)
                    return local_c
                local_c = list(_lookup_callee_sigs_at(c_idx, cs, act_r, expr_lo=bl) or ())
                if not local_c and c_idx - 1 >= bl and tokens[c_idx - 1][0] == ".":
                    if tokens[bl][0] == "this" or (is_identifier(tokens[bl][0]) and _has_lexical_value(name(tokens[bl][0]))):
                        return ()
                    return _dotted_pkg_top_fun_cands(tokens, bl, c_idx, fname_c, pkg_parts, top_fun_sigs, project_types)
                return local_c

            return _resolve_call_expr_ret_key(
                tokens, c_lo, c_hi, _cands_fn,
                resolve_type_fn=_r_fn, lookup_var_type_fn=_v_fn,
                common_super_fn=_common_super_key, infer_ctor_fn=_infer_ctor_range,
                lookup_callable_ref_fn=_lookup_callable_ref_cands, lookup_call_ret_fn=_lookup_call_ret,
                match_kw=call_mk, active_receivers=_active_receivers(),
                lookup_invoke_sigs_fn=lambda rk: _classify_type_key_binding(rk)[0],
            )
        finally:
            _call_ret_depth[0] -= 1

    def _lookup_callable_ref_cands(ref_lo, ref_hi):
        def _prop_cand(vt, recv_key=None):
            if recv_key is None:
                return ("fun", dict(_make_fixed_sig(0, 0), return_type=vt, property_reference=True))
            return ("fun", dict(_build_sig(((None, False, False),), param_types=(recv_key,)), return_type=vt, property_reference=True))

        def _prepend_receiver_sig(ms, recv_key):
            out_ms = dict(ms)
            out_ms["params"] = ((None, False, False),) + ms["params"]
            out_ms["name_to_idx"] = {kn: kv + 1 for kn, kv in ms["name_to_idx"].items()}
            out_ms["min_args"] = ms["min_args"] + 1
            out_ms["max_args"] = (ms["max_args"] + 1) if ms["max_args"] is not None else None
            pts_old = ms.get("param_types", ())
            if len(pts_old) < len(ms["params"]):
                pts_old = pts_old + (None,) * (len(ms["params"]) - len(pts_old))
            out_ms["param_types"] = (recv_key,) + pts_old
            return out_ms

        def _collect_ext_ref_cands(eff_k, mname, unbound=False):
            _, all_braces, inst_ancestors, _ = _active_class_ctx()
            out_ext = []
            c_fn_e = lambda a, r: _type_compatible(a, r, **match_kw)

            def _bind_ext_sig(es, is_prop=False, prop_ret=None, recv_match_k=None):
                mk_rec = recv_match_k if recv_match_k is not None else eff_k
                rt = es.get("receiver_type") if not is_prop else es[0]
                if rt is None:
                    return
                if not c_fn_e(mk_rec, rt):
                    return
                e_tps = es.get("_tp_names", ()) if not is_prop else (es[2] or ())
                subst_s = es
                subst_ret = prop_ret
                if e_tps:
                    e_tp_set = {t for t in e_tps if t}
                    e_inf = {}
                    _extract_mvar_bindings(
                        rt, mk_rec, e_tp_set, e_inf,
                        type_supers=type_supers, type_param_names=type_param_names, project_types=project_types,
                    )
                    if e_inf:
                        rmap = {
                            k_t: ks[0]
                            for k_t, ks in e_inf.items()
                            if len(ks) == 1
                        }
                        if is_prop and prop_ret is not None:
                            subst_ret = _subst_mvar_map(prop_ret, rmap)
                        elif not is_prop:
                            ss = dict(es)
                            if "param_types" in ss:
                                ss["param_types"] = tuple(_subst_mvar_map(pt, rmap) for pt in ss["param_types"])
                            if "return_type" in ss:
                                ss["return_type"] = _subst_mvar_map(ss["return_type"], rmap)
                            subst_s = ss
                if is_prop:
                    out_ext.append(_prop_cand(subst_ret, eff_k if unbound else None))
                else:
                    out_ext.append(("fun", _prepend_receiver_sig(subst_s, eff_k) if unbound else subst_s))

            for owner_b, fn_map in source.declarations.ext_fun_specs.items():
                funs_l = fn_map.get(mname, ())
                if not funs_l:
                    continue
                if owner_b == -1:
                    vis_o = True
                elif owner_b in all_braces:
                    vis_o = True
                else:
                    oc_o = source.declarations.class_canonical_names.get(owner_b)
                    vis_o = bool(oc_o and any(oc_o in ancs for ancs in inst_ancestors.values()))
                if not vis_o:
                    continue
                for es in funs_l:
                    if es.get("_is_private") and owner_b != -1 and owner_b not in all_braces:
                        continue
                    if es.get("_is_protected") and owner_b not in all_braces and owner_b != -1:
                        oc_o = source.declarations.class_canonical_names.get(owner_b)
                        if not (oc_o and any(oc_o in ancs for ancs in inst_ancestors.values())):
                            continue
                    _bind_ext_sig(es)
            for owner_b, vm_map in source.declarations.ext_val_specs.items():
                vals_l = vm_map.get(mname, ())
                if not vals_l:
                    continue
                for ev_priv, ev_prot, ev_rec, ev_ret, ev_tps in vals_l:
                    if owner_b != -1:
                        in_o = owner_b in all_braces
                        oc_o = source.declarations.class_canonical_names.get(owner_b)
                        prot_o = in_o or bool(oc_o and any(oc_o in ancs for ancs in inst_ancestors.values()))
                        if ev_priv and not in_o:
                            continue
                        if ev_prot and not prot_o:
                            continue
                    _bind_ext_sig((ev_rec, None, ev_tps), is_prop=True, prop_ret=ev_ret)
            if project_types:
                pt_ext_funs = project_types.get("ext_fun_sigs", {})
                pt_ext_vals = project_types.get("ext_val_specs", {})
                qual_eff_k = _qualify_declared_key(eff_k, source.package, all_types_set)
                if mname in imported_aliases and len(imported_aliases[mname]) >= 2:
                    imp_parts = imported_aliases[mname]
                    imp_pkg = ".".join(imp_parts[:-1])
                    imp_real = imp_parts[-1]
                    for es in pt_ext_funs.get(imp_pkg, {}).get(imp_real, ()):
                        _bind_ext_sig(es, recv_match_k=qual_eff_k)
                    for ev_rec, ev_ret, ev_tps in pt_ext_vals.get(imp_pkg, {}).get(imp_real, ()):
                        _bind_ext_sig((ev_rec, None, ev_tps), is_prop=True, prop_ret=ev_ret, recv_match_k=qual_eff_k)
                vis_pkgs = set()
                if source.package:
                    vis_pkgs.add(source.package)
                vis_pkgs.update(source.star_imports)
                for p_ext in sorted(vis_pkgs):
                    for es in pt_ext_funs.get(p_ext, {}).get(mname, ()):
                        _bind_ext_sig(es, recv_match_k=qual_eff_k)
                    for ev_rec, ev_ret, ev_tps in pt_ext_vals.get(p_ext, {}).get(mname, ()):
                        _bind_ext_sig((ev_rec, None, ev_tps), is_prop=True, prop_ret=ev_ret, recv_match_k=qual_eff_k)
            return tuple(out_ext)

        def _lookup_member_prop_type(recv_k, prop_name):
            _, all_braces, inst_ancestors, _ = _active_class_ctx()
            return _resolve_member_prop_key(
                recv_k, prop_name, source.declarations, project_types, local_canon_by_name,
                type_supers=type_supers, type_param_names=type_param_names,
                all_braces=all_braces, inst_ancestors=inst_ancestors,
            )

        def _infer_expr_type(lo, hi, depth=0):
            if depth > 4:
                return None
            while lo < hi and tokens[lo][0] == "(" and skip_balanced(tokens, lo, "(", ")") == hi:
                lo += 1
                hi -= 1
            if lo >= hi:
                return None
            if lo + 1 == hi and tokens[lo][0] == "this":
                return _resolve_this_receiver_key()
            if lo + 3 == hi and tokens[lo][0] == "this" and tokens[lo + 1][0] == "@" and is_identifier(tokens[lo + 2][0]):
                return _resolve_this_receiver_key(name(tokens[lo + 2][0]))
            if lo + 1 == hi and is_identifier(tokens[lo][0]) and tokens[lo][0] not in KOTLIN_HARD_KEYWORDS:
                v_k, _ = _lookup_var_type(name(tokens[lo][0]), with_rec_flag=True)
                if v_k is not None:
                    return v_k
                q_k = _resolve_in_scope(lo, hi)
                if q_k is not None and q_k[0] == "declared":
                    qb, _ = _declared_split(q_k[1])
                    if _is_object_canon(qb):
                        return q_k
                return None
            first_tk = tokens[lo][0]
            if first_tk in ("<literal>", "true", "false") or (first_tk and first_tk[0].isdigit()) or first_tk in ("+", "-"):
                p_lit = _parse_parens_call_args(tokens, lo, hi, resolve_type_fn=_resolve_in_scope)
                if len(p_lit) == 1 and p_lit[0][2] == "scalar_literal" and p_lit[0][3] is not None:
                    dn_lit = _default_scalar_type_name(p_lit[0][3])
                    if dn_lit is not None:
                        return ("ext", (dn_lit,), False)
            c_k = _infer_ctor_range(lo, hi)
            if c_k is not None:
                return c_k
            cr_k = _lookup_call_ret(lo, hi)
            if cr_k is not None:
                return cr_k
            # Find rightmost depth-0 "." for l.inner / obj.prop / Ctor().prop
            p = br = b = a = 0
            dot_idx = None
            for idx_d in range(lo, hi):
                tk_d = tokens[idx_d][0]
                if tk_d == "(":
                    p += 1
                elif tk_d == ")" and p > 0:
                    p -= 1
                elif tk_d == "[":
                    br += 1
                elif tk_d == "]" and br > 0:
                    br -= 1
                elif tk_d == "{":
                    b += 1
                elif tk_d == "}" and b > 0:
                    b -= 1
                elif tk_d == "." and p == 0 and br == 0 and b == 0 and idx_d > lo and idx_d + 1 < hi:
                    dot_idx = idx_d
            if dot_idx is not None and dot_idx + 2 == hi and is_identifier(tokens[dot_idx + 1][0]):
                sub_recv = _infer_expr_type(lo, dot_idx, depth + 1)
                if sub_recv is not None:
                    return _lookup_member_prop_type(sub_recv, name(tokens[dot_idx + 1][0]))
                q_k = _resolve_in_scope(lo, hi)
                if q_k is not None and q_k[0] == "declared":
                    qb, _ = _declared_split(q_k[1])
                    if _is_object_canon(qb):
                        return q_k
            return None

        def _collect_recv_member_cands(recv_k, mname, unbound=False):
            eff_k = recv_k
            if eff_k is None:
                return ()
            out_m = []
            if eff_k[0] == "declared" and not eff_k[2]:
                d_base, d_args = _declared_split(eff_k[1])
                m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
                m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
                dec_reach, _ = _reach_declared_supers(d_base, d_args, type_supers=m_supers, type_param_names=m_pnames)
                _, all_braces, inst_ancestors, _ = _active_class_ctx()
                for cname in sorted(dec_reach):
                    inst_set = dec_reach[cname]
                    inst_args = next(iter(sorted(inst_set, key=repr)), ()) if inst_set else ()
                    c_pnames = m_pnames.get(cname, ())
                    b_idx = local_canon_by_name.get(cname)
                    in_owner = b_idx is not None and b_idx in all_braces
                    prot_ok = in_owner or any(
                        cname in ancs and act_c in dec_reach
                        for act_c, ancs in inst_ancestors.items()
                    )
                    if b_idx is not None:
                        for ms in source.declarations.member_fun_specs.get(b_idx, {}).get(mname, ()):
                            if ms.get("_is_private") and not in_owner:
                                continue
                            if ms.get("_is_protected") and not prot_ok:
                                continue
                            sub_ms = _subst_sig(ms, c_pnames, inst_args)
                            if sub_ms is not None:
                                out_m.append(("fun", _prepend_receiver_sig(sub_ms, eff_k) if unbound else sub_ms))
                        val_vis = in_owner or (
                            mname not in source.declarations.private_value_members.get(b_idx, ())
                            and (prot_ok or mname not in source.declarations.protected_value_members.get(b_idx, ()))
                        )
                        if val_vis and mname in source.declarations.value_member_names.get(b_idx, ()):
                            vm_t = source.declarations.value_member_types.get(b_idx, {}).get(mname)
                            if vm_t is not None and c_pnames and inst_args:
                                vm_subst = {p_n: ak for p_n, ak in zip(c_pnames, inst_args) if p_n}
                                vm_t = _subst_type_key(vm_t, vm_subst)
                            out_m.append(_prop_cand(vm_t, eff_k if unbound else None))
                    elif project_types:
                        for ms in project_types.get("member_fun_sigs", {}).get(cname, {}).get(mname, ()):
                            if ms.get("_is_protected") and not prot_ok:
                                continue
                            sub_ms = _subst_sig(ms, c_pnames, inst_args)
                            if sub_ms is not None:
                                out_m.append(("fun", _prepend_receiver_sig(sub_ms, eff_k) if unbound else sub_ms))
                        if prot_ok or mname not in project_types.get("protected_value_members", {}).get(cname, ()):
                            vm_dict = project_types.get("value_member_types", {}).get(cname, {})
                            if mname in vm_dict:
                                vm_t = vm_dict[mname]
                                if vm_t is not None and c_pnames and inst_args:
                                    vm_subst = {p_n: ak for p_n, ak in zip(c_pnames, inst_args) if p_n}
                                    vm_t = _subst_type_key(vm_t, vm_subst)
                                out_m.append(_prop_cand(vm_t, eff_k if unbound else None))
            ext_m = _collect_ext_ref_cands(eff_k, mname, unbound=unbound)
            if out_m and ext_m:
                return (*out_m, *ext_m)
            return tuple(out_m) if out_m else ext_m

        if (ref_lo + 3 == ref_hi and tokens[ref_lo][0] == ":" and tokens[ref_lo + 1][0] == ":"
                and is_identifier(tokens[ref_lo + 2][0])):
            rname = name(tokens[ref_lo + 2][0])
            cands = []
            for entry in reversed(scope_stack):
                for s in entry.get("local_fun_specs", {}).get(rname, ()):
                    cands.append(("fun", s))
                if rname in entry.get("local_value_types_map", ()):
                    cands.append(_prop_cand(entry["local_value_types_map"][rname]))
                for s in entry.get("member_fun_specs", {}).get(rname, ()):
                    cands.append(("fun", s))
                if entry.get("kind") != "file" and rname in entry.get("value_member_names", ()):
                    cands.append(_prop_cand(entry.get("value_member_types", {}).get(rname)))
                if entry.get("kind") in ("class", "interface"):
                    inh_funs, _, _ = _inherited_member_cands(entry, rname)
                    for s in inh_funs:
                        cands.append(("fun", s))
                    oc_e = entry.get("own_canonical")
                    if oc_e:
                        m_supers = {**(type_supers or {}), **((project_types or {}).get("type_supers") or {})}
                        m_pnames = {**(type_param_names or {}), **((project_types or {}).get("type_param_names") or {})}
                        dec_r, _ = _reach_declared_supers(oc_e, (), type_supers=m_supers, type_param_names=m_pnames)
                        for cname_i in sorted(dec_r):
                            if cname_i == oc_e:
                                continue
                            iset_i = dec_r[cname_i]
                            iargs_i = next(iter(sorted(iset_i, key=repr)), ()) if iset_i else ()
                            cpn_i = m_pnames.get(cname_i, ())
                            bi_i = local_canon_by_name.get(cname_i)
                            if bi_i is not None:
                                if rname not in source.declarations.private_value_members.get(bi_i, ()) and rname in source.declarations.value_member_names.get(bi_i, ()):
                                    vt_i = source.declarations.value_member_types.get(bi_i, {}).get(rname)
                                    if vt_i is not None and cpn_i and iargs_i:
                                        vt_i = _subst_type_key(vt_i, {pn: ak for pn, ak in zip(cpn_i, iargs_i) if pn})
                                    cands.append(_prop_cand(vt_i))
                            elif project_types and rname in project_types.get("value_member_types", {}).get(cname_i, ()):
                                vt_i = project_types["value_member_types"][cname_i][rname]
                                if vt_i is not None and cpn_i and iargs_i:
                                    vt_i = _subst_type_key(vt_i, {pn: ak for pn, ak in zip(cpn_i, iargs_i) if pn})
                                cands.append(_prop_cand(vt_i))
                for s in entry.get("static_fun_specs", {}).get(rname, ()):
                    if not s.get("_from_val_prop"):
                        cands.append(("fun", s))
                if rname in entry.get("static_value_names", ()):
                    cands.append(_prop_cand(entry.get("static_value_types_map", {}).get(rname)))
                if is_type_name(rname):
                    if entry.get("own_name") == rname and entry.get("self_ctor_sigs"):
                        o_canon = entry.get("own_canonical")
                        o_has_sup = bool(entry.get("own_has_supers"))
                        for s in entry["self_ctor_sigs"]:
                            cands.append(("ctor", s, o_canon, o_has_sup))
                    n_ctors = entry.get("nested_ctor_arities", {}).get(rname, ())
                    if n_ctors:
                        n_meta = entry.get("nested_ctor_meta", {}).get(rname)
                        for s in n_ctors:
                            cands.append(("ctor", s, n_meta[0] if n_meta else None, n_meta[1] if n_meta else False))
                    s_ctors = entry.get("static_ctor_arities", {}).get(rname, ())
                    if s_ctors:
                        s_meta = entry.get("static_ctor_meta", {}).get(rname)
                        for s in s_ctors:
                            cands.append(("ctor", s, s_meta[0] if s_meta else None, s_meta[1] if s_meta else False))
            seen_fun_ids = {_sig_identity(s) for s in top_fun_sigs.get(rname, ())}
            for s in top_fun_sigs.get(rname, ()):
                cands.append(("fun", s))
            if rname in source.declarations.value_member_names.get(-1, ()):
                cands.append(_prop_cand(source.declarations.value_member_types.get(-1, {}).get(rname)))
            if project_types:
                vis_fqns = []
                same_pkg_fqn = f"{source.package}.{rname}" if source.package else rname
                vis_fqns.append(same_pkg_fqn)
                if rname in imported_aliases:
                    imp_fqn = ".".join(imported_aliases[rname])
                    if imp_fqn not in vis_fqns:
                        vis_fqns.append(imp_fqn)
                for spkg in sorted(source.star_imports):
                    sfqn = f"{spkg}.{rname}"
                    if sfqn not in vis_fqns:
                        vis_fqns.append(sfqn)
                prod_funs = project_types.get("prod_top_fun_sigs", {})
                dbg_funs = project_types.get("debug_fun_sigs", {})
                prod_vals = project_types.get("prod_top_value_types", {})
                dbg_vals = project_types.get("debug_top_value_types", {})
                p_ctors = project_types.get("ctor_sigs", {})
                p_unk = project_types.get("has_unknown_supers", {})
                for fqn in vis_fqns:
                    for s in prod_funs.get(fqn, ()):
                        sid = _sig_identity(s)
                        if sid not in seen_fun_ids:
                            seen_fun_ids.add(sid)
                            cands.append(("fun", s))
                    for s in dbg_funs.get(fqn, ()):
                        sid = _sig_identity(s)
                        if sid not in seen_fun_ids:
                            seen_fun_ids.add(sid)
                            cands.append(("fun", s))
                    if fqn in prod_vals:
                        cands.append(_prop_cand(prod_vals[fqn]))
                    if fqn in dbg_vals:
                        cands.append(_prop_cand(dbg_vals[fqn]))
                    if is_type_name(rname):
                        for s in p_ctors.get(fqn, ()):
                            cands.append(("ctor", s, fqn, bool(p_unk.get(fqn))))
            return tuple(cands) if cands else None
        if (ref_hi - 3 > ref_lo and tokens[ref_hi - 3][0] == ":" and tokens[ref_hi - 2][0] == ":"
                and is_identifier(tokens[ref_hi - 1][0])):
            lhs_lo, lhs_hi = ref_lo, ref_hi - 3
            mname = name(tokens[ref_hi - 1][0])
            while lhs_lo < lhs_hi and tokens[lhs_lo][0] == "(" and skip_balanced(tokens, lhs_lo, "(", ")") == lhs_hi:
                lhs_lo += 1
                lhs_hi -= 1
            if ((lhs_lo + 1 == lhs_hi and tokens[lhs_lo][0] == "this")
                    or (lhs_lo + 3 == lhs_hi and tokens[lhs_lo][0] == "this" and tokens[lhs_lo + 1][0] == "@" and is_identifier(tokens[lhs_lo + 2][0]))):
                this_lbl = name(tokens[lhs_lo + 2][0]) if lhs_lo + 3 == lhs_hi else None
                this_k = _resolve_this_receiver_key(this_lbl)
                if this_k is not None:
                    res_m = _collect_recv_member_cands(this_k, mname, unbound=False)
                    if res_m:
                        return res_m
                for entry in reversed(scope_stack):
                    if entry.get("kind") in ("class", "interface", "object"):
                        if this_lbl is not None and entry.get("own_name") != this_lbl:
                            continue
                        cands = []
                        for s in entry.get("member_fun_specs", {}).get(mname, ()):
                            cands.append(("fun", s))
                        if mname in entry.get("value_member_names", ()):
                            cands.append(_prop_cand(entry.get("value_member_types", {}).get(mname)))
                        return tuple(cands) if cands else None
                    if this_lbl is None and entry.get("cuts_outer_receiver"):
                        break
                return None
            if lhs_lo < lhs_hi:
                # 1) Bound value expression (variable, l.inner, Label(), etc.)
                v_k = _infer_expr_type(lhs_lo, lhs_hi)
                if v_k is not None:
                    res_m = _collect_recv_member_cands(v_k, mname, unbound=False)
                    if res_m:
                        return res_m
                # 2) Unbound or object/companion type expression (Label, Label<String>, pkg.Label, Label.Companion)
                pos_t = lhs_lo
                ok_type_chain = False
                while pos_t < lhs_hi and is_identifier(tokens[pos_t][0]) and tokens[pos_t][0] not in KOTLIN_HARD_KEYWORDS:
                    pos_t += 1
                    if pos_t < lhs_hi and tokens[pos_t][0] == "<":
                        gt_e = find_type_args_end(tokens, pos_t)
                        if gt_e is None:
                            break
                        pos_t = gt_e
                    while pos_t < lhs_hi and tokens[pos_t][0] == "?":
                        pos_t += 1
                    if pos_t == lhs_hi:
                        ok_type_chain = True
                        break
                    if pos_t > lhs_lo and tokens[pos_t - 1][0] == "?":
                        break
                    if tokens[pos_t][0] != ".":
                        break
                    pos_t += 1
                if ok_type_chain:
                    q_k = _resolve_in_scope(lhs_lo, lhs_hi)
                    if q_k is not None and q_k[0] in ("declared", "ext"):
                        is_obj = (q_k[0] == "declared" and _is_object_canon(_declared_split(q_k[1])[0]))
                        res_m = _collect_recv_member_cands(q_k, mname, unbound=not is_obj)
                        if res_m:
                            return res_m
                return None
        return None

    def _trailing_param_expectation(matched_sigs):
        exps = []
        for ms in matched_sigs:
            params_m = ms["params"]
            if not params_m:
                return None
            slot_m = len(params_m) - 1
            fn_exps = ms.get("param_fn_expectations", ())
            exp_i = fn_exps[slot_m] if slot_m < len(fn_exps) else None
            if exp_i is None:
                return None
            fn_recs = ms.get("param_fn_has_rec", ())
            has_rec_i = fn_recs[slot_m] if slot_m < len(fn_recs) else False
            exps.append((exp_i, has_rec_i))
        if not exps:
            return None
        return exps[0][0] if len(exps) == 1 and not exps[0][1] else exps

    def _unpack_lambda_expectations(exp_val):
        if exp_val is None:
            return [], []
        items = exp_val if isinstance(exp_val, list) else [exp_val]
        out_exps, out_recs = [], []
        for it in items:
            if isinstance(it, tuple) and len(it) == 2 and isinstance(it[1], bool):
                out_exps.append(it[0])
                out_recs.append(it[1])
            else:
                out_exps.append(it)
                out_recs.append(False)
        return out_exps, out_recs

    def cur_container_names():
        for entry in reversed(scope_stack):
            canon = entry.get("own_canonical")
            if canon:
                return tuple(canon.split("."))
        return ()

    CONTAINER_SCOPE_KINDS = ("class", "interface", "object", "enum_entry", "fun", "block")
    INIT_CONTAINER_KINDS = ("class", "object", "enum_entry")
    ALL_CONTAINER_KINDS = ("file",) + CONTAINER_SCOPE_KINDS

    def _static_value_ref_shadowed(entry, simple, expected_ref_fn):
        if simple not in entry.get("static_value_names", ()):
            return False
        if expected_ref_fn is None:
            return True
        st_ret = entry.get("static_value_types_map", {}).get(simple)
        return _callable_matches_expected(
            dict(_make_fixed_sig(0, 0), property_reference=True), st_ret, False, expected_ref_fn, **match_kw
        )

    def _static_value_shadows_call(entry, simple, call_spec, active_receivers):
        if simple not in entry.get("static_value_names", ()) or simple in entry.get("static_fun_specs", ()):
            return False
        st_ret = entry.get("static_value_types_map", {}).get(simple)
        if st_ret is None or st_ret[0] in ("fn", "suspend_fn"):
            return False
        st_sigs, _ = _classify_type_key_binding(st_ret)
        return _sigs_shadow_with_tower(simple, st_sigs, call_spec, active_receivers)

    def _member_value_shadows_call(entry, simple, call_spec, active_receivers):
        val_ret = entry.get("value_member_types", {}).get(simple)
        if val_ret is None:
            return True
        v_sigs, v_noncall = _classify_type_key_binding(
            val_ret, has_receiver=(simple in entry.get("value_member_has_rec", ())),
        )
        if v_sigs:
            return _sigs_shadow_with_tower(simple, v_sigs, call_spec, active_receivers)
        return not v_noncall

    def _static_classifier_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, expected_ref_fn=None):
        if type_only or is_class_literal:
            return simple in entry.get("types", ()) or simple in entry.get("static_types", ())
        if is_callable_ref:
            if expected_ref_fn is None:
                return simple in entry.get("nested_ctor_arities", ()) or simple in entry.get("static_pure_ctor_names", ())
            nc_cands = entry.get("nested_ctor_arities", {}).get(simple, ())
            if nc_cands:
                canon, has_sup = entry.get("nested_ctor_meta", {}).get(simple, (None, False))
                if any(_ctor_matches_expected(s, canon, has_sup, expected_ref_fn, **match_kw) for s in nc_cands):
                    return True
            if simple in entry.get("static_pure_ctor_names", ()):
                sc_cands = entry.get("static_ctor_arities", {}).get(simple, ())
                canon, has_sup = entry.get("static_ctor_meta", {}).get(simple, (None, False))
                if any(_ctor_matches_expected(s, canon, has_sup, expected_ref_fn, **match_kw) for s in sc_cands):
                    return True
            return False
        if call_spec is None:
            return simple in entry.get("static_value_types", ())
        if _matches_arity(call_spec, entry.get("nested_ctor_arities", {}).get(simple, ()), **match_kw):
            return True
        if _matches_arity(call_spec, entry.get("static_ctor_arities", {}).get(simple, ()), **match_kw):
            return True
        return _matches_arity(call_spec, entry.get("nested_value_invoke_arities", {}).get(simple, ()), **match_kw)

    def _self_owner_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, active_receivers, expected_ref_fn=None):
        if simple != entry.get("own_name") or type_only or is_class_literal:
            return False
        if is_callable_ref:
            ctor_cands = entry.get("self_ctor_sigs", ())
            if expected_ref_fn is None:
                return bool(ctor_cands)
            canon = entry.get("own_canonical")
            has_sup = entry.get("own_has_supers", False)
            return bool(ctor_cands) and any(
                _ctor_matches_expected(s, canon, has_sup, expected_ref_fn, **match_kw)
                for s in ctor_cands
            )
        if call_spec is None:
            return bool(entry.get("has_companion")) or entry["kind"] == "object"
        return _matches_arity(call_spec, entry.get("self_call_sigs", ()), active_receivers, **match_kw)

    def is_shadowed(simple, type_only=False, enum_value=False, call_spec=None, is_class_literal=False, is_callable_ref=False, expected_ref_fn=None):
        key = "types" if type_only else "names"
        active_receivers = []
        direct_rec_child = None
        cut_next_self = False
        for entry in reversed(scope_stack):
            in_enum_head = entry.get("in_enum_entries") and (direct_rec_child is None or direct_rec_child["kind"] != "enum_entry")
            if entry.get("implicit_receiver") is not None:
                active_receivers.append(entry["implicit_receiver"])
            elif not in_enum_head and entry.get("own_name") and entry["kind"] in ("class", "interface", "object"):
                if cut_next_self:
                    cut_next_self = False
                elif entry.get("own_canonical"):
                    active_receivers.append(("declared", entry["own_canonical"], False))
                else:
                    active_receivers.append(("ext", (entry["own_name"],), False))
            if entry.get("cuts_self_receiver"):
                cut_next_self = True
            if entry.get("cuts_outer_receiver"):
                break
            if entry["kind"] in ALL_CONTAINER_KINDS:
                direct_rec_child = entry
        direct_child = None
        receiver_cut = False
        for entry in reversed(scope_stack):
            kind = entry["kind"]
            if entry.get("in_enum_entries") and (direct_child is None or direct_child["kind"] != "enum_entry"):
                # 枚举常量头区（@Ann(...) / Entry(...)）：自身实例成员不可见；
                # 仅可见枚举常量值、匹配的 enum operator invoke，以及嵌套类型（含匹配构造/伴生对象值）
                if not type_only and simple in entry.get("enum_entries", ()):
                    if enum_value or _matches_arity(call_spec, entry.get("enum_invoke_arities", ())):
                        return True
                if _static_classifier_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, expected_ref_fn):
                    return True
            elif receiver_cut and kind in ("class", "interface"):
                # 跨过非 inner 嵌套类/枚举/接口/object 后，外层 class/interface 的实例成员不可见
                if _self_owner_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, active_receivers, expected_ref_fn):
                    return True
                if type_only and simple in entry.get("static_types", ()):
                    return True
                if not type_only:
                    if call_spec is None and _static_value_ref_shadowed(entry, simple, expected_ref_fn if is_callable_ref else None):
                        return True
                    if call_spec is not None and _static_value_shadows_call(entry, simple, call_spec, active_receivers):
                        return True
                    if is_callable_ref:
                        st_funs = [s for s in entry.get("static_fun_specs", {}).get(simple, ()) if not s.get("_from_val_prop")]
                        if st_funs and (expected_ref_fn is None or any(
                            _fun_matches_expected(s, expected_ref_fn, **match_kw)
                            for s in st_funs
                        )):
                            return True
                    if _matches_arity(call_spec, entry.get("static_fun_specs", {}).get(simple, ()), active_receivers, **match_kw):
                        return True
                if not type_only and simple in entry.get("enum_entries", ()):
                    if enum_value or _matches_arity(call_spec, entry.get("enum_invoke_arities", ())):
                        return True
                if _static_classifier_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, expected_ref_fn):
                    return True
            else:
                if _self_owner_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, active_receivers, expected_ref_fn):
                    return True

                def _value_member_ref_shadowed():
                    if simple not in entry.get("value_member_names", ()):
                        return False
                    if expected_ref_fn is None:
                        return True
                    val_ret = entry.get("value_member_types", {}).get(simple)
                    return _callable_matches_expected(
                        dict(_make_fixed_sig(0, 0), property_reference=True), val_ret, False, expected_ref_fn, **match_kw,
                    )

                def _member_callable_ref_shadowed():
                    mb_funs = entry.get("member_fun_specs", {}).get(simple, ())
                    if mb_funs and (expected_ref_fn is None or any(
                        _fun_matches_expected(s, expected_ref_fn, **match_kw)
                        for s in mb_funs
                    )):
                        return True
                    return _value_member_ref_shadowed()

                def _classifier_body_shadowed():
                    if _static_classifier_shadowed(entry, simple, type_only, is_class_literal, is_callable_ref, call_spec, expected_ref_fn):
                        return True
                    if not type_only and not is_class_literal:
                        if is_callable_ref:
                            if _member_callable_ref_shadowed():
                                return True
                        elif simple in entry.get("value_member_names", ()):
                            if call_spec is None or _member_value_shadows_call(entry, simple, call_spec, active_receivers):
                                return True
                        if _matches_arity(call_spec, entry.get("member_fun_specs", {}).get(simple, ()), active_receivers, **match_kw):
                            return True
                    return False

                is_nested_cls = (
                    kind in ("class", "interface", "object")
                    and simple in entry.get("nested_classifiers", ())
                )
                if is_nested_cls:
                    if _classifier_body_shadowed():
                        return True
                elif (not type_only and not is_class_literal and is_callable_ref
                      and kind in ("class", "interface", "object")
                      and (simple in entry.get("member_fun_specs", ()) or simple in entry.get("value_member_names", ()))):
                    if _member_callable_ref_shadowed():
                        return True
                elif kind == "file":
                    if simple in entry.get("nested_classifiers", ()):
                        if _classifier_body_shadowed():
                            return True
                    if is_callable_ref and (simple in entry.get("value_member_names", ()) or simple in top_fun_sigs):
                        if _value_member_ref_shadowed():
                            return True
                        if simple in top_fun_sigs:
                            if expected_ref_fn is None:
                                return True
                            prod_refs = [s for s in top_fun_sigs[simple] if _fun_matches_expected(s, expected_ref_fn, **match_kw)]
                            if prod_refs:
                                dbg_beat = False
                                if project_types and not isinstance(expected_ref_fn, list):
                                    exp_it = expected_ref_fn[0] if (isinstance(expected_ref_fn, tuple) and len(expected_ref_fn) == 2 and isinstance(expected_ref_fn[1], bool)) else expected_ref_fn
                                    exp_susp_f = exp_it[2] if len(exp_it) >= 3 else False
                                    dbg_cands_f = [
                                        ds
                                        for cfqn in candidates.get(simple, ())
                                        for ds in project_types.get("debug_fun_sigs", {}).get(cfqn, ())
                                        if _fun_matches_expected(ds, expected_ref_fn, **match_kw)
                                    ]
                                    if dbg_cands_f:
                                        cf_r = lambda a, r: _type_compatible(a, r, **match_kw)
                                        exp_params_f = exp_it[0] if isinstance(exp_it[0], tuple) else ()
                                        exp_n_f = len(exp_params_f)
                                        def _ref_beats(da, pb):
                                            da_pts = da.get("param_types", ())
                                            pb_pts = pb.get("param_types", ())
                                            if len(da_pts) < exp_n_f or len(pb_pts) < exp_n_f:
                                                return False
                                            da_va = any(p[2] for p in da.get("params", ())[:exp_n_f])
                                            pb_va = any(p[2] for p in pb.get("params", ())[:exp_n_f])
                                            da_sl = da_pts[:exp_n_f]
                                            pb_sl = pb_pts[:exp_n_f]
                                            if not all(cf_r(ta, tb) for ta, tb in zip(da_sl, pb_sl)):
                                                return False
                                            strict_param = (
                                                any(not cf_r(tb, ta) for ta, tb in zip(da_sl, pb_sl))
                                                or (da.get("type_param_count", 0) == 0 and pb.get("type_param_count", 0) > 0)
                                            )
                                            if strict_param:
                                                return True
                                            if da_va and not pb_va:
                                                return False
                                            if not da_va and pb_va:
                                                return True
                                            if len(da_pts) > len(pb_pts):
                                                return False
                                            if len(da_pts) < len(pb_pts):
                                                return True
                                            da_exact_susp = bool(da.get("_is_suspend")) == bool(exp_susp_f)
                                            pb_exact_susp = bool(pb.get("_is_suspend")) == bool(exp_susp_f)
                                            return da_exact_susp and not pb_exact_susp
                                        if any(all(_ref_beats(ds, ps) for ps in prod_refs) for ds in dbg_cands_f):
                                            dbg_beat = True
                                if not dbg_beat:
                                    return True
                    elif (not type_only and not is_class_literal and call_spec is not None
                          and (simple in entry.get("member_fun_specs", ()) or simple in entry.get("value_member_names", ()) or simple in top_fun_sigs)):
                        if _matches_arity(call_spec, top_fun_sigs.get(simple, ()), active_receivers, **match_kw):
                            return True
                        if _matches_arity(call_spec, entry.get("member_fun_specs", {}).get(simple, ()), active_receivers, **match_kw):
                            return True
                        same_pkg_dbg = f"{source.package}.{simple}" if source.package else simple
                        dbg_same_funs = (project_types.get("debug_fun_sigs", {}).get(same_pkg_dbg, ())
                                         if (project_types and same_pkg_dbg in candidates.get(simple, ()))
                                         else ())
                        if dbg_same_funs and _matches_arity(call_spec, dbg_same_funs, active_receivers, **match_kw):
                            pass
                        elif simple in entry.get("value_member_names", ()) and _member_value_shadows_call(entry, simple, call_spec, active_receivers):
                            return True
                        if _matches_arity(call_spec, entry.get("nested_ctor_arities", {}).get(simple, ()), **match_kw):
                            return True
                    elif (type_only or is_class_literal or (call_spec is None and not is_callable_ref)) and simple in entry.get(key, ()):
                        return True
                elif (not type_only and not is_class_literal and call_spec is not None
                      and (simple in entry.get("local_fun_specs", ())
                           or simple in entry.get("local_value_sigs", ())
                           or simple in entry.get("noncallable_names", ())
                           or simple in entry.get("member_fun_specs", ())
                           or simple in entry.get("value_member_names", ()))):
                    if _matches_arity(call_spec, entry.get("local_fun_specs", {}).get(simple, ()), active_receivers, **match_kw):
                        return True
                    if _sigs_shadow_with_tower(simple, entry.get("local_value_sigs", {}).get(simple, ()), call_spec, active_receivers):
                        return True
                    if _matches_arity(call_spec, entry.get("member_fun_specs", {}).get(simple, ()), active_receivers, **match_kw):
                        return True
                    if simple in entry.get("value_member_names", ()) and _member_value_shadows_call(entry, simple, call_spec, active_receivers):
                        return True
                elif simple in entry.get(key, ()) or (
                    type_only and simple in entry.get("static_types", ())
                ):
                    return True
                if not type_only:
                    st_funs_outer = entry.get("static_fun_specs", {}).get(simple, ())
                    st_real_funs_outer = [s for s in st_funs_outer if not s.get("_from_val_prop")] if is_callable_ref else st_funs_outer
                    if (
                        (call_spec is None and _static_value_ref_shadowed(entry, simple, expected_ref_fn if is_callable_ref else None))
                        or (call_spec is not None and _static_value_shadows_call(entry, simple, call_spec, active_receivers))
                        or (is_callable_ref and st_real_funs_outer and (expected_ref_fn is None or any(
                            _fun_matches_expected(s, expected_ref_fn, **match_kw)
                            for s in st_real_funs_outer
                        )))
                        or _matches_arity(call_spec, st_funs_outer, active_receivers, **match_kw)
                        or _matches_arity(call_spec, entry.get("static_ctor_arities", {}).get(simple, ()), **match_kw)
                    ):
                        return True
                if not receiver_cut and kind in ("class", "interface") and not type_only and not is_class_literal:
                    inh_funs, inh_vals, inh_noncall = _inherited_member_cands(entry, simple)
                    if is_callable_ref:
                        if inh_funs and (expected_ref_fn is None or any(
                            _fun_matches_expected(s, expected_ref_fn, **match_kw)
                            for s in inh_funs
                        )):
                            return True
                        if inh_vals:
                            return True
                    elif call_spec is None:
                        if inh_funs or inh_vals or inh_noncall:
                            return True
                    else:
                        if inh_funs and _matches_arity(call_spec, inh_funs, active_receivers, **match_kw):
                            return True
                        if inh_vals and _sigs_shadow_with_tower(simple, inh_vals, call_spec, active_receivers):
                            return True
                if not type_only and simple in entry.get("enum_entries", ()):
                    if enum_value or _matches_arity(call_spec, entry.get("enum_invoke_arities", ())):
                        return True
            if entry.get("cuts_outer_receiver"):
                receiver_cut = True
            if kind in ALL_CONTAINER_KINDS:
                direct_child = entry
        return False

    def container_entry():
        for entry in reversed(scope_stack):
            if entry["kind"] in ALL_CONTAINER_KINDS:
                return entry
        return scope_stack[0]

    def current_stmt_boundary():
        return stmt_boundary_by_depth.get(brace_depth, start)

    def in_active_expr(idx=None):
        check_idx = index if idx is None else idx
        return check_idx < expr_end_by_depth.get(brace_depth, -1)

    def mark_stmt_end(pos):
        key = (pos, brace_depth)
        stmt_boundary_at[key] = max(stmt_boundary_at.get(key, start), pos)

    def mark_expr_span(span_start, span_end):
        if span_end > span_start:
            key = (span_start, brace_depth)
            expr_span_at[key] = max(expr_span_at.get(key, -1), span_end)

    def visibility_mod_at(idx):
        return (
            ((not in_code_block()) or bool(delim_stack and delim_stack[-1] == "("))
            and not in_active_expr(idx)
            and _is_visibility_modifier_at(tokens, idx, min_index=current_stmt_boundary())
        )

    def is_non_infix_in_scope(idx):
        tk = tokens[idx][0]
        if tk in KOTLIN_HARD_KEYWORDS:
            return True
        nxt_tk = tokens[idx + 1][0] if idx + 1 < total else ""
        return (
            visibility_mod_at(idx - 1)
            or visibility_mod_at(idx)
            or (tk == "where" and idx + 2 < total and is_identifier(nxt_tk) and tokens[idx + 2][0] == ":")
        )

    def register_param_defaults(open_p, close_p, out_value_sigs=None, out_noncallable=None, out_value_types=None, extra_type_env=None):
        type_spans = [] if (out_value_sigs is not None or out_noncallable is not None or out_value_types is not None) else None
        specs = _extract_param_specs(tokens, open_p + 1, close_p - 1, out_type_spans=type_spans)
        prior = set()
        prior_sigs = {}
        prior_vtypes = {}
        prior_noncall = set()
        p_names = set()
        for idx_s, (p_idx, p_name, default_span, _) in enumerate(specs):
            decl_name_indices.add(p_idx)
            if default_span is not None and prior:
                d_start, d_end = default_span
                if d_start < d_end:
                    expr_param_start.setdefault(d_start, []).append((
                        set(prior), set(), d_end,
                        {k_s: list(v_s) for k_s, v_s in prior_sigs.items()},
                        set(prior_noncall),
                        dict(prior_vtypes),
                    ))
            prior.add(p_name)
            p_names.add(p_name)
            if type_spans is not None:
                sp = type_spans[idx_s]
                if sp is not None:
                    out_tk = [None]
                    v_sigs, v_noncall = _classify_value_binding(sp[0], sp[1], out_type_key=out_tk, extra_type_env=extra_type_env)
                    if out_tk[0] is not None:
                        prior_vtypes[p_name] = out_tk[0]
                        if out_value_types is not None:
                            out_value_types[p_name] = out_tk[0]
                    if v_sigs:
                        prior_sigs.setdefault(p_name, []).extend(v_sigs)
                        if out_value_sigs is not None:
                            out_value_sigs.setdefault(p_name, []).extend(v_sigs)
                    elif v_noncall:
                        prior_noncall.add(p_name)
                        if out_noncallable is not None:
                            out_noncallable.add(p_name)
        return p_names

    def scan_supertype_header(colon_pos, ctor_names):
        def record_ctor_arg(start_pos, end_pos):
            if ctor_names:
                expr_param_start.setdefault(start_pos, []).append((set(ctor_names), set(), end_pos))

        def record_delegation(by_pos, end_del):
            delegation_by_indices.add(by_pos)
            mark_expr_span(by_pos + 1, end_del)
            if ctor_names:
                expr_param_start.setdefault(by_pos + 1, []).append((set(ctor_names), set(), end_del))

        return skip_supertypes(tokens, colon_pos + 1, record_ctor_arg, record_delegation)

    def in_code_block():
        return brace_depth > 0 and (not delim_stack or delim_stack[-1] == "{") and container_entry()["kind"] in ("block", "fun")

    for index in range(start, total):
        d_key = (index, brace_depth)
        if d_key in stmt_boundary_at:
            stmt_boundary_by_depth[brace_depth] = max(current_stmt_boundary(), stmt_boundary_at.pop(d_key))
        if d_key in expr_span_at:
            expr_end_by_depth[brace_depth] = max(expr_end_by_depth.get(brace_depth, -1), expr_span_at.pop(d_key))
        tok = tokens[index][0]
        while len(scope_stack) > 1 and scope_stack[-1]["kind"] == "expr_param" and index >= scope_stack[-1]["end"]:
            scope_stack.pop()
        while len(scope_stack) > 1 and scope_stack[-1]["kind"] == "expr_for" and scope_stack[-1]["depth"] == brace_depth:
            if tok in ("}", ";") or index >= scope_stack[-1]["end"]:
                scope_stack.pop()
            else:
                break
        while len(scope_stack) > 1 and scope_stack[-1]["kind"] == "expr_fun" and scope_stack[-1]["depth"] == brace_depth:
            if tok in ("}", ";") or index >= scope_stack[-1]["end"]:
                scope_stack.pop()
            else:
                break
        while expect_stack and index >= expect_stack[-1]["end"]:
            expect_stack.pop()
        if index in expect_start_at:
            for e_end, e_val in expect_start_at.pop(index):
                expect_stack.append({
                    "end": e_end, "base_depth": brace_depth, "transparent_depths": set(), "expected": e_val,
                })

        if index in deferred_local_at and scope_stack:
            scope_stack[-1]["names"].update(deferred_local_at.pop(index))
        if index in deferred_value_sigs_at and scope_stack:
            v_dest = scope_stack[-1].setdefault("local_value_sigs", {})
            for v_k, v_sigs in deferred_value_sigs_at.pop(index).items():
                v_dest.setdefault(v_k, []).extend(v_sigs)
        if index in deferred_value_types_at and scope_stack:
            scope_stack[-1].setdefault("local_value_types_map", {}).update(deferred_value_types_at.pop(index))
        if index in deferred_noncallable_at and scope_stack:
            scope_stack[-1].setdefault("noncallable_names", set()).update(deferred_noncallable_at.pop(index))
        if index in deferred_local_types_at and scope_stack:
            scope_stack[-1].setdefault("types", set()).update(deferred_local_types_at.pop(index))
        if index in header_cut_at:
            for cut_end in header_cut_at.pop(index):
                scope_stack.append({
                    "kind": "expr_param", "depth": brace_depth, "names": set(), "types": set(),
                    "cuts_outer_receiver": True, "end": cut_end,
                })
        if index in self_rec_cut_at:
            for cut_end in self_rec_cut_at.pop(index):
                scope_stack.append({
                    "kind": "expr_param", "depth": brace_depth, "names": set(), "types": set(),
                    "cuts_self_receiver": True, "end": cut_end,
                })
        if index in expr_param_start:
            for item in expr_param_start.pop(index):
                if len(item) == 3:
                    p_set, p_types, p_end = item
                    p_vsigs, p_noncall, p_vtypes = {}, set(), {}
                elif len(item) == 5:
                    p_set, p_types, p_end, p_vsigs, p_noncall = item
                    p_vtypes = {}
                else:
                    p_set, p_types, p_end, p_vsigs, p_noncall, p_vtypes = item
                scope_stack.append({
                    "kind": "expr_param", "depth": brace_depth, "names": p_set, "types": p_types,
                    "local_value_sigs": p_vsigs, "noncallable_names": p_noncall, "local_value_types_map": p_vtypes, "end": p_end,
                })
        if index in expr_fun_at:
            f_names, f_end, f_rec, f_val_sigs, f_noncall, f_val_types = expr_fun_at.pop(index)
            scope_stack.append({
                "kind": "expr_fun", "depth": brace_depth, "names": f_names,
                "implicit_receiver": f_rec, "brace_label": expr_fun_labels.pop(index, None),
                "local_value_sigs": f_val_sigs,
                "noncallable_names": f_noncall, "local_value_types_map": f_val_types, "end": f_end,
            })
        if index in expr_for_at:
            for_names, for_end = expr_for_at.pop(index)
            scope_stack.append({"kind": "expr_for", "depth": brace_depth, "names": for_names, "end": for_end})
        if index in lambda_params_at_arrow and scope_stack:
            scope_stack[-1]["names"].update(lambda_params_at_arrow.pop(index))
        if index in lambda_value_sigs_at_arrow and scope_stack:
            lv_dest = scope_stack[-1].setdefault("local_value_sigs", {})
            for lv_k, lv_sigs in lambda_value_sigs_at_arrow.pop(index).items():
                lv_dest.setdefault(lv_k, []).extend(lv_sigs)
        if index in lambda_value_types_at_arrow and scope_stack:
            scope_stack[-1].setdefault("local_value_types_map", {}).update(lambda_value_types_at_arrow.pop(index))
        if index in lambda_noncallable_at_arrow and scope_stack:
            scope_stack[-1].setdefault("noncallable_names", set()).update(lambda_noncallable_at_arrow.pop(index))

        cur_container = container_entry()
        in_enum_entries_head = (
            cur_container.get("in_enum_entries")
            and brace_depth == cur_container["depth"]
            and (not delim_stack or delim_stack[-1] == "{")
        )
        if in_enum_entries_head:
            def _on_ref_enum_entry(name_idx, brace_idx):
                decl_name_indices.add(name_idx)
                if brace_idx is not None:
                    brace_owners[brace_idx] = "enum_entry"

            step_kind = _step_enum_entries(tokens, index, cur_container, _on_ref_enum_entry)
            if step_kind in ("semi", "comma"):
                stmt_boundary_by_depth[brace_depth] = max(current_stmt_boundary(), index + 1)

        if tok in ("class", "interface", "object") and not (tok == "class" and index > 0 and tokens[index - 1][0] == ":"):
            named = index + 1 < total and is_identifier(tokens[index + 1][0])
            companion = tok == "object" and index > 0 and tokens[index - 1][0] == "companion"
            if named or companion:
                cur = index + 2 if named else index + 1
                ctor_pos = skip_ctor_prefix(tokens, cur) if tok == "class" else cur
                if tok == "class" and ctor_pos > cur and tokens[ctor_pos - 1][0] == "constructor":
                    primary_ctor_tokens.add(ctor_pos - 1)
                    non_infix_clause_indices.add(ctor_pos - 1)
                    k = skip_balanced(tokens, cur, "<", ">") if cur < total and tokens[cur][0] == "<" else cur
                    while k < ctor_pos - 1:
                        if tokens[k][0] == "@":
                            k = skip_annotation(tokens, k)
                        else:
                            if tokens[k][0] in VISIBILITY_MODIFIERS:
                                non_infix_clause_indices.add(k)
                            k += 1
                ctor_names = set()
                after_ctor = ctor_pos
                if tok == "class" and ctor_pos < total and tokens[ctor_pos][0] == "(":
                    close_p = skip_balanced(tokens, ctor_pos, "(", ")")
                    ctor_names = register_param_defaults(ctor_pos, close_p)
                    after_ctor = close_p
                header_end = skip_class_header(tokens, cur)
                mods, _ = _preceding_modifier_scan(tokens, index, min_index=current_stmt_boundary())
                is_inner_cls = tok == "class" and any(tokens[m][0] == "inner" for m in mods)
                is_static_nested = cur_container["kind"] in ("class", "interface", "object", "enum_entry") and not is_inner_cls
                if after_ctor < header_end and tokens[after_ctor][0] == ":":
                    scan_supertype_header(after_ctor, ctor_names if tok == "class" else ())
                if header_end < total and tokens[header_end][0] == "{":
                    brace_owners[header_end] = tok
                    if is_static_nested:
                        static_boundary_braces.add(header_end)
                    if tok == "class":
                        if any(tokens[m][0] == "enum" for m in mods):
                            enum_braces.add(header_end)
                        if ctor_names:
                            ctor_params_by_brace[header_end] = ctor_names
                else:
                    mark_stmt_end(header_end)
                if named:
                    decl_name_indices.add(index + 1)
                    if in_code_block():
                        local_t = name(tokens[index + 1][0])
                        if cur < header_end:
                            expr_param_start.setdefault(cur, []).append(({local_t}, {local_t}, header_end))
                        deferred_local_at.setdefault(min(header_end, total - 1), set()).add(local_t)
                        deferred_local_types_at.setdefault(min(header_end, total - 1), set()).add(local_t)
            elif tok == "object":
                obj_end = scan_supertype_header(index + 1, ()) if index + 1 < total and tokens[index + 1][0] == ":" else index + 1
                if obj_end < total and tokens[obj_end][0] == "{":
                    brace_owners[obj_end] = "object"
        elif tok == "typealias" and index + 1 < total and is_identifier(tokens[index + 1][0]):
            decl_name_indices.add(index + 1)
            if in_code_block():
                local_t = name(tokens[index + 1][0])
                scope_stack[-1]["names"].add(local_t)
                scope_stack[-1].setdefault("types", set()).add(local_t)
            pos = index + 2
            type_params = set()
            tp_start = pos
            if pos < total and tokens[pos][0] == "<":
                end_tp = skip_balanced(tokens, pos, "<", ">")
                k = pos + 1
                tp_p = tp_b = tp_a = 0
                at_tp_start = True
                while k < end_tp - 1:
                    tk = tokens[k][0]
                    if tk == "@":
                        k = skip_annotation(tokens, k)
                        continue
                    if tk == "(":
                        tp_p += 1
                    elif tk == ")" and tp_p > 0:
                        tp_p -= 1
                    elif tk == "[":
                        tp_b += 1
                    elif tk == "]" and tp_b > 0:
                        tp_b -= 1
                    elif tk == "<":
                        tp_a += 1
                    elif tk == ">" and tp_a > 0:
                        tp_a -= 1
                    elif tp_p == 0 and tp_b == 0 and tp_a == 0:
                        if tk == ",":
                            at_tp_start = True
                        elif tk == ":":
                            at_tp_start = False
                        elif at_tp_start and tk not in ("in", "out", "reified") and is_identifier(tk):
                            decl_name_indices.add(k)
                            type_params.add(name(tk))
                            at_tp_start = False
                    k += 1
                pos = end_tp
            if pos < total and tokens[pos][0] == "=":
                rhs_end = skip_type(tokens, pos + 1)
                typealias_eq_end[pos] = rhs_end
                mark_stmt_end(rhs_end)
                if type_params:
                    expr_param_start.setdefault(tp_start, []).append((set(), type_params, rhs_end))
        elif tok == "init" and brace_depth > 0 and (not delim_stack or delim_stack[-1] == "{") and cur_container["kind"] in INIT_CONTAINER_KINDS and not in_enum_entries_head and not in_active_expr():
            if index + 1 < total and tokens[index + 1][0] == "{" and _starts_declaration_at(tokens, index, min_index=current_stmt_boundary()):
                non_infix_clause_indices.add(index)
                ctor_names = cur_container.get("ctor_names")
                if ctor_names:
                    pending_brace_names.setdefault(index + 1, set()).update(ctor_names)
        elif tok in ("val", "var") and (not delim_stack or delim_stack[-1] == "{"):
            cur = index + 1
            destructuring_end = None
            if cur < total and tokens[cur][0] == "(":
                close_p = skip_balanced(tokens, cur, "(", ")")
                if close_p >= total or tokens[close_p][0] not in (".", "->", "?"):
                    destructuring_end = close_p
            if destructuring_end is not None:
                init_end = skip_delegation(tokens, destructuring_end + 1, allow_trailing_brace=True) if destructuring_end < total and tokens[destructuring_end][0] == "=" else destructuring_end
                if destructuring_end < total and tokens[destructuring_end][0] == "=":
                    mark_expr_span(destructuring_end + 1, init_end)
                mark_stmt_end(init_end)
                if in_code_block():
                    d_entries = extract_param_entries(tokens, cur + 1, destructuring_end - 1)
                    if d_entries:
                        decl_name_indices.update(idx for idx, _ in d_entries)
                        deferred_local_at.setdefault(min(init_end, total - 1), set()).update(ident for _, ident in d_entries)
            else:
                if cur < total and tokens[cur][0] == "<":
                    cur = skip_balanced(tokens, cur, "<", ">")
                v_name, v_ext, after_name = declared_member(tokens, cur)
                ext_rec_key = (
                    _resolve_in_scope(cur, after_name - 2)
                    if v_ext and v_name is not None and after_name >= cur + 2 and tokens[after_name - 2][0] == "."
                    else None
                )
                after_sig = _member_sig_tail(tokens, after_name)
                has_init = after_sig < total and tokens[after_sig][0] in ("=", "by")
                if after_sig < total and tokens[after_sig][0] == "by":
                    delegation_by_indices.add(after_sig)
                is_property_scope = not in_code_block()
                prop_end = skip_delegation(tokens, after_sig + 1, allow_trailing_brace=True) if has_init else after_sig
                prop_exp_fn = (
                    _function_type_expectation(
                        tokens, after_name + 1, after_sig, cur_container_names(),
                        all_types_set, pkg_parts, resolved_aliases, alias_defs=alias_defs,
                        imported_aliases=imported_aliases, project_types=project_types, star_imports=source.star_imports,
                    )
                    if not v_ext and after_name < after_sig and tokens[after_name][0] == ":"
                    else None
                )
                prop_type_sig = (
                    _function_type_sig(
                        tokens, after_name + 1, after_sig,
                        container_names=cur_container_names(), all_types_set=all_types_set,
                        package_parts=pkg_parts, typealiases=resolved_aliases, alias_defs=alias_defs,
                        imported_aliases=imported_aliases, project_types=project_types, star_imports=source.star_imports,
                    )
                    if not v_ext and after_name < after_sig and tokens[after_name][0] == ":"
                    else None
                )
                if has_init:
                    mark_expr_span(after_sig + 1, prop_end)
                    if not v_ext and tokens[after_sig][0] == "=":
                        _push_expect(after_sig + 1, prop_end, prop_exp_fn)
                        if prop_exp_fn is not None:
                            assign_expected_fn_at[after_sig] = prop_exp_fn
                        _register_lambda_receiver_rhs(after_sig + 1, prop_end, prop_type_sig)
                mark_stmt_end(prop_end)
                if is_property_scope:
                    accessors, _ = _scan_property_accessors(tokens, prop_end)
                    for acc_kind, cur_acc, mod_idxs, s_entries, body_kind, body_pos, body_end in accessors:
                        non_infix_clause_indices.update(mod_idxs)
                        non_infix_clause_indices.add(cur_acc)
                        if acc_kind == "set":
                            decl_name_indices.update(p_i for p_i, _ in s_entries)
                        s_names = {p_n for _, p_n in s_entries}
                        if body_kind == "{":
                            if acc_kind == "set" and s_names:
                                pending_brace_names.setdefault(body_pos, set()).update(s_names)
                            if ext_rec_key is not None:
                                pending_brace_receivers[body_pos] = ext_rec_key
                            if acc_kind == "get":
                                if prop_exp_fn is not None:
                                    pending_brace_expected_fn[body_pos] = prop_exp_fn
                                if prop_type_sig is not None:
                                    pending_brace_expected_ret_sig[body_pos] = prop_type_sig
                            pending_brace_kind[body_pos] = "fun"
                        elif body_kind == "=":
                            mark_expr_span(body_pos + 1, body_end)
                            if acc_kind == "get":
                                _push_expect(body_pos + 1, body_end, prop_exp_fn)
                                if prop_exp_fn is not None:
                                    assign_expected_fn_at[body_pos] = prop_exp_fn
                                _register_lambda_receiver_rhs(body_pos + 1, body_end, prop_type_sig)
                            if (acc_kind == "set" and s_names) or ext_rec_key is not None:
                                expr_fun_at[body_pos] = (s_names if acc_kind == "set" else set(), body_end, ext_rec_key, {}, set(), {})
                            mark_stmt_end(body_end)
                        else:
                            mark_stmt_end(body_end)
                prop_owner = container_entry()
                if brace_depth > 0 and prop_owner["kind"] == "class" and not v_ext and has_init:
                    ctor_names = prop_owner.get("ctor_names")
                    if ctor_names:
                        expr_param_start.setdefault(after_sig + 1, []).append((set(ctor_names), set(), prop_end))
                if in_code_block() and not v_ext and v_name is not None:
                    v_pos = next((k for k in range(cur, after_name) if name(tokens[k][0]) == v_name), None)
                    if v_pos is not None:
                        decl_name_indices.add(v_pos)
                    defer_at = min(prop_end, total - 1)
                    deferred_local_at.setdefault(defer_at, set()).add(v_name)
                    has_explicit_type = after_name < after_sig and tokens[after_name][0] == ":"
                    out_vk = [None]
                    val_sigs, is_noncallable = _classify_value_binding(
                        (after_name + 1) if has_explicit_type else None,
                        after_sig if has_explicit_type else None,
                        (after_sig + 1) if (has_init and tokens[after_sig][0] == "=") else None,
                        prop_end if (has_init and tokens[after_sig][0] == "=") else None,
                        out_type_key=out_vk,
                    )
                    deferred_value_types_at.setdefault(defer_at, {})[v_name] = out_vk[0]
                    if val_sigs:
                        deferred_value_sigs_at.setdefault(defer_at, {}).setdefault(v_name, []).extend(val_sigs)
                    elif is_noncallable:
                        deferred_noncallable_at.setdefault(defer_at, set()).add(v_name)
        elif tok == "constructor" and index not in primary_ctor_tokens and brace_depth > 0 and (not delim_stack or delim_stack[-1] == "{") and cur_container["kind"] == "class" and not in_enum_entries_head and not in_active_expr() and _starts_declaration_at(tokens, index, min_index=current_stmt_boundary()):
            non_infix_clause_indices.add(index)
            if index + 1 < total and tokens[index + 1][0] == "(":
                close_p = skip_balanced(tokens, index + 1, "(", ")")
                c_names = register_param_defaults(index + 1, close_p)
                cur = close_p
                if cur < total and tokens[cur][0] == ":" and cur + 1 < total and tokens[cur + 1][0] in ("this", "super"):
                    call_p = cur + 2
                    if call_p < total and tokens[call_p][0] == "(":
                        end_call = skip_balanced(tokens, call_p, "(", ")")
                        if c_names:
                            expr_param_start.setdefault(call_p + 1, []).append((set(c_names), set(), end_call - 1))
                        cur = end_call
                if cur > index + 1:
                    self_rec_cut_at.setdefault(index + 1, []).append(cur)
                if cur < total and tokens[cur][0] == "{":
                    pending_brace_names.setdefault(cur, set()).update(c_names)
                    pending_brace_kind[cur] = "fun"
                else:
                    mark_stmt_end(cur)
        elif tok in VISIBILITY_MODIFIERS and brace_depth > 0 and (not delim_stack or delim_stack[-1] == "{") and container_entry()["kind"] == "class" and not in_active_expr():
            nxt = index + 1
            while nxt < total and (
                tokens[nxt][0] == "@"
                or (tokens[nxt][0] in DECLARATION_MODIFIERS and tokens[nxt][0] not in VISIBILITY_MODIFIERS and tokens[nxt][0] != "fun")
            ):
                nxt = skip_annotation(tokens, nxt) if tokens[nxt][0] == "@" else nxt + 1
            if nxt < total and tokens[nxt][0] == "constructor" and _starts_declaration_at(tokens, index, min_index=current_stmt_boundary()):
                non_infix_clause_indices.add(index)
        elif tok == "fun" and not (index + 1 < total and tokens[index + 1][0] == "interface"):
            fn_mods, _ = _preceding_modifier_scan(tokens, index, min_index=current_stmt_boundary())
            fn_mod_set = {tokens[m][0] for m in fn_mods}
            cur = index + 1
            fn_tp_cnt = 0
            fn_tp_names = ()
            fn_tp_bounds = []
            if cur < total and tokens[cur][0] == "<":
                fn_tp_names, _, fn_tp_bounds = _extract_type_param_decls(tokens, cur)
                fn_tp_cnt = len(fn_tp_names)
                cur = skip_balanced(tokens, cur, "<", ">")
            fn_rec_start = cur
            fn_name, fn_ext, cur = declared_member(tokens, cur)
            fn_rec_end = None
            if fn_ext:
                fn_rec_end = (cur - 2) if (fn_name is not None and cur >= fn_rec_start + 2 and tokens[cur - 2][0] == ".") else (cur if cur < total and tokens[cur][0] == "." else None)
            if in_code_block() and not fn_ext and fn_name is not None:
                container_entry()["names"].add(fn_name)
            if cur < total and tokens[cur][0] == ".":
                cur += 1
            p_names = set()
            p_value_sigs = {}
            p_value_types = {}
            p_noncallable = set()
            fn_mvar_env = None
            local_fun_sig_obj = None
            param_open_p = cur if cur < total and tokens[cur][0] == "(" else None
            if cur < total and tokens[cur][0] == "(":
                close_p = skip_balanced(tokens, cur, "(", ")")
                sig_tail_fn = _member_sig_tail(tokens, close_p)
                if fn_tp_names:
                    _collect_where_bounds(tokens, close_p, sig_tail_fn, fn_tp_names, fn_tp_bounds)
                    fn_mvar_env = _resolve_mvar_env(
                        tokens, (fn_tp_names, fn_tp_bounds, cur_container_names()),
                        all_types_set, pkg_parts, resolved_aliases, imported_aliases, alias_defs, project_types,
                        star_imports=source.star_imports,
                    )
                p_names = register_param_defaults(cur, close_p, out_value_sigs=p_value_sigs, out_noncallable=p_noncallable, out_value_types=p_value_types, extra_type_env=fn_mvar_env)
                if in_code_block() and fn_name is not None:
                    is_local_ext_inv = fn_ext and fn_name == "invoke" and "operator" in fn_mod_set
                    if True:
                        l_spans = []
                        l_specs = _extract_param_specs(tokens, cur + 1, close_p - 1, out_type_spans=l_spans)
                        l_sig = _build_sig(
                            tuple((pn, ds is not None, iv) for _, pn, ds, iv in l_specs),
                            type_param_count=fn_tp_cnt,
                            param_types=tuple(
                                _resolve_type_key(
                                    tokens, sp[0], sp[1], cur_container_names(), all_types_set, pkg_parts,
                                    resolved_aliases, imported_aliases=imported_aliases, _type_env=fn_mvar_env,
                                    alias_defs=alias_defs, project_types=project_types, star_imports=source.star_imports,
                                ) if sp is not None else None
                                for sp in l_spans
                            ),
                        )
                        l_fn_exps = []
                        l_fn_recs = []
                        for sp in l_spans:
                            if sp is not None:
                                ef, hrec = _function_type_expectation(
                                    tokens, sp[0], sp[1], cur_container_names(), all_types_set,
                                    pkg_parts, resolved_aliases, alias_defs=alias_defs,
                                    imported_aliases=imported_aliases, _type_env=fn_mvar_env,
                                    project_types=project_types, with_rec_flag=True, star_imports=source.star_imports,
                                )
                                l_fn_exps.append(ef)
                                l_fn_recs.append(hrec)
                            else:
                                l_fn_exps.append(None)
                                l_fn_recs.append(False)
                        l_sig["param_fn_expectations"] = tuple(l_fn_exps)
                        l_sig["param_fn_has_rec"] = tuple(l_fn_recs)
                        if "suspend" in fn_mod_set:
                            l_sig["_is_suspend"] = True
                        if fn_tp_names:
                            l_sig["_tp_names"] = fn_tp_names
                            if fn_mvar_env:
                                l_sig["_tp_mvars"] = tuple(fn_mvar_env.get(tn) for tn in fn_tp_names)
                        if not fn_ext:
                            local_fun_sig_obj = l_sig
                            container_entry().setdefault("local_fun_specs", {}).setdefault(fn_name, []).append(l_sig)
                        else:
                            l_rec_k = _resolve_type_key(
                                tokens, fn_rec_start, fn_rec_end, cur_container_names(), all_types_set,
                                pkg_parts, resolved_aliases, imported_aliases=imported_aliases,
                                _type_env=fn_mvar_env, alias_defs=alias_defs, project_types=project_types,
                                star_imports=source.star_imports,
                            ) if fn_rec_end is not None and fn_rec_start < fn_rec_end else None
                            if l_rec_k is not None:
                                l_sig["receiver_type"] = l_rec_k
                                local_fun_sig_obj = l_sig
                                scope_stack[-1].setdefault("local_ext_fun_specs", {}).setdefault(fn_name, []).append(l_sig)
                                if is_local_ext_inv:
                                    scope_stack[-1].setdefault("local_ext_invoke_sigs", []).append(l_sig)
                cur = close_p
            fn_rec_key = _resolve_type_key(
                tokens, fn_rec_start, fn_rec_end, cur_container_names(), all_types_set, pkg_parts,
                resolved_aliases, imported_aliases=imported_aliases, _type_env=fn_mvar_env,
                alias_defs=alias_defs, project_types=project_types, star_imports=source.star_imports,
            ) if fn_ext and fn_rec_end is not None and fn_rec_start < fn_rec_end else None
            sig_end = _member_sig_tail(tokens, cur)
            ret_end_slice = min(sig_end, skip_type(tokens, cur + 1)) if cur < sig_end and tokens[cur][0] == ":" else cur
            if local_fun_sig_obj is not None and cur < sig_end and tokens[cur][0] == ":":
                local_fun_sig_obj["return_type"] = _resolve_type_key(
                    tokens, cur + 1, ret_end_slice,
                    cur_container_names(), all_types_set, pkg_parts, resolved_aliases,
                    imported_aliases=imported_aliases, _type_env=fn_mvar_env,
                    alias_defs=alias_defs, project_types=project_types, star_imports=source.star_imports,
                )
            ret_exp_fn = (
                _function_type_expectation(
                    tokens, cur + 1, ret_end_slice,
                    cur_container_names(), all_types_set, pkg_parts, resolved_aliases, alias_defs=alias_defs,
                    imported_aliases=imported_aliases, project_types=project_types, star_imports=source.star_imports,
                )
                if cur < sig_end and tokens[cur][0] == ":"
                else None
            )
            ret_type_sig = (
                _function_type_sig(
                    tokens, cur + 1, ret_end_slice,
                    container_names=cur_container_names(), all_types_set=all_types_set,
                    package_parts=pkg_parts, typealiases=resolved_aliases, alias_defs=alias_defs,
                    imported_aliases=imported_aliases, project_types=project_types, star_imports=source.star_imports,
                )
                if cur < sig_end and tokens[cur][0] == ":"
                else None
            )
            if sig_end < total:
                if tokens[sig_end][0] == "{":
                    if p_names:
                        pending_brace_names.setdefault(sig_end, set()).update(p_names)
                    if p_value_sigs:
                        b_sigs = pending_brace_value_sigs.setdefault(sig_end, {})
                        for k_s, v_s in p_value_sigs.items():
                            b_sigs.setdefault(k_s, []).extend(v_s)
                    if p_value_types:
                        pending_brace_value_types.setdefault(sig_end, {}).update(p_value_types)
                    if p_noncallable:
                        pending_brace_noncallable.setdefault(sig_end, set()).update(p_noncallable)
                    if fn_rec_key is not None:
                        pending_brace_receivers[sig_end] = fn_rec_key
                        if fn_name is not None:
                            pending_brace_labels[sig_end] = fn_name
                    if ret_exp_fn is not None:
                        pending_brace_expected_fn[sig_end] = ret_exp_fn
                    if ret_type_sig is not None:
                        pending_brace_expected_ret_sig[sig_end] = ret_type_sig
                    pending_brace_kind[sig_end] = "fun"
                elif tokens[sig_end][0] == "=":
                    expr_end = skip_delegation(tokens, sig_end + 1, allow_trailing_brace=True)
                    mark_expr_span(sig_end + 1, expr_end)
                    if local_fun_sig_obj is not None and not (cur < sig_end and tokens[cur][0] == ":"):
                        l_ret_k = [None]
                        if fn_rec_key is not None:
                            scope_stack.append({
                                "kind": "expr_fun", "depth": brace_depth,
                                "implicit_receiver": fn_rec_key, "brace_label": fn_name,
                            })
                        try:
                            _classify_value_binding(
                                None, None, sig_end + 1, expr_end,
                                out_type_key=l_ret_k, extra_var_types=p_value_types, extra_type_env=fn_mvar_env,
                            )
                        finally:
                            if fn_rec_key is not None:
                                scope_stack.pop()
                        if l_ret_k[0] is not None:
                            local_fun_sig_obj["return_type"] = l_ret_k[0]
                    _push_expect(sig_end + 1, expr_end, ret_exp_fn)
                    if ret_exp_fn is not None:
                        assign_expected_fn_at[sig_end] = ret_exp_fn
                    _register_lambda_receiver_rhs(sig_end + 1, expr_end, ret_type_sig)
                    expr_fun_at[sig_end] = (p_names, expr_end, fn_rec_key, p_value_sigs, p_noncallable, p_value_types)
                    if fn_rec_key is not None and fn_name is not None:
                        expr_fun_labels[sig_end] = fn_name
                    mark_stmt_end(expr_end)
                else:
                    mark_stmt_end(sig_end)
            else:
                mark_stmt_end(sig_end)
        elif tok == "return":
            if not (index + 1 < total and tokens[index + 1][0] == "@" and _is_tight_at(tokens, index + 1)):
                ret_stmt_end = skip_delegation(tokens, index + 1, allow_trailing_brace=True)
                for entry in reversed(scope_stack):
                    if entry["kind"] == "fun":
                        _push_expect(index + 1, ret_stmt_end, entry.get("expected_return_fn"))
                        if entry.get("expected_return_sig") is not None:
                            _register_lambda_receiver_rhs(index + 1, ret_stmt_end, entry["expected_return_sig"])
                        break
        elif tok == "when" and index + 1 < total and tokens[index + 1][0] == "(":
            close_p = skip_balanced(tokens, index + 1, "(", ")")
            if close_p < total and tokens[close_p][0] == "{":
                pos = index + 2
                while pos < close_p - 1 and tokens[pos][0] == "@":
                    pos = skip_annotation(tokens, pos)
                if pos < close_p - 1 and tokens[pos][0] == "val":
                    v_name, v_ext, after_name = declared_member(tokens, pos + 1)
                    if not v_ext and v_name is not None:
                        v_pos = next((k for k in range(pos + 1, after_name) if name(tokens[k][0]) == v_name), None)
                        if v_pos is not None:
                            decl_name_indices.add(v_pos)
                        pending_brace_names.setdefault(close_p, set()).add(v_name)
        elif tok == "for" and index + 1 < total and tokens[index + 1][0] == "(":
            close_p = skip_balanced(tokens, index + 1, "(", ")")
            in_pos = index + 2
            p_dep = 0
            while in_pos < close_p - 1:
                if tokens[in_pos][0] == "(":
                    p_dep += 1
                elif tokens[in_pos][0] == ")" and p_dep > 0:
                    p_dep -= 1
                elif tokens[in_pos][0] == "in" and p_dep == 0:
                    break
                in_pos += 1
            for_names = extract_lambda_params(tokens, index + 1, in_pos)
            if for_names and close_p < total:
                if tokens[close_p][0] == "{":
                    pending_brace_names.setdefault(close_p, set()).update(for_names)
                else:
                    stmt_end = skip_statement(tokens, close_p)
                    expr_for_at[close_p] = (for_names, stmt_end)
        elif tok == "try" and index + 1 < total and tokens[index + 1][0] == "{":
            skip_try_body(tokens, index + 1, clause_indices=non_infix_clause_indices)
        elif tok == "where" and index + 2 < total and is_identifier(tokens[index + 1][0]) and tokens[index + 2][0] == ":":
            non_infix_clause_indices.add(index)
        elif tok == "catch" and index in non_infix_clause_indices and index + 1 < total and tokens[index + 1][0] == "(":
            close_p = skip_balanced(tokens, index + 1, "(", ")")
            c_names = extract_param_names(tokens, index + 2, close_p - 1)
            if c_names and close_p < total and tokens[close_p][0] == "{":
                pending_brace_names.setdefault(close_p, set()).update(c_names)

        if tok == "(":
            close_p = skip_balanced(tokens, index, "(", ")")
            paren_open_at_close[close_p - 1] = index
            if index >= type_zone_end:
                prev_i = index - 1
                if prev_i >= start and tokens[prev_i][0] == ">" and prev_i in type_args_start_by_end:
                    callee_i = type_args_start_by_end[prev_i] - 1
                else:
                    callee_i = prev_i
                base_callee_i = _unwrap_paren_callee(callee_i)
                prev_tok = tokens[base_callee_i][0] if base_callee_i >= start else ""
                is_grouping = (
                    (tokens[callee_i][0] if callee_i >= start else "") in ("", "(", "[", "{", "=", ",", ":", "?", "?:", "->", "else", "return", "throw", "!", "&&", "||", "+", "-", "*", "/", "%", "<", ">", "==", "!=", "<=", ">=")
                    or (callee_i >= start and tokens[callee_i][0] == ")" and _paren_prefix_token(tokens, callee_i) in ("if", "when"))
                )
                grouping_paren_stack.append(close_p if is_grouping else None)
                if is_grouping:
                    grouping_paren_ends.add(close_p - 1)
                if not is_grouping:
                    expect_stack.append({
                        "end": close_p, "base_depth": brace_depth, "transparent_depths": set(), "expected": None,
                    })
                    if (is_identifier(prev_tok) and prev_tok not in KOTLIN_HARD_KEYWORDS
                            and prev_tok not in ("if", "while", "for", "when", "catch", "constructor", "get", "set")
                            and base_callee_i not in decl_name_indices
                            and (base_callee_i == start or tokens[base_callee_i - 1][0] not in ("fun", "class", "interface", "constructor", ":"))):
                        trailing_probe = _skip_trailing_lambda_prefix(tokens, close_p)
                        trailing_b = trailing_probe if (trailing_probe < total and tokens[trailing_probe][0] == "{") else None
                        if base_callee_i == callee_i:
                            call_spec_here = _parse_call_site(
                                tokens, base_callee_i, allow_newline_parens=True,
                                resolve_type_fn=_resolve_in_scope, lookup_var_type_fn=_lookup_var_type,
                                common_super_fn=_common_super_key, infer_ctor_fn=_infer_ctor_range,
                                lookup_callable_ref_fn=_lookup_callable_ref_cands,
                                lookup_call_ret_fn=_lookup_call_ret,
                            )
                        else:
                            call_spec_here = _parse_call_site(
                                tokens, base_callee_i, allow_newline_parens=True,
                                explicit_parens=(index, close_p), explicit_brace=trailing_b,
                                resolve_type_fn=_resolve_in_scope, lookup_var_type_fn=_lookup_var_type,
                                common_super_fn=_common_super_key, infer_ctor_fn=_infer_ctor_range,
                                lookup_callable_ref_fn=_lookup_callable_ref_cands,
                                lookup_call_ret_fn=_lookup_call_ret,
                            )
                        act_recs = _active_receivers()
                        cand_sigs = _lookup_callee_sigs_at(base_callee_i, call_spec_here, act_recs)
                        if cand_sigs:
                            matched_sigs = _effective_matched_sigs(cand_sigs, call_spec_here, act_recs)
                            if matched_sigs:
                                arg_slices = _split_comma_slices(tokens, index + 1, close_p - 1)
                                for pos_idx, (arg_s, arg_e) in enumerate(arg_slices):
                                    arg_name = None
                                    val_s = arg_s
                                    if (arg_s + 1 < arg_e and is_identifier(tokens[arg_s][0])
                                            and tokens[arg_s][0] not in KOTLIN_HARD_KEYWORDS
                                            and tokens[arg_s + 1][0] == "="
                                            and (arg_s + 2 >= arg_e or tokens[arg_s + 2][0] != "=")):
                                        arg_name = name(tokens[arg_s][0])
                                        val_s = arg_s + 2
                                    exps = []
                                    all_have_fn = True
                                    for ms in matched_sigs:
                                        params_m = ms["params"]
                                        if arg_name is not None:
                                            slot_m = ms["name_to_idx"].get(arg_name)
                                        elif params_m and params_m[-1][2]:
                                            slot_m = min(pos_idx, len(params_m) - 1)
                                        else:
                                            slot_m = pos_idx if pos_idx < len(params_m) else None
                                        fn_exps = ms.get("param_fn_expectations", ())
                                        exp_i = fn_exps[slot_m] if (slot_m is not None and slot_m < len(fn_exps)) else None
                                        if exp_i is None:
                                            all_have_fn = False
                                            break
                                        fn_recs = ms.get("param_fn_has_rec", ())
                                        hr_i = fn_recs[slot_m] if (slot_m is not None and slot_m < len(fn_recs)) else False
                                        exps.append((exp_i, hr_i))
                                    if all_have_fn and exps:
                                        _push_expect(val_s, arg_e, exps[0][0] if (len(exps) == 1 and not exps[0][1]) else exps)
                                if trailing_b is not None:
                                    tr_exp = _trailing_param_expectation(matched_sigs)
                                    if tr_exp is not None:
                                        pending_brace_lambda_exp[trailing_b] = tr_exp
            else:
                grouping_paren_stack.append(None)
            delim_stack.append("(")
        elif tok == ")":
            if delim_stack and delim_stack[-1] == "(":
                delim_stack.pop()
                if grouping_paren_stack:
                    grouping_paren_stack.pop()
        elif tok == "[":
            expect_stack.append({
                "end": skip_balanced(tokens, index, "[", "]"), "base_depth": brace_depth, "transparent_depths": set(), "expected": None,
            })
            delim_stack.append("[")
        elif tok == "]":
            if delim_stack and delim_stack[-1] == "[":
                delim_stack.pop()
        elif tok == "{":
            pre_brace_depth = brace_depth
            is_transparent_brace = (
                (index > start and tokens[index - 1][0] in ("else", "try", "when"))
                or (
                    index > start and tokens[index - 1][0] == ")"
                    and paren_open_at_close.get(index - 1, -1) > start
                    and tokens[paren_open_at_close[index - 1] - 1][0] in ("if", "when", "catch")
                )
            )
            block_names = set(pending_brace_names.pop(index, ()))
            block_names.update(source.declarations.class_members.get(index, ()))
            kind = brace_owners.pop(index, None) or pending_brace_kind.pop(index, "block")
            entry_val_sigs = pending_brace_value_sigs.pop(index, {})
            entry_val_types = pending_brace_value_types.pop(index, {})
            entry_noncall = pending_brace_noncallable.pop(index, set())
            has_lambda_arrow = index in lambda_arrow_of_brace
            lambda_exp = pending_brace_lambda_exp.pop(index, None)
            is_standalone_trailing_call = False
            if lambda_exp is None and not is_transparent_brace and kind == "block" and not opens_when(tokens, index) and index >= type_zone_end:
                prev_b = index - 1
                while prev_b >= start:
                    p_ann = prefix_ann_ends.get(prev_b + 1)
                    if p_ann is not None:
                        prev_b = p_ann - 1
                        continue
                    if (tokens[prev_b][0] == "@" and prev_b in label_at_indices
                            and prev_b > start and is_identifier(tokens[prev_b - 1][0])):
                        prev_b -= 2
                        continue
                    break
                if prev_b >= start and (tokens[prev_b][0] == ")" or tokens[prev_b][2] == tokens[index][2]):
                    callee_b = (type_args_start_by_end[prev_b] - 1) if (tokens[prev_b][0] == ">" and prev_b in type_args_start_by_end) else prev_b
                    base_callee_b = _unwrap_paren_callee(callee_b)
                    b_tok = tokens[base_callee_b][0] if base_callee_b >= start else ""
                    if (is_identifier(b_tok) and b_tok not in KOTLIN_HARD_KEYWORDS
                            and b_tok not in ("if", "else", "while", "for", "when", "try", "catch", "finally", "do", "class", "interface", "object", "enum", "fun", "val", "var", "init", "constructor", "return", "throw", "get", "set")
                            and base_callee_b not in decl_name_indices
                            and (base_callee_b == start or tokens[base_callee_b - 1][0] not in ("fun", "class", "interface", "constructor", ":"))
                            and not (callee_b < prev_b and tokens[prev_b][0] == ")" and _paren_prefix_token(tokens, prev_b) in ("if", "when"))):
                        is_standalone_trailing_call = True
                        call_spec_b = _parse_call_site(
                            tokens, base_callee_b, allow_newline_parens=True, explicit_brace=index,
                            resolve_type_fn=_resolve_in_scope, lookup_var_type_fn=_lookup_var_type,
                            common_super_fn=_common_super_key, infer_ctor_fn=_infer_ctor_range,
                            lookup_callable_ref_fn=_lookup_callable_ref_cands,
                            lookup_call_ret_fn=_lookup_call_ret,
                        )
                        act_recs_b = _active_receivers()
                        cand_b = _lookup_callee_sigs_at(base_callee_b, call_spec_b, act_recs_b)
                        if cand_b:
                            m_b = _effective_matched_sigs(cand_b, call_spec_b, act_recs_b)
                            if m_b:
                                lambda_exp = _trailing_param_expectation(m_b)
            if (lambda_exp is None and not is_standalone_trailing_call
                    and not is_transparent_brace and kind == "block"
                    and not opens_when(tokens, index) and expect_stack):
                top_e = expect_stack[-1]
                if top_e["expected"] is not None and (pre_brace_depth == top_e["base_depth"] or pre_brace_depth in top_e["transparent_depths"]):
                    lambda_exp = top_e["expected"]
            lambda_rec_from_exp = None
            if has_lambda_arrow:
                arrow_idx, p_decl_list = lambda_arrow_of_brace.pop(index)
                raw_exps, raw_recs = _unpack_lambda_expectations(lambda_exp)
                cand_pairs = [
                    (ep, hr) for ep, hr in zip(raw_exps, raw_recs)
                    if (len(ep[0]) - (1 if hr else 0)) == len(p_decl_list)
                ]
                ann_ptypes = [
                    _resolve_in_scope(p_tspan[0], p_tspan[1]) if p_tspan is not None else None
                    for _, p_tspan in p_decl_list
                ]
                if len(cand_pairs) > 1 and any(pt is not None for pt in ann_ptypes):
                    narrowed = [
                        (ep, hr) for ep, hr in cand_pairs
                        if all(
                            ann_ptypes[i] is None
                            or (_type_compatible(ann_ptypes[i], ep[0][(1 if hr else 0) + i], **match_kw)
                                and _type_compatible(ep[0][(1 if hr else 0) + i], ann_ptypes[i], **match_kw))
                            for i in range(len(p_decl_list))
                        )
                    ]
                    if narrowed:
                        cand_pairs = narrowed
                exp_list = [ep[0][(1 if hr else 0):] for ep, hr in cand_pairs]
                if cand_pairs and all(hr and len(ep[0]) >= 1 and ep[0][0] is not None for ep, hr in cand_pairs):
                    rec0 = cand_pairs[0][0][0][0]
                    if all(ep[0][0] == rec0 for ep, _ in cand_pairs):
                        lambda_rec_from_exp = rec0
                for pi, (p_name, p_tspan) in enumerate(p_decl_list):
                    pv_sigs, pv_noncall = None, False
                    if p_tspan is not None:
                        pv_tk = ann_ptypes[pi]
                        pv_sigs, pv_noncall = _classify_value_binding(p_tspan[0], p_tspan[1])
                        if pv_tk is not None:
                            lambda_value_types_at_arrow.setdefault(arrow_idx, {})[p_name] = pv_tk
                    elif exp_list and all(pi < len(ep_ps) and ep_ps[pi] is not None for ep_ps in exp_list):
                        first_pk = exp_list[0][pi]
                        if all(ep_ps[pi] == first_pk for ep_ps in exp_list):
                            pv_sigs, pv_noncall = _classify_type_key_binding(first_pk)
                            lambda_value_types_at_arrow.setdefault(arrow_idx, {})[p_name] = first_pk
                    if pv_sigs:
                        lambda_value_sigs_at_arrow.setdefault(arrow_idx, {}).setdefault(p_name, []).extend(pv_sigs)
                    elif pv_noncall:
                        lambda_noncallable_at_arrow.setdefault(arrow_idx, set()).add(p_name)
            elif not is_transparent_brace and kind == "block" and not opens_when(tokens, index) and lambda_exp is not None:
                raw_exps, raw_recs = _unpack_lambda_expectations(lambda_exp)
                cand_it_pairs = [(ep, hr) for ep, hr in zip(raw_exps, raw_recs) if (len(ep[0]) - (1 if hr else 0)) == 1]
                if cand_it_pairs:
                    it_p0 = cand_it_pairs[0][0][0][1 if cand_it_pairs[0][1] else 0]
                    if it_p0 is not None and all(ep[0][1 if hr else 0] == it_p0 for ep, hr in cand_it_pairs):
                        it_sigs, it_noncall = _classify_type_key_binding(it_p0)
                        block_names.add("it")
                        entry_val_types["it"] = it_p0
                        if it_sigs:
                            entry_val_sigs.setdefault("it", []).extend(it_sigs)
                        elif it_noncall:
                            entry_noncall.add("it")
                    if all(hr and len(ep[0]) >= 1 and ep[0][0] is not None for ep, hr in cand_it_pairs):
                        rec0 = cand_it_pairs[0][0][0][0]
                        if all(ep[0][0] == rec0 for ep, _ in cand_it_pairs):
                            lambda_rec_from_exp = rec0
            brace_depth += 1
            if is_transparent_brace and expect_stack:
                expect_stack[-1]["transparent_depths"].add(brace_depth)
            delim_stack.append("{")
            stmt_boundary_by_depth[brace_depth] = index + 1
            entry = {
                "kind": kind,
                "depth": brace_depth,
                "brace_index": index,
                "names": block_names,
                "local_value_sigs": entry_val_sigs,
                "local_value_types_map": entry_val_types,
                "noncallable_names": entry_noncall,
                "implicit_receiver": pending_brace_receivers.pop(index, None) or lambda_rec_from_exp,
                "brace_label": pending_brace_labels.pop(index, None) or (name(tokens[index - 2][0]) if index >= start + 2 and tokens[index - 1][0] == "@" and is_identifier(tokens[index - 2][0]) else None),
                "expected_return_fn": pending_brace_expected_fn.pop(index, None),
                "expected_return_sig": pending_brace_expected_ret_sig.pop(index, None),
                "own_name": source.declarations.class_own_names.get(index),
                "own_canonical": source.declarations.class_canonical_names.get(index),
                "own_has_supers": index in source.declarations.types_with_supertypes,
                "self_call_sigs": list(source.declarations.self_call_sigs.get(index, ())),
                "self_ctor_sigs": list(source.declarations.self_ctor_sigs.get(index, ())),
                "has_companion": index in source.declarations.has_companion,
                "non_type_names": set(source.declarations.non_type_members.get(index, ())),
                "member_fun_specs": dict(source.declarations.member_fun_specs.get(index, ())),
                "value_member_names": set(source.declarations.value_member_names.get(index, ())),
                "value_member_types": dict(source.declarations.value_member_types.get(index, ())),
                "value_member_has_rec": set(source.declarations.value_member_has_rec.get(index, ())),
                "nested_classifiers": set(source.declarations.nested_classifiers.get(index, ())),
                "nested_ctor_meta": dict(source.declarations.nested_ctor_meta.get(index, ())),
                "static_ctor_meta": dict(source.declarations.static_ctor_meta.get(index, ())),
                "types": set(source.declarations.class_types.get(index, ())),
                "static_value_names": set(source.declarations.static_value_names.get(index, ())),
                "static_value_types_map": dict(source.declarations.static_value_types_map.get(index, ())),
                "static_fun_specs": dict(source.declarations.static_fun_specs.get(index, ())),
                "static_types": set(source.declarations.static_types.get(index, ())),
                "static_ctor_arities": dict(source.declarations.static_ctor_arities.get(index, ())),
                "static_pure_ctor_names": set(source.declarations.static_pure_ctor_names.get(index, ())),
                "static_value_types": set(source.declarations.static_value_types.get(index, ())),
                "nested_ctor_arities": dict(source.declarations.nested_ctor_arities.get(index, ())),
                "nested_value_invoke_arities": dict(source.declarations.nested_value_invoke_arities.get(index, ())),
            }
            if index in static_boundary_braces:
                static_boundary_braces.discard(index)
                entry["cuts_outer_receiver"] = True
            if index in enum_braces:
                enum_braces.discard(index)
                entry["in_enum_entries"] = True
                entry["expect_enum_entry"] = True
                entry["enum_ann_end"] = -1
                entry["enum_entries"] = set(source.declarations.enum_entries.get(index, ()))
                entry["enum_invoke_arities"] = list(source.declarations.invoke_arities.get(index, ()))
            if index in ctor_params_by_brace:
                entry["ctor_names"] = ctor_params_by_brace.pop(index)
            scope_stack.append(entry)
            continue
        elif tok == "}":
            while len(scope_stack) > 1 and scope_stack[-1]["depth"] >= brace_depth and scope_stack[-1]["kind"] in ("expr_param", "expr_fun", "expr_for"):
                scope_stack.pop()
            if len(scope_stack) > 1 and scope_stack[-1]["depth"] == brace_depth and scope_stack[-1]["kind"] in CONTAINER_SCOPE_KINDS:
                scope_stack.pop()
            for e_item in expect_stack:
                e_item["transparent_depths"].discard(brace_depth)
            while expect_stack and expect_stack[-1]["base_depth"] >= brace_depth:
                expect_stack.pop()
            stmt_boundary_by_depth.pop(brace_depth, None)
            expr_end_by_depth.pop(brace_depth, None)
            if brace_depth > 0:
                brace_depth -= 1
            stmt_boundary_by_depth[brace_depth] = max(current_stmt_boundary(), index + 1)
            while delim_stack and delim_stack[-1] != "{":
                delim_stack.pop()
            if delim_stack and delim_stack[-1] == "{":
                delim_stack.pop()
            continue
        elif tok == ";":
            stmt_boundary_by_depth[brace_depth] = max(current_stmt_boundary(), index + 1)

        if index in restore_type_zone_at:
            type_zone_end = max(type_zone_end, restore_type_zone_at.pop(index))
        if index in ann_type_end_at:
            type_zone_end = max(type_zone_end, ann_type_end_at.pop(index))
        if index in suspend_type_zone_at:
            end_s = suspend_type_zone_at.pop(index)
            if index < type_zone_end:
                restore_type_zone_at[end_s] = max(restore_type_zone_at.get(end_s, -1), type_zone_end)
                type_zone_end = -1
        in_paren_or_bracket = bool(delim_stack and delim_stack[-1] in ("(", "["))
        if tok == "super" and index + 1 < total and tokens[index + 1][0] == "<":
            super_type_ends.add(skip_balanced(tokens, index + 1, "<", ">"))
        if (index > start and is_identifier(tok) and tok not in KOTLIN_HARD_KEYWORDS
                and index not in prefix_ann_ends):
            prev_idx = index - 1
            prev_tok = tokens[prev_idx][0]
            if index in delegation_by_indices:
                infix_call_indices.add(index)
            elif (
                index not in non_infix_clause_indices
                and not is_non_infix_in_scope(index)
                and (in_paren_or_bracket or tokens[prev_idx][2] == tokens[index][2])
            ):
                is_jump_lbl = (
                    prev_idx >= 2 and tokens[prev_idx - 1][0] == "@"
                    and _is_tight_at(tokens, prev_idx - 1)
                    and tokens[prev_idx - 2][0] in ("return", "break", "continue")
                )
                is_postfix_op = (
                    (prev_tok == "!" and prev_idx >= 1 and tokens[prev_idx - 1][0] == "!" and _is_tight_op(tokens, prev_idx))
                    or (
                        prev_tok in ("+", "-") and prev_idx >= 2
                        and tokens[prev_idx - 1][0] == prev_tok and _is_tight_op(tokens, prev_idx)
                        and (in_paren_or_bracket or tokens[prev_idx - 2][2] == tokens[prev_idx - 1][2])
                        and (
                            tokens[prev_idx - 2][0] == "]"
                            or (tokens[prev_idx - 2][0] == ")" and _paren_prefix_token(tokens, prev_idx - 2) not in ("if", "while", "for", "when"))
                            or (
                                is_identifier(tokens[prev_idx - 2][0])
                                and tokens[prev_idx - 2][0] not in KOTLIN_HARD_KEYWORDS
                                and (prev_idx - 2) not in infix_call_indices
                            )
                        )
                    )
                )
                if (
                    prev_tok == "<literal>" or prev_tok[0].isdigit()
                    or prev_tok in ("true", "false", "null", "this", "super", "]", "}")
                    or is_postfix_op
                    or (prev_tok == ")" and _paren_prefix_token(tokens, prev_idx) not in ("if", "while", "for", "when"))
                    or (
                        is_identifier(prev_tok) and prev_tok not in KOTLIN_HARD_KEYWORDS
                        and not visibility_mod_at(prev_idx)
                        and prev_idx not in non_infix_clause_indices
                        and prev_idx not in infix_call_indices
                        and not is_jump_lbl
                    )
                ):
                    infix_call_indices.add(index)
        if tok == "@":
            classify_at(index)
        if index + 1 < total and tokens[index + 1][0] == "@":
            classify_at(index + 1)
        if tok == "@" and index not in label_at_indices:
            was_in_type_zone = index < type_zone_end
            pos = index + 1
            if pos + 1 < total and tokens[pos][0] in USE_SITE_TARGETS and tokens[pos + 1][0] == ":":
                pos += 2
            if pos < total and tokens[pos][0] == "[":
                end_b = skip_balanced(tokens, pos, "[", "]")
                k = pos + 1
                at_item_start = True
                while k < end_b - 1:
                    tk = tokens[k][0]
                    if tk == "<":
                        k = skip_balanced(tokens, k, "<", ">")
                        at_item_start = False
                        continue
                    if tk == "(":
                        end_p = skip_balanced(tokens, k, "(", ")")
                        if was_in_type_zone:
                            suspend_type_zone_at[k] = end_p
                        k = end_p
                        at_item_start = True
                        continue
                    if at_item_start:
                        if k + 1 < end_b - 1 and tk in USE_SITE_TARGETS and tokens[k + 1][0] == ":":
                            k += 2
                        if k < end_b - 1 and is_identifier(tokens[k][0]):
                            name_start = k
                            k += 1
                            while k + 1 < end_b - 1 and tokens[k][0] == "." and is_identifier(tokens[k + 1][0]):
                                k += 2
                            ann_type_end_at[name_start] = max(ann_type_end_at.get(name_start, -1), k)
                            at_item_start = k < end_b - 1 and tokens[k][0] not in ("<", "(")
                            continue
                    k += 1
            else:
                if pos < total and is_identifier(tokens[pos][0]):
                    pos += 1
                    while pos + 1 < total and tokens[pos][0] == "." and is_identifier(tokens[pos + 1][0]):
                        pos += 2
                    type_zone_end = max(type_zone_end, pos)
                    if pos < total and tokens[pos][0] == "<":
                        pos = skip_balanced(tokens, pos, "<", ">")
                    if was_in_type_zone and pos < total and tokens[pos][0] == "(":
                        end_p = skip_balanced(tokens, pos, "(", ")")
                        if not _parens_hold_function_type(tokens, pos, end_p):
                            suspend_type_zone_at[pos] = end_p

        if tok == "=" and index in typealias_eq_end:
            type_zone_end = max(type_zone_end, typealias_eq_end.pop(index))
        elif tok == ":" and (index == 0 or tokens[index - 1][0] not in (":", "?")):
            type_zone_end = max(type_zone_end, skip_type(tokens, index + 1))
        elif tok == "is" or (tok == "as" and not (index + 1 < total and tokens[index + 1][0] == "?")):
            type_zone_end = max(type_zone_end, skip_type(tokens, index + 1))
        elif tok == "as" and index + 1 < total and tokens[index + 1][0] == "?":
            type_zone_end = max(type_zone_end, skip_type(tokens, index + 2))
        elif tok == "<" and index > 0:
            prev_tok = tokens[index - 1][0]
            if (is_identifier(prev_tok) and prev_tok not in ("if", "while", "when", "return", "throw", "in", "is", "as")) or prev_tok in (")", "]"):
                end_gt = find_type_args_end(tokens, index)
                if end_gt is not None:
                    type_args_start_by_end[end_gt - 1] = index
                    type_zone_end = max(type_zone_end, end_gt)
                    if (end_gt + 1 < total and tokens[end_gt][0] == ":" and tokens[end_gt + 1][0] == ":"
                            and end_gt not in prefix_ann_ends
                            and (in_paren_or_bracket or tokens[end_gt - 1][2] == tokens[end_gt][2])):
                        type_arg_callable_ends.add(end_gt)

        if tok in KOTLIN_HARD_KEYWORDS:
            continue
        simple = name(tok)
        before = tokens[index - 1][0]
        earlier = tokens[index - 2][0]
        type_only = (
            index < type_zone_end
            or (before == ":" and earlier not in (":", "?"))
            or before in ("is", "as")
            or (earlier == "as" and before == "?")
        )
        after = tokens[index + 1][0] if index + 1 < total else ""
        later = tokens[index + 2][0] if index + 2 < total else ""
        is_callable_ref = not type_only and before == ":" and earlier == ":"
        is_class_literal = (
            not type_only
            and after == ":" and later == ":"
            and not is_callable_ref
            and index + 3 < total and tokens[index + 3][0] == "class"
        )
        can_be_direct_ref = not type_only and index not in infix_call_indices and not is_callable_ref
        call_spec = _parse_call_site(
            tokens, index, allow_newline_parens=in_paren_or_bracket,
            resolve_type_fn=_resolve_in_scope, lookup_var_type_fn=_lookup_var_type,
            common_super_fn=_common_super_key, infer_ctor_fn=_infer_ctor_range,
            lookup_callable_ref_fn=_lookup_callable_ref_cands,
            lookup_call_ret_fn=_lookup_call_ret,
        ) if (can_be_direct_ref and not is_class_literal) else None
        after_gt = find_type_args_end(tokens, index + 1) if after == "<" else None
        enum_value = (
            can_be_direct_ref
            and call_spec is None
            and after_gt is None
        )
        expected_ref_fn = _cur_expected_fn_context(index) if is_callable_ref else None
        if simple not in candidates or is_shadowed(
            simple, type_only=type_only, enum_value=enum_value, call_spec=call_spec,
            is_class_literal=is_class_literal, is_callable_ref=is_callable_ref,
            expected_ref_fn=expected_ref_fn,
        ):
            continue
        if index in non_infix_clause_indices or visibility_mod_at(index):
            continue
        if index in decl_name_indices or index in delegation_by_indices or (after == ":" and later != ":") or declared_in_for(tokens, index):
            continue
        member = before == "." and earlier != "."  # 成员访问；1..debugFlag 的区间运算符是两个点，不算
        if member or (after == "@" and (index + 1) in label_at_indices):
            continue
        if before in ("(", ",") and after == "=" and later != "=":
            continue  # 命名实参 foo(name = …)；foo(name == …) 是比较，仍算引用
        if before == "@" and _is_tight_at(tokens, index - 1) and earlier in ("return", "break", "continue", "this", "super"):
            continue  # return@name、break@name、this@name
        if before == "@" and _is_tight_at(tokens, index - 1) and (index - 1) in super_type_ends:
            continue  # super<Type>@name
        if before == ":" and earlier == ":":
            pos = index - 2
            while pos in prefix_ann_ends:
                pos = prefix_ann_ends[pos]
            bound_idx = pos - 1
            bound = tokens[bound_idx][0] if bound_idx >= 0 else ""
            if pos >= 3 and tokens[pos - 2][0] == "@" and _is_tight_at(tokens, pos - 2) and tokens[pos - 3][0] in ("return", "break", "continue"):
                bound = tokens[pos - 3][0]
            elif bound_idx >= 0 and (not delim_stack or delim_stack[-1] == "{") and tokens[bound_idx][2] != tokens[pos][2]:
                bound = ""  # 语句级换行后的 :: 为独立未绑定引用（如 return@lbl x\n::debugProbe），不绑定前一行表达式
            elif bound == ")":
                head = _paren_prefix_token(tokens, bound_idx)
                if head in ("if", "while", "for", "when"):
                    bound = head
            if (is_identifier(bound) and bound not in UNBOUND_CALLABLE_PRECEDING and bound_idx not in infix_call_indices) or bound in (")", "]") or pos in type_arg_callable_ends:
                continue  # X::name 绑定的是接收者的成员，不是顶层符号
        found.append((tokens[index][1], max(candidates[simple], key=len)))
    return found


def _qualify_declared_key(key, pkg_prefix, local_types):
    if key is None or not pkg_prefix:
        return key
    kind, val, nullable = key
    if kind == "mvar":
        tp_n, bounds_tuple = val
        return ("mvar", (tp_n, tuple(_qualify_declared_key(bk, pkg_prefix, local_types) for bk in bounds_tuple)), nullable)
    if kind in ("captured_out", "captured_in"):
        return _wrap_captured_key(kind, _qualify_declared_key(val, pkg_prefix, local_types), nullable)
    if kind == "intersection":
        return ("intersection", tuple(_qualify_declared_key(bk, pkg_prefix, local_types) for bk in val), nullable)
    if kind == "declared":
        base, args = _declared_split(val)
        q_base = f"{pkg_prefix}.{base}" if base in local_types else base
        if args:
            q_args = tuple(
                ("*", None) if p == "*" else (p, _qualify_declared_key(ak, pkg_prefix, local_types))
                for p, ak in args
            )
            return ("declared", (q_base, q_args), nullable)
        return ("declared", q_base, nullable)
    if kind in ("fn", "suspend_fn") and isinstance(val, tuple) and len(val) == 2 and isinstance(val[0], tuple):
        p_keys, r_key = val
        return (
            kind,
            (
                tuple(_qualify_declared_key(pk, pkg_prefix, local_types) for pk in p_keys),
                _qualify_declared_key(r_key, pkg_prefix, local_types),
            ),
            nullable,
        )
    if kind == "ext" and val:
        base, args = _ext_split(val)
        if args:
            q_args = tuple(
                ("*", None) if p == "*" else (p, _qualify_declared_key(ak, pkg_prefix, local_types))
                for p, ak in args
            )
            return ("ext", (base, "<", q_args), nullable)
    return key


def _qualify_sig(sig, pkg, local_ts):
    q_sig = dict(sig)
    q_sig["_src_sig_id"] = id(sig)
    if "param_types" in q_sig:
        q_sig["param_types"] = tuple(_qualify_declared_key(pt, pkg, local_ts) for pt in q_sig["param_types"])
    if "return_type" in q_sig:
        q_sig["return_type"] = _qualify_declared_key(q_sig["return_type"], pkg, local_ts)
    if "receiver_type" in q_sig:
        q_sig["receiver_type"] = _qualify_declared_key(q_sig["receiver_type"], pkg, local_ts)
    if "param_fn_expectations" in q_sig:
        q_sig["param_fn_expectations"] = tuple(
            (
                tuple(_qualify_declared_key(pk, pkg, local_ts) for pk in exp[0]),
                _qualify_declared_key(exp[1], pkg, local_ts),
                *(exp[2:] if len(exp) >= 3 else ()),
            ) if exp is not None else None
            for exp in q_sig["param_fn_expectations"]
        )
    if "_tp_mvars" in q_sig:
        q_sig["_tp_mvars"] = tuple(_qualify_declared_key(mv, pkg, local_ts) for mv in q_sig["_tp_mvars"])
    if q_sig.get("without_receiver_sig") is not None:
        q_sig["without_receiver_sig"] = _qualify_sig(q_sig["without_receiver_sig"], pkg, local_ts)
    return q_sig


def _cyclic_nodes(edges):
    """Iterative Tarjan SCC: returns every node lying on a self-loop or cycle of length >= 2."""
    index_ctr = 0
    indices = {}
    lowlink = {}
    on_stack = set()
    scc_stack = []
    cyclic = set()
    for start_n in edges:
        if start_n in indices:
            continue
        dfs_stack = [(start_n, iter(edges.get(start_n, ())), True)]
        while dfs_stack:
            node, it, entering = dfs_stack[-1]
            if entering:
                indices[node] = lowlink[node] = index_ctr
                index_ctr += 1
                scc_stack.append(node)
                on_stack.add(node)
                dfs_stack[-1] = (node, it, False)
            try:
                nxt = next(it)
            except StopIteration:
                dfs_stack.pop()
                if dfs_stack:
                    parent = dfs_stack[-1][0]
                    if lowlink[node] < lowlink[parent]:
                        lowlink[parent] = lowlink[node]
                if lowlink[node] == indices[node]:
                    comp = []
                    while True:
                        w = scc_stack.pop()
                        on_stack.discard(w)
                        comp.append(w)
                        if w == node:
                            break
                    if len(comp) > 1 or node in edges.get(node, ()):
                        cyclic.update(comp)
                continue
            if nxt not in indices:
                dfs_stack.append((nxt, iter(edges.get(nxt, ())), True))
            elif nxt in on_stack:
                if indices[nxt] < lowlink[node]:
                    lowlink[node] = indices[nxt]
    return cyclic


def _build_project_types(analyzed):
    all_declared = set()
    type_variances = {}
    type_kinds = {}
    type_param_names = {}
    functional_interfaces = set()
    object_names = set()
    project_alias_defs = {}
    for source in analyzed:
        if source.source_set == DEBUG_SOURCE_SET:
            continue
        d = source.declarations
        pkg = source.package
        pkg_parts = tuple(pkg.split(".")) if pkg else ()
        local_ts = d.all_types_set
        for t in local_ts:
            all_declared.add(f"{pkg}.{t}")
        for k, v in d.type_variances.items():
            type_variances[f"{pkg}.{k}"] = v
        for k, tknd in d.type_kinds.items():
            type_kinds[f"{pkg}.{k}"] = tknd
        for k, pn in d.type_param_names.items():
            type_param_names[f"{pkg}.{k}"] = pn
        for fi in d.functional_interfaces:
            functional_interfaces.add(f"{pkg}.{fi}")
        for ob in d.object_names:
            if ob not in d.private_class_canons:
                object_names.add(f"{pkg}.{ob}")
        for ta_name, (ta_s, ta_e, ta_cnames, ta_params) in d.alias_defs.items():
            project_alias_defs[f"{pkg}.{ta_name}"] = (
                source.tokens, ta_s, ta_e, ta_cnames, ta_params,
                local_ts, pkg_parts, d.imported_aliases, d.resolved_aliases,
                tuple(sorted(source.star_imports)),
            )
    ctor_sigs = {}
    companion_invoke_canons = set()
    for source in analyzed:
        if source.source_set != DEBUG_SOURCE_SET:
            pkg = source.package
            for cc in source.declarations.companion_invoke_canons:
                companion_invoke_canons.add(f"{pkg}.{cc}")
    companion_invoke_sigs = {}
    type_supers = {}
    type_param_bounds = {}
    prod_top_fun_sigs = {}
    member_fun_sigs = {}
    value_member_sigs_types = {}
    value_member_slots = {}
    value_member_has_rec = {}
    protected_value_members = {}
    static_fun_sigs = {}
    static_value_types = {}
    static_value_slots = {}
    prod_top_value_types = {}
    prod_top_value_slots = {}
    prod_top_value_names = set()
    ext_fun_sigs = {}
    member_ext_fun_sigs = {}
    invoke_sigs = {}
    protected_invoke_sigs = {}
    def _refresh_re_pass_dicts():
        for m in (
            ctor_sigs, type_supers, type_param_bounds,
            companion_invoke_sigs, prod_top_fun_sigs, member_fun_sigs, value_member_sigs_types,
            value_member_slots, value_member_has_rec, protected_value_members, static_fun_sigs,
            static_value_types, static_value_slots, prod_top_value_types, prod_top_value_slots,
            prod_top_value_names, ext_fun_sigs, member_ext_fun_sigs, invoke_sigs, protected_invoke_sigs,
        ):
            m.clear()
        for source in analyzed:
            if source.source_set == DEBUG_SOURCE_SET:
                continue
            d = source.declarations
            pkg = source.package
            local_ts = d.all_types_set
            for parent_b, cmap in d.nested_ctor_arities.items():
                for cls_name, c_list in cmap.items():
                    meta = d.nested_ctor_meta.get(parent_b, {}).get(cls_name)
                    rel_c = meta[0] if meta else (
                        cls_name if parent_b == -1 else (
                            f"{d.class_canonical_names[parent_b]}.{cls_name}"
                            if parent_b in d.class_canonical_names else None
                        )
                    )
                    if not rel_c:
                        continue
                    parts_c = rel_c.split(".")
                    if any(".".join(parts_c[:k]) in d.private_class_canons for k in range(1, len(parts_c) + 1)):
                        continue
                    ctor_sigs[f"{pkg}.{rel_c}"] = [_qualify_sig(sig, pkg, local_ts) for sig in c_list]
            for k, sups in d.type_supers.items():
                type_supers[f"{pkg}.{k}"] = [_qualify_declared_key(s, pkg, local_ts) for s in sups]
            for k, bs in d.type_param_bounds.items():
                type_param_bounds[f"{pkg}.{k}"] = tuple(_qualify_declared_key(b, pkg, local_ts) for b in bs)
            for hc, cs_list in d.companion_invoke_sigs.items():
                pub_cs = [_qualify_sig(s, pkg, local_ts) for s in cs_list if not s.get("_is_private")]
                if pub_cs:
                    companion_invoke_sigs[f"{pkg}.{hc}"] = pub_cs
            for fname, flist in d.top_fun_sigs.items():
                for s in flist:
                    if not s.get("_is_private"):
                        prod_top_fun_sigs.setdefault(f"{pkg}.{fname}" if pkg else fname, []).append(
                            _qualify_sig(s, pkg, local_ts)
                        )
            for b_idx, m_dict in d.member_fun_specs.items():
                rel_c = d.class_canonical_names.get(b_idx)
                if not rel_c:
                    continue
                member_fun_sigs[f"{pkg}.{rel_c}"] = {
                    mn: [_qualify_sig(sig, pkg, local_ts) for sig in ml if not sig.get("_is_private")]
                    for mn, ml in m_dict.items()
                }
            priv_top_vs_all = d.private_value_members.get(-1, ())
            for vn in d.value_member_names.get(-1, ()):
                if vn not in priv_top_vs_all:
                    prod_top_value_names.add(f"{pkg}.{vn}" if pkg else vn)
            val_dict_id = id(d.value_member_types)
            for b_idx, vm_dict in d.value_member_types.items():
                if b_idx == -1:
                    for vn, vt in vm_dict.items():
                        if vn not in priv_top_vs_all:
                            fq_v = f"{pkg}.{vn}" if pkg else vn
                            prod_top_value_types[fq_v] = _qualify_declared_key(vt, pkg, local_ts)
                            prod_top_value_slots[fq_v] = ("val", val_dict_id, -1, vn)
                    continue
                rel_c = d.class_canonical_names.get(b_idx)
                if not rel_c:
                    continue
                priv_vs = d.private_value_members.get(b_idx, ())
                prot_vs = d.protected_value_members.get(b_idx, ())
                fq_cls = f"{pkg}.{rel_c}"
                value_member_sigs_types[fq_cls] = {
                    vn: _qualify_declared_key(vt, pkg, local_ts)
                    for vn, vt in vm_dict.items()
                    if vn not in priv_vs
                }
                value_member_slots[fq_cls] = {
                    vn: ("val", val_dict_id, b_idx, vn)
                    for vn in vm_dict
                    if vn not in priv_vs
                }
                if prot_vs:
                    protected_value_members[fq_cls] = set(prot_vs)
                if b_idx in d.value_member_has_rec:
                    value_member_has_rec[fq_cls] = set(d.value_member_has_rec[b_idx])
            sval_dict_id = id(d.static_value_types_map)
            for b_idx, s_dict in d.static_fun_specs.items():
                if b_idx in d.host_private_companions:
                    continue
                rel_c = d.class_canonical_names.get(b_idx)
                if not rel_c:
                    continue
                static_fun_sigs[f"{pkg}.{rel_c}"] = {
                    sn: [_qualify_sig(sig, pkg, local_ts) for sig in sl if not sig.get("_is_private")]
                    for sn, sl in s_dict.items()
                }
            for b_idx, sv_dict in d.static_value_types_map.items():
                if b_idx in d.host_private_companions:
                    continue
                rel_c = d.class_canonical_names.get(b_idx)
                if not rel_c:
                    continue
                fq_cls = f"{pkg}.{rel_c}"
                static_value_types[fq_cls] = {
                    vn: _qualify_declared_key(vt, pkg, local_ts)
                    for vn, vt in sv_dict.items()
                }
                static_value_slots[fq_cls] = {
                    vn: ("sval", sval_dict_id, b_idx, vn)
                    for vn in sv_dict
                }
            for owner_b, fn_map in d.ext_fun_specs.items():
                if owner_b == -1:
                    for fn_e, flist_e in fn_map.items():
                        pub_es = [_qualify_sig(es, pkg, local_ts) for es in flist_e if not es.get("_is_private") and not es.get("_is_protected")]
                        if pub_es:
                            ext_fun_sigs.setdefault(pkg, {}).setdefault(fn_e, []).extend(pub_es)
                else:
                    rel_c = d.class_canonical_names.get(owner_b)
                    if rel_c:
                        for fn_e, flist_e in fn_map.items():
                            pub_es = [(bool(es.get("_is_protected")), _qualify_sig(es, pkg, local_ts)) for es in flist_e if not es.get("_is_private")]
                            if pub_es:
                                member_ext_fun_sigs.setdefault(f"{pkg}.{rel_c}", {}).setdefault(fn_e, []).extend(pub_es)
            for b_idx, inv_list in d.invoke_arities.items():
                rel_c = d.class_canonical_names.get(b_idx)
                if not rel_c:
                    continue
                invoke_sigs[f"{pkg}.{rel_c}"] = [_qualify_sig(sig, pkg, local_ts) for sig in inv_list]
            for b_idx, pinv_list in d.protected_invoke_arities.items():
                rel_c = d.class_canonical_names.get(b_idx)
                if not rel_c:
                    continue
                protected_invoke_sigs[f"{pkg}.{rel_c}"] = [_qualify_sig(sig, pkg, local_ts) for sig in pinv_list]

    companion_canons = {}
    companion_object_names = set()
    for source in analyzed:
        if source.source_set == DEBUG_SOURCE_SET:
            continue
        d = source.declarations
        pkg = source.package
        for hc, cc in d.companion_canons.items():
            companion_canons[f"{pkg}.{hc}"] = f"{pkg}.{cc}"
            companion_object_names.add(f"{pkg}.{cc}")

    _refresh_re_pass_dicts()
    base_pt = {
        "all_declared": all_declared,
        "alias_defs": project_alias_defs,
        "type_variances": type_variances,
        "type_kinds": type_kinds,
        "type_param_names": type_param_names,
        "type_param_bounds": type_param_bounds,
        "functional_interfaces": functional_interfaces,
        "object_names": object_names,
        "ctor_sigs": ctor_sigs,
        "companion_invoke_canons": companion_invoke_canons,
        "companion_invoke_sigs": companion_invoke_sigs,
        "companion_canons": companion_canons,
        "companion_object_names": companion_object_names,
        "type_supers": type_supers,
        "prod_top_fun_sigs": prod_top_fun_sigs,
        "member_fun_sigs": member_fun_sigs,
        "value_member_types": value_member_sigs_types,
        "value_member_slots": value_member_slots,
        "value_member_has_rec": value_member_has_rec,
        "protected_value_members": protected_value_members,
        "static_fun_sigs": static_fun_sigs,
        "static_value_types": static_value_types,
        "static_value_slots": static_value_slots,
        "prod_top_value_types": prod_top_value_types,
        "prod_top_value_slots": prod_top_value_slots,
        "prod_top_value_names": prod_top_value_names,
        "ext_fun_sigs": ext_fun_sigs,
        "member_ext_fun_sigs": member_ext_fun_sigs,
        "invoke_sigs": invoke_sigs,
        "protected_invoke_sigs": protected_invoke_sigs,
    }

    def _iter_prod_ret_slots():
        for src_r in analyzed:
            if src_r.source_set == DEBUG_SOURCE_SET:
                continue
            d_r = src_r.declarations
            for s_map in (d_r.top_fun_sigs, d_r.companion_invoke_sigs):
                for sl in s_map.values():
                    for s in sl:
                        yield ("sig", id(s)), s.get("return_type"), (lambda sig=s: sig.pop("return_type", None))
            for nested_map in (d_r.static_fun_specs, d_r.member_fun_specs, d_r.ext_fun_specs):
                for sd in nested_map.values():
                    for sl in sd.values():
                        for s in sl:
                            yield ("sig", id(s)), s.get("return_type"), (lambda sig=s: sig.pop("return_type", None))
            for kind_v, v_dict in (("val", d_r.value_member_types), ("sval", d_r.static_value_types_map)):
                dict_id = id(v_dict)
                for bi, vd in v_dict.items():
                    for vn, vt in list(vd.items()):
                        yield (kind_v, dict_id, bi, vn), vt, (lambda m=vd, k=vn: m.pop(k, None))

    def _prod_ret_snapshot():
        return tuple(
            (
                tuple((k, tuple((s.get("param_types"), s.get("return_type")) for s in sl)) for k, sl in sorted(src_r.declarations.top_fun_sigs.items())),
                tuple((k, tuple((s.get("param_types"), s.get("return_type")) for s in sl)) for k, sl in sorted(src_r.declarations.companion_invoke_sigs.items())),
                tuple((bi, tuple((sn, tuple((s.get("param_types"), s.get("return_type")) for s in sl)) for sn, sl in sorted(sd.items()))) for bi, sd in sorted(src_r.declarations.static_fun_specs.items())),
                tuple((bi, tuple((mn, tuple((s.get("param_types"), s.get("return_type")) for s in ml)) for mn, ml in sorted(md.items()))) for bi, md in sorted(src_r.declarations.member_fun_specs.items())),
                tuple((bi, tuple((vn, vt) for vn, vt in sorted(vd.items()))) for bi, vd in sorted(src_r.declarations.value_member_types.items())),
                tuple((bi, tuple((vn, vt) for vn, vt in sorted(vd.items()))) for bi, vd in sorted(src_r.declarations.static_value_types_map.items())),
                tuple((bi, tuple((en, tuple((s.get("receiver_type"), s.get("param_types"), s.get("return_type")) for s in el)) for en, el in sorted(ed.items()))) for bi, ed in sorted(src_r.declarations.ext_fun_specs.items())),
            )
            for src_r in analyzed
            if src_r.source_set != DEBUG_SOURCE_SET
        )

    slot_prev = {}
    slot_max_shape = {}
    slot_grows = {}
    for sk, val_k, _ in _iter_prod_ret_slots():
        slot_prev[sk] = val_k
        slot_max_shape[sk] = _type_key_shape(val_k)
        slot_grows[sk] = 0
    frozen_slots = set()
    seen_ret_states = set()
    while True:
        prev_rets = _prod_ret_snapshot()
        if prev_rets in seen_ret_states:
            break
        seen_ret_states.add(prev_rets)
        pass_deps = {}
        base_pt["_slot_deps"] = pass_deps
        for source in analyzed:
            if source.source_set != DEBUG_SOURCE_SET and source.declarations._re_resolve is not None:
                if frozen_slots:
                    source.declarations._re_resolve(base_pt, frozen_sigs=frozen_slots)
                else:
                    source.declarations._re_resolve(base_pt)
        base_pt.pop("_slot_deps", None)
        cyclic_slots = _cyclic_nodes(pass_deps)
        froze_any = False
        for sk, cur_v, reset_fn in list(_iter_prod_ret_slots()):
            if sk in frozen_slots:
                continue
            prev_v = slot_prev.get(sk)
            if cur_v != prev_v:
                cur_shape = _type_key_shape(cur_v)
                if cur_v is not None and cur_shape > slot_max_shape.get(sk, (0, 0)):
                    slot_max_shape[sk] = cur_shape
                    slot_grows[sk] = slot_grows.get(sk, 0) + 1
                slot_prev[sk] = cur_v
                if sk in cyclic_slots and slot_grows.get(sk, 0) >= 6:
                    frozen_slots.add(sk)
                    reset_fn()
                    slot_prev[sk] = None
                    froze_any = True
        _refresh_re_pass_dicts()
        if froze_any:
            seen_ret_states.clear()
            continue
        cur_rets = _prod_ret_snapshot()
        if cur_rets == prev_rets or cur_rets in seen_ret_states:
            break
    resolved_aliases = {}
    companion_canons = {}
    companion_object_names = set()
    ext_invoke_sigs = []
    member_ext_invoke_sigs = {}
    ext_val_specs = {}
    has_unknown_supers = {}
    debug_fun_sigs = {}
    debug_top_value_types = {}
    for source in analyzed:
        d = source.declarations
        pkg = source.package
        local_ts = d.all_types_set
        if source.source_set == DEBUG_SOURCE_SET:
            for fname, flist in d.top_fun_sigs.items():
                pub_flist = [_qualify_sig(s, pkg, local_ts) for s in flist if not s.get("_is_private")]
                if pub_flist:
                    debug_fun_sigs.setdefault(f"{pkg}.{fname}", []).extend(pub_flist)
            dbg_priv_vs = d.private_value_members.get(-1, ())
            for vn, vt in d.value_member_types.get(-1, {}).items():
                if vn not in dbg_priv_vs:
                    debug_top_value_types[f"{pkg}.{vn}" if pkg else vn] = _qualify_declared_key(vt, pkg, local_ts)
            continue
        for k, ak in d.resolved_aliases.items():
            resolved_aliases[f"{pkg}.{k}"] = _qualify_declared_key(ak, pkg, local_ts)
        for hc, cc in d.companion_canons.items():
            companion_canons[f"{pkg}.{hc}"] = f"{pkg}.{cc}"
            companion_object_names.add(f"{pkg}.{cc}")
        for owner_b, is_priv, is_prot, esig in d.ext_invoke_sigs:
            if owner_b == -1 and not is_priv and not is_prot:
                ext_invoke_sigs.append((pkg, _qualify_sig(esig, pkg, local_ts)))
            elif owner_b != -1 and not is_priv:
                rel_c = d.class_canonical_names.get(owner_b)
                if rel_c:
                    member_ext_invoke_sigs.setdefault(f"{pkg}.{rel_c}", []).append(
                        (is_prot, _qualify_sig(esig, pkg, local_ts))
                    )
        for owner_b, vm_map in d.ext_val_specs.items():
            if owner_b == -1:
                for vn_e, vlist_e in vm_map.items():
                    pub_vs = [
                        (
                            _qualify_declared_key(ev_rec, pkg, local_ts),
                            _qualify_declared_key(ev_ret, pkg, local_ts),
                            ev_tps,
                        )
                        for ev_priv, ev_prot, ev_rec, ev_ret, ev_tps in vlist_e
                        if not ev_priv and not ev_prot
                    ]
                    if pub_vs:
                        ext_val_specs.setdefault(pkg, {}).setdefault(vn_e, []).extend(pub_vs)
        for b_idx, rel_c in d.class_canonical_names.items():
            fqn = f"{pkg}.{rel_c}"
            if b_idx in d.types_with_supertypes:
                sups = d.type_supers.get(rel_c, ())
                has_unknown_supers[fqn] = (not sups) or any(
                    sk == "ext" and sv and sv[0] != "Any" and sv[0] not in _NON_FUNCTION_BUILTIN_TYPES
                    for sk, sv, _ in sups
                )
            else:
                has_unknown_supers[fqn] = False
    return {
        "all_declared": all_declared,
        "alias_defs": project_alias_defs,
        "type_supers": type_supers,
        "type_variances": type_variances,
        "type_kinds": type_kinds,
        "type_param_names": type_param_names,
        "type_param_bounds": type_param_bounds,
        "resolved_aliases": resolved_aliases,
        "functional_interfaces": functional_interfaces,
        "object_names": object_names,
        "companion_invoke_canons": companion_invoke_canons,
        "companion_invoke_sigs": companion_invoke_sigs,
        "companion_canons": companion_canons,
        "companion_object_names": companion_object_names,
        "invoke_sigs": invoke_sigs,
        "protected_invoke_sigs": protected_invoke_sigs,
        "ctor_sigs": ctor_sigs,
        "member_fun_sigs": member_fun_sigs,
        "value_member_types": value_member_sigs_types,
        "value_member_has_rec": value_member_has_rec,
        "protected_value_members": protected_value_members,
        "static_fun_sigs": static_fun_sigs,
        "static_value_types": static_value_types,
        "ext_invoke_sigs": tuple(ext_invoke_sigs),
        "member_ext_invoke_sigs": member_ext_invoke_sigs,
        "ext_fun_sigs": ext_fun_sigs,
        "member_ext_fun_sigs": member_ext_fun_sigs,
        "ext_val_specs": ext_val_specs,
        "has_unknown_supers": has_unknown_supers,
        "prod_top_fun_sigs": prod_top_fun_sigs,
        "prod_top_value_types": prod_top_value_types,
        "prod_top_value_names": prod_top_value_names,
        "debug_fun_sigs": debug_fun_sigs,
        "debug_top_value_types": debug_top_value_types,
    }


def scan(files):
    """files：[(源集, 相对路径, 文本)]；返回 (命中, R5 豁免计数)。命中按规则、源集、路径、行号排序。

    R7 的引用有三处来源：显式导入、全限定链（都已在 references 里），以及星号导入 / 同包作用域里的裸名。
    """
    analyzed = [analyze(source_set, path, text) for source_set, path, text in files]
    debug_types, extensions, packages = debug_only_symbols(analyzed)
    all_types = {f"{source.package}.{declared}" for source in analyzed for declared in source.all_types}
    project_types = _build_project_types(analyzed)
    hits = []
    exempt = Counter()
    for source in analyzed:
        source.declarations._project_types = project_types
        references = list(source.references)
        if source.source_set != DEBUG_SOURCE_SET:
            references.extend((line, symbol, symbol) for line, symbol in bare_references(source, debug_types, extensions))
        for line, target, full in references:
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


def path_prefixes(relative):
    """仓库相对路径的每一级：docs、docs/architecture-guard-baseline.txt。"""
    parts = relative.split("/")
    return ["/".join(parts[:size]) for size in range(1, len(parts) + 1)]


def entry_kind(mode):
    """git 条目的 mode → 报错时的叫法。"""
    text = mode.decode("ascii", "replace")
    if text == "120000":
        return "符号链接"
    if text == "160000":
        return "子模块（gitlink）"
    return f"非普通文件的条目（mode {text}）"


def reject_source_entry(where, kind):
    raise ValueError(f"{where}：受管源集里有{kind}；守卫既不跟随也不静默跳过（kotlinc 会编译它），"
                     "要么换成源集里的普通文件，要么把它移出四个受管源集")


def decode_utf8_source(raw, where):
    """源码字节 → 文本。工作区文件、git blob 与 HEAD 里的基线都只走这一个入口，同一份文件得到同一份行号。

    严格 UTF-8（非法字节报错，不用替换字符蒙混过去）；去掉开头的 BOM；CRLF 与单独的 CR 都规范成 LF。
    """
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as error:
        raise ValueError(f"{where}：不是 UTF-8 编码（{error}）") from None
    return text.removeprefix("\ufeff").replace("\r\n", "\n").replace("\r", "\n")


def read_blobs(root, oids):
    """一次 ``git cat-file --batch`` 读出全部对象，返回各自的字节。请求与应答各走一根管道，必须一边写一边读：
    先把请求写完再去读应答，git 会停在读请求上等它的应答管道被排空，两边互相等。"""
    requests = b"".join(oid + b"\n" for oid in oids)
    completed = subprocess.run(["git", "-C", str(root), "cat-file", "--batch"],
                               input=requests, capture_output=True, check=False)
    if completed.returncode:
        reason = completed.stderr.decode("utf-8", "replace").strip()
        raise ValueError("git cat-file 读取失败" + (f"：{reason}" if reason else ""))
    answers = completed.stdout
    blobs = []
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
        blobs.append(data)
        position = start + size + 1
    if position != len(answers):
        raise ValueError("git cat-file 返回了没有请求的数据")
    return blobs


def load_ref(root, ref):
    """读某个提交里的源码，不检出。符号链接、子模块与源集路径上的非目录条目一律报错，不跳过。"""
    for record in git(root, "ls-tree", "-z", ref, "--", *SOURCE_SET_PREFIXES).split(b"\0"):
        if record:
            meta, _, raw_path = record.partition(b"\t")
            mode, path = meta.split()[0], os.fsdecode(raw_path)
            if path in SOURCE_SET_PREFIXES and mode != TREE_MODE:  # 源集路径的某一级是文件、符号链接或子模块
                reject_source_entry(f"{ref} 的 {path}", entry_kind(mode))
    blobs = []
    for record in git(root, "ls-tree", "-r", "-z", ref, "--", *SOURCE_SETS).split(b"\0"):
        if not record:
            continue
        meta, _, raw_path = record.partition(b"\t")
        mode, _, oid = meta.split()
        located = locate(os.fsdecode(raw_path))
        if located is None:  # 排除目录（build）里的文件不扫
            continue
        if mode not in FILE_MODES:
            reject_source_entry(f"{ref} 的 {os.fsdecode(raw_path)}", entry_kind(mode))
        if raw_path.endswith(b".java"):
            reject_java(f"{ref} 的 {os.fsdecode(raw_path)}")
        if not raw_path.endswith(b".kt"):
            continue
        source_set, path = located
        check_source_path(source_set, path, f"{ref} 的 {source_set}/{path}")
        blobs.append((oid, source_set, path))
    files = [(source_set, path, decode_utf8_source(raw, f"{ref} 的 {source_set}/{path}"))
             for (_, source_set, path), raw in zip(blobs, read_blobs(root, [oid for oid, _, _ in blobs]))]
    for source_set in SOURCE_SETS:
        if not any(found == source_set for found, _, _ in files):
            raise ValueError(f"{ref} 的 {source_set} 里没有可扫描的源码")
    return order_files(files)


def read_source(file, where):
    try:
        raw = file.read_bytes()
    except OSError as error:
        raise ValueError(f"无法读取 {where}：{error}") from None
    return decode_utf8_source(raw, where)


def load_working_tree(root):
    for prefix in SOURCE_SET_PREFIXES:  # 源集路径的每一级都不能是符号链接：跟过去扫的是别处的源码
        if os.path.islink(root / prefix):
            reject_source_entry(f"工作区的 {prefix}", "符号链接")
    for record in git(root, "ls-files", "-z", "--cached", "--stage", "--", *SOURCE_SET_PREFIXES).split(b"\0"):
        if not record:
            continue
        meta, _, raw_path = record.partition(b"\t")
        mode, path = meta.split()[0], os.fsdecode(raw_path)
        if path in SOURCE_SET_PREFIXES:
            if mode != TREE_MODE:
                reject_source_entry(f"工作区的 {path}", entry_kind(mode))
        elif mode not in FILE_MODES and locate(path) is not None:  # 按索引里的条目模式判断：没检出内容的子模块同样算
            reject_source_entry(f"工作区的 {path}", entry_kind(mode))
    for source_set in SOURCE_SETS:
        if not (root / source_set).is_dir():
            raise ValueError(f"扫描目录缺失：{root / source_set}")
    listed = git(root, "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", *SOURCE_SETS)
    files = []
    checked = set()
    for raw_path in dict.fromkeys(listed.split(b"\0")):
        if not raw_path:
            continue
        path = os.fsdecode(raw_path)
        located = locate(path)
        file = root / path
        if os.path.islink(file):  # 先于 lexists 判断：断链也是符号链接
            if located is not None:  # 排除目录里的软链不扫；源集里的软链既不跟随也不跳过
                reject_source_entry(f"工作区的 {path}", "符号链接")
            continue
        if located is None or not os.path.lexists(file):  # 排除目录里的文件不扫；已删除待提交的文件没有内容
            continue
        for prefix in path_prefixes(path)[2:-1]:  # 源集根以下、文件之上的目录：工作区里换成了符号链接，读到的就是别处的源码
            if prefix not in checked:
                checked.add(prefix)
                if os.path.islink(root / prefix):
                    reject_source_entry(f"工作区的 {prefix}", "符号链接")
        if path.endswith(FOREIGN_SUFFIXES):  # 源集根下的清单与资源文件不是源码；Java 是守卫不认识的源码，不能静默跳过
            reject_java(path)
        if not path.endswith(SOURCE_SUFFIXES):
            continue
        check_source_path(located[0], located[1], path)
        files.append((located[0], located[1], read_source(file, path)))
    return order_files(files)


SOURCE_PATH_PROBLEM = "应为相对源集的 Kotlin 源码路径，不含 | 、反斜杠、控制字符与首尾空白"


def source_path_problem(source_set, path):
    """源码路径写进基线的一行（规则 | 源集 | 路径 | 目标 | 次数）之后还能原样读回吗？不能就返回原因，能返回 None。"""
    if (not path or path.startswith("/") or ".." in path.split("/") or "" in path.split("/")
            or any(part != part.strip() for part in path.split("/"))
            or BAD_PATH_CHARACTER.search(path) or "/".join(path.split("/")[:3]) in SOURCE_SETS
            or not path.endswith(SOURCE_SUFFIXES) or locate(source_set + "/" + path) != (source_set, path)):
        return SOURCE_PATH_PROBLEM
    return None


def check_source_path(source_set, path, where):
    """扫描到的源码路径必须能原样写进基线：不能就带着文件名报错，不留下拆不回的坏基线。"""
    problem = source_path_problem(source_set, path)
    if problem is not None:
        raise ValueError(f"{where}：源码路径写不进基线（{problem}）")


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
    problem = source_path_problem(source_set, path)
    if problem is not None:
        raise ValueError(f"{where}第 {number} 行的文件路径无效（{problem}）：{path!r}")
    if not QUALIFIED.fullmatch(target):
        raise ValueError(f"{where}第 {number} 行的目标无效：{target!r}")
    if not COUNT.fullmatch(count):
        raise ValueError(f"{where}第 {number} 行的次数应为正整数：{count!r}")
    return rule, source_set, path, target, int(count)


def read_baseline(text, where="基线"):
    """基线文本 → {键: 次数}，键 = (规则, 源集, 路径, 目标)。只按 \\n 拆行：CR 已在解码时规范成 LF，
    \\x85、\\u2028 这些 Unicode 行分隔符是普通字符，不拆行（否则含它们的路径读回来就不是原来的键）。"""
    entries = {}
    for number, row in enumerate(text.split("\n"), 1):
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


def has_symlink_component(baseline):
    """在折叠 `..` 之前逐分量检查原始基线路径是否经过符号链接。"""
    raw = os.fspath(baseline)
    parts = Path(raw).parts
    if os.path.isabs(raw):
        cur = Path(parts[0])
        rest = parts[1:]
    else:
        cur = Path.cwd()
        rest = parts
    for part in rest:
        if part in ("", "."):
            continue
        if os.path.islink(cur):
            return cur
        if part == "..":
            cur = cur.parent
        else:
            cur = cur / part
            if os.path.islink(cur):
                return cur
    return None


def baseline_relative(root, baseline):
    """固定只认仓库里 DEFAULT_BASELINE 那一份：跑出仓库、符号链接（含折叠 `..` 前经过的别名与仓外别名）
    或换到别的相对路径一律报错；docs/./x、docs/../docs/x 这类经过真实目录等价拼写算同一份。"""
    resolved = baseline.resolve()
    try:
        resolved.relative_to(root)
    except ValueError:
        raise ValueError(f"基线必须放在仓库里（{root} 之内），现在指向仓库之外：{baseline}") from None
    if has_symlink_component(baseline) is not None or os.path.islink(baseline):
        raise ValueError(f"基线路径上有符号链接：{baseline}；基线必须固定使用 {DEFAULT_BASELINE} 的普通文件")
    spelled = Path(os.path.abspath(os.fspath(baseline)))  # 去掉 . 与 ..，但不碰符号链接
    inside = spelled == root or root in spelled.parents
    relative = (spelled.relative_to(root) if inside else resolved.relative_to(root)).as_posix()
    if relative != DEFAULT_BASELINE:
        raise ValueError(f"基线必须固定使用 {DEFAULT_BASELINE}（当前指向 {relative}）")
    if inside:
        for prefix in path_prefixes(relative):
            if os.path.islink(root / prefix):
                raise ValueError(f"基线路径上有符号链接：{prefix}；基线必须固定使用 {DEFAULT_BASELINE} 的普通文件")
        if spelled != resolved:  # . 或 .. 穿过了符号链接：写出来的路径与实际读到的不是同一份
            raise ValueError(f"基线路径上有符号链接：{baseline}；基线必须固定使用 {DEFAULT_BASELINE} 的普通文件")
    return relative


def reject_baseline_entry(where, kind):
    raise ValueError(f"{where}：HEAD 基线路径上有{kind}；HEAD 里的 docs 与基线必须是普通的目录与文件，"
                     "请先用 git 换成普通文件再提交")


def committed_baseline(root, relative):
    """HEAD 里的基线：返回 (状态, 条目或 None, 说明)。

    状态：registered（HEAD 里有）；unregistered（仓库有提交，但这个路径从未登记过）；deleted（登记过，后来被删除，
    提交删除之后不能再重建）；no-head（仓库还没有提交）。查找用仓库相对路径，查不到就如实报告，不信工作区。
    路径的每一级都在 HEAD 里核对：父目录必须是目录，基线必须是普通文件；符号链接、子模块一律报错，
    不跟随它指向的别处内容。
    """
    if subprocess.run(["git", "-C", str(root), "rev-parse", "--verify", "-q", "HEAD"],
                      stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
        return NO_HEAD, None, "仓库还没有提交"
    prefixes = path_prefixes(relative)
    entry = None
    for record in git(root, "ls-tree", "-z", "HEAD", "--", *prefixes).split(b"\0"):
        if not record:
            continue
        meta, _, raw_path = record.partition(b"\t")
        mode, _, oid = meta.split()
        path = os.fsdecode(raw_path)
        if path == prefixes[-1]:
            if mode not in FILE_MODES:
                reject_baseline_entry(f"HEAD 的 {path}", entry_kind(mode))
            entry = oid
        elif path in prefixes and mode != TREE_MODE:
            reject_baseline_entry(f"HEAD 的 {path}", entry_kind(mode))
    if entry is not None:
        return REGISTERED, read_baseline(decode_utf8_source(read_blobs(root, [entry])[0], f"HEAD 的 {relative}"),
                                          "HEAD 里的基线"), None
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

    守卫分不清这两种情况（基线按文件记，额度按单键锁定、不按合计），所以点名列出，要求确认是原样迁移后手改基线里的路径，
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


def write_baseline(path, text, expected):
    """写基线之前先拒绝非规范化文本，并按与磁盘读取相同的字节解码与解析流程断言能原样读回同一组键。"""
    if "\r" in text or text.startswith("\ufeff"):
        raise ValueError("待写入的基线不能包含 CR 或 BOM，已中止写入")
    raw = text.encode("utf-8")
    if read_baseline(decode_utf8_source(raw, "待写入的基线"), "待写入的基线") != dict(expected):
        raise ValueError("待写入的基线无法原样读回同一组键（规则 | 源集 | 路径 | 目标 | 次数），已中止写入")
    temporary = path.parent / f".{path.name}.{os.getpid()}.tmp"  # 先写同目录的临时文件再替换，写失败不损坏旧基线
    try:
        temporary.write_bytes(raw)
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
    work_text = read_source(baseline_path, str(baseline_path)) if exists else ""
    work = read_baseline(work_text, str(baseline_path))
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
        write_baseline(baseline_path, bootstrap_text(current), current)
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
        text, removed, lowered = rewrite(work_text, current)
        if removed or lowered:
            write_baseline(baseline_path, text, current)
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
