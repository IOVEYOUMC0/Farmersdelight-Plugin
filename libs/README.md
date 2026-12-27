# 编译期依赖（不打进插件 jar）

这里的 jar 只用于**离线编译**（Gradle `compileOnly`），不会被打包、重定位或随插件分发。
运行期由服主在 `plugins/` 安装同名插件提供实现。

正因如此，文件名**不带版本号**：升级 fork 时只替换文件并更新本文件，不必改 `build.gradle.kts`。
版本与校验和以下表为准。

## UltimateAdvancementAPI-folia.jar

| 项 | 值 |
|---|---|
| 上游项目 | [frengor/UltimateAdvancementAPI](https://github.com/frengor/UltimateAdvancementAPI) |
| 本地 fork | `IOVEYOUMC0/UltimateAdvancementAPI`（工作区 `UltimateAdvancementAPI/`） |
| fork HEAD | `d16070939949` |
| 版本标识 | POM、API 和 `plugin.yml` 均为 2.8.3。作者为 fren_gor、EscanorTargaryen、HuiDu_OwO |
| sha256 | `271717d3f7a95886f5f7f963a91a1a165e3487974c8bc6720cc4b79b33955430` |
| 字节数 | 663586 |
| 授权 | fork 仓库为 GPL-3.0 全文 + LGPL 附加许可；上游为 LGPL-3.0-or-later。只在本地编译使用，不随本插件分发 |

fork 相对上游的增量（决定本插件能否使用它的原因）：

- 回移上游 2.8.1 的修复；
- **Folia 支持**；
- **自动进度布局**：`util/AdvancementLayout` 与 `AdvancementTab#registerAdvancements(RootAdvancement, Set<BaseAdvancement>, boolean)`；
- **组件标题与描述**：`AdvancementDisplay` 新增接收 `BaseComponent` 标题/描述的构造器，`usesComponentDisplay()` 随之返回 true，界面、toast 与公告都按客户端语言渲染；组件自身没设颜色时补上边框色（与文本构造器的 `defaultColor` 一致，进度界面标题因此随稀有度上色）；文本构造器行为不变；
- **加载完成事件竞态**：玩家在加载延迟内退出或重进时 `TeamProgression` 已失效，`DatabaseManager` 不再构造
  `PlayerLoadingCompletedEvent`（延迟任务里也不再抛 “Player is null”），未领取奖励的重放在失效时直接跳过；
- **同步上游 2.8.2 的 26.3 NMS 修复**：`CraftItemStack.asCraftMirror/asBukkitMirror` 用反射兜底（Paper 改名时不再 `NoSuchMethodError`）；无效背景贴图返回一个无效贴图而不是 `null`（否则客户端不显示标签页）。上游 2.8.2 的 vanilla 进度禁用修复没回移（本服 `disable-vanilla-advancements: false`），3.0 开发线的数据库重构不动；
- **奖励线程归位**：`Advancement#onGrant` 经 `FoliaCompatibility.isOwnedByCurrentRegion` 判断，只在领取者自己的区域线程调 `giveReward`，否则投递到该玩家的实体调度器（未领取补发时领取者可能不是完成线程）；`TaskAdvancement` 同样处理；
- **进度经验**：没有新增 API，FD 在进度对象上覆写上游就有的 `Advancement#giveReward(Player)` 发经验（多任务只在集齐时一次，未领取的完成在补发时同样给），对应原模组的 `rewards.experience`；
- **公告改用原版键**：`Advancement#getAnnounceMessage` 统一按原版 `chat.type.advancement.<task|goal|challenge>` 组装（客户端本地化，方括号取边框色），不再使用 `AdvancementFrameType#getChatText()` 的英文串；悬停文本对文本构造器的显示直接用其`getChatDescription()`（它本身已含标题），不再重复标题行；
- 对照上游 2.x `dev` 的 `ac2d8b7`，新增 26.4、26.4.1 的 `v26_4_R1` 识别。两版复用 26.3 的数据包实现，不自动接受后续补丁。26.2、26.3 可用 CommandAPI 12.1.0，26.4、26.4.1 使用原生 `/uaapi`。指定玩家全名或选择器，`grant` 与 `progression set` 默认给奖，末尾传 `false` 可关闭。
- 玩家数据加载后才进行首次展示与背包扫描。客户端会递归删除子树，移除包只列已发送子树的根。队伍更新按批合并，发包前复核队伍归属。跨区补领奖励沿用现有未领取记录。撤销时先作废旧发奖任务，再通知监听器。回调与持久化之间异常停机仍需核账。

## 升级步骤

1. 核对独立 fork 工作树。指定 JDK 25 并备齐各 NMS 的 Maven 依赖，在该仓执行 `mvn -o -B clean package`。核查所有模块 Surefire XML，失败、错误、跳过都应为零。部分依赖测试可能自行下载 CommandAPI。
2. 用 `Plugin/target/UltimateAdvancementAPI-Plugin-2.8.3.jar` 更新本目录的 `UltimateAdvancementAPI-folia.jar`。比较两份 SHA-256，更新上表、维护说明和事实基线。
3. 在 FD 仓内分别执行普通版、Debug 版完整构建及 `python tools/run_all_checks.py --source-only --quiet`。核对版本识别、首次登录、进度页重建、奖励和冷重启读回。
4. 完整停服，备份玩家数据库，替换 `plugins/` 内唯一一份 UAAPI 插件及对应 FD，完整启动。检查布局模式、客户端语言和进度页。仅更新编译依赖不会改变服务器运行的 UAAPI。

## 兼容性说明

- 本地 fork 对本体和附属页按父链自动布局，标题、说明和公告支持客户端本地化。
- 兼容的官方 2.x 缺少自动布局接口时，FD 调用 `registerAdvancements(root, children)` 并采用声明坐标。缺少组件构造器时按英文回退。完整刷新仅重建 FD 拥有的页。官方版没有静默替换单页的接口，已加载的附属页拒绝同名热替换。
- 是否支持某个服务器版本取决于安装的 UAAPI 构建。上游 2.8.2 的稳定分支没有 26.4 适配。没有加载玩家数据的假人会跳过首次展示。
