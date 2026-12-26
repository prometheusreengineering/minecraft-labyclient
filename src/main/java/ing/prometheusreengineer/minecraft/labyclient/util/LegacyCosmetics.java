package ing.prometheusreengineer.minecraft.labyclient.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ing.prometheusreengineer.minecraft.log.Log;
import ing.prometheusreengineer.minecraft.util.http.Http;
import ing.prometheusreengineer.minecraft.util.io.AtomicFiles;
import ing.prometheusreengineer.minecraft.util.os.OS;
import net.laby.lib.cosmetics.Cosmetic;
import net.laby.lib.cosmetics.CosmeticIndex;
import net.laby.lib.cosmetics.LabyGson;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Every cosmetic LabyMod's index has ever listed, so the ones LabyMod takes out of it stay in the catalog
 * ({@code MixinCosmeticIndexService}). minecraft-labyclient-data's record workflow keeps the list up to date;
 * {@code OS.getConfigFolder()/labyclient/cosmetics.json} is the last copy downloaded.
 */
public final class LegacyCosmetics {
    private static final Log log = Log.get("labyclient", "cosmetics");
    static final String DOWNLOAD_URL =
            "https://raw.githubusercontent.com/prometheusreengineering/minecraft-labyclient-data/main/cosmetics.json";

    /** The index's entries by id, as JSON: this starts before LabyMod's classes may load. */
    private static volatile JsonObject entries = new JsonObject();

    private LegacyCosmetics() {}

    /** Where {@link #update} saves the list, from {@link #start} until then. */
    static Path pending;

    /** Reads the last copy downloaded. */
    public static synchronized void start() {
        Path file = OS.getConfigFolder().resolve("labyclient").resolve("cosmetics.json");
        load(file);
        pending = file;
    }

    /**
     * Downloads the current list, in the background; only the first call after {@link #start} does. For when the game
     * is up: while it starts, a second thread loading classes breaks Mixin, which then loses those classes for good.
     */
    public static synchronized void update() {
        Path file = pending;
        if (file == null) return;
        pending = null;
        Thread thread = new Thread(() -> download(DOWNLOAD_URL, file), "Prometheus - LabyMod legacy cosmetics");
        thread.setDaemon(true);
        thread.start();
    }

    static void load(Path file) {
        if (!Files.exists(file)) return;
        try {
            log.info("cosmetics.json: %d cosmetics", use(Files.readAllBytes(file)));
        } catch (Exception e) {
            log.warn("cosmetics.json: unreadable, waiting for the download: %s", e.toString());
        }
    }

    static void download(String url, Path file) {
        try {
            byte[] json = Http.get(url);
            int count = use(json);
            AtomicFiles.write(file, json);
            log.info("downloaded cosmetics.json: %d cosmetics", count);
        } catch (Exception e) {
            log.warn("downloaded cosmetics.json: failed, keeping the last copy: %s", e.toString());
        }
    }

    private static int use(byte[] json) {
        JsonObject parsed = JsonParser.parseString(new String(json, StandardCharsets.UTF_8)).getAsJsonObject();
        if (parsed.size() == 0) throw new IllegalArgumentException("not a list of cosmetics");
        entries = parsed;
        return parsed.size();
    }

    /** LabyMod's index with every cosmetic it no longer lists; the same one when there's none. */
    public static @NotNull CosmeticIndex withEvery(@NotNull CosmeticIndex index) {
        Map<Integer, Cosmetic> all = new HashMap<>(index.cosmetics());
        for (Map.Entry<String, JsonElement> entry : entries.entrySet()) {
            try {
                int id = Integer.parseInt(entry.getKey());
                if (all.containsKey(id)) continue;
                Cosmetic cosmetic = LabyGson.gson().fromJson(entry.getValue(), Cosmetic.class);
                // what LabyMod's own reader insists on
                if (cosmetic.id() != id || cosmetic.name() == null || cosmetic.type() == null || cosmetic.options() == null) {
                    throw new IllegalArgumentException("incomplete");
                }
                all.put(id, cosmetic);
            } catch (RuntimeException e) {
                log.warn("cosmetics.json: %s left out: %s", entry.getKey(), e.toString());
            }
        }
        int added = all.size() - index.cosmetics().size();
        if (added == 0) return index;
        log.info("catalog: added %d cosmetics labymod no longer lists", added);
        return new CosmeticIndex(all);
    }

    /** Forgets every cosmetic; tests only. */
    static void clear() {
        entries = new JsonObject();
    }
}
