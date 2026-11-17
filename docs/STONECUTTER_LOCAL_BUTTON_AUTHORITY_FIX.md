# Stonecutter Local Button Authority Fix

This pass revisits stonecutter selection after the beacon packet/data debugging work.

## Problem

The stonecutter option grid could appear, but selecting an option still did not reliably update or keep the output preview. The existing bridge already had the Paper-authoritative recipe option list and selected recipe key, but the raw client button packet was still allowed to continue into Minestom's local special-menu handler after ServerMesh handled it.

That is risky for ServerMesh because the gateway window is not the real authoritative Paper stonecutter menu. Minestom's local menu state can clear or replace the result slot after the gateway applies the Paper-derived selected option, making the GUI look like selection did nothing.

## Fix

- Stonecutter `ClientClickWindowButtonPacket` handling is now gateway-owned.
- After ServerMesh maps the button id to a Paper recipe option and updates the local preview, the gateway cancels the packet so Minestom does not run a conflicting local stonecutter handler.
- The selected property and result slot are re-applied one tick later as a defensive replay, similar to the beacon post-packet reapply pattern.
- The result preview still comes from the `WorkstationRecipeOption` returned by Paper; the gateway does not invent recipes.
- Taking the output still sends the selected recipe key to Paper, where input consumption and final taken result remain authoritative.

## Debugging

A new gateway config flag is available and disabled by default:

```json
"stonecutterWorkstationDebug": false
```

When enabled, gateway logs are prefixed with:

```text
[gateway][stonecutter-trace]
```

The logs show the clicked window/button id, current option count, mapped recipe key, selected recipe key, and result slot after selection/reapply.
