# Brewing Stand Shift-Click Validation Fix

The broad persistent-container deterministic shift-click pass accidentally allowed
invalid brewing-stand shift-clicks to fall through to the generic rectangular
container storage path.

That meant an invalid item that did not match any brewing role could still be
inserted into one of the brewing stand's five top slots, after which Paper would
reject or normalize the state. From the player side this could look like the item
was accepted briefly, then disappeared or was eaten.

## Fix

`ContainerShiftTransactionHandler` now treats brewing stands as a terminal
special-case for shift-click routing:

- bottle/potion items route only to slots `0..2`
- ingredients route only to slot `3`
- blaze powder routes only to slot `4`
- invalid items return no destinations
- invalid items are cancelled/refreshed instead of falling back to generic storage

Manual click validation remains in `BlockInteractionRouter` through
`BrewingStandRules.acceptsItemInSlot(...)`.

## Authority

The gateway still performs only a deterministic local preview, then syncs the
resulting brewing inventory to Paper for authoritative validation/persistence.
