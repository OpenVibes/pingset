"""The database's connections: one per living thread, none left behind by threads that have ended."""

from __future__ import annotations

import os
import threading
from pathlib import Path

from pingset.db import Database


def _open_files() -> int:
    return len(os.listdir("/dev/fd"))


def _in_thread(fn) -> None:
    t = threading.Thread(target=fn)
    t.start()
    t.join()


def test_ended_threads_leave_no_open_files(tmp_path: Path) -> None:
    db = Database(tmp_path / "pingset.db")
    _in_thread(db.count_users)
    before = _open_files()
    for _ in range(60):
        _in_thread(db.count_users)
    assert _open_files() <= before + 2
    db.close()


def test_a_living_thread_keeps_its_connection(tmp_path: Path) -> None:
    db = Database(tmp_path / "pingset.db")
    opened, go_on, seen = threading.Event(), threading.Event(), []

    def worker() -> None:
        first = db.conn()
        opened.set()
        go_on.wait(10)
        seen.append(db.conn() is first and db.count_users() == 0)

    t = threading.Thread(target=worker)
    t.start()
    assert opened.wait(10)
    for _ in range(5):
        _in_thread(db.count_users)
    go_on.set()
    t.join()
    assert seen == [True]
    db.close()


def test_a_transaction_survives_other_threads_ending(tmp_path: Path) -> None:
    db = Database(tmp_path / "pingset.db")
    with db.tx():
        db.set_setting("a", "1")
        for _ in range(5):
            _in_thread(db.count_users)
        db.set_setting("b", "2")
    assert (db.get_setting("a"), db.get_setting("b")) == ("1", "2")
    db.close()
