package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.client.gui.screen.activity.activities.palette;

import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.main.user.shop.emote.EmoteService;
import net.labymod.core.main.user.shop.emote.model.EmoteItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Emotes played from LabyMod's command palette (package-private, hence {@code targets}): see MixinEmoteWheelOverlay. */
@Mixin(targets = "net.labymod.core.client.gui.screen.activity.activities.palette.EmoteSource", remap = false)
public abstract class MixinEmoteSource {
    @Redirect(method = "play", at = @At(value = "INVOKE",
            target = "Lnet/labymod/core/main/user/shop/emote/EmoteService;playClientEmote(Lnet/labymod/core/main/user/shop/emote/model/EmoteItem;)Z"))
    private boolean prometheus$play(EmoteService service, EmoteItem emote) {
        return Wardrobe.play(service, emote);
    }
}
