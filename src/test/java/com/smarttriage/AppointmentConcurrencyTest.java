package com.smarttriage;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smarttriage.common.util.IdCardCryptoUtil;
import com.smarttriage.dto.AppointmentCreateRequest;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.entity.Patient;
import com.smarttriage.entity.Schedule;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.mapper.PatientMapper;
import com.smarttriage.mapper.ScheduleMapper;
import com.smarttriage.service.AppointmentService;
import com.smarttriage.service.ScheduleService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@SpringBootTest
class AppointmentConcurrencyTest {

    @Autowired
    private AppointmentService appointmentService;

    @Autowired
    private ScheduleService scheduleService;

    @Autowired
    private ScheduleMapper scheduleMapper;

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private AppointmentOrderMapper orderMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private IdCardCryptoUtil idCardCryptoUtil;

    @Test
    void testIdCardCryptoDeterministic() {
        String plain = "430102199501011234";
        String enc1 = idCardCryptoUtil.encrypt(plain);
        String enc2 = idCardCryptoUtil.encrypt(plain);
        Assertions.assertEquals(enc1, enc2);
        Assertions.assertTrue(enc1.startsWith("ENC:"));
        Assertions.assertEquals(plain, idCardCryptoUtil.decrypt(enc1));
    }

    @Test
    void test100ConcurrentGrab10QuotasZeroOversell() throws InterruptedException {
        LocalDate testDate = LocalDate.now().plusDays(30);
        scheduleMapper.delete(new LambdaQueryWrapper<Schedule>()
                .eq(Schedule::getDoctorId, 1L)
                .eq(Schedule::getWorkDate, testDate)
                .eq(Schedule::getTimeSlot, "AM"));
        patientMapper.delete(new LambdaQueryWrapper<Patient>()
                .likeRight(Patient::getName, "并发测试患者"));

        // 创建临时排班（10个号源，日期选未来第30天避免冲突）
        Schedule schedule = new Schedule();
        schedule.setDoctorId(1L);
        schedule.setDeptId(1L);
        schedule.setWorkDate(testDate);
        schedule.setTimeSlot("AM");
        schedule.setTotalQuota(10);
        schedule.setAvailableQuota(10);
        schedule.setVersion(0);
        schedule.setStatus(1);
        scheduleMapper.insert(schedule);
        scheduleService.warmupScheduleQuota(schedule.getId());

        List<Long> tempPatientIds = new ArrayList<>();
        try {
            for (int i = 0; i < 100; i++) {
                Patient p = new Patient();
                p.setUserId(1L);
                p.setName("并发测试患者" + i);
                p.setIdCard(idCardCryptoUtil.encrypt("43019919900101" + String.format("%04d", i)));
                p.setGender(1);
                p.setAge(25);
                p.setRelation("SELF");
                p.setCreatedAt(LocalDateTime.now());
                patientMapper.insert(p);
                tempPatientIds.add(p.getId());
            }

            ExecutorService pool = Executors.newFixedThreadPool(100);
            CountDownLatch ready = new CountDownLatch(100);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(100);
            AtomicInteger success = new AtomicInteger();
            AtomicInteger failed = new AtomicInteger();

            for (Long pid : tempPatientIds) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        AppointmentCreateRequest req = new AppointmentCreateRequest();
                        req.setPatientId(pid);
                        req.setScheduleId(schedule.getId());
                        appointmentService.createAppointment(1L, req);
                        success.incrementAndGet();
                    } catch (Exception e) {
                        failed.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }

            ready.await();
            start.countDown();
            done.await();
            pool.shutdown();

            Schedule after = scheduleMapper.selectById(schedule.getId());
            String redisQuota = redisTemplate.opsForValue().get("schedule:quota:" + schedule.getId());

            Assertions.assertEquals(10, success.get(), "100并发抢10个号源应精确成功10次");
            Assertions.assertEquals(90, failed.get(), "100并发抢10个号源应精确失败90次");
            Assertions.assertEquals(0, after.getAvailableQuota(), "数据库余号应归零");
            Assertions.assertEquals("0", redisQuota, "Redis余号应归零");
        } finally {
            orderMapper.delete(new LambdaQueryWrapper<AppointmentOrder>().eq(AppointmentOrder::getScheduleId, schedule.getId()));
            if (!tempPatientIds.isEmpty()) {
                patientMapper.deleteBatchIds(tempPatientIds);
            }
            scheduleMapper.deleteById(schedule.getId());
            redisTemplate.delete("schedule:quota:" + schedule.getId());
        }
    }

    @Test
    void testSamePatientDuplicateGrabBlocked() throws InterruptedException {
        Schedule schedule = new Schedule();
        schedule.setDoctorId(2L);
        schedule.setDeptId(1L);
        schedule.setWorkDate(LocalDate.now().plusDays(31));
        schedule.setTimeSlot("PM");
        schedule.setTotalQuota(20);
        schedule.setAvailableQuota(20);
        schedule.setVersion(0);
        schedule.setStatus(1);
        scheduleMapper.insert(schedule);
        scheduleService.warmupScheduleQuota(schedule.getId());

        Patient p = new Patient();
        p.setUserId(1L);
        p.setName("防重测试患者");
        p.setIdCard(idCardCryptoUtil.encrypt("430199199202029999"));
        p.setGender(2);
        p.setAge(28);
        p.setRelation("SELF");
        p.setCreatedAt(LocalDateTime.now());
        patientMapper.insert(p);

        try {
            ExecutorService pool = Executors.newFixedThreadPool(10);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(10);
            AtomicInteger success = new AtomicInteger();

            for (int i = 0; i < 10; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        AppointmentCreateRequest req = new AppointmentCreateRequest();
                        req.setPatientId(p.getId());
                        req.setScheduleId(schedule.getId());
                        appointmentService.createAppointment(1L, req);
                        success.incrementAndGet();
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            done.await();
            pool.shutdown();

            Assertions.assertEquals(1, success.get(), "同一患者并发抢同一排班仅允许成功1次");
        } finally {
            orderMapper.delete(new LambdaQueryWrapper<AppointmentOrder>().eq(AppointmentOrder::getScheduleId, schedule.getId()));
            patientMapper.deleteById(p.getId());
            scheduleMapper.deleteById(schedule.getId());
            redisTemplate.delete("schedule:quota:" + schedule.getId());
        }
    }

    @Test
    void testCachePenetrationNullMarker() {
        long fakeScheduleId = 999999L;
        String quotaKey = "schedule:quota:" + fakeScheduleId;
        redisTemplate.delete(quotaKey);
        try {
            AppointmentCreateRequest req = new AppointmentCreateRequest();
            req.setPatientId(1L);
            req.setScheduleId(fakeScheduleId);
            Assertions.assertThrows(com.smarttriage.common.BizException.class,
                    () -> appointmentService.createAppointment(1L, req));
            Assertions.assertEquals("NONE", redisTemplate.opsForValue().get(quotaKey), "无效排班ID应缓存NONE空标记防穿透");
        } finally {
            redisTemplate.delete(quotaKey);
        }
    }

    @Test
    void testExpiredPayRejectedAndStopScheduleCancelsOrders() {
        LocalDate testDate = LocalDate.now().plusDays(32);
        scheduleMapper.delete(new LambdaQueryWrapper<Schedule>()
                .eq(Schedule::getDoctorId, 3L)
                .eq(Schedule::getWorkDate, testDate)
                .eq(Schedule::getTimeSlot, "AM"));

        Schedule schedule = new Schedule();
        schedule.setDoctorId(3L);
        schedule.setDeptId(2L);
        schedule.setWorkDate(testDate);
        schedule.setTimeSlot("AM");
        schedule.setTotalQuota(5);
        schedule.setAvailableQuota(5);
        schedule.setVersion(0);
        schedule.setStatus(1);
        scheduleMapper.insert(schedule);
        scheduleService.warmupScheduleQuota(schedule.getId());

        AppointmentOrder expiredOrder = new AppointmentOrder();
        expiredOrder.setOrderNo("ST_EXP_" + System.currentTimeMillis());
        expiredOrder.setUserId(1L);
        expiredOrder.setPatientId(1L);
        expiredOrder.setScheduleId(schedule.getId());
        expiredOrder.setDeptId(2L);
        expiredOrder.setDoctorId(3L);
        expiredOrder.setWorkDate(testDate);
        expiredOrder.setTimeSlot("AM");
        expiredOrder.setFee(java.math.BigDecimal.valueOf(35));
        expiredOrder.setStatus(0);
        expiredOrder.setExpireTime(LocalDateTime.now().minusSeconds(5));
        expiredOrder.setCreatedAt(LocalDateTime.now().minusMinutes(16));
        orderMapper.insert(expiredOrder);

        AppointmentOrder validOrder = new AppointmentOrder();
        validOrder.setOrderNo("ST_ACT_" + System.currentTimeMillis());
        validOrder.setUserId(1L);
        validOrder.setPatientId(2L);
        validOrder.setScheduleId(schedule.getId());
        validOrder.setDeptId(2L);
        validOrder.setDoctorId(3L);
        validOrder.setWorkDate(testDate);
        validOrder.setTimeSlot("AM");
        validOrder.setFee(java.math.BigDecimal.valueOf(35));
        validOrder.setStatus(1);
        validOrder.setExpireTime(LocalDateTime.now().plusMinutes(10));
        validOrder.setCreatedAt(LocalDateTime.now());
        orderMapper.insert(validOrder);

        try {
            // 1. 超过 expireTime 的待支付订单禁止支付
            Assertions.assertThrows(com.smarttriage.common.BizException.class,
                    () -> appointmentService.payOrder(1L, expiredOrder.getOrderNo()));

            // 2. 医生停诊联动取消存量订单
            scheduleService.stopSchedule(schedule.getId());
            AppointmentOrder afterStop = orderMapper.selectById(validOrder.getId());
            Assertions.assertEquals(3, afterStop.getStatus(), "停诊应自动将已支付订单转为已取消/退费");
        } finally {
            orderMapper.delete(new LambdaQueryWrapper<AppointmentOrder>().eq(AppointmentOrder::getScheduleId, schedule.getId()));
            scheduleMapper.deleteById(schedule.getId());
            redisTemplate.delete("schedule:quota:" + schedule.getId());
        }
    }
}
