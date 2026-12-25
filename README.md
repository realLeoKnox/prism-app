# Prism App

Android client for [prism-mail](https://github.com/ashvvvvv/prism-mail), a self-hosted email aggregation server. Log in to your own prism-mail instance and read all your aggregated mailboxes in one app, grouped by recipient domain.

## Features

- Domain / recipient grouping with unread counts
- Bulk mark-read and bulk delete (global or by keyword), with confirmation counts
- Swipe actions: mark read, star, delete (with undo)
- Search, compose, HTML mail rendering
- Optional FCM push notifications for new mail

## Build your own

### 1. Set your server address

The default server is injected at build time. Add it to `local.properties`:

```properties
prismServer=https://your-prism-server.example
```

or pass it on the command line: `./gradlew assembleDebug -PprismServer=https://your-prism-server.example`

Leave it empty and the login screen lets you type the address manually.

### 2. Replace the logo (optional)

Launcher icons live in `app/src/main/res/mipmap-*/` (day) and `mipmap-night-*/` (night). Replace `ic_launcher.png`, `ic_launcher_round.png`, `ic_launcher_foreground.png`, and `ic_launcher_monochrome.png` in each density folder with your own artwork. The default is a line-prism mark.

### 3. Enable push notifications (optional)

Create a Firebase project, register an Android app with package name `app.prism.mail` (or your renamed package), download `google-services.json`, and drop it into `app/`. Without it the app builds and runs normally, just without push. Your prism-mail server also needs the FCM channel configured.

### 4. Rename the package (optional)

Package name is `app.prism.mail`. To change it, update `namespace` and `applicationId` in `app/build.gradle.kts` and move the Kotlin sources under `app/src/main/java/` to match.

### 5. Build

```bash
./gradlew assembleDebug
```

APK output: `app/build/outputs/apk/debug/`.

## Requirements

- A running prism-mail server (aggregation mode) reachable over HTTPS
- Android 8.0+ (minSdk 26)
