package com.huidu.farmersdelight.listener;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TagDatapackInstallerTest {

    @Test
    void addonRegistrationOrderDoesNotRewriteTheBootstrapCache() {
        var sources = new LinkedHashMap<String, Set<String>>();
        var vegetables = new LinkedHashSet<>(List.of("minecraft:potato", "#c:crops/carrot"));
        sources.put("test:vegetables", vegetables);
        sources.put("test:fruit", Set.of("minecraft:apple"));
        String first = TagDatapackInstaller.renderSources(sources);
        sources.put("test:vegetables", vegetables.reversed());
        assertEquals(first, TagDatapackInstaller.renderSources(sources.reversed()));
        assertTrue(first.contains("#c:crops/carrot"));
    }

    @Test
    void rendersMembersInStableOrder() {
        assertEquals("{\n  \"replace\": false,\n  \"values\": [\n"
                        + "    \"minecraft:apple\",\n"
                        + "    \"minecraft:bread\"\n  ]\n}\n",
                TagDatapackInstaller.renderTag(Set.of("minecraft:bread", "minecraft:apple")));
    }
}
