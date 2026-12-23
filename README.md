# kdclash（原「无广告」）

Android 侧载：一份 `VpnService` 在 **DNS 去广告** 与 **mihomo 全隧道代理** 之间互斥接管，另加 **GKD 开屏跳过**。

当前版本 **0.6.0**（`versionCode` 89）。应用显示名 **kdclash**，`applicationId` 仍为 `app.wuad`（老用户可直接覆盖安装）。仅 **arm64-v8a**。

公开时只发本目录 `wuad-android/`，源码对照见 [docs/SOURCE.md](docs/SOURCE.md)。

> **Fork 改动（lzhtt23/wuad）**
> - **0.5.0 互斥接管**：VPN 开着时由 mihomo 全隧道接管（独立 `WuadDnsServer` 不启动，广告由 `wuad-dns-ads` rule-provider 在分流前 `REJECT`，**即使 DNS 开关关着也照常生效**）；VPN 关掉而 DNS 开关还开着时自动转回 DNS-only 接管；两者都关才停止服务。VPN 全隧道下 mihomo 使用自带 DNS（fake-ip + 国内直连解析 + 海外 DoH 走 PROXY），不再依赖 `127.0.0.1:1053`。
> - **内置秋风广告规则**：[TG-Twilight/AWAvenue-Ads-Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule) `main`（GPL-3.0，2026-12-02 快照，commit `b70d71b6`）随应用打包，DNS-only 与 VPN 全隧道共用同一份拦截集合。
> - **GKD 内置社区规则**：在 Lin-arm 默认源之外，离线内置 Dear-Ded（清净）、664873568、ltt2077（聚合）三个近期活跃社区源，默认关闭、可在 GKD 页一键启用；保留 Lin-arm 在线更新。
> - 界面按 FlClash 的信息架构与视觉语言重做（暖深色 + 橙色强调、大圆角卡片、悬浮 Dock、动态取色与日夜主题）。
> - **0.5.1 后台保活通知**：单一常驻通知（id 41，`KeepAliveService`，渠道 `keepalive`）显示当前接管状态（VPN 全隧道 / DNS 去广告 / 防护已暂停 / GKD 待命 / 等待开启），带「暂停防护 / 恢复防护」操作按钮；通知栏暂停会停掉网络接管但保留原开关，恢复时若后台缺 VPN 授权会提示打开 App 完成授权；开机与划掉任务后自动恢复保活。
> - 本地构建前先执行 `python fetch_mihomo.py` 放入 `libmihomo.so`（该二进制按原 `.gitignore` 不提交）。

---

## 背景：为什么做这个

作者原先同时用三款软件：

| 原来用的 | 解决什么 | 占不占 VPN |
| --- | --- | --- |
| AdGuard | DNS 保护，拦广告域名 | 占 |
| FLClash | mihomo 分流 / 机场节点 | 占 |
| GKD | 无障碍点开屏「跳过」 | 不占，但常和前两个一起开 |

Android **全局只能有一个 `VpnService`**。AdGuard 和 FLClash 开一个，另一个必挂。想去广告又想分流，只能反复开关，或者忍痛二选一。GKD 本身不抢 VPN，但侧载环境（尤其 ColorOS）还要单独放行无障碍、耗电、自启动，三套 App 各设一遍。

所以目标很窄，不是再造一个「更大的 AdGuard / Clash / GKD」：

1. **一个坑活三件事**：DNS 去广告、可选分流、开屏跳过，共用一份隧道。
2. **只做日常路径**：对照三家用户天天用的那截，不抄完整产品树。
3. **不做 HTTPS 中间人**：不装用户证书、不解密 HTTPS。同域页内广告（常见于微信公众号）明确拦不到。
4. **规则跟订阅走**：名单用 anti-AD / AdRules / GKD 订阅，分流用官方 mihomo + geo。
5. **侧载能活**：ColorOS / 国产 ROM 上把无障碍、电池、锁定任务写进引导，进程被杀后尽量恢复开关。
6. **不上传使用数据**：没有统计 SDK，更新只在你点（或你自己打开「启动时检查」）。


---

## GitHub 仓库填写（可直接复制）

**About / 简介（≤350 字）：**

```
Android 只能挂一个 VPN。把 AdGuard DNS 保护、FLClash 分流、GKD 开屏跳过合成一份侧载应用，解决三套软件互踢。不做 HTTPS 中间人。仅 arm64。
```




**Release 正文模板：**

Android 只能挂一个 VPN。作者原先同时用 AdGuard DNS、FLClash、GKD，前两个互踢，所以合成这一份侧载应用。

0.6.0 已实现：
- 代理页对齐 FlClash：`MihomoApi.proxyGroups()` 提供 GLOBAL / 节点选择 / 自动选择三组（真实节点、当前选中、history 延迟；内核未运行时用本地订阅目录合成）；`selectInGroup()` 跨组选择并持久化；`groupDelay()` 分组测速（AUTO 失败回退 PROXY）
- 节点自愈与无订阅 DNS 回退：启动和运行中刷新订阅后，若 `Prefs.node` 为空白/`DIRECT`/`REJECT`/分组壳/失效节点，自动选中第一个真实节点（保留有效节点与 `AUTO` 分组选择）；没有任何订阅/真实节点时 mihomo 默认 `nameserver` 改为直连 `223.5.5.5` / `119.29.29.29`，不再走会直连超时的 `#PROXY` DoH
- 配置页对齐 FlClash：`SubItem` 新增 `updatedAt / expireAt / usedBytes / totalBytes`，拉取订阅时解析响应头 `subscription-userinfo`（已用/总量/到期）并持久化；`SubStore.setPrimary(id)` 把订阅设为主配置并置顶
- 单一常驻通知 + 前台保活（VPN 全隧道 / DNS 去广告 / GKD 待命三种状态，通知栏暂停与恢复，开机恢复）
- DNS-only 与 VPN 全隧道互斥接管：VPN 关掉 DNS 自动接手，VPN 开启时 DNS-only 暂停
- VPN 全隧道自带 DNS 与广告规则：mihomo fake-ip + 国内直连解析 + 海外 DoH 走 PROXY，`wuad-dns-ads` 规则集始终挂载
- 内置秋风广告规则（AWAvenue-Ads-Rule，GPL-3.0）与三个 GKD 社区规则离线快照
- DNS 去广告（anti-AD 默认；AdRules / 自定义可加；Peter Lowe 预置默认关；上游默认 223.5.5.5）
- 可选 mihomo 分流（官方内核 v1.19.33，订阅 / 节点 / 规则 / 按 App）
- 隧道 IPv6 默认关，避免 gvisor 直连 IPv6 失败拖慢国内 App
- GKD 11 个官方分类，默认只开「开屏广告」
- 应用显示名 kdclash，Material 3 日夜主题，Android 12+ 动态取色
- 首页 KPI、日志、侧载引导；不做 HTTPS 中间人，无统计上报

安装：侧载 APK → 按引导开无障碍、电池白名单、锁定最近任务。
关掉系统「私人 DNS」，否则 53 端口劫持失效。
```


底栏四页：**首页 / 网络 / GKD / 设置**；DNS 与 VPN 合并进「网络」面板（内部胶囊分段：概览 / DNS / 代理 / 配置 / 工具）。首页模式卡明确显示「DNS 接管中 / VPN 接管中 / 未开启」。跳过只吃无障碍，VPN 挂不挂都能点。

### 首页

- 总开关：开隧道；进程被杀后回到前台会按「想开着」恢复
- 分流卡片：开关 + 当前节点；关着时不占节点行，点进节点列表
- 今日数字：DNS 拦截 / 连接 / 点击，点进去就是对应日志
- 入口：日志、应用策略、设置、侧载引导
- 页脚只保留「无广告」和版本号

### DNS（对照 AdGuard DNS 保护）

- DNS-only 模式下本机 `127.0.0.1:1053` UDP+TCP，广告域回 `0.0.0.0` / `::`
- 多订阅合并去重：anti-AD 默认开；AdRules、Peter Lowe 预置（后者默认关）；**秋风 AWAvenue-Ads-Rule 无条件内置**（随预置开关）
- 可再加自定义订阅；自定义拦截 / 放行（放行优先）
- 上游：明文 / DoH / DoT，默认 `223.5.5.5`，可加阿里 DoH、Cloudflare
- 按 App 关闭 DNS 过滤
- 私人 DNS 冲突提示

### 分流（对照 FLClash）

- 官方 MetaCubeX mihomo **v1.19.33**，gvisor TUN，fake-ip
- VPN 全隧道自带 DNS：默认 `nameserver` 为 `https://8.8.8.8/dns-query#PROXY`、`https://1.1.1.1/dns-query#PROXY`；`nameserver-policy` 中 `geosite:cn,private`（无 geosite 时 `+.cn`）直连 `223.5.5.5` / `119.29.29.29`；`default-nameserver` 与 `proxy-server-nameserver` 用纯 IP，不环回
- 生效中的 DNS 拦截域名（预置 + 秋风 + 自定义拦截，已按放行 / 删除优先级过滤）导出为 `wuad-dns-ads` rule-provider，`RULE-SET` 在分流前 `REJECT`，不依赖 `dnsOn`
- **隧道 IPv6 默认关**（`ipv6: false`，不声明 `::/0`）
- 多份机场订阅，App 侧下载（不走内核 http-provider）
- 节点列表（分流关着也显示）、延迟测速、AUTO
- 规则 / 全局 / 直连；GEOSITE / GEOIP / 自定义规则（可把域名设为 DIRECT）
- 按 App：直连、代理、不进隧道（排除走系统 `addDisallowedApplication`）
- geo 四件套（geoip / geosite / ASN）；Loyalsoldier 规则集可选
- 没填机场时 PROXY 退化直连，`REJECT` / `DIRECT` 仍有效
- 嗅探 HTTP/TLS/QUIC 已开；纠 fake-ip 的 `override-destination` 默认关

### GKD（对照开屏跳过）

- json5 订阅，官方选择器从右往左匹配
- 默认 [Lin-arm](https://github.com/Lin-arm/GKD_subscription)，国内镜像回退，在线更新行为保留
- 额外内置三个离线社区源（默认关闭，GKD 页可单独启用，规则 id 带源前缀互不冲突）：
  - [Dear-Ded/gkd-subscription](https://github.com/Dear-Ded/gkd-subscription)「清净」— 快照 2026-12-22，`main` commit `c844b546`，8076 条
  - [664873568/gkd-subscription](https://github.com/664873568/gkd-subscription) — 快照 2026-12-22，`main` commit `75f130f4`，2274 条
  - [ltt2077/gkd-merged](https://github.com/ltt2077/gkd-merged)（多源聚合）— 快照 2026-12-22，`main` commit `7e1bcb99`，7667 条
- 11 个官方分类开关，默认只开「开屏广告」：青少年模式、更新提示、评价提示、通知提示、权限提示、局部广告、全屏广告、分段广告、功能类、其他
- 按 App 忽略；同条 20 秒不连点
- 点击进日志，和首页 KPI 同一口径

### 日志 / 应用 / 设置

- 日志三栏：DNS、连接、点击；系统事件另记
- 应用列表：DNS / 分流 / GKD 分别开关
- 打开应用时检查更新（**默认关**）
- ColorOS 引导：限制设置无障碍、耗电 / 自启动、锁定最近任务
- 前台服务保活：`START_STICKY`、划掉任务不立刻拆隧道

### 后台保活与通知栏

- 唯一常驻通知由 `KeepAliveService`（前台服务 `specialUse`，通知 id 41，渠道 `keepalive`，`IMPORTANCE_LOW`、无声无震动无角标）持有；`WuadVpnService` 不再自己弹通知，所以任意时刻只有一条通知。
- 文案随实际状态变化：`VPN 全隧道 · 代理与广告过滤运行中` / `DNS 去广告运行中` / `防护已暂停 · 点此恢复` / `GKD 跳过引擎待命中` / `等待开启防护`；从通知恢复却缺 VPN 授权时显示「请打开 kdclash 完成授权」。
- 通知按钮：「暂停防护」置 `guardPaused=true`，状态机目标变 OFF（停隧道，保留 `dnsOn/routeOn` 原值），保活通知继续存活；「恢复防护」清暂停并按原开关恢复。恢复时若需要系统 VPN 授权而当前在后台，只保存「待授权」标记并更新通知，不崩溃不循环；打开 kdclash 后由 `MainActivity.onResume` 的 `NetworkSwitch.sync` 发起授权。
- 应用内手动打开 DNS 或 VPN 会自动清掉暂停态。仅开 GKD（DNS/VPN 都关、跳过开）时也有「GKD 跳过引擎待命中」的前台保活。
- 保活触发点：`WuadApp.onCreate`、`NetworkSwitch` 每次协调、`BootReceiver`（开机 / 应用更新）、`WuadSkipService` 连接/销毁/解绑、GKD 页跳过开关与预置开关、任务被划掉后约 2 秒的 `AlarmManager` 重启。
- **限制**：没有任何前台服务能对抗所有 OEM 的强杀/省电策略。要稳定保活请允许 kdclash 通知、把 kdclash 加入电池优化白名单（不限制后台）、允许自启动/后台运行，并在最近任务里锁定。

三家逐项对标见 [docs/COVERAGE.md](docs/COVERAGE.md)。

---

## 明确做不到

- **HTTPS 中间人 / 证书植入。** 同域 HTTPS 里的广告（常见于微信公众号）DNS 拦不住。
- App 自建 HTTPDNS、DoH 直连，不走 53 端口。
- 系统「私人 DNS」开着时，本机劫持 53 失效。
- 完整 AdGuard 过滤语法、元素隐藏、钓鱼库、家长控制。
- 完整 FLClash：多配置、覆写/脚本、Web 面板、x86、连接实时表。
- 完整 GKD：快照审查、选择器调试台、网页规则、任意在线多订阅管理（内置社区源仅离线快照 + 开关）。
- 直连失败再自动改走海外。
- 统计上报、崩溃上报。没有账号，没有自家服务器。

---

## 隐私

出网只有：

1. 你点的规则 / GKD / 机场 / geo 更新
2. 设置里「打开应用时检查更新」（**默认关**）
3. DNS 上游解析
4. 分流开着时走你选的节点

内核 API、连接轮询走 `127.0.0.1`。日志和名单在本机。没有定时任务往外传使用数据。

---

## 安装

1. 从 [Releases](../../releases) 下 APK，侧载。
2. 打开引导：无障碍（ColorOS 在「限制设置」）、耗电/自启动、最近任务锁定。
3. 允许 kdclash 通知（Android 13+ 会弹通知权限），关闭电池优化，并在国产 ROM 里允许自启动/后台运行。
4. 关掉系统私人 DNS。
5. 首页打开总开关。需要节点再填机场订阅。

最低 Android 8（API 26），目标 API 35。只编了 arm64。

---

## 编译

需要 JDK 17、Android SDK 35、NDK 26.3、CMake 3.22。

```text
python fetch_mihomo.py          # 拉官方 mihomo-android-arm64 v1.19.33 → jniLibs
./gradlew :app:assembleDebug    # 或 Windows 下 gradle.bat
./gradlew :app:testDebugUnitTest
```

刷新内置规则快照（需要 `pip install json5`）：

```text
python scripts/fetch_awa_ads.py        # 秋风广告规则 + GPL-3.0 许可证 → assets/awa-ads.txt
python scripts/export_gkd_sources.py   # 三个 GKD 社区源 → assets/gkd/*.json + sources.json
```

Windows 构建环境：`JAVA_HOME=D:\ttsbuild\jdk17`、`ANDROID_HOME=D:\ttsbuild\android-sdk`、`GRADLE_USER_HOME=D:\ttsbuild\gradle-home-wuad`（该目录 `init.d` 为空；`D:\ttsbuild\gradle-home` 的 `mirrors.gradle` 与本项目 `FAIL_ON_PROJECT_REPOS` 冲突）。

## 本地测试抓取代理（验证用）

不想用真实机场时，可在电脑上运行一个本地捕获代理 + 测试订阅链接，验证 kdclash 的订阅拉取、节点切换、一键测速和「VPN 流量是否真的经过代理」。只需要 Python 3 标准库。

**启动**

```powershell
.\scripts\local-capture-proxy.ps1                  # 自动：adb 有已连设备则用 adb reverse，否则局域网
.\scripts\local-capture-proxy.ps1 -Mode adb        # USB：adb reverse tcp:8765 / tcp:8888
.\scripts\local-capture-proxy.ps1 -Mode lan        # 同一 Wi-Fi；可加 -LanIp 192.168.x.x
# 或直接：python scripts/local-capture-proxy.py --mode adb|lan --sub-port 8765 --proxy-port 8888
```

**订阅链接**

- adb 模式（USB 调试已授权，脚本自动执行 `adb reverse tcp:8765 tcp:8765` 与 `tcp:8888`）：`http://127.0.0.1:8765/sub.yaml`
- 局域网模式（手机与电脑同一 Wi-Fi，`--lan-ip` 或自动探测电脑局域网 IP）：`http://<电脑局域网IP>:8765/sub.yaml`
- 订阅响应带 `subscription-userinfo`（已用/总量/到期），kdclash「配置」卡片会显示流量与到期信息；YAML 内只有一个 HTTP 代理节点 `Local PC Capture`（server 分别为 `127.0.0.1` 或电脑局域网 IP，端口 8888）。

**使用步骤**

1. 启动脚本并保持窗口运行；kdclash「配置 → +」粘贴上面的订阅链接（添加后会自动拉取节点并重载）。
2. 打开「VPN 全隧道」。
3. 在「代理」页选择节点 `[订阅名] Local PC Capture`（若默认选中 `AUTO`，点该节点或点分组里的节点即可）。
4. 手机上的请求会记入捕获日志 `scripts/local-capture-proxy.log`（可用 `--log` 覆盖）：`HH:MM:SS PROXY CONNECT host:port`（HTTPS 隧道）或 `HH:MM:SS PROXY GET http://...`（普通 HTTP），错误为 `PROXY ERR ...`。也可直接点击「一键测速」观察延迟。
5. 验证完在 kdclash 里删除测试订阅即可。

**说明与注意**

- adb 模式要求电脑能找到 `adb`（`--adb`、环境变量 `ADB`、PATH 或常见 SDK 路径）；显式 `-Mode adb` 找不到设备/失败会报错退出，自动模式则回退局域网。
- 局域网模式会绑定 `0.0.0.0`，Windows 防火墙可能弹窗，需要允许 Python 的专用网络入站（TCP 8765、8888）；手机和电脑必须在同一 Wi-Fi，AP 隔离会连不上。
- 这是本机抓包/验证用的测试代理（可看到经过它的明文请求行与 CONNECT 目标），只用于你拥有或信任的网络环境。`scripts/local-capture-proxy.log` 为运行日志，不要提交进仓库。


---

## 致谢

日常能力对照这三家

- [AdGuard](https://adguard.com/) — DNS 保护思路
- [FLClash](https://github.com/chen08209/FlClash) / [mihomo](https://github.com/MetaCubeX/mihomo) — 内核与订阅习惯
- [GKD](https://github.com/gkd-kit/gkd) — 选择器与订阅格式

规则与名单（版权归各原作者及贡献者，本项目仅做署名聚合/离线快照，不重新授权）：

- [anti-AD](https://github.com/privacy-protection-tools/anti-AD)
- [AdGuard Hostlists Registry](https://github.com/AdguardTeam/HostlistsRegistry)（AdRules DNS、Peter Lowe）
- [TG-Twilight/AWAvenue-Ads-Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)（秋风广告规则，GPL-3.0；许可证原文见 `app/src/main/assets/licenses/AWAvenue-Ads-Rule.LICENSE`）
- [Lin-arm/GKD_subscription](https://github.com/Lin-arm/GKD_subscription)
- [Dear-Ded/gkd-subscription](https://github.com/Dear-Ded/gkd-subscription)、[664873568/gkd-subscription](https://github.com/664873568/gkd-subscription)、[ltt2077/gkd-merged](https://github.com/ltt2077/gkd-merged)
- [Loyalsoldier/clash-rules](https://github.com/Loyalsoldier/clash-rules)
- [MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat)

mihomo 是 GPL-3.0。仓库若公开发布，许可证需要和它兼容（通常整仓也用 GPL-3.0）。名单、订阅各走各自许可证。

---

## 文档

| 文件 | 内容 |
| --- | --- |
| [docs/TECH.md](docs/TECH.md) | 架构、模块、出网、权限 |
| [docs/COVERAGE.md](docs/COVERAGE.md) | 相对 AdGuard / FLClash / GKD 的功能覆盖 |
| [docs/KDCLASH.md](docs/KDCLASH.md) | 0.5 改造约定（状态机、GKD 多源、秋风规则、界面） |
| [docs/SOURCE.md](docs/SOURCE.md) | 公开源码文件清单、不要提交的路径 |
