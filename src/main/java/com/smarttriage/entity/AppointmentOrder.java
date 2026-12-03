package com.smarttriage.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("appointment_order")
public class AppointmentOrder {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long patientId;
    private Long scheduleId;
    private Long deptId;
    private Long doctorId;
    private LocalDate workDate;
    private String timeSlot;
    private BigDecimal fee;
    private Integer queueNo;
    private Integer status;
    private LocalDateTime expireTime;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
}
