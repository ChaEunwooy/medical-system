package com.smarttriage.service.impl;

import com.smarttriage.entity.Department;
import com.smarttriage.entity.MedicalRecord;
import com.smarttriage.mapper.DepartmentMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯本地临床症状与解剖部位 RAG 分诊引擎（零外部 API 依赖、零幻觉）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TriageKnowledgeEngine {

    private final DepartmentMapper departmentMapper;
    private final TriageOnnxClassifier onnxClassifier;

    @Value("${smart-triage.order.pay-timeout-minutes:15}")
    private int payTimeoutMinutes;

    @Value("${smart-triage.order.daily-cancel-limit:3}")
    private int dailyCancelLimit;

    @Value("${smart-triage.order.am-cancel-cutoff:08:30}")
    private String amCancelCutoff;

    @Value("${smart-triage.order.pm-cancel-cutoff:14:00}")
    private String pmCancelCutoff;

    private volatile List<Department> cachedDepartments = List.of();
    private volatile List<String> customKbParagraphs = List.of();

    /**
     * 临床口语、老人模糊表述与身体部位同义词映射表：关键词 -> (科室名称 -> 权重)。
     */
    private static final Map<String, Map<String, Integer>> CLINICAL_WEIGHTS = new LinkedHashMap<>();

    static {
        // 上呼吸道 / 感冒发烧组合（防止“头疼+流鼻涕+发热”误判到神经科）
        addWeights("流鼻涕", Map.of("呼吸与危重症医学科", 8, "耳鼻咽喉头颈外科", 4));
        addWeights("鼻涕", Map.of("呼吸与危重症医学科", 8, "耳鼻咽喉头颈外科", 4));
        addWeights("鼻塞", Map.of("呼吸与危重症医学科", 6, "耳鼻咽喉头颈外科", 5));
        addWeights("打喷嚏", Map.of("呼吸与危重症医学科", 6, "耳鼻咽喉头颈外科", 5));
        addWeights("咳嗽", Map.of("呼吸与危重症医学科", 8, "儿科", 2));
        addWeights("咳痰", Map.of("呼吸与危重症医学科", 8));
        addWeights("喉咙痛", Map.of("呼吸与危重症医学科", 6, "耳鼻咽喉头颈外科", 6));
        addWeights("咽痛", Map.of("呼吸与危重症医学科", 6, "耳鼻咽喉头颈外科", 6));
        addWeights("发烧", Map.of("呼吸与危重症医学科", 6, "感染病科", 4));
        addWeights("发热", Map.of("呼吸与危重症医学科", 6, "感染病科", 4));
        addWeights("低烧", Map.of("呼吸与危重症医学科", 5, "感染病科", 5));
        addWeights("喘不上气", Map.of("呼吸与危重症医学科", 7, "心血管内科", 6));
        addWeights("气短", Map.of("呼吸与危重症医学科", 6, "心血管内科", 6));

        // 老年常见模糊表述：胸闷、心口不舒服
        addWeights("胸闷", Map.of("心血管内科", 8, "呼吸与危重症医学科", 6));
        addWeights("心慌", Map.of("心血管内科", 9));
        addWeights("心悸", Map.of("心血管内科", 9));
        addWeights("心口", Map.of("心血管内科", 8, "消化内科", 3));
        addWeights("血压高", Map.of("心血管内科", 9));
        addWeights("高血压", Map.of("心血管内科", 9));
        addWeights("心跳快", Map.of("心血管内科", 9));

        // 头部与神经症状
        addWeights("头疼", Map.of("神经内科", 5, "呼吸与危重症医学科", 2));
        addWeights("头痛", Map.of("神经内科", 6, "神经外科", 3));
        addWeights("头晕", Map.of("神经内科", 7, "心血管内科", 4, "耳鼻咽喉头颈外科", 3));
        addWeights("天旋地转", Map.of("神经内科", 7, "耳鼻咽喉头颈外科", 6));
        addWeights("手抖", Map.of("神经内科", 9));
        addWeights("抽搐", Map.of("神经内科", 9));
        addWeights("手麻", Map.of("神经内科", 7, "骨科", 6));
        addWeights("偏头痛", Map.of("神经内科", 9));

        // 身体部位大白话与日常劳损：大腿、小腿、大腿根、膝盖、腰背、酸痛
        addWeights("大腿根", Map.of("普通外科", 9, "骨科", 8));
        addWeights("腹股沟", Map.of("普通外科", 9, "泌尿外科", 4));
        addWeights("大腿", Map.of("骨科", 12, "神经内科", 3));
        addWeights("小腿", Map.of("骨科", 12, "心血管内科", 3));
        addWeights("腿肚", Map.of("骨科", 10));
        addWeights("腿疼", Map.of("骨科", 11));
        addWeights("腿痛", Map.of("骨科", 11));
        addWeights("腿酸", Map.of("骨科", 12));
        addWeights("腿麻", Map.of("骨科", 9, "神经内科", 6));
        addWeights("疼酸", Map.of("骨科", 10));
        addWeights("酸痛", Map.of("骨科", 10, "中医科", 4));
        addWeights("酸胀", Map.of("骨科", 10));
        addWeights("发酸", Map.of("骨科", 9));
        addWeights("肌肉", Map.of("骨科", 9, "中医科", 3));
        addWeights("走路", Map.of("骨科", 8));
        addWeights("走久", Map.of("骨科", 9));
        addWeights("拉伤", Map.of("骨科", 10));
        addWeights("抽筋", Map.of("骨科", 9));
        addWeights("膝盖", Map.of("骨科", 11, "风湿免疫科", 4));
        addWeights("关节", Map.of("骨科", 8, "风湿免疫科", 7));
        addWeights("腰疼", Map.of("骨科", 10, "肾内科", 3));
        addWeights("腰痛", Map.of("骨科", 10, "肾内科", 3));
        addWeights("腰酸", Map.of("骨科", 8, "肾内科", 4));
        addWeights("脖子", Map.of("骨科", 8, "普通外科", 5));
        addWeights("扭伤", Map.of("骨科", 10));
        addWeights("摔伤", Map.of("骨科", 10));
        addWeights("骨折", Map.of("骨科", 12));
        addWeights("胳膊", Map.of("骨科", 9));
        addWeights("肩膀", Map.of("骨科", 9));

        // 胃肠消化
        addWeights("胃痛", Map.of("消化内科", 9));
        addWeights("胃疼", Map.of("消化内科", 9));
        addWeights("反酸", Map.of("消化内科", 9));
        addWeights("烧心", Map.of("消化内科", 9));
        addWeights("拉肚子", Map.of("消化内科", 9));
        addWeights("腹泻", Map.of("消化内科", 9));
        addWeights("肚子疼", Map.of("消化内科", 7, "普通外科", 5, "妇科", 3));
        addWeights("腹痛", Map.of("消化内科", 7, "普通外科", 6));
        addWeights("恶心", Map.of("消化内科", 7));
        addWeights("呕吐", Map.of("消化内科", 8));

        // 特殊人群与五官专科
        addWeights("小孩", Map.of("儿科", 10));
        addWeights("儿童", Map.of("儿科", 10));
        addWeights("宝宝", Map.of("儿科", 10));
        addWeights("孩子", Map.of("儿科", 9));
        addWeights("牙痛", Map.of("口腔医学中心", 10));
        addWeights("牙疼", Map.of("口腔医学中心", 10));
        addWeights("智齿", Map.of("口腔医学中心", 10));
        addWeights("牙龈", Map.of("口腔医学中心", 9));
        addWeights("眼睛", Map.of("眼科", 9));
        addWeights("看不清", Map.of("眼科", 9));
        addWeights("眼红", Map.of("眼科", 9));
        addWeights("视力", Map.of("眼科", 9));
        addWeights("耳鸣", Map.of("耳鼻咽喉头颈外科", 9));
        addWeights("声音嘶哑", Map.of("耳鼻咽喉头颈外科", 9));
        addWeights("皮肤", Map.of("皮肤科", 8));
        addWeights("起疹", Map.of("皮肤科", 9));
        addWeights("痒", Map.of("皮肤科", 8));
        addWeights("过敏", Map.of("皮肤科", 8));
        addWeights("尿频", Map.of("泌尿外科", 9));
        addWeights("尿痛", Map.of("泌尿外科", 9));
        addWeights("血尿", Map.of("泌尿外科", 7, "肾内科", 7));
        addWeights("血糖", Map.of("内分泌科", 10));
        addWeights("糖尿病", Map.of("内分泌科", 10));
        addWeights("甲亢", Map.of("内分泌科", 9));
        addWeights("甲状腺", Map.of("内分泌科", 7, "普通外科", 7));
        addWeights("水肿", Map.of("肾内科", 8, "心血管内科", 6));
        addWeights("浮肿", Map.of("肾内科", 8, "心血管内科", 6));
        addWeights("失眠", Map.of("中医科", 7, "神经内科", 5));
        addWeights("调理", Map.of("中医科", 9));
        addWeights("月经", Map.of("妇科", 10));
        addWeights("妇科", Map.of("妇科", 10));
        addWeights("怀孕", Map.of("生殖医学中心", 7, "妇科", 6));
        addWeights("备孕", Map.of("生殖医学中心", 10));
        addWeights("不孕", Map.of("生殖医学中心", 11));
        addWeights("试管", Map.of("生殖医学中心", 11));
        addWeights("白带", Map.of("妇科", 10));
        addWeights("阴道", Map.of("妇科", 10));
        addWeights("宫颈", Map.of("妇科", 10));
        addWeights("子宫", Map.of("妇科", 10));

        // 血液、风湿免疫、感染、肿瘤、胸外、神经外科、肾内等专科扩充
        addWeights("贫血", Map.of("血液科", 11));
        addWeights("白血病", Map.of("血液科", 12));
        addWeights("血小板", Map.of("血液科", 11));
        addWeights("淋巴结", Map.of("血液科", 8, "普通外科", 6));
        addWeights("风湿", Map.of("风湿免疫科", 11));
        addWeights("强直性脊柱炎", Map.of("风湿免疫科", 12));
        addWeights("红斑狼疮", Map.of("风湿免疫科", 12));
        addWeights("尿酸", Map.of("风湿免疫科", 9, "内分泌科", 6));
        addWeights("痛风", Map.of("风湿免疫科", 11));
        addWeights("肿瘤", Map.of("肿瘤科", 11));
        addWeights("化疗", Map.of("肿瘤科", 12));
        addWeights("放疗", Map.of("肿瘤科", 12));
        addWeights("肺结节", Map.of("胸外科", 10, "呼吸与危重症医学科", 8));
        addWeights("食管", Map.of("胸外科", 8, "消化内科", 7));
        addWeights("气胸", Map.of("胸外科", 11));
        addWeights("乙肝", Map.of("感染病科", 11, "消化内科", 5));
        addWeights("肝炎", Map.of("感染病科", 10, "消化内科", 6));
        addWeights("结核", Map.of("感染病科", 11, "呼吸与危重症医学科", 6));
        addWeights("水痘", Map.of("感染病科", 10, "皮肤科", 5));
        addWeights("手足口", Map.of("感染病科", 9, "儿科", 8));
        addWeights("肌酐", Map.of("肾内科", 11));
        addWeights("蛋白尿", Map.of("肾内科", 11));
        addWeights("尿毒症", Map.of("肾内科", 12));
        addWeights("脑肿瘤", Map.of("神经外科", 12));
        addWeights("颅脑", Map.of("神经外科", 12));
        addWeights("脑出血", Map.of("神经外科", 11, "急诊科", 8));
        addWeights("阑尾", Map.of("普通外科", 11));
        addWeights("胆囊", Map.of("普通外科", 10));
        addWeights("痔疮", Map.of("普通外科", 11));
        addWeights("乳腺", Map.of("普通外科", 10));
        addWeights("疝气", Map.of("普通外科", 11));
        addWeights("婴幼儿", Map.of("儿科", 16));
        addWeights("幼儿", Map.of("儿科", 16));
        addWeights("婴儿", Map.of("儿科", 16));
        addWeights("小朋友", Map.of("儿科", 16));
        addWeights("宝宝", Map.of("儿科", 16));
        addWeights("小孩", Map.of("儿科", 16));
        addWeights("晨僵", Map.of("风湿免疫科", 16));
        addWeights("握不拢", Map.of("风湿免疫科", 14));
        addWeights("大脚趾", Map.of("风湿免疫科", 14));
        addWeights("躺下就缩", Map.of("普通外科", 16));
        addWeights("躺下缩", Map.of("普通外科", 16));
        addWeights("鼓出来", Map.of("普通外科", 12));
        addWeights("吃得多", Map.of("内分泌科", 12));
        addWeights("怕热", Map.of("内分泌科", 12));
        addWeights("怕冷", Map.of("内分泌科", 11));
        addWeights("血肌酐", Map.of("肾内科", 16));
        addWeights("尿蛋白", Map.of("肾内科", 16));
        addWeights("淤斑", Map.of("血液科", 14));
        addWeights("洗肉水", Map.of("泌尿外科", 14));
        addWeights("烫伤", Map.of("急诊科", 20));
        addWeights("烧伤", Map.of("急诊科", 20));
        addWeights("中毒", Map.of("急诊科", 20));
    }

    private static void addWeights(String keyword, Map<String, Integer> weights) {
        CLINICAL_WEIGHTS.put(keyword, weights);
    }

    @PostConstruct
    public void reloadDepartments() {
        cachedDepartments = departmentMapper.selectList(null);
        log.info("本地临床分诊引擎已加载科室知识库: count={}", cachedDepartments.size());
    }

    public void refreshCustomKb(String content) {
        reloadDepartments();
        if (StringUtils.hasText(content)) {
            customKbParagraphs = List.of(content.split("\\r?\\n\\r?\\n"));
        }
        log.info("知识库切片刷新完成: deptCount={}, customParagraphs={}", cachedDepartments.size(), customKbParagraphs.size());
    }

    public boolean isEmergency(String text) {
        if (!StringUtils.hasText(text)) return false;
        List<String> emergencyWords = List.of("剧烈胸痛", "压榨性胸痛", "胸痛伴大汗", "呼吸困难", "喘不过气", "喘不上气", "昏迷", "大出血", "休克", "意识不清", "晕倒", "烫伤", "烧伤", "中毒");
        return emergencyWords.stream().anyMatch(text::contains);
    }

    public boolean isRuleQuestion(String text) {
        if (!StringUtils.hasText(text)) return false;
        List<String> ruleWords = List.of("退号", "退款", "退费", "超时", "几分钟", "几点", "过号", "身份证", "怎么挂号", "爽约", "取号", "报到");
        return ruleWords.stream().anyMatch(text::contains);
    }

    public String answerHospitalRule(String text) {
        StringBuilder sb = new StringBuilder("【本院就诊与挂号规则说明】\n");
        if (text.contains("退号") || text.contains("退费") || text.contains("退款")) {
            sb.append("• 退号时限：已缴费订单需在开诊前自助退号（上午场 ").append(amCancelCutoff)
              .append(" 前，下午场 ").append(pmCancelCutoff).append(" 前），退号后号源立即释放并原路退费；超时请前往门诊收费窗口办理。\n");
        }
        if (text.contains("超时") || text.contains("几分钟") || text.contains("缴费")) {
            sb.append("• 缴费限时：锁号下单后请在 ").append(payTimeoutMinutes)
              .append(" 分钟内完成缴费，超时系统将自动关单并释放号源。\n");
        }
        if (text.contains("爽约")) {
            sb.append("• 爽约限制：同一账号每日退号或超时未支付累计上限为 ").append(dailyCancelLimit).append(" 次。\n");
        }
        if (text.contains("过号") || text.contains("报到") || text.contains("取号")) {
            sb.append("• 取号与过号：缴费成功后在首页点击「取号 / 报到」签到候诊；若不慎过号，可在页面点击「过号重新报到」排入补叫队列。\n");
        }
        if (text.contains("身份证") || text.contains("挂号")) {
            sb.append("• 刷卡与建档：本终端支持 18 位身份证号或手机号登录，可在「建档 / 绑卡」中绑定本人及家人信息后挂号。\n");
        }
        if (sb.toString().equals("【本院就诊与挂号规则说明】\n")) {
            sb.append("• 锁号后 ").append(payTimeoutMinutes).append(" 分钟内缴费；开诊前（上午 ").append(amCancelCutoff)
              .append(" / 下午 ").append(pmCancelCutoff).append("）可自助退号；支持身份证刷卡登录与过号重排报到。");
        }
        return sb.toString().trim();
    }

    public List<ScoredDepartment> matchDepartments(String query) {
        if (cachedDepartments.isEmpty()) {
            reloadDepartments();
        }
        Map<String, Integer> scoreByName = new LinkedHashMap<>();
        Map<String, List<String>> reasonsByName = new LinkedHashMap<>();

        for (Department dept : cachedDepartments) {
            scoreByName.put(dept.getName(), 0);
            reasonsByName.put(dept.getName(), new ArrayList<>());

            // 直接命中科室名或常见症状字段
            if (query.contains(dept.getName())) {
                scoreByName.merge(dept.getName(), 12, Integer::sum);
                reasonsByName.get(dept.getName()).add(dept.getName());
            }
            if (StringUtils.hasText(dept.getCommonSymptoms())) {
                for (String sym : dept.getCommonSymptoms().split("[,，、]")) {
                    String s = sym.trim();
                    if (!s.isEmpty() && query.contains(s)) {
                        scoreByName.merge(dept.getName(), 5, Integer::sum);
                        reasonsByName.get(dept.getName()).add(s);
                    }
                }
            }
        }

        // 临床口语与部位加权打分
        for (Map.Entry<String, Map<String, Integer>> entry : CLINICAL_WEIGHTS.entrySet()) {
            if (query.contains(entry.getKey())) {
                for (Map.Entry<String, Integer> dw : entry.getValue().entrySet()) {
                    if (scoreByName.containsKey(dw.getKey())) {
                        scoreByName.merge(dw.getKey(), dw.getValue(), Integer::sum);
                        reasonsByName.get(dw.getKey()).add(entry.getKey());
                    }
                }
            }
        }

        // 融合本地 BGE-ONNX 深度语义分类概率（最高 +40 分，主导专业语义分诊）
        Map<String, Double> onnxProbs = onnxClassifier.predict(query);
        if (!onnxProbs.isEmpty()) {
            for (Map.Entry<String, Double> pe : onnxProbs.entrySet()) {
                String deptName = pe.getKey();
                double prob = pe.getValue();
                if (scoreByName.containsKey(deptName) && prob >= 0.05) {
                    int bonus = (int) Math.round(prob * 40.0);
                    if (bonus > 0) {
                        scoreByName.merge(deptName, bonus, Integer::sum);
                        if (prob >= 0.25) {
                            reasonsByName.get(deptName).add(String.format("语义匹配(%.0f%%)", prob * 100));
                        }
                    }
                }
            }
        }

        // 低龄儿童优先首诊儿科（排除明确乳牙/换牙/视力/骨折等专科情况）
        boolean hasChildHint = query.matches(".*(宝宝|婴儿|幼儿|小朋友|小孩|[1-9]岁|1[0-3]岁).*");
        boolean excludePediatric = query.contains("乳牙") || query.contains("换牙") || query.contains("视力") || query.contains("近视") || query.contains("骨折") || query.contains("扭伤");
        if (hasChildHint && !excludePediatric && scoreByName.containsKey("儿科")) {
            scoreByName.merge("儿科", 18, Integer::sum);
            reasonsByName.get("儿科").add("儿童首诊儿科");
        }

        List<ScoredDepartment> ranked = new ArrayList<>();
        for (Department dept : cachedDepartments) {
            int score = scoreByName.getOrDefault(dept.getName(), 0);
            if (score > 0) {
                double confidence = Math.min(0.99, score / 15.0);
                ranked.add(new ScoredDepartment(dept, score, reasonsByName.get(dept.getName()), confidence));
            }
        }
        ranked.sort(Comparator.comparingInt(ScoredDepartment::score).reversed());
        return ranked;
    }

    /**
     * 从自定义医疗知识库段落中检索与患者症状最相关的最新知识切片（喂给 1.5B 模型）。
     */
    public List<String> searchCustomKbSnippets(String query, int topK) {
        if (customKbParagraphs.isEmpty() || !StringUtils.hasText(query)) {
            return List.of();
        }
        List<Map.Entry<String, Integer>> scored = new ArrayList<>();
        for (String para : customKbParagraphs) {
            if (!StringUtils.hasText(para)) continue;
            int hits = 0;
            for (int i = 0; i < query.length() - 1; i++) {
                String bigram = query.substring(i, i + 2);
                if (!bigram.isBlank() && para.contains(bigram)) {
                    hits++;
                }
            }
            if (hits > 0) {
                scored.add(Map.entry(para.trim(), hits));
            }
        }
        scored.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        return scored.stream().limit(topK).map(Map.Entry::getKey).toList();
    }

    private static final Map<String, String> MILD_CLARIFY_BY_DEPT = Map.ofEntries(
            Map.entry("骨科", "近期有走路较多、运动或劳累"),
            Map.entry("神经内科", "伴有头晕、睡眠不佳或手脚发麻"),
            Map.entry("心血管内科", "活动后觉得胸闷、心慌或气短"),
            Map.entry("呼吸与危重症医学科", "伴有咳嗽、流鼻涕或嗓子疼"),
            Map.entry("消化内科", "伴有胃胀、反酸、恶心或拉肚子"),
            Map.entry("内分泌科", "近期容易口渴、乏力或血糖偏高"),
            Map.entry("普通外科", "局部能摸到硬块、红肿或按压疼"),
            Map.entry("耳鼻咽喉头颈外科", "伴有鼻塞、耳鸣或嗓子不舒服"),
            Map.entry("眼科", "伴有眼干、眼红或看东西模糊"),
            Map.entry("皮肤科", "皮肤有红疹、发痒或起皮"),
            Map.entry("泌尿外科", "伴有尿频、尿急或排尿不适"),
            Map.entry("中医科", "长期乏力、失眠或想做体质调理"),
            Map.entry("妇科", "伴有经期异常或下腹坠胀"),
            Map.entry("儿科", "属于儿童或婴幼儿不适症状")
    );

    /**
     * 根据候选科室生成温和、贴近日常生活的伴随状况选项（避免专业重病词汇引起恐慌）。
     */
    public List<String> buildClarifyOptions(List<ScoredDepartment> candidates) {
        List<String> options = new ArrayList<>();
        for (ScoredDepartment c : candidates.stream().limit(4).toList()) {
            String deptName = c.department().getName();
            String mild = MILD_CLARIFY_BY_DEPT.get(deptName);
            if (mild != null && !options.contains(mild)) {
                options.add(mild);
            }
        }
        if (options.size() < 3) {
            for (String fallback : List.of("近期有劳累、受凉或运动较多", "局部有按压疼、肿胀或发麻", "伴有发烧、咳嗽或头晕乏力")) {
                if (!options.contains(fallback)) {
                    options.add(fallback);
                }
            }
        }
        return options.stream().limit(4).toList();
    }

    public String explainMedicalRecord(MedicalRecord record, String deptName, String doctorName) {
        String diag = record.getDiagnosis() == null ? "" : record.getDiagnosis();
        String advice = record.getAdvice() == null ? "" : record.getAdvice();

        StringBuilder sb = new StringBuilder();
        sb.append("【通俗医嘱解读】\n");
        sb.append("• 就诊科室与医生：").append(deptName).append(" · ").append(doctorName).append("\n");
        sb.append("• 病情大白话：医生诊断为「").append(diag).append("」。");
        if (diag.contains("支气管炎") || diag.contains("咽") || diag.contains("上呼吸道")) {
            sb.append("这属于常见的呼吸道炎症，通常和受凉或病毒/细菌感染有关，按时吃药、多喝温水大多能顺利恢复。\n");
        } else if (diag.contains("胃") || diag.contains("反流") || diag.contains("肠")) {
            sb.append("这属于消化道黏膜刺激或功能紊乱问题，重点在于“三分治、七分养”，按时吃饭比单纯吃药更关键。\n");
        } else if (diag.contains("腰") || diag.contains("骨") || diag.contains("扭伤")) {
            sb.append("这属于肌肉或骨骼劳损/急性损伤，恢复期最忌讳弯腰提重物和久坐，一定要给组织留出修复时间。\n");
        } else {
            sb.append("请按照医生给出的诊断方向规律用药并注意观察身体变化。\n");
        }
        sb.append("• 医生交代的关键事项：\n").append(advice).append("\n");
        sb.append("• 什么时候必须再来医院：如果出现持续高热不退、症状明显加重、呼吸困难或剧烈疼痛，请立即来院复诊或直接前往急诊楼 1 楼。");
        return sb.toString();
    }

    public record ScoredDepartment(Department department, int score, List<String> matchedKeywords, double modelConfidence) {}
}
