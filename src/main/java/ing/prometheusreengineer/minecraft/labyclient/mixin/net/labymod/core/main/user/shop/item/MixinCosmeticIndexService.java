package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user.shop.item;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.LegacyCosmetics;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.laby.lib.cosmetics.CosmeticIndex;
import net.labymod.core.main.user.shop.item.CosmeticIndexService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** LabyMod's cosmetic catalog, from laby.net's public index: everything the patch unlocks. */
@Mixin(value = CosmeticIndexService.class, remap = false)
public abstract class MixinCosmeticIndexService {
    /** Cosmetics LabyMod took out of the index stay in the catalog: its servers still have their models. */
    @ModifyVariable(method = "readIndex", at = @At("HEAD"), argsOnly = true)
    private CosmeticIndex prometheus$keepLegacy(CosmeticIndex index) {
        try {
            return LegacyCosmetics.withEvery(index);
        } catch (RuntimeException | LinkageError t) {
            Problems.report("keeping the cosmetics labymod no longer lists", t);
            return index;
        }
    }

    /** The catalog loaded; if LabyConnect's items came first, they get the catalog now. */
    @Inject(method = "readIndex", at = @At("TAIL"))
    private void prometheus$refresh(CallbackInfo ci) {
        try {
            Wardrobe.refresh("cosmetic catalog");
        } catch (RuntimeException | LinkageError t) {
            Problems.report("unlocking the cosmetic catalog", t);
        }
    }
}
