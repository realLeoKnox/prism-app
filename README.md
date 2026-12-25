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

---

# Prism App（中文）

[prism-mail](https://github.com/ashvvvvv/prism-mail) 自托管邮箱聚合服务的安卓客户端。登录你自己的 prism-mail 实例，在一个 App 里按收件域名分组查看所有聚合邮箱。

## 功能

- 按域 / 收件人分组，未读数一目了然
- 全局或关键词一键已读、一键删除（操作前确认封数）
- 列表左滑：已读 / 星标 / 删除（删除可撤销）
- 搜索、写信、HTML 邮件渲染
- 可选 FCM 新邮件推送

## 自己构建

### 1. 填服务端地址

默认服务器在构建时注入。在 `local.properties` 里加一行：

```properties
prismServer=https://your-prism-server.example
```

或者命令行传参：`./gradlew assembleDebug -PprismServer=https://your-prism-server.example`

留空也可以，登录页手动输入地址。

### 2. 换 logo（可选）

启动图标在 `app/src/main/res/mipmap-*/`（浅色）和 `mipmap-night-*/`（深色）。把各密度目录下的 `ic_launcher.png`、`ic_launcher_round.png`、`ic_launcher_foreground.png`、`ic_launcher_monochrome.png` 换成你自己的图即可。默认是线条棱镜标志。

### 3. 开启推送（可选）

建一个 Firebase 项目，注册安卓应用（包名 `app.prism.mail` 或你改后的包名），下载 `google-services.json` 放到 `app/` 目录。不放也能正常构建运行，只是没有推送。服务端也需要配置 FCM 渠道。

### 4. 改包名（可选）

默认包名 `app.prism.mail`。改 `app/build.gradle.kts` 里的 `namespace` 和 `applicationId`，并把 `app/src/main/java/` 下的 Kotlin 源码目录对应改名。

### 5. 构建

```bash
./gradlew assembleDebug
```

APK 输出在 `app/build/outputs/apk/debug/`。

## 要求

- 一台可通过 HTTPS 访问的 prism-mail 服务器（聚合模式）
- Android 8.0+（minSdk 26）

## License

MIT + NO CLAUDE. See [LICENSE](LICENSE).

## 许可证

MIT + NO CLAUDE，详见 [LICENSE](LICENSE)。
