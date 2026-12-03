package com.huidu.farmersdelight.recipe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RecipeFileMergeModeTest {
    @TempDir Path temp;

    @Test
    void enablingBackfillRechecksAnUnchangedFileAndDisabledRespectsDeletion() throws Exception {
        Path path = temp.resolve("cooking_pot_recipes.yml");
        Files.writeString(path, "cooking_pot_recipes:\n  soup:\n    cook-time: 100\n");
        String missing = "cooking_pot_recipes.stew.cook-time";
        AtomicInteger merges = new AtomicInteger();

        var disabled = RecipeFileLoader.loadExistingRecipeFile(path.toFile(), false, yaml -> fail());
        assertFalse(disabled.contains(missing));
        var enabled = RecipeFileLoader.loadExistingRecipeFile(path.toFile(), true, yaml -> {
            merges.incrementAndGet();
            yaml.set(missing, 200);
        });
        assertEquals(200, enabled.getInt(missing));
        assertSame(enabled, RecipeFileLoader.loadExistingRecipeFile(path.toFile(), true, yaml -> fail()));
        assertFalse(RecipeFileLoader.loadExistingRecipeFile(path.toFile(), false, yaml -> fail()).contains(missing));
        assertEquals(1, merges.get());
    }
}
