package com.ccr4ft3r.lightspeed.mixin.client;

import com.ccr4ft3r.lightspeed.client.texture.ParallelMipmapSupport;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Parallelizes the sprite mipmap loop inside SpriteLoader.stitch using the exact mipLevel and
 * stitched sprite map handed to SpriteLoader.Preparations (preserving Forge/mod mipmap clamping).
 */
@Mixin(SpriteLoader.class)
public abstract class SpriteLoaderMipmapMixin {

    @WrapOperation(
            method = "stitch",
            at = @At(value = "INVOKE",
                    target = "Ljava/util/concurrent/CompletableFuture;runAsync(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")
    )
    private CompletableFuture<Void> lightspeed$deferMipmapsForParallelDispatch(
            Runnable runnable,
            Executor executor,
            Operation<CompletableFuture<Void>> original,
            @Share("deferredFuture") LocalRef<CompletableFuture<Void>> deferredFuture,
            @Share("deferredRunnable") LocalRef<Runnable> deferredRunnable,
            @Share("deferredExecutor") LocalRef<Executor> deferredExecutor,
            @Share("deferredOriginal") LocalRef<Operation<CompletableFuture<Void>>> deferredOriginal) {
        if (!ParallelMipmapSupport.enabled()) {
            return original.call(runnable, executor);
        }
        CompletableFuture<Void> placeholder = new CompletableFuture<>();
        deferredFuture.set(placeholder);
        deferredRunnable.set(runnable);
        deferredExecutor.set(executor);
        deferredOriginal.set(original);
        return placeholder;
    }

    @WrapOperation(
            method = "stitch",
            at = @At(value = "NEW",
                    target = "(IIILnet/minecraft/client/renderer/texture/TextureAtlasSprite;Ljava/util/Map;Ljava/util/concurrent/CompletableFuture;)Lnet/minecraft/client/renderer/texture/SpriteLoader$Preparations;")
    )
    private SpriteLoader.Preparations lightspeed$launchParallelMipmapsWithActualLevel(
            int width,
            int height,
            int mipLevel,
            TextureAtlasSprite missing,
            Map<ResourceLocation, TextureAtlasSprite> regions,
            CompletableFuture<Void> readyForUpload,
            Operation<SpriteLoader.Preparations> original,
            @Share("deferredFuture") LocalRef<CompletableFuture<Void>> deferredFuture,
            @Share("deferredRunnable") LocalRef<Runnable> deferredRunnable,
            @Share("deferredExecutor") LocalRef<Executor> deferredExecutor,
            @Share("deferredOriginal") LocalRef<Operation<CompletableFuture<Void>>> deferredOriginal) {
        CompletableFuture<Void> placeholder = deferredFuture.get();
        if (placeholder == null) {
            return original.call(width, height, mipLevel, missing, regions, readyForUpload);
        }
        CompletableFuture<Void> actualFuture;
        if (mipLevel > 0 && regions != null && !regions.isEmpty()) {
            actualFuture = ParallelMipmapSupport.increaseMipLevelsAsync(regions, mipLevel);
        } else {
            Operation<CompletableFuture<Void>> runAsyncOriginal = deferredOriginal.get();
            actualFuture = runAsyncOriginal.call(deferredRunnable.get(), deferredExecutor.get());
        }
        actualFuture.whenComplete((ignored, error) -> {
            if (error != null) {
                placeholder.completeExceptionally(error);
            } else {
                placeholder.complete(null);
            }
        });
        CompletableFuture<Void> resultFuture = readyForUpload == placeholder ? actualFuture : readyForUpload;
        return original.call(width, height, mipLevel, missing, regions, resultFuture);
    }
}
