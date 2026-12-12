# Seeded demo keys

The gateway loads these four tenants from `src/main/resources/data/seed_keys.json` on startup and upserts them into `virtual_keys`. Keep the key strings and alias names as they are. The smoke test, the load test, and this walkthrough call them by these values.

| Team | Virtual key | Allowlist | Cache | Requests / minute | Monthly budget |
|---|---|---|---|---:|---:|
| search | `prism-sk-search-1a2b3c` | `fast` | on, threshold 0.92 | 60 | $50 |
| research | `prism-sk-research-4d5e6f` | `fast`, `smart`, `auto` | off | 300 | $500 |
| free-tier | `prism-sk-free-7g8h9i` | `fast` | on, threshold 0.85 | 10 | $5 |
| budget-demo | `prism-sk-budget-demo-0j1k2l` | `fast` | off | 60 | $0.00001 |

`tokens_per_minute` is stored on each row and is not enforced.

The ops console and `GET /admin/**` use a separate admin key, `prism-admin-dev` (`PRISM_ADMIN_KEY`). A virtual key is rejected there with 401 `Invalid API key.`

Mock providers, started by `gradlew.bat mocks`:

| Name | Base URL | Key the gateway sends |
|---|---|---|
| alpha | `http://localhost:9001/v1` | `mock-key-alpha` |
| beta | `http://localhost:9002/v1` | `mock-key-beta` |

`fast` is `alpha-small`, then `beta-small`. `smart` is `alpha-large`, then `beta-large`. Failure injection is on the mock, at `POST http://localhost:9001/admin/config`. That path is not the gateway's `/admin` API and does not use the admin key.

Prices the gateway bills, USD per 1M tokens, from `model_pricing.json`: alpha-small 0.15 / 0.60, alpha-large 3 / 15, beta-small 0.10 / 0.40, beta-large 2.50 / 10. The mock counts tokens as whitespace-separated words.

# Reproduce the demo

Commands are for PowerShell. Use `curl.exe`, because `curl` in PowerShell is `Invoke-WebRequest`. The gateway listens on port **8094**. Run the paraphrase steps only after `python scripts\download_minilm.py`, so startup logs `Semantic embedder active: onnx-minilm`.

## 1. Start the mocks and the gateway

Terminal 1, Postgres (Docker, or the embedded starter):

```bat
docker compose up -d
```

or

```bat
gradlew.bat localPostgres
```

Terminal 2:

```bat
gradlew.bat mocks
```

Terminal 3:

```bat
gradlew.bat bootRun
```

Health:

```bat
curl.exe -s http://localhost:9001/health
curl.exe -s http://localhost:9002/health
curl.exe -s http://localhost:8094/health
```

Each mock returns `{"status": "ok", "name": "alpha"}` or `"beta"`. The gateway returns `{"status":"ok"}`.

## 2. Search key, non-streaming, cache miss

Pass the JSON in single quotes so PowerShell leaves the double quotes intact.

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-search-1a2b3c" `
  -H "Content-Type: application/json" `
  -d '{"model":"fast","messages":[{"role":"user","content":"How do I reset my password on the dashboard?"}]}'
```

Expect HTTP 200, `x-prism-provider: alpha`, `x-prism-cache: miss`, `x-prism-fallback: false`, and `x-prism-cost-usd` as an 8-decimal string. The body is an OpenAI chat completion with `choices` and `usage`. The reply text starts with `[alpha:alpha-small]`.

## 3. Streaming

```powershell
curl.exe -N http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-search-1a2b3c" `
  -H "Content-Type: application/json" `
  -d '{"model":"fast","stream":true,"messages":[{"role":"user","content":"Explain how server-sent events work."}]}'
```

`-N` disables curl's buffer, so each `data:` line appears as the gateway flushes it. The last `data:` line is exactly `data: [DONE]`. The line before it is a comment, `: prism-cost-usd=0.00000000` with eight decimals. That comment is the settled cost. The opening `x-prism-cost-usd` header is the pre-flight estimate, with `x-prism-cost-estimated: true`.

## 4. Exact repeat, then the paraphrase

Repeat the password prompt from step 2. Expect `x-prism-cache: hit`, `x-prism-provider: cache`, and `x-prism-cost-usd: 0.00000000`.

Then the paraphrase (`req_cache_a2` in `sample_requests.jsonl`):

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-search-1a2b3c" `
  -H "Content-Type: application/json" `
  -d '{"model":"fast","messages":[{"role":"user","content":"What are the steps to reset my dashboard password?"}]}'
```

With the ONNX embedder this is a hit at the search threshold of 0.92. The stored alpha answer is replayed. The provider is `cache`.

The near-miss (`req_cache_a3`) stays a miss:

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-search-1a2b3c" `
  -H "Content-Type: application/json" `
  -d '{"model":"fast","messages":[{"role":"user","content":"How do I reset my two-factor authentication on the dashboard?"}]}'
```

Expect `x-prism-cache: miss` and `x-prism-provider: alpha`.

Pair B in the smoke test ("refund policy" / "can I get my money back") can miss at 0.92. That warning is accepted. Do not lower the threshold.

Use a prompt you have not sent before for the failover step later. A cache hit would return `cache` and would not call beta.

## 5. Research key, `auto`

`route_011`, short but a proof. Expect `x-prism-routed-to: smart` and `x-prism-provider: alpha` (`alpha-large`).

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-research-4d5e6f" `
  -H "Content-Type: application/json" `
  -d '{"model":"auto","messages":[{"role":"user","content":"Prove that the square root of 2 is irrational."}]}'
```

`route_006`, a long roster lookup. Expect `x-prism-routed-to: fast` and `alpha-small`.

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-research-4d5e6f" `
  -H "Content-Type: application/json" `
  -d '{"model":"auto","messages":[{"role":"user","content":"Here is our on-call roster for the next two weeks: Monday - Priya, Tuesday - Chen, Wednesday - Amara, Thursday - Diego, Friday - Fatima, Saturday - Lukas, Sunday - Mei, next Monday - Tom, next Tuesday - Sara, next Wednesday - Ravi, next Thursday - Ana, next Friday - Kofi, next Saturday - Elif, next Sunday - Jonas. Who is on call this Thursday?"}]}'
```

The research key's cache is off, so both are `x-prism-cache: miss`. The route reason is also on the request log, visible in the ops console as `smart: ...` or `fast: ...`.

Score the full eval set:

```bat
gradlew.bat routingEval
```

The classifier must beat the length-only baseline on `src/main/resources/data/routing_eval.jsonl`. The command exits non-zero when it does not.

The search key cannot call `smart` or `auto`. The same proof with `prism-sk-search-1a2b3c` and `"model":"smart"` is HTTP 403 `model_not_allowed`.

## 6. Free-tier rate limit

The free key admits 10 requests per 60-second window, aligned to the UTC minute. Cache hits count. Wait until the next minute if this key was used recently, otherwise the first call is already 429.

```powershell
1..12 | ForEach-Object {
  $body = '{"model":"fast","messages":[{"role":"user","content":"rate-limit ping ' + $_ + '"}]}'
  curl.exe -s -o NUL -w "%{http_code}`n" http://localhost:8094/v1/chat/completions `
    -H "Authorization: Bearer prism-sk-free-7g8h9i" `
    -H "Content-Type: application/json" `
    -d $body
}
```

Expect ten `200` lines and then `429`. A 429 body is:

```json
{"error":{"message":"Rate limit of 10 requests per minute exceeded.","type":"rate_limit_exceeded","code":"rate_limit_exceeded"}}
```

`Retry-After` is the seconds until the next window.

The official check is the load test. Run it in a fresh minute:

```bat
python src\main\resources\scripts\load_test.py --url http://localhost:8094 --key prism-sk-free-7g8h9i --model fast --requests 30 --concurrency 10 --rpm-limit 10
```

Exit 0 means at most 10 of the 30 calls returned 200. Exit 1 means over-admission, or zero successes.

## 7. Budget-demo key

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-budget-demo-0j1k2l" `
  -H "Content-Type: application/json" `
  -d '{"model":"fast","messages":[{"role":"user","content":"hello"}]}'
```

The first call is HTTP 402. The monthly budget is `$0.00001`. Before the provider is called, the gateway reserves whitespace prompt tokens plus 64 completion tokens at `alpha-small` prices. That reservation is about `$0.00003855` for a one-word prompt, which is already over the budget, so nothing is settled and a second call is 402 as well. The cache is off, so a `$0` hit cannot hide the rejection.

```json
{"error":{"message":"Monthly budget of $0.00001 exhausted for this key","type":"budget_exceeded","code":"budget_exceeded"}}
```

## 8. Take alpha down, then restore it

Use a prompt that is not already cached. The search key's cache would otherwise answer without calling a provider.

```powershell
curl.exe -s -X POST http://localhost:9001/admin/config -H "Content-Type: application/json" -d '{"mode":"down"}'
```

The mock returns the new config. Then:

```powershell
curl.exe -s -D - http://localhost:8094/v1/chat/completions `
  -H "Authorization: Bearer prism-sk-search-1a2b3c" `
  -H "Content-Type: application/json" `
  -d '{"model":"fast","messages":[{"role":"user","content":"What is a circuit breaker in an API gateway?"}]}'
```

Expect HTTP 200, `x-prism-provider: beta`, `x-prism-fallback: true`, and a reply that starts with `[beta:beta-small]`. Alpha answers 503. The gateway retries that model up to 3 times (200 ms, then 400 ms) and then calls beta. The client still receives one response.

Restore alpha:

```powershell
curl.exe -s -X POST http://localhost:9001/admin/config -H "Content-Type: application/json" -d '{"mode":"ok","latency_ms":0,"fail_rate":0}'
```

A later new prompt returns to `x-prism-provider: alpha` and `x-prism-fallback: false`. One short outage does not open the circuit, because the breaker waits for two samples. After several failures, alpha can stay skipped for the rest of the 60-second sample window even though the mock is healthy again.

A delay still completes on alpha when it is inside the timeout. `{"latency_ms": 3000}` adds about 3 seconds and the response is still alpha. A non-streaming call fails that attempt after 60 seconds (`PRISM_UPSTREAM_READ_TIMEOUT`). A stream fails the attempt when the first byte takes longer than 20 seconds. Those timeouts are what keep a hung provider from holding the client open with no limit. `mode: down` is the failover to show live, because it returns in about a second.

## 9. Ops console

Open `http://localhost:8094/ops`. Enter `prism-admin-dev` and press Refresh.

The page shows this UTC month for the four seed keys, the 50 newest logs, and the cache hit rate. After the steps above you should see the search key's cache hits, the free key's `rejected_rate_limit` rows, the budget-demo key's `rejected_budget` rows, and the research key's `fast` and `smart` route reasons. Cost cells are the 8-decimal strings from the API.

The same numbers over HTTP:

```powershell
curl.exe -s -H "Authorization: Bearer prism-admin-dev" "http://localhost:8094/admin/usage?key=prism-sk-search-1a2b3c&from=2026-12-01&to=2026-12-31"
curl.exe -s -H "Authorization: Bearer prism-admin-dev" "http://localhost:8094/admin/logs?limit=10"
curl.exe -s -H "Authorization: Bearer prism-admin-dev" "http://localhost:8094/admin/cache/stats"
```

`from` and `to` still include the whole UTC month. Change the dates if the demo is in another month.

## 10. Smoke test and load test

```bat
python src\main\resources\scripts\smoke_test.py --url http://localhost:8094 --key prism-sk-search-1a2b3c
```

Expect 0 failed. Pair B may print WARN. Exit code 0.

Run the load test from step 6 in a minute that still has room on the free key. Then compare the script's token lines with `logged_prompt_tokens` and `logged_completion_tokens` on `GET /admin/usage` for `prism-sk-free-7g8h9i`. Those logged totals include tokens replayed on cache hits. `prompt_tokens` and `cost_usd` are the settled columns and do not add a cache hit a second time. The script prints the sum of cost headers to six decimals, so `0.00012180` appears as `0.000122`.
