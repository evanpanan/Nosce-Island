# Nosce Island for Mac — 0.9.0

Requires macOS 13 or later. Native SwiftUI/AppKit app; no iPhone simulator required.

## Run from the existing checkout

1. Pull the latest repository and open `NosceIsland.xcodeproj`.
2. Choose the **NosceIslandMac** scheme and **My Mac** destination.
3. For a local run, select your development team under Signing & Capabilities, then Run (⌘R).

Closing the main window leaves the menu bar app running. Quit from its menu to stop all connections.

- Menu bar: the first watchlist asset; Pro can rotate active assets every 6 seconds.
- Floating card: toggle from the main window or menu bar. Drag its background to move; pin to keep above ordinary windows; lock to disable movement. Opacity and appearance are in Settings.
- Watchlist: drag a card onto another, or use “Move to first” from its context menu. Order applies immediately to menu bar and floating card.
- Free retains 3 active watchlist assets and displays the first in the floating card. Pro supports 8 active assets and a multi-asset card. Saved selections remain when Pro expires.
- Crypto streams connect directly to the existing Hyperliquid/Binance feeds. Stock quotes use the existing operator backend and respect its refresh interval (currently at least 15 seconds). No simulated prices or claim of universal second-by-second stock updates.
- Sleep stops streams, wake reconnects. Disconnects retry with backoff. Stale values carry an old-snapshot indicator. Data only updates while the Mac is awake, online and the app is running.
- Launch at login is off by default and only registers after the user enables it. A signed installation in Applications may be required; macOS approval/errors are shown. Registration is not silently enabled during first launch.

## Personal US stock testing and purchases

This Mac has a separate anonymous installation ID. Open Settings → Personal US stock testing → Copy ID, then authorize that ID in the existing admin Alpaca test configuration. The existing single-test-user policy is preserved; selecting the Mac can replace the iPhone's private test authorization. No Alpaca credentials are stored in this app.

The Mac target intentionally uses the existing `com.cooper.nosceisland` bundle ID and the shared `CommerceStore` verification path. Shared iPhone/Mac Pro purchases require configuring the macOS platform and universal purchase in App Store Connect, plus the operator's Apple verification/products. They are not made live by this code change. No local Pro toggle, fake entitlement or new payment flow is introduced. Watchlists are local to each device; cross-device synchronization is not included.

## Verification

`bash Tests/run-mac-checks.sh`

`xcodebuild -project NosceIsland.xcodeproj -scheme NosceIslandMac -configuration Release -destination 'platform=macOS' CODE_SIGNING_ALLOWED=NO build`

CI compiles the full native target alongside existing iOS/server checks. It does not replace a visual check on a real Mac for window dragging, Spaces, login-item approval, and actual App Store restores. Distribution builds still require Developer ID/App Store signing and the corresponding notarization/review; this repository does not publish an unsigned download as a release.

## Downloadable Universal beta

The `Mac universal beta` workflow builds `arm64 x86_64` explicitly, verifies every embedded Mach-O with `lipo`, performs an ad-hoc integrity signature, and publishes a DMG, ZIP and SHA256SUMS as a GitHub prerelease. Both architectures require macOS 13 or later.

Open the DMG and drag Nosce Island onto Applications in the Finder window. Once copying finishes, open the app from Applications.

For a local DMG build, create a Python virtual environment and run `python -m pip install --require-hashes --only-binary=:all: -r Scripts/mac-dmg-requirements.txt` in it. Set `MAC_DMG_PYTHON` to that environment's Python path when running `Scripts/package-mac.sh`.

This beta is **not Developer ID signed or Apple-notarized**; macOS can block first launch. Do not disable Gatekeeper. A future signed/notarized release requires the operator's Apple Developer credentials in CI; credentials must never be committed or pasted into chat. The public website only enables downloads after its checked release manifest contains the actual published URLs and checksum.

## Notarized drag-to-install DMG

Set `MAC_DEVELOPER_ID_APPLICATION` to a Developer ID Application signing identity with its private key in the build Mac's keychain. Set `MAC_NOTARY_PROFILE` to an existing `notarytool` keychain profile, then run:

```sh
MAC_PACKAGE_FORMAT=dmg-notarized VERSION=0.9.2 BETA_NUMBER=12 bash Scripts/package-mac.sh
```

The build signs the universal app and disk image, submits the DMG to Apple, and validates the stapled ticket before writing the DMG and checksum into `dist-mac-notarized`. Validate a downloaded build on Intel and Apple silicon before publishing it.

## Standard macOS Installer

The Installer package places Nosce Island in `/Applications`. It works on macOS 13 and later for Intel and Apple silicon.

With both Developer ID identities available in the macOS keychain and an existing `notarytool` keychain profile, build the distributable package with:

```sh
MAC_PACKAGE_FORMAT=installer VERSION=0.9.2 BETA_NUMBER=12 bash Scripts/package-mac.sh
```

Set `MAC_DEVELOPER_ID_APPLICATION` and `MAC_DEVELOPER_ID_INSTALLER` to their keychain identity names, and `MAC_NOTARY_PROFILE` to the stored notarization profile name. The script puts a signed package in `dist-mac-installer` after Apple accepts it and stapling succeeds.

`MAC_PACKAGE_FORMAT=installer-preview` builds a separate unsigned package for local Installer UI checks. It is stored in `dist-mac-installer-preview`, outside the public beta release workflow.
