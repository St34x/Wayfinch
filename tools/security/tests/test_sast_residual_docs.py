# SPDX-License-Identifier: Apache-2.0
"""The false negatives of the rules have one list, the `sast.py` docstring; the taint rule header and the README point
to it instead of keeping a second, diverging list (T1.208c r2 item 10)."""

import sast

HEADER = [
    line
    for line in (sast.HERE / "rules" / "taint.yaml").read_text(encoding="utf-8").split("rules:\n", 1)[0].split("\n")
    if line
]
DOC = " ".join(str(sast.__doc__).split())


def test_the_taint_header_points_to_the_one_list_and_keeps_none_of_its_own() -> None:
    assert "the one list is the docstring of tools/security/sast.py" in " ".join(HEADER)
    assert len(HEADER) <= 4, HEADER
    assert not any(word in line for line in HEADER for word in ("must be named", "intraprocedural", "Residual"))


def test_the_readme_points_to_the_docstring_only() -> None:
    readme = " ".join((sast.HERE / "README.md").read_text(encoding="utf-8").split())
    assert "listed once in the `sast.py` docstring (`rules/taint.yaml` points there)" in readme


def test_the_docstring_names_every_pinned_residual() -> None:
    for residual in ("`request.path[1:]`", "`.items()`/`getattr`", "intraprocedural", "`n / tainted`", "`setattr`"):
        assert residual in DOC, residual
    assert "no direct `sys.stderr`/file `write`" in DOC  # rule 6 misses a non-logger writer
    assert "`path`, `path_qs`" in DOC  # request.path is a source
