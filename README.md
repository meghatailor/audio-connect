# Audio Connect

A small, dependency-free Java 21 app with a browser UI. Java serves the pages and handles accounts, interest queues, group rooms, and WebRTC signaling. The browser uses WebRTC for audio; no audio is sent through the Java server.

## Run locally

1. Install a JDK 21 or newer.
2. From this folder, run `./run.ps1` in PowerShell.
3. Open [http://localhost:8080](http://localhost:8080).
4. Create an account in one browser, then sign in as a different user in another browser or private window to try matching.

Allow microphone access when asked. WebRTC audio works on localhost. Two browsers on separate devices or networks may need a TURN relay; this local version configures a public STUN server only.

## What is included

- Account registration and login; passwords are PBKDF2 hashed.
- Interest-based one-to-one and group queues, with groups limited to three and an early two-person start.
- Audio-only browser calls, leave controls, and live waiting/talking counts.
- In-memory accounts and rooms, so restarting the server clears them.

This is a local assignment build, not a production deployment. Accounts are in memory, sessions are temporary, and the signaling service is intentionally small. Understand the matching and browser WebRTC flow before presenting the project.
