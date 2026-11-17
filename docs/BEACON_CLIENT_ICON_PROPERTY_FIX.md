# Beacon Client Icon Property Fix

Follow-up to `BEACON_PACKET_EFFECT_ID_DECODE_FIX.md`.

Manual testing confirmed that the gateway now sends a valid beacon effect to Paper and Paper persists the block state, for example:

- `primary=minecraft:haste`
- Paper resolves `requestedPrimary=minecraft:haste`
- `/data modify block ... primary_effect` reports the beacon is already set to that value

The remaining issue was the gateway client menu could still show the wrong selected beacon icon. The persistence path was correct; the display path was not.

Root cause:

- `GatewayBeaconInventory` computed the raw beacon menu property id by first resolving Minestom's typed `PotionEffect` and reflecting its id.
- In the current Minestom snapshot, beacon-related typed registry ids are not trustworthy for the vanilla client beacon menu data values.
- That means a correct key such as `minecraft:haste` could still be converted into the wrong container property id before `BEACON_FIRST_POTION` / `BEACON_SECOND_POTION` were sent.
- The typed setter path could also send or retain a mismatched typed selection, causing the client to highlight the wrong icon while Paper had already persisted the right effect.

Fix:

- `GatewayBeaconInventory.normalizedEffectId(...)` now prefers ServerMesh's explicit vanilla beacon effect id map before any reflected Minestom typed id.
- Reflected typed ids are only accepted if they map back to one of the known vanilla beacon effects.
- Typed `setFirstPotionEffect(...)` / `setSecondPotionEffect(...)` are now only used when the reflected typed id exactly matches the raw vanilla id that will be sent to the client.
- If typed state is unsafe or mismatched, the gateway relies on raw vanilla beacon properties as the client-facing source of truth.

Paper remains authoritative for payment, validation, and actual beacon block persistence. This fix only changes how the gateway mirrors the already-authoritative selection back into the open beacon GUI.
