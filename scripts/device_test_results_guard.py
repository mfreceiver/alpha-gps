#!/usr/bin/env python3
"""Read-only guard for Android device test JUnit XML results.

Gradle device test tasks (e.g. ``:sharednew:connectedAndroidDeviceTest``) can exit 0
even when instrumentation fails to start (producing ``tests="0"``), when comma-separated
class filters silently drop classes, or when stale XML reports remain from a previous run.
This script validates the XML files produced in ``--results`` after a run:

- Only standard library modules are used; nothing is modified and no device/Gradle command is run.
- ``--results`` is scanned non-recursively for ``TEST-*.xml`` files; zero files is rejected.
- Every XML file must have a modification time not earlier than ``--since`` and not in the future.
- Every XML file must parse cleanly as JUnit XML (``<testsuites>`` or ``<testsuite>`` root) with
  ``tests > 0``, ``failures = 0``, ``errors = 0``, and exact consistency between integer attributes
  and child elements (``<testcase>``, ``<failure>``, ``<error>``; and ``<testsuites>`` totals when
  present). Elements the guard does not count are rejected instead of ignored: children of
  ``<testsuites>`` must be ``<testsuite>``, children of ``<testsuite>`` must be ``<properties>`` or
  ``<testcase>``, and the other elements (``<property>``, ``<failure>``, ``<error>``, ``<skipped>``,
  ``<system-out>``, ``<system-err>``) must not contain elements.
- Every ``--class`` argument must appear as ``classname`` on at least one ``<testcase>``.
- When ``--serial`` is given, every ``<testsuite>`` must declare ``<property name="device">`` with
  that exact value.

Exit codes:
    0: all checks passed (prints one summary line).
    1: validation failed / fail-closed (prints one reason line, no traceback).
    2: CLI usage error (prints one usage error line).
"""

import argparse
from datetime import datetime
import os
from pathlib import Path
import re
import stat
import sys
import time
import xml.etree.ElementTree as ET

NON_NEG_INT = re.compile(r"[0-9]+")


class GuardError(Exception):
    """Structured failure with fixed exit code (1 = rejected, 2 = usage)."""

    def __init__(self, code, message):
        super().__init__(message)
        self.code = code
        self.message = message


class UsageParser(argparse.ArgumentParser):
    """ArgumentParser that converts CLI errors into exit-code-2 single-line errors."""

    def error(self, message):
        raise GuardError(2, f"参数错误：{message}")


def single_line(text):
    return " ".join(str(text).split())


def format_mtime(mtime_ns):
    dt = datetime.fromtimestamp(mtime_ns / 1_000_000_000).astimezone()
    return dt.isoformat(timespec="seconds")


def require_non_empty(value, name):
    if not value or not value.strip() or value != value.strip():
        raise GuardError(2, f"{name} 不能为空或包含首尾空白")
    return value


def parse_non_neg_int(attrs, key, element_name, filename, required=True):
    raw = attrs.get(key)
    if raw is None:
        if required:
            raise GuardError(
                1,
                f"module={CURRENT_MODULE}, rule=invalid-xml-attr, file={filename}, "
                f"detail=<{element_name}> 缺少 {key} 属性",
            )
        return None
    if not NON_NEG_INT.fullmatch(raw):
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=invalid-xml-attr, file={filename}, "
            f"detail=<{element_name}> 的 {key}={raw!r} 不是非负整数",
        )
    return int(raw)


def parse_arguments(argv):
    parser = UsageParser(
        description="Verify Android device test JUnit XML results (fail-closed)."
    )
    parser.add_argument("--module", required=True, help="Gradle module name for summary output")
    parser.add_argument("--results", required=True, help="Directory holding TEST-*.xml files")
    parser.add_argument("--since", required=True, help="Marker file touched before tests started")
    parser.add_argument(
        "--class",
        dest="classes",
        action="append",
        default=[],
        metavar="FQCN",
        help="Expected fully-qualified test class name (repeatable)",
    )
    parser.add_argument(
        "--serial",
        default=None,
        help="Expected device serial in <property name='device'>",
    )
    args = parser.parse_args(argv)
    args.module = require_non_empty(args.module, "--module")
    args.results = require_non_empty(args.results, "--results")
    args.since = require_non_empty(args.since, "--since")
    args.classes = list(
        dict.fromkeys(require_non_empty(cls, "--class") for cls in args.classes)
    )
    if args.serial is not None:
        args.serial = require_non_empty(args.serial, "--serial")
    return args


def read_since_mtime_ns(since_path):
    try:
        st = os.stat(since_path)
    except OSError as exc:
        raise GuardError(2, f"--since 标记文件不可用（{since_path}）：{exc.strerror or exc}") from exc
    if not stat.S_ISREG(st.st_mode):
        raise GuardError(2, f"--since 必须指向普通文件（{since_path}）")
    return st.st_mtime_ns


def list_result_xmls(results_dir):
    try:
        dir_st = os.stat(results_dir)
    except OSError as exc:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=missing-results-dir, file={results_dir}, "
            f"detail=结果目录不可访问（{exc.strerror or exc}）",
        ) from exc
    if not stat.S_ISDIR(dir_st.st_mode):
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=invalid-results-dir, file={results_dir}, "
            f"detail=结果路径不是目录",
        )
    try:
        entries = list(os.scandir(results_dir))
    except OSError as exc:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=unreadable-results-dir, file={results_dir}, "
            f"detail=无法列出结果目录（{exc.strerror or exc}）",
        ) from exc

    matched = sorted(
        (e for e in entries if e.name.startswith("TEST-") and e.name.endswith(".xml")),
        key=lambda e: e.name,
    )
    if not matched:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=no-xml, file={results_dir}, "
            f"detail=结果目录里没有 TEST-*.xml",
        )
    return matched


# 守卫只统计 <testsuites>/<testsuite> 的直接 <testsuite> 与 <testcase>、<testcase> 内的
# <failure>/<error>/<skipped>。这张表之外的元素不参与统计：留在文件里就会「属性说 0、
# 文件里另有结果」，所以出现即拒绝，保证整份文件的计数一致。
ALLOWED_CHILDREN = {
    "testsuites": ("testsuite",),
    "testsuite": ("properties", "testcase"),
    "properties": ("property",),
    "testcase": ("failure", "error", "skipped", "system-out", "system-err"),
}


def reject_uncounted_elements(node, filename):
    allowed = ALLOWED_CHILDREN.get(node.tag, ())
    for child in node:
        if not (isinstance(child.tag, str) and child.tag in allowed):
            allowed_text = (
                ", ".join(f"<{tag}>" for tag in allowed) if allowed else "不包含子元素"
            )
            raise GuardError(
                1,
                f"module={CURRENT_MODULE}, rule=unexpected-element, file={filename}, "
                f"detail=<{node.tag}> 下出现未纳入统计的元素 <{child.tag}>"
                f"（只统计 {allowed_text}）",
            )
        reject_uncounted_elements(child, filename)


def validate_xml_file(entry, since_mtime_ns, now_ns, expected_serial):
    filename = entry.name
    path = entry.path
    try:
        st = os.stat(path)
    except OSError as exc:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=unreadable-xml, file={filename}, "
            f"detail=无法读取文件状态（{exc.strerror or exc}）",
        ) from exc
    if not stat.S_ISREG(st.st_mode):
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=unreadable-xml, file={filename}, "
            f"detail=结果条目不是普通文件",
        )

    mtime_ns = st.st_mtime_ns
    if mtime_ns < since_mtime_ns:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=stale-xml, file={filename}, "
            f"detail=XML 修改时间（{format_mtime(mtime_ns)}）早于 --since（{format_mtime(since_mtime_ns)}），疑似旧报告",
        )
    if mtime_ns > now_ns:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=future-xml, file={filename}, "
            f"detail=XML 修改时间（{format_mtime(mtime_ns)}）在未来（当前 {format_mtime(now_ns)}）",
        )

    try:
        raw = Path(path).read_bytes()
    except OSError as exc:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=unreadable-xml, file={filename}, "
            f"detail=无法读取 XML 内容（{exc.strerror or exc}）",
        ) from exc

    try:
        root = ET.fromstring(raw)
    except (ET.ParseError, ValueError, UnicodeError, LookupError) as exc:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=invalid-xml, file={filename}, "
            f"detail=XML 解析失败（{single_line(exc)}）",
        ) from exc

    if root.tag == "testsuites":
        suites = [child for child in root if child.tag == "testsuite"]
        if not suites:
            raise GuardError(
                1,
                f"module={CURRENT_MODULE}, rule=empty-testsuites, file={filename}, "
                f"detail=<testsuites> 中没有任何 <testsuite>（tests=0）",
            )
    elif root.tag == "testsuite":
        suites = [root]
    else:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=unexpected-root, file={filename}, "
            f"detail=根元素为 <{root.tag}>，期望 <testsuites> 或 <testsuite>",
        )

    reject_uncounted_elements(root, filename)

    file_tests = 0
    file_failures = 0
    file_errors = 0
    file_skipped = 0
    observed_classes = set()

    for suite in suites:
        suite_tests = parse_non_neg_int(suite.attrib, "tests", "testsuite", filename, required=True)
        suite_failures = parse_non_neg_int(suite.attrib, "failures", "testsuite", filename, required=True)
        suite_errors = parse_non_neg_int(suite.attrib, "errors", "testsuite", filename, required=True)
        suite_skipped_opt = parse_non_neg_int(suite.attrib, "skipped", "testsuite", filename, required=False)
        suite_skipped = 0 if suite_skipped_opt is None else suite_skipped_opt

        testcases = suite.findall("testcase")
        if len(testcases) != suite_tests:
            raise GuardError(
                1,
                f"module={CURRENT_MODULE}, rule=inconsistent-xml, file={filename}, "
                f"detail=属性与子元素不一致：tests={suite_tests}，实际 <testcase> 个数为 {len(testcases)}",
            )

        failure_elems = suite.findall(".//failure")
        if len(failure_elems) != suite_failures:
            raise GuardError(
                1,
                f"module={CURRENT_MODULE}, rule=inconsistent-xml, file={filename}, "
                f"detail=属性与子元素不一致：failures={suite_failures}，实际 <failure> 个数为 {len(failure_elems)}",
            )

        error_elems = suite.findall(".//error")
        if len(error_elems) != suite_errors:
            raise GuardError(
                1,
                f"module={CURRENT_MODULE}, rule=inconsistent-xml, file={filename}, "
                f"detail=属性与子元素不一致：errors={suite_errors}，实际 <error> 个数为 {len(error_elems)}",
            )

        if expected_serial is not None:
            device_props = [
                prop
                for prop in suite.findall("./properties/property")
                if prop.attrib.get("name") == "device"
            ]
            if not device_props:
                raise GuardError(
                    1,
                    f"module={CURRENT_MODULE}, rule=missing-device-serial, file={filename}, "
                    f"detail=<testsuite> 缺少 <property name=\"device\">（期望 {expected_serial}）",
                )
            for prop in device_props:
                actual_serial = prop.attrib.get("value")
                if actual_serial != expected_serial:
                    raise GuardError(
                        1,
                        f"module={CURRENT_MODULE}, rule=serial-mismatch, file={filename}, "
                        f"detail=设备串号不符：期望 {expected_serial}，实际 {actual_serial!r}",
                    )

        for tc in testcases:
            classname = tc.attrib.get("classname")
            if classname:
                observed_classes.add(classname)

        file_tests += suite_tests
        file_failures += suite_failures
        file_errors += suite_errors
        file_skipped += suite_skipped

    if root.tag == "testsuites":
        for attr, suite_sum in (
            ("tests", file_tests),
            ("failures", file_failures),
            ("errors", file_errors),
            ("skipped", file_skipped),
        ):
            root_val = parse_non_neg_int(root.attrib, attr, "testsuites", filename, required=False)
            if root_val is not None and root_val != suite_sum:
                raise GuardError(
                    1,
                    f"module={CURRENT_MODULE}, rule=inconsistent-testsuites, file={filename}, "
                    f"detail=<testsuites> {attr}={root_val} 与子 <testsuite> 合计 {suite_sum} 不一致",
                )

    if file_tests <= 0:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=zero-tests, file={filename}, "
            f"detail=tests 必须大于 0（实际 tests={file_tests}）",
        )
    if file_failures > 0 or file_errors > 0:
        raise GuardError(
            1,
            f"module={CURRENT_MODULE}, rule=test-failures, file={filename}, "
            f"detail=存在失败或错误用例（failures={file_failures}, errors={file_errors}）",
        )

    return mtime_ns, file_tests, file_failures, file_errors, file_skipped, observed_classes


CURRENT_MODULE = "-"


def run(argv):
    global CURRENT_MODULE
    args = parse_arguments(argv)
    CURRENT_MODULE = args.module

    since_mtime_ns = read_since_mtime_ns(args.since)
    now_ns = time.time_ns()
    entries = list_result_xmls(args.results)

    total_tests = 0
    total_failures = 0
    total_errors = 0
    total_skipped = 0
    observed_classes = set()
    mtimes = []

    for entry in entries:
        mtime_ns, f_tests, f_failures, f_errors, f_skipped, f_classes = validate_xml_file(
            entry, since_mtime_ns, now_ns, args.serial
        )
        mtimes.append(mtime_ns)
        total_tests += f_tests
        total_failures += f_failures
        total_errors += f_errors
        total_skipped += f_skipped
        observed_classes.update(f_classes)

    missing_classes = [cls for cls in args.classes if cls not in observed_classes]
    if missing_classes:
        raise GuardError(
            1,
            f"module={args.module}, rule=missing-class, file={','.join(e.name for e in entries)}, "
            f"detail=报告中缺少指定测试类：{', '.join(missing_classes)}",
        )

    min_mtime, max_mtime = min(mtimes), max(mtimes)
    mtime_str = (
        format_mtime(min_mtime)
        if min_mtime == max_mtime
        else f"{format_mtime(min_mtime)}..{format_mtime(max_mtime)}"
    )
    classes_str = (
        f"{len(args.classes)}/{len(args.classes)} [{', '.join(args.classes)}]"
        if args.classes
        else "unchecked"
    )
    serial_part = f", serial={args.serial}" if args.serial is not None else ""
    print(
        f"device-test-results-guard: PASS (module={args.module}, files={len(entries)}, "
        f"tests={total_tests}, failures={total_failures}, errors={total_errors}, "
        f"skipped={total_skipped}, classes={classes_str}{serial_part}, xml_mtime={mtime_str})"
    )
    return 0


def main():
    try:
        return run(sys.argv[1:])
    except GuardError as error:
        if error.code == 2:
            print(f"device-test-results-guard: USAGE ({single_line(error.message)})")
        else:
            print(f"device-test-results-guard: FAIL ({single_line(error.message)})")
        return error.code
    except Exception as error:  # fail-closed: never emit a Python traceback
        print(
            f"device-test-results-guard: FAIL (module={CURRENT_MODULE}, rule=internal-error, "
            f"file=-, detail={single_line(error)})"
        )
        return 1


if __name__ == "__main__":
    sys.exit(main())
