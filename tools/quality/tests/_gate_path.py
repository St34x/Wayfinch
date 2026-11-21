# SPDX-License-Identifier: Apache-2.0
"""Imported first by the no-literal gate tests: puts tools/quality on sys.path (checkers import each other)."""

import sys
from pathlib import Path

QUALITY = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(QUALITY))
