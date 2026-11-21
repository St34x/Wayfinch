# SPDX-License-Identifier: Apache-2.0
"""In-process limiter of temporary-key mints (T1.165a; T1.452: optional, off by default).

One limiter per process, across all devices; checked before every spawn of the mint child (a 401 retry counts).
Sliding windows over monotonic time. The limits come from ``voice.mint.per_minute`` / ``per_hour``; 0 = no limit,
the default: a talk renews its key every ~35-45 s, so the former fixed 30 per hour refused a 20-minute conversation.
The operator may set either (e.g. ``PER_MINUTE`` / ``PER_HOUR``, the former values) to bound what a compromised phone
can cost on the provider account.
"""

from __future__ import annotations

import time
from collections import deque
from collections.abc import Callable

PER_MINUTE = 5  # the former fixed values (T1.165a), now only an example setting
PER_HOUR = 30
MINUTE_S = 60.0
HOUR_S = 3600.0


class MintLimiter:
    def __init__(self, clock: Callable[[], float] = time.monotonic, per_minute: int = 0, per_hour: int = 0) -> None:
        self._clock, self._per_minute, self._per_hour = clock, per_minute, per_hour
        self._spawns: deque[float] = deque()

    def try_acquire(self) -> bool:
        """Record one spawn and return True, or return False (nothing recorded) when a set window is full."""
        now = self._clock()
        while self._spawns and now - self._spawns[0] >= HOUR_S:
            self._spawns.popleft()
        last_minute = sum(1 for t in self._spawns if now - t < MINUTE_S)
        if 0 < self._per_minute <= last_minute or 0 < self._per_hour <= len(self._spawns):
            return False
        self._spawns.append(now)
        return True
