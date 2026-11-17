# Portal Preview Lighting Revert and Fog Note

This change backs out the previous attempt to avoid a Minestom palette crash by
replacing gateway `LightingChunk` instances with plain `DynamicChunk` instances.
That was too broad: it disabled the normal client-facing lighting behavior for
all streamed mesh chunks and made the world render incorrectly.

The gateway now uses `LightingChunk` again in `GatewayDimensionInstances`.

The previous fake fade approximation is also disabled by default. Filling far
preview layers with stained/tinted glass does not match a real fog/gradient
look; it reads as fake blocks, not as shader-style portal fog. A smoother fog
illusion needs a separate design, likely particle/display based, and should not
be mixed with chunk lighting or portal aperture masking fixes.

The earlier `PaletteImpl.paletteToValueList == null` crash is therefore not
considered solved by disabling lighting. If it recurs, the correct direction is
a narrow fix around chunk refresh/handoff ordering or packet resend timing while
keeping `LightingChunk` enabled.

Additionally, interest-window gateway chunk load requests are now scheduled onto
the Minestom instance tick thread. The shard prewarm/network work still runs on
the background executor, but `loadChunk` calls for the client-facing mesh world
are ordered through the instance. This is a narrower palette-crash mitigation
than changing the chunk supplier.
