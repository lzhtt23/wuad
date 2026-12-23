# 技术说明

给仓库 About、Issue、贡献者看的实现说明。背景和当前版本功能清单见 [README](../README.md)。不写机场协议细节，不写可复现的攻击步骤。

## 为什么要合成一个 App

Android 全局只能有一个 `VpnService`。AdGuard DNS 保护、FLClash TUN、部分「VPN 去广告」都会占这个坑。GKD 本身不占 VPN，但用户同时开 AdGuard + FLClash 时必踢。

本项目用 **一份 VPN 进程** 覆盖 DNS 与分流；跳过引擎是独立的无障碍服务。

```
App 进程
├── KeepAliveService        唯一前台服务 / 常驻通知（id 41，渠道 keepalive）
├── WuadVpnService          系统唯一隧道（不再自己 startForeground）
│   ├── Dns-only 模式       只路由上游 DNS 地址（对照 AdGuard DNS 保护）
│   └── TUN 0.0.0.0/0       分流开着时 IPv4 全流量进 gvisor
│                           （TUN_IPV6 默认 false，不声明 ::/0）
├── NetworkSwitch           互斥接管状态机（OFF / DNS_ONLY / VPN_FULL）
├── WuadDnsServer           127.0.0.1:1053 UDP+TCP（仅 DNS_ONLY 运行）
│   ├── Blocklist 命中 → 0.0.0.0 / ::
│   └── 未命中 → 用户上游（默认 223.5.5.5，可选 DoH/DoT）
├── libmihomo.so            官方 MetaCubeX v1.19.33
│   ├── fake-ip 198.18.0.1/16
│   ├── nameserver → 8.8.8.8 / 1.1.1.1 DoH via PROXY
│   ├── nameserver-policy: geosite:cn,private → 223.5.5.5 / 119.29.29.29
│   └── wuad-dns-ads rule-provider → RULE-SET REJECT（始终挂载）
└── WuadSkipService         无障碍，不进隧道
    └── GkdSelector 右向左匹配 → 点击 / 手势
```

内核 `auto-detect-interface` 在 Android 14+ 上关掉，改由 App 写入当前非 VPN 网卡名。本应用 `addDisallowedApplication`，避免自己的流量再进自己的 TUN。

## 模块

| 模块 | 路径 | 职责 |
| --- | --- | --- |
| VPN | `vpn/WuadVpnService.kt` | 建隧道、保活、`START_STICKY`、`stopWithTask=false` |
| DNS | `dns/WuadDnsServer.kt` `dns/DnsCodec.kt` | 本机解析、拦截、转发、缓存 |
| 名单 | `core/Blocklist.kt` `DnsSubStore.kt` `HostlistParse.kt` | 多订阅合并 `HashSet` |
| 内核 | `core/MihomoEngine.kt` `ClashConfig.kt` `ClashBits.kt` | 写 YAML、起停官方 so |
| 订阅 | `core/SubFetch.kt` `SubStore.kt` | App 侧拉 Clash YAML，再给 file provider |
| 节点 | `core/MihomoApi.kt` | `127.0.0.1:19090` 列节点、测速、切组 |
| 规则 | `core/RouteStore.kt` `RouteUpdater.kt` `GeoStore.kt` | GEOSITE/GEOIP/Loyalsoldier |
| 跳过 | `skip/WuadSkipService.kt` `GkdSelector.kt` `GkdScope.kt` `GkdCats.kt` | 官方选择器、11 分类、桌面/系统范围 |
| 日志 | `core/EventStore.kt` `ConnWatcher.kt` | 本机持久化，点击 KPI 与日志同口径 |
| JNI | `cpp/mihomo_exec.c` | 拉起 `libmihomo.so`，不是自研内核 |

## 接管状态机（core/NetworkSwitch.kt）

- `desired()`：`routeOn` → `VPN_FULL`；`!routeOn && dnsOn` → `DNS_ONLY`；否则 `OFF`。
- `VPN_FULL`：mihomo 全隧道运行；**不启动 WuadDnsServer(:1053)**。广告由 `wuad-dns-ads` provider + `RULE-SET,...,REJECT` 拦截，不再以 `dnsOn` 为条件——关掉 DNS 开关也不影响 VPN 内的广告拦截。
- `DNS_ONLY`：mihomo 停止，`WuadDnsServer` + `DnsTunLoop` 运行（只路由 DNS 上游地址）。
- `OFF`：服务停止，`running=false`。界面停止 VPN 且 `dnsOn=true` 时转为 `DNS_ONLY` 而不是退出服务；系统 `onRevoke` 仍停止一切。
- 切换都在同一个 `VpnService` 内完成：`startTunnel()` 先 `stopTunnel()`（停 mihomo、停 DNS 服务、关旧 tun），再按目标模式建立；运行中的模式切换不需要重新授权。
- 服务未运行时 `NetworkSwitch` 调 `VpnService.prepare`，非空返回给界面；`onConsentResult(ctx, granted)`：通过则启动目标模式，被拒则回滚到切换前（无快照时回最近成功状态，再没有就 OFF）。
- `WuadVpnService.currentMode()` 返回实际运行模式；`RouteToggle.apply/sync` 是转调 `NetworkSwitch` 的兼容包装。

## DNS 行为

- 广告域：AdGuard 风格空地址（A=`0.0.0.0`，AAAA=`::`），NOERROR。
- 多份订阅进同一个集合，重复域名只存一次。
- 内置秋风广告规则 `assets/awa-ads.txt`（TG-Twilight/AWAvenue-Ads-Rule main，GPL-3.0，2026-12-02 快照，commit `b70d71b6`）无条件并入 `Blocklist`，随预置开关启停，搜索/计数/导出都包含。
- `HostlistParse.parseList` 兼容 `||domain^`、`@@||domain^`（例外自身不拦截，并剔除对应域和子域）、纯域名、hosts；`$` 修饰、通配符、正则、元素隐藏、注释与 `*-ad...*` 一类非域名规则忽略。
- 自定义放行优先于订阅拦截。
- `dnsPresetOn=false` 时只保留自定义拦截（仍受放行约束）；`Blocklist.blocked()` 与 `ruleDomains()` → `ClashConfig.effectiveDnsDomains()` 共用同一套归一化、放行、删除判定。
- `VPN_FULL` 下 mihomo 自带 DNS：`nameserver` 为经 PROXY 的 `https://8.8.8.8/dns-query#PROXY`、`https://1.1.1.1/dns-query#PROXY`；`nameserver-policy` 中 `geosite:cn,private`（无 geosite 时 `+.cn`）直连 `223.5.5.5` / `119.29.29.29`；`default-nameserver` / `proxy-server-nameserver` 用纯 IP，避免解析 DoH 域名或代理服务器域名时环回，也不向国内 DNS 泄漏海外查询。`dnsOn` 的用户上游只在 `DNS_ONLY` 生效。
- 名单/规则变化（订阅启停/更新、预置开关、自定义放行拦截、删除恢复）统一走 `DnsRuleSync.sync`：过期名单先重新合并，重写 provider；内容变了且当前 `VPN_FULL` 才重载隧道。`DNS_ONLY` 下 `WuadDnsServer` 直接读内存 `Blocklist`，不重建隧道。
- `DnsSafe` 只保留官方 fake-ip-filter（局域网、STUN、校时、QQ ptlogin localhost），不加即时通讯私货白名单。
- App 用 HTTPDNS / 自建 DoH 时，请求不进 53，本 DNS 看不见。

## 分流行为

- 内核：官方 `mihomo-android-arm64` v1.19.33，禁止改成裁剪版。
- 订阅：`clash.meta` / FLClash / CMFA 一类 UA，支持 gzip、base64、分享链接展开。
- 没填机场时 PROXY 组退化直连，`REJECT` / `DIRECT` 规则仍有效。
- 按包名：`PROCESS-NAME` → DIRECT / PROXY；「排除」走 `VpnService.addDisallowedApplication`；本应用永远 exclude。有按 App 策略时才开 `find-process-mode: strict`。
- 预置规则：GEOSITE gfw→代理、cn→直连，GEOIP private/CN→直连，MATCH→代理。Loyalsoldier 三份默认关。
- 隧道 IPv6 默认关。嗅探开着，`override-destination` 默认关（不把 fake-ip 改成真 IP 再走 GEOIP）。

## 代理分组与订阅元数据（0.6.0，供 FlClash 风格代理/配置页）

- `core/MihomoApi.kt`：
  - `data class ProxyGroup(key, name, type, now, nodes)`：`key` 为 `GLOBAL` / `PROXY` / `AUTO`，`name` 为 `GLOBAL` / `节点选择` / `自动选择`，`nodes` 只含真实节点（过滤 DIRECT/REJECT/AUTO/Selector/URLTest 等壳），`ProxyNode.delay` 取 `/proxies` 里该节点 `history` 最后一条正 `delay`（没有则 0）。
  - `proxyGroups(): List<ProxyGroup>`：mihomo 存活时读 `/proxies`，按 GLOBAL → PROXY → AUTO 返回存在的分组，`now` 取分组实际选中节点（缺失回退 `Prefs.node`）；内核未存活时用 `SubFetch.catalog()` 合成三组（节点集为本地订阅解析出的真实节点，`now = SubFetch.selectedNow()`）。
  - `selectInGroup(groupKey, name): Boolean`：写 `Prefs.node`；存活且为 PROXY / AUTO / GLOBAL 时先把 PROXY 选到该节点，若 `/proxies` 存在 GLOBAL 再同步选 GLOBAL；其他分组选自身再同步 GLOBAL。任何异常吞掉返回 false，不抛异常；内核未存活时只持久化 `Prefs.node` 并返回 true（下次 `MihomoEngine` 启动按 `Prefs.node` 恢复）。原有 `select()` / `groupOf()` / `visibleNodes()` / `delayGroup()` 行为不变。
  - `groupDelay(groupKey): Map<String, Int>`：候选分组顺序 `delayGroupOrder()`（GLOBAL→PROXY、PROXY→PROXY、AUTO→AUTO 失败回退 PROXY、其他→自身失败回退 PROXY），全部失败时返回当前分组节点的 `-1` 映射；沿用现有 `delayGroup()`。
  - 纯逻辑 `parseProxyGroups(root, prefNode)`、`synthGroups(catalog, now)`、`delayGroupOrder(groupKey)` 供 JVM 单测。
  - 节点自愈（0.6.0 真机修复）：`availableRealNodes()` 优先 `providerNodes()`，为空回退 `/proxies` 的 `PROXY/AUTO.all` 过滤壳后的真实节点；`chooseNode(pref, candidates)` 在无真实候选时返回 null（保持 PROXY 默认 DIRECT），保留有效真实节点和 `AUTO`/`PROXY` 分组选择，空白 / `DIRECT` / `REJECT` / 其他壳 / 失效名自动选第一个真实节点；`healSelection()` 将结果交由 `select()` 写回 `Prefs.node` 并同步 GLOBAL。`MihomoEngine.start` 在 `setMode` 之后、`tunStartError` 检查之前与 `MihomoApi.updateSub` 拉取刷新后都会调用它。
  - GLOBAL 同步（真机修复）：mihomo 的 `GLOBAL.all` 通常为 `DIRECT/REJECT/AUTO/PROXY`（不含真实节点名）。`globalSyncOrder(name, globalAll)` 决定同步顺序：仅当 `name` 是 GLOBAL 成员时先试 `name`，之后回退 `PROXY`，再兜底 `AUTO`；`select(name)` 与 `selectInGroup` 选完 PROXY 后都走 `syncGlobal(name)` 依次 `PUT /proxies/GLOBAL` 成功即停，因此 GLOBAL 指向 `PROXY` 并跟随 PROXY 当前节点（旧实现直接选节点名失败导致 GLOBAL 停在 DIRECT）。`setMode("global")` 在切全局后按 `globalModeTarget(now, all)` 把 GLOBAL 指向 `PROXY`（已指向或成员不含 PROXY 时不处理；失败不影响模式切换）；`setMode("rule")` 不改 GLOBAL。纯逻辑由 `global_group_syncs_to_proxy_member` 单测覆盖。
- `core/ClashConfig.kt`：`nameserverYaml(geoSite, hasSubs = true)`；`build()` 传入 `SubStore.all().isNotEmpty()`。`hasSubs=false`（无订阅，PROXY 只有 DIRECT）时默认 `nameserver` 回退直连 `223.5.5.5` / `119.29.29.29`，不再出现 `https://…#PROXY`，避免无节点时海外 DoH 直连被墙超时；`nameserver-policy` 保留，`hasSubs=true` 行为不变。
- `core/SubStore.kt`：
  - `SubItem(id, name, url, updatedAt=0, expireAt=0, usedBytes=0, totalBytes=0)`；`SubItemJson.toJson/fromJson/listToJson/listFromJson` 负责持久化，旧 JSON 缺字段补 0，往返兼容。
  - `SubStore.setPrimary(id): Boolean` 把订阅移到首位并 persist（`Prefs.subUrl` 指向首位，不删除其他订阅）；`save()` / `persistMeta(item)` 供 SubFetch 回写元数据。
  - 旧数据没有 `updatedAt` 时：`SubStore.init` 与 `SubFetch.ensureAll` 用已存在的 provider 文件（`mihomo/providers/<id>.yaml`）`lastModified` 回填；没有文件则保持 0（界面显示「从未更新」）。
- `core/SubFetch.kt`：
  - `pull(item)` 下载成功（节点数 > 0）后写 `updatedAt = now`，解析响应头 `subscription-userinfo`（键大小写不敏感、容错空格/缺项/脏值：`upload + download = usedBytes`，`total`，`expire` 为 epoch 秒），缺项置 0，并 `SubStore.persistMeta` 落盘；保留 UA 重试、节点计数、YAML 归一化与原子写文件逻辑。解析逻辑为 `SubFetch.SubUserInfo.parse(header)`。
- 版本 `0.6.0` / `versionCode 89`。

## 跳过行为

- 订阅默认 [Lin-arm](https://github.com/Lin-arm/GKD_subscription)，国内镜像：ghfast / gitmirror / jsdelivr / ghproxy。
- 多源：`GkdSourceStore` 读取 `assets/gkd/sources.json` 元数据与 `assets/gkd/<id>.json` 离线快照（Dear-Ded、664873568、ltt2077，2026-12-22 快照，默认关闭），启用集合持久化在 `wuad-gkd-sources`；`RuleStore.gkdVisible()/activeItems()` 合并所有已启用源，规则 id 带 `<sourceId>:` 前缀，删除/禁用仍走 `gkdDeleted` / `gkdDisabled`。Lin-arm 沿用 `assets/gkd-rules.json` 与在线更新。
- 规则版权归各上游作者及贡献者，各源 license/声明写入 `assets/gkd/sources.json` 与 README；本项目只做离线快照与署名。
- 选择器按正式 GKD **从右往左**，支持关系符、括号、`preKeys`、`matchAnyApp`。
- 默认只开「开屏广告」；其余 10 个官方分类默认关。同一条 20 秒内不连点。
- 选择器异常吞在无障碍线程，避免把 VPN 进程一起打死。
- 不做快照录制、不做选择器 IDE、不做网页 CSS 规则。

## 后台保活与通知栏（0.5.1）

- **唯一通知拥有者**：`vpn/KeepAliveService.kt`，前台服务 `foregroundServiceType="specialUse"`（`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明用途），通知 id 41，渠道 `keepalive`（`IMPORTANCE_LOW`、`setSound(null, null)`、无震动、无角标）。通知 `ongoing` + `onlyAlertOnce` + `showWhen=false` + `FOREGROUND_SERVICE_IMMEDIATE`，小图标 `ic_notify`，点击打开 `MainActivity`。
- **文案**（`KeepAliveLogic.notificationText`，按实际 `WuadVpnService.currentMode()`）：`VPN_FULL` →「VPN 全隧道 · 代理与广告过滤运行中」；`DNS_ONLY` →「DNS 去广告运行中」；暂停 →「防护已暂停 · 点此恢复」；待授权 →「请打开 kdclash 完成授权」；仅 `skipOn` →「GKD 跳过引擎待命中」；其余 →「等待开启防护」。
- **不重复通知**：`WuadVpnService` 的 `startForeground / stopForeground / notify()` 已移除；`NetworkSwitch.reconcile` 在启动/重载 `WuadVpnService` 前 `KeepAliveService.ensure(ctx)`，再用普通 `startService` 启动（同进程已有 FGS 保活）；`desired=OFF` 时停 `WuadVpnService`，再由 `KeepAliveService.sync` 决定是否停止保活（`needed = paused || dnsOn || routeOn || skipOn`）。
- **暂停 / 恢复**：通知 action 走显式 BroadcastReceiver `KeepAliveReceiver`（`exported=false`）。暂停置 `Prefs.guardPaused=true`，`NetSwitchLogic.desired(..., paused=true)` 恒为 `OFF`，停隧道但保留 `dnsOn/routeOn`，保活通知继续存活（`needed` 含 `paused`）。恢复清 `guardPaused` 后按原开关走 `NetworkSwitch.sync`；若后台缺 VPN 授权（`prepare` 返回 Intent），不启动 Activity、不循环，只置 `Prefs.keepAliveAwaitAuth=true` 并更新通知；用户打开 App 后 `MainActivity.onResume` 的 `NetworkSwitch.sync` 会再次拿到 Intent 发起系统授权，`onConsentResult` 清掉待授权标记。用户在 App 里手动打开 DNS/VPN（`setDns(true)` / `setVpn(true)`）自动清 `guardPaused`。
- **触发点**：`WuadApp.onCreate`（建渠道 + 首次按需 sync）、`NetworkSwitch` 每次 `sync/change/onConsentResult` 后的 `reconcile`、`WuadVpnService` 建好/销毁/`onRevoke`、`WuadSkipService.onServiceConnected/onDestroy/onUnbind`、`GkdFragment` 的跳过开关与预置开关、`BootReceiver`（`BOOT_COMPLETED` + `MY_PACKAGE_REPLACED`，`exported=true`）、`KeepAliveService.onTaskRemoved` 用 `AlarmManager.setAndAllowWhileIdle` 约 2 秒后经 `KeepAliveReceiver` 重启（不需要精确闹钟权限）。
- **异常安全**：所有 `startForegroundService/startService` 都包 `try/catch`，Android 12+ 后台限制下失败写 `EventStore`（「保活通知启动失败」「VPN 服务启动失败」等）不崩溃；`START_STICKY`。
- **限制**：FGS 只能降低被回收概率，不能对抗所有 OEM 强杀/省电策略；需用户允许通知、关闭电池优化（不限制后台）、允许自启动并锁定最近任务。系统 `onRevoke` 仍停掉一切并回滚 `routeOn=false`，此时保活通知按 `skipOn/dnsOn` 留在「等待开启防护」或「GKD 跳过引擎待命中」。

## 权限（清单里有的）

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 上游 DNS、更新名单、机场、geo、代理出站 |
| `ACCESS_NETWORK_STATE` | 找底层网卡、探测私人 DNS |
| `FOREGROUND_SERVICE` / `SPECIAL_USE` | VPN 前台服务 |
| `POST_NOTIFICATIONS` | 隧道通知 |
| `QUERY_ALL_PACKAGES` | 按 App 分流 / 忽略；内核读包名 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导里申请耗电白名单 |
| `RECEIVE_BOOT_COMPLETED` | 已声明，**没有接收器**，开机不拉活、不上报 |
| 无障碍 | 跳过引擎读窗口并点击 |

没有剪切板权限，没有定位，没有通讯录，没有统计 SDK。

## 出网清单

| 触发 | 目标 | 默认 |
| --- | --- | --- |
| DNS 解析 | 用户选的上游 | `223.5.5.5` |
| 更新 anti-AD | `https://anti-ad.net/domains.txt` | 手动；或「打开时检查」 |
| 更新 AdRules / Peter Lowe | Hostlists Registry | 订阅开启才拉 |
| 更新 GKD | 用户 URL + 镜像链 | 手动 |
| 内置秋风 / GKD 社区快照 | 随 APK 打包（`assets/awa-ads.txt`、`assets/gkd/*.json`） | 离线，无请求 |
| 更新分流规则 | Loyalsoldier jsDelivr | 对应规则开启且点更新 |
| 更新 geo | MetaCubeX latest | 缺文件或点资源页 |
| 更新机场 | 用户填写的 URL | 手动 |
| 分流海外解析 | `8.8.8.8` / `1.1.1.1` DoH via PROXY | 仅分流开着 |
| 内核 API | `127.0.0.1:19090` | 不出网 |
| 打开应用检查更新 | 上面几类 | **默认关** |

没有 WorkManager、没有 Alarm、没有 Firebase / 友盟。

## 构建与二进制

### 测试工具：本地抓取代理（不打包进 APK）

- `scripts/local-capture-proxy.py`（Python 3 标准库）+ `scripts/local-capture-proxy.ps1`（Windows 启动包装）：同时起订阅 HTTP 服务（默认 8765，任意路径返回单节点 `Local PC Capture` 的 Clash YAML，响应头带 `subscription-userinfo`）与本地捕获代理（默认 8888，支持 `CONNECT` 双向 relay 与普通 HTTP GET/POST 等绝对 URI 转发），请求日志写 `scripts/local-capture-proxy.log`。
- `--mode adb` 走 `adb reverse tcp:8765 tcp:8765` / `tcp:8888`，节点 `server=127.0.0.1`，订阅链接 `http://127.0.0.1:8765/sub.yaml`；`--mode lan` 监听 `0.0.0.0`，节点 `server=电脑局域网 IP`，链接 `http://<lan_ip>:8765/sub.yaml`；`auto` 有已授权 adb 设备用 adb，否则 lan。
- 用于真机/模拟器验证订阅拉取、节点切换、一键测速与流量是否经过代理；Windows 下服务端口不使用 `SO_REUSEADDR` 以便尽快暴露端口占用，局域网模式需放行防火墙入站。仅验证用途，不参与运行时。

- `applicationId`：`app.wuad`
- 版本：`0.6.0` / `versionCode 89`，应用显示名 kdclash
- minSdk 26 / targetSdk 35 / compileSdk 35
- Kotlin + ViewBinding，无 Compose
- `fetch_mihomo.py` 只下载官方 gz，解到 `app/src/main/jniLibs/arm64-v8a/libmihomo.so`
- CMake 编 `libmihomo_exec.so`：exec 官方内核
- 发布 APK 建议走 GitHub Releases，不要把调试机上的 `wuad.xml` 打进仓库

## 已知硬限制（不是 bug）

1. 同域 HTTPS 广告：没有 MITM 就改不了响应体。
2. 微信 `dns.weixin.qq.com` 一类 HTTPDNS：不走 53。
3. 厂商杀后台：侧载 + 无障碍在 ColorOS 上要手动放行；代码只能 `START_STICKY` 和恢复开关，挡不住强杀。
4. 部分开屏是 App 自己倒计时关掉的，日志不会有「点击」。
