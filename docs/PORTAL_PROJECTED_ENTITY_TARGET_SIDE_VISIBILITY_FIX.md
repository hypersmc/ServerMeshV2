# Portal projected entity target-side visibility fix

## Problem

A target player could be projected even when they were standing on the same relative side of the destination portal as the viewer was standing on their source portal. The transformed fake player then appeared beside or in front of the source portal frame, duplicating a player that should not be visible through the aperture.

## Fix

The projection manager now reconstructs the real source and target portal planes from the existing preview anchors and their depth values. Before projecting any mob or player, it checks the candidate's signed distance along the selected target portal normal. Candidates on the wrong side of the target portal plane are rejected. A second source-plane safety check prevents a transformed proxy from appearing in front of the viewer's portal frame.

New gateway configuration:

```json
"portalThroughEntityProjectionRequireTargetSide": true,
"portalThroughEntityProjectionTargetSideMarginBlocks": 0.05
```

When projection debug is enabled, `wrongSideRejected` reports how many candidates were suppressed by this guard.

## Expected behavior

- Players on opposite visible portal sides are projected normally.
- Players standing on the same relative side of their respective portal frames are not projected through the portal.
- Existing fake-player movement, pose, crouch, swing, visibility cleanup, and node-isolation behavior are unchanged.
