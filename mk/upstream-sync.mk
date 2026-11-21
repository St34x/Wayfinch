# SPDX-License-Identifier: Apache-2.0
# Vendored-driver import check (T1.84): tools/upstream-sync/verify-import.sh proves the copied files equal the pinned
# upstream blobs apart from the documented header lines, package rewrite and listed hunks; its tests plant one defect per case.
# Offline (recorded hashes and the hunks listed in UPSTREAM.md), no JDK, no network. It checks the work tree.
# UPSTREAM_IMPORT_REV stays empty: modified files are checked through the hunks of UPSTREAM.md; set it to a commit
# only to check that commit instead of the work tree.
# Standalone: make -f mk/upstream-sync.mk check-upstream-import
UPSTREAM_IMPORT_REV ?=

.PHONY: check-upstream-import
TEST_TARGETS += check-upstream-import

#: check-upstream-import — the vendored G2 driver equals the pinned upstream files apart from the documented changes (offline; its tests plant one defect per case)
check-upstream-import:
	sh tools/upstream-sync/tests/test_verify_import.sh
	sh tools/upstream-sync/verify-import.sh $(if $(UPSTREAM_IMPORT_REV),--rev $(UPSTREAM_IMPORT_REV))
