# 📱 LiuKoushui — Android Native Client (Kotlin + Jetpack Compose)

针对 `example.com` 个人数字中枢量身定制的现代化纯血 Android 原生应用。

## 🌟 核心功能特性

1. **待办看板（Todo Dashboard）**：
   - **直连 Vikunja REST API**：原生对接 Vikunja 标准接口，完整支持任务创建、状态切换、编辑修改、删除与按优先级/截止日期排序。
   - **原生时间拾取器**：内置原生 DatePickerDialog 与精确时区转换（消除 UTC 跨日偏移问题）。
   - **离线持久化（Offline-First）**：内置 Room 本地数据库，无网络时自动读取离线缓存，网络恢复后双向同步。
2. **博客阅读（Blog Reader）**：
   - 接入 Halo 2.x 内容接口，卡片化展示最新文章、封面大图与发布摘要。
   - 动态 Base URL 贯穿相对路径补全与沉浸式全屏文章阅读。
   - WebViewClient 增强错误拦截与 Material 3 重试机制。
3. **碎片便签（Memos）**：
   - 接入 Memos v1 REST API，支持便签实时记录、编辑更新与按时间轴展示。
   - 离线照片选择与安全压缩存储，无需云端登录即可本地添加图片附件。
   - 自动转义附件文件名，输入草稿 `rememberSaveable` 状态持久化防丢失。
4. **桌面极速微件（Jetpack Glance Widget）**：
   - 原生 Android 桌面小组件，直接将今日待办常驻主屏幕，支持 WorkManager 定时刷新。
5. **智能网络与配置层（AuthInterceptor & Settings）**：
   - 动态 Base URL 运行时重写：在设置中切换 Halo / Vikunja / Memos 服务地址即时生效，无需重启进程。
   - 细粒度服务连通性诊断：严格区分“服务可达”与“凭据有效（PAT/Token 校验）”。
   - 严格 URL 格式校验，杜绝空白或根路径导致的网络崩溃。
   - 完全基于非阻塞挂起与内存缓存，零主线程阻塞 I/O。

---

## 🛠️ 技术选型与技术栈 (Modern Android Development)

- **语言**：Kotlin 2.0.21 (100% Kotlin 原生)
- **UI 框架**：Jetpack Compose + Material 3 (Compose BOM 2025.01+)
- **桌面微件**：Jetpack Glance (1.1.1)
- **网络通信**：Retrofit 2.11.0 + OkHttp 4.12.0 + Kotlinx Serialization (极速免反射 JSON)
- **依赖注入**：Hilt 2.52 (Dagger)
- **本地存储**：Room 2.6.1 + DataStore Preferences
- **后台同步**：WorkManager 2.10.0
- **图片加载与处理**：Coil 3.0.4 + ExifInterface 矩阵纠偏与内存安全压缩

---

## 🚀 如何在 Android Studio 中打开与运行

1. 打开 **Android Studio**（Ladybug 或更新版本推荐）。
2. 选择 **File -> Open...**，选中本目录：`/home/user/agent/workplace/VPS/LiukoushuiHub`。
3. 等待 Gradle 自动完成依赖下载与 Sync（需配置 JDK 21）。
4. 连接手机或启动 Android 模拟器，点击 **Run 'app'** 即可编译运行。
