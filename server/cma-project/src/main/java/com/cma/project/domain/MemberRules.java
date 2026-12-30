package com.cma.project.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Role;

import java.util.List;

/** 成员管理规则（PJ-03）：项目至少保留一名项目经理 */
public final class MemberRules {

    private MemberRules() {}

    /** 变更角色或移除成员后项目经理人数不足时返回 40901 */
    public static void requireProjectManagerRemains(List<Role> currentRoles, List<Role> newRoles, long projectManagerCount) {
        boolean losesManager = currentRoles.contains(Role.PM) && !newRoles.contains(Role.PM);
        if (losesManager && projectManagerCount <= 1) {
            throw new BizException(ErrorCode.CONFLICT, "项目至少保留一名项目经理");
        }
    }
}
