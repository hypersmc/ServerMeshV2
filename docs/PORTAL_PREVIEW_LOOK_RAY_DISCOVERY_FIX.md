# Portal preview look-ray discovery fix

The previous portal preview discovery path only scanned a small radius around the
player. That meant the preview often did not begin until the player was already
very close to or inside the portal, even if the portal was clearly visible in
front of the player.

This pass adds a look-ray discovery path before the old nearby fallback scan.
When the player is looking at a connected `minecraft:nether_portal` opening, the
gateway can now discover that portal from farther away and begin the staged
preview model from the portal plane.

New gateway config:

```json
"portalPreviewLookDistanceBlocks": 16
```

The existing `portalPreviewSearchRadiusBlocks` remains as a nearby fallback for
inside/edge cases where the player is close to the portal but the exact view ray
does not hit a portal block.

This does not change the real portal transfer path. The preview remains
per-player fake block state only.
