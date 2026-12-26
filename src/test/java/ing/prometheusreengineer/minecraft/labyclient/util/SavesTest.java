package ing.prometheusreengineer.minecraft.labyclient.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class SavesTest {
    @TempDir
    Path dir;

    private Path original;
    private Path file;

    @BeforeEach
    void useATempFile() {
        original = Saves.file();
        file = dir.resolve("labyclient").resolve(Saves.FILE);
        Saves.use(file);
    }

    @AfterEach
    void restore() {
        Saves.use(original);
    }

    @Test
    void nothingIsSavedAtFirst() {
        assertNull(Saves.cosmetic(12));
        assertNull(Saves.emoteWheel(), "LabyConnect's wheel applies");
        assertFalse(Files.exists(file));
    }

    @Test
    void theRealFileIsUnderThePrometheusFolder() {
        assertTrue(original.endsWith(java.nio.file.Paths.get("labyclient", Saves.FILE)), original.toString());
        String folder = System.getenv("PROMETHEUS_FOLDER");
        if (folder != null) assertTrue(original.startsWith(java.nio.file.Paths.get(folder)), "tests must never touch the player's saves");
    }

    @Test
    void wearingAndOptionsAreKeptApartAndSurviveALaunch() {
        Saves.setData(12, new String[] {"#ff0000", "1"});
        Saves.setEnabled(12, true);
        Saves.setEnabled(40, true);
        Saves.setEnabled(40, false);
        Saves.setEmoteWheel(Arrays.asList(3, 7, 120));

        Saves.use(file); // what the next launch reads
        assertTrue(Saves.cosmetic(12).enabled);
        assertArrayEquals(new String[] {"#ff0000", "1"}, Saves.cosmetic(12).data(), "wearing kept the options");
        assertFalse(Saves.cosmetic(40).enabled);
        assertNull(Saves.cosmetic(40).data(), "no options saved: the catalog's apply");
        assertEquals(Arrays.asList(3, 7, 120), Saves.emoteWheel());

        Saves.setData(12, new String[] {"#00ff00"});
        Saves.use(file);
        assertTrue(Saves.cosmetic(12).enabled, "changing options kept it worn");
        assertArrayEquals(new String[] {"#00ff00"}, Saves.cosmetic(12).data());
    }

    @Test
    void aChangeIsKeptAtOnceAndInTheFileOnceFlushed() throws IOException {
        for (int i = 0; i < 100; i++) Saves.setData(12, new String[] {String.valueOf(i)}); // a slider being dragged
        assertArrayEquals(new String[] {"99"}, Saves.cosmetic(12).data(), "kept before any write");
        Saves.flush();
        String json = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"99\""), json);
    }

    @Test
    void whatsReturnedCantChangeWhatsSaved() {
        String[] data = {"a"};
        Saves.setData(1, data);
        data[0] = "changed";
        Saves.cosmetic(1).data()[0] = "changed too";
        assertArrayEquals(new String[] {"a"}, Saves.cosmetic(1).data());
        assertThrows(UnsupportedOperationException.class, () -> {
            Saves.setEmoteWheel(Arrays.asList(1));
            Saves.emoteWheel().add(2);
        });
    }

    @Test
    void aBrokenFileStartsOverAndIsReplacedOnTheNextSave() throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, "{not json".getBytes(StandardCharsets.UTF_8));
        assertNull(Saves.cosmetic(1));
        Saves.setEnabled(1, true);
        Saves.use(file);
        assertTrue(Saves.cosmetic(1).enabled);
    }

    @Test
    void aChangeThatCannotBeWrittenLastsUntilTheGameCloses() throws IOException {
        Files.createFile(file.getParent()); // a file where the folder goes
        Saves.setEnabled(1, true);
        Saves.flush();
        assertTrue(Saves.cosmetic(1).enabled);
        assertEquals(0, Files.size(file.getParent()), "left alone");
    }

    @Test
    void aValueOfTheWrongTypeStartsOver() throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, "{\"cosmetics\":{\"x\":{\"enabled\":true}}}".getBytes(StandardCharsets.UTF_8));
        assertNull(Saves.cosmetic(1));
        assertNull(Saves.emoteWheel());
    }
}
