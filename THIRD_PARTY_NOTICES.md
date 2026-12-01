# Third-party materials

First-party license: Apache-2.0, copyright 2026 cyPeng. This license does not replace third-party licenses or notices.

The public source selection contains first-party synthetic protocol fixtures under `protocols/public/`. Their manifest records fixed provider versions and upstream reference URLs. Private protocol captures, copied SDK source, research schemas and types are excluded from this selection. Referencing an upstream protocol does not apply this project's license to upstream code.

| Material | Version authority | License / distribution handling |
| --- | --- | --- |
| Maven dependencies | Root and module POMs, public dependency lock | Retrieved by Maven; bundled JARs retain their upstream license/notice resources. Review the final binary inventory for each release. |
| Frontend dependencies | `frontend/package.json`, `frontend/pnpm-lock.yaml` | Runtime bundle notices are emitted into `frontend/dist/THIRD_PARTY_LICENSES.txt` by the production build and must accompany distributed assets. |
| QR generator `qrcode` | 1.5.4 | MIT; full notice retained in `docs/third-party/qrcode-LICENSE.txt` and in the frontend build's dependency notices. |
| Codex's pinned Ratatui source family | Codex 0.162.1 Cargo lock; Ratatui 0.30.2, macros 0.7.2 | Two distinct MIT texts retained in `docs/third-party/codex/ratatui-LICENSE` and `ratatui-macros-LICENSE`; exact source/version/hash mapping in that directory's `provenance.json`. These supplement upstream Codex notices for future binary distributions. |
| Agent CLIs redistributed inside the image | `ops/docker/probe/cli_compat/pins.json`: Codex 0.162.1 (+ `0.162.1-linux-x64`), CodeBuddy 2.164.0, DeepSeek Harness 0.2.1-rc.5 | Installed from verified npm tarballs only (`sha256` + npm `integrity`, `--ignore-scripts`). Each package's own licence text ships inside the installed tree at `/opt/cli/node_modules/<package>/LICENSE`; DeepSeek Harness and its ACP profile package (`@deepseek-ai/dsh`, `@deepseek-ai/dsh-acp`) are MIT and are two of those retained texts. `/opt/cli/package-lock.json` is shipped and `ops/docker/sbom.py` inventories the actual tree, refusing an image that lacks the harness packages, their licence texts or the notice files above. |
| Maven wrapper scripts | `.mvn/wrapper/maven-wrapper.properties`, `mvnw`, `mvnw.cmd` | Apache-2.0 notices remain in the wrapper scripts; the downloaded Maven archive is not copied into the source export. |
| Git source used only by exporter CI fallback | Exact release/checksum in `ops/ci/install-export-git.sh` | GPL-2.0; downloaded and built in CI, not bundled into the application source archive. |

The source archive does not bundle the upstream Codex, CodeBuddy or DeepSeek Harness CLI executables. The container image installs exactly the three pinned packages above from their verified tarballs; it must keep the licence texts those packages carry, and `ops/docker/sbom.py` fails the release when the inventory or those texts are missing. CLI package metadata alone is not sufficient clearance for a different artifact. Image redistribution remains part of the Docker release gate.

Public dependency pins detect build-input drift; they are not a complete SBOM or a license approval. Final binary/image releases need their own inventory and corresponding notices for the artifacts actually distributed.
