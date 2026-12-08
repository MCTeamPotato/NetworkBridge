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
