package com.ccr4ft3r.lightspeed.startup.bootstrap.transform;

import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.ITransformerVotingContext;
import cpw.mods.modlauncher.api.TargetType;
import cpw.mods.modlauncher.api.TransformerVoteResult;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;

import java.util.HashSet;
import java.util.Set;

/** NeoForge 1.21.1 adapter for loader-neutral {@link ClassNode} transformers. */
public abstract class CompatClassTransformer implements ITransformer<ClassNode> {
    protected abstract Set<String> targetClassNames();

    protected boolean requiresGameLayerMod() {
        return true;
    }

    /**
     * Returns whether Lightspeed is present in {@code Layer.GAME}. When FML aborts into its error
     * screen because of missing dependencies or duplicate mods, only system mods enter {@code Layer.GAME};
     * skipping transformers that emit references to Lightspeed game-layer helpers prevents secondary
     * {@link NoClassDefFoundError} crashes before the error screen can render.
     */
    public static boolean isLightspeedLoadedInGameLayer() {
        LoadingModList loadingModList = FMLLoader.getLoadingModList();
        return loadingModList == null || loadingModList.getModFileById("lightspeed") != null;
    }

    @Override
    public TransformerVoteResult castVote(ITransformerVotingContext context) {
        return !requiresGameLayerMod() || isLightspeedLoadedInGameLayer()
                ? TransformerVoteResult.YES
                : TransformerVoteResult.NO;
    }

    @Override
    public final TargetType<ClassNode> getTargetType() {
        return TargetType.CLASS;
    }

    @Override
    public final Set<Target<ClassNode>> targets() {
        Set<String> names = targetClassNames();
        Set<Target<ClassNode>> result = new HashSet<>(names.size());
        for (String name : names) {
            result.add(Target.targetClass(name));
        }
        return result;
    }
}
