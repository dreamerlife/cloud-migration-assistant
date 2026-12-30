package com.cma.project.infra;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.UUID;

/** 受邀账号读写（app_user 不在租户插件拦截范围内，SQL 显式带租户条件） */
@Mapper
public interface InvitedAccountMapper {

    @Select("select id, email, name, password_hash from app_user"
            + " where tenant_id = #{tenantId} and email = #{email}")
    List<AccountRow> selectByEmail(@Param("tenantId") UUID tenantId, @Param("email") String email);

    @Insert("insert into app_user (id, tenant_id, email, name, customer_account) values (#{id}, #{tenantId}, #{email}, #{name}, true)")
    int insertAccount(@Param("id") UUID id, @Param("tenantId") UUID tenantId,
                      @Param("email") String email, @Param("name") String name);
}
