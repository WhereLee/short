package com.shortlink.infra.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shortlink.domain.entity.UrlBlacklist;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UrlBlacklistMapper extends BaseMapper<UrlBlacklist> {
}
