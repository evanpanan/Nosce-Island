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
[[ "$(/usr/libexec/PlistBuddy -c 'Print :LSMinimumSystemVersion' "$app/Contents/Info.plist")" == '14.0' ]]
# Ad-hoc signing checks integrity only. This is deliberately not labelled notarized.
if [[ -d "$app/Contents/Frameworks" ]]; then
  while IFS= read -r -d '' binary; do
    if file "$binary" | grep -q 'Mach-O'; then codesign --force --sign - "$binary"; fi
  done < <(find "$app/Contents/Frameworks" -type f -print0)
fi
codesign --force --sign - --entitlements Mac/NosceIslandMac.entitlements "$app"
codesign --verify --deep --strict --verbose=2 "$app"
package="Nosce-Island-${release_label}-mac-universal"
package_work="$(mktemp -d "$build_dir/package.XXXXXXXX")"
trap 'rm -rf "$package_work"' EXIT
payload="$package_work/payload"
stage="$package_work/image"
mkdir "$payload" "$stage"
ditto "$app" "$payload/Nosce Island.app"

# Keep the existing ZIP artifact and make the DMG open an Installer package.
ditto -c -k --sequesterRsrc --keepParent "$payload/Nosce Island.app" "$output/$package.zip"
component="$package_work/Component.plist"
bundle_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Contents/Info.plist")"
pkgbuild --analyze --root "$payload" "$component"
# Install to Applications even if a prior copy is in Downloads or on another disk.
/usr/libexec/PlistBuddy -c 'Set :0:BundleIsRelocatable false' "$component"
pkgbuild --root "$payload" --component-plist "$component" --identifier "$bundle_id" \
  --version "${VERSION}.${BETA_NUMBER}" --install-location /Applications "$package_work/IslandApp.pkg"
cat > "$package_work/Distribution" <<XML
<?xml version="1.0" encoding="UTF-8"?>
<installer-gui-script minSpecVersion="2">
  <title>Nosce Island</title>
  <options customize="never" hostArchitectures="arm64,x86_64"/>
  <domains enable_localSystem="true" enable_currentUserHome="false" enable_anywhere="false"/>
  <volume-check><allowed-os-versions><os-version min="14.0"/></allowed-os-versions></volume-check>
  <choices-outline><line choice="app"/></choices-outline>
  <choice id="app" visible="false"><pkg-ref id="$bundle_id"/></choice>
  <pkg-ref id="$bundle_id">IslandApp.pkg</pkg-ref>
</installer-gui-script>
XML
productbuild --distribution "$package_work/Distribution" --package-path "$package_work" "$stage/Install Nosce Island.pkg"
cat > "$stage/READ ME.txt" <<'TXT'
Nosce Island for Mac — public beta
Apple silicon + Intel. Requires macOS 14 or later.

Open Install Nosce Island.pkg to install Nosce Island in Applications.
After installation, eject this disk and open Nosce Island from Applications.

This beta is not Developer ID signed or Apple-notarized. macOS may block installation.
TXT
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
  hdiutil create -volname 'Nosce Island Installer' -srcfolder "$stage" -format UDRW "$writable"
  hdiutil attach -noautoopen -nobrowse -mountpoint "$mount" "$writable" -quiet
  mounted=true
  xcrun SetFile -a C "$mount"
  [[ "$(xcrun GetFileInfo -aC "$mount")" == 1 ]]
  hdiutil detach "$mount" -quiet
  mounted=false
  hdiutil convert "$writable" -format UDZO -ov -o "$1"
)
create_branded_dmg "$output/$package.dmg"
(cd "$output" && shasum -a 256 "$package.dmg" "$package.zip" > SHA256SUMS.txt)
printf 'Universal beta verified: arm64 + x86_64, macOS 14.0+\n'
