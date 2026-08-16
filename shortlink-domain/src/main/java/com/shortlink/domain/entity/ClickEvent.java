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
 * 点击事件（异步解耦后由 Stream 消费者批量落库）。
 * <p>幂等保证：{@code click_id}（雪花 ID）唯一索引兜底，消费者重复消费不产生脏数据。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_click_event")
public class ClickEvent {

    /** 雪花算法生成的点击事件 ID，唯一索引（幂等键） */
    @TableId(type = IdType.INPUT)
    private Long clickId;

    /** 被点击的短码 */
    private String shortCode;

    /** 来源 IP */
    private String ip;

    /** User-Agent */
    private String userAgent;

    /** 点击时间（业务时间，非落库时间） */
    private LocalDateTime clickTime;
}
