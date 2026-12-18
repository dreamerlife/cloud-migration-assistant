#!/usr/bin/env python3
"""T2-12 测试环境拓扑规划。

只做纯计算与文件生成，不调用 Docker：
- 计算 Linux 测试主机（直连 + 经二级跳板机）、跳板机、IP/端口与连接夹具计划；
- 生成 inventory.json / inventory.tsv / containers.tsv / fixtures.json 与两份 ssh_config。
"""
import argparse
import ipaddress
import json
import sys
from datetime import datetime, timezone
from pathlib import Path

SSH_USER = "cma"
KEY_NAMES = ("host", "jump1", "jump2")
JUMP1_NAME = "cma-lab-jump1"
JUMP2_NAME = "cma-lab-jump2"
MAX_CROSS_CONNECTIONS = 50
MAX_LISTENERS = 10


def host_ip(subnet, offset):
    net = ipaddress.ip_network(subnet, strict=True)
    if net.version != 4:
        raise ValueError("只支持 IPv4 子网: " + subnet)
    if offset < 1 or offset >= net.num_addresses - 1:
        raise ValueError("偏移量超出子网可用地址范围: %s + %s" % (subnet, offset))
    return str(net.network_address + offset)


def validate(direct, jump, edge_subnet, inner_subnet):
    if direct < 1:
        raise ValueError("直连主机数必须 >= 1")
    if jump < 0:
        raise ValueError("跳板机后主机数必须 >= 0")
    if direct > 200:
        raise ValueError("直连主机数必须 <= 200")
    if jump > 200:
        raise ValueError("跳板机后主机数必须 <= 200")
    ipaddress.ip_network(edge_subnet, strict=True)
    ipaddress.ip_network(inner_subnet, strict=True)
    if edge_subnet == inner_subnet:
        raise ValueError("edge 与 inner 子网不能相同")


def build_fixtures(direct_hosts):
    """按直连主机生成依赖分析验收夹具：跨主机连接 + 1 条未归属主机到数据库端口的连接。"""
    if len(direct_hosts) < 2:
        return {"cross_connections": 0, "db_connections": 0, "listeners": [], "clients": []}

    listener_count = min(MAX_LISTENERS, max(1, len(direct_hosts) // 2))
    listeners = direct_hosts[:listener_count]
    clients = direct_hosts[listener_count:]

    listener_ports = {h["name"]: [8080] for h in listeners}
    db_listener = listeners[0]
    db_client = clients[-1]
    listener_ports[db_listener["name"]].append(3306)

    client_targets = {h["name"]: [] for h in clients}
    cross = 0
    for idx, client in enumerate(clients):
        if cross >= MAX_CROSS_CONNECTIONS:
            break
        target = listeners[idx % listener_count]
        client_targets[client["name"]].append("%s:8080" % target["ip"])
        cross += 1
    client_targets[db_client["name"]].append("%s:3306" % db_listener["ip"])

    return {
        "cross_connections": cross,
        "db_connections": 1,
        "listeners": [
            {"host": h["name"], "ip": h["ip"], "ports": listener_ports[h["name"]]}
            for h in listeners
        ],
        "clients": [
            {"host": h["name"], "ip": h["ip"], "targets": client_targets[h["name"]]}
            for h in clients
            if client_targets[h["name"]]
        ],
    }


def build_plan(direct, jump, edge_subnet="172.30.0.0/24", inner_subnet="172.31.0.0/24",
               edge_network="cma-testlab-edge", inner_network="cma-testlab-inner",
               image="cma-testlab-linux:local"):
    validate(direct, jump, edge_subnet, inner_subnet)

    linux_hosts = []
    containers = []

    for i in range(1, direct + 1):
        name = "cma-lab-linux-%02d" % i
        ip = host_ip(edge_subnet, 10 + i)
        host_port = 22000 + i
        linux_hosts.append({
            "name": name,
            "role": "linux",
            "access": "direct",
            "ip": ip,
            "ssh_port": 22,
            "ssh_user": SSH_USER,
            "key": "keys/host.key",
            "host_port": host_port,
            "hostname": name,
            "jump": [],
            "os": "debian-12",
        })
        containers.append({
            "name": name, "role": "direct", "key": "host",
            "edge_ip": ip, "inner_ip": "-", "host_port": str(host_port), "ip": ip,
        })

    jump_hosts = []
    if jump > 0:
        jump1_edge = host_ip(edge_subnet, 2)
        jump1_inner = host_ip(inner_subnet, 2)
        jump2_inner = host_ip(inner_subnet, 3)
        jump_hosts = [
            {
                "name": JUMP1_NAME,
                "role": "jump",
                "access": "jump1",
                "edge_ip": jump1_edge,
                "inner_ip": jump1_inner,
                "ip": jump1_edge,
                "ssh_port": 22,
                "ssh_user": SSH_USER,
                "key": "keys/jump1.key",
                "host_port": 22101,
                "hostname": JUMP1_NAME,
                "jump": [],
                "os": "debian-12",
            },
            {
                "name": JUMP2_NAME,
                "role": "jump",
                "access": "jump2",
                "edge_ip": None,
                "inner_ip": jump2_inner,
                "ip": jump2_inner,
                "ssh_port": 22,
                "ssh_user": SSH_USER,
                "key": "keys/jump2.key",
                "host_port": None,
                "hostname": JUMP2_NAME,
                "jump": [JUMP1_NAME],
                "os": "debian-12",
            },
        ]
        containers.append({
            "name": JUMP1_NAME, "role": "jump1", "key": "jump1",
            "edge_ip": jump1_edge, "inner_ip": jump1_inner, "host_port": "22101", "ip": jump1_edge,
        })
        containers.append({
            "name": JUMP2_NAME, "role": "jump2", "key": "jump2",
            "edge_ip": "-", "inner_ip": jump2_inner, "host_port": "-", "ip": jump2_inner,
        })

        for j in range(1, jump + 1):
            idx = direct + j
            name = "cma-lab-linux-%02d" % idx
            ip = host_ip(inner_subnet, 10 + j)
            linux_hosts.append({
                "name": name,
                "role": "linux",
                "access": "jump2",
                "ip": ip,
                "ssh_port": 22,
                "ssh_user": SSH_USER,
                "key": "keys/host.key",
                "host_port": None,
                "hostname": name,
                "jump": [JUMP1_NAME, JUMP2_NAME],
                "os": "debian-12",
            })
            containers.append({
                "name": name, "role": "jump-target", "key": "host",
                "edge_ip": "-", "inner_ip": ip, "host_port": "-", "ip": ip,
            })

    direct_hosts = [h for h in linux_hosts if h["access"] == "direct"]
    jump_targets = [h for h in linux_hosts if h["access"] == "jump2"]
    fixtures = build_fixtures(direct_hosts)

    return {
        "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "image": image,
        "networks": {
            "edge": {"name": edge_network, "subnet": edge_subnet},
            "inner": {"name": inner_network, "subnet": inner_subnet},
        },
        "ssh_user": SSH_USER,
        "keys": {k: "keys/%s.key" % k for k in KEY_NAMES},
        "summary": {
            "linux_total": len(linux_hosts),
            "direct": len(direct_hosts),
            "via_jump": len(jump_targets),
            "jump_hosts": len(jump_hosts),
            "cross_connections": fixtures["cross_connections"],
            "db_connections": fixtures["db_connections"],
        },
        "jump_hosts": jump_hosts,
        "linux_hosts": linux_hosts,
        "direct_targets": [h["ip"] for h in direct_hosts],
        "jump_targets": [h["ip"] for h in jump_targets],
        "fixtures": fixtures,
        "containers": containers,
    }


def render_inventory_tsv(plan):
    lines = ["name\trole\taccess\tip\tssh_port\tssh_user\tkey_file\thost_port\tjump_chain\tos"]
    for h in plan["jump_hosts"] + plan["linux_hosts"]:
        lines.append("\t".join([
            h["name"],
            h["role"],
            h["access"],
            h["ip"],
            str(h["ssh_port"]),
            h["ssh_user"],
            h["key"],
            "-" if h["host_port"] is None else str(h["host_port"]),
            ",".join(h["jump"]) if h["jump"] else "-",
            h["os"],
        ]))
    return "\n".join(lines) + "\n"


def render_containers_tsv(plan):
    lines = ["name\trole\tkey\tedge_ip\tinner_ip\thost_port\tip"]
    for c in plan["containers"]:
        lines.append("\t".join([
            c["name"], c["role"], c["key"], c["edge_ip"], c["inner_ip"], c["host_port"], c["ip"],
        ]))
    return "\n".join(lines) + "\n"


def render_ssh_config(plan, key_prefix, host_mode=False):
    lines = [
        "Host *",
        "  StrictHostKeyChecking no",
        "  UserKnownHostsFile /dev/null",
        "  LogLevel ERROR",
        "  IdentitiesOnly yes",
        "  BatchMode yes",
        "  ConnectTimeout 5",
        "",
    ]
    entries = plan["jump_hosts"] + plan["linux_hosts"]
    for h in entries:
        key_file = "%s/%s" % (key_prefix.rstrip("/"), h["key"].split("/", 1)[1])
        lines.append("Host %s" % h["name"])
        if host_mode and h["host_port"] is not None:
            lines.append("  HostName 127.0.0.1")
            lines.append("  Port %d" % h["host_port"])
        else:
            lines.append("  HostName %s" % h["ip"])
            lines.append("  Port %d" % h["ssh_port"])
        lines.append("  User %s" % h["ssh_user"])
        lines.append("  IdentityFile %s" % key_file)
        if h["jump"]:
            lines.append("  ProxyJump %s" % ",".join(h["jump"]))
        lines.append("")
    return "\n".join(lines)


def write_plan(plan, state_dir):
    state = Path(state_dir)
    state.mkdir(parents=True, exist_ok=True)

    inventory = {k: v for k, v in plan.items() if k not in ("containers",)}
    (state / "inventory.json").write_text(
        json.dumps(inventory, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (state / "inventory.tsv").write_text(render_inventory_tsv(plan), encoding="utf-8")
    (state / "containers.tsv").write_text(render_containers_tsv(plan), encoding="utf-8")
    (state / "fixtures.json").write_text(
        json.dumps(plan["fixtures"], ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (state / "ssh_config").write_text(
        render_ssh_config(plan, "/testlab/keys"), encoding="utf-8")
    (state / "ssh_config.host").write_text(
        render_ssh_config(plan, str((state / "keys").resolve()), host_mode=True), encoding="utf-8")
    return state


def main(argv=None):
    parser = argparse.ArgumentParser(description="T2-12 测试环境拓扑规划")
    sub = parser.add_subparsers(dest="command", required=True)
    gen = sub.add_parser("generate", help="生成测试环境清单与配置")
    gen.add_argument("--state-dir", required=True)
    gen.add_argument("--direct", type=int, default=60)
    gen.add_argument("--jump", type=int, default=10)
    gen.add_argument("--edge-subnet", default="172.30.0.0/24")
    gen.add_argument("--inner-subnet", default="172.31.0.0/24")
    gen.add_argument("--edge-network", default="cma-testlab-edge")
    gen.add_argument("--inner-network", default="cma-testlab-inner")
    gen.add_argument("--image", default="cma-testlab-linux:local")
    args = parser.parse_args(argv)

    if args.command == "generate":
        try:
            plan = build_plan(
                args.direct, args.jump,
                edge_subnet=args.edge_subnet, inner_subnet=args.inner_subnet,
                edge_network=args.edge_network, inner_network=args.inner_network,
                image=args.image,
            )
        except ValueError as exc:
            print("plan: %s" % exc, file=sys.stderr)
            return 1
        write_plan(plan, args.state_dir)
        s = plan["summary"]
        print(
            "plan: Linux %d 台（直连 %d，经二级跳板 %d），跳板机 %d 台，"
            "夹具跨主机连接 %d 条 + 数据库连接 %d 条" % (
                s["linux_total"], s["direct"], s["via_jump"], s["jump_hosts"],
                s["cross_connections"], s["db_connections"],
            )
        )
        return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
