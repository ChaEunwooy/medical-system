package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.entity.Department;
import com.smarttriage.service.ScheduleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "科室查询")
@RestController
@RequestMapping("/api/departments")
@RequiredArgsConstructor
public class DepartmentController {

    private final ScheduleService scheduleService;

    @Operation(summary = "获取全院科室列表")
    @GetMapping
    public Result<List<Department>> list() {
        return Result.ok(scheduleService.listDepartments());
    }
}
