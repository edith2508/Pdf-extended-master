# Forge Studio — GitHub Automated Android APK Build & Delivery Guide

This guide explains how to build, test, sign, and download installable Android APKs for **Forge Studio** directly through GitHub Actions — without needing Android Studio installed locally.

---

## 1. Prerequisites

- A GitHub repository containing this Forge Studio project.
- **Included in this repository (do not delete):**
  - `gradlew` (executable Gradle wrapper script)
  - `gradle/wrapper/gradle-wrapper.properties` (pinned to Gradle `9.3.1`)
  - `gradle/wrapper/gradle-wrapper.jar`
  - `app/schemas/` (exported Room database schemas)
  - `.github/workflows/build-apk.yml` (Debug CI & APK workflow)
  - `.github/workflows/release-apk.yml` (Signed Release APK & GitHub Release workflow)
- **Runner environment (managed automatically by GitHub Actions):**
  - `ubuntu-latest`
  - Temurin **JDK 21**
  - **Android SDK API 36 / 36.1** with accepted licenses

---

## 2. Pushing Forge Studio to GitHub

If this repository is not yet linked to GitHub:

```bash
git init
git add .
git status   # Confirm no .jks, .keystore, .env, or local.properties files are staged
git commit -m "Forge Studio 2.8.0"
git branch -M main
git remote add origin https://github.com/<your-username>/<your-repo>.git
git push -u origin main
```

> **Security check:** `.gitignore` automatically blocks `*.jks`, `*.keystore`, `*.p12`, `my-upload-key.jks`, `.env`, `local.properties`, and `release-artifacts/`. Never force-add private release keystores to Git.

---

## 3. Automatic Debug APK Builds (Every Push & Pull Request)

Workflow file: `.github/workflows/build-apk.yml`

### When it runs
- Automatically on every push to `main` or `master`
- Automatically on every Pull Request targeting `main` or `master`
- Manually anytime from **Actions → Build Debug APK (CI) → Run workflow**

### What it does
1. Checks out the repository and sets up JDK 21 + Gradle dependency caching.
2. Ensures `gradlew` is executable and accepts Android SDK licenses.
3. Runs the full JVM + Robolectric unit test suite (`./gradlew :app:testDebugUnitTest`). If any test fails, the build stops and uploads the HTML/XML test report artifact.
4. Compiles an installable Debug APK (`./gradlew :app:assembleDebug`).
5. Verifies the APK archive integrity (`unzip -tq`), computes its SHA-256 checksum, and packages it as:
   `Forge-Studio-v<versionName>-debug-<shortSha>.apk`
6. Uploads the APK + `.sha256` file as a GitHub Actions Artifact (retained for 30 days) and writes a Build Summary table showing version name, version code, size, commit SHA, and checksum.

> Ordinary pushes do **not** create GitHub Releases.

### How to download the Debug APK
1. Open your GitHub repository → click the **Actions** tab.
2. Click the latest green **Build Debug APK (CI)** run.
3. Scroll down to **Artifacts** and click `Forge-Studio-v2.8.0-debug-<sha>`.
4. Unzip the downloaded archive to extract the `.apk` file.

---

## 4. Generating a Release Signing Keystore (One-Time Setup)

To build a production-signed Release APK, generate your own private upload keystore locally (keep this file backed up securely offline — never commit it):

```bash
keytool -genkeypair -v \
  -keystore my-upload-key.jks \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -alias upload
```

> **Tip:** Using `-alias upload` matches `app/build.gradle.kts` directly. If you choose a different alias, also add the optional `RELEASE_KEY_ALIAS` secret below.

Next, convert the keystore file to a single-line Base64 string:

- **Linux:**
  ```bash
  base64 -w 0 my-upload-key.jks > keystore.base64.txt
  ```
- **macOS:**
  ```bash
  base64 -i my-upload-key.jks | tr -d '\n' > keystore.base64.txt
  ```
- **Windows (PowerShell):**
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes("my-upload-key.jks")) | Set-Content keystore.base64.txt
  ```

Delete `keystore.base64.txt` after pasting its contents into GitHub Secrets.

---

## 5. Configuring GitHub Repository Secrets

In your GitHub repository, navigate to:
**Settings → Secrets and variables → Actions → New repository secret**

Add these secrets:

| Secret Name | Required | Description |
| :--- | :---: | :--- |
| `RELEASE_KEYSTORE_BASE64` | Yes | Single-line Base64 contents of `my-upload-key.jks` |
| `STORE_PASSWORD` | Yes | Keystore password chosen during `keytool` generation |
| `KEY_PASSWORD` | Yes | Private key password chosen during `keytool` generation |
| `RELEASE_KEY_ALIAS` | Optional | Key alias if different from `upload` (defaults to `upload`) |

If any required secret is missing, `.github/workflows/release-apk.yml` fails immediately with a clear error and will **never** upload an unsigned APK disguised as a release build.

---

## 6. Running a Signed Release Build

Workflow file: `.github/workflows/release-apk.yml`

### Option A — Version Tag (Builds Signed APK + Publishes GitHub Release)
```bash
git tag v2.8.0
git push origin v2.8.0
```
GitHub Actions automatically runs all unit tests, builds & signs `Forge-Studio-v2.8.0-release-<sha>.apk`, verifies its cryptographic signature via `apksigner verify --verbose`, deletes the temporary keystore from the runner, uploads the artifact (90-day retention), and creates the **GitHub Release** `v2.8.0` with the signed APK and `.sha256` file attached.

### Option B — Manual Workflow Dispatch
1. Go to **Actions → Release Signed Android APK → Run workflow**.
2. Toggle **Create/update a GitHub Release** (`false` for artifact-only private testing, `true` to publish a GitHub Release).
3. Click **Run workflow**.

---

## 7. Installing & Upgrading the APK on an Android Device

1. Transfer the `.apk` file to your Android phone or tablet (USB, email, local share, or direct download from GitHub in mobile browser).
2. Tap the `.apk` file in your device's Files app.
3. If prompted, allow **Install unknown apps** for the browser or Files app you used.
4. Tap **Install**.

### Important Upgrade Rules
- **Debug → Debug:** Upgrades cleanly in place as long as `debug.keystore.base64` stays consistent and `versionCode` is equal or higher.
- **Release → Release:** Upgrades cleanly in place as long as you sign with the **same** `my-upload-key.jks` keystore and increment `versionCode`.
- **Debug ↔ Release:** Android blocks installing a Release APK over a Debug APK (or vice versa) because their signing certificates differ. Uninstall the Debug build first (export a Local Backup JSON in **Settings → Backup & Restore** beforehand if you want to keep your local projects and settings).

---

## 8. Updating Version Code & Version Name

Before tagging a new release, edit `app/build.gradle.kts` (`defaultConfig` block):

```kotlin
defaultConfig {
    applicationId = "com.aistudio.applet.iimokc"
    minSdk = 24
    targetSdk = 36
    versionCode = 30          // Increment by +1 for every release
    versionName = "2.9.0"     // Semantic version displayed to users & APK filenames
}
```

Both GitHub Actions workflows read `versionName` and `versionCode` automatically from `app/build.gradle.kts`.

---

## 9. Troubleshooting

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| `Permission denied: ./gradlew` | Execute bit lost on Windows commit | Workflow already runs `chmod +x gradlew`; locally run `git update-index --chmod=+x gradlew`. |
| `Missing required GitHub Secret: RELEASE_KEYSTORE_BASE64` | Release workflow triggered without secrets | Add `RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` in GitHub Repo Settings → Secrets → Actions. |
| `Keystore was tampered with, or password was incorrect` | Wrong `STORE_PASSWORD` or malformed Base64 | Re-encode keystore without line breaks (`base64 -w 0`) and re-check password secrets. |
| `Failed to find Platform SDK with path: platforms;android-36.1` | Runner missing latest SDK 36 minor platform | Both workflows run `sdkmanager` to accept licenses and install `platforms;android-36` / `platforms;android-36.1`. |
| `App not installed as package conflicts with an existing package` | Switching between Debug and Release signatures | Export a backup in Settings, uninstall the previous variant, and install the new APK. |
| Unit tests fail in CI | Regression caught before packaging | Download the `test-report-<sha>` artifact uploaded on failure and open `index.html`. |
