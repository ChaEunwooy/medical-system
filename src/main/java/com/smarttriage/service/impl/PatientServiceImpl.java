package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.OrderStatus;
import com.smarttriage.common.util.IdCardCryptoUtil;
import com.smarttriage.dto.PatientCreateRequest;
import com.smarttriage.entity.AppointmentOrder;
import com.smarttriage.entity.Patient;
import com.smarttriage.mapper.AppointmentOrderMapper;
import com.smarttriage.mapper.PatientMapper;
import com.smarttriage.service.PatientService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PatientServiceImpl implements PatientService {

    private final PatientMapper patientMapper;
    private final AppointmentOrderMapper orderMapper;
    private final IdCardCryptoUtil idCardCryptoUtil;

    @Override
    public List<Patient> listMyPatients(Long userId) {
        List<Patient> list = patientMapper.selectList(
                new LambdaQueryWrapper<Patient>().eq(Patient::getUserId, userId)
        );
        list.forEach(p -> p.setIdCard(maskIdCard(idCardCryptoUtil.decrypt(p.getIdCard()))));
        return list;
    }

    @Override
    public Patient createPatient(Long userId, PatientCreateRequest request) {
        String rawIdCard = request.getIdCard().trim();
        String encryptedIdCard = idCardCryptoUtil.encrypt(rawIdCard);
        Long exists = patientMapper.selectCount(
                new LambdaQueryWrapper<Patient>()
                        .eq(Patient::getUserId, userId)
                        .in(Patient::getIdCard, encryptedIdCard, rawIdCard)
        );
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该身份证号已绑定，请勿重复建档");
        }
        Patient patient = new Patient();
        patient.setUserId(userId);
        patient.setName(request.getName().trim());
        patient.setIdCard(encryptedIdCard);
        patient.setGender(request.getGender());
        patient.setAge(request.getAge());
        patient.setRelation(request.getRelation());
        patient.setCreatedAt(LocalDateTime.now());
        patientMapper.insert(patient);
        patient.setIdCard(maskIdCard(rawIdCard));
        return patient;
    }

    @Override
    public Patient updatePatient(Long userId, Long patientId, PatientCreateRequest request) {
        Patient patient = patientMapper.selectById(patientId);
        if (patient == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "就诊人不存在");
        }
        if (!userId.equals(patient.getUserId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        String rawIdCard = request.getIdCard().trim();
        String encryptedIdCard = idCardCryptoUtil.encrypt(rawIdCard);
        Long dup = patientMapper.selectCount(
                new LambdaQueryWrapper<Patient>()
                        .eq(Patient::getUserId, userId)
                        .in(Patient::getIdCard, encryptedIdCard, rawIdCard)
                        .ne(Patient::getId, patientId)
        );
        if (dup != null && dup > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该身份证号已被其他就诊人绑定");
        }
        patient.setName(request.getName().trim());
        patient.setIdCard(encryptedIdCard);
        patient.setGender(request.getGender());
        patient.setAge(request.getAge());
        patient.setRelation(request.getRelation());
        patientMapper.updateById(patient);
        patient.setIdCard(maskIdCard(rawIdCard));
        return patient;
    }

    @Override
    public void deletePatient(Long userId, Long patientId) {
        Patient patient = patientMapper.selectById(patientId);
        if (patient == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "就诊人不存在");
        }
        if (!userId.equals(patient.getUserId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        Long activeOrders = orderMapper.selectCount(
                new LambdaQueryWrapper<AppointmentOrder>()
                        .eq(AppointmentOrder::getPatientId, patientId)
                        .in(AppointmentOrder::getStatus, OrderStatus.PENDING_PAY.getCode(), OrderStatus.PAID.getCode())
        );
        if (activeOrders != null && activeOrders > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该就诊人仍有未完成的挂号订单，请先缴费或退号后再解绑");
        }
        patientMapper.deleteById(patientId);
    }

    private String maskIdCard(String idCard) {
        if (!StringUtils.hasText(idCard) || idCard.length() < 8) {
            return idCard;
        }
        return idCard.substring(0, 4) + "**********" + idCard.substring(idCard.length() - 4);
    }
}
