package com.smarttriage.service;

import com.smarttriage.dto.ScheduleCreateRequest;
import com.smarttriage.entity.Department;
import com.smarttriage.entity.Schedule;

import java.time.LocalDate;
import java.util.List;

public interface ScheduleService {
    List<Department> listDepartments();
    List<Schedule> querySchedules(Long deptId, LocalDate workDate, boolean onlyAvailable);
    Schedule createSchedule(ScheduleCreateRequest request);
    void stopSchedule(Long scheduleId);
    void warmupScheduleQuota(Long scheduleId);
    int reconcileActiveScheduleQuotas();
    void evictScheduleCache();
}
