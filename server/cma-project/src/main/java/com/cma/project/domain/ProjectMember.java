package com.cma.project.domain;

import com.cma.common.Role;

import java.util.List;
import java.util.UUID;

/**
 * 项目成员列表项（PJ-03）。
 *
 * @param activated 是否已设置密码；受邀客户首次登录前为 false
 */
public record ProjectMember(UUID userId, String email, String name, List<Role> roles, boolean activated,
                            boolean serviceEligible) {}
