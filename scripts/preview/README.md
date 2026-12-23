# 在这台 Mac 上体验 AutoHealth

如已配置桌面快捷方式，双击 **启动 AutoHealth.command**。该快捷方式不随仓库分发。也可以在项目根目录运行以下命令，需要先安装下文列出的 SDK、模拟器和 SDKMAN 目录下的 JDK `17.0.19-tem`。

```bash
(cd backend && uv run --locked python ../scripts/preview/start.py --build)
```

启动期间请保留终端窗口。虚拟手机开机后会打开「AutoHealth 体验」，使用本机 demo 账号登录并自动同步。日常使用无需打开 Android Studio。

## 第一次可以这样试

1. 在「数据 → 健康」查看体重曲线，再添加一条带测量时间的模拟体重记录。
2. 切换到「训练」或「饮食」，录入一组训练或一份午餐，预览后确认保存。
3. 进入「我的 → 右上角齿轮 → 账号与同步」，检查服务器为 `https://127.0.0.1:18443`。点击「立即同步」，等待「待同步」变成 0 条。
4. 在「AI 教练」里试试「最近练了什么」或「今天吃了什么」。这里使用 Android 客户端的本机回顾功能。体验环境没有配置外部模型密钥。
5. 用模拟器窗口的关闭按钮退出。终端显示「本地服务已停止」后即可关掉终端。再次双击桌面入口会保留之前的记录。只退出 App 或按虚拟手机的 Home 键会让本地服务继续运行。

初始数据是首次建库当天及此前 89 天的合成记录。日期不会每天自动平移。请只输入测试数据。模拟器系统数据与本机 SQLite 文件均会保留。

## 开发与更新

Android Studio 打开项目中的 `android` 文件夹。SDK 位于 `~/Library/Android/sdk`，Gradle 使用 JDK 17。虚拟设备为 `AutoHealth_Pixel_8`，使用 Android 15 / API 35、Google APIs、ARM64。请优先用桌面入口启动该设备，避免和 Device Manager 同时启动同一台虚拟手机。

桌面入口读取当前项目的后端源码，并使用上次编译好的体验 APK。如果更改了 Android 源码，关闭模拟器后在终端执行以下命令重新编译并打开。

```bash
"$HOME/Desktop/启动 AutoHealth.command" --build
```

体验构建使用 `preview.gradle` 加载专属调试配置和启动逻辑，包名为 `dev.autohealth.personal.preview`。常规 Gradle 构建不会加载这些配置。客户端只给 127.0.0.1 配置本机测试信任根。启动器通过 ADB 传入一次性登录文件，App 读取后立即删除该文件。应用内部仍使用正常登录和同步接口。

## 排查问题

- 如果已经退出登录，关闭模拟器后再次双击桌面入口。命令行也可以执行 `"$HOME/Desktop/启动 AutoHealth.command"`。
- 后端仅在 Mac 的 127.0.0.1 监听，启动器通过 ADB 反向端口映射连接虚拟手机。默认使用 5584 和 18443 端口。无需改动云服务器或系统钥匙串。
- 在 Finder 中按 ⌘⇧G，输入 `~/Library/Application Support/AutoHealth/Preview` 查看 `server.log` 和 `emulator.log`。目录还包含测试数据库、专用 Python 环境、随机测试密码、HTTPS 密钥和 APK，请勿分享整个目录。
- 如需移动项目，记得调整桌面启动文件中的项目路径。如果后端依赖锁文件变化，在项目的 backend 目录运行以下命令更新独立环境。

```bash
UV_PROJECT_ENVIRONMENT="$HOME/Library/Application Support/AutoHealth/Preview/venv" uv sync --locked --no-dev --python 3.12
```
