# 孙华为 · 服务端开发日志

## 2026-11-23 · 服务骨架、探活与回显

- 建立独立可构建的 `sync-server`。小组根工程合入时可将它作为同名子模块纳入。
- 提供 `GET /healthz`。开发联调启用 `dev-echo`，在 `/ws/board` 回显收到的文本，方便客户端先检查握手和消息收发。
- 提供 MySQL 8.4 的 Compose 配置、持久卷、健康检查和环境变量示例。MySQL 端口在宿主机上绑定到回环地址。
- 本机实测 JAR 启动、探活返回 HTTP 200 和 `{"status":"UP"}`，以及 WebSocket 原样返回含中文的 JSON。两项 JUnit 集成测试通过，Compose 配置通过 `config --quiet`。
- Windows 中文工作目录下，当前 Gradle 9.6.0 的测试进程找不到已编译的类。相同源码在英文路径复跑通过，保留原工作目录、将构建输出改到英文路径复跑也通过。
- 仍待核对 MySQL 容器实际启动及数据卷恢复、两台 Android 真机连通。小组仓库当前还没有正式消息协议和共享 CRDT 模块，等它们合入后继续接房间接口与正式同步。

### 本机复现

在仓库根目录，用 JDK 17 或更高版本和 Gradle 8.14 或 9.x 运行以下命令。如果当前 Windows 路径遇到上面的测试加载问题，可以用英文路径检出后复跑。

```text
gradle -p sync-server bootJar integrationTest
java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev-echo --server.address=127.0.0.1
```

探活地址是 `http://127.0.0.1:8080/healthz`。开发回显地址是 `ws://127.0.0.1:8080/ws/board`。同一局域网进行真机检查时，省略回环地址参数并把两台手机的服务地址设为电脑的局域网 IP。

准备 MySQL 时，将 `.env.example` 复制为 `.env`，填写数据库普通用户和 root 密码，然后运行 `docker compose up -d mysql`。运行数据库模式的服务时，另在 Java 进程的环境中设置 `WHITEBOARD_DB_PASSWORD`。若修改数据库名、端口或用户，同步设置 `WHITEBOARD_DB_URL` 和 `WHITEBOARD_DB_USER`。

## 2026-11-23 · MySQL 8.4 启动验证

- 在 WSL 中启动临时的 MySQL Community Server 8.4.9，用专用普通账号和空数据库验证服务端默认配置。Spring Boot 建立 JDBC 连接，Flyway 创建迁移历史表，`GET /healthz` 返回 HTTP 200。
- 默认配置下对 `/ws/board` 发起 WebSocket 升级，收到 HTTP 404。开发回显需要显式启用 `dev-echo`。
- Spring Boot 管理的 Flyway 11.14.1 对 MySQL 8.4 打出版本验证提示。服务仍正常启动。业务表的 V1 迁移脚本还未接入，迁移和回滚需要用正式脚本复测。
- 本机的 Compose 配置已通过语法与变量校验。容器启动、数据卷重启恢复和两台 Android 真机访问仍待验收。

## 2026-11-23 · 核对全部任务与交接

- 按 11 月 23 日的开发计划核对孙01–孙29，逐项登记交付物、前置任务、接手人和验收动作。
- 对照提交 `abacc61` 和 `a1228ca`，孙01、02、03、05 已完成开发，孙04、06、07 仍待容器或真机验证。
- 交接时记录实际日期、提交号和可复跑的证据。每次推送后为对应任务补一张提交截图。

## 2026-11-25 · 孙08 迁移白板 MySQL 四张业务表

将小组主线协议合入服务分支。Flyway V1 建立房间、笔迹、擦除标记和已接收操作四张表。房间码唯一，房间内的笔迹及操作使用复合主键，擦除标记允许早于笔迹落库。真实 MySQL 8.4.9 已迁移并验证约束。

## 2026-11-25 · 孙09 写入、查询房间及最大计数

RoomStore 写入房间并取回数据库分配的房间 ID。按唯一房间码查回房间和最大逻辑计数。真实数据库测试核对了新房间和最大计数从 0 改为 9 的读取，并把存取层接给孙10。

## 2026-11-25 · 孙10 生成房间码并处理冲突

生成六位易读房间码，查找支持 ASCII 大小写。遇数据库唯一键冲突时换码并有限重试。真实 MySQL 测试触发一次碰撞并验证后续插入成功，服务已接给孙11。

## 2026-11-25 · 孙11 开放建房和按码查房 REST 接口

POST /api/rooms 返回 HTTP 201、字符串 roomId 和 roomCode。GET /api/rooms/by-code/{code} 成功返回同一结构。非法房间码返回 400，合法但不存在的房间码返回 404。已用 MySQL 和实际 HTTP 请求验证，待张凌昊接入 Android 端。

张凌昊联调：正式数据库模式下使用上述两个相对路径，服务默认端口 8080。成功响应的 JSON 只含 roomId 和 roomCode。异常响应含 code 和 message。请回报该两类请求在 Android 上的结果。

## 2026-11-25 · 孙12 补齐独立 MySQL 房间接口集成测试

四项 MySQL 集成测试覆盖迁移、房间主键范围、擦除先到、计数读取、建房和查房、房间码冲突、非法输入及 404。回显冒烟测试 2 项和共享 CRDT 测试 15 项也通过。测试用独立 MySQL 8.4.9 数据库。

复跑前请为独立测试库分别设置 WHITEBOARD_TEST_DB_URL、WHITEBOARD_TEST_DB_USER、WHITEBOARD_TEST_DB_PASSWORD，再运行 gradle :sync-server:integrationTest :crdt-core:test。使用 JDK 25 与 Gradle 9.6.0。测试不使用已有业务库。

## 2026-11-25 · 孙13 按房间排队处理同步任务

同一房间先入队的任务先执行，其他房间可并行。任务失败或调用方取消等待不会中断同房间的后续任务。两项队列测试覆盖先入队的加入操作、跨房间执行、取消等待和失败后继续，留给孙15接入。

## 2026-11-25 · 孙14 从 MySQL 读取完整房间快照

BoardStore 在同一读取事务内取出房间计数、全部笔迹和擦除标记，使用共享 CRDT 规则生成 BoardState。已用 MySQL 8.4.9 验证空房、未知房间、点序和样式、先擦后到、其他房间隔离及最大计数。服务端和共享模块合计 25 项测试通过。

孙15 接入 JOIN 后可调用 BoardStore.loadSnapshot，再经韩14 共享编解码器发送 SNAPSHOT。孙18 用同一存储层补上操作事务。等小组协议确定 REJECT 和消息大小后，再验证正式连接。

## 2026-11-25 · 正式连接、操作落库和 ACK

- 默认数据库模式开放 `/ws/board`。服务按房间处理消息。客户端发送 `JOIN` 后先收到完整快照，同房间的新操作随后转发。服务端沿用共享笔迹模型，按 `docs/protocol.md` 和仓库样本转换 JSON。
- 一笔新增或擦除、房间最大计数和去重记录在同一 MySQL 事务内保存。事务提交后向提交者发送 `version`、`type`、`roomId`、`opId` 四项组成的 ACK。相同操作补发时重发 ACK，同一操作号换内容会被拒绝。
- 在独立的 MySQL 8.4.9 测试库复跑服务端和共享模块，共 28 项通过。真实 WebSocket 测试覆盖同房间转发、跨房间隔离、重复操作、擦除先于新增、断线重连和最后一条 SQL 失败时整笔回滚。使用打包服务重启后，从原数据库恢复同一笔，按原操作号补发可收到同样的 ACK。
- 本轮验证使用两路 WebSocket 测试客户端。安卓分支的 ACK 数据层已有修复，应用仍待接入正式收发和两机联调。仓库尚未发布共享消息编解码器和 REJECT 报文约定。服务目前对协议错误使用 WebSocket 1008 关闭，对写库失败使用 1011 关闭，失败操作不会收到 ACK。

复跑时使用独立 MySQL 数据库，设置 `WHITEBOARD_TEST_DB_URL`、`WHITEBOARD_TEST_DB_USER`、`WHITEBOARD_TEST_DB_PASSWORD`，从仓库根目录运行 `gradle :sync-server:test :sync-server:integrationTest :crdt-core:test :sync-server:bootJar`。本次在 Windows 使用英文构建输出路径。

## 2026-11-30 · 孙15、18、19 接入共享 v1 协议

服务端使用主线 `21c299d` 的 `SyncMessageCodec` 收发 JOIN、SNAPSHOT、UPDATE、ACK。新增操作在持有房间锁的事务中校验合并后的快照，超过协议容量即回滚。重复操作先查询去重表，满房间仍能回复已提交的操作。

真实 MySQL 8.4.9 验证了单条擦除超出 100 个目标和房间第 501 个擦除标记均被拒绝，原房间仍可加入。共享核心和服务端共 43 项回归通过。在同一隔离数据库上，旧服务 `9a2def8` 写入三种笔宽，新服务按原操作号补发全部拿到 ACK，快照仍是三笔。

## 2026-11-30 · 孙04 验证 Compose 数据卷

在独立的 Docker Engine 29.1.3、Compose 2.40.3 和项目 `wbtrace1130` 下运行原 `compose.yaml`。首次拉取官方 MySQL 镜像遇到网络超时，重试成功。MySQL 8.4.13 健康后，用业务账号写入测试值 1130。执行 `docker compose down` 后以相同项目名运行 `docker compose up -d --wait mysql`，容器从 `e9d90a3460d9` 变为 `54882dac2d61`，两次使用的命名卷都是 `wbtrace1130_whiteboard-mysql`，挂载位置为 `/var/lib/mysql`。新容器读回 1130，随后删除了测试表。

## 2026-11-30 · 孙06、孙07 实体手机接入检查

北京时间 14:28:58 核对。连续两次执行 `adb devices -l`，仅列出 `emulator-5560` 和 `emulator-5562`。Windows 设备管理接口显示，一台 USB 设备最后到达时间为 14:28:16，状态为“未知 USB 设备（设备描述符请求失败）”，问题代码 43，硬件标识 `USB\DEVICE_DESCRIPTOR_FAILURE`。系统尚未提供品牌和型号，无法断定该设备就是手机。此时没有可用于实体机探活或白板收发验收的 ADB 连接。孙06、孙07仍待验证。

14:30:18，ADB 经授权读到第一台实体机，Windows 显示 HUAWEI Mate 60 Pro+，设备型号为 ALN-AL10、Android API 为 31。用安卓分支 `235f56c` 构建使用部署机局域网地址的调试 APK。安装命令返回 `Success`，手机上的包管理器确认 `cn.edu.btbu.whiteboard` 已安装。APK 的 SHA-256 为 `45a3f2ab733bfcbf6ae608322e35f451a3aeaa6161daeed78d688350adf7125e`。14:32:29 再查，只连着这台已安装的华为，手机 Wi-Fi 仍关闭。部署机访问自己的 `/healthz` 返回 `{"status":"UP"}`。两台实体机的局域网访问和白板互见尚待验证。

## 2026-11-30 · 孙25 从 Git 源码构建服务镜像

从源代码归档和本次提交的 Dockerfile 构建，构建上下文只包含所需项目文件。Gradle 9.5.0 与 JDK 21 在容器内编译可执行 JAR，运行镜像使用 Temurin JRE 21.0.13.1、用户 10001。标准构建耗时 12 分 28 秒，重新走可访问官方依赖库的测试网络构建耗时 41 秒，两次得到相同镜像 ID `sha256:73fb351ecf40b40445753d4887cc94d8ff6261cc9a5c9abfaed381d3b7be3552`。分别启动新容器并访问 `/healthz`，均返回 `{"status":"UP"}`。本项用开发回显配置验证镜像启动，正式配置与 MySQL 一起重建在孙26验证。

## 2026-11-30 · 孙26 服务端和数据库一起重建

干净源码目录中运行 `docker compose up -d --build --wait`。两个独立 WebSocket 客户端加入房间 `WUF5PG`，一端写入，另一端收到同一笔。用 `docker compose down` 停止，再用原项目名启动。服务端容器从 `89915c888818` 变为 `ddb5f5081f7b`，MySQL 容器从 `2fcf7a61b550` 变为 `a0be070dae1f`，均恢复为 healthy。原房间可查，重连读出的快照 SHA-256 仍为 `6a5e8314004fa1a8a5923cbc0a9d34a7ac5adf5f5cc2f6501917f0890488d5a3`。用原操作号 `66a65cbd-14aa-4ab9-97b3-86bc3c76c2f6:1` 补发再次得到 ACK。SQL 查得一条笔迹、一行去重记录，Flyway 迁移版本为 1。

## 2026-11-30 · 孙27 验证 HTTPS 和 WSS 代理

可选 `https` 配置启动 Nginx 1.30.8，`nginx -t` 通过。在隔离环境中使用仅对 localhost 有效的测试证书，客户端校验证书和主机名。经 HTTPS 建房并查回 `TZPUJF`，两条 WSS 会话完成加入、写笔、回执和广播。写入操作号为 `f6607b50-625e-4a7e-9a73-9a89a0fb1f6a:1`。配置文件与镜像摘要保存在仓库，私钥保存在测试环境。真实公网域名、正式证书及校外设备的访问仍待小组安排。
