package com.cma.project.infra;

import com.cma.project.domain.ActiveTaskStopper;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/** 采集任务停止端口的实现（PJ-02） */
@Repository
public class MyBatisActiveTaskStopper implements ActiveTaskStopper {

    private final CollectTaskStopMapper mapper;

    public MyBatisActiveTaskStopper(CollectTaskStopMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public int stopActiveTasks(UUID projectId) {
        return mapper.stopActiveTasks(projectId);
    }
}
