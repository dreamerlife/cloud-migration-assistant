package com.cma.discovery.api;

import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostPowerStatus;
import com.cma.discovery.domain.HostSummary;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 资源清单接口响应（T2-11） */
public final class HostDtos {

    private HostDtos() {}

    public record SummaryResponse(UUID id, UUID projectId, String ip, String hostname, String osName,
                                  String osVersion, Integer vcpu, Integer memGb, UUID appId, String appName,
                                  List<String> sources, List<String> flags, List<String> roles,
                                  Map<String, String> fieldSources, Instant updatedAt,
                                  String agentStatus, Instant agentLastSeenAt, Instant agentControlAt,
                                  HostPowerStatus powerStatus, Instant powerStatusAt, List<String> publicIps) {

        public static SummaryResponse of(HostSummary host) {
            return new SummaryResponse(host.id(), host.projectId(), host.ip(), host.hostname(), host.osName(),
                    host.osVersion(), host.vcpu(), host.memGb(), host.appId(), host.appName(), host.sources(),
                    host.flags(), host.roles(), host.fieldSources(), host.updatedAt(), host.agentStatus(),
                    host.agentLastSeenAt(), host.agentControlAt(), host.powerStatus(), host.powerStatusAt(),
                    host.publicIps());
        }
    }

    public record MiddlewareResponse(String type, String version, String instanceKey,
                                     Map<String, Object> evidence) {

        public static MiddlewareResponse of(HostDetail.MiddlewareEntry entry) {
            return new MiddlewareResponse(entry.type(), entry.version(), entry.instanceKey(), entry.evidence());
        }
    }

    public record ProcessResponse(int pid, String user, String comm, String args) {

        public static ProcessResponse of(HostDetail.ProcessEntry process) {
            return new ProcessResponse(process.pid(), process.user(), process.comm(), process.args());
        }
    }

    public record PortResponse(String protocol, String address, int port, String process, int pid) {

        public static PortResponse of(HostDetail.PortEntry port) {
            return new PortResponse(port.protocol(), port.address(), port.port(), port.process(), port.pid());
        }
    }

    public record DiskResponse(String name, String type, String model, long sizeBytes, Boolean rotational,
                               String mountpoint) {

        public static DiskResponse of(HostDetail.DiskEntry disk) {
            return new DiskResponse(disk.name(), disk.type(), disk.model(), disk.sizeBytes(), disk.rotational(),
                    disk.mountpoint());
        }
    }

    public record PartitionResponse(String device, String mountpoint, String fstype, long sizeBytes, long usedBytes,
                                    long availableBytes) {

        public static PartitionResponse of(HostDetail.PartitionEntry partition) {
            return new PartitionResponse(partition.device(), partition.mountpoint(), partition.fstype(),
                    partition.sizeBytes(), partition.usedBytes(), partition.availableBytes());
        }
    }

    public record SamplingResponse(String status, String method, Instant lastSampledAt, Instant expiresAt,
                                   int failureCount, String failureReason, String stopReason,
                                   Instant updatedAt) {

        public static SamplingResponse of(HostDetail.SamplingEntry entry) {
            if (entry == null) {
                return null;
            }
            return new SamplingResponse(entry.status(), entry.method(), entry.lastSampledAt(), entry.expiresAt(),
                    entry.failureCount(), entry.failureReason(), entry.stopReason(), entry.updatedAt());
        }
    }

    public record DetailResponse(SummaryResponse host, List<MiddlewareResponse> middleware,
                                 List<ProcessResponse> processes, List<PortResponse> ports,
                                 List<DiskResponse> disks, List<PartitionResponse> partitions,
                                 SamplingResponse sampling) {

        public static DetailResponse of(HostDetail detail) {
            return new DetailResponse(SummaryResponse.of(detail.host()),
                    detail.middleware().stream().map(MiddlewareResponse::of).toList(),
                    detail.processes().stream().map(ProcessResponse::of).toList(),
                    detail.ports().stream().map(PortResponse::of).toList(),
                    detail.disks().stream().map(DiskResponse::of).toList(),
                    detail.partitions().stream().map(PartitionResponse::of).toList(),
                    SamplingResponse.of(detail.sampling()));
        }
    }

    public record ApplicationResponse(UUID id, String name) {

        public static ApplicationResponse of(HostFilterOptions.Application application) {
            return new ApplicationResponse(application.id(), application.name());
        }
    }

    public record FiltersResponse(List<ApplicationResponse> applications, List<String> sources, List<String> tags) {

        public static FiltersResponse of(HostFilterOptions options) {
            return new FiltersResponse(options.applications().stream().map(ApplicationResponse::of).toList(),
                    options.sources(), options.tags());
        }
    }
}
