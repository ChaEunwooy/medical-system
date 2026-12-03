package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.OrderStatus;
import com.smarttriage.dto.ScheduleCreateRequest;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.entity.Department;
import com.smarttriage.entity.Doctor;
import com.smarttriage.entity.Schedule;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.mapper.DepartmentMapper;
import com.smarttriage.mapper.DoctorMapper;
import com.smarttriage.mapper.ScheduleMapper;
import com.smarttriage.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduleServiceImpl implements ScheduleService {

    private static final String DEPT_CACHE_KEY = "cache:departments";
    private static final String SCHED_CACHE_PREFIX = "cache:schedules:";
    private static final DefaultRedisScript<Long> LUA_UNLOCK = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final DepartmentMapper departmentMapper;
    private final DoctorMapper doctorMapper;
    private final ScheduleMapper scheduleMapper;
    private final AppointmentOrderMapper appointmentOrderMapper;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public List<Department> listDepartments() {
        return getWithMutexCache(
                DEPT_CACHE_KEY,
                "lock:cache:departments",
                3600 + ThreadLocalRandom.current().nextLong(300),
                new TypeReference<>() {},
                () -> departmentMapper.selectList(null)
        );
    }

    @Override
    public List<Schedule> querySchedules(Long deptId, LocalDate workDate, boolean onlyAvailable) {
        String cacheKey = SCHED_CACHE_PREFIX + (deptId == null ? "all" : deptId)
                + ":" + (workDate == null ? "all" : workDate)
                + ":" + onlyAvailable;
        String lockKey = "lock:" + cacheKey;
        long ttlSeconds = 30 + ThreadLocalRandom.current().nextLong(16);

        return getWithMutexCache(
                cacheKey,
                lockKey,
                ttlSeconds,
                new TypeReference<>() {},
                () -> scheduleMapper.selectList(new LambdaQueryWrapper<Schedule>()
                        .eq(Schedule::getStatus, 1)
                        .eq(deptId != null, Schedule::getDeptId, deptId)
                        .eq(workDate != null, Schedule::getWorkDate, workDate)
                        .gt(onlyAvailable, Schedule::getAvailableQuota, 0))
        );
    }

    private <T> T getWithMutexCache(
            String cacheKey,
            String lockKey,
            long ttlSeconds,
            TypeReference<T> typeRef,
            java.util.function.Supplier<T> dbLoader) {
        T hit = readCache(cacheKey, typeRef);
        if (hit != null) {
            return hit;
        }

        String lockVal = UUID.randomUUID().toString();
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(lockKey, lockVal, 5, TimeUnit.SECONDS);
        if (Boolean.TRUE.equals(locked)) {
            try {
                // 双重检查，避免锁等待期间已有线程写入缓存
                hit = readCache(cacheKey, typeRef);
                if (hit != null) {
                    return hit;
                }
                T data = dbLoader.get();
                try {
                    redisTemplate.opsForValue().set(cacheKey, objectMapper.writeValueAsString(data), ttlSeconds, TimeUnit.SECONDS);
                } catch (Exception e) {
                    log.warn("写入缓存失败: key={}", cacheKey, e);
                }
                return data;
            } finally {
                redisTemplate.execute(LUA_UNLOCK, Collections.singletonList(lockKey), lockVal);
            }
        }

        // 未抢到锁的并发请求短暂等待后重试读缓存，避免同时击穿 DB
        for (int i = 0; i < 3; i++) {
            try {
                Thread.sleep(40);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
            hit = readCache(cacheKey, typeRef);
            if (hit != null) {
                return hit;
            }
        }
        return dbLoader.get();
    }

    private <T> T readCache(String cacheKey, TypeReference<T> typeRef) {
        try {
            String cached = redisTemplate.opsForValue().get(cacheKey);
            if (StringUtils.hasText(cached)) {
                return objectMapper.readValue(cached, typeRef);
            }
        } catch (Exception e) {
            log.warn("读取缓存失败: key={}", cacheKey, e);
        }
        return null;
    }

    @Override
    public Schedule createSchedule(ScheduleCreateRequest request) {
        Doctor doctor = doctorMapper.selectById(request.getDoctorId());
        if (doctor == null || doctor.getStatus() == null || doctor.getStatus() != 1) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "医生不存在或已停诊");
        }
        Long dup = scheduleMapper.selectCount(new LambdaQueryWrapper<Schedule>()
                .eq(Schedule::getDoctorId, request.getDoctorId())
                .eq(Schedule::getWorkDate, request.getWorkDate())
                .eq(Schedule::getTimeSlot, request.getTimeSlot()));
        if (dup != null && dup > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该医生在此时段已有排班");
        }

        Schedule schedule = new Schedule();
        schedule.setDoctorId(doctor.getId());
        schedule.setDeptId(doctor.getDeptId());
        schedule.setWorkDate(request.getWorkDate());
        schedule.setTimeSlot(request.getTimeSlot());
        schedule.setTotalQuota(request.getTotalQuota());
        schedule.setAvailableQuota(request.getTotalQuota());
        schedule.setVersion(0);
        schedule.setStatus(1);
        scheduleMapper.insert(schedule);
        warmupScheduleQuota(schedule.getId());
        evictScheduleCache();
        return schedule;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void stopSchedule(Long scheduleId) {
        Schedule schedule = scheduleMapper.selectById(scheduleId);
        if (schedule == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "排班不存在");
        }
        scheduleMapper.update(null, new LambdaUpdateWrapper<Schedule>()
                .eq(Schedule::getId, scheduleId)
                .set(Schedule::getStatus, 0));

        // 停诊联动：关闭该排班下未支付订单并对已支付订单触发批量退号退费
        int affectedOrders = appointmentOrderMapper.update(null, new LambdaUpdateWrapper<AppointmentOrder>()
                .eq(AppointmentOrder::getScheduleId, scheduleId)
                .in(AppointmentOrder::getStatus, OrderStatus.PENDING_PAY.getCode(), OrderStatus.PAID.getCode())
                .set(AppointmentOrder::getStatus, OrderStatus.CANCELLED.getCode()));
        if (affectedOrders > 0) {
            log.info("医生停诊联动取消/退费存量订单: scheduleId={}, affectedOrders={}", scheduleId, affectedOrders);
        }

        redisTemplate.opsForValue().set("schedule:quota:" + scheduleId, "0", 7, TimeUnit.DAYS);
        evictScheduleCache();
    }

    @Override
    public void warmupScheduleQuota(Long scheduleId) {
        Schedule schedule = scheduleMapper.selectById(scheduleId);
        if (schedule != null && schedule.getStatus() != null && schedule.getStatus() == 1) {
            String key = "schedule:quota:" + scheduleId;
            long ttlSeconds = 7L * 86400 + ThreadLocalRandom.current().nextLong(3600);
            redisTemplate.opsForValue().set(key, String.valueOf(schedule.getAvailableQuota()), ttlSeconds, TimeUnit.SECONDS);
        }
    }

    @Override
    public int reconcileActiveScheduleQuotas() {
        List<Schedule> active = scheduleMapper.selectList(
                new LambdaQueryWrapper<Schedule>()
                        .eq(Schedule::getStatus, 1)
                        .ge(Schedule::getWorkDate, LocalDate.now())
        );
        int fixed = 0;
        for (Schedule s : active) {
            String lockKey = "lock:warmup:" + s.getId();
            String lockVal = UUID.randomUUID().toString();
            Boolean locked = redisTemplate.opsForValue().setIfAbsent(lockKey, lockVal, 5, TimeUnit.SECONDS);
            if (!Boolean.TRUE.equals(locked)) {
                continue;
            }
            try {
                // 加锁后重查最新 DB 状态，降低与并发抢号互相覆盖的风险
                Schedule latest = scheduleMapper.selectById(s.getId());
                if (latest == null || latest.getStatus() == null || latest.getStatus() != 1) {
                    continue;
                }
                String key = "schedule:quota:" + latest.getId();
                String redisVal = redisTemplate.opsForValue().get(key);
                if (redisVal != null && !"NONE".equals(redisVal)) {
                    String dbVal = String.valueOf(latest.getAvailableQuota());
                    if (!dbVal.equals(redisVal)) {
                        redisTemplate.opsForValue().set(key, dbVal, 7L * 86400 + ThreadLocalRandom.current().nextLong(3600), TimeUnit.SECONDS);
                        fixed++;
                    }
                }
            } finally {
                redisTemplate.execute(LUA_UNLOCK, Collections.singletonList(lockKey), lockVal);
            }
        }
        return fixed;
    }

    @Override
    public void evictScheduleCache() {
        List<String> keysToDelete = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions().match(SCHED_CACHE_PREFIX + "*").count(200).build();
        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            while (cursor.hasNext()) {
                keysToDelete.add(cursor.next());
                if (keysToDelete.size() >= 200) {
                    redisTemplate.delete(keysToDelete);
                    keysToDelete.clear();
                }
            }
            if (!keysToDelete.isEmpty()) {
                redisTemplate.delete(keysToDelete);
            }
        } catch (Exception e) {
            log.warn("SCAN 清理排班缓存异常: {}", e.getMessage());
        }
    }
}
