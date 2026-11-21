# SPDX-License-Identifier: Apache-2.0
"""Hand-off loop guard, pure decision table (T1.154; docs/architecture.md section 2.3).

A glasses hand-off is one hop. ``decide(tool, args, ctx)`` says whether a tool call is refused:

* glasses-scope Kanban worker (``ctx.worker`` and ``ctx.glasses``): ``kanban_create`` (any assignee) and
  ``kanban_request_review`` with a reviewer are refused and the verdict asks for the worker's own task to be
  stopped. A ``terminal`` command whose ``hermes ... kanban <action>`` is not on the read/own-task allowlist
  (``WORKER_ACTIONS``) is refused with a plain error: the task keeps running, because a text match can misfire.
  So are a ``terminal`` call whose command is not text and an unknown ``kanban_*`` tool.
* glasses session: ``kanban_create`` to the session's own profile, or to a profile outside
  ``kanban.dispatch_profiles`` when that list is set, and a ``terminal`` hand-off command are refused with a
  plain tool error.
* with ``ctx.relay_rules`` set (T1.236, layer-2b settings) a glasses-scope worker may relay with ``kanban_create``
  and a reviewer inside the relay set, within the steps and card limits, never to the front desk; a glasses session
  also gets the front-desk, argument and per-minute rules, and a worker's ``cronjob_manage`` create/update is
  refused. The rules and their order are in ``handoff_relay``; without relay rules, or without facts for a worker,
  the T1.154 rules above apply unchanged.
* everything else is allowed. The glue that builds the context from Hermes is ``handoff_guard``.

The terminal rule is a best-effort text match, not a sandbox. It reads the usual spellings (quote fragments and
``$'...'`` quotes, line continuations and comments, ``env``/``sudo``/``python -m`` prefixes, ``bash -c "..."``,
``$(...)`` and backticks even inside double quotes, assignments, leading redirections except a named descriptor
(``{fd}>f hermes ...``) and ``coproc``, which are not read, ``--b`` for ``--board``, a hand-off action anywhere in a
chain) where ``hermes`` is the command word of a shell segment. Known misreads, an accepted residual (the operator
accepted it on 2026-11-01): bash runs a ``hermes kanban create`` that the match allows in a glasses session, in five
forms: (1) a ``#`` right after a close form such as ``>&-``, followed by a line continuation; (2) a backslash-newline
in single quotes inside backticks; (3) an ANSI-C escape in the command word inside double quotes; (4) an ANSI-C or
locale quote in a nested command inside double quotes; (5) a double quote inside ``"$(...)"`` before a comment that
ends in a backslash. A prompt-injected agent in a glasses session can use them to hide a hand-off; a strict xfail test
pins each, and no fix is scheduled. A command it cannot follow (unclosed quote, nesting deeper than it reads, a blank
other than space, tab or newline) while it names ``kanban`` (in any quoting) is refused as unreadable; so is a heredoc
body or a ``#`` comment with an odd quote mark that names ``kanban`` (a known over-refusal; fix planned: T1.224). Not
read, and not a closed list: a variable that holds only part of the command, encoded commands, scripts, launchers
outside the wrapper list (``su -c``, ``busybox``, ``find -exec``, ``parallel``), ``$(which hermes)`` /
``$(command -v hermes)`` unquoted or in backticks as the command word, also after a wrapper, text piped into a
shell, ``python -c`` code that starts the command itself, shell functions, aliases, and renamed links or copies of
the executable. The tools
``execute_code``, ``process_manage``, ``cronjob_manage`` (except the relay row above) and the ``hermes cron``,
``hermes chat`` and ``hermes -z`` commands are not guarded either. Also allowed in a glasses session today, each
pinned by a strict xfail test: words
built by ``${IFS}`` or brace expansion (``hermes${IFS}kanban${IFS}create``, ``hermes kanban {create,x}``), glob or
brace spellings of ``hermes`` (``herm*s``, ``{hermes,}``), the ``elif`` and ``function`` keywords before the command,
and a here-string between the words (``hermes kanban <<<y create``). A request-review without ``reviewer`` re-uses the
prior reviewer (Hermes does that), which this table does not see.

Text from the model (assignee, reviewer, command) never reaches a message: a target is a profile-like name, a
fixed Hermes action name or a placeholder. No I/O here.
"""

from __future__ import annotations

import re
from collections.abc import Iterator, Mapping
from dataclasses import dataclass

from . import handoff_relay as relay
from .handoff_relay import ALLOW as ALLOW
from .handoff_relay import ProfileSet as ProfileSet
from .handoff_relay import RelayFacts as RelayFacts
from .handoff_relay import RelayRules as RelayRules
from .handoff_relay import Verdict as Verdict


def _words(text: str) -> frozenset[str]:
    return frozenset(text.split())


GUARDED_TOOLS = frozenset({"kanban_create", "kanban_request_review", "terminal"})
KANBAN_TOOLS = frozenset(  # the Hermes ``kanban_*`` tools at the pin; any other name is refused in a guarded worker
    "kanban_" + name
    for name in _words(
        "show list complete block schedule request_review request_changes heartbeat comment attach attach_url "
        "attachments create unblock link"
    )
)
WORKER_ACTIONS = _words(  # read and own-task actions a glasses-scope worker may run in a terminal
    "show list ls comment complete block heartbeat attach attachments attach-rm context log runs tail stats "
    "assignees diagnostics"
)
HAND_OFF_ACTIONS = _words("create assign reassign swarm decompose request-review")  # refused in a session
KANBAN_ACTIONS = (  # Hermes ``kanban`` actions at the pin: the only action names a message may echo
    WORKER_ACTIONS
    | HAND_OFF_ACTIONS
    | _words(
        "rm switch rename set-default-workdir export import init boards set-model reclaim link unlink claim edit "
        "schedule unblock request-changes reopen-review promote archive dispatch daemon watch notify-subscribe "
        "notify-list notify-unsubscribe specify gc repair new"
    )
)
STOPPING_TOOLS = frozenset({"kanban_create", "kanban_request_review"})  # their refusal also blocks the own task
UNREADABLE, UNKNOWN_TOOL = "<unreadable>", "<unknown-tool>"
_EXECUTABLES = frozenset({"hermes", "hermes_cli", "hermes_cli.main"})
_WRAPPERS = _words(  # command words whose arguments contain the command that runs
    "env nohup sudo doas uv uvx time timeout nice ionice setsid stdbuf exec command xargs ssh watch flock python "
    "bash sh zsh dash eval if then else do while until ! {"
)
_ANSI_C = r"\$'(?:\\.|[^'\\])*'"  # `$'...'`: a backslash escapes the quote mark
_WORD = rf"(?:{_ANSI_C}|'[^']*'|\"(?:\\.|[^\"\\])*\"|\\.|[^\s;&|()<>`'\"\\])+"
# a digit or `-` after the operator belongs to it only after `&` (`>&2`, `>&2-`, `>&-`); `>1` and `>&2file` take a file;
# blanks may come before the `-` (`>& -hermes` closes stdout and runs `hermes`)
_REDIRECT = r"\d*(?:>\||[<>]+(?:&(?:[ \t]*-|\d+-?(?![^\s;&|()<>`]))?)?)"
_TOKENS = re.compile(rf"([;&|()`\n]+)|({_REDIRECT})|({_WORD})", re.S)  # separator | redirection | word
_SUBSTITUTION = re.compile(r"\$\(|`")
_ODD_BLANK = re.compile(r"[^\S \t\n]")  # a blank for Python's `\s` that the shell does not split words on
_PIECES = re.compile(  # `$'...'` | '...' | "..." or `$"..."` | \x | other text | a lone quote mark, `$` or backslash
    r"\$'((?:\\.|[^'\\])*)'|'([^']*)'|\$?\"((?:\\.|[^\"\\])*)\"|\\(.)|((?:[^'\"\\$]|\$(?!['\"]))+|.)", re.S
)
_ANSI_ESCAPE = re.compile(  # bash `$'...'` escapes: letter | same char | octal | \x | \u | \U | \c (control)
    r"\\(?:([abeEfnrtv])|([\\'\"?])|([0-7]{1,3})|x([0-9A-Fa-f]{1,2})|u([0-9A-Fa-f]{1,4})|U([0-9A-Fa-f]{1,8})|c(\\\\|.))",
    re.S,
)
_ANSI_LETTERS = dict(zip("abeEfnrtv", "\a\b\x1b\x1b\f\n\r\t\v", strict=True))
_PLAIN_RUN = r"(?:[^'\"\\#$]|\$(?!')|(?<=[^\s;&|()<>])#)+"  # text with no quote, backslash or word-start `#`
# before words are split: quoted text (kept whole; a double-quoted body is read again) | continuation | `#` | other
_OUTSIDE = re.compile(rf"{_ANSI_C}|'[^']*'|(\"(?:\\.|[^\"\\])*\")|(\\\n)|(#)|\\.|{_PLAIN_RUN}|.", re.S)
_INSIDE = re.compile(rf"((?!))|(\\\n)|(#)|\\.|{_PLAIN_RUN}|.", re.S)  # a double-quoted body: no inner quotes
_WORD_START = frozenset(" \t\n;&|()<>")  # after one of these a `#` starts a comment
_ASSIGNMENT = re.compile(r"[A-Za-z_][A-Za-z0-9_]*=.*", re.S)
_BLANK = re.compile(r".*\s.*", re.S)
_NAME = relay.NAME
_MAX_NESTING = 2  # `bash -c "ssh h 'hermes kanban create'"`


@dataclass(frozen=True)
class Context:
    """Where a tool call runs. ``glasses``: the worker's task is in glasses scope, or it is a glasses session."""

    worker: bool
    glasses: bool
    own_profile: str = ""
    dispatch_profiles: frozenset[str] | None = None  # None: ``kanban.dispatch_profiles`` is not set
    relay_rules: RelayRules | None = None  # None: the strict rule (T1.154); see ``handoff_relay``
    relay_facts: RelayFacts | None = None  # board facts of the request; None: not read


def _name(value: object) -> str:
    if isinstance(value, str) and _NAME.fullmatch(value.strip()):
        return value.strip()
    return "<invalid>" if value else "<none>"


def _ansi_escape(match: re.Match[str]) -> str:
    letter, same, octal, hexa, short, long, control = match.groups()
    if letter or same:
        return _ANSI_LETTERS.get(letter, same)
    if control:
        return chr(ord(control[0]) & 0x1F)  # `\cA` is ^A; `\c\\` is one control character
    number = int(octal, 8) & 0xFF if octal else int(hexa or short or long, 16)
    return chr(number) if number < 0x80 else ""  # not ASCII (bash: a byte, UTF-8 or nothing): never part of a name


def _unquote_piece(match: re.Match[str]) -> str:
    ansi, single, double, escaped, plain = match.groups()
    if ansi is not None:  # bash ends the text at a NUL byte (`$'create\0x'` is `create`)
        return _ANSI_ESCAPE.sub(_ansi_escape, ansi).split("\0", 1)[0]
    if double is not None:
        return re.sub(r"\\(.)", r"\1", double, flags=re.S)
    if escaped is not None:
        return escaped
    return single if single is not None else plain


def _unquote(word: str) -> str:
    return "".join(_unquote_piece(m) for m in _PIECES.finditer(word))


def _join_lines(text: str, lexer: re.Pattern[str] = _OUTSIDE) -> str:
    """The text as bash reads it before it splits words: a backslash-newline is removed (not in single or ``$'...'``
    quotes, not in a comment); a comment keeps its text but not a trailing backslash, so its newline still ends it."""
    if "\\\n" not in text:
        return text
    out: list[str] = []
    pos, word_start = 0, True
    while (match := lexer.match(text, pos)) is not None:  # every alternative takes at least one character
        double, continuation, comment = match.groups()
        piece, pos = match.group(0), match.end()
        if continuation:
            continue
        if comment and word_start:
            end = text.find("\n", pos)
            end = len(text) if end < 0 else end
            piece, pos = (piece + text[pos:end]).rstrip("\\"), end
        elif double:  # a comment may sit in `"$(...)"`; outside one bash removes the continuation in the quotes
            piece = '"' + _join_lines(double[1:-1], _INSIDE) + '"'
        out.append(piece)
        word_start = piece[-1] in _WORD_START and not piece.startswith("\\")
    return "".join(out)


def _names_kanban(command: str) -> bool:
    """The text spells ``kanban`` once quotes, ``$'...'`` escapes and backslashes are resolved (``kan""ban``)."""
    return "kanban" in command or "kanban" in re.sub(r"['\"\\]", "", _unquote(command))


def _segments(command: str) -> Iterator[list[str]]:
    """The words of each shell segment (split at ``; & | ( )``, backticks and newlines), quotes and backslashes
    resolved, redirections (and their target) dropped; a target with ``$(...)`` or backticks is its own segment."""
    words: list[str] = []
    skip = False  # the word after ``>`` or ``<`` is a file name, not part of the command
    for separator, redirect, word in _TOKENS.findall(command):
        if separator:
            yield words
            words, skip = [], False
        elif redirect:  # a here-string is text for the command (`bash <<< '...'`) or, before the command word,
            # for stdin; `2>&1` has no file name; `>|` and a bare `>&`/`<&` take the next word (a file or fd), like `>`
            here = "<<<" in redirect
            skip = ("&" not in redirect or redirect.endswith("&")) and (not here or _head(words) == len(words))
        elif skip:
            skip = False
            if _SUBSTITUTION.search(word):  # `>"$(cmd)"`: bash runs `cmd` to make the file name
                yield [_unquote(word)]
        elif unquoted := _unquote(word):
            words.append(unquoted)
    yield words


def is_unknown_kanban_tool(tool_name: object) -> bool:
    return isinstance(tool_name, str) and tool_name.startswith("kanban_") and tool_name not in KANBAN_TOOLS


def _is_hermes(word: str) -> bool:
    """``hermes`` or a path to it; a word with ``$`` may expand to it (``h=hermes; $h kanban create``)."""
    return word.rsplit("/", 1)[-1] in _EXECUTABLES or word.endswith("hermes_cli/main.py") or "$" in word


def _is_wrapper(word: str) -> bool:
    return re.sub(r"[\d.]+$", "", word.rsplit("/", 1)[-1]) in _WRAPPERS


def _head(words: list[str]) -> int:
    """Index of the command word: the first word that is not a ``NAME=value`` assignment."""
    index = 0
    while index < len(words) and _ASSIGNMENT.fullmatch(words[index]):
        index += 1
    return index


def _hermes_index(words: list[str]) -> int | None:
    """Index of ``hermes`` when it is the command word, or follows a wrapper command (``sudo``, ``python``...)."""
    head = _head(words)
    if head < len(words) and _is_hermes(words[head]):
        return head
    if head < len(words) and _is_wrapper(words[head]):
        return next((i for i in range(head + 1, len(words)) if _is_hermes(words[i])), None)
    return None


def _nested_commands(words: list[str]) -> Iterator[str]:
    """Strings run by a wrapper (``bash -c "..."``, ``ssh host '...'``) and the bodies of ``$(...)`` / backticks."""
    head = _head(words)
    if head < len(words) and _is_wrapper(words[head]):
        yield from (word for word in words[head + 1 :] if _BLANK.fullmatch(word))
    for word in words:
        yield from _SUBSTITUTION.split(word)[1:]


def _action_after(words: list[str], start: int) -> str | None:
    """The action word after ``kanban`` (the group's only valued flag is ``--board``, argparse takes ``--b``...)."""
    index = start
    while index < len(words) and words[index].startswith("-"):
        index += 2 if len(words[index]) > 2 and "--board".startswith(words[index]) else 1
    return words[index] if index < len(words) else None


def _kanban_actions(command: str, depth: int = 0) -> Iterator[str]:
    """Every ``hermes kanban <action>`` in the text; ``UNREADABLE`` where the text cannot be followed."""
    command = _join_lines(command)
    if _names_kanban(command) and (_TOKENS.sub("", command).strip() or _ODD_BLANK.search(command)):
        yield UNREADABLE  # an unclosed quote, a trailing backslash or an odd blank: the shell reads it differently
    for words in _segments(command):
        start = _hermes_index(words)
        if start is not None and "kanban" in words[start + 1 :]:
            action = _action_after(words, words.index("kanban", start + 1) + 1)
            if action is not None:
                yield action
        for inner in _nested_commands(words):
            if depth < _MAX_NESTING:
                yield from _kanban_actions(inner, depth + 1)
            elif _names_kanban(inner):
                yield UNREADABLE  # nested deeper than the match follows


def _terminal_target(args: Mapping[str, object]) -> str | None:
    command = args.get("command")
    if not isinstance(command, str):
        return UNREADABLE
    actions = [a for a in _kanban_actions(command) if a not in WORKER_ACTIONS]
    action = next((a for a in actions if a in HAND_OFF_ACTIONS or a == UNREADABLE), actions[0] if actions else None)
    if action is None or action == UNREADABLE:
        return action
    return f"hermes kanban {action if action in KANBAN_ACTIONS else '<unknown>'}"


def handoff_target(tool_name: str, args: Mapping[str, object]) -> str | None:
    """The target of a hand-off attempt, or ``None`` when the call is not one."""
    if tool_name == "kanban_create":
        return _name(args.get("assignee"))
    if tool_name == "kanban_request_review":
        return _name(args.get("reviewer")) if args.get("reviewer") else None
    if tool_name == "terminal":
        return _terminal_target(args)
    return UNKNOWN_TOOL if is_unknown_kanban_tool(tool_name) else None


def _worker_verdict(tool_name: str, target: str) -> Verdict:
    stop = tool_name in STOPPING_TOOLS
    if target == UNREADABLE:
        text = "loop-guard: refused a terminal call whose command could not be read"
    elif target == UNKNOWN_TOOL:
        text = "loop-guard: refused an unknown kanban tool in a glasses task (update the glasses plugin)"
    else:
        text = f"loop-guard: refused hand-off to {target} (glasses tasks are one hop)"
    return Verdict(refuse=True, stop_task=stop, target=target, message=text)


def _session_verdict(tool_name: str, target: str, ctx: Context) -> Verdict:
    wanted = target.lower()
    if tool_name == "terminal":
        action = wanted.removeprefix("hermes kanban ")
        if target != UNREADABLE and action not in HAND_OFF_ACTIONS:
            return ALLOW
        what = "a terminal call whose command could not be read" if target == UNREADABLE else target
        text = f"loop-guard: refused {what}; hand off with the kanban_create tool in a glasses session"
    elif tool_name != "kanban_create":
        return ALLOW
    elif wanted == ctx.own_profile.strip().lower():
        text = f"loop-guard: kanban_create to your own profile ({target}) is refused; hand off to another profile"
    elif ctx.dispatch_profiles is not None and wanted not in ctx.dispatch_profiles:
        text = f"loop-guard: profile {target} is not in kanban.dispatch_profiles; no worker would start the card"
    else:
        return ALLOW
    return Verdict(refuse=True, target=target, message=text)


def verdict_for(tool_name: str, target: str, ctx: Context, args: Mapping[str, object] | None = None) -> Verdict:
    """The verdict for a hand-off attempt whose ``handoff_target`` the caller already has (``args``: the call's
    arguments, read by the relay rules only)."""
    if not ctx.glasses:
        return ALLOW
    relayed = relay.relay_verdict(tool_name, target, ctx, args or {})
    if relayed is not None:
        return relayed
    return _worker_verdict(tool_name, target) if ctx.worker else _session_verdict(tool_name, target, ctx)


def decide(tool_name: str, args: Mapping[str, object], ctx: Context) -> Verdict:
    job = relay.job_verdict(tool_name, args, ctx)
    if job is not None:
        return job
    target = handoff_target(tool_name, args)
    return ALLOW if target is None else verdict_for(tool_name, target, ctx, args)
