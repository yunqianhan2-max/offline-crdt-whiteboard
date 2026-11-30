# 协作白板部署与验收

在仓库根目录运行以下命令。需要 Docker Engine、Docker Compose v2 和可用的镜像仓库连接。首次构建也会下载 Java 依赖。镜像构建使用 Gradle 9.5.0 和 JDK 21，服务使用 JRE 21。

服务配置已提交到 `sun-huawei-server`。2026 年 11 月 30 日的安卓实测使用 `zhang-linghao-data` 上的 `235f56c`。当天联调电脑的校园网接口是 `http://10.101.184.60:18080`，华为与红米均实测返回 HTTP 200。房间码随建房变化。[两台实体机验收记录](tests/phone-lan.md)

## 首次启动

1. 将 `.env.example` 复制为 `.env`。给 `WHITEBOARD_DB_PASSWORD` 和 `WHITEBOARD_MYSQL_ROOT_PASSWORD` 分别设置自己的随机密码。`.env` 只留在部署机。
2. 执行 `docker compose up -d --build --wait`。执行 `docker compose ps`，确认 `mysql` 和 `sync-server` 均显示 `healthy`。
3. 在部署机打开 `http://127.0.0.1:8080/healthz`，应看到 `{"status":"UP"}`。若端口已使用，改 `.env` 中的 `WHITEBOARD_PORT`，然后重新运行启动命令。数据库端口只发布到本机，默认 3306。
4. 排查启动失败时，用 `docker compose logs --tail=100 mysql sync-server` 查看先失败的服务。第一次迁移由 Flyway 自动执行。已使用的数据卷会保留原 MySQL 账号密码。

## 让两台安卓连接同一个房间

**同一局域网。** 在 `.env` 设置 `WHITEBOARD_PUBLISH_ADDRESS=0.0.0.0`，重新运行 `docker compose up -d --wait`。在 Windows 部署机运行 `ipconfig`，取手机所在 Wi-Fi 对应网卡的 IPv4。先让两台手机分别用浏览器打开 `http://部署机局域网IP:8080/healthz`。如果手机访问失败，检查是否连同一网络、访客网络是否隔离，以及部署机防火墙是否允许该专用网络端口。

在已接入网络的安卓分支上构建 APK。PowerShell 示例中的 IP 要换成本机实际地址。

```powershell
.\gradlew.bat :android-app:assembleDebug "-PwhiteboardServerUrl=http://192.168.1.10:8080"
```

两台手机安装同一个 APK。A 从房间页新建在线房间，B 输入同一个房间码。A 画一笔，记录 A 待发归零和 B 收到这一笔的画面。随后 A 开飞行模式再画一笔，B 保持在线，再恢复 A 的网络。保留房间码、测试时间和两端截图，便于与服务端的操作号逐条核对。

USB 线可轮流用来安装和取证，两部手机通过 Wi-Fi 交换白板数据。安卓构建参数里的 `10.0.2.2` 供模拟器访问宿主机。实体机安装前，把该值改成部署电脑的实际 Wi-Fi 地址，或使用已经按这个地址构建的安装包。

**HTTPS 演示。** 先准备测试设备信任且域名匹配的证书。将完整证书链放在 `server.crt`、对应私钥放在 `server.key`，设置 `WHITEBOARD_TLS_DIR` 指向这两个文件的目录。公网域名、流量转发与正式证书由实际部署方提供。

```sh
docker compose --profile https up -d --build --wait
docker compose exec proxy nginx -t
```

默认仅在部署机的 8443 端口提供 HTTPS。面向演示设备时，显式设置 `WHITEBOARD_TLS_PUBLISH_ADDRESS` 和 `WHITEBOARD_HTTPS_PORT`，用实际域名验证 `https://域名:端口/healthz`。将 APK 构建参数改为同一 HTTPS 基址，客户端会连接该主机的 `wss://域名:端口/ws/board`。证书私钥只保存在部署机。

## 重建容器后找回房间

先建房、记下房间码并画一笔。依次执行 `docker compose down` 和 `docker compose up -d --wait`。带 HTTPS 代理时这两条命令都加 `--profile https`。保留原项目名与 MySQL 命名卷，重新打开原房间检查笔迹。删除命名卷会清空白板数据。

以下查询使用容器内已经配置的业务账号。进入后输入业务数据库密码，在 SQL 示例中替换自己的房间码。

```sh
docker compose exec mysql sh -c 'exec mysql -u"$MYSQL_USER" -p "$MYSQL_DATABASE"'
```

```sql
SELECT room_id, room_code, max_seen_counter FROM room WHERE room_code = '实际房间码';
SELECT s.stroke_id, s.order_counter FROM stroke s JOIN room r USING (room_id) WHERE r.room_code = '实际房间码';
SELECT a.op_id FROM accepted_update a JOIN room r USING (room_id) WHERE r.room_code = '实际房间码';
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
```
