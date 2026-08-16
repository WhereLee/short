package com.shortlink.common.util;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * URL 校验工具。
 */
public final class UrlUtils {

    private UrlUtils() {
    }

    /**
     * 校验是否为合法 http/https URL。
     * <ul>
     *   <li>协议白名单：http / https（拒绝 javascript:、file: 等危险协议）</li>
     *   <li>必须带 host</li>
     *   <li>长度上限由调用方校验（本方法只做格式校验）</li>
     * </ul>
     */
    public static boolean isValidHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        if (trimmed.length() > 2048) {
            return false;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) {
                return false;
            }
            String lowerScheme = scheme.toLowerCase();
            if (!lowerScheme.equals("http") && !lowerScheme.equals("https")) {
                return false;
            }
            return uri.getHost() != null && !uri.getHost().isBlank();
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
