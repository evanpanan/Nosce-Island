#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${VERSION:?Set the release version}"
: "${BETA_NUMBER:?Set the beta number}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$BETA_NUMBER" =~ ^[0-9]+$ ]] || exit 2
release_label="${VERSION}-beta.${BETA_NUMBER}"
build_dir="${RUNNER_TEMP:-/tmp}/nosce-universal-${BETA_NUMBER}"
output="$PWD/dist-mac"
mkdir -p "$output"
bash Tests/run-mac-checks.sh
xcodebuild -project NosceIsland.xcodeproj -scheme NosceIslandMac -configuration Release \
  -destination 'generic/platform=macOS' -derivedDataPath "$build_dir" \
  ARCHS='arm64 x86_64' ONLY_ACTIVE_ARCH=NO CODE_SIGNING_ALLOWED=NO \
  MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$BETA_NUMBER" build
app="$build_dir/Build/Products/Release/NosceIslandMac.app"
test -d "$app"
# Verify every embedded Mach-O using an architecture list supported by Apple and LLVM lipo.
verify_universal() {
  local architectures
  architectures="$(lipo -archs "$1")"
  if [[ " $architectures " != *" arm64 "* || " $architectures " != *" x86_64 "* ]]; then
    printf 'Missing arm64 or x86_64 architecture: %s (%s)\n' "$1" "$architectures" >&2
    return 1
  fi
}
while IFS= read -r -d '' binary; do
  if file "$binary" | grep -q 'Mach-O'; then
    verify_universal "$binary"
  fi
done < <(find "$app" -type f -print0)
verify_universal "$app/Contents/MacOS/NosceIslandMac"
[[ "$(/usr/libexec/PlistBuddy -c 'Print :LSMinimumSystemVersion' "$app/Contents/Info.plist")" == '13.0' ]]
for arch in arm64 x86_64; do
  minimum="$(xcrun vtool -arch "$arch" -show-build "$app/Contents/MacOS/NosceIslandMac" | awk '$1 == "minos" { print $2 }')"
  [[ "$minimum" == '13.0' ]]
done
# Ad-hoc signing checks integrity only. This is deliberately not labelled notarized.
if [[ -d "$app/Contents/Frameworks" ]]; then
  while IFS= read -r -d '' binary; do
    if file "$binary" | grep -q 'Mach-O'; then codesign --force --sign - "$binary"; fi
  done < <(find "$app/Contents/Frameworks" -type f -print0)
fi
codesign --force --sign - --entitlements Mac/NosceIslandMac.entitlements "$app"
codesign --verify --deep --strict --verbose=2 "$app"
package="Nosce-Island-${release_label}-mac-universal"
stage="$(mktemp -d "$build_dir/package.XXXXXXXX")"
trap 'rm -rf "$stage"' EXIT
app_name="Nosce Island.app"
ditto "$app" "$stage/$app_name"
ln -s /Applications "$stage/Applications"
cat > "$stage/安装说明.txt" <<'TXT'
安装 Nosce Island
1. 将这个窗口里的 Nosce Island 拖入「应用程序」。
2. 推出此磁盘，然后从 Finder 的「应用程序」打开 Nosce Island。

支持 macOS 13 及以上、Apple 芯片与 Intel。

Install Nosce Island
1. Drag Nosce Island from this window into Applications.
2. Eject this disk, then open Nosce Island from Applications in Finder.

Requires macOS 13 or later. Supports Apple silicon and Intel.
TXT
ditto -c -k --sequesterRsrc --keepParent "$stage/$app_name" "$output/$package.zip"
create_branded_dmg() (
  work="$(mktemp -d "$build_dir/installer-image.XXXXXXXX")"
  mount="$work/volume"
  writable="$work/writable.dmg"
  mounted=false
  cleanup() {
    if [[ "$mounted" == true ]] && ! hdiutil detach "$mount" -quiet; then
      return
    fi
    rm -f "$writable"
    rmdir "$mount" "$work" 2>/dev/null || true
  }
  trap cleanup EXIT
  mkdir "$mount"

  # Set Finder's custom-icon flag on the writable volume before compression.
  cp Brand/Nosce-Mac-Installer.icns "$stage/.VolumeIcon.icns"
  hdiutil create -volname 'Nosce Island Installer' -srcfolder "$stage" -fs HFS+ -format UDRW "$writable"
  hdiutil attach -noautoopen -nobrowse -mountpoint "$mount" "$writable" -quiet
  mounted=true
  test -d "$mount/$app_name"
  [[ "$(readlink "$mount/Applications")" == /Applications ]]
  xcrun SetFile -a C "$mount"
  [[ "$(xcrun GetFileInfo -aC "$mount")" == 1 ]]
  hdiutil detach "$mount" -quiet
  mounted=false
  hdiutil convert "$writable" -format UDZO -ov -o "$1"
)
create_branded_dmg "$output/$package.dmg"
(cd "$output" && shasum -a 256 "$package.dmg" "$package.zip" > SHA256SUMS.txt)
printf 'Universal beta verified: arm64 + x86_64, macOS 13.0+\n'
