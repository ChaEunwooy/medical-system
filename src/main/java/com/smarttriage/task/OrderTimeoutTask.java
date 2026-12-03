package com.smarttriage.task;

import com.smarttriage.service.AppointmentService;
import com.smarttriage.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 超时未支付订单自动关单与号源一致性对账定时任务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutTask {

    private final AppointmentService appointmentService;
    private final ScheduleService scheduleService;

    @Scheduled(fixedDelay = 60_000L)
    public void closeExpiredOrders() {
        int count = appointmentService.closeExpiredOrders();
        if (count > 0) {
            log.info("超时自动关单并回滚号源: count={}", count);
        }
    }

    @Scheduled(fixedDelay = 300_000L)
    public void reconcileQuotas() {
        int fixed = scheduleService.reconcileActiveScheduleQuotas();
        if (fixed > 0) {
            log.warn("定时对账已自动校准不一致的排班库存: count={}", fixed);
        }
    }
}
