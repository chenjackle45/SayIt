#!/bin/bash
# 不用模擬器跑 iPhone 共用 Swift 測試：在 macOS 編成 XCTest bundle 執行，不碰鑰匙圈與網路。
# 用法：在 repo 根目錄執行 bash scripts/test-ios-macos.sh（需要 Xcode 與已安裝的 node_modules）
set -euo pipefail

node scripts/prepare-ios-opencc.mjs
ROOT="$(mktemp -d "${TMPDIR:-/tmp}/sayit-ios-xctest.XXXXXX")"
trap 'rm -rf "$ROOT"' EXIT
BUNDLE="$ROOT/SharedTests.xctest"
PLATFORM="$(xcrun --sdk macosx --show-sdk-platform-path)/Developer"
mkdir -p "$BUNDLE/Contents/MacOS"
cat > "$BUNDLE/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict><key>CFBundleIdentifier</key><string>tw.jackle.sayit.tests.fixture</string><key>CFBundleExecutable</key><string>SharedTests</string><key>CFBundlePackageType</key><string>BNDL</string></dict></plist>
PLIST
xcrun --sdk macosx swiftc -emit-library -module-name SayItSharedTests \
  -module-cache-path "$ROOT/module-cache" \
  -I "$PLATFORM/usr/lib" -L "$PLATFORM/usr/lib" \
  -F "$PLATFORM/Library/Frameworks" \
  -Xlinker -rpath -Xlinker "$PLATFORM/Library/Frameworks" \
  -Xlinker -rpath -Xlinker "$PLATFORM/usr/lib" \
  ios/Shared/*.swift ios/Tests/*Tests.swift \
  -o "$BUNDLE/Contents/MacOS/SharedTests"
xcrun xctest "$BUNDLE"
