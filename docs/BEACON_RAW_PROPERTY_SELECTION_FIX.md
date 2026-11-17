# Beacon Raw Property Selection Fix

The beacon GUI was still resetting after a successful payment/action commit.

Root cause: `GatewayBeaconInventory` updated the Minestom typed beacon state but only sent raw beacon container properties as a fallback when the typed path threw. On some Minestom builds the typed `PotionEffect` lookup can fail for valid vanilla beacon effects or aliases (for example `haste`/`fast_digging`). The typed setter then receives `null` and clears the menu highlight even though Paper accepted the effect and consumed payment.

Fix:

- Always send raw vanilla beacon container properties after any typed updates.
- Derive raw effect ids directly from normalized effect keys before trying typed `PotionEffect` resolution.
- Do not write a `null` typed effect when a valid raw beacon effect id exists.
- Use `-1` as the default empty effect id instead of `0`.
- Add aliases for old/new effect names used by Bukkit/Minestom/Minecraft protocol naming.

This keeps Paper authoritative for payment/effect validation while making the client menu highlight reflect the committed selection.
