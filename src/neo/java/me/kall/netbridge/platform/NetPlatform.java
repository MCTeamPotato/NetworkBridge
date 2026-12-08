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
        for (PayloadType<?> type : payloads) ((PlatformPayloadType<?>) type).register(registrar);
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
