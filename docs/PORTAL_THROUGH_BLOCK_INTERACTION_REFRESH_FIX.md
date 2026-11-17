# Portal Through-Block Interaction Refresh Fix

This build keeps the first-pass through-portal block interaction layer and tightens two visual refresh paths.

## Button release refresh

Through-portal button use routes the click to the authoritative target Paper shard. Paper correctly changes the button to `powered=true` and later releases it back to `powered=false`, but the portal preview previously refreshed only around the initial click. That could leave the visual preview button stuck in the pressed state even though the target server block had already reset.

The gateway now schedules a few delayed portal-preview refreshes after through-portal button interactions. These refreshes re-sample the target block after the vanilla release window and repaint the per-player preview.

## Placement prediction restore

When placing blocks through a portal, the vanilla client can briefly predict a local/source-side placement against the fake preview coordinate. This is especially noticeable when the mapped target placement position is occupied or resolves differently on Paper.

The gateway now restores the predicted local/source-side placement coordinates immediately and again after short delays. It also restores the old preview before rebuilding interaction previews, so target-authoritative placement results are less likely to produce a one-frame local ghost.

## Scope

- No biome spoofing was reintroduced.
- Paper remains authoritative for the target-side placement/use/break.
- Existing fast portal transfer, preview transfer cache, return latch, and preview particles are unchanged.
