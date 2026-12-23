# Plex

Plex is the one source that updates by itself in this project. The server asks **your own Plex Media Server**, on your own network, what you have and what you have played.

This guide covers your own server, and does not cover collecting anything from Plex's websites.

## Plex's terms

Read the [Plex Terms of Service](https://www.plex.tv/en-gb/about/privacy-legal/plex-terms-of-service/) yourself. What follows is a plain summary of the version revised October 30, 2025, and is not legal advice.

- Software that accesses Plex Media Server is provided for ("Interfacing Software"). Whoever makes or uses it is responsible for it, it must carry a privacy notice and a copyright notice, it must stay within acceptable use, and Plex receives a licence to it.
- The terms do not mention scraping by name. They do forbid, among other things, monitoring Plex data or traffic, unauthorised access, getting around security, and reverse engineering.
- Breaking them can get your Plex access suspended or disabled.

## What you get

- a Plex badge on titles you own, and **Open Plex** goes to the title page
- your plays added to Up next and recommendations
- **Forgotten in your library**
- a row for each collection with at least 8 titles (for example ones built by [Kometa](https://kometa.wiki))

## Set it up

**1. Let the server in.** What's On sends no token, so Plex must trust your What's On machine. In Plex Web: Settings, your server, Network, **Show Advanced**, then **List of IP addresses and networks that are allowed without auth**. Add the address of the machine running What's On.

Add one address (`192.0.2.10`) rather than the whole network (`192.0.2.0/24`) where you can. Anything on that list can use your Plex server without signing in.

**2. Tell What's On where Plex is.**

```
PLEX_URL=http://your-plex:32400
```

For more than one server, use `PLEX_URLS`, separated by commas.

**3. Choose whose plays to read.** `PLEX_ACCOUNT` defaults to `1`, the server owner. To find another user's number, open `http://your-plex:32400/accounts` from an allowed machine and read the `id` beside the name. That page lists everyone on your server, so do not share it.

**4. Restart What's On.** The library is read within seconds, plays a few seconds later, and both again every 30 minutes. Collections and "Made for you" take a few minutes.

## Check it

Run these from the machine that runs What's On:

```
curl -i http://your-plex:32400/identity
curl -i http://your-plex:32400/library/sections
curl -s http://your-server:8787/api/status
```

The first two should answer `200`. In the last, `plex` shows how many titles and collections were read, and any error.

## Troubleshooting

| What you see | Likely cause and fix |
|---|---|
| `Plex said 401` | The What's On machine is not on the allowed list. In Docker, Plex may see a different address from the one you expect; its own logs show which |
| No connection, or a timeout | Wrong address or port, a firewall, or the server is asleep |
| Library found, no plays | Wrong `PLEX_ACCOUNT`, or nothing has been played on that account |
| No badge on a title you own | What's On matches by TMDB id. Use a current Plex agent, and **Fix match** on that title |
| "Added" years missing in Forgotten | A rebuilt library shows everything as added at once, so the dates are ignored |
| Too few collection rows | A collection needs 8 titles in Plex, and 5 that What's On can match |
| Plex on the TV opens a "Who's watching?" screen | Choose your profile. Enter any PIN yourself |
| **Open Plex** lands on Plex's home screen | Plex has changed its link format. It is built in `MainActivity.java`: search for `plex://libraries` |

## If Plex changes

Use the documented interface rather than working around it.

1. Read Plex's API reference at [developer.plex.tv](https://developer.plex.tv/pms/).
2. If requests without a token stop working, the reference describes sending one in the `X-Plex-Token` header. This project does not do that yet: add the header to the Plex requests in `server.js`, and keep the token in an environment variable, never in the code.
3. If an address or field has changed, compare what your server returns with the requests in `plexLibraryLoad`, `plexScan` and `plexCollectionsBuild`.
4. If Plex stops offering something, treat it as gone.
