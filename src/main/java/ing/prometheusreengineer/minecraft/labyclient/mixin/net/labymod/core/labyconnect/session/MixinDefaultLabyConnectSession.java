package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labyconnect.session;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.labyconnect.session.DefaultLabyConnectSession;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The player's LabyConnect session, which LabyMod creates only once it connects (unlike {@code EmoteService} and the
 * emote wheel, which it loads before Mixin reads this config). Every emote LabyMod plays for the player goes through
 * {@link DefaultLabyConnectSession#playEmote(short)}, wherever it was picked, and only plays once LabyConnect echoes
 * it back, which it refuses for an emote the account doesn't own: the patch plays those itself.
 */
@Mixin(value = DefaultLabyConnectSession.class, remap = false)
public abstract class MixinDefaultLabyConnectSession {
    @Inject(method = "playEmote(S)V", at = @At("HEAD"), cancellable = true)
    private void prometheus$playEmote(short emoteId, CallbackInfo ci) {
        try {
            if (Wardrobe.playEmote(emoteId)) ci.cancel();
        } catch (RuntimeException | LinkageError t) {
            Problems.report("playing an unlocked emote", t);
        }
    }
}
