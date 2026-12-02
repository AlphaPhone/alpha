#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
ALPHA_ROOT="$(cd "${APP_ROOT}/../.." && pwd)"
DIST_DIR="${APP_ROOT}/dist"
POLICY_FILE="${ALPHA_ROOT}/apps/agent/host/policy.macos.json"

BUILD_CONFIG="${BUILD_CONFIG:-release}"
OUTPUT_DIR="${SCRIPT_DIR}/build"
APP_NAME="AlphaMac"
APP_BUNDLE="${OUTPUT_DIR}/${APP_NAME}.app"
BUNDLE_ID="ai.alphacompute.alphamac"
APP_VERSION="${ELIZAOS_VERSION_NAME:-0.1.0}"

if [[ -d "${HOME}/Library/pnpm/nodejs" ]]; then
  LATEST_PNPM_NODE_BIN="$(find "${HOME}/Library/pnpm/nodejs" -maxdepth 2 -type d -name bin 2>/dev/null | sort -V | tail -n 1 || true)"
  if [[ -n "${LATEST_PNPM_NODE_BIN}" ]]; then
    export PATH="${LATEST_PNPM_NODE_BIN}:${PATH}"
  fi
fi

if [[ ! -f "${DIST_DIR}/index.html" ]]; then
  echo "==> ${DIST_DIR}/index.html missing; building @repo/app web bundle..."
  (cd "${ALPHA_ROOT}" && pnpm --filter @repo/app build)
fi

if [[ ! -f "${DIST_DIR}/index.html" ]]; then
  echo "ERROR: Expected built web bundle at ${DIST_DIR}/index.html" >&2
  exit 1
fi

if [[ ! -f "${POLICY_FILE}" ]]; then
  echo "ERROR: Expected desktop policy at ${POLICY_FILE}" >&2
  exit 1
fi

echo "==> Building ${APP_NAME} (${BUILD_CONFIG}) with SwiftPM..."
(cd "${SCRIPT_DIR}" && swift build -c "${BUILD_CONFIG}")

BIN_DIR="$(cd "${SCRIPT_DIR}" && swift build -c "${BUILD_CONFIG}" --show-bin-path)"
EXECUTABLE="${BIN_DIR}/${APP_NAME}"
if [[ ! -x "${EXECUTABLE}" ]]; then
  echo "ERROR: Compiled binary not found at ${EXECUTABLE}" >&2
  exit 1
fi

echo "==> Assembling ${APP_BUNDLE}..."
rm -rf "${APP_BUNDLE}"
mkdir -p "${APP_BUNDLE}/Contents/MacOS"
mkdir -p "${APP_BUNDLE}/Contents/Resources/dist"

cp "${EXECUTABLE}" "${APP_BUNDLE}/Contents/MacOS/${APP_NAME}"
chmod +x "${APP_BUNDLE}/Contents/MacOS/${APP_NAME}"

# Embed the exact same Alpha web UI dist/ (zero duplicated React/Vite UI).
rsync -a --delete "${DIST_DIR}/" "${APP_BUNDLE}/Contents/Resources/dist/"
cp "${POLICY_FILE}" "${APP_BUNDLE}/Contents/Resources/policy.macos.json"

printf 'APPL????' > "${APP_BUNDLE}/Contents/PkgInfo"

cat > "${APP_BUNDLE}/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleDevelopmentRegion</key>
  <string>en</string>
  <key>CFBundleDisplayName</key>
  <string>AlphaMac</string>
  <key>CFBundleExecutable</key>
  <string>${APP_NAME}</string>
  <key>CFBundleIdentifier</key>
  <string>${BUNDLE_ID}</string>
  <key>CFBundleInfoDictionaryVersion</key>
  <string>6.0</string>
  <key>CFBundleName</key>
  <string>${APP_NAME}</string>
  <key>CFBundlePackageType</key>
  <string>APPL</string>
  <key>CFBundleShortVersionString</key>
  <string>${APP_VERSION}</string>
  <key>CFBundleVersion</key>
  <string>1</string>
  <key>LSMinimumSystemVersion</key>
  <string>14.0</string>
  <key>NSPrincipalClass</key>
  <string>NSApplication</string>
  <key>NSHighResolutionCapable</key>
  <true/>
  <key>NSLocalNetworkUsageDescription</key>
  <string>AlphaMac runs an authenticated local proxy so your AlphaPhone iOS app can connect over LAN or Tailscale.</string>
  <key>NSAppleEventsUsageDescription</key>
  <string>AlphaMac uses Apple Events and Accessibility permissions when desktop Computer Use is enabled.</string>
</dict>
</plist>
EOF

echo "==> Ad-hoc signing ${APP_BUNDLE} (local only)..."
codesign --force --deep --sign - "${APP_BUNDLE}"
codesign --verify --deep --strict "${APP_BUNDLE}"

echo "==> Built ${APP_BUNDLE} successfully."
ls -lh "${APP_BUNDLE}/Contents/MacOS/${APP_NAME}"
echo "==> Embedded dist index: ${APP_BUNDLE}/Contents/Resources/dist/index.html"
