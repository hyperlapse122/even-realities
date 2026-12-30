"""Correlate loopback native test-driver results with the initiating request."""

from collections import deque
from concurrent.futures import Future
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import secrets
from threading import Condition, Thread

from catalog import decode_json, require


class DriverChannel:
    """Each local run gets an isolated endpoint. Only the first reply settles a request."""

    def __init__(self):
        self._condition = Condition()
        self._next_seq = 1
        self._closed = False
        self._pending = {}
        self._prefix = "/" + secrets.token_urlsafe(24)
        self._queue = deque()
        self._server = ThreadingHTTPServer(("127.0.0.1", 0), _Receiver)
        self._server.channel = self
        self.url = f"http://127.0.0.1:{self._server.server_port}{self._prefix}"
        self._thread = Thread(target=self._server.serve_forever, args=(0.05,), daemon=True)
        self._thread.start()

    def send(self, command):
        require(isinstance(command, dict) and isinstance(command.get("op"), str)
                and "seq" not in command, "Invalid driver command")
        with self._condition:
            require(not self._closed, "Result channel closed")
            require(len(self._pending) < 256, "Too many pending commands")
            seq = self._next_seq
            payload = json.dumps({"seq": seq, **command}, allow_nan=False).encode()
            self._next_seq += 1
            result = Future()
            result.add_done_callback(lambda _: self._discard(seq))
            self._pending[seq] = result
            self._queue.append((seq, payload))
            self._condition.notify()
            return result

    def _discard(self, seq):
        with self._condition:
            self._pending.pop(seq, None)
            self._queue = deque(item for item in self._queue if item[0] != seq)

    def _next(self):
        with self._condition:
            self._condition.wait_for(lambda: self._queue or self._closed, timeout=5)
            return self._queue.popleft()[1] if self._queue else None

    def _accept(self, data):
        result = decode_json(data.decode("utf-8"), "driver response")
        seq = result.get("seq") if isinstance(result, dict) else None
        require(type(seq) is int and 1 <= seq <= 2**53 - 1, "Invalid request sequence")
        with self._condition:
            waiter = self._pending.pop(seq, None)
        if waiter is not None and waiter.set_running_or_notify_cancel():
            waiter.set_result(result)

    def close(self):
        with self._condition:
            if self._closed:
                return
            self._closed = True
            self._queue.clear()
            pending = tuple(self._pending.values())
            self._pending.clear()
            self._condition.notify_all()
        for result in pending:
            result.cancel()
        self._server.shutdown()
        self._server.server_close()
        self._thread.join()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


class _Receiver(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def log_message(self, *_):
        # The path contains a short-lived per-run capability.
        pass

    def _reply(self, status, data=b""):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        channel = self.server.channel
        if self.path != channel._prefix + "/next":
            return self._reply(404)
        data = channel._next()
        self._reply(200, data) if data else self._reply(204)

    def do_POST(self):
        channel = self.server.channel
        if self.path != channel._prefix + "/result":
            return self._reply(404)
        try:
            require(len(self.headers.get_all("Content-Length", [])) == 1
                    and "Transfer-Encoding" not in self.headers, "Expected a length")
            size = int(self.headers["Content-Length"])
            require(1 <= size <= 16 * 1024 * 1024, "Invalid result size")
            data = self.rfile.read(size)
            require(len(data) == size, "Truncated result")
            channel._accept(data)
        except (ValueError, RecursionError, TimeoutError):
            return self._reply(400)
        self._reply(200, b'{"ok":true}')
