"""Focused caller report and diagnostic controls; no Gradle or network needed."""

from copy import deepcopy
from itertools import count
import json
from types import SimpleNamespace
import unittest

import callers


OUTER_RUN = "12345678-1000-4000-8000-0123456789ab"


def sample_graphs():
    pins = json.loads((callers.HERE.parents[1] / "gradle/api-baseline.json").read_text(encoding="utf-8"))["artifacts"]
    modules = {module for case in (*callers.CASES, callers.SCANNER) for module in callers._origin_modules(case).values()}
    baseline, candidate = {}, {}
    for module in modules - {"caller"}:
        if module.startswith(callers.TOOLKIT):
            baseline[module] = ["0.17.0", pins[module.split(":", 1)[1]]["jar"]]
            candidate[module] = ["0.51.0-SNAPSHOT", callers.fingerprint(module + " candidate")]
        else:
            version = "5.7.0" if module == "com.hazelcast:hazelcast" else "1.2.3"
            baseline[module] = candidate[module] = [version, callers.fingerprint(module)]
    return baseline, candidate


def sample_report(boot, before, after):
    seq = count(1)
    graphs = dict(baseline=before, candidate=after)
    inputs = {lane: callers.fingerprint(graph) for lane, graph in graphs.items()}
    externals = callers.fingerprint(callers._external(before))
    report = {lane: {} for lane in ("control", "unchanged", "rebuilt", "new", "negative")}
    if boot == "3":
        report["scanner"] = {}
    for lane, records in report.items():
        for case in (callers.LEGACY if lane in ("control", "unchanged", "rebuilt") else
                     (callers.SCANNER,) if lane == "scanner" else callers.NEW):
            compiler = "baseline" if lane in ("control", "unchanged", "negative") else "candidate"
            runtime = "baseline" if lane == "control" else "candidate"
            compilation = dict(boot=boot, case=case, lane=compiler, run=f"{next(seq):032x}", release="17",
                               outerRun=OUTER_RUN, sources=callers._source_hashes(case), inputs=inputs[compiler],
                               externals=externals)
            if lane == "negative":
                records[case] = dict(compile=compilation, diagnostics=callers._expected_negative(case))
                continue
            if lane == "unchanged":
                old = report["control"][case]
                record = {key: deepcopy(value) for key, value in old.items() if key != "runtime"}
            else:
                # Legacy control and rebuild can intentionally produce identical class bytes.
                classes = {name: callers.fingerprint(name) for name in callers._classes(case)}
                record = dict(compile=compilation, classes=classes, caller=callers.fingerprint(classes),
                              archive=callers.fingerprint(compilation), targets=callers._expected_targets(case))
            origins = {}
            for name, module in callers._origin_modules(case).items():
                origins[name] = [module, None, record["archive"]] if module == "caller" else [module, *graphs[runtime][module]]
            record["runtime"] = dict(lane=runtime, run=f"{next(seq):032x}", inputs=inputs[runtime], externals=externals,
                                     compileStamp=callers._compile_stamp(record["compile"], record["caller"]),
                                     observations=callers._expected_observations(case), origins=origins)
            records[case] = record
    return report


class EvidenceTests(unittest.TestCase):
    def setUp(self):
        self.before, self.after = sample_graphs()
        self.report = sample_report("3", self.before, self.after)

    def reject(self, reason):
        with self.assertRaisesRegex(ValueError, reason):
            callers.validate(self.report, "3", OUTER_RUN, self.before, self.after)

    def test_exact_boot_lane_sets_and_identical_rebuilt_bytes(self):
        for boot in ("2", "3", "4"):
            with self.subTest(boot=boot):
                evidence = sample_report(boot, self.before, self.after)
                callers.validate(json.loads(json.dumps(evidence)), boot, OUTER_RUN, self.before, self.after)
                old, rebuilt = (evidence[lane]["LegacyTwo"] for lane in ("control", "rebuilt"))
                self.assertEqual(old["caller"], rebuilt["caller"])
                self.assertNotEqual(old["archive"], rebuilt["archive"])
        with self.assertRaisesRegex(ValueError, "Wrong caller lane set"):
            callers.validate(self.report, "4", OUTER_RUN, self.before, self.after)

    def test_replayed_whole_caller_object(self):
        with self.assertRaisesRegex(ValueError, "Wrong outer caller run"):
            callers.validate(self.report, "3", "12345678-1000-4000-8000-0123456789ac", self.before, self.after)

    def test_replayed_whole_graph_with_same_run(self):
        self.after[callers.TOOLKIT + "scan-api"][1] = "f" * 64
        self.reject("Wrong caller graph inputs")

    def test_replayed_entire_baseline_graph_with_same_run(self):
        self.before[callers.TOOLKIT + "scan-api"][1] = "f" * 64
        self.reject("Wrong caller graph inputs")

    def test_missing_and_equal_count_wrong_cases(self):
        omitted = self.report["new"].pop("TaggedIMap")
        self.reject("Wrong caller case set: new")
        self.report["new"]["LegacyTwo"] = omitted
        self.reject("Wrong caller case set: new")

    def test_swapped_equal_count_cases(self):
        new = self.report["new"]
        new["IMapThree"], new["TaggedIMap"] = new["TaggedIMap"], new["IMapThree"]
        self.reject("Wrong caller compilation lane")

    def test_replayed_baseline_runtime(self):
        baseline = deepcopy(self.report["control"]["LegacyTwo"]["runtime"])
        candidate = self.report["unchanged"]["LegacyTwo"]["runtime"]
        self.report["unchanged"]["LegacyTwo"]["runtime"] = baseline
        self.reject("Wrong caller runtime lane")
        baseline["lane"] = "candidate"
        self.reject("replayed caller launch nonce")
        baseline.update(run=candidate["run"], inputs=candidate["inputs"])
        self.reject("Wrong caller graph origin")

    def test_rebuild_uses_old_compile(self):
        old = self.report["control"]["LegacyTwo"]
        rebuild = self.report["rebuilt"]["LegacyTwo"]
        compile_info = deepcopy(rebuild["compile"])
        rebuild["compile"] = deepcopy(old["compile"])
        self.reject("Wrong caller compilation lane")
        rebuild["compile"].update(lane="candidate", inputs=compile_info["inputs"])
        self.reject("replayed caller compilation nonce")
        rebuild["compile"] = compile_info
        rebuild["runtime"]["compileStamp"] = old["runtime"]["compileStamp"]
        self.reject("Wrong caller compilation stamp")

    def test_changed_source(self):
        self.report["rebuilt"]["LegacyTwo"]["compile"]["sources"]["LegacyTwo.java"] = "f" * 64
        self.reject("Changed caller source")

    def test_replaced_unchanged_bytes(self):
        record = self.report["unchanged"]["LegacyFour"]
        record["classes"]["upgrade.callers.LegacyFour"] = "f" * 64
        record["caller"] = callers.fingerprint(record["classes"])
        self.reject("Unchanged caller did not reuse the baseline compilation")

    def test_retargeted_method_reference(self):
        reference = self.report["rebuilt"]["LegacyFour"]["targets"]["reference"]
        reference[-1] = "(Ljavax/cache/CacheManager;Lcom/hazelcast/core/HazelcastInstance;)V"
        self.reject("Wrong call targets")

    def test_missing_runtime_check(self):
        del self.report["new"]["TaggedCombined"]["runtime"]["observations"]["reference.nullAlias"]
        self.reject("Wrong caller runtime observations")

    def test_duplicate_launch(self):
        self.report["new"]["TaggedCombined"]["runtime"]["run"] = self.report["control"]["LegacyTwo"]["runtime"]["run"]
        self.reject("replayed caller launch nonce")

    def test_mixed_external_inputs(self):
        self.report["new"]["TaggedCombined"]["runtime"]["externals"] = "f" * 64
        self.reject("Wrong caller external inputs")

    def test_wrong_origin_module(self):
        self.report["scanner"]["ScannerCaller"]["runtime"]["origins"]["org.reflections.Reflections"][0] = "caller"
        self.reject("Invalid caller origin")

    def test_wrong_compiler_rejection(self):
        self.report["negative"]["TaggedCombined"]["diagnostics"]["reference"] = "compiler.err.cant.access"
        self.reject("Wrong compiler rejection")


class ParserTests(unittest.TestCase):
    def test_resolves_actually_used_bootstrap(self):
        owner = callers.COMBINED.replace(".", "/")
        descriptor = "(Ljavax/cache/CacheManager;Lcom/hazelcast/core/HazelcastInstance;)V"
        listing = f"""header
{{
  static java.lang.Object direct();
         4: invokespecial #18  // Method {owner}."<init>":{descriptor}
  static java.lang.Object reference();
         0: invokedynamic #19,  0 // InvokeDynamic #1:apply:()Ljava/util/function/BiFunction;
}}
BootstrapMethods:
  0: #21 REF_invokeStatic java/lang/invoke/LambdaMetafactory.metafactory:()V
    Method arguments:
      #14 ()V
      #15 REF_newInvokeSpecial {owner}."<init>":()V
      #16 ()V
  1: #21 REF_invokeStatic java/lang/invoke/LambdaMetafactory.metafactory:()V
    Method arguments:
      #14 ()V
      #18 REF_newInvokeSpecial {owner}."<init>":{descriptor}
      #16 ()V
InnerClasses:
"""
        self.assertEqual(callers._targets(listing), {
            "direct": ["invokespecial", callers.COMBINED, "<init>", descriptor],
            "reference": ["REF_newInvokeSpecial", callers.COMBINED, "<init>", descriptor],
        })
        altered = listing.replace("InvokeDynamic #1", "InvokeDynamic #0")
        self.assertEqual(callers._targets(altered)["reference"][-1], "()V")

    def test_missing_dependency_is_not_missing_binder(self):
        missing = "compiler.err.cant.resolve.location: kindname.class, HazelcastIMapNearCacheMetricsBinder, , , "
        compiler_output = f"""TaggedIMap.java:4:1: {missing}(compiler.misc.location: kindname.package, {callers.METRICS[:-1]}, null)
TaggedIMap.java:9:1: {missing}(compiler.misc.location: kindname.class, upgrade.callers.TaggedIMap, null)
2 errors
"""
        result = SimpleNamespace(returncode=1, stdout="", stderr=compiler_output)
        self.assertEqual(callers._negative_diagnostics("TaggedIMap", result), callers._expected_negative("TaggedIMap"))
        result.stderr = compiler_output.replace("kindname.class, HazelcastIMapNearCacheMetricsBinder",
                                                "kindname.class, HazelcastInstance", 1)
        with self.assertRaisesRegex(ValueError, "Expected only javac diagnostics for the missing IMap binder type"):
            callers._negative_diagnostics("TaggedIMap", result)
        bad_code = compiler_output.splitlines()[1].replace(":9:1:", ":9:2:").replace("err.cant.resolve.location", "err.cant.access")
        result.stderr = compiler_output.replace("2 errors", bad_code + "\n3 errors")
        with self.assertRaisesRegex(ValueError, "Expected only javac diagnostics for the missing IMap binder type"):
            callers._negative_diagnostics("TaggedIMap", result)


if __name__ == "__main__":
    unittest.main()
