# 手机到服务端的连通记录

> 步骤号：张03。主责：张凌昊；协作：孙华为（提供服务地址）、李康（安装 APK）。
> 目的是在正式联调前先证明「手机 → 服务电脑」这条路是通的：探活、WebSocket 握手、JSON 回显。

## 状态

| 项 | 值 |
|---|---|
| 本机服务端验证 | ✅ 已完成（见下） |
| 两台真机验证 | **待实测**（表格留空） |
| 关联步骤 | 张02 `EndpointSmokeTest` |

## 一、本机已完成的服务端验证

2026-11-29 18:03，在本机用 `dev-echo` profile 启动服务（该 profile 排除 DataSource 与 Flyway，
不依赖 MySQL）：

```bash
./gradlew :sync-server:bootJar
java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=dev-echo --server.address=127.0.0.1 --server.port=8080
```

| 检查 | 命令 / 方式 | 结果 |
|---|---|---|
| 探活 | `GET http://127.0.0.1:8080/healthz` | `HTTP 200`，`{"status":"UP"}` |
| WebSocket 握手 | 连 `ws://127.0.0.1:8080/ws/board` | 握手成功 |
| JSON 回显 | 发 `{"version":1,"type":"JOIN","roomId":"42","deviceId":"...","note":"中文回显检查"}` | 原样回显，中文正常 |

> 说明：正式 `!dev-echo` profile 下 `/ws/board` 走真实房间处理器（JOIN → SNAPSHOT → UPDATE/ACK），
> `dev-echo` 只做回显，用于确认「能连上、能收发」。

## 正式服务的模拟器实测（2026-11-30）

雷电模拟器地址为 `172.16.1.4/24`，宿主地址为 `172.16.1.2`。使用正式 profile 和 MySQL 8.0，模拟器内请求 `/healthz` 返回 UP，POST 建房返回 201、房间编号 2 和房间码 3JWA5C。App 另建房间 UD4SUM，显示已连接、待发 0 条。

App 画一笔后显示已保存，MySQL 中有对应笔迹与操作号，房间最大计数为 1。脚本客户端 JOIN 同房，收到一笔的快照，再发送 UPDATE 后收到 ACK，App 也显示新收到的红色笔迹。此前的建房 404 发生在仅提供回显的 dev-echo profile。

当时的本地测试库准备命令如下。将密码占位符替换为本机专用口令。

```sql
CREATE DATABASE whiteboard CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'whiteboard'@'%' IDENTIFIED BY '<自定义密码>';
GRANT ALL PRIVILEGES ON whiteboard.* TO 'whiteboard'@'%';
```

启动示例为 `WHITEBOARD_DB_PASSWORD='<自定义密码>' java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar`，Flyway 负责建表。Windows 启动和完整配置见仓库 README。

## 二、两台真机验证（待实测）

### 前置

1. 服务电脑与两台手机在同一 Wi-Fi（或同一热点）。
2. 服务电脑防火墙放行 8080（或改用约定端口）。
3. 两台手机都能用浏览器打开 `http://<电脑IP>:8080/healthz`。

### 步骤

1. 电脑上查局域网 IP：`ipconfig`，记下 IPv4。
2. 启动服务，绑定 `0.0.0.0`（默认即可）。
3. 两台手机浏览器访问 `http://<IP>:8080/healthz`，确认返回 `{"status":"UP"}`。
4. 安装同一 APK，在 App 里把服务地址设为 `http://<IP>:8080`。
5. 跑 `EndpointSmokeTest`：

   ```bash
   adb shell am instrument -w \
     -e baseUrl http://<IP>:8080 \
     -e class cn.edu.btbu.whiteboard.sync.EndpointSmokeTest \
     cn.edu.btbu.whiteboard.test/androidx.test.runner.AndroidJUnitRunner
   ```

6. 记录两台设备的结果；测试会把实际返回写进各自 `files/endpoint-smoke-*.log`。

### 记录表（实测时填写）

| 项 | 手机 A | 手机 B |
|---|---|---|
| 型号 / 系统版本 | 待实测 | 待实测 |
| APK 版本 / Git SHA | 待实测 | 待实测 |
| 服务地址 | 待实测 | 待实测 |
| `/healthz` 状态码与内容 | 待实测 | 待实测 |
| WebSocket 握手 | 待实测 | 待实测 |
| 回显内容 | 待实测 | 待实测 |
| 证据文件路径 | 待实测 | 待实测 |

## 三、已知坑

| 现象 | 原因 / 处理 |
|---|---|
| 手机打不开 `/healthz` | 电脑防火墙、AP 隔离（路由器隔离同一 Wi-Fi 的设备） |
| 握手 404 | 用了 `dev-echo` 之外的 profile 但服务未起；或端口不对 |
| .NET `ClientWebSocket` 报 `Connection` 头无效 | 客户端校验过严，属客户端怪癖；用 Android/Node 客户端不受影响 |
| 模拟器（雷电）连不上 | 雷电需完全启动后 `5555` 才监听；模拟器访问宿主机用 `10.0.2.2` |

## 四、结论

本机侧（探活 + 握手 + 回显）已验证通过；两台手机的局域网结果待实测后补入表格，
再作为张02 的完成依据。

12 月 3 日的 USB 真机复测见[课程验收记录](acceptance.md)。
