# Third-Party Open-Source Notices & Attributions

This project is licensed under the [MIT License](./LICENSE). It integrates with independent self-hosted open-source software over standard network APIs and builds upon the open-source libraries listed below.

> **License Separation Notice**: The self-hosted server applications listed in Section 1 are **not vendored, modified, or redistributed** in this repository. Each application is deployed separately by the operator and remains governed by its own upstream license (including copyleft licenses such as AGPL-3.0 and GPL-3.0). All product names, logos, and trademarks belong to their respective owners.

---

## 1. Integrated Self-Hosted Services & Infrastructure (External, Not Bundled)

| Project | Role in Architecture | Upstream Repository | License (SPDX) |
| --- | --- | --- | --- |
| **Vikunja** | Task management backend (REST API integration) | https://github.com/go-vikunja/vikunja | `AGPL-3.0-only` |
| **VanBlog** | Primary & isolated multi-tenant blog engine | https://github.com/Mereithhh/vanblog | `GPL-3.0-only` |
| **Memos** | Lightweight notes & journal backend (v1 API + feedback storage) | https://github.com/usememos/memos | `MIT` |
| **Vaultwarden** | Optional password vault backed up by `daily_backup.sh` | https://github.com/dani-garcia/vaultwarden | `AGPL-3.0-only` |
| **Uptime Kuma** | Service uptime monitoring & status page | https://github.com/louislam/uptime-kuma | `MIT` |
| **OpenResty** | Edge reverse proxy, TLS termination & LuaJIT gateway | https://github.com/openresty/openresty | `BSD-2-Clause` |
| **rclone** | Encrypted offsite backup synchronization | https://github.com/rclone/rclone | `MIT` |
| **MariaDB** | Relational database for Vikunja (external container) | https://github.com/MariaDB/server | `GPL-2.0-only` |
| **SQLite** | Local storage & backup engine (`PRAGMA integrity_check`) | https://www.sqlite.org/ | `blessing` (Public Domain) |
| **1Panel** *(optional)* | Optional VPS container/OpenResty management panel paths | https://github.com/1Panel-dev/1Panel | `GPL-3.0-only` |

---

## 2. Android Client Dependencies (`LiukoushuiHub/gradle/libs.versions.toml`)

| Library / Framework | Version | Upstream Repository | License (SPDX) |
| --- | --- | --- | --- |
| **Kotlin / KSP / Coroutines / Serialization** | `2.3.10` / `2.3.6` / `1.10.2` / `1.10.0` | https://github.com/JetBrains/kotlin | `Apache-2.0` |
| **Android Gradle Plugin (AGP)** | `8.13.2` | https://developer.android.com/build | `Apache-2.0` |
| **AndroidX Core KTX & Lifecycle** | `1.15.0` / `2.8.7` | https://github.com/androidx/androidx | `Apache-2.0` |
| **Jetpack Compose BOM & Material 3** | `2025.02.00` | https://github.com/androidx/androidx | `Apache-2.0` |
| **Navigation Compose** | `2.8.5` | https://github.com/androidx/androidx | `Apache-2.0` |
| **Jetpack Glance (AppWidget)** | `1.1.1` | https://github.com/androidx/androidx | `Apache-2.0` |
| **Room** | `2.7.1` | https://github.com/androidx/androidx | `Apache-2.0` |
| **DataStore Preferences** | `1.1.2` | https://github.com/androidx/androidx | `Apache-2.0` |
| **WorkManager** | `2.10.0` | https://github.com/androidx/androidx | `Apache-2.0` |
| **AndroidX Biometric** | `1.1.0` | https://github.com/androidx/androidx | `Apache-2.0` |
| **AndroidX ProfileInstaller** | `1.4.1` | https://github.com/androidx/androidx | `Apache-2.0` |
| **AndroidX Hilt Integration** | `1.2.0` | https://github.com/androidx/androidx | `Apache-2.0` |
| **Dagger Hilt** | `2.58` | https://github.com/google/dagger | `Apache-2.0` |
| **Retrofit** | `2.11.0` | https://github.com/square/retrofit | `Apache-2.0` |
| **OkHttp & Logging Interceptor** | `4.12.0` | https://github.com/square/okhttp | `Apache-2.0` |
| **Ktor Client** | `3.3.3` | https://github.com/ktorio/ktor | `Apache-2.0` |
| **JetBrains Koog (AI Agent Framework)** | `1.4.0` | https://github.com/JetBrains/koog | `Apache-2.0` |
| **retrofit2-kotlinx-serialization-converter** | `1.0.0` | https://github.com/JakeWharton/retrofit2-kotlinx-serialization-converter | `Apache-2.0` |
| **Coil** | `3.0.4` | https://github.com/coil-kt/coil | `Apache-2.0` |
| **multiplatform-markdown-renderer** | `0.30.0` | https://github.com/mikepenz/multiplatform-markdown-renderer | `Apache-2.0` |
| **JUnit 4** *(test)* | `4.13.2` | https://github.com/junit-team/junit4 | `EPL-1.0` |
| **JSON-java (`org.json`)** *(test)* | `20240303` | https://github.com/stleary/JSON-java | `Unlicense` / Public Domain |

---

## 3. OpenResty / Lua Edge Modules (`feedback-api/`, `notice-admin/`)

| Module | Role | Upstream Repository | License (SPDX) |
| --- | --- | --- | --- |
| **LuaJIT** | Lua runtime & unit test runner | https://github.com/LuaJIT/LuaJIT | `MIT` |
| **lua-cjson** | Safe JSON encoding/decoding (`cjson.safe`) | https://github.com/openresty/lua-cjson | `MIT` |
| **lua-resty-http** | Non-blocking HTTP client (`resty.http`) | https://github.com/ledgetech/lua-resty-http | `BSD-2-Clause` |

---

## 4. Documentation & Community Standards

| Resource | Usage | Source | License |
| --- | --- | --- | --- |
| **Contributor Covenant v2.1** | Adapted for [`CODE_OF_CONDUCT.md`](./CODE_OF_CONDUCT.md) | https://www.contributor-covenant.org/version/2/1/code_of_conduct.html | `CC-BY-4.0` |
| **Conventional Commits** | Commit message convention in [`CONTRIBUTING.md`](./CONTRIBUTING.md) | https://www.conventionalcommits.org/ | `CC-BY-3.0` |
| **Python Standard Library** | Zero-dependency runtime for `hub-accounts/` and `scripts/` | https://www.python.org/ | `PSF-2.0` |

---

If any attribution, upstream URL, version, or SPDX license identifier needs correction, please open an issue or pull request.
