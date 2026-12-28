"""Forward ports on WSL's loopback to the Windows host.

When Browser4 runs on Windows and the `lightpanda` binary is a WSL shim, lightpanda resolves
`localhost` inside WSL — not on Windows. MockSite and the in-test fixture server listen on the
Windows host, so a lightpanda page served from `http://127.0.0.1:<port>/...` needs a relay
inside WSL:

    python3 wsl-relay.py 18080 18081

The relay listens on 127.0.0.1:<port> for each port and forwards to <wsl-gateway>:<port>, i.e.
the Windows host on NAT-networked WSL. Run it from the Windows side so the process outlives the
command:

    Start-Process wsl -ArgumentList '-e', 'python3', '/mnt/d/.../wsl-relay.py', '18080', '18081'

Each port is served by its own thread and socket, so a port that is already bound (for example a
relay left over from an earlier run) does not stop the other ports.
"""

import socket
import subprocess
import sys
import threading

LISTEN_HOST = "127.0.0.1"


def default_gateway():
    out = subprocess.check_output(["ip", "route", "show", "default"]).decode()
    for line in out.splitlines():
        parts = line.split()
        if "via" in parts:
            return parts[parts.index("via") + 1]
    raise RuntimeError("no default gateway: " + out)


TARGET_HOST = default_gateway()


def pipe(src, dst):
    try:
        while True:
            data = src.recv(65536)
            if not data:
                break
            dst.sendall(data)
    except OSError:
        pass
    finally:
        for sock in (src, dst):
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                sock.close()
            except OSError:
                pass


def handle(client, port):
    try:
        upstream = socket.create_connection((TARGET_HOST, port), timeout=10)
    except OSError:
        client.close()
        return
    threading.Thread(target=pipe, args=(client, upstream), daemon=True).start()
    threading.Thread(target=pipe, args=(upstream, client), daemon=True).start()


def serve(port):
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        server.bind((LISTEN_HOST, port))
    except OSError as e:
        print(f"relay {LISTEN_HOST}:{port} skipped: {e}", flush=True)
        return
    server.listen(128)
    print(f"relay {LISTEN_HOST}:{port} -> {TARGET_HOST}:{port}", flush=True)
    while True:
        client, _ = server.accept()
        handle(client, port)


def main():
    ports = sorted({int(arg) for arg in sys.argv[1:] if arg.isdigit()}) or [18080]
    threads = [threading.Thread(target=serve, args=(port,), daemon=True) for port in ports]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()


if __name__ == "__main__":
    main()
