---
name: release
description: Cut a new vraimo release (server, web client, Android APK, docs badge, git tag and GitHub release) following docs/release.md. Takes the version number as an argument, e.g. /release 0.3.0.
argument-hint: <version e.g. 0.3.0>
disable-model-invocation: true
---

# Release vraimo $ARGUMENTS

Follow [docs/release.md](../../../docs/release.md) to release version `$ARGUMENTS`. In the steps below, `VERSION` means `$ARGUMENTS`.

## 0. Preflight

- If no version was given, or it isn't `MAJOR.MINOR.PATCH` (no leading `v`), stop and ask for it.
- Read `docs/release.md` again in case it changed since this skill was written; if it differs from these steps, follow the doc and say what differed.
- Check that the current version in root `package.json` is lower than VERSION.
- Check that `git status` is clean and the branch is `master`. If not, stop and ask.
- Check that `git tag -l vVERSION` returns nothing.

## 1. Server and web client

```
npm version VERSION --workspaces --include-workspace-root --no-git-tag-version
npm run build
```

Stop if the build fails and report the error.

## 2. Android

In `android/app/build.gradle.kts`, inside `defaultConfig`:
- increase `versionCode` by one
- set `versionName = "VERSION"`

(Find the lines by name; the line numbers in docs/release.md may be stale.)

Build the release APK (this is a cmd environment setting, so from PowerShell use):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat assembleRelease
```

Use a long timeout. Stop if the build fails. Confirm `android/app/build/outputs/apk/release/app-release.apk` exists afterwards.

## 3. Docs

In `docs/index.html`, update the version badge text `Version X.X.X is out` to `Version VERSION is out`.

## 4. Tag and publish

Show a summary of the changes (`git status`, `git diff --stat`) and **ask the user for confirmation before continuing** — the following steps push to GitHub and publish a release.

After confirmation:

```
git commit -am "Release VERSION"
git tag vVERSION
git push origin master --tags
gh release create vVERSION android/app/build/outputs/apk/release/app-release.apk --generate-notes
```

Finish by reporting the release URL printed by `gh release create`.
