#!/usr/bin/env bash
# Python's standard library handles Kotlin lexical boundaries across lines.
exec python3 - "$0" "$@" <<'PY'
import argparse
from collections import Counter
import os
from pathlib import Path
import re
import sys


SOURCE_DIRS = (
    "sharednew/src/commonMain/kotlin",
    "sharednew/src/androidMain/kotlin",
    "app/src/main/java",
)
SHARED_UI = SOURCE_DIRS[0] + "/com/sasch/cameragps/sharednew/ui/"
APP_UI = SOURCE_DIRS[2] + "/com/saschl/cameragps/ui/"
COMPOSABLE = re.compile(r"(^|\s)@(androidx\.compose\.runtime\.)?Composable([\s(]|$)", re.M)

SPEC_CALLS = {"tween", "spring", "CubicBezierEasing", "keyframes", "snap"}
LAYOUT_MOTION = {"animateContentSize", "expandVertically", "shrinkVertically"}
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


def call_suffix(tokens, index):
    """Read past optional type arguments, then return the call's opening token."""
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
    return tokens[index][0] if index < len(tokens) else None


def violations(source):
    tokens = list(KotlinTokens(source).code())
    directive_line = 0
    for index, (token, line) in enumerate(tokens):
        if token in {"import", "package"}:
            directive_line = line
        if line == directive_line:
            continue
        name = token.strip("`")
        if name in LAYOUT_MOTION:
            yield line, name
        elif name in SPEC_CALLS:
            suffix = call_suffix(tokens, index + 1)
            if suffix == "(" or (name == "keyframes" and suffix == "{"):
                yield line, name


def raise_walk_error(error):
    raise error


def scan(root):
    if not root.is_dir():
        raise ValueError(f"仓库根不是目录：{root}")
    for directory in (*SOURCE_DIRS, SHARED_UI, APP_UI):
        if not (root / directory).is_dir():
            raise ValueError(f"扫描目录缺失：{root / directory}")

    scanned = 0
    hits = []
    for source_dir in SOURCE_DIRS:
        for directory, _, filenames in os.walk(root / source_dir, onerror=raise_walk_error):
            for filename in filenames:
                file = Path(directory) / filename
                if file.suffix != ".kt" or file.is_symlink():
                    continue
                path = file.relative_to(root).as_posix()
                if path == SHARED_UI + "theme/MotionTokens.kt" or path.startswith(SHARED_UI + "components/motion/"):
                    continue
                source = file.read_text(encoding="utf-8")
                if not path.startswith((SHARED_UI, APP_UI)) and not COMPOSABLE.search(source):
                    continue
                scanned += 1
                try:
                    hits.extend((path, line, name) for line, name in violations(source))
                except ValueError as error:
                    raise ValueError(f"{path}：{error}") from error
    if scanned == 0:
        raise ValueError("扫描了 0 个文件（没有受管的 *.kt）")
    return scanned, sorted(hits)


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
    parser.add_argument("--strict", action="store_true", help="要求扫描结果和基线均为空")
    parser.add_argument("--update-baseline", action="store_true", help="初始化基线或下调文件计数")
    parser.add_argument("--list", action="store_true", help="列出每处违规的位置")
    args = parser.parse_args(sys.argv[2:])
    root = Path(os.environ.get("UI_MOTION_GUARD_ROOT") or Path(sys.argv[1]).resolve().parent.parent)
    baseline = Path(os.environ.get("UI_MOTION_GUARD_BASELINE") or root / "docs/ui-motion-guard-baseline.txt")
    scanned, hits = scan(root)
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

    for path, line, name in hits:
        if args.list:
            print(f"{path}:{line}:{name}")
        elif strict or path in failing:
            report(f"{path}:{line}:{name}")
    if strict and base:
        report(f"FAIL ui-motion: --strict 要求基线为空（仍有 {len(base)} 个文件）")
    if failing or (strict and (base or hits)):
        if args.update_baseline:
            report("ui_motion_guard: 存在新增/上升的违规，拒绝更新基线")
        return 1

    if args.update_baseline:
        rows = ["# ui_motion_guard.sh 基线：<违规次数> <路径>。只允许下降，迁移完即移除。",
                "# 基线清空后使用 --strict。"]
        rows.extend(f"{current[path]} {path}" for path in sorted(current))
        baseline.write_text("\n".join(rows) + "\n", encoding="utf-8")
        print(f"ui_motion_guard: 扫描了 {scanned} 个文件，基线已更新（{len(current)} 个文件，{len(hits)} 处）")
    else:
        print(f"ok ui-motion: 扫描了 {scanned} 个文件；{len(current)} 个基线文件共 {len(hits)} 处待迁移，无新增违规")
    return 0


try:
    sys.exit(main())
except (OSError, ValueError) as error:
    report(f"ui_motion_guard: {error}")
    sys.exit(2)
PY
