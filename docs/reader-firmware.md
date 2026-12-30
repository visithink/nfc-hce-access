# 读头固件设计（HCE → 韦根 34 转换）

## 1. 硬件选型

| 模块 | 选型建议 | 说明 |
|---|---|---|
| NFC 前端 | PN532（打样最快）/ PN7150、CLRC663（量产） | 必须支持 ISO14443-4（T=CL/ISO-DEP），PN532 可兼顾读取旧 M1/UID 卡 |
| 主控 | ESP32-S3（自带 BLE + Wi-Fi + mbedTLS）或 STM32G4/G0 + 外挂 BLE | 需要 TRNG、RTC、至少 512KB Flash 存用户表 |
| 安全芯片（可选） | ATECC608B / SE050 | 存表完整性密钥/防拆，第一版可不上 |
| 输出 | 2 路 NPN 开漏或 74LVC2G07 + 5V 上拉到 D0/D1 | 与原读头韦根电平一致（5V 开集） |
| 其他 | 蜂鸣器、双色 LED、防拆开关、12V→3.3V | 读头由控制器 12V 供电 |

读头可选两种形态：

- **替换式**：一只读头同时读旧卡（UID/M1）和手机 HCE；
- **并行式（推荐第一版）**：保留原读头专管旧卡，新增 HCE 读头，两只读头经韦根二选一合路模块接入控制器。不需要碰 M1 密钥。

## 2. 用户表结构

```c
typedef struct {
    uint8_t  key_id[8];
    uint8_t  pubkey[65];       // 0x04 || X || Y（未压缩 P-256 公钥）
    uint32_t card_no;          // 如 0x4B65BB0E
    uint16_t valid_until_year;
    uint8_t  valid_until_month;
    uint8_t  valid_until_day;
    uint8_t  status;           // 0=active, 1=revoked
    uint32_t last_counter;     // 可选：上次见到的 counter
} user_t;
```

- 存储双缓冲（A/B 两个 slot）：新表写入空闲 slot → 校验 SHA-256 → 原子切换索引；
- 表通过管理员 App 经 BLE 写入，或通过配置卡/USB 写入；
- BLE 写入要求已配对 + 管理 PIN 挑战，防止路人改表。

## 3. 主循环（伪代码）

```c
for (;;) {
    if (!pn532_poll_iso14443a(&uid)) continue;

    if (sak & 0x20) {                 // ISO14443-4：可能是手机 HCE
        if (handle_hce()) beep_ok(); else beep_fail();
    } else if (READER_HANDLES_LEGACY_CARD) {
        // 替换式读头才需要：直接输出旧卡 UID 的韦根
        wiegand_send_34(be32(uid));
    }
    pn532_wait_card_removed();
}
```

## 4. HCE 处理流程（伪代码）

```c
static bool handle_hce(void) {
    uint8_t resp[256]; size_t resp_len;

    if (!iso_dep_rats()) return false;   // RATS 进入 T=CL

    // 1) SELECT AID
    static const uint8_t select_aid[] = {
        0x00,0xA4,0x04,0x00,0x08,
        0xF0,0x57,0x45,0x49,0x47,0x41,0x4E,0x47, 0x00
    };
    if (!iso_dep_transceive(select_aid, sizeof(select_aid), resp, &resp_len)) return false;
    if (!sw_ok(resp, resp_len)) return false;

    // 2) CHALLENGE，nonce 每次由硬件 TRNG 新生成
    uint8_t nonce[16];
    trng_fill(nonce, sizeof(nonce));
    uint8_t apdu[22] = { 0x80,0x10,0x00,0x00,0x10 };
    memcpy(apdu + 5, nonce, 16);
    apdu[21] = 0x00;
    if (!iso_dep_transceive(apdu, sizeof(apdu), resp, &resp_len)) return false;
    if (!sw_ok(resp, resp_len)) return false;

    size_t dlen = resp_len - 2;
    if (dlen < 13) return false;
    const uint8_t *key_id = resp;
    uint32_t counter = rd_be32(resp + 8);
    uint8_t sig_len = resp[12];
    if (sig_len > 127 || dlen != 13 + sig_len) return false;

    // 3) 本地查表 + 状态/有效期检查
    const user_t *u = table_find(key_id);
    if (!u || u->status != ACTIVE || table_is_revoked(key_id)) return false;
    if (rtc_after(u->valid_until_year, u->valid_until_month, u->valid_until_day)) return false;

    // 4) 验签：SHA-256("HCE-ACCESS-V1" || nonce || keyId || counterBE)
    uint8_t digest[32];
    sha256_ctx ctx; sha256_init(&ctx);
    sha256_update(&ctx, "HCE-ACCESS-V1", 13);
    sha256_update(&ctx, nonce, 16);
    sha256_update(&ctx, key_id, 8);
    uint8_t ctr_be[4]; wr_be32(ctr_be, counter);
    sha256_update(&ctx, ctr_be, 4);
    sha256_final(&ctx, digest);

    if (!ecdsa_verify_p256(u->pubkey, digest, resp + 13, sig_len)) return false;

    // 5) 输出绑定的原卡号（韦根 34）
    wiegand_send_34(u->card_no);

    // 6) 可选：更新 last_counter 用于审计
    table_set_counter_if_newer(key_id, counter);
    return true;
}
```

mbedTLS 验签（P-256，DER 签名）：

```c
mbedtls_ecdsa_context ecdsa;
mbedtls_ecdsa_init(&ecdsa);
mbedtls_ecp_group_load(&ecdsa.grp, MBEDTLS_ECP_DP_SECP256R1);
mbedtls_ecp_point_read_binary(&ecdsa.grp, &ecdsa.Q, u->pubkey, 65);
int rc = mbedtls_ecdsa_read_signature(&ecdsa, digest, 32, sig, sig_len); // rc == 0 即通过
```

## 5. 韦根输出

```c
static void wiegand_send_34(uint32_t card) {
    uint8_t bits[34];
    uint16_t hi = (uint16_t)(card >> 16), lo = (uint16_t)(card & 0xFFFF);
    bits[0] = xor16(hi);            // 偶校验位：前 16 位 + 校验位 = 偶数个 1
    for (int i = 0; i < 32; i++) bits[1 + i] = (card >> (31 - i)) & 1;
    bits[33] = 1 ^ xor16(lo);       // 奇校验位：后 16 位 + 校验位 = 奇数个 1

    for (int i = 0; i < 34; i++) {
        gpio_low_50us(bits[i] ? PIN_D1 : PIN_D0);
        delay_us(1950);             // 位周期约 2ms
    }
}
```

- 默认：大端字节序（`4B65BB0E` 原样）、34 位、MSB 先发；`cardNo` 若是字节反转则用 `0x0EBB654B`（对应帧见 `wiegand.md`）；
- 把**位数（26/34）、字节序、脉冲宽度**做成配置项，现场抓一次波形即可定死。

## 6. BLE 管理通道（最简）

- 自定义 GATT 服务：`WRITE` 分片写 JSON 用户表 → `COMMIT` → 读头校验 SHA-256、写空闲 slot、切换；
- 连接前要求 BLE 配对 + 管理 PIN 挑战（HMAC 验证），拒绝未配对写入；
- 用户表建议控制在 200–500 人/读头（Flash 与 BLE 写入时长都够用）。

## 7. 联调顺序

1. 开发板（PN532 + ESP32-S3/STM32）先与 Android App 对通：`SELECT` 返回 `90 00`、`CHALLENGE` 返回约 80 字节数据；
2. 电脑端用 Python 复算签名验证（把 App 界面显示的 pubKey 粘进测试脚本）确认协议无误；
3. 接上门禁控制器：先用现有实体卡确认控制器卡号显示 `4B65BB0E`；
4. 用测试用户表（手机公钥 + `cardNo=4B65BB0E`）刷手机，控制器应识别为同一张卡并开闸；
5. 若不开闸：逻辑分析仪抓 D0/D1，数脉冲（26/34）、比对位序，调整配置项

## 8. 读头日志（联调时强烈建议打开）

手机端 `4.3.1-hce-5` 起已内置持久化交互日志：每次刷手机写入 `files/hce_reader.log`（同时输出 logcat tag `HceReader`），记录 `READER_RX/READER_TX` 原始 APDU、`SELECT_AID`、`GET_INFO`、`CHALLENGE_OK`（nonce/keyId/counter/sigLen/sig/activeCard）、`CHALLENGE` 拒绝原因（如锁屏 6982、长度错误）和 `READER_OFF`。可用 `adb shell run-as com.visithink.mcthce cat files/hce_reader.log` 导出。`4.3.1-hce-7` 起日志改为后台队列异步落盘（不阻塞 NFC 应答），并可在 App 的「HCE 门禁凭证 → 诊断日志 / 读头联调」页直接查看、复制、分享和清空。

`4.3.1-hce-8` 起同一 HCE 服务额外注册了 NFC Forum NDEF Type 4 Tag AID `D2760000850101`，普通 NDEF 读卡器/iPhone 可以读到当前卡的文本信息（卡名、卡号、keyId）。该 AID 与本项目读头使用的 `F057454947414E47` 互不影响：HCE 读头仍按第 4 节 SELECT AID → CHALLENGE → 验签流程工作；M1 门禁读头仍不会识别手机。

读头固件建议同样输出结构化日志（UART 115200 + 可选 Flash 环形缓冲），每个分支都带明确原因码，避免只显示“失败”：

```c
#define LOG_HCE(fmt, ...) log_printf("[HCE] " fmt "\n", ##__VA_ARGS__)

static bool handle_hce(void) {
    uint8_t resp[256]; size_t resp_len;

    if (!iso_dep_rats()) {
        LOG_HCE("REJECT rats_fail");
        return false;
    }
    LOG_HCE("RATS_OK");

    // SELECT AID
    if (!iso_dep_transceive(select_aid, sizeof(select_aid), resp, &resp_len)) {
        LOG_HCE("REJECT select_tx_fail");
        return false;
    }
    LOG_HCE("SELECT_RX len=%u sw=%02X%02X", (unsigned)resp_len,
            resp_len >= 2 ? resp[resp_len - 2] : 0,
            resp_len >= 2 ? resp[resp_len - 1] : 0);
    if (!sw_ok(resp, resp_len)) return false;

    // CHALLENGE
    uint8_t nonce[16];
    trng_fill(nonce, sizeof(nonce));
    if (!iso_dep_transceive(apdu, sizeof(apdu), resp, &resp_len)) {
        LOG_HCE("REJECT challenge_tx_fail nonce=%02X%02X..", nonce[0], nonce[1]);
        return false;
    }
    if (!sw_ok(resp, resp_len)) {
        LOG_HCE("REJECT challenge_sw=%02X%02X",
                resp[resp_len - 2], resp[resp_len - 1]);
        return false;
    }
    // key_id / counter / sig_len 解析后立即打印
    LOG_HCE("CHALLENGE_RX keyId=%02X%02X%02X%02X%02X%02X%02X%02X counter=%lu sigLen=%u",
            key_id[0], key_id[1], key_id[2], key_id[3],
            key_id[4], key_id[5], key_id[6], key_id[7],
            (unsigned long)counter, sig_len);

    const user_t *u = table_find(key_id);
    if (!u) { LOG_HCE("REJECT user_not_found keyId=%02X%02X%02X%02X",
            key_id[0], key_id[1], key_id[2], key_id[3]); return false; }
    if (u->status != ACTIVE || table_is_revoked(key_id)) {
        LOG_HCE("REJECT revoked keyId=%02X%02X%02X%02X", key_id[0], key_id[1], key_id[2], key_id[3]);
        return false;
    }
    if (rtc_after(u->valid_until_year, u->valid_until_month, u->valid_until_day)) {
        LOG_HCE("REJECT expired validUntil=%04u-%02u-%02u", u->valid_until_year,
                u->valid_until_month, u->valid_until_day);
        return false;
    }

    int rc = mbedtls_ecdsa_read_signature(&ecdsa, digest, 32, resp + 13, sig_len);
    LOG_HCE("VERIFY rc=%d cardNo=%08lX", rc, (unsigned long)u->card_no);
    if (rc != 0) return false;

    LOG_HCE("PASS cardNo=%08lX counter=%lu wiegand=34", (unsigned long)u->card_no,
            (unsigned long)counter);
    wiegand_send_34(u->card_no);
    return true;
}
```

排查时把两边的日志按时间顺序对照：

| 现象 | 手机日志 (`hce_reader.log`) | 读头日志 |
|---|---|---|
| 贴上去完全没反应 | 无 `READER_RX` | 无 `[HCE]`：检查天线/场强/是否检测到 ISO14443-4（`sak & 0x20`） |
| 手机日志有 RX 但读头报 `challenge_sw=6982` | `CHALLENGE rejected: device locked` | 手机未解锁亮屏 |
| 手机日志 `CHALLENGE_OK` 但不开门 | `keyId` 应为 `0EA20751CFF47FE4`、`activeCard=ORIG-4B65BB0E/4B65BB0E` | `user_not_found` → 读头用户表没写入/写错 keyId；`VERIFY rc!=0` → 公钥、摘要或签名编码不匹配；`PASS` 但不开门 → 查韦根位数/字节序/接线 |
| 手机日志无 `CHALLENGE_OK` 且 SW 非 6982 | `SELECT_AID rejected: AID mismatch`（读头发错 AID）或 `CHALLENGE rejected: wrong length` | 核对 `F057454947414E47`、CHALLENGE 头 `80 10 00 00 10` + 16 字节 nonce + `00` |
| 只看到 `GET_INFO` 没看到 `CHALLENGE` | `GET_INFO keyId=... counter=...` | 读头在 GET INFO 后解析/查表阶段提前返回，看其日志分支 |

> 说明：以上伪代码需按实际 MCU/RTOS/NFC SDK（ESP-IDF、STM32 HAL、PN532 驱动）适配；日志不要打印完整用户表或管理 PIN。