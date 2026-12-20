package ing.prometheusreengineer.minecraft.labyclient.util;

import ing.prometheusreengineer.minecraft.labyclient.Logs;
import net.labymod.api.user.GameUser;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.main.user.DefaultGameUser;
import net.labymod.core.main.user.GameUserItem;
import net.labymod.core.main.user.shop.item.model.TextureDetails;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Reloads a worn cosmetic's texture when LabyMod changes it in place without doing so itself.
 * <p>
 * LabyMod keeps each worn cosmetic's loaded texture in its {@code CosmeticState} and loads it again only when the
 * state is marked dirty, which {@code ItemMetadataUtil.updateGameUser} does when the cosmetic's {@code texture} option
 * changes. It never does for its {@code mojang_uuid} option, the player whose skin the minimes and other skin-bound
 * cosmetics show, and a state outlives taking the cosmetic off, so putting it back on keeps the old texture too. The
 * player then keeps seeing the previous skin; for owned items until a profile push makes LabyMod reload everything,
 * and for unlocked ones, which never get one, until the game restarts.
 */
public final class Retexture {
    /** What {@link #before} saw, for {@link #after} on the same thread: LabyMod updates items on the render thread. */
    private static final ThreadLocal<Before> BEFORE = new ThreadLocal<>();

    private Retexture() {}

    private static final class Before {
        final int itemId;
        final boolean worn;
        final boolean leftoverState;
        final @Nullable TextureDetails skin;

        Before(int itemId, boolean worn, boolean leftoverState, @Nullable TextureDetails skin) {
            this.itemId = itemId;
            this.worn = worn;
            this.leftoverState = leftoverState;
            this.skin = skin;
        }
    }

    /** LabyMod is about to put the cosmetic on the user, change its options or take it off. */
    public static void before(Cosmetic cosmetic, @Nullable GameUser user) {
        BEFORE.remove();
        if (!(user instanceof DefaultGameUser)) return;
        DefaultGameUser gameUser = (DefaultGameUser) user;
        int itemId = cosmetic.getItemId();
        GameUserItem item = gameUser.getUserData().getItem(itemId);
        boolean leftoverState = item == null && gameUser.getCosmeticStateStorage().getState(itemId) != null;
        BEFORE.set(new Before(itemId, item != null, leftoverState, item == null ? null : item.itemMetadata().getSkinTexture()));
    }

    /** LabyMod is done: reloads the texture if the skin changed, or the cosmetic came back to a texture loaded before. */
    public static void after(Cosmetic cosmetic, @Nullable GameUser user) {
        Before before = BEFORE.get();
        BEFORE.remove();
        if (before == null || before.itemId != cosmetic.getItemId() || !(user instanceof DefaultGameUser)) return;
        DefaultGameUser gameUser = (DefaultGameUser) user;
        GameUserItem item = gameUser.getUserData().getItem(before.itemId);
        if (item == null) return; // taken off
        TextureDetails skin = item.itemMetadata().getSkinTexture();
        String reason;
        if (before.worn) {
            if (Objects.equals(before.skin, skin)) return;
            reason = "shows another player's skin";
        } else if (before.leftoverState) {
            reason = "put back on";
        } else {
            return; // a new state: LabyMod loads its texture anyway
        }
        gameUser.getCosmeticStateStorage().markTextureDirty(before.itemId);
        Logs.TEXTURES.info("cosmetic %d (%s): %s (skin %s), reloading its texture", before.itemId, cosmetic.getName(), reason,
                skin == null ? "the wearer's" : skin.getUuid());
    }
}
