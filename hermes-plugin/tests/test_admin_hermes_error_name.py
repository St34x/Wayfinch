# SPDX-License-Identifier: Apache-2.0
"""T1.331 part E: the module or attribute name of an ``ImportError`` / ``AttributeError`` raised inside Hermes goes
through ``shown_path`` (the one escaper) before it reaches the live-check error line."""

from __future__ import annotations

import pytest

from glasses import admin


def test_a_control_sequence_in_an_import_error_name_is_escaped():
    line = admin._hermes_error(ImportError("boom", name="x\x1b[2Ky"))
    assert line.startswith("hermes: cannot read the Hermes configuration (ImportError: x\\x1b[2Ky) ")
    assert "\x1b" not in line


def test_an_attribute_error_name_is_escaped_and_a_newline_cannot_forge_a_line():
    exc = AttributeError("boom", name="a\nerror: forged\u2028b")
    line = admin._hermes_error(exc)
    assert "(AttributeError: a\\x0aerror: forged\\u2028b)" in line
    assert "\n" not in line


@pytest.mark.parametrize("name", ["user:pw@host", "https://TOKEN123"])
def test_a_name_that_could_hold_credentials_is_still_left_out(name):
    line = admin._hermes_error(ImportError("boom", name=name))
    assert "(ImportError)" in line
    assert "pw" not in line
    assert "TOKEN123" not in line


def test_a_plain_module_name_is_unchanged():
    assert "(ImportError: yaml.nodes)" in admin._hermes_error(ImportError("boom", name="yaml.nodes"))
