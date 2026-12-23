# Android Client (`LiukoushuiHub`)

Native Kotlin + Jetpack Compose client for the self-hosted personal cloud hub.

## Tech Stack

- **Language & Build**: Kotlin `2.3.10`, AGP `8.13.2`, KSP `2.3.6`, JDK 17+ (`compileSdk`/`targetSdk` 35, `minSdk` 26)
- **UI**: Jetpack Compose + Material 3 (BOM `2025.02`), Navigation Compose, Jetpack Glance Widgets
- **Architecture & DI**: MVVM + Offline-First Room Queue + Hilt `2.58`
- **Persistence**: Room `2.7.1` (schema `v4 -> v12` exported under `app/schemas/`) + DataStore Preferences
- **Networking**: Retrofit `2.11`, OkHttp, Ktor `3.3.3`, Kotlinx Serialization
- **AI Agent**: JetBrains Koog `1.4.0` (16 controlled tools across 3 risk tiers) + local hybrid RAG
- **Security**: `HubAccountVault` (PBKDF2 + AES-256-GCM + Android Keystore + Biometric), Keystore-encrypted session tokens, debug-only HTTP logging

## Core Modules

- **Tasks (Vikunja)**: Offline queue with idempotency keys, recurring task rollover, calendar view, natural-language quick add, Pomodoro focus timer, DND-bypassing urgent alarms, and account-scoped scheduling isolation.
- **Journal (Memos)**: Timeline & photo wall, memory walk, monthly heatmap, and AI-assisted review drafts.
- **Blog (VanBlog)**: Paginated reader, fullscreen image viewer, and embedded WebView studio console.
- **Ops Dashboard**: Service radar, SSL expiry tracking, dual-disk telemetry, dynamic multi-tenant backup status, and proactive alerts.

## Quick Start

```bash
cd LiukoushuiHub
cp hub-secrets.properties.example hub-secrets.properties  # optional; leave blank for OSS builds
./gradlew testDebugUnitTest --no-daemon
./gradlew assembleDebug --no-daemon
```

Open this directory directly in **Android Studio** (Ladybug or newer) with JDK 17+.

- Build-time secrets: see [`hub-secrets.properties.example`](./hub-secrets.properties.example).
- Release signing: configure `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS`, `KEYSTORE_KEY_PASSWORD` (or gitignored `keystore.properties`). Debug builds use the default Android debug keystore.
- Full self-hosting guide: [`../docs/SELF_HOSTING.md`](../docs/SELF_HOSTING.md).
