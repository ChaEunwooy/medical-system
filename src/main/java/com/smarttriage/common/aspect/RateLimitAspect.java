package com.smarttriage.common.aspect;

import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.annotation.RateLimit;
import com.smarttriage.config.UserContext;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * AOP + Redis 限流切面（保护抢号与 AI 对话接口）。
 */
@Aspect
@Component
@RequiredArgsConstructor
public class RateLimitAspect {

    private final StringRedisTemplate redisTemplate;

    @Around("@annotation(rateLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        Long userId = UserContext.getUserId();
        String subject = userId != null ? String.valueOf(userId) : "anon";
        String redisKey = "rate_limit:" + rateLimit.key() + ":" + subject;

        Long count = redisTemplate.opsForValue().increment(redisKey);
        if (count != null && count == 1L) {
            redisTemplate.expire(redisKey, rateLimit.windowSeconds(), TimeUnit.SECONDS);
        }
        if (count != null && count > rateLimit.maxRequests()) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return joinPoint.proceed();
    }
}
