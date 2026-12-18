#!/usr/bin/env python3
"""测试环境连接夹具：在主机容器内监听端口或保持跨主机 TCP 连接（T2-12）。

用法：
  tcp_hold.py listen <port>...
  tcp_hold.py connect <host:port>...
"""
import selectors
import socket
import sys
import time


def listen(ports):
    sel = selectors.DefaultSelector()
    held = []
    for port in ports:
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("0.0.0.0", port))
        srv.listen(128)
        srv.setblocking(False)
        sel.register(srv, selectors.EVENT_READ, "accept")
    while True:
        for key, _ in sel.select():
            conn, _ = key.fileobj.accept()
            conn.setblocking(False)
            held.append(conn)


def connect(targets):
    held = []
    for target in targets:
        host, port = target.rsplit(":", 1)
        port = int(port)
        while True:
            try:
                sock = socket.create_connection((host, port), timeout=2)
                sock.settimeout(None)
                held.append(sock)
                break
            except OSError:
                time.sleep(0.2)
    while True:
        time.sleep(3600)


def main():
    if len(sys.argv) < 3:
        sys.exit("用法: tcp_hold.py listen <port>... | connect <host:port>...")
    mode = sys.argv[1]
    if mode == "listen":
        listen([int(p) for p in sys.argv[2:]])
    elif mode == "connect":
        connect(sys.argv[2:])
    else:
        sys.exit("未知模式: " + mode)


if __name__ == "__main__":
    main()
