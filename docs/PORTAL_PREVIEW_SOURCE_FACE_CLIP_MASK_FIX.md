# Portal Preview Source-Face Clip Mask Fix

This pass targets the remaining left/right bookshelf and smooth-stone strips that appear only when the player stands close to the portal frame.

The previous side-band and side-frustum passes focused on target-side candidate/render rules. The debug overlay showed the leaking strips often stayed as normal source-world blocks, meaning the preview never claimed the actual source face that was cutting across the portal aperture.

## What changed

- Added `portalPreviewSourceFaceClipMaskEnabled`.
- Added a source-side, mask-only face clipping pass.
- The pass scans the first few source-side depth layers toward the player, immediately left/right of the portal aperture.
- For each candidate source block, it samples the inner lateral face and extends the eye-to-face ray forward to the portal plane.
- If that projected face overlaps the portal aperture, the source block is hidden with the normal portal mask path.

## Important behavior

This is intentionally **mask-only**:

- It does not draw target blocks on the source side.
- It does not ray-march into the target world.
- It does not pull deeper target walls forward.
- It does not re-enable entry ghost slabs.

The existing target-side preview volume still renders target blocks at their real depth. This new source-face mask only removes local/source side faces that vanilla would otherwise draw through the fake portal aperture.

## Config

```json
"portalPreviewSourceFaceClipMaskEnabled": true,
"portalPreviewSourceFaceClipMaskDepthBlocks": 4,
"portalPreviewSourceFaceClipMaskLateralBlocks": 2,
"portalPreviewSourceFaceClipMaskVerticalMarginBlocks": 0.75,
"portalPreviewSourceFaceClipMaskApertureMarginBlocks": 0.08,
"portalPreviewSourceFaceClipMaskPreserveFrameBlocks": true
```

The temporary debug overlay is disabled again by default in this zip.
