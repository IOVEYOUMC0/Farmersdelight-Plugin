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

## 运行要求

- Paper 或 Folia 1.21.5 及以上
- Minecraft 1.21.5–1.21.11 使用 Java 21；Minecraft 26.1+ 使用 Java 25（插件主线字节码目标为 21）
- CraftEngine 26.8.2 及以上（用 26.9.1 编译；26.8.2 / 26.9 / 26.9.1 已做符号核对，其中 26.9.1 有 Paper 1.21.5 启动记录；其余组合仍待实机验证）

先安装 CraftEngine，再将 FarmersDelight 放入 `plugins/`。修改插件配置后使用 `/fd reload`，修改 CraftEngine 资源后使用 `/ce reload`。

附属作者应在启用阶段用 `FarmersDelightAddons.register` 声明最低 FD API 修订与所需能力，先探测 `addon-descriptions`。注册按插件实例归属的交易或刀具掉落前检查 `owned-addon-registrations`，提供 `DebugToolExtension.metrics()` 前检查 `addon-stats-snapshot`，使用小数偏移或行列图标前检查 `font-components`。

使用 CraftEngine 客户端模组并让 Jade 显示方块名时，需在 CraftEngine 的 `config.yml` 开启 `resource-pack.generate-mod-assets`；各内容包已在 `configuration/langs.yml` 提供方块名。未启用客户端模组时 Jade 显示的是借用的原版方块名。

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

手持食材输入 `/fd recipe hand pot` 查厨锅用途，输入 `/fd recipe search board carrot` 查砧板配方。右键配方图标收藏，用 `/fd recipe favorites` 或 `/fd recipe recent` 找回配方。两条指令末尾加 `board` 可切换到砧板记录。

从厨锅打开配方，点击向下箭头填一份，Shift + 左键填多份。缺料时只有 Shift + 右键会放入已有食材。填充前先把不符合配方的原料退回背包，放不下则整次取消。

管理员或控制台用 `/fd stats doctor` 查看配方加载、解锁存储、待重启数据包与恢复文件。执行 `/fd stats profile 600 recipe_fill` 后操作厨锅填充，再看 `/fd stats details`。配方界面绘制可单独采样 `gui_refresh`。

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
