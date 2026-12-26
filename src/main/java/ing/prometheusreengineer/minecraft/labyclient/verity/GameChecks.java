package ing.prometheusreengineer.minecraft.labyclient.verity;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Saves;
import ing.prometheusreengineer.minecraft.labyclient.util.Unlock;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import ing.prometheusreengineer.verity.api.Verity;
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The patch, checked inside a running LabyMod by <a href="https://github.com/prometheusreengineering/verity">Verity</a>;
 * a no-op in any game Verity didn't launch. The game is signed in to a recorded session of LabyConnect
 * (minecraft-labyclient-data), so LabyMod gets a real account's items the way a player's game does, and the patch
 * unlocks the rest of the catalog.
 * <p>
 * The first launch then does what a player does, through LabyMod's own code: wears cosmetics and takes them off
 * ({@link CosmeticToggler}), picks a variant in the wardrobe's dropdown, picks the player a cosmetic shows, rearranges
 * the emote wheel, and gets a profile push. The second, in the same folders, checks the unlock put it all back. That
 * none of it reached LabyConnect is checked outside the game, from what reached the replay (verity.yml). Emotes only
 * play on a player in a world, which these games never join.
 */
public final class GameChecks {
    private static final long TIMEOUT_SECONDS = 120;
    private static final long STABLE_MILLIS = 10000;
    private static boolean started;

    private GameChecks() {}

    /** Starts the checks once, when Verity launched the game; called when LabyMod's cosmetic catalog has loaded. */
    public static synchronized void start() {
        if (started || !Verity.isActive()) return;
        started = true;
        Thread thread = new Thread(() -> {
            try {
                run(Integer.getInteger("verity.launch", 1));
            } catch (Exception | LinkageError e) {
                Verity.fail("in-game checks", e);
            } finally {
                if (Problems.all().isEmpty()) Verity.pass("no problems reported");
                else Verity.fail("no problems reported", String.join("; ", Problems.all()));
                Saves.flush(); // Verity stops the game once it's told
                Coverage.dump();
                Verity.finish();
            }
        }, "prometheus-verity-checks");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run(int launch) throws Exception {
        if (!reached("LabyMod's emote catalog loaded", () -> !LabyMod.references().emoteService().getEmotes().isEmpty())) return;
        if (!reached("LabyMod signed in to the recorded session", () -> Laby.labyAPI().labyConnect().isAuthenticated())) return;
        if (!reached("LabyConnect sent the player's items", () -> Wardrobe.lastItems() != null)) return;
        if (!settled()) {
            Verity.fail("LabyMod's client user and items settled", "it kept changing for " + TIMEOUT_SECONDS + " seconds");
            return;
        }
        // The unlock's own render-thread work (LabyMod+, the wheel) runs before anything queued after it.
        onRenderThread(() -> null);
        DefaultLabyModNetService service = (DefaultLabyModNetService) LabyMod.references().labyModNetService();
        DefaultGameUser user = clientUser();
        List<CosmeticDetails> catalog = catalog();
        CosmeticDetails variants = withVariants(catalog, service);
        if (user == null || variants == null) {
            Verity.fail("a cosmetic with variants to try", user == null ? "no client user"
                    : "LabyConnect sent the variants of none of the " + catalog.size() + " cosmetics that shows a player");
            return;
        }
        step("every cosmetic unlocked", () -> {
            for (CosmeticDetails details : catalog) if (find(details.getId()) == null) return false;
            return true;
        });
        step("LabyMod+ granted", () -> onRenderThread(() -> user.getUserData().hasLabyModPlus()));
        if (launch == 1) {
            lateCatalog(service, variants.getId());
            write(service, variants, user);
        } else {
            read(variants, user);
        }
    }

    /** Reports a check; one that throws fails with what it threw. */
    private static void step(String name, Callable<Boolean> check) {
        try {
            if (check.call()) Verity.pass(name);
            else Verity.fail(name, "see labyclient.log");
        } catch (Exception | LinkageError e) {
            Verity.fail(name, e);
        }
    }

    /** Waits for something LabyMod does by itself, and reports whether it happened. */
    private static boolean reached(String name, Callable<Boolean> condition) throws Exception {
        boolean reached = waitFor(condition);
        if (reached) Verity.pass(name);
        else Verity.fail(name, "not within " + TIMEOUT_SECONDS + " seconds");
        return reached;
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

    /** The first unlocked cosmetic that shows a player's skin and has a choice of variants, as Thought Cloud does. */
    private static @Nullable CosmeticDetails withVariants(List<CosmeticDetails> catalog, DefaultLabyModNetService service) {
        for (CosmeticDetails details : catalog) {
            List<String> options = Arrays.asList(details.getOptions());
            if (!options.contains("texture") || !options.contains("mojang_uuid") || details.getDefaultData() == null) continue;
            Cosmetic cosmetic = find(details.getId());
            if (cosmetic == null || !Unlock.isLocal(cosmetic.getId())) continue;
            if (Unlock.variants(Collections.singletonList(cosmetic), service.getCosmeticOptions()).shown == 1) return details;
        }
        return null;
    }

    private static int option(CosmeticDetails details, String name) {
        return Arrays.asList(details.getOptions()).indexOf(name);
    }

    /** The catalogs may load after LabyConnect's items: takes two unlocked items away, for the refresh to add again. */
    private static void lateCatalog(DefaultLabyModNetService service, int itemId) throws Exception {
        step("items a catalog loads late are unlocked", () -> onRenderThread(() -> {
            UserItems items = service.getUserItems();
            int emote;
            synchronized (service) {
                items.getCosmetics().removeIf(cosmetic -> cosmetic.getItemId() == itemId);
                emote = items.getEmotes().remove(items.getEmotes().size() - 1).getItemId();
            }
            Wardrobe.refresh("cosmetic catalog");
            return find(itemId) != null && items.getEmotes().stream().filter(added -> added.getItemId() == emote).count() == 1;
        }));
    }

    private static void write(DefaultLabyModNetService service, CosmeticDetails variants, DefaultGameUser user) throws Exception {
        Cosmetic plain = firstUnlocked(Wardrobe.lastItems(), variants.getId());
        Cosmetic cosmetic = find(variants.getId());
        step("wearing a cosmetic", () -> toggle(plain, true, user));
        step("taking a cosmetic off", () -> toggle(plain, false, user));
        step("wearing a cosmetic with variants", () -> toggle(cosmetic, true, user));
        step("wearing a cosmetic again", () -> toggle(cosmetic, false, user) && toggle(cosmetic, true, user));
        step("picking a variant", () -> onRenderThread(() -> {
            String picked = pickVariant(service, cosmetic, variants);
            return picked != null && picked.equals(shownVariant(user, cosmetic)) && isSaved(cosmetic, option(variants, "texture"), picked);
        }));
        String player = Laby.labyAPI().getUniqueId().toString();
        step("picking the player a cosmetic shows", () -> onRenderThread(() -> {
            AtomicReference<ChangeResponse> response = new AtomicReference<>();
            cosmetic.getData()[option(variants, "mojang_uuid")] = player;
            service.updateCosmetic(cosmetic, response::set);
            return CosmeticToggler.isAccepted(response.get()) && isSaved(cosmetic, option(variants, "mojang_uuid"), player);
        }));
        step("rearranging the emote wheel", () -> onRenderThread(() -> {
            AtomicReference<ChangeResponse> response = new AtomicReference<>();
            List<Integer> emotes = new ArrayList<>(user.getUserData().getEmotes());
            Collections.swap(emotes, 0, 1);
            user.getUserData().setEmotes(emotes);
            service.updateEmotes(response::set);
            return CosmeticToggler.isAccepted(response.get()) && emotes.equals(Saves.emoteWheel());
        }));
        if (Unlock.ownedCosmetics(Wardrobe.lastItems().getCosmetics()) > 0 && Unlock.ownedEmotes(Wardrobe.lastItems().getEmotes()) > 0) {
            step("leaving owned items to LabyConnect", () -> onRenderThread(() -> leavesOwnedItems(Wardrobe.lastItems())));
        } else {
            Verity.log("The recorded account owns no cosmetic or no emote, so owned items weren't checked");
        }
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

    /** Picks another variant in the dropdown the wardrobe builds, and returns it; null when there's none. */
    private static @Nullable String pickVariant(DefaultLabyModNetService service, Cosmetic cosmetic, CosmeticDetails details) {
        String current = shown(cosmetic, details);
        for (WidgetOption option : service.widgetOptionService().getOptions(cosmetic, details.getOptionList(), null)) {
            if (!(option instanceof DropdownWidgetOption)) continue;
            AtomicReference<Widget> widget = new AtomicReference<>();
            option.begin(cosmetic, new SendChanges(), "");
            option.create(widget::set);
            if (!(widget.get() instanceof DropdownWidget)) return null;
            @SuppressWarnings("unchecked")
            DropdownWidget<CosmeticOptionEntry> dropdown = (DropdownWidget<CosmeticOptionEntry>) widget.get();
            for (CosmeticOptionEntry entry : dropdown.entries()) {
                if (entry.getData() == null || entry.getData().equals(current)) continue;
                dropdown.setSelected(entry);
                return entry.getData();
            }
        }
        return null;
    }

    /** The variant in the cosmetic's own data. */
    private static String shown(Cosmetic cosmetic, CosmeticDetails details) {
        return cosmetic.getData()[option(details, "texture")];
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
            Emote owned = null;
            for (Emote emote : items.getEmotes()) if (!Unlock.isLocal(emote.getId())) owned = emote;
            return owned != null && find(cosmetic.getItemId()) == cosmetic
                    && !Wardrobe.toggleNow(cosmetic, true, reply -> {})
                    && !Wardrobe.playEmote((short) owned.getItemId())
                    && Wardrobe.playEmote((short) unlocked.getItemId());
        }
        return false;
    }

    /** LabyMod's profile sync replaces what the client wears with the server's, which has nothing unlocked. */
    private static void profilePush(Cosmetic cosmetic, DefaultGameUser user) throws Exception {
        String variant = shownVariant(user, cosmetic);
        List<Integer> before = user.getUserData().getEmotes();
        user.updateUserData(new GameUserData());
        boolean pushed = waitFor(() -> onRenderThread(() -> user.getUserData().getEmotes() != before));
        step("keeping everything through a profile push", () -> pushed && onRenderThread(() ->
                variant != null && variant.equals(shownVariant(user, cosmetic)) && user.getUserData().getEmotes().equals(before)
                        && user.getUserData().hasLabyModPlus()));
    }

    private static void read(CosmeticDetails variants, DefaultGameUser user) throws Exception {
        Cosmetic plain = firstUnlocked(Wardrobe.lastItems(), variants.getId());
        Cosmetic cosmetic = find(variants.getId());
        Saves.Cosmetic worn = Saves.cosmetic(variants.getId());
        step("the worn cosmetic is back, with its variant", () -> worn != null && worn.enabled && cosmetic.isEnabled()
                && waitFor(() -> onRenderThread(() -> worn.data()[option(variants, "texture")].equals(shownVariant(user, cosmetic)))));
        step("the cosmetic taken off stays off", () -> !plain.isEnabled()
                && onRenderThread(() -> !user.getUserData().hasItem(plain.getItemId())));
        List<Integer> saved = Saves.emoteWheel();
        step("the emote wheel's order is back", () -> saved != null && saved.size() >= 2 && onRenderThread(() ->
                new ArrayList<>(user.getUserData().getEmotes().subList(0, 2)).equals(new ArrayList<>(saved.subList(0, 2)))));
    }

    /**
     * Waits until LabyMod's game user service has started, and kept the same client user and items for a while. While
     * LabyMod starts, its services reload and drop the client user for a new one, which has none of what the patch put
     * on the old one until the next profile push. LabyMod also asks for the items again, and has none until they come.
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
        DefaultLabyModNetService service = (DefaultLabyModNetService) LabyMod.references().labyModNetService();
        Object user = clientUser();
        Object items = service.getUserItems();
        long since = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(500);
            Object nowUser = clientUser();
            Object nowItems = service.getUserItems();
            if (nowUser != user || nowItems != items || nowItems == null || service.getCosmeticOptions() == null) {
                user = nowUser;
                items = nowItems;
                since = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - since >= STABLE_MILLIS) {
                return true;
            }
        }
        return false;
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
