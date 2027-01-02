"""Rehearse stable API removal eligibility with synthetic reviewed evidence.

``history`` is a list of dicts for one affected symbol, in any input order.
Each dict has exactly these keys (the nested dicts also have exact keys):

* ``symbol``: the exact, case-sensitive identifier passed to the evaluator.
* ``version``: a canonical stable ``MAJOR.MINOR.PATCH`` string (major >= 1).
* ``publication``: ``{"date": "YYYY-MM-DD", "registry": ref, "evidence": ref}``,
  binding a registry entry and dated publication proof to this version.
* ``notice``: ``None`` or ``{"date": "YYYY-MM-DD", "replacement": id,
  "evidence": ref}``, attesting that this release carries a public removal
  notice for this symbol and names the replacement. A carried notice may
  have an earlier date than publication, but not a later one.
* ``replacement``: ``None`` or ``{"id": id, "evidence": ref}``, attesting
  that the named working replacement is available in this very release.

Identifiers and evidence references are nonempty printable strings without
leading or trailing whitespace. References are opaque and trusted only as
reviewed fixture inputs: each attests to the enclosing symbol/version as
applicable. The evaluator does not retrieve the evidence. Use ``None`` for
an absent notice or replacement; drafts, tags and merges are not records.

Supply a single forward release sequence: duplicate versions, publication
dates decreasing in version order, and releases after the evaluation date
or at/above the proposed target invalidate the history. Dates are UTC
calendar dates; six months clamps to the last day of the destination month.
A counted minor must have a higher version and strictly later publication
date than the first qualifying release, and still carry its replacement.
No result authorizes removal, waives the Java gate or starts a real clock.
"""

from calendar import monthrange
from datetime import date
import re


def stable_version(text):
    """Return numeric stable components, raising ValueError for other inputs."""
    pattern = r"[1-9][0-9]*(?:\.(?:0|[1-9][0-9]*)){2}"
    if not isinstance(text, str) or not re.fullmatch(pattern, text):
        raise ValueError("Expected a canonical stable version")
    return tuple(map(int, text.split(".")))


def _date(text):
    if not isinstance(text, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", text):
        raise ValueError("Expected a YYYY-MM-DD date")
    return date.fromisoformat(text)


def _fields(record, *keys):
    if not isinstance(record, dict) or record.keys() != set(keys):
        raise ValueError("Unexpected evidence fields")


def _text(value):
    if not isinstance(value, str) or not value or not value.isprintable() or value != value.strip():
        raise ValueError("Expected a nonempty identifier or evidence reference")
    return value


def _release(record, symbol):
    _fields(record, "symbol", "version", "publication", "notice", "replacement")
    if _text(record["symbol"]) != symbol:
        raise ValueError("Evidence describes another symbol")

    publication = record["publication"]
    _fields(publication, "date", "registry", "evidence")
    published = _date(publication["date"])
    _text(publication["registry"])
    _text(publication["evidence"])

    notice = record["notice"]
    if notice is not None:
        _fields(notice, "date", "replacement", "evidence")
        if _text(notice["replacement"]) == symbol:
            raise ValueError("Notice must identify a distinct replacement")
        _text(notice["evidence"])
        if _date(notice["date"]) > published:
            raise ValueError("Notice is dated after publication")

    replacement = record["replacement"]
    replacement_id = None
    if replacement is not None:
        _fields(replacement, "id", "evidence")
        replacement_id = _text(replacement["id"])
        if replacement_id == symbol:
            raise ValueError("A symbol cannot replace itself")
        _text(replacement["evidence"])
        if notice is not None and replacement_id != notice["replacement"]:
            raise ValueError("Available replacement differs from the notice")

    return stable_version(record["version"]), published, notice and notice["replacement"], replacement_id


def _window_elapsed(start, as_of):
    months = (as_of.year - start.year) * 12 + as_of.month - start.month
    if months != 6:
        return months > 6
    return as_of.day >= min(start.day, monthrange(as_of.year, as_of.month)[1])


def evaluate_removal(symbol, target, as_of, history):
    """Return 'retain' or 'eligible-for-review'; invalid input retains the API."""
    try:
        _text(symbol)
        target = stable_version(target)
        as_of = _date(as_of)
        if target[1:] != (0, 0) or not isinstance(history, list):
            return "retain"
        releases = sorted((_release(record, symbol) for record in history), key=lambda row: row[0])
    except ValueError:
        return "retain"

    previous_version = (0, 0, 0)
    previous_date = date.min
    start = None
    intervening_minor = False
    for version, published, announced, replacement in releases:
        if not previous_version < version < target or not previous_date <= published <= as_of:
            return "retain"
        previous_version, previous_date = version, published

        if start is None:
            if announced and replacement is not None:
                start = published, replacement
        elif announced and announced != start[1]:
            return "retain"
        elif (version[1] > 0 and version[2] == 0
              and published > start[0] and replacement == start[1]):
            intervening_minor = True

    if intervening_minor and _window_elapsed(start[0], as_of):
        return "eligible-for-review"
    return "retain"
