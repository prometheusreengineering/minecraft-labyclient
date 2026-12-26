package ing.prometheusreengineer.minecraft.labyclient.util;

import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.models.CosmeticOption;
import net.labymod.core.labymodnet.models.CosmeticOptionEntry;
import net.labymod.core.labymodnet.models.CosmeticOptions;
import net.labymod.core.labymodnet.models.Emote;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** On LabyMod's real model classes, from the mock jar. */
class UnlockTest {
    @TempDir
    Path dir;

    private Path original;

    @BeforeEach
    void useATempFile() {
        original = Saves.file();
        Saves.use(dir.resolve(Saves.FILE));
    }

    @AfterEach
    void restore() {
        Saves.use(original);
    }

    /** What LabyConnect sends for an owned cosmetic: its own positive user-item id. */
    private static Cosmetic owned(int id, int itemId) {
        return new Cosmetic(id, itemId, "owned " + itemId, new String[0], new String[0], null, true, 3, "hats", "2024-01-01");
    }

    private static Unlock.CatalogCosmetic catalog(int id) {
        return new Unlock.CatalogCosmetic(id, "item " + id, new String[] {"color"}, new String[] {"#ffffff"}, "capes", false);
    }

    @Test
    void localIdsNeverClashWithLabyConnects() {
        assertEquals(-1, Unlock.localId(0));
        assertEquals(-13, Unlock.localId(12));
        assertTrue(Unlock.isLocal(Unlock.localId(0)));
        assertFalse(Unlock.isLocal(0));
        assertFalse(Unlock.isLocal(5));
    }

    @Test
    void everyPublishedCosmeticTheAccountLacksIsAdded() {
        List<Cosmetic> cosmetics = new ArrayList<>(Arrays.asList(owned(500, 7)));
        Unlock.CatalogCosmetic draft = new Unlock.CatalogCosmetic(9, "draft", null, null, null, true);
        List<Cosmetic> added = Unlock.addCosmetics(cosmetics, Arrays.asList(catalog(12), catalog(7), draft, catalog(3)));

        assertEquals(2, added.size(), "not the owned one, not the draft");
        assertEquals(3, added.get(0).getItemId(), "in catalog order");
        assertEquals(12, added.get(1).getItemId());
        assertEquals(3, cosmetics.size());
        assertSame(cosmetics.get(1), added.get(0), "added to LabyMod's own list");

        Cosmetic cosmetic = added.get(1);
        assertEquals(Unlock.localId(12), cosmetic.getId());
        assertEquals("item 12", cosmetic.getName());
        assertEquals("capes", cosmetic.getCategory(), "the wardrobe files it by the catalog's category");
        assertFalse(cosmetic.isEnabled(), "nothing saved: not worn");
        assertArrayEquals(new String[] {"color"}, cosmetic.getOptions());
        assertArrayEquals(new String[] {"#ffffff"}, cosmetic.getData(), "the catalog's defaults");
        assertArrayEquals(new String[] {"#ffffff"}, cosmetic.getDefaultData());

        assertTrue(Unlock.addCosmetics(cosmetics, Arrays.asList(catalog(12), catalog(3))).isEmpty(), "adding again adds nothing");
        assertEquals(1, Unlock.ownedCosmetics(cosmetics));
    }

    @Test
    void savedCosmeticsComeBackAsThePlayerLeftThem() {
        Saves.setEnabled(12, true);
        Saves.setData(12, new String[] {"#123456"});
        List<Cosmetic> added = Unlock.addCosmetics(new ArrayList<Cosmetic>(), Arrays.asList(catalog(12)));
        assertTrue(added.get(0).isEnabled());
        assertArrayEquals(new String[] {"#123456"}, added.get(0).getData());
        assertArrayEquals(new String[] {"#ffffff"}, added.get(0).getDefaultData(), "resetting goes back to the catalog's");
    }

    @Test
    void aCatalogItemWithoutOptionsGetsEmptyArraysNotNull() {
        // LabyMod joins getData() into its requests: null would throw there.
        List<Cosmetic> added = Unlock.addCosmetics(new ArrayList<Cosmetic>(),
                Arrays.asList(new Unlock.CatalogCosmetic(1, "plain", null, null, null, false)));
        assertArrayEquals(new String[0], added.get(0).getData());
        assertArrayEquals(new String[0], added.get(0).getOptions());
    }

    /** Adds a list of variants as LabyMod does with the ones LabyConnect sends. */
    private static void variants(CosmeticOptions lists, String key, String... names) {
        CosmeticOption list = new CosmeticOption();
        for (String name : names) list.push(new CosmeticOptionEntry(key, name, "uuid of " + name));
        lists.getMap().put(key, list);
    }

    @Test
    void unlockedCosmeticsFindTheirVariantsByTheCatalogsOptionList() {
        // Thought Cloud, as in LabyMod's catalog
        String[] options = {"mojang_uuid", "texture", "rgb"};
        String[] optionList = {"mojang_uuid", "1901_texture", "rgb"};
        String[] data = {"player", "variant", "ffffff"};
        List<Cosmetic> cosmetics = new ArrayList<>(Arrays.asList(owned(500, 7)));
        Unlock.addCosmetics(cosmetics, Arrays.asList(
                new Unlock.CatalogCosmetic(1901, "Thought Cloud", Unlock.optionNames(options, optionList), data, null, false),
                new Unlock.CatalogCosmetic(1902, "one variant", new String[] {"1902_texture"}, new String[] {"a"}, null, false),
                new Unlock.CatalogCosmetic(1903, "not sent", new String[] {"1903_texture"}, new String[] {"a"}, null, false),
                catalog(12)));
        assertArrayEquals(optionList, cosmetics.get(2).getOptions());

        CosmeticOptions lists = new CosmeticOptions();
        variants(lists, "1901_texture", "heart", "skin", "text");
        variants(lists, "1902_texture", "only");
        Unlock.Variants found = Unlock.variants(cosmetics, lists);
        assertEquals(3, found.cosmetics, "neither the owned one nor the one without a variant option");
        assertEquals(2, found.listed);
        assertEquals(1, found.shown, "LabyMod hides a list of one");
    }

    @Test
    void anOptionListThatDoesNotMatchTheOptionsIsIgnored() {
        String[] options = {"texture", "rgb"};
        assertSame(options, Unlock.optionNames(options, null));
        assertSame(options, Unlock.optionNames(options, new String[] {"5_texture"}));
        assertNull(Unlock.optionNames(null, new String[] {"5_texture"}));
    }

    @Test
    void everyPublishedEmoteIsAddedAfterTheOwnedOnes() {
        List<Emote> emotes = new ArrayList<>(Arrays.asList(new Emote(70, 5, "owned", 4, false)));
        List<Emote> added = Unlock.addEmotes(emotes, Arrays.asList(
                new Unlock.CatalogEmote(8, "eight", false), new Unlock.CatalogEmote(5, "owned", false),
                new Unlock.CatalogEmote(2, "two", false), new Unlock.CatalogEmote(9, "draft", true)));

        assertEquals(2, added.size());
        assertEquals(2, added.get(0).getItemId());
        assertEquals(Unlock.localId(2), added.get(0).getId());
        assertEquals(5, added.get(0).getOrder(), "after the owned ones");
        assertEquals(6, added.get(1).getOrder());
        assertEquals(3, emotes.size());

        assertTrue(Unlock.owns(emotes, 5));
        assertFalse(Unlock.owns(emotes, 2), "unlocked, not owned");
        assertFalse(Unlock.owns(emotes, 99));
        assertEquals(1, Unlock.ownedEmotes(emotes));
        assertTrue(Unlock.addEmotes(emotes, Arrays.asList(new Unlock.CatalogEmote(2, "two", false))).isEmpty());
    }

    @Test
    void theWheelKeepsItsOrderThenHasEveryOtherEmote() {
        // LabyMod's wheel shows a shop button past the list's end: every emote must be in it to be placeable.
        List<Emote> emotes = Arrays.asList(new Emote(-3, 2, "unlocked", 9, false), new Emote(70, 5, "owned", 1, false),
                new Emote(71, 6, "owned too", 4, false));
        assertEquals(Arrays.asList(6, 2, 5), Unlock.wheel(Arrays.asList(6, 2, 6), emotes), "saved order first, no repeats");
        assertEquals(Arrays.asList(5, 6, 2), Unlock.wheel(new ArrayList<Integer>(), emotes), "then the emotes' own order");
        assertEquals(Arrays.asList(99, 5, 6, 2), Unlock.wheel(Arrays.asList(99), emotes), "an id it doesn't know stays");
    }

    @Test
    void labyModPlusGoesLastSoTheShownRankStays() {
        assertEquals(Arrays.asList(Unlock.LABYMOD_PLUS), Unlock.withLabyModPlus(new ArrayList<Integer>()), "no groups: shown as LabyMod+");
        assertEquals(Arrays.asList(Unlock.LABYMOD_PLUS, 0), Unlock.withLabyModPlus(Arrays.asList(0)), "ahead of the default group");
        assertEquals(Arrays.asList(Unlock.LABYMOD_PLUS, -1), Unlock.withLabyModPlus(Arrays.asList(-1)), "ahead of the legacy group");
        assertEquals(Arrays.asList(5, Unlock.LABYMOD_PLUS, 0), Unlock.withLabyModPlus(Arrays.asList(5, 0)), "a real rank stays the one shown");
        assertEquals(Arrays.asList(9, Unlock.LABYMOD_PLUS), Unlock.withLabyModPlus(Arrays.asList(9)), "after every role");
        assertNull(Unlock.withLabyModPlus(Arrays.asList(5, Unlock.LABYMOD_PLUS)), "a subscriber's groups stay as they are");
    }
}
