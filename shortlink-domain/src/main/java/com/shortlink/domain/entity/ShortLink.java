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
 * 短链映射实体。
 * <p>约束：{@code short_code} 唯一索引（防重复生成）；{@code url_hash} 唯一索引（去重模式下的幂等键）。
 * 支持过期时间（{@code expireTime}，NULL=永不过期）与逻辑删除（{@code isDeleted}）。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_short_link")
public class ShortLink {

    /** 雪花算法生成的全局唯一 ID */
    @TableId(type = IdType.INPUT)
    private Long id;

    /** Base62 短码，唯一索引 */
    private String shortCode;

    /** 去重键：去重模式下为 MD5(originUrl)；关闭去重时为 MD5(originUrl + "#" + id)，仅作为占位 */
    private String urlHash;

    /** 原始长链接 */
    private String originUrl;

    /** 过期时间，NULL 表示永不过期 */
    private LocalDateTime expireTime;

    /** 逻辑删除标记：0=正常，1=已删除（布隆过滤器不支持删除，靠 DB 过滤兼容） */
    private Integer isDeleted;

    /** 创建者 API Key ID（关联 t_api_key.id，NULL 表示系统/预置数据创建） */
    private Long apiKeyId;

    /** 创建时间（由数据库 CURRENT_TIMESTAMP 兜底） */
    private LocalDateTime createTime;
}
