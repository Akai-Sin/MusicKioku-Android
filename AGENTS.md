# MusicKioku Android — mandatory development rules

- The sole source of truth is https://github.com/Akai-Sin/MusicKioku (PC), pinned by DESKTOP_PORT.md.
- Treat the PC repository as strictly read-only. Never perform any write, including source, commits, refs, branches, tags, releases, Actions, issues, PRs, metadata, permissions or settings.
- Develop and fix only Akai-Sin/MusicKioku-Android on main. Preserve legacy-main.
- Port original functions, algorithms, defaults and UI behavior; use Kotlin/Android adapters only for required platform integration. Document any unavoidable difference.
- Verify upstream source blobs and tests before claiming parity. Report CI failures and hardware test limitations truthfully.
- When an upstream dependency cannot resolve, fix the Android manifest/lockfile only and document why.

- Each CI update must report the current migration progress and provide MusicKioku.apk from the latest successful CI, identifying its commit. Never label an older APK as a pending/new build. Verify the downloaded artifact checksum when available.
