# SPDX-License-Identifier: Apache-2.0
"""The test-security make target (mk/security.mk) run in a scratch directory: no test files is exit 2, a failing test
is not swallowed, a passing one is exit 0."""

import subprocess
import sys
from pathlib import Path

FRAGMENT = Path(__file__).resolve().parents[3] / "mk" / "security.mk"


def make_test_security(cwd: Path) -> subprocess.CompletedProcess[str]:
    argv = ["make", "-f", str(FRAGMENT), f"PY={sys.executable}", "test-security"]
    return subprocess.run(argv, cwd=cwd, capture_output=True, text=True, check=False, timeout=120)


def write_test(cwd: Path, name: str, body: str) -> None:
    tests = cwd / "tools" / "security" / "tests"
    tests.mkdir(parents=True, exist_ok=True)
    (tests / name).parent.mkdir(parents=True, exist_ok=True)
    (tests / name).write_text(body, encoding="utf-8")


def test_no_test_files_is_exit_2_with_a_message(tmp_path: Path) -> None:
    done = make_test_security(tmp_path)
    assert done.returncode == 2
    assert "no tools/security/tests/test_*.py found" in done.stderr


def test_a_tests_directory_without_test_files_is_exit_2(tmp_path: Path) -> None:
    write_test(tmp_path, "helper.py", "X = 1\n")
    write_test(tmp_path, "notes.txt", "not a test\n")
    assert make_test_security(tmp_path).returncode == 2


def test_a_test_file_in_a_subdirectory_does_not_count_as_found(tmp_path: Path) -> None:
    write_test(tmp_path, "sub/test_deep.py", "def test_x():\n    assert True\n")
    assert make_test_security(tmp_path).returncode == 2


def test_a_passing_test_file_is_exit_0(tmp_path: Path) -> None:
    write_test(tmp_path, "test_ok.py", "def test_ok():\n    assert True\n")
    done = make_test_security(tmp_path)
    assert done.returncode == 0, done.stdout + done.stderr
    assert "1 passed" in done.stdout


def test_a_failing_test_file_makes_the_target_fail(tmp_path: Path) -> None:
    write_test(tmp_path, "test_bad.py", "def test_bad():\n    assert False\n")
    done = make_test_security(tmp_path)
    assert done.returncode != 0
    assert "1 failed" in done.stdout


def test_a_collection_error_makes_the_target_fail(tmp_path: Path) -> None:
    write_test(tmp_path, "test_broken.py", "import module_that_does_not_exist\n")
    assert make_test_security(tmp_path).returncode != 0


def test_a_file_that_collects_no_tests_does_not_pass_silently(tmp_path: Path) -> None:
    """pytest exits 5 when nothing is collected; the target must not turn that into success."""
    write_test(tmp_path, "test_empty.py", "X = 1\n")
    assert make_test_security(tmp_path).returncode != 0


def test_the_committed_fragment_is_listed_in_the_test_targets() -> None:
    text = FRAGMENT.read_text(encoding="utf-8")
    assert "TEST_TARGETS += test-security-fetch test-security" in text
