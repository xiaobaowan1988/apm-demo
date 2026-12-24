package com.example.apm.common;

import org.apache.skywalking.apm.toolkit.trace.CarrierItemRef;
import org.apache.skywalking.apm.toolkit.trace.ContextCarrierRef;

/** 在 SkyWalking 的 ContextCarrier 与 sw8 字符串之间转换。没有挂载 agent 时返回空串。 */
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

    public static ContextCarrierRef toCarrier(String sw8) {
        ContextCarrierRef carrier = new ContextCarrierRef();
        CarrierItemRef item = carrier.items();
        while (item.hasNext()) {
            item = item.next();
            if (HEADER.equals(item.getHeadKey())) {
                item.setHeadValue(sw8);
            }
        }
        return carrier;
    }
}
