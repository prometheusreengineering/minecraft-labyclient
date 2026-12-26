package ing.prometheusreengineer.minecraft.labyclient.util;

import ing.prometheusreengineer.minecraft.labyclient.Logs;
import net.laby.labyconnect.protocol.packet.model.useritem.UserItemCosmetic;
import net.laby.labyconnect.protocol.packet.model.useritem.UserItemCosmeticOption;
import net.laby.labyconnect.protocol.packet.model.useritem.UserItemEmote;
import net.laby.labyconnect.protocol.packet.server.useritem.PacketServerUserItems;
import net.labymod.api.Laby;
import net.labymod.api.client.gui.screen.widget.Widget;
import net.labymod.api.client.gui.screen.widget.action.Switchable;
import net.labymod.api.client.gui.screen.widget.widgets.input.dropdown.DropdownWidget;
import net.labymod.api.util.ThreadSafe;
import net.labymod.core.client.gui.screen.activity.activities.labymod.child.player.widgets.cosmetics.CosmeticSettingsWidget;
import net.labymod.core.labymodnet.CosmeticToggler;
import net.labymod.core.labymodnet.DefaultLabyModNetService;
import net.labymod.core.labymodnet.models.ChangeResponse;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.models.CosmeticOptionEntry;
import net.labymod.core.labymodnet.models.Emote;
import net.labymod.core.labymodnet.models.UserItems;
import net.labymod.core.labymodnet.widgetoptions.WidgetOption;
import net.labymod.core.labymodnet.widgetoptions.types.DropdownWidgetOption;
import net.labymod.core.main.LabyMod;
import net.labymod.core.main.user.DefaultGameUser;
import net.labymod.core.main.user.DefaultGameUserService;
import net.labymod.core.main.user.GameUserData;
import net.labymod.core.main.user.GameUserItem;
import net.labymod.core.main.user.shop.cosmetic.CosmeticDefinition;
import net.labymod.core.main.user.shop.item.CosmeticDetails;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * CI's check of the patch inside a running LabyMod, started only with {@code -Dprometheus.labyclient.selftest}
 * ({@code write} or {@code read}); a player's game never has it. CI games sign in to nothing, so LabyConnect never sends
 * the player's items: this hands LabyMod the items packet of an account that owns one cosmetic and one emote, through
 * {@link DefaultLabyModNetService#handleUserItemsAsync}, the method LabyConnect's packet reaches. The patch then
 * unlocks the rest of the catalog as it does for a player.
 * <p>
 * {@code write} then does what a player does, through LabyMod's own code: wears cosmetics and takes them off
 * ({@link CosmeticToggler}), picks a variant in the wardrobe's dropdown, picks the player a cosmetic shows, rearranges
 * the emote wheel, and gets a profile push. {@code read}, the next launch in the same folders, checks the unlock put
 * it all back. Each step is a line in labyclient.log for {@code .github/scripts/labymod_check.py}; a failed one is a
 * WARN. Emotes only play on a player in a world, which these games never join.
 */
public final class SelfTest {
    public static final String PROPERTY = "prometheus.labyclient.selftest";
    private static final long TIMEOUT_SECONDS = 120;
    private static final long STABLE_MILLIS = 10000;
    /** The variant picked in the dropdown, next to the cosmetic's default one. Made up, so its texture never loads. */
    private static final String VARIANT = "00000000-0000-4000-8000-000000000001";
    private static boolean started;

    private SelfTest() {}

    /** Starts the self test once, when CI asked for it; called when LabyMod's cosmetic catalog has loaded. */
    public static synchronized void start() {
        final String mode = System.getProperty(PROPERTY);
        if (started || mode == null) return;
        started = true;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    test(mode);
                } catch (Exception | LinkageError e) {
                    Logs.SELFTEST.warn("self test: failed", e);
                }
            }
        }, "Prometheus - Self Test");
        thread.setDaemon(true);
        thread.start();
    }

    private static void test(String mode) throws Exception {
        if (!waitFor(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return !LabyMod.references().emoteService().getEmotes().isEmpty();
            }
        })) {
            Logs.SELFTEST.warn("self test: LabyMod's emote catalog never loaded");
            return;
        }
        if (!settled()) {
            Logs.SELFTEST.warn("self test: LabyMod's client user never settled");
            return;
        }
        DefaultLabyModNetService service = (DefaultLabyModNetService) LabyMod.references().labyModNetService();
        List<CosmeticDetails> catalog = catalog();
        CosmeticDetails variants = withVariants(catalog);
        if (variants == null) {
            Logs.SELFTEST.warn("self test: no cosmetic of the %d in the catalog has variants and shows a player", catalog.size());
            return;
        }
        signedIn(service);
        service.handleUserItemsAsync(account(catalog.get(0), variants));
        Logs.SELFTEST.info("self test: handed LabyMod the items of an account that owns one cosmetic and one emote");
        if (!waitFor(() -> Wardrobe.lastItems() != null)) {
            Logs.SELFTEST.warn("self test: the patch never got the items");
            return;
        }
        // The unlock's own render-thread work (LabyMod+, the wheel) runs before anything queued after it.
        onRenderThread(() -> null);
        DefaultGameUser user = clientUser();
        if (user == null) {
            Logs.SELFTEST.warn("self test: no client user");
            return;
        }
        if ("write".equals(mode)) {
            lateCatalog(service, variants.getId());
            write(service, variants, user);
            Saves.flush(); // the check stops the game once this launch is done: the file must have it by then
        } else {
            read(variants, user);
        }
        Logs.SELFTEST.info("self test: %s done", mode);
    }

    /** Logs a step for labymod_check.py. */
    private static void step(String name, boolean passed) {
        if (passed) Logs.SELFTEST.info("self test: passed: %s", name);
        else Logs.SELFTEST.warn("self test: failed: %s", name);
    }

    /** LabyMod's published cosmetics, by id. */
    private static List<CosmeticDetails> catalog() {
        List<CosmeticDetails> catalog = new ArrayList<>();
        DefaultGameUserService users = (DefaultGameUserService) LabyMod.references().gameUserService();
        for (CosmeticDefinition definition : users.cosmeticIndexService().getDefinitions().values()) {
            if (!definition.details().isDraft()) catalog.add(definition.details());
        }
        catalog.sort((a, b) -> Integer.compare(a.getId(), b.getId()));
        return catalog;
    }

    /** The first cosmetic with variants that also shows a player's skin, as Thought Cloud does; never the owned one. */
    private static @Nullable CosmeticDetails withVariants(List<CosmeticDetails> catalog) {
        for (CosmeticDetails details : catalog.subList(Math.min(1, catalog.size()), catalog.size())) {
            List<String> options = Arrays.asList(details.getOptions());
            if (options.contains("texture") && options.contains("mojang_uuid") && details.getDefaultData() != null) return details;
        }
        return null;
    }

    /** What LabyConnect sends an account with one cosmetic and one emote, and the variants of another cosmetic. */
    private static PacketServerUserItems account(CosmeticDetails owned, CosmeticDetails variants) {
        String[] data = owned.getDefaultData() == null ? new String[0] : owned.getDefaultData().clone();
        int emote = Collections.min(LabyMod.references().emoteService().getEmotes().keySet());
        String key = variants.getId() + "_texture";
        return new PacketServerUserItems(
                new UserItemCosmetic[] {new UserItemCosmetic(1, owned.getId(), owned.getName(), owned.getOptions(), data, false, 0, owned.getCategory(), null)},
                new UserItemEmote[] {new UserItemEmote(1, emote, "owned", 0, false)},
                new UserItemCosmeticOption[] {
                        new UserItemCosmeticOption(key, "default", variants.getDefaultData()[option(variants, "texture")]),
                        new UserItemCosmeticOption(key, "picked", VARIANT)});
    }

    private static int option(CosmeticDetails details, String name) {
        return Arrays.asList(details.getOptions()).indexOf(name);
    }

    /** The catalogs may load after LabyConnect's items: takes two unlocked items away, for the refresh to add again. */
    private static void lateCatalog(DefaultLabyModNetService service, int itemId) throws Exception {
        step("items a catalog loads late are unlocked", onRenderThread(() -> {
            UserItems items = service.getUserItems();
            int emotes = items.getEmotes().size();
            synchronized (service) {
                items.getCosmetics().removeIf(cosmetic -> cosmetic.getItemId() == itemId);
                items.getEmotes().remove(emotes - 1);
            }
            Wardrobe.refresh("cosmetic catalog");
            return find(itemId) != null && items.getEmotes().size() == emotes;
        }));
    }

    private static void write(DefaultLabyModNetService service, CosmeticDetails variants, DefaultGameUser user) throws Exception {
        Cosmetic plain = firstUnlocked(Wardrobe.lastItems(), variants.getId());
        Cosmetic cosmetic = find(variants.getId());
        step("wearing a cosmetic", toggle(plain, true, user));
        step("taking a cosmetic off", toggle(plain, false, user));
        step("wearing a cosmetic with variants", toggle(cosmetic, true, user));
        step("wearing a cosmetic again", toggle(cosmetic, false, user) && toggle(cosmetic, true, user));
        step("picking a variant", onRenderThread(() -> pickVariant(service, cosmetic, variants)
                && VARIANT.equals(shownVariant(user, cosmetic)) && isSaved(cosmetic, option(variants, "texture"), VARIANT)));
        String player = Laby.labyAPI().getUniqueId().toString();
        step("picking the player a cosmetic shows", onRenderThread(() -> {
            AtomicReference<ChangeResponse> response = new AtomicReference<>();
            cosmetic.getData()[option(variants, "mojang_uuid")] = player;
            service.updateCosmetic(cosmetic, response::set);
            return CosmeticToggler.isAccepted(response.get()) && isSaved(cosmetic, option(variants, "mojang_uuid"), player);
        }));
        step("rearranging the emote wheel", onRenderThread(() -> {
            AtomicReference<ChangeResponse> response = new AtomicReference<>();
            List<Integer> emotes = new ArrayList<>(user.getUserData().getEmotes());
            Collections.swap(emotes, 0, 1);
            user.getUserData().setEmotes(emotes);
            service.updateEmotes(response::set);
            return CosmeticToggler.isAccepted(response.get()) && emotes.equals(Saves.emoteWheel());
        }));
        step("leaving owned items to LabyConnect", onRenderThread(() -> leavesOwnedItems(Wardrobe.lastItems())));
        profilePush(cosmetic, user);
    }

    /** Wears a cosmetic or takes it off as the wardrobe's button does: saved at once, accepted, and shown. */
    private static boolean toggle(Cosmetic cosmetic, boolean enabled, DefaultGameUser user) throws Exception {
        AtomicReference<ChangeResponse> response = new AtomicReference<>();
        CountDownLatch replied = new CountDownLatch(1);
        boolean atOnce = onRenderThread(() -> {
            CosmeticToggler.apply(cosmetic, enabled, null);
            CosmeticToggler.request(cosmetic, enabled, reply -> {
                response.set(reply);
                replied.countDown();
            });
            // LabyMod sends toggles a second late; the patch answers an unlocked cosmetic's before request returns
            Saves.Cosmetic saved = Saves.cosmetic(cosmetic.getItemId());
            return saved != null && saved.enabled == enabled;
        });
        return replied.await(30, TimeUnit.SECONDS) && atOnce && CosmeticToggler.isAccepted(response.get())
                && onRenderThread(() -> user.getUserData().hasItem(cosmetic.getItemId())) == enabled;
    }

    /** Picks the second entry of the variant dropdown the wardrobe builds; false when it has none. */
    private static boolean pickVariant(DefaultLabyModNetService service, Cosmetic cosmetic, CosmeticDetails details) {
        for (WidgetOption option : service.widgetOptionService().getOptions(cosmetic, details.getOptionList(), null)) {
            if (!(option instanceof DropdownWidgetOption)) continue;
            AtomicReference<Widget> widget = new AtomicReference<>();
            option.begin(cosmetic, new SendChanges(), "");
            option.create(widget::set);
            if (!(widget.get() instanceof DropdownWidget)) return false;
            @SuppressWarnings("unchecked")
            DropdownWidget<CosmeticOptionEntry> dropdown = (DropdownWidget<CosmeticOptionEntry>) widget.get();
            dropdown.setSelected(dropdown.entries().get(1));
            return true;
        }
        return false;
    }

    /** The wardrobe's listener, as far as the options need it: their changes are sent. */
    private static final class SendChanges implements CosmeticSettingsWidget.CosmeticSettingsListener {
        @Override
        public void onOpenSettings(CosmeticSettingsWidget widget) {}

        @Override
        public void onCloseSettings(CosmeticSettingsWidget widget) {}

        @Override
        public @Nullable Switchable onSwitch() {
            return null;
        }

        @Override
        public void onDataUpdate(Cosmetic cosmetic) {}

        @Override
        public boolean shouldSendRemoteRequest() {
            return true;
        }
    }

    /** The variant the client's worn cosmetic renders with. */
    private static @Nullable String shownVariant(DefaultGameUser user, Cosmetic cosmetic) {
        GameUserItem item = user.getUserData().getItem(cosmetic.getItemId());
        return item == null ? null : String.valueOf(item.itemMetadata().getCosmeticTexture().getUuid());
    }

    private static boolean isSaved(Cosmetic cosmetic, int option, String value) {
        Saves.Cosmetic saved = Saves.cosmetic(cosmetic.getItemId());
        return saved != null && saved.data() != null && value.equals(saved.data()[option]);
    }

    /** Owned items stay LabyConnect's: listed once, and neither their toggles nor their emotes are answered here. */
    private static boolean leavesOwnedItems(UserItems items) {
        Emote unlocked = items.getEmotes().get(items.getEmotes().size() - 1);
        for (Cosmetic cosmetic : items.getCosmetics()) {
            if (Unlock.isLocal(cosmetic.getId())) continue;
            return Unlock.ownedCosmetics(items.getCosmetics()) == 1 && find(cosmetic.getItemId()) == cosmetic
                    && !Wardrobe.toggleNow(cosmetic, true, reply -> {})
                    && !Wardrobe.playEmote((short) items.getEmotes().get(0).getItemId())
                    && Wardrobe.playEmote((short) unlocked.getItemId());
        }
        return false;
    }

    /** LabyMod's profile sync replaces what the client wears with the server's, which has nothing unlocked. */
    private static void profilePush(Cosmetic cosmetic, DefaultGameUser user) throws Exception {
        List<Integer> before = user.getUserData().getEmotes();
        user.updateUserData(new GameUserData());
        boolean pushed = waitFor(() -> onRenderThread(() -> user.getUserData().getEmotes() != before));
        step("keeping everything through a profile push", pushed && onRenderThread(() ->
                VARIANT.equals(shownVariant(user, cosmetic)) && user.getUserData().getEmotes().equals(before)
                        && user.getUserData().hasLabyModPlus()));
    }

    private static void read(CosmeticDetails variants, DefaultGameUser user) throws Exception {
        Cosmetic plain = firstUnlocked(Wardrobe.lastItems(), variants.getId());
        Cosmetic cosmetic = find(variants.getId());
        step("the worn cosmetic is back, with its variant", cosmetic.isEnabled()
                && waitFor(() -> onRenderThread(() -> VARIANT.equals(shownVariant(user, cosmetic)))));
        step("the cosmetic taken off stays off", !plain.isEnabled()
                && onRenderThread(() -> !user.getUserData().hasItem(plain.getItemId())));
        List<Integer> saved = Saves.emoteWheel();
        step("the emote wheel's order is back", saved != null && saved.size() >= 2 && onRenderThread(() ->
                new ArrayList<>(user.getUserData().getEmotes().subList(0, 2)).equals(new ArrayList<>(saved.subList(0, 2)))));
    }

    /**
     * Waits until LabyMod's game user service has started and kept the same client user for a while. While LabyMod
     * starts, its services reload and drop the client user for a new one, which has none of what the patch put on the
     * old one until a profile push (CI's made-up account never gets one); a player's items come long after that.
     */
    private static boolean settled() throws Exception {
        final DefaultGameUserService users = (DefaultGameUserService) LabyMod.references().gameUserService();
        if (!waitFor(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return users.isCompleted();
            }
        })) return false;
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        Object user = clientUser();
        long since = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(500);
            Object now = clientUser();
            if (now != user) {
                user = now;
                since = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - since >= STABLE_MILLIS) {
                return true;
            }
        }
        return false;
    }

    /**
     * What LabyConnect's sign-in sets before it asks for the items ({@code initialize}): the player's id, which
     * LabyMod's reply handling looks the player up by. CI games sign in to nothing, so it would stay null.
     */
    private static void signedIn(DefaultLabyModNetService service) throws ReflectiveOperationException {
        Field id = DefaultLabyModNetService.class.getDeclaredField("userUniqueId");
        id.setAccessible(true);
        if (id.get(service) == null) id.set(service, Laby.labyAPI().getUniqueId());
    }

    /** The unlocked cosmetic with the lowest item id but {@code except}: the same one in both launches. */
    private static Cosmetic firstUnlocked(UserItems items, int except) {
        Cosmetic first = null;
        for (Cosmetic cosmetic : items.getCosmetics()) {
            if (!Unlock.isLocal(cosmetic.getId()) || cosmetic.getItemId() == except) continue;
            if (first == null || cosmetic.getItemId() < first.getItemId()) first = cosmetic;
        }
        return first;
    }

    /** The player's item for a catalog cosmetic; null when there's none, or more than one. */
    private static @Nullable Cosmetic find(int itemId) {
        Cosmetic found = null;
        for (Cosmetic cosmetic : Wardrobe.lastItems().getCosmetics()) {
            if (cosmetic.getItemId() != itemId) continue;
            if (found != null) return null;
            found = cosmetic;
        }
        return found;
    }

    private static @Nullable DefaultGameUser clientUser() {
        Object user = ((DefaultGameUserService) LabyMod.references().gameUserService()).clientGameUser();
        return user instanceof DefaultGameUser ? (DefaultGameUser) user : null;
    }

    private static boolean waitFor(Callable<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (System.currentTimeMillis() < deadline) {
            if (condition.call()) return true;
            Thread.sleep(250);
        }
        return false;
    }

    private static <T> T onRenderThread(final Callable<T> task) throws Exception {
        final AtomicReference<T> result = new AtomicReference<>();
        final AtomicReference<Exception> failure = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(1);
        ThreadSafe.executeOnRenderThread(new Runnable() {
            @Override
            public void run() {
                try {
                    result.set(task.call());
                } catch (Exception e) {
                    failure.set(e);
                } finally {
                    done.countDown();
                }
            }
        });
        if (!done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("the render thread never ran it");
        if (failure.get() != null) throw failure.get();
        return result.get();
    }
}
