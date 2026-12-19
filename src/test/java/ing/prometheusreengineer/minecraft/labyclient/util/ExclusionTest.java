package ing.prometheusreengineer.minecraft.labyclient.util;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExclusionTest {
    /** Like LaunchWrapper's LaunchClassLoader: the field is declared on the class LabyMod's loader extends. */
    static class LaunchClassLoader extends ClassLoader {
        @SuppressWarnings({"unused", "MismatchedQueryAndUpdateOfCollection"})
        private final Set<String> transformExclusionPrefixes = new HashSet<>(Arrays.asList("javax.", "net.labymod.core.", "net.labymod.api."));

        LaunchClassLoader(ClassLoader parent) {
            super(parent);
        }

        Set<String> prefixes() {
            return transformExclusionPrefixes;
        }
    }

    static class LabyClassLoader extends LaunchClassLoader {
        LabyClassLoader(ClassLoader parent) {
            super(parent);
        }
    }

    @Test
    void liftsOnlyThePrefixFromTheSuperclassField() {
        LabyClassLoader loader = new LabyClassLoader(null);
        assertEquals("lifted on " + LabyClassLoader.class.getName(), Exclusion.lift(loader, "net.labymod.core."));
        assertEquals(new HashSet<>(Arrays.asList("javax.", "net.labymod.api.")), loader.prefixes());
        assertEquals("was not excluded on " + LabyClassLoader.class.getName(), Exclusion.lift(loader, "net.labymod.core."));
    }

    @Test
    void findsTheFieldOnAParentLoader() {
        LaunchClassLoader parent = new LaunchClassLoader(null);
        ClassLoader child = new ClassLoader(parent) {};
        assertTrue(Exclusion.lift(child, "net.labymod.core.").startsWith("lifted"));
        assertFalse(parent.prefixes().contains("net.labymod.core."));
    }

    @Test
    void failsWhenNoLoaderHasTheField() {
        // e.g. LabyMod moving off LaunchWrapper: reported as a problem, the game goes on
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> Exclusion.lift(new ClassLoader(null) {}, "net.labymod.core."));
        assertTrue(e.getMessage().contains(Exclusion.FIELD), e.getMessage());
    }
}
