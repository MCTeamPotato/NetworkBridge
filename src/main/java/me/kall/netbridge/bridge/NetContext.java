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
