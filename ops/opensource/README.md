# Fixed-commit source export

This Python standard-library tool creates a **new directory** containing only exact,
reviewed paths from one Git commit. It reads both the rules and file bytes from Git
objects at that commit. Staged, unstaged, untracked files, the current branch, Git
attributes, checkout filters and CRLF conversion cannot change the result. It does
not create a repository, contact a remote, push, or publish anything.
Every Git invocation explicitly disables lazy fetching. In a partial/promisor
clone, all reviewed commits, trees, rules and content blobs must already be local;
a missing required object aborts the export without invoking the promisor remote.

## Reviewed application source candidate

`manifest.json` selects exact product source, build definitions, contracts, tests,
synthetic protocol fixtures and public documentation. Private deployment templates,
production records, protocol research and history remain excluded. The first-party
copyright signature is cyPeng, license Apache-2.0, and destination repository
`pcy630/agentsCommander-public`. The source candidate's clean-build and privacy
review must pass before publication. A source selection does not establish Docker
installation support or final binary/image license completeness.

Each new path requires an explicit manifest change and review. Entries require
`path`, `purpose`, and `review`; the manifest requires `schemaVersion: 1`, a nonempty
`policyVersion`, and a nonempty `files` list. Paths are exact NFC POSIX file paths,
never directories, globs, or prefix grants. A file newly added beside an approved
file is excluded until independently approved. Review text documents the decision;
the tool does not infer legal clearance or scan arbitrary source text for secrets.

## Export and verify

Requirements: Python 3.10+ and Git with `rev-parse --show-object-format` and
`--no-lazy-fetch` (older Git fails closed on the unsupported flag). Final
atomic directory publication supports Windows and Linux (`renameat2` required on
Linux). Both Windows and Linux must be tested for the selected release; a pass on
one platform does not establish support for the other.

After committing the reviewed manifest and source files together, use the complete
lowercase object ID of that commit (40 hex characters for SHA-1 repositories, 64
for SHA-256). Branches, tags, abbreviated hashes and non-commit objects are refused.
The manifest option is a repository-relative path, not a working-tree filename.

```text
python ops/opensource/export_source.py --repo SOURCE_REPO --commit FULL_SHA --manifest ops/opensource/manifest.json --out NEW_PUBLIC_DIR --receipt PRIVATE_RECEIPT.json
python ops/opensource/export_source.py --verify NEW_PUBLIC_DIR
python -m unittest discover -s ops/opensource -p 'test_*.py'
```

The output must not exist, including an empty directory. Its parent must already
exist; the output must be outside the source repository and every `.git` directory.
All Git entries and rules are prevalidated before staging. Files are written into
a new staging directory in the output's parent, verified, then atomically renamed
without replacing an existing destination. An I/O failure removes only that staging
directory and any private receipt created by that attempt. Existing directories
and receipts are never overwritten. Do not use a destination whose parent can be
maliciously replaced while the tool runs; abrupt process termination or machine
failure can leave a recognizable `.opensource-stage-*` directory for manual cleanup.

The output is exactly the approved files plus `.opensource-export.json`. This
deterministic UTF-8 metadata contains exporter version, rule path/version/SHA256,
each file's path/Git mode/size/SHA256 and a hash of the canonical content inventory.
There are no timestamps, private source commit IDs, source paths, private remote
URLs, branch names, unapproved path inventories, Git objects or history in generated
public metadata. Source text itself still requires human privacy/license review.

The optional receipt is a separately specified **private** new file outside the
output. Keep it in private storage, never copy it into a public checkout or image.
It records the private source commit, rule hash, public metadata hash, output path
and number of unapproved Git entries. POSIX creation uses mode `0600`; on Windows,
the parent directory's ACL governs privacy. Receipt creation or final publish
failure aborts the export and cleans the attempt's files.

## Verification boundaries

`--verify` checks exact file and directory sets, bytes, size, SHA256, metadata
structure/inventory hash and modes; it rejects added empty directories too. It
refuses symbolic links and junctions. If the rule file itself was exported, its
hash, policy version and approved paths are also checked against the metadata.
Git symlinks, submodules, LFS pointers, reserved Windows path aliases, case-folding
collisions, traversal paths and known private directory components are refused at
export time. The manifest is an allowlist, not a general secret detector.

On POSIX, files must have exactly `0644` or `0755` according to their Git mode;
metadata must be `0644`. Windows cannot faithfully represent POSIX executable bits.
Windows verification checks regular files, contents and writable attributes and
retains the authoritative Git mode in metadata; it prints that executable-bit
verification still needs Linux. To transfer a Windows export to Linux, apply the
reviewed metadata modes and run verification on Linux before release. Windows
verification does not establish Linux execution-mode correctness.

Checksums detect drift relative to the exported metadata; they are not signatures.
An attacker who changes files and metadata together can fabricate a new matching
inventory. Keep the private receipt's metadata hash or an independently trusted
reviewed metadata hash as the provenance anchor. No network/authenticity claim is
made by `--verify` alone.

## First publication and later public PRs

For the first public repository, independently review the candidate, verify it,
then initialize a fresh Git repository in that candidate. Do not copy `.git`, refs,
objects, private parents or private author history. Record the resulting public
root commit against the private receipt in a private ledger. Publication requires
separate approval of repository identity, licensing and release contents.

For later releases, export another fixed reviewed commit to a new candidate,
compare its exact inventory against the previous approved public inventory, and
apply additions/changes to a new branch of the public repository. Produce and
review an explicit deletion list; do not silently retain removed public files or
delete unrelated community work. Do not overlay private history or force-push.

Before merging that public PR, inspect community changes since the previous public
baseline. Review conflicts and upstream applicable community fixes into the
private source deliberately, including tests, security and third-party license
evidence. Re-export the reviewed fixed commit, verify its hashes and modes, and
check that accepted community work survived the resulting candidate. The exporter
does not perform public PR merges, history rewriting or community reconciliation.
