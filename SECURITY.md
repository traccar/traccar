# Security Policy

## Supported Versions

| Version | Supported          |
| ------- | ------------------ |
| 6.16.x  | :white_check_mark: |
| < 6.16  | :x:                |

## Reporting a Vulnerability

Please **do not** open a public issue for security problems.

Report vulnerabilities privately through GitHub: go to the **Security** tab of this
repository and click **Report a vulnerability**. Please include:

- a description of the issue and its impact
- steps to reproduce (or a proof of concept)
- the affected version

We aim to acknowledge reports within 7 days and will keep you updated on the fix.

## Automated Security Checks

- **Dependabot** monitors dependencies and opens pull requests for vulnerable or outdated packages.
- **Snyk** runs in CI on every pull request to detect known vulnerabilities.
