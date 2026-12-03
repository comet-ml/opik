"""
Threads do not survive `fork()`. Connection resources cached in the parent have no
streamer threads in a forked child, so a child that reused them would queue messages
that are never sent. The real fork runs in a subprocess, so the pytest process never
forks while its own threads are running.
"""

import json
import os
import subprocess
import sys
import textwrap

import pytest

FORK_SCRIPT = textwrap.dedent(
    """
    import gzip
    import http.server
    import json
    import os
    import threading

    received = []

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
            if self.headers.get("Content-Encoding") == "gzip":
                body = gzip.decompress(body)
            for trace in json.loads(body or b"{}").get("traces", []):
                received.append(trace["name"])
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(b"{}")

        def log_message(self, *args):
            pass

        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(b"{}")

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    os.environ["OPIK_URL_OVERRIDE"] = (
        "http://127.0.0.1:%d/api" % server.server_address[1]
    )

    import multiprocessing

    import opik

    parent_client = opik.Opik()
    parent_client.trace(name="parent-trace")
    parent_client.flush(timeout=10)

    def child(connection):
        child_client = opik.Opik()
        # Ending the client inherited from the parent must not tear down the
        # child's own connection resources.
        parent_client.end(timeout=1, flush=False)
        child_client.trace(name="child-trace")
        connection.send(child_client.flush(timeout=10))
        connection.close()

    context = multiprocessing.get_context("fork")
    parent_end, child_end = context.Pipe()
    process = context.Process(target=child, args=(child_end,))
    process.start()
    child_flushed = parent_end.recv()
    process.join(timeout=30)
    print(json.dumps({"child_flushed": child_flushed, "received": sorted(received)}))
    """
)


@pytest.mark.skipif(not hasattr(os, "fork"), reason="os.fork is not available")
def test_fork__client_created_in_parent__child_traces_reach_backend():
    env = dict(
        os.environ,
        OPIK_API_KEY="",
        OPIK_WORKSPACE="default",
        OPIK_CONFIG_PATH=os.devnull,
        OPIK_ANALYTICS_ENABLE="false",
        NO_PROXY="127.0.0.1",
    )
    completed = subprocess.run(
        [sys.executable, "-c", FORK_SCRIPT],
        capture_output=True,
        text=True,
        timeout=120,
        env=env,
    )

    assert completed.returncode == 0, completed.stderr
    result = json.loads(completed.stdout.strip().splitlines()[-1])
    assert result == {
        "child_flushed": True,
        "received": ["child-trace", "parent-trace"],
    }
