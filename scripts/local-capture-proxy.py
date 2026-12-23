#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""kdclash 本地测试抓取代理 + 测试订阅链接（Python 3 标准库，无第三方依赖）。

两个本地服务：
  1) 订阅 HTTP 服务（默认 8765）：任意路径（推荐 /sub.yaml）返回包含单个 HTTP 代理节点的 Clash YAML，
     并带 subscription-userinfo 响应头（已用 / 总量 / 到期），供 kdclash「配置 → +」拉取。
  2) 本地 HTTP 捕获代理（默认 8888）：支持 CONNECT（HTTPS 隧道）与普通 HTTP 绝对 URI 转发（GET/POST 等），
     把每条请求写入捕获日志（默认 scripts/local-capture-proxy.log）。

两种接入模式：
  adb 模式（默认自动优先）：调用 `adb reverse tcp:<port> tcp:<port>` 把手机 127.0.0.1 的端口转到电脑；
      订阅 YAML 的节点 server=127.0.0.1。
  lan 模式：服务监听 0.0.0.0，订阅 YAML 的节点 server=电脑局域网 IP；手机与电脑需在同一 Wi-Fi。

用法：
  python scripts/local-capture-proxy.py                    # 自动选 adb / lan
  python scripts/local-capture-proxy.py --mode adb
  python scripts/local-capture-proxy.py --mode lan --lan-ip 192.168.10.12
  python scripts/local-capture-proxy.py --sub-port 8765 --proxy-port 8888 --log my.log

注意：这是本机验证用测试代理（能抓到经过它的明文 HTTP 请求行与 CONNECT 目标），只用于你拥有或信任的网络环境。
"""
import argparse
import os
import select
import shutil
import signal
import socket
import socketserver
import subprocess
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_LOG = os.path.join(HERE, "local-capture-proxy.log")

_SUB_INFO = (
    "upload=1048576; download=41943040; total=10737418240; expire=1835001600"
)
_NODE_NAME = "Local PC Capture"


# ----------------------------------------------------------------------------
# 日志
# ----------------------------------------------------------------------------
class CaptureLog:
    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        self._f = open(path, "a", encoding="utf-8")
        self._f.write("\n--- %s local-capture-proxy started ---\n" % time.strftime("%Y-%m-%d %H:%M:%S"))
        self._f.flush()

    def write(self, msg, echo=True):
        line = "%s %s" % (time.strftime("%H:%M:%S"), msg)
        with self.lock:
            try:
                self._f.write(line + "\n")
                self._f.flush()
            except Exception:
                pass
            if echo:
                try:
                    print("[capture] " + line, flush=True)
                except Exception:
                    pass

    def close(self):
        with self.lock:
            try:
                self._f.close()
            except Exception:
                pass


# ----------------------------------------------------------------------------
# 订阅 HTTP 服务
# ----------------------------------------------------------------------------
class SubHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    # Windows 上 SO_REUSEADDR 允许多个进程重复绑定同一端口，反而掩盖端口占用；POSIX 保留快速重启。
    allow_reuse_address = os.name != "nt"


def make_sub_handler(body_bytes):
    class SubHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _respond(self, with_body):
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(body_bytes)))
            self.send_header("subscription-userinfo", _SUB_INFO)
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if with_body:
                self.wfile.write(body_bytes)

        def do_GET(self):
            self._respond(True)

        def do_HEAD(self):
            self._respond(False)

        def do_POST(self):
            # 某些客户端会 POST 拉订阅：吞掉请求体后同样返回 YAML
            try:
                n = int(self.headers.get("Content-Length") or 0)
                if n > 0:
                    self.rfile.read(min(n, 1024 * 1024))
            except Exception:
                pass
            self._respond(True)

        def log_message(self, fmt, *args):
            # 订阅访问不写进捕获日志，避免干扰代理流量核对
            pass

    return SubHandler


def subscription_yaml(node_host, proxy_port):
    return (
        "proxies:\n"
        '  - name: "%s"\n'
        "    type: http\n"
        "    server: %s\n"
        "    port: %d\n"
        "    tls: false\n"
    ) % (_NODE_NAME, node_host, proxy_port)


# ----------------------------------------------------------------------------
# 捕获代理：CONNECT + 普通 HTTP 转发
# ----------------------------------------------------------------------------
class ConnReader:
    """带缓冲的 socket 读取器：头部按 CRLFCRLF 切分，body 支持 Content-Length / chunked。"""

    def __init__(self, sock, max_header=65536):
        self.sock = sock
        self.buf = bytearray()
        self.max_header = max_header

    def _fill(self):
        data = self.sock.recv(65536)
        if not data:
            return False
        self.buf.extend(data)
        return True

    def read_headers(self):
        while b"\r\n\r\n" not in self.buf:
            if len(self.buf) > self.max_header:
                raise ValueError("header too large")
            if not self._fill():
                return None
        i = self.buf.index(b"\r\n\r\n") + 4
        head = bytes(self.buf[:i])
        del self.buf[:i]
        return head

    def read_exact(self, n):
        while len(self.buf) < n:
            if not self._fill():
                raise ConnectionError("unexpected EOF")
        out = bytes(self.buf[:n])
        del self.buf[:n]
        return out

    def _read_line(self):
        while b"\r\n" not in self.buf:
            if len(self.buf) > self.max_header:
                raise ValueError("line too long")
            if not self._fill():
                raise ConnectionError("unexpected EOF")
        i = self.buf.index(b"\r\n") + 2
        line = bytes(self.buf[:i])
        del self.buf[:i]
        return line

    def read_chunked(self):
        out = bytearray()
        while True:
            line = self._read_line()
            out.extend(line)
            size_token = line.split(b";", 1)[0].strip()
            size = int(size_token, 16)
            if size == 0:
                while True:
                    tr = self._read_line()
                    out.extend(tr)
                    if tr in (b"\r\n", b"\n"):
                        break
                break
            out.extend(self.read_exact(size))
            out.extend(self.read_exact(2))  # chunk 结尾 CRLF
        return bytes(out)

    def take_buffer(self):
        out = bytes(self.buf)
        self.buf.clear()
        return out


def parse_host_port(target, default_port=None):
    t = target.strip()
    if t.startswith("["):
        end = t.find("]")
        if end < 0:
            raise ValueError("bad host")
        host = t[1:end]
        rest = t[end + 1:]
        if rest.startswith(":") and rest[1:]:
            return host, int(rest[1:])
        if default_port is None:
            raise ValueError("missing port")
        return host, default_port
    if t.count(":") == 1:
        host, port = t.rsplit(":", 1)
        return host, int(port)
    if default_port is not None:
        return t, default_port
    raise ValueError("bad host:port")


def relay_bidirectional(a, b, idle_timeout=30.0):
    sockets = [a, b]
    while True:
        try:
            readable, _, _ = select.select(sockets, [], [], idle_timeout)
        except (OSError, ValueError):
            return
        if not readable:
            return
        for s in readable:
            try:
                data = s.recv(65536)
            except OSError:
                return
            if not data:
                return
            other = b if s is a else a
            try:
                other.sendall(data)
            except OSError:
                return


class CaptureProxyServer(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = os.name != "nt"

    def __init__(self, addr, handler, logger, io_timeout=30.0):
        self.logger = logger
        self.io_timeout = io_timeout
        super().__init__(addr, handler)


class CaptureProxyHandler(socketserver.BaseRequestHandler):
    def handle(self):
        conn = self.request
        logger = self.server.logger
        try:
            conn.settimeout(self.server.io_timeout)
        except OSError:
            pass
        reader = ConnReader(conn)
        try:
            head = reader.read_headers()
        except Exception as e:
            logger.write("PROXY ERR header: %s" % e)
            return
        if not head:
            return
        try:
            self._handle_request(conn, reader, head, logger)
        except (socket.timeout, TimeoutError):
            pass
        except Exception as e:
            logger.write("PROXY ERR %s: %s" % (type(e).__name__, e))
        finally:
            try:
                conn.close()
            except Exception:
                pass

    def _handle_request(self, conn, reader, head, logger):
        lines = head.decode("iso-8859-1", "replace").split("\r\n")
        request_line = lines[0].strip()
        parts = request_line.split(" ")
        if len(parts) < 2:
            logger.write("PROXY ERR bad request line: %r" % request_line[:120])
            return
        method = parts[0].upper()
        target = parts[1]

        if method == "CONNECT":
            self._handle_connect(conn, reader, target, logger)
        else:
            self._handle_http(conn, reader, method, target, lines[1:], logger)

    def _handle_connect(self, conn, reader, target, logger):
        logger.write("PROXY CONNECT %s" % target)
        try:
            host, port = parse_host_port(target)
        except Exception as e:
            logger.write("PROXY ERR CONNECT %s: %s" % (target, e))
            self._send_simple(conn, 400, "Bad Request")
            return
        upstream = None
        try:
            upstream = socket.create_connection((host, port), timeout=self.server.io_timeout)
            conn.sendall(b"HTTP/1.1 200 Connection Established\r\nProxy-Agent: kdclash-capture\r\n\r\n")
            leftover = reader.take_buffer()
            if leftover:
                upstream.sendall(leftover)
            relay_bidirectional(conn, upstream, self.server.io_timeout)
        except Exception as e:
            logger.write("PROXY ERR CONNECT %s: %s" % (target, e))
            try:
                self._send_simple(conn, 502, "Bad Gateway")
            except Exception:
                pass
        finally:
            if upstream is not None:
                try:
                    upstream.close()
                except Exception:
                    pass

    def _handle_http(self, conn, reader, method, target, header_lines, logger):
        logger.write("PROXY %s %s" % (method, target))
        if not target.lower().startswith(("http://", "https://")):
            logger.write("PROXY ERR %s %s: not an absolute URI" % (method, target))
            self._send_simple(conn, 400, "Bad Request")
            return
        try:
            u = urllib.parse.urlsplit(target)
            host = u.hostname
            if not host:
                raise ValueError("missing host")
            port = u.port or (443 if u.scheme == "https" else 80)
            origin = urllib.parse.urlunsplit(("", "", u.path or "/", u.query, ""))
        except Exception as e:
            logger.write("PROXY ERR %s %s: %s" % (method, target, e))
            self._send_simple(conn, 400, "Bad Request")
            return

        # 收集转发头部：跳过 Proxy-* / Connection，统一 Connection: close 便于读完响应
        out_headers = []
        header_map = {}
        for line in header_lines:
            if not line or ":" not in line:
                continue
            k, v = line.split(":", 1)
            kl = k.strip().lower()
            header_map[kl] = v.strip()
            if kl in ("proxy-connection", "connection", "keep-alive"):
                continue
            out_headers.append("%s:%s" % (k.strip(), v))
        if "host" not in header_map:
            host_hdr = host if port in (80, 443) else "%s:%d" % (host, port)
            out_headers.append("Host: %s" % host_hdr)
        out_headers.append("Connection: close")

        # 读取请求体
        body = b""
        try:
            te = header_map.get("transfer-encoding", "").lower()
            if "chunked" in te:
                body = reader.read_chunked()
            elif "content-length" in header_map:
                n = int(header_map["content-length"] or 0)
                if n > 0:
                    body = reader.read_exact(n)
            else:
                # 无长度声明的请求（GET/HEAD 等）把已缓冲的残留一并带上
                body = reader.take_buffer()
        except Exception as e:
            logger.write("PROXY ERR %s %s body: %s" % (method, target, e))
            self._send_simple(conn, 400, "Bad Request")
            return

        upstream = None
        try:
            upstream = socket.create_connection((host, port), timeout=self.server.io_timeout)
            req = "%s %s HTTP/1.1\r\n%s\r\n\r\n" % (method, origin, "\r\n".join(out_headers))
            upstream.sendall(req.encode("iso-8859-1", "replace"))
            if body:
                upstream.sendall(body)
            while True:
                try:
                    chunk = upstream.recv(65536)
                except socket.timeout:
                    break
                if not chunk:
                    break
                conn.sendall(chunk)
        except Exception as e:
            logger.write("PROXY ERR %s %s: %s" % (method, target, e))
            try:
                self._send_simple(conn, 502, "Bad Gateway")
            except Exception:
                pass
        finally:
            if upstream is not None:
                try:
                    upstream.close()
                except Exception:
                    pass

    @staticmethod
    def _send_simple(conn, code, reason):
        body = ("%d %s\n" % (code, reason)).encode("utf-8")
        head = (
            "HTTP/1.1 %d %s\r\nContent-Type: text/plain; charset=utf-8\r\n"
            "Content-Length: %d\r\nConnection: close\r\n\r\n" % (code, reason, len(body))
        ).encode("ascii")
        conn.sendall(head + body)


# ----------------------------------------------------------------------------
# adb / 网络探测
# ----------------------------------------------------------------------------
def find_adb(explicit=None):
    if explicit:
        return explicit if os.path.isfile(explicit) or shutil.which(explicit) else None
    env_adb = os.environ.get("ADB")
    if env_adb and (os.path.isfile(env_adb) or shutil.which(env_adb)):
        return env_adb
    found = shutil.which("adb")
    if found:
        return found
    candidates = []
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env_key)
        if root:
            candidates.append(os.path.join(root, "platform-tools", "adb.exe" if os.name == "nt" else "adb"))
            candidates.append(os.path.join(root, "platform-tools", "adb"))
    local = os.environ.get("LOCALAPPDATA")
    if local:
        candidates.append(os.path.join(local, "Android", "Sdk", "platform-tools", "adb.exe"))
    candidates += [
        r"D:\ttsbuild\android-sdk\platform-tools\adb.exe",
        os.path.expanduser("~/Android/Sdk/platform-tools/adb"),
        "/usr/bin/adb",
        "/usr/local/bin/adb",
    ]
    for c in candidates:
        if c and os.path.isfile(c):
            return c
    return None


def adb_device_ready(adb):
    if not adb:
        return False
    try:
        out = subprocess.run(
            [adb, "get-state"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=6
        )
        return out.returncode == 0 and out.stdout.decode("utf-8", "replace").strip() == "device"
    except Exception:
        return False


def detect_lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        # UDP connect 不发包，只让系统选出口网卡地址
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        if ip and not ip.startswith("127."):
            return ip
    except Exception:
        pass
    finally:
        try:
            s.close()
        except Exception:
            pass
    try:
        ip = socket.gethostbyname(socket.gethostname())
        if ip and not ip.startswith("127."):
            return ip
    except Exception:
        pass
    return None


# ----------------------------------------------------------------------------
# 主流程
# ----------------------------------------------------------------------------
def print_usage_info(mode, lan_ip, sub_port, proxy_port, node_host, log_path):
    print("", flush=True)
    print("=" * 68, flush=True)
    print("  kdclash 本地测试抓取代理已启动（%s 模式）" % mode, flush=True)
    print("=" * 68, flush=True)
    if mode == "adb":
        print("订阅链接（手机端粘贴到 kdclash「配置 → +」）:", flush=True)
        print("  http://127.0.0.1:%d/sub.yaml" % sub_port, flush=True)
        print("接入方式：已执行 adb reverse tcp:%d 与 tcp:%d（USB 连接且开启调试）" % (sub_port, proxy_port), flush=True)
    else:
        host_for_url = lan_ip or node_host
        print("订阅链接（手机与电脑同一 Wi-Fi 时粘贴到 kdclash「配置 → +」）:", flush=True)
        print("  http://%s:%d/sub.yaml" % (host_for_url, sub_port), flush=True)
        print("注意：Windows 防火墙可能弹窗，需要允许 Python 的专用网络入站（TCP %d / %d）。" % (sub_port, proxy_port), flush=True)
    print("代理节点：%s -> %s:%d（type: http）" % (_NODE_NAME, node_host, proxy_port), flush=True)
    print("捕获日志：%s" % log_path, flush=True)
    print("", flush=True)
    print("使用步骤：", flush=True)
    print("  1. kdclash「配置 → +」粘贴上面的订阅链接；添加后会自动拉取节点。", flush=True)
    print("  2. 打开「VPN 全隧道」。", flush=True)
    print("  3. 「代理」页选择节点 [订阅名] %s（如默认的「节点选择」选了 AUTO，请点该节点）。" % _NODE_NAME, flush=True)
    print("  4. 手机请求会记录在捕获日志：CONNECT 显示 HTTPS 目标，普通 HTTP 显示完整 URL。", flush=True)
    print("  5. 代理页「一键测速」可看到节点延迟（取决于电脑到测试 URL 的连通性）。", flush=True)
    print("按 Ctrl+C 退出（会清理 adb reverse）。", flush=True)
    print("=" * 68, flush=True)


def main(argv=None):
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

    ap = argparse.ArgumentParser(
        description="kdclash 本地测试抓取代理 + 测试订阅链接（Python 3 标准库）"
    )
    ap.add_argument("--mode", choices=["auto", "adb", "lan"], default="auto", help="接入模式，默认 auto")
    ap.add_argument("--adb", default=None, help="adb 可执行文件路径（默认找 PATH/ADB/常见 SDK 路径）")
    ap.add_argument("--sub-port", type=int, default=8765, help="订阅 HTTP 服务端口（默认 8765）")
    ap.add_argument("--proxy-port", type=int, default=8888, help="本地捕获代理端口（默认 8888）")
    ap.add_argument("--lan-ip", default=None, help="lan 模式下写入订阅 YAML 的电脑局域网 IP（默认自动探测）")
    ap.add_argument("--log", default=DEFAULT_LOG, help="捕获日志路径（默认 scripts/local-capture-proxy.log）")
    args = ap.parse_args(argv)

    if not (1 <= args.sub_port <= 65535) or not (1 <= args.proxy_port <= 65535):
        print("端口必须在 1-65535 之间", file=sys.stderr)
        return 2
    if args.sub_port == args.proxy_port:
        print("订阅端口和代理端口不能相同", file=sys.stderr)
        return 2

    # 选择模式
    adb = find_adb(args.adb)
    mode = args.mode
    if mode == "auto":
        if adb_device_ready(adb):
            mode = "adb"
        else:
            mode = "lan"
            if not adb:
                print("[提示] 没找到 adb，自动改用局域网模式。", flush=True)
            else:
                print("[提示] adb 没有已连接设备，自动改用局域网模式。", flush=True)

    adb_reversed = []
    servers = []
    started = []
    logger = None

    try:
        # 先确保端口可用，再绑定
        if mode == "adb":
            if not adb:
                print("adb 模式需要 adb，但没找到；请用 --adb 指定 adb 路径，或改用 --mode lan。", file=sys.stderr)
                return 1
            if not adb_device_ready(adb):
                print("adb 模式需要一台已连接并授权的设备（adb get-state 不是 device）。", file=sys.stderr)
                print("请检查 USB 调试授权，或改用 --mode lan。", file=sys.stderr)
                return 1
            listen_host = "127.0.0.1"
            node_host = "127.0.0.1"
            lan_ip = None
            for port in (args.sub_port, args.proxy_port):
                try:
                    r = subprocess.run(
                        [adb, "reverse", "tcp:%d" % port, "tcp:%d" % port],
                        stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=10
                    )
                except Exception as e:
                    print("执行 adb reverse 失败：%s" % e, file=sys.stderr)
                    raise
                if r.returncode != 0:
                    msg = (r.stderr or r.stdout).decode("utf-8", "replace").strip()
                    print("adb reverse tcp:%d 失败：%s" % (port, msg), file=sys.stderr)
                    raise RuntimeError("adb reverse failed")
                adb_reversed.append(port)
        else:
            listen_host = "0.0.0.0"
            lan_ip = args.lan_ip or detect_lan_ip()
            if not lan_ip:
                print("无法自动探测局域网 IP，请用 --lan-ip 指定电脑的局域网地址。", file=sys.stderr)
                return 1
            node_host = lan_ip

        logger = CaptureLog(args.log)

        sub_body = subscription_yaml(node_host, args.proxy_port).encode("utf-8")
        try:
            sub_server = SubHTTPServer((listen_host, args.sub_port), make_sub_handler(sub_body))
        except OSError as e:
            logger.write("订阅端口 %d 无法监听：%s" % (args.sub_port, e), echo=False)
            print("订阅端口 %d 已被占用或不可用：%s" % (args.sub_port, e), file=sys.stderr)
            return 1
        servers.append(sub_server)

        try:
            proxy_server = CaptureProxyServer((listen_host, args.proxy_port), CaptureProxyHandler, logger)
        except OSError as e:
            logger.write("代理端口 %d 无法监听：%s" % (args.proxy_port, e), echo=False)
            print("代理端口 %d 已被占用或不可用：%s" % (args.proxy_port, e), file=sys.stderr)
            return 1
        servers.append(proxy_server)

        for srv in servers:
            t = threading.Thread(target=srv.serve_forever, name="capture-server", daemon=True)
            t.start()
            started.append(srv)

        print_usage_info(mode, lan_ip, args.sub_port, args.proxy_port, node_host, args.log)

        stop = threading.Event()

        def _sig(_signum, _frame):
            stop.set()

        try:
            signal.signal(signal.SIGINT, _sig)
            if hasattr(signal, "SIGTERM"):
                signal.signal(signal.SIGTERM, _sig)
        except Exception:
            pass

        while not stop.is_set():
            time.sleep(0.2)
        return 0
    except KeyboardInterrupt:
        return 0
    except RuntimeError as e:
        print("启动失败：%s" % e, file=sys.stderr)
        return 1
    finally:
        for srv in servers:
            try:
                if srv in started:
                    srv.shutdown()
                srv.server_close()
            except Exception:
                pass
        if adb:
            for port in adb_reversed:
                try:
                    subprocess.run(
                        [adb, "reverse", "--remove", "tcp:%d" % port],
                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=6
                    )
                except Exception:
                    pass
        if logger is not None:
            logger.write("local-capture-proxy stopped")
            logger.close()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(0)
