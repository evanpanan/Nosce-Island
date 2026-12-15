#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
task_bin="$(mktemp -d)"
trap 'rm -rf "$task_bin"' EXIT
swiftc Mac/MacWatchlist.swift Shared/WatchlistRemoval.swift Tests/Mac/WatchlistChecks.swift -o "$task_bin/mac-checks"
"$task_bin/mac-checks"
swiftc Mac/MacUpdateRelease.swift Tests/Mac/UpdateChecks.swift -o "$task_bin/update-checks"
"$task_bin/update-checks"

swiftc Mac/MacFloatingPanel.swift Tests/Mac/FloatingPanelChecks.swift -o "$task_bin/floating-panel-checks"
"$task_bin/floating-panel-checks"

swiftc Shared/IslandLanguage.swift Shared/IslandQuote.swift Shared/MarketPalette.swift Shared/MarketTrendHistory.swift Mac/MacCandleChart.swift Tests/Mac/TrendChecks.swift -o "$task_bin/trend-checks"
"$task_bin/trend-checks"

swiftc Shared/YahooEquities.swift Shared/PersonalEquities.swift Shared/MarketTrendHistory.swift App/NosceAPI.swift App/CommerceStore.swift Shared/MarketPalette.swift Shared/IslandLanguage.swift Shared/IslandQuote.swift \
  Shared/HyperliquidWire.swift Shared/WidgetSnapshot.swift Tests/Mac/BinanceQuoteChecks.swift Tests/Mac/PersonalEquityChecks.swift -o "$task_bin/binance-quote-checks"
"$task_bin/binance-quote-checks"

swiftc Shared/YahooEquities.swift Shared/PersonalEquities.swift Shared/MarketTrendHistory.swift App/NosceAPI.swift App/CommerceStore.swift Shared/MarketPalette.swift Shared/IslandLanguage.swift Shared/IslandQuote.swift \
  Shared/HyperliquidWire.swift Shared/WidgetSnapshot.swift Tests/Mac/DeviceAccessChecks.swift -o "$task_bin/device-access-checks"
"$task_bin/device-access-checks"
