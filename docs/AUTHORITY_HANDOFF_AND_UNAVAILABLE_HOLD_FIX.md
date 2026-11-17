# Authority handoff and unavailable-authority hold fix

This patch addresses the two blocking results from the one-world core validation report.

## Coordinate-based authority ownership

`RegionDirectory` remains the source of truth for the most-specific matching route. A broader
same-dimension route can no longer remain authoritative merely because its expanded bounds also
contain the player. Hysteresis is retained only between equally specific routes.

Handoff diagnostics now log:

- dimension and position
- current authority
- best owner
- route area/bounds specificity
- handoff decision

## Shared authority-unavailable hold

`PlayerSafeJoinManager` now protects both initial reconnects and live authority loss.

While held:

- the exact pre-failure position is pinned
- gameplay movement/packets are rejected
- gravity and damage are disabled
- movement/disconnect persistence cannot save temporary coordinates
- the protected collision area is not rewritten as empty terrain

Release requires cached ONLINE state, a direct Paper health response, and authoritative snapshots
for the center plus neighboring collision chunks. The default collision radius is one chunk,
controlled by `authorityUnavailableHoldCollisionRadiusChunks` in `configs/gateway.json`.

Important logs begin with:

- `[gateway] authority-route`
- `[gateway] authority hold entered`
- `[gateway] authority readiness`
- `[gateway] authority hold released`
