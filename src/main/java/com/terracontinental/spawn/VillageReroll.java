package com.terracontinental.spawn;

import com.mojang.logging.LogUtils;
import com.terracontinental.plan.WorldCache;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * "New Villages" on the loading map: the world is made again on the same seed, and the spawn village
 * planner draws its villages with a different salt. The salt is kept in the world, so the plan comes
 * out the same if it is ever worked out again (a mod update), and the hamlets, which keep their
 * distance from the villages, follow.
 */
public final class VillageReroll {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String FILE = "village_salt.txt";

    /** Salt for the next world created in this game, set by the loading screen; 0 = none. */
    private static volatile long pending;

    private VillageReroll() {}

    public static void setPending(long salt) {
        pending = salt;
    }

    /** This world's village salt: the saved one, or the pending one (saved now), or 0. */
    public static synchronized long salt(MinecraftServer server) {
        Path file = WorldCache.file(server, FILE);
        try {
            if (Files.isRegularFile(file)) return Long.parseLong(Files.readString(file).trim());
        } catch (IOException | NumberFormatException e) {
            LOGGER.warn("[spawn-villages] couldn't read {}: {}", file, e.toString());
        }
        long s = pending;
        pending = 0;
        if (s != 0) {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, Long.toString(s));
                LOGGER.info("[spawn-villages] new villages on the same seed: salt {}", s);
            } catch (IOException e) {
                LOGGER.warn("[spawn-villages] couldn't save {}: {}", file, e.toString());
            }
        }
        return s;
    }
}
