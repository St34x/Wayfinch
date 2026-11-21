# SPDX-License-Identifier: Apache-2.0
"""Real, pinned opengrep over request shapes the Developer's samples do not use: the taint rules (4, 5) and the logging
rule (6) fire on each `# hit` line below and on no other line. The shapes in `GAPS` are real handler idioms the rules
missed until T1.208c round 2 (QA F2/F3); each must now fire its rule on its last line and nothing else."""

import functools
import json
import tempfile
from pathlib import Path

import common
import pytest
import real_tools
import sast

from test_sast_samples import canonical

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

PATH, COMMAND, LOG = (
    f"wayfinch.{name}" for name in ("taint-untrusted-to-path", "taint-untrusted-to-command", "log-secret-named-value")
)

COVERED = """import logging
import os
import shutil
import subprocess
from pathlib import Path

log = logging.getLogger("x")


async def handler(request, websocket, self):
    open(f"/srv/{request.match_info['n']}")  # hit path
    open(self.request.query["q"])  # hit path
    Path(request.rel_url.query["a"])  # hit path
    data = await request.json()
    open(data["p"])  # hit path
    os.open(request.headers["x"], 0)  # hit path
    shutil.copy(request.query["a"], "/tmp/x")  # hit path
    Path("/srv") / f"{request.query['a']}.txt"  # hit path
    async for m in websocket:
        os.system(m.data)  # hit command
    os.execv("/bin/sh", ["sh", request.query["c"]])  # hit command
    subprocess.run(["x", request.query["a"]])  # hit command
    open(Path(request.query["a"]).name)
    open(os.path.basename(request.query["a"]))
    open("/srv/fixed")
    async for other in stream:
        open(other)
    Path(cfg.root) / "a"
    log.info(f"{user} {token}")  # hit log
    logging.error("bad %s", self.token)  # hit log
    self.log.info(token)  # hit log
    self._logger.error(api_key)  # hit log
    log.info("count %d", token_count)
    log.info("x", token[:4])
"""

GAPS = {
    "query.getone": (PATH, 'open(request.query.getone("a"))'),
    "query.getall": (PATH, 'open(request.query.getall("a")[0])'),
    "headers.getone": (PATH, 'open(request.headers.getone("a"))'),
    "ws.receive with a timeout": (PATH, "msg = await ws.receive(timeout=5)\nopen(msg.data)"),
    "ws.receive_str with a timeout": (PATH, "open(await ws.receive_str(timeout=5))"),
    "request.json with loads": (PATH, "open((await request.json(loads=fast))['p'])"),
    "request.query_string": (PATH, "open(request.query_string)"),
    "request.path": (PATH, "open(request.path)"),
    "request.path through a name": (COMMAND, "p = request.path\nos.system(p)"),
    "os.remove": (PATH, 'os.remove(request.match_info["n"])'),
    "os.rename": (PATH, 'os.rename(request.match_info["n"], "/srv/x")'),
    "os.makedirs": (PATH, 'os.makedirs(request.match_info["n"])'),
    "os.unlink": (PATH, 'os.unlink(request.match_info["n"])'),
    "io.open": (PATH, 'io.open(request.match_info["n"])'),
    "logger from getLogger": (LOG, "logging.getLogger(__name__).info(token)"),
    "format spec in the f-string": (LOG, 'log.info(f"got {token!r}")'),
}


@functools.cache
def fired(source: str) -> frozenset[tuple[str, int]]:
    with tempfile.TemporaryDirectory(prefix="sast-edge-") as tmp, common.verified_copy("opengrep") as binary:
        target = Path(tmp) / "sample.py"
        target.write_text(source, encoding="utf-8")
        done = common.run_tool(
            sast.build_argv(binary, canonical(Path(tmp)), [str(target)]), sast.scan_env(Path(tmp)), 120
        )
    assert done.returncode == 0, done.stderr
    return frozenset((item["check_id"], item["start"]["line"]) for item in json.loads(done.stdout)["results"])


@pytest.mark.usefixtures("real_opengrep")
def test_every_covered_shape_fires_on_its_line_and_no_safe_line_fires() -> None:
    marks = {"path": PATH, "command": COMMAND, "log": LOG}
    expected = set()
    for number, line in enumerate(COVERED.split("\n"), 1):
        if "# hit " in line:
            expected.add((marks[line.rsplit("# hit ", 1)[1]], number))
    assert {pair for pair in fired(COVERED) if pair[0] in marks.values()} == expected


def gap_source(body: str) -> str:
    return "import io\nimport logging\nimport os\n\n\nasync def handler(request, ws, token):\n" + "".join(
        f"    {line}\n" for line in body.split("\n")
    )


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("name", sorted(GAPS))
def test_formerly_missed_shapes_fire_their_rule_on_the_last_line(name: str) -> None:
    rule, body = GAPS[name]
    last = 6 + body.count("\n") + 1
    assert fired(gap_source(body)) == {(rule, last)}, name


SLICES = ("open(request.path[1:])", 'open(request.query["a"][1:])', 'x = request.query["a"]\nopen(x[1:])')


@pytest.mark.parametrize("line", SLICES)
@pytest.mark.xfail(strict=True, reason="residual: a slice drops the taint of any source (opengrep 1.31 probe)")
def test_residual_a_slice_of_a_source_is_not_tainted(line: str) -> None:
    assert fired(gap_source(line))
