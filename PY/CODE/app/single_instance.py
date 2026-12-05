"""
single_instance.py
-------------------
Only one copy of the app may run per computer: two copies would share the same outbox file and the same settings and fight
over them. The first copy takes a local TCP port (127.0.0.1 only, nothing leaves the computer); a second copy finds the
port taken and is refused with a message. The operating system frees the port when the process ends, even after a crash.
"""

from __future__ import annotations

import socket
import sys
from typing import Optional

from app.logger import get_logger

log = get_logger(__name__)

DEFAULT_PORT = 47653
_held: Optional[socket.socket] = None       # kept for the life of the process


def acquire(port: int = DEFAULT_PORT) -> bool:
    """True when this process is now the only copy; False when another copy already holds the port."""
    global _held
    if _held is not None:
        return True
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        s.bind(("127.0.0.1", port))          # no SO_REUSEADDR on purpose: a second bind must fail
        s.listen(1)
    except OSError:
        s.close()
        return False
    _held = s
    return True


def release() -> None:
    global _held
    s, _held = _held, None
    if s is not None:
        try:
            s.close()
        except OSError:
            pass


MESSAGE = ("Central Command is already running on this computer.\n\n"
           "Switch to its window. If you cannot see a window, the old copy is stuck in the background: "
           "end 'python.exe' in Task Manager, then start the app again.")


def tell_user(message: str = MESSAGE) -> None:
    """Shows the refusal where the owner will see it: a message box on Windows, the terminal everywhere."""
    print(message, file=sys.stderr)
    if sys.platform.startswith("win"):
        try:
            import ctypes
            ctypes.windll.user32.MessageBoxW(0, message, "Central Command", 0x30)   # 0x30 = warning icon
        except Exception:  # noqa: BLE001
            log.exception("Could not show the already-running message")
