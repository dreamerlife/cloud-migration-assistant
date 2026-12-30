package com.cma.project.infra;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.UUID;

/** 成员读写；member 表的租户条件由 MyBatis-Plus 租户插件自动追加，app_user 由 SQL 显式带租户条件 */
@Mapper
public interface MemberMapper {

    String SERVICE_ELIGIBLE = "u.password_hash is not null and not u.customer_account"
            + " and (u.admin_level is null or u.admin_level = 'TENANT_ADMIN')";

    @Select("select exists(select 1 from app_user u where u.id = #{userId} and u.tenant_id = #{tenantId}"
            + " and " + SERVICE_ELIGIBLE + ")")
    boolean canServe(@Param("tenantId") UUID tenantId, @Param("userId") UUID userId);

    @Insert("insert into member (project_id, tenant_id, user_id, role)"
            + " values (#{projectId}, #{tenantId}, #{userId}, #{role})")
    int insertMember(@Param("projectId") UUID projectId, @Param("tenantId") UUID tenantId,
                     @Param("userId") UUID userId, @Param("role") String role);

    @Select("select project_id from member where user_id = #{userId}")
    List<UUID> selectProjectIdsByUser(@Param("userId") UUID userId);

    @Select("select m.user_id, m.role, u.email, u.name, u.password_hash, (" + SERVICE_ELIGIBLE + ") as service_eligible"
            + " from member m join app_user u on u.id = m.user_id and u.tenant_id = m.tenant_id"
            + " where m.project_id = #{projectId} order by u.email")
    List<MemberRow> selectMembers(@Param("projectId") UUID projectId);

    @Update("update member set role = #{role} where project_id = #{projectId} and user_id = #{userId}")
    int updateRole(@Param("projectId") UUID projectId, @Param("userId") UUID userId, @Param("role") String role);

    @Delete("delete from member where project_id = #{projectId} and user_id = #{userId}")
    int deleteMember(@Param("projectId") UUID projectId, @Param("userId") UUID userId);

    @Select("select count(*) from member where project_id = #{projectId} and role = #{role}")
    long countByRole(@Param("projectId") UUID projectId, @Param("role") String role);
}
