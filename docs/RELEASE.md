# Release guide

## Prerequisites

- **GitHub CLI** installed and logged in (`gh auth status`). Log in with `gh auth login`: choose
  HTTPS and let it set up Git credentials, so `git push` works too.
- **Android signing key** configured in `android/local.properties` (not in git):

  ```
  vraimo.storeFile=<absolute path to vraimo.jks>
  vraimo.storePassword=<password>
  vraimo.keyAlias=vraimo
  vraimo.keyPassword=<password>
  ```

  Every release must be signed with the same key, or installed apps won't accept the update. Keep a
  backup of the `.jks` file and its password. Copy the `.jks` only as a binary file (scp, USB, zip,
  password-manager attachment), never as pasted text, or it will be corrupted. Check the copy with
  `sha256sum`.

## Server and web client

```
npm version X.X.X --workspaces --include-workspace-root --no-git-tag-version
npm run build
```

## Android

In `android/app/build.gradle.kts`, inside `defaultConfig`: raise `versionCode` by one and set
`versionName` to `"X.X.X"`.

Set `JAVA_HOME` to Android Studio's bundled JBR (for example `/snap/android-studio/current/jbr` on
Linux), then:

```
cd android
bash ./gradlew assembleRelease
```

(`bash ./gradlew` works even when the script isn't executable. On Windows, use
`gradlew.bat assembleRelease`.)

The APK is written to `android/app/build/outputs/apk/release/app-release.apk`.

## Docs

`docs/index.html`: Update the version badge ("Version X.X.X is out") on the GitHub Pages site.

## Tag release

```
git commit -am "Release X.X.X"
git tag vX.X.X
git push origin master --tags
gh release create vX.X.X android/app/build/outputs/apk/release/app-release.apk --generate-notes
```

To put a note above the generated notes (for example, that users must reinstall), add
`--notes "..."` to `gh release create`.

## Deploy

Copy `deploy.env.template` to `deploy.env` (git ignored) and set the production server's SSH target, the
path of its checkout, and the restart and status commands. SSH uses the keys in your home folder
(`~/.ssh`, ssh-agent); a key with a passphrase must be loaded into ssh-agent first.

Then run `/deploy` in Claude Code (or `/deploy X.X.X` for an older release). It checks that the tag is on
GitHub and that the server's checkout has no local changes, asks for confirmation, then on the server runs:

```
cd <path> && git fetch --tags origin && git checkout --detach vX.X.X
npm ci && npm run build
<restart command>
```

and finally checks the version and the status command.
