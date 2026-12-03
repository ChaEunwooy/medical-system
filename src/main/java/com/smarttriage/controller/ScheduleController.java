package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.entity.Doctor;
import com.smarttriage.entity.Schedule;
import com.smarttriage.mapper.DoctorMapper;
import com.smarttriage.service.ScheduleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@Tag(name = "排班查询")
@RestController
@RequestMapping("/api/schedules")
@RequiredArgsConstructor
public class ScheduleController {

    private final ScheduleService scheduleService;
    private final DoctorMapper doctorMapper;

    @Operation(summary = "查询在职医生列表")
    @GetMapping("/doctors")
    public Result<List<Doctor>> listDoctors() {
        return Result.ok(doctorMapper.selectList(null));
    }

    @Operation(summary = "按科室与日期查询医生排班")
    @GetMapping
    public Result<List<Schedule>> query(
            @RequestParam(required = false) Long deptId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate workDate,
            @RequestParam(defaultValue = "false") boolean onlyAvailable) {
        return Result.ok(scheduleService.querySchedules(deptId, workDate, onlyAvailable));
    }
}
