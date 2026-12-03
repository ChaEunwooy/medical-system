package com.smarttriage.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class TriageChatRequest {
    private String sessionId;
    @NotBlank(message = "请输入您的症状或问题")
    private String message;
}
