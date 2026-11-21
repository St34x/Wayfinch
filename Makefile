# SPDX-License-Identifier: Apache-2.0
# Developer entry point.
#   make test          secret scan + every test target that a fragment in mk/*.mk appends to TEST_TARGETS
#   make secret-scan   pinned gitleaks over the working tree and the history of HEAD (tools/secret-scan.sh)
#   make security      secret scan + SAST + dependency audit (part of make test; first run: make security-fetch)
#   make venv          (re)build the Python test venv $(VENV) from requirements-dev.txt
# Fragments: see mk/README.md. Only this file defines the wiring; components add mk/<name>.mk.

PY ?= .local/venv-dev/bin/python
PYTHON ?= python3
VENV ?= .local/venv-dev
TEST_TARGETS :=

-include $(sort $(wildcard mk/*.mk))

.DEFAULT_GOAL := help
.PHONY: help test secret-scan venv android-apk

#: help — list the top-level targets and the `TEST_TARGETS` that `make test` runs
help:
	@echo "make test         secret scan + fragment test targets:$(if $(strip $(TEST_TARGETS)), $(strip $(TEST_TARGETS)), (none))"
	@echo "make secret-scan  gitleaks (pinned + checksum-verified) over working tree and history"
	@echo "make security     secret scan + SAST (opengrep) + dependency audit (OSV-Scanner); needs the fetched scanners, see tools/security/README.md"
	@echo "make venv         build $(VENV) from requirements-dev.txt with $(PYTHON)"
	@echo "make android-apk  release APK (APP_ID=<id> sets the applicationId); signed only with all four RELEASE_* values, see docs/building-android.md"

#: test — the secret scan plus every target a fragment appends to `TEST_TARGETS`
test: secret-scan $(TEST_TARGETS)
	@echo "make test: OK (secret-scan$(if $(strip $(TEST_TARGETS)), $(strip $(TEST_TARGETS))))"

#: secret-scan — pinned, checksum-verified gitleaks over the working tree and the history of HEAD
secret-scan:
	sh tools/secret-scan.sh

#: venv — (re)build the Python test venv (VENV, default .local/venv-dev) from the hash-pinned requirements-dev.txt
venv:
	$(PYTHON) -m venv $(VENV)
	$(VENV)/bin/python -m pip install --disable-pip-version-check --require-hashes --only-binary :all: \
		-r requirements-dev.txt

#: android-apk — release APK (`:app:assembleRelease` + `:app:checkReleaseApk`, pinned wrapper, dependency verification); signed only when all four RELEASE_* values are set, else unsigned; APP_ID=<id> sets the applicationId (needs a JDK and ANDROID_HOME; not in `make test`)
android-apk:
	@command -v java >/dev/null 2>&1 || [ -x "$$JAVA_HOME/bin/java" ] || { echo "android-apk: needs JAVA_HOME or java on PATH" >&2; exit 2; }
	@[ -n "$$ANDROID_HOME" ] || { echo "android-apk: needs ANDROID_HOME" >&2; exit 2; }
	cd android && ./gradlew --no-daemon :app:assembleRelease :app:checkReleaseApk$(if $(APP_ID), '-PappId=$(APP_ID)')
