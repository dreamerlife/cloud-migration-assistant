package com.cma.auth.infra;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** app_user 数据访问 */
@Mapper
public interface AppUserMapper extends BaseMapper<AppUserEntity> {}
