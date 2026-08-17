package com.shortlink.web.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.util.UUID;

/**
 * 请求访问日志过滤器：记录每个请求的方法、路径、状态码、耗时。
 *
 * <p>生成或复用 {@code X-Request-ID}（16 位 UUID），注入 MDC 供下游日志自动携带。
 * 排除静态资源与 actuator 健康探活（避免噪声）。</p>
 *
 * <p>慢请求（>1s）输出 WARN 级别日志，便于排查。</p>
 */
@Slf4j
@Component
@Order(-100)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final long SLOW_THRESHOLD_MS = 1000;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.equals("/ping")
                || uri.startsWith("/actuator")
                || uri.endsWith(".ico")
                || uri.startsWith("/swagger-ui")
                || uri.startsWith("/v3/api-docs");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // 生成或复用 request ID
        String requestId = request.getHeader("X-Request-ID");
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
            requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        response.setHeader("X-Request-ID", requestId);
        MDC.put("requestId", requestId);

        long start = System.currentTimeMillis();
        String method = request.getMethod();
        String uri = request.getRequestURI();
        String queryString = request.getQueryString();

        ContentCachingResponseWrapper wrappedResp = new ContentCachingResponseWrapper(response);
        try {
            filterChain.doFilter(request, wrappedResp);
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - start;
            log.error("{} {} elapsed={}ms ERROR: {}", method, fullUri(uri, queryString), elapsed, e.getMessage());
            MDC.clear();
            throw e;
        } finally {
            wrappedResp.copyBodyToResponse();
        }

        long elapsed = System.currentTimeMillis() - start;
        int status = wrappedResp.getStatus();

        if (elapsed > SLOW_THRESHOLD_MS) {
            log.warn("SLOW {} {} status={} elapsed={}ms", method, fullUri(uri, queryString), status, elapsed);
        } else {
            log.info("{} {} status={} elapsed={}ms", method, fullUri(uri, queryString), status, elapsed);
        }

        MDC.clear();
    }

    private String fullUri(String uri, String query) {
        return query != null ? uri + "?" + query : uri;
    }
}
