package com.shortlink.web.controller;

import com.shortlink.common.model.Result;
import com.shortlink.monitor.jfr.JfrService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

/**
 * 性能取证接口（压测时使用）：
 * <ol>
 *   <li>{@code POST /perf/dump/start?duration=30} 开始 JFR 录制</li>
 *   <li>压测复现热点</li>
 *   <li>{@code POST /perf/dump/stop} 停止并返回 .jfr 文件路径（JMC 分析 / 转火焰图）</li>
 * </ol>
 */
@RestController
@RequestMapping("/perf")
@RequiredArgsConstructor
public class PerfDumpController {

    private static final String JFR_DIR = "D:/tools/jfr";

    private final JfrService jfrService;

    @PostMapping("/dump/start")
    public Result<Map<String, Object>> start(@RequestParam(defaultValue = "30") long duration) throws IOException {
        long safeDuration = Math.min(Math.max(duration, 5), 600);
        String path = jfrService.start(safeDuration, JFR_DIR);
        return Result.ok(Map.of("recording", true, "durationSeconds", safeDuration, "jfrPath", path));
    }

    @PostMapping("/dump/stop")
    public Result<Map<String, Object>> stop() {
        String path = jfrService.stop();
        return Result.ok(Map.of("recording", false, "jfrPath", path));
    }
}
