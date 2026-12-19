#!/usr/bin/env bash
# revoke_background_location_for_device_tests.py 精简自测：假 adb，无真机/网络。
# 覆盖：正常改写（revoked）、幂等（已 denied 时零次 pm revoke）、异常输入（未指定/冲突零调用）。
set -uo pipefail

HERE=$(cd "$(dirname "$(readlink -f -- "${BASH_SOURCE[0]}")")" && pwd)
SCRIPT=$HERE/revoke_background_location_for_device_tests.py
TMP=$(mktemp -d)
trap 'rm -rf -- "$TMP"' EXIT
unset ANDROID_SERIAL

APP_ID=com.example.app
FAKE_ADB=$TMP/adb
STATE=$TMP/state
OUT=$TMP/out; ERR=$TMP/err
PASS=0; FAILED=0; RC=0

cat >"$FAKE_ADB" <<'PY'
#!/usr/bin/env python3
import json, os, sys
PERM = "android.permission.ACCESS_BACKGROUND_LOCATION"
STATE = os.environ["FAKE_ADB_STATE_DIR"]
ARGS = sys.argv[1:]
with open(os.path.join(STATE, "calls.jsonl"), "a", encoding="utf-8") as log:
    log.write(json.dumps(ARGS) + "\n")
if ARGS[:1] != ["-s"] or len(ARGS) < 3: sys.exit(2)
serial, cmd = ARGS[1], ARGS[2:]
if cmd == ["get-state"]: print("device"); sys.exit(0)
if cmd[:1] != ["shell"]: sys.exit(2)
cmd = cmd[1:]
if cmd == ["getprop", "ro.build.version.sdk"]: print("35")
elif cmd in (["getprop", "ro.kernel.qemu"], ["getprop", "ro.boot.qemu"]): print("")
elif cmd == ["am", "get-current-user"]: print("0")
elif cmd[:4] == ["pm", "list", "packages", "--user"]: print(f"package:android\npackage:{os.environ['APP_ID']}")
elif cmd[:2] == ["dumpsys", "package"]:
    g = open(os.path.join(STATE, f"{serial}.state")).read().strip()
    print(f"  Package [{cmd[2]}] (1):\n    requested permissions:\n      {PERM}\n    User 0: installed=true\n      runtime permissions:\n        {PERM}: granted={g}\nPackage Changes:")
elif cmd[:3] == ["pm", "revoke", "--user"]:
    open(os.path.join(STATE, f"{serial}.state"), "w").write("false"); open(os.path.join(STATE, f"{serial}.revoked"), "w").close()
else: sys.exit(2)
PY
chmod +x "$FAKE_ADB"
export FAKE_ADB_STATE_DIR=$STATE APP_ID

check() { local d=$1; shift; if "$@"; then PASS=$((PASS+1)); echo "ok   - $d"; else FAILED=$((FAILED+1)); echo "FAIL - $d"; cat "$OUT" "$ERR"; fi; }
reset_state() { rm -rf -- "$STATE"; mkdir -p -- "$STATE"; printf '%s' "$1" >"$STATE/emu-1.state"; }
run() { local env_s=$1; shift; env ${env_s:+ANDROID_SERIAL="$env_s"} python3 "$SCRIPT" --adb "$FAKE_ADB" --application-id "$APP_ID" --min-sdk 31 "$@" >"$OUT" 2>"$ERR"; RC=$?; }

# 正常改写：granted=true → pm revoke 并复查为 revoked
reset_state true; run emu-1
check "正常改写：已授权被撤销并复查通过" bash -c '[ "$1" -eq 0 ] && grep -q "revoked" "$2" && [ "$(cat "$3")" = false ] && [ -e "$4" ]' _ "$RC" "$OUT" "$STATE/emu-1.state" "$STATE/emu-1.revoked"

# 幂等：granted=false → 直接 denied，零次 pm revoke
reset_state false; run emu-1
check "幂等：已拒绝时零次 pm revoke 且通过" bash -c '[ "$1" -eq 0 ] && grep -q "denied" "$2" && ! grep -q "\"revoke\"" "$3"' _ "$RC" "$OUT" "$STATE/calls.jsonl"

# 异常输入：未指定设备或来源冲突 → 非零且零次 adb 调用
reset_state true; run ""
check "异常输入：未指定设备拒绝且零次 adb 调用" bash -c '[ "$1" -ne 0 ] && [ ! -e "$2" ]' _ "$RC" "$STATE/calls.jsonl"
reset_state true; run emu-1 --gradle-arg=:app:connectedDebugAndroidTest --gradle-arg=--serial --gradle-arg=emu-2
check "异常输入：ANDROID_SERIAL 与 --serial 冲突拒绝且零次 adb 调用" bash -c '[ "$1" -ne 0 ] && [ ! -e "$2" ]' _ "$RC" "$STATE/calls.jsonl"

echo "revoke_background_location_for_device_tests_test: PASS=$PASS FAIL=$FAILED"
[ "$FAILED" -eq 0 ]
