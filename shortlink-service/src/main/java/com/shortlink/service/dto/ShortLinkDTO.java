package com.shortlink.service.dto;

/**
 * 短链信息（出参 DTO）。
 */
public record ShortLinkDTO(
        String shortCode,
        String originUrl,
        String shortUrl
) {
}
