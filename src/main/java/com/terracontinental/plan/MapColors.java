package com.terracontinental.plan;

/**
 * Colours the loading screen's stage pictures and the World Atlas share: ground by height
 * ({@link WorldPlan#color}), climate by temperature and moisture, a steady colour per biome id.
 * Common code, so server-side steps can paint the loading screen in the same colours the atlas uses.
 */
public final class MapColors {
    private MapColors() {}

    /**
     * Temperature across, moisture up: cold and dry pale grey, cold and wet blue, hot and dry sand,
     * hot and wet deep green; the noise router's -1..1 bands spread over the corners.
     */
    public static int climate(double t, double v) {
        double a = clamp((t + 1) / 2), b = clamp((v + 1) / 2);
        int[] c00 = {0xE4, 0xE6, 0xEA}, c01 = {0x4F, 0x78, 0xB0}, c10 = {0xD9, 0xA4, 0x41}, c11 = {0x2E, 0x7D, 0x32};
        int r = 0xFF000000;
        for (int ch = 0; ch < 3; ch++) {
            double top = c00[ch] * (1 - a) + c10[ch] * a, bottom = c01[ch] * (1 - a) + c11[ch] * a;
            r |= ((int) Math.round(top * (1 - b) + bottom * b) & 0xFF) << (16 - 8 * ch);
        }
        return r;
    }

    /** A steady colour per biome id: water blues for oceans and rivers, sand for beaches, else a hue from the id. */
    public static int biome(String id) {
        int hash = id.hashCode() * 0x9E3779B1;
        double jitter = ((hash >>> 8) & 0xFF) / 255.0;
        if (id.contains("ocean") || id.contains("sea")) return hsv(0.58 + 0.04 * jitter, 0.55, 0.45 + 0.3 * jitter);
        if (id.contains("river")) return hsv(0.55, 0.45, 0.85);
        if (id.contains("beach") || id.contains("shore")) return hsv(0.12, 0.35, 0.9);
        double hue = ((hash >>> 16) & 0xFFFF) / 65536.0;
        return hsv(hue, 0.45 + 0.25 * jitter, 0.7 + 0.2 * (1 - jitter));
    }

    /** A blend from {@code a} to {@code b} (ARGB) by t in 0..1. */
    public static int mix(int a, int b, double t) {
        t = clamp(t);
        int r = 0xFF000000;
        for (int sh = 16; sh >= 0; sh -= 8) {
            int ca = (a >> sh) & 0xFF, cb = (b >> sh) & 0xFF;
            r |= ((int) Math.round(ca + (cb - ca) * t) & 0xFF) << sh;
        }
        return r;
    }

    static int hsv(double h, double s, double v) {
        h = (h % 1 + 1) % 1;
        int i = (int) (h * 6);
        double f = h * 6 - i, p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
        double r, g, b;
        switch (i % 6) {
            case 0 -> { r = v; g = t; b = p; }
            case 1 -> { r = q; g = v; b = p; }
            case 2 -> { r = p; g = v; b = t; }
            case 3 -> { r = p; g = q; b = v; }
            case 4 -> { r = t; g = p; b = v; }
            default -> { r = v; g = p; b = q; }
        }
        return 0xFF000000 | (int) (r * 255) << 16 | (int) (g * 255) << 8 | (int) (b * 255);
    }

    private static double clamp(double t) {
        return t < 0 ? 0 : t > 1 ? 1 : t;
    }
}
