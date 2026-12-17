# Asset marks

Crypto SVGs: https://github.com/spothq/cryptocurrency-icons (CC0-1.0; full terms in CC0.txt).
Company SVGs: https://github.com/simple-icons/simple-icons/tree/12.0.0/icons (CC0-1.0), NVIDIA from develop. Company marks are placed on a white backing for legibility.

Marks identify instruments, not endorsement. Trademark rights remain with their owners.
Both website and iOS bundle the same reviewed vector geometry locally. These vector marks do not require a network request.
Additional US and HK stock marks come from Financial Modeling Prep (https://images.financialmodelingprep.com/symbol/). The Bank of China and China Construction Bank icons use their published favicons (https://www.boc.cn/favicon.ico and https://www.ccb.com/favicon.ico). Native clients check the shared atlas of frequently ranked securities before requesting a ticker PNG from this host. Hong Kong symbols are normalized with the .HK suffix. Unknown assets retain a neutral ticker placeholder. US stocks are resolved separately from crypto; exchange contracts and similarly named tokens are not treated as company shares.

Bundled crypto: BTC, ETH, SOL, BNB, XRP, DOGE, ADA, AVAX, LINK, USDT, USDC.
Bundled stocks: AAPL, TSLA, NVDA, MSFT, GOOGL/GOOG, AMZN, META.

The web chart reuses the native logo atlas and index from Shared. Additional contract
icons use the Hyperliquid and Binance asset hosts. The bundled HYPE SVG comes from
https://app.hyperliquid.xyz/coins/HYPE.svg. Reviewed issuer favicons take precedence
over third-party ticker images. Save one as issuer-<key>.png in Shared/IssuerLogos,
where key is the first 24 lowercase hex digits of SHA-256 of the UTF-8 market:ticker
(e.g. us:ABC or hk:00700). The web build, Mac, iOS and Android bundle the same reviewed files.
