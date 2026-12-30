# MCT-HCE：M1 卡管理 + HCE 门禁凭证（二合一）

本项目是 [MifareClassicTool (MCT)](https://github.com/ikarus23/MifareClassicTool) master 的 fork，遵循 **GNU GPL v3**（见 `LICENSE.txt`）。在保留 MCT 原有 M1 卡读/写/转储编辑/密钥字典等功能的基础上，新增「HCE 门禁凭证」模块：手机模拟绑定的门禁卡号，供新 HCE 读头验签后输出韦根帧。

## 相对上游的修改（GPLv3 修改声明）

| 项 | 修改 |
|---|---|
| 应用标识 | `applicationId` 改为 `com.visithink.mcthce`（可与原版 MCT 共存，避免签名冲突）；`versionCode 78`，`versionName 4.3.1-hce-8` |
| 构建 | AGP `9.2.0 → 9.3.1`，使用本机 Gradle 9.5.0 构建；`gradle.properties` 增加 `android.overridePathCheck=true` 以支持中文路径 |
| 新源码包 | `app/src/main/java/de/syss/MifareClassicTool/hce/`：`HceProtocol.java`（APDU 协议）、`CredentialStore.java`（多卡片存储；每卡独立 AndroidKeyStore P-256 密钥/keyId/计数器）、`NfcCredentialService.java`（HostApduService）、`HceCredentialActivity.java`（多卡片凭证界面） |
| 入口 | 首页 `activity_main_menu.xml` 改为卡片式布局：顶部绿色渐变 HCE 主入口 + 「M1 卡工具」2 列卡片（沿用原 `buttonMain*` id 与 `MainMenu` 点击方法）；`MainMenu.java` 新增 `onShowHce(View)` |
| Manifest | 注册 `.hce.HceCredentialActivity` 与 `.hce.NfcCredentialService`（`BIND_NFC_SERVICE` 权限、`HOST_APDU_SERVICE` intent-filter） |
| 资源 | 新增 `res/xml/apduservice_hce.xml`（AID `F057454947414E47`，`requireDeviceUnlock="true"`，category `other`）；`values/strings.xml` 与 `values-zh/strings.xml` 追加 HCE/首页文案；新增 `values/hce_colors.xml`、`values-night/hce_colors.xml` 浅/深色主题配色；新增首页卡片背景/线性图标：`bg_home_hero.xml`、`bg_home_card.xml`（及 `drawable-v21` ripple 版）、`bg_home_icon_badge.xml`、`bg_home_pill.xml`、`ic_home_nfc/read/write/dump/keys/tools/help.xml` |
| 协议 | 与 `../android-hce` 独立版一致，详见 `../docs/protocol.md` |

未改动 MCT 原有读/写/编辑/密钥字典逻辑；`HceCredentialActivity` 继承 `AppCompatActivity`（不继承会自动启用 NFC 前台分派的 `BasicActivity`）。

## 构建（本机环境）

```powershell
$env:JAVA_HOME = "D:\softwaresystem\language\java\jdk-21.0.11"
& "C:\Users\Lenovo\.gradle\wrapper\dists\gradle-9.5.0-all\aca6g93cdtcf0oapcfka748qh\gradle-9.5.0\bin\gradle.bat" `
  -p "nfc-hce-access\mct-hce" assembleDebug --no-daemon
```

首次构建需要联网解析 androidx 依赖（appcompat 1.6.1 等）；产物 `app/build/outputs/apk/debug/app-debug.apk`。

## 使用（多卡片 / 首页卡片化 4.3.1-hce-5）

1. 安装后打开 MCT，首页顶部绿色卡片「HCE 门禁凭证」点击即可进入（下方「M1 卡工具」提供读标签/写标签/转储编辑/密钥文件/工具/帮助六个入口，原功能不变）；
2. 顶部渐变卡片显示「当前使用」卡片的名称/卡号/keyId/counter，可一键「复制公钥」；
3. 「我的门禁卡」列表：**点击某张卡片即设为当前使用**；卡片右上角「⋮」菜单提供「设为当前使用 / 复制公钥（登记读头） / 编辑名称·卡号 / 删除卡片」，卡片不再堆叠四个按钮；
4. 点「＋ 添加门禁卡」打开添加弹窗：**优先贴卡**——点「贴近实体门禁卡读取」后把实体卡贴手机背面，自动识别 UID 并添加（NFC 未开启会提示去设置开启）；也可手动输入 8 位十六进制 UID，或点「粘贴」从剪贴板自动提取 8 位 UID（支持 `4B65BB0E`、`4B:65:BB:0E`、`4B 65 BB 0E` 等写法）；名称选填，留空自动命名为「门禁卡 N」；
5. 新卡添加成功后**自动设为当前使用**；若卡号已存在，不再报错，直接切换为当前并提示；
6. 每张卡片有独立设备密钥，需登记到读头：在卡片「⋮」菜单或顶部「复制公钥」复制 65 字节公钥写入读头用户表（读头按 keyId 查表输出对应卡号）；HCE 始终使用「当前使用」的卡片应答；
7. 「编辑」可改名称/卡号（校验格式与重复），「删除」会同时从 AndroidKeyStore 删除该卡片私钥；旧版单卡数据升级后自动迁移为「默认门禁卡」，原密钥与 keyId 不变；
8. 底部「签名与 APDU 自检（当前卡片）」：不走 NFC，直接按 HCE 服务同一套 `HceProtocol` 走 `SELECT AID / GET INFO / CHALLENGE` 并本机验签。

## 上机验证（ADB，Sony SO-51C / Android 13）

| 验证项 | 结果 |
|---|---|
| 构建 | `BUILD SUCCESSFUL`（Gradle 9.5.0 + AGP 9.3.1，`4.3.1-hce-8`） |
| 安装 | `adb install -r` Success；旧独立版 `com.example.hceaccess` 已卸载避免同 AID 冲突 |
| `dumpsys nfc` | `com.visithink.mcthce/...NfcCredentialService` 已注册，AID `F057454947414E47` |
| 首页 UI（hce-4） | 顶部绿色渐变「HCE 门禁凭证」主入口 + 「M1 卡工具」2 列 6 张卡片（绿色线性图标 badge、标题、副说明），底部居中版本文案；深色/浅色主题截图正常（`screenshots/mct_home_v4_dark.png`、`mct_home_v4_light.png`） |
| 首页入口验证 | 依次点击验证：HCE 主卡片 → `HceCredentialActivity`；读标签 → `KeyMapCreator`；写标签 → `WriteTag`；分析转储 → `FileChooser`；密钥文件 → `FileChooser`；工具 → 弹出「可用的工具」上下文菜单；帮助信息 → `HelpAndInfo`；全部无崩溃（`mct_home_v4_tools.png`） |
| 主菜单版本 | 首页底部显示 `App 版本: 4.3.1-hce-8`；首页重启后 HCE 页正常显示当前卡片 |
| hce-6 取消捐赠弹窗 | 从 `MainMenu` 启动链彻底移除 `DonateDialog` 节点、`createDonateDialog()`、`mDonateDialogWasShown` 状态保存及 `res/layout/dialog_donate.xml`；覆盖安装 versionCode 76（版本号变化，原会触发弹窗）后连续启动两次均直接进入首页，无任何捐赠/更新弹窗，HCE 卡片数据保留。 |
| hce-8 只读 NDEF | `apduservice_hce.xml` 增加 NDEF Type 4 Tag AID `D2760000850101`；新增 `NdefEmulator` 处理 NDEF 会话（CC `E103`、NDEF `E104`、只读、写入返回 `6982`），供 `NfcCredentialService` 在自定义门禁 AID 之前分流；NDEF Text 记录内容为当前卡「卡名 / 卡号 / keyId」。凭证页提示文案同步注明。Android 14（versionCode 78）验证：`dumpsys nfc` 注册的 AID 列表与路由表包含 `D2760000850101`；App 自检 `ALL PASS`，`NDEF -> len=78, cardNo=OK [OK]`；`hce_access.xml` 卡片数据保持不变。真实 iPhone 读取 NDEF 未在本机实测。 |
| hce-7 三项优化 | ① **API 23 兼容**：`MainMenu.onShowHce` 与 `HceCredentialActivity.onCreate` 对 `SDK_INT < 23` 提示并返回，`NfcCredentialService` 在旧系统直接返回 `6F00`（M1 工具不受影响）；② **keyId 缓存 + 异步日志**：`CredentialStore` 新增 `keyid` 字段持久化缓存，旧卡首次打开自动回填；`HceDebugLog` 改为单线程有界队列异步写 `files/hce_reader.log`（不再阻塞 NFC 回调）；③ **登记包导出 + 诊断页**：卡片菜单新增「导出读头登记包」，生成与 `docs/protocol.md` 一致的单用户表 JSON，可复制或导出到 `Android/data/com.visithink.mcthce/files/hce_exports/HCE读头登记-<卡号>.json` 并分享；凭证页底部新增「诊断日志 / 读头联调」进入 `HceDiagnosticsActivity`，支持刷新/复制/分享/清空日志。真机（Android 13，versionCode 77）验证：`hce_access.xml` 回填 `c_k717cc463c3_keyid=0EA20751CFF47FE4`；自检 `ALL PASS`（counter 3）后日志异步落盘 6 行 960 字节；登记包 JSON 的 `keyId/cardNo/pubKey/validUntil` 与原登记资料一致；导出文件 418 字节并拉起系统分享面板；诊断页显示当前凭证、6 行日志、复制/分享/清空（清空后文件删除且显示 0 行）正常。Android 6.0 以下无实机，仅完成静态检查。 |
| 旧单卡迁移 | 升级后自动生成「默认门禁卡」：卡号 `4B65BB0E`、`keyId=1CE8107A96261187`（复用旧密钥，未变） |
| hce-3 主界面 | 顶部渐变当前卡片 + 「我的门禁卡（1 张）」+ 圆角卡片（当前卡绿色描边和「当前使用」chip）+ 右上角「＋ 添加门禁卡」+ 底部自检入口；深色/浅色主题截图均正常（`screenshots/mct_hce_v3_main.png`、`mct_hce_v3_light.png`） |
| hce-3 添加弹窗 | 「＋ 添加门禁卡」弹窗含名称选填、大块「贴近实体门禁卡读取」区域、手动 UID 输入+粘贴按钮；非法 UID 提示「格式错误：需要 8 位十六进制，例如 4B65BB0E」；点贴卡区域进入「正在感应…请将实体卡贴近手机背面」等待态并显示进度圈，取消后停止 reader mode（`mct_hce_v3_add.png`、`mct_hce_v3_scan.png`） |
| hce-3 手动添加 / 自动设当前 | 输入测试卡 `A123B4CD` 添加成功，自动生成独立密钥 `keyId=653784B924BB1955`、`counter=0`，列表变 2 张且新卡自动标为「当前使用」，首次添加后顶部摘要同步切换（`mct_hce_v3_two_cards.png`） |
| hce-3 重复卡处理 | 再次添加已存在的 `4B65BB0E`：不新增卡片（仍 2 张），自动切换当前使用为「默认门禁卡」并提示「该卡已在列表中，已切换为当前：默认门禁卡（4B65BB0E）」（`mct_hce_v3_dup_switch.png`） |
| hce-3 卡片切换 / 菜单 | 点击列表卡片即设为当前（`cards_v2_active` 从测试卡切回 `legacy`）；当前卡「⋮」菜单 3 项、非当前卡 4 项（设为当前使用 / 复制公钥 / 编辑 / 删除）；菜单为深色 PopupMenu（`mct_hce_v3_menu.png`） |
| hce-3 编辑 / 删除 | 「⋮ → 编辑名称 / 卡号」弹窗预填名称 `门禁卡 2`、卡号 `A123B4CD`，追加名称保存成功；「⋮ → 删除卡片」确认后列表恢复 1 张，`hce_access.xml` 仅剩 `legacy` 卡并清理测试卡字段（`mct_hce_v3_edit.png`） |
| hce-3 自检 | `APDU self-test [默认门禁卡 / 4B65BB0E]: ALL PASS`：`SELECT AID -> 9000`，`GET INFO -> 011CE8107A96261187000000049000`，`CHALLENGE -> len=86, keyId=1CE8107A96261187, counter=4, sigLen=71 [sig OK]`（`mct_hce_v3_selftest.png`） |
| 旧轮次验证 | hce-2 期间已验证：实卡读卡能读到 UID `4B65BB0E` 并触发重复提示；hce-3 的贴卡流程复用同一 `addCardAndActivate` 逻辑（实卡贴卡需人工配合，本轮未重复触发） |
| 当前设备凭证状态（2026-12-29 15:24） | 手机现存 1 张卡片：当前使用「ORIG-4B65BB0E」`4B65BB0E`，`keyId=0EA20751CFF47FE4`、`counter=2`（自检一次后）；公钥 `04FAC92A9C142DEF00028390AFF745C84F4C96D25B341A38774D1139A04B011E1B0AF506E4ECE4E9B953B447C84C46AB4A4133666EF24D1E64574838BA8D3A08BF`（`keyId == SHA-256(pubKeyRaw)[0:8]` 已核对）。自检 `ALL PASS`：`GET INFO -> 010EA20751CFF47FE4000000019000`，`CHALLENGE -> len=85, keyId=0EA20751CFF47FE4, counter=2, sigLen=70 [sig OK]`。 |
| hce-5 HCE 交互日志 | `NfcCredentialService` 记录 `READER_RX`/`READER_TX`/`READER_OFF`；`HceProtocol` 记录 `SELECT_AID`/`GET_INFO`/`CHALLENGE_OK`/`UNSUPPORTED`/`ERROR` 及拒绝原因；logcat tag `HceReader`，持久化文件 `files/hce_reader.log`（上限 128 KB，超限保留约 64 KB）。本机自检后日志已验证写入 3 行（SELECT_AID / GET_INFO / CHALLENGE_OK），可用 `adb shell run-as com.visithink.mcthce cat files/hce_reader.log` 导出；读头侧日志埋点见 `docs/reader-firmware.md` 第 8 节。 |
| 实体复制卡测试（2026-12-29） | 测试卡 UID `DEE379A0`，0 块 `DEE379A0E4080400038DE4425714DC1D`，1～15 扇区全 0/默认密钥；用「克隆 UID」写 0 块 `4B65BB0E9B080400475955D141103607` 后复读 UID 仍 `DEE379A0`，底层日志 `NxpHal: Mifare Error in payload response`，判断该卡 0 块只读/不可改写，非 Gen2 魔术卡；克隆工具界面在写入失败时仍提示“写入过程中没有错误”，需以复读为准。 |
| 读头登记文件 | 主项目目录 `D:\workspace\门禁NFC\HCE读头登记-4B65BB0E.txt`（含用户表 JSON 条目、完整单用户表、C 数组）。 |

> `keyId`/公钥为本机密钥生成结果，换设备或清应用数据后会变；登记读头时以 App 当时显示的每张卡片公钥为准。
> 未验证项：真实 HCE 读头射频链路（需要 PN532/读头硬件）；hce-3 下实体卡贴卡的自动添加分支（本轮用同路径的手动添加/重复切换验证，等待态已验证）。