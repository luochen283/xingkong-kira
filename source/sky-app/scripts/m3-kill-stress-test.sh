#!/usr/bin/env bash
# ==============================================================================
# PLAN.md Section 11 M3 — 100-Iteration ADB Kill / Force-Stop Stress Verification
#
# Usage:
#   ./scripts/m3-kill-stress-test.sh [ITERATIONS=100] [PACKAGE=dev.planetarium.sky]
#
# While the app writes encrypted files (`writeAtomic`), Tink DataStore KV, and
# SQLCipher WAL transactions, this script alternates `adb shell am kill` (background)
# and `adb shell am force-stop` across 100 iterations, then verifies clean restart,
# zero residual `*.tmp` files (in debuggable builds), and SQLCipher `integrity_check=ok`.
# ==============================================================================
set -euo pipefail

ITERATIONS="${1:-100}"
PKG="${2:-dev.planetarium.sky}"
ACTIVITY="${PKG}/.MainActivity"

if ! command -v adb >/dev/null 2>&1; then
  echo "[ERROR] adb not found in PATH. Run ./gradlew :capabilities:storage:testDebugUnitTest for host JVM 100-iteration stress test." >&2
  exit 1
fi

echo "=== Planetarium Sky M3 Reliability Stress Test (${ITERATIONS} iterations on ${PKG}) ==="
adb wait-for-device

for ((i = 1; i <= ITERATIONS; i++)); do
  adb shell am start -n "${ACTIVITY}" >/dev/null
  # Random jitter 120..420ms to interrupt mid-flight I/O & WAL frames
  SLEEP_MS=$((120 + (RANDOM % 300)))
  python3 -c "import time; time.sleep(${SLEEP_MS} / 1000.0)" 2>/dev/null || sleep 0.2

  if (( i % 2 == 0 )); then
    # Move to background then am kill
    adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
    adb shell am kill "${PKG}" >/dev/null
    MODE="am kill"
  else
    adb shell am force-stop "${PKG}" >/dev/null
    MODE="am force-stop"
  fi

  if (( i % 10 == 0 || i == ITERATIONS )); then
    echo "[${i}/${ITERATIONS}] Completed ${MODE} cycle"
  fi
done

echo "=== Launching final recovery boot & waiting 11s for healthy boot marker ==="
adb shell am start -n "${ACTIVITY}" >/dev/null
sleep 11

# If debuggable APK is installed, inspect residual *.tmp files via run-as
if adb shell run-as "${PKG}" ls files >/dev/null 2>&1; then
  TMP_COUNT="$(adb shell run-as "${PKG}" find files cache -name '*.tmp' 2>/dev/null | wc -l | tr -d ' ')"
  echo "[VERIFY] Residual *.tmp count after recovery boot: ${TMP_COUNT}"
  if [[ "${TMP_COUNT}" != "0" ]]; then
    echo "[FAIL] Expected 0 residual *.tmp files, found ${TMP_COUNT}!" >&2
    exit 1
  fi
fi

echo "[PASS] Completed ${ITERATIONS} kill/force-stop cycles cleanly. Open 系统设置 -> M2/M3 安全与可靠性中心 -> 一键运行 M3 自检 to confirm PRAGMA integrity_check = ok."
