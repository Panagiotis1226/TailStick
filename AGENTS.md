# Instructions for coding agents

These rules apply to every commit pushed to this repository and every pull
request opened against it, on any branch.

- **No `Co-Authored-By` or tool-attribution trailers in the PR description,
  and none in commits either.** Contributors own their contributions. Whatever
  tooling produced the diff, the person opening the PR is its author: they have
  read every line, they can explain why it works, they can answer review
  questions without going back to a model, and they are accountable for the
  consequences of merging it. Do not add a trailer, footer, or description line
  that spreads that ownership onto a tool. This includes session links and
  "generated with" lines.

  This rule is about AI assistants and LLM-based coding tools. Automation that
  commits under its own account, such as Dependabot, is fine as it is: its
  author name and sign-off lines stay.

- **Keep the PR description short.** Under 1000 words, and usually far less —
  a few paragraphs. Reviewers read the diff; the description exists to explain
  what the diff cannot say for itself. This is well below what an agent will
  produce by default, so cut before you post.

## Workflow

- Work on `main` only, unless told otherwise. Commit there and push there; do
  not create other branches or open pull requests unless asked.
- This is a fork of `tailscale/tailscale-android`, based on its
  `release-branch/1.106`. Keep the fork's changes small and separate from
  upstream's files where possible, so upstream releases stay easy to merge. See
  `README-firetv.md` for the list of files the fork adds and edits.
- Run only the checks a change can affect, not all of them every time.
  `scripts/tailstick-changes.sh` says which those are, for uncommitted work or
  for a range of commits, and the CI workflows follow it too. When adding a new
  kind of file or check, add it to that script.
- Never commit the signing keystore or `android/local.properties`.
- Built APKs are committed only in `dist/`, which holds the current release
  build, and only when asked. Do not commit build outputs anywhere else.
