package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.config.UserContext;
import com.smarttriage.dto.PatientCreateRequest;
import com.smarttriage.entity.Patient;
import com.smarttriage.service.PatientService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "就诊人管理")
@RestController
@RequestMapping("/api/patients")
@RequiredArgsConstructor
public class PatientController {

    private final PatientService patientService;

    @Operation(summary = "查询当前账号下就诊人列表（身份证脱敏）")
    @GetMapping
    public Result<List<Patient>> list() {
        return Result.ok(patientService.listMyPatients(UserContext.getUserId()));
    }

    @Operation(summary = "新增就诊人")
    @PostMapping
    public Result<Patient> create(@Valid @RequestBody PatientCreateRequest request) {
        return Result.ok(patientService.createPatient(UserContext.getUserId(), request));
    }

    @Operation(summary = "修改就诊人信息")
    @PutMapping("/{id}")
    public Result<Patient> update(@PathVariable Long id, @Valid @RequestBody PatientCreateRequest request) {
        return Result.ok(patientService.updatePatient(UserContext.getUserId(), id, request));
    }

    @Operation(summary = "解绑删除就诊人")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        patientService.deletePatient(UserContext.getUserId(), id);
        return Result.ok();
    }
}
