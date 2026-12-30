# 手机 HCE 门禁凭证协议 v1

适用于：自有（或已获授权）离线门禁/一卡通系统。读头替换/加装后，手机 HCE 验签通过，读头用绑定卡号输出韦根帧给原控制器。

## 1. 常量与编码

| 项目 | 值 |
|---|---|
| AID | `F057454947414E47`（8 字节，非支付类，`F0` + ASCII `WEIGANG`） |
| 协议版本 | `0x01` |
| 曲线 | secp256r1（P-256） |
| 卡号 | 4 字节 UID 大端十六进制，即门禁系统里显示的 8 位 hex，例如 `4B65BB0E` |
| 公钥 `pubKeyRaw` | 未压缩点：`04 \|\| X(32) \|\| Y(32)`，共 65 字节 |
| `keyId` | `SHA-256(pubKeyRaw)` 的前 8 字节 |
| 签名 | `SHA256withECDSA`，ASN.1 DER 编码（约 70–72 字节） |
| 待签消息 | `"HCE-ACCESS-V1"`（13 字节 ASCII）`\|\| nonce(16)` `\|\| keyId(8)` `\|\| counter(4，大端)` |

说明：

- `keyId` 不是秘密，用于读头本地查表找到公钥；
- `counter` 每次签名加 1，4 字节大端无符号，溢出前应重新发证；
- `nonce` 由读头每次刷手机时用真随机数发生器重新生成，**禁止复用**。

## 2. APDU 指令

所有响应以 `SW1 SW2` 结尾。

### 2.1 SELECT AID

```
请求: 00 A4 04 00 08 F0 57 45 49 47 41 4E 47 00
响应: 90 00
```

AID 不匹配 → `6A 82`。

### 2.2 GET INFO（可选，诊断/测试用）

```
请求: 80 20 00 00 00
响应: 01 || keyId(8) || counter(4) || 90 00     （13 字节数据）
```

### 2.3 CHALLENGE（核心指令）

```
请求: 80 10 00 00 10 <nonce 16 字节> 00
响应: keyId(8) || counter(4) || sigLen(1) || signature(DER, sigLen 字节) || 90 00
```

数据区约 76–83 字节，单条短 APDU 即可返回，无需分块。

### 2.4 状态字

| SW | 含义 |
|---|---|
| `90 00` | 成功 |
| `69 82` | 设备处于锁屏状态，拒绝签名 |
| `6A 82` | AID 不匹配 |
| `6A 86` | P1/P2 不正确 |
| `67 00` | 长度错误（nonce 必须 16 字节） |
| `6D 00` | 不支持的指令 |
| `6F 00` | 内部错误（Keystore 异常等） |

## 3. 读头离线验签流程

1. 检测到卡片，判断 SAK 的 bit5（`SAK & 0x20`）为 1，说明支持 ISO14443-4（ISO-DEP），RATS 进入 T=CL；
2. `SELECT AID`，检查返回 `90 00`；
3. 读头 TRNG 生成 16 字节 `nonce`；
4. 发送 `CHALLENGE`，解析响应；
5. 用 `keyId` 查本地用户表：
   - 找不到 → 拒绝；
   - `status != "active"` 或在 `revokedKeyIds` 中 → 拒绝；
   - `validUntil` 早于读头 RTC 当前日期 → 拒绝；
6. 拼接待签消息：`"HCE-ACCESS-V1" || nonce || keyId || counter`，计算 SHA-256；
7. 用用户记录里的 65 字节公钥验证 DER 签名；
8. （可选）`counter` 大于该 keyId 上次见到的值才放行，用于审计/克隆检测；离线多读头场景不做强一致要求；
9. 验签通过 → 按用户的 `cardNo` 发送韦根 34 帧（格式见 `wiegand.md`）；失败 → 拒绝并提示音。

> 不需要读头保存 M1 密钥，也不需要读写扇区：现有卡片已确认是纯 UID 卡。

## 4. 读头本地用户表（JSON）

通过管理员 App（BLE）写入读头，读头双缓冲保存并做 SHA-256 完整性校验。

```json
{
  "version": 1,
  "updatedAt": "2026-12-29T10:00:00+08:00",
  "users": [
    {
      "keyId": "A1B2C3D4E5F60718",
      "name": "张三",
      "cardNo": "4B65BB0E",
      "pubKey": "04XXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX",
      "validUntil": "2027-12-31",
      "status": "active"
    }
  ],
  "revokedKeyIds": []
}
```

- `cardNo` 就是原门禁系统里的 8 位十六进制 UID 字符串（读头内部转成 32 位整数发韦根）；
- `pubKey` 为 65 字节未压缩公钥的 130 位十六进制（`04` 开头）；
- 有效期建议不超过 1 年，到期前管理员 App 续期或重发凭证；
- **多卡片**：手机 App 支持在同一台手机上添加多张卡片，每张卡片在 AndroidKeyStore 中拥有独立密钥（不同 `keyId`/公钥）。读头用户表按 `keyId` 各存一条记录，分别映射到各自的 `cardNo`；手机切换“当前使用”卡片时，HCE 应答的 `keyId`/签名随之切换，读头即输出该卡对应卡号。

## 5. 发卡 / 绑定 / 撤销流程

1. **登记**：管理员在管理端录入用户，并把其原有实体卡卡号（8 位 hex）与用户绑定；
2. **手机生成密钥**：用户安装 App，首次打开在 AndroidKeyStore 生成 EC P-256 密钥，界面显示 `keyId` 和公钥；
3. **采集公钥**：管理员扫描/复制 App 上的公钥（二维码或复制文本）；App 4.3.1-hce-7 起也可在卡片「⋮」菜单点「导出读头登记包」，直接得到下方格式的单用户表 JSON（可用「复制 JSON」或「导出 / 分享」保存为 `HCE读头登记-<卡号>.json`）；
4. **下发读头**：管理员 App 经 BLE 把 `{keyId, pubKey, cardNo, validUntil}` 写入各读头用户表；
5. **使用**：手机亮屏解锁后贴近读头 → 读头发 challenge → 手机签名 → 读头验签 → 输出原卡号韦根；
6. **撤销/换机**：管理端把旧 `keyId` 加入 `revokedKeyIds` 并同步到读头；新手机重新生成密钥、重新登记、绑定同一 `cardNo`。

## 6. 安全边界

- **防重放**：每次读头下发新的 16 字节随机 nonce，旧签名无法复用；
- **防克隆**：私钥在手机 TEE/Keystore 内不可导出，复制 App 或公钥无法伪造签名；
- **锁屏保护**：`requireDeviceUnlock="true"` + 服务内 `KeyguardManager.isDeviceLocked` 双重检查；
- **离线撤销延迟**：撤销只在读头同步新表后生效，靠短有效期（如 1 年）收敛风险；
- **中继攻击**：理论上可用两台设备做 NFC 远距离中继，门禁场景风险低；高安全场景可加读头端 RTT 限制或人脸/二维码二次校验；
- **旧卡风险**：现有 M1 卡为默认密钥、只认 UID，任何人用手机都能读取/克隆 UID，建议新用户逐步改用手机凭证，旧卡逐步停用。
- **NDEF 公开性**：只读 NDEF 会在亮屏解锁状态下向普通 NFC 设备暴露当前卡的卡名、卡号与 keyId（不含私钥/签名/公钥）；这是为兼容 NDEF 读卡器主动提供的公开信息。

## 7. 只读 NDEF（NFC Forum Type 4 Tag，hce-8）

App 在 `apduservice_hce.xml` 中同时注册自定义门禁 AID `F057454947414E47` 与 NDEF Type 4 Tag AID `D2760000850101`，同一 `NfcCredentialService` 按 SELECT AID 分流：

- SELECT AID `D2760000850101`（`00 A4 04 00 07 D2 76 00 00 85 01 01 00`）→ `9000`；
- SELECT CC 文件 `E103` 后 READ BINARY 返回 15 字节 CC：`000F 20 003B 0034 0406 E104 00FF 00FF`（最大 NDEF 文件 255 字节，只读）；
- SELECT NDEF 文件 `E104` 后 READ BINARY：偏移 0 返回 2 字节 NLEN，其后为 NDEF Message（单条 UTF-8 Text RTD 记录，内容示例：`HCE 门禁卡 / 卡号 DEE379A0 / keyId ... / 名称 ...`）；
- 支持按任意 offset 分块读取；写入（`00 D6`）返回 `6982`，未选中的应用/文件/未知指令返回对应错误状态字；
- 该 NDEF 只用于普通 NFC/iPhone 读取文本信息，不参与门禁验签，也不能让 M1 读头识别手机。