# A local image registry for development

This is **not** part of the supported installation path ([install.md](install.md)). It describes one
developer workstation running Docker Desktop, used to keep the two product images in a named local
registry instead of retagging loose `docker save` tarballs. Nothing here is a release gate.

The examples use a Linux container engine and a loopback registry that answers `GET /v2/` with HTTP 200.

## What it gives you

| Piece | Address | Why |
| --- | --- | --- |
| `registry:2` | `127.0.0.1:5000` | Stores the images; data lives in the named volume, not the container |
| `joxit/docker-registry-ui` | `127.0.0.1:5001` | Read/write browser view of tags and sizes |

Both ports bind loopback only. There is no authentication and no TLS: this registry is reachable by
whatever can already reach your loopback interface, so do not move it to `0.0.0.0` and do not treat it
as a mirror for a shared network.

## Create it

```bash
docker volume create agentsmaster-registry-data
docker network create agentsmaster-registry-net

# REGISTRY_STORAGE_DELETE_ENABLED is not the default: without it a manifest DELETE returns 405 and the
# UI's delete button cannot work.
docker run -d --name agentsmaster-registry --restart unless-stopped \
  --network agentsmaster-registry-net \
  -p 127.0.0.1:5000:5000 \
  -v agentsmaster-registry-data:/var/lib/registry \
  -e REGISTRY_STORAGE_DELETE_ENABLED=true \
  registry:2

# REGISTRY_URL is empty on purpose and the proxy variable does the work: registry:2 sends no CORS
# headers, so a browser on :5001 cannot fetch :5000 directly, and the container name does not resolve
# outside the Docker network. Letting the UI's own nginx proxy /v2/ makes every request same-origin.
docker run -d --name agentsmaster-registry-ui --restart unless-stopped \
  --network agentsmaster-registry-net \
  -p 127.0.0.1:5001:80 \
  -e REGISTRY_URL= \
  -e NGINX_PROXY_PASS_URL=http://agentsmaster-registry:5000 \
  -e REGISTRY_TITLE="Agents Master local registry" \
  -e SINGLE_REGISTRY=true \
  -e DELETE_IMAGES=true \
  -e CATALOG_ELEMENTS_LIMIT=1000 \
  joxit/docker-registry-ui:latest
```

Check that both answers are `200` and that the catalog is JSON:

```bash
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:5000/v2/
curl -s http://127.0.0.1:5000/v2/_catalog
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:5001/
```

`localhost:5000` and `127.0.0.1:5000` are exempt from the HTTPS requirement inside the Docker CLI, so
no `insecure-registries` entry is needed for them. Any other host name would need one.

## Build network settings

Docker Hub authorization and downloads inside a build are separate network paths. Check them
separately before changing the Docker Desktop configuration. `HTTP_PROXY` / `HTTPS_PROXY` build
arguments can configure apt, curl and npm, but Maven needs its own proxy settings.

The backend build accepts an optional BuildKit secret containing a standard Maven `settings.xml`:

```bash
docker build -f ops/docker/Dockerfile \
  --secret id=maven_settings,src=/path/to/settings.xml \
  -t agentscommander:local .
```

The file is mounted only while Maven runs and is not copied into an image layer. Without this secret,
Maven keeps its default settings. A build-specific proxy can keep the official repository URLs;
record the effective build arguments and source commit with the image evidence.

## Put the product images in it

The application Dockerfile uses the repository root as its context; the gateway uses
`ops/docker/gateway` as its context. The images are then tagged for the registry. Use the same tag for both, because the gateway copies its static root
out of the application image:

```bash
docker build -f ops/docker/Dockerfile -t agentscommander:local .
docker build -f ops/docker/gateway/Dockerfile --build-arg APP_IMAGE=agentscommander:local \
  -t agentscommander-gateway:local ops/docker/gateway

for image in agentscommander:local agentscommander-gateway:local; do
  docker tag "$image" "localhost:5000/agentsmaster/$image"
  docker push "localhost:5000/agentsmaster/$image"
done

curl -s http://127.0.0.1:5000/v2/agentsmaster/agentscommander/tags/list
```

Read the images back with the same names plus the registry host, and note that a read is not proof the
bytes came from the registry: Docker keeps the layers it already has. To prove the registry serves
them, remove the local tags first and pull again.

Docker 29 pushes OCI manifests. A `curl` that asks only for
`application/vnd.docker.distribution.manifest.v2+json` gets `404` even though the tag exists; send the
OCI media type, or both:

```bash
curl -s -H 'Accept: application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json' \
  -o /dev/null -w '%{http_code} %{content_type}\n' \
  http://127.0.0.1:5000/v2/agentsmaster/agentscommander/manifests/local
```

## Verify your local pair

After publishing both development images to your loopback registry, record the checked-out source
revision and inspect the pushed references:

```bash
git rev-parse HEAD
for image in agentscommander:local agentscommander-gateway:local; do
  docker image inspect --format '{{json .RepoDigests}}' "localhost:5000/agentsmaster/$image"
done
```

Use the registry's digest-qualified references when you need to pull the same manifests again.
An OCI manifest digest identifies the manifest bytes. Its `config.digest` field identifies the
image configuration bytes. Inspect the architecture, OS and root filesystem layers separately
when comparing a pulled image with your original build.

## Delete and clean up

A delete is by manifest digest, so every tag that points at that digest goes with it:

```bash
curl -s http://127.0.0.1:5000/v2/agentsmaster/agentscommander/tags/list
curl -s -X DELETE -o /dev/null -w '%{http_code}\n' \
  'http://127.0.0.1:5000/v2/agentsmaster/agentscommander/manifests/sha256:<digest>'
```

Removing the containers keeps the data, because the volume outlives them. Removing the volume is the
destructive step:

```bash
docker rm -f agentsmaster-registry-ui agentsmaster-registry
docker volume rm agentsmaster-registry-data      # drops every stored tag
```
