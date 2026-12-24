package com.example.apm.common;

import org.apache.skywalking.apm.toolkit.trace.CarrierItemRef;
import org.apache.skywalking.apm.toolkit.trace.ContextCarrierRef;

/** 从 SkyWalking 的 ContextCarrier 取出 sw8 字符串。没有挂载 agent 时返回空串。 */
public final class Sw8 {
    private static final String HEADER = "sw8";

    private Sw8() {
    }

    public static String read(ContextCarrierRef carrier) {
        CarrierItemRef item = carrier.items();
        while (item.hasNext()) {
            item = item.next();
            if (HEADER.equals(item.getHeadKey())) {
                return item.getHeadValue() == null ? "" : item.getHeadValue();
            }
        }
        return "";
    }
}
