package com.ccr4ft3r.lightspeed.mixin.compat;

import com.ccr4ft3r.lightspeed.compat.modernfix.RenderThreadAuditScheduler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Time-slices ModernFix's background Mixin audit on the render thread to preserve GL context without freezing UI. */
@Pseudo
@Mixin(targets = "org.embeddedt.modernfix.util.ClassInfoManager", remap = false)
public abstract class ModernFixAuditMixin {
    @WrapOperation(method = "doClear", at = @At(value = "INVOKE",
            target = "Lorg/spongepowered/asm/mixin/MixinEnvironment;audit()V"), remap = false)
    private static void lightspeed$auditWithRenderContext(MixinEnvironment environment, Operation<Void> original) {
        RenderThreadAuditScheduler.audit(environment, () -> original.call(environment));
    }
}
