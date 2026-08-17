package com.shortlink.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * URL 域名黑名单实体。
 * <p>写链路安全门禁：命中黑名单域名（含其子域名）的长链拒绝生成短链。
 * 短链是钓鱼链接的天然温床，生产短链服务必有内容安全扫描，此处为本地可落地的域名级实现。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_url_blacklist")
public class UrlBlacklist {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 封禁域名（小写），命中其子域名同样拦截 */
    private String domain;

    /** 封禁原因 */
    private String reason;

    /** 创建时间（由数据库 CURRENT_TIMESTAMP 兜底） */
    private LocalDateTime createTime;
}
