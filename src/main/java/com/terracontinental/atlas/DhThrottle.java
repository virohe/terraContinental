package com.terracontinental.atlas;

import com.seibel.distanthorizons.api.DhApi;

/**
 * Distant Horizons' thread budget while a pregen's chunks generate. In single-player DH turns
 * every new chunk into LODs as it's made, on its own threads, competing with the generation; the
 * pregen's LOD phase rebuilds them from disk afterwards anyway. Set through DH's API, so the
 * player's own config file is untouched and {@link #release} hands their values back.
 * Only loaded when Distant Horizons is.
 */
final class DhThrottle {
    private DhThrottle() {
    }

    static void engage(int threads, double ratio) {
        var mt = DhApi.Delayed.configs.multiThreading();
        mt.threadCount().setValue(threads);
        mt.threadRuntimeRatio().setValue(ratio);
    }

    static void release() {
        var mt = DhApi.Delayed.configs.multiThreading();
        mt.threadCount().clearValue();
        mt.threadRuntimeRatio().clearValue();
    }
}
