# AutoHealth 单机部署与恢复

适用于支持 Docker Compose 和 systemd 的 Linux 主机。默认只在 Docker 内部启动 API 和 PostgreSQL 17。公网模式由 Caddy 自动申请和续期证书。数据库和 API 在两种模式下都不发布端口。

## 上线清单

1. 核对实例 ID、系统和磁盘，确认没有其他项目占用目标目录、Compose 项目名 autohealth 或端口。先做磁盘快照。使用受限管理入口或仅允许固定管理 IP 的 SSH，禁止公开 5432、8000、2019 和 Docker 远程接口。公网模式仅额外放通 TCP 80、443。核实域名解析和目标区域的上线要求。
2. 从可信仓库安装并验证 Docker Engine、Compose v2 插件（支持 up --wait 和 start_interval）、Bash、OpenSSL、curl、age，异地存储另需 rclone。只在专用、新建且已核实的软件环境执行 `systemctl enable --now docker`。执行 `docker version`、`docker compose version`、`df -h`、`free -h`、`ss -lnt`、`docker ps -a`。不要替换其他服务的 Docker 配置、停用防火墙或清空现有卷。
3. 从同一发布版本复制 backend 和 infra 到 /opt/autohealth，排除开发缓存、.env、私钥、数据库和测试数据。目录由 root 管理并限制访问。以 root 在该目录执行以下命令。镜像源受限时，可先在受信机器用 docker buildx build --platform linux/amd64 构建并通过 docker save/load 传入对应架构的 API、pgvector 和 Caddy 镜像，核对摘要。API 镜像名为 autohealth-api:RELEASE，RELEASE 取配置文件的值。使用预载镜像时在部署命令前设置 SKIP_BUILD=1。

```bash
cd /opt/autohealth
bash infra/init.sh
bash infra/deploy.sh internal
docker compose -f infra/compose.yaml exec -T api python -c 'import urllib.request; print(urllib.request.urlopen("http://localhost:8000/healthz").read())'
```

init.sh 拒绝覆盖已有配置。将 infra/.env 中的 ADMIN_USERNAME 和 ADMIN_PASSWORD 转存至密码管理器，首次启动后可以从文件中移除这两行。初始化只创建首个账户，重复执行不会重置密码。初始凭据用不带引号的单行值。保留 DB_PASSWORD、POSTGRES_PASSWORD，确保文件权限为 0600。修改文件不会轮换已存在的数据库密码。Docker 管理者可读取容器环境，勿共享 docker inspect、展开后的 compose config、客户端导出或密钥。数据库账号无超级用户权限。应用只读、非 root、单 worker，关闭访问日志，每容器日志限制为 3 × 5 MB。

编辑 infra/.env，设置 DOMAIN 为解析到该主机的完整域名（无协议、路径、端口，检查 IPv6 记录）。启用公网前完成备份演练。执行 `bash infra/deploy.sh public`，再从外网验证 HTTPS /healthz、未登录 /api/v1/export 返回 401、登录与同步。证书保存在独立命名卷。切回 internal 会停止 Caddy。部署失败时检查 `docker compose -f infra/compose.yaml --profile public --profile worker ps` 和对应服务的日志。端口栏仅有 5432/tcp 表示镜像声明端口，宿主机不应出现到 5432 的映射。

可选设置 INSTALL_AI=true 安装锁定的 ai 依赖，另设 ENABLE_WORKER=true 启动后台进程。模型参数为 AI_MODEL、AI_API_KEY、AI_BASE_URL、AI_EMBED_MODEL、AI_ALT_MODEL、AI_ALT_API_KEY、AI_ALT_BASE_URL。默认均空。启用前核实数据出境和用户授权。

硅基流动可用 `INSTALL_AI=siliconflow` 构建轻量镜像，设置 `AI_BASE_URL=https://api.siliconflow.cn/v1`。图片记录可单独设置同供应商的 `AI_PHOTO_MODEL`，留空时需主模型支持图文输入。确认照片处理、留存范围和费用后再设 `AI_PHOTO_ENABLED=true` 并重新创建 API 容器。默认关闭，停用后仍可在手机上看图填写。使用已登录账号核对 `GET /api/v1/ai/status` 中的 `photo`，再用合成照片验证一次，开关本身无法验证供应商能力。详见[照片记录](../docs/ai.md#照片记录)。

worker 使用 on-failure，宿主机重启后检查并按需执行 `docker compose -f infra/compose.yaml --profile worker up -d --no-build worker`。其健康检查只验证数据库连通。容器内存上限合计 1280 MiB，启用 worker 时 1664 MiB。观察 docker stats、系统剩余内存和磁盘，避免在小主机并发构建和执行恢复演练。

## 每日加密备份

在可信离线设备执行 `age-keygen -o /secure/autohealth.key`，将私钥分别存入两处安全介质。只把 `age-keygen -y /secure/autohealth.key` 的公钥交给主机。两端版本须兼容，age 1.4 可用 -pq=false 生成兼容旧版的 X25519 密钥。丢失私钥将无法解密。

在主机创建权限 0700 的 /etc/autohealth 目录和权限 0600 的 backup.env，至少填写 AGE_RECIPIENT。启用异地备份时增加 REMOTE 和 RCLONE_CONFIG，并单独配置权限 0600 的 rclone 凭据。示例如下。

```ini
AGE_RECIPIENT=替换为完整公钥
REMOTE=archive:private-bucket/autohealth
RCLONE_CONFIG=/etc/autohealth/rclone.conf
```

异地建议使用不同账号或区域的私有存储，限制凭据只能读写指定前缀，禁止删除，设置 30 天保留、版本保护和自动过期。备份脚本会回读远端密文逐字节比较，注意流量。未设置 REMOTE 时仅在 /var/backups/autohealth 保存本机密文，无法抵御整机丢失。成功后移除本机满七天的备份，连续失败时检查磁盘。备份包含应用数据库，配置、发布版本、镜像摘要和外部密钥须另行安全保存。

```bash
cd /opt/autohealth
install -m 0644 infra/systemd/autohealth-* /etc/systemd/system/
systemctl daemon-reload
systemctl start autohealth-backup.service
journalctl -u autohealth-backup.service -n 20
systemctl enable --now autohealth-backup.timer
systemctl list-timers autohealth-backup.timer
```

每日北京时间 03:15 起五分钟内执行，错过后补跑。失败触发 autohealth-alert.service 写入 journald。需要外部告警时，在 /etc/autohealth/alert.curl（0600）填入 HTTPS Webhook 的 curl 配置，如 `url = "https://监控服务/令牌"`、`data = "AutoHealth backup failed"` 各一行，按接收服务调整负载。联系值班人后手动启动该服务验证送达。无 Webhook 时仅有本地日志。独立监控最近成功备份时间，超过 26 小时告警，以覆盖断电等情况。

## 恢复和回滚

每月及升级前从异地下载密文，在可信工作站使用同版 pgvector 镜像、Docker、age、Python 3 执行以下命令。只验证来自可信存储的备份。恢复会执行归档中的 SQL。

```bash
bash infra/verify-restore.sh /secure/archive.dump.age /secure/autohealth.key
```

脚本在无网络、无宿主机端口的全新容器恢复，比较每表 COPY 数据和序列值的摘要，退出时移除临时容器。默认内存盘 384 MiB，数据库变大时请在更大工作站相应调整 DRILL_SIZE 与容器内存上限。此检查不验证应用登录和业务语义。

换机时先冻结旧主机写入，手工执行最后一次备份并完成上述验证。新主机使用对应发布版本和全新的数据卷，只运行 init.sh 与数据库。以下命令在可信工作站的 Bash 中执行，new-host 为已校验主机指纹的 SSH 别名，私钥始终留在工作站。确认新库为空后才导入。

```bash
set -eo pipefail
ssh new-host 'cd /opt/autohealth/infra && bash init.sh && docker compose up -d --wait db'
age -d -i /secure/autohealth.key /secure/archive.dump.age | \
  ssh new-host 'cd /opt/autohealth/infra && docker compose exec -T db pg_restore --single-transaction --exit-on-error --no-owner --no-privileges -U autohealth -d autohealth'
ssh new-host 'cd /opt/autohealth/infra && docker compose exec -T db psql -v ON_ERROR_STOP=1 -U autohealth -c "DELETE FROM login_sessions" && bash deploy.sh internal'
```

重新配置模型和备份。使用原账号密码验证登录、导出、各类记录数量、最近日期、统计和同步游标，再切换 DNS 并启动 public。恢复旧快照可能丢失备份之后的写入，客户端须先保留未同步数据，使用新安装或重置游标后完整拉取核对。禁止两个服务同时接收写入。

更新前保留旧代码、镜像和 .env 的安全副本，记录 Alembic 版本。停写后执行 `systemctl start autohealth-backup.service` 并验证。更新代码及 RELEASE，按原模式执行 deploy.sh。数据库结构兼容时恢复旧代码和配置，设置 SKIP_BUILD=1 运行原版本。结构不兼容时在新卷恢复升级前备份和旧版本，核对通过后切换。保留故障卷供核查。不要在生产执行 down -v 或盲目降级数据库。

## 本地验证

从仓库根目录运行 `python3 infra/tests/config.py` 检查渲染后的端口和权限。运行 `bash infra/tests/deploy.sh` 在临时项目连续部署两次。安装 age 和 rclone 后，运行 `bash infra/tests/recovery.sh` 检查本地及模拟异地备份、隔离恢复、损坏密文拒绝。后两项需要 Docker，只清理各自临时项目。真实 DNS、证书签发、远端权限、定时任务与告警需要另行上线验收。

## 无域名时使用公网 IPv4

现有私有部署可单独启动 IP 入口。要求固定的公网 IPv4，Docker Compose v2、Python 3、curl、Caddy 2.11.9 和现有的 autohealth_edge 网络。先核对实例、地址及当地上线要求。仅放行公网入站 TCP 443，允许出站访问 Let's Encrypt。签发的 IP 会出现在证书透明度日志。IP 变更后应先处理客户端原站点绑定与待传数据。

在 infra 目录内创建权限为 0600 的 .env.ip，仅填一行 `PUBLIC_IP=当前公网IPv4`。不要包含协议或端口。与原来的域名入口互斥。IP 入口使用单独的 Compose 项目，保留原有数据库及 API。

```bash
bash ip-https.sh validate
bash ip-https.sh start
docker compose --env-file .env.ip -f compose.ip.yaml logs --tail 30 gateway
bash ip-https.sh check
```

Caddy 通过 TLS-ALPN-01 验证 IP，申请并自动续期短期证书。保留持久化卷并监控有效期。首次签发可能晚于容器就绪，等待签发后重新执行 check。检查使用本机回环连接并验证公网 IP 证书、健康检查、未授权导出和路由限制。外网还要单独检查 HTTPS、登录、离线补传及重复同步。客户端使用 `https://公网IPv4`，保持系统证书校验。

执行 `bash ip-https.sh stop` 可单独移除 IP 入口并保留证书卷。停用时还需撤销相应安全组规则。原有 deploy.sh internal 不管理这个独立入口。要更新 API，可先停止 IP 入口，按原流程更新，再启动 IP 入口。

从仓库根目录运行 `python3 infra/tests/ip_gateway.py` 验证本机模拟上传和重试。测试使用临时 CA、独立数据库及回环端口。默认读取本机镜像 autohealth-api:v1.2.0 和 caddy:2-alpine，可用 TEST_API_IMAGE 和 CADDY_IMAGE 指定。测试不会联系生产数据库或申请公网证书。
