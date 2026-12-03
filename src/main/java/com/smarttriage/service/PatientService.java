package com.smarttriage.service;

import com.smarttriage.dto.PatientCreateRequest;
import com.smarttriage.entity.Patient;

import java.util.List;

public interface PatientService {
    List<Patient> listMyPatients(Long userId);
    Patient createPatient(Long userId, PatientCreateRequest request);
    Patient updatePatient(Long userId, Long patientId, PatientCreateRequest request);
    void deletePatient(Long userId, Long patientId);
}
