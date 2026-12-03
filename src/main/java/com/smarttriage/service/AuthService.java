package com.smarttriage.service;

import com.smarttriage.dto.LoginRequest;
import com.smarttriage.dto.RegisterRequest;

import java.util.Map;

public interface AuthService {
    Map<String, Object> login(LoginRequest request);
    Map<String, Object> register(RegisterRequest request);
}
