package com.smarttriage.common;

import lombok.Getter;

/**
 * 业务错误码枚举。
 */
@Getter
public enum ErrorCode {

    BAD_REQUEST(400, "请求参数有误"),
    UNAUTHORIZED(401, "未登录或登录已过期"),
    FORBIDDEN(403, "无权访问该资源"),
    NOT_FOUND(404, "目标资源不存在"),
    TOO_MANY_REQUESTS(429, "请求过于频繁，请稍后再试"),

    SCHEDULE_NO_QUOTA(1001, "该排班号源已约满"),
    DUPLICATE_APPOINTMENT(1002, "同一就诊人同一时段同科室不可重复挂号"),
    ORDER_STATUS_INVALID(1003, "当前订单状态不支持此操作"),
    LOCK_FAILED(1004, "操作排队中，请勿重复提交"),
    INTERNAL_ERROR(500, "系统内部异常");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }
}
