package me.kall.netbridge.bridge;

import me.kall.netbridge.platform.NetPlatform;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.NotNull;

import java.util.function.Function;

public final class Net {
    private Net() {}

    /** 跨版本安全的 ResourceLocation 构造：1.20.1 无 fromNamespaceAndPath，两版都有 tryBuild。 */
    public static @NotNull ResourceLocation id(String namespace, String path) {
        ResourceLocation id = ResourceLocation.tryBuild(namespace, path);
        if (id == null) throw new IllegalArgumentException("Invalid payload id: " + namespace + ":" + path);
        return id;
    }

    public static <T extends Payload> @NotNull PayloadType<T> payload(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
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
    public static void toAllExcept(@NotNull ServerPlayer excluded, Payload payload) {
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
