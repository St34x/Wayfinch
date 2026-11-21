# SPDX-License-Identifier: Apache-2.0
"""The refusal lines of ``glasses-admin list`` as the tests expect them, written out as literals (not derived from
the module): which file, what kind of refusal (missing / not readable as this user / malformed), the error type."""

from __future__ import annotations

MISSING = "is missing - the signer has not published it (RegistryMissingError)"
DENIED = (
    "is not readable as this user, or its owner or mode is wrong (RegistryPermissionError) - "
    "run list as the plugin's user (a member of the signer's group)"
)
CORRUPT = "is malformed, too large or not a regular file (RegistryCorruptError)"
SEEN_HINT = " - the plugin replaces it at the next device login"
_TAILS = {"RegistryMissingError": MISSING, "RegistryPermissionError": DENIED, "RegistryCorruptError": CORRUPT}


def refusal(name: str, error: str) -> str:
    """The whole stdout of a refused run: *name* is the file, *error* the error type shown in the line."""
    hint = SEEN_HINT if name == "last-seen.json" and error == "RegistryCorruptError" else ""
    return f"error: list: {name} {_TAILS[error]}{hint}\n"
