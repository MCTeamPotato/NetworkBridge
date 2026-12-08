# 03 · 参考实现

目录约定（`src/main/java` 两侧完全共享，平台目录二选一挂载）：

```
src/main/java/me/kall/netbridge/
├── bridge/                        共享，业务代码只依赖这里
│   ├── Payload.java
│   ├── PayloadType.java
│   ├── NetDirection.java
│   ├── NetContext.java
│   └── Net.java
└── platform/                      以下是「同名不同实现」，放在各自源集里
src/forge/java/me/kall/netbridge/platform/
│   ├── NetPlatform.java
│   ├── PlatformPayloadType.java
│   └── PlatformContext.java
src/neo/java/me/kall/netbridge/platform/
    ├── NetPlatform.java
    ├── PlatformPayloadType.java
    ├── PlatformContext.java
    └── BridgePayload.java
```

## 1. Gradle：源集切换

`build.gradle` 里已经有 `boolean isNeo = loom.platform.get().displayName() == "NeoForge"`，在 `loom { }` 后面加：

```groovy
sourceSets {
    main {
        java {
            srcDir isNeo ? "src/neo/java" : "src/forge/java"
        }
    }
}
```

一次只挂一个平台目录，IDE 与 javac 都不会看到另一份。`processResources` 里已有的 `mods.toml` / `neoforge.mods.toml` 二选一逻辑保持不变。

`gradle.properties` 两个版本各一份，切换时**同时**改两行：

```properties
# 1.20.1
minecraft_version = 1.20.1
loom.platform = forge

# 1.21.1
minecraft_version = 1.21.1
loom.platform = neoforge
```

## 2. 共享层

### `bridge/NetDirection.java`

```java
package me.kall.netbridge.bridge;

/** 声明一条 payload 的合法流向。1.21.1 会据此选择 playToServer / playToClient / playBidirectional。 */
public enum NetDirection {
    TO_SERVER,
    TO_CLIENT,
    BIDIRECTIONAL
}
```

> 类名带 `Net` 前缀就是为了不与 `net.minecraft.core.Direction` 撞名：`Packets` 里可以同时 `import` 两者。字段名仍叫 `direction`，枚举值仍是 `TO_SERVER` / `TO_CLIENT` / `BIDIRECTIONAL`。

### `bridge/Payload.java`

```java
package me.kall.netbridge.bridge;

import net.minecraft.network.FriendlyByteBuf;

/**
 * 一条自定义包。只依赖 FriendlyByteBuf —— 1.20.1 与 1.21.1 之间唯一稳定的序列化原语。
 * 1.21.1 侧传进来的是 RegistryFriendlyByteBuf，它是 FriendlyByteBuf 的子类，签名无需变化。
 */
public interface Payload {
    void write(FriendlyByteBuf buf);

    /** 在网络线程调用。需要碰游戏状态时请用 ctx.enqueue(...)。 */
    void handle(NetContext ctx);
}
```

### `bridge/NetContext.java`

```java
package me.kall.netbridge.bridge;

import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

public interface NetContext {
    /**
     * 服务端处理时返回发包玩家；客户端处理时恒为 null。
     * 客户端取本地玩家请沿用原写法：Minecraft.getInstance().player。
     */
    @Nullable ServerPlayer sender();

    /** 1.20.1 的 ctx.enqueueWork / 1.21.1 的 ctx.enqueueWork，语义完全相同。 */
    void enqueue(Runnable task);
}
```

`sender()` 在客户端恒为 null 是为了让两边行为一致（1201 的 `getSender()` 就是这样），代价是客户端代码要自己取玩家——与现有代码的习惯一致，不是新增负担。

### `bridge/PayloadType.java`

```java
package me.kall.netbridge.bridge;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Function;

public abstract class PayloadType<T extends Payload> {
    public final ResourceLocation id;
    public final NetDirection direction;
    public final Class<T> clazz;

    private final Function<FriendlyByteBuf, T> reader;

    protected PayloadType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        this.id = id;
        this.direction = direction;
        this.clazz = clazz;
        this.reader = reader;
    }

    public final T read(FriendlyByteBuf buf) {
        return this.reader.apply(buf);
    }

    @Override
    public final String toString() {
        return this.id.toString() + "[" + this.direction.name() + "]";
    }
}
```

抽象类而不是接口，是因为三个平台字段（`Type`、`StreamCodec`、int id）没法写进共享代码；用子类把它们挂在平台侧。

### `bridge/Net.java`

```java
package me.kall.netbridge.bridge;

import me.kall.netbridge.platform.NetPlatform;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.function.Function;

public final class Net {
    private Net() {}

    /** 跨版本安全的 ResourceLocation 构造：1.20.1 无 fromNamespaceAndPath，两版都有 tryBuild。 */
    public static ResourceLocation id(String namespace, String path) {
        ResourceLocation id = ResourceLocation.tryBuild(namespace, path);
        if (id == null) throw new IllegalArgumentException("Invalid payload id: " + namespace + ":" + path);
        return id;
    }

    public static <T extends Payload> PayloadType<T> payload(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        return NetPlatform.newType(id, direction, clazz, reader);
    }

    public static void toServer(Payload payload) {
        require(payload, NetDirection.TO_SERVER);
        NetPlatform.toServer(payload);
    }

    public static void toPlayer(ServerPlayer player, Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        NetPlatform.toPlayer(player, payload);
    }

    public static void toAll(Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        NetPlatform.toAll(payload);
    }

    /** 两版都没有「除某人外全部」的批量 API，循环放在共享层，一次写好。 */
    public static void toAllExcept(ServerPlayer excluded, Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        MinecraftServer server = excluded.getServer();
        if (server == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player != excluded) NetPlatform.toPlayer(player, payload);
        }
    }

    public static void toDimension(ServerLevel level, Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        NetPlatform.toDimension(level, payload);
    }

    public static void toNear(ServerLevel level, double x, double y, double z, double radius, Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        NetPlatform.toNear(level, x, y, z, radius, payload);
    }

    public static void toTracking(Entity entity, Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        NetPlatform.toTracking(entity, payload);
    }

    public static void toTrackingAndSelf(Entity entity, Payload payload) {
        require(payload, NetDirection.TO_CLIENT);
        NetPlatform.toTrackingAndSelf(entity, payload);
    }

    /**
     * 方向校验提到门面里：1201 的 SimpleChannel 不校验方向，1211 的 registrar 校验。
     * 统一在这里抛，写错方向开发期就能发现，不必等联机。
     */
    private static void require(Payload payload, NetDirection expected) {
        NetDirection actual = NetPlatform.typeOf(payload).direction;
        if (actual != expected && actual != NetDirection.BIDIRECTIONAL) {
            throw new IllegalArgumentException("Payload " + payload.getClass().getSimpleName() + " is registered as " + actual + ", cannot be sent as " + expected);
        }
    }
}
```

## 3. 1.20.1 Forge 平台层

### `platform/PlatformContext.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetContext;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import org.jetbrains.annotations.Nullable;

record PlatformContext(NetworkEvent.Context handle) implements NetContext {
    @Override
    public @Nullable ServerPlayer sender() {
        return this.handle.getSender();
    }

    @Override
    public void enqueue(Runnable task) {
        this.handle.enqueueWork(task);
    }
}
```

### `platform/PlatformPayloadType.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetDirection;
import me.kall.netbridge.bridge.Payload;
import me.kall.netbridge.bridge.PayloadType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.function.Function;

final class PlatformPayloadType<T extends Payload> extends PayloadType<T> {
    PlatformPayloadType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        super(id, direction, clazz, reader);
    }

    void register(SimpleChannel channel, int index) {
        channel.registerMessage(index, this.clazz,
                (msg, buf) -> msg.write(buf),
                buf -> this.read(buf),
                (msg, supplier) -> {
                    msg.handle(new PlatformContext(supplier.get()));
                    supplier.get().setPacketHandled(true);   // 1201 必须标记，否则刷警告；业务侧从此不用管
                });
    }
}
```

`direction` 在 1201 侧不参与注册（`SimpleChannel` 一个通道什么都能发），只用于 `Net` 的方向校验。

### `platform/NetPlatform.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetDirection;
import me.kall.netbridge.bridge.Net;
import me.kall.netbridge.bridge.Payload;
import me.kall.netbridge.bridge.PayloadType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class NetPlatform {
    private static final String PROTOCOL_VERSION = "1";
    private static final Map<Class<?>, PayloadType<?>> BY_CLASS = new HashMap<>();

    private static SimpleChannel channel;

    public static <T extends Payload> PayloadType<T> newType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        PlatformPayloadType<T> type = new PlatformPayloadType<>(id, direction, clazz, reader);
        BY_CLASS.put(clazz, type);
        return type;
    }

    public static void init(String modId, List<PayloadType<?>> payloads) {
        channel = NetworkRegistry.newSimpleChannel(Net.id(modId, "main"),
                () -> PROTOCOL_VERSION, PROTOCOL_VERSION::equals, PROTOCOL_VERSION::equals);

        int index = 0;
        for (PayloadType<?> type : payloads) {
            ((PlatformPayloadType<?>) type).register(channel, index++);
        }
    }

    public static PayloadType<?> typeOf(Payload payload) {
        PayloadType<?> type = BY_CLASS.get(payload.getClass());
        if (type == null) throw new IllegalArgumentException("Payload " + payload.getClass().getName() + " is not listed in Packets.ALL");
        return type;
    }

    public static void toServer(Payload payload) {
        channel.sendToServer(payload);
    }

    public static void toPlayer(ServerPlayer player, Payload payload) {
        channel.send(PacketDistributor.PLAYER.with(() -> player), payload);
    }

    public static void toAll(Payload payload) {
        channel.send(PacketDistributor.ALL.noArg(), payload);
    }

    public static void toDimension(ServerLevel level, Payload payload) {
        channel.send(PacketDistributor.DIMENSION.with(level::dimension), payload);
    }

    public static void toNear(ServerLevel level, double x, double y, double z, double radius, Payload payload) {
        channel.send(PacketDistributor.NEAR.with(() -> new PacketDistributor.TargetPoint(x, y, z, radius, level.dimension())), payload);
    }

    public static void toTracking(Entity entity, Payload payload) {
        channel.send(PacketDistributor.TRACKING_ENTITY.with(() -> entity), payload);
    }

    public static void toTrackingAndSelf(Entity entity, Payload payload) {
        channel.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> entity), payload);
    }
}
```

## 4. 1.21.1 NeoForge 平台层

### `platform/BridgePayload.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.Payload;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * NeoForge 要求 payload 自带 type()，业务类不能实现 CustomPacketPayload（1.20.1 没这个接口），
 * 于是用这个通用外壳承载线上类型。record 自动生成的 type() 访问器即满足接口。
 * 类型参数刻意不写 T：类型固定成 BridgePayload，注册与发送路径上都不需要 unchecked 强转。
 */
record BridgePayload(CustomPacketPayload.Type<BridgePayload> type, Payload value) implements CustomPacketPayload {}
```

### `platform/PlatformContext.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetContext;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.Nullable;

record PlatformContext(IPayloadContext handle) implements NetContext {
    @Override
    public @Nullable ServerPlayer sender() {
        return this.handle.player() instanceof ServerPlayer player ? player : null;
    }

    @Override
    public void enqueue(Runnable task) {
        this.handle.enqueueWork(task);
    }
}
```

### `platform/PlatformPayloadType.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetDirection;
import me.kall.netbridge.bridge.Payload;
import me.kall.netbridge.bridge.PayloadType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.function.Function;

final class PlatformPayloadType<T extends Payload> extends PayloadType<T> {
    final CustomPacketPayload.Type<BridgePayload> type;
    final StreamCodec<FriendlyByteBuf, BridgePayload> codec;

    private final IPayloadHandler<BridgePayload> handler;

    PlatformPayloadType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        super(id, direction, clazz, reader);
        this.type = new CustomPacketPayload.Type<>(id);
        this.codec = CustomPacketPayload.codec((payload, buf) -> payload.value().write(buf),
                buf -> new BridgePayload(this.type, reader.apply(buf)));
        this.handler = (payload, ctx) -> payload.value().handle(new PlatformContext(ctx));
    }

    void register(PayloadRegistrar registrar) {
        switch (this.direction) {
            case TO_SERVER -> registrar.playToServer(this.type, this.codec, this.handler);
            case TO_CLIENT -> registrar.playToClient(this.type, this.codec, this.handler);
            case BIDIRECTIONAL -> registrar.playBidirectional(this.type, this.codec, this.handler);
        }
    }
}
```

`StreamCodec<FriendlyByteBuf, BridgePayload>` 能满足 `StreamCodec<? super RegistryFriendlyByteBuf, ? super BridgePayload>` 的要求（逆变），所以不需要 `RegistryFriendlyByteBuf` 出现在共享代码里。

### `platform/NetPlatform.java`

```java
package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetDirection;
import me.kall.netbridge.bridge.Payload;
import me.kall.netbridge.bridge.PayloadType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class NetPlatform {
    private static final String PROTOCOL_VERSION = "1";
    private static final Map<Class<?>, PayloadType<?>> BY_CLASS = new HashMap<>();

    public static <T extends Payload> PayloadType<T> newType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        PlatformPayloadType<T> type = new PlatformPayloadType<>(id, direction, clazz, reader);
        BY_CLASS.put(clazz, type);
        return type;
    }

    public static void onRegisterPayloads(RegisterPayloadHandlersEvent event, List<PayloadType<?>> payloads) {
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION);
        for (PayloadType<?> type : payloads) {
            ((PlatformPayloadType<?>) type).register(registrar);
        }
    }

    public static PayloadType<?> typeOf(Payload payload) {
        PayloadType<?> type = BY_CLASS.get(payload.getClass());
        if (type == null) throw new IllegalArgumentException("Payload " + payload.getClass().getName() + " is not listed in Packets.ALL");
        return type;
    }

    public static void toServer(Payload payload) {
        PacketDistributor.sendToServer(wrap(payload));
    }

    public static void toPlayer(ServerPlayer player, Payload payload) {
        PacketDistributor.sendToPlayer(player, wrap(payload));
    }

    public static void toAll(Payload payload) {
        PacketDistributor.sendToAllPlayers(wrap(payload));
    }

    public static void toDimension(ServerLevel level, Payload payload) {
        PacketDistributor.sendToPlayersInDimension(level, wrap(payload));
    }

    public static void toNear(ServerLevel level, double x, double y, double z, double radius, Payload payload) {
        PacketDistributor.sendToPlayersNear(level, null, x, y, z, radius, wrap(payload));
    }

    public static void toTracking(Entity entity, Payload payload) {
        PacketDistributor.sendToPlayersTrackingEntity(entity, wrap(payload));
    }

    public static void toTrackingAndSelf(Entity entity, Payload payload) {
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(entity, wrap(payload));
    }

    private static BridgePayload wrap(Payload payload) {
        return new BridgePayload(((PlatformPayloadType<?>) typeOf(payload)).type, payload);
    }
}
```

## 5. 业务层

### `Packets.java`（唯一需要人工维护的注册表）

```java
package me.kall.guymisstep.network;

import me.kall.guymisstep.GuyMisstep;
import me.kall.netbridge.bridge.NetDirection;
import me.kall.netbridge.bridge.Net;
import me.kall.netbridge.bridge.PayloadType;

import java.util.List;

public final class Packets {
    public static final PayloadType<FallingBlockNotifyPacket> FALLING_BLOCK_NOTIFY = Net.payload(
            Net.id(GuyMisstep.MOD_ID, "falling_block_notify"), NetDirection.TO_SERVER,
            FallingBlockNotifyPacket.class, FallingBlockNotifyPacket::new);

    public static final PayloadType<DataCleanPacket> DATA_CLEAN = Net.payload(
            Net.id(GuyMisstep.MOD_ID, "data_clean"), NetDirection.TO_CLIENT,
            DataCleanPacket.class, DataCleanPacket::new);

    public static final List<PayloadType<?>> ALL = List.of(FALLING_BLOCK_NOTIFY, DATA_CLEAN);

    private Packets() {}
}
```

`ALL` 必须显式列出：注册发生在启动期，纯客户端的包在服务端注册阶段可能还没被任何代码引用，靠「类加载自动登记」会漏。顺序只影响 1201 的 int id，因此**已有条目不要重排，新增往后加**。

### `FallingBlockNotifyPacket.java`（两版本同一份）

```java
package me.kall.guymisstep.network;

import me.kall.netbridge.bridge.Net;
import me.kall.netbridge.bridge.NetContext;
import me.kall.netbridge.bridge.Payload;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.FallingBlock;

public record FallingBlockNotifyPacket(BlockPos pos) implements Payload {
    public FallingBlockNotifyPacket(FriendlyByteBuf buf) {
        this(buf.readBlockPos());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeBlockPos(this.pos);
    }

    @Override
    public void handle(NetContext ctx) {
        ctx.enqueue(() -> {
            ServerPlayer player = ctx.sender();
            if (player == null) return;

            ServerLevel level = player.serverLevel();
            if (!level.isLoaded(this.pos)) return;

            BlockPos.MutableBlockPos cursor = this.pos.mutable();
            while (level.isLoaded(cursor)) {
                var state = level.getBlockState(cursor);
                if (state.isAir()) break;
                if (!(state.getBlock() instanceof FallingBlock block)) break;
                level.scheduleTick(cursor, block, 1);
                cursor.move(0, -1, 0);
            }

            Net.toPlayer(player, new DataCleanPacket(this.pos));
        });
    }
}
```

### `DataCleanPacket.java`

```java
package me.kall.guymisstep.network;

import me.kall.guymisstep.api.PacketSender;
import me.kall.netbridge.bridge.NetContext;
import me.kall.netbridge.bridge.Payload;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

import java.util.Optional;

public record DataCleanPacket(BlockPos pos) implements Payload {
    public DataCleanPacket(FriendlyByteBuf buf) {
        this(buf.readBlockPos());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeBlockPos(this.pos);
    }

    @Override
    public void handle(NetContext ctx) {
        ctx.enqueue(() -> Optional.ofNullable(Minecraft.getInstance().player)
                .ifPresent(player -> ((PacketSender) player).guyMisstep$setIsNotSending(this.pos.asLong())));
    }
}
```

### DragIt 风格的 `Handler` 基类

DragIt 现有的 `Handler` 几乎就是这个接口的雏形，改成：

```java
package me.kall.dragit.network.base;

import me.kall.netbridge.bridge.NetContext;
import me.kall.netbridge.bridge.Payload;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

public abstract class Handler implements Payload {
    @Override
    public final void handle(NetContext ctx) {
        this.handle(ctx.sender());
    }

    public abstract void handle(@Nullable ServerPlayer player);
}
```

15 个具体 packet 一个字符都不用改（只删掉各自的 `@Override public Type type()` 与 `CustomPacketPayload` import）。

## 6. 主类接线

1.20.1：

```java
@Mod(GuyMisstep.MOD_ID)
public final class GuyMisstep {
    public GuyMisstep(FMLJavaModLoadingContext context) {
        NetPlatform.init(MOD_ID, Packets.ALL);
    }
}
```

1.21.1：

```java
@Mod(GuyMisstep.MOD_ID)
public final class GuyMisstep {
    public GuyMisstep(IEventBus modBus) {
        modBus.addListener(event -> NetPlatform.onRegisterPayloads(event, Packets.ALL));
    }
}
```

两行接线都在「本来就按版本重写的 mod 主类」里，不构成额外迁移成本。`RegistryFriendlyByteBuf` 在收包时由 NeoForge 传入，业务 `write(FriendlyByteBuf)` 直接可用；需要 registry 的话见 [05-limits.md](05-limits.md)。

## 7. 编译验证

切换配置各编一次，全部离线优先：

```
gradlew clean build --offline
```

`minecraft_version` 与 `loom.platform` 必须成对改，`-P` 覆盖不一定生效，稳妥做法是改 `gradle.properties` 的两行再编。**切换平台前先 `clean`**：两个平台的类多数同名会互相覆盖，但 `BridgePayload` 这种只在 Neo 侧存在的类会以陈旧 `.class` 的形式残留进 Forge 的 jar（不在运行路径上，但会让产物不干净）。

编过之后启动游戏做联机自测（单机开 LAN 即可覆盖双端路径），检查项见 [04-migration.md](04-migration.md) 的验收清单。
