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
stage="$build_dir/package"
mkdir -p "$stage"
ditto "$app" "$stage/Nosce Island.app"
ln -s /Applications "$stage/Applications"
cat > "$stage/READ ME.txt" <<'TXT'
Nosce Island for Mac — public beta
Apple silicon + Intel. Requires macOS 14 or later.
Drag Nosce Island.app into Applications.
This beta is ad-hoc signed for integrity, not Developer ID signed or Apple-notarized.
macOS may block first launch. Do not disable Gatekeeper or other security protections.
If you do not want to approve an unnotarized beta, wait for the signed release.
Crypto uses live data sources. US stocks require separate personal-test authorization.
Island Pro is a planned NOSCE membership benefit; membership linking is not available yet.
TXT
package="Nosce-Island-${release_label}-mac-universal"
ditto -c -k --sequesterRsrc --keepParent "$stage/Nosce Island.app" "$output/$package.zip"
hdiutil create -volname 'Nosce Island' -srcfolder "$stage" -ov -format UDZO "$output/$package.dmg"
(cd "$output" && shasum -a 256 "$package.dmg" "$package.zip" > SHA256SUMS.txt)
printf 'Universal beta verified: arm64 + x86_64, macOS 14.0+\n'
