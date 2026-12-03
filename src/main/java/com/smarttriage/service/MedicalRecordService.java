package com.smarttriage.service;

import com.smarttriage.dto.MedicalRecordCreateRequest;
import com.smarttriage.entity.MedicalRecord;

public interface MedicalRecordService {
    MedicalRecord getByOrderId(Long userId, Long orderId);
    MedicalRecord createRecord(MedicalRecordCreateRequest request);
    byte[] exportPdf(Long userId, Long orderId);
}
