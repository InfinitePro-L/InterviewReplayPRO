-- 7. 应用用户表（JWT 登录与多用户资源隔离）
CREATE TABLE IF NOT EXISTS app_user (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    username        VARCHAR(64)  NOT NULL COMMENT '登录用户名（唯一）',
    password_hash   VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希',
    nickname        VARCHAR(64)  NULL COMMENT '展示昵称',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='应用用户表';
