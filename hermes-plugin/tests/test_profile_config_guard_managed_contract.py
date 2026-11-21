# SPDX-License-Identifier: Apache-2.0
"""Contract test of the Hermes behaviour behind ``profile_config_guard.refuse_special_managed_files`` (T1.332, T1.45
pin-bump list).

The guard takes the managed-scope directory from Hermes' public ``hermes_cli.managed_scope.get_managed_dir`` and stats
``MANAGED_FILES`` in it, because ``load_managed_config`` / ``load_managed_env`` read exactly those two files of that
directory (``_cached_read`` stats, then ``read_text``). This test runs the pinned Hermes (``.local/venv314``; skipped
with a reason when it is absent, as ``test_config_check_live``) and compares:

* ``get_managed_dir()`` with ``$HERMES_MANAGED_DIR`` (set, an existing directory) and with ``None`` when the variable
  names a directory that does not exist (no ``/etc/hermes`` fallback then);
* that importing ``hermes_cli.managed_scope`` (all the guard imports of it) does not import ``hermes_cli.config``,
  which reads the managed files;
* the paths the two loaders hand to ``_cached_read`` (stubbed, so nothing opens) with ``MANAGED_FILES`` in that
  directory, and that the default directory is still ``/etc/hermes``.

A Hermes bump that adds or renames a file in ``load_managed_config`` / ``load_managed_env`` or moves the directory
fails here, instead of a FIFO hanging the check again. A new loader for a third file, or a new direct read of the
managed directory elsewhere (``env_loader`` reads ``<managed>/.env`` itself), is not seen by this test.
"""

from __future__ import annotations

import json
import subprocess
import tempfile
from pathlib import Path

from glasses.profile_config_guard import MANAGED_FILES

from conftest import PLUGIN_ROOT
from test_config_check_live import WORKTREE, hermes_python

CHILD = """
import json, os, sys
from pathlib import Path
from hermes_cli import managed_scope

config_loaded = "hermes_cli.config" in sys.modules  # it reads the managed files at import: must stay unloaded

reads = []
managed_scope._cached_read = lambda path, cache, parse: reads.append(str(path))
managed_scope.load_managed_config()
managed_scope.load_managed_env()
chosen = managed_scope.get_managed_dir()
os.environ["HERMES_MANAGED_DIR"] = os.environ["HERMES_MANAGED_DIR"] + "-absent"
print(json.dumps({
    "config_loaded": config_loaded,
    "chosen": str(chosen),
    "reads": reads,
    "absent": managed_scope.get_managed_dir(),
    "default": str(managed_scope._DEFAULT_MANAGED_DIR),
}))
"""


def test_the_guard_stats_the_directory_and_files_the_pinned_managed_scope_reads():
    base = WORKTREE / ".local" / "hh-t1332"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        managed = Path(tmp) / "managed"
        managed.mkdir()
        script = Path(tmp) / "managed_child.py"
        script.write_text(CHILD, encoding="utf-8")
        env = {"PATH": "/usr/bin:/bin", "HOME": tmp, "HERMES_HOME": tmp, "HERMES_MANAGED_DIR": str(managed)}
        proc = subprocess.run(
            [str(hermes_python()), str(script)],
            cwd=tmp,
            env={**env, "PYTHONPATH": str(PLUGIN_ROOT)},
            capture_output=True,
            text=True,
            timeout=120,
            check=False,
        )
        assert proc.returncode == 0, proc.stderr[-2000:]
        facts = json.loads(proc.stdout.splitlines()[-1])
        assert facts["config_loaded"] is False, "importing hermes_cli.managed_scope now loads hermes_cli.config"
        assert facts["chosen"] == str(managed), facts
        assert sorted(facts["reads"]) == sorted(str(managed / name) for name in MANAGED_FILES), facts
    assert facts["absent"] is None, facts
    assert facts["default"] == "/etc/hermes", facts
