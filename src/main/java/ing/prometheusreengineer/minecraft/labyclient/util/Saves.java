package ing.prometheusreengineer.minecraft.labyclient.util;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ing.prometheusreengineer.minecraft.log.Log;
import ing.prometheusreengineer.minecraft.util.io.AtomicFiles;
import ing.prometheusreengineer.minecraft.util.os.OS;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * What the player does with the items this patch unlocks, kept in {@code OS.getConfigFolder()/labyclient/wardrobe.json}.
 * LabyConnect never hears of these items (it would refuse ones the account doesn't own), so this file is their only
 * record across launches. Items the account owns aren't saved here: they keep going to LabyConnect.
 * <p>
 * Plain types only (catalog ids, LabyMod's option strings), so it works without LabyMod's classes and the tests need
 * none.
 * <p>
 * A change is kept at once and written to the file on a thread of its own, so the render thread never waits for the
 * disk: a slider or a color picker changes a cosmetic every frame it moves. Changes that come while a write is under
 * way go into the next one, and the game's shutdown waits for the last.
 */
public final class Saves {
    public static final Log log = Log.get("labyclient", "saves");

    static final String FILE = "wardrobe.json";

    private static Path file = OS.getConfigFolder().resolve("labyclient").resolve(FILE);

    /** Unlocked cosmetics the player changed, by catalog id. */
    private static final Map<Integer, Cosmetic> cosmetics = new LinkedHashMap<>();
    /** The emote wheel (emote catalog ids, in slot order), once the player changed it; null until then. */
    private static @Nullable List<Integer> emoteWheel;
    private static boolean loaded;
    /** Whether a write is queued that hasn't taken the state yet: a change then needs no write of its own. */
    private static boolean writeQueued;

    private static final ExecutorService writer = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "Prometheus labyclient saves");
            thread.setDaemon(true);
            return thread;
        }
    });

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                flush();
            }
        }, "Prometheus labyclient saves shutdown"));
    }

    private Saves() {}

    /** One unlocked cosmetic as the player left it. */
    public static final class Cosmetic {
        public final boolean enabled;
        private final @Nullable String[] data;

        Cosmetic(boolean enabled, @Nullable String[] data) {
            this.enabled = enabled;
            this.data = data == null ? null : data.clone();
        }

        /** LabyMod's option values (colors and the like), or null for the catalog's defaults. A copy. */
        public @Nullable String[] data() {
            return data == null ? null : data.clone();
        }
    }

    /** What's saved for an unlocked cosmetic, or null when the player never changed it. */
    public static synchronized @Nullable Cosmetic cosmetic(int itemId) {
        load();
        return cosmetics.get(itemId);
    }

    /** Saves whether an unlocked cosmetic is worn, keeping its saved options. */
    public static synchronized void setEnabled(int itemId, boolean enabled) {
        load();
        Cosmetic old = cosmetics.get(itemId);
        cosmetics.put(itemId, new Cosmetic(enabled, old == null ? null : old.data));
        save();
    }

    /** Saves an unlocked cosmetic's options, keeping whether it's worn. */
    public static synchronized void setData(int itemId, @Nullable String[] data) {
        load();
        Cosmetic old = cosmetics.get(itemId);
        cosmetics.put(itemId, new Cosmetic(old != null && old.enabled, data));
        save();
    }

    /** The saved emote wheel, or null when the player never changed it through the patch. */
    public static synchronized @Nullable List<Integer> emoteWheel() {
        load();
        return emoteWheel == null ? null : Collections.unmodifiableList(new ArrayList<>(emoteWheel));
    }

    public static synchronized void setEmoteWheel(@NotNull List<Integer> wheel) {
        load();
        emoteWheel = new ArrayList<>(wheel);
        save();
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            if (root.has("cosmetics")) {
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("cosmetics").entrySet()) {
                    JsonObject saved = e.getValue().getAsJsonObject();
                    String[] data = null;
                    if (saved.has("data") && !saved.get("data").isJsonNull()) {
                        JsonArray array = saved.getAsJsonArray("data");
                        data = new String[array.size()];
                        for (int i = 0; i < data.length; i++) data[i] = array.get(i).isJsonNull() ? null : array.get(i).getAsString();
                    }
                    cosmetics.put(Integer.parseInt(e.getKey()), new Cosmetic(saved.has("enabled") && saved.get("enabled").getAsBoolean(), data));
                }
            }
            if (root.has("emoteWheel") && !root.get("emoteWheel").isJsonNull()) {
                List<Integer> wheel = new ArrayList<>();
                for (JsonElement id : root.getAsJsonArray("emoteWheel")) wheel.add(id.getAsInt());
                emoteWheel = wheel;
            }
            log.info("%s: loaded, %d cosmetics, %s", FILE, cosmetics.size(), emoteWheel == null ? "no emote wheel" : emoteWheel.size() + " emotes on the wheel");
        } catch (Throwable e) {
            cosmetics.clear();
            emoteWheel = null;
            failed("unreadable, starting from LabyConnect's items", e);
        }
    }

    /** Queues a write of the current state, unless one is queued already. Called holding the lock. */
    private static void save() {
        if (writeQueued) return;
        writeQueued = true;
        writer.execute(new Runnable() {
            @Override
            public void run() {
                write();
            }
        });
    }

    private static void write() {
        Path target;
        String json;
        synchronized (Saves.class) {
            writeQueued = false;
            target = file;
            json = new GsonBuilder().setPrettyPrinting().create().toJson(toJson());
        }
        try {
            Files.createDirectories(target.getParent());
            AtomicFiles.writeString(target, json);
        } catch (Throwable e) {
            failed("could not save, the change lasts until the game closes", e);
        }
    }

    /** Waits until every change so far is in the file (at most a few seconds: a stuck disk mustn't hang the game). */
    public static void flush() {
        try {
            Future<?> done = writer.submit(new Runnable() {
                @Override
                public void run() {}
            });
            done.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("%s: the last changes may not be saved: %s", FILE, e.toString());
        }
    }

    private static JsonObject toJson() {
        JsonObject root = new JsonObject();
        JsonObject all = new JsonObject();
        for (Map.Entry<Integer, Cosmetic> e : cosmetics.entrySet()) {
            JsonObject saved = new JsonObject();
            saved.addProperty("enabled", e.getValue().enabled);
            if (e.getValue().data != null) {
                JsonArray data = new JsonArray();
                for (String value : e.getValue().data) data.add(value);
                saved.add("data", data);
            }
            all.add(String.valueOf(e.getKey()), saved);
        }
        root.add("cosmetics", all);
        if (emoteWheel != null) {
            JsonArray wheel = new JsonArray();
            for (Integer id : emoteWheel) wheel.add(id);
            root.add("emoteWheel", wheel);
        }
        return root;
    }

    /**
     * Reports a failed read or write: a file not saved yet is normal (DEBUG), disk and format errors are one line, and
     * anything else is a bug, with its stack trace.
     */
    private static void failed(String outcome, Throwable e) {
        if (e instanceof NoSuchFileException) log.debug("%s: not saved yet", FILE);
        else if (e instanceof IOException || e instanceof RuntimeException && isFormatError(e)) log.warn("%s: %s: %s", FILE, outcome, e.toString());
        else log.error("%s: %s", FILE, outcome, e);
    }

    private static boolean isFormatError(Throwable e) {
        // Gson's parse errors, and a value of the wrong type (getAsInt on an object, a non-numeric key)
        return e.getClass().getName().startsWith("com.google.gson.") || e instanceof IllegalStateException
                || e instanceof NumberFormatException || e instanceof ClassCastException || e instanceof UnsupportedOperationException;
    }

    /** Points at another file and forgets what was loaded, once what's queued is written; tests only. */
    static void use(Path other) {
        flush();
        synchronized (Saves.class) {
            file = other;
            cosmetics.clear();
            emoteWheel = null;
            loaded = false;
        }
    }

    /** The file in use; tests only. */
    static Path file() {
        return file;
    }
}
