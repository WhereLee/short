package com.shortlink.service;

import com.shortlink.service.dto.CreateShortLinkCommand;
import com.shortlink.service.dto.ShortLinkDTO;

/**
 * 写链路：生成短链。
 * <p>Phase 2 实现：URL 校验 -> 幂等查重 -> 雪花 ID + Base62 -> 令牌桶限流 -> MySQL 落库 -> 同步置位布隆过滤器。</p>
 */
public interface ShortLinkService {

    /**
     * 创建短链映射。
     *
     * @param command 创建命令（originUrl 必填）
     * @return 短链信息（含短码与可跳转地址）
     */
    ShortLinkDTO create(CreateShortLinkCommand command);
}
