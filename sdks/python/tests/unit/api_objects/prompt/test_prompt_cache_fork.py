"""
Threads do not survive `fork()`. A forked child inherits the prompts its parent cached
but not the thread that refreshes them, so it has to start its own. The real fork runs
in a subprocess, so the pytest process never forks while its own threads are running.
"""

import json
import os
import subprocess
import sys
import textwrap

import pytest

FORK_SCRIPT = textwrap.dedent(
    """
    import http.server
    import json
    import multiprocessing
    import os
    import threading
    import time

    published = {"template": "v1"}  # the same for every prompt

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            self.rfile.read(int(self.headers.get("Content-Length", 0)))
            prompt_version = {
                "id": "version-id",
                "prompt_id": "prompt-id",
                "template": published["template"],
                "type": "mustache",
                "template_structure": "text",
            }
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps(prompt_version).encode())

        do_GET = do_POST

        def log_message(self, *args):
            pass

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    os.environ["OPIK_URL_OVERRIDE"] = (
        "http://127.0.0.1:%d/api" % server.server_address[1]
    )

    import opik
    from opik import httpx_client

    # A child waits for its parent's connections to expire before it refreshes.
    httpx_client.KEEPALIVE_EXPIRY_SECONDS = 1

    def child(connection):
        client = opik.Opik()

        def read_until(name, expected):
            deadline = time.monotonic() + 15
            template = client.get_prompt(name).prompt
            while template != expected and time.monotonic() < deadline:
                time.sleep(0.05)
                template = client.get_prompt(name).prompt
            return template

        for expected in ("v1", "v2", "v3"):
            connection.recv()
            connection.send(read_until("greeting", expected))
        # First read since the fork, when the refresh thread is already running.
        connection.send(read_until("farewell", "v3"))
        connection.close()

    client = opik.Opik()
    parent_templates = [client.get_prompt(n).prompt for n in ("greeting", "farewell")]

    context = multiprocessing.get_context("fork")
    parent_end, child_end = context.Pipe()
    process = context.Process(target=child, args=(child_end,))
    process.start()
    child_end.close()  # so that recv() fails instead of hanging if the child dies

    child_templates = []
    for template in ("v1", "v2", "v3"):
        published["template"] = template
        parent_end.send("published")
        child_templates.append(parent_end.recv())
    child_templates.append(parent_end.recv())
    process.join(timeout=30)

    print(json.dumps({"parent": parent_templates, "child": child_templates}))
    """
)


@pytest.mark.skipif(not hasattr(os, "fork"), reason="os.fork is not available")
def test_fork__prompts_cached_in_parent__child_receives_new_versions():
    env = dict(
        os.environ,
        OPIK_API_KEY="",
        OPIK_WORKSPACE="default",
        OPIK_CONFIG_PATH=os.devnull,
        OPIK_ANALYTICS_ENABLE="false",
        OPIK_PROMPT_CACHE_TTL_SECONDS="1",
        NO_PROXY="127.0.0.1",
    )
    completed = subprocess.run(
        [sys.executable, "-c", FORK_SCRIPT],
        capture_output=True,
        text=True,
        timeout=90,
        env=env,
    )

    assert completed.returncode == 0, completed.stderr
    result = json.loads(completed.stdout.strip().splitlines()[-1])
    assert result == {"parent": ["v1", "v1"], "child": ["v1", "v2", "v3", "v3"]}
