# Security Policy

## Supported versions

Security fixes are prepared for the latest code on the `main` branch. Older releases are not guaranteed to receive security updates.

## Reporting a vulnerability

Please do not report exploitable vulnerabilities in public issues, discussions, screenshots or pull-request comments.

Use GitHub's **Report a vulnerability** flow for this repository (Security → Advisories → Report a vulnerability) when private vulnerability reporting is available. If GitHub does not offer that flow, contact the repository maintainer through the GitHub account [@M1ST0R](https://github.com/M1ST0R) and ask for a private reporting channel. Do not publish technical details until the maintainer has acknowledged the report.

Include the affected commit or release, platform, impact, minimal reproduction steps and any relevant sanitized logs. Do not send passwords, access tokens, account credentials, private game data or unredacted personal information.

## Scope

Reports are especially relevant for:
- unsafe handling of internal Android broadcasts, services, overlay or accessibility controls;
- arbitrary file writes, path traversal, unsafe update/package handling or dependency compromise;
- unintended external network access or leakage of local logs/configuration;
- privilege-boundary issues in the Windows UAC launch path.

HHT intentionally sends global keyboard and mouse input and captures the selected game window. Bugs in the intended automation behavior are not automatically security vulnerabilities, but reports involving unintended input outside the selected game or unauthorized capture should be treated as security-sensitive.
