package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.OrderStatus;
import com.smarttriage.dto.AppointmentCreateRequest;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.entity.Doctor;
import com.smarttriage.entity.Patient;
import com.smarttriage.entity.Schedule;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.mapper.DoctorMapper;
import com.smarttriage.mapper.PatientMapper;
import com.smarttriage.mapper.ScheduleMapper;
import com.smarttriage.service.AppointmentService;
import com.smarttriage.service.QueueService;
import com.smarttriage.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 挂号核心交易服务：锁外置事务边界 + Redis Lua 预扣与安全回滚 + 原子扣减 + CAS 超时关单。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AppointmentServiceImpl implements AppointmentService {

    private static final DefaultRedisScript<Long> LUA_DECR_QUOTA = new DefaultRedisScript<>(
            "local val = redis.call('get', KEYS[1]) " +
            "if not val then return -1 end " +
            "if val == 'NONE' then return -2 end " +
            "local q = tonumber(val) " +
            "if not q or q <= 0 then return 0 end " +
            "redis.call('decr', KEYS[1]) return 1",
            Long.class
    );

    /**
     * 安全回滚库存：仅当 key 存在、为合法数字且未超过总号源上限时才递增，
     * 避免对已过期 key 凭空置 1 或对停诊标记 NONE 抛异常。
     */
    private static final DefaultRedisScript<Long> LUA_SAFE_INCR_QUOTA = new DefaultRedisScript<>(
            "local val = redis.call('get', KEYS[1]) " +
            "if not val or val == 'NONE' then return 0 end " +
            "local q = tonumber(val) " +
            "local maxQ = tonumber(ARGV[1]) " +
            "if not q then return 0 end " +
            "if maxQ and maxQ > 0 and q >= maxQ then return 0 end " +
            "return redis.call('incr', KEYS[1])",
            Long.class
    );

    private static final DefaultRedisScript<Long> LUA_UNLOCK = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final ScheduleMapper scheduleMapper;
    private final DoctorMapper doctorMapper;
    private final PatientMapper patientMapper;
    private final AppointmentOrderMapper orderMapper;
    private final QueueService queueService;
    private final ScheduleService scheduleService;
    private final StringRedisTemplate redisTemplate;
    private final TransactionTemplate transactionTemplate;

    @Value("${smart-triage.order.pay-timeout-minutes:15}")
    private int payTimeoutMinutes;

    @Value("${smart-triage.order.daily-cancel-limit:3}")
    private int dailyCancelLimit;

    @Value("${smart-triage.order.am-cancel-cutoff:08:30}")
    private String amCancelCutoff;

    @Value("${smart-triage.order.pm-cancel-cutoff:14:00}")
    private String pmCancelCutoff;

    @Override
    public List<AppointmentOrder> listMyOrders(Long userId) {
        return orderMapper.selectList(
                new LambdaQueryWrapper<AppointmentOrder>()
                        .eq(AppointmentOrder::getUserId, userId)
                        .orderByDesc(AppointmentOrder::getCreatedAt)
        );
    }

    @Override
    public AppointmentOrder createAppointment(Long userId, AppointmentCreateRequest request) {
        Patient patient = patientMapper.selectById(request.getPatientId());
        if (patient == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "就诊人不存在");
        }
        if (!userId.equals(patient.getUserId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }

        String riskKey = cancelRiskKey(userId);
        String cancelCount = redisTemplate.opsForValue().get(riskKey);
        if (cancelCount != null && Integer.parseInt(cancelCount) >= dailyCancelLimit) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS.getCode(), "今日退号或超时次数已达上限（" + dailyCancelLimit + "次），请明日再试");
        }

        // 分布式锁包裹在 DB 事务外层，确保事务完全提交后再释放锁
        String lockKey = "lock:appt:" + request.getPatientId() + ":" + request.getScheduleId();
        String lockVal = UUID.randomUUID().toString();
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(lockKey, lockVal, 10, TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(locked)) {
            throw new BizException(ErrorCode.LOCK_FAILED);
        }

        String quotaKey = "schedule:quota:" + request.getScheduleId();
        boolean redisDeducted = false;
        try {
            Long pass = redisTemplate.execute(LUA_DECR_QUOTA, Collections.singletonList(quotaKey));
            if (Long.valueOf(-1L).equals(pass)) {
                warmupScheduleQuotaIfAbsent(request.getScheduleId());
                pass = redisTemplate.execute(LUA_DECR_QUOTA, Collections.singletonList(quotaKey));
            }
            if (Long.valueOf(-2L).equals(pass)) {
                throw new BizException(ErrorCode.NOT_FOUND.getCode(), "排班不存在或已停诊");
            }
            if (pass == null || pass <= 0L) {
                throw new BizException(ErrorCode.SCHEDULE_NO_QUOTA);
            }
            redisDeducted = true;

            AppointmentOrder order = transactionTemplate.execute(status -> {
                int updated = scheduleMapper.decrementQuota(request.getScheduleId());
                if (updated <= 0) {
                    throw new BizException(ErrorCode.SCHEDULE_NO_QUOTA);
                }

                Schedule schedule = scheduleMapper.selectById(request.getScheduleId());
                Doctor doctor = doctorMapper.selectById(schedule.getDoctorId());

                AppointmentOrder newOrder = new AppointmentOrder();
                newOrder.setOrderNo("ST" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 4).toUpperCase());
                newOrder.setUserId(userId);
                newOrder.setPatientId(request.getPatientId());
                newOrder.setScheduleId(schedule.getId());
                newOrder.setDeptId(schedule.getDeptId());
                newOrder.setDoctorId(schedule.getDoctorId());
                newOrder.setWorkDate(schedule.getWorkDate());
                newOrder.setTimeSlot(schedule.getTimeSlot());
                newOrder.setFee(doctor.getFee());
                newOrder.setStatus(OrderStatus.PENDING_PAY.getCode());
                newOrder.setExpireTime(LocalDateTime.now().plusMinutes(payTimeoutMinutes));
                newOrder.setCreatedAt(LocalDateTime.now());
                orderMapper.insert(newOrder);
                return newOrder;
            });

            scheduleService.evictScheduleCache();
            return order;
        } catch (RuntimeException ex) {
            if (redisDeducted) {
                safeRollbackRedisQuota(request.getScheduleId());
            }
            throw ex;
        } finally {
            redisTemplate.execute(LUA_UNLOCK, Collections.singletonList(lockKey), lockVal);
        }
    }

    private void warmupScheduleQuotaIfAbsent(Long scheduleId) {
        String warmupLock = "lock:warmup:" + scheduleId;
        String lockVal = UUID.randomUUID().toString();
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(warmupLock, lockVal, 5, TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(locked)) {
            return;
        }
        try {
            String quotaKey = "schedule:quota:" + scheduleId;
            if (Boolean.TRUE.equals(redisTemplate.hasKey(quotaKey))) {
                return;
            }
            Schedule schedule = scheduleMapper.selectById(scheduleId);
            if (schedule == null || schedule.getStatus() == null || schedule.getStatus() != 1) {
                // 缓存空值标记 60 秒，防止不存在的排班 ID 恶意穿透数据库
                redisTemplate.opsForValue().set(quotaKey, "NONE", 60, TimeUnit.SECONDS);
                throw new BizException(ErrorCode.NOT_FOUND.getCode(), "排班不存在或已停诊");
            }
            long ttlSeconds = 7L * 86400 + ThreadLocalRandom.current().nextLong(3600);
            redisTemplate.opsForValue().setIfAbsent(quotaKey, String.valueOf(schedule.getAvailableQuota()), ttlSeconds, TimeUnit.SECONDS);
        } finally {
            redisTemplate.execute(LUA_UNLOCK, Collections.singletonList(warmupLock), lockVal);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AppointmentOrder payOrder(Long userId, String orderNo) {
        AppointmentOrder order = orderMapper.selectOne(
                new LambdaQueryWrapper<AppointmentOrder>()
                        .eq(AppointmentOrder::getOrderNo, orderNo)
                        .eq(AppointmentOrder::getUserId, userId)
        );
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND);
        }
        if (OrderStatus.PAID.getCode() == order.getStatus()) {
            return order; // 幂等返回
        }
        if (OrderStatus.TIMEOUT_CLOSED.getCode() == order.getStatus()) {
            log.warn("订单已超时关闭仍收到支付请求，触发模拟原路退款: orderNo={}", orderNo);
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID.getCode(), "订单已超时关闭，如已扣款将原路退回，请重新挂号");
        }
        if (OrderStatus.PENDING_PAY.getCode() != order.getStatus()) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID);
        }

        LocalDateTime now = LocalDateTime.now();
        int updated = orderMapper.update(null, new LambdaUpdateWrapper<AppointmentOrder>()
                .eq(AppointmentOrder::getId, order.getId())
                .eq(AppointmentOrder::getStatus, OrderStatus.PENDING_PAY.getCode())
                .gt(AppointmentOrder::getExpireTime, now)
                .set(AppointmentOrder::getStatus, OrderStatus.PAID.getCode())
                .set(AppointmentOrder::getPaidAt, now));
        if (updated <= 0) {
            log.warn("支付撞上超时截止窗口，触发模拟原路退款: orderNo={}", orderNo);
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID.getCode(), "订单已过缴费时限，如已扣款将原路退回，请重新挂号");
        }

        Integer queueNo = queueService.assignQueueNo(order.getScheduleId());
        orderMapper.update(null, new LambdaUpdateWrapper<AppointmentOrder>()
                .eq(AppointmentOrder::getId, order.getId())
                .set(AppointmentOrder::getQueueNo, queueNo));
        return orderMapper.selectById(order.getId());
    }

    @Override
    public AppointmentOrder cancelOrder(Long userId, String orderNo) {
        AppointmentOrder order = orderMapper.selectOne(
                new LambdaQueryWrapper<AppointmentOrder>()
                        .eq(AppointmentOrder::getOrderNo, orderNo)
                        .eq(AppointmentOrder::getUserId, userId)
        );
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND);
        }
        if (OrderStatus.CANCELLED.getCode() == order.getStatus()) {
            return order;
        }
        if (order.getStatus() != OrderStatus.PENDING_PAY.getCode() && order.getStatus() != OrderStatus.PAID.getCode()) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID);
        }

        // 已支付订单需在对应时段开诊前退号（截止时间由配置文件指定）
        if (order.getStatus() == OrderStatus.PAID.getCode()) {
            LocalTime cutoff = LocalTime.parse("AM".equalsIgnoreCase(order.getTimeSlot()) ? amCancelCutoff : pmCancelCutoff);
            LocalDateTime deadline = LocalDateTime.of(order.getWorkDate(), cutoff);
            if (LocalDateTime.now().isAfter(deadline)) {
                throw new BizException(ErrorCode.ORDER_STATUS_INVALID.getCode(), "已超过开诊退号截止时间，请前往门诊收费窗口办理");
            }
        }

        // 显式提交 DB 事务后再同步回滚 Redis 库存、记录退号风控并失效列表缓存
        Boolean cancelled = transactionTemplate.execute(status -> {
            int updated = orderMapper.update(null, new LambdaUpdateWrapper<AppointmentOrder>()
                    .eq(AppointmentOrder::getId, order.getId())
                    .in(AppointmentOrder::getStatus, OrderStatus.PENDING_PAY.getCode(), OrderStatus.PAID.getCode())
                    .set(AppointmentOrder::getStatus, OrderStatus.CANCELLED.getCode()));
            if (updated > 0) {
                scheduleMapper.incrementQuota(order.getScheduleId());
                return true;
            }
            return false;
        });

        if (Boolean.TRUE.equals(cancelled)) {
            safeRollbackRedisQuota(order.getScheduleId());
            recordCancelRisk(userId);
            scheduleService.evictScheduleCache();
        }
        return orderMapper.selectById(order.getId());
    }

    @Override
    public int closeExpiredOrders() {
        List<AppointmentOrder> expired = orderMapper.selectList(
                new LambdaQueryWrapper<AppointmentOrder>()
                        .eq(AppointmentOrder::getStatus, OrderStatus.PENDING_PAY.getCode())
                        .lt(AppointmentOrder::getExpireTime, LocalDateTime.now())
        );
        int closed = 0;
        for (AppointmentOrder order : expired) {
            try {
                Boolean success = transactionTemplate.execute(status -> {
                    int updated = orderMapper.update(null, new LambdaUpdateWrapper<AppointmentOrder>()
                            .eq(AppointmentOrder::getId, order.getId())
                            .eq(AppointmentOrder::getStatus, OrderStatus.PENDING_PAY.getCode())
                            .set(AppointmentOrder::getStatus, OrderStatus.TIMEOUT_CLOSED.getCode()));
                    if (updated > 0) {
                        scheduleMapper.incrementQuota(order.getScheduleId());
                        return true;
                    }
                    return false;
                });
                if (Boolean.TRUE.equals(success)) {
                    safeRollbackRedisQuota(order.getScheduleId());
                    recordCancelRisk(order.getUserId());
                    closed++;
                }
            } catch (Exception ex) {
                log.error("超时关单处理失败: orderId={}, orderNo={}", order.getId(), order.getOrderNo(), ex);
            }
        }
        if (closed > 0) {
            scheduleService.evictScheduleCache();
        }
        return closed;
    }

    private void safeRollbackRedisQuota(Long scheduleId) {
        Schedule schedule = scheduleMapper.selectById(scheduleId);
        if (schedule == null || schedule.getStatus() == null || schedule.getStatus() != 1) {
            return;
        }
        int totalQuota = schedule.getTotalQuota() == null ? 0 : schedule.getTotalQuota();
        redisTemplate.execute(
                LUA_SAFE_INCR_QUOTA,
                Collections.singletonList("schedule:quota:" + scheduleId),
                String.valueOf(totalQuota)
        );
    }

    private String cancelRiskKey(Long userId) {
        return "risk:cancel:" + userId + ":" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    private void recordCancelRisk(Long userId) {
        String key = cancelRiskKey(userId);
        Long cnt = redisTemplate.opsForValue().increment(key);
        if (cnt != null && cnt == 1L) {
            redisTemplate.expire(key, 1, TimeUnit.DAYS);
        }
    }
}
