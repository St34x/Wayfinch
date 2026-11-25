<!-- SPDX-License-Identifier: Apache-2.0 -->
# Deployment examples

Neutral examples of everything a host needs beyond installing the app and the plugin. Every value is a generic
example (`example.com` hosts, the default lane `assistant`, placeholder chat ids); your real values stay in your own
config. Each example folder has a README that says what a fresh install needs and which part is planned. The rule
behind this folder: [ENGINEERING.md §11](../../ENGINEERING.md#11-reuse-on-a-fresh-install).

- [config.example.yaml](config.example.yaml): the glasses platform in a Hermes `config.yaml` (lanes, edge socket,
  voice, hand-off guard, `reply.quote_max_chars` for replies to a message: no edge change, the quote rides in the
  existing `msg.in`); keys in the [configuration reference](../../docs/reference/config.md).
- [reply-channels/](reply-channels/README.md): where answers and hand-off results go (default: the app); router
  profile prompt excerpt, a Kanban sweep job and its schedule, the planned plugin settings.
- [attachments/](attachments/README.md): files from the phone chat to the agent and back; the edge `/files/` location
  for the host admin and the plugin's `attachments.*` settings.
