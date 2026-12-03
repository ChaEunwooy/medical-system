package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.common.annotation.RateLimit;
import com.smarttriage.config.UserContext;
import com.smarttriage.dto.AppointmentCreateRequest;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.service.AppointmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "预约挂号与缴费")
@RestController
@RequestMapping("/api/appointments")
@RequiredArgsConstructor
public class AppointmentController {

    private final AppointmentService appointmentService;

    @Operation(summary = "查询我的挂号订单列表")
    @GetMapping
    public Result<List<AppointmentOrder>> list() {
        return Result.ok(appointmentService.listMyOrders(UserContext.getUserId()));
    }

    @Operation(summary = "提交预约挂号（锁号）")
    @RateLimit(key = "appt", windowSeconds = 10, maxRequests = 5)
    @PostMapping
    public Result<AppointmentOrder> create(@Valid @RequestBody AppointmentCreateRequest request) {
        return Result.ok(appointmentService.createAppointment(UserContext.getUserId(), request));
    }

    @Operation(summary = "模拟支付回调确认")
    @PostMapping("/{orderNo}/pay")
    public Result<AppointmentOrder> pay(@PathVariable String orderNo) {
        return Result.ok(appointmentService.payOrder(UserContext.getUserId(), orderNo));
    }

    @Operation(summary = "患者主动退号")
    @PostMapping("/{orderNo}/cancel")
    public Result<AppointmentOrder> cancel(@PathVariable String orderNo) {
        return Result.ok(appointmentService.cancelOrder(UserContext.getUserId(), orderNo));
    }
}
