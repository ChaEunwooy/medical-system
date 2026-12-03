package com.smarttriage.service;

import com.smarttriage.dto.AppointmentCreateRequest;
import com.smarttriage.entity.AppointmentOrder;

import java.util.List;

public interface AppointmentService {
    List<AppointmentOrder> listMyOrders(Long userId);
    AppointmentOrder createAppointment(Long userId, AppointmentCreateRequest request);
    AppointmentOrder payOrder(Long userId, String orderNo);
    AppointmentOrder cancelOrder(Long userId, String orderNo);
    int closeExpiredOrders();
}
