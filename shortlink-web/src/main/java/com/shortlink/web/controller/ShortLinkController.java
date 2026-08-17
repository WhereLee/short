package com.shortlink.web.controller;

import com.shortlink.common.model.Result;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.infra.security.ApiKeyFilter;
import com.shortlink.service.ShortLinkService;
import com.shortlink.service.dto.CreateShortLinkCommand;
import com.shortlink.service.dto.ShortLinkDTO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 短链管理接口（写链路入口）：生成与逻辑删除。
 * <p>所有操作需通过 {@link ApiKeyFilter} 认证，API Key 从 request attribute 提取。</p>
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class ShortLinkController {

    private final ShortLinkService shortLinkService;

    @PostMapping("/shorten")
    public Result<ShortLinkDTO> create(@Valid @RequestBody CreateShortLinkCommand command,
                                       HttpServletRequest request) {
        Long apiKeyId = extractApiKeyId(request);
        return Result.ok(shortLinkService.create(command, apiKeyId));
    }

    /** 逻辑删除短链（只能删除自己创建的） */
    @DeleteMapping("/{shortCode}")
    public Result<Void> delete(@PathVariable String shortCode, HttpServletRequest request) {
        Long apiKeyId = extractApiKeyId(request);
        shortLinkService.delete(shortCode, apiKeyId);
        return Result.ok();
    }

    /** 从 request attribute 提取已认证的 ApiKey ID */
    private Long extractApiKeyId(HttpServletRequest request) {
        ApiKey apiKey = (ApiKey) request.getAttribute(ApiKeyFilter.ATTR_API_KEY);
        return apiKey != null ? apiKey.getId() : null;
    }
}
