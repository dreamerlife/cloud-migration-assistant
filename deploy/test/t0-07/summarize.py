#!/usr/bin/env python3
"""从 node/test/results/t0-07/*.json 生成 ADR-10 结果表（Markdown）与汇总 JSON。"""
import glob
import json
import os
import sys


def fmt(v, digits=2):
    if v is None:
        return "—"
    return f"{v:.{digits}f}"


def main():
    result_dir = sys.argv[1] if len(sys.argv) > 1 else "node/test/results/t0-07"
    files = sorted(glob.glob(os.path.join(result_dir, "*.json")))
    files = [f for f in files if not f.endswith("matrix-summary.json")]
    rows = []
    for path in files:
        with open(path, "r", encoding="utf-8") as fh:
            d = json.load(fh)
        key = d.get("system_key", os.path.basename(path)[:-5])
        label = d.get("label", key)
        image = d.get("image", "")
        platform = d.get("container_platform", "")
        kernel = (d.get("capabilities") or {}).get("kernel_release") or (d.get("capabilities") or {}).get("kernel_release", "")
        arch = (d.get("capabilities") or {}).get("arch", "")
        cap_ebpf = (d.get("capture") or {}).get("ebpf", {})
        cap_poll = (d.get("capture") or {}).get("poll", {})
        steady = d.get("steady") or {}
        rs_ebpf = steady.get("resource") or {}
        rs_poll = steady.get("resource_poll") or {}
        poll_fallback_capture = (cap_poll.get("resource") or {})
        if not rs_poll:
            rs_poll = poll_fallback_capture
            poll_res_note = "捕获测试期间采样"
        else:
            poll_res_note = "稳态"
        # 稳态时长/负载：从 agent config / 资源 duration 推断
        steady_dur = rs_ebpf.get("duration_s") or 0
        steady_cps = None
        gen = d.get("generator") or {}
        cap_ebpf_cmp = cap_ebpf.get("compare") or {}
        cap_poll_cmp = cap_poll.get("compare") or {}
        ebpf_gen = cap_ebpf.get("generator") or {}
        poll_gen = cap_poll.get("generator") or {}
        gate = d.get("gate") or {}
        rows.append({
            "key": key,
            "label": label,
            "image": image,
            "platform": platform,
            "kernel": kernel,
            "arch": arch,
            "ebpf_active": bool((d.get("capabilities") or {}).get("ebpf", {}).get("active")),
            "ebpf_mode": (cap_ebpf.get("capabilities") or {}).get("mode") or "",
            "steady_duration_s": steady_dur,
            "steady_cpu_avg": rs_ebpf.get("cpu_percent_avg"),
            "steady_cpu_max": rs_ebpf.get("cpu_percent_max"),
            "steady_rss_avg": rs_ebpf.get("rss_avg_mb"),
            "steady_rss_peak": rs_ebpf.get("rss_peak_mb"),
            "capture_ebpf_rate": cap_ebpf_cmp.get("capture_rate_within_window"),
            "capture_ebpf_generated": cap_ebpf_cmp.get("generated"),
            "capture_ebpf_captured": cap_ebpf_cmp.get("captured"),
            "capture_ebpf_latency_p50": (cap_ebpf_cmp.get("latency_ms") or {}).get("p50"),
            "capture_ebpf_latency_p95": (cap_ebpf_cmp.get("latency_ms") or {}).get("p95"),
            "capture_cps": ebpf_gen.get("cps"),
            "capture_duration_s": ebpf_gen.get("duration_seconds"),
            "poll_capture_rate": cap_poll_cmp.get("capture_rate_within_window"),
            "poll_capture_generated": cap_poll_cmp.get("generated"),
            "poll_capture_captured": cap_poll_cmp.get("captured"),
            "poll_capture_latency_p50": (cap_poll_cmp.get("latency_ms") or {}).get("p50"),
            "poll_capture_latency_p95": (cap_poll_cmp.get("latency_ms") or {}).get("p95"),
            "poll_cps": poll_gen.get("cps"),
            "poll_steady_cpu_avg": rs_poll.get("cpu_percent_avg"),
            "poll_steady_cpu_max": rs_poll.get("cpu_percent_max"),
            "poll_steady_rss_avg": rs_poll.get("rss_avg_mb"),
            "poll_steady_rss_peak": rs_poll.get("rss_peak_mb"),
            "poll_resource_note": poll_res_note,
            "gate": gate,
        })
    print("| 系统（镜像 / 平台） | 容器内架构 | 内核 | 模式 | 稳态时长 | CPU 平均/最大 (%) | RSS 平均/峰值 (MB) | 5 秒内捕获率 (捕获/生成) | 时延 P50/P95 (ms) | 门禁 |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    for r in rows:
        syslabel = f"{r['label']} (`{r['image']}`, {r['platform']})"
        dur = f"{int(r['steady_duration_s'])}s @20cps" if r['steady_duration_s'] else "—"
        ebpf_gate = "通过" if r["gate"].get("passed_recommended") else "未通过"
        if r["poll_resource_note"] == "稳态":
            poll_dur = dur
        else:
            poll_dur = "捕获测试期间采样"
        print(
            f"| {syslabel} | {r['arch']} | {r['kernel']} | eBPF+poll | {dur} | "
            f"{fmt(r['steady_cpu_avg'])}/{fmt(r['steady_cpu_max'])} | "
            f"{fmt(r['steady_rss_avg'])}/{fmt(r['steady_rss_peak'])} | "
            f"{fmt((r['capture_ebpf_rate'] or 0) * 100)}% ({r['capture_ebpf_captured']}/{r['capture_ebpf_generated']}) | "
            f"{fmt(r['capture_ebpf_latency_p50'])}/{fmt(r['capture_ebpf_latency_p95'])} | {ebpf_gate} |"
        )
        poll_gate = "通过" if (r["poll_capture_rate"] is not None and r["poll_capture_rate"] >= 0.95) else "未通过（<95%）"
        print(
            f"| {syslabel} | {r['arch']} | {r['kernel']} | poll（回退） | {poll_dur} | "
            f"{fmt(r['poll_steady_cpu_avg'])}/{fmt(r['poll_steady_cpu_max'])} | "
            f"{fmt(r['poll_steady_rss_avg'])}/{fmt(r['poll_steady_rss_peak'])} | "
            f"{fmt((r['poll_capture_rate'] or 0) * 100)}% ({r['poll_capture_captured']}/{r['poll_capture_generated']}) | "
            f"{fmt(r['poll_capture_latency_p50'])}/{fmt(r['poll_capture_latency_p95'])} | {poll_gate} |"
        )
    summary = {"rows": rows}
    with open(os.path.join(result_dir, "matrix-summary.json"), "w", encoding="utf-8") as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=2)
        fh.write("\n")


if __name__ == "__main__":
    main()
