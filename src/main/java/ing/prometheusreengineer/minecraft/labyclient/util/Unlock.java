package ing.prometheusreengineer.minecraft.labyclient.util;

import net.labymod.core.labymodnet.models.Cosmetic;
import net.labymod.core.labymodnet.models.CosmeticOption;
import net.labymod.core.labymodnet.models.CosmeticOptions;
import net.labymod.core.labymodnet.models.Emote;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns LabyMod's catalogs into items the player owns. LabyConnect sends the account's items as a list of
 * {@link Cosmetic}s and {@link Emote}s, each with its own user-item id and the catalog id it is an instance of; every
 * catalog item missing from those lists is added with a local id. Local ids are negative ({@link #localId}), so they
 * never clash with LabyConnect's and the patch can tell which changes to answer itself.
 * <p>
 * Works on LabyMod's model classes only, which are plain objects, so the tests can call it directly.
 */
public final class Unlock {
    private Unlock() {}

    /** A cosmetic from LabyMod's catalog (its {@code CosmeticDetails}). */
    public static final class CatalogCosmetic {
        final int id;
        final String name;
        final @Nullable String[] options;
        final @Nullable String[] defaultData;
        final @Nullable String category;
        final boolean draft;

        public CatalogCosmetic(int id, String name, @Nullable String[] options, @Nullable String[] defaultData, @Nullable String category, boolean draft) {
            this.id = id;
            this.name = name;
            this.options = options;
            this.defaultData = defaultData;
            this.category = category;
            this.draft = draft;
        }
    }

    /** An emote from LabyMod's emote catalog (its {@code EmoteItem}). */
    public static final class CatalogEmote {
        final int id;
        final String name;
        final boolean draft;

        public CatalogEmote(int id, String name, boolean draft) {
            this.id = id;
            this.name = name;
            this.draft = draft;
        }
    }

    /** The user-item id the patch gives a catalog item: negative, while LabyConnect's are positive. */
    public static int localId(int itemId) {
        return -itemId - 1;
    }

    /** Whether a user-item id is one of the patch's, i.e. the item is unlocked rather than owned. */
    public static boolean isLocal(int userItemId) {
        return userItemId < 0;
    }

    /**
     * The option names an unlocked cosmetic gets: the catalog's {@code option_list}, which names the variant option per
     * cosmetic ({@code 1901_texture}), as LabyMod looks its variants up by that name among the lists LabyConnect sends
     * and leaves the dropdown out when there is none. The plain {@code options} ({@code texture}) stand in when the
     * list doesn't match them one to one.
     */
    public static @Nullable String[] optionNames(@Nullable String[] options, @Nullable String[] optionList) {
        return options != null && optionList != null && optionList.length == options.length ? optionList : options;
    }

    /** How many unlocked cosmetics have a variant option, and for how many LabyConnect sent the variants. */
    public static final class Variants {
        public final int cosmetics;
        /** Those LabyConnect sent a list for. */
        public final int listed;
        /** Those whose list has a choice, so the wardrobe shows it. */
        public final int shown;

        Variants(int cosmetics, int listed, int shown) {
            this.cosmetics = cosmetics;
            this.listed = listed;
            this.shown = shown;
        }
    }

    /** Looks up the unlocked cosmetics' variants as LabyMod's wardrobe does. */
    public static @NotNull Variants variants(@NotNull List<Cosmetic> cosmetics, @NotNull CosmeticOptions lists) {
        int count = 0;
        int listed = 0;
        int shown = 0;
        for (Cosmetic cosmetic : cosmetics) {
            if (!isLocal(cosmetic.getId())) continue;
            for (String name : cosmetic.getOptions()) {
                if (name == null || !name.endsWith("texture")) continue;
                count++;
                CosmeticOption list = lists.getOptions(name);
                if (list != null) listed++;
                if (list != null && list.type() != CosmeticOption.Type.HIDDEN) shown++;
                break;
            }
        }
        return new Variants(count, listed, shown);
    }

    /**
     * Adds every published catalog cosmetic the list doesn't have, as the player left it ({@link Saves}): worn or not,
     * with its saved options or else the catalog's defaults. Drafts stay out, as LabyMod's shop hides them.
     *
     * @return the cosmetics added, in catalog id order
     */
    public static @NotNull List<Cosmetic> addCosmetics(@NotNull List<Cosmetic> cosmetics, @NotNull Collection<CatalogCosmetic> catalog) {
        Set<Integer> have = new HashSet<>();
        for (Cosmetic cosmetic : cosmetics) have.add(cosmetic.getItemId());
        List<CatalogCosmetic> sorted = new ArrayList<>(catalog);
        Collections.sort(sorted, new Comparator<CatalogCosmetic>() {
            @Override
            public int compare(CatalogCosmetic a, CatalogCosmetic b) {
                return Integer.compare(a.id, b.id);
            }
        });
        List<Cosmetic> added = new ArrayList<>();
        for (CatalogCosmetic item : sorted) {
            if (item.draft || !have.add(item.id)) continue;
            Saves.Cosmetic saved = Saves.cosmetic(item.id);
            String[] defaults = item.defaultData == null ? new String[0] : item.defaultData.clone();
            String[] data = saved != null && saved.data() != null ? saved.data() : defaults.clone();
            String[] options = item.options == null ? new String[0] : item.options.clone();
            Cosmetic cosmetic = new Cosmetic(localId(item.id), item.id, item.name, options, data, defaults,
                    saved != null && saved.enabled, 0, item.category, null);
            cosmetics.add(cosmetic);
            added.add(cosmetic);
        }
        return added;
    }

    /**
     * Adds every published catalog emote the list doesn't have, ordered after the ones it has.
     *
     * @return the emotes added, in catalog id order
     */
    public static @NotNull List<Emote> addEmotes(@NotNull List<Emote> emotes, @NotNull Collection<CatalogEmote> catalog) {
        Set<Integer> have = new HashSet<>();
        int order = 0;
        for (Emote emote : emotes) {
            have.add(emote.getItemId());
            order = Math.max(order, emote.getOrder() + 1);
        }
        List<CatalogEmote> sorted = new ArrayList<>(catalog);
        Collections.sort(sorted, new Comparator<CatalogEmote>() {
            @Override
            public int compare(CatalogEmote a, CatalogEmote b) {
                return Integer.compare(a.id, b.id);
            }
        });
        List<Emote> added = new ArrayList<>();
        for (CatalogEmote item : sorted) {
            if (item.draft || !have.add(item.id)) continue;
            Emote emote = new Emote(localId(item.id), item.id, item.name, order++, false);
            emotes.add(emote);
            added.add(emote);
        }
        return added;
    }

    /**
     * The emote wheel: {@code base} (the saved or current order, without repeats), then every emote of {@code emotes}
     * it lacks, in their order. LabyMod's wheel shows the list's first slots and a shop button past its end, so an
     * emote missing from it can't be placed.
     */
    public static @NotNull List<Integer> wheel(@NotNull List<Integer> base, @NotNull List<Emote> emotes) {
        Set<Integer> placed = new HashSet<>();
        List<Integer> wheel = new ArrayList<>();
        for (Integer id : base) if (id != null && placed.add(id)) wheel.add(id);
        List<Emote> sorted = new ArrayList<>(emotes);
        Collections.sort(sorted, new Comparator<Emote>() {
            @Override
            public int compare(Emote a, Emote b) {
                return Integer.compare(a.getOrder(), b.getOrder());
            }
        });
        for (Emote emote : sorted) if (placed.add(emote.getItemId())) wheel.add(emote.getItemId());
        return wheel;
    }

    /** LabyMod's group for LabyMod+ subscribers ({@code Group.LABYMOD_PLUS_IDENTIFIER}). */
    public static final int LABYMOD_PLUS = 10;

    /**
     * The player's groups with LabyMod+ among them, so {@code GameUserData.hasLabyModPlus()} answers true and the
     * LabyMod+ badge shows. LabyMod shows the first group as the player's rank, and LabyConnect lists groups by
     * priority, where LabyMod+ (100) ranks below every other role laby.net/api/v3/roles has (VIP is 200, staff 600 and
     * up) and above the default (0) and legacy (-1) groups. So LabyMod+ goes before the first of those, as it would for
     * a subscriber: a real rank stays the one shown.
     *
     * @return null when the groups have LabyMod+ already
     */
    public static @Nullable List<Integer> withLabyModPlus(@NotNull List<Integer> groups) {
        if (groups.contains(LABYMOD_PLUS)) return null;
        List<Integer> plus = new ArrayList<>(groups);
        int at = plus.size();
        for (int i = 0; i < plus.size(); i++) {
            Integer id = plus.get(i);
            if (id == null || id <= 0) {
                at = i;
                break;
            }
        }
        plus.add(at, LABYMOD_PLUS);
        return plus;
    }

    /** Whether LabyConnect sent the emote as the account's own (rather than the patch adding it). */
    public static boolean owns(@NotNull List<Emote> emotes, int emoteItemId) {
        for (Emote emote : emotes) {
            if (emote.getItemId() == emoteItemId && !isLocal(emote.getId())) return true;
        }
        return false;
    }

    /** How many of the items are the account's own, i.e. not added by the patch. */
    public static int ownedCosmetics(@NotNull List<Cosmetic> cosmetics) {
        int owned = 0;
        for (Cosmetic cosmetic : cosmetics) if (!isLocal(cosmetic.getId())) owned++;
        return owned;
    }

    /** How many of the emotes are the account's own, i.e. not added by the patch. */
    public static int ownedEmotes(@NotNull List<Emote> emotes) {
        int owned = 0;
        for (Emote emote : emotes) if (!isLocal(emote.getId())) owned++;
        return owned;
    }
}
