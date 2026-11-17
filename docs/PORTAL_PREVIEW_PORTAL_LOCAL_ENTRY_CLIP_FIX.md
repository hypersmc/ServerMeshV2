# Portal preview portal-local entry clip fix

This patch fixes the remaining source-side ghost-block problem seen while walking into a Nether portal preview.

## Problem

The previous entry ghost volume was bounded mostly by portal-plane distance. That was not enough:

- when the player turned around, blocks that were physically between the player and the portal were now behind the camera but could remain faked;
- the preview keep-alive path could keep the old volume active without a yaw-facing check;
- the preview key did not include view direction, so stale source-side ghost blocks could survive until another key changed.

The result was target-world ghost blocks appearing behind or around the player instead of staying attached to the portal approach.

## Change

The entry ghost volume is now clipped by both portal-local space and the current camera direction:

- a ghost block must be on the current source/approach side of the portal;
- it must be strictly between the player's current position and the portal plane;
- it must be in front of the player's current camera direction;
- turning away from the portal no longer keeps an existing preview alive just because the player is still in the near-portal box;
- the entry ghost preview key now includes a coarse yaw/pitch bucket so turning restores stale fake blocks promptly.

This keeps the entry ghost effect portal-local instead of player-following.

## Notes

This still uses vanilla client-side fake block changes. It is not a shader or volumetric fog system. The goal here is to make the preview geometry correct and stable before adding any separate particle/display-entity portal fog layer.
