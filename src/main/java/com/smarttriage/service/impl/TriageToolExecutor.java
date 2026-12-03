package com.smarttriage.service.impl;

import com.smarttriage.entity.Department;
import com.smarttriage.entity.Doctor;
import com.smarttriage.entity.Schedule;
import com.smarttriage.mapper.DepartmentMapper;
import com.smarttriage.mapper.DoctorMapper;
import com.smarttriage.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 导诊小助手院内工具集（供 1.5B 模型按需调用，所有数据均来自真实数据库/知识库）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TriageToolExecutor {

    private final TriageKnowledgeEngine knowledgeEngine;
    private final ScheduleService scheduleService;
    private final DoctorMapper doctorMapper;
    private final DepartmentMapper departmentMapper;
    private final StringRedisTemplate redisTemplate;

    public String executeTool(String toolName, String arg, Long userId) {
        if (!StringUtils.hasText(toolName)) {
            return "未知工具";
        }
        return switch (toolName.trim()) {
            case "search_kb" -> toolSearchKb(arg);
            case "query_schedules" -> toolQuerySchedules(arg);
            case "query_hospital_rules" -> knowledgeEngine.answerHospitalRule(arg == null ? "" : arg);
            case "trigger_emergency" -> toolTriggerEmergency(userId, arg);
            default -> "未找到工具: " + toolName;
        };
    }

    public String toolSearchKb(String query) {
        if (!StringUtils.hasText(query)) {
            return "未提供症状关键词";
        }
        List<TriageKnowledgeEngine.ScoredDepartment> ranked = knowledgeEngine.matchDepartments(query);
        List<String> snippets = knowledgeEngine.searchCustomKbSnippets(query, 3);

        StringBuilder sb = new StringBuilder();
        if (!ranked.isEmpty()) {
            sb.append("知识库匹配候选科室：");
            sb.append(ranked.stream().limit(4)
                    .map(c -> c.department().getName() + "(位置:" + c.department().getLocation()
                            + ", 匹配词:" + String.join("/", c.matchedKeywords()) + ")")
                    .collect(Collectors.joining("；")));
        } else {
            sb.append("知识库暂未命中明显症状词。");
        }
        if (!snippets.isEmpty()) {
            sb.append("\n补充医疗知识切片：").append(String.join(" | ", snippets));
        }
        return sb.toString();
    }

    public String toolQuerySchedules(String deptName) {
        if (!StringUtils.hasText(deptName)) {
            return "请提供具体科室名称";
        }
        Department dept = departmentMapper.selectList(null).stream()
                .filter(d -> d.getName().equals(deptName) || d.getName().contains(deptName))
                .findFirst()
                .orElse(null);
        if (dept == null) {
            return "本院未查询到科室：" + deptName;
        }
        List<Schedule> schedules = scheduleService.querySchedules(dept.getId(), null, true).stream()
                .filter(s -> s.getAvailableQuota() != null && s.getAvailableQuota() > 0
                        && !s.getWorkDate().isBefore(LocalDate.now())
                        && !s.getWorkDate().isAfter(LocalDate.now().plusDays(3)))
                .limit(3)
                .toList();
        if (schedules.isEmpty()) {
            return dept.getName() + "（" + dept.getLocation() + "）近3天暂无余号。";
        }
        Map<Long, Doctor> docMap = doctorMapper.selectBatchIds(
                schedules.stream().map(Schedule::getDoctorId).collect(Collectors.toSet())
        ).stream().collect(Collectors.toMap(Doctor::getId, d -> d));

        StringBuilder sb = new StringBuilder(dept.getName() + "（" + dept.getLocation() + "）近期可挂号排班：");
        for (Schedule s : schedules) {
            Doctor doc = docMap.get(s.getDoctorId());
            if (doc != null) {
                sb.append(doc.getName()).append("(").append(doc.getTitle()).append(") ")
                  .append(s.getWorkDate()).append(" ").append("AM".equals(s.getTimeSlot()) ? "上午" : "下午")
                  .append(" 余号").append(s.getAvailableQuota()).append(" ￥").append(doc.getFee()).append("；");
            }
        }
        return sb.toString();
    }

    public String toolTriggerEmergency(Long userId, String symptom) {
        String alert = String.format("[%s] 终端位置: 门诊1层大厅 ST-01-03 | 用户#%d | 主诉: %s",
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                userId == null ? 0L : userId,
                symptom == null ? "急危重症" : symptom);
        redisTemplate.opsForList().leftPush(TriageAgentServiceImpl.EMERGENCY_ALERT_LIST, alert);
        redisTemplate.opsForList().trim(TriageAgentServiceImpl.EMERGENCY_ALERT_LIST, 0, 49);
        log.warn("触发院内急诊绿色通道预警: {}", alert);
        return "已向急诊分诊台发送预警，请立即指引患者前往【急诊楼 1 楼 · 急诊科】绿色通道就诊。";
    }
}
