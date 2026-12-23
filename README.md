# What's On

A home screen for Google TV that answers one question: **what shall we watch?**

It brings your own Plex library, the titles you have watched and recommendations built from them into one screen, with no adverts, and opens the app that has the title you pick.

This is a personal home project, built for one TV in one house in Australia. It is shared as it is, as something to read and borrow from. It is not a product.

![Home screen with the Made for you row](docs/screenshots/home.png)

| Find something | A title's details |
|---|---|
| ![Find page with filters](docs/screenshots/find.png) | ![Details with reasons, scores and buttons](docs/screenshots/details.png) |

*Titles and artwork are blurred. The screenshots come from the author's own setup, where buttons such as "Open Prime" go to the title itself; in this version they open the app.*

## No scraping

Some streaming services forbid automated access to their websites in their terms of use, Netflix and YouTube among them. **Collecting data from those services by scraping is against their terms, and can get your account restricted or closed.** This project includes no scraper and no instructions for one. Read the terms of any service before you connect anything to it.

## What it does

- **Up next:** the next episode of each show you are watching, from Plex, from what you mark yourself, and from a history file you download
- **New episodes and new seasons** of those shows
- **Made for you:** picks scored against your own history and library, each saying why
- **Forgotten in your library:** unwatched Plex titles that match your taste
- **Find:** filter by type, genre and length, or let **Pick for me** choose
- **Search** across your services, showing what is included, free, or for rent
- **Trailers**, **Not interested**, IMDb / Rotten Tomatoes / Metacritic scores, Australian classifications
- Opens **Plex** titles directly, and launches your other streaming apps

The code also has places for saved lists, a YouTube view and direct title links. Nothing included here fills them, so they stay empty.

## How it fits together

```
 TV app (Android TV) ──── what you mark as watched ────▶ Server (Node, one container)
        ▲                                                  │  TMDB, MDBList, TheTVDB, Plex
        └──────────────── rows to show ────────────────────┘
```

| Part | Where | What it is |
|---|---|---|
| TV app | `apk/` | Native Java, no Gradle. Also a small accessibility service |
| Server | `server.js`, `public/` | Node with no packages to install |
| Netflix import | `import-netflix.ps1` | Sends the history file Netflix lets you download |
| Deployment | `deploy/` | Docker Compose template |

## Setting it up

You need an Android TV or Google TV with developer options, an always-on machine that runs Docker, a PC to build the app, and a free [TMDB](https://www.themoviedb.org/settings/api) read access token.

**1. Server.** To try it on your PC, copy `config.example.json` to `config.json`, add your token, and run `node server.js`. To run it in Docker:

```
node deploy/pack.js
```

Put your token and time zone in `deploy/out/server.compose.yaml`, then start it with Docker Compose.

**2. History.** Plex is read automatically once `PLEX_URL` is set; see the [Plex guide](docs/PLEX.md). For Netflix, download your viewing history from your account and send it:

```powershell
.\import-netflix.ps1 -Csv C:\path\NetflixViewingActivity.csv -Server http://your-server:8787
```

Anything else you can mark as watched on the TV. The server also accepts history at `/api/ingest`, for sources you have permission to use.

**3. TV app.** Install a JDK and the Android SDK (build-tools 34.0.0 and platform android-34) into a folder with `jdk/` and `sdk/` inside, then:

```powershell
.\apk\build.ps1 -Server http://your-server:8787 -Tools C:\path\to\android-build
```

```
adb install -r apk/build/whats-on.apk
adb shell pm grant com.example.whatson android.permission.WRITE_SECURE_SETTINGS
adb shell settings put secure enabled_accessibility_services com.example.whatson/com.example.whatson.RowReaderService
adb shell settings put secure accessibility_enabled 1
```

The second command lets the app switch its own service back on if Android turns it off. The third replaces the list of accessibility services, so add to the list instead if you use others.

## Settings

| Variable | Used by | For |
|---|---|---|
| `TMDB_TOKEN` | server | Required |
| `SERVICES` | server | Your subscriptions, comma separated |
| `DATA_DIR` | server | Where history and caches are kept |
| `PLEX_URL` or `PLEX_URLS`, `PLEX_ACCOUNT` | server | Plex, off unless set |
| `MDBLIST_KEY` | server | Optional scores |
| `TVDB_KEY` | server | Optional episode matching |

Plex must allow the What's On machine without a token; the [Plex guide](docs/PLEX.md) explains how.

## Security: read this first

This was built for a trusted home network. **Do not put any of it on the internet.**

- The server has **no login**. Anyone on your network can read and change your history.
- The server takes Plex data without a token, which depends on the Plex setting above.

## If you add an MDBList key

Scores are optional. If you use them, your server connects to [MDBList](https://mdblist.com) with your own account and key. MDBList asks that each person [registers the app](https://mdblist.com/developer/) under their own account, and its [usage rules](https://docs.mdblist.com/docs/api_usage.html) apply to you. Never share a key.

## Limits

- Streaming services give no official way to read your history, so most of it has to be marked by hand or imported.
- Streaming availability comes from TMDB (JustWatch data) and is sometimes wrong or late.
- The Netflix import reads the two-column file (Title, Date). It guesses films and series from the title text, so some will not match.
- Tested on one TV: a Sony BRAVIA with Google TV (Android 14). Other devices are untested.
- There are no automated tests.
- This published copy has not been set up from a fresh start. The Docker template, a real Netflix download and a first-time TV install are untested.

## Privacy

Your history, lists and library details are kept on your own server. There are no analytics and nothing is sent to the author. To find titles, posters and scores, the server asks TMDB, and MDBList and TheTVDB if you set them up, about the titles involved, including those in your Plex library. The TV loads posters from TMDB, and trailers open in the YouTube app.

## Licence

[MIT](LICENSE). Copyright (c) 2026 the author of What's On.

## Credits

This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB. The TMDB logo belongs to TMDB and is not covered by the MIT licence. Streaming availability is from JustWatch through TMDB. Data via [MDBList](https://mdblist.com). Episode data also comes from [TheTVDB](https://thetvdb.com). Plex collections shown in the app can be built with [Kometa](https://kometa.wiki).

Netflix, Prime Video, Stan, Binge, Disney+, Plex, YouTube and the other names belong to their owners. This project is not connected with any of them.

Built by one person working with Claude Code.
