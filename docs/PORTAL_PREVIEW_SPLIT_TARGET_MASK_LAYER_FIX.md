# Portal preview split target/mask layer fix

This pass separates the portal preview into two visual responsibilities:

1. **Target render layer**
   - Only paints target-world blocks that pass the actual portal aperture/stencil test.
   - Predictive overdraw no longer grants permission to draw target blocks beside the physical frame.
   - This prevents blocks from the other dimension appearing on the outside edge of the portal.

2. **Source hide/mask layer**
   - Predictive overdraw and the local edge mask may hide source-world leaks near the portal view.
   - These mask-only blocks send air or the configured preview light carrier when hiding a source light block.
   - This means target air/missing areas can still hide overworld blocks without painting target blocks outside the portal rectangle.

The local edge mask now starts behind the portal plane instead of touching same-plane side blocks. Same-plane side blocks beside the frame are outside the aperture and should remain source-world blocks.

The default strict side-face aperture margin was reduced so target side-wall blocks are less likely to overdraw outside the frame. The larger predictive/local-edge guard bands remain available for source hiding only.

## Important behavior

- Obsidian/crying obsidian portal frame blocks are preserved.
- Source-side entry ghost slabs remain disabled.
- Gateway chunk lighting remains unchanged.
- Preview light compensation remains local to fake preview/mask blocks.
