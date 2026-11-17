# Player command, durability, and food authority fix

Version: `0.1.5`

## Scope

This build closes the two remaining hard failures from the one-world core suite and advances the survival-state partial:

- Signed and unsigned non-ServerMesh commands are routed to the player's authoritative Paper shard.
- Successful Survival block breaks damage the gateway-held tool.
- Durability is carried in structured item metadata so damaged tools survive Paper/gateway container and workstation round-trips.
- Completed food use is accepted by the authoritative shard, consumes one item in Survival, and mirrors food/saturation back to the client.
- The Paper authority model performs conservative natural regeneration while food is high enough.
- Command and food requests are replay-safe so persistent-transport fallback cannot execute or consume twice.

## Command sender limitation

The Paper adapter currently dispatches mesh commands through the Paper console sender because the gateway player is not a real Bukkit `Player` connected to the shard. To avoid granting every gateway player unrestricted console access, only roots listed under `playerCommandConsoleProxy.allowedRoots` in the Paper adapter config are accepted. The default list includes safe test commands such as `/version`, `/list`, and `/help`. Commands that explicitly require a Bukkit player sender remain a later compatibility layer.

## Survival-state model

Natural regeneration currently restores one health point every four seconds while the authoritative player is alive, in Survival or Adventure, below maximum health, and has at least 18 food. Saturation is consumed before food. This is intentionally conservative and does not yet implement the complete vanilla exhaustion system.
