package com.huidu.farmersdelight.api.buff;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class CustomBuffRegistryIdentityTest {

    @Test
    void unregisteringReplacedInstanceDoesNotRemoveCurrentRegistration() {
        CustomBuff previous = new TestBuff("test:replacement");
        CustomBuff current = new TestBuff("test:replacement");
        CustomBuffRegistry.register(previous);
        try {
            CustomBuffRegistry.register(current);

            CustomBuffRegistry.unregister(previous);

            assertSame(current, CustomBuffRegistry.byId("test:replacement"));
            assertEquals(1L, CustomBuffRegistry.all().stream().filter(buff -> buff == current).count());
            assertFalse(CustomBuffRegistry.all().stream().anyMatch(buff -> buff == previous));

            CustomBuffRegistry.unregister(current);
            assertNull(CustomBuffRegistry.byId("test:replacement"));
            assertFalse(CustomBuffRegistry.all().stream().anyMatch(buff -> buff == current));
        } finally {
            CustomBuffRegistry.unregister(current);
        }
    }

    private record TestBuff(String id) implements CustomBuff {
        @Override
        public boolean isActive(org.bukkit.entity.Player player) {
            return false;
        }

        @Override
        public void remove(org.bukkit.entity.Player player) {
        }
    }
}
