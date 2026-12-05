"""Extract inventory criteria for recipes present in the FD workspace."""

import argparse
import itertools
import json
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "FarmersDelight/src/main/resources/recipes/discovery_triggers.json"
PROJECTS = {
    "FarmersDelight-1.21": "FarmersDelight/src/main/resources",
    "BarbequesDelight": "BarbequesDelight/src/main/resources",
    "Crabbers-Delight": "CrabbersDelight/src/main/resources",
    "FruitsDelight": "FruitsDelightPlugin/src/main/resources",
    "RusticDelight": "packs/RusticDelight",
    "Corn-Delight-upstream": "packs/corndelight",
    "MoreDelight": "packs/MoreDelight",
}
NATIVE_TYPES = {"shaped", "shapeless", "smelting", "blasting", "smoking", "campfire_cooking",
                "stonecutting", "smithing_transform"}
STATIONS = {
    "farmersdelight:cooking": ("farmersdelight:cooking_pot", {"cooking_recipes", "cooking_pot_recipes"}, "cooking/"),
    "farmersdelight:cutting": ("farmersdelight:cutting_board", {"cutting_recipes", "cutting_board_recipes"}, "cutting/"),
    "barbequesdelight:grilling": ("barbequesdelight:grilling", {"grilling_recipes"}, ""),
    "barbequesdelight:skewering": ("barbequesdelight:skewering", {"skewering_recipes"}, ""),
}


def data_files(source, folders):
    for file in sorted(source.rglob("*.json")):
        parts = file.relative_to(source).parts
        for i, part in enumerate(parts[:-3]):
            if part == "data" and parts[i + 2] in folders:
                yield parts[i + 1], file, "/".join(parts[i + 3:]).removesuffix(".json")
                break


def canonical(value):
    if value.startswith("corn_delight:"):
        return value.replace("corn_delight:", "corndelight:", 1)
    return value


def criteria(advancement, recipe_id):
    # Generated recipe advancements use a single OR group. A recipe-unlocked criterion
    # is already fulfilled when the vanilla recipe is granted by any other means.
    requirements = advancement.get("requirements", [])
    if len(requirements) != 1 or set(requirements[0]) != advancement["criteria"].keys():
        raise ValueError(f"{recipe_id}: unsupported advancement requirements")
    rules = set()
    for rule in advancement["criteria"].values():
        trigger = rule["trigger"]
        conditions = rule.get("conditions", {})
        if trigger == "minecraft:recipe_unlocked" and (
            conditions.get("recipe") == recipe_id or conditions.get("recipes") in (recipe_id, [recipe_id])
        ):
            continue
        if trigger != "minecraft:inventory_changed" or set(conditions) != {"items"}:
            raise ValueError(f"{recipe_id}: unsupported trigger {rule}")
        selectors = []
        for predicate in conditions["items"]:
            if predicate.keys() == {"tag"}:
                options = ["#" + canonical(predicate["tag"])]
            elif predicate.keys() in ({"items"}, {"item"}):
                items = predicate.get("items", predicate.get("item"))
                options = [canonical(item) for item in ([items] if isinstance(items, str) else items)]
            else:
                raise ValueError(f"{recipe_id}: unsupported item predicate {predicate}")
            selectors.append(options)
        for conjunction in itertools.product(*selectors):
            if not conjunction or len(set(conjunction)) != len(conjunction):
                raise ValueError(f"{recipe_id}: unsupported empty or overlapping conjunction")
            rules.add(tuple(sorted(conjunction)))
    if not rules:
        raise ValueError(f"{recipe_id}: no inventory rule")
    return sorted(rules)


def local_recipes(base):
    native = {}
    stations = {recipe_type: {} for recipe_type in STATIONS}
    for file in sorted(base.rglob("*.yml")):
        config = yaml.safe_load(file.read_text(encoding="utf-8-sig"))
        if not isinstance(config, dict):
            continue
        for recipe_id, recipe in (config.get("recipes") or {}).items():
            if isinstance(recipe, dict) and recipe.get("type") in NATIVE_TYPES:
                native[recipe_id] = recipe["type"]
        for recipe_type, (_, sections, _) in STATIONS.items():
            for section in sections:
                for recipe_id, recipe in (config.get(section) or {}).items():
                    if isinstance(recipe, dict):
                        output = result_id(recipe)
                        # The skewering book uses the output item as the recipe ID.
                        key = output if recipe_type == "barbequesdelight:skewering" else recipe_id
                        if key is not None:
                            stations[recipe_type][key] = output
    return native, stations


def result_id(recipe):
    result = recipe.get("result", recipe.get("output"))
    if isinstance(result, dict):
        result = result.get("id", result.get("item"))
    return canonical(result) if isinstance(result, str) else None


def extract(project, base):
    source = ROOT / "Reference" / project / "src"
    upstream = {
        f"{namespace}:{path}": json.loads(file.read_text(encoding="utf-8-sig"))
        for namespace, file, path in data_files(source, {"recipe", "recipes"})
    }
    native, stations = local_recipes(ROOT / base)
    matched_native = {}
    matched_stations = {}
    for namespace, file, path in data_files(source, {"advancement", "advancements"}):
        if not path.startswith("recipes/") or namespace == "minecraft":
            continue
        advancement = json.loads(file.read_text(encoding="utf-8-sig"))
        for upstream_id in advancement.get("rewards", {}).get("recipes", []):
            recipe_id = canonical(upstream_id)
            recipe = upstream.get(upstream_id)
            if recipe is None and project == "Corn-Delight-upstream":
                # Some Corn Delight advancements omit the cooking/ directory from the reward.
                ns, name = upstream_id.split(":", 1)
                recipe = upstream.get(f"{ns}:cooking/{name}")
            if recipe is None:
                continue
            recipe_type = recipe["type"]
            local_type = native.get(recipe_id)
            if local_type and recipe_type in {f"minecraft:{local_type}", f"minecraft:crafting_{local_type}"}:
                matched_native[recipe_id] = criteria(advancement, upstream_id)
            if recipe_type in STATIONS:
                station, _, prefix = STATIONS[recipe_type]
                ns, name = recipe_id.split(":", 1)
                name = name.removeprefix(prefix)
                candidates = [recipe_id, f"{ns}:{name}"]
                candidates.append(name)
                candidates.append(f"{ns}_{name}")
                local_id = next((item for item in candidates if item in stations[recipe_type]), None)
                if local_id is None and recipe_type == "barbequesdelight:grilling":
                    # Grill entries use the name of the food (e.g. beef) as their local ID.
                    output = result_id(recipe)
                    matching = [key for key, item in stations[recipe_type].items() if item == output and item]
                    if len(matching) == 1:
                        local_id = matching[0]
                if local_id is not None:
                    matched_stations[f"{station} {local_id}"] = criteria(advancement, upstream_id)
    return matched_native, matched_stations


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Check the bundled file without writing it")
    native, stations = {}, {}
    for project, base in PROJECTS.items():
        native_rules, station_rules = extract(project, base)
        native.update(native_rules)
        stations.update(station_rules)
        print(f"{project}: {len(native_rules)} vanilla, {len(station_rules)} FD")
    # Keep each recipe's predicates together on one readable line.
    def block(entries):
        return ",\n".join(f"    {json.dumps(key)}: {json.dumps(value)}" for key, value in sorted(entries.items()))

    text = f'{{\n  "vanilla": {{\n{block(native)}\n  }},\n  "stations": {{\n{block(stations)}\n  }}\n}}\n'
    if parser.parse_args().check:
        if OUTPUT.read_text(encoding="utf-8") != text:
            parser.error("Bundled rules differ from the extracted criteria")
    else:
        OUTPUT.write_text(text, encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
