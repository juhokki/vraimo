---
name: release
description: Cut a new vraimo release (server, web client, Android APK, docs badge, git tag and GitHub release) following docs/RELEASE.md. Takes the version number as an argument, e.g. /release 0.3.0.
argument-hint: <version e.g. 0.3.0>
disable-model-invocation: true
---

# Release vraimo $ARGUMENTS

Follow [docs/RELEASE.md](../../../docs/RELEASE.md) to release version `$ARGUMENTS`. In the steps below, `VERSION` means `$ARGUMENTS`.

## 0. Preflight

- If no version was given, or it isn't `MAJOR.MINOR.PATCH` (no leading `v`), stop and ask for it.
- Read `docs/RELEASE.md` again in case it changed since this skill was written; if it differs from these steps, follow the doc and say what differed.
- Check that the current version in root `package.json` is lower than VERSION.
- Check that `git status` is clean and the branch is `master`. If not, stop and ask.
- Check that `git tag -l vVERSION` returns nothing.
- Check that `gh auth status` shows a logged-in account. If not, ask the user to run `! gh auth login` (GitHub.com, HTTPS, authenticate Git: yes).
- Check that `vraimo.storeFile` in `android/local.properties` points to a file that exists. If it doesn't, stop and ask: never create a new keystore without the user's say-so, because installed apps won't accept an update signed with a different key.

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

Build the release APK. Set `JAVA_HOME` to Android Studio's bundled JBR, then from `android/` run `bash ./gradlew assembleRelease` (on Windows, `gradlew.bat assembleRelease`). On Linux the JBR is usually `/snap/android-studio/current/jbr`.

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
