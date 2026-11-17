# Portal preview frustum side candidate fix

This pass keeps the depth-preserving portal-frame/stencil model, but fixes the
remaining left/right side issue when the player moves close to the portal.

The previous side rendering still used a mostly rectangular candidate volume.
When the eye is close to the aperture, a real portal view widens quickly through
that aperture, so target-side blocks close to the portal's left/right interior
could be skipped before the aperture stencil ever had a chance to accept them.
That left source-world bookshelves/smooth stone visible at the side edges.

Changes:

- Adds frustum-based side candidate expansion.
- The candidate expansion grows with target depth and with proximity to the
  portal plane.
- It is only a candidate expansion; target-world blocks still must pass the
  portal aperture/face stencil before being sent.
- No target-air raymarching was reintroduced.
- No source-side entry ghost slabs were reintroduced.
- Broad predictive/local overdraw remains disabled by default.

New config:

```json
"portalPreviewFrustumSideCandidateExpansionEnabled": true,
"portalPreviewFrustumSideCandidateMaxBlocks": 6,
"portalPreviewFrustumSideCandidateMarginBlocks": 0.25
```
