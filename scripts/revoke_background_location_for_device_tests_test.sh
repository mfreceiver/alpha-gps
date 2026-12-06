#!/usr/bin/env bash
# revoke_background_location_for_device_tests.py 自测：纯离线，不运行真实 adb，不碰模拟器 / 真机，不用网络。
# 假 adb 是一个 python3 脚本：命令行与真 adb 相同，状态来自 FAKE_ADB_STATE_DIR（devices.out 是已知的设备及其状态，
# 只有带 -s <串号> 的命令能查到；<串号>.sdk / .user / .packages / .dumpsys 是每台设备的应答；
# <键>.out / .exit / .err / .hang 覆盖任意一条应答，.hang 是 stdout 保持打开的秒数），每次调用追加进 calls.jsonl，
# pm revoke 成功后写 <串号>.revoked。假 adb 不认识不带 -s 的命令（包括 adb devices）。
# 每个场景除了看输出，还数调用日志做反向证伪：没参与的设备零调用、失败时零次 pm revoke、被写过的设备留有标记。
#   场景 1  设备状态逐台用 adb -s <串号> get-state 读取，从不枚举设备（emu-1 在线、emu-2 离线）→ 只动 emu-1
#   场景 2  ANDROID_SERIAL=emu-1,emu-2 → 分别收到 -s emu-1 与 -s emu-2
#   场景 3  重复 --serial 通过；ANDROID_SERIAL=emu-1 + --serial emu-2 冲突 → 非零、零次 pm revoke
#   场景 4  没参与运行的设备不受影响；不指定设备 → 非零；API 29 与托管设备 → 跳过；目标离线 / 不在线
#   场景 5  五种结果：Denied / Revoked / NotInstalled / QueryFailed / RevokeFailed
#   场景 6  真超时：假 adb 挂起（stdout 保持打开）+ --timeout-seconds 1 → 非零、4 秒内返回
#   场景 7  多用户：am get-current-user = 10 时只对 User 10 读、写、验
#   场景 8  --serial 的归属、--reject-task-serial（Gradle 入口拦截）与 ANDROID_SERIAL 的格式
#   场景 9  dumpsys 输出里包不存在 / 没有 User 块 / 输出截断 / 缺行 → QueryFailed
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
SCRIPT=$HERE/revoke_background_location_for_device_tests.py

TMP=$(mktemp -d)
trap 'rm -rf -- "$TMP"' EXIT

APP_ID=com.example.app
PERMISSION=android.permission.ACCESS_BACKGROUND_LOCATION
FAKE_ADB=$TMP/bin/adb
STATE=$TMP/state
OUT=$TMP/stdout
ERR=$TMP/stderr
PASS=0; FAILED=0
RC=0; ELAPSED=0
unset ANDROID_SERIAL

check() { # check <desc> <命令...>
  local desc=$1; shift
  if "$@"; then PASS=$((PASS+1)); echo "ok   - $desc"
  else FAILED=$((FAILED+1)); echo "FAIL - $desc"; fi
}

mkdir -p -- "$TMP/bin" "$STATE"
cat > "$FAKE_ADB" <<'PY'
#!/usr/bin/env python3
"""假 adb：命令行与真 adb 相同，状态来自 FAKE_ADB_STATE_DIR，每次调用追加进 calls.jsonl。"""
import json
import os
import sys
import time

PERMISSION = "android.permission.ACCESS_BACKGROUND_LOCATION"
STATE = os.environ["FAKE_ADB_STATE_DIR"]
ARGS = sys.argv[1:]


def read(name, default=""):
    try:
        with open(os.path.join(STATE, name), encoding="utf-8") as handle:
            return handle.read()
    except FileNotFoundError:
        return default


def answer(key, text):
    """答一条命令，输出 text；<键>.out 整体替换输出，<键>.exit / .err / .hang 改退出码、stderr 与挂起秒数。"""
    hang = read(key + ".hang")
    if hang:
        time.sleep(float(hang))
    sys.stdout.write(read(key + ".out", text))
    sys.stdout.flush()
    sys.stderr.write(read(key + ".err"))
    sys.stderr.flush()
    sys.exit(int(read(key + ".exit", "0").strip() or "0"))


with open(os.path.join(STATE, "calls.jsonl"), "a", encoding="utf-8") as log:
    log.write(json.dumps({"args": ARGS}) + "\n")

if ARGS[:1] != ["-s"] or len(ARGS) < 3:
    # 不指名设备的命令（adb devices、-e、-d …）一律不认识：被测脚本不该发这种命令。
    sys.stderr.write("fake adb: unexpected command without -s <serial>: %r\n" % (ARGS,))
    sys.exit(2)

SERIAL, CMD = ARGS[1], ARGS[2:]
DEVICES = {}
for line in read("devices.out", "List of devices attached\n\n").splitlines():
    fields = line.split()
    if len(fields) == 2:
        DEVICES[fields[0]] = fields[1]
if CMD == ["get-state"]:
    if SERIAL not in DEVICES:
        sys.stderr.write("adb: device '%s' not found\n" % SERIAL)
        sys.exit(1)
    answer(SERIAL + ".getstate", DEVICES[SERIAL] + "\n")
if DEVICES.get(SERIAL) != "device":
    sys.stderr.write("fake adb: not an online device: %r (known: %s)\n" % (ARGS, sorted(DEVICES)))
    sys.exit(1)
if CMD == ["emu", "avd", "id"]:
    answer(SERIAL + ".emuid", read(SERIAL + ".emuid", f"{SERIAL}\nOK\n"))
if not CMD or CMD[0] != "shell":
    sys.stderr.write("fake adb: unexpected command %r\n" % (ARGS,))
    sys.exit(2)
CMD = CMD[1:]

if CMD == ["getprop", "ro.build.version.sdk"]:
    answer(SERIAL + ".sdk", read(SERIAL + ".sdk", "35\n"))
if CMD == ["getprop", "ro.kernel.qemu"]:
    default_qemu = "1\n" if SERIAL.startswith(("emu", "emulator-")) else "\n"
    answer(SERIAL + ".qemu", read(SERIAL + ".qemu", default_qemu))
if CMD == ["getprop", "ro.boot.qemu"]:
    default_qemu = "1\n" if SERIAL.startswith(("emu", "emulator-")) else "\n"
    answer(SERIAL + ".boot_qemu", read(SERIAL + ".boot_qemu", default_qemu))
if CMD == ["am", "get-current-user"]:
    answer(SERIAL + ".user", read(SERIAL + ".user", "0\n"))
if CMD[:4] == ["pm", "list", "packages", "--user"] and len(CMD) in (5, 6):
    packages = read(SERIAL + ".packages", "package:android\n")
    key = SERIAL + ".list"
    if len(CMD) == 6:  # pm list packages <过滤串> 只留含该串的行
        packages = "".join(line + "\n" for line in packages.splitlines() if CMD[5] in line)
        if os.path.exists(os.path.join(STATE, SERIAL + ".list.filtered.out")):
            key = SERIAL + ".list.filtered"
    answer(key, packages)
if CMD[:2] == ["dumpsys", "package"] and len(CMD) == 3:
    text = read(SERIAL + ".dumpsys", "")
    if os.path.exists(os.path.join(STATE, SERIAL + ".revoked")):
        # 收权之后：优先用 <串号>.dumpsys.after，否则把 granted=true 翻成 false
        text = read(SERIAL + ".dumpsys.after",
                    text.replace(PERMISSION + ": granted=true", PERMISSION + ": granted=false"))
        answer(SERIAL + ".dumpsys.after", text)
    answer(SERIAL + ".dumpsys", text)
if CMD[:3] == ["pm", "revoke", "--user"] and len(CMD) == 6:
    hang = read(SERIAL + ".revoke.hang")
    if hang:
        time.sleep(float(hang))
    code = read(SERIAL + ".revoke.exit", "0").strip() or "0"
    sys.stderr.write(read(SERIAL + ".revoke.err"))
    if code == "0":
        open(os.path.join(STATE, SERIAL + ".revoked"), "w").close()
    sys.exit(int(code))
sys.stderr.write("fake adb: unexpected shell command %r\n" % (ARGS,))
sys.exit(2)
PY
chmod +x -- "$FAKE_ADB"
export FAKE_ADB_STATE_DIR=$STATE

# --- 夹具 -------------------------------------------------------------------------------------

new_state() { # 清掉上一场景的设备状态与调用日志
  rm -rf -- "$STATE"; mkdir -p -- "$STATE"
  printf 'List of devices attached\n\n' > "$STATE/devices.out"
}

online() { # online <串号> [API]：登记一台在线设备（API 默认 35）
  printf '%s\tdevice\n' "$1" >> "$STATE/devices.out"
  printf '%s\n' "${2:-35}" > "$STATE/$1.sdk"
}

granted() { # granted <串号> <顶层> <User 0> [User 10]：dumpsys package 输出，三个层级的 granted 各给一个值
  local serial=$1 top=$2 user0=$3 user10=${4:-}
  {
    # 形状取自真实设备的 dumpsys package 输出：Packages: 之下的包头缩进两格，权限只在各个 User 块里；
    # 顶层那一段 runtime permissions 新系统已经没有，保留它是为了测「只看用户块」。
    cat <<EOF
  Package [$APP_ID] (2b0bae0):
    appId=10296
    pkg=Package{52b604 $APP_ID}
    versionCode=45 minSdk=31 targetSdk=37
    requested permissions:
      android.permission.ACCESS_COARSE_LOCATION
      android.permission.ACCESS_FINE_LOCATION
      $PERMISSION
    install permissions:
      android.permission.INTERNET: granted=true
    runtime permissions:
      android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[GRANTED_BY_DEFAULT]
      $PERMISSION: granted=$top, flags=[ USER_SET|USER_FIXED]
    User 0: ceDataInode=360782 deDataInode=98672 installed=true hidden=false suspended=false stopped=true notLaunched=true enabled=0 instant=false virtual=false
      gids=[3003]
      runtime permissions:
        android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[ USER_SET|USER_FIXED]
        android.permission.ACCESS_FINE_LOCATION: granted=true, flags=[ USER_SENSITIVE_WHEN_GRANTED]
        $PERMISSION: granted=$user0, flags=[ USER_SET|USER_FIXED]
EOF
    if [ -n "$user10" ]; then
      cat <<EOF
    User 10: ceDataInode=5678 installed=true hidden=false suspended=false stopped=true notLaunched=false enabled=0 instant=false
      gids=[3002, 3003]
      runtime permissions:
        $PERMISSION: granted=$user10, flags=[ USER_SET|USER_FIXED]
EOF
    fi
    printf 'Package Changes:\n  Sequence number=7\nDexopt state:\n'
  } > "$STATE/$serial.dumpsys"
  printf 'package:android\npackage:%s\n' "$APP_ID" > "$STATE/$serial.packages"
}

fresh_granted() { # fresh_granted：一台在线、已安装、User 0 已授权的设备 emu-1
  new_state
  online emu-1
  granted emu-1 true true
}

cut_after() { # cut_after <串号> <行数> [no-newline]：dumpsys 输出只留前若干行；no-newline 时最后一行没有换行
  head -n "$2" "$STATE/$1.dumpsys" > "$STATE/$1.cut"
  mv "$STATE/$1.cut" "$STATE/$1.dumpsys"
  [ "${3:-}" != "no-newline" ] || truncate -s -1 "$STATE/$1.dumpsys"
}

run() { # run [VAR=value ...] -- [脚本参数 ...]：跑一次被测脚本；RC 退出码、ELAPSED 耗时（秒）、$OUT / $ERR 输出
  local assignments=() started=$SECONDS
  while [ $# -gt 0 ] && [ "$1" != "--" ]; do assignments+=("$1"); shift; done
  shift
  env "${assignments[@]}" timeout 10 python3 "$SCRIPT" --adb "$FAKE_ADB" --application-id "$APP_ID" --min-sdk 31 "$@" > "$OUT" 2> "$ERR"
  RC=$?
  ELAPSED=$((SECONDS - started))
}

calls() { # calls <连续的参数片段 ...>：参数里含这段连续片段的调用次数
  python3 - "$STATE/calls.jsonl" "$@" <<'PY'
import json, os, sys
log, want = sys.argv[1], sys.argv[2:]
count = 0
if os.path.exists(log):
    for line in open(log, encoding="utf-8"):
        args = json.loads(line)["args"]
        count += any(args[i:i + len(want)] == want for i in range(len(args)))
print(count)
PY
}

explicit_only() { # 每一条 adb 调用都以「-s <串号>」开头：从不枚举设备，从不发不指名设备的命令
  python3 - "$STATE/calls.jsonl" <<'PY'
import json, os, sys
ok = True
if os.path.exists(sys.argv[1]):
    for line in open(sys.argv[1], encoding="utf-8"):
        args = json.loads(line)["args"]
        ok &= len(args) >= 3 and args[0] == "-s" and args[1].split() == [args[1]]
sys.exit(0 if ok else 1)
PY
}

reads_before_writes() { # reads_before_writes <台数>：这 <台数> 台设备各自的第一次 dumpsys 都在第一次 pm revoke 之前
  python3 - "$STATE/calls.jsonl" "$1" <<'PY'
import json, sys
calls = [json.loads(line)["args"] for line in open(sys.argv[1], encoding="utf-8")]
first_write = next((i for i, a in enumerate(calls) if "revoke" in a), None)
first_read = {}
for i, a in enumerate(calls):
    if "dumpsys" in a:
        first_read.setdefault(a[1], i)
ok = first_write is not None and len(first_read) == int(sys.argv[2]) and all(i < first_write for i in first_read.values())
sys.exit(0 if ok else 1)
PY
}

last_line() { tail -n 1 "$OUT"; }
on_device() { [ "$(calls -s "$1")" -gt 0 ]; }
off_device() { [ "$(calls -s "$1")" -eq 0 ]; }
no_calls() { [ ! -e "$STATE/calls.jsonl" ]; }
no_revoke() { [ "$(calls shell pm revoke)" -eq 0 ]; }
no_pass() { ! grep -q 'before the device tests: PASS' "$OUT"; }
mentions() { grep -q -- "$1" "$OUT" "$ERR"; }
untouched() { [ ! -e "$STATE/$1.revoked" ]; }
passed_with() { [ $RC -eq 0 ] && [[ "$(last_line)" == *"PASS ($1)" ]]; }  # 成功，末行列出这些设备结果
fails_with() { [ $RC -ne 0 ] && [[ "$(last_line)" == *"FAIL ($1"* ]]; }  # 失败，末行带这一类原因
refused() { [ $RC -ne 0 ] && no_pass && no_calls; }                       # 写之前拒绝：没有发起任何 adb 调用
refused_before_write() { [ $RC -ne 0 ] && no_pass && no_revoke; }          # 失败，且没有写过任何设备
timed_out() { [ $RC -ne 0 ] && [ $RC -ne 124 ] && mentions "超时" && [ $ELAPSED -lt 4 ]; }

# --- 场景 -------------------------------------------------------------------------------------

echo "== 场景 1: 设备状态逐台用 adb -s <串号> get-state 读取，从不枚举设备（emu-1 在线、emu-2 离线） =="
new_state
printf 'List of devices attached\nemu-1\tdevice\nemu-2\toffline\n\n' > "$STATE/devices.out"
granted emu-1 true true
run ANDROID_SERIAL=emu-1 --
check "目标串号精确是 emu-1：PASS (device 1: revoked)" passed_with "device 1: revoked"
check "emu-1 收到过 -s emu-1" on_device emu-1
check "emu-1 的在线状态是用 -s emu-1 get-state 读的，只读一次" [ "$(calls -s emu-1 get-state)" -eq 1 ]
check "每一条 adb 调用都以 -s <串号> 开头（没有 adb devices 这类不指名设备的调用）" explicit_only
check "离线的 emu-2 不是目标：零调用" off_device emu-2
check "离线的 emu-2 没有被写" untouched emu-2

echo "== 场景 2: ANDROID_SERIAL 是逗号分隔的列表 =="
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 false false
run ANDROID_SERIAL=emu-1,emu-2 --
check "两台各有结果：PASS (device 1: revoked, device 2: denied)" passed_with "device 1: revoked, device 2: denied"
check "emu-1 收到 -s emu-1" on_device emu-1
check "emu-2 收到 -s emu-2" on_device emu-2
check "没有 -s \"emu-1,emu-2\"" off_device "emu-1,emu-2"
check "每一条 adb 调用都以 -s <串号> 开头" explicit_only
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
run ANDROID_SERIAL="emu-1, emu-2" --
check "含空白的逗号项（emu-1, emu-2，AGP 不修剪直接失配）：FAIL (Usage" fails_with "Usage"
check "…：没有任何 adb 调用，两台初始已授予都不动" no_calls
check "…：emu-1 没有被写" untouched emu-1
check "…：emu-2 没有被写" untouched emu-2
run ANDROID_SERIAL=" emu-1" --
check "前导空白的串号（ emu-1）：拒绝且没有任何 adb 调用" refused
check "…：emu-1 没有被写" untouched emu-1
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
run ANDROID_SERIAL=emu-1,emu-2 --
check "两台都要收权：PASS (device 1: revoked, device 2: revoked)" passed_with "device 1: revoked, device 2: revoked"
check "两台都是先读完才开始写（各自的第一次 dumpsys 都在第一次 pm revoke 之前）" reads_before_writes 2
run ANDROID_SERIAL=emu-1,emu-1 --
check "重复项只算一台：PASS (device 1: denied)" passed_with "device 1: denied"

echo "== 场景 3: 重复 --serial 通过；两个来源冲突 =="
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 false false
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1 --gradle-arg=--serial --gradle-arg=emu-2
check "只靠命令行的两个 --serial：PASS (device 1: revoked, device 2: denied)" passed_with "device 1: revoked, device 2: denied"
check "emu-1 收到 -s emu-1" on_device emu-1
check "emu-2 收到 -s emu-2" on_device emu-2
check "没有 -s \"emu-1,emu-2\"" off_device "emu-1,emu-2"
new_state
online emu-1
granted emu-1 true true
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1 --gradle-arg=--serial --gradle-arg=emu-1
check "重复的 --serial emu-1 只算一台：PASS (device 1: revoked)" passed_with "device 1: revoked"
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
run ANDROID_SERIAL=emu-1 -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-2
check "冲突（ANDROID_SERIAL=emu-1 + --serial emu-2）：FAIL (Usage" fails_with "Usage"
check "冲突：pm revoke 次数 = 0" no_revoke
check "冲突：没有任何 adb 调用，两台都不动" no_calls
check "冲突：emu-1 没有被写" untouched emu-1
check "冲突：emu-2 没有被写" untouched emu-2
run ANDROID_SERIAL=emu-2,emu-1 -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1 --gradle-arg=--serial --gradle-arg=emu-2
check "两个来源是同一集合（顺序不同）：不算冲突" passed_with "device 1: revoked, device 2: revoked"
run ANDROID_SERIAL=emu-1 -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1
check "两个来源完全一致：通过" passed_with "device 1: denied"
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
run ANDROID_SERIAL=emu-1 -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-2 --gradle-arg=--serial --gradle-arg=emu-1
check "命令行是环境变量的超集：FAIL (Usage" fails_with "Usage"
check "超集冲突：没有任何 adb 调用" no_calls

echo "== 场景 4: 没参与运行的设备不受影响；不指定设备；API 低于 minSdk =="
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
run ANDROID_SERIAL=emu-1 --
check "只指定 emu-1：PASS (device 1: revoked)" passed_with "device 1: revoked"
check "没指定的 emu-2 零调用" off_device emu-2
check "没指定的 emu-2 没有被写" untouched emu-2
check "pm revoke 恰好一次" [ "$(calls shell pm revoke)" -eq 1 ]
fresh_granted
run --
check "不指定设备：FAIL (Usage" fails_with "Usage"
check "不指定设备：提示必须显式设置 ANDROID_SERIAL" mentions "ANDROID_SERIAL"
check "不指定设备：没有任何 adb 调用" no_calls
check "不指定设备：没有被写" untouched emu-1
run ANDROID_SERIAL="   " --
check "只有空白的 ANDROID_SERIAL 也算没指定：拒绝" refused
new_state
online emu-1; online emu-old 29
granted emu-1 true true; granted emu-old true true
run ANDROID_SERIAL=emu-old,emu-1 --
check "API 29 的那台跳过：PASS (device 1: skipped: API below minSdk, device 2: revoked)" passed_with "device 1: skipped: API below minSdk, device 2: revoked"
check "记一行「API 低于 minSdk，保持原授权不变」" mentions "API 29 低于 minSdk 31，保持原授权不变"
check "跳过的那台没有 pm 调用" [ "$(calls -s emu-old shell pm)" -eq 0 ]
check "跳过的那台没有被写" untouched emu-old
check "pm revoke 只发生在 emu-1 上" [ "$(calls -s emu-1 shell pm revoke)" -eq 1 ]
new_state
online emu-managed; online emu-1
granted emu-managed true true; granted emu-1 true true
printf 'Pixel_35_GradleManagedDevice\nOK\n' > "$STATE/emu-managed.emuid"
run ANDROID_SERIAL=emu-managed,emu-1 --
check "Gradle 托管设备跳过，真实模拟器正常收权：PASS" passed_with "device 1: skipped: Gradle managed device, device 2: revoked"
check "托管设备没有任何 shell 调用" [ "$(calls -s emu-managed shell)" -eq 0 ]
check "托管设备没有被写" untouched emu-managed
check "只对真实模拟器执行一次 pm revoke" [ "$(calls shell pm revoke)" -eq 1 ]
new_state
online emu-managed; online emu-1
granted emu-managed true true; granted emu-1 true true
printf 'Pixel_35_GradleManagedDevice\nOK\n' > "$STATE/emu-managed.emuid.out"
printf '1' > "$STATE/emu-managed.emuid.exit"
run ANDROID_SERIAL=emu-managed,emu-1 --
check "托管 AVD 名且 emu avd id 退出 1 时仍识别为托管设备并跳过：PASS" passed_with "device 1: skipped: Gradle managed device, device 2: revoked"
check "托管设备没有任何 shell 调用（退出码不掩盖托管名）" [ "$(calls -s emu-managed shell)" -eq 0 ]
check "托管设备没有被写" untouched emu-managed
check "普通模拟器仍执行一次 pm revoke" [ "$(calls -s emu-1 shell pm revoke)" -eq 1 ]
new_state
online emu-broken
granted emu-broken true true
: > "$STATE/emu-broken.emuid.out"
printf '1' > "$STATE/emu-broken.emuid.exit"
run ANDROID_SERIAL=emu-broken --
check "在线模拟器读不到 AVD 名称（emu avd id 退出 1 且无输出）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：零次 pm revoke" no_revoke
check "…：设备没有被写" untouched emu-broken
new_state
online phone-1
granted phone-1 true true
: > "$STATE/phone-1.emuid.out"
printf '1' > "$STATE/phone-1.emuid.exit"
run ANDROID_SERIAL=phone-1 --
check "真机 emu avd id 空输出且退出 1（非模拟器）仍正常收权：PASS" passed_with "device 1: revoked"
check "真机恰好一次 pm revoke" [ "$(calls -s phone-1 shell pm revoke)" -eq 1 ]
new_state
online emu-1
printf 'emu-2\toffline\n' >> "$STATE/devices.out"
granted emu-1 true true; granted emu-2 true true
run ANDROID_SERIAL=emu-2 --
check "目标是离线设备：FAIL (QueryFailed" fails_with "QueryFailed"
check "目标是离线设备：只读过它的 get-state，没有任何 shell 调用" [ "$(calls -s emu-2 shell)" -eq 0 ]
check "目标是离线设备：零次 pm revoke" no_revoke
run ANDROID_SERIAL=emu-9 --
check "目标不在线（get-state 退出码 1，device not found）：FAIL (QueryFailed" fails_with "QueryFailed"
check "目标不在线：没有任何 shell 调用" [ "$(calls -s emu-9 shell)" -eq 0 ]
check "目标不在线：每一条 adb 调用都以 -s <串号> 开头" explicit_only
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
online emu-3
: > "$STATE/emu-3.sdk"                 # 在线，但 getprop 没有输出
run ANDROID_SERIAL=emu-1,emu-3 --
check "多台里有一台读不出 API（getprop 没有输出）：FAIL (QueryFailed" fails_with "QueryFailed"
check "多台里有一台读不出：零次 pm revoke（只读阶段对全部目标做完才开始写）" no_revoke
check "多台里有一台读不出：已读过的那台没有被写" untouched emu-1

echo "== 场景 5: 五种结果：Denied / Revoked / NotInstalled / QueryFailed / RevokeFailed =="
new_state
online emu-1
granted emu-1 false false
run ANDROID_SERIAL=emu-1 --
check "Denied：PASS (device 1: denied)" passed_with "device 1: denied"
check "Denied：零次 pm revoke" no_revoke
check "Denied：没有被写" untouched emu-1
fresh_granted
run ANDROID_SERIAL=emu-1 --
check "Revoked：PASS (device 1: revoked)" passed_with "device 1: revoked"
check "Revoked：恰好一次 pm revoke --user 0 <应用> <权限>" [ "$(calls shell pm revoke --user 0 "$APP_ID" "$PERMISSION")" -eq 1 ]
check "Revoked：dumpsys 读了两次（收权前、复查）" [ "$(calls shell dumpsys package "$APP_ID")" -eq 2 ]
check "Revoked：先读完才开始写" reads_before_writes 1
new_state
online emu-1
printf 'package:android\n' > "$STATE/emu-1.packages"
run ANDROID_SERIAL=emu-1 --
check "NotInstalled：PASS (device 1: not installed)" passed_with "device 1: not installed"
check "NotInstalled：零次写（pm revoke = 0）" no_revoke
check "NotInstalled：没有读 dumpsys" [ "$(calls shell dumpsys)" -eq 0 ]
fresh_granted
printf '1' > "$STATE/emu-1.dumpsys.exit"; printf 'error: device offline\n' > "$STATE/emu-1.dumpsys.err"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（dumpsys 退出码 1，设备离线）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：零次 pm revoke" no_revoke
fresh_granted
: > "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（dumpsys 没有输出）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
printf '1' > "$STATE/emu-1.getstate.exit"; printf 'error: cannot connect to daemon\n' > "$STATE/emu-1.getstate.err"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（get-state 退出码 1）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：没有任何 shell 调用" [ "$(calls shell)" -eq 0 ]
fresh_granted
printf '' > "$STATE/emu-1.sdk"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（getprop 没有输出）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm 调用" [ "$(calls shell pm)" -eq 0 ]
fresh_granted
printf 'Error: no user\n' > "$STATE/emu-1.user"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（am get-current-user 不是用户号）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm 调用" [ "$(calls shell pm)" -eq 0 ]
fresh_granted
printf '1' > "$STATE/emu-1.list.exit"; printf 'Error: service list_packages failed\n' > "$STATE/emu-1.list.err"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（pm list packages 退出码 1）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次写" refused_before_write
fresh_granted
printf '1\n' > "$STATE/emu-1.packages"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（pm list packages 的完整列表里没有任何 package: 行）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次写" refused_before_write
fresh_granted
: > "$STATE/emu-1.list.filtered.out"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（过滤列表为空，但完整列表明确含目标包）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：零次写（不误判为未安装）" refused_before_write
check "…：错误信息点明两个查询矛盾" mentions "矛盾"
fresh_granted
printf 'package:\n' > "$STATE/emu-1.packages"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（完整列表只有空包名 package:）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次写" refused_before_write
fresh_granted
printf 'Error: unexpected stdout\n' > "$STATE/emu-1.list.out"
run ANDROID_SERIAL=emu-1 --
check "QueryFailed（过滤列表输出非 package: 行但退出 0）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次写" refused_before_write
fresh_granted
printf '1' > "$STATE/emu-1.revoke.exit"; printf 'Operation not allowed: java.lang.SecurityException\n' > "$STATE/emu-1.revoke.err"
run ANDROID_SERIAL=emu-1 --
check "RevokeFailed（pm revoke 退出码 1）：FAIL (RevokeFailed" fails_with "RevokeFailed"
check "…：不输出成功字样" no_pass
check "…：pm revoke 只试了一次" [ "$(calls shell pm revoke)" -eq 1 ]
fresh_granted
cp "$STATE/emu-1.dumpsys" "$STATE/emu-1.dumpsys.after"
run ANDROID_SERIAL=emu-1 --
check "RevokeFailed（pm revoke 退出 0 但复查仍是 granted=true）：FAIL (RevokeFailed" fails_with "RevokeFailed"
check "…：不输出成功字样" no_pass
fresh_granted
printf '1' > "$STATE/emu-1.dumpsys.after.exit"; printf 'error: device offline\n' > "$STATE/emu-1.dumpsys.after.err"
run ANDROID_SERIAL=emu-1 --
check "收权后设备离线（复查的 dumpsys 退出码 1）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：原因说明是收权后复查" mentions "收权后复查"
fresh_granted
run ANDROID_SERIAL=emu-1 -- --adb "$TMP/no-such-adb"
check "QueryFailed（adb 路径不存在）：FAIL (QueryFailed" fails_with "QueryFailed"

echo "== 场景 6: 真超时：假 adb 挂起（stdout 保持打开）+ --timeout-seconds 1 =="
fresh_granted
printf '10' > "$STATE/emu-1.getstate.hang"
run ANDROID_SERIAL=emu-1 -- --timeout-seconds 1
check "get-state 挂起：非零、输出含超时原因、1 秒上限在 4 秒内返回" timed_out
check "…：不输出成功字样" no_pass
check "…：没有被写" untouched emu-1
fresh_granted
printf '10' > "$STATE/emu-1.dumpsys.hang"
run ANDROID_SERIAL=emu-1 -- --timeout-seconds 1
check "dumpsys 挂起：非零、输出含超时原因、4 秒内返回" timed_out
check "…：零次 pm revoke（挂起发生在只读阶段，写还没有开始）" no_revoke
fresh_granted
printf '10' > "$STATE/emu-1.emuid.hang"
run ANDROID_SERIAL=emu-1 -- --timeout-seconds 1
check "emu avd id 挂起：非零、输出含超时原因、4 秒内返回" timed_out
check "…：零次 pm revoke" no_revoke
fresh_granted
printf '10' > "$STATE/emu-1.revoke.hang"
run ANDROID_SERIAL=emu-1 -- --timeout-seconds 1
check "pm revoke 挂起：非零、输出含超时原因、4 秒内返回" timed_out
check "…：不输出成功字样" no_pass

echo "== 场景 7: 多用户：am get-current-user = 10 时只对 User 10 读、写、验 =="
new_state
online emu-1
printf '10\n' > "$STATE/emu-1.user"
granted emu-1 true true false
run ANDROID_SERIAL=emu-1 --
check "A（User 0 granted=true、User 10 granted=false）：PASS (device 1: denied)" passed_with "device 1: denied"
check "A：零次 pm revoke" no_revoke
new_state
online emu-1
printf '10\n' > "$STATE/emu-1.user"
granted emu-1 false false true
run ANDROID_SERIAL=emu-1 --
check "B（顶层 false、User 0 false、User 10 true）：PASS (device 1: revoked)" passed_with "device 1: revoked"
check "B：恰好一次 pm revoke --user 10 <应用> <权限>" [ "$(calls shell pm revoke --user 10 "$APP_ID" "$PERMISSION")" -eq 1 ]
check "B：没有针对 User 0 的 pm revoke" [ "$(calls shell pm revoke --user 0)" -eq 0 ]
check "B：pm list packages 带 --user 10" [ "$(calls -s emu-1 shell pm list packages --user 10 "$APP_ID")" -eq 1 ]
check "B：dumpsys 读了两次（收权前、复查）" [ "$(calls shell dumpsys package "$APP_ID")" -eq 2 ]
new_state
online emu-1
printf '10\n' > "$STATE/emu-1.user"
granted emu-1 true true true
cp "$STATE/emu-1.dumpsys" "$STATE/first.dumpsys"
granted emu-1 true false true           # 收权之后：User 0 是 false 而 User 10 仍是 true
mv "$STATE/emu-1.dumpsys" "$STATE/emu-1.dumpsys.after"
mv "$STATE/first.dumpsys" "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "复查只看 User 10（User 10 仍 granted=true）：FAIL (RevokeFailed" fails_with "RevokeFailed"
check "…：不输出成功字样" no_pass

echo "== 场景 8: --serial 的归属（只认紧跟设备测试任务名）与 ANDROID_SERIAL 的格式 =="
new_state
online emu-1; online emu-2
granted emu-1 true true; granted emu-2 true true
run -- --gradle-arg=:app:lint --gradle-arg=--serial --gradle-arg=emu-1
check "--serial 跟在别的任务之后（两个来源都空）：FAIL (Usage" fails_with "Usage"
check "…：没有任何 adb 调用" no_calls
run ANDROID_SERIAL=emu-2 -- --gradle-arg=:app:lint --gradle-arg=--serial --gradle-arg=emu-1
check "…：环境变量另指一台时也不猜归属（拒绝，两台都不动）" refused
run ANDROID_SERIAL=emu-1 -- --gradle-arg=:app:lint --gradle-arg=--serial --gradle-arg=emu-1
check "…：两处写法相同但归属不明：同样拒绝" refused
fresh_granted
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial=emu-1
check "--serial=emu-1 的写法可用：PASS (device 1: revoked)" passed_with "device 1: revoked"
fresh_granted
run -- --gradle-arg=connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1
check "不带项目前缀的任务名也算：PASS (device 1: revoked)" passed_with "device 1: revoked"
fresh_granted
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--rerun --gradle-arg=--serial --gradle-arg=emu-1
check "任务名与 --serial 之间夹着别的选项也算：PASS (device 1: revoked)" passed_with "device 1: revoked"
fresh_granted
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1 --gradle-arg=:app:assembleDebug
check "--serial 的值后面紧跟另一个任务名（值不被当成任务名）：PASS (device 1: revoked)" passed_with "device 1: revoked"
fresh_granted
run -- --gradle-arg=:app:connectedCheck --gradle-arg=--serial=emu-1
check "connectedCheck 也算设备测试任务：PASS (device 1: revoked)" passed_with "device 1: revoked"
new_state
run ANDROID_SERIAL=a,,b --
check "ANDROID_SERIAL=a,,b（含空项）：FAIL (Usage" fails_with "Usage"
check "…：没有任何 adb 调用" no_calls
run ANDROID_SERIAL=, --
check "ANDROID_SERIAL=, ：FAIL (Usage" fails_with "Usage"
run ANDROID_SERIAL="emu 1" --
check "串号里带空白：FAIL (Usage" fails_with "Usage"
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial=
check "--serial=（空值）：FAIL (Usage" fails_with "Usage"
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial
check "--serial 后面没有值：FAIL (Usage" fails_with "Usage"
check "…：没有任何 adb 调用" no_calls
run -- --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=--rerun
check "--serial 的值位置是另一个选项：FAIL (Usage" fails_with "Usage"
run -- --gradle-arg=--serial --gradle-arg=emu-1 --gradle-arg=:app:connectedDebugAndroidTest
check "--serial 在任何任务名之前：FAIL (Usage" fails_with "Usage"
fresh_granted
run -- --reject-task-serial --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-1
check "Gradle 入口拦截任务级 --serial <串号>：FAIL (Usage" fails_with "Usage"
check "…：没有任何 adb 调用" no_calls
check "…：没有被写" untouched emu-1
fresh_granted
run ANDROID_SERIAL=emu-1 -- --reject-task-serial --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial=emu-1
check "Gradle 入口同时设了 ANDROID_SERIAL 也拦截任务级 --serial=：FAIL (Usage" fails_with "Usage"
check "…：没有任何 adb 调用" no_calls
check "…：没有被写" untouched emu-1

echo "== 场景 9: dumpsys 输出里包不存在 / 没有 User 块 / 输出截断 / 缺行 =="
fresh_granted
printf 'Unable to find package: %s\n' "$APP_ID" > "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "包不存在（输出里没有 Package [<应用>] 段）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
printf 'Package [com.other.app] (0f0f0f0f):\n    userId=1\n' > "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "dumpsys 给的是别的包：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
sed -i '/^    User 0:/,$d' "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "没有 User 0: 块：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
cut_after emu-1 14 no-newline        # 到 User 0: 这一行就断，最后一行没有换行
run ANDROID_SERIAL=emu-1 --
check "输出在 User 0: 这一行中断（没有换行）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
new_state
online emu-1
granted emu-1 false false
cut_after emu-1 19 no-newline        # 权限行本身是完整的 granted=false，只是输出在这里断掉
run ANDROID_SERIAL=emu-1 --
check "输出在权限行末尾断掉（这一行是完整的 granted=false，但没有换行）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不折算成「未授予」的 PASS" no_pass
fresh_granted
cut_after emu-1 19 no-newline        # 同样断在权限行末尾，这一行是 granted=true
run ANDROID_SERIAL=emu-1 --
check "输出在 granted=true 这一行末尾断掉：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke（截断的输出不拿来决定写）" no_revoke
fresh_granted
cut_after emu-1 21 no-newline        # 用户块是完整的，断在后面的 Package Changes 里
run ANDROID_SERIAL=emu-1 --
check "用户块完整、输出断在它之后的尾部：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
cut_after emu-1 18                    # 完整行结尾，但用户块里没有该权限、后面没有别的行
run ANDROID_SERIAL=emu-1 --
check "用户块一直延伸到输出末尾且缺该权限行：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
head -n 16 "$STATE/emu-1.dumpsys" > "$STATE/emu-1.dumpsys.after"
truncate -s -1 "$STATE/emu-1.dumpsys.after"
run ANDROID_SERIAL=emu-1 --
check "收权后的复查输出截断：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：原因说明是收权后复查" mentions "收权后复查"
check "…：失败点在复查（pm revoke 已经发生过一次）" [ "$(calls shell pm revoke)" -eq 1 ]
fresh_granted
sed -i '/ACCESS_BACKGROUND_LOCATION: granted=/d' "$STATE/emu-1.dumpsys"    # 顶层与用户块都没有这一行
run ANDROID_SERIAL=emu-1 --
check "已授予样本删掉权限状态行（两层都没有 granted=）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：零次 pm revoke" no_revoke
fresh_granted
sed -i '/ACCESS_BACKGROUND_LOCATION/d' "$STATE/emu-1.dumpsys"                   # requested permissions 里也没有它
run ANDROID_SERIAL=emu-1 --
check "缺行且 requested permissions 里没有该权限：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
sed -i '/^        android.permission.ACCESS_BACKGROUND_LOCATION/d' "$STATE/emu-1.dumpsys"   # 只去掉用户块里的那行
run ANDROID_SERIAL=emu-1 --
check "用户块缺行但顶层是 granted=true：FAIL (QueryFailed)，不折算成未授予" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
sed -i '/ACCESS_BACKGROUND_LOCATION: granted=/d' "$STATE/emu-1.dumpsys"
sed -i '/^Package Changes:/,$d' "$STATE/emu-1.dumpsys"           # 用户块一直延伸到输出末尾，可能被截断
run ANDROID_SERIAL=emu-1 --
check "缺行且用户块延伸到输出末尾：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：零次 pm revoke" no_revoke
fresh_granted
sed '/ACCESS_BACKGROUND_LOCATION: granted=/d' "$STATE/emu-1.dumpsys" > "$STATE/emu-1.dumpsys.after"
run ANDROID_SERIAL=emu-1 --
check "缺行的形状只在对第一次读取有效；复查遇到它：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
fresh_granted
sed -i '/^    User 0:/s/installed=true/installed=false/' "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "包清单已含目标包但 dumpsys User 0 写 installed=false（两查询矛盾）：FAIL (QueryFailed" fails_with "QueryFailed"
check "…：不输出成功字样" no_pass
check "…：零次 pm revoke" no_revoke
new_state                                   # 包头缩进两格是 2026-12-06 在真实设备的 dumpsys 输出里量到的
online emu-1
granted emu-1 true true
sed -i 's/^  Package /Package /' "$STATE/emu-1.dumpsys"        # 没有 Packages: 段的写法：包头在第一列
run ANDROID_SERIAL=emu-1 --
check "包头在第一列（没有 Packages: 段的写法）：同样读得到：PASS (device 1: revoked)" passed_with "device 1: revoked"
fresh_granted
{ printf 'Packages:\n  Package [com.other.app] (0f0f0f0f):\n    appId=1\n    requested permissions:\n      android.permission.INTERNET\n'
  cat "$STATE/emu-1.dumpsys"; } > "$STATE/emu-1.listed"
mv "$STATE/emu-1.listed" "$STATE/emu-1.dumpsys"
run ANDROID_SERIAL=emu-1 --
check "列表里前面还有别的包（另一个 Package […] 段）：只认应用自己那一段：PASS (device 1: revoked)" passed_with "device 1: revoked"

echo
SCENARIOS=$(grep -c '^echo "== 场景' -- "$0")
TOTAL=$((PASS+FAILED))
echo "结果: ${SCENARIOS} 场景 / ${TOTAL} 断言: PASS=$PASS FAIL=$FAILED"
[[ "$FAILED" -eq 0 ]]
