package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labymodnet;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.labymodnet.CosmeticToggler;
import net.labymod.core.labymodnet.models.ChangeResponse;
import net.labymod.core.labymodnet.models.Cosmetic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Consumer;

/**
 * Wearing and taking off cosmetics, from the wardrobe and the command palette: LabyMod sends each toggle a second
 * late. The patch answers an unlocked cosmetic's at once.
 */
@Mixin(value = CosmeticToggler.class, remap = false)
public abstract class MixinCosmeticToggler {
    @Inject(method = "request", at = @At("HEAD"), cancellable = true)
    private static void prometheus$toggleNow(Cosmetic cosmetic, boolean enabled, Consumer<ChangeResponse> onResponse, CallbackInfo ci) {
        try {
            if (Wardrobe.toggleNow(cosmetic, enabled, onResponse)) ci.cancel();
        } catch (RuntimeException | LinkageError t) {
            Problems.report("wearing a cosmetic at once", t);
        }
    }
}
