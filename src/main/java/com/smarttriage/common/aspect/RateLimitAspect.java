package com.smarttriage.common.aspect;

import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.annotation.RateLimit;
import com.smarttriage.config.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collections;

/**
 * AOP + Redis Lua 原子限流切面（保护抢号与 AI 对话接口）。
 */
@Aspect
@Component
@RequiredArgsConstructor
public class RateLimitAspect {

    private static final DefaultRedisScript<Long> LUA_RATE_LIMIT = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) " +
            "if c == 1 then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1])) end " +
            "return c",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    @Around("@annotation(rateLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        Long userId = UserContext.getUserId();
        String subject = userId != null ? ("u:" + userId) : ("ip:" + resolveClientIp());
        String redisKey = "rate_limit:" + rateLimit.key() + ":" + subject;

        Long count = redisTemplate.execute(
                LUA_RATE_LIMIT,
                Collections.singletonList(redisKey),
                String.valueOf(rateLimit.windowSeconds())
        );
        if (count != null && count > rateLimit.maxRequests()) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return joinPoint.proceed();
    }

    private String resolveClientIp() {
        var attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servletAttrs) {
            HttpServletRequest req = servletAttrs.getRequest();
            String xff = req.getHeader("X-Forwarded-For");
            if (StringUtils.hasText(xff)) {
                return xff.split(",")[0].trim();
            }
            String realIp = req.getHeader("X-Real-IP");
            if (StringUtils.hasText(realIp)) {
                return realIp.trim();
            }
            if (StringUtils.hasText(req.getRemoteAddr())) {
                return req.getRemoteAddr();
            }
        }
        return "unknown";
    }
}
