package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.OrderStatus;
import com.smarttriage.dto.QueueProgressVO;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.service.QueueService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class QueueServiceImpl implements QueueService {

    private final StringRedisTemplate redisTemplate;
    private final AppointmentOrderMapper orderMapper;

    @Override
    public Integer assignQueueNo(Long scheduleId) {
        String key = "queue:seq:" + scheduleId;
        Long seq = redisTemplate.opsForValue().increment(key);
        if (seq != null && seq == 1L) {
            redisTemplate.expire(key, 7, TimeUnit.DAYS);
        }
        return seq == null ? 1 : seq.intValue();
    }

    @Override
    public QueueProgressVO getQueueProgress(Long scheduleId, Integer myQueueNo, String orderNo) {
        String val = redisTemplate.opsForValue().get("queue:calling:" + scheduleId);
        int calling = val == null ? 0 : Integer.parseInt(val);
        int ahead = (myQueueNo != null && myQueueNo > calling) ? (myQueueNo - calling) : 0;
        boolean checkedIn = false;
        boolean requeued = false;
        if (StringUtils.hasText(orderNo)) {
            checkedIn = Boolean.TRUE.equals(redisTemplate.opsForSet().isMember("queue:checked_in:" + scheduleId, orderNo));
            requeued = Boolean.TRUE.equals(redisTemplate.opsForSet().isMember("queue:requeued_set:" + scheduleId, orderNo));
        }
        boolean missed = !requeued && myQueueNo != null && (
                Boolean.TRUE.equals(redisTemplate.opsForSet().isMember("queue:missed:" + scheduleId, String.valueOf(myQueueNo)))
                        || myQueueNo < calling
        );
        if (requeued && ahead == 0) {
            ahead = 1;
        }
        return new QueueProgressVO(scheduleId, calling, myQueueNo, ahead, checkedIn, missed);
    }

    @Override
    public QueueProgressVO checkIn(Long userId, String orderNo) {
        AppointmentOrder order = requirePaidOrder(userId, orderNo);
        String key = "queue:checked_in:" + order.getScheduleId();
        redisTemplate.opsForSet().add(key, orderNo);
        redisTemplate.expire(key, 7, TimeUnit.DAYS);
        return getQueueProgress(order.getScheduleId(), order.getQueueNo(), orderNo);
    }

    @Override
    public QueueProgressVO requeueMissed(Long userId, String orderNo) {
        AppointmentOrder order = requirePaidOrder(userId, orderNo);
        String missedKey = "queue:missed:" + order.getScheduleId();
        redisTemplate.opsForSet().remove(missedKey, String.valueOf(order.getQueueNo()));

        String requeueKey = "queue:requeue:" + order.getScheduleId();
        redisTemplate.opsForList().rightPush(requeueKey, orderNo);
        redisTemplate.expire(requeueKey, 7, TimeUnit.DAYS);

        String requeuedSetKey = "queue:requeued_set:" + order.getScheduleId();
        redisTemplate.opsForSet().add(requeuedSetKey, orderNo);
        redisTemplate.expire(requeuedSetKey, 7, TimeUnit.DAYS);

        String checkInKey = "queue:checked_in:" + order.getScheduleId();
        redisTemplate.opsForSet().add(checkInKey, orderNo);
        redisTemplate.expire(checkInKey, 7, TimeUnit.DAYS);

        String callingVal = redisTemplate.opsForValue().get("queue:calling:" + order.getScheduleId());
        int calling = callingVal == null ? 0 : Integer.parseInt(callingVal);
        return new QueueProgressVO(order.getScheduleId(), calling, order.getQueueNo(), 1, true, false);
    }

    @Override
    public void markMissed(Long scheduleId, Integer queueNo) {
        String key = "queue:missed:" + scheduleId;
        redisTemplate.opsForSet().add(key, String.valueOf(queueNo));
        redisTemplate.expire(key, 7, TimeUnit.DAYS);
    }

    @Override
    public Integer advanceQueue(Long scheduleId) {
        String key = "queue:calling:" + scheduleId;
        Long calling = redisTemplate.opsForValue().increment(key);
        if (calling != null && calling == 1L) {
            redisTemplate.expire(key, 7, TimeUnit.DAYS);
        }
        return calling == null ? 1 : calling.intValue();
    }

    private AppointmentOrder requirePaidOrder(Long userId, String orderNo) {
        AppointmentOrder order = orderMapper.selectOne(
                new LambdaQueryWrapper<AppointmentOrder>()
                        .eq(AppointmentOrder::getOrderNo, orderNo)
                        .eq(AppointmentOrder::getUserId, userId)
        );
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "挂号订单不存在");
        }
        if (order.getStatus() != OrderStatus.PAID.getCode()) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID.getCode(), "仅已预约缴费的挂号单可操作");
        }
        return order;
    }
}
