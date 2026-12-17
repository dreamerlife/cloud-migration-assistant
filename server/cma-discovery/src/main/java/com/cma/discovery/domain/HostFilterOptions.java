package com.cma.discovery.domain;

import java.util.List;
import java.util.UUID;

/** 资源清单筛选项（T2-11）：项目内应用、主机已出现的来源与标签。 */
public record HostFilterOptions(List<Application> applications, List<String> sources, List<String> tags) {

    public record Application(UUID id, String name) {
    }

    public HostFilterOptions {
        applications = applications == null ? List.of() : List.copyOf(applications);
        sources = sources == null ? List.of() : List.copyOf(sources);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
