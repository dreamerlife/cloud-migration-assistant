package com.cma.project.infra;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.UUID;

/** 成员写入与项目标识查询；租户条件由 MyBatis-Plus 租户插件自动追加 */
@Mapper
public interface MemberMapper {

    @Insert("insert into member (project_id, tenant_id, user_id, role)"
            + " values (#{projectId}, #{tenantId}, #{userId}, #{role})")
    int insertMember(@Param("projectId") UUID projectId, @Param("tenantId") UUID tenantId,
                     @Param("userId") UUID userId, @Param("role") String role);

    @Select("select project_id from member where user_id = #{userId}")
    List<UUID> selectProjectIdsByUser(@Param("userId") UUID userId);
}
