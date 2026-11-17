# Beacon / Enchanting / Anvil Menu-State Rework

The previous Beacon/Enchanting/Anvil pass still treated special vanilla menus too much like ordinary slot-only containers.
That caused three related problems:

- special client packets were cancelled before Minestom could update local vanilla menu state;
- Paper evaluate/preview responses re-applied input slots and could reset transient client state such as anvil rename text;
- enchanted item state was only represented as a generic glint flag, not as structured enchantment metadata.

This pass changes the workstation bridge as follows:

- `ClientNameItemPacket`, `ClientSetBeaconEffectPacket`, and `ClientClickWindowButtonPacket` are captured by ServerMesh but no longer cancelled.
  Minestom can keep local menu state while ServerMesh sends an explicit Paper-authoritative action.
- Workstation evaluate/preview responses for Beacon, Enchanting Table, Anvil, and Loom no longer overwrite input slots.
  Commit/take-result responses still apply input slots so consumed/payment/result state remains authoritative.
- Workstation button window-id matching is tolerant when a player has one active workstation session, so valid vanilla button intent is not dropped because of protocol/window-id representation differences.
- Added `EnchantmentItemData` to carry applied and stored enchantments as structured item metadata.
  Paper exports enchantment state, the gateway renders it with Minestom item components, and gateway-originated enchanted stacks can be applied back to Paper.

Stonecutter remains intentionally deferred.
