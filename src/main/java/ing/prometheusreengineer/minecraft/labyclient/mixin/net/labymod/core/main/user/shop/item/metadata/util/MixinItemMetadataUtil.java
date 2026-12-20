package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user.shop.item.metadata.util;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Retexture;
import net.labymod.api.user.GameUser;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.main.user.shop.item.metadata.util.ItemMetadataUtil;
import net.labymod.core.main.user.shop.item.texture.listener.ItemTextureListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Where LabyMod puts a cosmetic on a player, changes its options or takes it off: the wardrobe and its preview, the
 * answers to the player's changes, outfits. It reloads the texture when the {@code texture} option changes, but not
 * when the skin a minime shows does; the patch has it reload that too.
 */
@Mixin(value = ItemMetadataUtil.class, remap = false)
public abstract class MixinItemMetadataUtil {
    @Inject(method = "updateGameUser(Lnet/labymod/core/labymodnet/models/Cosmetic;Lnet/labymod/api/user/GameUser;Z[Ljava/lang/String;Lnet/labymod/core/main/user/shop/item/texture/listener/ItemTextureListener;)V", at = @At("HEAD"))
    private static void prometheus$beforeUpdate(Cosmetic cosmetic, GameUser user, boolean present, String[] data,
                                                ItemTextureListener listener, CallbackInfo ci) {
        try {
            Retexture.before(cosmetic, user);
        } catch (RuntimeException | LinkageError t) {
            Problems.report("checking a cosmetic's texture", t);
        }
    }

    @Inject(method = "updateGameUser(Lnet/labymod/core/labymodnet/models/Cosmetic;Lnet/labymod/api/user/GameUser;Z[Ljava/lang/String;Lnet/labymod/core/main/user/shop/item/texture/listener/ItemTextureListener;)V", at = @At("RETURN"))
    private static void prometheus$afterUpdate(Cosmetic cosmetic, GameUser user, boolean present, String[] data,
                                               ItemTextureListener listener, CallbackInfo ci) {
        try {
            Retexture.after(cosmetic, user);
        } catch (RuntimeException | LinkageError t) {
            Problems.report("reloading a cosmetic's texture", t);
        }
    }
}
