package com.smarttriage.common;

import lombok.Getter;

/**
 * 挂号订单状态机。
 */
@Getter
public enum OrderStatus {
    PENDING_PAY(0, "待支付"),
    PAID(1, "已支付"),
    COMPLETED(2, "已就诊"),
    CANCELLED(3, "已退号"),
    TIMEOUT_CLOSED(4, "超时关闭");

    private final int code;
    private final String desc;

    OrderStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
