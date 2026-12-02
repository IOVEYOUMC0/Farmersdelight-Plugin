package com.huidu.farmersdelight.api;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiRegistrationContractTest {

    private static final Path PLUGIN = Path.of("src", "main", "java", "com", "huidu", "farmersdelight",
            "FarmersDelightPlugin.java");

    @Test
    void cuttingBoardHandlerRegistrationIsAtomic() throws IOException {
        String source = Files.readString(PLUGIN);
        int start = source.indexOf("public void registerCuttingBoardInteractionHandler");
        int end = source.indexOf("public void unregisterCuttingBoardInteractionHandler", start);
        assertTrue(start >= 0 && end > start, "registration method not found");
        String body = source.substring(start, end);
        assertTrue(body.contains("addIfAbsent(handler)"),
                "the copy-on-write list must insert atomically");
        assertFalse(body.contains("contains(handler)"),
                "a contains-then-add pair lets concurrent registrations duplicate");
    }
}
