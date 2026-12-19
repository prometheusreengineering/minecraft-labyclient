package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user.shop.emote;

import ing.prometheusreengineer.minecraft.labyclient.Logs;
import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.api.client.Minecraft;
import net.labymod.api.client.entity.player.ClientPlayer;
import net.labymod.api.configuration.labymod.main.laby.ingame.EmotesConfig;
import net.labymod.core.main.user.shop.emote.EmoteService;
import net.labymod.core.main.user.shop.emote.animation.EmoteAnimationStorage;
import net.labymod.core.main.user.shop.emote.model.EmoteItem;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * LabyMod's emotes. LabyMod plays the player's emote only once LabyConnect echoes it back, which it refuses for an
 * emote the account doesn't own; the patch plays those itself, for this player only.
 */
@Mixin(value = EmoteService.class, remap = false)
public abstract class MixinEmoteService {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private EmotesConfig emotesConfig;

    /** Whether the emote playing now is one the patch started, so stopping it is the patch's to do too. */
    @Unique
    private boolean prometheus$playingLocally;

    /** The emote catalog loaded (its emotes reach the service on the render thread, before this runs there). */
    @Inject(method = "prepare", at = @At("TAIL"))
    private void prometheus$refresh(CallbackInfo ci) {
        try {
            Wardrobe.refresh("emote catalog");
        } catch (RuntimeException | LinkageError t) {
            Problems.report("unlocking the emote catalog", t);
        }
    }

    @Inject(method = "playClientEmote(Lnet/labymod/core/main/user/shop/emote/model/EmoteItem;)Z", at = @At("HEAD"), cancellable = true)
    private void prometheus$play(EmoteItem emote, CallbackInfoReturnable<Boolean> cir) {
        try {
            if (emote == null || !Wardrobe.isUnlocked(emote.getId())) return;
            ClientPlayer player = minecraft.getClientPlayer();
            if (!emotesConfig.emotes().get() || player == null) {
                cir.setReturnValue(false);
                return;
            }
            ((EmoteService) (Object) this).getOrCreateAnimationStorage(player).playEmote(emote);
            prometheus$playingLocally = true;
            cir.setReturnValue(true);
            Logs.REPLIES.info("emote %d (%s): played", emote.getId(), emote.getName());
        } catch (RuntimeException | LinkageError t) {
            Problems.report("playing an unlocked emote", t);
        }
    }

    @Inject(method = "stopClientEmote", at = @At("HEAD"))
    private void prometheus$stop(CallbackInfo ci) {
        try {
            if (!prometheus$playingLocally) return;
            prometheus$playingLocally = false;
            ClientPlayer player = minecraft.getClientPlayer();
            EmoteAnimationStorage storage = player == null ? null : ((EmoteService) (Object) this).getAnimationStorage(player);
            if (storage != null) storage.requestAbort();
        } catch (RuntimeException | LinkageError t) {
            Problems.report("stopping an unlocked emote", t);
        }
    }
}
