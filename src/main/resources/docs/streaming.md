# Streaming

`POST /v1/chat/completions` with `"stream": true` runs authentication, the allowlist, the rate limit, routing, the cache lookup, and the budget reservation before any byte is written to the client.

The controller thread then opens the upstream stream and reads the first SSE event. Retries and fallback stay in that window. After that event is in hand, the response is `text/event-stream` and a later failure does not switch providers. The client receives an SSE error object, the cost comment, and `data: [DONE]`.

Response headers when the stream opens:

- `Content-Type: text/event-stream`
- `Cache-Control: no-cache`
- `X-Accel-Buffering: no`
- `Content-Encoding: identity` (this route is not compressed)
- `x-prism-provider`, `x-prism-cache`, `x-prism-fallback`
- `x-prism-cost-usd` is the pre-flight reservation, with `x-prism-cost-estimated: true`
- a cache hit already knows the cost is zero, so `x-prism-cost-estimated` is `false` and the header is `0.00000000`

Each SSE line is written and flushed as it arrives. Upstream lines are forwarded as received. The final upstream chunk's `usage` is always recorded. It is forwarded to the client only when `stream_options.include_usage` is true. Just before `data: [DONE]` the gateway writes a comment line `: prism-cost-usd=0.00000000` (eight decimals). That comment is not a `data:` line. The request log and the usage row store the same final cost.

The stream's `finally` block closes the upstream handle, settles the reservation, and writes one log row:

- `completed` when the upstream stream finishes
- `cache_hit` when a stored completion is replayed to the end
- `client_disconnected` when the client write fails
- `upstream_error_midstream` when the provider fails after the first chunk

If the provider never sends `usage`, the completion tokens are the whitespace words actually delivered and the prompt tokens are the same whitespace estimate used for the reservation.

A cache hit is replayed as one SSE event per word, then `[DONE]`. A miss is stored only after a clean finish, and only when temperature is omitted or below the cache limit. A disconnect or a mid-stream error is not stored.
