# Alpaca response samples

WireMock fixtures for the REST client tests (P2-T03). They follow the official Alpaca documentation,
read on 2026-12-01. Each file was rebuilt from the field names, types and example values that the page
documents (not a byte-for-byte copy): where the page shows example values they are kept; values marked
"illustrative" below were filled in to match the documented type, because the page shows no example.

Format facts the tests rely on (from the same pages):

- Trading API: decimals are JSON **strings** (`"qty": "0.02"`); timestamps are RFC 3339 strings.
- Market data API: prices and sizes are JSON **numbers**; `t` is an RFC 3339 string.
- Error bodies: only one example is documented (`{"code": 42210000, "message": "..."}`, orders page);
  no general error schema is documented. Error fixtures other than that one are illustrative.

| File | Endpoint | Source |
| --- | --- | --- |
| `account.json` | `GET /v2/account` | https://docs.alpaca.markets/reference/getaccount-1 (field set and `status`, `crypto_status`, `crypto_tier`, `multiplier`, `options_trading_level`, `user_configurations`, `admin_configurations` from the example; amounts illustrative) |
| `assets-crypto.json` | `GET /v2/assets?asset_class=crypto` | https://docs.alpaca.markets/us/reference/get-v2-assets-1.md (array of Asset); BTC/USD pair values from https://docs.alpaca.markets/docs/crypto-trading ; ETH/USD entry illustrative |
| `asset-btc-usd.json` | `GET /v2/assets/{symbol_or_asset_id}` | https://docs.alpaca.markets/reference/get-v2-assets-symbol_or_asset_id and the BTC/USD pair of https://docs.alpaca.markets/docs/crypto-trading |
| `order-limit-eth-usd.json` | `POST /v2/orders`, `GET /v2/orders/{order_id}`, `GET /v2/orders:by_client_order_id` | `CryptoOrderResponse` example of https://docs.alpaca.markets/reference/postorder (ids and timestamps illustrative) |
| `orders-open.json` | `GET /v2/orders?status=open` | https://docs.alpaca.markets/us/reference/getallorders-1.md (array of Order; same order as above) |
| `positions.json` | `GET /v2/positions` | https://docs.alpaca.markets/reference/getallopenpositions (Position schema; the page only has equity examples, so the crypto values are illustrative) |
| `activities-cfee.json` | `GET /v2/account/activities/CFEE` | CFEE example of https://docs.alpaca.markets/docs/crypto-trading ; endpoint https://docs.alpaca.markets/reference/getaccountactivitiesbyactivitytype-1 |
| `error-422-limit-price.json` | 422 of `POST /v2/orders` | error example of https://docs.alpaca.markets/docs/orders-at-alpaca |
| `error-403-buying-power.json` | 403 of `POST /v2/orders` ("Buying power or shares is not sufficient.") | https://docs.alpaca.markets/reference/postorder (body illustrative) |
| `error-404.json`, `error-429.json` | 404 / 429 | body illustrative (status codes: assets page for 404; 429 is not documented for the Trading API, the market data pages document it) |
| `bars-btc-usd.json` | `GET /v1beta3/crypto/us/bars` | https://docs.alpaca.markets/reference/cryptobars-1 (example values) |
| `orderbooks-btc-usd.json` | `GET /v1beta3/crypto/us/latest/orderbooks` | https://docs.alpaca.markets/reference/cryptolatestorderbooks-1 (structure and `t` from the example; price levels illustrative) |
| `quotes.json` | `GET /v1beta3/crypto/us/latest/quotes` | https://docs.alpaca.markets/reference/cryptolatestquotes-1 (structure and symbols from the example; values illustrative) |

Points the documentation leaves open are checked on the real paper account in P2-T09
(`docs/verification/alpaca-findings.md`): crypto orders by `notional`, the symbol form of
`GET /v2/assets/{symbol}` (`BTC%2FUSD` vs `BTCUSD`), the REST rate limit and the error body format.
