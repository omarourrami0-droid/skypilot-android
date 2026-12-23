"""A tunnel to the APIs of Gemini and OpenAI and to nothing else. It sees only encrypted traffic. A second start ends at once: the port is taken."""

import socket
import socketserver
import sys
import threading

ALLOWED = ("generativelanguage.googleapis.com:443", "api.openai.com:443")


def pump(a, b):
    try:
        while data := a.recv(65536):
            b.sendall(data)
    except OSError:
        pass
    finally:
        for s in (a, b):
            try:
                s.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


class Tunnel(socketserver.BaseRequestHandler):
    def handle(self):
        head = b""
        while b"\r\n\r\n" not in head and len(head) < 8192:
            part = self.request.recv(4096)
            if not part:
                return
            head += part
        words = head.split(b"\r\n", 1)[0].decode("latin-1").split()
        if len(words) < 2 or words[0] != "CONNECT" or words[1] not in ALLOWED:
            self.request.sendall(b"HTTP/1.1 403 Forbidden\r\n\r\n")
            return
        host, port = words[1].split(":")
        with socket.create_connection((host, int(port)), timeout=20) as out:
            out.settimeout(None)
            self.request.sendall(b"HTTP/1.1 200 OK\r\n\r\n")
            threading.Thread(target=pump, args=(out, self.request), daemon=True).start()
            pump(self.request, out)


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


Server(("127.0.0.1", int(sys.argv[1])), Tunnel).serve_forever()
