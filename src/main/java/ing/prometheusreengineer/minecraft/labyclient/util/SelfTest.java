package ing.prometheusreengineer.minecraft.labyclient.util;

import ing.prometheusreengineer.minecraft.labyclient.Logs;
import net.laby.labyconnect.protocol.packet.model.useritem.UserItemCosmetic;
import net.laby.labyconnect.protocol.packet.model.useritem.UserItemCosmeticOption;
import net.laby.labyconnect.protocol.packet.model.useritem.UserItemEmote;
import net.laby.labyconnect.protocol.packet.server.useritem.PacketServerUserItems;
import net.labymod.api.Laby;
import net.labymod.api.util.ThreadSafe;
import net.labymod.core.labymodnet.CosmeticToggler;
import net.labymod.core.labymodnet.DefaultLabyModNetService;
import net.labymod.core.labymodnet.models.ChangeResponse;
import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.models.UserItems;
import net.labymod.core.main.LabyMod;
import net.labymod.core.main.user.DefaultGameUser;
import net.labymod.core.main.user.DefaultGameUserService;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * CI's check of the patch inside a running LabyMod, started only with {@code -Dprometheus.labyclient.selftest}
 * ({@code write} or {@code read}); a player's game never has it. CI games sign in to nothing, so LabyConnect never sends
 * the player's items: this hands LabyMod the items packet LabyConnect sends an account that owns nothing, through
 * {@link DefaultLabyModNetService#handleUserItemsAsync}, the method LabyConnect's packet reaches. The patch then
 * unlocks the catalog as it does for a player.
 *
 * {@code write} then makes a player's changes through LabyMod's own code: wears the first unlocked cosmetic the way the
 * wardrobe's button does ({@link CosmeticToggler}) and swaps the emote wheel's first two emotes the way the emote
 * screen does ({@code updateEmotes}). {@code read}, the next launch in the same folders, checks the unlock put them back.
 * Each step is a line in labyclient.log for {@code .github/scripts/labymod_check.py}; a failed one is a WARN.
 */
public final class SelfTest {
    public static final String PROPERTY = "prometheus.labyclient.selftest";
    private static final long TIMEOUT_SECONDS = 120;
    private static final long STABLE_MILLIS = 10000;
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
        signedIn(service);
        service.handleUserItemsAsync(new PacketServerUserItems(new UserItemCosmetic[0], new UserItemEmote[0],
                new UserItemCosmeticOption[0]));
        Logs.SELFTEST.info("self test: handed LabyMod the items of an account that owns nothing");
        if (!waitFor(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return Wardrobe.lastItems() != null;
            }
        })) {
            Logs.SELFTEST.warn("self test: the patch never got the items");
            return;
        }
        // The unlock's own render-thread work (LabyMod+, the wheel) runs before anything queued after it.
        onRenderThread(new Callable<Void>() {
            @Override
            public Void call() {
                return null;
            }
        });
        UserItems items = Wardrobe.lastItems();
        Cosmetic cosmetic = firstUnlocked(items);
        final DefaultGameUser user = clientUser();
        if (cosmetic == null || user == null) {
            Logs.SELFTEST.warn("self test: no unlocked cosmetic (%s) or no client user (%s)", cosmetic, user);
            return;
        }
        if ("write".equals(mode)) {
            write(cosmetic, user);
            Saves.flush(); // the check stops the game once this launch is done: the file must have it by then
        } else {
            read(cosmetic, user);
        }
        Logs.SELFTEST.info("self test: %s done", mode);
    }

    private static void write(final Cosmetic cosmetic, final DefaultGameUser user) throws Exception {
        final AtomicReference<ChangeResponse> worn = new AtomicReference<>();
        final CountDownLatch wornReply = new CountDownLatch(1);
        boolean atOnce = onRenderThread(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                CosmeticToggler.apply(cosmetic, true, null);
                CosmeticToggler.request(cosmetic, true, response -> {
                    worn.set(response);
                    wornReply.countDown();
                });
                // LabyMod sends toggles a second late; the patch answers an unlocked cosmetic's before request returns
                Saves.Cosmetic saved = Saves.cosmetic(cosmetic.getItemId());
                return saved != null && saved.enabled;
            }
        });
        boolean wornAnswered = wornReply.await(30, TimeUnit.SECONDS);
        final AtomicReference<ChangeResponse> wheel = new AtomicReference<>();
        List<Integer> order = onRenderThread(new Callable<List<Integer>>() {
            @Override
            public List<Integer> call() {
                List<Integer> emotes = new ArrayList<>(user.getUserData().getEmotes());
                if (emotes.size() < 2) return emotes;
                Collections.swap(emotes, 0, 1);
                user.getUserData().setEmotes(emotes);
                LabyMod.references().labyModNetService().updateEmotes(wheel::set);
                return emotes;
            }
        });
        boolean accepted = atOnce && wornAnswered && CosmeticToggler.isAccepted(worn.get()) && CosmeticToggler.isAccepted(wheel.get());
        if (accepted) {
            Logs.SELFTEST.info("self test: wore cosmetic %d at once and put emote %s first on the wheel, both accepted",
                    cosmetic.getItemId(), order.isEmpty() ? "none" : order.get(0));
        } else {
            Logs.SELFTEST.warn("self test: wearing cosmetic %d (%s, %s) or reordering the wheel (%s) wasn't accepted",
                    cosmetic.getItemId(), atOnce ? "at once" : "not at once", wornAnswered ? worn.get() : "no reply", wheel.get());
        }
    }

    private static void read(Cosmetic cosmetic, final DefaultGameUser user) throws Exception {
        Saves.Cosmetic saved = Saves.cosmetic(cosmetic.getItemId());
        List<Integer> savedWheel = Saves.emoteWheel();
        List<Integer> wheel = onRenderThread(new Callable<List<Integer>>() {
            @Override
            public List<Integer> call() {
                return new ArrayList<>(user.getUserData().getEmotes());
            }
        });
        boolean worn = saved != null && saved.enabled && cosmetic.isEnabled();
        boolean ordered = savedWheel != null && savedWheel.size() >= 2 && wheel.size() >= 2
                && wheel.subList(0, 2).equals(savedWheel.subList(0, 2));
        if (worn && ordered) {
            Logs.SELFTEST.info("self test: saves restored (cosmetic %d worn, emote wheel starts %s)",
                    cosmetic.getItemId(), wheel.subList(0, 2));
        } else {
            Logs.SELFTEST.warn("self test: saves not restored: cosmetic %d worn %s (saved %s), wheel of %d starts %s (saved %s)",
                    cosmetic.getItemId(), cosmetic.isEnabled(), saved == null ? null : saved.enabled, wheel.size(),
                    wheel.size() > 2 ? wheel.subList(0, 2) : wheel, savedWheel == null || savedWheel.size() < 2 ? savedWheel : savedWheel.subList(0, 2));
        }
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

    /** The unlocked cosmetic with the lowest item id: the same one in both launches. */
    static @Nullable Cosmetic firstUnlocked(@Nullable UserItems items) {
        if (items == null) return null;
        Cosmetic first = null;
        for (Cosmetic cosmetic : new ArrayList<>(items.getCosmetics())) {
            if (!Unlock.isLocal(cosmetic.getId())) continue;
            if (first == null || cosmetic.getItemId() < first.getItemId()) first = cosmetic;
        }
        return first;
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
