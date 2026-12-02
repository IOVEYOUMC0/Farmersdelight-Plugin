package com.huidu.farmersdelight.block.behavior;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Locks the completion event outside the two cooking-pot monitors. */
class CookingPotEventDispatchContractTest {

    private static final Path ENTITY = Path.of("src", "main", "java", "com", "huidu", "farmersdelight",
            "block", "behavior", "CookingPotBlockEntity.java");

    @Test
    void completionEventIsNotFiredInsideTheLockedSettlement() throws IOException {
        String source = Files.readString(ENTITY);
        String locked = methodBody(source, "private CookingPotRecipe finishCookingLocked(");
        assertFalse(locked.contains("callEvent"), "no plugin event may run while the pot locks are held");
        assertFalse(locked.contains("fireCookFinished"), "the event dispatch must stay outside the monitors");

        String finish = methodBody(source, "public boolean finishCooking(");
        assertTrue(finish.contains("finishCookingLocked("), "the settlement still runs under both monitors");
        assertTrue(finish.contains("fireCookFinished("), "the completion event runs after the monitors are released");
        assertTrue(finish.indexOf("fireCookFinished(") > finish.indexOf("finishCookingLocked("),
                "the event dispatch must follow the locked settlement");
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method not found: " + signature);
        int open = source.indexOf('{', start);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            if (source.charAt(i) == '{') {
                depth++;
            } else if (source.charAt(i) == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(open, i + 1);
                }
            }
        }
        throw new AssertionError("unbalanced method: " + signature);
    }
}
