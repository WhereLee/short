package com.shortlink.infra.security;

import com.shortlink.domain.entity.UrlBlacklist;
import com.shortlink.infra.mapper.UrlBlacklistMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * URL 域名黑名单服务（写链路安全门禁）。
 *
 * <p>黑名单规模小（百~千级域名），启动时全量载入内存 Set，判定的时间复杂度 O(黑名单数)，
 * 无 Redis/DB RTT，不拖慢写链路。变更黑名单后调用 {@link #reload()} 热加载。</p>
 *
 * <p>匹配规则：精确命中 + 子域名命中（{@code a.evil.com} 命中 {@code evil.com}），
 * 防止封禁主域后被换子域绕过。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UrlBlacklistService {

    private final UrlBlacklistMapper urlBlacklistMapper;

    /** 小写域名集合，volatile 支持 reload 原子替换 */
    private volatile Set<String> blacklist = Set.of();

    @PostConstruct
    public void init() {
        reload();
    }

    /** 从 DB 全量重载黑名单（启动时与变更后调用） */
    public void reload() {
        List<UrlBlacklist> list = urlBlacklistMapper.selectList(null);
        blacklist = list.stream()
                .map(UrlBlacklist::getDomain)
                .filter(d -> d != null && !d.isBlank())
                .map(String::toLowerCase)
                .collect(Collectors.toUnmodifiableSet());
        log.info("url blacklist loaded: {} domains", blacklist.size());
    }

    /**
     * 判定 host 是否被封禁（精确命中或其父域被封禁）。
     *
     * @param host 小写域名（{@code UrlUtils.extractHost} 输出）
     * @return true=命中黑名单，应拒绝创建
     */
    public boolean isBlocked(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.toLowerCase();
        for (String domain : blacklist) {
            if (h.equals(domain) || h.endsWith("." + domain)) {
                return true;
            }
        }
        return false;
    }

    /** 当前黑名单规模（观测/调试用） */
    public int size() {
        return blacklist.size();
    }
}
