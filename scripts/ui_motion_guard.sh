#!/usr/bin/env bash
# Python's standard library handles Kotlin lexical boundaries across lines.
exec python3 - "$0" "$@" <<'PY'
import argparse
from bisect import bisect_right
from collections import Counter
import os
from pathlib import Path
import re
import sys


SOURCE_DIRS = (
    "sharednew/src/commonMain/kotlin",
    "sharednew/src/androidMain/kotlin",
    "app/src/main/java",
    "app/src/debug",
)
SHARED_UI = SOURCE_DIRS[0] + "/com/sasch/cameragps/sharednew/ui/"
APP_UI = SOURCE_DIRS[2] + "/com/saschl/cameragps/ui/"
DEBUG_UI = re.compile(r"^app/src/debug/(?:java|kotlin)/com/saschl/cameragps/ui/")
MOTION_EXEMPT = {
    SHARED_UI + path
    for path in (
        "theme/MotionTokens.kt",
        "components/motion/AlphaMotion.kt",
        "components/motion/AlphaOverlayMotion.kt",
    )
}
TRANSITION_SPECS = {
    "AnimatedVisibility": {"enter": 2, "exit": 3},
    "AnimatedContent": {"transitionSpec": 2},
    "Crossfade": {"animationSpec": 2},
    "fadeIn": {"animationSpec": 0},
    "fadeOut": {"animationSpec": 0},
    "slideIn": {"animationSpec": 0},
    "slideOut": {"animationSpec": 0},
    "slideInHorizontally": {"animationSpec": 0},
    "slideOutHorizontally": {"animationSpec": 0},
    "slideInVertically": {"animationSpec": 0},
    "slideOutVertically": {"animationSpec": 0},
}
COMPOSABLE = re.compile(r"(^|\s)@(androidx\.compose\.runtime\.)?Composable([\s(]|$)", re.M)

SPEC_CALLS = {"tween", "spring", "CubicBezierEasing", "keyframes", "snap"}
LAYOUT_MOTION = {"animateContentSize", "expandVertically", "shrinkVertically"}
ANIMATE_AS_STATE = re.compile(r"animate\w+AsState\Z")
TOKEN = re.compile(r'//[^\n]*|/\*|"""|"|\'(?:\\u[\da-fA-F]{4}|\\[^\n]|[^\'\\\n])\'|'
                   r'`[^`\n]+`|\w+|->|\S')
COMMENT_EDGE = re.compile(r"/\*|\*/")
STRING_EDGES = {'"': re.compile(r'\\[\s\S]|"|\$\{'), '"""': re.compile(r'"{3,}|\$\{')}


class KotlinTokens:
    """Walk comments and literals separately from code, preserving source line numbers."""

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


def after_type_arguments(tokens, index):
    """Return the index after optional type arguments, or None for a non-call."""
    if index < len(tokens) and tokens[index][0] == "<":
        depth = 0
        while index < len(tokens):
            token = tokens[index][0]
            index += 1
            if token == "<":
                depth += 1
            elif token == ">":
                depth -= 1
                if depth == 0:
                    break
            elif token in {"=", "{", "}", ";", "<literal>"}:
                return None
    return index if index < len(tokens) else None


def call_arguments(tokens, opening):
    """Yield the top-level arguments of a parenthesized Kotlin call."""
    closing = {"(": ")", "[": "]", "{": "}"}
    stack = []
    start = index = opening + 1
    while index < len(tokens):
        token = tokens[index][0]
        if not stack and token in {",", ")"}:
            if start < index:
                yield [part for part, _ in tokens[start:index]]
            if token == ")":
                return
            start = index + 1
        elif not stack and token == "<":
            end = after_type_arguments(tokens, index)
            if end is not None and tokens[end][0] in {"(", ".", "{", ":", "?"}:
                index = end
                continue
        elif token in closing:
            stack.append(closing[token])
        elif stack and token == stack[-1]:
            stack.pop()
        index += 1


def uses_implicit_spring(name, tokens, opening):
    spec_index = 2 if name == "animateValueAsState" else 1
    for index, argument in enumerate(call_arguments(tokens, opening)):
        if argument[:2] == ["animationSpec", "="]:
            return False
        named = len(argument) > 1 and argument[1] == "=" and argument[2:3] != ["="]
        if index == spec_index and not named:
            return False
    return True


def has_explicit_transition(name, arguments):
    required = TRANSITION_SPECS[name]
    named = set()
    positional = set()
    for index, argument in enumerate(arguments):
        if argument[1:2] == ["="] and argument[2:3] != ["="]:
            named.add(argument[0])
        else:
            positional.add(index)
    return all(param in named or index in positional for param, index in required.items())


def imported_names(tokens):
    for index, (token, line) in enumerate(tokens):
        if token == "import":
            parts = []
            for cursor in range(index + 1, len(tokens)):
                part, part_line = tokens[cursor]
                if part_line != line or part == ";":
                    break
                parts.append(part)
            alias_at = parts.index("as") if "as" in parts else len(parts)
            path = "".join(parts[:alias_at])
            alias = "".join(parts[alias_at + 1:])
            yield path, alias or path.rsplit(".", 1)[-1]


# Names the motion rules recognize, however they were imported.
GUARDED = SPEC_CALLS | LAYOUT_MOTION | set(TRANSITION_SPECS) | {"Animatable"}


def guarded_aliases(tokens):
    """Import renames of guarded names, e.g. `import androidx.compose.animation.core.tween as eased`."""
    aliases = {}
    for path, alias in imported_names(tokens):
        original = path.rsplit(".", 1)[-1]
        if alias != original and (original in GUARDED or ANIMATE_AS_STATE.fullmatch(original)):
            aliases[alias] = original
    return aliases


def findings(tokens, page):
    compose_animate = "androidx.compose.animation.core.animate"
    animate_names = {name for path, name in imported_names(tokens) if path == compose_animate}
    wildcard = any(path == "androidx.compose.animation.core.*" for path, _ in imported_names(tokens))
    aliases = guarded_aliases(tokens)
    directive_line = 0
    for index, (token, line) in enumerate(tokens):
        if token in {"import", "package"}:
            directive_line = line
        if line == directive_line:
            continue
        name = token.strip("`")
        qualified_animate = name == "animate" and "".join(
            part for part, _ in tokens[max(0, index - 8):index + 1]
        ) == compose_animate
        member = index > 0 and tokens[index - 1][0] == "."
        if not member and name in aliases:
            name = aliases[name]
        # A function of the same name declared in the file is no exemption: overload resolution
        # can still pick the Compose `animate`, so such a helper takes another name.
        imported_animate = not member and (
            name in animate_names or (name == "animate" and wildcard)
        )
        if page and (name == "Animatable" or qualified_animate or imported_animate):
            opening = after_type_arguments(tokens, index + 1)
            if opening is not None and tokens[opening][0] == "(":
                yield line, name, False
        elif page and name in TRANSITION_SPECS:
            opening = after_type_arguments(tokens, index + 1)
            if opening is not None and tokens[opening][0] in {"(", "{"}:
                arguments = list(call_arguments(tokens, opening)) if tokens[opening][0] == "(" else []
                if not has_explicit_transition(name, arguments):
                    yield line, name, False
        elif name in LAYOUT_MOTION:
            yield line, name, False
        elif name in SPEC_CALLS:
            opening = after_type_arguments(tokens, index + 1)
            suffix = tokens[opening][0] if opening is not None else None
            if suffix == "(" or (name == "keyframes" and suffix == "{"):
                yield line, name, False
        elif ANIMATE_AS_STATE.fullmatch(name):
            opening = after_type_arguments(tokens, index + 1)
            if opening is not None and tokens[opening][0] == "(" and uses_implicit_spring(name, tokens, opening):
                yield line, name, True


# The style guard uses the same lexer so comments, strings and multiline calls
# have the same treatment in both checks.
STYLE_CONTROLS = {"Button", "TextButton", "AlertDialog", "Dialog", "Popup",
                  "DropdownMenu", "ModalBottomSheet", "HorizontalDivider"}
COLOR_ALIASES = re.compile(
    r"(?:on)?(?:Primary|Secondary|Tertiary|Error)(?:Container|Fixed(?:Dim|Variant)?)?|"
    r"surface(?:Dim|Bright|Tint|Container(?:Lowest|Low|High|Highest)?)?|"
    r"outline(?:Variant)?|background|onBackground|onSurface(?:Variant)?|"
    r"inverse(?:Surface|OnSurface|Primary)",
    re.I,
)
COLOR_SOURCE = {"colors", "colorScheme", "palette"}
# Tokens that can only belong to a type annotation.
TYPE_TOKENS = {".", "?", "*", "->", "(", ")", "@"}


def declared_name(tokens, index):
    """Name of the property whose `=` follows [index]; an optional `: Type` sits between."""
    depth = 0
    while index >= 0:
        token = tokens[index][0]
        if token == ">":
            depth += 1
        elif token == "<":
            depth -= 1
        elif depth == 0:
            if token == ":":
                return tokens[index - 1][0] if index >= 1 else None
            if token in {"val", "var"} or not (token.isidentifier() or token in TYPE_TOKENS):
                return tokens[index + 1][0]
        index -= 1
    return None


def style_findings(path, tokens, pattern):
    controls = STYLE_CONTROLS | {
        name for source, name in imported_names(tokens)
        if source.startswith(("androidx.compose.material", "androidx.compose.ui.window."))
        and source.rsplit(".", 1)[-1] in STYLE_CONTROLS
    }
    palette_names = COLOR_SOURCE | {
        name for i, (token, _) in enumerate(tokens)
        if token in {"AlphaTheme", "MaterialTheme"} and i >= 3 and tokens[i - 1][0] == "="
        and [part for part, _ in tokens[i + 1:i + 3]] in [
            [".", "colors"], [".", "colorScheme"],
        ]
        for name in [declared_name(tokens, i - 2)] if name is not None
    }
    directive_line = 0
    offsets = []
    parts = []
    lines = set()
    offset = 0
    for i, (token, line) in enumerate(tokens):
        if token in {"package", "import"}:
            directive_line = line
        if line == directive_line:
            token = "<directive>"
        name = token.strip("`")
        previous = tokens[i - 1][0] if i else ""
        following = tokens[i + 1][0] if i + 1 < len(tokens) else ""
        if name in controls and previous != "fun" and following in {"(", "{"}:
            if i < 2 or tokens[i - 2][0] != "Role" or previous != ".":
                lines.add(line)
        if (not path.startswith(SHARED_UI + "components/glass/") and i >= 2
                and previous == "." and COLOR_ALIASES.fullmatch(name)
                and tokens[i - 2][0] in palette_names and following != "("):
            lines.add(line)
        offsets.append(offset)
        parts.append(name)
        offset += len(name) + 1
    for hit in pattern.finditer(" ".join(parts)):
        lines.add(tokens[bisect_right(offsets, hit.start()) - 1][1])
    return sorted(lines)


def scan_style(pattern, paths):
    pattern = re.compile(pattern)
    for path in paths:
        source = Path(path).read_text(encoding="utf-8")
        try:
            lines = style_findings(path, list(KotlinTokens(source).code()), pattern)
        except ValueError as error:
            raise ValueError(f"{path}：{error}") from error
        source_lines = source.splitlines()
        for line in lines:
            print(f"{path}:{line}:{source_lines[line - 1]}")
    return 0


def raise_walk_error(error):
    raise error


def is_ui_path(path):
    return path.startswith((SHARED_UI, APP_UI)) or DEBUG_UI.match(path)


def scan(root):
    if not root.is_dir():
        raise ValueError(f"仓库根不是目录：{root}")
    for directory in (*SOURCE_DIRS, SHARED_UI, APP_UI):
        if not (root / directory).is_dir():
            raise ValueError(f"扫描目录缺失：{root / directory}")

    scanned = 0
    hits = []
    implicit_springs = []
    for source_dir in SOURCE_DIRS:
        for directory, _, filenames in os.walk(root / source_dir, onerror=raise_walk_error):
            for filename in filenames:
                file = Path(directory) / filename
                if file.suffix != ".kt" or file.is_symlink():
                    continue
                path = file.relative_to(root).as_posix()
                if path in MOTION_EXEMPT:
                    continue
                source = file.read_text(encoding="utf-8")
                if not is_ui_path(path) and not COMPOSABLE.search(source):
                    continue
                scanned += 1
                try:
                    tokens = list(KotlinTokens(source).code())
                    page = not path.startswith((SHARED_UI + "components/", SHARED_UI + "theme/"))
                    for line, name, implicit in findings(tokens, page):
                        (implicit_springs if implicit else hits).append((path, line, name))
                except ValueError as error:
                    raise ValueError(f"{path}：{error}") from error
    if scanned == 0:
        raise ValueError("扫描了 0 个文件（没有受管的 *.kt）")
    return scanned, sorted(hits), sorted(implicit_springs)


def read_baseline(file):
    counts = {}
    for row in file.read_text(encoding="utf-8").splitlines():
        if not row.strip() or row.lstrip().startswith("#"):
            continue
        fields = row.split()
        if len(fields) != 2 or not re.fullmatch(r"[0-9]+", fields[0]) or fields[1] in counts:
            raise ValueError(f"基线格式错误：{row!r}")
        count, path = fields
        counts[path] = int(count)
    return counts


def report(message):
    print(message, file=sys.stderr)


def main():
    parser = argparse.ArgumentParser(
        prog="ui_motion_guard.sh", description="检查生产 UI 中的裸动效写法。", allow_abbrev=False,
    )
    parser.add_argument("--strict", action="store_true", help="要求基线计数与扫描一致，且没有省略 animationSpec 的 animate*AsState")
    parser.add_argument("--update-baseline", action="store_true", help="初始化基线或下调文件计数")
    parser.add_argument("--list", action="store_true", help="列出每处违规的位置")
    parser.add_argument("--list-implicit-springs", action="store_true", help="列出省略 animationSpec 的 animate*AsState 调用")
    args = parser.parse_args(sys.argv[2:])
    root = Path(os.environ.get("UI_MOTION_GUARD_ROOT") or Path(sys.argv[1]).resolve().parent.parent)
    baseline = Path(os.environ.get("UI_MOTION_GUARD_BASELINE") or root / "docs/ui-motion-guard-baseline.txt")
    scanned, hits, implicit_springs = scan(root)
    current = Counter(path for path, _, _ in hits)
    exists = baseline.exists()
    base = read_baseline(baseline) if exists else {}
    bootstrap = args.update_baseline and not exists
    strict = args.strict and not args.update_baseline

    failing = set()
    for path in sorted(current.keys() | base.keys()):
        count = current[path]
        limit = base.get(path, 0)
        if count > limit and not bootstrap:
            report(f"FAIL ui-motion: {path} 违规 {count} > 基线 {limit}（只允许下降）")
            failing.add(path)
        elif count < limit:
            action = "请下调基线" if count else "请从基线移除"
            report(f"note ui-motion: {path} 违规 {count} < 基线 {limit}，{action}")
            if strict:
                failing.add(path)

    for path, line, name in hits:
        if args.list:
            print(f"{path}:{line}:{name}")
        elif path in failing:
            report(f"{path}:{line}:{name}")
    if args.list_implicit_springs:
        for path, line, name in implicit_springs:
            print(f"{path}:{line}:{name}")
    if strict and implicit_springs:
        report(f"FAIL ui-motion: --strict 要求没有省略 animationSpec 的 animate*AsState（仍有 {len(implicit_springs)} 处）")
    if failing or (strict and implicit_springs):
        if args.update_baseline:
            report("ui_motion_guard: 存在新增/上升的违规，拒绝更新基线")
        return 1

    if args.update_baseline:
        rows = ["# ui_motion_guard.sh 基线：<违规次数> <路径>。只允许下降，迁移完即移除。",
                "# --strict 要求基线与当前计数一致，清零后移除对应文件条目。"]
        rows.extend(f"{current[path]} {path}" for path in sorted(current))
        baseline.write_text("\n".join(rows) + "\n", encoding="utf-8")
        print(f"ui_motion_guard: 扫描了 {scanned} 个文件，基线已更新（{len(current)} 个文件，{len(hits)} 处）；隐式 spring {len(implicit_springs)} 处")
    else:
        print(f"ok ui-motion: 扫描了 {scanned} 个文件；{len(current)} 个基线文件共 {len(hits)} 处待迁移，无新增违规；隐式 spring {len(implicit_springs)} 处")
    return 0


try:
    if sys.argv[2:3] == ["--scan-style"]:
        sys.exit(scan_style(sys.argv[3], sys.argv[4:]))
    sys.exit(main())
except (OSError, ValueError) as error:
    report(f"ui_motion_guard: {error}")
    sys.exit(2)
PY
