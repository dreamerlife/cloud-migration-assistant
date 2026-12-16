package com.cma.project.infra;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.UUID;

/** 成员角色查询；租户条件由 MyBatis-Plus 租户插件自动追加（T1-02） */
@Mapper
public interface MemberRoleMapper {

    @Select("select role from member where project_id = #{projectId} and user_id = #{userId}")
    List<String> selectRole(@Param("projectId") UUID projectId, @Param("userId") UUID userId);
}
