# Verification report

Run on 2026-12-12 against the gateway that was already listening on `http://localhost:8080` (ONNX MiniLM active, catalog of 4 prices, 4 virtual keys, and 2 providers). `application.yml` still defaults to port 8094. Alpha was healthy on port 9001 and beta on port 9002. Postgres was the local database `prism` on port 5432.

Commands:

```bat
python src\main\resources\scripts\smoke_test.py --url http://localhost:8080 --key prism-sk-search-1a2b3c
python src\main\resources\scripts\load_test.py --url http://localhost:8080 --key prism-sk-free-7g8h9i --model fast --requests 30 --concurrency 10 --rpm-limit 10
gradlew.bat routingEval --offline --no-daemon
```

## Smoke test

`cache_entries` held 26 rows from earlier runs. A first smoke run against that cache exited 1: the salted first prompt and the salted unrelated prompt were both semantic hits (`x-prism-provider: cache`, cost `0.00000000`), so the two miss checks failed. 16 checks passed, 0 warnings, 2 failed. Those 26 rows were deleted, and the run below is the empty-cache result. Exit code 0.

```text
[1] Non-streaming completion + header contract
  PASS  returns 200  (got 200)
  PASS  body has choices and usage
  PASS  header x-prism-provider present  (alpha)
  PASS  header x-prism-cache present  (miss)
  PASS  header x-prism-cost-usd present  (0.00001170)
  PASS  first request is a cache miss  (miss)

[2] Streaming
  PASS  returns 200  (got 200)
  PASS  content-type is text/event-stream  (text/event-stream)
  PASS  received multiple SSE chunks  (19 data lines)
  PASS  stream ends with [DONE]

[3] Auth
  PASS  invalid key rejected with 401/403  (got 401)

[4] Unknown model
  PASS  unknown model rejected with 4xx  (got 404)
  PASS  error body explains the problem  ({'error': {'code': 'not_found_error', 'type': 'not_found_error', 'message': "Unk)

[5] Semantic cache: exact repeat
  PASS  identical repeat is a cache hit  (hit)

[6] Semantic cache: paraphrases (each pair soft; at least one pair must hit)
  PASS  pair A paraphrase is a cache hit  (hit)
  WARN  pair B paraphrase is a cache hit  (miss)
  PASS  matching is semantic, not exact-only (at least one pair hit)

[7] Semantic cache: unrelated prompt
  PASS  unrelated prompt is a cache miss  (miss)

==================================================
  17 passed, 1 warnings, 0 failed
```

The first completion cost header was `0.00001170`. The stream returned 19 `data:` lines and ended with `data: [DONE]`. An invalid key was 401. An unknown model was 404. The exact repeat and paraphrase pair A hit. Pair B missed at the search threshold of 0.92. That warning is the accepted outcome, and the script still exits 0 because pair A hit. The unrelated prompt missed.

A later smoke run in the same hour can fail the two miss checks again. The UUID prefix does not move a MiniLM embedding of the same sentence below 0.92, so the script's salt does not bust this cache.

## Load test

The free-tier key allows 10 requests per UTC minute. The burst started at 2026-12-12T15:13:02Z, two seconds into that minute, and finished at 2026-12-12T15:13:03.844Z. Exit code 0.

```text
Bursting 30 requests at concurrency 10 ...

Burst finished in 0.8s
  accepted (200):      10
  rate limited (429):  20
  latency avg/p95 ms:  456 / 578

Client-side accounting totals - compare with your usage API for this key:
  accepted requests:   10
  prompt tokens:       120
  completion tokens:   253
  sum of cost headers: 0.000119 USD (10 of 10 had a numeric header)

Over-admission check OK: 10 accepted <= limit 10.
```

### Over-admission

30 calls, concurrency 10, burst 0.8 seconds, which is inside one rate-limit window. 10 returned 200 and 20 returned 429. Accepted calls did not exceed the limit of 10. No other status appeared.

### Latency

Client-observed latency on the 10 accepted calls: average 456 ms, p95 578 ms, as printed by `load_test.py`. The p95 is the script's index `int(n * 0.95) - 1` on the sorted sample of 10.

### Accounting

`GET /admin/usage?key=prism-sk-free-7g8h9i&from=2026-12-01&to=2026-12-12` with the admin key, taken immediately before and after the burst. `reserved_usd` stayed `0.00000000`.

| Field | Before | After | Delta | Client total |
|---|---:|---:|---:|---:|
| requests | 31 | 41 | +10 | 10 accepted |
| prompt_tokens | 108 | 192 | +84 | 120 |
| completion_tokens | 338 | 516 | +178 | 253 |
| cost_usd | 0.00021900 | 0.00033840 | +0.00011940 | 0.000119 printed |
| cache_hits | 13 | 16 | +3 | |
| logged_prompt_tokens | 264 | 384 | +120 | 120 |
| logged_completion_tokens | 668 | 921 | +253 | 253 |

`requests` rose by 10. The 20 rate-limit rejections are not in that count. `cache_hits` rose by 3, so 7 of the 10 accepted calls were provider completions and 3 were cache hits. Each prompt was 12 whitespace tokens (`(salt)` plus "What is a message queue and when should I use one?"), and 10 × 12 = 120.

`logged_prompt_tokens` and `logged_completion_tokens` rose by 120 and 253. Those match the script, which sums `usage` on every HTTP 200, including tokens replayed from the cache.

`prompt_tokens`, `completion_tokens`, and `cost_usd` are the settled columns. A cache hit does not add tokens or cost again, so those deltas are the 7 misses only: +84 prompt tokens, +178 completion tokens, and +0.00011940 USD. The script prints the sum of `x-prism-cost-usd` as a 6-decimal float. `0.00011940` prints as `0.000119`.

## Routing eval

`gradlew.bat routingEval` exited 0 and printed `PASS`.

Labeled set `data/routing_eval.jsonl`: classifier 20/20 (100.0%), length-only baseline 12/20 (60.0%). Trap rows: classifier 8/8 (100.0%), baseline 1/8.

| Id | Expected | Predicted | Baseline | Score | Result | Reason |
|---|---|---|---|---:|---|---|
| route_001 | fast | fast | fast | 0.00 | OK | no-signal |
| route_002 | fast | fast | fast | -0.55 | OK | simple:convert |
| route_003 | fast | fast | fast | 0.00 | OK | no-signal |
| route_004 | fast | fast | fast | 0.00 | OK | no-signal |
| route_005 | fast | fast | fast | -0.55 | OK | simple:translate |
| route_006 | fast | fast | smart | -0.55 | OK | simple:lookup |
| route_007 | fast | fast | smart | -0.55 | OK | simple:extract |
| route_008 | fast | fast | smart | -0.55 | OK | simple:extract |
| route_009 | fast | fast | fast | 0.00 | OK | no-signal |
| route_010 | fast | fast | smart | -0.30 | OK | constraint,simple:rewrite |
| route_011 | smart | smart | fast | 1.25 | OK | reasoning:prove,math-code |
| route_012 | smart | smart | fast | 0.80 | OK | reasoning:estimate |
| route_013 | smart | smart | fast | 1.85 | OK | reasoning:why,multi-part,debug |
| route_014 | smart | smart | smart | 2.35 | OK | reasoning:design,reasoning:tradeoff,math-code,explain |
| route_015 | smart | smart | smart | 1.60 | OK | reasoning:compare,reasoning:justify |
| route_016 | smart | smart | smart | 1.00 | OK | math-code,constraint,explain |
| route_017 | smart | smart | smart | 0.75 | OK | math-code,explain |
| route_018 | smart | smart | smart | 1.40 | OK | reasoning:design,multi-part,constraint |
| route_019 | smart | smart | smart | 1.05 | OK | multi-part,debug |
| route_020 | smart | smart | fast | 0.80 | OK | reasoning:prove |

Traps on that file, all classified correctly: route_006 and route_007 (long, trivial), route_010 (longer rewrite), route_011 (short proof), route_012 (short estimate), route_013 (short systems question), route_019 (expert debugging), route_020 (short proof). The length baseline marked route_006, route_007, route_010, route_011, route_012, route_013, and route_020 the other way. It matched only route_019 among the traps.

Held-out set `routing/heldout.jsonl`, not part of the 20 graded rows: classifier 22/22 (100.0%), length baseline 9/22 (40.9%). Trap rows: classifier 3/3, baseline 0/3. Every held-out row was OK, including `hold_fast_roster`, `hold_fast_log`, and `hold_fast_rewrite`, which the baseline sent to `smart`.
