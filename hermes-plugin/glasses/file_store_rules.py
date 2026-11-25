# SPDX-License-Identifier: Apache-2.0
"""The pure rules of the file store (ATT-4; spec ``attachments.md`` section 4): the shown name, the kind, the MIME
passed to the agent and the ``MessageEvent`` type of a message with files. No I/O: the caller reads the first bytes,
asks Hermes' ``_looks_like_image`` and guesses the MIME of the name (stdlib ``mimetypes``) and passes the answers in.

- ``clean_name``: every character the protocol's ``fileName`` pattern refuses (C0/C1 controls, NUL, line and paragraph
  separators, the bidi marks and embeddings, ``/`` and ``\\``) is removed, outer blanks are stripped, and the rest is
  cut at ``NAME_MAX_BYTES`` UTF-8 bytes on a code-point boundary; ``None`` when nothing remains.
- ``kind_of``: ``image`` only when the bytes are an image (never the phone's word), ``video`` / ``audio`` by the phone's
  MIME or the name's MIME, else ``document``.
- ``agent_mime``: the phone's MIME when it is a well-formed ``type/subtype`` whose top type matches the kind (an
  ``image/*`` MIME only with kind ``image``, ``video/*`` only with ``video``, ``audio/*`` only with ``audio``); an image
  without an image MIME takes the type of its magic bytes; else ``OCTET_STREAM``.
- ``message_type_of``: ``PHOTO`` when every file is an image, ``VIDEO`` when every file is a video, else ``DOCUMENT``
  (never ``VOICE``: a picked audio file is not transcribed).
"""

from __future__ import annotations

import re
from collections.abc import Sequence

NAME_MAX_BYTES = 255  # the protocol's fileName bound (envelope.schema.json, ATT-3), in UTF-8 bytes
OCTET_STREAM = "application/octet-stream"
KINDS = ("image", "video", "audio", "document")  # the protocol's fileKind enum

_REFUSED = re.compile("[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028\u2029\u202a-\u202e\u2066-\u2069/\\\\]")
_MIME = re.compile(r"[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*")  # the protocol's mediaType
_MIME_MAX = 255
# The MIME label of the image formats Hermes' ``_looks_like_image`` accepts (PNG, JPEG, GIF, BMP, WEBP): that check
# answers only yes or no, so the label of its yes is read here from the same magic bytes.
_IMAGE_MAGIC = (
    (b"\x89PNG\r\n\x1a\n", "image/png"),
    (b"\xff\xd8\xff", "image/jpeg"),
    (b"GIF87a", "image/gif"),
    (b"GIF89a", "image/gif"),
    (b"BM", "image/bmp"),
)


def clean_name(raw: str) -> str | None:
    """The name as shown and stored (metadata only, never a path); ``None`` when nothing printable remains."""
    try:
        data = _REFUSED.sub("", raw).strip().encode("utf-8")
    except UnicodeEncodeError:  # a lone surrogate: not text
        return None
    cut = data[:NAME_MAX_BYTES].decode("utf-8", "ignore").strip()  # "ignore" drops only the code point split there
    return cut or None


def _top(mime: str) -> str | None:
    if len(mime) > _MIME_MAX or _MIME.fullmatch(mime) is None:
        return None
    return mime.split("/", 1)[0].lower()


def kind_of(is_image: bool, mime: str, name_mime: str | None) -> str:
    """The server's kind: *is_image* is Hermes' magic-byte answer; *mime* the phone's; *name_mime* the name's guess."""
    if is_image:
        return "image"
    for candidate in (mime, name_mime or ""):
        top = _top(candidate)
        if top in ("video", "audio"):
            return top
    return "document"


def _image_mime(head: bytes) -> str | None:
    """The MIME of an image's magic bytes, ``None`` when none matches."""
    if head[:4] == b"RIFF" and head[8:12] == b"WEBP":
        return "image/webp"
    return next((mime for magic, mime in _IMAGE_MAGIC if head.startswith(magic)), None)


def agent_mime(kind: str, mime: str, head: bytes) -> str:
    """The MIME handed to the agent for a file of *kind* the phone labelled *mime*, *head* its first bytes."""
    top = _top(mime)
    if top is not None and top == kind:
        return mime
    if top is not None and kind == "document" and top not in ("image", "video", "audio"):
        return mime
    if kind == "image":
        return _image_mime(head) or OCTET_STREAM
    return OCTET_STREAM


def message_type_of(kinds: Sequence[str]) -> str:
    """The ``MessageType`` name of one message with files of these *kinds*."""
    if kinds and all(kind == "image" for kind in kinds):
        return "PHOTO"
    if kinds and all(kind == "video" for kind in kinds):
        return "VIDEO"
    return "DOCUMENT"


def attachments_event(files: Sequence[tuple[str, str, str]]) -> dict[str, object]:
    """The ``MessageEvent`` fields of one message with *files* (``(kind, mime, path in Hermes' cache)`` each):
    ``media_urls``, ``media_types``, ``media_text_inlined`` (``False`` for every file: the agent reads it itself)
    and the ``message_type`` name."""
    return {
        "media_urls": [path for _kind, _mime, path in files],
        "media_types": [mime for _kind, mime, _path in files],
        "media_text_inlined": [False] * len(files),
        "message_type": message_type_of([kind for kind, _mime, _path in files]),
    }
