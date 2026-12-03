package com.smarttriage.task;

import com.smarttriage.service.AppointmentService;
import com.smarttriage.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 超时未支付订单自动关单与号源一致性对账定时任务（带 Redis 分布式锁防多实例重复执行）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutTask {

    private static final DefaultRedisScript<Long> LUA_UNLOCK = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final AppointmentService appointmentService;
    private final ScheduleService scheduleService;
    private final StringRedisTemplate redisTemplate;

    @Scheduled(fixedDelay = 60_000L)
    public void closeExpiredOrders() {
        runWithDistributedLock("lock:task:close_expired", 50, () -> {
            int count = appointmentService.closeExpiredOrders();
            if (count > 0) {
                log.info("超时自动关单并回滚号源: count={}", count);
            }
        });
    }

    @Scheduled(fixedDelay = 300_000L)
    public void reconcileQuotas() {
        runWithDistributedLock("lock:task:reconcile_quotas", 120, () -> {
            int fixed = scheduleService.reconcileActiveScheduleQuotas();
            if (fixed > 0) {
                log.warn("定时对账已自动校准不一致的排班库存: count={}", fixed);
            }
        });
    }

    private void runWithDistributedLock(String lockKey, long ttlSeconds, Runnable task) {
        String lockVal = UUID.randomUUID().toString();
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(lockKey, lockVal, ttlSeconds, TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(locked)) {
            return;
        }
        try {
            task.run();
        } finally {
            redisTemplate.execute(LUA_UNLOCK, Collections.singletonList(lockKey), lockVal);
        }
    }
}
