package com.shortlink.infra.config;

import com.shortlink.common.util.SnowflakeIdGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 雪花 ID 生成器 Bean（节点参数来自配置）。
 */
@Configuration
@RequiredArgsConstructor
public class SnowflakeConfig {

    private final ShortLinkProperties properties;

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator() {
        ShortLinkProperties.Snowflake config = properties.getSnowflake();
        return new SnowflakeIdGenerator(config.getDataCenterId(), config.getWorkerId());
    }
}
