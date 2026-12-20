package ing.prometheusreengineer.minecraft.labyclient;

import ing.prometheusreengineer.minecraft.log.Log;

/**
 * Loggers for the mixins, which can't declare static fields of their own.
 */
public final class Logs {
    private Logs() {}

    /** What the player owns: the catalog items this patch adds to what LabyConnect sent. */
    public static final Log UNLOCK = Log.get("labyclient", "unlock");

    /** Changes answered here instead of by LabyConnect: wearing, customizing, the emote wheel, playing emotes. */
    public static final Log REPLIES = Log.get("labyclient", "replies");

    /** Textures of worn cosmetics the patch has LabyMod load again (Retexture). */
    public static final Log TEXTURES = Log.get("labyclient", "textures");

    /** CI's check of the patch in a running game (SelfTest), only with -Dprometheus.labyclient.selftest. */
    public static final Log SELFTEST = Log.get("labyclient", "selftest");
}
