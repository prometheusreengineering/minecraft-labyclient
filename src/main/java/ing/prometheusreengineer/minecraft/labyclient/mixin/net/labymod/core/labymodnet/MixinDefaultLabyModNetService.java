package ing.prometheusreengineer.minecraft.labyclient.mixin.net.labymod.core.labymodnet;

import ing.prometheusreengineer.minecraft.labyclient.Problems;
import ing.prometheusreengineer.minecraft.labyclient.util.Unlock;
import ing.prometheusreengineer.minecraft.labyclient.util.Wardrobe;
import net.labymod.core.labymodnet.DefaultLabyModNetService;
import net.labymod.core.labymodnet.data.RequestContent;
import net.labymod.core.labymodnet.models.ChangeResponse;
import net.labymod.core.labymodnet.models.UserItems;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * LabyMod's item service: what LabyConnect says the player owns, and the changes it sends back.
 * <p>
 * The patch adds every catalog item to what LabyConnect sent, and answers the changes to those itself, as LabyConnect
 * would refuse them, and the emote wheel's order; other changes to the account's own items still go to LabyConnect.
 */
@Mixin(value = DefaultLabyModNetService.class, remap = false)
public abstract class MixinDefaultLabyModNetService {
    @Shadow
    private UserItems userItems;

    @Shadow
    @Final
    private Map<Integer, RequestContent> pendingRequestContent;

    @Shadow
    @Final
    private AtomicInteger pendingRequests;

    @Shadow
    private void consumePacketResponse(int requestId, ChangeResponse response) {}

    /** Right after LabyMod stores LabyConnect's items, still holding the service's lock. */
    @Inject(method = "handleUserItems", at = @At(value = "FIELD", opcode = 181 /* PUTFIELD */,
            target = "Lnet/labymod/core/labymodnet/DefaultLabyModNetService;userItems:Lnet/labymod/core/labymodnet/models/UserItems;",
            shift = At.Shift.AFTER))
    private void prometheus$unlock(CallbackInfo ci) {
        try {
            Wardrobe.unlock((DefaultLabyModNetService) (Object) this, userItems);
        } catch (RuntimeException | LinkageError t) {
            Problems.report("unlocking the player's items", t);
        }
    }

    /** The items are in, and the lock is released: before LabyMod queues its own render-thread work for them. */
    @Inject(method = "handleUserItems", at = @At(value = "INVOKE", ordinal = 1 /* 0 is for LabyConnect's errors */,
            target = "Lnet/labymod/api/util/ThreadSafe;executeOnRenderThread(Ljava/lang/Runnable;)V"))
    private void prometheus$show(CallbackInfo ci) {
        try {
            Wardrobe.show((DefaultLabyModNetService) (Object) this, userItems);
        } catch (RuntimeException | LinkageError t) {
            Problems.report("showing the unlocked items", t);
        }
    }

    /**
     * A change to an unlocked item, or to the emote wheel's order, is saved and answered as LabyConnect answers a
     * successful one, through LabyMod's own response handling, which applies it to the item and the player and runs
     * the screen's callback.
     */
    @Inject(method = "makeRequest", at = @At("HEAD"), cancellable = true)
    private void prometheus$answer(RequestContent request, CallbackInfo ci) {
        try {
            if (!Wardrobe.answer(request)) return;
            int requestId = Unlock.localId(0) - pendingRequests.get(); // negative: LabyConnect's ids count up from 0
            pendingRequests.incrementAndGet();
            pendingRequestContent.put(requestId, request);
            ci.cancel();
            consumePacketResponse(requestId, new ChangeResponse(1));
        } catch (RuntimeException | LinkageError t) {
            Problems.report("answering a change locally", t);
        }
    }
}
