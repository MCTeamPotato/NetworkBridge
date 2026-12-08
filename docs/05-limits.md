# 05 · 边界与已知取舍

## 1. 覆盖范围

只覆盖 **play 阶段、双向自定义包、纯数据负载**。以下都不在范围内，需要单独处理。

### 1.1 configuration / login 阶段

1.20.1 没有配置阶段这个概念，1.21.1 有（`configurationToClient` / `commonToClient`）。两边没有共同语义，硬抽象只会得到一个在 1201 上永远是空操作的接口。若某个功能确实需要配置阶段通信（例如登录时同步客户端配置），在 `platform` 层单独写，不往 `Payload` / `Net` 上加方法。

### 1.2 依赖注册表的序列化

共享层只给 `FriendlyByteBuf`。1.21.1 的 `RegistryFriendlyByteBuf` 多一个 `registryAccess()`，1.20.1 没有，所以下列内容**不能**直接进 `Payload#write`：

- `ItemStack` / `Ingredient` / `Holder<T>` / `DataComponentMap` / 任何需要 `RegistryAccess` 才能解析的对象；
- 依赖 `StreamCodec.composite` + `ByteBufCodecs` 的组合式编解码（1.20.1 没有这些类）。

可行的处理顺序：

1. 折算成与注册表无关的数据（`ResourceLocation` + `int` + NBT）再发——绝大多数同步场景够用；
2. 如果必须要发 `ItemStack`，用 NBT 中转：1.20.1 `stack.save(new CompoundTag())`，1.21.1 `CustomData`/`DataComponents` 路径不同，这段代码天然要分版本，放在业务侧的 `platform` 小工具里，而不是放进 `Payload`；
3. 实在绕不开，就把这个包标成「非共享包」，在两侧各写一份，明确接受它无法跨版本共用。

### 1.3 包体积

两个版本的限制一致，且与桥接层无关：

- 客户端方向单包 ≤ 1 MiB；
- 服务端方向单包 < 32 KiB。

DragIt 的贴图/视频走的是 `byte[]` 分片 + `cache` 请求-响应，这套设计在迁移后原样保留，不要因为「改成了 record」就把分片逻辑合并成一次大包。

### 1.4 其它

- 不覆盖 1.20.1 的 `EventChannel`（本项目两个模组都没用，`SimpleChannel` 已经够）。
- 不覆盖 Fabric。要覆盖 Fabric 就得引入真正的多加载器抽象，那是另一个量级的事。

## 2. 不抹平的行为差异

桥接层把「写错就崩」的部分收敛了，但有几处差异是**语义层面**的，只能靠约定：

| 差异 | 现状 | 影响 |
| --- | --- | --- |
| 方向严格性 | 1201 的 `SimpleChannel` 一个通道什么方向都能发；1211 注册即锁定方向 | `Net` 的门面校验补上了这一层，但绕过 `Net` 直接调 `NetPlatform` 就没有保护 |
| 通道可选性 | 1211 有 `registrar.optional()`；1201 只能靠 `newSimpleChannel` 的版本谓词 | 需要「对端没装 mod 也不断开」时，1201 做不到等价效果，必须在平台层按版本处理 |
| 未注册 payload | 1201 客户端忽略未知 channel；1211 更严格 | 跨端（尤其与服务端无该 mod 的客户端）发送前先确认对端能力，不要默认「发了就丢」 |
| 协议版本 | 1201 用谓词，1211 用 `registrar("1")` + `versioned()` | 桥接层固定成一个 `PROTOCOL_VERSION = "1"` 常量，两边一起改，不要单边改 |
| 处理线程 | 21.1 默认网络线程；21.4 起默认主线程 | 统一 `ctx.enqueue(...)` 后两版行为一致；到 21.4+ 这个 enqueue 变成冗余但无害，不要为了「优化」去掉 |

## 3. 已知取舍

1. **客户端 `sender()` 恒为 null。** 这是为了与 1201 的 `getSender()` 对齐。代价是客户端 handler 要自己 `Minecraft.getInstance().player`——与本项目现有代码习惯一致，不算新增负担。若强行在这里做跨版本统一，就得引入 dist 分支，反而更脆。
2. **`NetDirection` 比 `Direction` 多三个字符。** 换来的是与 `net.minecraft.core.Direction` 无歧义：`Packets` 里两者可以同时 `import`，不需要全限定名。字段名仍叫 `direction`，枚举值名不变。
3. **注册表要手写一行。** 换来的是「纯客户端包不会漏注册」。这行维护成本与现状的 `registerMessage` 列表相同，不是退步。
4. **1201 的 int id 顺序敏感。** `ALL` 里插入或重排会让后续包的 id 变化；两端同时更新没问题（同一份列表），但**不能只更新一端**。这条与现状完全一致。
5. **一个包一个 `Class` 映射。** `typeOf` 用 `payload.getClass()` 精确查找，因此继承体系里只有**具体类**能注册。DragIt 的 `PaintingPacket` 这类中间基类本来就不注册，符合现状；如果将来想让子类共用父类的注册项，需要改成向上遍历，目前不做。

## 4. 往 1.21.4 / 1.21.5+ 走

NeoForge 21.x 内部网络 API 相对稳定，预期只需动 `src/neo/java`：

- `RegisterPayloadHandlersEvent` + `PayloadRegistrar` 的 `playToServer/playToClient/playBidirectional` 在 21.4 / 21.8 仍是这套（javadoc 已确认），大概率不用改；
- 唯一要注意的是 21.4 起 handler 默认在主线程执行：`PlatformContext#enqueue` 仍是安全的（会把任务排到主线程），但如果将来 `enqueueWork` 被移除，改这一个方法即可；
- 若 `CustomPacketPayload.Type` 或 `StreamCodec` 的泛型约束收紧，受影响范围就是 `PlatformPayloadType` 一个文件。

`src/main/java` 与业务 packet 应当保持零改动——这正是判断桥接层是否设计成功的标准。

反方向（1.20.1 → 1.20.4 Forge）不需要动共享层，重写 `src/forge/java` 三个文件即可，因为 Forge 从 1.20.2 起也切到了 payload 体系（此时 `platform/forge` 会变得和 `platform/neo` 几乎一样）。

## 5. 同源工程里与网络无关、但一定会撞到的差异

这些不属于桥接层，但用一个 `minecraft_version` 切两版时同样会踩：

| 项 | 1.20.1 | 1.21.1 |
| --- | --- | --- |
| `pack.mcmeta` | `pack_format` 15 | `pack_format` 34，data 48 |
| mod 元数据 | `META-INF/mods.toml` | `META-INF/neoforge.mods.toml` |
| 主类构造参数 | `FMLJavaModLoadingContext` | `IEventBus` / `Dist` / `ModContainer`，`FMLJavaModLoadingContext` 不再可靠 |
| 物品数据 | `ItemStack#setTag` / `setHoverName` | `DataComponents.CUSTOM_DATA` / `CUSTOM_NAME` |
| `ResourceLocation` 构造 | `new ResourceLocation(ns, path)` / `tryBuild` | `fromNamespaceAndPath`（`tryBuild` 仍在） |

`pack.mcmeta` 建议在 `processResources` 里按 `isNeo` 展开 `pack_format`，与现有 toml 的二选一逻辑放一起，否则 1.21.1 客户端会报资源包版本不符。

## 6. 什么时候该把桥接层做成独立前置 mod

现在是「拷包进工程」。出现下列情况再考虑发 jar：

- 同一份桥接代码要在 3 个以上模组里同步修 bug；
- 需要给外部开发者提供稳定的 API 契约（那就要先冻结 `Net` / `Payload` 的签名，并按 MC 版本发 artifact）。

即便如此，也不建议做成「必装前置」：网络层是纯代码，没有注册表、没有资源，做成依赖的唯一收益是版本统一，代价是玩家多装一个 mod。对当前规模不划算。
