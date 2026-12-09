package com.ccr4ft3r.lightspeed.client.resources;

import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.List;
import java.util.Map;

public record PreparedLanguageReload(
        ResourceManager resourceManager,
        String selectedCode,
        Map<String, LanguageInfo> languages,
        List<String> loadOrder,
        boolean bidirectional,
        ClientLanguage clientLanguage,
        LanguageReloadPrefetch prefetchedResources
) {
    public static final PreparedLanguageReload FAILED = new PreparedLanguageReload(
            null, null, null, List.of(), false, null, null);

    public boolean matchesOrder(List<String> actualOrder, boolean actualBidirectional) {
        return bidirectional == actualBidirectional && loadOrder.equals(actualOrder);
    }

    public void release() {
        if (prefetchedResources != null) {
            prefetchedResources.clear();
        }
    }
}
