package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.OrderStatus;
import com.smarttriage.dto.MedicalRecordCreateRequest;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.entity.Department;
import com.smarttriage.entity.Doctor;
import com.smarttriage.entity.MedicalRecord;
import com.smarttriage.entity.Patient;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.mapper.DepartmentMapper;
import com.smarttriage.mapper.DoctorMapper;
import com.smarttriage.mapper.MedicalRecordMapper;
import com.smarttriage.mapper.PatientMapper;
import com.smarttriage.service.MedicalRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class MedicalRecordServiceImpl implements MedicalRecordService {

    private final MedicalRecordMapper medicalRecordMapper;
    private final AppointmentOrderMapper appointmentOrderMapper;
    private final PatientMapper patientMapper;
    private final DoctorMapper doctorMapper;
    private final DepartmentMapper departmentMapper;

    @Override
    public MedicalRecord getByOrderId(Long userId, Long orderId) {
        AppointmentOrder order = appointmentOrderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "关联挂号订单不存在");
        }
        if (!userId.equals(order.getUserId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        MedicalRecord record = medicalRecordMapper.selectOne(
                new LambdaQueryWrapper<MedicalRecord>().eq(MedicalRecord::getOrderId, orderId)
        );
        if (record == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "暂无电子病历记录");
        }
        return record;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MedicalRecord createRecord(MedicalRecordCreateRequest request) {
        AppointmentOrder order = appointmentOrderMapper.selectById(request.getOrderId());
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "关联挂号订单不存在");
        }
        if (order.getStatus() == OrderStatus.COMPLETED.getCode()) {
            MedicalRecord existing = medicalRecordMapper.selectOne(
                    new LambdaQueryWrapper<MedicalRecord>().eq(MedicalRecord::getOrderId, order.getId())
            );
            if (existing != null) {
                return existing;
            }
        }
        if (order.getStatus() != OrderStatus.PAID.getCode()) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID.getCode(), "仅已预约缴费的订单可接诊录入病历");
        }

        MedicalRecord record = new MedicalRecord();
        record.setOrderId(order.getId());
        record.setPatientId(order.getPatientId());
        record.setDoctorId(order.getDoctorId());
        record.setChiefComplaint(request.getChiefComplaint().trim());
        record.setDiagnosis(request.getDiagnosis().trim());
        record.setAdvice(request.getAdvice().trim());
        record.setCreatedAt(LocalDateTime.now());
        medicalRecordMapper.insert(record);

        appointmentOrderMapper.update(null, new LambdaUpdateWrapper<AppointmentOrder>()
                .eq(AppointmentOrder::getId, order.getId())
                .eq(AppointmentOrder::getStatus, OrderStatus.PAID.getCode())
                .set(AppointmentOrder::getStatus, OrderStatus.COMPLETED.getCode()));
        return record;
    }

    @Override
    public byte[] exportPdf(Long userId, Long orderId) {
        MedicalRecord record = getByOrderId(userId, orderId);
        AppointmentOrder order = appointmentOrderMapper.selectById(orderId);
        Patient patient = patientMapper.selectById(record.getPatientId());
        Doctor doctor = doctorMapper.selectById(record.getDoctorId());
        Department dept = order != null ? departmentMapper.selectById(order.getDeptId()) : null;

        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Document doc = new Document();
            PdfWriter.getInstance(doc, out);
            doc.open();

            Font titleFont = resolveChineseFont(18, Font.BOLD);
            Font sectionFont = resolveChineseFont(12, Font.BOLD);
            Font bodyFont = resolveChineseFont(11, Font.NORMAL);

            Paragraph title = new Paragraph("医路通示范医院 · 门诊电子病历", titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            title.setSpacingAfter(14f);
            doc.add(title);

            PdfPTable table = new PdfPTable(4);
            table.setWidthPercentage(100);
            table.setSpacingAfter(14f);
            addCell(table, "姓名", sectionFont, true);
            addCell(table, patient != null ? patient.getName() : "-", bodyFont, false);
            addCell(table, "性别 / 年龄", sectionFont, true);
            String genderAge = patient != null
                    ? (patient.getGender() != null && patient.getGender() == 1 ? "男" : "女") + " / " + patient.getAge() + " 岁"
                    : "-";
            addCell(table, genderAge, bodyFont, false);

            addCell(table, "就诊科室", sectionFont, true);
            addCell(table, dept != null ? dept.getName() : "-", bodyFont, false);
            addCell(table, "接诊医生", sectionFont, true);
            addCell(table, doctor != null ? doctor.getName() + "（" + doctor.getTitle() + "）" : "-", bodyFont, false);

            addCell(table, "就诊日期", sectionFont, true);
            String visitDate = order != null
                    ? order.getWorkDate() + " " + ("AM".equalsIgnoreCase(order.getTimeSlot()) ? "上午" : "下午")
                    : "-";
            addCell(table, visitDate, bodyFont, false);
            addCell(table, "挂号单号", sectionFont, true);
            addCell(table, order != null ? order.getOrderNo() : String.valueOf(record.getOrderId()), bodyFont, false);
            doc.add(table);

            addSection(doc, "【主诉】", record.getChiefComplaint(), sectionFont, bodyFont);
            addSection(doc, "【临床诊断】", record.getDiagnosis(), sectionFont, bodyFont);
            addSection(doc, "【医嘱建议】", record.getAdvice(), sectionFont, bodyFont);

            String printTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            Paragraph footer = new Paragraph("打印时间：" + printTime + "    诊区位置：" + (dept != null ? dept.getLocation() : "-"), bodyFont);
            footer.setSpacingBefore(20f);
            doc.add(footer);

            doc.close();
            return out.toByteArray();
        } catch (Exception e) {
            log.error("PDF 生成失败: orderId={}", orderId, e);
            throw new BizException(ErrorCode.INTERNAL_ERROR.getCode(), "PDF 生成失败");
        }
    }

    private void addCell(PdfPTable table, String text, Font font, boolean header) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setPadding(7f);
        if (header) {
            cell.setBackgroundColor(new Color(240, 245, 250));
        }
        table.addCell(cell);
    }

    private void addSection(Document doc, String heading, String content, Font sectionFont, Font bodyFont) throws Exception {
        Paragraph pHead = new Paragraph(heading, sectionFont);
        pHead.setSpacingBefore(6f);
        pHead.setSpacingAfter(4f);
        doc.add(pHead);

        Paragraph pBody = new Paragraph(content != null ? content : "-", bodyFont);
        pBody.setSpacingAfter(8f);
        doc.add(pBody);
    }

    private Font resolveChineseFont(float size, int style) {
        List<String> candidates = List.of(
                "C:\\Windows\\Fonts\\simhei.ttf",
                "C:\\Windows\\Fonts\\msyh.ttc,0",
                "C:\\Windows\\Fonts\\simsun.ttc,0",
                "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc,0"
        );
        for (String candidate : candidates) {
            String filePart = candidate.contains(",") ? candidate.substring(0, candidate.indexOf(',')) : candidate;
            if (Files.exists(Path.of(filePart))) {
                try {
                    BaseFont bf = BaseFont.createFont(candidate, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                    return new Font(bf, size, style);
                } catch (Exception ignored) {
                }
            }
        }
        return new Font(Font.HELVETICA, size, style);
    }
}
