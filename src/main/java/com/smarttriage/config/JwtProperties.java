package com.smarttriage.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * JWT 配置属性。
 */
@Data
@Component
@ConfigurationProperties(prefix = "smart-triage.jwt")
public class JwtProperties {

    private String secret;
    private long expireSeconds = 86400;
}
