package com.servermesh.common.player;

/** One ordered message emitted by an authoritative command sender. */
public record PlayerCommandOutput(
        String adventureJson,
        String legacyText
) {
    public PlayerCommandOutput {
        adventureJson = adventureJson == null ? "" : adventureJson;
        legacyText = legacyText == null ? "" : legacyText;
    }
}
