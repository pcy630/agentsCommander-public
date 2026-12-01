"""Linux-only deterministic native syscall schedules; no fake file reads or replacement fstat."""
import base64
import importlib.util
import io
import os
from pathlib import Path
import sys

source, temporary = sys.argv[1:]
spec = importlib.util.spec_from_file_location("workspace_reader", source)
reader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reader)
original_open = os.open


def execute(root, selection, opener):
    previous_in, previous_argv = sys.stdin, sys.argv
    result = io.BytesIO()
    reader.out = result
    sys.argv = [source, base64.b64encode(str(root).encode()).decode()]
    command = b"OPEN\t" + base64.b64encode(selection.encode()) + b"\nCOPY\n"
    sys.stdin = io.TextIOWrapper(io.BytesIO(command))
    os.open = opener
    try:
        reader.main()
    finally:
        os.open = original_open
        sys.stdin, sys.argv = previous_in, previous_argv
    return result.getvalue()


base = Path(temporary)
ancestor = base / "root-ancestor"
root = ancestor / "project"
root.mkdir(parents=True)
outside = base / "outside"
(outside / "project").mkdir(parents=True)
(outside / "project" / "a.txt").write_text("outside")
saved = base / "saved-ancestor"


def replace_root_at_open(path, flags, *args, **kwargs):
    if path == "root-ancestor":
        ancestor.rename(saved)
        ancestor.symlink_to(outside, target_is_directory=True)
    return original_open(path, flags, *args, **kwargs)


result = execute(root, "a.txt", replace_root_at_open)
assert result == b"ERR\tINVALID_PATH\n", result
ancestor.unlink()
saved.rename(ancestor)

sub = root / "sub"
sub.mkdir()
(sub / "a.txt").write_text("inside")
(outside / "a.txt").write_text("outside")
saved_sub = root / "saved-sub"


def replace_ancestor_at_leaf_open(path, flags, *args, **kwargs):
    if path == "a.txt":
        sub.rename(saved_sub)
        sub.symlink_to(outside, target_is_directory=True)
        try:
            descriptor = original_open(path, flags, *args, **kwargs)
        finally:
            sub.unlink()
            saved_sub.rename(sub)
        return descriptor
    return original_open(path, flags, *args, **kwargs)


result = execute(root, "sub/a.txt", replace_ancestor_at_leaf_open)
assert result == b"READY\nFILE\t6\n\x00\x00\x00\x06inside\x00\x00\x00\x00DONE\n", result

fifo = root / "fifo.txt"
fifo.write_text("regular before open")


def replace_regular_with_fifo(path, flags, *args, **kwargs):
    if path == "fifo.txt":
        fifo.unlink()
        os.mkfifo(fifo)
    return original_open(path, flags, *args, **kwargs)


result = execute(root, "fifo.txt", replace_regular_with_fifo)
assert result == b"READY\nERR\tINVALID_PATH\n", result
fifo.unlink()
# A subsequent real read still works after all failed opens have unwound and closed their handles.
assert b"inside" in execute(root, "sub/a.txt", original_open)
print("3 real Linux race schedules passed")
