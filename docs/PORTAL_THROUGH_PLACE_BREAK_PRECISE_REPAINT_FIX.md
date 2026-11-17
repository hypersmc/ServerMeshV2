# Through-portal place/break precise repaint fix

This patch narrows the through-portal place and break visual refresh paths to match the precise repaint model already used for buttons/levers.

## Problem

Right-click interactables were fixed to repaint only the mapped fake preview block. Placement and breaking still used the older broad restore/rebuild behavior:

- source-world portal/frame blocks could briefly reappear during through-portal placement/breaking;
- the vanilla client could show a predicted local/source-side block before the authoritative target-side result arrived;
- full preview invalidation could make the portal aperture flash even though only one target-backed preview coordinate changed.

## Fix

- Through-portal placement now registers the predicted local placement coordinate as a target-backed preview mapping before sending the Paper mutation.
- Placement suppresses local prediction by repainting exact target-backed preview coordinates instead of resending source-world blocks.
- Through-portal creative/survival break now repaints the exact preview coordinate before and after the Paper mutation instead of broadly restoring/rebuilding the preview.
- Successful place/break responses repaint only the affected mapped preview coordinate, with short delayed exact repaints for late Paper/chunk state propagation.
- Rejected/failed through-portal mutations also repaint the exact mapped preview coordinate instead of restoring source-world portal/frame blocks.

## Intentional non-goals

- No broad portal preview invalidation for place/break.
- No source-world authoritative mutation.
- No change to transfer, preview cache, preview particles, right-click interactables, or shard routing.
