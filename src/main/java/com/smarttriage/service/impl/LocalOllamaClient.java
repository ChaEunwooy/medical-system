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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 本地 Ollama 大模型客户端：加载 triage-skill.md 规范、支持院内工具调用、多轮自信收敛与红线拦截。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalOllamaClient {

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
            .connectTimeout(Duration.ofSeconds(2))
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
    public record OllamaDecision(String action, String deptName, String reply, String usedTool, List<String> clarifyOptions) {}

    public Optional<OllamaDecision> analyzeTriage(
            Long userId,
            String currentText,
            String mergedQuery,
            int round,
            boolean forceFinalize,
            List<Department> allDepartments,
            List<TriageKnowledgeEngine.ScoredDepartment> ragCandidates,
            List<String> kbSnippets) {
        if ((!cloudEnabled && !enabled) || !StringUtils.hasText(mergedQuery)) {
            return Optional.empty();
        }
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

            String systemPrompt = buildSystemPrompt(deptNamesOnly, candidateHint, customKbContext, round, forceFinalize);
            String userPrompt = "患者当前这句话：" + currentText + "\n累计对话上下文：" + mergedQuery;

            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", systemPrompt));
            messages.add(Map.of("role", "user", "content", userPrompt));

            String usedTool = null;
            JsonNode decisionNode = callOllamaJson(messages);
            if (decisionNode == null) {
                return Optional.empty();
            }

            // 支持最多 1 次按需工具调用（查排班、查院内规则、查知识库、触发急诊）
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
                    decisionNode = callOllamaJson(messages);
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
                // 高置信度锚定保护：当本地 BGE-ONNX+规则引擎非常笃定时，防止通用大模型越权改判到无关科室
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

            return Optional.of(new OllamaDecision(action, deptName, reply, usedTool, clarifyOptions));
        } catch (Exception e) {
            log.debug("本地 Ollama 不可用或超时，自动降级到本地规则+RAG引擎: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private String buildSystemPrompt(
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
                - 患者刚说出不适（如“头晕”“脚痛”），需要像医护一样多轮追问诱因（是否熬夜/走路久/扭伤/去过高原等）和伴随症状（此时禁止说“建议去XX科”）：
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

    private JsonNode callOllamaJson(List<Map<String, Object>> messages) throws Exception {
        // 1. 优先调用云端 OpenAI 兼容大模型（兼容 smart-triage.cloud-ai.* 与 spring.ai.openai.* 两套配置）
        if (cloudEnabled && StringUtils.hasText(effectiveCloudApiKey())) {
            JsonNode cloudRes = callCloudOpenAiJson(messages);
            if (cloudRes != null) {
                return cloudRes;
            }
        }
        // 2. 云端不可用或未配置 Key 时，自动降级到本地 Ollama
        if (!enabled) {
            return null;
        }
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

    private JsonNode callCloudOpenAiJson(List<Map<String, Object>> messages) {
        String activeModel = effectiveCloudModel();
        String activeBaseUrl = effectiveCloudBaseUrl().replaceAll("/+$", "");
        String activeKey = effectiveCloudApiKey();
        try {
            Map<String, Object> payload = Map.of(
                    "model", activeModel,
                    "stream", false,
                    "temperature", 0.2,
                    "max_tokens", 300,
                    "response_format", Map.of("type", "json_object"),
                    "messages", messages
            );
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

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("云端模型 {} 返回状态码 {}: {}", activeModel, resp.statusCode(), resp.body());
                return null;
            }
            JsonNode root = objectMapper.readTree(resp.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            if (!StringUtils.hasText(content)) {
                return null;
            }
            content = content.trim();
            if (content.startsWith("```")) {
                content = content.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "");
            }
            return objectMapper.readTree(content);
        } catch (Exception e) {
            log.warn("云端模型 {} 调用失败，将自动降级: {}", activeModel, e.getMessage());
            return null;
        }
    }

    private boolean isPromptLeak(String text) {
        if (!StringUtils.hasText(text)) return false;
        return text.contains("像正常医护") || text.contains("温和简短") || text.contains("1-3句话")
                || text.contains("通俗排查选项") || text.contains("必须从本院") || text.contains("温和自然的医护追问");
    }

    /**
     * 代码层红线硬护栏：拦截模型输出中任何违禁药物处方、剂量或越权确诊话术。
     */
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
        // 常见简称与别名对齐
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
}
