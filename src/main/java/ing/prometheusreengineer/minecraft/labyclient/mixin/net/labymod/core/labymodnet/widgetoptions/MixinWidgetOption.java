package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labymodnet.widgetoptions;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.widgetoptions.WidgetOption;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A cosmetic's option in the wardrobe (colors, sliders, toggles, text): LabyMod sends its changes a second after the
 * last one. The patch sends an unlocked cosmetic's at once, to be answered and saved.
 */
@Mixin(value = WidgetOption.class, remap = false)
public abstract class MixinWidgetOption {
    @Shadow
    protected Cosmetic cosmetic;

    @Inject(method = "debounce", at = @At("HEAD"), cancellable = true)
    private void prometheus$sendNow(Runnable send, CallbackInfo ci) {
        try {
            if (Wardrobe.sendOptionsNow(cosmetic, send)) ci.cancel();
        } catch (RuntimeException | LinkageError t) {
            Problems.report("saving a cosmetic's options at once", t);
        }
    }
}
