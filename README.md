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

## Requirements

- Paper or Folia 1.21.5 or newer
- Java 21 for Minecraft 1.21.5–1.21.11; Java 25 for Minecraft 26.1+ (the plugin bytecode targets Java 21)
- CraftEngine 26.8.2 or newer (compiled against 26.9.1; 26.8.2, 26.9 and 26.9.1 have their referenced symbols checked, 26.9.1 has a Paper 1.21.5 startup record; other combinations still need live verification)

Install CraftEngine first, then place the FarmersDelight jar in `plugins/`. Use `/fd reload` for plugin configuration and `/ce reload` after changing CraftEngine resources.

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
