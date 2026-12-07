#!/usr/bin/env bash
# ==============================================================================
# Planetarium Sky — External Keystore & Dual Offline Backup Generator (D-02)
#
# 安全原则：
# 1. 绝不允许将正式签名密钥生成在 Git 仓库目录内（脚本强制拦截）。
# 2. 在用户本机离线执行，自动生成 PKCS12 4096-bit 正式签名文件与两份独立离线备份副本，
#    并校验三份文件的 SHA-256 完全一致。
# 3. 支持 `--sandbox-ephemeral /tmp/...` 仅用于云端/CI 临时验证构建链路（带醒目非正式标记）。
# ==============================================================================
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

SANDBOX_DIR=""
BACKUP_DIR_1=""
BACKUP_DIR_2=""
SIGNING_DIR="${PLANETARIUM_SIGNING_DIR:-$HOME/.planetarium-signing}"
KEY_ALIAS="planetarium_sky_release"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --sandbox-ephemeral)
      SANDBOX_DIR="$2"
      shift 2
      ;;
    --signing-dir)
      SIGNING_DIR="$2"
      shift 2
      ;;
    --backup-dir-1)
      BACKUP_DIR_1="$2"
      shift 2
      ;;
    --backup-dir-2)
      BACKUP_DIR_2="$2"
      shift 2
      ;;
    *)
      echo "Unknown option: $1" >&2
      echo "Usage: $0 [--signing-dir <outside-repo-path>] [--backup-dir-1 <usb1>] [--backup-dir-2 <usb2>] [--sandbox-ephemeral /tmp/dir]" >&2
      exit 1
      ;;
  esac
done

assert_outside_repo() {
  local target_dir
  mkdir -p "$1"
  target_dir="$(cd "$1" && pwd -P)"
  local repo_real
  repo_real="$(cd "$REPO_ROOT" && pwd -P)"
  if [[ "$target_dir" == "$repo_real" || "$target_dir" == "$repo_real/"* ]]; then
    echo "[FATAL][D-02] 目标路径位于 Git 仓库内部 ($target_dir)，已拒绝生成签名密钥！" >&2
    exit 1
  fi
}

if [[ -n "$SANDBOX_DIR" ]]; then
  assert_outside_repo "$SANDBOX_DIR"
  KS_FILE="$SANDBOX_DIR/sandbox-ephemeral-do-not-distribute.jks"
  PROPS_FILE="$SANDBOX_DIR/signing.properties"
  EPHEMERAL_PASS="$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)"

  rm -f "$KS_FILE" "$PROPS_FILE"
  keytool -genkeypair \
    -v \
    -keystore "$KS_FILE" \
    -storetype PKCS12 \
    -alias "sandbox_verify_only" \
    -keyalg RSA \
    -keysize 4096 \
    -validity 365 \
    -storepass "$EPHEMERAL_PASS" \
    -keypass "$EPHEMERAL_PASS" \
    -dname "CN=SANDBOX-VERIFY-ONLY, OU=M0-CI-Check, O=PlanetariumSky, C=CN" >/dev/null 2>&1

  cat > "$PROPS_FILE" <<EOF
# EPHEMERAL SANDBOX TEST SIGNING CONFIG — DO NOT USE FOR PRODUCTION RELEASE
storeFile=$KS_FILE
storePassword=$EPHEMERAL_PASS
keyAlias=sandbox_verify_only
keyPassword=$EPHEMERAL_PASS
signingProfile=SANDBOX_EPHEMERAL
EOF
  chmod 600 "$KS_FILE" "$PROPS_FILE"
  echo "[OK] Ephemeral sandbox test keystore created at: $PROPS_FILE"
  exit 0
fi

# ------------------------------------------------------------------------------
# Production Offline Mode (runs on user's local machine)
# ------------------------------------------------------------------------------
BACKUP_DIR_1="${BACKUP_DIR_1:-$HOME/Planetarium-Offline-Backup-1}"
BACKUP_DIR_2="${BACKUP_DIR_2:-$HOME/Planetarium-Offline-Backup-2}"

assert_outside_repo "$SIGNING_DIR"
assert_outside_repo "$BACKUP_DIR_1"
assert_outside_repo "$BACKUP_DIR_2"

KS_FILE="$SIGNING_DIR/planetarium-sky-release.jks"
PROPS_FILE="$SIGNING_DIR/signing.properties"

if [[ -f "$KS_FILE" ]]; then
  echo "[ABORT] 正式 Keystore 已存在: $KS_FILE （禁止覆盖，以免丢失旧包升级能力）" >&2
  exit 1
fi

echo "======================================================================"
echo " Planetarium Sky (dev.planetarium.sky) 正式离线签名密钥生成向导"
echo " 警告：丢失此 Keystore 后，新版 APK 将永远无法覆盖安装旧版！"
echo "======================================================================"
read -r -s -p "请输入至少 12 位的 Keystore 主口令: " STORE_PASS
echo ""
read -r -s -p "请再次确认 Keystore 主口令: " STORE_PASS_CONFIRM
echo ""

if [[ "$STORE_PASS" != "$STORE_PASS_CONFIRM" ]]; then
  echo "[ERROR] 两次输入的口令不一致。" >&2
  exit 1
fi
if [[ ${#STORE_PASS} -lt 12 ]]; then
  echo "[ERROR] 口令长度不足 12 位。" >&2
  exit 1
fi

chmod 700 "$SIGNING_DIR" "$BACKUP_DIR_1" "$BACKUP_DIR_2"

keytool -genkeypair \
  -v \
  -keystore "$KS_FILE" \
  -storetype PKCS12 \
  -alias "$KEY_ALIAS" \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -storepass "$STORE_PASS" \
  -keypass "$STORE_PASS" \
  -dname "CN=Planetarium Sky, OU=Personal Observatory, O=PlanetariumSky, C=CN"

chmod 600 "$KS_FILE"

# Copy two offline backups and verify SHA-256 parity
cp -p "$KS_FILE" "$BACKUP_DIR_1/planetarium-sky-release.jks"
cp -p "$KS_FILE" "$BACKUP_DIR_2/planetarium-sky-release.jks"
chmod 600 "$BACKUP_DIR_1/planetarium-sky-release.jks" "$BACKUP_DIR_2/planetarium-sky-release.jks"

ORIG_SHA="$(sha256sum "$KS_FILE" | awk '{print $1}')"
B1_SHA="$(sha256sum "$BACKUP_DIR_1/planetarium-sky-release.jks" | awk '{print $1}')"
B2_SHA="$(sha256sum "$BACKUP_DIR_2/planetarium-sky-release.jks" | awk '{print $1}')"

if [[ "$ORIG_SHA" != "$B1_SHA" || "$ORIG_SHA" != "$B2_SHA" ]]; then
  echo "[FATAL] 离线备份 SHA-256 校验不一致！" >&2
  exit 1
fi

printf "%s  planetarium-sky-release.jks\n" "$ORIG_SHA" > "$BACKUP_DIR_1/SHA256SUMS.txt"
printf "%s  planetarium-sky-release.jks\n" "$ORIG_SHA" > "$BACKUP_DIR_2/SHA256SUMS.txt"

cat > "$PROPS_FILE" <<EOF
storeFile=$KS_FILE
storePassword=$STORE_PASS
keyAlias=$KEY_ALIAS
keyPassword=$STORE_PASS
signingProfile=PRODUCTION_EXTERNAL
EOF
chmod 600 "$PROPS_FILE"

echo ""
echo "[SUCCESS] 正式签名密钥与两份备份已生成并通过 SHA-256 核验："
echo "  - 主签名配置 : $PROPS_FILE"
echo "  - 离线备份 1 : $BACKUP_DIR_1/planetarium-sky-release.jks (请立即移入物理 U 盘/离线介质 #1)"
echo "  - 离线备份 2 : $BACKUP_DIR_2/planetarium-sky-release.jks (请立即移入物理离线介质 #2)"
echo "  - SHA-256    : $ORIG_SHA"
