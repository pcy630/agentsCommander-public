#!/bin/sh
# CI-only fallback for immutable-object export tests; installs into a new user-owned prefix.
set -eu
if [ "$#" -ne 1 ]; then echo 'usage: install-export-git.sh ABSOLUTE_NEW_PREFIX' >&2; exit 2; fi
prefix=$1
case "$prefix" in /*) ;; *) echo 'absolute prefix required' >&2; exit 2 ;; esac
case "$prefix" in /|*[!A-Za-z0-9_./-]*) echo 'unsupported prefix' >&2; exit 2 ;; esac
if [ -e "$prefix" ] || [ -L "$prefix" ]; then echo 'prefix already exists; refusing to overwrite' >&2; exit 2; fi
version=2.56.0
archive_sha=26c56c296b38c0695b26fa95f475f1d01704d2d38e73465ca30b0b2f5dc789d3
# Official release checksum: https://mirrors.edge.kernel.org/pub/software/scm/git/sha256sums.asc
work=$(mktemp -d "${TMPDIR:-/tmp}/agentscommander-export-git-XXXXXX")
case "$work" in "${TMPDIR:-/tmp}"/agentscommander-export-git-*) ;; *) exit 2 ;; esac
trap 'rm -rf -- "$work"' EXIT HUP INT TERM
curl --fail --location --retry 3 --connect-timeout 20 --max-time 1800 \
  --output "$work/git.tar.xz" "https://www.kernel.org/pub/software/scm/git/git-$version.tar.xz"
printf '%s  %s\n' "$archive_sha" "$work/git.tar.xz" | sha256sum --check --strict
tar --extract --xz --file "$work/git.tar.xz" --directory "$work"
make -C "$work/git-$version" -j2 prefix="$prefix" NO_RUST=YesPlease NO_GETTEXT=YesPlease NO_TCLTK=YesPlease all
make -C "$work/git-$version" prefix="$prefix" NO_RUST=YesPlease NO_GETTEXT=YesPlease NO_TCLTK=YesPlease install
"$prefix/bin/git" --version
"$prefix/bin/git" --no-lazy-fetch --version
