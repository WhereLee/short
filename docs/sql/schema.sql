-- 短链平台数据库 schema（MySQL 8.0）
-- 说明：
--   t_short_link.url_hash 为 MD5(origin_url)，唯一索引保证"同一长链只生成一条短链"的并发幂等
--   t_short_link.origin_url 前缀索引 191 字符（utf8mb4 下索引长度限制）
--   t_click_event.click_id 主键即幂等键（重复消费靠 INSERT IGNORE 兜底）

CREATE TABLE IF NOT EXISTS t_short_link
(
    id          BIGINT       NOT NULL COMMENT '雪花ID',
    short_code  VARCHAR(16)  NOT NULL COMMENT 'Base62短码',
    url_hash    CHAR(32)     NOT NULL COMMENT 'MD5(originUrl)，幂等键',
    origin_url  VARCHAR(2048) NOT NULL COMMENT '原始链接',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_short_code (short_code),
    UNIQUE KEY uk_url_hash (url_hash)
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
