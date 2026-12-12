# Prism error catalog

Every rejected `POST /v1/chat/completions` returns:

```json
{"error":{"message":"...","type":"...","code":"..."}}
```

Provider API keys and other tenants' data are never included in `message`.

| Case | HTTP | `type` and `code` | Extra |
|---|---|---|---|
| Missing, empty, non-bearer, unknown, or disabled virtual key | 401 | `authentication_error` | |
| Requested model is not on the key's allowlist | 403 | `model_not_allowed` | Message lists the models that key may use |
| Requests-per-minute window is full, or the limit is 0 | 429 | `rate_limit_exceeded` | `Retry-After` is the seconds until the next 60-second window |
| Monthly budget cannot cover the reservation | 402 | `budget_exceeded` | |
| Unknown model or alias | 404 | `not_found_error` | |
| Malformed JSON, missing `model`, empty `messages`, or `stream` not a boolean | 400 | `invalid_request_error` | |
| Every provider in the chain failed | 502 | `upstream_error` | |
| Cross-site browser write | 403 | `cross_site_refused` | Raised by the same-origin filter |

`x-prism-provider`, `x-prism-cache`, `x-prism-fallback`, and `x-prism-cost-usd` are set on these responses. Before a provider has served the request, `x-prism-provider` is `none`, cache is `miss`, fallback is `false`, and the cost is `0.00000000`.

Budget admission reserves `estimated prompt tokens + max_tokens` (or `prism.default-completion-tokens`, default 64) priced at the primary model. The budget-demo key's monthly budget is below that reservation, so its first call is rejected.

`tokens_per_minute` is stored with each virtual key and is not enforced. Token totals are known only after the provider responds, so a correct atomic token window is a known limitation. Requests per minute are enforced.
