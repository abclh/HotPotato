# HotPotato 1.0.0

[下载正式版 JAR](https://github.com/abclh/HotPotato/releases/download/v1.0.0/HotPotato-1.0.0.jar) · [MIT 许可证](LICENSE)

Paper 1.21.11 上的“烫手山芋”全局随机匹配小游戏。每局从已登记且启用的地图模板中随机选择，玩家不需要选择固定房间。

## 运行要求

- Paper 1.21.11
- Java 21
- 无第三方插件加载依赖。核心通过 Bukkit 服务管理器获取世界管理实现。未注册 `WorldService` 时可加载、查看帮助和战绩，但无法进入等待房或开局。
- [公开接口文档](API.md) 说明世界服务、匹配与房间控制、状态查询及只读事件。

## 安装

1. 从 [GitHub Releases](https://github.com/abclh/HotPotato/releases/tag/v1.0.0) 下载 `HotPotato-1.0.0.jar`。
2. 将下载的 JAR 放入 Paper 的 `plugins/` 目录。
3. 使用 Java 21 启动 Paper。
4. 首次启动会生成 `config.yml`、`messages.yml`、`matchmaking.yml` 和 `stats.yml`。

如需自行编译，请使用 Java 21 和 Paper API 1.21.11，并在打包时将 `plugin.yml` 中的 `${version}` 替换为 `1.0.0`。仓库主分支仅提供源码、资源和文档，不含构建脚本。

## 工作方式

`matchmaking.yml` 保存等待模板、等待大厅位置、返回点和地图模板。世界必须由世界管理服务管理；配置中保存实际世界名，命令和 Tab 补全同时支持实际名与 alias，玩家界面优先显示 alias。

玩家执行 `/hpl join` 后进入等待房。系统优先把玩家放入人数最多且仍有容量的等待房，尽量先填满已有房间。等待房达到最低人数后进行第一轮等待（`config.yml` 的 `game.waiting-countdown-seconds`）。名单锁定后，从已启用且位置配置完整的地图中随机选择并克隆游戏模板。

每个等待房和正式对局都由世界管理服务创建独立副本：等待副本使用 `hpl_wait_<id>`，正式副本使用 `hpl_game_<模板世界>_<id>`。玩家传送到地图 lobby 后进行第二轮等待（`matchmaking.yml` 的 `second-wait-seconds`），随后开始正常的烫手山芋对局。空闲、异常结束和服务器重启后的无玩家副本会被清理；有待恢复玩家的副本会保留。

## 命令

玩家权限 `hotpotato.play` 默认开放：

- `/hpl join`：加入全局随机等待房。
- `/hpl leave`：退出等待房或当前对局。
- `/hpl spectate-exit`：淘汰后退出原版旁观状态并恢复玩家。
- `/hpl list`：查看动态等待房、转场和进行中的对局。
- `/hpl stats [玩家]`：查看胜负统计。
- `/hpl help`：查看帮助。

管理员权限 `hotpotato.admin` 默认仅限 OP：

- `/hpl wait`：用当前位置同时设置等待模板世界和等待大厅点；当前位置必须是世界管理服务管理的世界。
- `/hpl return`：用当前位置设置随机对局返回点。
- `/hpl waittime <秒>`：设置第二轮等待时间。
- `/hpl check`：检查等待模板、返回点和可用地图是否完整。
- `/hpl map add`：登记当前由世界管理服务管理的世界为地图模板。
- `/hpl map lobby|spawn|pos1|pos2`：在当前已登记地图上记录对应位置。
- `/hpl map list`：列出地图及启用状态。
- `/hpl map enable|disable|remove [世界]`：启用、停用或移除地图。玩家省略世界时使用当前世界；控制台必须明确填写实际名或 alias。
- `/hpl instance list|stop <世界>|cleanup`：查看、停止或清理动态副本。
- `/hpl reload`：重载配置和消息；进行中的对局不会被重置。

所有命令支持 Tab 补全。`/hpl map add|lobby|spawn|pos1|pos2` 不接受世界参数，统一使用执行玩家当前所在世界。

## 配置

- `config.yml` 控制人数上下限、第一轮等待、每轮倒计时、传递距离/冷却、边界行为、视觉效果和游戏内命令白名单。
- `matchmaking.yml` 控制等待模板、等待大厅、返回点、第二轮等待，以及每张地图的 lobby、出生点和两个边界点。
- 地图只有在启用、由世界管理服务管理且位置完整时，才会进入随机池。
- `stats.yml` 按 UUID 保存胜场、败场和总场次；`messages.yml` 支持 MiniMessage。

## 淘汰与旁观

淘汰玩家进入 Bukkit 原版 `SPECTATOR`。淘汰提示包含可点击的退出入口，也可以手动执行 `/hpl spectate-exit`；插件会恢复完整状态并传送到 `/hpl return` 设置的位置。原版旁观的视角、附身和 Shift 脱离行为由服务器处理。

## 首次配置

1. 注册 `WorldService`，确认等待模板已加载，游戏模板可以克隆。
2. 在等待模板中执行 `/hpl wait`，再到玩家离场后的目标位置执行 `/hpl return`。
3. 在游戏模板中执行 `/hpl map add`，依次设置 `lobby`、`spawn`、`pos1` 和 `pos2`，并确认地图已启用。
4. 执行 `/hpl check`，确认至少有一张可用地图。首次开服时在 Paper 上验证副本创建与回收、传送保护和旁观操作。

## 对局规则

- 地图克隆默认最多尝试 3 次，每次间隔 5 秒。全员在出生点准备成功后才开始比赛，准备失败时取消并恢复玩家状态。
- 地图边界默认检查 XZ 平面。将 `game.boundary.check-height` 设为 `true` 可同时检查高度。
- 默认保护玩家免受环境伤害，掉入虚空会传回出生点。将 `game.damage.void-action` 设为 `ELIMINATE` 可改为淘汰。
- 最后 3 秒的传递冷却上限为 0.1 秒。将 `game.transfer.final-seconds` 设为 0 可关闭此调整。
- 存活时间按实际对局秒数统计。最后一次淘汰由退出或断线造成时不记胜场，退出者计负。核心仅发布结算数据。

## 玩家恢复与副本清理

进房前，核心将玩家状态写入 `pending-restores.yml`。恢复成功并保存后才移除记录。玩家可以使用 `/hpl leave` 重试恢复。服务器重启后无法恢复其他插件的运行时计分板对象。

`instances.yml` 记录副本名和世界 UUID。核心只清理身份匹配、已加载、没有玩家或待恢复记录的空闲副本。未登记或身份不符的世界会保留。克隆和删除操作在主线程的不同 tick 执行。
