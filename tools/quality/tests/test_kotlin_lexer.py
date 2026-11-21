# SPDX-License-Identifier: Apache-2.0
"""Tests of tools/quality/kotlin_lexer.py: the span kinds that make a literal in a comment or string no finding."""

import _gate_path  # noqa: F401 - puts tools/quality on sys.path
import pytest
from kotlin_lexer import code_view, lex


def kinds(text: str) -> list[tuple[str, str]]:
    return [(span.kind, text[span.start : span.end]) for span in lex(text)]


def test_spans_cover_the_text_in_order() -> None:
    text = "val a = \"x${y}z\" // c\n/* /* n */ */ val b = 'q' + `n`\n"
    spans = lex(text)
    assert spans[0].start == 0 and spans[-1].end == len(text)
    assert all(a.end == b.start for a, b in zip(spans, spans[1:], strict=False))


def test_line_comment_ends_at_the_newline() -> None:
    assert kinds("a // c\nb") == [("code", "a "), ("comment", "// c"), ("code", "\nb")]


def test_block_comments_nest() -> None:
    assert kinds("/* a /* b */ c */ d")[0] == ("comment", "/* a /* b */ c */")


def test_unterminated_block_comment_runs_to_the_end() -> None:
    assert kinds("x /* open\nmore") == [("code", "x "), ("comment", "/* open\nmore")]


def test_string_with_escaped_quote_and_template() -> None:
    parts = kinds('"a\\"b${c}d$e"')
    assert ("code", "c") in parts and ("code", "e") in parts
    assert parts[0] == ("string", '"a\\"b${')


def test_template_with_braces_and_nested_string() -> None:
    text = '"${ f({ 1 }, "in}ner") }" x'
    assert kinds(text)[-1] == ("code", " x")
    assert ("string", '"in}ner"') in kinds(text)


def test_raw_string_has_no_escapes_and_closes_on_the_last_quote_of_a_run() -> None:
    assert kinds('"""a\\"""" b') == [("string", '"""a\\""""'), ("code", " b")]
    assert kinds('"""x\n"y"\n""" z')[-1] == ("code", " z")


def test_unterminated_string_ends_at_the_line_end() -> None:
    assert kinds('"oops\nnext') == [("string", '"oops'), ("code", "\nnext")]


def test_char_literals_do_not_open_strings() -> None:
    assert kinds("'\"' x") == [("char", "'\"'"), ("code", " x")]
    assert kinds("'\\'' x")[0] == ("char", "'\\''")
    assert kinds("'\\u0041' x")[0] == ("char", "'\\u0041'")


def test_backtick_name_hides_comment_and_string_openers() -> None:
    parts = kinds('fun `a // b "c` () // real')
    assert ("name", '`a // b "c`') in parts and parts[-1] == ("comment", "// real")


@pytest.mark.parametrize("text", ["a /* x */ b\n", 'a "s 16.dp" b\n', "a // c\nb\n", "`x y` z\n"])
def test_code_view_keeps_offsets_and_newlines(text: str) -> None:
    view = code_view(text, lex(text))
    assert len(view) == len(text)
    assert [i for i, c in enumerate(view) if c == "\n"] == [i for i, c in enumerate(text) if c == "\n"]


def test_code_view_blanks_everything_but_code_and_plain_names() -> None:
    text = "x /* c */ \"s\" 'c' `plain` `has space` ${y}\n"
    view = code_view(text, lex(text))
    assert "c */" not in view and '"s"' not in view and "has" not in view
    assert "plain" in view and "x" in view and "y" in view
