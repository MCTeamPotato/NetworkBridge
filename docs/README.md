# NetworkBridge — 1.20.1 Forge / 1.21.1 NeoForge 通用网络层

一套源码同时编译过 `1.20.1 + Forge 47` 与 `1.21.1 + NeoForge 21.1`，业务代码（packet 的定义、序列化、处理逻辑、发送调用）在两个版本里**逐字节相同**。

- 目标：把「通道注册、编解码入口、处理器签名、发送分发」这四件随版本变化的事压进 3 个平台文件，让业务侧迁移时只改 gradle.properties。
- 非目标：不消除版本差异本身（`pack.mcmeta`、`DataComponents`、`@Mod` 构造参数等仍需按版本处理），不做 Fabric，不覆盖 configuration/login 阶段。

## 结论

真正会变的东西只有四样，其余都是它们派生出来的：

| 变化点 | 1.20.1 Forge | 1.21.1 NeoForge |
| --- | --- | --- |
| 注册单元 | 一个 mod 一个 `SimpleChannel` | 无 channel，每条 payload 自带 `ResourceLocation` |
| 注册时机 | mod 构造期直接注册 | 只能在 `RegisterPayloadHandlersEvent` 作用域内 |
| 序列化 | `BiConsumer`/`Function`（裸 `FriendlyByteBuf`） | `StreamCodec` + `CustomPacketPayload#write` |
| 处理器 | `BiConsumer<MSG, Supplier<Context>>`，必须 `setPacketHandled(true)` | `IPayloadHandler`，无「已处理」概念 |

而两个版本**共有**的只有 `FriendlyByteBuf` 的读写方法。这就是桥接层唯一的序列化原语，也是整个设计的支点。

## 收益

改造前后，同一次版本迁移需要动的文件数：

| 项目 | 现状（裸用 loader API） | 使用桥接层 |
| --- | --- | --- |
| GuyMisstep（2 packets） | 2 个 packet 全文重写 + `NetworkManager` 重写 + 主类接线 | `Packets` 1 行 + 主类 1 行 |
| DragIt（`Handler` + 15 packets） | `Handler` 重写、15 个 packet 各加 `type()`、`DragNetworker` 重写、主类接线 | `Handler` 1 处签名、15 个 packet 各删 3 行 `type()`、`Packets` 重写 |

## 实现状态

本工程的 `src` 已按 [03-implementation.md](03-implementation.md) 落地：

```
src/main/java/me/kall/netbridge/bridge/        5 个共享文件
src/forge/java/me/kall/netbridge/platform/     1.20.1 实现（3 个）
src/neo/java/me/kall/netbridge/platform/       1.21.1 实现（4 个，多一个 BridgePayload）
```

`build.gradle` 已加源集切换，两个配置均已编译通过：1.20.1 / Forge 47.4.28、1.21.1 / NeoForge 21.1.259。业务侧的使用范例（`Packets`、两个 packet、`Handler` 基类）在 03 的第 5 节，拷进目标模组时按 [04-migration.md](04-migration.md) 走。

## 文档索引

1. [01-diff.md](01-diff.md) — 两个版本的 API 差异清单，附 GuyMisstep / DragIt 双分支实证代码与由此推出的 5 条设计约束
2. [02-design.md](02-design.md) — 分层、公共 API 清单、注册时序、职责边界，以及被否掉的几种方案
3. [03-implementation.md](03-implementation.md) — 全部参考实现（共享层 5 个文件 + 每个平台 3~4 个文件 + 业务侧 1 个 `Packets`）、Gradle 源集切换、主类接线、端到端示例
4. [04-migration.md](04-migration.md) — 两个真实项目的逐步迁移 diff 与验收清单
5. [05-limits.md](05-limits.md) — 边界与不适用范围，以及往 1.21.4+ 走时桥接层需要怎么改

## 一段代码看懂

`DataCleanPacket`，三个版本并排（省略 import）：

```java
// 1.20.1 Forge 现状：绑死 SimpleChannel + NetworkEvent
public class DataCleanPacket {
    public void toBytes(FriendlyByteBuf buf) { buf.writeBlockPos(pos); }
    public void handle(Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {...});
        ctx.get().setPacketHandled(true);
    }
}

// 1.21.1 NeoForge 现状：绑死 CustomPacketPayload + StreamCodec + IPayloadContext
public record DataCleanPacket(BlockPos pos) implements CustomPacketPayload {
    public static final StreamCodec CODEC = CustomPacketPayload.codec(DataCleanPacket::toBytes, DataCleanPacket::new);
    public static final Type TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MOD_ID, "data_clean"));
    public static void handle(DataCleanPacket packet, IPayloadContext ctx) { ctx.enqueueWork(() -> {...}); }
    @Override public Type type() { return TYPE; }
}

// 桥接版：两个版本共用这一份，没有任何 loader import
public record DataCleanPacket(BlockPos pos) implements Payload {
    public DataCleanPacket(FriendlyByteBuf buf) { this(buf.readBlockPos()); }
    @Override public void write(FriendlyByteBuf buf) { buf.writeBlockPos(pos); }
    @Override public void handle(NetContext ctx) {
        ctx.enqueue(() -> Optional.ofNullable(Minecraft.getInstance().player).ifPresent(p -> ((PacketSender) p).guyMisstep$setIsNotSending(pos.asLong())));
    }
}
```

`TYPE` / `CODEC` / id 字符串 / 方向 / 处理器引用全部集中到 `Packets` 一张表里，一行一个包；`setPacketHandled` 由平台层代劳。
