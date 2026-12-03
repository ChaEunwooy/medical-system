package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.config.UserContext;
import com.smarttriage.dto.QueueProgressVO;
import com.smarttriage.service.QueueService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@Tag(name = "候诊叫号")
@RestController
@RequestMapping("/api/queues")
@RequiredArgsConstructor
public class QueueController {

    private final QueueService queueService;

    @Operation(summary = "查询诊室当前叫号与前方等待人数")
    @GetMapping("/{scheduleId}")
    public Result<QueueProgressVO> progress(
            @PathVariable Long scheduleId,
            @RequestParam(required = false) Integer myQueueNo,
            @RequestParam(required = false) String orderNo) {
        return Result.ok(queueService.getQueueProgress(scheduleId, myQueueNo, orderNo));
    }

    @Operation(summary = "患者到院取号报到")
    @PostMapping("/{orderNo}/checkin")
    public Result<QueueProgressVO> checkIn(@PathVariable String orderNo) {
        return Result.ok(queueService.checkIn(UserContext.getUserId(), orderNo));
    }

    @Operation(summary = "过号患者重新报到排入补叫队列")
    @PostMapping("/{orderNo}/requeue")
    public Result<QueueProgressVO> requeue(@PathVariable String orderNo) {
        return Result.ok(queueService.requeueMissed(UserContext.getUserId(), orderNo));
    }
}
