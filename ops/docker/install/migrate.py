#!/usr/bin/env python3
"""One-shot migration stage: run the application's own `--migrate` contract and pass stdout through.

The wrapper exists so an install/upgrade stage never has to know the jar name, the JVM flags or the
database descriptor path; the vocabulary (`--expected-from`, `--expected-to`, `--db-config`) is the
one `dev.agentsmaster.persistence.release.MigrationMaintenance` already froze.

Why there is no separate `--migrate validate` probe first (the two options the plan allowed):

* `MigrationMaintenance` is idempotent at the target. With `current == expected-to` it validates the
  applied checksums and prints `MIGRATION_MIGRATE_OK schema=... from=N to=N` without running any DDL,
  so "the schema is already there, do not migrate again" is exactly what `--migrate migrate` does;
* a schema that is neither `expected-from` nor `expected-to` is refused by the same command with
  `schema_version_mismatch expected=... actual=...`, which is the single refusal vocabulary the rest
  of the deployment reads.

Probing first would add a second connection and a second JVM start for the same answer, and would
turn a real refusal into a wrapper-invented one. This decision belongs to R5's migration stage; if
the Java contract ever changes, this docstring is the thing to re-read.

stdin/stdout/stderr are inherited, so the operator sees the frozen `MIGRATION_*` line exactly once,
and the exit code is the JVM's own (any non-zero is a failure).
"""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

import layout

DEFAULT_EXPECTED_FROM = "0"
VERSION = re.compile(r"[0-9]{1,4}")
JVM_FLAGS = ("-XX:+ExitOnOutOfMemoryError",)


USAGE = ("usage: migrate.py [--db-config PATH] [--expected-from N] [--expected-to N] "
         "[--java PATH] [--jar PATH]\n"
         "environment: AGENTSMASTER_DB_CONFIG, AGENTSMASTER_MIGRATION_FROM, "
         "AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION\n")


class Usage(Exception):
    """A refusal caused by the invocation or the environment, before the JVM is started."""

    def __init__(self, reason):
        self.reason = reason
        super().__init__(reason)


class Options:
    """The resolved migration stage: where the descriptor is, which versions, and which JVM."""

    __slots__ = ("db_config", "expected_from", "expected_to", "java", "jar")

    def __init__(self, db_config, expected_from, expected_to, java, jar):
        self.db_config = db_config
        self.expected_from = expected_from
        self.expected_to = expected_to
        self.java = java
        self.jar = jar


def setting(env, name, default=""):
    return (env.get(name) or "").strip() or default


def parse(argv, env):
    """Resolve `--expected-from/--expected-to/--db-config/--java/--jar` from argv over the env."""
    values = {
        "--db-config": setting(env, "AGENTSMASTER_DB_CONFIG", layout.DB_PROPERTIES),
        "--expected-from": setting(env, "AGENTSMASTER_MIGRATION_FROM", DEFAULT_EXPECTED_FROM),
        "--expected-to": setting(env, "AGENTSMASTER_RELEASE_EXPECTED_SCHEMA_VERSION", None),
        "--java": setting(env, "AGENTSMASTER_JAVA") or shutil.which("java")
                  or layout.JAVA_FALLBACK,
        "--jar": setting(env, "AGENTSMASTER_APP_JAR", layout.APP_JAR),
    }
    index = 0
    while index < len(argv):
        if argv[index] not in values or index + 1 >= len(argv):
            raise Usage("MIGRATE_ARGUMENTS_INVALID")
        values[argv[index]] = argv[index + 1]
        index += 2
    if values["--expected-to"] is None:
        try:
            values["--expected-to"] = layout.release_schema_version()
        except ValueError as failure:
            raise Usage(str(failure)) from failure
    for key in ("--expected-from", "--expected-to"):
        if not VERSION.fullmatch(values[key]):
            raise Usage("MIGRATE_VERSION_INVALID " + key)
    descriptor = Path(values["--db-config"])
    if not descriptor.is_absolute():
        raise Usage("MIGRATE_DB_CONFIG_NOT_ABSOLUTE")
    if not descriptor.is_file():
        raise Usage("MIGRATE_DB_CONFIG_MISSING")
    return Options(str(descriptor), values["--expected-from"], values["--expected-to"],
                   values["--java"], values["--jar"])


def build_command(options):
    """The exact argv: the application's migrate subcommand, nothing in between."""
    return [options.java, *JVM_FLAGS, "-jar", options.jar,
            "--migrate", "migrate",
            "--db-config", options.db_config,
            "--expected-from", options.expected_from,
            "--expected-to", options.expected_to]


def run(options, runner=None):
    """Start the JVM with inherited stdio and return its exit code."""
    execute = subprocess.run if runner is None else runner
    completed = execute(build_command(options))
    code = getattr(completed, "returncode", 1)
    return code if isinstance(code, int) and code >= 0 else 1


def main(argv=None, env=None, runner=None, err=None, out=None):
    args = list(sys.argv[1:] if argv is None else argv)
    environment = dict(os.environ if env is None else env)
    failure_stream = sys.stderr if err is None else err
    output = sys.stdout if out is None else out
    if args in (["--help"], ["-h"]):
        print(USAGE, end="", file=output)
        return 0
    try:
        options = parse(args, environment)
    except Usage as refusal:
        print("migrate refused: " + refusal.reason, file=failure_stream)
        return 2
    try:
        return run(options, runner)
    except OSError as refusal:
        print("migrate refused: MIGRATE_JAVA_UNAVAILABLE (%s)" % refusal, file=failure_stream)
        return 2


if __name__ == "__main__":
    sys.exit(main())
