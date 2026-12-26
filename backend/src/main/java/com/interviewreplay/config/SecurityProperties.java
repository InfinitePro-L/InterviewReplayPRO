package com.interviewreplay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "interview-replay.security")
public class SecurityProperties {
    /** 是否开启 JWT 鉴权；关闭时所有请求视为系统默认用户 1（本地调试/单测用） */
    private boolean enabled = true;
    /** HS256 签名密钥，生产环境务必通过环境变量覆盖 */
    private String jwtSecret = "interview-replay-dev-secret-change-me-in-production-0123456789";
    /** token 有效期（小时） */
    private long tokenTtlHours = 168;
    /** 启动时是否自动创建演示账号 demo / demo1234（绑定历史数据 user_id=1） */
    private boolean seedDemoUser = true;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getJwtSecret() { return jwtSecret; }
    public void setJwtSecret(String jwtSecret) { this.jwtSecret = jwtSecret; }
    public long getTokenTtlHours() { return tokenTtlHours; }
    public void setTokenTtlHours(long tokenTtlHours) { this.tokenTtlHours = tokenTtlHours; }
    public boolean isSeedDemoUser() { return seedDemoUser; }
    public void setSeedDemoUser(boolean seedDemoUser) { this.seedDemoUser = seedDemoUser; }
}
