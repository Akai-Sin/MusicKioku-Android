# MusicKioku Android — mandatory development rules

- The sole source of truth is https://github.com/Akai-Sin/MusicKioku (PC), pinned by DESKTOP_PORT.md.
- Treat the PC repository as strictly read-only. Never perform any write, including source, commits, refs, branches, tags, releases, Actions, issues, PRs, metadata, permissions or settings.
- Develop and fix only Akai-Sin/MusicKioku-Android on main. Preserve legacy-main.
- Port original functions, algorithms, defaults and UI behavior; use Kotlin/Android adapters only for required platform integration. Document any unavoidable difference.
- Verify upstream source blobs and tests before claiming parity. Report CI failures and hardware test limitations truthfully.
- When an upstream dependency cannot resolve, fix the Android manifest/lockfile only and document why.

- Each CI update must report the current migration progress and provide MusicKioku.apk from the latest successful CI, identifying its commit. Never label an older APK as a pending/new build. Verify the downloaded artifact checksum when available.

## Codex Goal workflow

- Use `PARITY.md` and `DESKTOP_PORT.md` to identify the next confirmed task in the current phase. Read the existing implementation and the pinned desktop source before making changes. Do not infer new milestones from historical entries marked pending.
- Work on one task at a time. Before changing files, fetch `origin/main`, check for unrelated local changes or a newer remote commit, and verify the latest `Android APK` push run for `main` and its exact head SHA. Preserve user changes and reconcile any newer remote work before proceeding.
- Run applicable local checks, commit the task on `main`, and push normally to `origin/main`. Keep the CI workflow and tests enabled. Record the pushed SHA and use `gh run list --workflow android.yml --branch main --event push --commit <SHA>` to locate its run. Wait for registration and use `gh run watch <RUN_ID> --exit-status`. Open run details to distinguish failure from cancellation, a pending run, or missing CI.
- Advance only after that exact push run succeeds. Record the verified SHA, run link and progress in the existing documentation. Include progress updates in the next task commit where possible, and verify CI on any final documentation commit as well.
- For a failed run, inspect `gh run view <RUN_ID> --log-failed`, make a focused correction, and repeat verification against the newly pushed SHA. Limit automatic fixes to three attempts per task. Stop if CI cannot be verified, required access is missing, a blocker persists, or an architectural decision is needed.
- Defer physical-device testing and report it as pending. Do not create tags or releases, force-push, rewrite history, or start another phase automatically.

## Project synchronization

- CI Progress Synchronization: after each completed CI run (success or failure), record its exact SHA, run link, verified test results, project progress, remaining issues and next step in `DESKTOP_PORT.md` and `PARITY.md`. Include the completed run's checkpoint in the next task or focused fix commit where possible; do not treat an unverified result as success. Never start another CI while the previous run is unfinished.
- Project Rules Synchronization: whenever a project rule is added, changed or removed, update the corresponding official repository rules file (`AGENTS.md` here). Do not leave changed rules only in chat.
