# HotPotato 1.0.0 公开接口

核心运行在 Paper 1.21.11 和 Java 21 上。核心 JAR 同时提供 API。本次只提供契约和游戏实现，不包含世界管理实现或经济系统。

## 编译与加载

调用方使用 Java 21，编译时引用 Paper API 和核心 JAR。例如将核心放到调用方项目的 libs 目录，在 Gradle 中声明 `compileOnly files('libs/HotPotato-1.0.0.jar')`。调用方的 plugin.yml 可声明 `depend: [HotPotato]`。请勿将核心类复制或打包进调用方，否则服务类型可能无法匹配。

```java
import com.hotpotato.api.HotPotatoApi;
import com.hotpotato.api.HotPotatoEvent;
import com.hotpotato.api.WorldService;
import com.hotpotato.game.MatchEvent;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.plugin.ServicePriority;
```

在主线程通过 Bukkit 查询服务。核心启用时注册，关闭时注销。没有服务时不要保留旧引用。

```java
HotPotatoApi api = Bukkit.getServicesManager().load(HotPotatoApi.class);
if (api == null) return;
for (var room : api.rooms()) {
    Bukkit.getLogger().info(room.world() + " " + room.phase() + " " + room.players().size());
}
```

## 世界管理

由管理世界的一方在主线程注册已初始化的 WorldService。以下代码中的 provider 是实现对象，owner 是注册服务的插件。

```java
Bukkit.getServicesManager().register(WorldService.class, provider, owner, ServicePriority.Normal);
// 停用时注销同一实例
Bukkit.getServicesManager().unregister(WorldService.class, provider);
```

核心按 Bukkit 服务优先级读取实现。建议在没有对局和等待房时切换。后注册的服务在下一次匹配或每秒检查时触发模板名称规范化、实例编号检查和遗留副本清理。

| 方法 | 实现约定 |
| --- | --- |
| worldNames() | 返回非空引用的实际世界名集合，包括所有模板、已存在的副本和未加载的受管世界。没有世界时返回空集合。 |
| resolve(reference) | 实际名或别名转实际名，未知返回 null。默认只认实际名，实际名优先。 |
| displayName(name) | 默认返回实际名。若覆盖为别名，resolve 应能识别它。 |
| cloneWorld(template, instance) | 同步创建并加载独立副本，注册到世界服务后返回 true。不得覆盖已有目录或世界。失败返回 false，未完成的资源由实现自行回滚。 |
| deleteWorld(instance, expectedId) | 同步复核实际名、世界 UUID、玩家和占用状态。只在确认安全且完成卸载删除后返回 true，不能按名称前缀批量删除。 |

模板名写入 matchmaking.yml。等待模板需加载，游戏模板须能克隆。等待副本名为 hpl_wait_编号，对局副本名为 hpl_game_模板名_编号。核心只回收 instances.yml 中登记、已加载且 UUID 匹配的空闲副本，排除模板、返回点、有玩家或待恢复记录的世界。无法确认删除成功时保留登记。世界服务同步运行，请控制耗时。

缺少服务时，/hpl check 会说明原因，/hpl join 和 API 加入请求会失败。运行时服务消失，核心在下一次检查时取消等待并恢复玩家。已开始的对局继续运行，未回收的副本保留登记，服务恢复后再核验。服务方法抛出的运行时异常会记入日志，对应操作按失败处理。

## 查询和管理

公开入口为 com.hotpotato.api.HotPotatoApi。所有查询返回当时的只读快照。仅在服务器主线程调用，异步调用、使用关闭后的 API 或在事件回调内直接发起管理操作会抛出 IllegalStateException。若需要另行发起请求，请安排到下一 tick 并重新检查状态。调用方负责检查自己命令的权限。

| 方法 | 返回及行为 |
| --- | --- |
| worldServiceAvailable() | 是否已注册世界服务。地图配置仍需通过 /hpl check 检查。 |
| rooms() | Room 列表。world 是当前实例名，phase 为 WAITING、COUNTDOWN、SECOND_WAIT、RUNNING 或 ENDING。players 为 UUID 集合，holder 可为空，seconds 为等待或本轮剩余秒数。转场后使用新的实例名。 |
| player(UUID) | PlayerState 包含 member、queued、alive、spectator、holder 和 room。仅待恢复时 member 可以为 true 且 room 为空。 |
| stats(UUID) | com.hotpotato.data.PlayerStats 提供 wins、losses、games 和 winRate()。 |
| join(Player, Consumer<ActionResult>) | 加入全局匹配。回调可能在当前调用内或后续 tick 运行，使用回调结果判断是否进入等待房。 |
| leave(Player) | 退出等待或对局，有待恢复记录时尝试恢复。 |
| exitSpectator(Player) | 退出淘汰旁观并恢复玩家。 |
| start(String world) | 将指定实例当前等待阶段的剩余时间置零。下一次检查仍要求满足最低人数、地图和传送要求。跳过第一轮等待后仍有第二轮等待。 |
| stop(String world) | 停止指定等待房、转场或对局，执行原有恢复流程。 |

管理操作使用 HotPotatoApi.ActionResult。success() 表示本次请求是否成功，reason() 提供原因。常见值包括 ok、world-service-missing、matchmaking-not-ready、player-not-online、not-enough-players、not-waiting、unknown-instance、restore-failed。start 成功只表示接受了提前结束等待的请求。

## 只读事件

使用 Bukkit 的 registerEvents 注册 Listener。HotPotatoEvent 在主线程同步发布，不可取消。world() 是事件所在的实例名，detail() 是 com.hotpotato.game.MatchEvent 的不可变记录。以事件字段为准，查询的实时状态可能已经进入后续阶段。

```java
@EventHandler
public void onHotPotato(HotPotatoEvent event) {
    if (event.detail() instanceof MatchEvent.Settled end) {
        Bukkit.getLogger().info(event.world() + " " + end.matchId() + " " + end.reason());
    }
}
```

| detail() 类型 | 字段及含义 |
| --- | --- |
| CountdownStarted / CountdownTick / CountdownCancelled | 倒计时开始、剩余秒数变化或取消。前两者提供 seconds。 |
| MatchStarted | players、holder、roundSeconds。正式开局时的名单、初始持有者和单轮时长。 |
| PotatoTransferred | from、to。传递生效后的双方 UUID。 |
| HolderChanged | holder、roundSeconds。淘汰后重新分配持有者。 |
| PlayerEliminated | player、reason。TIMEOUT 表示爆炸，其他原因为 LEFT、DISCONNECT、DEATH、BOUNDARY。 |
| WinnerDeclared / NoWinner | 胜者 UUID winner 或无胜者。最后一次淘汰为退出或断线时公开结果为无胜者。 |
| MatchStopped | players 为停止时需要清理的玩家。 |
| Settled | matchId、reason、winner、seconds、players。沿用对局结束流程，已开局的每局最多发布一次。 |

Settled.reason() 为 WON、NO_WINNER、ABANDONED 或 STOPPED。只有 WON 有 winner。players() 为 UUID 到 MatchEvent.Result 的不可变映射，包含已提前离场的参赛者。每条记录包含 survivedSeconds、elimination 和 won。未被淘汰者的 elimination 为 null。倒计时取消不结算，进程异常退出不补发事件。核心不处理奖励。
