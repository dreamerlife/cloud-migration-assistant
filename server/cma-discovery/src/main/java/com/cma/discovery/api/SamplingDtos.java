package com.cma.discovery.api;

import com.cma.common.PageResult;
import com.cma.discovery.domain.PerfSampling;
import com.cma.discovery.domain.SamplingSkip;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** 逐主机采样作业接口响应（A-04）；不返回凭据别名与版本。 */
public final class SamplingDtos {

    private SamplingDtos() {}

    public record JobResponse(UUID id, UUID taskId, UUID hostId, String target, String method, String status,
                              long revision, Instant startedAt, Instant expiresAt, Instant issuedAt,
                              Instant authorizedUntil, Instant lastSampledAt, int failureCount,
                              String failureReason, String stopReason, Instant updatedAt) {

        public static JobResponse of(PerfSampling job) {
            return new JobResponse(job.id(), job.taskId(), job.hostId(), job.target(), job.method(),
                    job.lifecycle().status().name().toLowerCase(Locale.ROOT), job.lifecycle().revision(),
                    job.lifecycle().startedAt(), job.lifecycle().expiresAt(), job.lifecycle().issuedAt(),
                    job.lifecycle().authorizedUntil(), job.lastSampledAt(), job.failureCount(),
                    job.failureReason(), job.lifecycle().stopReason() == null ? null
                    : job.lifecycle().stopReason().name().toLowerCase(Locale.ROOT), job.updatedAt());
        }
    }

    public record SkipResponse(String target, String reason) {

        public static SkipResponse of(SamplingSkip skip) {
            return new SkipResponse(skip.target(), skip.reason());
        }
    }

    public record DetailResponse(PageResult<JobResponse> jobs, List<SkipResponse> skips) {}
}
