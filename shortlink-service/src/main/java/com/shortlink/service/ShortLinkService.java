package com.shortlink.service;

import com.shortlink.service.dto.CreateShortLinkCommand;
import com.shortlink.service.dto.ShortLinkDTO;

/**
 * 写链路：生成与管理短链。
 * <p>创建：URL 校验 -> 黑名单门禁 -> 限流 -> 幂等查重 -> 落库 -> 同步置位布隆过滤器。
 * 删除：逻辑删除（布隆过滤器不支持移除，靠 DB 过滤兼容）。</p>
 */
public interface ShortLinkService {

    /**
     * 创建短链映射。
     *
     * @param command  创建命令（originUrl 必填；expireSeconds/customCode 可选）
     * @param apiKeyId 创建者 API Key ID（记录归属 + 按 key 限流）
     * @return 短链信息（含短码与可跳转地址）
     */
    ShortLinkDTO create(CreateShortLinkCommand command, Long apiKeyId);

    /**
     * 逻辑删除短链（删除后重定向返回 404，同时驱逐 L1/L2 缓存）。
     * 只能删除自己创建的短链（按 apiKeyId 校验归属）。
     *
     * @param shortCode 短码
     * @param apiKeyId  当前请求的 API Key ID（用于归属校验）
     */
    void delete(String shortCode, Long apiKeyId);
}
