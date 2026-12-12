#!/usr/bin/env bash
# Builds Pingset.app and packages macos/dist/Pingset-mac.dmg.
# Requires Xcode's Swift toolchain on macOS 14+.
set -euo pipefail
cd "$(dirname "$0")"

VERSION="0.1.0"
BUILD="1"
APP="dist/Pingset.app"
DMG="dist/Pingset-mac.dmg"

# Build universal binary (Apple Silicon + Intel) by default.
swift build -c release --arch arm64 --arch x86_64
BIN="$(swift build -c release --arch arm64 --arch x86_64 --show-bin-path)"

rm -rf dist
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN/Pingset" "$APP/Contents/MacOS/Pingset"

# Bundle app icon if present (either prebuilt AppIcon.icns or generated from ../brand/icon.png).
if [ -f "AppIcon.icns" ]; then
  cp "AppIcon.icns" "$APP/Contents/Resources/AppIcon.icns"
elif [ -f "../brand/icon.png" ] && command -v sips >/dev/null 2>&1 && command -v iconutil >/dev/null 2>&1; then
  ICONSET="$(mktemp -d)/AppIcon.iconset"
  mkdir -p "$ICONSET"
  for SIZE in 16 32 128 256 512; do
    DOUBLE=$((SIZE * 2))
    sips -z "$SIZE" "$SIZE" "../brand/icon.png" --out "$ICONSET/icon_${SIZE}x${SIZE}.png" >/dev/null
    sips -z "$DOUBLE" "$DOUBLE" "../brand/icon.png" --out "$ICONSET/icon_${SIZE}x${SIZE}@2x.png" >/dev/null
  done
  iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"
  rm -rf "$(dirname "$ICONSET")"
fi

cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>Pingset</string>
  <key>CFBundleDisplayName</key><string>Pingset</string>
  <key>CFBundleIdentifier</key><string>com.openvibes.pingset</string>
  <key>CFBundleExecutable</key><string>Pingset</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>$VERSION</string>
  <key>CFBundleVersion</key><string>$BUILD</string>
  <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>LSApplicationCategoryType</key><string>public.app-category.social-networking</string>
  <key>NSPrincipalClass</key><string>NSApplication</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>NSSupportsAutomaticGraphicsSwitching</key><true/>
  <key>NSHumanReadableCopyright</key><string>Copyright 2026 OpenVibes</string>
  <!-- A Pingset server typically runs over plain HTTP on a private LAN or Tailscale VPN.
       Only NSAllowsArbitraryLoads is set so private 100.x IP addresses load reliably. -->
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsArbitraryLoads</key><true/>
  </dict>
  <key>NSCameraUsageDescription</key><string>Pingset uses your camera for private video calls.</string>
  <key>NSMicrophoneUsageDescription</key><string>Pingset uses your microphone for voice calls and voice notes.</string>
  <key>NSLocalNetworkUsageDescription</key><string>Pingset connects to your self-hosted messaging server on your network.</string>
</dict>
</plist>
PLIST

printf 'APPL????' > "$APP/Contents/PkgInfo"

codesign --force --sign - "$APP"
codesign --verify --verbose=1 "$APP"

STAGE="$(mktemp -d)"
cp -R "$APP" "$STAGE/"
ln -s /Applications "$STAGE/Applications"
hdiutil create -volname "Pingset" -srcfolder "$STAGE" -ov -format UDZO "$DMG" >/dev/null
rm -rf "$STAGE"

ls -lh dist
