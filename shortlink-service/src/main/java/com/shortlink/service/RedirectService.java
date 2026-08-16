package com.shortlink.service;

import com.shortlink.domain.entity.ShortLink;

/**
 * 读链路：短码解析与重定向。
 * <p>Phase 3 实现：布隆过滤器防穿透 -> Caffeine L1 -> Redis L2 -> MySQL L3 -> 302 重定向 + 点击事件异步入 Stream。</p>
 */
public interface RedirectService {

    /**
     * 解析短码对应的原始链接。三级缓存依次查询，全部未命中返回 {@code null}。
     *
     * @param shortCode Base62 短码
     * @return 原始链接；短码不存在时返回 {@code null}
     */
    String resolve(String shortCode);

    /**
     * 记录一次点击（重定向成功后调用，异步发送至 Redis Stream，不阻塞主线程）。
     *
     * @param shortCode 短码
     * @param ip        来源 IP
     * @param userAgent User-Agent
     */
    void recordClick(String shortCode, String ip, String userAgent);

    /**
     * 直接查询 DB（预置数据与调试用，不经过缓存）。
     */
    ShortLink findInDb(String shortCode);
}
