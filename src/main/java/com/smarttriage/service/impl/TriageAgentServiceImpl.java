package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.dto.TriageChatRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import java.util.concurrent.Executor;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.entity.ChatMessage;
import com.smarttriage.entity.Department;
import com.smarttriage.entity.Doctor;
import com.smarttriage.entity.MedicalRecord;
import com.smarttriage.entity.Schedule;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.mapper.ChatMessageMapper;
import com.smarttriage.mapper.DepartmentMapper;
import com.smarttriage.mapper.DoctorMapper;
import com.smarttriage.service.MedicalRecordService;
import com.smarttriage.service.ScheduleService;
import com.smarttriage.service.TriageAgentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * AI 智能导诊编排服务：院内急症联动 + 医生式循环追问 + 本地 ONNX/RAG 混合分诊 + 实时查号。
 */
@Slf4j
@Service
public class TriageAgentServiceImpl implements TriageAgentService {

    public static final String EMERGENCY_ALERT_LIST = "triage:emergency:alerts";
    private static final String SESSION_META_PREFIX = "triage:session:meta:";
    private static final String SESSION_ROUND_PREFIX = "triage:session:round:";

    private final TriageKnowledgeEngine knowledgeEngine;
    private final LocalOllamaClient localOllamaClient;
    private final ChatMessageMapper chatMessageMapper;
    private final ScheduleService scheduleService;
    private final DoctorMapper doctorMapper;
    private final DepartmentMapper departmentMapper;
    private final MedicalRecordService medicalRecordService;
    private final AppointmentOrderMapper orderMapper;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Executor triageChatExecutor;

    public TriageAgentServiceImpl(
            TriageKnowledgeEngine knowledgeEngine,
            LocalOllamaClient localOllamaClient,
            ChatMessageMapper chatMessageMapper,
            ScheduleService scheduleService,
            DoctorMapper doctorMapper,
            DepartmentMapper departmentMapper,
            MedicalRecordService medicalRecordService,
            AppointmentOrderMapper orderMapper,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Qualifier("triageChatExecutor") Executor triageChatExecutor) {
        this.knowledgeEngine = knowledgeEngine;
        this.localOllamaClient = localOllamaClient;
        this.chatMessageMapper = chatMessageMapper;
        this.scheduleService = scheduleService;
        this.doctorMapper = doctorMapper;
        this.departmentMapper = departmentMapper;
        this.medicalRecordService = medicalRecordService;
        this.orderMapper = orderMapper;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.triageChatExecutor = triageChatExecutor;
    }

    @Override
    public SseEmitter chat(Long userId, TriageChatRequest request) {
        SseEmitter emitter = new SseEmitter(120_000L);
        String sessionId = StringUtils.hasText(request.getSessionId())
                ? request.getSessionId().trim()
                : "sess-" + UUID.randomUUID();
        String userText = request.getMessage().trim();

        saveMessage(sessionId, userId, "USER", userText, null);
        // 清理上一轮残留的推荐/追问状态，防止多轮对话轮询读到旧状态
        saveSessionMeta(sessionId, Map.of("ownerUserId", userId, "processing", true, "hasRecommendation", false, "needClarify", false, "options", List.of()));

        CompletableFuture.runAsync(() -> {
            try {
                String reply;
                String recDeptName = null;
                boolean alreadyStreamed = false;
                Map<String, Object> meta = new HashMap<>();
                meta.put("ownerUserId", userId);
                meta.put("hasRecommendation", false);
                meta.put("needClarify", false);
                meta.put("options", List.of());

                if (knowledgeEngine.isEmergency(userText)) {
                    String alert = String.format("[%s] 终端位置: 门诊1层大厅 ST-01-03 | 用户#%d | 主诉: %s",
                            LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")), userId, userText);
                    redisTemplate.opsForList().leftPush(EMERGENCY_ALERT_LIST, alert);
                    redisTemplate.opsForList().trim(EMERGENCY_ALERT_LIST, 0, 49);
                    log.warn("触发院内急诊绿色通道预警: {}", alert);

                    recDeptName = "急诊科";
                    reply = "【院内急诊绿色通道提示】\n" +
                            "检测到您描述的症状可能属于危急重症，系统已自动向本院急诊分诊台发送预警通知（终端位置：门诊 1 层大厅 ST-01-03）！\n" +
                            "请立即前往【急诊楼 1 楼 · 急诊科】绿色通道就诊，或原地向大厅导医护士求助。\n" +
                            "（本提示仅作院内分诊引导，具体诊疗请以执业医师接诊为准）";
                } else if (knowledgeEngine.isRuleQuestion(userText)) {
                    reply = knowledgeEngine.answerHospitalRule(userText);
                } else {
                    Long round = redisTemplate.opsForValue().increment(SESSION_ROUND_PREFIX + sessionId);
                    redisTemplate.expire(SESSION_ROUND_PREFIX + sessionId, 2, TimeUnit.HOURS);
                    int currentRound = round == null ? 1 : round.intValue();

                    List<Department> allDepartments = departmentMapper.selectList(null);
                    boolean explicitDeptMentioned = findExplicitlyRequestedDept(userText, allDepartments) != null;
                    boolean forceFinalize = userText.contains("都没有")
                            || userText.contains("直接推荐")
                            || explicitDeptMentioned
                            || currentRound >= 6;
                    String mergedQuery = buildMergedContext(userId, sessionId, userText);
                    String dialogueContext = buildDialogueTranscript(userId, sessionId, userText);
                    List<TriageKnowledgeEngine.ScoredDepartment> ranked = knowledgeEngine.matchDepartments(mergedQuery);
                    List<String> kbSnippets = knowledgeEngine.searchCustomKbSnippets(mergedQuery, 3);

                    boolean looksLikeGreeting = isGreetingOnly(userText);
                    var ollamaOpt = localOllamaClient.analyzeTriage(
                            userId, userText, dialogueContext, currentRound, forceFinalize, allDepartments, ranked, kbSnippets,
                            chunk -> {
                                try {
                                    emitter.send(chunk);
                                } catch (Exception sendEx) {
                                    log.debug("SSE 实时推送分片失败: {}", sendEx.getMessage());
                                }
                            });

                    if (ollamaOpt.isPresent()) {
                        alreadyStreamed = ollamaOpt.get().alreadyStreamed();
                        if (StringUtils.hasText(ollamaOpt.get().usedTool())) {
                            meta.put("usedTool", ollamaOpt.get().usedTool());
                        }
                    }

                    boolean hasSymptomWords = !ranked.isEmpty() || containsBodyOrSymptomHint(userText);
                    if (ollamaOpt.isPresent() && "emergency".equals(ollamaOpt.get().action())) {
                        String alert = String.format("[%s] 终端位置: 门诊1层大厅 ST-01-03 | 用户#%d | 主诉: %s",
                                LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")), userId, userText);
                        redisTemplate.opsForList().leftPush(EMERGENCY_ALERT_LIST, alert);
                        redisTemplate.opsForList().trim(EMERGENCY_ALERT_LIST, 0, 49);
                        log.warn("触发院内急诊绿色通道预警(大模型判定): {}", alert);
                        recDeptName = "急诊科";
                        reply = "检测到您的症状可能存在急危风险，系统已同步通知急诊分诊台，请立即前往【急诊楼 1 楼 · 急诊科】绿色通道就诊，或原地向大厅导医护士求助！";
                    } else if (looksLikeGreeting || (!explicitDeptMentioned && !hasSymptomWords && ollamaOpt.isPresent() && "chat".equals(ollamaOpt.get().action()))) {
                        // 寒暄/日常护理/规则问答不计入病情追问轮次
                        if (currentRound <= 1) {
                            redisTemplate.delete(SESSION_ROUND_PREFIX + sessionId);
                        } else {
                            redisTemplate.opsForValue().decrement(SESSION_ROUND_PREFIX + sessionId);
                        }
                        reply = (ollamaOpt.isPresent() && StringUtils.hasText(ollamaOpt.get().reply()))
                                ? ollamaOpt.get().reply()
                                : "您好！我是门诊导诊护士，请问您今天哪里不太舒服？可以跟我说说具体症状或持续多久了。";
                    } else {
                        boolean needClarify;
                        boolean userDeniedLastGuess = userText.startsWith("没有") || userText.startsWith("不是") || userText.contains("没有这个情况");
                        int ragTopScore = ranked.isEmpty() ? 0 : ranked.get(0).score();
                        int ragSecondScore = ranked.size() > 1 ? ranked.get(1).score() : 0;
                        boolean infoInsufficient = ragTopScore < 10 || (ragTopScore - ragSecondScore) < 4;

                        if (forceFinalize) {
                            needClarify = false;
                        } else if (userDeniedLastGuess && currentRound < 4) {
                            // 患者否定了上一轮的猜想方向，必须换个方向继续追问，不能直接抢答定科
                            needClarify = true;
                        } else if (ollamaOpt.isPresent()) {
                            needClarify = "clarify".equals(ollamaOpt.get().action()) || (currentRound <= 2 && infoInsufficient);
                        } else {
                            needClarify = ranked.isEmpty() || infoInsufficient;
                        }

                        if (needClarify) {
                            List<String> modelOpts = (ollamaOpt.isPresent() && ollamaOpt.get().clarifyOptions() != null && !ollamaOpt.get().clarifyOptions().isEmpty())
                                    ? ollamaOpt.get().clarifyOptions()
                                    : List.of();
                            List<String> opts = !modelOpts.isEmpty()
                                    ? modelOpts
                                    : (ranked.isEmpty()
                                        ? List.of("近期有走路较多、运动或劳累", "伴有咳嗽、流鼻涕或嗓子疼", "伴有胃胀、反酸、恶心或拉肚子", "伴有头晕、睡眠不佳或手脚发麻")
                                        : knowledgeEngine.buildClarifyOptions(ranked));
                            meta.put("needClarify", true);
                            meta.put("options", opts);
                            meta.put("round", currentRound);

                            String rawClarifyReply = (ollamaOpt.isPresent() && "clarify".equals(ollamaOpt.get().action())
                                    && StringUtils.hasText(ollamaOpt.get().reply()))
                                    ? ollamaOpt.get().reply()
                                    : "";
                            // 防止追问阶段模型嘴滑提前推荐科室
                            if (!StringUtils.hasText(rawClarifyReply) || rawClarifyReply.contains("建议您先去") || rawClarifyReply.contains("科进行检查")) {
                                reply = "为了更准确帮您判断，请问您目前这种不适持续多久了？近期有没有熬夜、受凉、劳累或特殊环境变化，或者伴有下面这些情况？";
                            } else {
                                reply = rawClarifyReply;
                            }
                        } else {
                            Department requestedDept = findExplicitlyRequestedDept(userText, allDepartments);
                            Department modelDept = null;
                            if (ollamaOpt.isPresent() && "recommend".equals(ollamaOpt.get().action())
                                    && StringUtils.hasText(ollamaOpt.get().deptName())) {
                                String llmDept = ollamaOpt.get().deptName();
                                modelDept = allDepartments.stream()
                                        .filter(d -> d.getName().equals(llmDept))
                                        .findFirst()
                                        .orElse(null);
                            }
                            Department ragDept = ranked.isEmpty() ? null : ranked.get(0).department();
                            // 如果患者点名了某个科室，但 RAG 命中了高分明确症状且指向另一个科室，优先纠偏为症状匹配的科室并给出温和建议
                            Department chosenDept;
                            if (requestedDept != null && ragDept != null
                                    && !requestedDept.getId().equals(ragDept.getId())
                                    && ragTopScore >= 12) {
                                chosenDept = ragDept;
                            } else {
                                chosenDept = modelDept != null ? modelDept : (ragDept != null ? ragDept : requestedDept);
                            }

                            if (chosenDept == null && forceFinalize && !allDepartments.isEmpty()) {
                                chosenDept = allDepartments.stream()
                                        .filter(d -> d.getName().contains("普通") || d.getName().contains("内科"))
                                        .findFirst()
                                        .orElse(allDepartments.get(0));
                            }
                            if (chosenDept == null) {
                                meta.put("needClarify", true);
                                meta.put("options", List.of("近期有走路较多、运动或劳累", "伴有咳嗽、流鼻涕或嗓子疼", "伴有胃胀、反酸、恶心或拉肚子", "伴有头晕、睡眠不佳或手脚发麻"));
                                meta.put("round", currentRound);
                                reply = "请问您具体是哪个部位不太舒服呢？可以点选下方常见情况或直接告诉我。";
                            } else {
                                Department dept = chosenDept;
                                recDeptName = dept.getName();
                                List<Schedule> schedules = findAvailableSchedules(dept.getId());
                                meta.put("hasRecommendation", true);
                                meta.put("deptId", dept.getId());
                                meta.put("deptName", dept.getName());
                                meta.put("round", currentRound);
                                meta.put("hasAvailableSchedule", !schedules.isEmpty());
                                if (!schedules.isEmpty()) {
                                    Schedule first = schedules.get(0);
                                    Doctor doc = doctorMapper.selectById(first.getDoctorId());
                                    meta.put("recommendedScheduleId", first.getId());
                                    meta.put("recommendedWorkDate", first.getWorkDate().toString());
                                    meta.put("recommendedTimeSlot", first.getTimeSlot());
                                    if (doc != null) {
                                        meta.put("recommendedDoctorName", doc.getName());
                                        meta.put("recommendedFee", doc.getFee());
                                    }
                                }
                                String mismatchAdvice = null;
                                if (requestedDept != null && !requestedDept.getId().equals(dept.getId())) {
                                    mismatchAdvice = "如果您确定挂【" + requestedDept.getName() + "】我也可以帮您查号；不过听您的症状，通常更建议去【" + dept.getName() + "】看看。";
                                }
                                String guidance = buildDepartmentReply(dept, !schedules.isEmpty(), mismatchAdvice);
                                if (alreadyStreamed && ollamaOpt.isPresent() && StringUtils.hasText(ollamaOpt.get().reply())) {
                                    String suffix = "\n" + guidance;
                                    emitter.send(suffix);
                                    reply = ollamaOpt.get().reply() + suffix;
                                } else {
                                    reply = guidance;
                                }
                            }
                        }
                    }
                }

                saveSessionMeta(sessionId, meta);
                saveMessage(sessionId, userId, "ASSISTANT", reply, recDeptName);
                if (!alreadyStreamed) {
                    streamText(emitter, reply);
                }
                emitter.complete();
            } catch (Exception e) {
                log.error("智能导诊处理异常", e);
                emitter.completeWithError(e);
            }
        }, triageChatExecutor);

        return emitter;
    }

    private Department findExplicitlyRequestedDept(String userText, List<Department> allDepartments) {
        if (!StringUtils.hasText(userText)) return null;
        if (!userText.contains("挂") && !userText.contains("看") && !userText.contains("科")) {
            return null;
        }
        return allDepartments.stream()
                .filter(d -> userText.contains(d.getName()))
                .findFirst()
                .orElse(null);
    }

    private boolean containsBodyOrSymptomHint(String text) {
        if (!StringUtils.hasText(text)) return false;
        return List.of("疼", "痛", "酸", "胀", "麻", "痒", "晕", "咳", "烧", "吐", "泻", "闷", "喘", "肿",
                        "脚", "腿", "手", "指", "头", "胃", "腹", "胸", "腰", "背", "眼", "耳", "鼻", "喉", "牙", "皮肤", "心脏", "关节", "不舒服", "难受", "跳")
                .stream().anyMatch(text::contains);
    }

    private boolean isGreetingOnly(String text) {
        if (!StringUtils.hasText(text)) return true;
        String clean = text.trim().toLowerCase().replaceAll("[!！?？。.,，\\s]", "");
        return List.of("hi", "hello", "hey", "你好", "您好", "在吗", "有人吗", "哈喽", "谢谢", "感谢").contains(clean);
    }

    private List<Schedule> findAvailableSchedules(Long deptId) {
        return scheduleService.querySchedules(deptId, null, true).stream()
                .filter(s -> s.getAvailableQuota() != null && s.getAvailableQuota() > 0
                        && !s.getWorkDate().isBefore(LocalDate.now())
                        && !s.getWorkDate().isAfter(LocalDate.now().plusDays(3)))
                .limit(3)
                .toList();
    }

    private String buildDepartmentReply(
            Department dept,
            boolean hasAvailableSchedule,
            String mismatchAdvice) {
        String prefix = StringUtils.hasText(mismatchAdvice) ? mismatchAdvice + "\n" : "";
        if (hasAvailableSchedule) {
            return prefix + "建议您前往【" + dept.getName() + "】进行挂号（" + dept.getLocation() + "）。\n是否需要为您代理挂号？";
        }
        return prefix + "建议您前往【" + dept.getName() + "】进行挂号（" + dept.getLocation() + "），近期号源已约满，可在预约挂号中查看后续排班。";
    }

    @Override
    public Map<String, Object> getSessionRecommendation(String sessionId) {
        return getSessionRecommendation(null, sessionId);
    }

    @SuppressWarnings("unchecked")
    @Override
    public Map<String, Object> getSessionRecommendation(Long userId, String sessionId) {
        String val = redisTemplate.opsForValue().get(SESSION_META_PREFIX + sessionId);
        if (!StringUtils.hasText(val)) {
            return Map.of("hasRecommendation", false, "needClarify", false, "options", List.of());
        }
        try {
            Map<String, Object> meta = objectMapper.readValue(val, Map.class);
            if (userId != null && meta.get("ownerUserId") != null) {
                long ownerId = ((Number) meta.get("ownerUserId")).longValue();
                if (ownerId != userId) {
                    throw new BizException(ErrorCode.FORBIDDEN);
                }
            }
            return meta;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            return Map.of("hasRecommendation", false, "needClarify", false, "options", List.of());
        }
    }

    private void saveSessionMeta(String sessionId, Map<String, Object> meta) {
        try {
            redisTemplate.opsForValue().set(SESSION_META_PREFIX + sessionId, objectMapper.writeValueAsString(meta), 2, TimeUnit.HOURS);
        } catch (Exception e) {
            log.warn("写入会话状态失败: {}", e.getMessage());
        }
    }

    @Override
    public String explainMedicalRecord(Long userId, Long orderId) {
        MedicalRecord record = medicalRecordService.getByOrderId(userId, orderId);
        AppointmentOrder order = orderMapper.selectById(orderId);
        Department dept = order != null ? departmentMapper.selectById(order.getDeptId()) : null;
        Doctor doctor = doctorMapper.selectById(record.getDoctorId());
        return knowledgeEngine.explainMedicalRecord(
                record,
                dept != null ? dept.getName() : "门诊科室",
                doctor != null ? doctor.getName() : "接诊医生"
        );
    }

    @Async("kbTaskExecutor")
    @Override
    public void refreshKnowledgeBaseAsync(String content) {
        log.info("开始异步刷新导诊知识库文档，字符长度={}", content == null ? 0 : content.length());
        knowledgeEngine.refreshCustomKb(content);
    }

    private String buildMergedContext(Long userId, String sessionId, String currentText) {
        List<ChatMessage> recent = chatMessageMapper.selectList(
                new LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .eq(userId != null, ChatMessage::getUserId, userId)
                        .eq(ChatMessage::getRole, "USER")
                        .orderByAsc(ChatMessage::getId)
                        .last("LIMIT 8")
        );
        if (recent.isEmpty()) {
            return currentText;
        }
        String history = recent.stream()
                .map(ChatMessage::getContent)
                .collect(Collectors.joining(" "));
        return history.contains(currentText) ? history : history + " " + currentText;
    }

    private String buildDialogueTranscript(Long userId, String sessionId, String currentText) {
        List<ChatMessage> recent = chatMessageMapper.selectList(
                new LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .eq(userId != null, ChatMessage::getUserId, userId)
                        .orderByDesc(ChatMessage::getId)
                        .last("LIMIT 10")
        );
        if (recent.isEmpty()) {
            return "患者：" + currentText;
        }
        java.util.Collections.reverse(recent);
        return recent.stream()
                .map(m -> ("USER".equals(m.getRole()) ? "患者：" : "导医：") + m.getContent())
                .collect(Collectors.joining("\n"));
    }

    private void saveMessage(String sessionId, Long userId, String role, String content, String recommendedDept) {
        try {
            ChatMessage msg = new ChatMessage();
            msg.setSessionId(sessionId);
            msg.setUserId(userId);
            msg.setRole(role);
            msg.setContent(content);
            msg.setRecommendedDept(recommendedDept);
            msg.setCreatedAt(LocalDateTime.now());
            chatMessageMapper.insert(msg);
        } catch (Exception e) {
            log.warn("保存导诊会话失败: {}", e.getMessage());
        }
    }

    private void streamText(SseEmitter emitter, String text) throws Exception {
        int step = 2;
        for (int i = 0; i < text.length(); i += step) {
            String chunk = text.substring(i, Math.min(i + step, text.length()));
            emitter.send(chunk);
            Thread.sleep(8);
        }
    }
}
