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
