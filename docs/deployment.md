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

## 2026 年 11 月 30 日复现记录

本次服务器分支为 `sun-huawei-server`。Dockerfile 的提交号为 `a68b6b2`，Compose 配置为 `e875b0c`，HTTPS 代理为 `930d97e`。服务版本为 `0.1.0-SNAPSHOT`。构建使用 Gradle 9.5.0、JDK 21，运行使用 Temurin 21.0.13.1。容器环境为 Linux amd64、Docker Engine 29.1.3、Compose 2.40.3、MySQL 8.4.13、Nginx 1.30.8。Flyway 已成功应用 `V1__create_whiteboard_tables.sql`。服务、数据库、代理的本地镜像完整编号均可在记录中核对。[镜像编号、容器编号与实际回执](tests/evidence/2026-11-30/deployment-run.json)

- **重建恢复。** 在房间 `WUF5PG` 写一笔，移除并重新创建白板和数据库容器。重新进房仍看到同一笔，重发原操作后再次收到同一操作号的 ACK。查库仍只有 1 笔和 1 条已接收操作记录，重建前后的房间快照校验值相同。
- **本机 HTTPS 与 WSS。** 用测试证书验证 `localhost`，在房间 `TZPUJF` 同时建立两条 WSS 连接。一端写入后收到 ACK，另一端收到同一笔。正式公网域名、可信证书和校外手机访问仍待实际演示环境验证。
- **校园网双真机。** 房间 `RUFT58` 使用电脑运行的服务 JAR 和独立的 MySQL 8.4.9。红米和华为通过 Wi-Fi 共同画了 35 笔，擦掉 29 笔。两机与服务器逐笔一致，最终都可见 6 笔。[真机截图与核对记录](tests/phone-lan.md)

## 公网演示分工

2026 年 11 月 30 日，小组确定采用公网演示，孙28 由李康独立验证。

- **孙27 由孙华为负责。** 孙华为部署公网服务，核对域名、HTTPS 证书和 WebSocket 连接，再用手机流量验证建房与同步。通过后，把实际可用的 HTTPS 地址、对应的安卓联调包和服务端 Git 提交号交给李康。
- **孙28 由李康独立验证。** 拿到地址和联调包后，李康用手机流量打开该地址的 `/healthz`，应看到 `{"status":"UP"}`。用第一台手机创建联网房间，第二台输入房间码加入。在第一台画一笔，等待发数归零，确认第二台显示同一笔。请把测试时间、房间码和两端截图发给孙华为。如果中途失败，记下卡在哪一步和报错原文，便于定位。
- **孙29 由孙华为、李康、张凌昊、韩云倩交接。** 组内确定最终 APK 后，孙华为提供固定的服务版本，李康、张凌昊用同一版 APK 在两台真机上复测。孙华为登记结果，韩云倩归档版本和证据。

## 香港公网白板 · 2026 年 11 月 30 日

**手机入口。** 用手机流量打开 [白板健康检查](https://47.76.151.230/healthz)，应看到 `{"status":"UP"}`。安装孙华为提供的「白板公网联调」APK，打开后，第一部手机点「创建联网房间」，第二部手机输入第一部显示的六位房间码，点「按码加入联网房间」。第一部画一笔，等「待发 0 条」，在第二部确认相同笔迹。两端各留一张能看清房间码、笔迹数和连接状态的截图。

**安装包。** 本次联调包取自安卓提交 `e2d0f36`，构建基址为 `https://47.76.151.230`。包名 `cn.edu.btbu.whiteboard.publictest`，可以与校园网测试版同时安装。交给李康的文件名为 `白板公网联调-e2d0f36.apk`，SHA-256 为 `059967c39f311b499ddfe62678c429a92ad5bbfb3977698017e164ba7368d731`。Windows 下可用 `Get-FileHash -Algorithm SHA256 文件路径` 核对。

**部署。** 在本项目专用的 Ubuntu 24.04 服务器上，把本提交的仓库文件放入 `/opt/whiteboard`。首次部署前确认公网 TCP 80 和 443 已放行，并由部署人确认同意证书订户协议。以管理员运行 `bash /opt/whiteboard/deploy/public-ip.sh 47.76.151.230`。脚本生成数据库密码、构建镜像、配置证书并启动服务。MySQL 和后端的直接端口仅绑定本机，手机通过 Nginx 的 443 端口访问。服务端包含主线 `53dfef5` 的房间编号修复，避免新服务器的房间与手机上的旧缓存撞号。

**证书和续期。** 本实例使用匹配公网 IPv4 的 Let’s Encrypt 证书。用 `systemctl list-timers --all whiteboard-cert-renew.timer` 查看下次检查时间。计时器每天检查两次，需要续期时在 80 端口完成验证并重载 Nginx。[证书签发说明](https://letsencrypt.org/2026/03/11/shorter-certs-certbot)

**公网实测。** 北京时间 16:26，服务器外的电脑通过了证书校验，HTTPS 建房返回 201。两条独立 WSS 连接加入测试房间 `PW5744`。写入端收到四字段 ACK，另一端收到了同一笔。重发仍收到相同 ACK，重新进房只有一笔。阿里云日志确认数据库和后端均健康，Flyway 迁移第 1 版成功。此记录对应电脑公网测试。孙27 的双真机流量验收及李康负责的孙28分别登记。[证书、版本及完整收发记录](tests/evidence/2026-11-30/public-aliyun.json)

### 孙27 公网双真机验收通过

11 月 30 日 16:34，红米 K70 用手机流量创建 `UW7M6Q`，手绘第一笔后显示「已连接 · 待发 0 条」。16:43，华为 Mate 60 Pro+ 用流量按码进房，显示同一笔。两部手机的 Wi‑Fi 均已关闭，安装包 SHA-256 相同。比较两机本地记录和公网服务快照，首笔编号、作者、逻辑计数、颜色、线宽及全部 42 个坐标一致。[红米写入截图](tests/evidence/2026-11-30/public-phones/redmi-first.png) · [华为收到截图](tests/evidence/2026-11-30/public-phones/huawei-received.png)

16:44，华为也写入了一笔。此时华为和服务器均保存 3 笔，来自红米的 2 笔、华为的 1 笔逐笔一致。红米的 HTTPS 探活返回 HTTP 200，华为浏览器也显示了 `{"status":"UP"}`。华为的单独自动探活用例未返回结果，浏览器探活和实际白板收发分开留证。李康负责的孙28仍待本人独立复现。[华为写入截图](tests/evidence/2026-11-30/public-phones/huawei-write.png) · [手机网络、逐笔核对和截图校验值](tests/evidence/2026-11-30/public-phones/verification.json)

### 孙28 公网独立验收 · 2026 年 12 月 3 日

按孙华为转交的李康验收回报，北京时间 14:51–14:55，两台安卓手机使用移动数据。红米建房 `CQ9B48`，第二台按码加入并看到同步的笔迹。14:55 的红米截图显示 19 笔，已连接，待发 0 条。

15:01 再从公网读取同一房间。HTTPS 查房成功，WSS 返回的快照有 19 笔，分别由两个设备写入 18 笔和 1 笔。孙28 已通过建房和双机同步验收。已归档红米截图和服务端复核记录，第二台手机的截图待补。[红米截图](tests/evidence/2026-12-03/independent-cq9b48-redmi.jpg) · [复核记录与截图 SHA-256](tests/evidence/2026-12-03/independent-cq9b48.json)

### 孙29 最终 APK 回归准备 · 2026 年 12 月 3 日

用主线 `908d9b3` 构建了指向香港公网地址的调试候选包。已核对 APK 的签名、版本、服务地址和 SHA-256，公网 `/healthz` 返回 `UP`。回归使用已登记的公网部署，后端源码版本和 Flyway 版本见 [香港公网部署记录](tests/evidence/2026-11-30/public-aliyun.json)。

安卓复测发现，连续提交三笔并只收到第一笔的保存回执时，另外两笔会停留在待发队列，客户端没有按期重连。已在隔离副本验证修正，收到一笔回执后继续等待剩余回执。超时后客户端重连并只补发余下两笔，收到两条回执后待发归零。补丁副本的安卓 79 项和共享算法 28 项测试全部通过。[测试结果和候选包校验值](tests/evidence/2026-12-03/sun29-preflight.json) · [安卓修正和回归用例](tests/evidence/2026-12-03/partial-ack-fix.patch)

孙29 待组内确定最终 APK。张凌昊可核对并合入安卓修正，随后和李康用同一个最终包、同一公网服务做双真机回归，韩云倩归档最终版本和验收证据。


### 孙29 正式 APK 与公网服务复核 · 2026 年 12 月 7 日

已核对 `whiteboard-1.0.0.apk` 的文件 SHA-256 和发布签名。安装包版本为 1.0.0，连接 `https://47.76.151.230`。包内记录的构建提交为 `6eae6e6`，与核查时 GitHub 主线一致，包含安卓补发修复 `db97a97`。

北京时间 15:13，从公网以有效证书访问 `/healthz`、旧测试房间 `CQ9B48`、房间信息、页面列表和成员到访接口，均返回 HTTP 200。通过 WSS 加入该房间并读取快照，得到 19 笔，与 HTTPS 取回的快照一致。现网可进入同一份正式 APK 的双机复测。[安装包指纹与公网复核结果](tests/evidence/2026-12-07/sun29-public-release-preflight.json)

待收齐两部真机用同一正式 APK 进行建房、双向同步和断线补发的结果。线上镜像、JAR 校验值和 Flyway 完整迁移记录随最终版本归档。服务器更新包的隔离迁移和备份还原演练留作后续升级验证。
