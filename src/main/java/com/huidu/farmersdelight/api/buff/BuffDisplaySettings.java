package com.huidu.farmersdelight.api.buff;

import java.util.Locale;

/** Presentation metadata shared by FarmersDelight's buff HUD and external HUD integrations. */
public record BuffDisplaySettings(
        String icon,
        int priority,
        boolean showDuration,
        boolean showAmplifier,
        String category,
        boolean visible
) {
    public static final BuffDisplaySettings DEFAULT =
            new BuffDisplaySettings("", 0, true, false, "beneficial", true);

    public BuffDisplaySettings {
        icon = icon == null ? "" : icon.trim();
        category = normalizeCategory(category);
    }

    private static String normalizeCategory(String value) {
        if (value == null || value.isBlank()) return "beneficial";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "beneficial", "harmful", "neutral" -> normalized;
            default -> "beneficial";
        };
    }
}
