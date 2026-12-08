package me.kall.netbridge.platform;

import me.kall.netbridge.bridge.Payload;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * NeoForge 要求 payload 自带 type()，业务类不能实现 CustomPacketPayload（1.20.1 没这个接口），
 * 于是用这个通用外壳承载线上类型。record 自动生成的 type() 访问器即满足接口。
 * 类型参数刻意不写 T：类型固定成 BridgePayload，注册与发送路径上都不需要 unchecked 强转。
 */
record BridgePayload(CustomPacketPayload.Type<BridgePayload> type, Payload value) implements CustomPacketPayload {}
