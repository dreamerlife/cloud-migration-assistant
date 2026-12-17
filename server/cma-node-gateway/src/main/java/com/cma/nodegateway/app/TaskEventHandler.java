package com.cma.nodegateway.app;

import com.cma.node.v1.HostFailure;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.TaskEvent;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.stereotype.Component;

import java.util.List;

/** 节点上报的任务状态与进度（TaskEvent）分发到采集任务落库端口（T2-07） */
@Component
public class TaskEventHandler implements NodeReportHandler {

    private final NodeTaskReportSink sink;

    public TaskEventHandler(NodeTaskReportSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.TASK_EVENT;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasTaskEvent()) {
            return;
        }
        TaskEvent event = message.getTaskEvent();
        List<NodeTaskReportSink.HostFailureReport> failures = event.getFailuresList().stream()
                .map(TaskEventHandler::failure)
                .toList();
        sink.taskEvent(node, new NodeTaskReportSink.TaskEventReport(event.getTaskId(), event.getStatus(),
                event.getPercent(), failures));
    }

    private static NodeTaskReportSink.HostFailureReport failure(HostFailure failure) {
        return new NodeTaskReportSink.HostFailureReport(failure.getTarget(), failure.getReason(), failure.getDetail());
    }
}
