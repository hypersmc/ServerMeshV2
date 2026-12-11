# 0.2.6.36 — stability: chunk rewrite locks, recipe tags and cancelled login

The .35 log showed a player-disconnecting Minestom palette NPE from the network write loop during east shard recovery. It also showed a backend login rejection with closing=true followed by a successful reconnect, and repeated recipe tag errors.

## Chunk race
Pinned Minestom 2025.07.14-1.21.7 DynamicChunk is explicitly not thread-safe. InstanceContainer.UNSAFE_setBlock locks the instance and then the chunk. LightingChunk.relight uses the instance monitor; getOcclusionMap and DynamicChunk.createChunkPacket use the chunk monitor. ServerMesh's direct rewrite paths (empty fallback, recovery and authoritative repair) previously performed reset and subsequent palette writes without either monitor. PaletteImpl.fill clears palette backing arrays. This creates a plausible direct cause of the reported exception. Both full rewrite methods now hold the instance and chunk monitors for the complete reset/rebuild and invalidation. Do not remove LightingChunk or change TCP transport. The local rewrite can briefly serialize lighting and block activity in that instance; measure recovery throughput.

This closes a specific unsynchronized write path, not every possible Minestom concurrency defect. Network packets may still be lazily serialized; no blanket exception suppression, fallback packet fabrication, dependency patch or global guarantee of no disconnects.

## Recipe tags
Pinned Minestom Ingredient.NETWORK_TYPE explicitly throws "cannot read ingredient tags yet" for tag holders. This is an unsupported decoder path, not merely an initialization warning. Capture ClientboundUpdateTagsPacket on each private Paper session (configuration or play) and expand recipe crafting requirements and stonecutter ingredients to explicit IDs using that connection's item tags, before the existing codec bridge. Keep the existing recipe group offset correction and session-scoped recipe cache. No fake ingredient, no cross-shard cache. Unknown/empty tags fail closed through the existing recipe invalidation path. Slot-display custom tags and tag reload ordering are not redesigned; live recipe validation still required.

## Login lifecycle
Do not weaken one-use ticket admission. After successful open RPC/identity validation and immediately before initiating the private connection, check the tracked session, public player and closing flags again. Revoke the exact returned session if it was cancelled while the RPC was in flight. The observed rejected ticket may have been normal cleanup after frontend disconnect; no proof of an independent authentication bug. Very narrow cancellation races after the final check and existing timeout/retry behavior remain.

## Tests
Three new unit tests verify rewrite monitor ownership/release, per-session item tag expansion, and missing-tag fail-closed behavior. Deploy matching artifacts after CI. Test cold join with both shards starting, east/west shutdown/recovery while online, repeated join/quit during recovery, chunk visual lighting, recipe book on both shards and after handoff, and prior .34/.35 behavior. Compare recovery latency and report complete stack traces if reproduced. No config changes.
