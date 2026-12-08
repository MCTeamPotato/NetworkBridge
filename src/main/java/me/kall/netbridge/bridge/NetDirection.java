package me.kall.netbridge.bridge;

/** 声明一条 payload 的合法流向。1.21.1 会据此选择 playToServer / playToClient / playBidirectional。 */
public enum NetDirection {
    TO_SERVER,
    TO_CLIENT,
    BIDIRECTIONAL
}
