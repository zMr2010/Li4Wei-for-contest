# 理四维 · Li4Wei

【PICO Space Program 参赛作品】

《理四维》是一款四维空间 VR 解谜游戏。移动、转动三维切片，就能看到墙、门和石块在不同方向上如何相连。正式版共有三章、14 关，支持 PICO 头显上的裸手交互和手柄操作。

[下载正式版 v1.7.0](https://github.com/zMr2010/Li4Wei-for-contest/releases/tag/v1.7.0) · [历史版本](CHANGELOG.md) · [玩法与提示](docs/教学关提示与触发条件.md)

参赛提交为 [`3ff6805bb8da55e0aeed693b23e0ae70df7247d5`](https://github.com/zMr2010/Li4Wei-for-contest/commit/3ff6805bb8da55e0aeed693b23e0ae70df7247d5)，标签为 [`v1.7.0`](https://github.com/zMr2010/Li4Wei-for-contest/tree/v1.7.0)。[图标、海报、游戏截图和迭代记录](https://github.com/zMr2010/Li4Wei-for-contest/releases/download/v1.7.0/Li4Wei-v1.7.0-contest.zip)可单独下载。

![折返关地图](docs/images/reading.png)

## v1.7.0

- 恢复手绘活动区。进入游戏前，沿安全空地画一圈，再确认轮廓。头显的系统防护边界仍然生效。
- 第二、三章进关即展开地图。低头会把地图放大到视野中央。观察关显示实时截面，其余有地图的关卡显示两张随行切面图。
- 第三章保留 3-1「石门」。玩家可以沿不同方向绕行或推石，打开通往终点的路线。
- 保留首次片头、按进度解锁和继续游玩。此前正式版进度可在同签名覆盖安装时保留。原第三章的通关记录不计入石门。

## 安装和构建

正式 APK 的应用 ID 为 `com.fourthward.li4wei`，版本号为 1.7.0（18）。PICO 头显请开启开发者模式及 USB 调试，从本仓库发行页下载 APK 后执行：

```sh
adb install -r Li4Wei-v1.7.0.apk
```

需要 Git LFS、JDK 21、Android SDK Platform 35、Build Tools 35.0.0、NDK 28.2.13676358 与 CMake 3.22.1。配置 `ANDROID_HOME` 或使用 Android Studio 配置本机 SDK。Wrapper 使用 Gradle 8.13。

```sh
git clone --branch v1.7.0 https://github.com/zMr2010/Li4Wei-for-contest.git
cd Li4Wei-for-contest
git lfs install --local
git lfs pull
./gradlew :quest:testReleaseUnitTest :quest:lintRelease :quest:assembleRelease
```

产物为 `quest/build/outputs/apk/release/quest-release-unsigned.apk`。该产物需要使用自己的 Android 签名才能安装。可直接使用仓库发行页中已签名的正式 APK。发行签名材料单独保管。需要并排测试时，可构建 `:quest:assembleDebug`，调试包独立保存进度。

`quest/` 是正式版打包模块。游戏主要代码在 `app/src/main/java/com/fourthward/game/core/` 和 `app/src/main/java/com/fourthward/game/vr/`。`app/src/main/cpp/` 管理 OpenXR 会话与双眼 GLES 渲染。 `app` 模块还保存早期 Spatial SDK 的开发入口。原生版支持 ARM64，最低 Android 12L（API 32），使用 OpenXR 运行时。

## 素材与使用说明

[素材与相关依赖](docs/SOURCES.md)列出了配乐、配音和依赖。仓库提供给参赛评审和公开查阅，未授予额外的通用再发行许可。第三方内容遵循各自条款。
