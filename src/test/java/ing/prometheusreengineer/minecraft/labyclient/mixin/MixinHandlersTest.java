package ing.prometheusreengineer.minecraft.labyclient.mixin;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.client.gui.screen.activity.activities.labymod.child.player.MixinEmotesActivity;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labyconnect.session.MixinDefaultLabyConnectSession;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labymodnet.MixinCosmeticToggler;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labymodnet.MixinDefaultLabyModNetService;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labymodnet.widgetoptions.MixinWidgetOption;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user.MixinDefaultGameUser;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user.shop.item.MixinCosmeticIndexService;
import ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.main.user.shop.item.metadata.util.MixinItemMetadataUtil;
import ing.prometheusreengineer.minecraft.labyclient.util.Saves;
import ing.prometheusreengineer.minecraft.labyclient.util.Unlock;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.labymod.core.labymodnet.data.CosmeticRequestType;
import net.labymod.core.labymodnet.data.EmoteOrderChangeRequestContent;
import net.labymod.core.labymodnet.data.MultipleCosmeticRequestContent;
import net.labymod.core.labymodnet.data.RequestContent;
import net.labymod.core.labymodnet.data.SingleCosmeticRequestContent;
import net.labymod.core.labymodnet.models.UserItems;
import net.labymod.core.labymodnet.models.Cosmetic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every mixin handler, called the way LabyMod would once Mixin has merged it. Changes to owned items must reach
 * LabyConnect and changes to unlocked ones mustn't, and since LabyMod isn't running here, whatever needs it fails: a
 * handler must report that ({@link Problems}), never throw. What they do in a running LabyMod is GameChecks' to check.
 */
class MixinHandlersTest {
    /** A catalog id no other test saves. */
    private static final int ITEM = 990001;

    @BeforeEach
    @AfterEach
    void clearProblems() {
        System.clearProperty("prometheus.problems");
    }

    private static Cosmetic cosmetic(int id) {
        return new Cosmetic(id, ITEM, "cosmetic", new String[] {"rgb"}, new String[] {"ffffff"}, null, true, 0, null);
    }

    private static Cosmetic owned() {
        return cosmetic(5);
    }

    private static Cosmetic unlocked() {
        return cosmetic(Unlock.localId(ITEM));
    }

    // ---- MixinDefaultLabyModNetService

    /** The mixin with the fields it shadows, as LabyMod's service has them. */
    private static final class Service extends MixinDefaultLabyModNetService {
        final Map<Integer, RequestContent> pending = new HashMap<>();
        final AtomicInteger requests = new AtomicInteger(2);

        Service() throws Exception {
            set(this, MixinDefaultLabyModNetService.class, "pendingRequestContent", pending);
            set(this, MixinDefaultLabyModNetService.class, "pendingRequests", requests);
        }

        boolean answers(RequestContent request) throws Exception {
            CallbackInfo ci = info();
            call(this, MixinDefaultLabyModNetService.class, "prometheus$answer", request, ci);
            return ci.isCancelled();
        }
    }

    private static RequestContent options(Cosmetic cosmetic) {
        return new SingleCosmeticRequestContent(cosmetic, "", CosmeticRequestType.MULTI, response -> {});
    }

    private static RequestContent toggle(Cosmetic cosmetic) {
        MultipleCosmeticRequestContent request = new MultipleCosmeticRequestContent(CosmeticRequestType.SWITCH, response -> {});
        request.getModel().add(new MultipleCosmeticRequestContent.BulkModel.BulkEntry(cosmetic, true, response -> {}));
        return request;
    }

    @Test
    void changesToUnlockedCosmeticsAreSavedAndAnsweredUnderANegativeId() throws Exception {
        Service service = new Service();
        RequestContent options = options(unlocked());
        assertTrue(service.answers(options), "never sent to LabyConnect");
        assertEquals(Collections.singletonMap(-3, options), service.pending);
        assertEquals(3, service.requests.get());
        assertArrayEquals(new String[] {"ffffff"}, Saves.cosmetic(ITEM).data());

        assertTrue(service.answers(toggle(unlocked())));
        assertTrue(Saves.cosmetic(ITEM).enabled);
        assertEquals(Collections.emptyList(), Problems.all());
    }

    @Test
    void changesToOwnedCosmeticsGoToLabyConnect() throws Exception {
        Service service = new Service();
        assertFalse(service.answers(options(owned())));
        assertFalse(service.answers(toggle(owned())));
        assertFalse(service.answers(new MultipleCosmeticRequestContent(CosmeticRequestType.SWITCH, response -> {})), "an empty one too");
        assertEquals(Collections.emptyMap(), service.pending);
        assertEquals(2, service.requests.get());
        assertEquals(Collections.emptyList(), Problems.all());
    }

    @Test
    void theServiceHandlersReportWhatTheyCannotDo() throws Exception {
        Service service = new Service();
        assertFalse(service.answers(new EmoteOrderChangeRequestContent(new Int2IntOpenHashMap(), response -> {})), "left to LabyMod");
        call(service, MixinDefaultLabyModNetService.class, "prometheus$unlock", info());
        set(service, MixinDefaultLabyModNetService.class, "userItems", new UserItems(new ArrayList<>(), new ArrayList<>()));
        call(service, MixinDefaultLabyModNetService.class, "prometheus$show", info());
        assertEquals(Arrays.asList("answering a change locally", "unlocking the player's items", "showing the unlocked items"),
                Problems.all());
    }

    // ---- MixinCosmeticToggler and MixinWidgetOption

    @Test
    void ownedCosmeticsAreSentWhenLabyModWouldSendThem() throws Exception {
        CallbackInfo toggled = info();
        call(null, MixinCosmeticToggler.class, "prometheus$toggleNow", owned(), true, (Consumer<Object>) response -> {}, toggled);
        assertFalse(toggled.isCancelled());

        assertFalse(sendsNow(owned(), () -> fail("LabyMod sends it")));
        assertFalse(sendsNow(null, () -> fail("no cosmetic yet")));
        assertEquals(Collections.emptyList(), Problems.all());
    }

    @Test
    void unlockedCosmeticsOptionsAreSentAtOnce() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        assertTrue(sendsNow(unlocked(), sent::incrementAndGet), "LabyMod mustn't send them again");
        assertEquals(1, sent.get());
        assertEquals(Collections.emptyList(), Problems.all());
    }

    private static boolean sendsNow(Cosmetic cosmetic, Runnable send) throws Exception {
        MixinWidgetOption option = new MixinWidgetOption() {};
        set(option, MixinWidgetOption.class, "cosmetic", cosmetic);
        CallbackInfo ci = info();
        call(option, MixinWidgetOption.class, "prometheus$sendNow", send, ci);
        return ci.isCancelled();
    }

    // ---- MixinDefaultLabyConnectSession

    @Test
    void emotesThePatchDidNotUnlockGoToLabyConnect() throws Exception {
        for (short emote : new short[] {4, -1}) {
            CallbackInfo ci = info();
            call(new MixinDefaultLabyConnectSession() {}, MixinDefaultLabyConnectSession.class, "prometheus$playEmote", emote, ci);
            assertFalse(ci.isCancelled());
        }
        assertEquals(Collections.emptyList(), Problems.all());
    }

    // ---- without LabyMod running

    @Test
    void handlersReportWhatTheyCannotDoAndLeaveItToLabyMod() throws Exception {
        CallbackInfo toggled = info();
        call(null, MixinCosmeticToggler.class, "prometheus$toggleNow", unlocked(), true, (Consumer<Object>) response -> {}, toggled);
        assertFalse(toggled.isCancelled());
        CallbackInfo sent = info();
        MixinWidgetOption option = new MixinWidgetOption() {};
        set(option, MixinWidgetOption.class, "cosmetic", unlocked());
        call(option, MixinWidgetOption.class, "prometheus$sendNow", null, sent);
        assertFalse(sent.isCancelled());
        call(new MixinDefaultGameUser() {}, MixinDefaultGameUser.class, "prometheus$reapply", info());
        call(null, MixinItemMetadataUtil.class, "prometheus$beforeUpdate", null, null, true, null, null, info());
        call(null, MixinItemMetadataUtil.class, "prometheus$afterUpdate", null, null, true, null, null, info());
        call(new MixinCosmeticIndexService() {}, MixinCosmeticIndexService.class, "prometheus$refresh", info());
        call(new MixinEmotesActivity() {}, MixinEmotesActivity.class, "prometheus$refresh", info());
        call(new MixinCosmeticIndexService() {}, MixinCosmeticIndexService.class, "prometheus$keepLegacy", (Object) null);
        assertEquals(Arrays.asList("wearing a cosmetic at once", "saving a cosmetic's options at once",
                "putting the unlocked cosmetics back on", "unlocking the cosmetic catalog",
                "unlocking the emote catalog", "keeping the cosmetics labymod no longer lists"), Problems.all());
    }

    // ---- helpers

    private static CallbackInfo info() {
        return new CallbackInfo("test", true);
    }

    private static void set(Object mixin, Class<?> in, String field, Object value) throws Exception {
        Field f = in.getDeclaredField(field);
        f.setAccessible(true);
        f.set(mixin, value);
    }

    private static void call(Object mixin, Class<?> in, String handler, Object... args) throws Exception {
        for (Method method : in.getDeclaredMethods()) {
            if (!method.getName().equals(handler)) continue;
            method.setAccessible(true);
            try {
                method.invoke(mixin, args);
            } catch (InvocationTargetException e) {
                throw new AssertionError(handler + " threw into LabyMod", e.getCause());
            }
            return;
        }
        fail("no handler " + handler);
    }
}
