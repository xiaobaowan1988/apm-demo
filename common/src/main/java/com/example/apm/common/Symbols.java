package com.example.apm.common;

import java.util.List;

/** 交易对与集群内部使用的整型 ID 的映射。只能在末尾追加：ID 已写入 Raft 日志。 */
public final class Symbols {
    private static final List<String> NAMES = List.of("BTC-USDT", "ETH-USDT");

    private Symbols() {
    }

    public static int idOf(String name) {
        int index = NAMES.indexOf(name);
        if (index < 0) {
            throw new IllegalArgumentException("unknown symbol: " + name);
        }
        return index + 1;
    }

    public static String nameOf(int id) {
        return NAMES.get(id - 1);
    }
}
