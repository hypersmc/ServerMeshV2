# Beacon local consume authority fix

The previous beacon confirm contract still allowed the gateway-side Minestom beacon
menu to process `ClientSetBeaconEffectPacket` locally. That local menu path can consume
the payment slot before the Paper shard has accepted and persisted the selected beacon
effect, which made payment disappear even when the authoritative beacon work had not
actually succeeded.

This fix makes beacon confirm different from the other special workstation packets:

- `ClientNameItemPacket` remains observed but not cancelled for anvil text UI state.
- `ClientSetBeaconEffectPacket` is now captured and cancelled.
- Paper remains the only authority allowed to consume beacon payment.
- On a rejected beacon confirm, the gateway applies the returned Paper snapshot
  immediately to restore/keep the payment slot instead of letting local menu state win.

This keeps the invariant: no selected/validated beacon effect, no payment consumption.
