# Security

- Signing keys and passwords live only in GitHub Actions secrets and the owner's
  offline backup. They are never committed.
- Extensions must not embed credentials, cookies, or tokens.
- Report vulnerabilities or a compromised source via a GitHub issue without
  posting secrets.
