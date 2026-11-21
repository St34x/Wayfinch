# SPDX-License-Identifier: Apache-2.0
"""A small Kotlin lexer for the source gates (T1.368b): splits a file into code, comment, string and name spans.

`lex(text)` returns spans that cover the whole text in order, kinds:
- `code`: code, including the expression of a string template (`${...}`, `$name`);
- `comment`: a line comment or a block comment (block comments nest);
- `string`: the pieces of a string or raw-string literal (quotes included), cut around template code;
- `char`: a character literal; `name`: a backtick name.
An unterminated string ends at the line end, an unterminated block comment at the end of the file, so one broken line
never hides the rest of the file. `code_view(text, spans)` blanks everything that is not code (newlines stay, so
offsets and line numbers equal the original); a backtick name that is a plain identifier stays visible.
"""

import re
from dataclasses import dataclass

_PLAIN_CODE = re.compile(r"[^/\"'`{}]+")
_BLOCK = re.compile(r"/\*|\*/")
_STRING_STOP = re.compile(r"\\.|\$\{|\$(?=[A-Za-z_])|\"|\n")
_RAW_STOP = re.compile(r"\$\{|\$(?=[A-Za-z_])|\"{3,}")
_IDENT = re.compile(r"[A-Za-z_]\w*")
_CHAR = re.compile(r"'(?:\\u[0-9A-Fa-f]{4}|\\.|[^\\'\n])'")
_NAME = re.compile(r"`[^`\n]*`")
_WORD = re.compile(r"\w+")


@dataclass(frozen=True)
class Span:
    kind: str
    start: int
    end: int


class _Scanner:
    def __init__(self, text: str) -> None:
        self.text = text
        self.pos = 0
        self.spans: list[Span] = []
        self.stack: list[list[object]] = []  # ["string", delimiter] or ["code", brace depth] (template expression)

    def emit(self, kind: str, start: int, end: int) -> None:
        if end <= start:
            return
        last = self.spans[-1] if self.spans else None
        if last is not None and last.kind == kind and last.end == start and kind in ("code", "string"):
            self.spans[-1] = Span(kind, last.start, end)
        else:
            self.spans.append(Span(kind, start, end))

    def run(self) -> list[Span]:
        size = len(self.text)
        while self.pos < size:
            top = self.stack[-1] if self.stack else None
            if top is not None and top[0] == "string":
                self.string_step(str(top[1]))
            else:
                self.code_step(top)
        return self.spans

    def code_step(self, top: list[object] | None) -> None:
        text, i = self.text, self.pos
        two = text[i : i + 2]
        char = text[i]
        if two == "//":
            end = text.find("\n", i)
            self.take("comment", len(text) if end < 0 else end)
        elif two == "/*":
            self.take("comment", self.block_end(i))
        elif text.startswith('"""', i):
            self.stack.append(["string", '"""'])
            self.take("string", i + 3)
        elif char == '"':
            self.stack.append(["string", '"'])
            self.take("string", i + 1)
        elif char in "'`":
            found = (_CHAR if char == "'" else _NAME).match(text, i)
            self.take("char" if char == "'" else "name", found.end() if found else i + 1, found is None)
        elif char in "{}" and top is not None:
            self.brace(top, char)
        else:
            found = _PLAIN_CODE.match(text, i)
            self.take("code", found.end() if found else i + 1)

    def brace(self, top: list[object], char: str) -> None:
        depth = int(str(top[1]))
        if char == "{":
            top[1] = depth + 1
            self.take("code", self.pos + 1)
        elif depth > 0:
            top[1] = depth - 1
            self.take("code", self.pos + 1)
        else:
            self.stack.pop()
            self.take("string", self.pos + 1)

    def take(self, kind: str, end: int, as_code: bool = False) -> None:
        self.emit("code" if as_code else kind, self.pos, end)
        self.pos = end

    def block_end(self, start: int) -> int:
        depth = 0
        for found in _BLOCK.finditer(self.text, start):
            depth += 1 if found.group() == "/*" else -1
            if depth == 0:
                return found.end()
        return len(self.text)

    def string_step(self, delim: str) -> None:
        text, i = self.text, self.pos
        found = (_RAW_STOP if delim == '"""' else _STRING_STOP).search(text, i)
        if found is None:
            self.take("string", len(text))
            return
        stop = found.group()
        if stop[0] == "$":
            self.take("string", found.start())
            self.template(stop)
        elif stop == "\n":
            self.stack.pop()
            self.take("string", found.start())
        else:  # the closing quote(s), or an escape such as \" or \\
            self.take("string", found.end())
            if stop[0] == '"':
                self.stack.pop()

    def template(self, stop: str) -> None:
        if stop == "${":
            self.take("string", self.pos + 2)
            self.stack.append(["code", 0])
        else:
            self.take("string", self.pos + 1)
            ident = _IDENT.match(self.text, self.pos)
            self.take("code", ident.end() if ident else self.pos)


def lex(text: str) -> list[Span]:
    return _Scanner(text).run()


def code_view(text: str, spans: list[Span]) -> str:
    """The text with comments, strings and characters blanked; newlines and offsets are kept."""
    parts: list[str] = []
    for span in spans:
        piece = text[span.start : span.end]
        keep = span.kind == "code" or (span.kind == "name" and _WORD.fullmatch(piece[1:-1] or " ") is not None)
        parts.append(piece if keep else re.sub(r"[^\n]", " ", piece))
    return "".join(parts)
