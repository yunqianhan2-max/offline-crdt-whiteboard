# 鎵嬫満鍒版湇鍔＄鐨勮繛閫氳褰?
> 姝ラ鍙凤細寮?3銆備富璐ｏ細寮犲噷鏄婏紱鍗忎綔锛氬瓩鍗庝负锛堟彁渚涙湇鍔″湴鍧€锛夈€佹潕搴凤紙瀹夎 APK锛夈€?> 鐩殑鏄湪姝ｅ紡鑱旇皟鍓嶅厛璇佹槑銆屾墜鏈?鈫?鏈嶅姟鐢佃剳銆嶈繖鏉¤矾鏄€氱殑锛氭帰娲汇€乄ebSocket 鎻℃墜銆丣SON 鍥炴樉銆?
## 鐘舵€?
| 椤?| 鍊?|
|---|---|
| 鏈満鏈嶅姟绔獙璇?| 鉁?宸插畬鎴愶紙瑙佷笅锛?|
| 涓ゅ彴鐪熸満楠岃瘉 | **寰呭疄娴?*锛堣〃鏍肩暀绌猴級 |
| 鍏宠仈姝ラ | 寮?2 `EndpointSmokeTest` |

## 涓€銆佹湰鏈哄凡瀹屾垚鐨勬湇鍔＄楠岃瘉

2026-11-29 18:03锛屽湪鏈満鐢?`dev-echo` profile 鍚姩鏈嶅姟锛堣 profile 鎺掗櫎 DataSource 涓?Flyway锛?涓嶄緷璧?MySQL锛夛細

```bash
./gradlew :sync-server:bootJar
java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=dev-echo --server.address=127.0.0.1 --server.port=8080
```

| 妫€鏌?| 鍛戒护 / 鏂瑰紡 | 缁撴灉 |
|---|---|---|
| 鎺㈡椿 | `GET http://127.0.0.1:8080/healthz` | `HTTP 200`锛宍{"status":"UP"}` |
| WebSocket 鎻℃墜 | 杩?`ws://127.0.0.1:8080/ws/board` | 鎻℃墜鎴愬姛 |
| JSON 鍥炴樉 | 鍙?`{"version":1,"type":"JOIN","roomId":"42","deviceId":"...","note":"涓枃鍥炴樉妫€鏌?}` | 鍘熸牱鍥炴樉锛屼腑鏂囨甯?|

> 璇存槑锛氭寮?`!dev-echo` profile 涓?`/ws/board` 璧扮湡瀹炴埧闂村鐞嗗櫒锛圝OIN 鈫?SNAPSHOT 鈫?UPDATE/ACK锛夛紝
> `dev-echo` 鍙仛鍥炴樉锛岀敤浜庣‘璁ゃ€岃兘杩炰笂銆佽兘鏀跺彂銆嶃€?
## 涓夈€佹ā鎷熷櫒瀹炴祴锛?026-11-30锛屽凡瀹屾垚锛?
鍦ㄩ浄鐢垫ā鎷熷櫒锛坄172.16.1.4/24`锛屽涓诲埆鍚?`172.16.1.2`锛変笂锛岀敤**姝ｅ紡 profile + 鏈満 MySQL 8.0** 璺戦€氾細

| 妫€鏌?| 缁撴灉 |
|---|---|
| 妯℃嫙鍣ㄥ唴 `curl http://172.16.1.2:8080/healthz` | `{"status":"UP"}` |
| 妯℃嫙鍣ㄥ唴 `POST /api/rooms` | 201锛岃繑鍥?`{"roomId":"2","roomCode":"3JWA5C"}` |
| App銆屽垱寤哄湪绾挎埧闂淬€?| 寤烘埧鎴愬姛锛岃繘鍏ユ埧闂撮〉鏄剧ず銆屾埧闂?UD4SUM 路 宸茶繛鎺?路 寰呭彂 0 鏉°€?|
| App 鐢讳竴绗?| 鏄剧ず銆? 绗?/ 宸蹭繚瀛樺埌鏈満 / 寰呭彂 0 鏉°€?|
| 鏈嶅姟绔?MySQL | `stroke` 琛ㄦ湁璇ョ瑪锛宍accepted_update` 鏈?`deviceId:1`锛宍room.max_seen_counter=1` |
| 鍙︿竴绔紙鑴氭湰瀹㈡埛绔級JOIN 鍚屾埧 | 鏀跺埌 SNAPSHOT锛歚strokes=1 maxSeen=1`锛岄殢鍚庡彂鍑虹殑 UPDATE 寰楀埌 ACK |
| 骞挎挱鍥?App | App 鍙樹负銆? 绗斻€嶏紝绾㈣壊绗旇抗鏄剧ず鍑烘潵 |

> 缁撹锛氭ā鎷熷櫒 鈫?鏈嶅姟绔?鈫?鏁版嵁搴撴暣鏉￠摼璺€氾紱銆孉pp 鎻愪氦 鈫?钀藉簱 鈫?ACK 鈫?瀵圭鍙銆嶅弻鍚戦兘楠岃繃銆?> 涔嬪墠鐨?404 鏄洜涓虹敤浜?`dev-echo` profile鈥斺€旇 profile 鎸夎璁′笉娉ㄥ唽 `/api/rooms`銆?
### 鏈満鏁版嵁搴撳噯澶囷紙鍙鐜帮級

```sql
CREATE DATABASE whiteboard CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'whiteboard'@'%' IDENTIFIED BY '<鑷畾涔夊瘑鐮?';
GRANT ALL PRIVILEGES ON whiteboard.* TO 'whiteboard'@'%';
```

鍚姩锛團lyway 鑷姩寤鸿〃锛夛細

```bash
WHITEBOARD_DB_PASSWORD=<鑷畾涔夊瘑鐮? java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar
```

## 鍥涖€佷袱鍙扮湡鏈洪獙璇侊紙寰呭疄娴嬶級

### 鍓嶇疆

1. 鏈嶅姟鐢佃剳涓庝袱鍙版墜鏈哄湪鍚屼竴 Wi-Fi锛堟垨鍚屼竴鐑偣锛夈€?2. 鏈嶅姟鐢佃剳闃茬伀澧欐斁琛?8080锛堟垨鏀圭敤绾﹀畾绔彛锛夈€?3. 涓ゅ彴鎵嬫満閮借兘鐢ㄦ祻瑙堝櫒鎵撳紑 `http://<鐢佃剳IP>:8080/healthz`銆?
### 姝ラ

1. 鐢佃剳涓婃煡灞€鍩熺綉 IP锛歚ipconfig`锛岃涓?IPv4銆?2. 鍚姩鏈嶅姟锛岀粦瀹?`0.0.0.0`锛堥粯璁ゅ嵆鍙級銆?3. 涓ゅ彴鎵嬫満娴忚鍣ㄨ闂?`http://<IP>:8080/healthz`锛岀‘璁よ繑鍥?`{"status":"UP"}`銆?4. 瀹夎鍚屼竴 APK锛屽湪 App 閲屾妸鏈嶅姟鍦板潃璁句负 `http://<IP>:8080`銆?5. 璺?`EndpointSmokeTest`锛?
   ```bash
   adb shell am instrument -w \
     -e baseUrl http://<IP>:8080 \
     -e class cn.edu.btbu.whiteboard.sync.EndpointSmokeTest \
     cn.edu.btbu.whiteboard.test/androidx.test.runner.AndroidJUnitRunner
   ```

6. 璁板綍涓ゅ彴璁惧鐨勭粨鏋滐紱娴嬭瘯浼氭妸瀹為檯杩斿洖鍐欒繘鍚勮嚜 `files/endpoint-smoke-*.log`銆?
### 璁板綍琛紙瀹炴祴鏃跺～鍐欙級

| 椤?| 鎵嬫満 A | 鎵嬫満 B |
|---|---|---|
| 鍨嬪彿 / 绯荤粺鐗堟湰 | 寰呭疄娴?| 寰呭疄娴?|
| APK 鐗堟湰 / Git SHA | 寰呭疄娴?| 寰呭疄娴?|
| 鏈嶅姟鍦板潃 | 寰呭疄娴?| 寰呭疄娴?|
| `/healthz` 鐘舵€佺爜涓庡唴瀹?| 寰呭疄娴?| 寰呭疄娴?|
| WebSocket 鎻℃墜 | 寰呭疄娴?| 寰呭疄娴?|
| 鍥炴樉鍐呭 | 寰呭疄娴?| 寰呭疄娴?|
| 璇佹嵁鏂囦欢璺緞 | 寰呭疄娴?| 寰呭疄娴?|

## 涓夈€佸凡鐭ュ潙

| 鐜拌薄 | 鍘熷洜 / 澶勭悊 |
|---|---|
| 鎵嬫満鎵撲笉寮€ `/healthz` | 鐢佃剳闃茬伀澧欍€丄P 闅旂锛堣矾鐢卞櫒闅旂鍚屼竴 Wi-Fi 鐨勮澶囷級 |
| 鎻℃墜 404 | 鐢ㄤ簡 `dev-echo` 涔嬪鐨?profile 浣嗘湇鍔℃湭璧凤紱鎴栫鍙ｄ笉瀵?|
| .NET `ClientWebSocket` 鎶?`Connection` 澶存棤鏁?| 瀹㈡埛绔牎楠岃繃涓ワ紝灞炲鎴风鎬櫀锛涚敤 Android/Node 瀹㈡埛绔笉鍙楀奖鍝?|
| 妯℃嫙鍣紙闆风數锛夎繛涓嶄笂 | 闆风數闇€瀹屽叏鍚姩鍚?`5555` 鎵嶇洃鍚紱妯℃嫙鍣ㄨ闂涓绘満鐢?`10.0.2.2` |

## 鍥涖€佺粨璁?
鏈満渚э紙鎺㈡椿 + 鎻℃墜 + 鍥炴樉锛夊凡楠岃瘉閫氳繃锛涗袱鍙版墜鏈虹殑灞€鍩熺綉缁撴灉寰呭疄娴嬪悗琛ュ叆琛ㄦ牸锛?鍐嶄綔涓哄紶02 鐨勫畬鎴愪緷鎹€?
