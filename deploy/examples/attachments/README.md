<!-- SPDX-License-Identifier: Apache-2.0 -->
# Attachments: files from the phone chat to the agent and back

What a fresh install needs (spec section 7):

- **The host admin (root) adds one `/files/` location** to the edge vhost of the glasses, next to `/ws`, `/enroll` and
  `/renew`, with the same mTLS pattern and the same plugin unix socket, plus its own rate zone and log format at the
  `http {}` level: [nginx-files-location.conf.example](nginx-files-location.conf.example) (the lines the host admin
  checked with `nginx -t`; the log path and the socket path are examples). Its `client_max_body_size 500m` equals the
  plugin's `attachments.max_upload_bytes` (default 524288000 = 500 MiB; keep the two equal, the smaller one wins);
  without the location every upload above 1 MiB ends `413` at the edge (nginx's default body cap).
  `proxy_request_buffering off` streams each upload to the plugin instead of an edge temp file.
- **What the edge refuses before the plugin sees it**: no, revoked, unknown or expired client certificate -> `444`;
  any method but `GET` and `POST` (`HEAD` too) -> `444`, so the plugin's own `405` is only for a direct caller; more
  than 30 requests a minute per client certificate (burst 10, nodelay, a zone of its own beside the `/ws` one); a body
  over the cap -> `413` (the edge's own JSON body `{"error":"too_large"}`; the plugin's `413` body is `too_big`). A
  chunked body that grows past the cap mid-stream is cut at the limit: the plugin sees the body
  end early (also a stopped `Content-Length` body or a reset) and counts it a failed upload (`400`, log reason
  `cut_short`): no part file, no record, nothing handed to the agent. The edge sets `X-Client-Cert`;
  `Authorization`, `X-File-Name`, `X-Upload-Id` and `Content-Type` pass through; the plugin checks no `Host`.
- **The plugin** owns the routes (`POST /files/`, `GET /files/<fileId>`), the store under `<state dir>/files/`, the
  sweep and the settings `attachments.*`; every default works with no key set:
  [plugin-config.example.yaml](plugin-config.example.yaml) shows them. Keys: the
  [configuration reference](../../../docs/reference/config.md).
- **The phone** needs only the app update (planned, row ATT-5); no permission is added.

Attachments use only the app; no chat platform besides it is needed. No owner value is in these examples.

Status: the plugin side is built (ATT-4): the store, the routes, the settings, `welcome.limits.maxUpload`, the start
with the gateway (a running gateway serves `/files/`), `msg.in.attachments` into one agent message and the agent's files
back to the app. Not verified on a phone yet; the phone side is row ATT-5.
