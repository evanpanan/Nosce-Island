# Project release workflow

For completed Nosce Island changes, validate the affected features, commit and push the approved changes, then publish them through the existing channels. The project owner has authorized routine production releases after implementation turns. Follow any narrower instructions for the current task, including preview-only requests.

- The website deploys from `main`. Verify production is serving the intended commit and download manifests.
- For Android, verify the signed APK and its checksum before updating the download and in-app update manifest.
- For Mac, let the GitHub Actions release workflow build and publish the Universal DMG. Verify its version and checksum before updating the website manifest. Describe code signing and notarization status accurately.
- For iOS, use the configured Apple signing and App Store Connect channel. Report any missing signing, credentials or review that blocks public availability.
- Keep prior releases available and verify the live result after publishing.
