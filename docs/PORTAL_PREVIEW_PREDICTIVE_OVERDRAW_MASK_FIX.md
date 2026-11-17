# Portal preview predictive overdraw / owned-air mask fix

This pass keeps the current stable portal-frame/stencil model and avoids re-enabling the older source-side entry ghost slabs.

## Problem

The preview could still leave source-world blocks visible at the portal side edges, especially bookshelves/glowstone that exist only in the overworld/source scene. The exact cube/face aperture test was intentionally conservative to avoid leaking fake blocks around the obsidian frame, but that also meant some target-side blocks were rejected even though the player could see that screen area through the portal rectangle.

When the mapped target coordinate was empty/air, the correct portal behavior is still to hide the source-world block. Leaving the source block visible makes the portal look like a pasted back wall instead of a framed view into the target dimension.

## Change

Added a predictive portal-owned overdraw guard band:

- strict aperture/face clipping is still tried first;
- if strict clipping rejects a candidate block, a second predictive test checks whether any representative point of the block projects through the portal aperture with a larger guard-band margin;
- if the predictive test passes, the local block coordinate is considered owned by the portal view;
- the target-side block is sampled normally;
- if the target-side block is air/missing, the gateway sends air/light-carrier instead of leaving the source-world block visible.

This is specifically intended to hide source-only bookshelves/glowstone/walls at the portal edge when that area belongs to the target view.

## New config

```json
"portalPreviewPredictiveOverdrawEnabled": true,
"portalPreviewPredictiveOverdrawLateralMarginBlocks": 0.75,
"portalPreviewPredictiveOverdrawVerticalMarginBlocks": 1.25,
"portalPreviewPredictiveOverdrawMaxDepthBlocks": 0
```

`portalPreviewPredictiveOverdrawMaxDepthBlocks` set to `0` means the guard band can apply to all preview depths. Set it to a positive depth if the overdraw is too aggressive far into the portal.

## Lighting

This does not change global Minestom chunk lighting. The existing preview-local light compensation remains in place: when a source light block is hidden by target air, the fake replacement can be an invisible `minecraft:light[level=15]` carrier.
