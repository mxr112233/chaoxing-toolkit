"""Runtime compatibility helpers for the vendored upstream scripts."""


def prepare_upstream() -> None:
    """Keep upstream loguru imports working in restricted Windows environments.

    The vendored logger configures loguru with enqueue=True. On Windows that
    creates a multiprocessing pipe, which some sandbox tokens reject with
    PermissionError before any login request is sent. Loguru is already
    thread-safe without enqueue, so disable its background queue.
    """
    try:
        from loguru._logger import Logger
    except ImportError:
        return
    if getattr(Logger, "_superstar_no_enqueue", False):
        return

    original_add = Logger.add

    def add_without_enqueue(self, *args, **kwargs):
        kwargs["enqueue"] = False
        return original_add(self, *args, **kwargs)

    Logger.add = add_without_enqueue
    Logger._superstar_no_enqueue = True
