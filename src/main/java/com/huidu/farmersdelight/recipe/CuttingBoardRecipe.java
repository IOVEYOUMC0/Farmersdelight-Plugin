package com.huidu.farmersdelight.recipe;

import net.momirealms.craftengine.core.util.Key;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Set;

public record CuttingBoardRecipe(String id, RecipeIngredient input, ItemStack inputDisplay, List<ToolRequirement> tools,
                                 List<ResultEntry> results, String sound, int priority, List<String> discoveryTags) {
    public CuttingBoardRecipe(String id, RecipeIngredient input, ItemStack inputDisplay, List<ToolRequirement> tools,
                             List<ResultEntry> results, String sound, int priority) {
        this(id, input, inputDisplay, tools, results, sound, priority, List.of());
    }

    public CuttingBoardRecipe {
        discoveryTags = List.copyOf(discoveryTags);
    }

    public String getId() {
        return id;
    }

    public RecipeIngredient getInput() {
        return input;
    }

    public ItemStack getInputDisplay() {
        return inputDisplay;
    }

    public List<ToolRequirement> getTools() {
        return tools;
    }

    public List<ResultEntry> getResults() {
        return results;
    }

    public String getSound() {
        return sound;
    }

    public int getPriority() {
        return priority;
    }

    public record ToolRequirement(Key key, boolean tag, Set<Key> excludedItems, Set<Key> excludedTags) {
        public ToolRequirement(Key key) {
            this(key, false, Set.of(), Set.of());
        }

        public ToolRequirement(Key key, Set<Key> excludedItems, Set<Key> excludedTags) {
            this(key, false, excludedItems, excludedTags);
        }

        public ToolRequirement(Key key, boolean tag) {
            this(key, tag, Set.of(), Set.of());
        }

        public ToolRequirement {
            excludedItems = Set.copyOf(excludedItems);
            excludedTags = Set.copyOf(excludedTags);
        }

        public Key getKey() {
            return key;
        }

        public Set<Key> getExcludedItems() {
            return excludedItems;
        }

        public Set<Key> getExcludedTags() {
            return excludedTags;
        }

        public boolean isTag() {
            return tag;
        }

        public RecipeIngredient asIngredient() {
            return tag
                    ? new RecipeIngredient.Tag(key, excludedItems, excludedTags)
                    : new RecipeIngredient.Item(key);
        }
    }

    public record ResultEntry(ItemStack item, double chance) {
        public ResultEntry(ItemStack item) {
            this(item, 1.0d);
        }

        public ItemStack getItem() {
            return item;
        }

        public double getChance() {
            return chance;
        }
    }
}
