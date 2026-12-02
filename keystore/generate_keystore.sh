#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
KEYSTORE_PATH="${1:-${SCRIPT_DIR}/ycube-release.jks}"
ALIAS="${KEY_ALIAS:-ycube-release}"
PASS="${KEYSTORE_PASSWORD:-YCubeMusicRelease2026!}"

if [[ -f "${KEYSTORE_PATH}" ]]; then
  echo "Keystore already exists at ${KEYSTORE_PATH}"
  exit 0
fi

keytool -genkeypair -v \
  -keystore "${KEYSTORE_PATH}" \
  -storetype PKCS12 \
  -alias "${ALIAS}" \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -storepass "${PASS}" \
  -keypass "${PASS}" \
  -dname "CN=YCube Music, OU=Mobile, O=YCube, L=Hanoi, S=HN, C=VN"

echo "Generated keystore at ${KEYSTORE_PATH}"
echo "Base64 for GitHub Secret KEYSTORE_BASE64:"
base64 -w 0 "${KEYSTORE_PATH}" && echo
