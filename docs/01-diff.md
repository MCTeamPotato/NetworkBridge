# 01 · 差异分析：1.20.1 Forge vs 1.21.1 NeoForge

分析对象是同一份业务代码的两个分支：

- GuyMisstep `1201` / `1211` 的 `me/kall/guymisstep/network`
- DragIt `1201` / `1211` 的 `me/kall/dragit/network`

两份代码的**业务逻辑完全一样**（同一个 `BlockPos`、同一套贴图同步），差异 100% 来自 loader API。这一点很重要：它说明版本差异是可以被完全隔离到一层里的。

## 1. 注册模型

**1201**：先建一个通道，再往里塞消息，消息用自增 int 编号，顺序即线缆上的判别号。

```java
public static final SimpleChannel INSTANCE = NetworkRegistry.newSimpleChannel(
        ResourceLocation.parse(MOD_ID + ":main"), () -> "1", Predicates.alwaysTrue(), Predicates.alwaysTrue());

private static int id = 0;
public static void register() {
    INSTANCE.registerMessage(id++, FallingBlockNotifyPacket.class, FallingBlockNotifyPacket::toBytes, FallingBlockNotifyPacket::new, FallingBlockNotifyPacket::handle);
    INSTANCE.registerMessage(id++, DataCleanPacket.class, DataCleanPacket::toBytes, DataCleanPacket::new, DataCleanPacket::handle);
}
```

**1211**：没有 channel 这个概念，每条 payload 自带全局唯一的 `ResourceLocation`；注册只发生在事件作用域内，方向在注册时就固定。

```java
public static void register(@NotNull RegisterPayloadHandlersEvent event) {
    final PayloadRegistrar registrar = event.registrar("1");
    registrar.playToServer(FallingBlockNotifyPacket.TYPE, FallingBlockNotifyPacket.CODEC, FallingBlockNotifyPacket::handle);
    registrar.playToClient(DataCleanPacket.TYPE, DataCleanPacket.CODEC, DataCleanPacket::handle);
}
```

后果：

- 1201 的注册必须在 mod 构造期完成，多一个包就多一行 `registerMessage`，且**中间插一行会改变后续所有包的 int id**（两端必须用同一份列表，否则串包）。
- 1211 的注册不能在事件外做，`PayloadRegistrar` 一旦离开事件作用域就失效，越界注册会抛异常。所以「一个 `register()` 静态方法到处调」的写法在 1211 上直接崩。

## 2. payload 的类型要求

| | 1201 | 1211 |
| --- | --- | --- |
| 是否要接口 | 任意 POJO 均可 | 必须 `implements CustomPacketPayload` |
| 是否有 id | 无，靠注册顺序 | 必须 `type()` 返回 `Type<T>` |
| 是否有 codec | 注册时传两个函数 | 注册时传 `StreamCodec`，且 `type` 与 codec 必须成对 |

于是 1211 的每个 packet 都被迫长出一段样板：

```java
public record DataCleanPacket(BlockPos pos) implements CustomPacketPayload {
    public static final StreamCodec CODEC = CustomPacketPayload.codec(DataCleanPacket::toBytes, DataCleanPacket::new);
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(GuyMisstep.MOD_ID, "data_clean");
    public static final Type TYPE = new Type<>(ID);
    ...
    @Override public @NotNull Type type() { return TYPE; }
}
```

而 1201 的同一个类里，上面这些一行都没有。

## 3. 处理器签名与线程

**1201**：

```java
public void handle(@NotNull Supplier<NetworkEvent.Context> ctx) {
    ctx.get().enqueueWork(() -> { ... });
    ctx.get().setPacketHandled(true);   // 漏了会刷 "Packet was not handled" 警告
}
```

**1211**：

```java
public static void handle(DataCleanPacket packet, IPayloadContext ctx) {
    ctx.enqueueWork(() -> { ... });     // 没有 setPacketHandled 这种东西
}
```

差异点：

1. 参数从 `Supplier<Context>` 变成 `(payload, ctx)` 两参。
2. 1201 的 `Context` 是「事件」语义，可以标记已处理；1211 的 `IPayloadContext` 是「本次投递」语义，没有这个状态位。
3. 两边 handler 都跑在网络线程，都必须 `enqueueWork` 才能碰游戏状态。**注意**：NeoForge 21.4 起把默认处理线程改成了主线程（`executesOn(HandlerThread.MAIN)` 成为默认），所以桥接层不要依赖「handler 一定在网络线程」，也不要依赖 `executesOn` —— 统一 `enqueue`，两个版本行为一致，往上走也不会坏。

## 4. 玩家获取

| | 1201 | 1211 |
| --- | --- | --- |
| 服务端处理时拿发包玩家 | `ctx.getSender()` → `ServerPlayer` | `ctx.player()` → `ServerPlayer` |
| 客户端处理时 | `getSender()` 返回 **null** | `ctx.player()` 返回客户端 `Player`（可能为 null） |

这是最容易写出「1201 能跑、1211 NPE」的地方：两份现有代码索性都不用它取客户端玩家，统一 `Minecraft.getInstance().player`。桥接层沿用这个既定约定（见 `NetContext#sender()` 的注释），不试图做跨版本魔法统一，因为那需要 dist 分支，反而更脆。

## 5. 发送

```java
// 1201
INSTANCE.send(PacketDistributor.PLAYER.with(() -> player), new DataCleanPacket(pos));
INSTANCE.send(PacketDistributor.ALL.noArg(), msg);
INSTANCE.sendToServer(msg);

// 1211
PacketDistributor.sendToPlayer(player, new DataCleanPacket(pos));
PacketDistributor.sendToAllPlayers(msg);
PacketDistributor.sendToServer(msg);
```

`PacketDistributor` 在 1211 从「分发器对象 + `.with()` 柯里化」变成一组静态方法。其余分发目标一一对应：

| 目标 | 1201 | 1211 |
| --- | --- | --- |
| 单玩家 | `PLAYER.with(() -> p)` | `sendToPlayer(p, msg)` |
| 全部 | `ALL.noArg()` | `sendToAllPlayers(msg)` |
| 维度 | `DIMENSION.with(() -> level.dimension())` | `sendToPlayersInDimension(level, msg)` |
| 半径 | `NEAR.with(() -> new TargetPoint(x,y,z,r,dim))` | `sendToPlayersNear(level, excluded, x,y,z,r, msg)` |
| 追踪实体 | `TRACKING_ENTITY.with(() -> e)` | `sendToPlayersTrackingEntity(e, msg)` |
| 追踪+自身 | `TRACKING_ENTITY_AND_SELF.with(() -> e)` | `sendToPlayersTrackingEntityAndSelf(e, msg)` |
| 追踪区块 | `TRACKING_CHUNK.with(() -> chunk)` | `sendToPlayersTrackingChunk(level, pos, msg)` |
| 除自己外全部 | 无，需手写循环 | 无，需手写循环 |

注意 1211 新增了参数级的「排除某玩家」，1201 没有；所以「除自己外全部」在两个版本都得手写循环——正好可以放进桥接层，一次写好。

## 6. 版本协商

| | 1201 | 1211 |
| --- | --- | --- |
| 粒度 | channel 级：`newSimpleChannel(..., clientAcceptedVersions, serverAcceptedVersions)` | 注册器级：`event.registrar("1")`，可 `versioned(...)` 分段覆盖 |
| 可选通道 | 靠 predicate 放行任意版本 | `registrar.optional()`：对端没注册也允许连接 |
| 未协商时的行为 | 客户端忽略未知 channel，包被丢弃 | 更严格，可能被判协议错误；自定义包跨端发送前应确保对端已注册 |

GuyMisstep 1201 用 `Predicates.alwaysTrue()` 等于「不校验」，1211 则必须给版本号（`"1"`）——语义上是从「宽松」变「严格」。桥接层统一收敛为「一个固定协议版本字符串」，需要放宽时显式配置，避免默认行为在迁移时悄悄变化。

## 7. 由差异推出的设计约束

1. **公共层不许出现任何 `net.minecraftforge.*` / `net.neoforged.*` / `CustomPacketPayload` / `StreamCodec` 符号。** 因为工程是单源码树（`minecraft_version` 切换 + `loom.platform` 切换），不是两套分支。
2. **序列化只允许 `FriendlyByteBuf` 的原生读写。** `StreamCodec` 在 1.20.1 根本不存在（1.20.5 才加入），`ByteBufCodecs`/`StreamCodec.composite` 同理；反过来 1211 的 `write` 收到的 `RegistryFriendlyByteBuf` 是 `FriendlyByteBuf` 的子类，所以「用 `FriendlyByteBuf` 当公共类型」在两边都成立。
3. **payload 不能是 `CustomPacketPayload`。** 1211 侧必须在平台层用一个通用 wrapper 承载 `type()`，把用户类和 Neo 的类型系统隔开；否则业务类又得碰 loader API。
4. **注册表必须显式列出所有 payload。** 不能靠「类被加载时自动登记」，因为纯客户端的包可能在服务端注册阶段还没被任何代码触碰，会漏注册。
5. **方向、id、编解码、handler 引用四样东西要能在一行里写完。** 否则「加一个包」的成本比现在还高，方案就没人会用。
