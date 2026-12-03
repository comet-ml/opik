import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import check_workflow_artifact_secrets as hook

UPLOAD = "actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9"

GUARDED = f"""
jobs:
  e2e:
    runs-on: ubuntu-latest
    env:
      OPENAI_API_KEY: ${{{{ secrets.OPENAI_API_KEY_E2E }}}}
    steps:
      - run: npm test
      - name: Check reports for secrets
        id: secret-scan
        if: always()
        env:
          SCAN_SECRET_OPENAI_API_KEY_E2E: ${{{{ secrets.OPENAI_API_KEY_E2E }}}}
        run: python3 .github/scripts/check_reports_for_secrets.py reports "${{{{ github.workspace }}}}/backend.log"
      - name: Upload reports
        if: always() && steps.secret-scan.outcome == 'success'
        uses: {UPLOAD}
        with:
          path: |
            reports/results.json
            ${{{{ github.workspace }}}}/backend.log
"""


class CheckWorkflowArtifactSecretsTest(unittest.TestCase):
    def repo(
        self, workflow: str, config: str = "", actions: dict[str, str] | None = None
    ) -> Path:
        root = Path(tempfile.mkdtemp())
        (root / ".github" / "workflows").mkdir(parents=True)
        (root / ".github" / "workflows" / "ci.yml").write_text(
            textwrap.dedent(workflow)
        )
        (root / ".github" / "artifact-secret-scan.yml").write_text(
            textwrap.dedent(config)
        )
        for name, body in (actions or {}).items():
            (root / ".github" / "actions" / name).mkdir(parents=True)
            (root / ".github" / "actions" / name / "action.yml").write_text(
                textwrap.dedent(body)
            )
        return root

    def errors(self, *args, **kwargs) -> list[str]:
        return hook.check_repo(self.repo(*args, **kwargs))

    def test_guarded_job_passes(self) -> None:
        self.assertEqual(self.errors(GUARDED), [])
        narrowed = GUARDED.replace(
            "== 'success'\n",
            "== 'success' && (github.event_name == 'push' || inputs.upload)\n",
        )
        self.assertEqual(self.errors(narrowed), [])

    def test_job_without_scan_step_fails(self) -> None:
        workflow = f"""
        jobs:
          e2e:
            steps:
              - run: echo ${{{{ secrets.API_TOKEN }}}}
              - uses: {UPLOAD}
                with:
                  path: logs
        """
        [error] = self.errors(workflow)
        self.assertIn("ci.yml:e2e", error)
        self.assertIn("API_TOKEN", error)
        self.assertIn("no `secret-scan` step", error)

    def test_each_rule_is_enforced(self) -> None:
        cases = {
            "missing env": (
                "SCAN_SECRET_OPENAI_API_KEY_E2E: ${{ secrets.OPENAI_API_KEY_E2E }}",
                "OTHER: x",
                "needs `SCAN_SECRET_OPENAI_API_KEY_E2E",
            ),
            "upload not gated": (
                "if: always() && steps.secret-scan.outcome == 'success'",
                "if: always()",
                "needs `if: always() && steps.secret-scan.outcome == 'success'`",
            ),
            "gate ORed away": (
                "always() && steps.secret-scan",
                "always() || steps.secret-scan",
                "needs `if: always() && ",
            ),
            "condition ORed after the gate": (
                "== 'success'\n",
                "== 'success' || github.event_name == 'push'\n",
                "needs `if: always() && ",
            ),
            "path not scanned": (
                "reports/results.json",
                "other/results.json",
                "`other/results.json` is not passed",
            ),
            "scan skipped when the job fails": (
                "id: secret-scan\n        if: always()\n",
                "id: secret-scan\n",
                "give the `secret-scan` step an `if:`",
            ),
            "scan runs on fewer outcomes than the upload": (
                "id: secret-scan\n        if: always()\n",
                "id: secret-scan\n        if: failure()\n",
                "needs `if: failure() && steps.secret-scan.outcome == 'success'`",
            ),
        }
        for label, (old, new, message) in cases.items():
            with self.subTest(label):
                errors = self.errors(GUARDED.replace(old, new))
                self.assertEqual(len(errors), 1, errors)
                self.assertIn(message, errors[0])

    def test_excluded_upload_paths_need_no_scan(self) -> None:
        workflow = GUARDED.replace(
            "reports/results.json\n",
            "reports/results.json\n            !reports/private/**\n",
        )
        self.assertEqual(self.errors(workflow), [])

    def test_scan_after_first_upload_fails(self) -> None:
        workflow = f"""
        jobs:
          e2e:
            steps:
              - name: Upload logs
                if: always() && steps.secret-scan.outcome == 'success'
                uses: {UPLOAD}
                with:
                  path: logs
              - id: secret-scan
                if: always()
                env:
                  SCAN_SECRET_API_TOKEN: ${{{{ secrets.API_TOKEN }}}}
                run: python3 .github/scripts/check_reports_for_secrets.py logs
        """
        [error] = self.errors(workflow)
        self.assertIn("must run before the first upload", error)

    def test_workflow_env_secrets_count(self) -> None:
        workflow = "env:\n  ALLURE_TOKEN: ${{ secrets.ALLURE_TOKEN }}\n" + GUARDED
        [error] = self.errors(workflow)
        self.assertIn("SCAN_SECRET_ALLURE_TOKEN", error)

    def test_only_expressions_count_as_secret_references(self) -> None:
        workflow = f"""
        jobs:
          docs:
            steps:
              - run: python3 tools/secrets.py && echo ${{{{ steps.secrets.outputs.name }}}} ${{{{ secrets.GITHUB_TOKEN }}}}
              - uses: {UPLOAD}
                with:
                  path: site
        """
        self.assertEqual(self.errors(workflow), [])

    def test_not_credentials_are_not_required_in_the_scan(self) -> None:
        workflow = GUARDED.replace(
            "OPENAI_API_KEY: ${{ secrets.OPENAI_API_KEY_E2E }}",
            "OPENAI_API_KEY: ${{ secrets.OPENAI_API_KEY_E2E }}\n      OPENAI_ORG_ID: ${{ secrets.OPENAI_ORG_ID }}",
        )
        self.assertEqual(len(self.errors(workflow)), 1)
        config = "not_credentials:\n  OPENAI_ORG_ID: organization id\n"
        self.assertEqual(self.errors(workflow, config), [])

    def test_exemptions_need_a_reason_and_an_existing_job(self) -> None:
        unguarded = GUARDED.replace("id: secret-scan", "id: other")
        self.assertEqual(
            self.errors(
                unguarded, "exempt_jobs:\n  ci.yml:e2e: uploads only a digest\n"
            ),
            [],
        )
        self.assertIn(
            "needs a reason",
            self.errors(unguarded, "exempt_jobs:\n  ci.yml:e2e: ''\n")[0],
        )
        self.assertIn(
            "does not exist",
            self.errors(GUARDED, "exempt_jobs:\n  ci.yml:gone: old job\n")[0],
        )

    def test_uploads_inside_composite_actions_count(self) -> None:
        action = f"""
        runs:
          using: composite
          steps:
            - uses: {UPLOAD}
              with:
                path: logs
        """
        workflow = """
        jobs:
          e2e:
            steps:
              - run: echo ${{ secrets.API_TOKEN }}
              - uses: ./.github/actions/save-logs
        """
        [error] = self.errors(workflow, actions={"save-logs": action})
        self.assertIn("no `secret-scan` step", error)

    def test_caches_in_jobs_with_secrets_need_a_reason(self) -> None:
        cached = GUARDED.replace(
            "      - run: npm test\n",
            "      - uses: actions/cache@v6\n"
            "        with:\n"
            "          path: ~/.npm\n"
            "          key: npm\n"
            "      - run: npm test\n",
        )
        entry = "ci.yml:e2e:~/.npm"
        [error] = self.errors(cached)
        self.assertIn(f"list `{entry}` under `caches`", error)
        self.assertEqual(
            self.errors(cached, f"caches:\n  {entry}: npm downloads\n"), []
        )
        self.assertIn(
            "needs a reason", self.errors(cached, f"caches:\n  {entry}: ''\n")[0]
        )
        self.assertIn(
            "not cached by a job that uses secrets",
            self.errors(GUARDED, f"caches:\n  {entry}: npm downloads\n")[0],
        )
        without_secrets = cached.replace("secrets.OPENAI_API_KEY_E2E", "vars.KEY")
        self.assertEqual(self.errors(without_secrets), [])

    def test_repository_workflows_pass(self) -> None:
        self.assertEqual(hook.check_repo(Path(__file__).resolve().parent.parent), [])


if __name__ == "__main__":
    unittest.main()
