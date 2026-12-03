package com.smarttriage.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttriage.entity.Department;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * AI 导诊大模型客户端：
 * 1) 云端 OpenAI 兼容接口：原生 Function Calling（tools / tool_calls / role:tool，最多 3 轮）+ 真流式 SSE 输出；
 * 2) 本地 Ollama 降级通道：结构化 JSON 推理 + 院内工具调用；
 * 3) 代码层医疗红线护栏与科室高置信度锚定保护。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalOllamaClient {

    private static final int MAX_TOOL_ROUNDS = 3;
    private static final String META_MARKER = "[[META:";

    private static final Pattern RX_FORBIDDEN_ADVICE = Pattern.compile(
            "((?<!请勿自行服用)(?<!不要自行服用)(?<!切勿自行服用)(阿莫西林|头孢|布洛芬|对乙酰氨基酚|左氧氟沙星|诺氟沙星|奥美拉唑|甲硝唑|氯雷他定)|每日[一二三四1234]次|每次[一二三两123][粒片袋支]|毫克|\\dmg\\b|确诊为|您患了)"
    );

    private final ObjectMapper objectMapper;
    private final TriageToolExecutor toolExecutor;

    @Value("${smart-triage.ollama.enabled:true}")
    private boolean enabled;

    @Value("${smart-triage.ollama.base-url:http://127.0.0.1:11434}")
    private String baseUrl;

    @Value("${smart-triage.ollama.model:qwen3-triage:1.7b}")
    private String model;

    @Value("${smart-triage.ollama.timeout-seconds:12}")
    private int timeoutSeconds;

    @Value("${smart-triage.cloud-ai.enabled:true}")
    private boolean cloudEnabled;

    @Value("${smart-triage.cloud-ai.base-url:https://open.bigmodel.cn/api/paas/v4}")
    private String cloudBaseUrl;

    @Value("${smart-triage.cloud-ai.api-key:}")
    private String cloudApiKey;

    @Value("${smart-triage.cloud-ai.model:glm-4-flash}")
    private String cloudModel;

    @Value("${smart-triage.cloud-ai.timeout-seconds:15}")
    private int cloudTimeoutSeconds;

    @Value("${spring.ai.openai.base-url:}")
    private String openaiFallbackBaseUrl;

    @Value("${spring.ai.openai.api-key:}")
    private String openaiFallbackApiKey;

    @Value("${spring.ai.openai.chat.options.model:}")
    private String openaiFallbackModel;

    private String skillPrompt = "";

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @PostConstruct
    public void loadSkillPrompt() {
        try {
            ClassPathResource res = new ClassPathResource("triage-skill.md");
            if (res.exists()) {
                skillPrompt = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                log.info("已加载门诊导诊 Skill 规范: length={}", skillPrompt.length());
            }
        } catch (Exception e) {
            log.warn("加载 triage-skill.md 失败，将使用内置规范: {}", e.getMessage());
        }
    }

    /**
     * action: "chat"(寒暄/护理/规则) | "clarify"(需继续多轮追问) | "recommend"(有把握推荐科室) | "emergency"(急诊)
     */
    public record OllamaDecision(
            String action,
            String deptName,
            String reply,
            String usedTool,
            List<String> clarifyOptions,
            boolean alreadyStreamed
    ) {
        public OllamaDecision(String action, String deptName, String reply, String usedTool, List<String> clarifyOptions) {
            this(action, deptName, reply, usedTool, clarifyOptions, false);
        }
    }

    public Optional<OllamaDecision> analyzeTriage(
            Long userId,
            String currentText,
            String mergedQuery,
            int round,
            boolean forceFinalize,
            List<Department> allDepartments,
            List<TriageKnowledgeEngine.ScoredDepartment> ragCandidates,
            List<String> kbSnippets) {
        return analyzeTriage(userId, currentText, mergedQuery, round, forceFinalize, allDepartments, ragCandidates, kbSnippets, null);
    }

    public Optional<OllamaDecision> analyzeTriage(
            Long userId,
            String currentText,
            String mergedQuery,
            int round,
            boolean forceFinalize,
            List<Department> allDepartments,
            List<TriageKnowledgeEngine.ScoredDepartment> ragCandidates,
            List<String> kbSnippets,
            Consumer<String> tokenConsumer) {
        if ((!cloudEnabled && !enabled) || !StringUtils.hasText(mergedQuery)) {
            return Optional.empty();
        }

        // 1. 优先走云端原生 Function Calling + 真流式 SSE
        if (cloudEnabled && StringUtils.hasText(effectiveCloudApiKey())) {
            Optional<OllamaDecision> cloudDecision = analyzeWithCloudFunctionCalling(
                    userId, currentText, mergedQuery, round, forceFinalize,
                    allDepartments, ragCandidates, kbSnippets, tokenConsumer
            );
            if (cloudDecision.isPresent()) {
                return cloudDecision;
            }
        }

        // 2. 云端不可用或未配置 Key 时，降级到本地 Ollama 结构化 JSON 模式
        if (!enabled) {
            return Optional.empty();
        }
        return analyzeWithLocalOllamaJson(
                userId, currentText, mergedQuery, round, forceFinalize,
                allDepartments, ragCandidates, kbSnippets
        );
    }

    /**
     * 云端 OpenAI 兼容协议：原生 Function Calling（tools + tool_calls + role:tool）+ 真流式 SSE 输出。
     */
    private Optional<OllamaDecision> analyzeWithCloudFunctionCalling(
            Long userId,
            String currentText,
            String mergedQuery,
            int round,
            boolean forceFinalize,
            List<Department> allDepartments,
            List<TriageKnowledgeEngine.ScoredDepartment> ragCandidates,
            List<String> kbSnippets,
            Consumer<String> tokenConsumer) {
        try {
            String deptNamesOnly = allDepartments.stream()
                    .map(Department::getName)
                    .collect(Collectors.joining("、"));
            String candidateHint = ragCandidates.isEmpty()
                    ? "暂无明确命中，请结合患者描述从本院科室列表中判断或调用 search_kb"
                    : ragCandidates.stream()
                    .limit(4)
                    .map(c -> c.department().getName() + "(" + (c.department().getCommonSymptoms() == null ? "" : c.department().getCommonSymptoms()) + ")")
                    .collect(Collectors.joining("；"));
            String customKbContext = (kbSnippets == null || kbSnippets.isEmpty())
                    ? "暂无额外补充文档"
                    : String.join("\n- ", kbSnippets);

            String systemPrompt = buildFunctionCallingSystemPrompt(deptNamesOnly, candidateHint, customKbContext, round, forceFinalize);
            String userPrompt = "患者当前这句话：" + currentText + "\n累计对话上下文：" + mergedQuery;

            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", systemPrompt));
            messages.add(Map.of("role", "user", "content", userPrompt));

            List<Map<String, Object>> tools = buildToolSchemas();
            List<String> usedTools = new ArrayList<>();
            boolean emergencyToolCalled = false;

            for (int step = 0; step <= MAX_TOOL_ROUNDS; step++) {
                boolean allowTools = step < MAX_TOOL_ROUNDS;
                StreamTurnResult turn = callCloudStreamingTurn(messages, allowTools ? tools : null, tokenConsumer);
                if (turn == null) {
                    return Optional.empty();
                }

                if (!turn.toolCalls.isEmpty()) {
                    // 按 OpenAI Function Calling 规范回写 assistant tool_calls + role:tool 结果
                    List<Map<String, Object>> assistantToolCalls = new ArrayList<>();
                    for (ToolCallAcc tc : turn.toolCalls) {
                        Map<String, Object> fn = new LinkedHashMap<>();
                        fn.put("name", tc.name);
                        fn.put("arguments", tc.arguments.isEmpty() ? "{}" : tc.arguments.toString());
                        Map<String, Object> tcObj = new LinkedHashMap<>();
                        tcObj.put("id", tc.id);
                        tcObj.put("type", "function");
                        tcObj.put("function", fn);
                        assistantToolCalls.add(tcObj);
                    }
                    Map<String, Object> assistantMsg = new LinkedHashMap<>();
                    assistantMsg.put("role", "assistant");
                    assistantMsg.put("content", "");
                    assistantMsg.put("tool_calls", assistantToolCalls);
                    messages.add(assistantMsg);

                    for (ToolCallAcc tc : turn.toolCalls) {
                        String argVal = extractToolArgument(tc.arguments.toString());
                        String toolResult = toolExecutor.executeTool(tc.name, argVal, userId);
                        usedTools.add(tc.name + "(" + argVal + ")");
                        if ("trigger_emergency".equals(tc.name)) {
                            emergencyToolCalled = true;
                        }
                        Map<String, Object> toolMsg = new LinkedHashMap<>();
                        toolMsg.put("role", "tool");
                        toolMsg.put("tool_call_id", tc.id);
                        toolMsg.put("name", tc.name);
                        toolMsg.put("content", toolResult);
                        messages.add(toolMsg);
                    }
                    continue;
                }

                // 已流式生成最终自然语言回复，解析末尾隐藏的 [[META:{...}]]
                String visibleReply = turn.visibleText.trim();
                String metaJson = turn.metaJson;
                boolean streamed = turn.emittedAny;

                if (RX_FORBIDDEN_ADVICE.matcher(visibleReply).find()) {
                    String warning = "\n（安全提示：具体诊断与用药方案须由执业医师面诊后开具，以上仅供参考）";
                    visibleReply = visibleReply + warning;
                    if (streamed && tokenConsumer != null) {
                        tokenConsumer.accept(warning);
                    }
                }

                String action = emergencyToolCalled ? "emergency" : "clarify";
                String deptName = emergencyToolCalled ? "急诊科" : "";
                List<String> clarifyOptions = new ArrayList<>();

                if (StringUtils.hasText(metaJson)) {
                    try {
                        JsonNode metaNode = objectMapper.readTree(metaJson);
                        if (!emergencyToolCalled) {
                            String parsedAction = metaNode.path("action").asText("").trim().toLowerCase();
                            if (List.of("chat", "clarify", "recommend", "emergency").contains(parsedAction)) {
                                action = parsedAction;
                            }
                            deptName = metaNode.path("deptName").asText("").trim();
                        }
                        JsonNode optsNode = metaNode.path("options");
                        if (optsNode.isArray()) {
                            for (JsonNode item : optsNode) {
                                String opt = item.asText("").trim();
                                if (StringUtils.hasText(opt) && !isPromptLeak(opt) && clarifyOptions.size() < 4) {
                                    clarifyOptions.add(opt);
                                }
                            }
                        }
                    } catch (Exception ex) {
                        log.debug("解析流式末尾 META 失败，将回退规则推断: {}", ex.getMessage());
                    }
                }

                if (forceFinalize && !"emergency".equals(action)) {
                    action = "recommend";
                }

                if ("recommend".equals(action)) {
                    String resolved = resolveDeptName(deptName, allDepartments);
                    if (resolved == null && ragCandidates != null && !ragCandidates.isEmpty()) {
                        resolved = ragCandidates.get(0).department().getName();
                    }
                    if (resolved == null) {
                        return Optional.empty();
                    }
                    if (ragCandidates != null && !ragCandidates.isEmpty()) {
                        var top1 = ragCandidates.get(0);
                        final String llmDept = resolved;
                        boolean inTop2 = ragCandidates.stream().limit(2)
                                .anyMatch(c -> c.department().getName().equals(llmDept));
                        if (top1.score() >= 22 && !inTop2) {
                            resolved = top1.department().getName();
                        }
                    }
                    deptName = resolved;
                } else if ("emergency".equals(action)) {
                    deptName = "急诊科";
                }

                String usedToolStr = usedTools.isEmpty() ? null : String.join(" -> ", usedTools);
                return Optional.of(new OllamaDecision(action, deptName, visibleReply, usedToolStr, clarifyOptions, streamed));
            }
            return Optional.empty();
        } catch (Exception e) {
            log.warn("云端 Function Calling 流式调用异常，将自动降级: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private StreamTurnResult callCloudStreamingTurn(
            List<Map<String, Object>> messages,
            List<Map<String, Object>> tools,
            Consumer<String> tokenConsumer) throws Exception {
        String activeModel = effectiveCloudModel();
        String activeBaseUrl = effectiveCloudBaseUrl().replaceAll("/+$", "");
        String activeKey = effectiveCloudApiKey();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", activeModel);
        payload.put("stream", true);
        payload.put("temperature", 0.2);
        payload.put("max_tokens", 420);
        payload.put("messages", messages);
        if (tools != null && !tools.isEmpty()) {
            payload.put("tools", tools);
            payload.put("tool_choice", "auto");
        }

        String endpoint = activeBaseUrl.endsWith("/chat/completions")
                ? activeBaseUrl
                : activeBaseUrl + "/chat/completions";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(cloudTimeoutSeconds))
                .header("Authorization", "Bearer " + activeKey)
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();

        HttpResponse<Stream<String>> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofLines());
        if (resp.statusCode() != 200) {
            String errBody = resp.body().limit(10).collect(Collectors.joining("\n"));
            log.warn("云端流式接口 {} 返回状态码 {}: {}", activeModel, resp.statusCode(), errBody);
            return null;
        }

        Map<Integer, ToolCallAcc> toolMap = new TreeMap<>();
        StringBuilder fullVisible = new StringBuilder();
        StringBuilder pending = new StringBuilder();
        StringBuilder metaBuf = new StringBuilder();
        AtomicBoolean inMeta = new AtomicBoolean(false);
        AtomicBoolean emittedAny = new AtomicBoolean(false);

        try (Stream<String> lines = resp.body()) {
            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                String line = it.next().trim();
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) {
                    break;
                }
                JsonNode chunk;
                try {
                    chunk = objectMapper.readTree(data);
                } catch (Exception ignored) {
                    continue;
                }
                JsonNode delta = chunk.path("choices").path(0).path("delta");
                if (delta.isMissingNode()) {
                    continue;
                }

                // 1) 增量聚合原生 tool_calls
                JsonNode tcArray = delta.path("tool_calls");
                if (tcArray.isArray()) {
                    for (JsonNode tcNode : tcArray) {
                        int idx = tcNode.path("index").asInt(0);
                        ToolCallAcc acc = toolMap.computeIfAbsent(idx, k -> new ToolCallAcc());
                        String id = tcNode.path("id").asText("");
                        if (StringUtils.hasText(id)) {
                            acc.id = id;
                        }
                        JsonNode fn = tcNode.path("function");
                        String fnName = fn.path("name").asText("");
                        if (StringUtils.hasText(fnName)) {
                            acc.name = fnName;
                        }
                        String fnArgs = fn.path("arguments").asText("");
                        if (!fnArgs.isEmpty()) {
                            acc.arguments.append(fnArgs);
                        }
                    }
                }

                // 2) 真流式推送自然语言内容（拦截末尾 [[META:...]] 不透出给前端）
                String contentPiece = delta.path("content").asText("");
                if (!contentPiece.isEmpty()) {
                    if (inMeta.get()) {
                        metaBuf.append(contentPiece);
                    } else {
                        pending.append(contentPiece);
                        int markerIdx = pending.indexOf(META_MARKER);
                        if (markerIdx >= 0) {
                            String before = pending.substring(0, markerIdx);
                            if (!before.isEmpty()) {
                                fullVisible.append(before);
                                if (tokenConsumer != null) {
                                    tokenConsumer.accept(before);
                                    emittedAny.set(true);
                                }
                            }
                            metaBuf.append(pending.substring(markerIdx + META_MARKER.length()));
                            pending.setLength(0);
                            inMeta.set(true);
                        } else if (pending.length() > META_MARKER.length()) {
                            int safeLen = pending.length() - META_MARKER.length();
                            String safeChunk = pending.substring(0, safeLen);
                            fullVisible.append(safeChunk);
                            if (tokenConsumer != null) {
                                tokenConsumer.accept(safeChunk);
                                emittedAny.set(true);
                            }
                            pending.delete(0, safeLen);
                        }
                    }
                }
            }
        }

        // 刷出尾部剩余非 META 文本
        if (!inMeta.get() && !pending.isEmpty()) {
            String tail = pending.toString();
            fullVisible.append(tail);
            if (tokenConsumer != null && toolMap.isEmpty()) {
                tokenConsumer.accept(tail);
                emittedAny.set(true);
            }
        }

        String metaJson = "";
        if (inMeta.get()) {
            String rawMeta = metaBuf.toString().trim();
            int endIdx = rawMeta.lastIndexOf("]]");
            metaJson = endIdx >= 0 ? rawMeta.substring(0, endIdx).trim() : rawMeta;
        }

        return new StreamTurnResult(
                new ArrayList<>(toolMap.values()),
                fullVisible.toString(),
                metaJson,
                emittedAny.get()
        );
    }

    private List<Map<String, Object>> buildToolSchemas() {
        return List.of(
                toolSchema("search_kb", "检索本院科室知识库与症状匹配规则，用于不确定该挂哪个科室时辅助分诊。",
                        "query", "患者症状或不适部位关键词，例如：头晕、咳嗽发烧、膝盖疼"),
                toolSchema("query_schedules", "查询本院指定科室近 3 天的实时医生排班、余号数量和挂号费用。",
                        "deptName", "本院科室名称，例如：骨科、心血管内科、呼吸与危重症医学科"),
                toolSchema("query_hospital_rules", "查询本院挂号规则、缴费超时时限、退号截止时间、取号报到和过号重排流程。",
                        "question", "患者咨询的院内规则问题，例如：退号规则、缴费超时"),
                toolSchema("trigger_emergency", "当患者出现剧烈胸痛、呼吸困难、昏迷、大出血、休克、抽搐等危急重症时立即调用，向急诊分诊台发送预警。",
                        "symptom", "患者危急重症主诉描述")
        );
    }

    private Map<String, Object> toolSchema(String name, String desc, String paramName, String paramDesc) {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "string");
        prop.put("description", paramDesc);

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(paramName, prop);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of(paramName));

        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("name", name);
        fn.put("description", desc);
        fn.put("parameters", parameters);

        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("type", "function");
        wrapper.put("function", fn);
        return wrapper;
    }

    private String extractToolArgument(String jsonArgs) {
        if (!StringUtils.hasText(jsonArgs)) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(jsonArgs);
            if (node.isObject()) {
                Iterator<JsonNode> vals = node.elements();
                if (vals.hasNext()) {
                    return vals.next().asText("").trim();
                }
            }
            return node.asText("").trim();
        } catch (Exception e) {
            return jsonArgs.trim();
        }
    }

    private String buildFunctionCallingSystemPrompt(
            String deptNamesOnly,
            String candidateHint,
            String customKbContext,
            int round,
            boolean forceFinalize) {
        String coreSkill = StringUtils.hasText(skillPrompt) ? skillPrompt : "你是医院门诊资深导医护士，温和专业，严禁下确诊或开药方。";
        String finalizeInstruction = forceFinalize
                ? "当前已到最终定科阶段，请直接给出温和简短的推荐科室说明（不要再追问），并在回复最末尾另起一行输出隐藏标记：[[META:{\"action\":\"recommend\",\"deptName\":\"本院完整科室名\",\"options\":[]}]]"
                : """
                  请直接用温和自然的医护口吻回复患者（1~3句话，不要输出 JSON 代码块）。
                  如需核实排班、院内规则、知识库或上报急诊预警，请直接调用已注册的 Function Calling 工具。
                  在你回复的最末尾，必须另起一行附加隐藏状态标记（严格单行，供系统解析按钮，患者不可见）：
                  - 寒暄/护理咨询：[[META:{"action":"chat","deptName":"","options":[]}]]
                  - 还需继续追问（禁止提前说建议去XX科）：[[META:{"action":"clarify","deptName":"","options":["选项1","选项2","选项3"]}]]
                  - 已有足够把握确定科室：[[META:{"action":"recommend","deptName":"本院完整科室名","options":[]}]]
                  - 危急重症：[[META:{"action":"emergency","deptName":"急诊科","options":[]}]]
                  """;

        return """
                %s

                当前为第 %d 轮对话。
                本院全部科室名称：%s
                本地向量/规则候选科室：%s
                补充医疗知识：
                - %s

                %s
                """.formatted(coreSkill, round, deptNamesOnly, candidateHint, customKbContext, finalizeInstruction);
    }

    /**
     * 本地 Ollama 降级通道（保留原有结构化 JSON 协议，适配 1.7B 微调小模型）。
     */
    private Optional<OllamaDecision> analyzeWithLocalOllamaJson(
            Long userId,
            String currentText,
            String mergedQuery,
            int round,
            boolean forceFinalize,
            List<Department> allDepartments,
            List<TriageKnowledgeEngine.ScoredDepartment> ragCandidates,
            List<String> kbSnippets) {
        try {
            String deptNamesOnly = allDepartments.stream()
                    .map(Department::getName)
                    .collect(Collectors.joining("、"));
            String candidateHint = ragCandidates.isEmpty()
                    ? "暂无明确命中，请结合患者描述从本院科室列表中判断或调用 search_kb"
                    : ragCandidates.stream()
                    .limit(4)
                    .map(c -> c.department().getName() + "(" + (c.department().getCommonSymptoms() == null ? "" : c.department().getCommonSymptoms()) + ")")
                    .collect(Collectors.joining("；"));
            String customKbContext = (kbSnippets == null || kbSnippets.isEmpty())
                    ? "暂无额外补充文档"
                    : String.join("\n- ", kbSnippets);

            String systemPrompt = buildLocalJsonSystemPrompt(deptNamesOnly, candidateHint, customKbContext, round, forceFinalize);
            String userPrompt = "患者当前这句话：" + currentText + "\n累计对话上下文：" + mergedQuery;

            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", systemPrompt));
            messages.add(Map.of("role", "user", "content", userPrompt));

            String usedTool = null;
            JsonNode decisionNode = callLocalOllamaJson(messages);
            if (decisionNode == null) {
                return Optional.empty();
            }

            String action = decisionNode.path("action").asText("").trim().toLowerCase();
            if ("tool".equals(action) && !forceFinalize) {
                String toolName = decisionNode.path("toolName").asText("").trim();
                String toolArg = decisionNode.path("toolArg").asText("").trim();
                if (StringUtils.hasText(toolName)) {
                    String toolResult = toolExecutor.executeTool(toolName, toolArg, userId);
                    usedTool = toolName + "(" + toolArg + ")";
                    messages.add(Map.of("role", "assistant", "content", decisionNode.toString()));
                    messages.add(Map.of("role", "user", "content",
                            "【工具 " + toolName + " 返回结果】\n" + toolResult + "\n请根据以上真实工具数据，按 JSON 格式给出最终答复（此时 action 禁止再填 tool）。"));
                    decisionNode = callLocalOllamaJson(messages);
                    if (decisionNode == null) {
                        return Optional.empty();
                    }
                    action = decisionNode.path("action").asText("recommend").trim().toLowerCase();
                }
            }

            if (forceFinalize && !"emergency".equals(action)) {
                action = "recommend";
            }

            String deptName = decisionNode.path("deptName").asText("").trim();
            String reply = applyRedLineGuardrail(decisionNode.path("reply").asText("").trim());
            if (isPromptLeak(reply)) {
                reply = "";
            }
            List<String> clarifyOptions = new ArrayList<>();
            JsonNode optsNode = decisionNode.path("options");
            if (optsNode.isArray()) {
                for (JsonNode item : optsNode) {
                    String opt = item.asText("").trim();
                    if (StringUtils.hasText(opt) && !isPromptLeak(opt) && clarifyOptions.size() < 4) {
                        clarifyOptions.add(opt);
                    }
                }
            }

            if ("recommend".equals(action)) {
                String resolved = resolveDeptName(deptName, allDepartments);
                if (resolved == null) {
                    return Optional.empty();
                }
                if (ragCandidates != null && !ragCandidates.isEmpty()) {
                    var top1 = ragCandidates.get(0);
                    final String llmDept = resolved;
                    boolean inTop2 = ragCandidates.stream().limit(2)
                            .anyMatch(c -> c.department().getName().equals(llmDept));
                    if (top1.score() >= 22 && !inTop2) {
                        resolved = top1.department().getName();
                    }
                }
                deptName = resolved;
            } else if ("emergency".equals(action)) {
                deptName = "急诊科";
            } else if (!"chat".equals(action) && !"clarify".equals(action)) {
                return Optional.empty();
            }

            return Optional.of(new OllamaDecision(action, deptName, reply, usedTool, clarifyOptions, false));
        } catch (Exception e) {
            log.debug("本地 Ollama 不可用或超时，自动降级到本地规则+RAG引擎: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private String buildLocalJsonSystemPrompt(
            String deptNamesOnly,
            String candidateHint,
            String customKbContext,
            int round,
            boolean forceFinalize) {
        String coreSkill = StringUtils.hasText(skillPrompt) ? skillPrompt : "你是医院门诊资深导医护士，温和专业，严禁下确诊或开药方。";
        if (forceFinalize) {
            return """
                    %s

                    本院全部科室名称：%s
                    知识库候选科室：%s
                    补充医疗知识：
                    - %s

                    现在必须给出最终推荐科室，请你只输出一个合法 JSON 对象：
                    {"action":"recommend","deptName":"必须从本院全部科室名称中选择最合适的一个完整名称","reply":"用温和的医护口吻简短说明建议挂该科室的原因（如有纠偏建议也一并温和说明）"}
                    """.formatted(coreSkill, deptNamesOnly, candidateHint, customKbContext);
        }

        return """
                %s

                可用工具（仅需核实排班、规则或急诊时调用）：search_kb、query_schedules、query_hospital_rules、trigger_emergency。
                本院科室：%s
                知识库候选：%s
                补充知识：
                - %s

                请只输出一个 JSON 对象，根据患者第 %d 轮对话填写具体内容（禁止照抄示例文字）：
                - 寒暄/护理咨询（如“hi”“抽血要空腹吗”）：
                  {"action":"chat","deptName":"","reply":"您好，请问哪里不舒服？","options":[]}
                - 患者刚说出不适（如“头晕”“脚痛”），需要像医护一样多轮追问诱因和伴随症状（此时禁止说“建议去XX科”）：
                  {"action":"clarify","deptName":"","reply":"请问脚痛持续几天了？最近有没有走太多路、运动扭伤或穿不合脚的鞋？","options":["走路多或刚运动扭伤","局部红肿或按压痛","伴有脚麻或抽筋"]}
                - 多轮后已有足够把握确定唯一科室（或患者直接点名了科室）：
                  {"action":"recommend","deptName":"骨科","reply":"好的，了解您的情况了。","options":[]}
                - 需要先查工具：
                  {"action":"tool","toolName":"query_schedules","toolArg":"骨科"}
                """.formatted(coreSkill, deptNamesOnly, candidateHint, customKbContext, round);
    }

    private String effectiveCloudApiKey() {
        if (StringUtils.hasText(cloudApiKey) && !cloudApiKey.contains("placeholder") && !cloudApiKey.contains("请替换")) {
            return cloudApiKey.trim();
        }
        if (StringUtils.hasText(openaiFallbackApiKey) && !openaiFallbackApiKey.contains("placeholder") && !openaiFallbackApiKey.contains("请替换")) {
            return openaiFallbackApiKey.trim();
        }
        return "";
    }

    private String effectiveCloudBaseUrl() {
        if (StringUtils.hasText(cloudApiKey) && StringUtils.hasText(cloudBaseUrl)) {
            return cloudBaseUrl.trim();
        }
        if (StringUtils.hasText(openaiFallbackBaseUrl)) {
            return openaiFallbackBaseUrl.trim();
        }
        return cloudBaseUrl;
    }

    private String effectiveCloudModel() {
        if (StringUtils.hasText(cloudApiKey) && StringUtils.hasText(cloudModel)) {
            return cloudModel.trim();
        }
        if (StringUtils.hasText(openaiFallbackModel)) {
            return openaiFallbackModel.trim();
        }
        return cloudModel;
    }

    private JsonNode callLocalOllamaJson(List<Map<String, Object>> messages) throws Exception {
        Map<String, Object> payload = Map.of(
                "model", model,
                "stream", false,
                "format", "json",
                "keep_alive", "30m",
                "options", Map.of("temperature", 0.2, "num_predict", 220),
                "messages", messages
        );

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/chat"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            log.debug("Ollama 返回非 200 状态码: {}", resp.statusCode());
            return null;
        }
        JsonNode root = objectMapper.readTree(resp.body());
        String content = root.path("message").path("content").asText("");
        if (!StringUtils.hasText(content)) {
            return null;
        }
        return objectMapper.readTree(content);
    }

    private boolean isPromptLeak(String text) {
        if (!StringUtils.hasText(text)) return false;
        return text.contains("像正常医护") || text.contains("温和简短") || text.contains("1-3句话")
                || text.contains("通俗排查选项") || text.contains("必须从本院") || text.contains("温和自然的医护追问");
    }

    String applyRedLineGuardrail(String reply) {
        if (!StringUtils.hasText(reply)) return "";
        if (RX_FORBIDDEN_ADVICE.matcher(reply).find()) {
            return "具体诊断和用药方案需要由执业医师面诊后为您开具，我这边先帮您匹配最合适的就诊科室。";
        }
        return reply;
    }

    private String resolveDeptName(String raw, List<Department> allDepartments) {
        if (!StringUtils.hasText(raw)) return null;
        for (Department d : allDepartments) {
            if (d.getName().equals(raw)) return d.getName();
        }
        if (raw.contains("呼吸") || raw.contains("肺")) return findByPrefix(allDepartments, "呼吸");
        if (raw.contains("口腔") || raw.contains("牙")) return findByPrefix(allDepartments, "口腔");
        if (raw.contains("耳") || raw.contains("鼻") || raw.contains("喉") || raw.contains("五官")) return findByPrefix(allDepartments, "耳鼻");
        if (raw.contains("生殖") || raw.contains("不孕") || raw.contains("备孕")) return findByPrefix(allDepartments, "生殖");
        if (raw.contains("心内") || raw.contains("心血管") || raw.contains("心脏")) return findByPrefix(allDepartments, "心血管");
        if (raw.contains("神内") || raw.contains("神经内")) return findByPrefix(allDepartments, "神经内");
        if (raw.contains("神外") || raw.contains("神经外") || raw.contains("脑外")) return findByPrefix(allDepartments, "神经外");
        if (raw.contains("普外") || raw.contains("普通外") || raw.contains("肝胆") || raw.contains("肛肠")) return findByPrefix(allDepartments, "普通外");
        if (raw.contains("泌尿") || raw.contains("男科")) return findByPrefix(allDepartments, "泌尿");
        if (raw.contains("妇") || raw.contains("产科")) return findByPrefix(allDepartments, "妇科");
        if (raw.contains("儿")) return findByPrefix(allDepartments, "儿科");
        if (raw.contains("骨") || raw.contains("运动医学")) return findByPrefix(allDepartments, "骨科");
        if (raw.contains("消化") || raw.contains("胃肠")) return findByPrefix(allDepartments, "消化");
        if (raw.contains("内分泌")) return findByPrefix(allDepartments, "内分泌");
        if (raw.contains("皮肤") || raw.contains("性病")) return findByPrefix(allDepartments, "皮肤");
        if (raw.contains("风湿")) return findByPrefix(allDepartments, "风湿");
        if (raw.contains("肾")) return findByPrefix(allDepartments, "肾内");
        if (raw.contains("血液")) return findByPrefix(allDepartments, "血液");
        if (raw.contains("肿瘤") || raw.contains("放疗") || raw.contains("化疗")) return findByPrefix(allDepartments, "肿瘤");
        if (raw.contains("感染") || raw.contains("肝病") || raw.contains("传染")) return findByPrefix(allDepartments, "感染");
        if (raw.contains("眼")) return findByPrefix(allDepartments, "眼科");
        if (raw.contains("胸外")) return findByPrefix(allDepartments, "胸外");
        if (raw.contains("中医")) return findByPrefix(allDepartments, "中医");
        if (raw.contains("康复")) return findByPrefix(allDepartments, "康复");
        if (raw.contains("急诊")) return findByPrefix(allDepartments, "急诊");
        for (Department d : allDepartments) {
            if (d.getName().contains(raw) || raw.contains(d.getName())) return d.getName();
        }
        return null;
    }

    private String findByPrefix(List<Department> allDepartments, String prefix) {
        return allDepartments.stream()
                .map(Department::getName)
                .filter(n -> n.startsWith(prefix))
                .findFirst()
                .orElse(null);
    }

    private static final class ToolCallAcc {
        String id = "";
        String name = "";
        final StringBuilder arguments = new StringBuilder();
    }

    private record StreamTurnResult(
            List<ToolCallAcc> toolCalls,
            String visibleText,
            String metaJson,
            boolean emittedAny
    ) {}
}
