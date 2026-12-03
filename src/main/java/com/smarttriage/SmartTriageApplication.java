package com.smarttriage;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 医路通（SmartTriage）应用启动入口。
 */
@SpringBootApplication
@MapperScan("com.smarttriage.mapper")
@EnableScheduling
@EnableAsync
public class SmartTriageApplication {

    public static void main(String[] args) {
        SpringApplication.run(SmartTriageApplication.class, args);
    }
}
