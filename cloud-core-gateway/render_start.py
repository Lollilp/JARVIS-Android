"""Render runtime bootstrap. The build machine never opens the ledger."""

import os
from pathlib import Path
import resource

from gateway import Ledger, main as serve

MOUNT = Path("/var/data")


def prepare_ledger(mount, provision, upstream, paid_switch, mountinfo):
    if str(mount) not in {line.split()[4] for line in mountinfo.splitlines() if len(line.split()) > 5}:
        raise SystemExit("Persistent Render disk not mounted at /var/data.")
    database = mount / "jarvis-lab.sqlite3"
    marker = mount / ".jarvis-ledger-provisioned"
    if provision == "initial-mock":
        if upstream != "mock" or paid_switch != "disabled":
            raise SystemExit("Ledger provisioning requires mock mode and disabled paid API.")
        if not marker.exists():
            if database.exists():
                raise SystemExit("Unexpected existing ledger without provisioning marker.")
            with marker.open("x", encoding="ascii") as marker_file:
                marker_file.write("v1\n")
                marker_file.flush()
                os.fsync(marker_file.fileno())
            directory = os.open(mount, os.O_RDONLY | os.O_DIRECTORY)
            try:
                os.fsync(directory)
            finally:
                os.close(directory)
            Ledger.initialize(database)
    elif provision != "no":
        raise SystemExit("Invalid ledger provisioning setting.")
    if not marker.is_file() or not database.is_file() or database.is_symlink() or marker.is_symlink():
        raise SystemExit("Existing Render budget ledger missing. Refusing to start.")
    return database


def render_main():
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    os.environ["LAB_DB"] = str(prepare_ledger(
        MOUNT,
        os.environ.get("LAB_PROVISION_LEDGER", "no"),
        os.environ.get("LAB_UPSTREAM", "mock"),
        os.environ.get("LAB_ENABLE_PAID_API", "disabled"),
        Path("/proc/self/mountinfo").read_text(encoding="utf-8"),
    ))
    serve()


if __name__ == "__main__":
    render_main()
