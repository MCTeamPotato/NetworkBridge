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
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class NetPlatform {
    private static final String PROTOCOL_VERSION = "1";
    private static final Map<Class<?>, PayloadType<?>> BY_CLASS = new HashMap<>();

    private static SimpleChannel channel;

    public static <T extends Payload> @NotNull PayloadType<T> newType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        PlatformPayloadType<T> type = new PlatformPayloadType<>(id, direction, clazz, reader);
        BY_CLASS.put(clazz, type);
        return type;
    }

    public static void init(String modId, @NotNull List<PayloadType<?>> payloads) {
        channel = NetworkRegistry.newSimpleChannel(Net.id(modId, "main"), () -> PROTOCOL_VERSION, PROTOCOL_VERSION::equals, PROTOCOL_VERSION::equals);

        int index = 0;
        for (PayloadType<?> type : payloads) {
            ((PlatformPayloadType<?>) type).register(channel, index++);
        }
    }

    public static @NotNull PayloadType<?> typeOf(@NotNull Payload payload) {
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

    public static void toDimension(@NotNull ServerLevel level, Payload payload) {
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
