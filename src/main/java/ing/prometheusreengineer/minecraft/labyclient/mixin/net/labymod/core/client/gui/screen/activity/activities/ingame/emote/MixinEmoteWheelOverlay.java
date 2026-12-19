package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.client.gui.screen.activity.activities.ingame.emote;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.client.gui.screen.activity.activities.ingame.emote.EmoteWheelOverlay;
import net.labymod.core.main.user.shop.emote.EmoteService;
import net.labymod.core.main.user.shop.emote.model.EmoteItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The in-game emote wheel. LabyMod loads {@code EmoteService} before Mixin reads this patch's config, so its callers
 * are hooked instead: an unlocked emote plays here rather than going to LabyConnect, which would refuse it.
 */
@Mixin(value = EmoteWheelOverlay.class, remap = false)
public abstract class MixinEmoteWheelOverlay {
    /** Before the wheel builds its segments: emotes that loaded after LabyConnect's items are on it too. */
    @Inject(method = "initialize", at = @At("HEAD"))
    private void prometheus$refresh(CallbackInfo ci) {
        try {
            Wardrobe.refresh("emote catalog");
        } catch (RuntimeException | LinkageError t) {
            Problems.report("unlocking the emote catalog", t);
        }
    }

    @Redirect(method = "playEmote", at = @At(value = "INVOKE",
            target = "Lnet/labymod/core/main/user/shop/emote/EmoteService;playClientEmote(Lnet/labymod/core/main/user/shop/emote/model/EmoteItem;)Z"))
    private boolean prometheus$play(EmoteService service, EmoteItem emote) {
        return Wardrobe.play(service, emote);
    }

    @Redirect(method = "playEmote", at = @At(value = "INVOKE",
            target = "Lnet/labymod/core/main/user/shop/emote/EmoteService;stopClientEmote()V"))
    private void prometheus$stop(EmoteService service) {
        Wardrobe.stop(service);
    }
}
