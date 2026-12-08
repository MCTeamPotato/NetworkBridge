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
