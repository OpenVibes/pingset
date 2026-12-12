#!/bin/bash
# Pingset for iPhone and iPad.
#   ./build.sh sim            build for the simulator (no signing)
#   ./build.sh test [sim]     unit tests on a simulator (default iPhone 17)
#   ./build.sh device         build signed for a real device
#   ./build.sh run [udid]     build, install and launch on a connected iPhone/iPad (default: the first one)
# Signing uses your own team: put its ID in ios/.team or PINGSET_TEAM. Never let Xcode pick a team for you.
set -euo pipefail
cd "$(dirname "$0")"
command -v xcodegen >/dev/null || { echo "Install xcodegen first: brew install xcodegen"; exit 1; }
TEAM="${PINGSET_TEAM:-$(cat .team 2>/dev/null || true)}"
export PINGSET_TEAM="$TEAM"
xcodegen generate --quiet
case "${1:-sim}" in
  sim)
    xcodebuild -project Pingset.xcodeproj -scheme Pingset -configuration Debug -destination 'generic/platform=iOS Simulator' \
      -derivedDataPath build CODE_SIGNING_ALLOWED=NO build | xcbeautify 2>/dev/null || \
    xcodebuild -project Pingset.xcodeproj -scheme Pingset -configuration Debug -destination 'generic/platform=iOS Simulator' \
      -derivedDataPath build CODE_SIGNING_ALLOWED=NO -quiet build
    echo "Built build/Build/Products/Debug-iphonesimulator/Pingset.app"
    ;;
  device|run)
    [ -n "$TEAM" ] || { echo "Set your team ID in ios/.team or PINGSET_TEAM."; exit 1; }
    CONFIG="${CONFIG:-Release}"
    xcodebuild -project Pingset.xcodeproj -scheme Pingset -configuration "$CONFIG" -destination 'generic/platform=iOS' \
      -derivedDataPath build -allowProvisioningUpdates DEVELOPMENT_TEAM="$TEAM" -quiet build
    APP="build/Build/Products/$CONFIG-iphoneos/Pingset.app"
    echo "Built $APP"
    if [ "$1" = run ]; then
      DEV="${2:-$(xcrun devicectl list devices 2>/dev/null | awk '/(iPad|iPhone)/ && /physical/ && !/unavailable/ {for (i=1;i<=NF;i++) if ($i ~ /^[0-9A-F]{8}-[0-9A-F]{16}$/) {print $i; exit}}')}"
      [ -n "$DEV" ] || { echo "No iPhone or iPad is connected and awake."; exit 1; }
      xcrun devicectl device install app --device "$DEV" "$APP"
      xcrun devicectl device process launch --device "$DEV" com.openvibes.pingset
    fi
    ;;
  test)
    SIM="${2:-iPhone 17}"
    UDID=$(xcrun simctl list devices available | grep -F "    $SIM (" | head -1 | sed -E 's/.*\(([0-9A-F-]{36})\).*/\1/')
    xcodebuild -project Pingset.xcodeproj -scheme Pingset -destination "platform=iOS Simulator,id=$UDID" \
      -derivedDataPath build CODE_SIGNING_ALLOWED=NO -quiet test
    ;;
  *) echo "usage: $0 sim|test|device|run [udid]"; exit 1 ;;
esac
