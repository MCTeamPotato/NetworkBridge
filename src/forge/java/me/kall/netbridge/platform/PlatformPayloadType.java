package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.NetDirection;
import me.kall.netbridge.bridge.Payload;
import me.kall.netbridge.bridge.PayloadType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.simple.SimpleChannel;
import org.jetbrains.annotations.NotNull;

import java.util.function.Function;

final class PlatformPayloadType<T extends Payload> extends PayloadType<T> {
    PlatformPayloadType(ResourceLocation id, NetDirection direction, Class<T> clazz, Function<FriendlyByteBuf, T> reader) {
        super(id, direction, clazz, reader);
    }

    void register(@NotNull SimpleChannel channel, int index) {
        channel.registerMessage(index, this.clazz, Payload::write, this::read, (msg, supplier) -> {
            msg.handle(new PlatformContext(supplier.get()));
            supplier.get().setPacketHandled(true);
        });
    }
}
