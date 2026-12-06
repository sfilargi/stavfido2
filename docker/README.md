# Android toolchain (Docker)

`Dockerfile` → image `stavfido2-android:latest`: Debian trixie (pinned by digest, 2026-12-05), OpenJDK 21, Android SDK
command-line tools 24.0 (zip sha1 checked), `platforms;android-37.0`, `build-tools;36.0.0`, `platform-tools`. Versions
from https://dl.google.com/android/repository/repository2-3.xml (2026-12-05). `android.sh` runs a command in it with
the current directory mounted at `/work`; Gradle caches live in the docker volume `stavfido2-gradle` (mounted at
`/gradle`). `ANDROID_ENV="NAME …"` forwards those environment variables by name into the container (used by
`release` for the signing password, so it stays off the command line).

From the repository root:
```sh
docker build --build-arg UID=$(id -u) --build-arg GID=$(id -g) -t stavfido2-android:latest docker
docker/android.sh ./gradlew --no-daemon test lint assembleDebug assembleRelease
```

History: created 2026-12-05 in the stavkey repo as `docker/android/Dockerfile` + `docker/android.sh` (image
`stavkey-android`), moved into the stavfido2 directory the same day; that directory became this repo.
