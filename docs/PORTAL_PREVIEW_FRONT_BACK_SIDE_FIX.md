# Portal preview front/back side fix

This pass makes the Nether portal preview explicitly side-aware instead of only using the player's current position as an implicit hint.

## Why

A vertical Nether portal has two valid faces. The preview must render the target-world volume for the face the player is actually looking through, not a generic volume around the player or an arbitrary side of the target portal. Without an explicit side contract, the preview can appear to be player-anchored, show the wrong side of the target portal, or split/flicker as the player crosses the portal plane.

## Protocol changes

`PortalResolveRequest` now carries the source portal view normal:

- `sourcePortalNormalX`
- `sourcePortalNormalZ`

The gateway sets this normal to the direction going through the source portal away from the viewer.

`PortalResolveResponse` now carries the target portal landing/view normal:

- `portalNormalX`
- `portalNormalZ`

The Paper adapter reports which side of the destination portal the resolved landing is on. The gateway uses this side as the authoritative preview direction for target sampling.

## Gateway behavior

The preview key now includes the source normal so crossing from one portal side to the other forces a real restore/re-render instead of reusing the previous side's fake blocks.

The preview volume remains anchored to the portal plane:

- `d=0` is the source portal surface and is only used to suppress `minecraft:nether_portal` blocks client-side.
- `d=1` is the first target block past the destination portal face.
- `d=N` is the Nth target block past that same face.

## Paper adapter behavior

When resolving a portal, Paper now:

1. Finds the target portal surface.
2. Prefers a safe landing on the side requested by the gateway when that side is valid for the target portal axis.
3. Reports the actual target portal side normal in the response.

If no requested side is compatible, Paper falls back to the normal safe-landing search and reports the side selected by that landing.

## Limitations

This is still a per-player fake block illusion. It does not implement a true render mask, because vanilla clients do not support per-portal render masks. The preview must remain visual-only and must never mutate Paper world state.
