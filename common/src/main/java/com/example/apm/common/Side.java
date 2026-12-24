package com.example.apm.common;

public enum Side {
    BUY, SELL;

    public byte code() {
        return (byte) ordinal();
    }

    public static Side of(byte code) {
        return code == 0 ? BUY : SELL;
    }
}
