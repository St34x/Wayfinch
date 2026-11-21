# SPDX-License-Identifier: Apache-2.0
"""T1.331 part B: ``config check --live`` masks ``glasses.state_dir`` on the raw config string. ``Path`` collapses
``//``, so the ``@`` / ``://`` test on ``str(Path(...))`` let ``/srv/https://TOKEN123/st`` through as
``/srv/https:/TOKEN123/st``. Validation still accepts such a path (it may be legitimate)."""

from __future__ import annotations

import io

import pytest
import yaml

from glasses import admin

GOOD = admin.ProfileFacts("local", "", frozenset({"web"}), frozenset({"web"}), 0, 300)


def run_live(tmp_path, state_dir):
    extra = {"public_url": "wss://glasses.example.com/ws", "lanes": ["assistant", "work"]}
    if state_dir is not None:
        extra["state_dir"] = state_dir
    config = {"gateway": {"platforms": {"glasses": {"enabled": True, "extra": extra}}}}
    (tmp_path / "config.yaml").write_text(yaml.safe_dump(config), encoding="utf-8")
    facts = admin.HermesFacts(frozenset({"default", "work"}), {"work": "work"}, {"default": GOOD, "work": GOOD})
    probes = admin.Probes(
        port_free=lambda _h, _p: True, resolves=lambda _h: True, hermes=lambda _cfg: facts, owns_home=lambda _p: True
    )
    out = io.StringIO()
    code = admin.main(
        ["config", "check", "--live", "--hermes-home", str(tmp_path)], {"HOME": str(tmp_path)}, out, probes
    )
    return code, out.getvalue()


@pytest.mark.parametrize(
    ("state_dir", "secret"),
    [
        ("/srv/https://TOKEN123/st", "TOKEN123"),
        ("/srv/user:pw@host/st", "pw"),
        ("/srv/a//https://TOKEN123", "TOKEN123"),
    ],
)
def test_a_state_dir_with_a_url_or_credentials_is_not_printed(tmp_path, state_dir, secret):
    code, output = run_live(tmp_path, state_dir)
    assert secret not in output
    assert "glasses.state_dir: <path not shown: it contains '@' or '://'> does not exist yet" in output
    assert "mkdir -m 700 <path not shown" in output
    assert code == 0  # a missing state dir is a warning


def test_a_plain_absolute_state_dir_is_printed_unchanged(tmp_path):
    _code, output = run_live(tmp_path, "/srv/plain/st")
    assert "glasses.state_dir: /srv/plain/st does not exist yet — create it with mkdir -m 700 /srv/plain/st" in output


def test_the_default_state_dir_under_the_home_is_printed(tmp_path):
    _code, output = run_live(tmp_path, None)
    assert f"glasses.state_dir: {tmp_path}/glasses" in output
