# SPDX-License-Identifier: Apache-2.0
"""The plugin as the gateway sees it: the validate_config and is_connected hooks, check_fn, registration and
the manifest.

No Hermes import anywhere (enforced by conftest.py).
"""

from __future__ import annotations

from types import SimpleNamespace

import pytest
import yaml

import glasses
from glasses import config as gcfg


def pc(extra=None, enabled=True):
    """A stand-in for Hermes' PlatformConfig (only the attributes the plugin reads)."""
    return SimpleNamespace(enabled=enabled, extra=extra)


# --------------------------------------------------------------------------------------------
# the gateway hooks validate_config and is_connected
# --------------------------------------------------------------------------------------------


def test_validate_config_accepts_dict_and_object(no_allow_all):
    assert glasses.validate_config(pc({})) is True
    assert glasses.validate_config(pc(None)) is True
    assert glasses.validate_config({"extra": {"bridge_port": 9000}}) is True
    assert glasses.validate_config({"extra": {"bridge_port": 0}}) is False


def test_validate_config_never_raises(no_allow_all):
    assert glasses.validate_config(object()) is True  # no extra attribute -> defaults
    assert glasses.validate_config(pc(42)) is False


@pytest.mark.parametrize("value", ["1", "true", "yes", "operator"])
def test_allow_all_switch_refuses_config(monkeypatch, value):
    monkeypatch.setenv("GLASSES_ALLOW_ALL_USERS", value)
    assert glasses.validate_config(pc({})) is False


def test_allow_all_empty_is_ignored(monkeypatch):
    monkeypatch.setenv("GLASSES_ALLOW_ALL_USERS", "")
    assert glasses.validate_config(pc({})) is True


def test_validate_config_logs_reasons(caplog, no_allow_all):
    with caplog.at_level("WARNING"):
        assert glasses.validate_config(pc({"bridge_port": 0})) is False
    assert "bridge_port:" in caplog.text and "1-65535" in caplog.text


def test_is_connected(no_allow_all):
    assert glasses.is_connected(pc({}, enabled=True)) is True
    assert glasses.is_connected(pc({}, enabled=False)) is False
    assert glasses.is_connected(pc({"bridge_port": 0}, enabled=True)) is False


# --------------------------------------------------------------------------------------------
# check_fn
# --------------------------------------------------------------------------------------------


def test_check_requirements_is_passive_and_bool(monkeypatch):
    assert glasses.check_requirements() in (True, False)
    seen = []

    def fake_find_spec(name):
        seen.append(name)
        return None if name == "cryptography" else object()

    monkeypatch.setattr(glasses.importlib.util, "find_spec", fake_find_spec)
    assert glasses.check_requirements() is False
    assert set(seen) <= {"aiohttp", "jsonschema", "cryptography"}
    monkeypatch.setattr(glasses.importlib.util, "find_spec", lambda name: object())
    assert glasses.check_requirements() is True


# --------------------------------------------------------------------------------------------
# registration with the gateway
# --------------------------------------------------------------------------------------------

# PlatformEntry fields at the pinned Hermes bf0203a794 (gateway/platform_registry.py:43-177);
# register_platform() forwards extra kwargs to PlatformEntry and unknown keys raise TypeError.
PLATFORM_ENTRY_FIELDS = {
    "name",
    "label",
    "adapter_factory",
    "check_fn",
    "validate_config",
    "ensure_deps_fn",
    "is_connected",
    "required_env",
    "install_hint",
    "setup_fn",
    "source",
    "plugin_name",
    "allowed_users_env",
    "allow_all_env",
    "max_message_length",
    "pii_safe",
    "emoji",
    "allow_update_command",
    "platform_hint",
    "env_enablement_fn",
    "apply_yaml_config_fn",
    "cron_deliver_env_var",
    "parse_target_ref_fn",
    "validate_target_ref_fn",
    "send_message_handler",
    "standalone_sender_fn",
    "trusted_inbound",
    "display_tier",
    "display_overrides",
    "shared_env_prefixes",
    "config_connected_fn",
    "allow_bots_env",
    "own_policy_env",
    "group_allowed_chats_env",
    "allowlist_suppresses_pairing",
    "target_ref_syntax_fn",
    "standalone_send",
    "dashboard_label",
    "dashboard_description",
    "docs_url",
    "dashboard_env_vars",
    "dashboard_required_env",
    "env_value_rules",
    "env_overrides",
    "env_enable_credentials",
}


class FakeCtx:
    def __init__(self):
        self.calls = []
        self.hooks = []

    def register_hook(self, hook_name, callback):
        self.hooks.append((hook_name, callback))

    def register_platform(
        self,
        name,
        label,
        adapter_factory,
        check_fn,
        validate_config=None,
        required_env=None,
        install_hint="",
        **entry_kwargs,
    ):
        self.calls.append(
            dict(
                name=name,
                label=label,
                adapter_factory=adapter_factory,
                check_fn=check_fn,
                validate_config=validate_config,
                required_env=required_env,
                install_hint=install_hint,
                **entry_kwargs,
            )
        )
        return object()


def registered():
    ctx = FakeCtx()
    glasses.register(ctx)
    assert len(ctx.calls) == 1
    return ctx.calls[0]


def test_register_platform_glasses():
    call = registered()
    assert call["name"] == "glasses"
    assert call["label"]
    assert callable(call["adapter_factory"])
    assert call["check_fn"] is glasses.check_requirements
    assert call["validate_config"] is glasses.validate_config
    assert call["is_connected"] is glasses.is_connected
    assert call["allowed_users_env"] == "GLASSES_ALLOWED_USERS"
    # Never registered: the gateway honours a registered allow_all_env per event (authz_mixin.py:667-670).
    assert "allow_all_env" not in call
    # Likewise trusted_inbound: an entry with it admits every sender before any allowlist
    # (authz_mixin.py:653-656); Hermes refuses it only for core platform names (plugins.py:798-799).
    assert "trusted_inbound" not in call
    assert call["max_message_length"] == gcfg.MAX_MESSAGE_LENGTH
    assert isinstance(call["platform_hint"], str) and call["platform_hint"].strip()
    assert call["allow_update_command"] is False
    assert call["required_env"] == []


def test_register_uses_only_known_platform_entry_fields():
    assert set(registered()) <= PLATFORM_ENTRY_FIELDS


STATUS_HOOK_NAMES = [
    "pre_llm_call",
    "pre_tool_call",
    "post_tool_call",
    "pre_approval_request",
    "post_approval_response",
    "on_stream_start",
    "api_request_error",
    "post_api_request",
]


def test_register_hooks_the_hand_off_guard_first_then_the_eight_status_hooks():
    from glasses import handoff_guard, status_wiring

    ctx = FakeCtx()
    glasses.register(ctx)
    # The guard is registered first, then the status callbacks in the documented order (T1.351c), then the
    # reply-channel line as a second pre_llm_call callback (it returns the turn line; the status one returns None).
    from glasses import reply_channel_io

    assert [name for name, _ in ctx.hooks] == ["pre_tool_call", *STATUS_HOOK_NAMES, "pre_llm_call"]
    assert ctx.hooks[0] == ("pre_tool_call", handoff_guard.pre_tool_call)
    assert [cb for _, cb in ctx.hooks[1:-1]] == [status_wiring.CALLBACKS[n] for n in STATUS_HOOK_NAMES]
    assert ctx.hooks[-1] == ("pre_llm_call", reply_channel_io.pre_llm_call)
    assert all(cb is not handoff_guard.pre_tool_call for _, cb in ctx.hooks[1:])


def test_platform_hint_is_generic():
    hint = registered()["platform_hint"].lower()
    assert "glasses" in hint
    for word in ("telegram", "operator"):
        assert word not in hint


def test_register_does_not_import_adapter_or_hermes():
    import sys

    sys.modules.pop("glasses.adapter", None)
    registered()
    assert "glasses.adapter" not in sys.modules


# --------------------------------------------------------------------------------------------
# manifest
# --------------------------------------------------------------------------------------------


def test_manifest(plugin_dir):
    text = (plugin_dir / "plugin.yaml").read_text()
    assert text.splitlines()[0] == "# SPDX-License-Identifier: Apache-2.0"
    manifest = yaml.safe_load(text)
    assert manifest["name"] == "glasses"
    assert manifest["kind"] == "platform"
    assert manifest["version"]
    assert manifest["requires_env"] == []
    names = [e["name"] for e in manifest.get("optional_env", [])]
    assert "GLASSES_ALLOWED_USERS" in names
    assert "GLASSES_ALLOW_ALL_USERS" not in names  # documented as never set, never prompted for


def test_source_files_carry_spdx(plugin_dir):
    for path in sorted(plugin_dir.glob("*.py")):
        first = path.read_text().splitlines()[0]
        assert first == "# SPDX-License-Identifier: Apache-2.0", path.name
