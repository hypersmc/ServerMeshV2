import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Java 21 smoke check for repackaged deployments. Maven unit tests do not
 * catch JAR signatures invalidated by Shade; Java's verifier does when the
 * actual archive entries are read.
 *
 * Run: java scripts/VerifyShadedJars.java dist/servermesh-*.jar
 */
class VerifyShadedJars {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Expected deployable JAR paths");
        for (String name : args) verify(Path.of(name));
    }

    private static void verify(Path path) throws Exception {
        long entries = 0;
        long bytes = 0;
        List<String> staleSignatures = new ArrayList<>();
        try (JarFile jar = new JarFile(path.toFile(), true)) {
            if (jar.getManifest() == null) {
                throw new IllegalStateException(path + " has no JAR manifest");
            }
            Enumeration<JarEntry> iterator = jar.entries();
            byte[] buffer = new byte[16384];
            while (iterator.hasMoreElements()) {
                JarEntry entry = iterator.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                String upper = name.toUpperCase(Locale.ROOT);
                if (upper.matches("META-INF/[^/]+\\.(SF|DSA|RSA|EC)")) {
                    staleSignatures.add(name);
                }
                try (InputStream stream = jar.getInputStream(entry)) {
                    int read;
                    while ((read = stream.read(buffer)) != -1) bytes += read;
                } catch (SecurityException invalidDigest) {
                    throw new SecurityException(path + ": invalid dependency signature in " + name,
                            invalidDigest);
                }
                entries++;
            }
        }
        if (!staleSignatures.isEmpty()) {
            throw new SecurityException(path + " retains stale embedded signatures: " + staleSignatures);
        }
        System.out.printf("Verified %s: %d entries, %d uncompressed bytes, no stale signatures%n",
                path, entries, bytes);
    }
}
