package com.smarttriage.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class MedicalRecordCreateRequest {
    @NotNull(message = "挂号订单ID不能为空")
    private Long orderId;

    @NotBlank(message = "主诉不能为空")
    private String chiefComplaint;

    @NotBlank(message = "临床诊断不能为空")
    private String diagnosis;

    @NotBlank(message = "医嘱建议不能为空")
    private String advice;
}
