#!/usr/bin/env bash
set -euo pipefail

HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)

run_check() {
  local check=$1 status
  shift
  "$HERE/$check" "$@" || {
    status=$?
    printf 'verify_ui: FAIL %s (exit %s)\n' "$check" "$status" >&2
    exit "$status"
  }
}

run_check ui_style_guard.sh --strict
run_check ui_motion_guard.sh --strict
run_check ui_style_guard_test.sh
run_check ui_motion_guard_test.sh

echo 'verify_ui: PASS (2 guards, 2 self-tests)'
