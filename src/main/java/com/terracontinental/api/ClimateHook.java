package com.terracontinental.api;

import org.jetbrains.annotations.Nullable;

/**
 * Lets a climate mod (Terra Climate) supply the overworld's temperature and vegetation. The noise
 * router's two climate entries go through {@link ClimateHookFunction}: with no provider set they are
 * Terra Continental's own noise climate, so TC runs the same alone (Terra Climate design §6).
 *
 * <p>Terra Continental never depends on the provider: it only reads this slot.
 */
public final class ClimateHook {

    /** Climate values for biome selection, in the noise router's units (vanilla's -1..1 bands). */
    public interface Provider {
        /**
         * The value of {@code channel} ({@link #TEMPERATURE} or {@link #VEGETATION}) at a block
         * position, or {@link Double#NaN} to keep TC's own value there. Called for every biome
         * lookup, from worldgen threads: must be fast and thread-safe.
         */
        double sample(String channel, int x, int y, int z, double fallback);

        /**
         * False when {@link #sample} never reads its {@code fallback}: TC then skips evaluating its own
         * climate noise for every lookup (it is passed as NaN).
         */
        default boolean wantsFallback() {
            return true;
        }
    }

    public static final String TEMPERATURE = "temperature";
    public static final String VEGETATION = "vegetation";

    private static volatile Provider provider;
    private static volatile long providerSeed;

    private ClimateHook() {
    }

    /** Sets the provider for the world with this seed; null clears it. */
    public static void set(@Nullable Provider p, long seed) {
        providerSeed = seed;
        provider = p;
    }

    @Nullable
    public static Provider provider() {
        return provider;
    }

    public static long providerSeed() {
        return providerSeed;
    }
}
