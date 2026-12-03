package com.smarttriage.common.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口限流注解（基于 Redis 滑动窗口）。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {

    /** 限流键前缀 */
    String key() default "default";

    /** 时间窗口（秒） */
    int windowSeconds() default 60;

    /** 窗口内最大允许请求数 */
    int maxRequests() default 20;
}
