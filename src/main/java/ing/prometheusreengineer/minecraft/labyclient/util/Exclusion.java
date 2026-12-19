package ing.prometheusreengineer.minecraft.labyclient.util;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Map;

/**
 * LabyMod's class loader (LaunchWrapper's {@code LaunchClassLoader}, on Fabric, Forge and NeoForge alike) runs no
 * transformer, Mixin included, on classes whose name starts with one of its {@code transformExclusionPrefixes}, and
 * {@code net.labymod.core.} is one of them. Every class this patch targets is under it, so the mixin plugin takes that
 * prefix out before any of them loads. Nothing on disk changes: the next launch starts with LabyMod's own list.
 */
public final class Exclusion {
    static final String FIELD = "transformExclusionPrefixes";
    static final String CACHE = "cachedClasses";

    private Exclusion() {}

    /**
     * Removes {@code prefix} from the exclusions of {@code start} or the first of its parents that has them (the field
     * is declared on a superclass of LabyMod's loader).
     *
     * @return what happened, for the log
     * @throws IllegalStateException when no loader from {@code start} up has the field, or it can't be changed
     */
    @SuppressWarnings("unchecked")
    public static @NotNull String lift(@NotNull ClassLoader start, @NotNull String prefix) {
        for (ClassLoader loader = start; loader != null; loader = loader.getParent()) {
            for (Class<?> type = loader.getClass(); type != null; type = type.getSuperclass()) {
                Field field;
                try {
                    field = type.getDeclaredField(FIELD);
                } catch (NoSuchFieldException next) {
                    continue; // declared on a superclass, or on a parent loader
                }
                try {
                    field.setAccessible(true);
                    Collection<String> prefixes = (Collection<String>) field.get(loader);
                    boolean removed;
                    synchronized (prefixes) {
                        removed = prefixes.remove(prefix);
                    }
                    return (removed ? "lifted" : "was not excluded") + " on " + loader.getClass().getName();
                } catch (Exception e) {
                    throw new IllegalStateException("cannot change " + FIELD + " on " + loader.getClass().getName(), e);
                }
            }
        }
        throw new IllegalStateException("no " + FIELD + " on " + start.getClass().getName() + " or its parents");
    }

    /**
     * Whether {@code start} (or a parent) already loaded the class, read from LaunchClassLoader's
     * {@code cachedClasses} without loading anything. A mixin target loaded before the config can't get its mixin.
     *
     * @return null when no loader from {@code start} up keeps that cache
     */
    public static @Nullable Boolean isLoaded(@NotNull ClassLoader start, @NotNull String className) {
        for (ClassLoader loader = start; loader != null; loader = loader.getParent()) {
            for (Class<?> type = loader.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(CACHE);
                    field.setAccessible(true);
                    return ((Map<?, ?>) field.get(loader)).containsKey(className);
                } catch (NoSuchFieldException next) {
                    // a superclass, or a parent loader
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }
}
