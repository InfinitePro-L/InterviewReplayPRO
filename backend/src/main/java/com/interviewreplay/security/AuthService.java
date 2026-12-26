package com.interviewreplay.security;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.SecurityProperties;
import com.interviewreplay.entity.AppUser;
import com.interviewreplay.entity.dto.AuthResponse;
import com.interviewreplay.entity.dto.LoginRequest;
import com.interviewreplay.entity.dto.RegisterRequest;
import com.interviewreplay.entity.dto.UserView;
import com.interviewreplay.mapper.AppUserMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.LocalDateTime;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final AppUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SecurityProperties properties;

    public AuthService(
            AppUserMapper userMapper,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SecurityProperties properties) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.properties = properties;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String username = request.username().trim();
        Long count = userMapper.selectCount(
                Wrappers.<AppUser>lambdaQuery().eq(AppUser::getUsername, username));
        if (count != null && count > 0) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "用户名已被占用");
        }
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setNickname(request.nickname() != null && !request.nickname().isBlank()
                ? request.nickname().trim() : username);
        user.setCreatedAt(LocalDateTime.now());
        userMapper.insert(user);
        return toAuthResponse(user);
    }

    public AuthResponse login(LoginRequest request) {
        AppUser user = userMapper.selectOne(Wrappers.<AppUser>lambdaQuery()
                .eq(AppUser::getUsername, request.username().trim()));
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
        }
        return toAuthResponse(user);
    }

    public UserView me(long userId) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return new UserView(user.getId(), user.getUsername(), user.getNickname());
    }

    private AuthResponse toAuthResponse(AppUser user) {
        String token = jwtService.issue(user.getId(), user.getUsername());
        return new AuthResponse(
                token,
                "Bearer",
                jwtService.ttlSeconds(),
                new UserView(user.getId(), user.getUsername(), user.getNickname()));
    }
}
