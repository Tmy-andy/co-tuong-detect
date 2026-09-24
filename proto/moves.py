# Lọc state ổn định (vote đa số theo ô) và suy nước đi từ chuỗi state
from collections import Counter, deque
import board


def vote(states, min_agree):
    # Mode theo từng ô, phiếu UNKNOWN chỉ tính khi không có phiếu thật; None nếu có ô không đạt min_agree
    out = []
    for r in range(board.RANKS):
        row = []
        for f in range(board.FILES):
            votes = [s[r][f] for s in states if s[r][f] != board.UNKNOWN]
            if not votes:
                row.append(board.UNKNOWN)
                continue
            code, n = Counter(votes).most_common(1)[0]
            if n < min(min_agree, len(votes)) or (len(votes) < min_agree and n < len(votes)):
                return None
            row.append(code)
        out.append(tuple(row))
    return tuple(out)


class MoveTracker:
    def __init__(self, window=3, min_agree=2, max_ply=4, resync_after_sec=3.0, resync_after_states=3, log=print):
        self.window = deque(maxlen=window)
        self.long_window = deque(maxlen=12)     # cửa sổ dài để lập state đầu tiên khi tay che rải rác
        self.min_agree = min_agree
        self.max_ply = max_ply
        self.resync_after = resync_after_sec
        self.resync_after_states = resync_after_states
        self.log = log
        self.committed = None
        self.side = None            # None = chưa biết lượt (video bắt đầu giữa ván)
        self.last_stable = None
        self.pending = None         # (state, t_first_seen) state ổn định chưa giải thích được
        self.unexplained = 0        # số state ổn định liên tiếp không giải thích được
        self.unexplained_since = None
        self.moves = []
        self.events = []
        self.history = []           # (state, số nước đã ghi) sau mỗi lần commit
        self.since_resync = 0       # số nước hợp lệ kể từ resync gần nhất (0 = state chưa được luật kiểm chứng)

    def _sides_to_try(self):
        return [self.side] if self.side else [board.RED, board.BLACK]

    def feed(self, t, state):
        self.window.append(state)
        self.long_window.append(state)
        if len(self.window) < self.window.maxlen:
            return
        if self.committed is None and len(self.long_window) >= 6:
            first = vote(self.long_window, 3)
            if first is not None and self._unknown_ok(first):
                stable = tuple(tuple("" if x == board.UNKNOWN else x for x in row) for row in first)
                self.window.clear()
                self.window.extend([stable] * self.window.maxlen)
        stable = vote(self.window, self.min_agree)
        if stable is None or stable == self.last_stable:
            if stable is not None and self.unexplained_since is not None and t - self.unexplained_since >= self.resync_after                     and not board.matches(self.committed, stable) and not self._only_vanished(stable):
                self._resync(t, stable, "quá lâu không giải thích được")
            return
        self.last_stable = stable
        if self.committed is None:
            if any(board.UNKNOWN in row for row in stable):
                return
            self.committed = stable
            self.side = board.RED if stable == board.initial_state() else None
            self.since_resync = 3 if self.side else 0     # thế khởi đầu coi như đã kiểm chứng
            self.history.append((stable, 0, self.side))
            self.log(f"[{t:7.1f}s] state đầu tiên{' = thế khởi đầu' if self.side else ' (giữa ván, chưa rõ lượt)'}")
            return
        if board.matches(self.committed, stable):
            self.pending, self.unexplained, self.unexplained_since = None, 0, None
            return
        for ply in range(1, self.max_ply + 1):
            for side in self._sides_to_try():
                seq = board.find_sequence(self.committed, stable, side, max_ply=ply)
                if seq:
                    new = self.committed
                    for _, mv in seq:
                        new = board.apply(new, mv)
                    self._commit(t, new, seq, "" if ply == 1 else f"{ply}-ply")
                    return
        if self.pending is None or self.pending[0] != stable:
            self.pending = (stable, t)
            d = board.diff_cells(self.committed, stable)
            self.log(f"[{t:7.1f}s]   ? {len(d)} ô khác: " + " ".join(
                f"{board.move_str(((f, r), (f, r)))[:2]}:{self.committed[r][f] or '.'}>{stable[r][f] or '.'}" for f, r in d[:12]))
        if self._only_vanished(stable):
            return              # chỉ có quân biến mất = bị che, không đếm
        if self.unexplained_since is None:
            self.unexplained_since = t
        n_now = sum(1 for row in stable for x in row if x and x != board.UNKNOWN)
        n_com = sum(1 for r in range(board.RANKS) for f in range(board.FILES)
                    if self.committed[r][f] and stable[r][f] != board.UNKNOWN)
        if n_now >= n_com:      # thiếu quân = có thể đang che, chỉ resync theo thời gian
            self.unexplained += 1
        if self.unexplained >= self.resync_after_states or t - self.unexplained_since >= self.resync_after:
            self._resync(t, stable, f"{self.unexplained} state, {t - self.unexplained_since:.1f}s")

    @staticmethod
    def _unknown_ok(state):
        # Bỏ qua dải biên bị khuất (cột 0/8 hoặc hàng 0/9 có ≥8 ô không rõ), phần còn lại ≤2 ô không rõ
        unk = {(f, r) for r in range(board.RANKS) for f in range(board.FILES) if state[r][f] == board.UNKNOWN}
        for f in (0, board.FILES - 1):
            col = {(f, r) for r in range(board.RANKS)}
            if len(unk & col) >= 8:
                unk -= col
        for r in (0, board.RANKS - 1):
            row = {(f, r) for f in range(board.FILES)}
            if len(unk & row) >= 7:
                unk -= row
        return len(unk) <= 2

    def _only_vanished(self, state):
        d = board.diff_cells(self.committed, state)
        return all(self.committed[r][f] and not state[r][f] for f, r in d)

    def _resync(self, t, state, why):
        n = len(board.diff_cells(self.committed, state))
        state = board.fill_unknown(state, self.committed)
        back = next((k for st, k, side in reversed(self.history) if st == state), None)
        self.events.append(dict(t=round(t, 2), type="resync", diff=n, why=why, back_to=back))
        if back is not None:
            self.side = next(side for st, k, side in self.history if k == back)
            self.log(f"[{t:7.1f}s] RESYNC ({why}): quay về thế sau nước {back}")
        else:
            self.side = None
            self.log(f"[{t:7.1f}s] RESYNC ({why}): {n} ô khác — nhận state mới")
        self.committed = state
        self.since_resync = 0
        self.pending, self.unexplained, self.unexplained_since = None, 0, None

    def _commit(self, t, state, seq, note):
        for side, mv in seq:
            self.moves.append(dict(t=round(t, 2), side=side, move=mv, iccs=board.move_str(mv), note=note))
            self.log(f"[{t:7.1f}s] {len(self.moves):3d}. {side} {board.move_str(mv)} {note}")
        self.committed = state
        self.since_resync += len(seq)
        self.side = board.other(seq[-1][0])
        self.history.append((state, len(self.moves), self.side))
        self.pending, self.unexplained, self.unexplained_since = None, 0, None
