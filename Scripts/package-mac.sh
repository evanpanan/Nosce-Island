#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${VERSION:?Set the release version}"
: "${BETA_NUMBER:?Set the beta number}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$BETA_NUMBER" =~ ^[0-9]+$ ]] || exit 2
release_label="${VERSION}-beta.${BETA_NUMBER}"
build_dir="${RUNNER_TEMP:-/tmp}/nosce-universal-${BETA_NUMBER}"
format="${MAC_PACKAGE_FORMAT:-dmg}"
output="$PWD/dist-mac"
app_sign=(--force --sign -)
installer_sign=()
case "$format" in
  dmg) ;;
  dmg-notarized)
    : "${MAC_DEVELOPER_ID_APPLICATION:?Set the Developer ID Application signing identity}"
    : "${MAC_NOTARY_PROFILE:?Set the notarytool keychain profile}"
    [[ "$MAC_DEVELOPER_ID_APPLICATION" == "Developer ID Application: "* ]]
    if ! security find-identity -v -p codesigning | grep -F "\"$MAC_DEVELOPER_ID_APPLICATION\"" >/dev/null; then
      printf 'The Developer ID Application signing identity and private key must be available in the keychain.\n' >&2
      exit 2
    fi
    app_sign=(--force --sign "$MAC_DEVELOPER_ID_APPLICATION" --options runtime --timestamp)
    build_dir="$build_dir-notarized"
    output="$PWD/dist-mac-notarized"
    ;;
  installer-preview) output="$PWD/dist-mac-installer-preview" ;;
  installer)
    : "${MAC_DEVELOPER_ID_APPLICATION:?Set the Developer ID Application signing identity}"
    : "${MAC_DEVELOPER_ID_INSTALLER:?Set the Developer ID Installer signing identity}"
    : "${MAC_NOTARY_PROFILE:?Set the notarytool keychain profile}"
    [[ "$MAC_DEVELOPER_ID_APPLICATION" == "Developer ID Application: "* ]]
    [[ "$MAC_DEVELOPER_ID_INSTALLER" == "Developer ID Installer: "* ]]
    app_sign=(--force --sign "$MAC_DEVELOPER_ID_APPLICATION" --options runtime --timestamp)
    installer_sign=(--sign "$MAC_DEVELOPER_ID_INSTALLER")
    output="$PWD/dist-mac-installer"
    ;;
  *) printf 'Unknown Mac package format: %s\n' "$format" >&2; exit 2 ;;
esac
mkdir -p "$output"
bash Tests/run-mac-checks.sh
xcodebuild -project NosceIsland.xcodeproj -scheme NosceIslandMac -configuration Release \
  -destination 'generic/platform=macOS' -derivedDataPath "$build_dir" \
  ARCHS='arm64 x86_64' ONLY_ACTIVE_ARCH=NO CODE_SIGNING_ALLOWED=NO \
  MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$BETA_NUMBER" build
app="$build_dir/Build/Products/Release/NosceIslandMac.app"
test -d "$app"
# The bundled XPC service only installs verified updates of its enclosing app.
service="$app/Contents/XPCServices/com.cooper.nosceisland.updater.xpc"
mkdir -p "$service/Contents/MacOS"
cp Mac/Updater/Info.plist "$service/Contents/Info.plist"
for arch in arm64 x86_64; do
  xcrun swiftc -target "$arch-apple-macos13.0" -O \
    Mac/Updater/InstallerService.swift Mac/Updater/UpdateConnection.swift \
    Mac/MacUpdateRelease.swift Mac/MacUpdateInstaller.swift -o "$build_dir/IslandUpdater-$arch"
done
lipo -create "$build_dir"/IslandUpdater-{arm64,x86_64} -output "$service/Contents/MacOS/NosceUpdateInstaller"
codesign "${app_sign[@]}" "$service"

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
# The standard public beta keeps its ad-hoc integrity signature.
if [[ -d "$app/Contents/Frameworks" ]]; then
  while IFS= read -r -d '' binary; do
    if file "$binary" | grep -q 'Mach-O'; then codesign "${app_sign[@]}" "$binary"; fi
  done < <(find "$app/Contents/Frameworks" -type f -print0)
fi
codesign "${app_sign[@]}" --entitlements Mac/NosceIslandMac.entitlements "$app"
codesign --verify --deep --strict --verbose=2 "$app"
package="Nosce-Island-${release_label}-mac-universal"
stage="$(mktemp -d "$build_dir/package.XXXXXXXX")"
trap 'rm -rf "$stage"' EXIT
app_name="Nosce Island.app"
notarize() {
  local artifact="$1"
  local receipt="$stage/notarization.json"
  if ! xcrun notarytool submit "$artifact" --keychain-profile "$MAC_NOTARY_PROFILE" --wait --output-format json > "$receipt" ||
     [[ "$(plutil -extract status raw -o - "$receipt")" != Accepted ]]; then
    cat "$receipt" >&2
    return 1
  fi
  xcrun stapler staple "$artifact"
  xcrun stapler validate "$artifact"
}

if [[ "$format" == installer || "$format" == installer-preview ]]; then
  payload="$stage/payload"
  mkdir "$payload"
  ditto "$app" "$payload/$app_name"
  component="$stage/Component.plist"
  bundle_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Contents/Info.plist")"
  minimum="$(/usr/libexec/PlistBuddy -c 'Print :LSMinimumSystemVersion' "$app/Contents/Info.plist")"
  pkgbuild --analyze --root "$payload" "$component"
  /usr/libexec/PlistBuddy -c 'Set :0:BundleIsRelocatable false' "$component"
  pkgbuild --root "$payload" --component-plist "$component" --identifier "$bundle_id" \
    --version "${VERSION}.${BETA_NUMBER}" --install-location /Applications "$stage/IslandApp.pkg"

  cat > "$stage/Distribution" <<XML
<?xml version="1.0" encoding="UTF-8"?>
<installer-gui-script minSpecVersion="2">
  <title>Nosce Island</title>
  <options customize="never" hostArchitectures="arm64,x86_64"/>
  <domains enable_localSystem="true" enable_currentUserHome="false" enable_anywhere="false"/>
  <volume-check><allowed-os-versions><os-version min="$minimum"/></allowed-os-versions></volume-check>
  <choices-outline><line choice="app"/></choices-outline>
  <choice id="app" visible="false"><pkg-ref id="$bundle_id"/></choice>
  <pkg-ref id="$bundle_id">IslandApp.pkg</pkg-ref>
</installer-gui-script>
XML

  result="$stage/$package.pkg"
  productbuild --distribution "$stage/Distribution" --package-path "$stage" \
    ${installer_sign[@]+"${installer_sign[@]}"} "$result"
  if [[ "$format" == installer ]]; then
    pkgutil --check-signature "$result"
    notarize "$result"
  else
    package="$package-installer-preview"
  fi
  mv "$result" "$output/$package.pkg"
  printf 'Installer ready: %s\n' "$output/$package.pkg"
  exit 0
fi

ditto "$app" "$stage/$app_name"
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
artifacts=("$package.dmg")
if [[ "$format" == dmg ]]; then
  ditto -c -k --sequesterRsrc --keepParent "$stage/$app_name" "$output/$package.zip"
  artifacts+=("$package.zip")
fi
create_branded_dmg() (
  work="$(mktemp -d "$build_dir/installer-image.XXXXXXXX")"
  mount="$work/volume"
  image="$work/installer.dmg"
  mounted=false
  cleanup() {
    if [[ "$mounted" == true ]] && ! hdiutil detach "$mount" -quiet; then
      return
    fi
    rm -rf "$work"
  }
  trap cleanup EXIT
  mkdir "$mount"

  xcrun swift Scripts/render-mac-dmg-background.swift "$work/background.png"
  "${MAC_DMG_PYTHON:-python3}" Scripts/package-mac-dmg.py "$stage" "$work/background.png" "$image"
  hdiutil attach -noautoopen -nobrowse -mountpoint "$mount" "$image" -quiet
  mounted=true
  test -d "$mount/$app_name"
  [[ "$(readlink "$mount/Applications")" == /Applications ]]
  [[ "$(xcrun GetFileInfo -aC "$mount")" == 1 ]]
  codesign --verify --deep --strict "$mount/$app_name"
  test -s "$mount/.DS_Store"
  test -s "$mount/.background.tiff"
  hdiutil detach "$mount" -quiet
  mounted=false
  if [[ "$format" == dmg-notarized ]]; then
    bundle_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$stage/$app_name/Contents/Info.plist")"
    codesign --sign "$MAC_DEVELOPER_ID_APPLICATION" --timestamp --identifier "$bundle_id.disk-image" "$image"
    notarize "$image"
    codesign --verify --strict "$image"
  fi
  mv "$image" "$1"
)
create_branded_dmg "$output/$package.dmg"
(cd "$output" && shasum -a 256 "${artifacts[@]}" > SHA256SUMS.txt)
printf 'Universal beta verified: arm64 + x86_64, macOS 13.0+\n'
