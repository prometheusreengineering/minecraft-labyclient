package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.main.user.DefaultGameUser;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A player's cosmetics and emote wheel, as LabyMod renders them. When the server's profile for the client replaces
 * them, it only has what the account owns; the patch puts the unlocked ones back.
 */
@Mixin(value = DefaultGameUser.class, remap = false)
public abstract class MixinDefaultGameUser {
    /** On the render thread, once LabyMod applied a profile (or skipped it, while a change is pending). */
    @Inject(method = "updateUserData(Lnet/labymod/core/main/user/DefaultGameUserService;Lnet/labymod/core/main/user/GameUserData;)V",
            at = @At("RETURN"))
    private void prometheus$reapply(CallbackInfo ci) {
        try {
            Wardrobe.reapply((DefaultGameUser) (Object) this);
        } catch (RuntimeException | LinkageError t) {
            Problems.report("putting the unlocked cosmetics back on", t);
        }
    }
}
