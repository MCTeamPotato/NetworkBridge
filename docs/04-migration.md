# 04 · 迁移指南

以 GuyMisstep（2 个包）和 DragIt（`Handler` + 15 个包）为样本。两个项目都是 GitHub Desktop 管提交，先开一个分支再动手，方便对比 diff。

## 0. API 对照表

机械替换用：

| 旧写法（任一版本） | 新写法 |
| --- | --- |
| `INSTANCE.send(PacketDistributor.PLAYER.with(() -> p), msg)` | `Net.toPlayer(p, msg)` |
| `INSTANCE.send(PacketDistributor.ALL.noArg(), msg)` | `Net.toAll(msg)` |
| `INSTANCE.sendToServer(msg)` | `Net.toServer(msg)` |
| `PacketDistributor.sendToPlayer(p, msg)` | `Net.toPlayer(p, msg)` |
| `PacketDistributor.sendToAllPlayers(msg)` | `Net.toAll(msg)` |
| `PacketDistributor.sendToServer(msg)` | `Net.toServer(msg)` |
| `ctx.get().getSender()` / `ctx.player() instanceof ServerPlayer sp ? sp : null` | `ctx.sender()` |
| `ctx.get().enqueueWork(r)` / `ctx.enqueueWork(r)` | `ctx.enqueue(r)` |
| `ctx.get().setPacketHandled(true)` | 删掉（平台层代劳） |
| `void toBytes(FriendlyByteBuf)` / `void save(FriendlyByteBuf)` | `public void write(FriendlyByteBuf)` |
| `void handle(Supplier<NetworkEvent.Context>)` | `public void handle(NetContext ctx)` |
| `Type` / `CODEC` / `ID` 静态常量 | 删掉，进 `Packets` 一行 |
| `implements CustomPacketPayload` | `implements Payload`（`Handler` 基类已带） |

## 1. GuyMisstep

### 1.1 放入桥接层

1. 拷 `me/kall/netbridge/bridge/` 5 个文件进 `src/main/java`。
2. 按当前构建目标，把 `docs/03-implementation.md` 里对应平台目录的 3~4 个文件放进 `src/forge/java` 或 `src/neo/java`。
3. `build.gradle` 加源集：`sourceSets.main.java.srcDir(isNeo ? "src/neo/java" : "src/forge/java")`。

此时 `src/main/java` 里不应出现任何 `net.minecraftforge.*` 或 `net.neoforged.*`。先编一次，确认桥接层本身过编译，再动业务代码。

### 1.2 建 `Packets`、删 `NetworkManager`

`NetworkManager` 整个删除，内容换成一张表：

```java
public final class Packets {
    public static final PayloadType<FallingBlockNotifyPacket> FALLING_BLOCK_NOTIFY = Net.payload(
            Net.id(GuyMisstep.MOD_ID, "falling_block_notify"), NetDirection.TO_SERVER,
            FallingBlockNotifyPacket.class, FallingBlockNotifyPacket::new);

    public static final PayloadType<DataCleanPacket> DATA_CLEAN = Net.payload(
            Net.id(GuyMisstep.MOD_ID, "data_clean"), NetDirection.TO_CLIENT,
            DataCleanPacket.class, DataCleanPacket::new);

    public static final List<PayloadType<?>> ALL = List.of(FALLING_BLOCK_NOTIFY, DATA_CLEAN);
}
```

两个 id 字符串沿用原来的语义即可（1201 那版没有 id，名字可以按 1211 分支的来，比如 `data_clean`）。**保持 `ALL` 的顺序与新加条目只在尾部**，1201 的 int id 由它决定。

### 1.3 改两个 packet

`DataCleanPacket`：

```diff
-public class DataCleanPacket {
-    public void toBytes(@NotNull FriendlyByteBuf buf) { buf.writeBlockPos(pos); }
-    public void handle(@NotNull Supplier<NetworkEvent.Context> ctx) {
-        ctx.get().enqueueWork(() -> ...);
-        ctx.get().setPacketHandled(true);
-    }
+public record DataCleanPacket(BlockPos pos) implements Payload {
+    public DataCleanPacket(FriendlyByteBuf buf) { this(buf.readBlockPos()); }
+    @Override public void write(FriendlyByteBuf buf) { buf.writeBlockPos(pos); }
+    @Override public void handle(NetContext ctx) {
+        ctx.enqueue(() -> ...);
+    }
 }
```

`FallingBlockNotifyPacket` 同理，另外把末尾的 `NetworkManager.INSTANCE.send(...)` 换成 `Net.toPlayer(player, new DataCleanPacket(pos))`，`ctx.get().getSender()` 换成 `ctx.sender()`。

改成 `record` 不是必须的，但两个现成分支本来就是 record，改成 record 能让 1201 / 1211 的类头完全一致。

### 1.4 接线

原 `NetworkManager.register()` 的调用点（mod 构造里）换成：

```java
// 1.20.1
NetPlatform.init(MOD_ID, Packets.ALL);
// 1.21.1
modBus.addListener(event -> NetPlatform.onRegisterPayloads(event, Packets.ALL));
```

### 1.5 预期 diff 规模

| 文件 | 改动 |
| --- | --- |
| `NetworkManager.java` | 删除 |
| `Packets.java` | 新增（8 行） |
| `DataCleanPacket.java` | 类头 + 3 个方法签名 |
| `FallingBlockNotifyPacket.java` | 同上 + 1 处发送调用 |
| mod 主类 | 1 行 |

## 2. DragIt

15 个包，但结构已经被现有 `Handler` 抽象收得很干净，迁移比 GuyMisstep 更省。

### 2.1 `Handler` 只改一处

```diff
-public abstract class Handler {
-    public void handle(@NotNull Supplier<NetworkEvent.Context> ctx) {
-        ctx.get().enqueueWork(() -> this.handle(ctx.get().getSender()));
-        ctx.get().setPacketHandled(true);
-    }
-    public abstract void handle(@Nullable ServerPlayer player);
-}
+public abstract class Handler implements Payload {
+    @Override public final void handle(NetContext ctx) {
+        this.handle(ctx.sender());
+    }
+    public abstract void handle(@Nullable ServerPlayer player);
+}
```

1211 那版对应删掉 `implements CustomPacketPayload` 与 `IPayloadContext` 的适配方法，结果就是上面这一份。

### 2.2 15 个 packet：只删不增

```diff
 public class PaintingLoadPacket extends PaintingPacket {
-    @Override public @NotNull Type type() { return DragNetworker.PAINTING_LOAD_TYPE; }
 }
```

以及删掉 `import net.minecraft.network.protocol.common.custom.CustomPacketPayload;` / `import net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type;`（1211 分支）或 `NetworkEvent` 相关 import（1201 分支）。业务逻辑、`save(buf)`、`handle(ServerPlayer)` 全部不动。

`PaintingPacket` / `SkinPacket` / `ChatPacket` 这些中间的 `save` 方法名不必改（`Handler` 只要求实现 `write`），如果想让两版本代码完全同形，可以顺手把 `save` 改名成 `write` 并加 `@Override`——可选。

### 2.3 `DragNetworker` 换成 `Packets`

原来的 16 组 `TYPE` / `CODEC` 常量 + 16 行 `registerMessage` + 3 个 `send` 方法：

- 常量与注册行 → `Packets` 里 16 行 `Net.payload(...)` + 一行 `ALL`；
- `sendToServer(msg)` → `Net.toServer(msg)`；
- `send(ServerPlayer, msg)` → `Net.toPlayer(p, msg)`；
- `send(msg)` → `Net.toAll(msg)`。

注意 `VIDEO_CAPE_SAVE_CODEC` 原本写的是 `CustomPacketPayload.codec(VideoCapeBasePacket::save, VideoCapeSavePacket::new)`，父类的 `save` 做编码——迁移后 `Net.payload(..., VideoCapeSavePacket.class, VideoCapeSavePacket::new)` 的 reader 是子类构造器，而编码走 `Payload#write`，`VideoCapeBasePacket` 里的 `write` 被子类继承，行为等价，但**要确认 `VideoCapeBasePacket` 自己实现了 `write` 而不是留空**。

### 2.4 顺带能消掉的重复

`DragIt.loc(String)` 可以继续用，也可以统一成 `Net.id(MOD_ID, path)`。`Net.id` 用 `ResourceLocation.tryBuild`，在 1.20.1 与 1.21.1 都存在，避免两版 `ResourceLocation` 构造差异。

## 3. 常见错误

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 收包时 `Payload ... is not listed in Packets.ALL` | 新包没进 `ALL` | 加一行 |
| 1201 上串包 / 解出错类型 | `ALL` 里插了/重排了条目 | 新增只往尾部加 |
| `Payload ... is registered as TO_CLIENT, cannot be sent as TO_SERVER` | `NetDirection` 写反 | 改正声明，别绕过校验 |
| 1211 上 `readByteArray()` 编不过或运行时报超长 | 1.20.5 起无参版本被收紧/移除 | 改 `readByteArray(MAX_BYTES)`，显式给上限 |
| 1211 上客户端 handler 里 `sender()` 是 null | 语义与 1201 一致，客户端本来就拿不到 | 用 `Minecraft.getInstance().player` |
| 客户端收不到包 | 1211 注册成 `TO_SERVER` 却发往客户端；或对端没装 mod | 检查 `NetDirection`；跨端可选通道见 05 |
| 编译报找不到 `me.kall.netbridge.platform.NetPlatform` | 源集没挂上 | 检查 `sourceSets` 与 `src/{forge,neo}/java` 目录 |

## 4. 验收清单

自动化部分（可脚本化，不依赖启动游戏）：

1. `src/main/java` 下搜索 `net.minecraftforge`、`net.neoforged`、`CustomPacketPayload`、`StreamCodec`、`IPayloadContext`、`NetworkEvent` 应为 **0 命中**。
2. 两个配置各 `gradlew build --offline` 成功。
3. 业务目录的 `git diff` 里不出现 `if/for/while` 之类的逻辑行改动——只应出现类头、方法签名、删掉的 `type()`。这一条是判断「有没有真的把版本差异关进笼子」的硬指标。

需要启动游戏自测的部分（单机开 LAN，一次覆盖双端）：

4. 客户端发包 → 服务端收到，`sender()` 是发包玩家本人。
5. 服务端按 `toPlayer` / `toAll` 发包 → 客户端处理，`Minecraft.getInstance().player` 可用。
6. 断线重连后再次收发正常（1201 的 channel 版本谓词、1211 的 registrar 版本协商都应放行）。
7. 服务端日志无 `Packet was not handled`（1201）与未注册 payload 告警（1211）。

第 3 条如果做不到「diff 只有签名」，说明有逻辑被塞进了平台层，需要回头调整。
