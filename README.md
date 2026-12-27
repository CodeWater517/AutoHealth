# AutoHealth v0.1.2

[开发进度](docs/TODO.md) · [功能一览](docs/features.html) · [实时预览](prototypes/AutoHealth-Colors.html) · [验收记录](docs/backend-validation.md)

2026-12-28 · 私人后端已部署，Android 签名包已连接正式服务，硅基流动文字对话和单图识别均已启用。已支持邀请注册、首次建档和餐食分项核对，仍有 4 项待实拍或真机验证。

[数据输入设计与开发计划](docs/data-input.md) · [查看应用实测截图](docs/input-preview.html) · 设备自动采集，右上角「＋」快速记录，AI 教练接收自然语言和图片。

个人健康、训练与饮食记录。Android 客户端采用 Compose、Room、WorkManager，私人 API 采用 FastAPI、SQLAlchemy、Alembic 与 PostgreSQL。无需配置模型即可记录、同步、统计和导出。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| [android](android) | Android 客户端、离线记录、同步队列和设备测试 |
| [backend](backend/README.md) | 认证、业务接口、统计、数据库迁移与测试 |
| [infra](infra/README.md) | Docker Compose、Caddy、加密备份、恢复和回滚 |
| [docs](docs) | [同步协议](docs/v0.1.2.md)和[智能教练配置](docs/ai.md) |

## 首次使用

1. 按[部署手册](infra/README.md)初始化管理员账号并启动服务。默认的 `internal` 模式仅供容器内部访问。手机首次登录需要可访问且证书受信任的 HTTPS 站点。有域名时先配置 DNS，再启用 `public` 模式。无域名且有固定公网 IPv4 时，可按[公网 IP 部署说明](infra/README.md#无域名时使用公网-ipv4)单独启用 HTTPS，仅需 TCP 443。数据库和 API 容器无需直接发布端口。
2. 签名版已预设私人服务。其他部署可在登录页右上角「更多 → 服务器设置」填写站点根地址（例如 `https://health.example.org`）。初始管理员使用「更多 → 原账号登录」，在「我的 → 设置」生成 24 小时有效的一次性邀请码。新用户点「注册新账号」，填写中国大陆手机号、密码和邀请码，[首次建档](docs/input-shots/first-use.png)时可滑动刻度尺或键入身高与体重，再选目标。手机号仅作登录名。点「使用测试账号体验」可离线试用，退出即清空。登录后即可离线录入体重、逐组训练、饮食等记录。联网后应用会自动同步。
3. 在设置页查看待同步数量、重试失败请求、处理冲突或导出服务器 JSON。退出登录会保留本机记录，当前安装仅能重新登录已绑定的账号。换机前先确认待同步为零且无冲突，在新机登录后核对记录，再清除旧设备数据。

## 构建和验证

使用 JDK 17、Android SDK 35 和仓库内的 Gradle Wrapper。

```sh
cd android
./gradlew testDebugUnitTest assembleDebug lintRelease
./gradlew connectedDebugAndroidTest
```

设备测试需模拟器或测试机。回环 HTTPS 用例仅在调试包私有目录放置临时登录配置并提供本地测试证书时启用，默认跳过。正式包不信任联调证书。可通过环境变量 `AUTOHEALTH_ORIGIN` 或本机 `.secrets/server-origin` 指定 HTTPS 根地址。签名构建从项目根目录运行 `bash scripts/build-release.sh`，或由安全的构建环境提供脚本中列出的四个签名变量。没有原签名密钥就无法覆盖更新已安装的个人版。

后端测试需要 Python 3.12 和 uv。在仓库根目录执行以下命令。默认测试使用临时 SQLite 数据库，PostgreSQL 与向量检索测试另见[后端说明](backend/README.md)。部署检查需要 Docker Compose。

```sh
(cd backend && uv run --locked pytest -q)
python3 infra/tests/config.py
```

## 隐私与版本管理

当前为 `v0.x.y` 开发版。待日常记录、离线补传、换机恢复和设备同步在真机上稳定可用后，再进入 `v1.0.0`。Android 构建号持续递增，接口路径 `/api/v1` 和数据库迁移编号独立管理。

- 仓库包含源码、测试用例、Gradle Wrapper、依赖锁文件、数据库迁移和通用部署脚本。测试仅使用构造的数据。
- 签名密钥、环境配置、访问令牌、导出文件和备份请保存在仓库外或受保护的本机目录。JSON 导出含明文健康记录、历史版本及删除标记。提交前检查暂存内容，避免把个人资料粘贴到源码、日志或问题报告里。
- 首次部署后请单独配置加密备份并进行隔离恢复演练。备份私钥和 Android 签名材料应另行离线保管。

## 功能边界

私人后端已更新，Android 签名包已在专用虚拟设备上完成公网登录和同步。Mac 桌面「启动 AutoHealth.command」通过 [原生启动脚本](scripts/start-android.sh) 打开已安装的签名包。从右上角「＋」进入[饮食预设](docs/food-presets.md)、[训练预设](docs/training-presets.md)和测量。AI 教练支持文字、系统语音转写、拍照和相册。私人服务已接入硅基流动，支持文字对话与[图片识别](docs/ai.md#照片记录)。其他部署按需启用。未启用时可用本机简短指令或对照照片手填。

[设备采集](docs/device-intake.md)依赖手环、手表或体脂秤配套应用写入 Health Connect。用户可授权手动预览，也可在支持后台读取的系统上单独开启自动导入。后台采集和提醒受系统省电调度影响。新版会将本机 Room 数据库升级到 v3，旧客户端无法直接降级读取。公开分发前仍需真机、实拍餐食和持续运行验证。
