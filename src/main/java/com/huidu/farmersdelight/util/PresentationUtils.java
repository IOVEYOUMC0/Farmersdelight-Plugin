package com.huidu.farmersdelight.util;

import net.kyori.adventure.text.Component;
import net.momirealms.craftengine.bukkit.api.CraftEngineImages;
import net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine;
import net.momirealms.craftengine.core.font.Image;
import net.momirealms.craftengine.core.plugin.context.SimpleContext;
import net.momirealms.craftengine.core.util.AdventureHelper;
import net.momirealms.craftengine.core.util.FormatUtils;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PresentationUtils {

    private static final Pattern SHIFT_TAG = Pattern.compile("<(?:shift|offset):(-?\\d+(?:\\.\\d{1,2})?)>");
    private static final Pattern IMAGE_TAG = Pattern.compile(
            "<(?:image|glyph):([a-z0-9_./-]+:[a-z0-9_./-]+)(?::(\\d+)(?::(\\d+))?)?>");
    // CE expands large offsets into repeated glyphs. Bound work even for a substituted numeric placeholder.
    private static final int MAX_SHIFT = 65535;

    private PresentationUtils() {
    }

    public static Component render(String template, Player viewer,
                                  Map<String, String> placeholders, Map<String, Component> components) {
        if (template == null) {
            return Component.empty();
        }
        String text = template;
        if (placeholders != null) {
            for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                text = text.replace("{" + entry.getKey() + "}", entry.getValue() == null ? "" : entry.getValue());
            }
        }
        text = ItemUtils.resolveTranslationTags(text, viewer);
        text = resolveGlyphTags(text);
        if (components == null || components.isEmpty()) {
            return Text.deserialize(text);
        }
        return spliceComponents(text, components);
    }

    public static String resolveGlyphTags(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        return replaceImageTags(replaceShiftTags(input));
    }

    public static String shift(int pixels) {
        if (pixels < -MAX_SHIFT || pixels > MAX_SHIFT) return "";
        try {
            BukkitCraftEngine ce = BukkitCraftEngine.instance();
            if (ce != null) {
                return ce.fontManager().createMiniMessageOffsets(pixels);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // CraftEngine font manager unavailable
        }
        return "";
    }

    public static String shift(double pixels) {
        if (!Double.isFinite(pixels) || Math.abs(pixels) > MAX_SHIFT) return "";
        long hundredths = Math.round(Math.abs(pixels) * 100);
        if (hundredths % 100 == 0) return shift((int) Math.round(pixels));
        String amount = (pixels < 0 ? "-" : "") + (hundredths / 100) + "."
                + (hundredths % 100 < 10 ? "0" : "") + (hundredths % 100);
        try {
            if (BukkitCraftEngine.instance() == null) return "";
            // CE's own shift resolver knows the active font mode and the pack's glyph allocation.
            var component = AdventureHelper.deserialize("<shift:" + amount + ">", SimpleContext.EMPTY);
            if (component.font() != null) {
                return FormatUtils.miniMessageFont(AdventureHelper.plainTextContent(component), component.font().asString());
            }
        } catch (RuntimeException | LinkageError unsupported) {
            // Integer-only fonts cannot resolve a decimal shift.
        }
        return shift((int) Math.round(pixels));
    }

    public static String imageGlyph(String glyphId) {
        return imageGlyph(glyphId, 0, 0);
    }

    public static String imageGlyph(String glyphId, int row, int column) {
        if (glyphId == null || row < 0 || column < 0) {
            return "";
        }
        try {
            Image image = CraftEngineImages.byId(Key.of(glyphId));
            if (image != null) {
                return image.miniMessageAt(row, column);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // image not loaded / API unavailable
        }
        return "";
    }

    private static String replaceShiftTags(String text) {
        Matcher matcher = SHIFT_TAG.matcher(text);
        StringBuilder buffer = new StringBuilder();
        while (matcher.find()) {
            String replacement;
            try {
                String amount = matcher.group(1);
                replacement = amount.indexOf('.') < 0 ? shift(Integer.parseInt(amount)) : shift(Double.parseDouble(amount));
            } catch (NumberFormatException e) {
                replacement = "";
            }
            matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    private static String replaceImageTags(String text) {
        Matcher matcher = IMAGE_TAG.matcher(text);
        StringBuilder buffer = new StringBuilder();
        while (matcher.find()) {
            String glyph;
            try {
                int row = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
                int column = matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3));
                glyph = imageGlyph(matcher.group(1), row, column);
            } catch (NumberFormatException overflow) {
                glyph = "";
            }
            matcher.appendReplacement(buffer, Matcher.quoteReplacement(glyph));
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    private static Component spliceComponents(String text, Map<String, Component> components) {
        Component out = Component.empty();
        int i = 0;
        int len = text.length();
        while (i < len) {
            int bestIdx = -1;
            String bestKey = null;
            for (String key : components.keySet()) {
                int idx = text.indexOf("{" + key + "}", i);
                if (idx >= 0 && (bestIdx < 0 || idx < bestIdx)) {
                    bestIdx = idx;
                    bestKey = key;
                }
            }
            if (bestIdx < 0 || bestKey == null) {
                out = out.append(Text.deserialize(text.substring(i)));
                break;
            }
            if (bestIdx > i) {
                out = out.append(Text.deserialize(text.substring(i, bestIdx)));
            }
            Component replacement = components.get(bestKey);
            if (replacement != null) {
                out = out.append(replacement);
            }
            i = bestIdx + bestKey.length() + 2;
        }
        return out;
    }
}
