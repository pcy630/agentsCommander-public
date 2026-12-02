# agentsCommander

个人自托管的 agent 工作台：在一个实例中管理项目、会话、任务执行、文件与运行日志。每套实例仅供一人使用，工作台账户使用密码和 TOTP；上游 CLI 使用实例使用者自己的账户。

## Docker 安装（Linux/amd64）

准备 Docker Engine 24+、Docker Compose v2+、Buildx、Python 3、OpenSSL、curl 和 sudo。使用一个空目录运行以下命令。安装器从 Docker Hub 下载，安装包会校验固定版本的应用、网关和数据库镜像。

```sh
archive=agentscommander-0.1.0-linux-amd64-install.tar.gz
docker run --rm --network none --platform linux/amd64 \
  fish630/agentscommander:installer-0.1.0@sha256:a3c1cf2c40b9158e01377c2aa6abc67613e1386fd3aeed6973efd2962c6d4775 > "$archive" &&
  printf '%s  %s\n' 9285a7d9f6ddbea62eb2b4ee2a61bdef4e42d9b8b8b167e98d2bd5350c982ea2 "$archive" | sha256sum --check --strict - &&
  tar -xzf "$archive" &&
  (cd agentscommander-0.1.0-install && sh setup.sh)
```

启动后打开 `http://127.0.0.1:8080`。按安装包中的 `docs/INSTALL.zh-CN.md` 注册主机，设置管理员密码和 TOTP。完整安装提供 Codex、DeepSeek Harness 和 CodeBuddy。CodeBuddy 在安装时从官方 npm 源取得，三个 CLI 均使用你自己的账号。[Docker Hub](https://hub.docker.com/r/fish630/agentscommander) · [0.1.0 安装包、校验文件和第三方对应源码](https://github.com/pcy630/agentsCommander-public/releases/tag/v0.1.0)

## 开发与验证

构建版本以 `pom.xml`、Maven wrapper、`frontend/package.json`、`frontend/pnpm-lock.yaml` 和 `contracts/tooling-lock.json` 为准。Java 使用 21，Maven wrapper 固定 3.9.16；前端工具要求的 Node 版本见 `frontend/package.json`。

```sh
./mvnw --batch-mode test
cd frontend
pnpm install --frozen-lockfile
pnpm test
pnpm typecheck
pnpm contracts:check
pnpm build
pnpm test:e2e
```

数据库集成测试需要独立 PostgreSQL 18.6 数据库及非超级用户，设置 `AGENTSMASTER_TEST_JDBC_URL`、`AGENTSMASTER_TEST_JDBC_USER`、`AGENTSMASTER_TEST_JDBC_PASSWORD` 后在根目录执行 `./mvnw --batch-mode verify`。测试会创建和清理临时 schema；只在专用测试库运行。

```sh
python3 -m unittest discover -s ops/release -p 'test_public_dependencies.py'
python3 -m unittest discover -s ops/opensource -p 'test_*.py'
python3 protocols/verify_public.py --root .
python3 -m unittest discover -s protocols -p 'test_*.py'
python3 ops/release/public_dependencies.py
```

部分进程、权限和 shell 验证需要 Linux；Windows 的跳过或 Git Bash 结果不能代替 Linux 容器验收。真实 CLI 验收是显式启用的独立测试，默认不调用上游服务；通过 `AGENTSMASTER_CODEX_EXECUTABLE`、`AGENTSMASTER_CODEBUDDY_EXECUTABLE` 指定安装位置。

## 公开发行边界

源码导出工具从固定 commit 导出逐文件审查的应用、构建定义、测试和合成协议 fixture。每个新增文件都需要明确纳入清单。[导出说明](ops/opensource/README.md)

`dependencies.lock.json` 只记录公开构建依据与发行接口；原 `versions.lock.yaml` 保留为私有生产账本，不进入新的发行包。变更依赖后运行 `python3 ops/release/public_dependencies.py --write` 并审查差异。

第一方代码使用 [Apache-2.0](LICENSE)，版权署名为 cyPeng。第三方材料见 [第三方清单](THIRD_PARTY_NOTICES.md)。贡献与安全报告分别见 [CONTRIBUTING.md](CONTRIBUTING.md) 和 [SECURITY.md](SECURITY.md)。
