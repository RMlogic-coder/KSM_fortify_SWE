"""Shared helper for tests that need a TaskStore: a store on the in-memory Firebase tree, already on layout v2.
Nothing here touches the network, the real config folder or the owner's data."""
from pathlib import Path

from app.cloud_sync import MemoryTreeCloud
from app.data_store import TaskStore


def make_store(tmp_path, cloud=None, schema=2, name="t", start=True, **kw):
    """A TaskStore with its own queue and cache files under `tmp_path`. `schema=None` leaves Firebase without a layout
    version (the 'migration needed' case). Runs in the foreground (`background=False`) so tests are deterministic."""
    cloud = cloud if cloud is not None else MemoryTreeCloud()
    if schema is not None:
        cloud.set("ksm/meta/schema", schema)
    opts = dict(queue_path=Path(tmp_path) / f"{name}_queue.json", cache_path=Path(tmp_path) / f"{name}_cache.json",
                background=False, retry_s=None, watch_s=None)
    opts.update(kw)
    store = TaskStore(cloud=cloud, **opts)
    if start:
        store.start()
    return store
