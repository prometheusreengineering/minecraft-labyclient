package ing.prometheusreengineer.minecraft.labyclient.util;

import ing.prometheusreengineer.minecraft.labyclient.Logs;
import ing.prometheusreengineer.minecraft.labyclient.Problems;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.labymod.api.user.GameUser;
import net.labymod.api.util.ThreadSafe;
import net.labymod.core.labymodnet.DefaultLabyModNetService;
import net.labymod.core.labymodnet.data.MultipleCosmeticRequestContent;
import net.labymod.core.labymodnet.data.RequestContent;
import net.labymod.core.labymodnet.data.SingleCosmeticRequestContent;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.models.Emote;
import net.labymod.core.labymodnet.models.UserItems;
import net.labymod.core.main.LabyMod;
import net.labymod.core.main.user.DefaultGameUser;
import net.labymod.core.main.user.DefaultGameUserService;
import net.labymod.core.main.user.shop.cosmetic.CosmeticDefinition;
import net.labymod.core.main.user.shop.emote.model.EmoteItem;
import net.labymod.core.main.user.shop.item.CosmeticDetails;
import net.labymod.core.main.user.shop.item.metadata.util.ItemMetadataUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * What the mixins do, against LabyMod's running services. LabyMod keeps the player's items in
 * {@link DefaultLabyModNetService#getUserItems()} (the wardrobe and the emote screens list those) and what the player
 * wears in the client's {@link DefaultGameUser} (what renders); this keeps both complete.
 */
public final class Wardrobe {
    /** LabyMod's item service, from the first time it handled LabyConnect's items. */
    private static volatile @Nullable DefaultLabyModNetService service;

    private Wardrobe() {}

    /**
     * LabyConnect sent the player's items: adds every catalog item they don't have. Called from
     * {@code handleUserItems} right after it stores them, holding the service's lock; LabyMod then sets the
     * cosmetics' default data and puts the worn ones on the client's game user, the unlocked ones included.
     */
    public static void unlock(@NotNull DefaultLabyModNetService net, @Nullable UserItems items) {
        service = net;
        if (items == null) return;
        int cosmetics = items.getCosmetics().size();
        int emotes = items.getEmotes().size();
        List<Cosmetic> addedCosmetics = Unlock.addCosmetics(items.getCosmetics(), cosmeticCatalog());
        List<Emote> addedEmotes = Unlock.addEmotes(items.getEmotes(), emoteCatalog());
        Logs.UNLOCK.info("user items: labyconnect sent %d cosmetics and %d emotes, unlocked %d cosmetics (%d worn) and %d emotes",
                cosmetics, emotes, addedCosmetics.size(), worn(addedCosmetics), addedEmotes.size());
    }

    /**
     * A catalog finished loading, perhaps after LabyConnect's items came: adds what it has that they don't, and puts
     * the worn ones on the client. Runs on the render thread, after whatever LabyMod queued there before.
     */
    public static void refresh(@NotNull final String catalog) {
        ThreadSafe.executeOnRenderThread(new Runnable() {
            @Override
            public void run() {
                try {
                    DefaultLabyModNetService net = service;
                    if (net == null) return; // LabyConnect hasn't sent the items yet; unlock() does it then
                    List<Cosmetic> addedCosmetics;
                    List<Emote> addedEmotes;
                    synchronized (net) {
                        UserItems items = net.getUserItems();
                        if (items == null) return;
                        addedCosmetics = Unlock.addCosmetics(items.getCosmetics(), cosmeticCatalog());
                        addedEmotes = Unlock.addEmotes(items.getEmotes(), emoteCatalog());
                    }
                    if (addedCosmetics.isEmpty() && addedEmotes.isEmpty()) return;
                    GameUser user = clientUser();
                    for (Cosmetic cosmetic : addedCosmetics) {
                        if (cosmetic.isEnabled()) ItemMetadataUtil.updateGameUser(cosmetic, user, null);
                    }
                    Logs.UNLOCK.info("%s loaded: unlocked %d more cosmetics (%d worn) and %d more emotes",
                            catalog, addedCosmetics.size(), worn(addedCosmetics), addedEmotes.size());
                } catch (RuntimeException | LinkageError t) {
                    Problems.report("unlocking the " + catalog, t);
                }
            }
        });
    }

    /**
     * LabyMod replaced the client's game data with the server's profile, which has only what the account owns: puts
     * the unlocked cosmetics the player wears back on, and the saved emote wheel.
     */
    public static void reapply(@NotNull DefaultGameUser user) {
        if (user != clientUser()) return;
        int worn = 0;
        DefaultLabyModNetService net = service;
        UserItems items = net == null ? null : net.getUserItems();
        if (items != null) {
            for (Cosmetic cosmetic : new ArrayList<>(items.getCosmetics())) {
                if (!Unlock.isLocal(cosmetic.getId()) || !cosmetic.isEnabled()) continue;
                ItemMetadataUtil.updateGameUser(cosmetic, user, null);
                worn++;
            }
        }
        List<Integer> wheel = Saves.emoteWheel();
        if (wheel != null) user.getUserData().setEmotes(new ArrayList<>(wheel));
        if (worn > 0 || wheel != null) {
            Logs.UNLOCK.info("profile: put %d unlocked cosmetics back on%s", worn, wheel == null ? "" : ", and the saved emote wheel");
        }
    }

    /**
     * A cosmetic change LabyMod is about to send to LabyConnect: when it's for an unlocked cosmetic, saves it instead.
     * LabyMod sends only the first entry of a toggle, so that's the one that decides.
     *
     * @return whether the patch answers it (it's for an unlocked cosmetic), so it must not reach LabyConnect
     */
    public static boolean answer(@NotNull RequestContent request) {
        if (request instanceof MultipleCosmeticRequestContent) {
            List<MultipleCosmeticRequestContent.BulkModel.BulkEntry> entries = ((MultipleCosmeticRequestContent) request).getModel().getItems();
            if (entries.isEmpty() || !Unlock.isLocal(entries.get(0).getCosmetic().getId())) return false;
            for (MultipleCosmeticRequestContent.BulkModel.BulkEntry entry : entries) {
                Cosmetic cosmetic = entry.getCosmetic();
                if (!Unlock.isLocal(cosmetic.getId())) continue;
                Saves.setEnabled(cosmetic.getItemId(), cosmetic.isEnabled());
                Logs.REPLIES.info("cosmetic %d (%s): %s, saved", cosmetic.getItemId(), cosmetic.getName(), cosmetic.isEnabled() ? "worn" : "taken off");
            }
            return true;
        }
        if (request instanceof SingleCosmeticRequestContent) {
            Cosmetic cosmetic = ((SingleCosmeticRequestContent) request).getCosmetic();
            if (!Unlock.isLocal(cosmetic.getId())) return false;
            Saves.setData(cosmetic.getItemId(), cosmetic.getData());
            Logs.REPLIES.info("cosmetic %d (%s): options changed, saved", cosmetic.getItemId(), cosmetic.getName());
            return true;
        }
        return false;
    }

    /** The player rearranged the emote wheel: saves it, unlocked emotes included. */
    public static void saveEmoteWheel() {
        GameUser user = clientUser();
        if (!(user instanceof DefaultGameUser)) return;
        List<Integer> wheel = new ArrayList<>(((DefaultGameUser) user).getUserData().getEmotes());
        Saves.setEmoteWheel(wheel);
        Logs.REPLIES.info("emote wheel: %d emotes, saved", wheel.size());
    }

    /**
     * The emote order LabyMod sends to LabyConnect, without the unlocked emotes (LabyConnect doesn't know them).
     * The entries are labylib's {@code UserItems.EmoteOrder} records, read by their {@code emoteId()} accessor.
     */
    public static @NotNull List<Object> ownedOrder(@NotNull List<?> order) {
        List<Object> owned = new ArrayList<>();
        for (Object entry : order) {
            try {
                Method emoteId = entry.getClass().getMethod("emoteId");
                if (Unlock.isLocal((Integer) emoteId.invoke(entry))) continue;
            } catch (Exception e) {
                Problems.report("reading an emote order entry", e);
            }
            owned.add(entry);
        }
        return owned;
    }

    /** Whether an emote is one the patch unlocked (and LabyConnect would refuse to play). */
    public static boolean isUnlocked(int emoteItemId) {
        DefaultLabyModNetService net = service;
        UserItems items = net == null ? null : net.getUserItems();
        return items != null && !Unlock.owns(items.getEmotes(), emoteItemId);
    }

    private static int worn(List<Cosmetic> cosmetics) {
        int worn = 0;
        for (Cosmetic cosmetic : cosmetics) if (cosmetic.isEnabled()) worn++;
        return worn;
    }

    private static @Nullable GameUser clientUser() {
        return LabyMod.references().gameUserService().clientGameUser();
    }

    private static List<Unlock.CatalogCosmetic> cosmeticCatalog() {
        DefaultGameUserService users = (DefaultGameUserService) LabyMod.references().gameUserService();
        List<Unlock.CatalogCosmetic> catalog = new ArrayList<>();
        for (Int2ObjectMap.Entry<CosmeticDefinition> entry : users.cosmeticIndexService().getDefinitions().int2ObjectEntrySet()) {
            CosmeticDetails details = entry.getValue().details();
            catalog.add(new Unlock.CatalogCosmetic(entry.getIntKey(), details.getName(), details.getOptions(),
                    details.getDefaultData(), details.getCategory(), details.isDraft()));
        }
        return catalog;
    }

    private static List<Unlock.CatalogEmote> emoteCatalog() {
        List<Unlock.CatalogEmote> catalog = new ArrayList<>();
        for (EmoteItem emote : new ArrayList<>(LabyMod.references().emoteService().getEmotes().values())) {
            catalog.add(new Unlock.CatalogEmote(emote.getId(), emote.getName(), emote.isDraft()));
        }
        return catalog;
    }
}
