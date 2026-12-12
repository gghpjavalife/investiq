# InvestIQ Frontend

This Angular 22 application is the local-first frontend foundation.

## Run

```powershell
npm.cmd install
npm.cmd start
```

The API URL is configured per environment in `src/environments/`.
Authentication defaults to anonymous mode and is not mandatory.
Personal data uses an injectable IndexedDB interface and must never be sent to
Turso or stored in NgRx credential state.
