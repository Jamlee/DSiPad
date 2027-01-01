"""Lease locks for shared DSiPad resources, stored in the OS temp directory.

One lock file per resource under `<temp>/dsipad-locks/`, so every worktree and agent on this
machine sees the same lock without any repo-local path. Resources:
  - device: phone, iPad, lab AVD, Mac simulator, device-level gates
  - git-admin: `git worktree add/remove`, branch delete, prune, remote branch delete
  - workspace: one worktree or the main checkout (path defaults to the current directory)

Stdlib only, Python 3.
"""

import argparse
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

LOCK_ROOT = Path(tempfile.gettempdir()) / "dsipad-locks"
RESOURCES = ("device", "git-admin", "workspace")


def _lock_path(resource, path=None):
    if resource not in RESOURCES:
        raise ValueError("unknown resource %r; choose one of %s" % (resource, ", ".join(RESOURCES)))
    if resource == "workspace":
        target = str(Path(path or os.getcwd()).resolve())
        digest = hashlib.sha1(os.path.normcase(target).encode("utf-8")).hexdigest()[:12]
        return LOCK_ROOT / ("workspace-%s.lock" % digest), target
    return LOCK_ROOT / ("%s.lock" % resource), None


def _read(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _holder_text(holder, path=None):
    if not holder:
        target = (" [%s]" % path) if path else ""
        return "unreadable lock file" + target
    target = (" [%s]" % holder.get("target")) if holder.get("target") else ""
    return "held by %s (%s) in %s since %s%s" % (
        holder.get("owner"), holder.get("purpose"), holder.get("worktree"),
        holder.get("acquired"), target)


def _expired(holder):
    expires = holder.get("expires_epoch") if holder else None
    return not isinstance(expires, (int, float)) or time.time() > expires


def acquire(resource, owner, purpose, ttl, path=None):
    lock_file, target = _lock_path(resource, path)
    lock_file.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "resource": resource,
        "owner": owner,
        "purpose": purpose,
        "worktree": os.getcwd(),
        "target": target,
        "acquired": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "expires_epoch": time.time() + ttl,
    }
    for _ in range(2):
        try:
            fd = os.open(str(lock_file), os.O_CREAT | os.O_EXCL | os.O_WRONLY)
        except FileExistsError:
            holder = _read(lock_file)
            if _expired(holder):
                try:
                    lock_file.unlink()
                except FileNotFoundError:
                    pass
                continue
            print("busy: %s" % _holder_text(holder, target))
            return 3
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(payload, stream)
        suffix = (" [%s]" % target) if target else ""
        print("acquired: %s (%s)%s" % (owner, purpose, suffix))
        return 0
    print("race: could not acquire %s" % resource)
    return 3


def release(resource, owner, path=None):
    lock_file, target = _lock_path(resource, path)
    holder = _read(lock_file)
    if holder is None and not lock_file.exists():
        print("free: no %s lease to release" % resource)
        return 0
    if not holder or holder.get("owner") != owner:
        print("refused: %s" % _holder_text(holder, target))
        return 4
    try:
        lock_file.unlink()
    except FileNotFoundError:
        pass
    print("released: %s (%s)" % (owner, resource))
    return 0


def status(resource=None, path=None):
    if resource is not None:
        lock_file, target = _lock_path(resource, path)
        entries = [(lock_file, target)]
    else:
        entries = [(p, None) for p in sorted(LOCK_ROOT.glob("*.lock"))]
        if not entries:
            print("free")
            return 0
    busy = False
    for lock_file, target in entries:
        if not lock_file.exists():
            if resource is not None:
                print("free: %s" % resource)
            continue
        holder = _read(lock_file)
        if holder and _expired(holder):
            print("expired: %s" % _holder_text(holder, target))
        else:
            busy = True
            print("busy: %s" % _holder_text(holder, target))
    return 3 if busy else 0


def run(resource, owner, purpose, ttl, command, path=None):
    code = acquire(resource, owner, purpose, ttl, path)
    if code != 0:
        return code
    try:
        return subprocess.call(command)
    finally:
        release(resource, owner, path)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Lease locks for shared DSiPad resources")
    sub = parser.add_subparsers(dest="cmd", required=True)
    for name in ("acquire", "run"):
        p = sub.add_parser(name)
        p.add_argument("--resource", required=True, choices=RESOURCES)
        p.add_argument("--owner", required=True)
        p.add_argument("--purpose", default="")
        p.add_argument("--ttl", type=int, default=3600)
        p.add_argument("--path", help="workspace path (defaults to the current directory)")
        if name == "run":
            p.add_argument("command", nargs=argparse.REMAINDER)
    p = sub.add_parser("release")
    p.add_argument("--resource", required=True, choices=RESOURCES)
    p.add_argument("--owner", required=True)
    p.add_argument("--path", help="workspace path (defaults to the current directory)")
    p = sub.add_parser("status")
    p.add_argument("--resource", choices=RESOURCES)
    p.add_argument("--path", help="workspace path (defaults to the current directory)")
    args = parser.parse_args(argv)
    if args.cmd == "acquire":
        return acquire(args.resource, args.owner, args.purpose, args.ttl, args.path)
    if args.cmd == "release":
        return release(args.resource, args.owner, args.path)
    if args.cmd == "status":
        return status(args.resource, args.path)
    command = list(args.command)
    if command and command[0] == "--":
        command = command[1:]
    if not command:
        parser.error("run needs a command after --")
    return run(args.resource, args.owner, args.purpose, args.ttl, command, args.path)


if __name__ == "__main__":
    sys.exit(main())
