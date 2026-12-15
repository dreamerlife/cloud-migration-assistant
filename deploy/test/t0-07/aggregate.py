#!/usr/bin/env python3
"""合并单个系统在容器内产生的 T0-07 验证原始 JSON，输出精简结果文件。"""
import json
import os
import sys
from datetime import datetime, timezone


def load(path, default=None):
    try:
        with open(path, "r", encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return default


def main():
    if len(sys.argv) != 8:
        print("usage: aggregate.py KEY LABEL IMAGE PLATFORM OUTDIR RESULT_NAME NOTESTART", file=sys.stderr)
        return 2
    key, label, image, platform, outdir, result_name, started = sys.argv[1:]
    caps = load(os.path.join(outdir, "capabilities.json"), {})
    caps_poll = load(os.path.join(outdir, "capabilities_poll.json"), {})
    res_ebpf = load(os.path.join(outdir, "res_ebpf.json"), {})
    res_poll = load(os.path.join(outdir, "res_poll.json"), {})
    res_steady = load(os.path.join(outdir, "res_steady.json"), {})
    res_steady_poll = load(os.path.join(outdir, "res_steady_poll.json"), {})
    cap_ebpf = load(os.path.join(outdir, "cap_ebpf.json"), {})
    cap_poll = load(os.path.join(outdir, "cap_poll.json"), {})
    agent_ebpf = load(os.path.join(outdir, "agent_ebpf.json"), {})
    agent_poll = load(os.path.join(outdir, "agent_poll.json"), {})
    agent_steady = load(os.path.join(outdir, "agent_steady.json"), {})
    agent_steady_poll = load(os.path.join(outdir, "agent_steady_poll.json"), {})
    gen_ebpf = load(os.path.join(outdir, "gen_ebpf.json"), {})
    gen_poll = load(os.path.join(outdir, "gen_poll.json"), {})
    gen_steady_txt = ""
    try:
        with open(os.path.join(outdir, "gen_steady.log"), "r", encoding="utf-8") as f:
            gen_steady_txt = f.read().strip()
    except OSError:
        pass

    def gen_summary(g):
        if not g:
            return {}
        return {
            "attempted": g.get("attempted"),
            "connected": g.get("connected"),
            "failed": g.get("failed"),
            "cps": g.get("cps"),
            "duration_seconds": g.get("duration_seconds"),
            "conn_min_ms": g.get("conn_min_ms"),
            "conn_max_ms": g.get("conn_max_ms"),
        }

    def capture_row(cap, res, ag, gen, mode):
        row = {
            "mode": mode,
            "capabilities": ag.get("capabilities"),
            "generator": gen_summary(gen),
            "compare": cap,
            "resource": res,
            "agent_stats": ag.get("stats"),
        }
        return row

    steady_cpu = res_steady.get("cpu_percent_avg")
    steady_rss = res_steady.get("rss_peak_mb")
    ebpf_rate = cap_ebpf.get("capture_rate_within_window")
    ebpf_active = bool((caps.get("ebpf") or {}).get("active"))
    gate = {
        "cpu_avg_le_2": (steady_cpu is not None and steady_cpu <= 2.0),
        "rss_peak_le_100": (steady_rss is not None and steady_rss <= 100.0),
        "capture_ebpf_ge_95": (ebpf_rate is not None and ebpf_rate >= 0.95),
        "ebpf_active": ebpf_active,
    }
    gate["passed_recommended"] = all(
        gate[k] for k in ("cpu_avg_le_2", "rss_peak_le_100", "capture_ebpf_ge_95", "ebpf_active")
    )
    poll_rate = cap_poll.get("capture_rate_within_window")
    gate["capture_poll_ge_95"] = (poll_rate is not None and poll_rate >= 0.95)

    result = {
        "system_key": key,
        "label": label,
        "image": image,
        "container_platform": platform,
        "execution_environment": "docker-container",
        "note": "容器共享宿主机内核（Docker Desktop LinuxKit），不等于真实发行版主机内核；资源口径见 sample-resources.sh",
        "started_at": started,
        "finished_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "capabilities": caps,
        "capabilities_poll": caps_poll,
        "capture": {
            "ebpf": capture_row(cap_ebpf, res_ebpf, agent_ebpf, gen_ebpf, "ebpf+poll"),
            "poll": capture_row(cap_poll, res_poll, agent_poll, gen_poll, "poll"),
        },
        "steady": {
            "generator": gen_steady_txt,
            "resource": res_steady,
            "capabilities": agent_steady.get("capabilities"),
            "agent_stats": agent_steady.get("stats"),
            "agent_config": agent_steady.get("config"),
            "resource_poll": res_steady_poll,
            "capabilities_poll": agent_steady_poll.get("capabilities"),
            "agent_poll_stats": agent_steady_poll.get("stats"),
        },
        "gate": gate,
    }
    outpath = os.path.abspath(result_name)
    os.makedirs(os.path.dirname(outpath), exist_ok=True)
    with open(outpath, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps({
        "key": key,
        "kernel": caps.get("kernel_release"),
        "arch": caps.get("arch"),
        "ebpf_active": ebpf_active,
        "capture_ebpf": ebpf_rate,
        "capture_poll": poll_rate,
        "cpu_avg": steady_cpu,
        "cpu_max": res_steady.get("cpu_percent_max"),
        "rss_peak_mb": steady_rss,
        "gate_passed": gate["passed_recommended"],
    }, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
