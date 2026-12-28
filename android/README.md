# Central App for Android

Open this directory in Android Studio or use the Gradle wrapper with JDK 17 and Android SDK 36.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The debug APK is under `app/build/outputs/apk/debug/` and uses the `.debug` application ID suffix. The `optimized` variant uses release optimizations with development signing. Official releases use the distribution key. [Release guide](../docs/RELEASE.md) · [Pairing](../docs/INSTALLATION.md)
