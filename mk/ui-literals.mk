# SPDX-License-Identifier: Apache-2.0
# No-literal gate for the phone UI (T1.368b, design system section 9.9): tools/quality/check_ui_literals.py fails on a
# numeric dp/sp, a radius, colour or font literal in the phone Kotlin sources and resource XML, and on a reserved security
# role used outside the safe composables; existing findings sit in tools/quality/ui-literals-baseline.txt (ratchet).
# Runs its own tests first (the lexer, every rule, the baseline, the real tree; none found = fail).
# Standalone: make -f mk/ui-literals.mk PY=.local/venv-dev/bin/python check-ui-literals
PY ?= .local/venv-dev/bin/python

.PHONY: check-ui-literals
TEST_TARGETS += check-ui-literals

#: check-ui-literals — the dp, sp, radius, colour and font literal forms its checker lists in the phone UI sources (known gaps: tools/quality/README.md), reserved roles only in the safe composables
check-ui-literals:
	@set -- tools/quality/tests/test_check_ui_literals*.py tools/quality/tests/test_kotlin_lexer.py; [ -f "$$1" ] || { echo "check-ui-literals: no tools/quality/tests/test_check_ui_literals*.py" >&2; exit 2; }; mkdir -p .local/pytest-tmp && $(PY) -m pytest --basetemp=.local/pytest-tmp/check-ui-literals "$$@" -q -p no:cacheprovider
	$(PY) tools/quality/check_ui_literals.py
