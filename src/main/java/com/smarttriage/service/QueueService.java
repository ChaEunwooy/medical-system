package com.smarttriage.service;

import com.smarttriage.dto.QueueProgressVO;

public interface QueueService {
    Integer assignQueueNo(Long scheduleId);
    QueueProgressVO getQueueProgress(Long scheduleId, Integer myQueueNo, String orderNo);
    QueueProgressVO checkIn(Long userId, String orderNo);
    QueueProgressVO requeueMissed(Long userId, String orderNo);
    void markMissed(Long scheduleId, Integer queueNo);
    Integer advanceQueue(Long scheduleId);
}
