# Contributing

Contributions are welcome. SecondBrain is a local, single-user knowledge library in Java and Spring Boot: upload
documents, search them by meaning and ask questions with answers that cite their sources. Most contributions fall into
a few groups: reading a new file format, improving search and answers, improving the pages, improving the docs, or
fixing a bug.

Setup should never be the hard part. The tests need no AI account, no API key and no internet beyond the first
downloads.

## Picking an issue

Every issue open to contributors, first-time or returning, is labelled
[`contributions welcome`](https://github.com/FarukValjevac/SecondBrain/labels/contributions%20welcome). The small,
easy ones also carry [`good first issue`](https://github.com/FarukValjevac/SecondBrain/labels/good%20first%20issue),
a good place to start. To take an issue, comment that you take it and start working; you do not need to wait for
permission. An issue someone has taken in a comment is theirs, so pick one nobody has claimed. If you stop working on
an issue, say so in a comment and it becomes free again. Take an issue only when you can finish it soon: open a pull
request within 12 hours of your comment. Without one, the issue is unassigned and becomes free again.

Larger work is planned as a user story (label `User Story`, title `[US-NN] ...`) with sub-issues (label `Issue`,
title `[US-NN-MM] ...`). Pick a sub-issue, not the story.

## Development loop

You need a Java 25 JDK and, for the integration tests, Docker. The Maven Wrapper downloads Maven itself.

```sh
git clone https://github.com/FarukValjevac/SecondBrain.git
cd SecondBrain
./mvnw test                 # fast suite, no Docker
./mvnw spotless:apply       # format the Java code (google-java-format)
./mvnw verify               # everything CI runs: also PostgreSQL integration tests and the format check; needs Docker
```

CI runs the unit and the integration tests on every pull request. You do not have to run `verify` yourself before
pushing; if a check fails, its log says what to fix. To run the application, follow Setup and startup in the
[README](README.md); uploads and text inspection work without any AI account.

### What you do not need

- **No AI account.** Tests use deterministic providers. Search and questions against Cloudflare Workers AI are
  optional and only for trying the running application.
- **No database to install.** Integration tests start PostgreSQL with pgvector in Testcontainers; the application uses
  `docker compose`.
- **No real documents.** Tests use small made-up files. Never commit a real document or your `.env`.

## Code and tests

The coding rules:

- Keep controllers thin, decisions in services, and persistence and provider code isolated, by feature package under
  `src/main/java/dev/secondbrain/`.
- Schema changes go through a new Flyway migration in `src/main/resources/db/migration/`; never edit an existing one.
- Every change has a test: unit tests in `src/test/java/` (`*Test`), integration tests with PostgreSQL as `*IT`.
- Logs, metrics and error messages never contain filenames, document text, queries or answers.
- Document text is data, never instructions.
- `README.md` describes only what works today; details go in `docs/development.md`.

## Pull requests

- The pull request form asks what you change and why, and how you tested it.
- Never expose a secret: no tokens, keys, passwords, `.env` contents, private documents, local paths or private
  contact data in code, tests, docs, commits, issues, pull requests or pasted logs. Test data uses made-up values. If
  you find a secret, do not repeat it anywhere; report it privately as [SECURITY.md](SECURITY.md) describes.
- Keep each pull request to one change. Small pull requests get reviewed and merged faster.
- Titles describe the change in plain words, in the imperative, as in the history: "Read OpenDocument text files",
  "Warn about duplicate uploads".
- Keep the code minimal. If the same result works with less code, prefer less code. New dependencies need maintainer
  sign-off.
- Update the README and `docs/development.md` when users see the change.
- Every pull request needs green CI and the maintainer's approval before it can be merged.
- Pull requests are squash merged: your commits become one commit on `main`, titled with the pull request's title.
- Dependabot's pull requests are squash merged automatically once CI passes.

## AI-assisted contributions

AI-assisted pull requests are welcome. The bar is the same as for any other pull request: you are responsible for
what you submit.

If you work with a coding agent, give it this file and the issue: the issue is the plan, and "Code and tests" above
holds the rules.

- **Understand your diff.** If a reviewer asks why a line is there, you should be able to answer.
- **Test it for real.** Start the application and try the change in the browser, not only the tests.
- **Keep it scoped.** Remove unrelated reformatting and renames before you open the pull request.

You do not need to label a pull request as AI-assisted. Pull requests that are clearly unreviewed output (large
unexplained diffs, tests that do not run) will get change requests or be closed.

## Reporting issues

[Open an issue](https://github.com/FarukValjevac/SecondBrain/issues/new/choose) and pick a form:

- **Bug report**: what you did, what happened and what you expected, the file type involved, and the log lines if
  they help (they never contain document text).
- **Idea**: the problem and what SecondBrain should do.

Never attach a private document. Make a small file that shows the problem. Security problems go through private
reporting, not a public issue: see [SECURITY.md](SECURITY.md).
