<h1 align="center">
  <img src="assets/logo.png" width="480" alt="Farmer's Delight Community Plugin Edition"><br>
  FarmersDelight 插件
</h1>

<p align="center">
  <img src="https://img.shields.io/badge/Minecraft-1.21.5%2B-3fb950" alt="Minecraft 1.21.5+">
  <img src="https://img.shields.io/badge/CraftEngine-26.8.2%2B-5865F2" alt="CraftEngine 26.8.2+">
  <img src="https://img.shields.io/badge/Java-21%20%2F%2025-orange" alt="Java 21 / 25">
  <img src="https://img.shields.io/badge/Folia-supported-blueviolet" alt="Folia supported">
  <img src="https://img.shields.io/badge/API-com.huidu.farmersdelight.api-blue" alt="附属 API">
</p>

<p align="center">
  <a href="README.md">English</a> | <b>简体中文</b>
</p>

<p align="center"><i>基于 CraftEngine 的 Farmer's Delight 模组 Paper/Folia 移植。</i></p>

---

## 关于

FarmersDelight 是基于 CraftEngine 的 Farmer's Delight Paper/Folia 移植插件，提供作物、沃土、烹饪工作站、小刀、食物、配方发现、进度以及供附属使用的公共 API。

## 项目内容

- CraftEngine 物品、方块、模型、资源包和战利品整合。
- 厨锅、砧板、炉灶和煎锅玩法。
- 可配置作物、耕地、绳索、蘑菇群落和储物方块。
- 营养、舒适、食物效果和配方书。
- Folia 安全调度，以及稳定的 `com.huidu.farmersdelight.api` 附属 API。
- 支持 Brewin' And Chewin'、End's Delight、Crabber's Delight、Barbeque's Delight 和 Villagers' Delight 等附属。

Expanded Delight 仍在移植，不属于已发布附属。

## 查食物与备料

拿着原料执行 `/fd info` 查看用途，空手对准工作站或作物可检查状态。用 `/fd effects farmersdelight:nourishment` 查找能提供滋养的料理。解锁牛肉炖后，用 `/fd recipe view pot beef_stew` 查看配方，或用 `/fd recipe share pot beef_stew` 私下预览分享卡片。末尾加在线玩家名可定向发送。完整填充厨锅后，本次在线期间可点“再做一次”。

服主可在 `config.yml` 中分别开启默认关闭的 `food-collection`、`recipe-planner` 和 `recipe-tracking`。用 `/fd collection` 浏览品尝记录，`/fd recipe plan pot beef_stew 8` 规划八份牛肉炖，`/fd track pot beef_stew` 追踪材料。规划不会扣除背包物品。

附属可用 `FarmersDelightApi.get().hasFeature(...)` 探测 `food-information`、`ingredient-protection` 和 `recipe-planning`。查询已发布的食物快照前先检查 `FoodRegistry.ready()`。

## 运行要求

- Paper 或 Folia 1.21.5 及以上
- Minecraft 1.21.5–1.21.11 使用 Java 21；Minecraft 26.1+ 使用 Java 25（插件主线字节码目标为 21）
- CraftEngine 最低 26.8.2，默认编译目标为 26.9.1。26.12 的验证范围见下文。
- 启用进度页需要单独安装 UltimateAdvancementAPI。26.4 与 26.4.1 需要明确支持对应服务端的构建，本地 fork 2.8.3 支持这两个版本。核对[兼容性与构建哈希](libs/README.md)后停服更换。

正式 JAR 不再内置 SQLite JDBC。Paper、Folia 及受支持的分支服务端提供配方发现和玩法统计所需的驱动。
验证首次建库、完整停服和重启时请保留服务端运行环境。

### 第一次配置

1. 安装 CraftEngine，将 FarmersDelight JAR 放入 `plugins/` 后完整启动服务器。保留默认值即可用 `/fd recipe` 浏览配方。
2. 在 `plugins/FarmersDelight/` 中按需修改[主配置](src/main/resources/config.yml)。例如在 `recipe-search` 下把 `enabled` 改为 `true`，执行 `/fd reload config`，用 `/fd recipe search board carrot` 验证搜索。
3. 布局改 `gui.yml`，效果和图标改 `buff-config.yml`，配方改 `recipes/`。各文件的生效命令、需要重启的项目和旧服升级说明见[服主配置速查](https://github.com/IOVEYOUMC0/FarmersdelightPluginWiKi/blob/main/server-guide/zh-cn/first-config.md)。

### 粗布告示牌

FD 只在首次释放告示牌子包时设置 `subpacks.canvas_signs`。已有设置原样保留。主包启用且未设置该键时，CE 支持告示牌且容量足够则默认开启，否则默认关闭。主包和告示牌至少需要 2553 个方块状态，其他包另计。

之后请自行管理 `plugins/CraftEngine/resources/farmersdelight/pack.yml` 中的开关和子包文件。升级、降级或调整容量不会改变开关，删除的键和文件也不会补回。详见[安装说明](https://github.com/IOVEYOUMC0/FarmersdelightPluginWiKi/blob/main/server-guide/zh-cn/install.md)。

### 附属和客户端

附属作者应在启用阶段用 `FarmersDelightAddons.register` 声明最低 FD API 修订与所需能力，先探测 `addon-descriptions`。注册按插件实例归属的交易或刀具掉落前检查 `owned-addon-registrations`，提供 `DebugToolExtension.metrics()` 前检查 `addon-stats-snapshot`，使用小数偏移或行列图标前检查 `font-components`。

使用 CraftEngine 客户端模组并让 Jade 显示方块名时，需在 CraftEngine 的 `config.yml` 开启 `resource-pack.generate-mod-assets`；各内容包已在 `configuration/langs.yml` 提供方块名。未启用客户端模组时 Jade 显示的是借用的原版方块名。

### CraftEngine 26.12 兼容性核对

在 CE 26.12 下，Paper 1.21.5 #114、Paper 26.4.1 #81 和 Folia 26.2 #7 均通过配方发现首次建库、写入、完整停服和重启读回检查。Paper 26.4.1 上有 CE 注册 Brigadier 指令的上游警告，FD 指令和上述存储流程仍可用。

本地已在 Paper 26.4 build 71、Paper 26.4.1 build 81 和 Purpur 26.3 build 2660 上使用 CE 26.12 做隔离服启动、工作站复制、异步快照保存和重启读回检查。资源离线解析、CraftEngine Bukkit/Bedrock/Geyser 扩展构建均通过。

Java 26.2 简体中文客户端在隔离 Folia 服加载生成的资源包后，用“胡萝卜”搜到了牛肉炖，已验证收藏、打开详情、返回列表和清空前的确认提示。另一次 Geyser 测试仅确认服务端加载了转换包。基岩版玩家进服与渲染、其余 HUD 和动画效果、Folia 跨区域交互和高负载表现仍待实测。

### 工作站交付与人工核账

砧板手切和发射器都检查配方条件。发射器上下文的玩家为空。所有命中产物明确拒收时，原料退回原板，原板被替换或占用时留档。概率未命中仍按一次切割处理。部分交付或结果未决会消耗该份原料，不重复产出，不发完整交付奖励。

手持煎锅、烤串按原槽补偿。厨锅余物单独核账，不重做已结算的整锅。检查插件数据目录的 `station-drop-recovery/` 时，先核对位置、玩家、库存和落物再决定补发。归档可能记录结果未决的物品，切勿直接批量返还。

## 文档

完整的玩家指南、服主指南、附属指南和 API 文档已迁移到 [FarmersdelightPluginWiKi](https://github.com/IOVEYOUMC0/FarmersdelightPluginWiKi)，该仓库可以通过 GitHub 集成连接到 GitBook。

默认饮品营养与苹果酒时长已在本地验证轮次中核对，记录放在仓库外。已有 CE 文件需合并更新；有害效果、客户端和完整玩法不由数值测试证明。

## 构建

```text
./gradlew build
```

构建使用官方 Maven 的 CraftEngine 26.9.1 API，加 `-PceVersion=<版本>` 可切换 Maven 版本；`-PceJar=<插件.jar>`（或 `FARMERSDELIGHT_CE_JAR`）与可选的 `-PceLibraries=<目录>` 用于本地 CE 构建。

`build` 会在 `build/libs/` 下生成两个产物：可运行的插件本体（`farmersdelight-<版本>.jar`，即 shadow jar）和给附属用的 API-only jar（`farmersdelight-plugin-<版本>-api.jar`，其内容与模块的默认 `farmersdelight-plugin-<版本>.jar` 一致），后者只含 `com.huidu.farmersdelight.api.**`。该 API 以坐标 `com.huidu.farmersdelight:farmersdelight-plugin:<版本>` 发布。

附属优先使用 `-PfarmersDelightSource=<目录>` 或同级 `../FarmersDelight` 做复合构建。五个附属缺少源码时依次尝试 Maven Local、FD 同名 Git 标签。模板锁定公开提交。离线构建须备好依赖缓存或本地源码。

### 版本与诊断

插件版本只在 [gradle/version.properties](gradle/version.properties) 修改。破坏兼容性升主版本，兼容新增功能升次版本，修复升修订版本。预发布仅用 `-alpha.N`、`-beta.N` 或 `-rc.N`，N 从 1 开始。FD 发布标签与完整版本一致，禁止移动旧标签。附属独立升版，以 API 修订及能力探测判断兼容性。

Gradle 生成插件描述符和 Manifest 信息。`-PbuildNumber=142` 可覆盖 CI 构建号，本地默认 `local`，缺失 Git 信息时提交号显示 `unknown`。`/fd version` 查询版本，管理员可看环境诊断，`/fd stats` 查询运行状态。运行 `./gradlew clean build generatePomFileForFarmersdelightApiPublication` 后用 `python tools/check_build_metadata.py . --pom` 校验制品。

## 查找配方与排查问题

输入 `/fd recipe` 浏览配方。搜索和收藏是两个独立模块，**默认都关闭**。在 `plugins/FarmersDelight/config.yml` 中把需要的开关设为 `true`，执行 `/fd reload config` 即可。两个模块都关闭时，仍可浏览配方、按备料情况筛选和填充厨锅。

- **搜索**（`recipe-search.enabled`）开启后，手持食材输入 `/fd recipe hand pot` 查厨锅用途，输入 `/fd recipe search board carrot` 查砧板配方。搜索支持配方 ID、成品名、原料名和标签 ID。标签内只查前四个预览名称，其他替代材料可用手持查询。
- **收藏**（`recipe-favorites.enabled`）开启后，右键配方图标即可收藏，查看详情时会记录最近查看。用 `/fd recipe favorites` 或 `/fd recipe recent` 打开厨锅记录，末尾加 `board` 可切换到砧板记录。关闭模块会停止记录，已有的两份列表都会保留。

隐藏的配方仍占收藏额度。要清空自己某个工作站的收藏，请在收藏模块开启时输入 `/fd recipe favorites clear pot` 或 `/fd recipe favorites clear board`，在 30 秒内确认。最近查看记录会保留。

从厨锅打开配方，点击向下箭头填一份，Shift + 左键填多份。缺料时只有 Shift + 右键会放入已有食材。填充前先把不符合配方的原料退回背包，放不下则整次取消。筛选会检查备料、首份占槽和退料空间。点击填充时还会检查实际配方，若连续制作会变成另一道菜，批量填充会减少份数或取消。

`/fd version` 与 `/fd stats doctor` 分开统计已启用且注册的附属、停用附属和仅依赖 FD 的插件。未声明 API 要求的附属单列。管理员或控制台用 `/fd stats doctor` 查看配方加载、解锁存储、待重启数据包与恢复文件。执行 `/fd stats profile 600 recipe_fill` 后操作厨锅填充，再看 `/fd stats details`。配方界面绘制可单独采样 `gui_refresh`。

## 致谢

本插件移植的上游模组是 **Farmer's Delight**，作者 **vectorwing**，以 **MIT** 许可分发：

- Modrinth：https://modrinth.com/mod/farmers-delight
- 源码：https://github.com/vectorwing/FarmersDelight

搬运的贴图、配方、数值与游戏行为仍归原作者版权所有，按上游的 MIT 许可分发；随 jar 一起发布的
MIT 声明在 `src/main/resources/NOTICE.txt`，本仓库自身的归属表见 [NOTICE.md](NOTICE.md)。

本插件是该模组独立的 Paper/Folia 移植，与上游作者无隶属关系，也未获其背书或维护。

## 授权

GNU Affero General Public License v3.0 only，全文见 [LICENSE](LICENSE)。

本插件**完整开源**：配方编辑器、配方关联跳转、手持煎锅烹饪都在本仓库里。允许使用、修改、再分发
（收费分发也可以），前提是满足 AGPL-3.0：保留版权与授权声明、随分发提供完整对应源码、修改版同样以
AGPL-3.0 授权；**如果把修改版作为网络服务提供给他人使用，还要向该服务的使用者提供源码**。

第三方内容（搬运的 Farmer's Delight 素材、shade 进来的库，均为 MIT）保留各自的声明，见
[NOTICE.md](NOTICE.md)。

本仓库是本插件唯一的源码来源。其他人发布的构建产物（无论有没有加过代码）都与作者无关。
