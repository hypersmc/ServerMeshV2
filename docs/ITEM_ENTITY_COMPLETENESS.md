# Item entity completeness pass

Build: `ServerMeshV2-item-entity-completeness`

This pass builds on the vanilla-feeling drop fix and fills in the next practical gameplay gaps around dropped item entities.

## What changed

### Paper item metadata payload

`MeshEntitySnapshot` now includes optional `itemStackData`, a Base64 Bukkit-serialized `ItemStack` payload.

The gateway still renders dropped items from the simple material/count fields because that is the portable mesh representation, but Paper shards now keep the raw payload in the protocol so Paper-originated item entities can preserve:

- custom names
- lore
- enchantments
- durability/damage
- potion/book/skull/banner-style item metadata where Bukkit serialization supports it
- other Paper/Bukkit `ItemStack` metadata

This is used for:

- item entity snapshots
- live item entity deltas
- entity import/export
- shard handoff

### Container item metadata carry-through

`BlockEntityItemSnapshot` now also has optional `itemStackData`.

Paper includes this payload for chest/barrel contents. The gateway cannot fully edit arbitrary Paper item metadata locally yet, but it now carries the previous payload back to Paper when an unchanged matching item remains in the same slot, or when a matching material/amount item is moved to another slot during the open container session.

This avoids unnecessarily degrading many named/enchanted/custom items during normal container moves.

### Paper-authoritative block break drops

Gateway-routed block breaks no longer simply set the Paper block to air. The Paper adapter now calls `Block#breakNaturally()` for mesh break requests, then streams the resulting dropped item entities back through the existing entity delta path.

This means Paper decides basic block drops instead of the gateway inventing them.

Examples:

- dirt can drop dirt
- stone with no tool behaves like Paper's no-tool break behavior
- containers can produce their normal break contents where Paper does so

### Faster item spawn streaming

The Paper adapter now listens for `ItemSpawnEvent` and immediately publishes an entity delta for supported item entities. Mesh block breaks also schedule a short nearby item resync so item drops appear quickly after Paper creates them.

### Basic top-container drop routing

When a player presses the drop key on a slot in an open mesh chest/barrel window, the gateway compares the top inventory slot before/after Minestom applies the click. Any removed amount is routed to Paper as a dropped item entity using the same vanilla-like throw motion as hand drops.

## Still not perfect yet

The project still does not have a full Paper-authoritative player inventory bridge. Because of that:

- cursor drops and player-inventory drops while a container is open are still limited
- local gateway pickup still gives the player the material/count representation
- perfect preservation of metadata after picking an item into the gateway player inventory is not solved yet
- survival tool/loot-context fidelity is only as good as the current Paper `breakNaturally()` call, because the gateway does not yet pass a real Paper player/tool context

Those should be handled in a later player-inventory/loot-context milestone.
