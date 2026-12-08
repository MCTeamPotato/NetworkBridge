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
