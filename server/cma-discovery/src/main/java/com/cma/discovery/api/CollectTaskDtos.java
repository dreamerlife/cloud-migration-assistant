package com.cma.discovery.api;

import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.SamplingSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 采集任务接口请求与响应（T2-07） */
public final class CollectTaskDtos {

    private CollectTaskDtos() {}

    /** 跳板机请求项：地址与该级独立凭据别名 */
    public record JumpHostRequest(
            @NotBlank(message = "不能为空") @Size(max = 253, message = "最大为 253") String address,
            @NotBlank(message = "不能为空") @Size(max = 64, message = "最大为 64")
            @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]*", message = "格式不正确") String credentialAlias) {}

    public record RetryRequest(
            @NotEmpty @Size(min = 1, max = 500) List<@NotBlank @Size(min = 1, max = 253) String> targets,
            @Size(max = 64) String credentialAlias) {}

    /** 创建采集任务请求；目标地址在服务层解析 IP / CIDR / 主机名并去重（≤500） */
    public record CreateRequest(
            @NotBlank(message = "不能为空") @Size(max = 128, message = "最大为 128") String name,
            @NotNull(message = "不能为空") UUID nodeId,
            @NotBlank(message = "不能为空")
            @Pattern(regexp = "ssh|winrm", message = "取值为 ssh 或 winrm") String method,
            @NotEmpty(message = "不能为空") @Size(max = 2000, message = "最大为 2000") List<String> targets,
            @NotBlank(message = "不能为空") @Size(max = 64, message = "最大为 64")
            @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]*", message = "格式不正确") String credentialAlias,
            @Valid @Size(max = 8, message = "最多 8 级跳板机") List<JumpHostRequest> jumpHosts,
            @Size(max = 32, message = "最多 32 项")
            List<@Size(max = 64, message = "最大为 64") String> items,
            Integer perfDays,
            @Min(value = 1, message = "最小为 1") @Max(value = 200, message = "最大为 200") Integer concurrency,
            boolean samplingEnabled) {}

    /** 跳板机响应项 */
    public record JumpHostResponse(String address, String credentialAlias) {

        public static JumpHostResponse of(CollectTaskJumpHost jumpHost) {
            return new JumpHostResponse(jumpHost.address(), jumpHost.credentialAlias());
        }
    }

    /** 采集任务选项响应 */
    public record OptionsResponse(String credentialAlias, List<JumpHostResponse> jumpHosts, List<String> items,
                                  int perfDays, int concurrency, boolean samplingEnabled) {

        public static OptionsResponse of(CollectTaskOptions options) {
            return new OptionsResponse(options.credentialAlias(),
                    options.jumpHosts().stream().map(JumpHostResponse::of).toList(),
                    options.items(), options.perfDays(), options.concurrency(), options.samplingEnabled());
        }
    }

    /** 失败主机明细 */
    public record FailureResponse(String target, String reason, String detail) {

        public static FailureResponse of(CollectTaskFailure failure) {
            return new FailureResponse(failure.target(), failure.reason(), failure.detail());
        }
    }

    /** 采集任务响应（列表、详情、创建、重试、取消与 SSE 推送同构） */
    public record TaskResponse(UUID id, UUID projectId, UUID nodeId, String name, String method, List<String> targets,
                               OptionsResponse options, String status, int percent, List<FailureResponse> failures,
                               UUID createdBy, UUID retryOf, Instant createdAt, Instant updatedAt, Instant startedAt,
                               Instant finishedAt, SamplingSummary sampling) {

        public static TaskResponse of(CollectTask task) {
            return new TaskResponse(task.id(), task.projectId(), task.nodeId(), task.name(), task.method(),
                    task.targets(), OptionsResponse.of(task.options()), task.status().value(), task.percent(),
                    task.failures().stream().map(FailureResponse::of).toList(), task.createdBy(), task.retryOf(),
                    task.createdAt(), task.updatedAt(), task.startedAt(), task.finishedAt(), task.sampling());
        }
    }
}
