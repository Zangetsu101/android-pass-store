# PassAndroid Architecture

High-level module layout. Domain vocabulary and store conventions live in [`../CONTEXT.md`](../CONTEXT.md); decision rationale lives in [`../docs/adr/`](../docs/adr/).

```
┌─────────────────────────────────────────────────────────┐
│                      Android App                        │
│                                                         │
│  ┌─────────────┐  ┌──────────────┐  ┌───────────────┐   │
│  │   UI Layer  │  │ AutofillSvc  │  │CredentialMgr  │   │
│  │  (Browser,  │  │ (Android 8+) │  │ (Android 14+) │   │
│  │  Forms,     │  └──────┬───────┘  └──────┬────────┘   │
│  │  Onboarding,│         │                 │            │
│  │  Settings)  │         │                 │            │
│  └──────┬──────┘         └────────┬────────┘            │
│         │                         │                     │
│         ▼                         ▼                     │
│  ┌─────────────────────────────────────────────────┐    │
│  │               Pass Store Module                 │    │
│  │ (index, search, lookup, encrypted entry writes) │    │
│  └────────────────────┬────────────────────────────┘    │
│                       │                                 │
│          ┌────────────┴────────────┐                    │
│          ▼                         ▼                    │
│  ┌───────────────┐      ┌──────────────────────┐        │
│  │  Git Sync     │      │  Decryption Module   │        │
│  │  Module       │      │  (GPG, file parser)  │        │
│  └───────┬───────┘      └──────────┬───────────┘        │
│          │                         │                    │
│          └────────────┬────────────┘                    │
│                       ▼                                 │
│          ┌────────────────────────┐                     │
│          │   Key Management       │                     │
│          │   Module               │                     │
│          │  (SSH key, GPG key,    │                     │
│          │   session, biometric)  │                     │
│          └────────────────────────┘                     │
└─────────────────────────────────────────────────────────┘
                          │ SSH
                          ▼
               ┌──────────────────┐
               │  GitHub Remote   │
               └──────────────────┘
```
