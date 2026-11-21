# SPDX-License-Identifier: Apache-2.0
"""Line-exact sample checks with the real, pinned opengrep: in the positive samples of the rules whose shapes were
widened (the `_LOG` logger, the websocket loop, request reads, `/` and `joinpath`, os.exec*/popen), every line marked
`# hit` fires and no other line does. A dead pattern alternative turns this red; the per-file samples test does not."""

import json
import tempfile
from pathlib import Path

import common
import pytest
import real_tools
import sast

from test_sast_samples import canonical

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

SAMPLES = sast.HERE / "tests" / "rule-samples"
MARKED = ("wayfinch.log-secret-named-value", "wayfinch.taint-untrusted-to-path", "wayfinch.taint-untrusted-to-command")


def fired_lines(sample: Path) -> set[tuple[str, int]]:
    with tempfile.TemporaryDirectory(prefix="sast-lines-") as tmp, common.verified_copy("opengrep") as binary:
        target = Path(tmp) / "sample.py"
        target.write_text(sample.read_text(encoding="utf-8"), encoding="utf-8")
        argv = sast.build_argv(binary, canonical(Path(tmp)), [str(target)])
        done = common.run_tool(argv, sast.scan_env(Path(tmp)), 120)
    assert done.returncode == 0, done.stderr
    return {(item["check_id"], item["start"]["line"]) for item in json.loads(done.stdout)["results"]}


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("rule_id", MARKED)
def test_every_marked_line_fires_and_no_other(rule_id: str) -> None:
    sample = SAMPLES / f"{rule_id}.pos.py.txt"
    lines = sample.read_text(encoding="utf-8").split("\n")
    expected = {(rule_id, number) for number, line in enumerate(lines, 1) if line.endswith("# hit")}
    assert len(expected) >= 4
    assert fired_lines(sample) == expected
