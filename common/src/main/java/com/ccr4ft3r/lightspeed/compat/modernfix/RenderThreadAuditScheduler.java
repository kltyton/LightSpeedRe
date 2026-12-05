package com.ccr4ft3r.lightspeed.compat.modernfix;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.asm.service.MixinService;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.LockSupport;

/**
 * Slices ModernFix's background Mixin audit across short render-thread bursts so classes still
 * load with a valid GL context without stalling the title screen in a single frame.
 */
public final class RenderThreadAuditScheduler {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SLICE_BUDGET_NANOS = 4_000_000L;
    private static final long INTER_SLICE_YIELD_NANOS = 16_000_000L;

    private RenderThreadAuditScheduler() {
    }

    public static void audit(MixinEnvironment environment, Runnable originalAudit) {
        if (RenderSystem.isOnRenderThread()) {
            originalAudit.run();
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            originalAudit.run();
            return;
        }
        if (!minecraft.isRunning()) {
            return;
        }

        IMixinService service = MixinService.getService();
        IClassProvider classProvider = service.getClassProvider();
        IClassTracker classTracker = service.getClassTracker();
        List<String> pending = collectUnhandledTargets(environment, classTracker);

        long startNanos = System.nanoTime();
        int slices = 0;
        long maxSliceNanos = 0L;
        int loadedTargets = 0;
        int cursor = 0;
        while (cursor < pending.size()) {
            if (!minecraft.isRunning()) {
                return;
            }
            int start = cursor;
            int[] state = {start, 0};
            long[] sliceNanos = {0L};
            runOnRenderThread(minecraft, () -> {
                long sliceStart = System.nanoTime();
                long deadline = sliceStart + SLICE_BUDGET_NANOS;
                int index = start;
                int loaded = 0;
                while (index < pending.size()) {
                    String target = pending.get(index++);
                    if (classTracker != null && classTracker.isClassLoaded(target)) {
                        continue;
                    }
                    try {
                        classProvider.findClass(target, false);
                        loaded++;
                    } catch (ClassNotFoundException ignored) {
                        // Leave missing optional targets for Mixin's native audit pass to log.
                    }
                    if (System.nanoTime() >= deadline) {
                        break;
                    }
                }
                sliceNanos[0] = System.nanoTime() - sliceStart;
                state[0] = index;
                state[1] = loaded;
            });
            slices++;
            loadedTargets += state[1];
            if (sliceNanos[0] > maxSliceNanos) {
                maxSliceNanos = sliceNanos[0];
            }
            cursor = state[0];
            if (cursor < pending.size()) {
                LockSupport.parkNanos(INTER_SLICE_YIELD_NANOS);
            }
        }

        if (minecraft.isRunning()) {
            long[] finalSliceNanos = {0L};
            runOnRenderThread(minecraft, () -> {
                long finalStart = System.nanoTime();
                originalAudit.run();
                finalSliceNanos[0] = System.nanoTime() - finalStart;
            });
            if (finalSliceNanos[0] > maxSliceNanos) {
                maxSliceNanos = finalSliceNanos[0];
            }
            LOGGER.debug(
                    "Lightspeed sliced ModernFix Mixin audit: pending={} loaded={} slices={} maxSliceMs={} finalAuditMs={} totalMs={}",
                    pending.size(),
                    loadedTargets,
                    slices,
                    maxSliceNanos / 1_000_000L,
                    finalSliceNanos[0] / 1_000_000L,
                    (System.nanoTime() - startNanos) / 1_000_000L
            );
        }
    }

    /**
     * Reads the active MixinProcessor's unhandled targets via MixinEnvironment.getActiveTransformer().
     * MixinProcessor.selectConfigs() removes selected configs from Mixins.getConfigs(), and
     * IMixinTransformer exposes no public accessor for active configs or unhandled targets, so
     * bounded reflection against the active MixinTransformer/MixinProcessor fields is used with a
     * safe fallback to the native single-shot audit if the internal layout differs.
     */
    private static List<String> collectUnhandledTargets(MixinEnvironment environment, IClassTracker classTracker) {
        Object transformer = environment.getActiveTransformer();
        if (transformer == null) {
            return List.of();
        }
        try {
            Field processorField = findField(transformer.getClass(), "processor");
            if (processorField == null || !processorField.trySetAccessible()) {
                return List.of();
            }
            Object processor = processorField.get(transformer);
            if (processor == null) {
                return List.of();
            }
            Field configsField = findField(processor.getClass(), "configs");
            if (configsField == null || !configsField.trySetAccessible()) {
                return List.of();
            }
            List<?> configSnapshot;
            synchronized (processor) {
                Object rawConfigs = configsField.get(processor);
                if (!(rawConfigs instanceof Collection<?> configs) || configs.isEmpty()) {
                    return List.of();
                }
                configSnapshot = new ArrayList<>(configs);
            }
            Set<String> pending = new LinkedHashSet<>();
            Method unhandledMethod = null;
            boolean lookedUpUnhandled = false;
            for (Object config : configSnapshot) {
                if (config == null) {
                    continue;
                }
                if (!lookedUpUnhandled) {
                    lookedUpUnhandled = true;
                    try {
                        Method candidate = config.getClass().getMethod("getUnhandledTargets");
                        if (candidate.trySetAccessible()) {
                            unhandledMethod = candidate;
                        }
                    } catch (ReflectiveOperationException ignored) {
                        unhandledMethod = null;
                    }
                }
                Collection<?> rawTargets = null;
                synchronized (processor) {
                    if (unhandledMethod != null) {
                        Object result = unhandledMethod.invoke(config);
                        if (result instanceof Collection<?> collection) {
                            rawTargets = new ArrayList<>(collection);
                        }
                    } else if (config instanceof IMixinConfig mixinConfig) {
                        rawTargets = new ArrayList<>(mixinConfig.getTargets());
                    }
                }
                if (rawTargets == null) {
                    continue;
                }
                for (Object entry : rawTargets) {
                    if (!(entry instanceof String rawTarget) || rawTarget.isEmpty()) {
                        continue;
                    }
                    String target = rawTarget.indexOf('/') >= 0 ? rawTarget.replace('/', '.') : rawTarget;
                    if (classTracker == null || !classTracker.isClassLoaded(target)) {
                        pending.add(target);
                    }
                }
            }
            return new ArrayList<>(pending);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            LOGGER.debug("Falling back to native render-thread Mixin audit", exception);
            return List.of();
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static void runOnRenderThread(Minecraft minecraft, Runnable action) {
        try {
            minecraft.submit(action).join();
        } catch (CompletionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Error error) {
                throw error;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw exception;
        }
    }
}
