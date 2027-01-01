#!/usr/bin/env python3
"""Prepare or run one pinned external review; publishing and fixes stay with the caller."""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, TimeoutError as FutureTimeout
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import shutil
import signal
from string import Template
import subprocess
import sys
from typing import Callable, TextIO
from urllib.parse import urlsplit


SKILL_ROOT = Path(__file__).resolve().parent.parent
REVIEW_STATUS_LINE = re.compile(r"^Review status: (?:complete|incomplete)[ \t\r]*$", re.MULTILINE)
REQUIRED_SECTIONS = (
    "## Standards",
    "## Spec",
    "## Bugs and regressions",
    "## Coverage",
)
FOLLOWUP_SECTION = "## Previous findings"


def skill_version() -> str:
    skill_file = SKILL_ROOT / "SKILL.md"
    try:
        lines = skill_file.read_text(encoding="utf-8").splitlines()
    except OSError:
        return "unknown"
    if not lines or lines[0].strip() != "---":
        return "unknown"
    in_metadata = False
    for line in lines[1:]:
        stripped = line.strip()
        if stripped == "---":
            break
        if not line.startswith((" ", "\t")):
            in_metadata = stripped == "metadata:"
            continue
        if in_metadata:
            match = re.match(r"^\s+version:\s*[\"']?([^\"'#\s]+)[\"']?", line)
            if match:
                return match.group(1)
    return "unknown"


def git(repo: Path, *args: str) -> str:
    result = subprocess.run(
        ["git", "-C", str(repo), *args], capture_output=True, text=True, check=False
    )
    if result.returncode:
        raise ValueError("Git validation failed; check the checkout and requested commits.")
    return result.stdout.strip()


def commit(repo: Path, ref: str) -> str:
    return git(repo, "rev-parse", "--verify", "--end-of-options", ref + "^{commit}")


def review_skill_path(explicit: str | None) -> Path:
    if explicit:
        candidates = [Path(explicit).expanduser()]
    else:
        codex_home = Path(os.environ.get("CODEX_HOME", str(Path.home() / ".codex")))
        candidates = [
            Path.home() / ".agents/skills/code-review/SKILL.md",
            Path.home() / ".claude/skills/code-review/SKILL.md",
            codex_home / "skills/code-review/SKILL.md",
            Path.home() / ".gemini/config/skills/code-review/SKILL.md",
        ]
    for path in candidates:
        if path.is_file():
            return path.resolve()
    raise ValueError("The installed code-review/SKILL.md is required.")


def private_file(path: Path, body: str) -> None:
    with path.open("x", encoding="utf-8") as handle:
        os.chmod(path, 0o600)
        handle.write(body)


def write_manifest(output: Path, manifest: dict) -> None:
    (output / "invocation.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def terminate_process_group(process: subprocess.Popen[str]) -> None:
    for sig in (signal.SIGTERM, signal.SIGKILL):
        try:
            os.killpg(process.pid, sig)
        except ProcessLookupError:
            break
        if sig == signal.SIGTERM:
            try:
                process.wait(timeout=5)
                return
            except subprocess.TimeoutExpired:
                continue
    process.wait()


def copy_env(base_env: dict[str, str]) -> dict[str, str]:
    return base_env.copy()


def claude_env(base_env: dict[str, str]) -> dict[str, str]:
    env = base_env.copy()
    env.pop("CLAUDECODE", None)
    return env


def codex_command(output: Path, _review_skill: Path, _base: str, model: str) -> list[str]:
    return [
        "codex", "exec", "--model", model,
        "--config", 'model_reasoning_effort="high"',
        "--config", 'approval_policy="never"', "--sandbox", "read-only",
        "--enable", "multi_agent",
        "--ephemeral", "--json", "--output-last-message", str(output / "raw-review.md"),
        "-",
    ]


def claude_command(_output: Path, review_skill: Path, _base: str, model: str) -> list[str]:
    return [
        "claude", "--print", "--model", model, "--effort", "high",
        "--output-format", "json", "--no-session-persistence",
        "--permission-mode", "plan", "--permission-prompts", "none",
        "--add-dir", str(review_skill.parent),
        "--tools", "Read,Glob,Grep,Bash,Agent,Skill",
    ]


def gemini_command(output: Path, _review_skill: Path, base: str, model: str) -> list[str]:
    settings = {
        "agentMode": "",
        "permissions": {
            "allow": [
                "command(regex:^git rev-parse HEAD$)",
                rf"command(regex:^git diff {base}\.\.\.HEAD$)",
                rf"command(regex:^git log {base}\.\.HEAD --oneline$)",
            ],
            "deny": ["write_file(*)", "unsandboxed(*)", "read_url(*)", "execute_url(*)", "mcp(*)"],
        },
    }
    return [
        "agy", "--model", model, "--sandbox", "--settings", json.dumps(settings),
        "--input-format", "stream-json", "--output-format", "stream-json",
        "--log-file", str(output / "agy.log"),
    ]


def unfinished_antigravity_turn(result: object) -> bool:
    return (
        isinstance(result, dict) and result.get("status") == "SUCCESS" and not result.get("error")
        and isinstance(result.get("response"), str)
        and not REVIEW_STATUS_LINE.search(result["response"])
    )


def antigravity_turn(
    process: subprocess.Popen[str], prompt: str, stdout: TextIO, expected_model: str
) -> None:
    assert process.stdin is not None and process.stdout is not None

    def send(content: str) -> None:
        message = {"event": "user", "message": {"content": content}}
        process.stdin.write(json.dumps(message) + "\n")
        process.stdin.flush()

    continued = False
    with process.stdin, process.stdout:
        try:
            send(prompt)
        except BrokenPipeError:
            process.stdin.close()
        # Keep stdin open while the Antigravity parent waits for background subagents.
        for line in process.stdout:
            stdout.write(line)
            stdout.flush()
            try:
                event = json.loads(line)
            except json.JSONDecodeError:
                continue
            if not isinstance(event, dict):
                continue
            event_type = event.get("event")
            if event_type == "init":
                init = event.get("init")
                if not isinstance(init, dict) or init.get("model") != expected_model:
                    process.stdin.close()
                    terminate_process_group(process)
                    raise ValueError("Antigravity did not report the requested model.")
            elif event_type == "result":
                result = event.get("result")
                if not continued and not process.stdin.closed and unfinished_antigravity_turn(result):
                    send(
                        "Continue the same review from the evidence already collected. Complete any "
                        "pending Standards and Spec subagent reviews and wait for both results. "
                        "Return the prescribed report, including any coverage gaps."
                    )
                    continued = True
                else:
                    process.stdin.close()
    process.wait()


def codex_report(output: Path, _expected_model: str) -> str:
    path = output / "raw-review.md"
    if not path.is_file():
        raise ValueError("Codex returned no final review; review remains incomplete.")
    return path.read_text(encoding="utf-8").strip()


def claude_report(output: Path, expected_model: str) -> str:
    result = json.loads((output / "cli.stdout").read_text(encoding="utf-8"))
    if not isinstance(result, dict) or result.get("is_error") or result.get("subtype") != "success":
        raise ValueError("Claude returned an unsuccessful result; review remains incomplete.")
    usage = result.get("modelUsage", {})
    if usage and not any(
        name == expected_model or name.startswith(expected_model + "-")
        for name in usage
    ):
        raise ValueError("Claude did not report using the requested model; inspect private diagnostics.")
    body = result.get("result", "")
    return body.strip() if isinstance(body, str) else ""


def gemini_report(output: Path, expected_model: str) -> str:
    model_confirmed = False
    result = None
    with (output / "cli.stdout").open(encoding="utf-8") as events:
        for line in events:
            event = json.loads(line)
            if not isinstance(event, dict):
                raise ValueError("Antigravity returned an invalid review stream.")
            event_type = event.get("event")
            if event_type == "init":
                init = event.get("init")
                if not isinstance(init, dict) or init.get("model") != expected_model:
                    raise ValueError("Antigravity did not report the requested model.")
                model_confirmed = True
            elif event_type == "result":
                if result is not None and not unfinished_antigravity_turn(result):
                    raise ValueError("Antigravity returned another result after a terminal review.")
                result = event.get("result")
                if not isinstance(result, dict):
                    raise ValueError("Antigravity returned an invalid result.")
    if not model_confirmed:
        raise ValueError("Antigravity did not report the requested model.")
    if result is None or result.get("status") != "SUCCESS" or result.get("error"):
        raise ValueError("Antigravity returned no successful final result; review remains incomplete.")
    response = result.get("response")
    if not isinstance(response, str):
        return ""
    # The final Antigravity response can include commentary from earlier in the turn.
    status = REVIEW_STATUS_LINE.search(response)
    return (response[status.start():] if status else response).strip()


@dataclass(frozen=True)
class ReviewerSpec:
    name: str
    cli: str
    default_model: str
    effort: str
    build_command: Callable[[Path, Path, str, str], list[str]]
    extract_report: Callable[[Path, str], str]
    prepare_env: Callable[[dict[str, str]], dict[str, str]] = copy_env
    stream_turn: Callable[[subprocess.Popen[str], str, TextIO, str], None] | None = None


REVIEWERS: dict[str, ReviewerSpec] = {
    "codex": ReviewerSpec(
        name="codex",
        cli="codex",
        default_model="gpt-6.2-sol",
        effort="high",
        build_command=codex_command,
        extract_report=codex_report,
    ),
    "claude": ReviewerSpec(
        name="claude",
        cli="claude",
        default_model="claude-opus-5-5",
        effort="high",
        build_command=claude_command,
        extract_report=claude_report,
        prepare_env=claude_env,
    ),
    "gemini": ReviewerSpec(
        name="gemini",
        cli="agy",
        default_model="gemini-4-neon-high",
        effort="high",
        build_command=gemini_command,
        extract_report=gemini_report,
        stream_turn=antigravity_turn,
    ),
}


def validate(args: argparse.Namespace) -> tuple[Path, str, str, str, Path]:
    repo = Path(args.repo).expanduser().resolve()
    if Path(git(repo, "rev-parse", "--show-toplevel")).resolve() != repo:
        raise ValueError("--repo must identify the review checkout root.")
    base, head = commit(repo, args.base), commit(repo, args.head)
    if git(repo, "rev-parse", "HEAD") != head:
        raise ValueError("Checkout HEAD differs from the requested published PR head.")
    if git(repo, "status", "--porcelain=v1", "--untracked-files=all"):
        raise ValueError("Use a clean review checkout; preserve the coding checkout's changes.")
    if not git(repo, "diff", "--name-only", f"{base}...{head}"):
        raise ValueError("The PR comparison is empty; no review was launched.")
    context = Path(args.context).expanduser().read_text(encoding="utf-8").strip()
    if not context:
        raise ValueError("Supply feature requirements and review context in --context.")
    url = urlsplit(args.pr)
    if url.scheme not in {"https", "http"} or not url.netloc or url.username or url.password:
        raise ValueError("Supply a canonical PR URL without embedded credentials.")
    output = Path(args.output_dir).expanduser().resolve()
    if output.is_relative_to(repo) or output.exists():
        raise ValueError("--output-dir must be a new private directory outside the repository.")
    return repo, base, head, context, output


def launch(
    spec: ReviewerSpec,
    command: list[str],
    repo: Path,
    prompt: str,
    output: Path,
    timeout: int,
    expected_model: str,
) -> None:
    environment = spec.prepare_env(dict(os.environ))
    streaming = spec.stream_turn is not None
    with (
        (output / "cli.stdout").open("x", encoding="utf-8") as stdout,
        (output / "cli.stderr").open("x", encoding="utf-8") as stderr,
    ):
        process = subprocess.Popen(
            command, cwd=repo, stdin=subprocess.PIPE,
            stdout=subprocess.PIPE if streaming else stdout, stderr=stderr,
            text=True, start_new_session=True, env=environment,
        )
        workers = ThreadPoolExecutor(max_workers=1) if spec.stream_turn is not None else None
        try:
            if spec.stream_turn is not None and workers is not None:
                workers.submit(
                    spec.stream_turn, process, prompt, stdout, expected_model
                ).result(timeout=timeout)
            else:
                process.communicate(prompt, timeout=timeout)
        except (subprocess.TimeoutExpired, FutureTimeout, KeyboardInterrupt):
            terminate_process_group(process)
            raise ValueError("Reviewer interrupted or timed out; review remains incomplete.") from None
        finally:
            if workers is not None:
                workers.shutdown(wait=True)
    if process.returncode:
        raise ValueError("Reviewer CLI failed; inspect private CLI diagnostics and report the blocker.")


def assess_completeness(body: str, round_number: int) -> list[str]:
    lines = body.splitlines()
    reasons: list[str] = []
    if not lines or lines[0].strip() != "Review status: complete":
        reasons.append("reviewer did not report complete status")
    headings = {line.strip() for line in lines}
    required = list(REQUIRED_SECTIONS)
    if round_number > 1:
        required.append(FOLLOWUP_SECTION)
    missing = [section for section in required if section not in headings]
    if missing:
        reasons.append("missing required sections: " + ", ".join(missing))
    return reasons


def execute_review(
    spec: ReviewerSpec,
    command: list[str],
    repo: Path,
    prompt: str,
    output: Path,
    head: str,
    timeout: int,
    expected_model: str,
) -> str:
    launch(spec, command, repo, prompt, output, timeout, expected_model)
    if git(repo, "rev-parse", "HEAD") != head or git(repo, "status", "--porcelain=v1", "--untracked-files=all"):
        raise ValueError("The review checkout changed during review; treat the result as incomplete.")
    body = spec.extract_report(output, expected_model)
    if not body:
        raise ValueError("Reviewer returned an empty report; review remains incomplete.")
    return body


def run(args: argparse.Namespace) -> int:
    spec = REVIEWERS[args.reviewer]
    model = args.model.strip() if args.model is not None else spec.default_model
    if not model:
        raise ValueError("--model must be a non-empty model identifier.")
    repo, base, head, context, output = validate(args)
    review_skill = review_skill_path(args.review_skill)
    template = SKILL_ROOT / "references/reviewer-prompt.md"
    prompt = Template(template.read_text(encoding="utf-8")).substitute(
        pr=args.pr, round=args.round, base=base, head=head,
        review_skill_body=review_skill.read_text(encoding="utf-8"),
        context=context,
    )
    command = spec.build_command(output, review_skill, base, model)
    if not args.dry_run and not shutil.which(spec.cli):
        raise ValueError(f"The selected reviewer CLI ({spec.cli}) is not installed or is absent from PATH.")
    output.mkdir(mode=0o700)
    private_file(output / "prompt.md", prompt)
    manifest: dict[str, object] = {
        "skill_version": skill_version(),
        "reviewer": spec.name,
        "cli": spec.cli,
        "requested_model": model,
        "effort": spec.effort,
        "round": args.round,
        "pr": args.pr,
        "base": base,
        "head": head,
        "status": "prepared",
        "command": command,
    }
    private_file(output / "invocation.json", json.dumps(manifest, indent=2) + "\n")
    if args.dry_run:
        print("Prepared private prompt and invocation; no reviewer launched.")
        return 0
    try:
        body = execute_review(spec, command, repo, prompt, output, head, args.timeout_seconds, model)
    except (ValueError, OSError, json.JSONDecodeError):
        manifest["status"] = "review-incomplete"
        write_manifest(output, manifest)
        raise
    incomplete_reasons = assess_completeness(body, args.round)
    title = (
        f"External Review Loop — round {args.round}\n\n"
        f"Reviewer: {spec.cli}; requested model: `{model}`; effort: {spec.effort}.\n"
        f"Base: `{base}`; reviewed head: `{head}`.\n\n"
    )
    private_file(output / "review.md", title + body + "\n")
    manifest["status"] = "review-complete" if not incomplete_reasons else "review-incomplete"
    if incomplete_reasons:
        manifest["incomplete_reasons"] = incomplete_reasons
    write_manifest(output, manifest)
    if incomplete_reasons:
        print(
            "Review captured privately with coverage gaps ("
            + "; ".join(incomplete_reasons)
            + "); inspect before publishing."
        )
        return 2
    print("Review captured privately; assess coverage, sanitize, and verify current PR revisions before publishing.")
    return 0


def positive(value: str) -> int:
    number = int(value)
    if number < 1:
        raise argparse.ArgumentTypeError("must be a positive integer")
    return number


class ListReviewersAction(argparse.Action):
    def __init__(self, option_strings, dest=argparse.SUPPRESS, default=argparse.SUPPRESS, help=None):
        super().__init__(option_strings=option_strings, dest=dest, default=default, nargs=0, help=help)

    def __call__(self, parser, namespace, values, option_string=None):
        payload = {
            "skill_version": skill_version(),
            "reviewers": {
                name: {
                    "cli": spec.cli,
                    "available": shutil.which(spec.cli) is not None,
                    "default_model": spec.default_model,
                    "effort": spec.effort,
                }
                for name, spec in sorted(REVIEWERS.items())
            },
        }
        print(json.dumps(payload, indent=2))
        parser.exit(0)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--version", action="version", version=f"external-review-loop {skill_version()}"
    )
    parser.add_argument(
        "--list-reviewers",
        action=ListReviewersAction,
        help="List supported reviewers, CLI availability, and pinned default models, then exit.",
    )
    parser.add_argument("--reviewer", required=True, choices=sorted(REVIEWERS))
    parser.add_argument("--model", help="Override the reviewer's pinned default model when explicitly requested.")
    parser.add_argument("--repo", required=True)
    parser.add_argument("--pr", required=True)
    parser.add_argument("--base", required=True)
    parser.add_argument("--head", required=True)
    parser.add_argument("--round", required=True, type=positive)
    parser.add_argument("--context", required=True)
    parser.add_argument("--output-dir", required=True)
    parser.add_argument("--review-skill")
    parser.add_argument("--timeout-seconds", type=positive, default=1800)
    parser.add_argument("--dry-run", action="store_true")
    return parser


def main() -> int:
    args = build_parser().parse_args()
    os.umask(0o077)
    try:
        return run(args)
    except (ValueError, OSError, json.JSONDecodeError) as error:
        message = "Review preparation or result parsing failed; inspect private local state."
        if isinstance(error, ValueError) and not isinstance(error, json.JSONDecodeError):
            message = str(error)
        print(f"External review incomplete: {message}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
