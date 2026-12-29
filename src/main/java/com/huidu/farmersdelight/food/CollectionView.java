package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.statistics.TasteHistory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

record CollectionView(String filter, String value, Sort sort, int page) {
    enum Sort { ID, COUNT, CATEGORY }
    static final CollectionView ALL = new CollectionView("all", "", Sort.ID, 0);
    static final List<String> FILTERS = List.of("all", "eaten", "uneaten", "category", "addon", "search", "effect");
    record Progress(int eaten, int total) {
        int percent() { return total == 0 ? 0 : (int) (100L * eaten / total); }
    }
    record Summary(FoodIndex index, TasteHistory.Snapshot history, Map<String, Progress> namespaces, boolean recipeAccess) {
        boolean current(FoodIndex snapshot, TasteHistory.Snapshot state, boolean allowed) {
            return index == snapshot && history == state && recipeAccess == allowed;
        }
    }

    static CollectionView parse(String[] args) {
        String key = args[0].toLowerCase(Locale.ROOT);
        if (!FILTERS.contains(key)) return null;
        if (key.equals("all") || key.equals("eaten") || key.equals("uneaten")) {
            return args.length == 1 ? new CollectionView(key, "", Sort.ID, 0) : null;
        }
        if (args.length < 2 || args.length > 2 && !key.equals("search")) return null;
        String value = String.join(" ", List.of(args).subList(1, args.length)).strip().toLowerCase(Locale.ROOT);
        if (value.length() > 96 || value.isBlank()) return null;
        String prefix = key.equals("category") && !value.contains(":") ? "farmersdelight:" : "";
        return new CollectionView(key, prefix + value, Sort.ID, 0);
    }

    CollectionView page(int number) { return new CollectionView(filter, value, sort, number); }

    CollectionView nextSort(boolean tracking) {
        return new CollectionView(filter, value, switch (sort) {
            case ID -> tracking ? Sort.COUNT : Sort.CATEGORY;
            case COUNT -> Sort.CATEGORY;
            case CATEGORY -> Sort.ID;
        }, 0);
    }

    List<String> rows(FoodIndex index, TasteHistory.Snapshot history, FoodOptions.Locked locked,
                      Predicate<FoodProfile> visible) {
        boolean ready = history.state() == TasteHistory.State.READY;
        if (!ready && (filter.equals("eaten") || filter.equals("uneaten"))) return List.of();
        var source = filter.equals("effect") ? index.data().byEffect().getOrDefault(value, List.of()) : index.listed();
        if (filter.equals("all") && sort == Sort.ID && locked != FoodOptions.Locked.HIDDEN) return source;
        var result = new ArrayList<String>();
        for (String id : source) {
            FoodProfile food = index.data().foods().get(id);
            if (!Boolean.TRUE.equals(food.listed())) continue;
            if ((locked == FoodOptions.Locked.HIDDEN || locked == FoodOptions.Locked.UNKNOWN && !filter.equals("all"))
                    && !visible.test(food)) continue;
            if (switch (filter) {
                case "eaten" -> food.tracked() && history.count(id) > 0;
                case "uneaten" -> food.tracked() && history.count(id) == 0;
                case "category" -> food.category().equals(value);
                case "addon" -> food.namespace().equals(value);
                case "search" -> index.search().getOrDefault(id, id).contains(value);
                default -> true;
            }) result.add(id);
        }
        if (sort == Sort.COUNT && ready) result.sort(Comparator.comparingLong(history::count).reversed());
        if (sort == Sort.CATEGORY) result.sort(Comparator.comparing(id -> index.data().foods().get(id).category()));
        return result;
    }

    static Summary summarize(FoodIndex index, TasteHistory.Snapshot history, Predicate<FoodProfile> included) {
        return summarize(index, history, included, true);
    }

    static Summary summarize(FoodIndex index, TasteHistory.Snapshot history, Predicate<FoodProfile> included,
                             boolean allowed) {
        var stats = new HashMap<String, int[]>();
        stats.put("", new int[2]);
        for (String id : index.listed()) {
            FoodProfile food = index.data().foods().get(id);
            if (!Boolean.TRUE.equals(food.tracked()) || !included.test(food)) continue;
            int delta = history.count(id) > 0 ? 1 : 0;
            int[] local = stats.computeIfAbsent(food.namespace(), ignored -> new int[2]);
            local[0] += delta;
            local[1]++;
            stats.get("")[0] += delta;
            stats.get("")[1]++;
        }
        var result = new HashMap<String, Progress>();
        stats.forEach((key, values) -> result.put(key, new Progress(values[0], values[1])));
        return new Summary(index, history, Map.copyOf(result), allowed);
    }
}
