package com.smarttriage.dto;

import lombok.Data;

@Data
public class LoginRequest {
    /** 兼容手机号或身份证号 */
    private String account;
    private String phone;
    private String password;
}
