# Project release workflow

For completed Nosce Island changes, validate the affected features, commit and push the approved changes to GitHub. The project owner has authorized routine pushes after implementation turns. Follow any narrower instructions for the current task, including preview-only requests.

- Pushing `main` triggers the website's automatic Vercel deployment. Do not manually deploy, promote, or redeploy on Vercel as part of routine updates. Verify the GitHub commit after pushing. When the task calls for production verification, check the public website or download URL directly.
- For Android, verify the signed APK and its checksum before updating the download and in-app update manifest.
- For Mac, let the GitHub Actions release workflow build and publish the Universal DMG. Verify its version and checksum before updating the website manifest. Describe code signing and notarization status accurately.
- For iOS, use the configured Apple signing and App Store Connect channel. Report any missing signing, credentials or review that blocks public availability.
- Keep prior releases available.
