package com.servermesh.common;

import java.io.InputStream;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

/** Single runtime source for the ServerMesh build version shown in logs and health output. */
public final class ServerMeshBuild {
    public static final String FALLBACK_VERSION = "0.2.5.4";

    private ServerMeshBuild() { }

    public static String version() {
        try (InputStream input = ServerMeshBuild.class.getResourceAsStream("/META-INF/MANIFEST.MF")) {
            if (input != null) {
                Attributes attributes = new Manifest(input).getMainAttributes();
                String version = attributes.getValue("ServerMesh-Version");
                if (version == null || version.isBlank()) {
                    version = attributes.getValue(Attributes.Name.IMPLEMENTATION_VERSION);
                }
                if (version != null && !version.isBlank()) {
                    return version.trim();
                }
            }
        } catch (Exception ignored) {
            // Development/focused compilation can run without a packaged manifest.
        }
        Package ownPackage = ServerMeshBuild.class.getPackage();
        if (ownPackage != null) {
            String version = ownPackage.getImplementationVersion();
            if (version != null && !version.isBlank()) {
                return version.trim();
            }
        }
        return FALLBACK_VERSION;
    }
}
