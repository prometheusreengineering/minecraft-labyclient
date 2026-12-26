package ing.prometheusreengineer.minecraft.labyclient.util;

import ing.prometheusreengineer.minecraft.labyclient.Logs;
import ing.prometheusreengineer.minecraft.labyclient.MixinAudit;
import ing.prometheusreengineer.minecraft.labyclient.Problems;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import ing.prometheusreengineer.minecraft.labyclient.verity.GameChecks;
import net.labymod.api.Laby;
import net.labymod.api.client.entity.player.ClientPlayer;
import net.labymod.api.user.GameUser;
import net.labymod.api.util.Debounce;
import net.labymod.api.util.ThreadSafe;
import net.labymod.core.labymodnet.DefaultLabyModNetService;
import net.labymod.core.labymodnet.event.LabyModNetRefreshEvent;
import net.labymod.core.labymodnet.data.EmoteOrderChangeRequestContent;
import net.labymod.core.labymodnet.data.MultipleCosmeticRequestContent;
import net.labymod.core.labymodnet.data.RequestContent;
import net.labymod.core.labymodnet.data.SingleCosmeticRequestContent;
import net.labymod.core.labymodnet.models.ChangeResponse;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.models.CosmeticOptions;
import net.labymod.core.labymodnet.models.Emote;
import net.labymod.core.labymodnet.models.UserItems;
import net.labymod.core.main.LabyMod;
import net.labymod.core.main.user.DefaultGameUser;
import net.labymod.core.main.user.DefaultGameUserService;
import net.labymod.core.main.user.group.GroupIdentifier;
import net.labymod.core.main.user.shop.cosmetic.CosmeticDefinition;
import net.labymod.core.main.user.shop.emote.EmoteService;
import net.labymod.core.main.user.shop.emote.animation.EmoteAnimationStorage;
import net.labymod.core.main.user.shop.emote.model.EmoteItem;
import net.labymod.core.main.user.shop.item.CosmeticDetails;
import net.labymod.core.main.user.shop.item.metadata.util.ItemMetadataUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * What the mixins do, against LabyMod's running services. LabyMod keeps the player's items in
 * {@link DefaultLabyModNetService#getUserItems()} (the wardrobe and the emote screens list those) and what the player
 * wears in the client's {@link DefaultGameUser} (what renders); this keeps both complete.
 */
public final class Wardrobe {
    /** LabyMod's item service, from the first time it handled LabyConnect's items. */
    private static volatile @Nullable DefaultLabyModNetService service;
    /**
     * The last items LabyConnect sent, with the unlocked ones. LabyMod empties {@code userItems} while it asks
     * LabyConnect for them again, and a profile push in that window must still find the worn unlocked cosmetics.
     */
    private static volatile @Nullable UserItems lastItems;
    private static boolean checked;
    /** Whether the player's emote now is one the patch started, so stopping it is the patch's to do too. */
    private static volatile boolean playingLocally;

    private Wardrobe() {}

    /**
     * LabyConnect sent the player's items: adds every catalog item they don't have. Called from
     * {@code handleUserItems} right after it stores them, holding the service's lock; LabyMod then sets the
     * cosmetics' default data and puts the worn ones on the client's game user, the unlocked ones included.
     */
    public static void unlock(@NotNull final DefaultLabyModNetService net, @Nullable UserItems items) {
        service = net;
        if (items == null) return;
        if (!checked) {
            checked = true;
            MixinAudit.reportUnapplied();
            LegacyCosmetics.update();
        }
        int cosmetics = items.getCosmetics().size();
        int emotes = items.getEmotes().size();
        List<Cosmetic> addedCosmetics = Unlock.addCosmetics(items.getCosmetics(), cosmeticCatalog());
        List<Emote> addedEmotes = Unlock.addEmotes(items.getEmotes(), emoteCatalog());
        Logs.UNLOCK.info("user items: labyconnect sent %d cosmetics and %d emotes, unlocked %d cosmetics (%d worn) and %d emotes",
                cosmetics, emotes, addedCosmetics.size(), worn(addedCosmetics), addedEmotes.size());
    }

    /**
     * Puts LabyMod+ and the unlocked emotes on the client's user, once {@code handleUserItems} has let go of the
     * service's lock. Never queue render-thread work while holding it: up to 1.12.2, Minecraft holds its queue's lock
     * while it runs the queue, so a task there that takes the service's lock would freeze the game.
     */
    public static void show(@NotNull final DefaultLabyModNetService net, @Nullable UserItems items) {
        if (items == null) return;
        // Queued before LabyMod's own render-thread task for these items, which refreshes the screens.
        final UserItems unlocked = items;
        ThreadSafe.executeOnRenderThread(new Runnable() {
            @Override
            public void run() {
                try {
                    GameUser user = clientUser();
                    if (user instanceof DefaultGameUser) {
                        grantLabyModPlus((DefaultGameUser) user);
                        fillWheel((DefaultGameUser) user, unlocked);
                    }
                } catch (RuntimeException | LinkageError t) {
                    Problems.report("putting the unlocked emotes on the emote wheel", t);
                }
                try {
                    logVariants(net, unlocked);
                } catch (RuntimeException | LinkageError t) {
                    Problems.report("counting the unlocked cosmetics' variants", t);
                }
            }
        });
        lastItems = items; // published complete, its render-thread work queued
    }

    /**
     * A catalog may have loaded more since LabyConnect's items came: adds what it has that they don't, puts the worn
     * ones on the client and the emotes on the wheel. Runs on the render thread: right away when called there (a
     * screen about to build), else queued after whatever LabyMod queued before.
     */
    public static void refresh(@NotNull final String catalog) {
        GameChecks.start();
        Runnable refresh = new Runnable() {
            @Override
            public void run() {
                try {
                    DefaultLabyModNetService net = service;
                    if (net == null) return; // LabyConnect hasn't sent the items yet; unlock() does it then
                    List<Cosmetic> addedCosmetics;
                    List<Emote> addedEmotes;
                    UserItems items;
                    synchronized (net) {
                        items = net.getUserItems();
                        if (items == null) return;
                        addedCosmetics = Unlock.addCosmetics(items.getCosmetics(), cosmeticCatalog());
                        addedEmotes = Unlock.addEmotes(items.getEmotes(), emoteCatalog());
                    }
                    if (addedCosmetics.isEmpty() && addedEmotes.isEmpty()) return;
                    GameUser user = clientUser();
                    for (Cosmetic cosmetic : addedCosmetics) {
                        if (cosmetic.isEnabled()) ItemMetadataUtil.updateGameUser(cosmetic, user, null);
                    }
                    if (user instanceof DefaultGameUser) fillWheel((DefaultGameUser) user, items);
                    Laby.fireEvent(new LabyModNetRefreshEvent()); // open wardrobe and emote screens list them now
                    Logs.UNLOCK.info("%s loaded: unlocked %d more cosmetics (%d worn) and %d more emotes",
                            catalog, addedCosmetics.size(), worn(addedCosmetics), addedEmotes.size());
                    if (!addedCosmetics.isEmpty()) logVariants(net, items);
                } catch (RuntimeException | LinkageError t) {
                    Problems.report("unlocking the " + catalog, t);
                }
            }
        };
        if (ThreadSafe.isRenderThread()) refresh.run();
        else ThreadSafe.executeOnRenderThread(refresh);
    }

    /**
     * LabyMod replaced the client's game data with the server's profile, which has only what the account owns: puts
     * the unlocked cosmetics the player wears back on, and the unlocked emotes on the wheel. Runs right after the data
     * is replaced, before LabyMod prepares it and tells the screens, so they never show the server's version.
     */
    public static void reapply(@NotNull DefaultGameUser user) {
        if (user != clientUser()) return;
        grantLabyModPlus(user);
        UserItems items = lastItems;
        if (items == null) return; // LabyConnect hasn't sent the items yet: nothing unlocked so far
        int worn = 0;
        for (Cosmetic cosmetic : new ArrayList<>(items.getCosmetics())) {
            if (!Unlock.isLocal(cosmetic.getId()) || !cosmetic.isEnabled()) continue;
            ItemMetadataUtil.updateGameUser(cosmetic, user, null);
            worn++;
        }
        fillWheel(user, items);
        Logs.UNLOCK.info("profile: put %d unlocked cosmetics back on, and the emote wheel", worn);
    }

    /**
     * Gives the client LabyMod+ as LabyMod checks it ({@code GameUserData.hasLabyModPlus()}: the emote wheel's pages,
     * the player's own LabyMod+ status), without changing the rank shown. LabyMod's servers enforce the rest of
     * LabyMod+ (world sharing slots, party seats), which this doesn't touch.
     */
    private static void grantLabyModPlus(DefaultGameUser user) {
        List<Integer> ids = new ArrayList<>();
        for (GroupIdentifier group : user.getUserData().getGroups()) ids.add(group == null ? null : group.getIdentifier());
        List<Integer> plus = Unlock.withLabyModPlus(ids);
        if (plus == null) return;
        List<GroupIdentifier> groups = new ArrayList<>();
        for (Integer id : plus) groups.add(id == null ? null : new GroupIdentifier(id));
        user.getUserData().setGroups(groups);
        // the rank shown is the first group, picked when the profile arrived (a profile push picks it again next)
        Integer shown = plus.get(0);
        user.setVisibleGroup(shown == null ? 0 : shown);
        Logs.UNLOCK.info("labymod+: granted (groups %s, rank shown %s)", plus, shown);
    }

    /**
     * The emote wheel is the user's whole emote list (LabyMod shows its first 6, or pages of it with LabyMod+, and a
     * shop button past its end): the saved order, then every emote the player has that it lacks.
     */
    private static void fillWheel(DefaultGameUser user, UserItems items) {
        List<Integer> saved = Saves.emoteWheel();
        List<Integer> current = user.getUserData().getEmotes();
        List<Integer> wheel = Unlock.wheel(saved != null ? saved : current, new ArrayList<>(items.getEmotes()));
        if (!wheel.equals(current)) user.getUserData().setEmotes(wheel);
    }

    /**
     * A change LabyMod is about to send to LabyConnect: when it's for an unlocked cosmetic, saves it instead.
     * LabyMod sends only the first entry of a toggle, so that's the one that decides.
     *
     * The emote wheel's order is always answered here: it holds unlocked emotes LabyConnect doesn't know, and each
     * order LabyConnect gets makes it push the profile back and LabyMod reload every item.
     *
     * @return whether the patch answers it, so it must not reach LabyConnect
     */
    public static boolean answer(@NotNull RequestContent request) {
        if (request instanceof EmoteOrderChangeRequestContent) {
            saveEmoteWheel();
            return true;
        }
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

    /**
     * The wardrobe or the command palette wears or takes off a cosmetic: LabyMod already shows it, and sends it a
     * second later ({@code CosmeticToggler.request}), so that clicks in between merge. An unlocked one is answered
     * here, so it's sent at once instead, on this thread, and {@link #answer} saves it.
     *
     * @return whether it was sent, so LabyMod mustn't send it again
     */
    public static boolean toggleNow(@NotNull Cosmetic cosmetic, boolean enabled, @NotNull final Consumer<ChangeResponse> onResponse) {
        if (!Unlock.isLocal(cosmetic.getId())) return false;
        Debounce.cancel("cosmetic-toggle-debounce" + cosmetic.getId()); // LabyMod's id for it
        LabyMod.references().labyModNetService().toggleCosmetic(cosmetic, enabled, new Consumer<ChangeResponse>() {
            @Override
            public void accept(final ChangeResponse response) {
                Laby.labyAPI().minecraft().executeOnRenderThread(new Runnable() {
                    @Override
                    public void run() {
                        onResponse.accept(response);
                    }
                });
            }
        });
        return true;
    }

    /**
     * A cosmetic's options changed in the wardrobe: LabyMod already shows them, and sends them a second after the last
     * change ({@code WidgetOption.debounce}), so that a slider's moves merge. An unlocked one's are sent at once
     * instead, on this thread, and {@link #answer} saves them.
     *
     * @return whether {@code send} ran, so LabyMod mustn't schedule it
     */
    public static boolean sendOptionsNow(@Nullable Cosmetic cosmetic, @NotNull Runnable send) {
        if (cosmetic == null || !Unlock.isLocal(cosmetic.getId())) return false;
        Debounce.cancel("cosmetic-option-" + cosmetic.getItemId()); // LabyMod's id for it
        send.run();
        return true;
    }

    /** The player rearranged the emote wheel: saves it, unlocked emotes included. */
    static void saveEmoteWheel() {
        GameUser user = clientUser();
        if (!(user instanceof DefaultGameUser)) return;
        List<Integer> wheel = new ArrayList<>(((DefaultGameUser) user).getUserData().getEmotes());
        Saves.setEmoteWheel(wheel);
        Logs.REPLIES.info("emote wheel: %d emotes, saved", wheel.size());
    }

    /**
     * LabyMod is about to send the player's emote to LabyConnect ({@code -1} stops it). An unlocked emote plays here
     * instead, for this player only, and so does stopping it; LabyMod's render loop still ends it on movement.
     *
     * @return whether the patch handled it, so it must not reach LabyConnect
     */
    public static boolean playEmote(short emoteId) {
        if (emoteId == -1) {
            if (!playingLocally) return false;
            playingLocally = false;
            ClientPlayer player = Laby.labyAPI().minecraft().getClientPlayer();
            EmoteAnimationStorage storage = player == null ? null : LabyMod.references().emoteService().getAnimationStorage(player);
            if (storage != null) storage.requestAbort();
            Logs.REPLIES.info("emote: stopped");
            return true;
        }
        if (!isUnlocked(emoteId)) {
            playingLocally = false; // an owned one: LabyConnect plays and stops it
            return false;
        }
        EmoteService emotes = LabyMod.references().emoteService();
        EmoteItem emote = emotes.getEmote(emoteId);
        ClientPlayer player = Laby.labyAPI().minecraft().getClientPlayer();
        if (emote == null || player == null) return true; // nothing to play; LabyConnect would refuse it anyway
        emotes.getOrCreateAnimationStorage(player).playEmote(emote);
        playingLocally = true;
        Logs.REPLIES.info("emote %d (%s): played", emote.getId(), emote.getName());
        return true;
    }

    /** The last items LabyConnect sent, with the unlocked ones; null until it sends them. */
    public static @Nullable UserItems lastItems() {
        return lastItems;
    }

    /** Whether an emote is one the patch unlocked (and LabyConnect would refuse to play). */
    public static boolean isUnlocked(int emoteItemId) {
        UserItems items = lastItems;
        return items != null && !Unlock.owns(items.getEmotes(), emoteItemId);
    }

    /**
     * Logs how many unlocked cosmetics LabyConnect sent the variants of: they come from it only, so the wardrobe has no
     * variant dropdown for the rest. Never call it from {@link #unlock} itself: LabyMod stores the lists after the
     * items, before it lets go of the service's lock.
     */
    private static void logVariants(DefaultLabyModNetService net, UserItems items) {
        CosmeticOptions lists;
        synchronized (net) {
            if (net.getUserItems() != items) return; // asked for again since: the next items log theirs
            lists = net.getCosmeticOptions();
        }
        if (lists == null) return;
        Unlock.Variants variants = Unlock.variants(new ArrayList<>(items.getCosmetics()), lists);
        Logs.UNLOCK.info("variants: labyconnect sent %d option lists, for %d of the %d unlocked cosmetics with a variant option (%d with a choice)",
                lists.getMap().size(), variants.listed, variants.cosmetics, variants.shown);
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
            catalog.add(new Unlock.CatalogCosmetic(entry.getIntKey(), details.getName(),
                    Unlock.optionNames(details.getOptions(), details.getOptionList()),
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
