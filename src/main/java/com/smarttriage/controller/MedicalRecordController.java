package com.smarttriage.controller;

import com.smarttriage.common.Result;
import com.smarttriage.config.UserContext;
import com.smarttriage.entity.MedicalRecord;
import com.smarttriage.service.MedicalRecordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "电子病历")
@RestController
@RequestMapping("/api/records")
@RequiredArgsConstructor
public class MedicalRecordController {

    private final MedicalRecordService medicalRecordService;

    @Operation(summary = "查看电子病历")
    @GetMapping("/{orderId}")
    public Result<MedicalRecord> detail(@PathVariable Long orderId) {
        return Result.ok(medicalRecordService.getByOrderId(UserContext.getUserId(), orderId));
    }

    @Operation(summary = "导出并下载 PDF 电子病历")
    @GetMapping("/{orderId}/pdf")
    public ResponseEntity<byte[]> exportPdf(@PathVariable Long orderId) {
        byte[] bytes = medicalRecordService.exportPdf(UserContext.getUserId(), orderId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=medical-record-" + orderId + ".pdf")
                .contentType(MediaType.APPLICATION_PDF)
                .body(bytes);
    }
}
