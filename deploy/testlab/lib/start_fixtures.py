#!/usr/bin/env python3
"""按 fixtures.json 在测试主机容器内启动连接夹具（T2-12）。"""
import argparse
import json
import subprocess
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description="启动测试环境连接夹具")
    parser.add_argument("--state-dir", required=True)
    args = parser.parse_args()

    fixtures = json.loads((Path(args.state_dir) / "fixtures.json").read_text(encoding="utf-8"))

    for listener in fixtures["listeners"]:
        cmd = ["docker", "exec", "-d", listener["host"], "python3",
               "/opt/testlab/tcp_hold.py", "listen"] + [str(p) for p in listener["ports"]]
        subprocess.run(cmd, check=True)
    for client in fixtures["clients"]:
        if not client["targets"]:
            continue
        cmd = ["docker", "exec", "-d", client["host"], "python3",
               "/opt/testlab/tcp_hold.py", "connect"] + client["targets"]
        subprocess.run(cmd, check=True)

    print("夹具已启动：跨主机连接 %d 条，数据库连接 %d 条" % (
        fixtures["cross_connections"], fixtures["db_connections"]))


if __name__ == "__main__":
    main()
