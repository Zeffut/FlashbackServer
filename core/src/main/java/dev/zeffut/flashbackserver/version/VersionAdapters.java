package dev.zeffut.flashbackserver.version;

import org.bukkit.Bukkit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Factory for obtaining the active {@link VersionAdapter}.
 *
 * <p>Each concrete NMS adapter lives in a separate Gradle module ({@code :nms:vX}) shaded into the
 * final plugin jar at build time. {@code :core} therefore has no compile-time dependency on the
 * adapters — they are resolved <strong>reflectively</strong> here.
 *
 * <p>The running Minecraft version ({@code Bukkit.getMinecraftVersion()}) selects the adapter FQN.
 * Add a row to {@link #ADAPTERS_BY_VERSION} (and a matching {@code :nms:vX} module + a
 * {@code PacketIds} row) per supported version. An unrecognised version falls back to the newest
 * known adapter with a warning.
 */
public final class VersionAdapters {
    private VersionAdapters() {}

    private static final Logger LOG = Logger.getLogger(VersionAdapters.class.getName());

    /** Minecraft version → adapter FQN (each shaded in from its {@code :nms:vX} module). */
    private static final Map<String, String> ADAPTERS_BY_VERSION = Map.ofEntries(
        Map.entry("1.21.5",  "dev.zeffut.flashbackserver.version.v1_21_5.V1_21_5Adapter"),
        Map.entry("1.21.6",  "dev.zeffut.flashbackserver.version.v1_21_6.V1_21_6Adapter"),
        Map.entry("1.21.7",  "dev.zeffut.flashbackserver.version.v1_21_7.V1_21_7Adapter"),
        Map.entry("1.21.8",  "dev.zeffut.flashbackserver.version.v1_21_8.V1_21_8Adapter"),
        Map.entry("1.21.9",  "dev.zeffut.flashbackserver.version.v1_21_9.V1_21_9Adapter"),
        Map.entry("1.21.10", "dev.zeffut.flashbackserver.version.v1_21_10.V1_21_10Adapter"),
        Map.entry("1.21.11", "dev.zeffut.flashbackserver.version.v1_21_11.V1_21_11Adapter"),
        Map.entry("26.2",    "dev.zeffut.flashbackserver.version.v26_2.V26_2Adapter"),
        Map.entry("26.3",    "dev.zeffut.flashbackserver.version.v26_3.V26_3Adapter"),
        Map.entry("26.4",    "dev.zeffut.flashbackserver.version.v26_4.V26_4Adapter"),
        // MC 26.4.1: the 26.4 adapter compiles unchanged against Paper 26.4.1.
        Map.entry("26.4.1",  "dev.zeffut.flashbackserver.version.v26_4.V26_4Adapter")
    );

    /** Adapter used when the running version isn't in the table (newest known). */
    private static final String FALLBACK_FQN =
        "dev.zeffut.flashbackserver.version.v26_4.V26_4Adapter";

    private static final Map<String, VersionAdapter> CACHE = new ConcurrentHashMap<>();

    /** Returns the {@link VersionAdapter} for the running Minecraft version. */
    public static VersionAdapter current() {
        String version;
        try {
            version = Bukkit.getMinecraftVersion();
        } catch (Throwable unavailable) {
            version = null;
        }
        return CACHE.computeIfAbsent(version == null ? "" : version, VersionAdapters::load);
    }

    private static VersionAdapter load(String version) {
        String fqn = version.isEmpty() ? FALLBACK_FQN : resolveAdapterFqn(version);
        try {
            Class<?> clazz = Class.forName(fqn);
            return (VersionAdapter) clazz.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new VersionAdapterUnavailableException(
                "Version adapter class not found: " + fqn
                    + ". The :nms adapter module was not shaded into the plugin jar.", e);
        } catch (NoClassDefFoundError e) {
            throw new VersionAdapterUnavailableException(
                "Version adapter class incomplete (partial classpath): " + fqn, e);
        } catch (ReflectiveOperationException e) {
            if (isClassLoadingFailure(e)) {
                throw new VersionAdapterUnavailableException(
                    "Version adapter could not be loaded: " + fqn, e);
            }
            throw new IllegalStateException(
                "Failed to instantiate version adapter: " + fqn, e);
        }
    }

    /**
     * {@code true} only for known adapter class-loading failures
     * ({@link VersionAdapterUnavailableException}, {@link ClassNotFoundException},
     * {@link NoClassDefFoundError} anywhere on the cause chain).
     *
     * <p>Intended for adapter <em>lookup</em>. Decode failures must fail closed and must not be
     * classified as “unavailable”.
     */
    public static boolean isUnavailable(Throwable t) {
        for (Throwable c = t; c != null; c = (c.getCause() == c ? null : c.getCause())) {
            if (c instanceof VersionAdapterUnavailableException) return true;
            if (c instanceof ClassNotFoundException) return true;
            if (c instanceof NoClassDefFoundError) return true;
        }
        return false;
    }

    private static boolean isClassLoadingFailure(Throwable t) {
        for (Throwable c = t; c != null; c = (c.getCause() == c ? null : c.getCause())) {
            if (c instanceof ClassNotFoundException) return true;
            if (c instanceof NoClassDefFoundError) return true;
            if (c instanceof ExceptionInInitializerError) return true;
            if (c instanceof ClassCastException) return true;
        }
        return false;
    }

    private static String resolveAdapterFqn(String running) {
        String fqn = ADAPTERS_BY_VERSION.get(running);
        if (fqn != null) return fqn;
        LOG.warning("FlashbackServer has no version adapter for Minecraft " + running
            + "; falling back to the newest known adapter. Recordings may be incorrect — "
            + "add an :nms module + a VersionAdapters row for this version.");
        return FALLBACK_FQN;
    }
}
