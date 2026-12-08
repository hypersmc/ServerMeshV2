# Centered mesh status titles (0.2.6.22)

Gateway uses the vanilla Minecraft title/subtitle overlay (no client mod or resource pack) for real mesh connection status. It displays Waiting for server / Reconnecting during safe holds, Restoring world during readiness checks, Connecting / Switching server while real Paper authority is not ready, and Connected only after the current authority is ready. Crossing into an unavailable shard produces a short Server unavailable notice. Persistent titles refresh once per second; quick handoffs under 400 ms of observed pending state do not flash a title. The overlay is cosmetic: it never changes the safe-join or handoff gates.

Normal mesh chat and movement-coordinate/action-bar diagnostics, successful block mutation notices, and backend ready/failure chatter are hidden by default. Genuine gameplay chat, block denial messages, portal charging/errors and explicit failure diagnostics retain their existing paths. Paper chat relay is unchanged. No constant center text during normal play.

To restore legacy presentation, set `players.playerStatusTitlesEnabled: false` in grouped gateway.json (or top-level playerStatusTitlesEnabled in legacy flat JSON). Existing configs default to true without migration. No Paper-side protocol changes; use matching version JARs.

Live test:
1. Join with the authority online and offline.
2. Stop the active shard while connected, then restart it. Verify the title persists while waiting, changes to Restoring world when online, and Connected only once backend/authority is ready.
3. Walk into a different offline shard; leave the border. Verify warning disappears, without a false Connected message.
4. Cross healthy borders quickly and slowly. No center overlay for fast handoff, no routine chat/coordinate HUD spam.
5. Check ordinary chat, block denial, portal charging, death, disconnect/rejoin and repeated shard outages.

The implementation polls the existing lifecycle state on the Gateway tick; it does not display progress percentages or promise a reconnect time. It does not replace every gameplay or plugin message. Actual native client rendering and lifecycle race behavior require live testing.
