# LocationLab

[简体中文](README.md) · [Releases](https://github.com/lhc44/LocationLab/releases)

LocationLab is a no-root Android mock-location testing tool written in Java. Select LocationLab as the mock-location app in Android Developer options. It can run fixed coordinates, one random point per simulation in a circle or polygon, or an interpolated route with speed and stop controls. Version 1.1.4 sends the same fix to GPS and other supported Android test location providers. Third-party apps can still use cached or other locations.

The ARM64 release asset contains the original signed APK (`com.locationlab.app.recovery`) in an AES-encrypted ZIP. The maintainer provides the ZIP password separately. No Baidu AK or signing key is checked into the source repository. For a self-built APK, direct coordinates work without a key; the online map and place search require your own Baidu Android SDK AK.

To build, use JDK 17, Android SDK 35 and the included Gradle wrapper. Set your unique `applicationId` in `app/build.gradle`. Register the final application ID and signing certificate SHA-1 with Baidu, supply the AK through `LOCATIONLAB_BAIDU_AK`, and run `./gradlew :app:assembleDebug` (or `gradlew.bat :app:assembleDebug` on Windows). For distribution, sign the release with your own certificate. Never commit credentials or signing keys. See the [full developer walkthrough](README.md#自己开发包名百度-ak签名分别怎么配).

Source: [Apache-2.0](LICENSE). Baidu SDK and service terms apply separately.
