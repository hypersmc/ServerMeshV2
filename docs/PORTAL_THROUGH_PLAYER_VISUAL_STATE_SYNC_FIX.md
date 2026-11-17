# Portal through-player visual state sync fix

This patch keeps the working fake-player portal projection movement path and adds a narrow visual-state layer for projected players.

## What changed

- The gateway now observes lightweight client player packets and records transient visual state per real gateway player:
  - sneak/crouch start and stop
  - sprint start and stop
  - arm swing / attack animation timestamps
- Portal-projected fake players apply those visual states when they are updated:
  - sneaking/crouching is mirrored through reflective entity/metadata/pose setters when supported by the current Minestom build
  - sprinting is mirrored when supported
  - swing/attack sends a viewer-local entity animation packet to the player looking through the portal
- The existing fake-player movement path is intentionally preserved.
  - Do not replace it with the later packet-driven movement rewrite again unless there is a clear new design.
  - The first working fake-player path had usable movement; the missing part was visual state/animation.
- The entity projection poll interval default/config was lowered from 150 ms to 100 ms to make projected player movement/state feel a little less stepped without reworking the movement source.

## Scope

This is visual only. It does not yet route attacks through the portal. Swing/hit is mirrored as an animation, not as damage authority.

## Notes

The packet and metadata paths are reflective because Minestom packet/entity method names vary between snapshots. If crouch or swing still does not appear, the next step should tune the exact packet/action names or metadata packet shape while keeping the working movement path intact.
