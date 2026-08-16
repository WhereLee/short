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
 * <p>约束：{@code short_code} 唯一索引（防重复生成）；{@code origin_url} 查询走普通索引。
 * 业务上短链一旦生成不可变更（删除需走管理端逻辑，本平台暂不提供）。</p>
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

    /** MD5(originUrl)，唯一索引（并发幂等：同一长链只生成一条短链） */
    private String urlHash;

    /** 原始长链接 */
    private String originUrl;

    /** 创建时间（由数据库 CURRENT_TIMESTAMP 兜底） */
    private LocalDateTime createTime;
}
