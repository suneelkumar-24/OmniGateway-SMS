# Security Policy

## Reporting a Vulnerability

If you discover a security issue in OmniGateway SMS, please **do not** open a public issue with exploit details or real credentials.

Instead:
- Use GitHub's **Private Vulnerability Reporting** (Security tab → *Report a vulnerability*) if enabled on this repository, **or**
- Contact the repository maintainer directly through GitHub.

Include:
1. A short description of the issue.
2. Steps to reproduce (using dummy numbers and dummy tokens only).
3. Affected version (`versionName`, shown at the bottom of Settings).

## Deployment Security Reminders

- Always host your Portal API over **HTTPS (TLS)**.
- Never commit `keystore.properties`, `.jks`, `.keystore`, or `.env` files.
- Always generate a unique token per deployment and validate it with constant-time comparison.
- Rotate your portal token immediately if a connected device is lost or compromised.
