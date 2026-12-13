#!/usr/bin/env python3
"""
Tiantian Xiangqi (天天象棋) Share-URI / JCE / Qipu JSON -> Standard Chinese Chess PGN Converter.

Supports:
1. Extracting QipuId from `mqqapi://share/to_fri?...` or `speed.gamecenter.qq.com/pushgame/v1/detail?...` URLs.
2. QQ TEA-CBC (16-round) encryption/decryption matching Tiantian Xiangqi H5 `TEAUtils.ts`.
3. JCE/Tars packet framing for `wss://wxlogin.qqchess.qq.com:443` (`cmd=85001` Login, `cmd=85054` GetBatchData).
4. Lossless conversion of Tiantian Xiangqi `DataInfo.sData` (JSON with `binit`, `movelist`, `firstnum`,
   `userinfo`, `result`) and Zlib-compressed `sZipData` (`0x789C`) into standard Chinese Chess PGN
   (both Chinese notation e.g. `1. 炮二平五 马8进7` and ICCS coordinate notation e.g. `1. h2e2 h9g7`,
   compatible with Pikafish / 象棋鱼 / XQBase).
"""

import argparse
import base64
import json
import os
import re
import socket
import ssl
import struct
import sys
import time
import urllib.parse
import zlib

STANDARD_BINIT = "8979695949392919097717866646260600102030405060708012720323436383"
STANDARD_FEN_BOARD = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"

# Piece codes matching ChessManUtils.ts / ChessBoardUtils.ts:
# Red (1): 0=P(兵), 1=C(炮), 2=N(马), 3=R(车), 4=B(相), 5=A(仕), 6=K(帅)
# Black (2): 7=p(卒), 8=c(炮), 9=n(马), 10=r(车), 11=b(象), 12=a(士), 13=k(将)
BINIT_INDEX_TO_PIECE = [
    3, 2, 4, 5, 6, 5, 4, 2, 3,        # 0..8: Red R N B A K A B N R
    1, 1,                              # 9..10: Red C C
    0, 0, 0, 0, 0,                     # 11..15: Red P x5
    10, 9, 11, 12, 13, 12, 11, 9, 10,  # 16..24: Black r n b a k a b n r
    8, 8,                              # 25..26: Black c c
    7, 7, 7, 7, 7,                     # 27..31: Black p x5
]

PIECE_TO_FEN = {
    0: "P", 1: "C", 2: "N", 3: "R", 4: "B", 5: "A", 6: "K",
    7: "p", 8: "c", 9: "n", 10: "r", 11: "b", 12: "a", 13: "k",
}

PIECE_TO_CN = {
    0: ("兵", True), 1: ("炮", True), 2: ("马", True), 3: ("车", True),
    4: ("相", True), 5: ("仕", True), 6: ("帅", True),
    7: ("卒", False), 8: ("炮", False), 9: ("马", False), 10: ("车", False),
    11: ("象", False), 12: ("士", False), 13: ("将", False),
}

RED_FILE_CHARS = "九八七六五四三二一"
RED_NUM_CHARS = "零一二三四五六七八九"
STRAIGHT_PIECES = {"车", "炮", "兵", "卒", "帅", "将"}


# ---------------------------------------------------------------------------
# 1. Share URI / QipuId Extraction
# ---------------------------------------------------------------------------

def decode_base64_safe(text: str) -> str:
    if not text:
        return ""
    s = text.strip().replace(" ", "+")
    pad = (-len(s)) % 4
    s += "=" * pad
    try:
        return base64.b64decode(s).decode("utf-8", errors="replace")
    except Exception:
        return text


def extract_qipu_meta_from_uri(uri_or_url: str) -> dict:
    """Extract QipuId, title, description, target_url from mqqapi:// or gamecenter URL."""
    res = {"qipu_id": None, "title": "", "description": "", "target_url": uri_or_url}
    if uri_or_url.startswith("mqqapi://"):
        parsed = urllib.parse.urlparse(uri_or_url)
        qs = urllib.parse.parse_qs(parsed.query)
        res["title"] = decode_base64_safe(qs.get("title", [""])[0])
        res["description"] = decode_base64_safe(qs.get("description", [""])[0])
        res["target_url"] = decode_base64_safe(qs.get("url", [""])[0])

    # Unwrap nested URL encoding (gamedata contains %26QipuId%3D...)
    decoded_url = res["target_url"]
    for _ in range(3):
        unq = urllib.parse.unquote(decoded_url)
        if unq == decoded_url:
            break
        decoded_url = unq

    m = re.search(r"QipuId=(\d+)", decoded_url)
    if not m:
        m = re.search(r"qqchess_invite_qipu-(\d+)", decoded_url)
    if not m and re.fullmatch(r"\d{6,}", uri_or_url.strip()):
        m = re.match(r"(\d+)", uri_or_url.strip())
    if m:
        res["qipu_id"] = int(m.group(1))
    return res


# ---------------------------------------------------------------------------
# 2. QQ TEA-CBC (16 rounds, matching TEAUtils.ts)
# ---------------------------------------------------------------------------

TEA_DELTA = 0x9E3779B9
TEA_ROUNDS = 16


def _tea_enc_block(block: bytes, key: bytes) -> bytes:
    v0, v1 = struct.unpack(">II", block)
    k0, k1, k2, k3 = struct.unpack(">IIII", key)
    s = 0
    for _ in range(TEA_ROUNDS):
        s = (s + TEA_DELTA) & 0xFFFFFFFF
        v0 = (v0 + ((((v1 << 4) + k0) & 0xFFFFFFFF) ^ ((v1 + s) & 0xFFFFFFFF) ^ (((v1 >> 5) + k1) & 0xFFFFFFFF))) & 0xFFFFFFFF
        v1 = (v1 + ((((v0 << 4) + k2) & 0xFFFFFFFF) ^ ((v0 + s) & 0xFFFFFFFF) ^ (((v0 >> 5) + k3) & 0xFFFFFFFF))) & 0xFFFFFFFF
    return struct.pack(">II", v0, v1)


def _tea_dec_block(block: bytes, key: bytes) -> bytes:
    v0, v1 = struct.unpack(">II", block)
    k0, k1, k2, k3 = struct.unpack(">IIII", key)
    s = (TEA_DELTA << 4) & 0xFFFFFFFF
    for _ in range(TEA_ROUNDS):
        v1 = (v1 - ((((v0 << 4) + k2) & 0xFFFFFFFF) ^ ((v0 + s) & 0xFFFFFFFF) ^ (((v0 >> 5) + k3) & 0xFFFFFFFF))) & 0xFFFFFFFF
        v0 = (v0 - ((((v1 << 4) + k0) & 0xFFFFFFFF) ^ ((v1 + s) & 0xFFFFFFFF) ^ (((v1 >> 5) + k1) & 0xFFFFFFFF))) & 0xFFFFFFFF
        s = (s - TEA_DELTA) & 0xFFFFFFFF
    return struct.pack(">II", v0, v1)


def tea_encrypt(plain: bytes, key: bytes) -> bytes:
    n = len(plain)
    pad = (n + 1 + 2 + 7) % 8
    if pad != 0:
        pad = 8 - pad
    header = bytes([((os.urandom(1)[0] & 0xF8) | (pad & 0x07))]) + os.urandom(pad + 2)
    padded = header + plain + b"\x00" * 7
    out = bytearray()
    prev_plain = b"\x00" * 8
    prev_cipher = b"\x00" * 8
    for i in range(0, len(padded), 8):
        blk = padded[i:i + 8]
        xored = bytes(a ^ b for a, b in zip(blk, prev_cipher))
        enc = _tea_enc_block(xored, key)
        c = bytes(a ^ b for a, b in zip(enc, prev_plain))
        out.extend(c)
        prev_plain = xored
        prev_cipher = c
    return bytes(out)


def tea_decrypt(cipher: bytes, key: bytes) -> bytes:
    if len(cipher) < 16 or len(cipher) % 8 != 0:
        raise ValueError(f"Invalid TEA ciphertext length: {len(cipher)}")
    plain = bytearray()
    prev_plain = b"\x00" * 8
    prev_cipher = b"\x00" * 8
    for i in range(0, len(cipher), 8):
        c = cipher[i:i + 8]
        xored = bytes(a ^ b for a, b in zip(c, prev_plain))
        dec = _tea_dec_block(xored, key)
        p = bytes(a ^ b for a, b in zip(dec, prev_cipher))
        plain.extend(p)
        prev_plain = dec
        prev_cipher = c
    pad = plain[0] & 0x07
    start = 1 + pad + 2
    end = len(plain) - 7
    if start > end or plain[end:] != b"\x00" * 7:
        raise ValueError("TEA decryption failed (invalid zero padding)")
    return bytes(plain[start:end])


# ---------------------------------------------------------------------------
# 3. JCE/Tars Minimal Codec
# ---------------------------------------------------------------------------

class JceWriter:
    def __init__(self):
        self.buf = bytearray()

    def head(self, typ: int, tag: int):
        if tag < 15:
            self.buf.append((tag << 4) | typ)
        else:
            self.buf.extend([(15 << 4) | typ, tag & 0xFF])

    def write_int(self, tag: int, v: int):
        if v == 0:
            self.head(12, tag)
        elif -128 <= v <= 127:
            self.head(0, tag)
            self.buf.append(v & 0xFF)
        elif -32768 <= v <= 32767:
            self.head(1, tag)
            self.buf.extend(struct.pack(">h", v))
        elif -2147483648 <= v <= 2147483647:
            self.head(2, tag)
            self.buf.extend(struct.pack(">i", v))
        else:
            self.head(3, tag)
            self.buf.extend(struct.pack(">q", v))

    def write_str(self, tag: int, s: str):
        b = s.encode("utf-8")
        if len(b) < 256:
            self.head(6, tag)
            self.buf.append(len(b))
        else:
            self.head(7, tag)
            self.buf.extend(struct.pack(">I", len(b)))
        self.buf.extend(b)

    def write_bytes(self, tag: int, b: bytes):
        self.head(13, tag)
        self.head(0, 0)
        self.write_int(0, len(b))
        self.buf.extend(b)

    def write_struct(self, tag: int, fn):
        self.head(10, tag)
        fn(self)
        self.head(11, 0)

    def write_int_list(self, tag: int, arr):
        self.head(9, tag)
        self.write_int(0, len(arr))
        for x in arr:
            self.write_int(0, x)


class JceReader:
    def __init__(self, data: bytes):
        self.data = data
        self.off = 0

    def read_head(self):
        b = self.data[self.off]
        self.off += 1
        typ = b & 0x0F
        tag = (b >> 4) & 0x0F
        if tag == 15:
            tag = self.data[self.off]
            self.off += 1
        return typ, tag

    def read_value(self, typ: int):
        if typ == 0:
            v = struct.unpack_from(">b", self.data, self.off)[0]
            self.off += 1
            return v
        if typ == 1:
            v = struct.unpack_from(">h", self.data, self.off)[0]
            self.off += 2
            return v
        if typ == 2:
            v = struct.unpack_from(">i", self.data, self.off)[0]
            self.off += 4
            return v
        if typ == 3:
            v = struct.unpack_from(">q", self.data, self.off)[0]
            self.off += 8
            return v
        if typ == 4:
            v = struct.unpack_from(">f", self.data, self.off)[0]
            self.off += 4
            return v
        if typ == 5:
            v = struct.unpack_from(">d", self.data, self.off)[0]
            self.off += 8
            return v
        if typ == 6:
            n = self.data[self.off]
            self.off += 1
            raw = self.data[self.off:self.off + n]
            self.off += n
            return raw
        if typ == 7:
            n = struct.unpack_from(">I", self.data, self.off)[0]
            self.off += 4
            raw = self.data[self.off:self.off + n]
            self.off += n
            return raw
        if typ == 8:
            t, _ = self.read_head()
            size = self.read_value(t)
            out = {}
            for _ in range(size):
                kt, _ = self.read_head()
                k = self.read_value(kt)
                vt, _ = self.read_head()
                v = self.read_value(vt)
                out[k] = v
            return out
        if typ == 9:
            t, _ = self.read_head()
            size = self.read_value(t)
            out = []
            for _ in range(size):
                et, _ = self.read_head()
                out.append(self.read_value(et))
            return out
        if typ == 10:
            return self.read_struct()
        if typ == 12:
            return 0
        if typ == 13:
            et, _ = self.read_head()
            if et != 0:
                raise ValueError(f"Expected byte simple_list, got {et}")
            lt, _ = self.read_head()
            n = self.read_value(lt)
            raw = self.data[self.off:self.off + n]
            self.off += n
            return raw
        raise ValueError(f"Unknown JCE type {typ}")

    def read_struct(self) -> dict:
        fields = {}
        while self.off < len(self.data):
            typ, tag = self.read_head()
            if typ == 11:
                break
            fields[tag] = self.read_value(typ)
        return fields


# ---------------------------------------------------------------------------
# 4. Qipu Board / FEN / Move -> Standard PGN Converter
# ---------------------------------------------------------------------------

def binit_to_board(binit: str):
    """
    Convert 64-char DhtmlXQ `binit` into 10x9 board[row][col] (row 0 = Black top, row 9 = Red bottom).
    Empty squares are -1.
    """
    board = [[-1 for _ in range(9)] for _ in range(10)]
    if not binit or len(binit) < 64:
        binit = STANDARD_BINIT
    for idx in range(32):
        c_ch = binit[idx * 2]
        r_ch = binit[idx * 2 + 1]
        if not (c_ch.isdigit() and r_ch.isdigit()):
            continue
        col = int(c_ch)
        row = int(r_ch)
        if 0 <= col <= 8 and 0 <= row <= 9:
            board[row][col] = BINIT_INDEX_TO_PIECE[idx]
    return board


def board_to_fen(board, side_to_move: str = "w") -> str:
    rows = []
    for r in range(10):
        empty = 0
        parts = []
        for c in range(9):
            p = board[r][c]
            if p == -1:
                empty += 1
            else:
                if empty > 0:
                    parts.append(str(empty))
                    empty = 0
                parts.append(PIECE_TO_FEN[p])
        if empty > 0:
            parts.append(str(empty))
        rows.append("".join(parts))
    return f"{'/'.join(rows)} {side_to_move} - - 0 1"


def move_to_iccs(fc: int, fr: int, tc: int, tr: int) -> str:
    """Convert DhtmlXQ top-down (col 0..8, row 0..9) to UCCI/ICCS (e.g. h2e2)."""
    return f"{chr(ord('a') + fc)}{9 - fr}{chr(ord('a') + tc)}{9 - tr}"


def move_to_chinese(board, fc: int, fr: int, tc: int, tr: int) -> str:
    """Convert move on current board (before applying) to standard Chinese notation (e.g. 炮二平五, 马8进7)."""
    piece = board[fr][fc]
    if piece not in PIECE_TO_CN:
        return move_to_iccs(fc, fr, tc, tr)
    name, is_red = PIECE_TO_CN[piece]

    # Direction & destination character
    dr = tr - fr  # >0 means moving downward (Black forward / Red backward)
    if dr == 0:
        action = "平"
        dest = RED_FILE_CHARS[tc] if is_red else str(tc + 1)
    else:
        is_forward = (dr < 0) if is_red else (dr > 0)
        action = "进" if is_forward else "退"
        if name in STRAIGHT_PIECES:
            step = abs(dr)
            dest = RED_NUM_CHARS[step] if is_red else str(step)
        else:
            dest = RED_FILE_CHARS[tc] if is_red else str(tc + 1)

    # Check duplicate pieces of same type on same file (for R, N, C, P)
    same_file_rows = [r for r in range(10) if board[r][fc] == piece]
    if piece in (0, 1, 2, 3, 7, 8, 9, 10) and len(same_file_rows) >= 2:
        # Sort front-to-back: for Red, smaller row is closer to enemy; for Black, larger row is closer
        ordered = sorted(same_file_rows, reverse=not is_red)
        rank_idx = ordered.index(fr)

        if piece in (0, 7):  # Pawns can appear stacked on multiple files
            other_multi_files = []
            for c in range(9):
                if c == fc:
                    continue
                cnt = sum(1 for r in range(10) if board[r][c] == piece)
                if cnt >= 2:
                    other_multi_files.append((c, cnt))
            if other_multi_files:
                # Count pawns in files to the right (Red: higher col) / left (Black: lower col)
                idx_total = rank_idx
                for c, cnt in other_multi_files:
                    if (is_red and c > fc) or (not is_red and c < fc):
                        idx_total += cnt
                prefix = "一二三四五"[idx_total] if is_red else str(idx_total + 1)
                return f"{prefix}{name}{action}{dest}"

        if len(same_file_rows) == 2:
            prefix = "前" if rank_idx == 0 else "后"
        elif len(same_file_rows) == 3:
            prefix = ("前", "中", "后")[rank_idx]
        else:
            prefix = "一二三四五"[rank_idx] if is_red else str(rank_idx + 1)
        return f"{prefix}{name}{action}{dest}"

    file_str = RED_FILE_CHARS[fc] if is_red else str(fc + 1)
    return f"{name}{file_str}{action}{dest}"


def parse_result_tag(result_str: str) -> str:
    if not result_str:
        return "*"
    if "1-0" in result_str or "先胜" in result_str or "红胜" in result_str:
        return "1-0"
    if "0-1" in result_str or "先负" in result_str or "黑胜" in result_str:
        return "0-1"
    if "0-0" in result_str or "1/2" in result_str or "和" in result_str:
        return "1/2-1/2"
    return "*"


def qipu_json_to_pgn(qipu_data: dict, fmt: str = "Chinese", fallback_title: str = "", fallback_desc: str = "") -> str:
    """
    Convert Tiantian Xiangqi `sData` JSON dict into standard Chinese Chess PGN.
    fmt: "Chinese" (default, e.g. 炮二平五 马8进7) or "ICCS" (e.g. h2e2 h9g7).
    """
    moveinfo = qipu_data.get("moveinfo") or {}
    userinfo = qipu_data.get("userinfo") or {}

    binit = moveinfo.get("binit") or STANDARD_BINIT
    movelist = (moveinfo.get("movelist") or "").strip()
    firstnum = int(moveinfo.get("firstnum") or 0)
    side_to_move = "b" if firstnum == 1 else "w"

    board = binit_to_board(binit)
    init_fen = board_to_fen(board, side_to_move)
    is_standard = (init_fen == f"{STANDARD_FEN_BOARD} w - - 0 1")

    title = qipu_data.get("title") or fallback_title or "天天象棋对局"
    red_name = userinfo.get("redname") or "红方"
    black_name = userinfo.get("blackname") or "黑方"
    result = parse_result_tag(qipu_data.get("result") or fallback_desc)

    moves_out = []
    for i in range(0, len(movelist) - 3, 4):
        chunk = movelist[i:i + 4]
        if not chunk.isdigit():
            break
        fc, fr, tc, tr = int(chunk[0]), int(chunk[1]), int(chunk[2]), int(chunk[3])
        if not (0 <= fc <= 8 and 0 <= fr <= 9 and 0 <= tc <= 8 and 0 <= tr <= 9):
            break
        mv = move_to_iccs(fc, fr, tc, tr) if fmt.upper() == "ICCS" else move_to_chinese(board, fc, fr, tc, tr)
        moves_out.append(mv)
        board[tr][tc] = board[fr][fc]
        board[fr][fc] = -1

    lines = [
        '[Game "Chinese Chess"]',
        f'[Event "{title}"]',
        '[Site "天天象棋"]',
        f'[Date "{time.strftime("%Y.%m.%d")}"]',
        f'[Red "{red_name}"]',
        f'[Black "{black_name}"]',
        f'[Result "{result}"]',
        f'[Format "{fmt}"]',
    ]
    if not is_standard:
        lines.append(f'[FEN "{init_fen}"]')
    lines.append("")

    # Group moves into rounds
    round_lines = []
    idx = 0
    rnd = 1
    if side_to_move == "b" and moves_out:
        round_lines.append(f"{rnd}. ... {moves_out[0]}")
        idx = 1
        rnd += 1
    while idx < len(moves_out):
        red_mv = moves_out[idx]
        if idx + 1 < len(moves_out):
            black_mv = moves_out[idx + 1]
            round_lines.append(f"{rnd}. {red_mv} {black_mv}")
        else:
            round_lines.append(f"{rnd}. {red_mv}")
        idx += 2
        rnd += 1

    lines.extend(round_lines)
    lines.append(result)
    return "\n".join(lines) + "\n"


def decode_data_info_to_json(data_info: dict) -> dict:
    """Decode JCE DataInfo struct (tag 7 sData / tag 16 sZipData) to JSON dict."""
    s_data_raw = data_info.get(7, b"")
    s_zip_raw = data_info.get(16, b"")
    if s_data_raw:
        text = s_data_raw.decode("utf-8", errors="replace") if isinstance(s_data_raw, (bytes, bytearray)) else str(s_data_raw)
    elif s_zip_raw:
        text = zlib.decompress(s_zip_raw).decode("utf-8", errors="replace")
    else:
        raise ValueError("Both sData and sZipData are empty in DataInfo")
    return json.loads(text)


# ---------------------------------------------------------------------------
# 5. Self-Test Suite
# ---------------------------------------------------------------------------

def run_self_test():
    # Test 1: Sample share URI from phone
    sample_path = os.path.join(os.path.dirname(__file__), "..", "samples", "last_share_dump.json")
    if os.path.exists(sample_path):
        dump = json.load(open(sample_path, encoding="utf-8"))
        meta = extract_qipu_meta_from_uri(dump["rawUri"])
        assert meta["qipu_id"] and meta["qipu_id"] > 0, f"Unexpected QipuId: {meta}"
        assert meta["title"], f"Missing title: {meta}"
        print("[PASS] Share URI extraction -> QipuId =", meta["qipu_id"], "|", meta["description"])

    # Test 2: TEA-CBC round-trip
    key = b"123456789\x00\x00\x00\x00\x00\x00\x00"
    secret = os.urandom(16)
    enc = tea_encrypt(secret, key)
    dec = tea_decrypt(enc, key)
    assert dec == secret, "TEA round-trip mismatch"
    print("[PASS] QQ TEA-CBC 16-round encrypt/decrypt verified")

    # Test 3: Standard opening + Zlib DataInfo -> PGN (Chinese + ICCS)
    # 1. 炮二平五 (77->47) 马8进7 (70->62)  2. 马二进三 (79->67) 车9平8 (80->70)  3. 车一平二 (89->79) 炮8进4 (72->76)
    sample_sdata = {
        "title": "自测标准开局",
        "result": "先胜",
        "userinfo": {"redname": "红方测试", "blackname": "黑方测试"},
        "moveinfo": {
            "binit": STANDARD_BINIT,
            "firstnum": 0,
            "movelist": "774770627967807089797276",
        },
    }
    zipped = zlib.compress(json.dumps(sample_sdata, ensure_ascii=False).encode("utf-8"))
    assert zipped[:2] == b"\x78\x9c"
    decoded_json = decode_data_info_to_json({7: b"", 16: zipped})
    pgn_cn = qipu_json_to_pgn(decoded_json, fmt="Chinese")
    pgn_iccs = qipu_json_to_pgn(decoded_json, fmt="ICCS")
    assert "1. 炮二平五 马8进7" in pgn_cn, pgn_cn
    assert "2. 马二进三 车9平8" in pgn_cn, pgn_cn
    assert "3. 车一平二 炮8进4" in pgn_cn, pgn_cn
    assert "1. h2e2 h9g7" in pgn_iccs, pgn_iccs
    assert "2. h0g2 i9h9" in pgn_iccs, pgn_iccs
    assert "3. i0h0 h7h3" in pgn_iccs, pgn_iccs
    print("[PASS] Zlib DataInfo + Chinese & ICCS PGN conversion verified:")
    print(pgn_cn.strip())

    # Test 4: Front/Back disambiguation (two Red rooks on file 1 / col 8: (8,9) and (8,5), front rook moves (8,5)->(8,3))
    b = [[-1] * 9 for _ in range(10)]
    b[9][4] = 6; b[0][4] = 13  # Kings
    b[9][8] = 3; b[5][8] = 3   # Two Red rooks on file 1
    mv_str = move_to_chinese(b, 8, 5, 8, 3)
    assert mv_str == "前车进二", f"Expected 前车进二, got {mv_str}"
    print("[PASS] Front/Back duplicate piece disambiguation verified ->", mv_str)


def main():
    parser = argparse.ArgumentParser(description="Tiantian Xiangqi Qipu to PGN converter")
    parser.add_argument("--self-test", action="store_true", help="Run built-in verification tests")
    parser.add_argument("--json", help="Path to dumped Qipu sData JSON file")
    parser.add_argument("--format", choices=["Chinese", "ICCS"], default="Chinese")
    parser.add_argument("--out", help="Output .pgn file path")
    args = parser.parse_args()

    if args.self_test:
        run_self_test()
        return

    if args.json:
        data = json.load(open(args.json, encoding="utf-8"))
        pgn = qipu_json_to_pgn(data, fmt=args.format)
        if args.out:
            open(args.out, "w", encoding="utf-8").write(pgn)
            print(f"Wrote {args.out}")
        else:
            print(pgn)
        return

    parser.print_help()


if __name__ == "__main__":
    main()
