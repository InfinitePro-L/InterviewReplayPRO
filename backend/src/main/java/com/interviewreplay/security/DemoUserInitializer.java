package com.interviewreplay.security;

import com.interviewreplay.config.SecurityProperties;
import com.interviewreplay.entity.AppUser;
import com.interviewreplay.mapper.AppUserMapper;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 启动时确保历史数据归属用户（user_id=1）有对应登录账号：
 * 若 app_user 中没有 id=1 的记录，则创建 demo / demo1234，方便本地演示与历史数据访问。
 */
@Component
public class DemoUserInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoUserInitializer.class);

    private final AppUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final SecurityProperties properties;

    public DemoUserInitializer(
            AppUserMapper userMapper,
            PasswordEncoder passwordEncoder,
            SecurityProperties properties) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.isSeedDemoUser()) {
            return;
        }
        try {
            if (userMapper.selectById(1L) != null) {
                return;
            }
            AppUser demo = new AppUser();
            demo.setId(1L);
            demo.setUsername("demo");
            demo.setPasswordHash(passwordEncoder.encode("demo1234"));
            demo.setNickname("演示账号");
            demo.setCreatedAt(LocalDateTime.now());
            userMapper.insert(demo);
            log.info("Seeded demo user: username=demo (id=1) for legacy data ownership");
        } catch (Exception ex) {
            log.warn("Skip demo user seeding: {}", ex.getMessage());
        }
    }
}
