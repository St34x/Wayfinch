# SPDX-License-Identifier: Apache-2.0
"""Shared helpers of the security runners (stdlib only, Python 3.11 floor).

Exit codes of every runner: 0 clean, 1 findings or triage problems, 2 the scan cannot be trusted. Any
`SecurityError` ends in 2. Pins come from pins.txt (same validation as fetch.sh); a scanner binary only runs from a
private copy that was hashed against its pin. The cache directory is trusted only to be user-writable: a writer can
swap a file between fetch.sh's hash check and its move (the check before chmod narrows that window, it does not close
it), so verified_copy hashes the copy it runs, never the cache path. Override parameters of verified_copy are
keyword-only. A killed fetch.sh run leaves its temp file (delete it by hand).
"""

import contextlib
import hashlib
import os
import re
import shutil
import signal
import stat
import subprocess
import tempfile
from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from pathlib import Path
from typing import NamedTuple

EXIT_OK = 0
EXIT_FINDING = 1
EXIT_ERROR = 2

RUN_TIMEOUT_S = 600
GIT_TIMEOUT_S = 60
REAP_TIMEOUT_S = 5
# The only PATH a child gets, and the only place git is looked up. Meant for Linux (platform_key refuses other
# systems): git must live in /usr/bin or /bin. On macOS /usr/bin/git is the Xcode command line tools shim (never
# Homebrew's git; without the tools it fails with an install message), on NixOS-like layouts git is not found at all.
# Both end in a SecurityError (exit 2); the caller's PATH is never a fallback.
SAFE_PATH = "/usr/bin:/bin"
# Triage rules: expiry horizon per verdict, warning window, reason length.
ACCEPTED_MAX_DAYS = 90
FALSE_POSITIVE_MAX_DAYS = 365
EXPIRY_WARN_DAYS = 14
REASON_MIN = 20
REASON_MAX = 400

REPO = Path(__file__).resolve().parents[2]
PINS_FILE = Path(__file__).resolve().with_name("pins.txt")
TOOLS = ("opengrep", "osv-scanner")
PLATFORMS = ("linux_arm64", "linux_x64")
_CPU_KEYS = {"x86_64": "linux_x64", "amd64": "linux_x64", "aarch64": "linux_arm64", "arm64": "linux_arm64"}
_VERSION = re.compile(r"v[0-9]+\.[0-9]+\.[0-9]+", re.ASCII)
_ASSET = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]*", re.ASCII)
_SHA256 = re.compile(r"[0-9a-f]{64}", re.ASCII)
# pins.txt is read like fetch.sh's awk: lines end at "\n" only, blank and comment lines match `[ \t]*(#.*)?`, columns
# are split on runs of blanks and tabs. Every other character (CR, NBSP, VT, FF) stays inside a field and fails it.
_BLANK_OR_COMMENT = re.compile(r"[ \t]*(#.*)?", re.ASCII)
_BLANKS = re.compile(r"[ \t]+", re.ASCII)


class SecurityError(Exception):
    """The scan cannot be trusted: the runner prints the message and exits 2."""


class Pin(NamedTuple):
    tool: str
    version: str
    platform: str
    asset: str
    sha256: str


class ToolResult(NamedTuple):
    returncode: int
    stdout: str
    stderr: str


def printable(text: str) -> str:
    """`text` with every non-printable character and the backslash escaped (`\\n`, `\\x1b`), so a crafted file name or
    tool message cannot split or forge an output line."""
    return "".join(char if char.isprintable() and char != "\\" else repr(char)[1:-1] for char in text)


def platform_key(system: str | None = None, machine: str | None = None) -> str:
    """`linux_x64` or `linux_arm64` for this machine (or the given uname values); anything else is an error."""
    uname = os.uname()
    system = uname.sysname if system is None else system
    machine = uname.machine if machine is None else machine
    key = _CPU_KEYS.get(machine) if system == "Linux" else None
    if key is None:
        raise SecurityError(f"no pin for platform {system}/{machine}: only Linux x86_64 and aarch64 are supported")
    return key


def _parse_pin(number: int, line: str) -> Pin:
    where = f"pins.txt line {number}"
    fields = _BLANKS.split(line.strip(" \t"))
    if len(fields) != 5:
        raise SecurityError(f"{where}: expected 5 columns: tool version platform asset sha256")
    tool, version, platform, asset, digest = fields
    if tool not in TOOLS:
        raise SecurityError(f"{where}: unknown tool {tool}")
    if not _VERSION.fullmatch(version):
        raise SecurityError(f"{where}: bad version {version}")
    if platform not in PLATFORMS:
        raise SecurityError(f"{where}: unknown platform {platform}")
    if not _ASSET.fullmatch(asset):
        raise SecurityError(f"{where}: bad asset name {asset}")
    if not _SHA256.fullmatch(digest):
        raise SecurityError(f"{where}: sha256 must be 64 lowercase hex digits")
    return Pin(tool, version, platform, asset, digest)


def read_pins(path: Path = PINS_FILE) -> dict[tuple[str, str], Pin]:
    """pins.txt as {(tool, platform): Pin}; a duplicate, two versions of a tool or a missing platform is an error."""
    try:
        text = path.read_bytes().decode("utf-8")  # bytes: read_text would turn CR and CRLF into "\n"
    except (OSError, UnicodeDecodeError) as exc:
        raise SecurityError(f"cannot read pins file {path}: {exc}") from exc
    pins: dict[tuple[str, str], Pin] = {}
    versions: dict[str, str] = {}
    for number, line in enumerate(text.split("\n"), 1):
        if _BLANK_OR_COMMENT.fullmatch(line):
            continue
        pin = _parse_pin(number, line)
        if (pin.tool, pin.platform) in pins:
            raise SecurityError(f"pins.txt line {number}: duplicate pin for {pin.tool} {pin.platform}")
        if versions.setdefault(pin.tool, pin.version) != pin.version:
            raise SecurityError(f"pins.txt line {number}: {pin.tool} is pinned at two versions")
        pins[(pin.tool, pin.platform)] = pin
    for tool in TOOLS:
        if any((tool, platform) not in pins for platform in PLATFORMS):
            raise SecurityError(f"pins.txt: {tool} needs a linux_arm64 and a linux_x64 pin")
    return pins


def tools_dir(top: Path, env: Mapping[str, str] | None = None) -> Path:
    """`SECURITY_TOOLS_DIR` when set and not empty, else `<repo top>/.local/tools`."""
    override = (os.environ if env is None else env).get("SECURITY_TOOLS_DIR", "")
    return Path(override) if override else top / ".local" / "tools"


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _cached_binary(pin: Pin, tools: Path) -> Path:
    cache = tools / pin.tool / pin.version / pin.asset
    if not os.path.lexists(cache):
        raise SecurityError(f"{cache} is missing: run `make security-fetch` (network)")
    if cache.is_symlink() or not cache.is_file():
        raise SecurityError(f"{cache} is not a regular file (a symlink or directory is refused)")
    return cache


@contextmanager
def verified_copy(
    tool: str, *, tools: Path | None = None, pins: Path | None = None, key: str | None = None
) -> Iterator[Path]:
    """Copy the cached binary of `tool` into a private 0700 dir, hash the COPY against the pin, make it executable
    (0500) only after the hash matched, yield its path and remove the dir on exit. The cache path is never trusted or
    run: a file swapped after the copy cannot run. Any OSError of the copy steps is a SecurityError."""
    platform = platform_key() if key is None else key
    pin = read_pins(PINS_FILE if pins is None else pins).get((tool, platform))
    if pin is None:
        raise SecurityError(f"no pin for {tool} on {platform}")
    source = _cached_binary(pin, tools_dir(REPO) if tools is None else tools)
    try:
        workdir = Path(tempfile.mkdtemp(prefix="security-"))
    except OSError as exc:
        raise SecurityError(f"cannot make a private directory for the {tool} copy: {exc}") from exc
    try:
        target = _hashed_copy(source, workdir, pin)
        yield target
    finally:
        shutil.rmtree(workdir, ignore_errors=True)


def _hashed_copy(source: Path, workdir: Path, pin: Pin) -> Path:
    """Copy `source` into `workdir`, compare the copy with the pin, then (and only then) make it executable."""
    target = workdir / pin.asset
    try:
        workdir.chmod(stat.S_IRWXU)
        shutil.copyfile(source, target)
        actual = _sha256_file(target)
        if actual != pin.sha256:
            raise SecurityError(f"{pin.asset}: sha256 {actual} does not match the pin {pin.sha256}")
        target.chmod(stat.S_IRUSR | stat.S_IXUSR)
    except OSError as exc:
        raise SecurityError(f"cannot make a verified copy of {source}: {exc}") from exc
    return target


def child_env(tmp: Path, osv_db: Path) -> dict[str, str]:
    """The environment of a scanner child, built from scratch: nothing is inherited, no tokens, no proxy."""
    return {
        "PATH": SAFE_PATH,
        "HOME": str(tmp),
        "XDG_CACHE_HOME": str(tmp / ".cache"),
        "XDG_CONFIG_HOME": str(tmp / ".config"),
        "XDG_DATA_HOME": str(tmp / ".local" / "share"),
        "XDG_STATE_HOME": str(tmp / ".local" / "state"),
        "SEMGREP_SEND_METRICS": "off",
        "SEMGREP_ENABLE_VERSION_CHECK": "0",
        "OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY": str(osv_db),
    }


def run_tool(
    argv: Sequence[str], env: Mapping[str, str], timeout: float = RUN_TIMEOUT_S, errors: str = "replace"
) -> ToolResult:
    """Run a fixed argv without a shell. A non-zero exit is returned; a timeout or a start failure is an error. Output
    is decoded with `errors`: `surrogateescape` where the bytes must round-trip (a git file name)."""
    if not argv:
        raise SecurityError("run_tool: empty argv")
    try:
        done = subprocess.Popen(  # noqa: S603 - fixed argv, no shell
            list(argv),
            env=dict(env),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            errors=errors,
            start_new_session=True,
        )
    except OSError as exc:
        raise SecurityError(f"cannot run {argv[0]}: {exc}") from exc
    try:
        stdout, stderr = done.communicate(timeout=timeout)
    except BaseException as exc:
        drained = _kill_group(done)
        if isinstance(exc, subprocess.TimeoutExpired):
            held = "" if drained else " (a helper outside its process group still holds the pipes)"
            raise SecurityError(f"{argv[0]} timed out after {timeout:g} s{held}") from exc
        raise
    # Helpers that outlive the scanner (and closed the pipes) die with its group. The leader is reaped by now; the group
    # id cannot be reused while a member lives, so the residual is a pid that wrapped round with the group empty.
    _kill_group(done, reap=False)
    return ToolResult(done.returncode, stdout, stderr)


def _kill_group(child: "subprocess.Popen[str]", reap: bool = True) -> bool:
    """Kill the child's whole process group (it leads its own session). With `reap`, wait up to REAP_TIMEOUT_S for the
    child and its pipes: False when a helper that left the group (setsid) still holds them (the pipes are closed)."""
    with contextlib.suppress(ProcessLookupError):
        os.killpg(child.pid, signal.SIGKILL)
    if not reap:
        return True
    try:
        child.communicate(timeout=REAP_TIMEOUT_S)
    except subprocess.TimeoutExpired:
        for pipe in (child.stdout, child.stderr):
            if pipe is not None:
                pipe.close()
        with contextlib.suppress(subprocess.TimeoutExpired):  # SIGKILLed: only a leader stuck in the kernel can linger
            child.wait(timeout=1)
        return False
    return True


def _git_program() -> str:
    git = shutil.which("git", path=SAFE_PATH)
    if git is None:
        raise SecurityError(f"git is not installed (looked in {SAFE_PATH})")
    return git


def _git(cwd: Path, args: Sequence[str]) -> str:
    """Run git in `cwd` from the fixed PATH and without any GIT_* variable: the repository (GIT_DIR, ...), the pathspec
    switches (GIT_GLOB_PATHSPECS, ...), the config files and the exec path never come from the caller. HOME and XDG_*
    stay, so `safe.directory` in the user's own config still works. The global and repository config still apply, and
    some git commands start programs named there: `diff`, `grep` and `log -p` run drivers and hooks, and even
    `ls-files` runs `core.fsmonitor` (so every call passes `-c core.fsmonitor=false`). A new git command needs its own
    review line before it is added."""
    git = _git_program()
    env = {name: value for name, value in os.environ.items() if not name.startswith("GIT_")}
    env["PATH"] = SAFE_PATH
    argv = [git, "-c", "core.fsmonitor=false", "-C", str(cwd), *args]
    result = run_tool(argv, env, GIT_TIMEOUT_S, errors="surrogateescape")  # a non-UTF-8 file name keeps its bytes
    if result.returncode != 0:
        raise SecurityError(f"git {args[0]} failed in {cwd}: {result.stderr.strip()}")
    return result.stdout


def repo_top(root: Path) -> Path:
    """The top of the git work tree at `root`; a subdirectory (even a gitignored one) is refused."""
    lines = _git(root, ["rev-parse", "--show-toplevel", "--show-prefix"]).split("\n")
    if len(lines) < 2 or not lines[0]:
        raise SecurityError(f"git rev-parse gave no work tree top for {root}")
    if lines[1]:
        raise SecurityError(f"{root} is not the top of a git work tree (top: {lines[0]})")
    return Path(lines[0]).resolve()


def git_files(top: Path, patterns: Sequence[str]) -> list[str]:
    """Tracked files matching the git pathspecs, sorted. A failing git is an error, never an empty list, and neither is
    a match of nothing: a caller that may legitimately match nothing catches the SecurityError."""
    if not patterns:
        raise SecurityError("git_files: no pattern given")
    names = sorted(name for name in _git(top, ["ls-files", "-z", "--", *patterns]).split("\0") if name)
    if not names:
        raise SecurityError(f"git ls-files matched no file in {top} for {' '.join(patterns)}")
    return names
