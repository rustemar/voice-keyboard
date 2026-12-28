import unittest

from check import coordinates


class DependencyReportTest(unittest.TestCase):
    def report(self, tree):
        return f"releaseRuntimeClasspath - Runtime classpath of /release.\n{tree}\n\nBUILD SUCCESSFUL in 3s\n"

    def test_resolved_versions_include_transitive_dependencies(self):
        tree = ("+--- org.example:one:1.0 -> 1.1\n"
                "|    +--- org.example:two:2.0 (*)\n"
                "\\--- org.example:one:1.1 (c)")
        self.assertEqual(coordinates(self.report(tree)), {"org.example:one:1.1", "org.example:two:2.0"})

    def test_reject_incomplete_or_unrecognized_resolutions(self):
        for tree in ("+--- org.example:one:1.0 FAILED", "+--- project :unlisted", "No dependencies"):
            with self.subTest(tree=tree), self.assertRaises(ValueError):
                coordinates(self.report(tree))

    def test_reject_wrong_configuration_and_incomplete_logs(self):
        report = self.report("+--- org.example:one:1.0")
        for bad in (report.replace("releaseRuntime", "debugRuntime"), report.split("BUILD")[0]):
            with self.assertRaises(ValueError):
                coordinates(bad)
