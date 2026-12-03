package com.smarttriage.service;

import com.smarttriage.dto.TriageChatRequest;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

public interface TriageAgentService {
    SseEmitter chat(Long userId, TriageChatRequest request);
    Map<String, Object> getSessionRecommendation(String sessionId);
    Map<String, Object> getSessionRecommendation(Long userId, String sessionId);
    String explainMedicalRecord(Long userId, Long orderId);
    void refreshKnowledgeBaseAsync(String content);
}
