#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
data-generator.py —— 模拟点击日志数据集生成器

用途：生成 N 条模拟点击访问日志（fake_ip / device / short_code），
用于预置 Redis Stream 或离线分析（配合 DataLoader / redis-cli 灌入 click-stream）。

用法：
    python data-generator.py --count 100000 --output click_logs.csv
    python data-generator.py --count 10000 --output seed_codes.csv --codes-only

依赖：无（纯标准库）。短码按 Base62 规则随机生成。
"""

import argparse
import csv
import random
import string
import sys

BASE62 = string.digits + string.ascii_uppercase + string.ascii_lowercase

# 常见 UA 池（压测时 user_agent 分布更接近真实）
USER_AGENTS = [
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36",
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 Version/17.5 Mobile/15E148 Safari/604.1",
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36",
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Version/17.4 Safari/605.1.15",
    "curl/8.7.1",
]


def random_ip(rng: random.Random) -> str:
    """按加权段生成 IP（内网/公网混合，更贴近压测场景）"""
    if rng.random() < 0.3:
        return f"192.168.{rng.randint(1, 30)}.{rng.randint(2, 254)}"
    if rng.random() < 0.5:
        return f"10.{rng.randint(0, 255)}.{rng.randint(0, 255)}.{rng.randint(1, 254)}"
    return f"{rng.randint(1, 223)}.{rng.randint(0, 255)}.{rng.randint(0, 255)}.{rng.randint(1, 254)}"


def random_short_code(rng: random.Random, length: int = 8) -> str:
    return "".join(rng.choice(BASE62) for _ in range(length))


def generate(count: int, output: str, codes_only: bool, seed: int) -> None:
    rng = random.Random(seed)
    # 热点短码池：80% 流量集中到 20 个短码（模拟真实长尾分布）
    hot_codes = [random_short_code(rng) for _ in range(20)]

    with open(output, "w", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        if codes_only:
            writer.writerow(["short_code"])
            for _ in range(count):
                writer.writerow([random_short_code(rng)])
        else:
            writer.writerow(["fake_ip", "device", "short_code", "click_time"])
            for _ in range(count):
                code = rng.choice(hot_codes) if rng.random() < 0.8 else random_short_code(rng)
                writer.writerow([
                    random_ip(rng),
                    rng.choice(USER_AGENTS),
                    code,
                    "2026-08-16 12:00:00",  # 占位时间，灌入时可替换
                ])
    print(f"generated {count} rows -> {output}")


def main() -> int:
    parser = argparse.ArgumentParser(description="shortlink click log generator")
    parser.add_argument("--count", type=int, default=100_000, help="rows to generate (default 100000)")
    parser.add_argument("--output", default="click_logs.csv", help="output csv path")
    parser.add_argument("--codes-only", action="store_true", help="only generate short codes")
    parser.add_argument("--seed", type=int, default=42, help="random seed for reproducibility")
    args = parser.parse_args()

    if args.count < 1 or args.count > 10_000_000:
        print("--count must be in [1, 10000000]", file=sys.stderr)
        return 1
    generate(args.count, args.output, args.codes_only, args.seed)
    return 0


if __name__ == "__main__":
    sys.exit(main())
