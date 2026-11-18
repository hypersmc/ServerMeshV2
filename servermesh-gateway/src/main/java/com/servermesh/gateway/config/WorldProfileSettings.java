package com.servermesh.gateway.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * Central, read-only contract for which worlds may become authoritative.
 * A revision labels operator-approved world-generation changes; ServerMesh
 * never rewrites level.dat, datapacks or existing chunks.
 */
public final class WorldProfileSettings {
    public boolean enabled = false;
    public String profileId = "main-world";
    public String revision = "r1";
    public String minecraftVersion = "";
    public List<Dimension> dimensions = new ArrayList<>();

    /** Explicitly enabled, per-shard authenticated pre-start profile delivery. */
    public Bootstrap bootstrap = new Bootstrap();

    public static final class Bootstrap {
        public boolean enabled = false;
        /** Unique random per-shard secrets; never put real keys in committed sample configs. */
        public Map<String, String> shardSecrets = new LinkedHashMap<>();
    }

    public static final class Dimension {
        public String dimension = "minecraft:overworld";
        public Long seed = null;
        public Integer minY = null;
        public Integer maxY = null;
        public String environment = "NORMAL";
        public String generator = "vanilla";
        /** Sorted enabled pack names, including vanilla/builtin packs. */
        public List<String> enabledDatapacks = new ArrayList<>();
    }
}
