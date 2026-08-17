package com.shortlink.infra.security;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.infra.mapper.ApiKeyMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * ApiKeyService 单元测试（mock Mapper 与 ID 生成器）。
 *
 * <p>覆盖创建、验证（成功 / 失败 / 禁用 / 短 key）、禁用与列表。</p>
 */
@ExtendWith(MockitoExtension.class)
class ApiKeyServiceTest {

    @Mock ApiKeyMapper apiKeyMapper;
    @Mock SnowflakeIdGenerator snowflakeIdGenerator;

    ApiKeyService service;

    @BeforeAll
    static void initTableInfo() {
        // MyBatis-Plus lambda wrapper 需要表元数据缓存，纯 UT 无 Spring 上下文需手动初始化
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ApiKey.class);
    }

    @BeforeEach
    void setUp() {
        service = new ApiKeyService(apiKeyMapper, snowflakeIdGenerator);
    }

    // ──────────── create ────────────

    @Test
    @DisplayName("create - 生成 API Key 并落库，返回原始 key")
    void create_success() {
        when(snowflakeIdGenerator.nextId()).thenReturn(100L);
        when(apiKeyMapper.insert(any(ApiKey.class))).thenReturn(1);

        ApiKeyService.CreateResult result = service.create("test-owner", 50, 500);

        assertThat(result.id()).isEqualTo(100L);
        assertThat(result.owner()).isEqualTo("test-owner");
        assertThat(result.rawKey()).isNotBlank();
        assertThat(result.rawKey().length()).isGreaterThanOrEqualTo(40); // Base64url(32 bytes) ≈ 43 chars
        assertThat(result.prefix()).isEqualTo(result.rawKey().substring(0, 8));

        // 验证落库实体
        ArgumentCaptor<ApiKey> captor = ArgumentCaptor.forClass(ApiKey.class);
        verify(apiKeyMapper).insert(captor.capture());
        ApiKey saved = captor.getValue();
        assertThat(saved.getId()).isEqualTo(100L);
        assertThat(saved.getKeyPrefix()).isEqualTo(result.prefix());
        assertThat(saved.getKeyHash()).isEqualTo(sha256(result.rawKey()));
        assertThat(saved.getOwner()).isEqualTo("test-owner");
        assertThat(saved.getWriteQuota()).isEqualTo(50);
        assertThat(saved.getReadQuota()).isEqualTo(500);
        assertThat(saved.getIsActive()).isEqualTo(1);
    }

    @Test
    @DisplayName("create - 配额为 null 时使用默认值")
    void create_defaultQuotas() {
        when(snowflakeIdGenerator.nextId()).thenReturn(200L);
        when(apiKeyMapper.insert(any(ApiKey.class))).thenReturn(1);

        service.create("default-owner", null, null);

        ArgumentCaptor<ApiKey> captor = ArgumentCaptor.forClass(ApiKey.class);
        verify(apiKeyMapper).insert(captor.capture());
        ApiKey saved = captor.getValue();
        assertThat(saved.getWriteQuota()).isEqualTo(100);
        assertThat(saved.getReadQuota()).isEqualTo(1000);
    }

    // ──────────── validate ────────────

    @Test
    @DisplayName("validate - 有效 key 返回 ApiKey 实体")
    void validate_success() {
        String rawKey = "abcdefghijkLMNOPQRSTUVWXYZ0123456789ABCDEF"; // 模拟 43 位 key
        String prefix = rawKey.substring(0, 8);
        String hash = sha256(rawKey);

        ApiKey apiKey = ApiKey.builder()
                .id(1L).keyPrefix(prefix).keyHash(hash)
                .owner("test").writeQuota(100).readQuota(1000).isActive(1).build();
        when(apiKeyMapper.selectList(any())).thenReturn(List.of(apiKey));

        ApiKey result = service.validate(rawKey);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getOwner()).isEqualTo("test");
    }

    @Test
    @DisplayName("validate - hash 不匹配返回 null")
    void validate_hashMismatch_returnsNull() {
        String rawKey = "abcdefghijkLMNOPQRSTUVWXYZ0123456789ABCDEF";
        String prefix = rawKey.substring(0, 8);

        ApiKey apiKey = ApiKey.builder()
                .id(1L).keyPrefix(prefix).keyHash("wrong-hash")
                .isActive(1).build();
        when(apiKeyMapper.selectList(any())).thenReturn(List.of(apiKey));

        ApiKey result = service.validate(rawKey);

        assertThat(result).isNull();
    }

    @Test
    @DisplayName("validate - 无候选记录返回 null")
    void validate_noCandidates_returnsNull() {
        when(apiKeyMapper.selectList(any())).thenReturn(Collections.emptyList());

        ApiKey result = service.validate("abcdefghijkLMNOPQRSTUVWXYZ0123456789ABCDEF");

        assertThat(result).isNull();
    }

    @Test
    @DisplayName("validate - key 过短（< 8 位）返回 null")
    void validate_tooShort_returnsNull() {
        ApiKey result = service.validate("short");

        assertThat(result).isNull();
        // key 过短不应查询数据库
        verifyNoInteractions(apiKeyMapper);
    }

    @Test
    @DisplayName("validate - key 为 null 返回 null")
    void validate_null_returnsNull() {
        ApiKey result = service.validate(null);

        assertThat(result).isNull();
        verifyNoInteractions(apiKeyMapper);
    }

    // ──────────── deactivate ────────────

    @Test
    @DisplayName("deactivate - 成功禁用返回 true")
    void deactivate_success() {
        when(apiKeyMapper.update(any(), any())).thenReturn(1);

        boolean result = service.deactivate(1L);

        assertThat(result).isTrue();
        verify(apiKeyMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("deactivate - 不存在的 ID 返回 false")
    void deactivate_notFound() {
        when(apiKeyMapper.update(any(), any())).thenReturn(0);

        boolean result = service.deactivate(999L);

        assertThat(result).isFalse();
    }

    // ──────────── listAll ────────────

    @Test
    @DisplayName("listAll - 返回所有 API Key 列表")
    void listAll_returnsAll() {
        List<ApiKey> keys = List.of(
                ApiKey.builder().id(1L).keyPrefix("prefix1").owner("a").build(),
                ApiKey.builder().id(2L).keyPrefix("prefix2").owner("b").build()
        );
        when(apiKeyMapper.selectList(null)).thenReturn(keys);

        List<ApiKey> result = service.listAll();

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getOwner()).isEqualTo("a");
        assertThat(result.get(1).getOwner()).isEqualTo("b");
    }

    // ──────────── 辅助方法 ────────────

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
