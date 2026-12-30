package com.cma.platform.audit;

/**
 * 审计动作（PRD 第 4 章、D-11）。新增动作时在此登记，查询与导出按动作过滤。
 * 尚未实现的动作（凭据使用、采集命令、调整、定版、模型调用）在对应任务落地时调用 {@link AuditService}。
 */
public final class AuditActions {

    /** 登录成功 */
    public static final String LOGIN_SUCCESS = "LOGIN_SUCCESS";
    /** 登录失败（账号存在时记录，不区分密码错误与锁定） */
    public static final String LOGIN_FAILED = "LOGIN_FAILED";
    /** 受邀客户接受邀请并设置密码 */
    public static final String INVITATION_ACCEPTED = "INVITATION_ACCEPTED";

    /** 创建项目 */
    public static final String PROJECT_CREATE = "PROJECT_CREATE";
    /** 编辑项目 */
    public static final String PROJECT_UPDATE = "PROJECT_UPDATE";
    /** 归档项目 */
    public static final String PROJECT_ARCHIVE = "PROJECT_ARCHIVE";
    /** 取消归档 */
    public static final String PROJECT_UNARCHIVE = "PROJECT_UNARCHIVE";

    /** 邀请成员 */
    public static final String MEMBER_INVITE = "MEMBER_INVITE";
    /** 修改成员角色 */
    public static final String MEMBER_ROLE_CHANGE = "MEMBER_ROLE_CHANGE";
    /** 移除成员 */
    public static final String MEMBER_REMOVE = "MEMBER_REMOVE";

    /** 凭据使用（T2-01） */
    public static final String CREDENTIAL_USE = "CREDENTIAL_USE";
    /** Agent 安装令牌生成（T3-02） */
    public static final String AGENT_INSTALL_TOKEN = "AGENT_INSTALL_TOKEN";
    /** Agent 批量下发（T3-02） */
    public static final String AGENT_DEPLOY = "AGENT_DEPLOY";
    /** Agent 远程控制（stop / uninstall，T3-01/T3-03） */
    public static final String AGENT_CONTROL = "AGENT_CONTROL";
    /** 云 API 同步（T3-04~T3-07） */
    public static final String CLOUD_SYNC = "CLOUD_SYNC";
    /** 云 API 二次同步清理陈旧资源与主机（T3-04） */
    public static final String CLOUD_SYNC_RECONCILE = "CLOUD_SYNC_RECONCILE";
    /** 重试失败目标 */
    public static final String COLLECT_TASK_RETRY = "COLLECT_TASK_RETRY";
    /** 删除已结束的采集任务（T2-07） */
    public static final String COLLECT_TASK_DELETE = "COLLECT_TASK_DELETE";
    /** 为存量租户补设首个管理员 */
    public static final String TENANT_ADMIN_ASSIGN = "TENANT_ADMIN_ASSIGN";
    /** 平台管理员创建客户租户 */
    public static final String TENANT_CREATE = "TENANT_CREATE";
    /** 管理员创建账号（首个租户管理员 / 服务方账号） */
    public static final String ACCOUNT_CREATE = "ACCOUNT_CREATE";
    /** 重发账号激活链接（撤销旧令牌并签发新令牌） */
    public static final String ACTIVATION_RESEND = "ACTIVATION_RESEND";
    /** 被开通账号完成激活并设置密码 */
    public static final String ACCOUNT_ACTIVATED = "ACCOUNT_ACTIVATED";
    /** 首次部署 Bootstrap 创建平台管理员 */
    public static final String PLATFORM_ADMIN_BOOTSTRAP = "PLATFORM_ADMIN_BOOTSTRAP";
    /** 资产清单导入比对（T3-09） */
    public static final String INVENTORY_IMPORT = "INVENTORY_IMPORT";
    /** 资产清单导入确认合并（T3-09） */
    public static final String INVENTORY_IMPORT_APPLY = "INVENTORY_IMPORT_APPLY";
    /** 采集命令执行（T2-02） */
    public static final String COLLECT_COMMAND = "COLLECT_COMMAND";
    /** 无代理持续采样启动（A-04） */
    public static final String SAMPLING_START = "SAMPLING_START";
    /** 无代理持续采样在线复核续期（A-04） */
    public static final String SAMPLING_RENEW = "SAMPLING_RENEW";
    /** 无代理持续采样停止/确认停止（A-04） */
    public static final String SAMPLING_STOP = "SAMPLING_STOP";
    /** 无代理持续采样不可恢复失败（A-04） */
    public static final String SAMPLING_FAILED = "SAMPLING_FAILED";
    /** Agent 有效指标上报触发无代理采样接管（A-04） */
    public static final String SAMPLING_TAKEOVER = "SAMPLING_TAKEOVER";
    /** 人工调整（T4） */
    public static final String ADJUST = "ADJUST";
    /** 评估定版（T4） */
    public static final String FREEZE = "FREEZE";
    /** 导出（报告、清单、审计日志） */
    public static final String EXPORT = "EXPORT";
    /** 模型调用（T6） */
    public static final String MODEL_CALL = "MODEL_CALL";

    private AuditActions() {}
}
