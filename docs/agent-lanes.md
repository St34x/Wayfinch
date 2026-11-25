<!-- SPDX-License-Identifier: Apache-2.0 -->
# Setup note: lanes for more Hermes profiles (agent names on the phone)

For the operator who runs the Hermes gateway as root or as its service user. It lists the config keys that give the
phone lanes to more profiles next to the front desk (here `default` and `work`), so the phone can write to each and
label every answer with the profile that wrote it (`msg.out.agent`, `welcome.agents`:
[protocol](../protocol/README.md), "Agent names"). Every value below is an example (lane and profile names,
`example.com`); keep your real values in your own config, or in the gitignored `deploy/local/` of your checkout. Keys,
bounds and defaults: [configuration reference](reference/config.md); a whole example config:
`deploy/examples/config.example.yaml`.

The server keeps the ceiling: a phone reaches a lane only when the lane is in the plugin's `lanes` (step 1), is routed
to a profile this gateway serves (step 2) and is one of the phone's own lanes (step 4). Nothing on the phone widens
that; the plugin refuses everything else with `lane_forbidden` or `lane_unrouted`.

## 1. Glasses plugin: the lanes (Hermes `config.yaml` of the home that runs the gateway)

```yaml
gateway:
  platforms:
    glasses:
      extra:
        public_url: wss://glasses.example.com/ws
        lanes: [assistant, default, work]   # the front-desk lane plus one lane per profile, each listed by name
        home_lane: assistant               # unchanged: a message without a lane still goes to the front desk
        agents:                            # optional: the phone's label and description of each lane (below)
          name: {work: Work}
          about: {work: Builds and fixes the code}
```

`lanes` is the global allowlist: a `msg.in` on a lane outside it, or outside the phone's own lanes (step 4), is
refused `lane_forbidden`. The plugin never fills it from the profiles the gateway serves: list every lane.

`agents` (optional): per lane a label (`name`, 1-64 characters; without one the phone shows the lane's profile, else
the lane name) and a short description (`about`, 1-120 characters), one line each, no control or bidi characters; the
keys are lane names, each one of `lanes` (any lane name while `lanes` is `[]`). The config check refuses anything else
and names the key, never the value. The plugin sends them as `name` and `about` on the `welcome.agents` item of each
lane a phone holds (step 4), to phones that send `hello.protocol` 2; a lane the phone does not hold is never sent.
A change of the config `lanes` or `agents.name` / `agents.about` is not applied live: the plugin reads them when the
gateway starts, so restart the gateway (it closes every session `1001`, and the phone reconnects with a new `welcome`).

## 2. Gateway: one route per lane (same file)

```yaml
gateway:
  multiplex_profiles: true                 # one gateway serves several profiles; without it every lane runs in the
                                           # gateway's own profile and the routes below are ignored
  profile_routes:
    - platform: glasses
      chat_id: "glasses:assistant"
      profile: assistant
    - platform: glasses
      chat_id: "glasses:work"
      profile: work
    - platform: glasses
      chat_id: "glasses:default"
      profile: default
```

A lane without a route goes to the gateway's own profile (`default` on the default home). A route to a profile the
gateway does not serve refuses the lane (`lane_unrouted`) and the phone gets no agent name for it. The plugin reads
the routes when its edge starts: restart the gateway after a change.

## 3. Each routed profile: the glasses tools

In the `config.yaml` of every profile a lane is routed to (the default home for `default`,
`profiles/work/config.yaml` for `work`):

```yaml
platform_toolsets:
  glasses: [web, memory]                   # exactly the profile's api_server list
  api_server: [web, memory]
```

`work` and `default` usually hold stronger tools than the front desk: a phone with these lanes can ask them to act.
Hand-off guard: a card that a directly served profile makes from its own glasses session is guarded by its
subscription only ([hand-off guard](handoff-guard.md), "Residual, direct-lane cards").

## 4. The phone's lanes (the signer's device registry)

Each enrolled phone has a `lanes` list in the device registry that the signer service publishes (`devices.json`,
outside this repository); the lanes are not part of the phone's certificate. The plugin reads that file at every
connect and every answer and grants the phone's lanes against the config `lanes` of step 1:

| Registry `lanes` of the phone | with config `lanes: [assistant, default, work]` | with config `lanes: []` |
|---|---|---|
| `["*"]` | assistant, default, work | none: every lane is refused |
| `["assistant", "work"]` | assistant, work | assistant, work |
| `["assistant", "other"]` | assistant (`other` is not in the config) | assistant, other |
| `["*", "other"]` | assistant, default, work | other |
| `[]` | none | none |

`*` means "every lane of the config `lanes`": a lane added to the config (then the gateway restarted) reaches a phone
holding `*` at its next connect, with no step on the phone. A lane that is not in the config is never reached through
`*`, and with `lanes: []` the wildcard grants nothing. A named lane outside a non-empty config `lanes` is dropped, so
`welcome.lanes` and `welcome.agents` list only the lanes the phone can use.

Changing a phone's lanes is the host admin's operation on the signer (outside this repository): the signer stores the
new list for the device, for example `["*"]`, and publishes the registry again. No re-enrolment and no new key are
needed. With the plugin setting `lanes_live_refresh` on (the default) an open session whose granted lanes changed is
closed `4410` within about a second of the new file (one INFO line with the device id and the old and new lane count),
and the phone reconnects at once and shows the new lanes and agents without being touched; with it off the new lanes
apply from the phone's next connect.

## 5. Check and restart

```sh
PYTHONPATH=<plugin dir> python -m glasses.admin config check --live
PYTHONPATH=<plugin dir> python -m glasses.admin list
```

`config check --live` checks the keys of step 1 (also `agents`), that every lane is routed to a profile this gateway
serves and that each routed profile's glasses tools match its `api_server` list. `list` shows each phone's registry
lanes as the signer stored them (`*` stays `*`). Then restart the gateway. A phone that sends `hello.protocol` 2 gets
`welcome.agents` (lane -> profile, with the `name` and `about` of step 1) and an `agent` on every answer; an older
phone gets the frames it got before.

A hand-off result (a Kanban job the front desk passed to `work`) comes back on the front-desk chat, so it is labelled
with the front-desk profile: Hermes' notifier passes no field that names the profile that did the work.
