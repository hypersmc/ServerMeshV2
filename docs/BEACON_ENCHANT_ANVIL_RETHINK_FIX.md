# Beacon / Enchanting / Anvil Rethink Fix

The previous beacon/enchant/anvil/loom pass still treated several vanilla menu actions like ordinary slot snapshots. That was too loose for these menus because they use special client packets and menu properties in addition to normal inventory slots.

This pass keeps loom item metadata work intact and focuses on the three still-broken action flows:

- **Button/menu action routing**
  - Workstation button packets now accept either the exact Minestom window id or its unsigned byte form.
  - The button id itself remains untouched; it is still treated as the real VarInt button id.
  - This is intended to catch enchantment-table button clicks that were ignored when the packet window id did not exactly match the gateway inventory id representation.

- **Anvil rename input**
  - The gateway still handles raw `ClientNameItemPacket` when it sees it.
  - It also registers an optional reflective `PlayerAnvilInputEvent` listener when the running Minestom build exposes that event.
  - This avoids relying on only one packet path for anvil rename text.

- **Beacon effect keys**
  - Beacon packets can surface Minestom `PotionType` keys such as `minecraft:swiftness` / `minecraft:leaping` while Paper stores beacon selections as mob-effect keys like `minecraft:speed` / `minecraft:jump_boost`.
  - Gateway and Paper now normalize the vanilla beacon potion names back to mob-effect keys before validation/application.

Stonecutter remains intentionally deferred.
