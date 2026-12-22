package com.cma.nodegateway.app;

import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.SamplingReport;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** 逐主机采样状态上报处理器（SamplingReport，A-04）；其存在使控制台协商持续采样能力。 */
@Component
public class SamplingReportHandler implements NodeReportHandler {

    private final NodeTaskReportSink sink;

    public SamplingReportHandler(NodeTaskReportSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.SAMPLING_REPORT;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasSamplingReport()) {
            return;
        }
        SamplingReport report = message.getSamplingReport();
        Instant lastSampled = report.getLastSampledAt() > 0
                ? Instant.ofEpochSecond(report.getLastSampledAt()) : null;
        sink.samplingReport(node, new NodeTaskReportSink.SamplingReportReport(
                report.getSamplingId(), report.getRevision(), report.getStatus(), lastSampled,
                report.getFailureCount(), report.getFailureReason()));
    }
}
