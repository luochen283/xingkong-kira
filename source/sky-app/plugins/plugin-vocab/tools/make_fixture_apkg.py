#!/usr/bin/env python3
"""生成测试夹具（不依赖 Anki）：

  src/test/resources/fixtures/legacy-sample.apkg     旧版格式（collection.anki21 模式 11 + 占位 collection.anki2 + JSON 媒体索引 + 媒体文件）
  src/test/resources/fixtures/latest-sample.apkg     新版格式（zstd 压缩的 collection.anki21b 模式 18 + protobuf 媒体索引 + 逐个 zstd 压缩的媒体 + meta）
  src/test/resources/fixtures/new-format.apkg        假的新版包（collection.anki21b 不是合法 zstd；用于"损坏"分支）
  src/test/resources/fixtures/sqlite/types-1024.db   各种序列类型 / 溢出页 / 多级 B 树 / rowid 别名 / WITHOUT ROWID 表
  src/test/resources/fixtures/sqlite/utf16le.db      UTF-16LE 文本编码
  src/test/resources/fixtures/zstd/*.zst + manifest.json
                                                     zstd 解码器的参考向量：原文由本文件与 Kotlin 测试里相同的确定性生成器产生
                                                     （manifest 记录 kind / seed / size / sha256），压缩由参考实现 libzstd（python zstandard）完成

内容是确定性的（固定随机种子），测试里的期望值与这里的常量一一对应。
用法：python3 -m venv .venv && .venv/bin/pip install zstandard && .venv/bin/python tools/make_fixture_apkg.py
"""
import hashlib
import io
import json
import os
import random
import sqlite3
import struct
import zipfile
import zlib

try:
    import zstandard
except ImportError:  # pragma: no cover
    raise SystemExit("需要 python 包 zstandard（参考压缩器）：pip install zstandard")

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURES = os.path.join(os.path.dirname(HERE), "src", "test", "resources", "fixtures")
CRT = 1_600_000_000  # 2020-09-13 12:26:40 UTC：集合创建时间（epoch 秒）
DAY = 86_400

MID_BASIC = 1600000000001
MID_JP = 1600000000002
MID_CLOZE = 1600000000003
DID_DEFAULT = 1
DID_JP = 1600000000101
DID_EN = 1600000000102
DID_FILTERED = 1600000000999
SEP = "\x1f"


def tiny_png() -> bytes:
    """1×1 的真实 PNG（宿主 MediaStore 会嗅探文件头）。"""
    def chunk(tag: bytes, body: bytes) -> bytes:
        return struct.pack(">I", len(body)) + tag + body + struct.pack(">I", zlib.crc32(tag + body) & 0xFFFFFFFF)
    ihdr = struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)
    raw = b"\x00\xff\x00\x00"
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


def fake_mp3(seed: int, size: int) -> bytes:
    rnd = random.Random(seed)
    return b"ID3\x04\x00\x00\x00\x00\x00\x00" + bytes(rnd.getrandbits(8) for _ in range(size - 10))


# ----------------------------------------------------------------------------
# protobuf 线格式（手工编码；只用到 varint 与变长字段）
# ----------------------------------------------------------------------------

def pb_varint(v: int) -> bytes:
    out = bytearray()
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def pb_uint(num: int, v: int) -> bytes:
    return pb_varint((num << 3) | 0) + pb_varint(v)


def pb_len(num: int, data: bytes) -> bytes:
    return pb_varint((num << 3) | 2) + pb_varint(len(data)) + data


def notetype_config(kind: int, css: str) -> bytes:
    # NotetypeConfig { Kind kind = 1; int32 sort_field_idx = 2; string css = 3; ... }（proto3 省略默认值）
    out = b""
    if kind:
        out += pb_uint(1, kind)
    out += pb_len(3, css.encode("utf-8"))
    return out


def media_entries(entries) -> bytes:
    # MediaEntries { repeated MediaEntry entries = 1 { string name = 1; uint32 size = 2; bytes sha1 = 3; optional string legacy_zip_filename = 4 } }
    out = b""
    for name, data in entries:
        out += pb_len(1, pb_len(1, name.encode("utf-8")) + pb_uint(2, len(data)) + pb_len(3, hashlib.sha1(data).digest()))
    return out


# ----------------------------------------------------------------------------
# 旧版（模式 11）
# ----------------------------------------------------------------------------

SCHEMA_11 = """
CREATE TABLE col (
    id              integer primary key,
    crt             integer not null,
    mod             integer not null,
    scm             integer not null,
    ver             integer not null,
    dty             integer not null,
    usn             integer not null,
    ls              integer not null,
    conf            text not null,
    models          text not null,
    decks           text not null,
    dconf           text not null,
    tags            text not null
);
CREATE TABLE notes (
    id              integer primary key,
    guid            text not null,
    mid             integer not null,
    mod             integer not null,
    usn             integer not null,
    tags            text not null,
    flds            text not null,
    sfld            integer not null,
    csum            integer not null,
    flags           integer not null,
    data            text not null
);
CREATE TABLE cards (
    id              integer primary key,
    nid             integer not null,
    did             integer not null,
    ord             integer not null,
    mod             integer not null,
    usn             integer not null,
    type            integer not null,
    queue           integer not null,
    due             integer not null,
    ivl             integer not null,
    factor          integer not null,
    reps            integer not null,
    lapses          integer not null,
    left            integer not null,
    odue            integer not null,
    odid            integer not null,
    flags           integer not null,
    data            text not null
);
CREATE TABLE revlog (
    id              integer primary key,
    cid             integer not null,
    usn             integer not null,
    ease            integer not null,
    ivl             integer not null,
    lastIvl         integer not null,
    factor          integer not null,
    time            integer not null,
    type            integer not null
);
CREATE TABLE graves (
    usn             integer not null,
    oid             integer not null,
    type            integer not null
);
CREATE INDEX ix_notes_usn on notes (usn);
CREATE INDEX ix_cards_usn on cards (usn);
CREATE INDEX ix_revlog_usn on revlog (usn);
CREATE INDEX ix_cards_nid on cards (nid);
CREATE INDEX ix_cards_sched on cards (did, queue, due);
CREATE INDEX ix_revlog_cid on revlog (cid);
CREATE INDEX ix_notes_csum on notes (csum);
"""


def models_json() -> str:
    def model(mid, name, fields, tmpl_names, mtype=0):
        return {
            "id": mid, "name": name, "type": mtype, "mod": CRT, "usn": -1, "sortf": 0, "did": DID_DEFAULT,
            "flds": [{"name": f, "ord": i, "sticky": False, "rtl": False, "font": "Arial", "size": 20, "media": []} for i, f in enumerate(fields)],
            "tmpls": [{"name": t, "ord": i, "qfmt": "{{%s}}" % fields[0], "afmt": "{{FrontSide}}<hr id=answer>{{%s}}" % fields[-1], "bqfmt": "", "bafmt": "", "did": None} for i, t in enumerate(tmpl_names)],
            "css": ".card { font-family: arial; }", "latexPre": "", "latexPost": "", "req": [[0, "all", [0]]], "tags": [], "vers": [],
        }
    return json.dumps({
        str(MID_BASIC): model(MID_BASIC, "Basic", ["Front", "Back"], ["Card 1"]),
        str(MID_JP): model(MID_JP, "日本語 単語", ["単語", "読み", "意味", "例文", "備考", "音声"], ["認識", "想起"]),
        str(MID_CLOZE): model(MID_CLOZE, "Cloze", ["Text", "Back Extra"], ["Cloze"], mtype=1),
    }, ensure_ascii=False)


def decks_json() -> str:
    def deck(did, name):
        return {"id": did, "name": name, "mod": CRT, "usn": -1, "lrnToday": [0, 0], "revToday": [0, 0], "newToday": [0, 0], "timeToday": [0, 0],
                "collapsed": False, "desc": "", "dyn": 0, "conf": 1, "extendNew": 10, "extendRev": 50}
    return json.dumps({
        str(DID_DEFAULT): deck(DID_DEFAULT, "Default"),
        str(DID_JP): deck(DID_JP, "日本語::N2 単語"),
        str(DID_EN): deck(DID_EN, "English Basic"),
    }, ensure_ascii=False)


def sample_notes(generated: int):
    """两种夹具共用的笔记：3 条日语、2 条英语、1 条填空 + N 条生成的。返回 (id, guid, mid, tags, flds)。"""
    notes = []
    long_memo = ("長い備考" * 1500) + "【END】"  # > 4096 字节 → 溢出页
    jp = [
        (1600000001001, "jpGuid0001", "n2 jlpt", ["勉強", "べんきょう", "<b>学习</b>；用功<br>&amp; study", "毎日<i>勉強</i>します。<img src=\"pic1.png\">", "", "[sound:oto1.mp3]"]),
        (1600000001002, "jpGuid0002", "n2", ["先生", "せんせい", "老师", "", "", "[sound:missing.mp3]"]),
        (1600000001003, "jpGuid0003", "", ["学校", "がっこう", "学校&nbsp;school", "学校へ行く。", long_memo, "[sound:oto2.mp3]"]),
    ]
    for nid, guid, tags, flds in jp:
        notes.append((nid, guid, MID_JP, tags, flds))
    notes.append((1600000002001, "enGuid0001", MID_BASIC, "", ["serendipity", "机缘巧合<br>the occurrence of events by chance"]))
    notes.append((1600000002002, "enGuid0002", MID_BASIC, "leech", ["ephemeral", "短暂的"]))
    notes.append((1600000003001, "clzGuid001", MID_CLOZE, "", ["The capital of France is {{c1::Paris}}.", "geography"]))
    for i in range(1, generated + 1):
        notes.append((1600000100000 + i, "gen%07d" % i, MID_BASIC, "generated", ["word%04d" % i, "meaning %04d" % i]))
    return notes


def sample_cards(generated: int):
    cards = []  # (id, nid, did, ord, type, queue, due, ivl, factor, reps, lapses, left, odue, odid, data)
    # 勉強：复习卡（有 4 条复习记录）+ 想起方向新卡
    cards.append((1600000001101, 1600000001001, DID_JP, 0, 2, 2, 5, 7, 2500, 4, 1, 0, 0, 0, json.dumps({"s": 12.5, "d": 5.2})))
    cards.append((1600000001102, 1600000001001, DID_JP, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, ""))
    # 先生：学习中（queue 1，due 为 epoch 秒），无复习记录 → 还原为新卡
    cards.append((1600000001201, 1600000001002, DID_JP, 0, 1, 1, CRT + 3 * DAY + 600, -600, 2500, 1, 0, 2001, 0, 0, ""))
    cards.append((1600000001202, 1600000001002, DID_JP, 1, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, ""))
    # 学校：暂停的复习卡，无复习记录、无 FSRS 数据 → 由 ivl / factor 合成
    cards.append((1600000001301, 1600000001003, DID_JP, 0, 2, -1, 30, 20, 2100, 6, 2, 0, 0, 0, ""))
    cards.append((1600000001302, 1600000001003, DID_JP, 1, 0, 0, 3, 0, 0, 0, 0, 0, 0, 0, ""))
    # English：serendipity 在筛选牌组里（odid 指向 English Basic），有复习记录（含一条手动调整）
    cards.append((1600000002101, 1600000002001, DID_FILTERED, 0, 2, 2, 9, 3, 2500, 2, 0, 0, 10, DID_EN, ""))
    cards.append((1600000002201, 1600000002002, DID_EN, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0, ""))
    cards.append((1600000003101, 1600000003001, DID_DEFAULT, 0, 0, 0, 5, 0, 0, 0, 0, 0, 0, 0, ""))
    for i in range(1, generated + 1):
        cards.append((1600000200000 + i, 1600000100000 + i, DID_EN, 0, 0, 0, 100 + i, 0, 0, 0, 0, 0, 0, 0, ""))
    return cards


def sample_revlog():
    base_ms = (CRT + 20 * DAY) * 1000
    return [
        # 勉強：学习 Good → 复习 Again → 重学 Good → 复习 Good
        (base_ms, 1600000001101, 3, -600, 0, 0, 8000, 0),
        (base_ms + 1 * DAY * 1000, 1600000001101, 1, -600, 1, 2500, 6000, 1),
        (base_ms + 1 * DAY * 1000 + 300_000, 1600000001101, 3, 1, -600, 2300, 4000, 2),
        (base_ms + 4 * DAY * 1000, 1600000001101, 3, 7, 1, 2300, 5000, 1),
        # serendipity：学习 Good、复习 Good，中间一条手动重排（type 4，ease 0）应被忽略
        (base_ms + 2 * DAY * 1000, 1600000002101, 3, -600, 0, 0, 7000, 0),
        (base_ms + 2 * DAY * 1000 + 60_000, 1600000002101, 0, 3, 1, 2500, 0, 4),
        (base_ms + 6 * DAY * 1000, 1600000002101, 3, 3, 1, 2500, 3000, 1),
    ]


def insert_rows(con, notes, cards, revlog) -> None:
    for nid, guid, mid, tags, flds in notes:
        con.execute(
            "INSERT INTO notes VALUES (?, ?, ?, ?, -1, ?, ?, ?, 0, 0, '')",
            (nid, guid, mid, CRT * 1000, " %s " % tags if tags else "", SEP.join(flds), flds[0]),
        )
    for c in cards:
        con.execute("INSERT INTO cards VALUES (?, ?, ?, ?, %d, -1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)" % (CRT * 1000), c)
    for r in revlog:
        con.execute("INSERT INTO revlog VALUES (?, ?, -1, ?, ?, ?, ?, ?, ?)", r)


def build_collection(path: str) -> dict:
    if os.path.exists(path):
        os.remove(path)
    con = sqlite3.connect(path)
    con.execute("PRAGMA page_size = 4096")
    con.executescript(SCHEMA_11)
    con.execute(
        "INSERT INTO col VALUES (1, ?, ?, ?, 11, 0, 0, 0, ?, ?, ?, ?, ?)",
        (CRT, CRT * 1000, CRT * 1000, json.dumps({"curDeck": DID_JP, "nextPos": 700, "activeDecks": [DID_JP]}), models_json(), decks_json(), "{}", "{}"),
    )
    notes = sample_notes(600)
    cards = sample_cards(600)
    revlog = sample_revlog()
    insert_rows(con, notes, cards, revlog)
    con.commit()
    con.execute("VACUUM")
    con.close()
    return {"notes": len(notes), "cards": len(cards), "revlog": len(revlog)}


def build_stub_anki2(path: str) -> None:
    if os.path.exists(path):
        os.remove(path)
    con = sqlite3.connect(path)
    con.executescript(SCHEMA_11)
    con.execute("INSERT INTO col VALUES (1, ?, ?, ?, 11, 0, 0, 0, '{}', ?, ?, '{}', '{}')",
                (CRT, CRT * 1000, CRT * 1000, json.dumps({str(MID_BASIC): {"id": MID_BASIC, "name": "Basic", "type": 0, "flds": [{"name": "Front", "ord": 0}, {"name": "Back", "ord": 1}], "tmpls": [{"name": "Card 1", "ord": 0}]}}), decks_json()))
    con.execute("INSERT INTO notes VALUES (1, 'stubGuid', ?, ?, -1, '', ?, 'upgrade', 0, 0, '')",
                (MID_BASIC, CRT * 1000, SEP.join(["Please update to the latest Anki version, then import the .colpkg/.apkg file again.", ""])))
    con.execute("INSERT INTO cards VALUES (1, 1, 1, 0, ?, -1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, '')", (CRT * 1000,))
    con.commit()
    con.close()


# ----------------------------------------------------------------------------
# 新版（模式 18 + zstd）
# ----------------------------------------------------------------------------

SCHEMA_18_EXTRA = """
CREATE TABLE deck_config (
  id integer PRIMARY KEY NOT NULL,
  name text NOT NULL COLLATE unicase,
  mtime_secs integer NOT NULL,
  usn integer NOT NULL,
  config blob NOT NULL
);
CREATE TABLE config (
  KEY text NOT NULL PRIMARY KEY,
  usn integer NOT NULL,
  mtime_secs integer NOT NULL,
  val blob NOT NULL
) without rowid;
CREATE TABLE fields (
  ntid integer NOT NULL,
  ord integer NOT NULL,
  name text NOT NULL COLLATE unicase,
  usn integer NOT NULL,
  config blob NOT NULL,
  PRIMARY KEY (ntid, ord)
) without rowid;
CREATE TABLE templates (
  ntid integer NOT NULL,
  ord integer NOT NULL,
  name text NOT NULL COLLATE unicase,
  mtime_secs integer NOT NULL,
  usn integer NOT NULL,
  config blob NOT NULL,
  PRIMARY KEY (ntid, ord)
) without rowid;
CREATE TABLE notetypes (
  id integer NOT NULL PRIMARY KEY,
  name text NOT NULL COLLATE unicase,
  mtime_secs integer NOT NULL,
  usn integer NOT NULL,
  config blob NOT NULL
);
CREATE TABLE decks (
  id integer PRIMARY KEY NOT NULL,
  name text NOT NULL COLLATE unicase,
  mtime_secs integer NOT NULL,
  usn integer NOT NULL,
  common blob NOT NULL,
  kind blob NOT NULL
);
CREATE TABLE tags (
  tag text NOT NULL PRIMARY KEY COLLATE unicase,
  usn integer NOT NULL
) without rowid;
CREATE INDEX idx_fields_name_ntid ON fields (name, ntid);
CREATE INDEX idx_templates_usn ON templates (usn);
CREATE INDEX idx_notetypes_usn ON notetypes (usn);
CREATE INDEX idx_decks_name ON decks (name);
"""


def build_collection_v18(path: str, generated: int) -> dict:
    if os.path.exists(path):
        os.remove(path)
    con = sqlite3.connect(path)
    con.create_collation("unicase", lambda a, b: (a > b) - (a < b))
    con.execute("PRAGMA page_size = 4096")
    con.executescript(SCHEMA_11 + SCHEMA_18_EXTRA)
    con.execute("INSERT INTO col VALUES (1, ?, ?, ?, 18, 0, 0, 0, ?, '', '', '', '')", (CRT, CRT * 1000, CRT * 1000, json.dumps({"curDeck": DID_JP})))
    notetypes = [
        (MID_BASIC, "Basic", 0, ["Front", "Back"], ["Card 1"]),
        (MID_JP, "日本語 単語", 0, ["単語", "読み", "意味", "例文", "備考", "音声"], ["認識", "想起"]),
        (MID_CLOZE, "Cloze", 1, ["Text", "Back Extra"], ["Cloze"]),
    ]
    for mid, name, kind, fields, templates in notetypes:
        con.execute("INSERT INTO notetypes VALUES (?, ?, ?, -1, ?)", (mid, name, CRT, notetype_config(kind, ".card { font-family: arial; }")))
        for i, f in enumerate(fields):
            con.execute("INSERT INTO fields VALUES (?, ?, ?, -1, ?)", (mid, i, f, pb_len(5, b"Arial") + pb_uint(6, 20)))
        for i, t in enumerate(templates):
            con.execute("INSERT INTO templates VALUES (?, ?, ?, ?, -1, ?)", (mid, i, t, CRT, pb_len(1, ("{{%s}}" % fields[0]).encode()) + pb_len(2, ("{{FrontSide}}<hr id=answer>{{%s}}" % fields[-1]).encode())))
    decks = [
        (DID_DEFAULT, "Default", pb_uint(1, 1), pb_len(1, b"")),
        (DID_JP, "日本語" + SEP + "N2 単語", pb_uint(1, 1), pb_len(1, b"")),
        (DID_EN, "English Basic", pb_uint(1, 1), pb_len(1, b"")),
        (DID_FILTERED, "筛选::到期", pb_uint(1, 1), pb_len(2, pb_uint(1, 1))),  # kind = filtered
    ]
    for did, name, common, kind in decks:
        con.execute("INSERT INTO decks VALUES (?, ?, ?, -1, ?, ?)", (did, name, CRT, common, kind))
    con.execute("INSERT INTO deck_config VALUES (1, 'Default', ?, -1, ?)", (CRT, pb_uint(1, 20)))
    con.execute("INSERT INTO config VALUES ('curDeck', -1, ?, ?)", (CRT, str(DID_JP).encode()))
    for tag in ["n2", "jlpt", "leech", "generated"]:
        con.execute("INSERT INTO tags VALUES (?, -1)", (tag,))
    notes = sample_notes(generated)
    cards = sample_cards(generated)
    revlog = sample_revlog()
    insert_rows(con, notes, cards, revlog)
    con.commit()
    con.execute("VACUUM")
    con.close()
    return {"notes": len(notes), "cards": len(cards), "revlog": len(revlog)}


# ----------------------------------------------------------------------------
# SQLite 解析器夹具
# ----------------------------------------------------------------------------

def build_types_db(path: str) -> None:
    if os.path.exists(path):
        os.remove(path)
    con = sqlite3.connect(path)
    con.execute("PRAGMA page_size = 1024")
    con.executescript("""
        CREATE TABLE t (id INTEGER PRIMARY KEY, i8 INTEGER, i16 INTEGER, i24 INTEGER, i32 INTEGER, i48 INTEGER, i64 INTEGER, f REAL, zero INTEGER, one INTEGER, txt TEXT, blob BLOB, nul TEXT);
        CREATE TABLE "quoted name" ([col a] TEXT, "col b" INTEGER, `col c` REAL, PRIMARY KEY ([col a]));
        CREATE TABLE many (id INTEGER PRIMARY KEY, payload TEXT NOT NULL);
        CREATE TABLE wr (a TEXT, b INTEGER, c REAL, PRIMARY KEY (b, a)) WITHOUT ROWID;
        CREATE TABLE wr_many (k INTEGER PRIMARY KEY, v TEXT) WITHOUT ROWID;
        CREATE TABLE wr_big (id INTEGER PRIMARY KEY, payload TEXT) WITHOUT ROWID;
        CREATE TABLE kv (key TEXT NOT NULL PRIMARY KEY, val BLOB) WITHOUT ROWID;
    """)
    con.execute("INSERT INTO t VALUES (7, -5, 300, -70000, 2000000000, 140000000000, -9007199254740993, 3.25, 0, 1, '中文 text', X'00FF10', NULL)")
    con.execute("INSERT INTO t VALUES (8, 127, -32768, 8388607, -2147483648, -140737488355328, 9223372036854775807, -1.5e300, 0, 1, '', X'', NULL)")
    con.execute("INSERT INTO t (id, txt) VALUES (9, ?)", ("overflow-" + ("x" * 5000) + "-end",))
    con.execute("INSERT INTO \"quoted name\" VALUES ('a', 1, 0.5)")
    rnd = random.Random(42)
    for i in range(1, 3001):
        con.execute("INSERT INTO many VALUES (?, ?)", (i, "row-%d-%s" % (i, "y" * rnd.randint(0, 40))))
    con.execute("INSERT INTO wr VALUES ('x', 2, 0.5)")
    con.execute("INSERT INTO wr VALUES ('y', 1, 1.5)")
    con.execute("INSERT INTO wr VALUES ('z', 1, 2.5)")
    for k in range(1, 3001):
        con.execute("INSERT INTO wr_many VALUES (?, ?)", (k, "v%d" % k))
    con.execute("INSERT INTO wr_big VALUES (1, ?)", ("big-" + ("q" * 6000) + "-end",))
    con.execute("INSERT INTO wr_big VALUES (2, 'small')")
    con.execute("INSERT INTO kv VALUES ('alpha', X'0102')")
    con.execute("INSERT INTO kv VALUES ('beta', NULL)")
    con.commit()
    con.execute("VACUUM")
    con.close()


def build_utf16_db(path: str) -> None:
    if os.path.exists(path):
        os.remove(path)
    con = sqlite3.connect(path)
    con.execute("PRAGMA encoding = 'UTF-16le'")
    con.executescript("CREATE TABLE u (id INTEGER PRIMARY KEY, s TEXT);")
    con.execute("INSERT INTO u VALUES (1, 'héllo 世界')")
    con.execute("INSERT INTO u VALUES (2, '')")
    con.commit()
    con.close()


# ----------------------------------------------------------------------------
# zstd 参考向量：确定性生成器（与 Kotlin 测试 ZstdFixtureData 完全一致）
# ----------------------------------------------------------------------------

MASK = 0xFFFFFFFF
WORDS = [
    "the", "of", "and", "to", "in", "a", "is", "that", "for", "it", "as", "was", "with", "be", "by", "on",
    "not", "he", "i", "this", "are", "or", "his", "from", "at", "which", "but", "have", "an", "had", "they", "you",
    "were", "their", "one", "all", "we", "can", "her", "has", "there", "been", "if", "more", "when", "will", "would", "who",
    "so", "no", "she", "other", "its", "may", "these", "than", "time", "learn", "word", "card", "review", "deck", "study", "memory",
]
assert len(WORDS) == 64


class XorShift:
    def __init__(self, seed: int):
        self.x = (seed & MASK) or 0x9E3779B9

    def next(self) -> int:
        x = self.x
        x ^= (x << 13) & MASK
        x ^= x >> 17
        x ^= (x << 5) & MASK
        self.x = x
        return x


def gen(kind: str, seed: int, size: int) -> bytes:
    r = XorShift(seed)
    out = bytearray()
    if kind == "random":
        return bytes(r.next() & 0xFF for _ in range(size))
    if kind == "zeros":
        return bytes(size)
    if kind == "lowentropy":
        return bytes(ord("a") + ((r.next() >> 1) % 4) for _ in range(size))
    if kind == "text":
        count = 0
        while len(out) < size:
            out += WORDS[(r.next() >> 1) % 64].encode("ascii")
            out += b"\n" if count % 11 == 10 else b" "
            count += 1
        return bytes(out[:size])
    if kind == "repeat":
        chunk = bytes(r.next() & 0xFF for _ in range(1000))
        for i in range(size):
            if i % 777 == 776:
                out.append(r.next() & 0xFF)
            else:
                out.append(chunk[i % 1000])
        return bytes(out)
    if kind == "structured":
        i = 0
        while len(out) < size:
            out += i.to_bytes(8, "little")
            out += r.next().to_bytes(4, "little")
            out += ((i * 2654435761) & MASK).to_bytes(4, "little")
            i += 1
        return bytes(out[:size])
    if kind == "mixed":
        kinds = ["random", "zeros", "lowentropy", "text", "repeat", "structured"]
        while len(out) < size:
            k = kinds[(r.next() >> 1) % 6]
            s = r.next()
            out += gen(k, s, min(4096, size - len(out)))
        return bytes(out)
    raise ValueError(kind)


ZSTD_CASES = [
    # name, kind, seed, size, level, checksum, content_size, mode
    ("empty", "zeros", 1, 0, 3, True, True, "oneshot"),
    ("one-byte", "random", 2, 1, 3, False, True, "oneshot"),
    ("tiny-text", "text", 3, 100, 1, False, True, "oneshot"),
    ("text-1023", "text", 4, 1023, 3, True, True, "oneshot"),
    ("text-1024", "text", 5, 1024, 3, False, True, "oneshot"),
    ("text-5000-nosize", "text", 6, 5000, 3, False, False, "oneshot"),
    ("random-70k", "random", 7, 70000, 3, True, True, "oneshot"),
    ("zeros-300k", "zeros", 8, 300000, 1, False, True, "oneshot"),
    ("lowentropy-200k", "lowentropy", 9, 200000, 9, True, True, "oneshot"),
    ("repeat-2m", "repeat", 10, 2200000, 3, True, True, "oneshot"),
    ("repeat-2m-l19", "repeat", 11, 2200000, 19, False, True, "oneshot"),
    ("structured-400k", "structured", 12, 400000, 6, True, True, "oneshot"),
    ("mixed-600k-l1", "mixed", 13, 600000, 1, False, True, "oneshot"),
    ("mixed-600k-l19", "mixed", 14, 600000, 19, True, True, "oneshot"),
    ("mixed-600k-l22", "mixed", 15, 600000, 22, False, False, "oneshot"),
    ("text-700k-stream", "text", 16, 700000, 3, True, False, "stream"),
    ("mixed-500k-stream-l19", "mixed", 17, 500000, 19, False, False, "stream"),
    ("multi-frame", "text", 18, 300000, 3, True, True, "multiframe"),
]


def build_zstd_vectors(out_dir: str) -> list:
    os.makedirs(out_dir, exist_ok=True)
    for f in os.listdir(out_dir):
        os.remove(os.path.join(out_dir, f))
    manifest = []
    for name, kind, seed, size, level, checksum, content_size, mode in ZSTD_CASES:
        data = gen(kind, seed, size)
        assert len(data) == size, (name, len(data))
        cctx = zstandard.ZstdCompressor(level=level, write_checksum=checksum, write_content_size=content_size)
        if mode == "oneshot":
            comp = cctx.compress(data)
        elif mode == "stream":
            cobj = cctx.compressobj()
            parts = []
            for i in range(0, len(data), 100_000):
                parts.append(cobj.compress(data[i:i + 100_000]))
                parts.append(cobj.flush(zstandard.COMPRESSOBJ_FLUSH_BLOCK))
            parts.append(cobj.flush())
            comp = b"".join(parts)
        elif mode == "multiframe":
            half = len(data) // 2
            skippable = struct.pack("<II", 0x184D2A53, 11) + b"skip-me-now"
            comp = skippable + cctx.compress(data[:half]) + cctx.compress(data[half:])
        else:
            raise ValueError(mode)
        with open(os.path.join(out_dir, name + ".zst"), "wb") as fh:
            fh.write(comp)
        manifest.append({
            "name": name, "kind": kind, "seed": seed, "size": size, "level": level,
            "checksum": checksum, "content_size": content_size, "mode": mode,
            "sha256": hashlib.sha256(data).hexdigest(), "compressed_size": len(comp),
        })
    with open(os.path.join(out_dir, "manifest.json"), "w", encoding="utf-8") as fh:
        json.dump(manifest, fh, indent=1)
    return manifest


# ----------------------------------------------------------------------------

def main() -> None:
    os.makedirs(os.path.join(FIXTURES, "sqlite"), exist_ok=True)
    tmp21 = os.path.join(FIXTURES, "_collection.anki21")
    tmp2 = os.path.join(FIXTURES, "_collection.anki2")
    tmp21b = os.path.join(FIXTURES, "_collection.anki21b.sqlite")
    stats = build_collection(tmp21)
    build_stub_anki2(tmp2)

    media_index = {"0": "oto1.mp3", "1": "pic1.png", "2": "unreferenced.mp3", "3": "oto2.mp3", "4": "huge.mp3"}
    media_files = {
        "0": fake_mp3(1, 3000),
        "1": tiny_png(),
        "2": fake_mp3(2, 500),
        "3": fake_mp3(3, 4200),
        "4": fake_mp3(4, 200_000),  # 测试里用较小的上限把它判成超限
    }
    apkg = os.path.join(FIXTURES, "legacy-sample.apkg")
    with zipfile.ZipFile(apkg, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(tmp2, "collection.anki2")
        z.write(tmp21, "collection.anki21")
        z.writestr("media", json.dumps(media_index, ensure_ascii=False))
        z.writestr("meta", pb_uint(1, 2))
        for name, data in media_files.items():
            z.writestr(name, data)
    os.remove(tmp21)

    # 新版：zstd 压缩的 collection.anki21b + protobuf 媒体索引（zstd）+ 逐个 zstd 压缩的媒体 + meta(version 3)，条目不再 deflate
    stats18 = build_collection_v18(tmp21b, 40)
    cctx = zstandard.ZstdCompressor(level=3)
    latest_media = [("oto1.mp3", media_files["0"]), ("pic1.png", media_files["1"]), ("oto2.mp3", media_files["3"]), ("huge.mp3", media_files["4"])]
    latest = os.path.join(FIXTURES, "latest-sample.apkg")
    with zipfile.ZipFile(latest, "w", zipfile.ZIP_STORED) as z:
        z.writestr("meta", pb_uint(1, 3))
        z.write(tmp2, "collection.anki2")
        with open(tmp21b, "rb") as fh:
            z.writestr("collection.anki21b", cctx.compress(fh.read()))
        z.writestr("media", cctx.compress(media_entries(latest_media)))
        for i, (_, data) in enumerate(latest_media):
            z.writestr(str(i), cctx.compress(data))
    os.remove(tmp21b)

    new_format = os.path.join(FIXTURES, "new-format.apkg")
    with zipfile.ZipFile(new_format, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(tmp2, "collection.anki2")
        z.writestr("collection.anki21b", b"\x28\xb5\x2f\xfd" + b"\x00" * 64)  # zstd 魔数 + 垃圾（损坏的新版包）
        z.writestr("media", b"\x28\xb5\x2f\xfd" + b"\x00" * 16)
        z.writestr("meta", pb_uint(1, 3))
    os.remove(tmp2)

    build_types_db(os.path.join(FIXTURES, "sqlite", "types-1024.db"))
    build_utf16_db(os.path.join(FIXTURES, "sqlite", "utf16le.db"))
    vectors = build_zstd_vectors(os.path.join(FIXTURES, "zstd"))

    for f in sorted(os.listdir(FIXTURES)):
        p = os.path.join(FIXTURES, f)
        if os.path.isfile(p):
            print("%-24s %8d bytes" % (f, os.path.getsize(p)))
    for f in sorted(os.listdir(os.path.join(FIXTURES, "sqlite"))):
        p = os.path.join(FIXTURES, "sqlite", f)
        print("sqlite/%-17s %8d bytes" % (f, os.path.getsize(p)))
    total = sum(v["compressed_size"] for v in vectors)
    print("zstd vectors: %d files, %d bytes compressed, libzstd %s" % (len(vectors), total, zstandard.ZSTD_VERSION))
    print("legacy collection stats:", stats, " latest collection stats:", stats18)


if __name__ == "__main__":
    main()
