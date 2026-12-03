package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.common.annotation.RateLimit;
import com.smarttriage.config.UserContext;
import com.smarttriage.dto.TriageChatRequest;
import com.smarttriage.service.TriageAgentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

@Tag(name = "AI 智能导诊")
@RestController
@RequestMapping("/api/triage")
@RequiredArgsConstructor
public class TriageController {

    private final TriageAgentService triageAgentService;

    @Operation(summary = "AI 导诊与辅助挂号对话（SSE 流式）")
    @RateLimit(key = "triage_chat", windowSeconds = 60, maxRequests = 15)
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@Valid @RequestBody TriageChatRequest request) {
        return triageAgentService.chat(UserContext.getUserId(), request);
    }

    @Operation(summary = "查询当前导诊会话推荐科室（供直达挂号）")
    @GetMapping("/session/{sessionId}/recommend")
    public Result<Map<String, Object>> recommend(@PathVariable String sessionId) {
        return Result.ok(triageAgentService.getSessionRecommendation(UserContext.getUserId(), sessionId));
    }

    @Operation(summary = "AI 大白话解读电子病历医嘱")
    @GetMapping("/explain-record/{orderId}")
    public Result<String> explainRecord(@PathVariable Long orderId) {
        return Result.ok(triageAgentService.explainMedicalRecord(UserContext.getUserId(), orderId));
    }
}
