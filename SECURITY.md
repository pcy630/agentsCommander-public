# Security reports

Do not post credentials, recovery codes, TOTP seeds, private project files or exploit details in a public issue. Use the repository's private vulnerability reporting channel when available. If it is not enabled, ask the maintainer for a private contact without including the vulnerability details. A public release requires this reporting channel to be configured.

This version targets one person controlling their own instance. The agent runtime executes that person's project commands; it is not an environment for hosting mutually untrusted users or arbitrary third-party code. CLI account authorization is separate from console authentication.

Docker support and its update policy remain under validation. No supported release window or patched container release is promised until a version is published. Keep the console reachable only through the explicitly configured local loopback entry or a configured HTTPS reverse proxy, and back up the original authentication key together with persistent data.
