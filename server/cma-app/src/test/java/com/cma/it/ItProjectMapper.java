package com.cma.it;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 测试专用：验证 MyBatis-Plus 租户插件对业务表自动追加 tenant_id 条件。
 * 语句本身不带租户条件，隔离完全由插件保证。
 */
@Mapper
public interface ItProjectMapper {

    @Select("select id, tenant_id, name from project")
    List<ItProjectRow> selectAll();
}
