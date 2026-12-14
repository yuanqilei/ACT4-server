# ACT4-server

This repository contains a source snapshot of the ACT4 game server and the related GM tool sources.

## Layout

- `server/` — Java server source snapshot, Maven build file, launch helpers, deployment unit, and the upstream `LICENSE`/`NOTICE.md`.
- `gm/desktop-tool-source/` — C# desktop GM client and its embedded web UI sources.
- `gm/console-addon-source/` — C# server-console GM/TLS/API extension sources.

## Provenance and build notes

- Server snapshot: `02_在研项目/act4-serve`, commit `f2035db39f4688481388bc6561a1556dc6c791ac` at publication.
- Upstream server repository: <https://github.com/q997822739-afk/act4-serve>.
- The publication copy removes built-in account passwords: the database initializer requires `ACT4_INIT_PASSWORD` or a second command-line argument; automatic account creation requires `-Ds1a5.dbDefaultPassword=...` or `S1A5_DB_DEFAULT_PASSWORD`.
- The GM code is source-only. The desktop build references WebView2/Newtonsoft dependencies and the console extension links against the original A4 console assemblies; those proprietary/runtime binaries, client assets, certificates, databases, and server JARs are intentionally not included. A complete standalone build from this repository alone is therefore not claimed.
- Build and runtime behavior has not been verified from this public snapshot. Check the relevant source and dependency licenses before redistribution or deployment.

