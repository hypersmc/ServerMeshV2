# Beacon Post-Commit Reapply Fix

The beacon still matched the video failure: the client could locally show a selected effect before pressing the confirm button, Paper consumed the payment, and then the open beacon GUI reset the selection.

This points to the post-confirm lifecycle rather than the original packet capture. The selected effect was reaching the gateway/Paper path well enough to consume payment, but a later local menu update or returned snapshot could still clear the highlighted beacon effect.

Changes:

- Unwrap `Optional<PotionEffect>` explicitly when reading `ClientSetBeaconEffectPacket` by reflection.
- Harden effect-key normalization so `Optional[...]`, `PotionEffect{...}`, and similar object strings do not leave trailing `]`, `}`, or `)` characters in the namespaced key.
- Re-apply the locally selected beacon effect after the Paper response is applied.
- Re-apply the selected beacon effect one tick later as well, so Minestom's own beacon listener/inventory update cannot overwrite the selection after ServerMesh handles the packet.
- Prefer reflected Minestom effect ids (`id`, `protocolId`, `networkId`, or `registryId`) for raw beacon menu properties when available, falling back to legacy vanilla ids.
- Add Bukkit/Paper legacy effect aliases for beacon effect lookup (`fast_digging`, `increase_damage`, `jump`, `damage_resistance`).

The intended behavior is that payment removal and returned Paper snapshots no longer clear the selected beacon effect in the open gateway GUI.
