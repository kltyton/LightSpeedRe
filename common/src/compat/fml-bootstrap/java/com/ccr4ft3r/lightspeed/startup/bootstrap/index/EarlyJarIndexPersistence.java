package com.ccr4ft3r.lightspeed.startup.bootstrap.index;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Reads a pack-local opt-out before the regular loader configuration is available. */
public final class EarlyJarIndexPersistence {
    private static final String OPT_OUT = "config/lightspeed-disable-early-disk-indexes";

    private EarlyJarIndexPersistence() {
    }

    public static boolean enabled(Path instanceDirectory) {
        if (instanceDirectory == null) {
            return false;
        }
        try {
            // Only use a persisted index when the marker is known to be absent.
            return Files.notExists(instanceDirectory.resolve(OPT_OUT), LinkOption.NOFOLLOW_LINKS);
        } catch (SecurityException denied) {
            return false;
        }
    }
}
