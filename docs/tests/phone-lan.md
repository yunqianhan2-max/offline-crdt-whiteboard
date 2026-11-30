# 两台实体手机的局域网验收

2026 年 11 月 30 日，华为 Mate 60 Pro+（ALN-AL10）和 Redmi K70（23113RKC6C）先后用同一根 USB 数据线连接 Windows。两台手机实际访问服务器时，安卓网络路由均显示 `wlan0`。联调时电脑的局域网服务地址为 `http://10.101.184.60:18080`。重新部署时应使用当时部署电脑的实际地址。

## 孙06 · 两部手机访问健康接口

红米在 14:33:49 使用手机上的 curl 请求 `/healthz`。华为在 14:41:12 运行张凌昊分支的 `EndpointSmokeTest.healthz_returns200AndUp`，从手机内的 OkHttp 请求同一地址。两部手机均实际收到 HTTP 200 和 `{"status":"UP"}`。电脑本机的探活结果另记。材料供张凌昊、李康复核。[两部手机的返回值](evidence/2026-11-30/phones-health.json)
