# The journey

How a wish to stop seeing adverts turned into a home screen of our own. The dead ends are left in, because they explain why it is built the way it is.

## 1. Clearing out the adverts

The goal was simply a TV without adverts or tracking.

- **Getting in.** Android's wireless debugging will not switch on while the TV is on a network cable. Turning it on over Wi-Fi once, then switching ADB to a fixed port, worked over both.
- **Backup first.** Before changing anything we made a one-click backup and restore.
- **Debloating.** We disabled vendor telemetry and unused packages in small batches, testing and restarting between them.
- **DNS filtering.** AdGuard Home on the home server logged what the TV looked up and blocked the measurement domains. It cannot remove YouTube's adverts, which come from the same servers as the videos.
- **A detour into game streaming.** We tuned Sunshine and Moonlight for 4K HDR. A game controller later stopped responding in streams, and we never confirmed a fix.

## 2. Replacing the home screen

We tried Projectivy Launcher first. It gave a clean screen of apps, but the real wish was different: **show me what I have been watching.**

## 3. "What have I been watching?"

This was the hardest part, because no streaming app will tell another app.

| Tried | Result |
|---|---|
| Android's "Watch Next" list | An app can read only its own entries, so it came back empty |
| Reading what each app is playing | The apps expose no titles |
| Typing progress in by hand | Works, but it is a chore |
| Netflix's downloadable history file | A good one-off that goes stale |
| Trakt | Only helps if viewing gets recorded into it in the first place |

Google TV's own home screen has this because the apps choose to send Google that information. A home-made app does not get it.

**Some streaming services forbid automated reading of their websites in their terms**, so this project does not include it or describe how to do it. What is shared works from Plex, your own marks and files you download yourself.

## 4. Small things that took a while

- **The Home button** kept going to Google TV, because force-stopping or reinstalling our app switches its accessibility service off. The app now turns it back on.
- **Episode names.** Netflix and TMDB sometimes disagree about how a series is split. TheTVDB has a "Netflix order" that settles it.

## 5. Opening the title, not just the app

Each app has its own link format, and some ignore formats that used to work. Plex titles open straight to their page, which is included here.

## 6. Making it feel good to use

An honest review of the home screen scored it **6.5 out of 10**: fine for picking up a show, tiring to browse. Then came:

- saved lists combined into one row, and far fewer rows
- shorter rows with "See all", bigger text and wider margins
- Back jumping to the top
- "Because you watched" rows and "Not interested"
- a preview panel, and "Pick for me"
- trailers, a Find page with filters, and new-season alerts

## 7. Recommendations of our own

The last step used what the system already knew. Each title gets genres, themes, makers and actors. History, Plex plays and the contents of the library weigh them, with recent viewing counting for more, and rarer shared themes counting for more than "Drama". No outside AI service sees the viewing history. TMDB is asked about each title, so it does learn which titles are in the library.

It produced two rows: **Made for you**, and **Forgotten in your library**, for the things collected with good intentions and never watched.

## What we would tell someone starting

1. Back up the TV before touching it.
2. Ask what you actually want. "No adverts" became "show me what to watch".
3. When a door is locked, stop and ask why it is locked.
4. Check what a service allows before building on it. We should have looked sooner.
5. Keep passwords and sign-ins in human hands.
