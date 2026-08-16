package com.shortlink.web.controller;

import com.shortlink.common.model.Result;
import com.shortlink.service.ShortLinkService;
import com.shortlink.service.dto.CreateShortLinkCommand;
import com.shortlink.service.dto.ShortLinkDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 短链生成接口（写链路入口）。
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class ShortLinkController {

    private final ShortLinkService shortLinkService;

    @PostMapping("/shorten")
    public Result<ShortLinkDTO> create(@Valid @RequestBody CreateShortLinkCommand command) {
        return Result.ok(shortLinkService.create(command));
    }
}
