package com.shortlink.monitor.observation;

import com.shortlink.infra.config.ShortLinkProperties;
import io.micrometer.observation.ObservationRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationRegistryCustomizer;
import org.springframework.stereotype.Component;

/**
 * 注册自定义 Observation 处理器（慢调用检测）。
 */
@Component
@RequiredArgsConstructor
public class ObservationConfig implements ObservationRegistryCustomizer<ObservationRegistry> {

    private final ShortLinkProperties properties;

    @Override
    public void customize(ObservationRegistry registry) {
        registry.observationConfig().observationHandler(new SlowCallObservationHandler(properties));
    }
}
