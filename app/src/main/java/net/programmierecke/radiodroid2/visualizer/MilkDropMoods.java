package net.programmierecke.radiodroid2.visualizer;

/**
 * The preset collections the MilkDrop look can be kept to. The ids are the engine's own; its
 * library sorts every bundled preset by how much it moves and flickers.
 */
public final class MilkDropMoods {
    public static final String ALL = "all";
    public static final String CHILL = "chill";
    public static final String NORMAL = "normal";
    public static final String INTENSE = "intense";

    /** The order the remote steps through them, and the order they are listed on screen. */
    private static final String[] ORDER = {ALL, CHILL, NORMAL, INTENSE};

    private MilkDropMoods() {
    }

    public static int count() {
        return ORDER.length;
    }

    /** Position of {@code mood} in the order; anything unknown counts as "all". */
    public static int indexOf(String mood) {
        for (int i = 0; i < ORDER.length; i++) {
            if (ORDER[i].equals(mood)) {
                return i;
            }
        }
        return 0;
    }

    /** Returns {@code mood} if the engine knows it, otherwise "all". */
    public static String valid(String mood) {
        return ORDER[indexOf(mood)];
    }

    /** The mood after {@code mood}; after the last one it starts again at "all". */
    public static String next(String mood) {
        return ORDER[(indexOf(mood) + 1) % ORDER.length];
    }

    /** The mood before {@code mood}; before "all" comes the last one. */
    public static String previous(String mood) {
        return ORDER[(indexOf(mood) + ORDER.length - 1) % ORDER.length];
    }
}
