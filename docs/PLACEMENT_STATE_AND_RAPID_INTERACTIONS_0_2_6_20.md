# Placement state and rapid interactions (0.2.6.20)

Follow-up to 0.2.6.19 live testing: facing/hinge looked wrong on first placement and corrected/flipped on interaction; rapid door clicks were intermittently ignored.

- Local simple interactions no longer use Gateway's coordinate/time debounce. Paper uses exact request sequence plus player/coordinate for short-lived replay suppression. The existing main-hand filter and ordered local RPC/ACK pipeline are retained. The legacy portal/UI debounce remains.
- Paper now serializes complete Bukkit block data in mutation and live-delta payloads, consistent with chunk snapshots. Gateway checks that explicit properties survive decoding instead of accepting a material-only fallback.
- Door placement computes hinge from adjacent doors, occluding neighbours and cursor; both halves get the same facing, hinge and powered/open state. Stairs, fence gates, trapdoors and switches receive more specific orientation rules.
- A powered button no longer toggles off on a repeated press; stone buttons release after 20 ticks and other supported buttons after 30.

Test new doors in all four facings, left/right cursor hits, adjacent door pairs, next to walls, and powered placements. Confirm that interacting never changes the original hinge/facing. Test trapdoor wall/floor/ceiling placement, stairs and fence gates; rapidly alternate door/lever clicks and verify an observer sees the final state. Test powered button re-press and release.

Limitations: the adapter still implements placement using Bukkit block data, not the full vanilla item placement pipeline. Hinge obstruction uses Bukkit occlusion as an approximation; special blocks, physics, cross-shard neighbourhoods and exact native placement semantics remain to be validated. Replay protection is short-lived and not a durable exactly-once protocol. No configuration change; deploy matched Gateway and Paper adapter. Through-portal and inventory prediction are not expanded in this patch.
