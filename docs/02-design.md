# 02 · 设计

## 0. 前提：单源码树

`NetworkBridge`（以及 GuyMisstep / DragIt 的 1211 分支改造后）是**一份源码、两个构建配置**：`gradle.properties` 里把 `minecraft_version` 与 `loom.platform` 一起翻，`build.gradle` 已经按 `isNeo` 分别挂 Forge / NeoForge 依赖。

这决定了方案的第一条硬约束：**`src/main/java` 里不能出现只属于某一方的类型**。不是「尽量避免」，是编译期就会炸。所以：

- 不能用 `//? if` 预处理（没有 ReplayMod 那套预处理器）；
- 不能靠 `@OnlyIn` / `Dist` 绕过（类不存在就是不存在）；
- 只能靠**源集切换**：两个平台目录，一次只挂一个。

```groovy
sourceSets.main.java.srcDir(isNeo ? "src/neo/java" : "src/forge/java")
```

代价是每个平台目录必须提供**同名的类**，这样共享代码才能引用它们。整个方案里只有 4 个这样的类，都在 `me.kall.netbridge.platform` 下。

## 1. 分层

```
┌──────────────────────────────────────────────────────────────┐
│ 业务层（100% 共享，两版本逐字节相同）                          │
│   Packets.java          一行一个包：id / 方向 / 类 / 解码函数  │
│   XxxPacket.java        implements Payload：write + handle     │
└───────────────────────────┬──────────────────────────────────┘
                            │ 只用 bridge 包的 5 个类型
┌───────────────────────────▼──────────────────────────────────┐
│ 桥接 API（100% 共享）                                          │
│   Payload        写 + 处理                                     │
│   PayloadType    一个包的元数据（id / 方向 / Class / reader）   │
│   NetDirection   TO_SERVER / TO_CLIENT / BIDIRECTIONAL      │
│   NetContext     sender() / enqueue()                          │
│   Net            payload(...) 工厂 + toXxx(...) 发送门面       │
└───────────────────────────┬──────────────────────────────────┘
                            │ 唯一允许的向下依赖：NetPlatform
┌───────────────────────────▼──────────────────────────────────┐
│ 平台层（各一份，Gradle 源集切换，业务代码看不见）               │
│ 1.20.1 Forge:  NetPlatform / PlatformPayloadType / PlatformContext
│ 1.21.1 Neo:    NetPlatform / PlatformPayloadType / PlatformContext / BridgePayload
└──────────────────────────────────────────────────────────────┘
```

平台层要干的活就四件：

| 职责 | 1201 Forge | 1211 NeoForge |
| --- | --- | --- |
| 建注册入口 | `newSimpleChannel` + 按 `Packets.ALL` 顺序 `registerMessage(id++)` | 监听 `RegisterPayloadHandlersEvent`，按方向调 `playToServer/playToClient/playBidirectional` |
| 造元数据对象 | `PlatformPayloadType` 只多记一个 int id | 多造 `Type<BridgePayload>` + `StreamCodec<FriendlyByteBuf, BridgePayload>` |
| 包一层上下文 | `PlatformContext` 包装 `NetworkEvent.Context`，并在 handler 返回后 `setPacketHandled(true)` | `PlatformContext` 包装 `IPayloadContext` |
| 发送 | `channel.send(PacketDistributor.X, payload)`，发的是业务对象本身 | `PacketDistributor.sendToX(wrapper)`，发的是 `BridgePayload` |

## 2. 公共 API

### `Payload`

业务层唯一要实现的接口。两个方法，零 loader 依赖。

```java
public interface Payload {
    void write(FriendlyByteBuf buf);
    void handle(NetContext ctx);
}
```

`write` 在 1211 收到的实参是 `RegistryFriendlyByteBuf`，它是 `FriendlyByteBuf` 的子类，协变成立，所以签名不用变。这也是选 `FriendlyByteBuf` 而不是 `StreamCodec` 当公共原语的直接原因：`StreamCodec` 在 1.20.1 不存在。

### `NetContext`

```java
public interface NetContext {
    @Nullable ServerPlayer sender();   // 服务端处理：发包玩家；客户端处理：恒为 null
    void enqueue(Runnable task);       // = enqueueWork，两版本同名同义
}
```

`sender()` 在客户端恒为 null 是**刻意保持的 1201 语义**，见 [01-diff.md §4](01-diff.md)。客户端要拿本地玩家，沿用现有代码的写法：`Minecraft.getInstance().player`。

### `PayloadType`

```java
public abstract class PayloadType<T extends Payload> {
    public final ResourceLocation id;
    public final NetDirection direction;
    public final Class<T> clazz;
    public final T read(FriendlyByteBuf buf);   // 委托给注册时给的 reader
}
```

抽象 + 平台子类的原因：1201 只需要 `Class` + int id，1211 需要 `Type` + `StreamCodec`，这些字段无法写在共享类里。`Net.payload(...)` 返回平台子类实例，业务侧只见 `PayloadType`。

### `Net`

```java
public final class Net {
    static <T extends Payload> PayloadType<T> payload(ResourceLocation id, NetDirection dir, Class<T> clazz, Function<FriendlyByteBuf, T> reader);

    static void toServer(Payload p);
    static void toPlayer(ServerPlayer p, Payload payload);
    static void toAll(Payload p);
    static void toAllExcept(ServerPlayer excluded, Payload p);
    static void toDimension(ServerLevel level, Payload p);
    static void toNear(ServerLevel level, double x, double y, double z, double r, Payload p);
    static void toTracking(Entity e, Payload p);
    static void toTrackingAndSelf(Entity e, Payload p);

    static ResourceLocation id(String namespace, String path);
}
```

`toXxx` 内部做两件事：

1. **方向校验**：`PayloadType.direction` 与调用方式不符就抛 `IllegalArgumentException`。1201 的 `SimpleChannel` 不校验方向（一个通道什么都能发），1211 的 registrar 校验；把校验提到门面里，两边行为一致，写错方向在开发期就炸，不用等联机。
2. 分派给 `NetPlatform`。`toAllExcept` 例外——两个版本都没有「排除某人」的批量 API，直接在共享层循环 `toPlayer`，一次写好到处用。

## 3. 时序

**1.20.1**

```
mod 构造
 └─ NetPlatform.init(MOD_ID, Packets.ALL)
     ├─ 触发 Packets 类初始化 → 每个 Net.payload(...) 建 PlatformPayloadType 并登记 Class→Type
     ├─ newSimpleChannel(modid:main, "1", ...)
     └─ for (i, type) channel.registerMessage(i, type.clazz, type::write, type::read, ...)

收包（网络线程）
 └─ Forge 反射解码成业务对象 → handler：(msg, sup) -> { msg.handle(new PlatformContext(sup.get())); sup.get().setPacketHandled(true); }
```

**1.21.1**

```
mod 构造
 └─ modBus.addListener(e -> NetPlatform.onRegisterPayloads(e, Packets.ALL))

RegisterPayloadHandlersEvent
 └─ registrar = e.registrar("1")
     for (type : Packets.ALL)
         playToServer / playToClient / playBidirectional(type.type, type.codec, type::dispatch)

收包（网络线程）
 └─ codec 解出 BridgePayload(type, value) → dispatch → value.handle(new PlatformContext(ctx))
```

发送侧两条路：

```
Net.toPlayer(player, packet)
 ├─ 1201: channel.send(PLAYER.with(() -> player), packet)          // 业务对象本身就是线上的包
 └─ 1211: PacketDistributor.sendToPlayer(player, new BridgePayload(typeOf(packet).type, packet))
```

`BridgePayload` 是 1211 唯一多出来的类：

```java
record BridgePayload(Type<BridgePayload> type, Payload value) implements CustomPacketPayload
```

它把「NeoForge 要求 payload 自带 type」这条约束兜住，业务类因此不用实现 `CustomPacketPayload`。因为它的类型参数退化成固定类型（不含 T），整套泛型在发送与注册路径上都不需要 unchecked 强转。

## 4. 注册表：为什么是显式清单

`Packets.ALL` 是一个 `List<PayloadType<?>>`，一行一个包，两个版本共用同一份。

不采用「类加载时自动登记」的原因：注册发生在启动早期，一个纯客户端的包在服务端注册阶段可能**从未被任何代码引用**，JVM 不会初始化它的静态字段，`Net.payload(...)` 就没执行，结果漏注册、联机时才炸。显式清单把「有哪些包」这件事变成一处可读文本，代价是加包时多写一行 —— 这和现在 1201 的 `registerMessage` 列表是同一个维护成本，迁移时不需要重新学习。

1201 的 int id 由清单顺序生成，所以**不要重排已有条目**。新增只能往后加。这一点与现状一致（现状也是 `id++` 顺序编号），不算新增风险。

## 5. 职责边界

| 你是谁 | 改什么 | 频率 |
| --- | --- | --- |
| 写业务 packet 的人 | 实现 `write` + `handle`；在 `Packets` 加一行 | 每次加包 |
| 升级 MC 版本的人 | 只改 `src/forge` 或 `src/neo` 下的 3~4 个文件 + mod 主类 1 行 | 每次跨大版本 |
| 普通版本内迭代 | 什么都不用动 | — |

反过来说：**桥接层的验收标准就是「迁移时业务目录的 git diff 为空」**。

## 6. 被否掉的方案

**A. ServiceLoader / 反射选实现层**

单源编译下，平台类必须在编译期存在才有意义（否则共享代码引不到）。ServiceLoader 只能在「两套实现都编译进同一个 jar」时才有价值，而本工程一次只编一个平台，用不上。反射调 `SimpleChannel` 还会丢掉全部编译期检查，而 1211 的 `StreamCodec` 泛型没法反射拼装。

**B. 引入 Architectury API**

它确实有 `dev.architectury.networking.NetworkManager` 干同一件事，形态也类似（`registerReceiver(Side, id, decoder, handler)`）。但它是 Forge↔Fabric 的跨平台层，1.20.1 与 1.21.1 是两个不同 artifact、不同 API 版本，为「同一 loader 家族的两代」引入它，体积与版本耦合都不划算。它的接口形态可以当参照，不作为依赖。

**C. 两个源集各写一套完整 packet**

就是现状。业务逻辑要盯两份，diff 无法用「应该为空」来验收，也就不可能防止两边逻辑漂移。

**D. 把 NetworkBridge 做成必须安装的前置 mod**

玩家侧多一个硬前置，换来的是十来个文件的复用。对体量这么小的桥接层，把 `me.kall.netbridge` 整个包拷进目标工程（无运行时依赖、无版本锁）是更好的默认；NetworkBridge 这个工程本身只作为「权威副本 + 可选 jar」存在。若某个包被 3 个以上模组共用、且需要统一修 bug，再考虑发 jar。
