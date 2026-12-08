package me.kall.netbridge.bridge;

import net.minecraft.network.FriendlyByteBuf;

/**
 * 一条自定义包。只依赖 FriendlyByteBuf —— 1.20.1 与 1.21.1 之间唯一稳定的序列化原语。
 * 1.21.1 侧传进来的是 RegistryFriendlyByteBuf，它是 FriendlyByteBuf 的子类，签名无需变化。
 */
public interface Payload {
    void write(FriendlyByteBuf buf);

    /** 在网络线程调用。需要碰游戏状态时请用 ctx.enqueue(...)。 */
    void handle(NetContext ctx);
}
