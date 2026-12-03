# Release guide

```
npm version X.X.X --workspaces --include-workspace-root --no-git-tag-version
npm run build 
```

android/app/build.gradle.kts:17-18: raise versionCode (it must go up every release) and set versionName to X.X.X

```
cd android
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew.bat assembleRelease
```

```
git commit -am "Release X.X.X"
git tag vX.X.X
git push origin master --tags
gh release create vX.X.X android/app/build/outputs/apk/release/app-release.apk --generate-notes
```