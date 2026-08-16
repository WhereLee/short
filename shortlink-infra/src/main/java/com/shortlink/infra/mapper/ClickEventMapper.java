package com.shortlink.infra.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shortlink.domain.entity.ClickEvent;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ClickEventMapper extends BaseMapper<ClickEvent> {

    /**
     * 批量插入（INSERT IGNORE）：click_id 主键冲突时静默跳过。
     * 消费幂等的最终兜底——重复消费同一批消息不会产生脏数据。
     */
    @Insert("<script>" +
            "INSERT IGNORE INTO t_click_event (click_id, short_code, ip, user_agent, click_time) VALUES " +
            "<foreach collection='list' item='e' separator=','>" +
            "(#{e.clickId}, #{e.shortCode}, #{e.ip}, #{e.userAgent}, #{e.clickTime})" +
            "</foreach>" +
            "</script>")
    int insertIgnoreBatch(@Param("list") List<ClickEvent> events);
}
