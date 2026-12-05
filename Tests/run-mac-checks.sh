#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
task_bin="$(mktemp -d)"
trap 'rm -rf "$task_bin"' EXIT
swiftc Mac/MacWatchlist.swift Tests/Mac/WatchlistChecks.swift -o "$task_bin/mac-checks"
"$task_bin/mac-checks"
swiftc Mac/MacUpdateRelease.swift Tests/Mac/UpdateChecks.swift -o "$task_bin/update-checks"
"$task_bin/update-checks"

swiftc -target "$(uname -m)-apple-macosx14.0" \
  App/NosceAPI.swift App/CommerceStore.swift Shared/HyperliquidWire.swift Shared/IslandQuote.swift \
  Shared/WidgetSnapshot.swift Mac/MacWatchlist.swift Tests/Mac/CatalogChecks.swift -o "$task_bin/catalog-checks"
"$task_bin/catalog-checks"
