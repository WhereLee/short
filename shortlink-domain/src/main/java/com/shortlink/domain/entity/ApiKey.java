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
 * API Key 实体（认证与配额管理）。
 * <p>key 值存储策略：前 8 位明文（{@code keyPrefix}）用于快速定位 +
 * 全值 SHA-256（{@code keyHash}）用于认证比对。
 * 数据库泄露时攻击者只能拿到 hash，无法还原原始 key。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_api_key")
public class ApiKey {

    /** 雪花 ID */
    @TableId(type = IdType.INPUT)
    private Long id;

    /** Key 前 8 位（快速查找用，不用于认证） */
    private String keyPrefix;

    /** Key 全值 SHA-256（认证时比对） */
    private String keyHash;

    /** 归属标识（人名/团队/应用名） */
    private String owner;

    /** 写接口每秒配额 */
    private Integer writeQuota;

    /** 读接口每秒配额（统计接口共用） */
    private Integer readQuota;

    /** 是否启用：1=启用 0=禁用 */
    private Integer isActive;

    /** 创建时间 */
    private LocalDateTime createTime;
}
