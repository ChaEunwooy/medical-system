package com.smarttriage.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class AppointmentCreateRequest {
    @NotNull(message = "就诊人ID不能为空")
    private Long patientId;
    @NotNull(message = "排班ID不能为空")
    private Long scheduleId;
}
