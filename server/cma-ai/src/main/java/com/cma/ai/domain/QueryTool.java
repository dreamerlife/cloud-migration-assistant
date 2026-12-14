package com.cma.ai.domain;

import java.util.Map;

/** 规则问答与模型问答共用的查询工具（架构 6.3）。按当前用户权限执行，客户角色只能查已定版数据。 */
public interface QueryTool {

    /** list_hosts / get_host / get_dependencies / get_sizing_summary / get_waves / estimate_transfer / get_risks / get_report_summary */
    String name();

    String description();

    /** JSON Schema */
    String parameters();

    Object invoke(Map<String, Object> args);
}
