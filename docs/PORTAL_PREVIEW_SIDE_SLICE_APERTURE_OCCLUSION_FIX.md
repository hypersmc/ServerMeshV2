# Portal Preview Side-Slice Aperture Occlusion Fix

The portal-local side-slice mapper fixed missing side content at shallow angles, but it was still too permissive: side candidates could be accepted by the wider cleanup aperture margin and then draw target blocks around the outside of the obsidian frame.

This pass keeps the side-slice mapper and direct-depth sampling model, but adds a final hard aperture validation before a side candidate is allowed to paint target-side content.

For side-slice, side-owned-band, and side-interior target-fill candidates:

1. The existing soft projection test can still keep side cleanup alive at shallow angles.
2. A second hard stencil test samples the candidate's visible inner side face.
3. The eye-to-sample segment must intersect the source portal plane inside the real nether-portal aperture rectangle, with only a tiny numeric tolerance.
4. Candidates whose segment intersects outside the aperture, through the frame, or around the outside of the frame are rejected.

The fix intentionally does **not** raymarch, does **not** pull far target blocks forward, and does **not** reintroduce broad view overdraw or source-side entry ghost slabs. Center/floor/depth behavior remains owned by the existing preview-volume path.
