#!/usr/bin/env python3
"""韦根 26 / 34 帧编码与解码参考实现（纯 Python，无第三方依赖）。

支持的格式：
  * 34 位：1 位偶校验 + 32 位卡号（MSB 先发）+ 1 位奇校验
           偶校验覆盖前 16 位数据，奇校验覆盖后 16 位数据
  * 26 位：1 位偶校验 + 8 位 facility + 16 位卡号 + 1 位奇校验
           偶校验覆盖前 12 位数据，奇校验覆盖后 12 位数据

用法：
    python wiegand.py 4B65BB0E
    python wiegand.py 4B65BB0E --reverse-bytes
    python wiegand.py 0xBB0E --bits 26 --facility 0
"""

from __future__ import annotations

import argparse
import sys


def _xor(bits: list[int]) -> int:
    v = 0
    for b in bits:
        v ^= b
    return v


def _to_bits(value: int, width: int) -> list[int]:
    return [(value >> (width - 1 - i)) & 1 for i in range(width)]


def _from_bits(bits: list[int]) -> int:
    v = 0
    for b in bits:
        v = (v << 1) | b
    return v


def encode_34(card: int) -> list[int]:
    """34 位韦根：1 偶校验 + 32 位卡号 + 1 奇校验。"""
    if not 0 <= card <= 0xFFFFFFFF:
        raise ValueError("34 位韦根的卡号必须在 0x00000000..0xFFFFFFFF 之间")
    data = _to_bits(card, 32)
    even = _xor(data[:16])          # 让前 16 位 + 校验位总共有偶数个 1
    odd = 1 ^ _xor(data[16:])       # 让后 16 位 + 校验位总共有奇数个 1
    return [even] + data + [odd]


def encode_26(facility: int, card: int) -> list[int]:
    """26 位韦根：1 偶校验 + 8 位 facility + 16 位卡号 + 1 奇校验。"""
    if not 0 <= facility <= 0xFF:
        raise ValueError("26 位韦根的 facility 必须在 0..255 之间")
    if not 0 <= card <= 0xFFFF:
        raise ValueError("26 位韦根的卡号必须在 0..65535 之间（装不下 32 位 UID）")
    data = _to_bits(facility, 8) + _to_bits(card, 16)
    even = _xor(data[:12])
    odd = 1 ^ _xor(data[12:])
    return [even] + data + [odd]


def decode(bits: list[int]) -> dict:
    """解码 26 / 34 位韦根并校验奇偶位。"""
    n = len(bits)
    if n == 34:
        data = bits[1:33]
        ok = (_xor(bits[:17]) == 0) and (_xor(bits[17:]) == 1)
        return {
            "format": 34,
            "parity_ok": ok,
            "card": _from_bits(data),
            "card_hex": f"{_from_bits(data):08X}",
        }
    if n == 26:
        data = bits[1:25]
        ok = (_xor(bits[:13]) == 0) and (_xor(bits[13:]) == 1)
        return {
            "format": 26,
            "parity_ok": ok,
            "facility": _from_bits(data[:8]),
            "card": _from_bits(data[8:]),
            "card_hex": f"{_from_bits(data[8:]):04X}",
        }
    raise ValueError(f"不支持的韦根位数: {n}")


def format_bits(bits: list[int]) -> str:
    """把比特串分组显示：34 位为 1 | 16 | 16 | 1，26 位为 1 | 8 | 16 | 1。"""
    if len(bits) == 34:
        groups = [bits[0:1], bits[1:17], bits[17:33], bits[33:34]]
    elif len(bits) == 26:
        groups = [bits[0:1], bits[1:9], bits[9:25], bits[25:26]]
    else:
        groups = [bits]
    return " | ".join("".join(str(b) for b in g) for g in groups)


def pulses(bits: list[int]) -> str:
    """转换成 D0 / D1 脉冲描述（0→D0 脉冲，1→D1 脉冲）。"""
    return " ".join("D1" if b else "D0" for b in bits)


def _self_test() -> None:
    bits = encode_34(0x4B65BB0E)
    assert len(bits) == 34
    assert bits[0] == 0 and bits[-1] == 0
    assert "".join(str(b) for b in bits[1:33]) == "01001011011001011011101100001110"
    d = decode(bits)
    assert d["parity_ok"] and d["card_hex"] == "4B65BB0E"

    bits26 = encode_26(0, 0xBB0E)
    assert len(bits26) == 26
    d26 = decode(bits26)
    assert d26["parity_ok"] and d26["facility"] == 0 and d26["card"] == 0xBB0E


def main() -> int:
    p = argparse.ArgumentParser(description="韦根 26/34 帧编码参考实现")
    p.add_argument("card", help="卡号：十六进制（如 4B65BB0E）或十进制（加 --dec）")
    p.add_argument("--bits", type=int, choices=[26, 34], default=34, help="韦根位数，默认 34")
    p.add_argument("--facility", type=int, default=0, help="26 位格式的 facility code（0..255）")
    p.add_argument("--dec", action="store_true", help="card 按十进制解析")
    p.add_argument("--reverse-bytes", action="store_true",
                   help="把 32 位卡号按字节反转（4B65BB0E -> 0EBB654B）")
    args = p.parse_args()

    card = int(args.card, 10) if args.dec else int(args.card, 16)
    if args.reverse_bytes:
        card = int.from_bytes(card.to_bytes(4, "big")[::-1], "big")

    bits = encode_34(card) if args.bits == 34 else encode_26(args.facility, card)
    info = decode(bits)
    print(f"输入          : 0x{card:08X}")
    print(f"格式          : 韦根 {args.bits} 位")
    print(f"帧（按发送顺序）: {format_bits(bits)}")
    print(f"脉冲序列      : {pulses(bits)}")
    print(f"校验          : {'OK' if info['parity_ok'] else 'FAIL'}")
    print(f"解码卡号      : {info['card_hex']}（十进制 {info['card']}）")
    return 0 if info["parity_ok"] else 1


if __name__ == "__main__":
    if len(sys.argv) == 1:
        _self_test()
        print("self-test OK")
        sys.exit(0)
    raise SystemExit(main())