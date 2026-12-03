package com.smarttriage.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smarttriage.common.BizException;
import com.smarttriage.common.ErrorCode;
import com.smarttriage.common.util.IdCardCryptoUtil;
import com.smarttriage.common.util.JwtUtil;
import com.smarttriage.dto.LoginRequest;
import com.smarttriage.dto.RegisterRequest;
import com.smarttriage.entity.Patient;
import com.smarttriage.entity.SysUser;
import com.smarttriage.mapper.PatientMapper;
import com.smarttriage.mapper.SysUserMapper;
import com.smarttriage.service.AuthService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final SysUserMapper sysUserMapper;
    private final PatientMapper patientMapper;
    private final JwtUtil jwtUtil;
    private final IdCardCryptoUtil idCardCryptoUtil;
    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    public Map<String, Object> login(LoginRequest request) {
        String account = StringUtils.hasText(request.getAccount())
                ? request.getAccount().trim()
                : (request.getPhone() == null ? "" : request.getPhone().trim());

        if (!StringUtils.hasText(account)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "请输入手机号或身份证号");
        }

        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getPhone, account)
        );
        boolean byIdCard = false;

        // 若未命中手机号，则尝试按就诊人身份证号反查所属账号（兼容加密与明文）
        if (user == null) {
            String encrypted = idCardCryptoUtil.encrypt(account);
            Patient patient = patientMapper.selectOne(
                    new LambdaQueryWrapper<Patient>()
                            .in(Patient::getIdCard, encrypted, account)
                            .last("LIMIT 1")
            );
            if (patient != null) {
                user = sysUserMapper.selectById(patient.getUserId());
                byIdCard = true;
            }
        }

        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "账号或身份证号未注册");
        }

        if (!byIdCard) {
            if (!StringUtils.hasText(request.getPassword())) {
                throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "请输入登录密码");
            }
            String hash = user.getPasswordHash();
            if (hash == null || !verifyPassword(request.getPassword(), hash)) {
                throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "账号或密码错误");
            }
        }

        String token = jwtUtil.generateToken(user.getId(), user.getRole());
        return Map.of("token", token, "userId", user.getId(), "role", user.getRole());
    }

    @Override
    public Map<String, Object> register(RegisterRequest request) {
        Long exists = sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getPhone, request.getPhone())
        );
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该手机号已注册，请直接登录");
        }
        SysUser user = new SysUser();
        user.setPhone(request.getPhone());
        user.setPasswordHash(encodePassword(request.getPassword()));
        user.setRole("PATIENT");
        user.setCreatedAt(LocalDateTime.now());
        sysUserMapper.insert(user);

        String token = jwtUtil.generateToken(user.getId(), user.getRole());
        return Map.of("token", token, "userId", user.getId(), "role", user.getRole());
    }

    private String encodePassword(String rawPassword) {
        byte[] salt = new byte[16];
        secureRandom.nextBytes(salt);
        byte[] derived = pbkdf2(rawPassword, salt);
        return "pbkdf2$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(derived);
    }

    private boolean verifyPassword(String rawPassword, String stored) {
        String[] parts = stored.split("\\$");
        if (parts.length != 3) {
            return false;
        }
        byte[] salt = Base64.getDecoder().decode(parts[1]);
        byte[] expected = Base64.getDecoder().decode(parts[2]);
        byte[] actual = pbkdf2(rawPassword, salt);
        return MessageDigest.isEqual(expected, actual);
    }

    private byte[] pbkdf2(String rawPassword, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, 65536, 256);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return skf.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("密码摘要计算失败", e);
        }
    }
}
