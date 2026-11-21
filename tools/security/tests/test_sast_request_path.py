# SPDX-License-Identifier: Apache-2.0
"""Real, pinned opengrep: `request.path` as a taint source (T1.208c round 2). It keeps its taint through attribute
chains, calls and f-strings, other `.path` attributes (`self.path`, `os.path`, `sys.path`) are not sources, and the
slice shapes and `request.url.path` stay pinned as residuals (strict xfail)."""

import pytest
import real_tools

from test_sast_request_shapes import COMMAND, PATH, fired, gap_source

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

TAINTED = {
    "self.request.path": (PATH, "open(self.request.path)"),
    "request.rel_url.path": (PATH, "open(request.rel_url.path)"),
    "self.request.rel_url.path": (PATH, "open(self.request.rel_url.path)"),
    "method on the path": (PATH, "open(request.path.strip())"),
    "lstrip on the path": (PATH, 'open(request.path.lstrip("/"))'),
    "index of the path": (PATH, "open(request.path[0])"),
    "concatenation": (PATH, 'open("/srv" + request.path)'),
    "f-string": (PATH, 'open(f"/srv{request.path}")'),
    "split then index": (PATH, 'open(request.path.split("/")[-1])'),
    "replace": (PATH, 'open(request.path.replace("..", ""))'),
    "str()": (PATH, "open(str(request.path))"),
    "name then method": (PATH, "p = request.path\nopen(p.strip())"),
    "command f-string": (COMMAND, 'os.system(f"ls {request.path}")'),
    "raw_path": (PATH, "open(request.raw_path)"),
}
NOT_SOURCES = ("open(self.path)", "open(args.path)", "open(os.path.join(cfg.root, 'a'))", "open(sys.path[0])")
RESIDUALS = (
    "open(request.path[:-1])",
    "open(request.path[::-1])",
    'open(request.path[1:] + "x")',
    "p = request.path[1:]\nopen(p)",
    "open(request.url.path)",
)


def source(body: str) -> str:
    return gap_source("ws = 1\n" + body).replace("(request, ws, token)", "(request, self, args, cfg)")


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("name", sorted(TAINTED))
def test_request_path_keeps_its_taint_through_the_shape(name: str) -> None:
    rule, body = TAINTED[name]
    line = 6 + 1 + body.count("\n") + 1  # def line 6, `ws = 1` 7, then the body
    assert fired(source(body)) == {(rule, line)}, name


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("body", NOT_SOURCES)
def test_other_path_attributes_are_not_a_taint_source(body: str) -> None:
    assert not fired(source(body))


@pytest.mark.parametrize("body", RESIDUALS)
@pytest.mark.xfail(strict=True, reason="residual: a slice or `request.url.path` is not tainted (opengrep 1.31 probe)")
def test_residual_slice_and_url_path_shapes_are_not_tainted(body: str) -> None:
    assert fired(source(body))
