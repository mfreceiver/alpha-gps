#!/usr/bin/env python3
"""Take the background location grant away from the app installed on the test devices.

The device tests need the grant to be absent when the runner starts. An install over an earlier
build keeps the grants that build was given, and the test process cannot take the grant away from
itself: the system ends the app's processes after a revoke. So the grant is taken back before the
install, while the app on the device is still the old one. A device without the app, or without
the grant, is left as it is.

The Gradle task ``revokeBackgroundLocationBeforeDeviceTests`` (app/build.gradle.kts) runs this
script; ``revoke_background_location_for_device_tests_test.sh`` self-tests it offline against a
fake adb. Only the standard library is used. Everything fails closed:

- The devices come from ``ANDROID_SERIAL`` (comma separated) or, when ``--reject-task-serial`` is
  not set, ``--serial`` given right after a device test task on the Gradle command line. No serial
  means no run. The Gradle task passes ``--reject-task-serial`` because AGP 9.4.1 crashes on task
  ``--serial``. Two sources that disagree stop the run before anything is written.
- No command enumerates the devices (no ``adb devices``): every adb call names its device with
  ``-s``. The shared test device is used under a rule that forbids finding out which other
  devices are there, so the state of each target is read with ``adb -s <serial> get-state``.
- Every read, write and re-read goes to the user ``am get-current-user`` reports, which is the
  user the test runner uses.
- Every adb call must exit 0 and must end within ``--timeout-seconds``.
- Results are ``denied``, ``not installed``, ``revoked`` and ``skipped: API below minSdk`` (exit
  0), and ``Usage``, ``QueryFailed``, ``RevokeFailed``, ``Timeout`` (exit 1). A state that could
  not be read is never taken as "not granted".
"""

import argparse
import os
import re
import subprocess
import sys

PERMISSION = "android.permission.ACCESS_BACKGROUND_LOCATION"
# The tasks whose ``--serial`` option AGP reads; a project prefix (``:app:``) is allowed.
DEVICE_TEST_TASKS = frozenset(
    {"connectedDebugAndroidTest", "connectedAndroidTest", "connectedCheck"}
)
SUMMARY = "background location before the device tests"
RUNTIME_PERMISSIONS = "runtime permissions:"
# "Packages:" lists every package with two spaces of indent; a report written without that
# section puts the header in column 0. Both are read, and only a header naming the app counts.
PACKAGE_HEADER = re.compile(r"^ *Package \[([^\]]+)\] ")
USER_HEADER = re.compile(r"^( +)User (\d+):(.*)$")
INSTALLED_FLAG = re.compile(r"\binstalled=(true|false)\b")
PERMISSION_STATE = re.compile(r"^\s*" + re.escape(PERMISSION) + r": granted=(true|false)\b")
PACKAGE_LIST_ENTRY = re.compile(r"^package:\S+$")
MANAGED_DEVICE_SUFFIX = "_GradleManagedDevice"


class Failure(Exception):
    """A failed run. ``kind`` is Usage, QueryFailed, RevokeFailed or Timeout."""

    def __init__(self, kind, reason, device=None):
        super().__init__(reason)
        self.kind = kind
        self.reason = reason
        self.device = device


def query_failed(reason):
    return Failure("QueryFailed", reason)


def excerpt(text, limit=200):
    flat = " ".join(text.split())
    return flat if len(flat) <= limit else flat[:limit] + "…"


def indent_of(line):
    return len(line) - len(line.lstrip(" "))


def subsections(body, title):
    """Yields the entries of every block indented deeper than a line that reads ``title``."""
    index = 0
    while index < len(body):
        if body[index].strip() == title:
            base = indent_of(body[index])
            index += 1
            entries = []
            while index < len(body) and (
                not body[index].strip() or indent_of(body[index]) > base
            ):
                entries.append(body[index])
                index += 1
            yield entries
        else:
            index += 1


# --- where the devices come from -------------------------------------------------------------


def checked_serial(value, source):
    if value is None:
        raise Failure("Usage", f"{source} 后面没有跟串号")
    if value.split() != [value]:
        raise Failure("Usage", f"{source} 的串号为空或含空白：{value!r}")
    return value


def serials_from_task_arguments(arguments, reject_task_serial=False):
    """The ``--serial`` values given right after a device test task on the Gradle command line.

    Gradle hands the task names and the task options over in command-line order; an option
    belongs to the task named before it. A ``--serial`` that follows another task would leave it
    open which device AGP runs the tests on, so it is refused rather than ignored.
    """
    serials = []
    after_device_test = False
    index = 0
    while index < len(arguments):
        argument = arguments[index]
        if not argument.startswith("-"):
            after_device_test = argument.rpartition(":")[2] in DEVICE_TEST_TASKS
        elif argument == "--serial":
            value = None
            if index + 1 < len(arguments) and not arguments[index + 1].startswith("-"):
                value = arguments[index + 1]
                index += 1  # the value is not a task name
            if after_device_test:
                if reject_task_serial:
                    raise Failure(
                        "Usage",
                        "当前 AGP 版本不支持在设备测试任务后使用 --serial（会在筛选设备时失败）；"
                        "请改用环境变量 ANDROID_SERIAL=<串号>",
                    )
                serials.append(checked_serial(value, "--serial"))
            else:
                raise Failure(
                    "Usage",
                    "--serial 没有紧跟设备测试任务名（connectedDebugAndroidTest 等），"
                    "无法确定它是哪台设备的；只保留 ANDROID_SERIAL，或把 --serial 移到任务名之后",
                )
        elif argument.startswith("--serial="):
            if after_device_test:
                if reject_task_serial:
                    raise Failure(
                        "Usage",
                        "当前 AGP 版本不支持在设备测试任务后使用 --serial（会在筛选设备时失败）；"
                        "请改用环境变量 ANDROID_SERIAL=<串号>",
                    )
                serials.append(checked_serial(argument[len("--serial="):], "--serial"))
            else:
                raise Failure("Usage", "--serial=… 没有紧跟设备测试任务名，无法确定它是哪台设备的")
        index += 1
    return list(dict.fromkeys(serials))


def serials_from_environment():
    raw = os.environ.get("ANDROID_SERIAL")
    if raw is None or raw == "":
        return []
    # AGP splits ANDROID_SERIAL on ',' without trimming each item, so whitespace inside any item
    # fails to match a real device serial there; reject it here before touching any device.
    items = raw.split(",")
    if "" in items:
        raise Failure("Usage", f"ANDROID_SERIAL 含空项：{raw!r}（多个串号用英文逗号分隔，不能有空项）")
    return [checked_serial(item, "ANDROID_SERIAL") for item in items]


def target_serials(arguments, reject_task_serial=False):
    """The devices to work on, or a Usage failure. Nothing is run before this returns."""
    from_command_line = serials_from_task_arguments(arguments, reject_task_serial=reject_task_serial)
    from_environment = serials_from_environment()
    if not from_command_line and not from_environment:
        hint = (
            "没有指定设备：必须显式设置 ANDROID_SERIAL=<串号>"
            if reject_task_serial
            else "没有指定设备：必须显式设置 ANDROID_SERIAL=<串号>，或在设备测试任务名之后传 "
            "--serial <串号>（如 :app:connectedDebugAndroidTest --serial <串号>）"
        )
        raise Failure("Usage", hint)
    if from_command_line and from_environment and set(from_command_line) != set(from_environment):
        raise Failure(
            "Usage",
            "两个来源的串号不一致，哪台都不动：--serial "
            f"{from_command_line} 与 ANDROID_SERIAL {from_environment}；只保留一个来源，或改成一致",
        )
    return list(dict.fromkeys(from_command_line or from_environment))


# --- adb ---------------------------------------------------------------------------------------


class Device:
    def __init__(self, number, serial):
        self.number = number  # position among the targets, for the report lines
        self.serial = serial


class Adb:
    def __init__(self, path, timeout_seconds):
        self.path = path
        self.timeout_seconds = timeout_seconds

    def run(self, arguments, device=None):
        """Runs one adb command. One that does not end in time is killed and reported."""
        try:
            return subprocess.run(
                [self.path, *arguments],
                capture_output=True,
                text=True,
                errors="replace",
                timeout=self.timeout_seconds,
                check=False,
            )
        except subprocess.TimeoutExpired as error:
            raise Failure(
                "Timeout",
                f"adb {' '.join(arguments)} 在 {self.timeout_seconds:g} 秒内没有结束（超时）",
                device,
            ) from error
        except OSError as error:
            raise Failure(
                "QueryFailed", f"无法运行 adb（{self.path}）：{error.strerror or error}", device
            ) from error


def shell(adb, device, arguments, what, kind="QueryFailed"):
    """``adb -s <serial> shell …``; the exit code decides, not the text."""
    completed = adb.run(["-s", device.serial, "shell", *arguments], device)
    if completed.returncode != 0:
        detail = excerpt((completed.stderr + completed.stdout).strip()) or "没有任何输出"
        raise Failure(kind, f"{what} 退出码 {completed.returncode}：{detail}", device)
    return completed.stdout


def read_state(adb, device):
    """``adb -s <serial> get-state`` names the device, so no other device is found out about.

    adb exits with 1 for a serial it does not know; otherwise it prints the state, and only
    ``device`` means the serial can be read from.
    """
    completed = adb.run(["-s", device.serial, "get-state"], device)
    if completed.returncode != 0:
        detail = excerpt((completed.stderr + completed.stdout).strip()) or "没有任何输出"
        raise query_failed(
            f"adb -s {device.serial} get-state 退出码 {completed.returncode}：{detail}"
        )
    state = completed.stdout.strip()
    if state != "device":
        raise query_failed(f"设备 {device.serial} 的状态是 {state or '空'}，不是 device")


def read_sdk(adb, device):
    output = shell(adb, device, ["getprop", "ro.build.version.sdk"], "getprop ro.build.version.sdk")
    value = output.strip()
    if not re.fullmatch(r"\d+", value) or int(value) == 0:
        raise query_failed(
            f"getprop ro.build.version.sdk 的输出不是正整数：{excerpt(output) or '空'}"
        )
    return int(value)


def read_user(adb, device):
    output = shell(adb, device, ["am", "get-current-user"], "am get-current-user")
    value = output.strip()
    if not re.fullmatch(r"\d+", value):
        raise query_failed(f"am get-current-user 的输出不是用户号：{excerpt(output) or '空'}")
    return int(value)


def is_emulator(adb, device):
    """True when system properties identify an Android emulator (rather than a physical phone)."""
    kernel = shell(adb, device, ["getprop", "ro.kernel.qemu"], "getprop ro.kernel.qemu").strip()
    if kernel == "1":
        return True
    boot = shell(adb, device, ["getprop", "ro.boot.qemu"], "getprop ro.boot.qemu").strip()
    return boot == "1"


def is_managed_device(adb, device):
    """True when ``adb -s <serial> emu avd id`` reports a Gradle managed device.

    Matches AGP's ``AdbHelper.isManagedDevice`` / ``ManagedDeviceUtilsKt.isGradleManagedDevice``:
    ``AdbHelper.getIdForSerial`` keeps the last non-empty, non-``OK`` stdout line regardless of
    process exit code, and ``UtpTestRunner.scheduleTests`` excludes devices whose AVD id ends with
    ``_GradleManagedDevice``. On a physical phone ``emu`` exits non-zero with empty output; on an
    online emulator, failing to read the AVD id raises ``QueryFailed`` rather than guessing.
    """
    completed = adb.run(["-s", device.serial, "emu", "avd", "id"], device)
    device_id = None
    for line in completed.stdout.splitlines():
        stripped = line.strip()
        if stripped and stripped != "OK":
            device_id = stripped
    if device_id is not None and device_id.endswith(MANAGED_DEVICE_SUFFIX):
        return True
    if completed.returncode != 0 or device_id is None or device_id.startswith("KO:"):
        if is_emulator(adb, device):
            raise query_failed(
                f"在线模拟器 {device.serial} 无法读取 AVD 名称（emu avd id 退出码 {completed.returncode}），"
                "无法确认是否为 Gradle 托管设备"
            )
    return False


def is_installed(adb, device, user, app_id):
    output = shell(
        adb, device, ["pm", "list", "packages", "--user", str(user), app_id], "pm list packages"
    )
    filtered_lines = [line for line in output.splitlines() if line.strip()]
    for line in filtered_lines:
        if not PACKAGE_LIST_ENTRY.fullmatch(line):
            raise query_failed(f"pm list packages 过滤查询输出异常：{excerpt(output)}")
    if f"package:{app_id}" in filtered_lines:
        return True
    # Not in the filtered list: the unfiltered list must be valid and must not contradict it.
    every = shell(
        adb, device, ["pm", "list", "packages", "--user", str(user)], "pm list packages（全部）"
    )
    every_lines = [line for line in every.splitlines() if line.strip()]
    if not every_lines or any(not PACKAGE_LIST_ENTRY.fullmatch(line) for line in every_lines):
        raise query_failed("pm list packages 没有列出有效包记录，无法确认应用没有安装")
    if f"package:{app_id}" in every_lines:
        raise query_failed(
            f"pm list packages 过滤查询未列出 {app_id}，但完整列表包含该包，两个查询结果矛盾"
        )
    return False


def parse_permission(text, app_id, user, first_read):
    """Reads the state of PERMISSION for ``user`` out of ``dumpsys package <app_id>`` output.

    Returns the state (``granted``, ``denied`` or ``not installed``) and a note or None. The
    state comes from the ``User <user>:`` block of ``Package [<app_id>]`` only. Where the report
    lists the permission above the user blocks (newer systems do not) or under another user,
    that line says nothing about the user the tests run as.
    """
    if not text.strip():
        raise query_failed("dumpsys package 没有输出")
    if not text.endswith("\n"):
        raise query_failed("dumpsys package 的输出在行尾中断（截断）")
    lines = text.splitlines()

    header = None
    for number, line in enumerate(lines):
        match = PACKAGE_HEADER.match(line)
        if match and match.group(1) == app_id:
            header = number
            break
    if header is None:
        raise query_failed(
            f"dumpsys package 的输出里没有 Package [{app_id}] 段：{excerpt(text) or '空'}"
        )
    base = indent_of(lines[header])
    section_end = len(lines)
    for number in range(header + 1, len(lines)):
        if lines[number].strip() and indent_of(lines[number]) <= base:
            section_end = number
            break
    body = lines[header + 1:section_end]

    user_header = None
    user_line = None
    for offset, line in enumerate(body):
        found = USER_HEADER.match(line)
        if found and found.group(2) == str(user):
            user_header, user_line = offset, found
            break
    if user_header is None:
        raise query_failed(f"Package [{app_id}] 下没有 User {user}: 块")
    user_indent = len(user_line.group(1))
    block_end = len(body)
    for offset in range(user_header + 1, len(body)):
        if body[offset].strip() and indent_of(body[offset]) <= user_indent:
            block_end = offset
            break
    block = body[user_header + 1:block_end]

    installed = INSTALLED_FLAG.search(user_line.group(3))
    if installed is None:
        raise query_failed(f"User {user}: 这一行里没有 installed=：{excerpt(user_line.group(3))}")
    if installed.group(1) == "false":
        raise query_failed(
            f"pm list packages 列出 User {user} 已安装 {app_id}，但 dumpsys package 却写 installed=false，两个查询结果矛盾"
        )

    state = None
    for entries in subsections(block, RUNTIME_PERMISSIONS):
        for entry in entries:
            found = PERMISSION_STATE.match(entry)
            if found:
                state = found.group(1)
    if state == "true":
        return "granted", None
    if state == "false":
        return "denied", None

    raise query_failed(
        f"User {user}: 的 {RUNTIME_PERMISSIONS[:-1]} 里读不到显式的 {PERMISSION}: granted=…"
        + ("" if first_read else "（收权后的复查必须读到显式的 granted=false）")
    )


def read_permission(adb, device, user, app_id, first_read):
    text = shell(adb, device, ["dumpsys", "package", app_id], "dumpsys package")
    return parse_permission(text, app_id, user, first_read)


def revoke(adb, device, user, app_id):
    shell(
        adb,
        device,
        ["pm", "revoke", "--user", str(user), app_id, PERMISSION],
        "pm revoke",
        kind="RevokeFailed",
    )


# --- the run ----------------------------------------------------------------------------------


def read_device(adb, device, options, report):
    """Reads one device and returns (user, "skipped" | "not installed" | "denied" | "granted")."""
    if is_managed_device(adb, device):
        report.outcomes[device.number] = "skipped: Gradle managed device"
        report.note(
            f"device {device.number}: Gradle 托管设备（connected runner 会排除），保持原授权不变"
        )
        return None, "skipped"
    sdk = read_sdk(adb, device)
    if sdk < options.min_sdk:
        # AGP runs no tests on a device below minSdk, so there is nothing to take away.
        report.outcomes[device.number] = "skipped: API below minSdk"
        report.note(
            f"device {device.number}: API {sdk} 低于 minSdk {options.min_sdk}，保持原授权不变"
        )
        return None, "skipped"
    user = read_user(adb, device)
    if not is_installed(adb, device, user, options.application_id):
        return user, "not installed"
    state, note = read_permission(adb, device, user, options.application_id, first_read=True)
    if note:
        report.note(f"device {device.number}: {note}")
    return user, state


class Report:
    def __init__(self):
        self.targets = []
        self.outcomes = {}

    def note(self, text):
        print(text, file=sys.stderr)

    def lines(self, failure):
        lines = []
        for device in self.targets:
            if failure is not None and failure.device is device:
                lines.append(f"device {device.number}: {failure.kind}: {failure.reason}")
            elif device.number in self.outcomes:
                lines.append(f"device {device.number}: {self.outcomes[device.number]}")
            elif failure is not None:
                lines.append(f"device {device.number}: untouched")
        return lines


def run(options, report):
    report.targets = [
        Device(number, serial)
        for number, serial in enumerate(
            target_serials(options.gradle_arg, reject_task_serial=options.reject_task_serial), 1
        )
    ]
    adb = Adb(options.adb, options.timeout_seconds)

    # Everything is read for every device before anything is written anywhere, so a failure in
    # this part leaves every device as it is.
    for device in report.targets:
        try:
            read_state(adb, device)
        except Failure as failure:
            raise Failure(failure.kind, failure.reason, device) from failure
    to_revoke = []
    for device in report.targets:
        try:
            user, state = read_device(adb, device, options, report)
        except Failure as failure:
            raise Failure(failure.kind, failure.reason, device) from failure
        if state == "skipped":
            continue
        if state == "not installed":
            report.outcomes[device.number] = "not installed"
        elif state == "denied":
            report.outcomes[device.number] = "denied"
        else:
            to_revoke.append((device, user))

    for device, user in to_revoke:
        revoke(adb, device, user, options.application_id)
        try:
            state, _ = read_permission(
                adb, device, user, options.application_id, first_read=False
            )
        except Failure as failure:
            raise Failure(
                failure.kind, f"收权后复查没有读到显式的 granted=false：{failure.reason}", device
            ) from failure
        if state != "denied":
            seen = {"granted": "仍是 granted=true", "not installed": "应用已不在这个用户下"}
            raise Failure("RevokeFailed", f"收权后复查读到的不是 granted=false（{seen[state]}）", device)
        report.outcomes[device.number] = "revoked"


def positive_int(text):
    value = int(text)
    if value <= 0:
        raise ValueError
    return value


def positive_float(text):
    value = float(text)
    if value <= 0:
        raise ValueError
    return value


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise Failure("Usage", f"参数错误：{message}")


def parse_arguments(argv):
    parser = Parser(description="Take the background location grant away before the device tests.")
    parser.add_argument("--adb", required=True, help="path of the adb executable")
    parser.add_argument("--application-id", required=True, help="the app to check")
    parser.add_argument("--min-sdk", required=True, type=positive_int, help="AGP's minSdk")
    parser.add_argument(
        "--gradle-arg",
        action="append",
        default=[],
        metavar="ARG",
        help="one argument of the Gradle command line, in order; repeat for each, "
        "always as --gradle-arg=<value> so that a value may start with -",
    )
    parser.add_argument(
        "--timeout-seconds",
        type=positive_float,
        default=60.0,
        help="limit for each adb call (default 60)",
    )
    parser.add_argument(
        "--reject-task-serial",
        action="store_true",
        help="fail before touching devices when --serial follows a device test task",
    )
    return parser.parse_args(argv)


def main():
    report = Report()
    try:
        options = parse_arguments(sys.argv[1:])
        run(options, report)
    except Failure as failure:
        for line in report.lines(failure):
            print(line)
        print(f"{SUMMARY}: FAIL ({failure.kind}: {failure.reason})")
        return 1
    for line in report.lines(None):
        print(line)
    results = ", ".join(
        f"device {device.number}: {report.outcomes[device.number]}" for device in report.targets
    )
    print(f"{SUMMARY}: PASS ({results})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
