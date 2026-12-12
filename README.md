# Prism LLM gateway

Prism accepts an OpenAI-style chat request, applies a virtual key's limits, and forwards the call to a provider. Callers use `POST /v1/chat/completions`. They choose a model alias (`fast`, `smart`, or `auto`) or a concrete model name. They do not choose the upstream URL.

The gateway authenticates the key, checks the model allowlist, enforces requests per minute and the monthly budget, classifies `auto`, looks up the semantic cache, and otherwise calls a provider with retries and failover. Spend and request logs are written to PostgreSQL.

Java 21, Spring Boot 4.2, Gradle, PostgreSQL. The provider adapter speaks the OpenAI chat-completions API, so the mock providers and a real `/v1` endpoint are the same code with different `base_url` and `api_key` values.

## Setup

From the repository root, use `gradlew.bat` on Windows and `./gradlew` on macOS or Linux.

### Requirements

- JDK 21
- PostgreSQL 14 or newer
- Python 3.9 or newer, for the mock providers and the smoke and load scripts

### 1. Start Postgres

With Docker:

```bash
docker compose up -d
```

That starts Postgres 16. The database, user, and password are `prism`. The port is 5432. Data is kept in the `prism_pg` volume. `docker-compose.yml` starts Postgres only. It does not start the gateway.

Without Docker:

```bat
gradlew.bat localPostgres
```

That starts an embedded Postgres on port 5432 with the same database, user, and password, and it keeps running until the process is stopped.

Override the connection with `PRISM_DB_URL`, `PRISM_DB_USER`, and `PRISM_DB_PASSWORD`. The defaults in `src/main/resources/application.yml` are `jdbc:postgresql://localhost:5432/prism`, user `prism`, password `prism`.

### 2. Download the semantic embedder

```bat
python scripts\download_minilm.py
```

This writes `models/minilm/model.onnx` and `tokenizer.json` (both gitignored). When both files are present, startup logs `Semantic embedder active: onnx-minilm` (all-MiniLM-L6-v2, 384 dimensions, mean pooling, L2 normalization). When they are absent, the gateway uses a deterministic hashing embedder (256 dimensions) and paraphrase matches will not pass the smoke test. Search stays at similarity 0.92 and free-tier stays at 0.85.

### 3. Start the mock providers

In a second terminal:

```bat
gradlew.bat mocks
```

Alpha listens on `http://localhost:9001/v1` with key `mock-key-alpha`. Beta listens on `http://localhost:9002/v1` with key `mock-key-beta`. Those values are the defaults in `src/main/resources/data/gateway_config.sample.json`.

### 4. Start the gateway

In a third terminal:

```bat
gradlew.bat bootRun
```

The app listens on port **8094**. Flyway applies `src/main/resources/db/migration/V1__init.sql`. `CatalogSeeder` upserts model prices and the four virtual keys. The admin key defaults to `prism-admin-dev`.

To point alpha or beta at a real OpenAI-compatible API, set these before `bootRun` and restart. The base URL must be absolute and end in `/v1`. The gateway appends `/chat/completions`.

```bat
set PRISM_PROVIDER_ALPHA_BASE_URL=https://api.openai.com/v1
set PRISM_PROVIDER_ALPHA_API_KEY=sk-your-key
set PRISM_PROVIDER_BETA_BASE_URL=https://api.openai.com/v1
set PRISM_PROVIDER_BETA_API_KEY=sk-your-key
```

A full replacement catalog can be passed with `PRISM_CONFIG_PATH`. The four variables above still override `base_url` and `api_key` for the named provider. Restart after a change. Provider instances are cached after the first load. Do not commit real keys.

`application.yml` also lists `openai` and `ollama` under `prism.gateway.providers`. Those settings belong to `POST /api/v1/chat/completions`. They do not change the Prism `/v1` path.

### Seed keys

| Team | Virtual key | Models | Cache | RPM | Monthly budget |
|---|---|---|---|---:|---:|
| search | `prism-sk-search-1a2b3c` | `fast` | on, 0.92 | 60 | $50 |
| research | `prism-sk-research-4d5e6f` | `fast`, `smart`, `auto` | off | 300 | $500 |
| free-tier | `prism-sk-free-7g8h9i` | `fast` | on, 0.85 | 10 | $5 |
| budget-demo | `prism-sk-budget-demo-0j1k2l` | `fast` | off | 60 | $0.00001 |

`tokens_per_minute` is stored with each key and is not enforced. The budget-demo monthly budget is below one reservation, so its first call returns 402. Its cache is off, so a free cache hit cannot hide that rejection.

A virtual key is rejected on `/admin/**`. Use `PRISM_ADMIN_KEY` (default `prism-admin-dev`) there.

The same four keys, the mock ports, and a step-by-step reproduction of the demo (cache hit, `auto` routing, the free-tier burst, the budget rejection, and alpha failover) are in `src/main/resources/docs/demo.md`.

### Check that it works

```bat
python src\main\resources\scripts\smoke_test.py --url http://localhost:8094 --key prism-sk-search-1a2b3c
```

After the free key's current minute is empty:

```bat
python src\main\resources\scripts\load_test.py --url http://localhost:8094 --key prism-sk-free-7g8h9i --model fast --requests 30 --concurrency 10 --rpm-limit 10
```

The load test exits 1 when more than 10 calls return 200 inside one minute, or when none succeed. It prints client token totals and the sum of `x-prism-cost-usd`. Compare those with `GET /admin/usage`. The script prints cost to six decimal places, so the exact header `0.00012180` appears as `0.000122`.

```bat
gradlew.bat test
gradlew.bat routingEval
gradlew.bat cacheScores
```

`routingEval` scores `auto` against a length-only baseline and exits non-zero when the classifier does not win on `src/main/resources/data/routing_eval.jsonl`. `cacheScores` prints cosine similarity for the smoke paraphrase pairs.

## API

### Chat

`POST /v1/chat/completions`

```bat
curl.exe -s http://localhost:8094/v1/chat/completions ^
  -H "Authorization: Bearer prism-sk-search-1a2b3c" ^
  -H "Content-Type: application/json" ^
  -d "{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"What is a load balancer?\"}]}"
```

`Authorization` is `Bearer` (scheme case is ignored). `model` is `fast`, `smart`, `auto`, or a concrete name such as `alpha-small`. `messages` is required and must be non-empty. Message `content` is a string. `stream` may be `true`. `stream_options.include_usage: true` forwards the provider usage object on the final stream chunk. Bodies larger than 1 MiB are rejected.

A success response is an OpenAI `chat.completion` body. These headers are set on success and on Prism errors:

| Header | Meaning |
|---|---|
| `x-prism-provider` | `alpha`, `beta`, or `cache`. `none` before a provider has served the call |
| `x-prism-cache` | `hit` or `miss` |
| `x-prism-fallback` | `true` when a later model in the chain served the call |
| `x-prism-cost-usd` | Settled cost for a normal response, or the pre-flight estimate for a stream |
| `x-prism-cost-estimated` | `true` on a stream that has not settled yet. `false` on a cache-hit stream |
| `x-prism-routed-to` | `fast` or `smart` when the caller sent `auto` |

Cost is an 8-decimal plain string, for example `0.00001770`. Prices are USD per 1M tokens in `src/main/resources/data/model_pricing.json`:

| Model | Input / 1M | Output / 1M |
|---|---:|---:|
| `alpha-small` | 0.15 | 0.60 |
| `alpha-large` | 3.00 | 15.00 |
| `beta-small` | 0.10 | 0.40 |
| `beta-large` | 2.50 | 10.00 |

Cost is `(prompt tokens × input price + completion tokens × output price) / 1_000_000`, half up, scale 8. An unknown model costs `0.00000000`. Ten prompt tokens and 27 completion tokens on `alpha-small` cost `0.00001770`.

### Streaming

```bat
curl.exe -N http://localhost:8094/v1/chat/completions ^
  -H "Authorization: Bearer prism-sk-search-1a2b3c" ^
  -H "Content-Type: application/json" ^
  -d "{\"model\":\"fast\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"Explain SSE briefly.\"}]}"
```

The response is `text/event-stream`, with `Cache-Control: no-cache`, `X-Accel-Buffering: no`, and `Content-Encoding: identity`. Each line is flushed as it arrives. Lines that start with `data: ` are the events. The last of those is exactly `data: [DONE]`. The settled cost is an SSE comment, which is not a `data:` line:

```text
: prism-cost-usd=0.00001770
data: [DONE]
```

The opening `x-prism-cost-usd` header is the reservation. The comment, the request log, and `usage_periods` store the final cost. A cache-hit stream sets the header to `0.00000000` and `x-prism-cost-estimated: false`, then replays the stored completion one word per event.

Authentication, the allowlist, the rate limit, routing, the cache lookup, and the budget reservation all finish before any byte is written. The first upstream SSE event is read before the client headers are committed, so retries and failover stay in that window. After the first event is sent, a provider failure writes an error event, the cost comment, and `data: [DONE]`. It does not open the other provider.

### Errors

A rejected `POST /v1/chat/completions` returns:

```json
{"error":{"message":"...","type":"...","code":"..."}}
```

| Case | HTTP | `type` and `code` |
|---|---:|---|
| Missing, empty, non-bearer, unknown, or disabled virtual key | 401 | `authentication_error` |
| Model not on the key's allowlist | 403 | `model_not_allowed` |
| Requests-per-minute window is full, or the limit is 0 | 429 | `rate_limit_exceeded` |
| Monthly budget cannot cover the reservation | 402 | `budget_exceeded` |
| Unknown model or alias | 404 | `not_found_error` |
| Malformed JSON, missing `model`, empty `messages`, or `stream` not a boolean | 400 | `invalid_request_error` |
| Every provider in the chain failed | 502 | `upstream_error` |

A 429 includes `Retry-After` set to the seconds until the next 60-second window. The message is `Invalid API key.` for authentication failures. Provider keys and other tenants' data are not copied into `message`.

Two filters answer before the chat pipeline. A body over 1 MiB is HTTP 413 `payload_too_large`. A cross-site browser write is HTTP 403 `cross_site_refused`. Those two bodies are `{"error":{"code":"...","message":"..."}}`.

### Admin reads

Every path under `/admin/` requires `Authorization: Bearer <admin key>`. The default is `prism-admin-dev`. A missing token, a wrong token, a blank configured key, or a virtual key is 401 with the same authentication body as chat. These routes do not write request logs, do not reserve budget, and do not add Prism headers.

```bat
curl.exe -s -H "Authorization: Bearer prism-admin-dev" "http://localhost:8094/admin/usage?key=prism-sk-free-7g8h9i&from=2026-12-01&to=2026-12-31"
curl.exe -s -H "Authorization: Bearer prism-admin-dev" "http://localhost:8094/admin/logs?key=prism-sk-free-7g8h9i&limit=5"
curl.exe -s -H "Authorization: Bearer prism-admin-dev" "http://localhost:8094/admin/cache/stats?key=prism-sk-free-7g8h9i"
```

**`GET /admin/usage?key&from&to`**

`key`, `from`, and `to` are required. Dates are `yyyy-MM-dd`. `usage_periods` stores one row per virtual key per UTC month (`YYYY-MM`). Every month that overlaps the inclusive range is included, so a mid-month date still includes the whole month. An unknown key is 404 `not_found_error` with message `Unknown API key.` A known key with no rows returns zeros and `cost_usd` of `0.00000000`.

`requests`, `prompt_tokens`, `completion_tokens`, `cache_hits`, and `cost_usd` are the settled sums. `cost_usd` and `reserved_usd` are 8-decimal strings. `reserved_usd` is in-flight budget, not spend. A cache hit increments `requests` and `cache_hits` and does not add tokens or cost again. `logged_prompt_tokens` and `logged_completion_tokens` are a separate sum of `request_logs` for outcomes `ok`, `completed`, and `cache_hit` in those months. A cache-hit log still stores the token counts replayed in the response, which is what `load_test.py` sums from every HTTP 200 body. Rate-limit rejections are not in `requests`.

**`GET /admin/logs?key&limit`**

Rows come from `request_logs`, newest `id` first. `key` is optional. When it is set, an unknown key is 404. `limit` defaults to 50 and is capped at 200. `resolved_provider` is `alpha`, `beta`, `cache`, or null. `status` is the outcome. `cost_usd` is the 8-decimal string. `route_reason` joins the tier and the classifier reason when both exist. Prompt and response bodies are not stored.

**`GET /admin/cache/stats` and `?key`**

Hits are completed calls whose cache result is a hit, including outcome `cache_hit`. Misses are completed calls with cache result `miss`. Rows whose outcome starts with `rejected_` are ignored. `hit_rate` is hits divided by hits plus misses, six decimal places, and `0` when there are no decisions. `month`, `month_requests`, and `month_cache_hits` are the current UTC month in `usage_periods`. Omit `key` for every tenant.

### Ops console

Open `http://localhost:8094/ops`. The page itself does not require a token. Type the admin key and press Refresh. It shows this UTC month's usage for the four seed keys, the 50 newest request logs, and the overall and per-key cache hit rate. Cost strings are shown as returned. The admin key is stored in `sessionStorage` only after a successful refresh. A 401 clears that storage and clears the tables. The page HTML does not contain the admin key or the mock provider keys.

### Other routes

| Method | Path | Role |
|---|---|---|
| `GET` | `/health` | Runs `SELECT 1`. Returns 200 `{"status":"ok"}` or 503 `{"status":"down"}` |
| `GET` | `/` and `/api/v1/status` | Providers configured for the older API |
| `POST` | `/api/v1/chat/completions` | Older chat path. `stream: true` is rejected. Exact cache is in memory. This is not the Prism data plane |
| `GET` | `/actuator/health`, `/actuator/info` | Spring Boot actuator |

## Architecture

`POST /v1/chat/completions` is one pipeline. Each step has its own package under `com.airtribe.prism.gateway`.

```text
GatewayController
  ChatCompletionService
    limits          virtual key, allowlist, rate limit, reserve, settle, release
    routing         Classifier scores "auto" into fast or smart
    cache           SemanticCache lookup and store
    dispatch        Dispatcher retries, failover, and the circuit breaker
    provider        OpenAiCompatProvider talks HTTP to /v1/chat/completions
    money           TokenCost and CostFormatter
    catalog         prices, aliases, and seed keys loaded at startup
  StreamPump        copies SSE to the client, then settles and logs
  RequestLogStore   one row per finished call
```

A non-streaming call runs the pipeline inside `complete()` and returns JSON. A streaming call runs the same checks through the budget reservation, reads the first SSE event, then writes the rest on the request thread. `StreamPump` settles the reservation and inserts the log row after the stream ends. A logging failure does not turn a successful completion into an error response. A reservation that was not settled is released.

PostgreSQL holds virtual keys, monthly usage (`usage_periods`), rate-limit windows, request logs, model prices, and cache entries. Flyway owns the schema. Hikari's pool is 10 connections, with a 5 second connection timeout. Server threads are virtual threads (`spring.threads.virtual.enabled`).

Several gateway processes can share one Postgres. The rate-limit increment and the budget reservation are each one statement on a single row, so two processes cannot both admit the same key past its limit. Circuit-breaker samples stay inside each process. The ONNX model is loaded once per process.

`POST /api/v1/chat/completions` is a separate stack (`GatewayService`, `UnifiedChatService`, an in-memory exact cache). Smoke tests, load tests, admin reads, and the ops page use the `/v1` stack.

## Routing and failover

Aliases in `gateway_config.sample.json`:

| Alias | Primary | Fallback |
|---|---|---|
| `fast` | `alpha-small` | `beta-small` |
| `smart` | `alpha-large` | `beta-large` |
| `auto` | classified to `fast` or `smart` | that tier's chain |

`auto` scores only the latest user message. Assistant text is ignored. An empty user turn stays on `fast`. A score of 0.60 or more selects `smart`. Reasoning, debugging, math, and multi-part asks add weight. Simple tasks such as translate, convert, extract, and lookup subtract weight, so a long roster lookup stays on `fast`. Length adds weight only past 400 characters, and only when no simple-task signal fired, so length alone cannot select `smart`. A long prompt is classified from its first 180 and last 180 characters. The chosen tier and the reason are logged and returned in `x-prism-routed-to`. `route_by_difficulty` maps `simple` to `fast` and `complex` to `smart`.

The allowlist is checked against the name the caller sent. `fast` is allowed for every seed key. `smart` and `auto` are allowed for the research key. An unknown name is 404 before the allowlist check.

Failover walks the chain one model at a time. A timeout, a connection failure, HTTP 429, or HTTP 5xx is retried on that model up to 3 times. The first pause is 200 ms and then doubles. A `Retry-After` from the provider is honored only when it is greater than 0 and at most 2 seconds. A 4xx other than 408 or 429 is not retried on that model. The chain continues, so a bad request to alpha can still be served by beta. `x-prism-fallback: true` means a later model served the call. If the chain is exhausted, the client receives 502 `upstream_error` and the message `All providers failed`.

Connect timeout is 10 seconds (`PRISM_UPSTREAM_CONNECT_TIMEOUT`). A non-streaming response must finish in 60 seconds (`PRISM_UPSTREAM_READ_TIMEOUT`). A stream allows 20 seconds to the first byte and 20 seconds of silence after that. The stream request itself does not use the 60 second total timeout. Redirects are not followed. Provider health checks use a 2 second timeout and are not on the chat path.

On a stream, retries and failover happen only before the first SSE event is in hand. After that event is sent, a later failure ends this stream. The client receives an error event, the cost comment, and `data: [DONE]`.

After a model has at least two recent samples, it is skipped when its error rate reaches 0.5 or its 95th-percentile latency exceeds 5000 ms inside a 60-second window. Those samples live in a map on that gateway process. One sample does not open the circuit.

Only the successful attempt is billed. The reservation uses estimated prompt tokens plus `max_tokens`, or `prism.default-completion-tokens` (64) when `max_tokens` is omitted, priced at the primary model.

## Cache scoping

A cache entry belongs to one virtual key, one model name, and one conversation prefix. The prefix is the SHA-256 of every message before the last user message. Only the last user message is embedded. A request with no user text is not cacheable. A different key, a different model, a different system prompt, or a different earlier turn does not reuse the entry.

For `auto`, the model part of the scope is the resolved tier alias, `fast` or `smart`. It is not the word `auto` and it is not `alpha-small`. An explicit `fast` call can reuse an `auto` answer that was routed to fast. A caller who names `alpha-small` directly has a separate scope. `auto` names two tiers, so one scope would mix a cheap lookup with a proof.

Lookup is one SQL filter on virtual key, model, prefix hash, and expiry, then at most 32 vectors (`prism.cache-max-candidates`). The best cosine similarity must be at least the key's threshold. Equality is a hit. Search is 0.92. Free-tier is 0.85. A different vector length is a miss, so hashing entries do not match ONNX entries. Research and budget-demo have the cache turned off and never read or write it.

A successful response is stored when temperature is omitted or strictly below 0.2 (`prism.cache-temperature-limit`). Errors, client disconnects, and partial streams are not stored. Entries expire after 24 hours (`prism.cache-ttl`).

A hit skips the provider and the budget reservation. `x-prism-provider` is `cache`, `x-prism-cache` is `hit`, and the cost is `0.00000000`. The hit still consumes one request in the rate-limit window, because the rate-limit check runs first. Usage increments `requests` and `cache_hits` and does not add tokens or cost again. The log row records the replayed token counts and outcome `cache_hit`.

The smoke paraphrase "What are the steps to reset my dashboard password?" is expected to hit at 0.92 when the ONNX embedder is active. "Compare TCP and UDP for game servers." is expected to miss. The second paraphrase pair can miss at 0.92. That warning is accepted, and the smoke script still exits 0 when at least one pair hits. The thresholds are not lowered to force the second pair.

## Design decisions

**Postgres is the source of truth for limits, spend, logs, and the semantic cache.** The requests-per-minute counter is one `INSERT ... ON CONFLICT DO UPDATE` that increments only while `count` is still under the limit. Windows are 60 seconds, aligned to the epoch minute. A limit of 0 never admits. The budget reservation is one `UPDATE` whose `WHERE` clause requires `cost_usd + reserved_usd + estimate <= monthly_budget`. Concurrent calls on the same key lock that row. A restart does not reset the current minute. Putting the counter in process memory would save a few milliseconds and would reset on restart, and separate processes would each admit a full window.

**Budget exhaustion is HTTP 402** with `type` `budget_exceeded`. Rate limiting stays 429, so the load test's over-admission check still counts only 200 and 429.

**The rate limit runs before the cache lookup.** A cache hit returns 200 and still uses one request in the minute. Checking the limit after the lookup would let a burst of similar prompts exceed the free key's limit of 10.

**A cache hit does not add tokens or cost again.** The miss that filled the entry was already metered. The log row for the hit still stores the replayed token counts, so `logged_prompt_tokens` and `logged_completion_tokens` match what the load test sums from response bodies, while `prompt_tokens` and `completion_tokens` stay the settled columns.

**Money is `BigDecimal`.** Scale 8, half up, formatted with `toPlainString`. Headers, logs, the usage API, and the SSE comment all use that 8-decimal string.

**Providers sit behind `Provider`.** `Dispatcher` calls `chat` and `openStream`. Production builds `OpenAiCompatProvider` from the configured base URL and API key. Tests can install an in-memory provider on the same interface. Swapping the mock for a real `/v1` API is configuration, via `PRISM_PROVIDER_ALPHA_BASE_URL` and the matching key variables, or `PRISM_CONFIG_PATH`.

**Streaming settles after the body.** The client receives an estimate in the headers so the first byte is not delayed for the final token count. If the provider never sends `usage`, completion tokens are the whitespace words delivered and prompt tokens are the same whitespace estimate used for the reservation. A disconnect is logged as `client_disconnected` and billed for the text already delivered. A failure after the first chunk is `upstream_error_midstream`.

**Logs do not store prompts, responses, or secrets.** A request log has the key, models, provider, outcome, HTTP status, tokens, cost, cache result, fallback, retries, route reason, and latency. The admin key and provider keys are not written to logs, error messages, or the ops page.

**`tokens_per_minute` is stored and not enforced.** The token count is known only after the provider responds, so a correct atomic token window is left for later. Requests per minute are enforced.

More detail lives in `src/main/resources/docs/`: `errors.md`, `routing.md`, `cache.md`, `streaming.md`, and `admin.md`.

EOD