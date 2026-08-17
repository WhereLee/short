-- 短链平台数据库 schema（MySQL 8.0）
-- 说明：
--   t_short_link.url_hash 唯一索引：去重模式下为 MD5(origin_url)，保证"同一长链只生成一条短链"的并发幂等；
--     关闭去重（shortlink.dedup-by-url=false）时写入 MD5(url + '#' + id) 仅占位
--   t_short_link.expire_time 为 NULL 表示永不过期；is_deleted 为逻辑删除标记
--   t_short_link.api_key_id 记录创建者（关联 t_api_key），用于删除权限校验和按 key 统计
--   t_click_event.click_id 主键即幂等键（重复消费靠 INSERT IGNORE 兜底）
--   存量库升级（已建表的环境执行）：
--     ALTER TABLE t_short_link
--         ADD COLUMN expire_time DATETIME NULL COMMENT '过期时间（NULL=永不过期）' AFTER origin_url,
--         ADD COLUMN is_deleted  TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除：0=正常 1=已删除' AFTER expire_time,
--         ADD COLUMN api_key_id  BIGINT NULL COMMENT '创建者 API Key ID' AFTER is_deleted;

-- API Key 表（认证与配额管理）
-- key_prefix：前 8 位明文，用于快速定位（避免全表扫描 hash）
-- key_hash：全值 SHA-256，认证时比对（数据库泄露不暴露原始 key）
CREATE TABLE IF NOT EXISTS t_api_key
(
    id            BIGINT       NOT NULL COMMENT '雪花ID',
    key_prefix    CHAR(8)      NOT NULL COMMENT 'Key 前 8 位（快速查找用）',
    key_hash      CHAR(64)     NOT NULL COMMENT 'Key 全值 SHA-256',
    owner         VARCHAR(128) NOT NULL COMMENT '归属标识（人名/团队/应用）',
    write_quota   INT          NOT NULL DEFAULT 100 COMMENT '写接口每秒配额',
    read_quota    INT          NOT NULL DEFAULT 1000 COMMENT '读接口每秒配额（统计接口共用）',
    is_active     TINYINT      NOT NULL DEFAULT 1 COMMENT '是否启用：1=启用 0=禁用',
    create_time   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_key_hash (key_hash),
    KEY idx_key_prefix (key_prefix)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='API Key 认证与配额表';

CREATE TABLE IF NOT EXISTS t_short_link
(
    id          BIGINT       NOT NULL COMMENT '雪花ID',
    short_code  VARCHAR(16)  NOT NULL COMMENT 'Base62短码或自定义短码',
    url_hash    CHAR(32)     NOT NULL COMMENT '去重键（见文件头说明）',
    origin_url  VARCHAR(2048) NOT NULL COMMENT '原始链接',
    expire_time DATETIME     NULL COMMENT '过期时间（NULL=永不过期）',
    is_deleted  TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0=正常 1=已删除',
    api_key_id  BIGINT       NULL COMMENT '创建者 API Key ID（关联 t_api_key.id）',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_short_code (short_code),
    UNIQUE KEY uk_url_hash (url_hash),
    KEY idx_api_key_id (api_key_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='短链映射表';

CREATE TABLE IF NOT EXISTS t_click_event
(
    click_id   BIGINT      NOT NULL COMMENT '点击事件ID（雪花，幂等键）',
    short_code VARCHAR(16) NOT NULL COMMENT '被点击短码',
    ip         VARCHAR(64)  DEFAULT NULL COMMENT '来源IP',
    user_agent VARCHAR(512) DEFAULT NULL COMMENT 'User-Agent',
    click_time DATETIME    NOT NULL COMMENT '点击时间',
    PRIMARY KEY (click_id),
    KEY idx_short_code (short_code),
    KEY idx_click_time (click_time)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='点击事件表';

-- 域名黑名单（写链路安全门禁；命中域名含其子域名均拒绝创建）
CREATE TABLE IF NOT EXISTS t_url_blacklist
(
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    domain      VARCHAR(255) NOT NULL COMMENT '封禁域名（小写）',
    reason      VARCHAR(255) DEFAULT NULL COMMENT '封禁原因',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_domain (domain)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='URL域名黑名单';

-- 示例黑名单（演示/验证用，生产环境由风控系统维护）
INSERT IGNORE INTO t_url_blacklist (domain, reason) VALUES ('malicious.example.com', '示例：钓鱼站点（演示用）'),
                                                             ('spam.example.net', '示例：垃圾推广站点（演示用）');
