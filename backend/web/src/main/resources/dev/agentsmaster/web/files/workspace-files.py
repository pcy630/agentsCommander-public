"""Linux workspace reader. Root and descendants are acquired solely via retained directory fds."""
import base64
import errno
import os
import stat
import struct
import sys

MAX_BYTES = 104857600
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC
FILE_FLAGS = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC
out = sys.stdout.buffer


class Rejected(Exception):
    pass


def text(value):
    out.write((value + "\n").encode("ascii"))
    out.flush()


def decode(value):
    return base64.b64decode(value, validate=True).decode("utf-8")


def parts(value):
    if not value:
        return []
    result = value.split("/")
    if any(not p or p in (".", "..") or p.lower() == ".git" or "\\" in p or "\0" in p for p in result):
        raise Rejected("INVALID_PATH")
    return result


def descend(parent, components, handles):
    for component in components:
        # Each acquisition is relative to a retained parent, including ancestors above the project.
        parent = os.open(component, DIR_FLAGS, dir_fd=parent)
        handles.append(parent)
    return parent


def identity(info):
    return info.st_dev, info.st_ino, info.st_mode, info.st_size, info.st_mtime_ns, info.st_ctime_ns


def listing(root, relative):
    handles = []
    try:
        directory = descend(root, parts(relative), handles)
        with os.scandir(directory) as entries:
            for entry in entries:
                if entry.name.lower() == ".git":
                    continue
                kind, size = "UNAVAILABLE", 0
                try:
                    info = entry.stat(follow_symlinks=False)
                    if stat.S_ISDIR(info.st_mode):
                        kind = "DIRECTORY"
                    elif stat.S_ISREG(info.st_mode):
                        kind, size = "FILE", info.st_size
                    encoded = base64.b64encode(entry.name.encode("utf-8")).decode("ascii")
                except (OSError, UnicodeError):
                    # Undecodable POSIX names cannot be represented by the API's Unicode paths.
                    encoded = base64.b64encode(entry.name.encode("utf-8", "replace")).decode("ascii")
                    kind = "UNAVAILABLE"
                text("ENTRY\t%s\t%s\t%d" % (encoded, kind, size))
        text("DONE")
    finally:
        for handle in reversed(handles):
            os.close(handle)


def copy_file(root, relative):
    handles = []
    try:
        names = parts(relative)
        if not names:
            raise Rejected("INVALID_PATH")
        directory = descend(root, names[:-1], handles)
        # O_NONBLOCK makes even a FIFO swapped at this exact open return immediately.
        file = os.open(names[-1], FILE_FLAGS, dir_fd=directory)
        handles.append(file)
        before = os.fstat(file)
        if not stat.S_ISREG(before.st_mode):
            raise Rejected("INVALID_PATH")
        text("FILE\t%d" % before.st_size)
        if sys.stdin.buffer.readline(16) != b"COPY\n":
            return
        total, error = 0, None
        try:
            while True:
                block = os.read(file, 16384)
                if not block:
                    break
                total += len(block)
                if total > MAX_BYTES:
                    raise Rejected("DOWNLOAD_LIMIT_EXCEEDED")
                out.write(struct.pack("!i", len(block)))
                out.write(block)
            if total != before.st_size or identity(before) != identity(os.fstat(file)):
                raise Rejected("FILES_CHANGED")
        except Rejected as failure:
            error = str(failure)
        except OSError:
            error = "FILES_UNAVAILABLE"
        out.write(struct.pack("!i", 0))
        text("ERR\t" + error if error else "DONE")
    finally:
        for handle in reversed(handles):
            os.close(handle)


def main():
    handles = []
    try:
        root_name = decode(sys.argv[1])
        if not root_name.startswith("/") or os.path.normpath(root_name) != root_name:
            raise Rejected("INVALID_PATH")
        # '/' is the trusted starting handle; no realpath/check-then-reopen sequence exists.
        anchor = os.open("/", DIR_FLAGS)
        handles.append(anchor)
        root = descend(anchor, root_name.split("/")[1:] if root_name != "/" else [], handles)
        text("READY")
        while True:
            command = sys.stdin.buffer.readline(32769)
            if not command:
                return
            if len(command) > 32768 or not command.endswith(b"\n"):
                raise Rejected("INVALID_PATH")
            operation, encoded = command[:-1].decode("ascii").split("\t", 1)
            relative = decode(encoded)
            if operation == "LIST":
                listing(root, relative)
            elif operation == "OPEN":
                copy_file(root, relative)
            else:
                raise Rejected("INVALID_PATH")
    except Rejected as failure:
        text("ERR\t" + str(failure))
    except OSError as failure:
        code = "FILES_NOT_FOUND" if failure.errno == errno.ENOENT else (
            "INVALID_PATH" if failure.errno in (errno.ELOOP, errno.ENOTDIR) else "FILES_UNAVAILABLE")
        text("ERR\t" + code)
    finally:
        for handle in reversed(handles):
            os.close(handle)


if __name__ == "__main__":
    main()
