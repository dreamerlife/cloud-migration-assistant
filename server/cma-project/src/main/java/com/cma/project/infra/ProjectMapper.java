package com.cma.project.infra;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** project 数据访问；租户条件由 MyBatis-Plus 租户插件自动追加 */
@Mapper
public interface ProjectMapper extends BaseMapper<ProjectEntity> {}
