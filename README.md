# mail-changer

Native Android app (Kotlin + Jetpack Compose) that takes a list of ChatGPT accounts,
authenticates each one, removes 2FA, and changes the login email to a Firstmail address.

Package `com.app.mailchanger` · minSdk 24 · targetSdk 35 · Gradle 8.7 / AGP 8.5.1 / Kotlin 1.9.24

## Input formats

```
FORMAT A — pipe-delimited with TOTP secret
  email | password | totp_secret
  sawtellemalbonbiwahe03@gmail.com | ChatGPT12345@ | 4FTP75VUMZG42FQOZGHTTMYKS3HS6RUT

FORMAT B — colon-delimited (Firstmail accounts, variable domain)
  email:password
  email:password:2fa_secret_or_code
  pmooerbd@polosmail.com:ahuqlwfaA!5698
```

Parser: pipe first, colon fallback · trim every field · `#` comments and blank lines skipped ·
lines with < 2 fields report `Line N: malformed` · firstmail domain is taken from each
address, no hardcoded domain list.

## Pipeline (per account)

1. `GET /authorize` → identifier JSON → password JSON on `auth0.openai.com`
   (Auth0-Client header on every call; ChatGPT iOS client id + redirect baked in)
2. MFA challenge → live 6-digit TOTP (RFC 6238, HMAC-SHA1, ±1 step drift) → `/u/mfa/authenticate`
3. Token exchange → `access_token` + per-account cookie jar (`filesDir/sessions/<sha256(email)>.json`)
4. `POST api.openai.com/dashboard/user/mfa {"action":"disable"}` — no-2FA accounts continue as SKIP
5. `POST api.openai.com/dashboard/user/email` → confirmation pending → optional IMAP auto-confirm

Concurrency 1–5 workers, per-step random delay, 429/5xx exponential backoff (10s base, ×2, 60s cap),
round-robin SOCKS/HTTP proxies. Results stream live; export writes
`Downloads/mail_changer_results_<timestamp>.txt`.

## Build

Local (JDK 17 + Android SDK 35):

```
./gradlew assembleDebug
app/build/outputs/apk/debug/app-debug.apk
```

CI: every push to `main` runs `.github/workflows/build.yml` — unit tests, then debug +
release APKs uploaded as workflow artifacts.

## Config defaults

| key | default |
|---|---|
| target mode | per-account derived (`user@firstmail.ltd`) |
| workers | 2 |
| delay | 1–5 s |
| retry max | 3 |
| auto-confirm | off |
| IMAP | `imap.firstmail.ltd:993` |

## FILL before live run

- IMAP host/port for Firstmail (Config screen, PRD Q3).
- Release signing keystore for a directly installable release APK — CI ships the debug APK.

Auth flow is wired to `auth0.openai.com` with the ChatGPT iOS OAuth client
(`pdlLIX2Y72MIl2rhLhTE9VV9bN905kBh`, iOS-scheme redirect) and the required
`Auth0-Client` header — endpoint shapes per the v1.1 fix sheet, unverified
against the live service from this bench.
