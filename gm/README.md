# GM source components

This directory contains source code only, split into two components:

- `desktop-tool-source/`: WinForms/WebView2 host, transport/bundle/link C# sources, and web UI source files.
- `console-addon-source/`: GM API/TLS/campaign/code/icon sources that integrate with the original server console.

No executable, proprietary assemblies, WebView2 runtime, certificate, database, player data, or client/PVF/icon-pack assets are included. Build scripts reference local dependency layouts and are provided for context; a clean standalone build has not been verified. Do not copy server credentials into this repository.
