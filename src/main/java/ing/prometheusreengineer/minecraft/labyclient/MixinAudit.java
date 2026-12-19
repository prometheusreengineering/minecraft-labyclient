package ing.prometheusreengineer.minecraft.labyclient;

import ing.prometheusreengineer.minecraft.labyclient.util.Exclusion;
import ing.prometheusreengineer.minecraft.log.Log;
import org.jetbrains.annotations.NotNull;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The mixin config's plugin.
 * <p>
 * When the config loads, before any LabyMod class this patch targets, it lifts LabyMod's transform exclusion for
 * {@code net.labymod.core.} ({@link Exclusion}); without that, none of the mixins would apply.
 * <p>
 * The config isn't required and injectors default to {@code require = 0}, so when LabyMod changes, a mixin or
 * injection that no longer fits is skipped instead of crashing the game. This checks, after each mixin is applied,
 * that every one of its injectors really is called from the target, and reports the ones that aren't to
 * {@link Problems}. Mixins that failed outright never reach {@link #postApply}; {@link Problems#wasApplied} tells.
 */
public final class MixinAudit implements IMixinConfigPlugin {
    private static final String MIXIN_MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
    private static final Set<String> INJECTORS = new HashSet<>(Arrays.asList(
            "Lorg/spongepowered/asm/mixin/injection/Inject;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyArg;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyArgs;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;",
            "Lorg/spongepowered/asm/mixin/injection/ModifyConstant;",
            "Lorg/spongepowered/asm/mixin/injection/Redirect;"));

    /** LabyMod's classes this patch targets; all under the excluded prefix. */
    static final String EXCLUDED = "net.labymod.core.";

    @Override
    public void onLoad(String mixinPackage) {
        Log log = Log.get("labyclient");
        try {
            log.info("transform exclusion of %s: %s", EXCLUDED, Exclusion.lift(MixinAudit.class.getClassLoader(), EXCLUDED));
        } catch (Throwable t) {
            Problems.report("lifting the transform exclusion of " + EXCLUDED + " (nothing is unlocked)", t);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    /** The package of the mixins, from the config; targets mirror theirs under it. */
    static final String MIXINS = "ing.prometheusreengineer.minecraft.labyclient.mixin.";

    /**
     * Once the game runs: loads each target (a late one gets its mixins as it loads) and reports every mixin that
     * didn't apply. LabyMod loads some of its classes before Mixin reads this config, and Mixin only says so in the
     * game's log ("loaded too early"); this puts it in the patch's log too.
     */
    public static void reportUnapplied() {
        try {
            for (String mixin : mixins()) {
                String target = targetOf(mixin);
                Class<?> loaded;
                try {
                    loaded = Class.forName(target, false, MixinAudit.class.getClassLoader());
                } catch (ClassNotFoundException e) {
                    Problems.report("mixin " + simpleName(mixin) + ": no " + target, null);
                    continue;
                }
                if (!Problems.wasApplied(mixin, target) && !hasHandlers(loaded)) {
                    Problems.report("mixin " + simpleName(mixin) + " (labymod loaded " + simpleName(target) + " before prometheus)", null);
                }
            }
        } catch (RuntimeException | LinkageError | java.io.IOException e) {
            Problems.report("checking that every mixin applied", e);
        }
    }

    /**
     * Whether the class has this patch's injected handlers. LabyMod caches the classes it transformed and loads them
     * from that cache on later launches, our mixins already in them: Mixin then never applies them again, so
     * {@link Problems#wasApplied} has nothing, while the handlers ({@code prometheus$...}, renamed
     * {@code handler$...$prometheus$...} by Mixin) are there.
     */
    static boolean hasHandlers(@NotNull Class<?> target) {
        for (java.lang.reflect.Method method : target.getDeclaredMethods()) {
            if (method.getName().contains("prometheus$")) return true;
        }
        return false;
    }

    /** The mixins in our config, fully qualified. */
    static @NotNull List<String> mixins() throws java.io.IOException {
        java.io.InputStream in = MixinAudit.class.getClassLoader().getResourceAsStream("prometheus.labyclient.mixins.json");
        if (in == null) throw new java.io.IOException("prometheus.labyclient.mixins.json not found");
        try (java.io.Reader reader = new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)) {
            com.google.gson.JsonObject config = com.google.gson.JsonParser.parseReader(reader).getAsJsonObject();
            String pkg = config.get("package").getAsString();
            List<String> names = new ArrayList<>();
            for (com.google.gson.JsonElement e : config.getAsJsonArray("mixins")) names.add(pkg + "." + e.getAsString());
            return names;
        }
    }

    /** A mixin's target: the class its package and name mirror. */
    static @NotNull String targetOf(@NotNull String mixin) {
        return mixin.substring(MIXINS.length()).replace(".Mixin", ".");
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        try {
            Problems.applied(mixinClassName, targetClassName);
            for (String handler : missingInjections(targetClass, mixinInfo.getClassNode(0), mixinClassName)) {
                Problems.report("injection " + simpleName(mixinClassName) + "." + handler + " into " + targetClassName, null);
            }
        } catch (Throwable t) {
            Problems.report("checking " + simpleName(mixinClassName) + " in " + targetClassName, t);
        }
    }

    /**
     * The injector handlers of {@code mixin} that nothing in {@code target} calls, i.e. whose injection point wasn't
     * found. Mixin merges a handler into the target (possibly renamed, e.g. {@code handler$zza000$onTick}) even when
     * it injected nowhere, so being merged isn't enough.
     */
    static @NotNull List<String> missingInjections(@NotNull ClassNode target, @NotNull ClassNode mixin, @NotNull String mixinName) {
        List<String> missing = new ArrayList<>();
        for (MethodNode handler : mixin.methods) {
            if (!isInjector(handler)) continue;
            boolean called = false;
            for (MethodNode merged : target.methods) {
                if (!isMergedHandler(merged, handler.name, mixinName)) continue;
                if (isCalled(target, merged)) {
                    called = true;
                    break;
                }
            }
            if (!called) missing.add(handler.name);
        }
        return missing;
    }

    private static boolean isInjector(MethodNode method) {
        for (AnnotationNode a : annotations(method)) {
            if (INJECTORS.contains(a.desc)) return true;
        }
        return false;
    }

    private static boolean isMergedHandler(MethodNode method, String handlerName, String mixinName) {
        if (!method.name.equals(handlerName) && !method.name.endsWith("$" + handlerName)) return false;
        for (AnnotationNode a : annotations(method)) {
            if (!MIXIN_MERGED.equals(a.desc) || a.values == null) continue;
            for (int i = 0; i + 1 < a.values.size(); i += 2) {
                if ("mixin".equals(a.values.get(i)) && mixinName.equals(a.values.get(i + 1))) return true;
            }
        }
        return false;
    }

    private static boolean isCalled(ClassNode target, MethodNode handler) {
        for (MethodNode method : target.methods) {
            if (method.instructions == null) continue;
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof MethodInsnNode)) continue;
                MethodInsnNode call = (MethodInsnNode) insn;
                if (call.owner.equals(target.name) && call.name.equals(handler.name) && call.desc.equals(handler.desc)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<AnnotationNode> annotations(MethodNode method) {
        List<AnnotationNode> all = new ArrayList<>();
        if (method.visibleAnnotations != null) all.addAll(method.visibleAnnotations);
        if (method.invisibleAnnotations != null) all.addAll(method.invisibleAnnotations);
        return all.isEmpty() ? Collections.<AnnotationNode>emptyList() : all;
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }
}
