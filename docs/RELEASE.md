# Release guide

## Server and web client

```
npm version X.X.X --workspaces --include-workspace-root --no-git-tag-version
npm run build 
```

## Android

android/app/build.gradle.kts:17-18: raise versionCode by one and set versionName to X.X.X

Set `JAVA_HOME` to Android Studio's bundled JBR, then:

```
cd android
./gradlew assembleRelease
```

(On Windows, use `gradlew.bat assembleRelease`.)

## Docs

docs/index.html: Update the version badge ("Version X.X.X is out") on the GitHub Pages site

## Tag release

```
git commit -am "Release X.X.X"
git tag vX.X.X
git push origin master --tags
gh release create vX.X.X android/app/build/outputs/apk/release/app-release.apk --generate-notes
```