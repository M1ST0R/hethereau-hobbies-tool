# Android Gradle Wrapper — maintainer setup

**Status: requires one manual maintainer step.** The repository currently has no Gradle Wrapper scripts or wrapper JAR. The build workflow installs Gradle 9.6.0 on its runner and invokes `gradle` directly. Do not commit generated wrapper files until the generation step below has been run and verified.

## Generate the wrapper

Use a trusted local Gradle 9.6.0 installation. From the repository root:

```bash
cd android
gradle wrapper \
  --gradle-version 9.6.0 \
  --distribution-type bin \
  --gradle-distribution-sha256-sum bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01
```

The SHA-256 above is the official checksum for the Gradle 9.6.0 binary-only distribution ZIP, published by Gradle at <https://gradle.org/release-checksums/>. The URL generated in `gradle-wrapper.properties` should be `https://services.gradle.org/distributions/gradle-9.6.0-bin.zip`.

## Verify and commit

1. Confirm that the generation created `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/gradle-wrapper.jar`, and `android/gradle/wrapper/gradle-wrapper.properties`.
2. Confirm `distributionUrl` is the Gradle 9.6.0 binary distribution and `distributionSha256Sum` equals the checksum above.
3. Verify the wrapper JAR against Gradle's published wrapper-JAR SHA-256 for Gradle 9.6.0: `497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7`.
4. Run `./gradlew --version` (Windows: `gradlew.bat --version`), then run the Android unit tests and both configured APK assemble tasks.
5. Update `.github/workflows/build.yml` to invoke `./gradlew` instead of installing and invoking a system Gradle, and update this README after those checks pass.
6. Commit the wrapper scripts, wrapper JAR, and properties file. Keep the distribution checksum committed.

Do not hand-create the wrapper scripts or placeholder JAR. This environment did not have a Gradle executable installed, so those generated binary/script files were not fabricated here.
