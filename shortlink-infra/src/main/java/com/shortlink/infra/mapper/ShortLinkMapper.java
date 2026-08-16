package com.shortlink.infra.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shortlink.domain.entity.ShortLink;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ShortLinkMapper extends BaseMapper<ShortLink> {
}
