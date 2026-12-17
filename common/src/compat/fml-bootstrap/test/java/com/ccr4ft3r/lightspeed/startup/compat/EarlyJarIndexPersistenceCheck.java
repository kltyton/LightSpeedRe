package com.ccr4ft3r.lightspeed.startup.compat;

import com.ccr4ft3r.lightspeed.startup.bootstrap.index.EarlyZipResourceIndex;
import com.ccr4ft3r.lightspeed.startup.compat.EarlyModPackIndexEngine.ModPackIndex;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class EarlyJarIndexPersistenceCheck {
    private static final String OLD = "assets/fixture/models/a.json";
    private static final String NEW = "assets/fixture/models/b.json";

    private EarlyJarIndexPersistenceCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path instance = Files.createTempDirectory("lightspeed-index-test-");
        String originalWorkingDirectory = System.getProperty("user.dir");
        try {
            System.setProperty("user.dir", instance.toString());
            checkReplacement(instance);
            System.out.println("EARLY_JAR_INDEX_PERSISTENCE_OK");
        } finally {
            System.setProperty("user.dir", originalWorkingDirectory);
            try (var paths = Files.walk(instance)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private static void checkReplacement(Path instance) throws Exception {
        Path jar = Files.createDirectory(instance.resolve("mods")).resolve("fixture.jar");
        Path marker = Files.createDirectory(instance.resolve("config"))
                .resolve("lightspeed-disable-early-disk-indexes");
        Path zipCache = instance.resolve("lightspeed-cache/early-zip-index-v2.bin");
        Path packCache = instance.resolve("lightspeed-cache/mod-pack-index-v1.bin");
        writeJar(jar, OLD);
        FileTime savedTime = Files.getLastModifiedTime(jar);
        long savedSize = Files.size(jar);

        Class<?> zipStore = Class.forName("com.ccr4ft3r.lightspeed.startup.bootstrap.index.EarlyZipIndexStore");
        Class<?> cachedArchive = Class.forName(zipStore.getName() + "$CachedArchive");
        var archiveConstructor = cachedArchive.getDeclaredConstructor(long.class, long.class, String[].class);
        archiveConstructor.setAccessible(true);
        Method loadZip = method(zipStore, "load", Path.class);
        Method saveZip = method(zipStore, "save", Path.class, Map.class);
        Method loadPack = method(ModPackIndexStore.class, "load", Path.class);
        Method savePack = method(ModPackIndexStore.class, "save", Path.class);
        // Drive both disk callbacks synchronously without running their independent async workers.
        var packEntriesField = ModPackIndexStore.class.getDeclaredField("ENTRIES");
        packEntriesField.setAccessible(true);
        Map<?, ?> packEntries = (Map<?, ?>) packEntriesField.get(null);
        ModPackIndex index = new ModPackIndex(jar, Set.of(), Set.of(), false,
                Map.of(), Map.of(), null, null);
        Map<String, ?> zipSnapshot = Map.of(EarlyZipResourceIndex.normalizeKey(jar),
                archiveConstructor.newInstance(savedSize, savedTime.toMillis(), new String[]{OLD}));
        saveZip.invoke(null, instance, zipSnapshot);
        ModPackIndexStore.record(jar, true, index, new String[]{OLD});
        savePack.invoke(null, instance);
        packEntries.clear();

        require(((Map<?, ?>) loadZip.invoke(null, instance)).size() == 1, "default zip store did not reload");
        loadPack.invoke(null, instance);
        require(Arrays.equals(ModPackIndexStore.rawEntries(jar), new String[]{OLD}),
                "default pack store did not reload");
        packEntries.clear();
        byte[] originalZipIndex = Files.readAllBytes(zipCache);
        byte[] originalPackIndex = Files.readAllBytes(packCache);

        writeJar(jar, NEW);
        Files.setLastModifiedTime(jar, savedTime);
        require(Files.size(jar) == savedSize && Files.getLastModifiedTime(jar).equals(savedTime),
                "fixture must keep file size and modification time");
        Files.createFile(marker);

        require(((Map<?, ?>) loadZip.invoke(null, instance)).isEmpty(), "zip store reused its old catalog");
        loadPack.invoke(null, instance);
        require(ModPackIndexStore.rawEntries(jar) == null, "pack store reused its old catalog");
        String[] liveEntries = EarlyZipResourceIndex.readNonClassEntries(jar);
        require(Arrays.equals(liveEntries, new String[]{NEW}), "fallback did not discover the updated asset");

        ModPackIndexStore.record(jar, true, index, liveEntries);
        require(Arrays.equals(ModPackIndexStore.rawEntries(jar), liveEntries), "in-memory reuse was disabled");
        savePack.invoke(null, instance);
        saveZip.invoke(null, instance, zipSnapshot);
        require(Arrays.equals(Files.readAllBytes(zipCache), originalZipIndex), "disabled zip store overwrote cache");
        require(Arrays.equals(Files.readAllBytes(packCache), originalPackIndex), "disabled pack store overwrote cache");
        Files.delete(zipCache);
        Files.delete(packCache);
        saveZip.invoke(null, instance, zipSnapshot);
        savePack.invoke(null, instance);
        require(!Files.exists(zipCache) && !Files.exists(packCache), "disabled store created a new disk cache");
    }

    private static Method method(Class<?> declaringClass, String name, Class<?>... types) throws Exception {
        Method method = declaringClass.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    private static void writeJar(Path path, String entryName) throws Exception {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            ZipEntry entry = new ZipEntry(entryName);
            entry.setTime(1700000000000L);
            zip.putNextEntry(entry);
            zip.write("{}\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
