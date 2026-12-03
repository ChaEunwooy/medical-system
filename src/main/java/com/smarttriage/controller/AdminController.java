package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.dto.MedicalRecordCreateRequest;
import com.smarttriage.dto.ScheduleCreateRequest;
import com.smarttriage.entity.MedicalRecord;
import com.smarttriage.entity.Schedule;
import com.smarttriage.service.MedicalRecordService;
import com.smarttriage.service.QueueService;
import com.smarttriage.service.ScheduleService;
import com.smarttriage.service.TriageAgentService;
import com.smarttriage.service.impl.TriageAgentServiceImpl;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "管理端运维接口")
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final ScheduleService scheduleService;
    private final QueueService queueService;
    private final MedicalRecordService medicalRecordService;
    private final TriageAgentService triageAgentService;
    private final StringRedisTemplate redisTemplate;

    @Operation(summary = "查询院内急诊分诊台实时预警列表")
    @GetMapping("/emergency-alerts")
    public Result<List<String>> emergencyAlerts() {
        List<String> alerts = redisTemplate.opsForList().range(TriageAgentServiceImpl.EMERGENCY_ALERT_LIST, 0, 20);
        return Result.ok(alerts == null ? List.of() : alerts);
    }

    @Operation(summary = "发布排班放号（自动预热 Redis 库存）")
    @PostMapping("/schedules")
    public Result<Schedule> createSchedule(@Valid @RequestBody ScheduleCreateRequest request) {
        return Result.ok(scheduleService.createSchedule(request));
    }

    @Operation(summary = "停诊指定排班")
    @PostMapping("/schedules/{scheduleId}/stop")
    public Result<Void> stopSchedule(@PathVariable Long scheduleId) {
        scheduleService.stopSchedule(scheduleId);
        return Result.ok();
    }

    @Operation(summary = "医生接诊完成并录入电子病历")
    @PostMapping("/records")
    public Result<MedicalRecord> createRecord(@Valid @RequestBody MedicalRecordCreateRequest request) {
        return Result.ok(medicalRecordService.createRecord(request));
    }

    @Operation(summary = "预热排班号源至 Redis")
    @PostMapping("/schedules/{scheduleId}/warmup")
    public Result<Void> warmup(@PathVariable Long scheduleId) {
        scheduleService.warmupScheduleQuota(scheduleId);
        return Result.ok();
    }

    @Operation(summary = "推进诊室叫号")
    @PostMapping("/queues/{scheduleId}/advance")
    public Result<Integer> advanceQueue(@PathVariable Long scheduleId) {
        return Result.ok(queueService.advanceQueue(scheduleId));
    }

    @Operation(summary = "标记患者过号")
    @PostMapping("/queues/{scheduleId}/miss")
    public Result<Void> markMissed(@PathVariable Long scheduleId, @RequestParam Integer queueNo) {
        queueService.markMissed(scheduleId, queueNo);
        return Result.ok();
    }

    @Operation(summary = "异步刷新导诊知识库文档")
    @PostMapping("/kb/refresh")
    public Result<Void> refreshKb(@RequestBody String content) {
        triageAgentService.refreshKnowledgeBaseAsync(content);
        return Result.ok();
    }
}
