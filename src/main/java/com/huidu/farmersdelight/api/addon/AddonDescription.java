package com.huidu.farmersdelight.api.addon;

import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** FarmersDelight API requirements declared by an addon. */
public record AddonDescription(int minimumApiRevision, Set<String> requiredFeatures) {
    public AddonDescription {
        if (minimumApiRevision < 0) {
            throw new IllegalArgumentException("minimumApiRevision must be non-negative");
        }
        requiredFeatures = requiredFeatures.stream().map(feature -> feature.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        if (requiredFeatures.contains("")) {
            throw new IllegalArgumentException("required feature IDs must be non-blank");
        }
    }

    public boolean supports(int revision, Predicate<String> hasFeature) {
        return revision >= minimumApiRevision && requiredFeatures.stream().allMatch(hasFeature);
    }
}
