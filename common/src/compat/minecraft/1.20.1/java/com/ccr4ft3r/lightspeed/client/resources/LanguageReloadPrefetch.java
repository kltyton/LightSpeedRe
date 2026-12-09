package com.ccr4ft3r.lightspeed.client.resources;

import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Coordinates thread-safe background preparation for {@link ClientLanguage}: detects third-party
 * mixins on {@code ClientLanguage} and pre-reads language resource payloads off-thread so
 * third-party language hooks still run on the render thread during Apply without disk I/O stalls.
 */
public final class LanguageReloadPrefetch {
    private static final int MAX_PREFETCH_BYTES = 16 * 1024 * 1024;
    private static final String LIGHTSPEED_PACKAGE = "com.ccr4ft3r.lightspeed.";
    private static final String LIGHTSPEED_OCULUS_MIXIN =
            "com.ccr4ft3r.lightspeed.mixin.compat.oculus.OculusClientLanguageMixin";
    private static final String IRIS_CLIENT_LANGUAGE_MIXIN =
            "net.irisshaders.iris.mixin.MixinClientLanguage";

    private static final class SafetyHolder {
        private static final boolean DIRECT_LOAD_SAFE = inspectClientLanguageMixins();
    }

    private final Map<ResourceLocation, List<Resource>> stacks;

    private LanguageReloadPrefetch(Map<ResourceLocation, List<Resource>> stacks) {
        this.stacks = stacks;
    }

    public static boolean supportsDirectBackgroundLoad() {
        return SafetyHolder.DIRECT_LOAD_SAFE;
    }

    private static boolean inspectClientLanguageMixins() {
        boolean hasOculusMixin = false;
        boolean hasLightspeedOculusPatch = false;
        try {
            for (Method method : ClientLanguage.class.getDeclaredMethods()) {
                MixinMerged merged = method.getAnnotation(MixinMerged.class);
                if (merged == null) {
                    continue;
                }
                String mixin = merged.mixin();
                if (mixin.startsWith(LIGHTSPEED_PACKAGE)) {
                    if (LIGHTSPEED_OCULUS_MIXIN.equals(mixin)) {
                        hasLightspeedOculusPatch = true;
                    }
                    continue;
                }
                if (IRIS_CLIENT_LANGUAGE_MIXIN.equals(mixin)) {
                    hasOculusMixin = true;
                    continue;
                }
                return false;
            }
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
        return !hasOculusMixin || hasLightspeedOculusPatch;
    }

    public static LanguageReloadPrefetch prefetch(ResourceManager resourceManager, List<String> loadOrder) {
        Set<String> namespaces = resourceManager.getNamespaces();
        Map<ResourceLocation, List<Resource>> prefetched = new ConcurrentHashMap<>(
                Math.max(16, namespaces.size() * Math.max(1, loadOrder.size())));
        for (String langCode : loadOrder) {
            String relativePath = String.format(Locale.ROOT, "lang/%s.json", langCode);
            for (String namespace : namespaces) {
                ResourceLocation location = ResourceLocation.tryBuild(namespace, relativePath);
                if (location == null) {
                    continue;
                }
                try {
                    List<Resource> originalStack = resourceManager.getResourceStack(location);
                    if (originalStack.isEmpty()) {
                        prefetched.put(location, List.of());
                        continue;
                    }
                    List<Resource> wrappedStack = new ArrayList<>(originalStack.size());
                    for (Resource resource : originalStack) {
                        wrappedStack.add(prefetchSingle(resource));
                    }
                    prefetched.put(location, List.copyOf(wrappedStack));
                } catch (RuntimeException ignored) {
                    // Leave unprefetched so render-thread ClientLanguage.loadFrom observes original behavior.
                }
            }
        }
        return new LanguageReloadPrefetch(prefetched);
    }

    private static Resource prefetchSingle(Resource original) {
        byte[] bytes = readBounded(original);
        if (bytes == null) {
            return original;
        }
        AtomicReference<byte[]> payload = new AtomicReference<>(bytes);
        return new Resource(
                original.source(),
                () -> {
                    byte[] cached = payload.getAndSet(null);
                    return cached != null ? new ByteArrayInputStream(cached) : original.open();
                },
                original::metadata
        );
    }

    private static byte[] readBounded(Resource resource) {
        try (InputStream in = resource.open()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(2048);
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > MAX_PREFETCH_BYTES) {
                    return null;
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException ignored) {
            // Leave unprefetched so render-thread ClientLanguage.loadFrom observes the original failure.
            return null;
        }
    }

    public PrefetchedResourceManager wrap(ResourceManager delegate) {
        return new PrefetchedResourceManager(delegate, this.stacks);
    }

    public void clear() {
        this.stacks.clear();
    }

    public static final class PrefetchedResourceManager implements ResourceManager {
        private final ResourceManager delegate;
        private final Map<ResourceLocation, List<Resource>> stacks;

        private PrefetchedResourceManager(ResourceManager delegate, Map<ResourceLocation, List<Resource>> stacks) {
            this.delegate = delegate;
            this.stacks = stacks;
        }

        public void release() {
            this.stacks.clear();
        }

        @Override
        public Set<String> getNamespaces() {
            return delegate.getNamespaces();
        }

        @Override
        public Optional<Resource> getResource(ResourceLocation location) {
            return delegate.getResource(location);
        }

        @Override
        public List<Resource> getResourceStack(ResourceLocation location) {
            List<Resource> prefetched = stacks.remove(location);
            return prefetched != null ? prefetched : delegate.getResourceStack(location);
        }

        @Override
        public Map<ResourceLocation, Resource> listResources(String path, Predicate<ResourceLocation> filter) {
            return delegate.listResources(path, filter);
        }

        @Override
        public Map<ResourceLocation, List<Resource>> listResourceStacks(String path, Predicate<ResourceLocation> filter) {
            return delegate.listResourceStacks(path, filter);
        }

        @Override
        public Stream<PackResources> listPacks() {
            return delegate.listPacks();
        }
    }
}
