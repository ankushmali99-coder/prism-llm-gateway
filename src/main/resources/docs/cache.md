# Semantic cache

A hit skips the provider and skips the budget reservation. Cost is `0.00000000`, `x-prism-provider` is `cache`, and `x-prism-cache` is `hit`. Usage increments `cache_hits` and `requests`. Token totals are not added again, because the miss that filled the entry already metered them. The log row still records the token counts from the stored response and outcome `cache_hit`.

Lookup is one SQL filter on virtual key, model, prefix hash, and expiry, then at most `prism.cache-max-candidates` (default 32) vectors. The best dot product must be at least that key's `cache_similarity_threshold`. A different vector length is a miss, so hashing entries do not match ONNX entries. `hit_count` is `hit_count + 1` in one UPDATE. Research and budget-demo have `cache_enabled` false, so they never read or write the cache.

The scope is `key + model + hash(messages before the last user message)`. Only the last user message is embedded. No user text means the request is not cacheable. For `auto`, `model` is the resolved tier alias (`fast` or `smart`), not the word `auto` and not `alpha-small`. `auto` names two tiers, so one scope would mix a cheap lookup with a proof. Using the tier alias also lets an explicit `fast` request reuse an `auto` answer that was routed to fast. A caller who names `alpha-small` directly has a separate scope.

A successful non-streaming response is stored when temperature is omitted or strictly below `prism.cache-temperature-limit` (default 0.2). Errors and partial streams are not stored. Entries expire after `prism.cache-ttl` (default 24h).

The active embedder is logged at startup. `models/minilm/model.onnx` plus `tokenizer.json` (from `python scripts/download_minilm.py`) selects ONNX all-MiniLM-L6-v2: mean pooling and L2 normalization. Otherwise the gateway uses the deterministic hashing embedder. Seed thresholds stay 0.92 for search and 0.85 for free. `gradlew cacheScores` prints the smoke paraphrase pairs against those thresholds.
