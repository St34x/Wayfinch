# SPDX-License-Identifier: Apache-2.0
"""T1.331 QA, parts B and E: the ``state_dir`` line of ``config check --live`` is built from the raw config string
(a ``//`` the config wrote stays; ``@`` and ``://`` mask the whole path in the warning, in the error lines and in both
repair hints; control characters are escaped), and an ``ImportError`` / ``AttributeError`` name raised inside Hermes
reaches the live error line only through the escaper."""

from __future__ import annotations

import io

import pytest

from glasses import admin

from test_admin_state_dir_mask import run_live
from test_config_check_live_fakes import write_home

NAMES = {
    "escape-sequence": "x\x1b[2Ky",
    "newline-forged-line": "a\nerror: forged",
    "bidi": "a\u202eb",
    "c1-nel": "a\x85b\x9bc",
    "line-separator": "a\u2028b",
    "lone-surrogate": "a\udcffb",
    "backslash": "a\\x1bb",
}


def test_a_double_slash_the_config_wrote_is_printed_as_written(tmp_path):
    _code, output = run_live(tmp_path, "/srv//plain/st")
    assert "glasses.state_dir: /srv//plain/st does not exist yet — create it with mkdir -m 700 /srv//plain/st" in output


@pytest.mark.parametrize(
    "state_dir", ["/srv/x\x1b[2Jy/st", "/srv/a\nerror: forged/st", "/srv/\u202e/st", "/srv/\u0085/st"]
)
def test_a_control_character_in_the_state_dir_is_refused_by_validation_and_never_printed_raw(tmp_path, state_dir):
    code, output = run_live(tmp_path, state_dir)
    assert code == 1
    assert "glasses.state_dir: must be an absolute path without surrounding whitespace or control characters" in output
    assert all(ch.isprintable() or ch == "\n" for ch in output), repr(output)
    assert output.count("\n") == len(output.splitlines())  # a newline in the value forges no extra line
    assert len([line for line in output.splitlines() if "state_dir" in line]) == 1


def test_a_wrong_mode_error_on_a_url_shaped_directory_masks_the_path_and_the_chmod_hint(tmp_path):
    odd = tmp_path / "https:" / "TOKEN123"  # exists as <tmp>/https:/TOKEN123; the config says <tmp>/https://TOKEN123
    odd.mkdir(parents=True)
    odd.chmod(0o755)
    code, output = run_live(tmp_path, f"{tmp_path}/https://TOKEN123")
    assert "TOKEN123" not in output
    assert "has mode 0755" in output
    assert "(chmod 700 <path not shown" in output
    assert code == 1


def test_a_state_dir_that_is_a_file_is_masked_when_it_holds_an_at_sign(tmp_path):
    victim = tmp_path / "user:pw@host"
    victim.write_text("", encoding="utf-8")
    code, output = run_live(tmp_path, str(victim))
    assert "user:pw@host" not in output
    assert "glasses.state_dir: <path not shown: it contains '@' or '://'> is not a directory" in output
    assert code == 1


def live_error_for(tmp_path, exc):
    home = write_home(tmp_path / "home")

    def hermes(_cfg):
        raise exc

    probes = admin.Probes(
        port_free=lambda _h, _p: True, resolves=lambda _h: True, hermes=hermes, owns_home=lambda _p: True
    )
    out = io.StringIO()
    code = admin.main(["config", "check", "--live", "--hermes-home", str(home)], {"HOME": str(tmp_path)}, out, probes)
    return code, out.getvalue()


@pytest.mark.parametrize("kind", [ImportError, AttributeError])
@pytest.mark.parametrize("name", NAMES.values(), ids=NAMES.keys())
def test_a_hostile_hermes_error_name_reaches_the_live_output_escaped_on_one_line(tmp_path, kind, name):
    code, output = live_error_for(tmp_path, kind("boom", name=name))
    lines = [line for line in output.splitlines() if "cannot read the Hermes configuration" in line]
    assert len(lines) == 1, output
    assert lines[0].startswith("error: hermes: cannot read the Hermes configuration (")
    assert all(ch.isprintable() or ch == "\n" for ch in output), repr(output)
    assert code == 1


def test_a_hermes_error_name_with_an_at_sign_or_url_is_left_out_whole(tmp_path):
    for name in ("pkg@evil", "https://TOKEN123/x"):
        _code, output = live_error_for(tmp_path / name.replace("/", "_"), ImportError("boom", name=name))
        assert "(ImportError)" in output
        assert "evil" not in output
        assert "TOKEN123" not in output
