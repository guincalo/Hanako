## Building instructions for Debian 13

1. Install necessary software
      - `sudo apt install cmake golang gperf meson nasm ninja-build pkg-config rustup sdkmanager wget yasm`
      - `rustup default stable && rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android`
      - `sudo apt install google-android-platform-36-installer google-android-build-tools-36.0.0-installer google-android-ndk-r27c-installer openjdk-21-jdk-headless`

2. Don't forget to include the submodules when you clone:
      - For a published release, clone its exact tag (for example 2.06): `git clone --branch v2.06 --recursive https://github.com/guincalo/Hanako.git`.
      - To build another revision, check it out and run `git submodule update --init --recursive`.

3. Build the native dependencies (BoringSSL, OpenH264, Opus, libvpx, dav1d, FFmpeg, tlottie and TDLib):
      - Go to the `TMessagesProj/jni` folder and execute the following (define the paths to your NDK and SDK):

      ```
      export ANDROID_NDK_HOME=/usr/lib/android-sdk/ndk/27.2.12479018
      export ANDROID_SDK_ROOT=/usr/lib/android-sdk
      export ABIS="arm64-v8a armeabi-v7a"
      sudo sdkmanager "cmake;3.22.1" "ndk;27.2.12479018" "ndk;28.2.13676358" --sdk_root /usr/lib/android-sdk
      ./prebuild/build_all.sh
      ```

      The archives land in `TMessagesProj/jni/prebuild/lib/<abi>/`; drop `ABIS` to build all four.

      Gradle runs the same steps automatically through `TMessagesProj/jni/prepare.py`.

      Keep both NDKs installed: Hanako native dependencies use r27c (27.2.12479018); Media3 Gradle configuration also needs r28c (28.2.13676358).
      [Hanako compile check](.github/workflows/hanako-2.05-check.yml) is available for pull requests, development pushes and manual runs. It skips native dependency builds and runs `:TMessagesProj:compileReleaseJavaWithJavac` and `:TMessagesProj_App:compileAfatFd_v8aReleaseJavaWithJavac`; it does not run JVM tests or produce an APK.
      Even for this compile-only check, the pinned `TMessagesProj_Modules/media` and `TMessagesProj_Modules/jlatexmath` submodules must be present. The Media3 settings build also needs Gradle plugin `org.gradle.kotlin.kotlin-dsl` 6.7.13 resolvable from the configured repository or cache.

4. If you want to publish a modified version of Telegram:
      - You should get **your own API key** here: https://core.telegram.org/api/obtaining_api_id and edit a file called `gradle.properties` in the source root directory.
        The contents should look like this:
        ```
        APP_ID = 12345
        APP_HASH = aaaaaaaabbbbbbccccccfffffff001122
        ```
      - Do not use the name Telegram and the standard logo (white paper plane in a blue circle) for your app — or make sure your users understand that it is unofficial
      - Take good care of your users' data and privacy
      - **Please remember to publish your code too in order to comply with the licenses**

The project can be built with Android Studio or from the command line with gradle:

[Hanako APK build](.github/workflows/hanako-2.05.yml) runs manually or on version tags and builds the `afatFd_v8aRelease` flavor:

```sh
./gradlew --no-daemon -Parm64-v8a -PunsignedCiRelease=true :TMessagesProj_App:assembleAfatFd_v8aRelease
```

For CI-specific Google Play/ABI configuration and release signing, see [the build workflow](.github/workflows/hanako-2.05.yml). A locally built APK is not interchangeable with the published, release-signed APK. See [RELEASING.md](RELEASING.md) before publishing.

## Test APK in CI

The repository owner can run [Hanako debug APK](.github/workflows/hanako-debug.yml) manually from `master`, selecting the full source commit SHA. The workflow checks out that exact commit and records it in the artifact.

The APK uses the separate package `moe.hanako.chan.test` and a disposable signing key. It installs alongside stable Hanako, but test APKs from different runs cannot update each other. The workflow does not publish a release.

### Ghost counter regression tests

From the repository root with Python 3 and JDK 21, run `python3 -m unittest discover scripts`. The Ghost tests compile and run Java fixtures during discovery. They print their own assertion counts separately from the Python test count.

- `scripts/test_ghost_counters.py` runs the repair code with the app's SQLite schema, a simulated Telegram connection and local read records in the 2.07 format. It includes a refresh with 27 old mentions, message ID gaps, edited mentions, reactions on old messages, topics, timeouts and stale replies.
- `scripts/test_ghost_receipts.py` exercises read-on-send, including failure and account changes, and checks history-only imports.
- `scripts/test_ghost_reaction_order.py` replays delayed callbacks and topic changes.
- `scripts/test_ghost_ledger_retention.py` replays over 500 locally seen events and read points, including a fresh JVM restoring persisted state and a later Telegram snapshot.
- `scripts/test_ghost_ledger_startup.py` and `test_ghost_ledger_batch.py` cover still-loading accounts, exact bulk badge facts, failed persistence and a blocked disk write.
- `scripts/test_ghost_read_all.py` and `test_ghost_reaction_delivery.py` cover paged Read All, late callbacks, cancellation and genuinely new revisions.
- `scripts/test_scroll_button_stack.py` replays the scroll-button geometry across densities and animation progress.

These checks require no Telegram account. For device testing, see [Releasing Hanako](RELEASING.md).
