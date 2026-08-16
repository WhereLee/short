package com.shortlink;

import com.shortlink.infra.config.ShortLinkProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 短链平台启动类（模块化单体，唯一部署入口）。
 *
 * <p>启动后控制台输出本地访问入口与压测提示，便于开发调试。</p>
 */
@SpringBootApplication(scanBasePackages = "com.shortlink")
@EnableConfigurationProperties(ShortLinkProperties.class)
@EnableScheduling
public class ShortLinkApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShortLinkApplication.class, args);
    }
}
