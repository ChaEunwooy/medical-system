package com.smarttriage.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.time.LocalDate;

@Data
public class ScheduleCreateRequest {
    @NotNull(message = "医生ID不能为空")
    private Long doctorId;

    @NotNull(message = "出诊日期不能为空")
    private LocalDate workDate;

    @NotBlank(message = "出诊时段不能为空")
    @Pattern(regexp = "^(AM|PM)$", message = "时段仅支持 AM 或 PM")
    private String timeSlot;

    @NotNull(message = "总号源不能为空")
    @Min(value = 1, message = "总号源至少为1")
    private Integer totalQuota;
}
