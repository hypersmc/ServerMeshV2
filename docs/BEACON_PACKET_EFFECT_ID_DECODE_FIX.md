# Beacon packet effect-id decode fix

## Problem

Beacon confirmation reached the gateway and Paper, but the gateway sometimes sent the selected primary effect as a potion key such as:

```text
primary=minecraft:thick
```

Paper correctly rejected this with `missing beacon primary effect` because `minecraft:thick` is a potion type, not a valid beacon mob effect.

## Root cause

In the current Minestom snapshot, `ClientSetBeaconEffectPacket` can expose `primaryEffect` / `secondaryEffect` as `PotionType` values even though the beacon menu packet carries a mob-effect selection id. Reading the exposed object's key directly turns the mob-effect id into the unrelated potion occupying the same registry id. For example, mob-effect id `3` is haste, but potion registry id `3` is thick.

## Fix

The gateway now uses a dedicated beacon packet decoder that:

- unwraps optional packet fields safely;
- logs the decoded object class, reflected key, numeric id, final effect key, and source;
- prefers the numeric vanilla mob-effect id when it can be reflected;
- maps valid beacon ids to real effect keys:
  - `1 -> minecraft:speed`
  - `3 -> minecraft:haste`
  - `5 -> minecraft:strength`
  - `8 -> minecraft:jump_boost`
  - `10 -> minecraft:regeneration`
  - `11 -> minecraft:resistance`
- keeps a fallback for known mis-decoded `PotionType` keys, including `minecraft:thick -> minecraft:haste`;
- fails closed by sending no selected effect if the packet value cannot be mapped to a real beacon effect.

Paper remains authoritative. Payment is still only consumed after Paper validates the selected effect, validates the payment item, persists the selected beacon effect to the real Paper block entity, and returns success.

## Expected trace after fix

A valid haste selection should no longer produce `primary=minecraft:thick`. The gateway trace should show something like:

```text
primaryDecoded=method=primaryEffect,raw=...,class=...,key=minecraft:thick,id=3,effect=minecraft:haste,source=vanilla-effect-id
```

The Paper trace should then show:

```text
requestedPrimaryKey=minecraft:haste
requestedPrimary=minecraft:haste
```
