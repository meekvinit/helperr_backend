# Helperr Backend (Kotlin + Ktor + MongoDB)

High-throughput replacement for `shared/resource/helperr/server` (Express + PostgreSQL + Socket.IO).
Same REST paths, JSON shapes and Socket.IO events, so the Android and iOS clients need no changes.

- **Runtime:** JDK 17+, Ktor 3 on Netty, coroutines
- **Database:** official MongoDB Kotlin coroutine driver, with a pooled connection of up to 200
- **Realtime:** built-in Socket.IO v4 (EIO=4) WebSocket endpoint at `/socket.io/`
- **Security:**
  - BCrypt password hashing and HS256 JWT (30 days)
  - Google ID-token verification
  - Auth rate limit of 20 requests per minute per IP
  - Size and type limits on JSON bodies and uploads
  - Random upload file names
  - `nosniff` and `DENY` security headers

## Run

```powershell
copy .env.example .env      # then fill MONGODB_URI, JWT_SECRET (>=32 chars), GOOGLE_CLIENT_IDS
mvn -B package              # builds + runs tests -> target\helperr-backend.jar
java -jar target\helperr-backend.jar
```

On first start the server:
- creates the indexes, including the 2dsphere index on `tasks.location`;
- seeds categories and stats when they are empty.

The clients' default base URLs already match:
- Android emulator: `http://10.0.2.2:3001`
- iOS simulator: `http://localhost:3001`

## Environment

| Variable | Default | Notes |
|---|---|---|
| `MONGODB_URI` | required | Atlas `mongodb+srv://...`, or `memory` for an embedded in-memory database (data is lost on restart) |
| `MONGODB_DB` | `helperr` | |
| `JWT_SECRET` | required | at least 32 random characters |
| `PORT` | `3001` | |
| `GOOGLE_CLIENT_IDS` | empty | comma-separated; enables `/api/auth/google` |
| `UPLOADS_DIR` | `uploads` | |
| `TZ` | `Asia/Kolkata` | used for schedule labels |

## API

| Area | Endpoints |
|---|---|
| Auth | `POST /api/auth/google`, `POST /api/auth/email`, `GET /api/auth/me` |
| Users | `/api/users/...`: profile, helpers, saved helpers, reviews |
| Tasks | `GET/POST /api/tasks`, `GET/PATCH/DELETE /api/tasks/{id}`, `request-completion`, `complete`, `unassign` |
| Bids | `GET/POST /api/tasks/{id}/bids`, `PATCH/DELETE /api/bids/{id}` |
| Chat | `GET/POST /api/conversations`, `GET/POST /api/conversations/{id}/messages` |
| Uploads | `POST /api/upload` (multipart `file`, at most 50 MB; images, video, audio, PDF); files served from `/uploads/*` |
| Misc | `GET /api/stats`, `GET /api/categories`, `GET /api/health` |

## Notes

- **Corporate network:** the Visa network blocks Atlas on port 27017. For local development, set `MONGODB_URI=memory`: the server then runs an embedded MongoDB-compatible database ([mongo-java-server](https://github.com/bwaldvogel/mongo-java-server)) and seeds demo data on every start. To use Atlas, run on a network that can reach it and add that host's IP to the Atlas Network Access list.
- **Video:** videos are stored as uploaded. Unlike the Node server, they are not transcoded, because ffmpeg is not bundled.
- **Kotlin 2.4.21 artifacts:** these were taken from the local Gradle cache, because large Artifactory downloads stalled.
- **Tests:** `mvn test` runs the domain unit tests and HTTP/WebSocket tests that need no database.
