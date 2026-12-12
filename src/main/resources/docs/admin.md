# Admin read APIs

`GET /admin/usage`, `GET /admin/logs`, and `GET /admin/cache/stats` are operator reads. They do not admit chat traffic, reserve budget, or write cache entries.

Every `/admin/**` route requires `Authorization: Bearer <admin key>`. The key is `prism.admin-key` (`PRISM_ADMIN_KEY`). The dev default is `prism-admin-dev`. A missing token, a wrong token, a virtual key, or a blank admin key is 401:

```json
{"error":{"message":"Invalid API key.","type":"authentication_error","code":"authentication_error"}}
```

Virtual keys are not accepted on these routes. Allowlist, rate limit, and budget checks do not run. The admin key is not written to logs or to the response.

## Usage

`GET /admin/usage?key={virtualKey}&from={yyyy-MM-dd}&to={yyyy-MM-dd}`

`usage_periods` stores one row per virtual key per UTC calendar month (`period` is `YYYY-MM`). `from` and `to` are inclusive dates, and every month that overlaps that range is included. A mid-month `from` or `to` still includes the whole month. There is no daily bucket.

`requests`, `prompt_tokens`, `completion_tokens`, `cache_hits`, and `cost_usd` are the settled sums of those months. `cost_usd` and `reserved_usd` are 8-decimal plain strings, the same format as `x-prism-cost-usd`. `reserved_usd` is in-flight budget, not spend. The response field `reserved_usd_note` says so.

A cache hit increments `requests` and `cache_hits` and does not add tokens or cost again. `prompt_tokens` and `completion_tokens` are those settled columns. `logged_prompt_tokens` and `logged_completion_tokens` are a separate sum of `request_logs` for outcomes `ok`, `completed`, and `cache_hit` in the same months. A cache-hit log row still stores the token counts that were replayed in the response body, so the logged totals match what `load_test.py` prints when it sums `usage` on every HTTP 200. The script prints the sum of `x-prism-cost-usd` with six decimal places, so `0.00012180` appears as `0.000122`. This API returns the 8-decimal settled string.

`requests` counts provider completions and cache hits. Rate-limit rejections (429) are not included.

A missing `key`, `from`, or `to` is 400 `invalid_request_error`. An unknown virtual key is 404 `not_found_error`. A known key with no rows in range returns zeros and `cost_usd` of `0.00000000`.

## Logs

`GET /admin/logs?key={virtualKey}&limit={n}`

Rows come from `request_logs`, newest `id` first. `key` is optional. When it is set, only that key is returned, and an unknown key is 404. `limit` defaults to 50 and is capped at 200.

The JSON names match the data-model log entry. `resolved_provider` is the `provider` column (`alpha`, `beta`, `cache`, or null). `status` is `outcome`. `http_status` is `status_code`. `cost_usd` is the 8-decimal string. `route_reason` is `routed_tier` and, when present, `routed_reason` joined as `tier: reason`. Prompt and response bodies are not stored and are not returned.

## Cache stats

`GET /admin/cache/stats` and `GET /admin/cache/stats?key={virtualKey}`

Hits and misses count completed cache decisions:

- Hit: outcome `cache_hit`, or outcome `ok` / `completed` with `cache_result=hit`.
- Miss: outcome `ok` or `completed` with `cache_result=miss`.
- Hit rate: `hits / (hits + misses)`. The rate is 0 when that denominator is 0.

Rows whose outcome starts with `rejected_` are not misses. They are written with `cache_result=miss` before a lookup happens.

`month`, `month_requests`, and `month_cache_hits` are the current UTC month from `usage_periods`. An unknown key is 404. Reading stats does not change cache contents.

## What these routes do not do

`smoke_test.py` and `load_test.py` call only `POST /v1/chat/completions`. Chat status codes, `x-prism-*` headers, streaming `data: [DONE]`, the 401 virtual-key rejection, the 404 unknown model, the 429 rate limit, and the 402 budget rejection are unchanged. The rate limit still runs before the cache lookup, so a cache hit still consumes one request toward the per-minute cap.
