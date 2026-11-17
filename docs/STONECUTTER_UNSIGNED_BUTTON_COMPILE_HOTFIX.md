# Stonecutter unsigned button compile hotfix

This hotfix fixes a Java compile error introduced while making stonecutter recipe selection sticky.

## Problem

`ClientClickWindowButtonPacket.windowId()` and `buttonId()` are exposed by the Minestom version used by this project as integer-like values, while the previous code attempted to pass them directly to `Byte.toUnsignedInt(...)`.

That caused Maven to fail with:

```text
incompatible types: possible lossy conversion from int to byte
```

## Fix

The packet values are now normalized with an unsigned-byte mask:

```java
int packetWindowId = packet.windowId() & 0xFF;
int buttonId = packet.buttonId() & 0xFF;
```

The session window id is normalized the same way before comparison.

## Behavior

No gameplay behavior was changed. The sticky stonecutter selection logic remains the same; this only fixes the Java type mismatch.
