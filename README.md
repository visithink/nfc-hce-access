# 手机 NFC 门禁凭证（HCE → 韦根）方案包

面向自有/已获授权的门禁系统：**不改离线控制器，保留旧读头和旧卡，新增 HCE 读头**；手机凭证验签通过后，读头输出绑定原卡号的韦根 34 帧，控制器照原离线白名单判断。

## 已确认的现场信息

| 项目 | 值 |
|---|---|
| 现有卡片 | NXP MIFARE Classic 1K（ISO14443-A，ATQA 0004，SAK 08），1024B / 16 扇区 |
| 扇区状态 | 默认密钥 `FFFFFFFFFFFF`、数据全 0 → **纯 UID 卡** |
| 门禁系统显示卡号 | `4B65BB0E`（UID 十六进制原样，8 位） |
| 控制器 | 通用离线控制器，按韦根 34 位（32 位卡号）设计，26/34 与字节序可配置 |

## 目录结构

```
nfc-hce-access/
├─ README.md
├─ docs/
│  ├─ protocol.md          # APDU 协议、签名算法、用户表、发卡/撤销流程
│  ├─ wiegand.md           # 韦根 34 位格式与 4B65BB0E 的帧/脉冲
│  └─ reader-firmware.md   # 读头硬件选型 + 固件伪代码 + mbedTLS 验签
├─ tools/
│  ├─ wiegand.py           # 韦根 26/34 编码/解码/自测（已运行验证）
│  └─ VerifyHceSig.java    # PC 端 JDK 验证手机自检签名（已运行验证）
├─ screenshots/            # ADB 上机实测截图（独立版、MCT-HCE 二合一自检）
├─ android-hce/            # Android HCE 独立示例工程（Java，纯 Android SDK，无第三方依赖）
├─ mct-hce/                # ★ MCT fork：M1 卡管理 + HCE 门禁凭证二合一（GPLv3，见 mct-hce/README-HCE.md）
   ├─ build.gradle.kts     # AGP 9.3.1；Gradle 9.5.0
   └─ app/src/main/
      ├─ AndroidManifest.xml
      ├─ res/xml/apduservice.xml
      └─ java/com/example/hceaccess/
         ├─ MainActivity.java
         ├─ CredentialStore.java
         ├─ HceProtocol.java
         └─ NfcCredentialService.java
```

## 协议一句话版

- AID：`F057454947414E47`（自定义非支付类）
- `SELECT AID` → `CHALLENGE(nonce16)` → 手机返回 `keyId(8) || counter(4) || sigLen(1) || ECDSA-DER 签名`
- 签名内容：`SHA256("HCE-ACCESS-V1" || nonce || keyId || counter)`，密钥为 AndroidKeyStore 内不可导出的 P-256 私钥
- 读头本地查表验签 → 输出用户绑定的 `cardNo` 韦根 34 帧（`4B65BB0E` → `0 | 0100101101100101 | 1011101100001110 | 0`）

## Android 工程

- 纯 Android SDK（Java）+ 无第三方依赖，minSdk 26 / compileSdk 36 / targetSdk 36；
- AGP 9.3.1 内置 Kotlin 支持，工程只使用 Java 源码（不依赖 Kotlin 编译器，便于离线构建）；
- 首次打开自动在 AndroidKeyStore 生成 EC P-256 密钥，界面显示 `keyId`、公钥（可复制给管理员登记读头用户表）、可修改绑定卡号；
- `apduservice.xml` 设置 `requireDeviceUnlock="true"`，`HceProtocol.handleChallenge` 内再检查一次锁屏状态；
- 界面「签名自检（演示）」：不走 NFC，直接按 HCE 服务同一套 `HceProtocol` 走 `SELECT AID / GET INFO / CHALLENGE` 三条 APDU，并在手机本机用公钥验签；
- 界面「读取实体卡 UID 并绑定」：用现代 `enableReaderMode` 读取 4 字节 UID（不需要任何 M1 扇区密钥），把原卡卡号一键设为手机凭证绑定卡号。思路参考 MifareClassicTool 的读卡流程，但没有复制其 GPL 代码。

构建命令（本机环境）：

```powershell
$env:JAVA_HOME = "D:\softwaresystem\language\java\jdk-21.0.11"   # 需要完整 JDK（含 jlink），GraalVM jdk 的 jlink 在本机失败
& "C:\Users\Lenovo\.gradle\wrapper\dists\gradle-9.5.0-all\aca6g93cdtcf0oapcfka748qh\gradle-9.5.0\bin\gradle.bat" `
  -p "nfc-hce-access\android-hce" assembleDebug --offline --no-daemon
```

产物：`android-hce/app/build/outputs/apk/debug/app-debug.apk`。

## 已上机验证（ADB，Sony SO-51C / Android 13 / SDK 33）

| 验证项 | 结果 |
|---|---|
| `adb install -r app-debug.apk` | Success |
| `am start -n com.example.hceaccess/.MainActivity` | 正常打开，`keyId=37FEC105EA79E2FD`（本机密钥，换设备会变） |
| `dumpsys nfc` | `NfcCredentialService` 已注册，AID `F057454947414E47`（category: other）为默认 ApduService |
| App 内 APDU 自检 | `SELECT AID -> 9000 [OK]`；`GET INFO -> 0137FEC105EA79E2FD000000019000 [OK]`；`CHALLENGE -> len=85, keyId=37FEC105EA79E2FD, counter=2, sigLen=70 [验签 OK]` |
| PC 端 JDK 复验 | `VerifyHceSig`：`keyId matches pubKey: true`、`signature valid: true` |

> 未验证项：真实 NFC 读头/手机贴近刷卡的射频链路（需要 PN532/读头硬件或第二台 NFC 设备）；Web 端/管理员 BLE 同步未实现。

## MifareClassicTool（MCT）fork：二合一管理端

- 用户确认接受 GPLv3 后，已把 MCT master 复制为 `mct-hce/` 并完成 HCE 模块整合：应用 ID `com.visithink.mcthce`、版本 `4.3.1-hce-8`，主菜单新增「HCE 门禁凭证」入口。
- 首页 UI 已卡片化：顶部绿色渐变 HCE 主入口 + 「M1 卡工具」2 列 6 张圆角卡片（绿色线性图标、标题、副说明，深浅色适配）；原主页面的读标签/写标签/转储编辑/密钥/工具/帮助入口与逻辑全部保留并逐一点击验证。
- 凭证页已升级为**多卡片管理**：可添加多张门禁卡片（手动输入/粘贴卡号或贴实体卡 UID 添加），每张卡片有独立 AndroidKeyStore 密钥/keyId/计数器；HCE 使用当前选中卡片应答，旧单卡数据自动迁移为「默认门禁卡」。
- 4.3.1-hce-3 完成添加门禁卡片 UI 与交互重构：顶部渐变「当前使用」卡片、列表整卡点击切换当前、卡片右上角「⋮」归拢复制公钥/编辑/删除；「＋ 添加门禁卡」弹窗内以「贴近实体门禁卡读取」为主操作，辅以手动输入与剪贴板粘贴；添加后自动设为当前，重复卡号自动切换并提示；适配浅/深色主题。
- 修改清单、GPLv3 声明、构建命令与上机验证见 [`mct-hce/README-HCE.md`](mct-hce/README-HCE.md)。
- 上机（Sony SO-51C）：安装成功；`dumpsys nfc` 已注册 `com.visithink.mcthce/...NfcCredentialService`（AID `F057454947414E47`）；hce-3 验证了新增弹窗（非法 UID 校验、贴卡等待态、手动添加测试卡 `A123B4CD` 自动设当前）、点击卡片切换当前、`⋮` 菜单、编辑/删除、重复卡号 `4B65BB0E` 自动切换当前、浅/深色主题，测试卡已清理；hce-4 验证了首页卡片化 UI（深浅色）与 7 个入口点击跳转（HCE/读标签/写标签/转储文件/密钥文件/工具菜单/帮助）；实卡读卡在 hce-2 已实测读到 UID `4B65BB0E`。当前手机凭证（2026-12-29 15:24，hce-5 覆盖安装后）：仅 1 张卡「ORIG-4B65BB0E / 4B65BB0E / keyId 0EA20751CFF47FE4」为当前使用，自检 `ALL PASS`（counter 2）。
- 4.3.1-hce-5 新增 HCE 读头联调日志：`NfcCredentialService` 记录每次 `READER_RX`/`READER_TX` 原始 APDU 和 `READER_OFF`，`HceProtocol` 记录 `SELECT_AID`/`GET_INFO`/`CHALLENGE_OK`（nonce、keyId、counter、sigLen、sig、activeCard）及拒绝原因（锁屏 6982、长度错误、AID 不匹配、不支持指令、异常）；同时输出 logcat tag `HceReader` 并持久化到 `files/hce_reader.log`（循环保留最近约 128 KB，可用 `adb shell run-as com.visithink.mcthce cat files/hce_reader.log` 导出）。读头固件侧的日志埋点、示例代码和联调对照表见 `docs/reader-firmware.md` 第 8 节。
- 4.3.1-hce-6 完全取消原版 MCT 每次启动/版本变化时弹出的「MIFARE Classic Tool 更新啦！/ 捐赠」对话框：移除 `MainMenu` 的 `DonateDialog` 启动节点、`createDonateDialog()`、相关状态保存与 `res/layout/dialog_donate.xml`，启动链直接进入主界面。真机覆盖安装 76 后连续启动两次均无弹窗，首页正常显示，HCE 卡片数据保留。
- 4.3.1-hce-7 三项优化：① API 23 兼容：HCE 依赖 AndroidKeyStore EC 密钥，Android 6.0 以下隐藏/拦截 HCE 入口并提示，`NfcCredentialService` 直接返回 `6F00`，M1 卡工具仍可用（minSdk 保持 19）；② keyId 缓存 + 异步日志：每张卡 keyId 持久化缓存（`c_<id>_keyid`），老数据首次打开自动回填，刷卡不再重复加载证书；`hce_reader.log` 改为单线程有界队列异步落盘，不阻塞 NFC 应答；③ 读头登记包导出 + App 内诊断页：卡片「⋮」新增「导出读头登记包」（单用户表 JSON，可复制/保存为 `hce_exports/HCE读头登记-<卡号>.json` 并分享），凭证页新增「诊断日志 / 读头联调」进入诊断页，可查看当前凭证/计数器、查看/复制/分享/清空日志。真机（Android 13）已验证：keyId 缓存回填、自检 `ALL PASS` 且异步日志落盘 6 行、导出 JSON 字段与公钥核对一致、诊断页显示/复制/分享/清空正常；Android 6.0 以下兼容分支仅静态检查，未在旧系统实机验证。
- 4.3.1-hce-8 新增只读 NDEF Type 4 Tag（与门禁自定义 AID 共存）：`apduservice_hce.xml` 增加 `D2760000850101`（CC 文件 `E103`，NDEF 文件 `E104`），`NdefEmulator` 实现 `SELECT AID → SELECT CC/READ BINARY → SELECT NDEF/READ BINARY` 只读流程，写入请求返回 `6982`；NDEF Text 记录内容为当前激活卡片的「卡名 / 卡号 / keyId」，不含私钥或签名。iPhone/普通支持 NDEF 的 NFC 读卡器现在可读取该文本，但 M1 门禁读头仍无法识别（Android HCE 不能模拟 M1 UID/Crypto1）。真机（Sony SO-51C / Android 14，versionCode 78）验证：`dumpsys nfc` 已注册 `D2760000850101` 并进入 AID 路由表；App 内自检 `ALL PASS`，新增 `NDEF -> len=78, cardNo=OK [OK]`；未在真实 iPhone 上实测 NDEF 读取。
- 2026-12-29 实体复制卡实测：读得 UID `DEE379A0`、0 块 `DEE379A0E4080400038DE4425714DC1D`，1～15 扇区全 0/默认密钥；用「克隆 UID」写 0 块（目标 `4B65BB0E9B080400475955D141103607`）后复读 UID 仍 `DEE379A0`，NFC 底层日志 `NxpHal: Mifare Error in payload response`，说明该卡 0 块只读/不可改写（非 Gen2 魔术卡），无法靠写卡变成 `4B65BB0E`。改用手机 HCE 方案，读头登记信息见主目录 `HCE读头登记-4B65BB0E.txt`。
- 原 MCT 评估结论保留如下（已因用户明确选择二合一而转为 fork 实施）：

## 现场还要做的两件事

1. **用户表登记**：手机 App 复制公钥 → 管理员通过 BLE 把 `{keyId, pubKey, cardNo=4B65BB0E, validUntil}` 写入读头；
2. **确认韦根格式**：若控制器不是 34 位/大端，用逻辑分析仪抓原读头刷 `4B65BB0E` 的波形，数脉冲（26/34）并对照 `docs/wiegand.md` 调整读头配置项。

## 后续可选扩展

- 管理员 App（BLE 同步用户表、发卡/撤销）；
- 手机 App 二维码公钥展示、Key Attestation 校验；
- 读头用户表签名（由管理端私钥签名，读头只认合法表）；
- 旧实体卡最终退役，新用户直接发手机凭证。