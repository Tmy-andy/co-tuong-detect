# Luật cờ tướng: state 10x9, sinh nước đi, tìm nước đi giải thích chuyển đổi state
FILES, RANKS = 9, 10
RED, BLACK = "r", "b"

# Mã quân: đỏ in hoa, đen in thường; '' = ô trống
CLASS_TO_CODE = {
    "r_ju": "R", "r_ma": "H", "r_xiang": "E", "r_shi": "A", "r_shuai": "K", "r_pao": "C", "r_bing": "P",
    "b_ju": "r", "b_ma": "h", "b_xiang": "e", "b_shi": "a", "b_jiang": "k", "b_pao": "c", "b_zu": "p",
    "grid": "",
}
CODE_TO_CLASS = {v: k for k, v in CLASS_TO_CODE.items()}
CLASSES = sorted(CLASS_TO_CODE)

INITIAL = [
    list("rheakaehr"),
    list("........."),
    list(".c.....c."),
    list("p.p.p.p.p"),
    list("........."),
    list("........."),
    list("P.P.P.P.P"),
    list(".C.....C."),
    list("........."),
    list("RHEAKAEHR"),
]


def initial_state():
    return tuple(tuple("" if c == "." else c for c in row) for row in INITIAL)


def from_text(text):
    rows = [ln.strip() for ln in text.strip().splitlines() if ln.strip()]
    assert len(rows) == RANKS and all(len(r) == FILES for r in rows), "ref_state phải là 10 dòng x 9 ký tự"
    return tuple(tuple("" if c == "." else c for c in row) for row in rows)


def side_of(code):
    return RED if code.isupper() else BLACK


def other(side):
    return BLACK if side == RED else RED


def rotate180(state):
    return tuple(tuple(reversed(row)) for row in reversed(state))


def to_text(state):
    return "\n".join("".join(c or "." for c in row) for row in state)


def _in_palace(f, r, side):
    return 3 <= f <= 5 and ((7 <= r <= 9) if side == RED else (0 <= r <= 2))


def _own_half(r, side):
    return r >= 5 if side == RED else r <= 4


def _piece_moves(state, f, r):
    code = state[r][f]
    side = side_of(code)
    kind = code.upper()
    out = []

    def ok(f2, r2):
        return 0 <= f2 < FILES and 0 <= r2 < RANKS and (state[r2][f2] == "" or side_of(state[r2][f2]) != side)

    if kind == "K":
        for df, dr in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            f2, r2 = f + df, r + dr
            if ok(f2, r2) and _in_palace(f2, r2, side):
                out.append((f2, r2))
    elif kind == "A":
        for df, dr in ((1, 1), (1, -1), (-1, 1), (-1, -1)):
            f2, r2 = f + df, r + dr
            if ok(f2, r2) and _in_palace(f2, r2, side):
                out.append((f2, r2))
    elif kind == "E":
        for df, dr in ((2, 2), (2, -2), (-2, 2), (-2, -2)):
            f2, r2 = f + df, r + dr
            if ok(f2, r2) and _own_half(r2, side) and state[r + dr // 2][f + df // 2] == "":
                out.append((f2, r2))
    elif kind == "H":
        for df, dr, lf, lr in ((1, 2, 0, 1), (-1, 2, 0, 1), (1, -2, 0, -1), (-1, -2, 0, -1),
                               (2, 1, 1, 0), (2, -1, 1, 0), (-2, 1, -1, 0), (-2, -1, -1, 0)):
            f2, r2 = f + df, r + dr
            if ok(f2, r2) and state[r + lr][f + lf] == "":
                out.append((f2, r2))
    elif kind in ("R", "C"):
        for df, dr in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            f2, r2 = f + df, r + dr
            jumped = False
            while 0 <= f2 < FILES and 0 <= r2 < RANKS:
                target = state[r2][f2]
                if target == "":
                    if not jumped:
                        out.append((f2, r2))
                elif kind == "R":
                    if side_of(target) != side:
                        out.append((f2, r2))
                    break
                else:
                    if jumped:
                        if side_of(target) != side:
                            out.append((f2, r2))
                        break
                    jumped = True
                f2, r2 = f2 + df, r2 + dr
    elif kind == "P":
        fwd = -1 if side == RED else 1
        cands = [(f, r + fwd)]
        if not _own_half(r, side):
            cands += [(f + 1, r), (f - 1, r)]
        out = [(f2, r2) for f2, r2 in cands if ok(f2, r2)]
    return [((f, r), (f2, r2)) for f2, r2 in out]


def _kings_facing(state):
    cols = {}
    for r in range(RANKS):
        for f in range(FILES):
            if state[r][f] in ("K", "k"):
                cols.setdefault(f, []).append(r)
    for f, rs in cols.items():
        if len(rs) == 2:
            a, b = sorted(rs)
            if all(state[r][f] == "" for r in range(a + 1, b)):
                return True
    return False


def apply(state, move):
    (f1, r1), (f2, r2) = move
    rows = [list(row) for row in state]
    rows[r2][f2] = rows[r1][f1]
    rows[r1][f1] = ""
    return tuple(tuple(row) for row in rows)


def legal_moves(state, side):
    out = []
    for r in range(RANKS):
        for f in range(FILES):
            if state[r][f] and side_of(state[r][f]) == side:
                for mv in _piece_moves(state, f, r):
                    if not _kings_facing(apply(state, mv)):
                        out.append(mv)
    return out


UNKNOWN = "?"   # ô không quan sát được (bị che)


def diff_cells(a, b):
    # Ô khác nhau, bỏ qua ô UNKNOWN ở b
    return [(f, r) for r in range(RANKS) for f in range(FILES) if b[r][f] != UNKNOWN and a[r][f] != b[r][f]]


def matches(a, b):
    return not diff_cells(a, b)


def fill_unknown(obs, base):
    return tuple(tuple(base[r][f] if obs[r][f] == UNKNOWN else obs[r][f] for f in range(FILES)) for r in range(RANKS))


def find_move(src, dst, side):
    return (find_sequence(src, dst, side, 1) or [None])[0] and find_sequence(src, dst, side, 1)[0][1]


def find_sequence(src, dst, side, max_ply=2):
    # Chuỗi ≤ max_ply nước hợp lệ luân phiên biến src thành dst (ô UNKNOWN ở dst là wildcard);
    # từ ply 2 chỉ xét nước chạm ô khác biệt
    diff = set(diff_cells(src, dst))
    if not diff or len(diff) > 2 * max_ply:
        return None
    return _search(src, dst, side, max_ply, diff)


def _search(src, dst, side, ply, diff, mine=None, theirs=None):
    # mine/theirs = previous move of the side to move / of the opponent within this sequence
    left = len(diff_cells(src, dst))
    if left == 0:
        return []
    # A move changes exactly two cells, so more mismatches than 2 per remaining ply cannot be closed
    if left > 2 * ply:
        return None
    for mv in legal_moves(src, side):
        if mv[0] not in diff and mv[1] not in diff and (ply > 1 or True):
            continue
        # Undoing one's own previous move only pads the sequence
        if mine is not None and mv[0] == mine[1] and mv[1] == mine[0]:
            continue
        rest = _search(apply(src, mv), dst, other(side), ply - 1, diff, theirs, mv)
        if rest is not None:
            return [(side, mv)] + rest
    return None


def move_str(move):
    (f1, r1), (f2, r2) = move
    # ICCS: file a-i từ trái sang, rank 0-9 từ dưới (phía đỏ) lên
    return f"{chr(97 + f1)}{9 - r1}{chr(97 + f2)}{9 - r2}"
