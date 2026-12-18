package com.cma.project.infra;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.util.UUID;

/**
 * 归档时停止采集任务（PJ-02）。
 * 状态词表由 T2-07 定稿（{@code cma-common} 的 {@code CollectTaskStatus}）：
 * pending / running / completed / failed / cancelled / stopped，其中
 * completed / failed / cancelled / stopped 为终态；此处只把未结束的 pending / running 置为 stopped。
 */
@Mapper
public interface CollectTaskStopMapper {

    @Update("update collect_task set status = 'stopped'"
            + " where project_id = #{projectId} and status in ('pending', 'running')")
    int stopActiveTasks(@Param("projectId") UUID projectId);
}
