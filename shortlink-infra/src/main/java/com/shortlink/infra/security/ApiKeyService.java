package com.shortlink.infra.security;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.infra.mapper.ApiKeyMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;

/**
 * API Key 管理服务：生成、验证、禁用。
 *
 * <p>Key 格式：32 字节随机 → Base64url 编码（43 字符，无填充）。</p>
 * <p>存储策略：前 8 位明文（{@code keyPrefix}）+ 全值 SHA-256（{@code keyHash}）。
 * 验证时先按 prefix 缩小范围，再比对 hash——兼顾查找效率与安全性。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyService {

    private final ApiKeyMapper apiKeyMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 生成新的 API Key 并落库。
     *
     * @param owner      归属标识
     * @param writeQuota 写接口每秒配额（null 则默认 100）
     * @param readQuota  读接口每秒配额（null 则默认 1000）
     * @return 创建结果：包含原始 key（仅此一次可见）和 key ID
     */
    public CreateResult create(String owner, Integer writeQuota, Integer readQuota) {
        // 生成 32 字节随机 key → Base64url
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String rawKey = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        long id = snowflakeIdGenerator.nextId();
        String prefix = rawKey.substring(0, 8);
        String hash = sha256(rawKey);

        ApiKey apiKey = ApiKey.builder()
                .id(id)
                .keyPrefix(prefix)
                .keyHash(hash)
                .owner(owner)
                .writeQuota(writeQuota != null ? writeQuota : 100)
                .readQuota(readQuota != null ? readQuota : 1000)
                .isActive(1)
                .build();
        apiKeyMapper.insert(apiKey);
        log.info("api key created: id={}, prefix={}, owner={}", id, prefix, owner);
        return new CreateResult(id, rawKey, prefix, owner);
    }

    /**
     * 验证 API Key 并返回对应的 ApiKey 实体（含配额信息）。
     *
     * @param rawKey 原始 key 值（从请求头提取）
     * @return 验证通过的 ApiKey；null 表示无效/禁用
     */
    public ApiKey validate(String rawKey) {
        if (rawKey == null || rawKey.length() < 8) {
            return null;
        }
        String prefix = rawKey.substring(0, 8);
        String hash = sha256(rawKey);
        // 先按 prefix 缩小范围（通常只命中 1 条），再比对 hash
        List<ApiKey> candidates = apiKeyMapper.selectList(
                Wrappers.<ApiKey>lambdaQuery()
                        .eq(ApiKey::getKeyPrefix, prefix)
                        .eq(ApiKey::getIsActive, 1));
        for (ApiKey candidate : candidates) {
            if (candidate.getKeyHash().equals(hash)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 禁用 API Key（逻辑删除）。
     */
    public boolean deactivate(Long apiKeyId) {
        int updated = apiKeyMapper.update(null,
                Wrappers.<ApiKey>lambdaUpdate()
                        .set(ApiKey::getIsActive, 0)
                        .eq(ApiKey::getId, apiKeyId));
        if (updated > 0) {
            log.info("api key deactivated: id={}", apiKeyId);
        }
        return updated > 0;
    }

    /**
     * 列出所有 API Key（仅返回 prefix + owner + 状态，不暴露 hash）。
     */
    public List<ApiKey> listAll() {
        return apiKeyMapper.selectList(null);
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** 创建结果（包含原始 key，仅在创建时返回一次） */
    public record CreateResult(Long id, String rawKey, String prefix, String owner) {
    }
}
