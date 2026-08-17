package com.shortlink.web.controller;

import com.shortlink.common.model.Result;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.infra.security.ApiKeyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * API Key 管理接口（管理员操作）。
 * <p>创建 key 时返回原始值（仅此一次），后续查询只返回 prefix + 状态。</p>
 */
@RestController
@RequestMapping("/api/v1/admin/keys")
@RequiredArgsConstructor
public class AdminApiKeyController {

    private final ApiKeyService apiKeyService;

    public record CreateRequest(
            @NotBlank(message = "owner 不能为空") String owner,
            Integer writeQuota,
            Integer readQuota) {
    }

    /** 创建 API Key：返回原始 key（仅此一次可见） */
    @PostMapping
    public Result<CreateResponse> create(@Valid @RequestBody CreateRequest request) {
        ApiKeyService.CreateResult result = apiKeyService.create(
                request.owner(), request.writeQuota(), request.readQuota());
        return Result.ok(new CreateResponse(
                result.id(), result.rawKey(), result.prefix(), result.owner()));
    }

    /** 禁用 API Key */
    @DeleteMapping("/{apiKeyId}")
    public Result<Void> deactivate(@PathVariable Long apiKeyId) {
        boolean success = apiKeyService.deactivate(apiKeyId);
        if (!success) {
            return Result.fail(40404, "api key not found");
        }
        return Result.ok();
    }

    /** 列出所有 API Key（仅 prefix + owner + 状态，不暴露 hash） */
    @GetMapping
    public Result<List<KeyInfo>> list() {
        List<KeyInfo> keys = apiKeyService.listAll().stream()
                .map(k -> new KeyInfo(k.getId(), k.getKeyPrefix(), k.getOwner(),
                        k.getWriteQuota(), k.getReadQuota(),
                        k.getIsActive() == 1, k.getCreateTime().toString()))
                .toList();
        return Result.ok(keys);
    }

    public record CreateResponse(Long id, String key, String prefix, String owner) {
    }

    public record KeyInfo(Long id, String prefix, String owner,
                          int writeQuota, int readQuota,
                          boolean active, String createTime) {
    }
}
