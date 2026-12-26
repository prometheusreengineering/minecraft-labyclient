package ing.prometheusreengineer.minecraft.labyclient.util;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import net.laby.lib.cosmetics.Cosmetic;
import net.laby.lib.cosmetics.CosmeticIndex;
import net.laby.lib.cosmetics.LabyGson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** The list of every cosmetic ever listed, read with LabyMod's own Gson, and LabyMod's index with it. */
class LegacyCosmeticsTest {
    private static final String TAIL = "\"1\": {\"id\": 1, \"type\": \"COSMETIC\", \"name\": \"%s\", \"options\": [\"texture\", \"rgb\"],"
            + " \"scale\": 1, \"attached_to\": \"BODY\", \"texture_type\": \"TYPE_BOUND\", \"draft\": false,"
            + " \"default_data\": [\"16976f35-611c-42a3-8769-e6d1fbd7297e\", \"808080\"], \"category\": \"BACK\","
            + " \"option_list\": [\"1_texture\", \"rgb\"]}";
    private static final String PET = "\"7\": {\"id\": 7, \"type\": \"A_LATER_TYPE\", \"name\": \"Pet\", \"options\": [], \"added_later\": 1}";

    @TempDir
    Path folder;

    @BeforeEach
    @AfterEach
    void clear() {
        LegacyCosmetics.clear();
    }

    private Path file(String name, String... entries) throws Exception {
        return Files.write(folder.resolve(name), ("{" + String.join(",", entries) + "}").getBytes(StandardCharsets.UTF_8));
    }

    private static CosmeticIndex index(String... entries) {
        String json = "{" + String.join(",", entries) + "}";
        CosmeticIndex index = new CosmeticIndex(new HashMap<>());
        JsonParser.parseString(json).getAsJsonObject().entrySet().forEach(e ->
                index.cosmetics().put(Integer.valueOf(e.getKey()), LabyGson.gson().fromJson(e.getValue(), Cosmetic.class)));
        return index;
    }

    @Test
    void whatLabyModNoLongerListsStaysInTheCatalog() throws Exception {
        LegacyCosmetics.load(file("list.json", String.format(TAIL, "Old name"), PET, "\"8\": \"not a cosmetic\"", "\"9\": {\"id\": 9}", "\"x\": {}"));

        CosmeticIndex all = LegacyCosmetics.withEvery(index(String.format(TAIL, "Tail")));
        assertEquals(new HashSet<>(Arrays.asList(1, 7)), all.cosmetics().keySet());
        assertEquals("Tail", all.cosmetics().get(1).name(), "LabyMod's own entry stands");
        assertEquals("Pet", all.cosmetics().get(7).name(), "a type LabyMod doesn't know is its default one");

        Cosmetic tail = LegacyCosmetics.withEvery(index()).cosmetics().get(1);
        assertEquals("Old name", tail.name());
        assertEquals(Arrays.asList("1_texture", "rgb"), tail.optionList());
        assertEquals("808080", tail.defaultData().get(1));
    }

    @Test
    void anIndexThatHasEverythingIsLeftAlone() throws Exception {
        CosmeticIndex index = index(String.format(TAIL, "Tail"));
        assertSame(index, LegacyCosmetics.withEvery(index), "no list yet");
        LegacyCosmetics.load(file("list.json", String.format(TAIL, "Tail")));
        assertSame(index, LegacyCosmetics.withEvery(index));
    }

    @Test
    void theDownloadReplacesTheCopyAndAFailedOneKeepsIt() throws Exception {
        Path file = folder.resolve("cosmetics.json");
        LegacyCosmetics.load(file); // the first start: nothing there yet
        byte[] list = ("{" + PET + "}").getBytes(StandardCharsets.UTF_8);
        AtomicReference<byte[]> served = new AtomicReference<>(list);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, served.get().length);
            exchange.getResponseBody().write(served.get());
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/cosmetics.json";
            LegacyCosmetics.download(url, file);
            assertArrayEquals(list, Files.readAllBytes(file));
            for (String broken : new String[] {"{}", "[1"}) {
                served.set(broken.getBytes(StandardCharsets.UTF_8));
                LegacyCosmetics.download(url, file);
            }
        } finally {
            server.stop(0);
        }
        LegacyCosmetics.load(Files.write(folder.resolve("broken.json"), new byte[] {'['}));

        assertEquals(Collections.singleton(7), LegacyCosmetics.withEvery(index()).cosmetics().keySet());
        assertArrayEquals(list, Files.readAllBytes(file));
    }

    @Test
    void nothingRunsInTheBackgroundWhileTheGameStarts() {
        LegacyCosmetics.pending = null; // another test may have started the patch
        Set<Thread> before = downloads();
        try {
            LegacyCosmetics.update();
            LegacyCosmetics.start();
            assertTrue(before.containsAll(downloads()), "neither update before start nor start itself downloads");
            assertNotNull(LegacyCosmetics.pending, "the download waits for update");
        } finally {
            LegacyCosmetics.pending = null;
        }
    }

    private static Set<Thread> downloads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals("Prometheus - LabyMod legacy cosmetics")).collect(Collectors.toSet());
    }
}
