package ing.prometheusreengineer.minecraft.labyclient;

import ing.prometheusreengineer.minecraft.labyclient.util.LegacyCosmetics;
import ing.prometheusreengineer.minecraft.patch.PatchContext;
import ing.prometheusreengineer.minecraft.patch.PrometheusPatch;

/**
 * The patch's entry point, called by the Prometheus loader's core (declared in {@code META-INF/services}). The core
 * has already added this jar to the class path and registered {@code prometheus.labyclient.mixins.json} by then, so
 * there's nothing left to set up but the list of legacy cosmetics: everything else starts from the mixins, as LabyMod loads its catalogs and LabyConnect
 * sends the player's items.
 * <br>
 * Runs before LabyMod's classes load, so it must never touch them: a class loaded now would miss our mixins.
 */
public class PrometheusLabyClient implements PrometheusPatch {
    @Override
    public void init(PatchContext context) {
        context.log().info("patch: initialized on %s, core %s", context.platform(), context.coreVersion());
        LegacyCosmetics.start();
    }
}
