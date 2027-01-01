<h1 align="center">
  <img src="assets/logo.png" width="480" alt="Farmer's Delight Community Plugin Edition"><br>
  FarmersDelight Plugin
</h1>

<p align="center">
  <img src="https://img.shields.io/badge/Minecraft-1.21.5%2B-3fb950" alt="Minecraft 1.21.5+">
  <img src="https://img.shields.io/badge/CraftEngine-26.8.2%2B-5865F2" alt="CraftEngine 26.8.2+">
  <img src="https://img.shields.io/badge/Java-21%20%2F%2025-orange" alt="Java 21 / 25">
  <img src="https://img.shields.io/badge/Folia-supported-blueviolet" alt="Folia supported">
  <img src="https://img.shields.io/badge/API-com.huidu.farmersdelight.api-blue" alt="Addon API">
</p>

<p align="center">
  <b>English</b> | <a href="README.zh-cn.md">简体中文</a>
</p>

<p align="center"><i>A CraftEngine-powered Paper/Folia port of the Farmer's Delight mod.</i></p>

---

## About

FarmersDelight is a Paper/Folia plugin port of **Farmer's Delight**, powered by CraftEngine. It adds crops, rich soil, cooking stations, knives, food, recipe discovery, advancements and a public API for addons.

## Features

- CraftEngine items, blocks, models, resource packs and loot integration.
- Cooking pot, cutting board, stove and skillet gameplay.
- Configurable crops, farmland, ropes, mushroom colonies and storage blocks.
- Nourishment, Comfort, food effects and recipe-book integration.
- Folia-safe scheduling and a stable `com.huidu.farmersdelight.api` addon API.
- Optional addons for Brewin' And Chewin', End's Delight, Crabber's Delight, Barbeque's Delight and Villagers' Delight.

Expanded Delight is still being ported and is not part of the released addon set.

## Look up food and prepare a recipe

Hold an ingredient and run `/fd info` to see its uses. Empty your hand and aim at a cooking station or a crop to inspect it. Use `/fd effects farmersdelight:nourishment` to find meals that grant Nourishment. Open an unlocked recipe with `/fd recipe view pot beef_stew`. Try `/fd recipe share pot beef_stew` to preview a card privately, then add an online player's name to send it. A complete pot fill enables repeat filling for the current session.

Enable `food-collection`, `recipe-planner` or `recipe-tracking` individually in `config.yml` for tasting history, ingredient breakdowns or a live checklist. These modules default to off. Use `/fd collection`, `/fd recipe plan pot beef_stew 8` or `/fd track pot beef_stew` to get started. The planner never takes items from your inventory.

Addons can probe `food-information`, `ingredient-protection` and `recipe-planning` via `FarmersDelightApi.get().hasFeature(...)`. Check `FoodRegistry.ready()` before querying its published snapshot.

## Requirements

- Paper or Folia 1.21.5 or newer
- Java 21 for Minecraft 1.21.5–1.21.11; Java 25 for Minecraft 26.1+ (the plugin bytecode targets Java 21)
- CraftEngine 26.8.2 or newer. The default compile target is 26.9.1. Use `-PceVersion=26.12` to build against 26.12.
- Advancement tabs require a separate UltimateAdvancementAPI installation. For 26.4 and 26.4.1, use a build that explicitly supports your server. The local fork supports both in 2.8.3. Check the [build hash and compatibility notes](libs/README.md) before replacing the plugin with the server stopped.

The production jar does not bundle SQLite JDBC. Paper, Folia and their supported forks provide the driver used by
recipe discovery and gameplay statistics. Keep the server runtime intact when testing a first database creation,
shutdown and restart.

### First setup

1. Install CraftEngine, put the FarmersDelight JAR in `plugins/` and start the server. The defaults let you browse recipes with `/fd recipe`.
2. Edit the [main configuration](src/main/resources/config.yml) in `plugins/FarmersDelight/`. To try search, set `enabled` under `recipe-search` to `true`, run `/fd reload config` and test with `/fd recipe search board carrot`.
3. Edit `gui.yml` for layouts, `buff-config.yml` for effects and icons, or `recipes/` for recipes. The [first setup guide](https://github.com/IOVEYOUMC0/FarmersdelightPluginWiKi/blob/main/server-guide/en/first-config.md) lists the right reload for each file, restart requirements and upgrade advice.

### Canvas signs

FD sets `subpacks.canvas_signs` only when it first installs the subpack. It preserves existing settings. If the base pack is enabled and the key is missing, signs default to on when CraftEngine supports them and has enough capacity. Otherwise they default to off. The base pack and signs need at least 2,553 block states, plus room for other packs.

After installation, you manage the switch in `plugins/CraftEngine/resources/farmersdelight/pack.yml` and the subpack files. FD leaves the switch unchanged across CE version and capacity changes. It will not restore deleted keys or files. See the [installation guide](https://github.com/IOVEYOUMC0/FarmersdelightPluginWiKi/blob/main/server-guide/en/install.md).

### Addons and clients

Addon authors can register their minimum FD API revision and required features with `FarmersDelightAddons.register` during enable. Check `addon-descriptions` first. The admin view of `/fd version` uses these declarations. Check `owned-addon-registrations` before registering owner-scoped trades or knife drops, `addon-stats-snapshot` before exposing `DebugToolExtension.metrics()`, and `font-components` before using fractional shifts and indexed glyphs.

For the CraftEngine Client Mod and Jade block names, enable `resource-pack.generate-mod-assets` in CraftEngine's `config.yml`; the content packs ship `configuration/langs.yml` names. Without the client mod, Jade displays the borrowed vanilla block name.

### CraftEngine 26.12 compatibility checks

With CE 26.12, Paper 1.21.5 #114, Paper 26.4.1 #81 and Folia 26.2 #7 passed recipe discovery database creation, write, full shutdown and restart checks. On Paper 26.4.1, CE logged an upstream Brigadier registration warning. FD commands and storage remained available.

Local runs on Paper 26.4 build 71 and 26.4.1 build 81 used WorldEdit 7.4.7 Beta 1. Purpur 26.3 build 2660 used FAWE 2.16.3. Both editor APIs copied a cooking pot, cutting board and skillet into loaded chunks with async snapshot saving enabled. Native container reads matched the expected items before and after restart. A separate storage check on 26.4.1 confirmed that a later inventory edit left the submitted snapshot intact.

On both Paper builds, `/fd version` reported seven addon descriptions, including the template and the optional VillagersDelight integration. Server checks covered VillagersDelight backpack padding and wheat planting, a CrabbersDelight book round trip, and WorldEdit copying a BrewinAndChewin keg. Independent keg inventories survived a restart. Disabling the seven plugins removed their descriptions, registered block namespaces, trades and knife drops. Restart the server before enabling them again.

With `resource-pack.generate-mod-assets: true`, the generated English and Simplified Chinese names matched all 393 blocks and 3,472 block states in the tested pack set. RusticDelight used the updated pack directory alongside CornDelight. Client display in Jade remains unverified.

The Java 26.2 client loaded the generated pack on the isolated Folia server. In Simplified Chinese, searching for
`胡萝卜` found beef stew. Opening the recipe, returning to the list, marking it as a favorite and previewing the
clear confirmation all worked. A separate Geyser test loaded the converted pack on the server. Bedrock login and
rendering, the remaining HUD and animation checks, and Folia cross-region interactions under load still need testing.

### Station delivery and reconciliation

Both manual and dispenser cutting check recipe conditions. Dispensers pass a null player. If every rolled stack is refused, the board restores the input or records it for review if the original board changed. A missed chance roll still consumes one serving. Partial and uncertain deliveries consume the reservation without replay or full delivery rewards.

Handheld cooking refunds only the original slot. A refused pot remainder does not restart a completed recipe. Reconcile records in `station-drop-recovery/` against the location, player inventory and nearby drops before compensating. Some records represent uncertain outcomes. Never replay the directory automatically.

## Documentation

The complete player, server, addon and API documentation is maintained in the [FarmersdelightPluginWiKi](https://github.com/IOVEYOUMC0/FarmersdelightPluginWiKi) repository. It can be connected to GitBook through its GitHub integration.

Drink food defaults and cider duration were checked in a local verification round; those records are kept outside this repository. Existing CE files require merging; numeric checks do not prove equivalence of all effects or gameplay.

## Building

```text
./gradlew build
```

The build resolves CraftEngine 26.9.1 from its official Maven repository; pass `-PceVersion=<version>` to compile against another release, or `-PceJar=<plugin.jar>` (also `FARMERSDELIGHT_CE_JAR`) and optionally `-PceLibraries=<directory>` to use a local CraftEngine build.

`build` produces two artifacts in `build/libs/`: the runnable plugin (`farmersdelight-<version>.jar`, the shadow jar) and the addon-facing api-only jar (`farmersdelight-plugin-<version>-api.jar`, and the same content as the module's plain `farmersdelight-plugin-<version>.jar`), which contains only `com.huidu.farmersdelight.api.**`. The api is also published under the coordinates `com.huidu.farmersdelight:farmersdelight-plugin:<version>`.

Use a sibling checkout (`../FarmersDelight`) or `-PfarmersDelightSource=<checkout>` for composite builds. Without a checkout, official addons try Maven Local and then the matching FD Git tag. The template pins a public revision. Offline builds require dependencies in cache or a local source.

### Versioning and diagnostics

Change only [gradle/version.properties](gradle/version.properties) for the plugin version. Use SemVer: increment major for breaking contracts, minor for compatible functionality, patch for fixes. Allowed previews are `-alpha.N`, `-beta.N` and `-rc.N` with N starting at 1. Use the exact FD version as the release tag. Never move a published tag. Addons maintain their own versions and check API revision and features.

Gradle generates descriptors and manifest metadata. `-PbuildNumber=142` overrides CI, local builds default to `local`, and unavailable Git metadata to `unknown`. Use `/fd version` for version and environment, `/fd stats` for runtime data. Only admins get full diagnostics. Check packages with `./gradlew clean build generatePomFileForFarmersdelightApiPublication` and `python tools/check_build_metadata.py . --pom`.

## Finding recipes and checking the server

Use `/fd recipe` to browse recipes. Search and favorites are separate modules, both **off by default**. Set either switch to `true` in `plugins/FarmersDelight/config.yml` and run `/fd reload config`. Browsing, ingredient filters and filling work with both modules off.

- **Search** (`recipe-search.enabled`) lets you run `/fd recipe hand pot` for a held ingredient or `/fd recipe search board carrot` for the cutting board. Search checks recipe IDs, result and ingredient names, tag IDs and the first four preview names per tag. Use hand search for other substitutes.
- **Favorites** (`recipe-favorites.enabled`) lets you right-click a recipe to save it and records recently viewed recipes. Run `/fd recipe favorites` or `/fd recipe recent` for the pot, or append `board` for the cutting board. Turning this module off preserves both lists and stops recording views.

Hidden favorites still count toward the limit. To clear your favorites for one station, run `/fd recipe favorites clear pot` or `/fd recipe favorites clear board` with the favorites module enabled and confirm within 30 seconds. Recent entries stay intact.

Open a recipe from the cooking pot. Click the down arrow for one batch or Shift + left-click for multiple full batches. Only Shift + right-click adds ingredients when a batch is incomplete. Unrelated ingredients return to your inventory first. If they do not fit, nothing moves. Filters check supplies, first-batch slots and return space. Filling also checks the recipe that would actually cook. If later servings would switch dishes, the pot reduces the batch count or cancels the transfer.

`/fd version` and `/fd stats doctor` count enabled registered addons, disabled addons and dependent plugins separately. Addons without an API declaration have their own count. Admins can run `/fd stats doctor` in game or in the console for a read-only check of recipe loading, discovery storage, pending restarts and recovery files. Use `/fd stats profile 600 recipe_fill` while filling a pot, then inspect `/fd stats details`. For recipe viewer rendering, sample `gui_refresh` separately.

## Credits

The mod this plugin ports is **Farmer's Delight**, by **vectorwing**, distributed under the **MIT** licence:

- Modrinth: https://modrinth.com/mod/farmers-delight
- Source: https://github.com/vectorwing/FarmersDelight

Ported textures, recipes, values and gameplay behaviour keep the upstream author's copyright and their MIT
licence; the MIT notice that ships inside the jar is `src/main/resources/NOTICE.txt`, and this repository's
own attribution table is [NOTICE.md](NOTICE.md).

This plugin is an independent Paper/Folia port of that mod. It is not affiliated with, endorsed by or
maintained by the upstream author.

## License

GNU Affero General Public License v3.0 only. See [LICENSE](LICENSE).

The plugin is fully open source: the recipe editor, recipe-to-recipe jumps and handheld skillet cooking are all in this repository. You may use, modify and redistribute it, including for a fee, as long as AGPL-3.0 is honoured: keep the copyright and licence notices, ship the complete corresponding source of the version you distribute, license your modified version under AGPL-3.0, and if you run a modified version as a network service, offer its source to the users of that service.

Third-party content (the ported Farmer's Delight assets and the bundled libraries, all MIT) keeps its own notices; see [NOTICE.md](NOTICE.md).

This repository is the only source of the plugin. Builds published by anyone else, with or without added code, are not ours.
