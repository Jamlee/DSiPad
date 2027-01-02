"""Hold the resource leases a DSiPad script needs, and pass held leases to child processes.

The lock implementation lives with the `resource-lock` skill. This module only loads it, skips
resources an ancestor process already holds (`DSIPAD_LEASES`), and releases what it acquired.
"""

import importlib.util
import os
import sys
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LEASE_PY = ROOT / ".agents" / "skills" / "resource-lock" / "scripts" / "lease.py"
HELD_ENV = "DSIPAD_LEASES"
OWNER_ENV = "DSIPAD_LEASE_OWNER"
_API = None


class Busy(RuntimeError):
    """Another process holds a resource this run needs."""


def api():
    global _API
    if _API is None:
        spec = importlib.util.spec_from_file_location("dsipad_lease", str(LEASE_PY))
        module = importlib.util.module_from_spec(spec)
        sys.modules["dsipad_lease"] = module
        spec.loader.exec_module(module)
        _API = module
    return _API


def held():
    return set(filter(None, os.environ.get(HELD_ENV, "").split(",")))


def _owner():
    owner = os.environ.get(OWNER_ENV)
    if not owner:
        owner = "dsipad-%d" % os.getpid()
        os.environ[OWNER_ENV] = owner
    return owner


@contextmanager
def hold(resources, purpose="", ttl=7200):
    """Acquire resources not already held by an ancestor, release them on exit."""
    names = api().expand_resources(resources)
    skip = held()
    need = [name for name in names if name not in skip]
    if not need:
        yield
        return
    owner = _owner()
    if api().acquire_many(need, owner, purpose, ttl) != 0:
        raise Busy("resource busy: %s is held by another run; not starting (%s)"
                   % (", ".join(need), purpose))
    previous = os.environ.get(HELD_ENV)
    os.environ[HELD_ENV] = ",".join(sorted(skip | set(need)))
    try:
        yield
    finally:
        if previous is None:
            os.environ.pop(HELD_ENV, None)
        else:
            os.environ[HELD_ENV] = previous
        api().release_many(need, owner)
