package com.shortlink.infra.security;

import com.shortlink.domain.entity.ApiKey;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * API Key 认证过滤器：从 {@code X-Api-Key} 请求头提取 key 并验证。
 *
 * <p>豁免路径：
 * <ul>
 *   <li>{@code /{shortCode}} 重定向（短链天然是公开访问）</li>
 *   <li>{@code /actuator/**}（Spring Boot 管理端点，由独立安全策略控制）</li>
 *   <li>{@code /swagger-ui/**} / {@code /v3/api-docs/**}（API 文档）</li>
 *   <li>{@code /ping}（健康探活）</li>
 * </ul></p>
 *
 * <p>验证通过后将 {@link ApiKey} 实体放入 request attribute
 * （{@code request.setAttribute("apiKey", apiKey)}），供下游 Controller/Service 读取配额与归属。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ApiKeyFilter extends OncePerRequestFilter {

    private final ApiKeyService apiKeyService;

    /** request attribute key：认证通过的 ApiKey 实体 */
    public static final String ATTR_API_KEY = "apiKey";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        // 重定向端点公开访问（短链的核心用途）
        if (!uri.startsWith("/api/")) {
            return true;
        }
        // API Key 管理接口本身不校验（创建 key 时还没有 key）
        if (uri.startsWith("/api/v1/admin/keys")) {
            return false;  // 这里需要额外保护（见 AdminApiKeyController）
        }
        // 其他 /api/** 接口都需要认证
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String rawKey = request.getHeader("X-Api-Key");
        ApiKey apiKey = apiKeyService.validate(rawKey);
        if (apiKey == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":40101,\"message\":\"invalid or missing X-Api-Key header\"}");
            return;
        }
        // 注入 request attribute，下游可用 request.getAttribute("apiKey")
        request.setAttribute(ATTR_API_KEY, apiKey);
        filterChain.doFilter(request, response);
    }
}
