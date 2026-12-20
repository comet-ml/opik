import ctypes
import io
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import pending_pr_comments as ppc

AUTHOR = "dev"
PR = {"user": {"login": AUTHOR}, "state": "open", "merged_at": None}
REPLY_FOOTER = "\n\n🤖 *Reply posted via /address-github-pr-comments*"
REVIEW_FOOTER = "\n\n🤖 *Review posted via /review-github-pr*"


def node(login, body, database_id, created="2026-12-01T10:00:00Z"):
    return {
        "databaseId": database_id,
        "url": f"https://x/{database_id}",
        "createdAt": created,
        "body": body,
        "author": {"login": login},
    }


def thread(*comments, resolved=False):
    return {
        "isResolved": resolved,
        "isOutdated": False,
        "path": "a.py",
        "line": 3,
        "comments": {"nodes": list(comments)},
    }


def issue(comment_id, login, body, created):
    return {
        "id": comment_id,
        "user": {"login": login},
        "body": body,
        "created_at": created,
        "html_url": f"https://x/i{comment_id}",
    }


def review(review_id, login, state, body, submitted):
    return {
        "id": review_id,
        "user": {"login": login},
        "state": state,
        "body": body,
        "submitted_at": submitted,
        "html_url": f"https://x/r{review_id}",
    }


def ids(items):
    return [item["id"] for item in items]


def quote_reply(login, body, response="Fixed in abc123."):
    quoted = "\n".join(f"> {line}" for line in ppc.normalize(body).split("\n"))
    return f"> @{login} wrote in their review (COMMENTED):\n>\n{quoted}\n\n{response}{REPLY_FOOTER}"


class InlineThreads(unittest.TestCase):
    def classify(self, *threads):
        return ppc.classify(PR, list(threads), [], [])

    def test_unanswered_reviewer_comment_is_pending(self):
        self.assertEqual(ids(self.classify(thread(node("baz-reviewer", "### Bug", 1)))), ["inline:1"])

    def test_resolved_thread_is_not_pending(self):
        self.assertEqual(self.classify(thread(node("alice", "nit", 1), resolved=True)), [])

    def test_author_reply_returns_the_ball(self):
        self.assertEqual(self.classify(thread(node("alice", "nit", 1), node(AUTHOR, "Done.", 2))), [])

    def test_marker_reply_returns_the_ball(self):
        self.assertEqual(self.classify(thread(node("alice", "nit", 1), node("someone", "Fixed" + REPLY_FOOTER, 2))), [])

    def test_reviewer_pushback_after_answer_is_pending_again(self):
        items = self.classify(
            thread(node("alice", "nit", 1), node(AUTHOR, "Done.", 2), node("alice", "Still wrong", 3))
        )
        self.assertEqual(ids(items), ["inline:3"])

    def test_baz_acknowledgement_after_answer_is_not_pending(self):
        items = self.classify(
            thread(
                node("baz-reviewer", "### Bug", 1),
                node(AUTHOR, "Skipping — by design", 2),
                node("baz-reviewer", "Got it", 3),
            )
        )
        self.assertEqual(items, [])

    def test_baz_thanks_after_answer_is_not_pending(self):
        items = self.classify(
            thread(
                node("baz-reviewer", "### Bug", 1),
                node(AUTHOR, "Skipping — by design", 2),
                node("baz-reviewer", "Thanks for the detailed context—I agree", 3),
            )
        )
        self.assertEqual(items, [])

    def test_baz_pushback_after_answer_is_pending_again(self):
        items = self.classify(
            thread(
                node("baz-reviewer", "### Bug", 1),
                node(AUTHOR, "Fixed in abc", 2),
                node("baz-reviewer", "Still wrong: the retry path skips the check", 3),
            )
        )
        self.assertEqual(ids(items), ["inline:3"])

    def test_baz_pushback_that_opens_with_thanks_is_pending(self):
        for reply in (
            "Thanks, but this is still wrong: the retry skips the check.",
            "Got it — however the null path still leaks.",
            "Understood, though the timeout is still unbounded.",
            "Thanks for the reply.\n\n### Retry still skips the check\nThe retry path ...",
        ):
            with self.subTest(reply=reply):
                items = self.classify(
                    thread(
                        node("baz-reviewer", "### Bug", 1),
                        node(AUTHOR, "Fixed in abc", 2),
                        node("baz-reviewer", reply, 3),
                    )
                )
                self.assertEqual(ids(items), ["inline:3"])

    def test_long_baz_acknowledgement_is_not_pending(self):
        reply = (
            "Got it—task-level catches are still appropriate when the task performs additional fallible operations "
            "beyond a self-handling method. I'll save this guidance to memory after the PR is merged."
        )
        items = self.classify(
            thread(
                node("baz-reviewer", "### Bug", 1),
                node(AUTHOR, "Skipping — by design", 2),
                node("baz-reviewer", reply, 3),
            )
        )
        self.assertEqual(items, [])

    def test_baz_resolution_notice_is_not_pending(self):
        items = self.classify(
            thread(
                node("baz-reviewer", "### Bug", 1),
                node(AUTHOR, "Fixed in abc", 2),
                node("baz-reviewer", "Commit abc **addressed** this comment by …", 3),
            )
        )
        self.assertEqual(items, [])

    def test_baz_resolution_notice_before_our_reply_still_needs_one(self):
        items = self.classify(
            thread(node("baz-reviewer", "### Bug", 1), node("baz-reviewer", "Commit abc **addressed** this comment", 2))
        )
        self.assertEqual(ids(items), ["inline:1"])

    def test_own_review_github_pr_comment_counts_as_feedback(self):
        self.assertEqual(ids(self.classify(thread(node(AUTHOR, "Bug" + REVIEW_FOOTER, 1)))), ["inline:1"])

    def test_long_thread_replies_to_its_root(self):
        # comments holds the latest 100; the root comes from its own field.
        long_thread = thread(node("alice", "Still wrong", 150))
        long_thread["root"] = {"nodes": [{"databaseId": 1}]}
        items = self.classify(long_thread)
        self.assertEqual((ids(items), items[0]["thread_root_id"]), (["inline:150"], 1))

    def test_own_note_is_not_pending(self):
        self.assertEqual(self.classify(thread(node(AUTHOR, "note to self", 1))), [])


class IssueComments(unittest.TestCase):
    def classify(self, *comments):
        return ppc.classify(PR, [], list(comments), [])

    def test_ci_bots_and_baz_header_are_ignored(self):
        items = self.classify(
            issue(1, "github-actions[bot]", "<!-- precommit-timing --> table", "2026-12-01T10:00:00Z"),
            issue(2, "comet-ci-bot", "✅ **Test environment is now available!**", "2026-12-01T10:01:00Z"),
            issue(3, "baz-reviewer", "<!-- baz-pr-header --> summary", "2026-12-01T10:02:00Z"),
            issue(4, "copilot-swe-agent", "Resolved in merge commit", "2026-12-01T10:03:00Z"),
        )
        self.assertEqual(items, [])

    def test_reviewer_comment_is_pending_until_quote_replied(self):
        body = "Could you also cover the empty case?"
        self.assertEqual(ids(self.classify(issue(1, "alice", body, "2026-12-01T10:00:00Z"))), ["issue:1"])
        replied = self.classify(
            issue(1, "alice", body, "2026-12-01T10:00:00Z"),
            issue(2, AUTHOR, quote_reply("alice", body), "2026-12-01T11:00:00Z"),
        )
        self.assertEqual(replied, [])

    def test_author_mention_reply_answers(self):
        items = self.classify(
            issue(1, "alice", "Why this approach?", "2026-12-01T10:00:00Z"),
            issue(2, AUTHOR, "@alice because the DAO already scopes it.", "2026-12-01T11:00:00Z"),
        )
        self.assertEqual(items, [])

    def test_mention_of_a_longer_login_does_not_answer(self):
        comments = [
            issue(1, "alice", "Why this default?", "2026-12-01T10:00:00Z"),
            issue(2, AUTHOR, "@alice2 thanks, fixed", "2026-12-01T11:00:00Z"),
        ]
        self.assertEqual(ids(self.classify(*comments)), ["issue:1"])

    def test_mention_ignores_case(self):
        comments = [
            issue(1, "alice", "Why this default?", "2026-12-01T10:00:00Z"),
            issue(2, AUTHOR, "@Alice it matches the backend default.", "2026-12-01T11:00:00Z"),
        ]
        self.assertEqual(self.classify(*comments), [])

    def test_qa_radar_failure_is_its_own_category(self):
        items = self.classify(issue(1, "comet-ci-bot", "### QA radar · ❌ 2 of 9 flows failed", "2026-12-01T10:00:00Z"))
        self.assertEqual([(i["id"], i["category"]) for i in items], [("issue:1", "qa-radar")])

    def test_qa_radar_pass_and_superseded_failure_are_not_pending(self):
        items = self.classify(
            issue(1, "comet-ci-bot", "### QA radar · ❌ 2 of 9 flows failed", "2026-12-01T10:00:00Z"),
            issue(2, "comet-ci-bot", "### QA radar · ✅ Already covered by a test", "2026-12-01T12:00:00Z"),
        )
        self.assertEqual(items, [])


class ReviewBodies(unittest.TestCase):
    def classify(self, reviews, issue_comments=()):
        return ppc.classify(PR, [], list(issue_comments), list(reviews))

    def test_changes_requested_body_is_pending(self):
        items = self.classify(
            [review(1, "alice", "CHANGES_REQUESTED", "Please investigate RQ", "2026-12-01T10:00:00Z")]
        )
        self.assertEqual(ids(items), ["review:1"])

    def test_commented_body_is_pending_even_with_inline_comments(self):
        # The inline nit is its own thread; the body's request is only here.
        items = self.classify([review(1, "alice", "COMMENTED", "Also update the API docs", "2026-12-01T10:00:00Z")])
        self.assertEqual(ids(items), ["review:1"])

    def test_empty_commented_review_is_not_pending(self):
        self.assertEqual(self.classify([review(1, "baz-reviewer", "COMMENTED", "", "2026-12-01T10:00:00Z")]), [])

    def test_only_latest_review_per_reviewer_counts(self):
        items = self.classify(
            [
                review(1, "alice", "CHANGES_REQUESTED", "Blockers", "2026-12-01T10:00:00Z"),
                review(2, "alice", "APPROVED", "LGTM", "2026-12-02T10:00:00Z"),
            ]
        )
        self.assertEqual(items, [])

    def test_approved_and_dismissed_are_not_pending(self):
        items = self.classify(
            [
                review(1, "alice", "APPROVED", "Looks good!", "2026-12-01T10:00:00Z"),
                review(2, "bob", "DISMISSED", "Approving.", "2026-12-01T10:00:00Z"),
            ]
        )
        self.assertEqual(items, [])

    def test_quote_reply_addresses_long_body(self):
        body = "Thanks for the PR. " * 40
        reply = issue(9, AUTHOR, quote_reply("alice", body), "2026-12-01T11:00:00Z")
        items = self.classify([review(1, "alice", "COMMENTED", body, "2026-12-01T10:00:00Z")], issue_comments=[reply])
        self.assertEqual(items, [])

    def test_author_thread_reply_reviews_do_not_hide_review_github_pr_review(self):
        items = self.classify(
            [
                review(1, AUTHOR, "COMMENTED", "Two blockers" + REVIEW_FOOTER, "2026-12-01T10:00:00Z"),
                review(2, AUTHOR, "COMMENTED", "", "2026-12-01T11:00:00Z"),
            ]
        )
        self.assertEqual(ids(items), ["review:1"])


class Normalize(unittest.TestCase):
    def test_round_trip_through_quote(self):
        body = "> quoted\nline   with   spaces\n\nnext"
        reply = quote_reply("alice", body)
        self.assertEqual(ppc.extract_quote(reply), ppc.normalize(body))

    def test_truncates_at_limit(self):
        self.assertEqual(len(ppc.normalize("x" * 500)), ppc.QUOTE_LIMIT + 1)


class FakeClock:
    def __init__(self):
        self.t = 0.0

    def now(self):
        return self.t

    def sleep(self, seconds):
        self.t += seconds


class Watch(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.state = ppc.State(self.tmp.name, "o/r", 1)
        self.clock = FakeClock()
        self.checks = []

    def tearDown(self):
        self.tmp.cleanup()

    def run_watch(self, items_at, meta_at=lambda t: {"head": "a", "state": "OPEN"}, **kwargs):
        def fetch_items():
            self.checks.append(self.clock.t)
            return items_at(self.clock.t)

        kwargs.setdefault("schedule", (600, 1800))
        kwargs.setdefault("repeat", 3600)
        kwargs.setdefault("window", 7200)
        return ppc.watch(
            lambda: meta_at(self.clock.t),
            fetch_items,
            self.state,
            now=self.clock.now,
            sleep=self.clock.sleep,
            poll=60,
            **kwargs,
        )

    def test_nothing_pending_stops_quietly_at_window_end(self):
        outcome, reason = self.run_watch(lambda t: [])
        self.assertEqual(outcome, "stopped")
        self.assertIn("window", reason)
        self.assertEqual(self.checks[:3], [600, 1800, 5400])

    def test_first_check_is_ten_minutes_after_push(self):
        outcome, (new, _) = self.run_watch(lambda t: [{"id": "inline:1"}])
        self.assertEqual(outcome, "new")
        self.assertEqual(self.checks, [600])
        self.assertEqual(ids(new), ["inline:1"])

    def test_already_reported_items_do_not_prompt_again(self):
        self.state.save({"reported": ["inline:1"]})
        outcome, _ = self.run_watch(lambda t: [{"id": "inline:1"}])
        self.assertEqual(outcome, "stopped")

    def test_one_new_item_prompts_with_all_pending(self):
        self.state.save({"reported": ["inline:1"]})
        outcome, (new, everything) = self.run_watch(
            lambda t: [{"id": "inline:1"}] + ([{"id": "inline:2"}] if t >= 1800 else [])
        )
        self.assertEqual(outcome, "new")
        self.assertEqual(ids(new), ["inline:2"])
        self.assertEqual(ids(everything), ["inline:1", "inline:2"])
        self.assertEqual(self.state.load()["reported"], ["inline:1", "inline:2"])

    def test_new_push_restarts_the_schedule(self):
        outcome, _ = self.run_watch(
            lambda t: [],
            meta_at=lambda t: {"head": "a" if t < 900 else "b", "state": "OPEN"},
        )
        self.assertEqual(outcome, "stopped")
        self.assertEqual(self.checks[:2], [600, 1500])

    def test_merged_pr_gets_a_final_check_then_stops(self):
        outcome, reason = self.run_watch(
            lambda t: [],
            meta_at=lambda t: {"head": "a", "state": "MERGED" if t >= 120 else "OPEN"},
        )
        self.assertEqual(outcome, "stopped")
        self.assertIn("merged", reason)
        self.assertEqual(self.checks, [600, 720])

    def test_comment_after_merge_is_caught(self):
        outcome, (new, _) = self.run_watch(
            lambda t: [{"id": "issue:7"}] if t >= 500 else [],
            meta_at=lambda t: {"head": "a", "state": "MERGED"},
        )
        self.assertEqual((outcome, ids(new)), ("new", ["issue:7"]))

    def test_opted_out_pr_is_not_watched(self):
        self.state.set_opted_out(True)
        outcome, _ = self.run_watch(lambda t: [{"id": "inline:1"}])
        self.assertEqual(outcome, "stopped")
        self.assertEqual(self.checks, [])

    def test_reopened_pr_keeps_its_schedule(self):
        outcome, (new, _) = self.run_watch(
            lambda t: [{"id": "issue:7"}] if t >= 1800 else [],
            meta_at=lambda t: {"head": "a", "state": "CLOSED" if 60 <= t < 300 else "OPEN"},
        )
        self.assertEqual((outcome, ids(new)), ("new", ["issue:7"]))
        self.assertEqual(self.checks, [600, 1800])

    def test_close_near_window_end_still_gets_its_final_check(self):
        outcome, (new, _) = self.run_watch(
            lambda t: [{"id": "issue:7"}] if t >= 7300 else [],
            meta_at=lambda t: {"head": "a", "state": "MERGED" if t >= 7000 else "OPEN"},
        )
        self.assertEqual((outcome, ids(new)), ("new", ["issue:7"]))

    def test_optout_stops_a_running_watch_within_a_poll(self):
        def meta(t):
            if t >= 900:
                self.state.set_opted_out(True)
            return {"head": "a", "state": "OPEN"}

        outcome, reason = self.run_watch(lambda t: [], meta_at=meta)
        self.assertEqual((outcome, reason), ("stopped", "opted out for this PR"))
        self.assertEqual(self.checks, [600])

    def test_new_items_do_not_undo_an_optout(self):
        self.state.set_opted_out(True)
        self.state.save({"reported": ["inline:1"]})
        self.assertTrue(self.state.opted_out())

    def test_gh_failures_retry_then_give_up(self):
        def failing(t):
            raise ppc.GhError("boom")

        outcome, reason = self.run_watch(failing)
        self.assertEqual(outcome, "stopped")
        self.assertIn("boom", reason)


class Claim(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.state = ppc.State(self.tmp.name, "o/r", 1)

    def tearDown(self):
        self.tmp.cleanup()

    def write_owner(self, pid, age=0):
        self.state.pid_path.write_text(f'{{"pid": {pid}, "poll": 60}}', encoding="utf-8")
        stamp = ppc.time.time() - age
        os.utime(self.state.pid_path, (stamp, stamp))

    def test_claim_publishes_a_complete_record_and_leaves_no_draft(self):
        self.assertIsNone(self.state.claim(60))
        self.assertEqual(
            ppc.json.loads(self.state.pid_path.read_text(encoding="utf-8")), {"pid": os.getpid(), "poll": 60}
        )
        self.assertEqual(sorted(p.name for p in Path(self.tmp.name).iterdir()), [self.state.pid_path.name])

    def test_losing_claim_leaves_no_draft(self):
        self.write_owner(os.getppid())
        self.assertEqual(self.state.claim(60), os.getppid())
        self.assertEqual(sorted(p.name for p in Path(self.tmp.name).iterdir()), [self.state.pid_path.name])

    def test_second_claim_sees_the_first_owner(self):
        self.assertIsNone(self.state.claim(60))
        self.assertEqual(self.state.claim(60), os.getpid())

    def test_live_owner_blocks_a_claim(self):
        self.write_owner(os.getppid())
        self.assertEqual(self.state.claim(60), os.getppid())

    def test_reused_pid_in_an_old_file_is_stale(self):
        # The PID is alive, but no watcher has touched the file for an hour.
        self.write_owner(os.getppid(), age=3600)
        self.assertIsNone(self.state.claim(60))
        self.assertEqual(self.state.running_pid(), os.getpid())

    def test_dead_owner_is_stale(self):
        child = subprocess.Popen([sys.executable, "-c", "pass"])
        child.wait()
        self.write_owner(child.pid)
        self.assertIsNone(self.state.claim(60))

    def test_release_keeps_another_owners_file(self):
        self.write_owner(os.getppid())
        self.state.release()
        self.assertTrue(self.state.pid_path.exists())

    def test_heartbeat_keeps_the_claim_fresh(self):
        self.assertIsNone(self.state.claim(60))
        old = ppc.time.time() - 3600
        os.utime(self.state.pid_path, (old, old))
        self.state.heartbeat()
        self.assertEqual(self.state.running_pid(), os.getpid())


class Arguments(unittest.TestCase):
    def test_non_positive_intervals_are_rejected(self):
        for flag, value in (("--repeat", "0"), ("--window", "-1"), ("--poll", "0"), ("--schedule", "600,0")):
            with self.subTest(flag=flag), mock.patch("sys.stderr", io.StringIO()):
                with self.assertRaises(SystemExit):
                    ppc.parse_args(["watch", flag, value])

    def test_defaults_parse(self):
        args = ppc.parse_args(["watch"])
        self.assertEqual((args.repeat, args.poll), (ppc.DEFAULT_REPEAT, ppc.DEFAULT_POLL))


class FakeGitHub:
    # Stands in for the gh CLI: answers the REST and GraphQL calls the script makes.
    def __init__(self, threads=(), issue_comments=(), reviews=(), states=("OPEN",)):
        self.threads = list(threads)
        self.issue_comments = list(issue_comments)
        self.reviews = list(reviews)
        self.states = list(states)
        self.pr_calls = 0
        self.fail_pr_calls = set()
        self.calls = []

    def __call__(self, args):
        self.calls.append(args)
        if "graphql" in args:
            return [{"data": {"repository": {"pullRequest": {"reviewThreads": {"nodes": self.threads}}}}}]
        path = next(arg for arg in args if arg.startswith("repos/"))
        if "/issues/" in path:
            return [self.issue_comments]
        if path.endswith("/reviews?per_page=100"):
            return [self.reviews]
        self.pr_calls += 1
        if self.pr_calls in self.fail_pr_calls:
            raise ppc.GhError("HTTP 502")
        state = self.states[min(self.pr_calls, len(self.states)) - 1]
        return {
            "user": {"login": AUTHOR},
            "state": "open" if state == "OPEN" else "closed",
            "merged_at": "2026-12-01T12:00:00Z" if state == "MERGED" else None,
            "head": {"sha": "a"},
            "html_url": "https://github.com/o/r/pull/1",
        }


class Cli(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.state = ppc.State(self.tmp.name, "o/r", 1)

    def tearDown(self):
        self.tmp.cleanup()

    def main(self, github, *argv, clock=None):
        out, err = io.StringIO(), io.StringIO()
        patches = [
            mock.patch.object(ppc, "gh", github),
            mock.patch("sys.stdout", out),
            mock.patch("sys.stderr", err),
        ]
        if clock:
            patches += [
                mock.patch.object(ppc.time, "time", clock.now),
                mock.patch.object(ppc.time, "sleep", clock.sleep),
            ]
        for patch in patches:
            patch.start()
        try:
            code = ppc.main(["--repo", "o/r", *argv])
        finally:
            for patch in reversed(patches):
                patch.stop()
        return code, out.getvalue(), err.getvalue()

    def watch(self, github, *extra):
        return self.main(
            github,
            "watch",
            "--pr",
            "1",
            "--state-dir",
            self.tmp.name,
            "--schedule",
            "600",
            "--poll",
            "60",
            *extra,
            clock=FakeClock(),
        )

    def pending_thread(self):
        return thread(node("baz-reviewer", "### Bug in the retry", 11))

    def test_check_prints_a_summary_and_one_line_per_item(self):
        code, out, _ = self.main(FakeGitHub(threads=[self.pending_thread()]), "check", "--pr", "1")
        self.assertEqual(code, 0)
        self.assertTrue(out.startswith("1 pending on PR #1 (https://github.com/o/r/pull/1) from @baz-reviewer"))
        self.assertIn("- [inline comment] @baz-reviewer a.py:3: ### Bug in the retry", out)

    def test_check_json_lists_items(self):
        code, out, _ = self.main(FakeGitHub(threads=[self.pending_thread()]), "check", "--pr", "1", "--json")
        report = ppc.json.loads(out)
        self.assertEqual((code, report["state"], ids(report["items"])), (0, "OPEN", ["inline:11"]))

    def test_check_with_nothing_pending(self):
        _, out, _ = self.main(FakeGitHub(), "check", "--pr", "1")
        self.assertEqual(out.strip(), "No pending PR comments to address on PR #1 (OPEN).")

    def test_gh_failure_prints_error_and_exits_1(self):
        def broken(args):
            raise ppc.GhError("gh: not logged in")

        code, out, err = self.main(broken, "check", "--pr", "1")
        self.assertEqual((code, out, err.strip()), (1, "", "ERROR gh: not logged in"))

    def test_watch_reports_new_then_releases_its_claim(self):
        code, out, _ = self.watch(FakeGitHub(threads=[self.pending_thread()]))
        self.assertEqual(code, 0)
        self.assertTrue(out.startswith("NEW 1 new, 1 pending on PR #1"), out)
        self.assertFalse(self.state.pid_path.exists())
        self.assertEqual(self.state.load()["reported"], ["inline:11"])
        code, out, _ = self.watch(FakeGitHub(threads=[self.pending_thread()], states=("MERGED",)))
        self.assertTrue(out.startswith("STOPPED PR #1: PR is merged"), out)

    def test_watch_defers_to_a_running_watcher(self):
        self.state.pid_path.write_text(f'{{"pid": {os.getppid()}, "poll": 60}}', encoding="utf-8")
        github = FakeGitHub(threads=[self.pending_thread()])
        code, out, _ = self.main(github, "watch", "--pr", "1", "--state-dir", self.tmp.name)
        self.assertEqual(code, 0)
        self.assertTrue(out.startswith(f"ALREADY_WATCHING PR #1 (pid {os.getppid()})"), out)
        self.assertEqual(github.calls, [])
        self.assertTrue(self.state.pid_path.exists())

    def test_watch_rides_out_failures_while_polling(self):
        github = FakeGitHub(threads=[self.pending_thread()])
        github.fail_pr_calls = {2, 3}
        _, out, _ = self.watch(github)
        self.assertTrue(out.startswith("NEW 1 new"), out)

    def test_optout_then_optin(self):
        args = ("--pr", "1", "--state-dir", self.tmp.name)
        _, out, _ = self.main(FakeGitHub(), "optout", *args)
        self.assertEqual(out.strip(), "PR #1: follow-up checks off.")
        _, out, _ = self.watch(FakeGitHub(threads=[self.pending_thread()]))
        self.assertEqual(out.strip(), "STOPPED PR #1: opted out for this PR")
        self.main(FakeGitHub(), "optin", *args)
        self.assertFalse(self.state.opted_out())


class Portability(unittest.TestCase):
    def test_subprocess_output_is_decoded_as_utf8(self):
        seen = {}

        def fake_run(cmd, **kwargs):
            seen.update(kwargs)
            return subprocess.CompletedProcess(cmd, 0, stdout="[]", stderr="")

        with mock.patch.object(ppc.subprocess, "run", fake_run):
            ppc.gh(["api", "x"])
        self.assertEqual((seen["encoding"], seen["errors"]), ("utf-8", "replace"))

    def test_output_survives_a_non_utf8_pipe(self):
        raw = io.BytesIO()
        cp1252 = io.TextIOWrapper(raw, encoding="cp1252")
        with mock.patch.object(ppc.sys, "stdout", cp1252), mock.patch.object(ppc.sys, "stderr", cp1252):
            ppc.use_utf8_output()
            print("QA radar · ❌ 2 of 9 flows failed 🤖")
            ppc.sys.stdout.flush()
        self.assertIn("❌".encode(), raw.getvalue())

    def test_live_and_dead_pids_on_this_platform(self):
        self.assertTrue(ppc.pid_alive(os.getpid()))
        child = subprocess.Popen([sys.executable, "-c", "pass"])
        child.wait()
        self.assertFalse(ppc.pid_alive(child.pid))

    def test_windows_probe_never_sends_a_signal(self):
        kernel32 = mock.Mock()
        kernel32.OpenProcess.return_value = 1234

        def exit_code(handle, ref):
            ref._obj.value = 259
            return 1

        kernel32.GetExitCodeProcess.side_effect = exit_code
        with (
            mock.patch.object(ppc.os, "name", "nt"),
            mock.patch.object(ppc.os, "kill", side_effect=AssertionError("os.kill must not run on Windows")),
            mock.patch.object(ctypes, "windll", mock.Mock(kernel32=kernel32), create=True),
        ):
            self.assertTrue(ppc.pid_alive(42))
            kernel32.OpenProcess.return_value = 0
            self.assertFalse(ppc.pid_alive(43))
        kernel32.CloseHandle.assert_called_once_with(1234)


if __name__ == "__main__":
    unittest.main()
