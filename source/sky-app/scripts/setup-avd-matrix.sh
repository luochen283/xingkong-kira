#!/usr/bin/env bash
# ==============================================================================
# Planetarium Sky — Section 9.5 Emulator Matrix Provisioning Script
#
# 用法：
#   ./scripts/setup-avd-matrix.sh --list        # 预览 9.5 矩阵将创建的全部 AVD 与系统镜像
#   ./scripts/setup-avd-matrix.sh --minimum     # 仅安装每个里程碑最低必测集 (API 28 + 最新稳定版 + 无GMS)
#   ./scripts/setup-avd-matrix.sh --all         # 安装第 9.5 节完整 7 台必测模拟器矩阵
# ==============================================================================
set -euo pipefail

MODE="${1:---list}"
HOST_ARCH="$(uname -m)"
if [[ "$HOST_ARCH" == "arm64" || "$HOST_ARCH" == "aarch64" ]]; then
  ABI="arm64-v8a"
else
  ABI="x86_64"
fi

# Name | API | ImageTag | DeviceProfile | MinimumGate
MATRIX=(
  "sky_api28_phone|28|google_apis|pixel_5|yes"
  "sky_api30_phone|30|google_apis|pixel_5|no"
  "sky_api33_phone|33|google_apis|pixel_6|no"
  "sky_api34_phone_font200|34|google_apis|pixel_7|no"
  "sky_api35_nogms_aosp|35|default|pixel_8|yes"
  "sky_api37_latest_phone|37.2|google_apis|pixel_8|yes"
  "sky_api37_foldable|37.2|google_apis|pixel_fold|no"
)

if [[ "$MODE" == "--list" ]]; then
  printf "%-26s %-8s %-14s %-14s %-12s %s\n" "AVD_NAME" "API" "TAG" "ABI" "DEVICE" "MIN_GATE"
  printf "%s\n" "----------------------------------------------------------------------------------------"
  for entry in "${MATRIX[@]}"; do
    IFS='|' read -r name api tag dev min_gate <<< "$entry"
    printf "%-26s %-8s %-14s %-14s %-12s %s\n" "$name" "$api" "$tag" "$ABI" "$dev" "$min_gate"
  done
  exit 0
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_ROOT" ]]; then
  echo "[ERROR] 请先设置 ANDROID_HOME 或 ANDROID_SDK_ROOT 环境变量。" >&2
  exit 1
fi

SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
AVDMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/avdmanager"

if [[ ! -x "$SDKMANAGER" || ! -x "$AVDMANAGER" ]]; then
  echo "[ERROR] 未找到 sdkmanager / avdmanager ($SDK_ROOT/cmdline-tools/latest/bin)。" >&2
  exit 1
fi

"$SDKMANAGER" "emulator" "platform-tools"

for entry in "${MATRIX[@]}"; do
  IFS='|' read -r name api tag dev min_gate <<< "$entry"
  if [[ "$MODE" == "--minimum" && "$min_gate" != "yes" ]]; then
    continue
  fi
  PKG="system-images;android-${api};${tag};${ABI}"
  echo "[Matrix] Installing $PKG and creating AVD '$name' ($dev)..."
  yes | "$SDKMANAGER" "$PKG"
  echo "no" | "$AVDMANAGER" create avd --force --name "$name" --package "$PKG" --device "$dev"
done

echo "[OK] Emulator matrix provisioning finished ($MODE)."
