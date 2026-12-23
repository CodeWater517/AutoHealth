# AutoHealth v1.2.0

个人健康、训练与饮食记录。Android 客户端采用 Compose、Room、WorkManager，单用户 API 采用 FastAPI、SQLAlchemy、Alembic 与 PostgreSQL。无需配置模型即可记录、同步、统计和导出。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| [android](android) | Android 客户端、离线记录、同步队列和设备测试 |
| [backend](backend/README.md) | 认证、业务接口、统计、数据库迁移与测试 |
| [infra](infra/README.md) | Docker Compose、Caddy、加密备份、恢复和回滚 |
| [docs](docs) | [同步协议](docs/v1.2.md)和[智能教练配置](docs/ai.md) |

## 首次使用

1. 按[部署手册](infra/README.md)初始化单用户账号并启动服务。默认的 `internal` 模式仅供容器内部访问。手机首次登录需要可访问且证书受信任的 HTTPS 站点。有域名时先配置 DNS，再启用 `public` 模式。无域名且有固定公网 IPv4 时，可按[公网 IP 部署说明](infra/README.md#无域名时使用公网-ipv4)单独启用 HTTPS，仅需 TCP 443。数据库和 API 容器无需直接发布端口。
2. 在客户端填写站点根地址（例如 `https://health.example.org`），不追加 API 路径。登录后即可离线录入体重、逐组训练、饮食等记录。联网后应用会自动同步。
3. 在设置页查看待同步数量、重试失败请求、处理冲突或导出服务器 JSON。退出登录会保留本机记录。换机前先确认待同步为零且无冲突，在新机登录后核对记录，再清除旧设备数据。

## 构建和验证

使用 JDK 17、Android SDK 35 和仓库内的 Gradle Wrapper。

```sh
cd android
./gradlew testDebugUnitTest assembleDebug lintRelease
./gradlew connectedDebugAndroidTest
```

设备测试需模拟器或测试机。回环 HTTPS 用例仅在调试包私有目录放置临时登录配置并提供本地测试证书时启用，默认跳过。正式包不信任联调证书。签名构建从项目根目录运行 `bash scripts/build-release.sh`，或由安全的构建环境提供脚本中列出的四个签名变量。没有原签名密钥就无法覆盖更新已安装的个人版。

后端测试需要 Python 3.12 和 uv。在仓库根目录执行以下命令。默认测试使用临时 SQLite 数据库，PostgreSQL 与向量检索测试另见[后端说明](backend/README.md)。部署检查需要 Docker Compose。

```sh
(cd backend && uv run --locked pytest -q)
python3 infra/tests/config.py
```

## 隐私与版本管理

- 仓库包含源码、测试用例、Gradle Wrapper、依赖锁文件、数据库迁移和通用部署脚本。测试仅使用构造的数据。
- 签名密钥、环境配置、访问令牌、导出文件和备份请保存在仓库外或受保护的本机目录。JSON 导出含明文健康记录、历史版本及删除标记。提交前检查暂存内容，避免把个人资料粘贴到源码、日志或问题报告里。
- 首次部署后请单独配置加密备份并进行隔离恢复演练。备份私钥和 Android 签名材料应另行离线保管。

## 功能边界

Health Connect 在授权后按需预览并选择导入。手环、体脂秤需先由设备配套应用写入 Health Connect。称重、饮食、训练提醒受系统省电调度影响。语音输入依赖手机的语音识别服务。在线教练默认关闭，开启后请先核对供应商与数据范围。正式上线前仍需进行移动网络、真机授权、设备数据及长时间负载验收。
