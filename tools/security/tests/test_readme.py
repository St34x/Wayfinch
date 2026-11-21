# SPDX-License-Identifier: Apache-2.0
"""The module README of tools/security states what the wiring does today: no line over 120 characters (D208e-3) and
the three facts a first-time user needs (the umbrella target, the one network step, the platforms)."""

from pathlib import Path

README = Path(__file__).resolve().parents[1] / "README.md"


def test_no_line_of_the_readme_is_longer_than_120_characters() -> None:
    long = [n for n, line in enumerate(README.read_text(encoding="utf-8").splitlines(), 1) if len(line) > 120]
    assert long == []


def test_the_readme_names_the_umbrella_target_the_first_run_and_the_platforms() -> None:
    text = README.read_text(encoding="utf-8")
    assert "`make security`" in text and "secret-scan" in text and "`make test`" in text
    assert "make security-fetch" in text and "Linux only" in text
