#!/usr/bin/env python3
"""T2-12 测试环境拓扑规划单元测试（不需要 Docker）。"""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

LIB_DIR = Path(__file__).resolve().parents[1] / "lib"
sys.path.insert(0, str(LIB_DIR))
import plan  # noqa: E402


class PlanTest(unittest.TestCase):
    def test_default_topology(self):
        result = plan.build_plan(60, 10)
        summary = result["summary"]
        self.assertEqual(summary["linux_total"], 70)
        self.assertEqual(summary["direct"], 60)
        self.assertEqual(summary["via_jump"], 10)
        self.assertEqual(summary["jump_hosts"], 2)
        self.assertEqual(summary["cross_connections"], 50)
        self.assertEqual(summary["db_connections"], 1)

        linux = result["linux_hosts"]
        self.assertEqual(len(linux), 70)
        self.assertEqual(len({h["name"] for h in linux}), 70)
        direct = [h for h in linux if h["access"] == "direct"]
        jump_targets = [h for h in linux if h["access"] == "jump2"]
        self.assertEqual(direct[0]["ip"], "172.30.0.11")
        self.assertEqual(direct[-1]["ip"], "172.30.0.70")
        self.assertEqual(jump_targets[0]["ip"], "172.31.0.11")
        self.assertEqual(jump_targets[-1]["ip"], "172.31.0.20")
        self.assertEqual([h["host_port"] for h in direct], list(range(22001, 22061)))
        for host in jump_targets:
            self.assertEqual(host["jump"], ["cma-lab-jump1", "cma-lab-jump2"])
            self.assertIsNone(host["host_port"])

        jump1, jump2 = result["jump_hosts"]
        self.assertEqual(jump1["ip"], "172.30.0.2")
        self.assertEqual(jump1["inner_ip"], "172.31.0.2")
        self.assertEqual(jump1["host_port"], 22101)
        self.assertEqual(jump2["ip"], "172.31.0.3")
        self.assertEqual(jump2["jump"], ["cma-lab-jump1"])

        ips = [h["ip"] for h in linux] + [j["ip"] for j in result["jump_hosts"]]
        self.assertEqual(len(ips), len(set(ips)))

    def test_fixture_connections(self):
        result = plan.build_plan(60, 10)
        fixtures = result["fixtures"]
        listener_ips = {item["ip"] for item in fixtures["listeners"]}
        self.assertEqual(len(fixtures["listeners"]), 10)
        self.assertEqual(fixtures["listeners"][0]["ports"], [8080, 3306])
        self.assertEqual(len(fixtures["clients"]), 50)

        cross_pairs = set()
        db_targets = []
        for client in fixtures["clients"]:
            for target in client["targets"]:
                host, port = target.rsplit(":", 1)
                self.assertIn(host, listener_ips)
                if port == "8080":
                    cross_pairs.add((client["ip"], host))
                elif port == "3306":
                    db_targets.append((client["ip"], host))
        self.assertEqual(len(cross_pairs), 50)
        self.assertEqual(db_targets, [("172.30.0.70", "172.30.0.11")])

    def test_small_topology(self):
        result = plan.build_plan(4, 1)
        summary = result["summary"]
        self.assertEqual(summary["linux_total"], 5)
        self.assertEqual(summary["direct"], 4)
        self.assertEqual(summary["via_jump"], 1)
        self.assertEqual(summary["cross_connections"], 2)
        self.assertEqual(summary["db_connections"], 1)
        self.assertEqual(len(result["fixtures"]["listeners"]), 2)
        self.assertEqual(len(result["fixtures"]["clients"]), 2)

    def test_no_jump(self):
        result = plan.build_plan(2, 0)
        self.assertEqual(result["summary"]["linux_total"], 2)
        self.assertEqual(result["summary"]["via_jump"], 0)
        self.assertEqual(result["summary"]["jump_hosts"], 0)
        self.assertEqual(result["summary"]["cross_connections"], 1)
        config = plan.render_ssh_config(result, "/testlab/keys")
        self.assertNotIn("ProxyJump", config)

    def test_invalid_inputs(self):
        with self.assertRaises(ValueError):
            plan.build_plan(0, 10)
        with self.assertRaises(ValueError):
            plan.build_plan(201, 0)
        with self.assertRaises(ValueError):
            plan.build_plan(60, -1)
        with self.assertRaises(ValueError):
            plan.build_plan(60, 10, edge_subnet="172.30.0.0/30")
        with self.assertRaises(ValueError):
            plan.build_plan(60, 10, edge_subnet="172.30.0.0/24", inner_subnet="172.30.0.0/24")

    def test_write_plan_files(self):
        result = plan.build_plan(4, 1)
        with tempfile.TemporaryDirectory() as tmp:
            state = plan.write_plan(result, tmp)
            inventory = json.loads((state / "inventory.json").read_text(encoding="utf-8"))
            self.assertEqual(inventory["summary"]["linux_total"], 5)
            self.assertNotIn("containers", inventory)

            inventory_lines = (state / "inventory.tsv").read_text(encoding="utf-8").splitlines()
            self.assertEqual(len(inventory_lines), 1 + 5 + 2)
            container_lines = (state / "containers.tsv").read_text(encoding="utf-8").splitlines()
            self.assertEqual(len(container_lines), 1 + 5 + 2)

            config = (state / "ssh_config").read_text(encoding="utf-8")
            self.assertIn("Host cma-lab-linux-05", config)
            self.assertIn("ProxyJump cma-lab-jump1,cma-lab-jump2", config)
            self.assertIn("IdentityFile /testlab/keys/jump1.key", config)

            host_config = (state / "ssh_config.host").read_text(encoding="utf-8")
            self.assertIn("HostName 127.0.0.1", host_config)
            self.assertIn("Port 22001", host_config)

            fixtures = json.loads((state / "fixtures.json").read_text(encoding="utf-8"))
            self.assertEqual(fixtures["cross_connections"], 2)

    def test_cli_generate(self):
        with tempfile.TemporaryDirectory() as tmp:
            proc = subprocess.run(
                [sys.executable, str(LIB_DIR / "plan.py"), "generate",
                 "--state-dir", tmp, "--direct", "2", "--jump", "1"],
                capture_output=True, text=True)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue((Path(tmp) / "inventory.json").exists())
            self.assertIn("Linux 3 台", proc.stdout)


if __name__ == "__main__":
    unittest.main()
