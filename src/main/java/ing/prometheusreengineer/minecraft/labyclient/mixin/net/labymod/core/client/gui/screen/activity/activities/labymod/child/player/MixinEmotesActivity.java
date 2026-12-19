package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.client.gui.screen.activity.activities.labymod.child.player;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.client.gui.screen.activity.activities.labymod.child.player.EmotesActivity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The emote screen in LabyMod's menu. */
@Mixin(value = EmotesActivity.class, remap = false)
public abstract class MixinEmotesActivity {
    /** Before the screen builds: emotes that loaded after LabyConnect's items are listed and on the wheel too. */
    @Inject(method = "initialize", at = @At("HEAD"))
    private void prometheus$refresh(CallbackInfo ci) {
        try {
            Wardrobe.refresh("emote catalog");
        } catch (RuntimeException | LinkageError t) {
            Problems.report("unlocking the emote catalog", t);
        }
    }
}
