# Auto routing

`model: "auto"` is classified before dispatch. Only the latest user message is scored. Assistant text is ignored. An empty user turn stays on `fast` with score 0.0 and reason `no-signal` or `empty-messages`.

The score is a sum of explainable signals. Weights and patterns live in `RoutingWeights`. A net score of 0.60 or more selects `smart`; otherwise `fast`. The config map `route_by_difficulty` turns that tier into an alias (`simple` → `fast`, `complex` → `smart`). The response header `x-prism-routed-to` is the tier.

Signals:

- Reasoning: prove, derive, design/draft, compare, justify, estimate, trade-offs, "why does/can/do".
- Multi-part asks, math/code markers, debug markers, and constraints add less.
- Simple tasks (translate, convert, extract, lookup, rewrite) subtract, so they can keep a long prompt on `fast`.
- Length adds 0.15 only past 400 characters and only when no simple-task signal fired. It cannot select `smart` by itself.

`extractInstruction` classifies a short prompt whole. A longer prompt keeps the first 180 and last 180 characters and drops the middle, so a question after a pasted roster or log is visible and the pasted body cannot add signals.

The length-only baseline calls a prompt smart when it is longer than 110 characters. On `data/routing_eval.jsonl` that baseline is 12/20. The eval file's traps are short-but-hard (proofs, estimates, why-questions, expert debugging) and long-but-trivial (roster lookup, log timestamp, polite rewrite). `gradlew routingEval` prints both sets, the held-out set in `routing/heldout.jsonl`, and trap-only rows. It exits non-zero when the classifier does not beat the baseline on the eval file.

The held-out prompts are not the 20 eval sentences. They reuse the same signal families with different wording.
