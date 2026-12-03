package com.smarttriage.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDate;

@Data
@TableName("schedule")
public class Schedule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long doctorId;
    private Long deptId;
    private LocalDate workDate;
    private String timeSlot;
    private Integer totalQuota;
    private Integer availableQuota;
    @Version
    private Integer version;
    private Integer status;
}
