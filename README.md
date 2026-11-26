# Audio Connect

Audio Connect is a small audio-only matching app. Choose an interest and get paired with another person who chose the same one. You can start a one-to-one conversation or join a small group of up to three people.

## Requirements

- Windows 10 or 11
- JDK 21 or newer (a JDK is required because the app compiles Java source when it starts)
- A current Chrome, Edge, or Firefox browser with microphone access

Check that Java is installed from PowerShell:

```powershell
java -version
javac -version
```

Both commands should report version 21 or newer. Install a JDK if either command is missing.

## Start the app on Windows

If you are starting from GitHub, clone the repository once, then enter its folder:

```powershell
git clone https://github.com/meghatailor/audio-connect.git
cd audio-connect
```

If you already have the project folder, open that folder in VS Code or PowerShell instead. For the original local checkout, the folder is `D:\Megha`. Start the app from the project folder:

```powershell
.\run.ps1
```

The script compiles `src/main/java/AudioConnect.java` into the ignored `out` folder, then starts the local server. When you see `Audio Connect running at http://localhost:8080`, open [http://localhost:8080](http://localhost:8080) in your browser. Keep the terminal open while using the app. Press **Ctrl+C** in that terminal to stop the server.

If PowerShell reports that scripts are disabled, run the script for this invocation without changing the system policy:

```powershell
powershell -ExecutionPolicy Bypass -File .\run.ps1
```

### If port 8080 is already in use

Another server process is already listening on the app's port. Stop the earlier Audio Connect process with **Ctrl+C** in its terminal, then run `.\run.ps1` again. If you cannot find it, inspect the process using:

```powershell
Get-NetTCPConnection -LocalPort 8080 -State Listen
```

## Try the app

1. Open the app in a browser and create an account. Usernames need at least 3 characters; passwords need at least 6.
2. Open a second browser profile or a private/incognito window and create a different account. Each participant needs a separate account/session.
3. Choose the same interest in both windows. Leave **Make it a small group** off for a one-to-one match, or turn it on in both windows for a group conversation.
4. Select **Find someone to talk to**. The app pairs two waiting users immediately. A third person can join a group for up to 30 seconds after its first pair starts.
5. Allow microphone access when the browser asks. Use headphones if both sessions are on the same computer to reduce audio feedback.
6. Select **Leave conversation** to end your call. You can choose another interest and start again.

The **Anyone / Random** choice is a shared queue for people who do not want to choose a specific topic. The interest cards show current waiting and talking counts.

## How it works

- `AudioConnect.java` uses the Java 21 built-in `HttpServer`; no Maven or external Java libraries are needed.
- The Java server serves the page and provides registration, login, matchmaking, room, and signaling endpoints under `/api`.
- Accounts, password hashes, sessions, waiting users, rooms, and signaling messages live in memory. Restarting the server clears them.
- Passwords are hashed with PBKDF2-HMAC-SHA256. This assignment build does not persist user records or sessions.
- The browser captures microphone audio with `getUserMedia` and connects participants using WebRTC peer connections. The server relays WebRTC offer/answer and ICE signaling; it does not receive or record call audio.
- The browser uses a public STUN server for connection discovery. Calls across restrictive networks may need a TURN relay, which this local build does not provide.

## Project files

```text
src/main/java/AudioConnect.java          Java HTTP server and matching logic
src/main/resources/static/index.html     Responsive UI and browser WebRTC client
run.ps1                                  Compile and run on Windows
.gitignore                               Excludes build output and assignment PDF
```

## Troubleshooting

- **`java` or `javac` is not recognized:** install a JDK 21+ and reopen the terminal so its `PATH` is refreshed.
- **Address already in use:** stop the other process using port 8080, then restart this app.
- **Microphone prompt did not appear:** allow microphone access for `localhost` in browser site settings and reload.
- **The call stays silent or will not connect:** confirm both users picked the same interest and matching mode; allow microphone access; try a current browser. Different networks may require a TURN relay.
- **The app forgot an account after restart:** expected for this in-memory demo; accounts and rooms are not saved to disk.

## Scope

This is a local learning and assignment project, not a production service. For deployment, add durable storage, expiring and revocable sessions, HTTPS, stronger input and abuse controls, a TURN service, and operational monitoring. Review and understand the Java matching code and browser WebRTC flow before presenting the project.
