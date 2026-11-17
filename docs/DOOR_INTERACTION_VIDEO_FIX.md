# Door interaction video fix

This build addresses the remaining door issues shown in the short video:

- Door halves could be published separately, leaving the gateway with one half open and the other closed.
- The gateway applied door block deltas immediately as they arrived, which made valid paired door states flicker while upper/lower updates raced.
- Complex placement could leave the client's predicted one-block door placeholder visible until Paper's real multi-block result arrived.

Changes:

- Paper toggles both door halves in one authoritative operation.
- Paper publishes paired upper/lower door block-data deltas from the final Paper snapshot.
- The gateway coalesces door deltas for a short window and applies both halves in one gateway tick.
- The gateway clears predicted client-side complex placements immediately and waits for Paper's real structure.
- Interaction dedupe was reduced so clicks are not ignored for seconds.
