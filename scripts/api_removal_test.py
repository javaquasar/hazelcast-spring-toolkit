"""Synthetic controls for stable API removal eligibility."""

import unittest

from api_removal import evaluate_removal, stable_version


SYMBOL = "example.Legacy"
REPLACEMENT = "example.Migration"


def release(version, published, *, symbol=SYMBOL, notice=None,
            replacement=REPLACEMENT):
    return {
        "symbol": symbol,
        "version": version,
        "publication": {
            "date": published,
            "registry": f"registry:{version}",
            "evidence": f"dated-release:{version}",
        },
        "notice": None if notice is None else {
            "date": notice,
            "replacement": REPLACEMENT,
            "evidence": f"notice:{symbol}:{version}",
        },
        "replacement": None if replacement is None else {
            "id": replacement,
            "evidence": f"migration:{symbol}:{version}",
        },
    }


class StableVersionTest(unittest.TestCase):
    def test_numeric_components(self):
        self.assertEqual(stable_version("12.10.0"), (12, 10, 0))

    def test_rejects_noncanonical_or_unstable_versions(self):
        for value in ("0.9.0", "1.0.0-SNAPSHOT", "1.0.0-rc.1", "1.0.0+build",
                      "v1.0.0", "1.0", "1.0.0.0", "01.0.0", "1.01.0", "1.0.00",
                      "1.0.0\n", " 1.0.0", "1.\u0661.0", "-1.0.0", None, 1):
            with self.subTest(value=value), self.assertRaises(ValueError):
                stable_version(value)


class RemovalTest(unittest.TestCase):
    def setUp(self):
        self.start = release("1.9.0", "2025-01-15", notice="2025-01-15")
        self.minor = release("1.10.0", "2025-05-01")
        self.history = [self.start, self.minor]

    def check(self, history, *, as_of="2025-07-15", target="2.0.0", symbol=SYMBOL,
              expected="retain"):
        self.assertEqual(evaluate_removal(symbol, target, as_of, history), expected)

    def test_exact_boundary_and_numeric_order(self):
        self.check(self.history, as_of="2025-07-14")
        self.check(self.history, expected="eligible-for-review")
        self.check(list(reversed(self.history)), expected="eligible-for-review")

    def test_removed_symbol_cannot_be_its_own_migration_path(self):
        self.start["notice"]["replacement"] = SYMBOL
        self.start["replacement"]["id"] = SYMBOL
        self.minor["replacement"]["id"] = SYMBOL
        self.check(self.history)

    def test_self_reference_invalidates_otherwise_sufficient_history(self):
        notice_only = release("1.8.0", "2024-12-01", notice="2024-12-01", replacement=None)
        notice_only["notice"]["replacement"] = SYMBOL
        self.check([notice_only, *self.history])
        self.check([release("1.8.0", "2024-12-01", replacement=SYMBOL), *self.history])

    def test_no_clock_from_empty_history_or_deprecation(self):
        self.check([])
        self.check([release("0.9.0", "2025-01-15"), self.minor])
        self.check([release("1.9.0", "2025-01-15"), self.minor])

    def test_only_a_published_minor_strictly_between_endpoints_counts(self):
        self.check([self.start])
        for version in ("1.9.1", "1.10.0-SNAPSHOT", "v1.10.0", "2.0.0", "2.1.0"):
            with self.subTest(version=version):
                self.check([self.start, release(version, "2025-05-01")])
        self.check([self.start, release("2.0.0", "2025-05-01")], target="3.0.0")
        for target in ("1.11.0", "2.0.1", "2.0.0-rc.1", "0.99.0"):
            with self.subTest(target=target):
                self.check(self.history, target=target)

    def test_unpublished_merge_or_tag_is_not_release_evidence(self):
        for publication in (None, {"date": "2025-05-01", "evidence": "tag:1.10.0"},
                            {"date": "2025-05-01", "evidence": "merge:1.10.0"}):
            with self.subTest(publication=publication):
                self.check([self.start, dict(self.minor, publication=publication)])

    def test_publication_must_contain_both_notice_and_replacement(self):
        notice_only = dict(self.start, replacement=None)
        next_minor = release("1.11.0", "2025-06-01")
        self.check([notice_only, self.minor, next_minor], as_of="2025-11-01")
        both = release("1.10.0", "2025-05-01", notice="2025-01-15")
        self.check([notice_only, both], as_of="2025-11-01")
        self.check([notice_only, both, next_minor], as_of="2025-10-31")
        self.check([notice_only, both, next_minor], as_of="2025-11-01",
                   expected="eligible-for-review")

    def test_intervening_minor_must_carry_the_same_working_replacement(self):
        for replacement in (None, "example.OtherMigration"):
            with self.subTest(replacement=replacement):
                self.check([self.start, release("1.10.0", "2025-05-01",
                                               replacement=replacement)])

    def test_intervening_minor_must_already_be_published_on_a_later_date(self):
        for published in ("2025-01-14", "2025-01-15", "2025-07-16"):
            with self.subTest(published=published):
                self.check([self.start, release("1.10.0", published)])
        self.check([self.start, release("1.10.0", "2025-07-15")],
                   expected="eligible-for-review")

    def test_month_end_and_leap_year(self):
        for start, minor, early, due in (
            ("2023-08-31", "2023-12-01", "2024-02-28", "2024-02-29"),
            ("2024-08-31", "2024-12-01", "2025-02-27", "2025-02-28"),
            ("2024-02-29", "2024-05-01", "2024-08-28", "2024-08-29"),
        ):
            with self.subTest(start=start):
                history = [release("1.9.0", start, notice=start), release("1.10.0", minor)]
                self.check(history, as_of=early)
                self.check(history, as_of=due, expected="eligible-for-review")

    def test_malformed_dates_retain_even_with_other_valid_evidence(self):
        for value in ("20250715", "2025-W29-2", "2025-7-15", "2025-07-15\n",
                      "2025-07-15T00:00:00Z", "2025-02-29", "0000-01-01", None):
            with self.subTest(value=value):
                self.check(self.history, as_of=value)
                self.check(self.history + [release("1.11.0", value)])
                self.check(self.history + [dict(release("1.11.0", "2025-06-01"),
                                               notice=dict(self.start["notice"], date=value))])

    def test_contradictions_invalidate_otherwise_sufficient_history(self):
        for record in (
            self.start,
            release("1.9.0", "2025-01-16", notice="2025-01-16"),
            release("1.11.0", "2025-04-01"),
            release("1.11.0", "2025-06-01", notice="2025-06-02"),
            release("1.11.0", "2025-06-01", symbol="example.Other"),
            release("1.11.0", "2025-06-01", notice="2025-06-01",
                    replacement="example.OtherMigration"),
        ):
            with self.subTest(record=record):
                self.check(self.history + [record])

    def test_conflicting_notices_cannot_reuse_an_earlier_window(self):
        later = release("1.11.0", "2025-06-01", notice="2025-06-01",
                        replacement="example.OtherMigration")
        later["notice"]["replacement"] = "example.OtherMigration"
        self.check(self.history + [later])
        self.check(self.history + [dict(later, replacement=None)])

    def test_malformed_shapes_and_missing_proof_fail_closed(self):
        later = release("1.11.0", "2025-06-01", notice="2025-06-01")
        for record in (None, {}, dict(later, extra=True), dict(later, notice=True),
                       dict(later, notice=dict(later["notice"], evidence="")),
                       dict(later, replacement=dict(later["replacement"], evidence=1)),
                       dict(later, publication=dict(later["publication"], registry=" "))):
            with self.subTest(record=record):
                self.check(self.history + [record])
        self.check(tuple(self.history))
        self.check(self.history, symbol=None)

    def test_scanner_examples_retain_in_1x_even_with_evidence(self):
        # A rehearsal uses fictional dates, not the actual scanner history.
        for name in ("CompactClassesScanner", "CompactScanResult"):
            symbol = "io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat." + name
            with self.subTest(symbol=symbol):
                history = [dict(record, symbol=symbol) for record in self.history]
                self.check(history, target="1.11.0", symbol=symbol)
                self.check(history, symbol=symbol, expected="eligible-for-review")


if __name__ == "__main__":
    unittest.main()
