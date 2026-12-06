# BookOrbit Finished Books

A [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite) plugin that turns the books you finished in [BookOrbit](https://github.com/bookorbit/bookorbit) into a screensaver. Choose a time frame and pick between a single-cover slideshow with the book's details or a shelf of covers, like a photo album page.

## What it shows

- **Finished books** — a slideshow: one cover at a time, crossfading to the next, with the title, authors and the day you finished it over a gradient at the bottom.
- **Finished books shelf** — a grid of covers from the period that adapts to the viewport and fills in as covers arrive.

Both appear in **Screensaver > Screensaver mode** (and in schedule entries) as *Finished books (BookOrbit Finished Books)* and *Finished books shelf (BookOrbit Finished Books)*. Kiosk Satellite still owns when the screensaver starts, idle timeouts, touch dismissal and everything else around it.

## Where the data comes from

The plugin talks directly to your own BookOrbit server:

- `POST /api/v1/books/query` lists your finished books, sorted by the day you finished them.
- `GET /api/v1/books/<id>/thumbnail` downloads each cover once and caches it in the plugin's private storage on the kiosk.

The only data it reads is your library; it never writes anything. The server address and a **read-only** API key are stored in the plugin's settings. The API key is sent only to the server address you configure and nowhere else.

### Create a BookOrbit API key

1. In BookOrbit, open **Settings > You > API keys**.
2. Create a key with **Read** access. No permissions are needed — reading your own library works with a plain read key.
3. Prefer an expiry you are comfortable with; the plugin keeps working until the key expires, and shows an error status when it does.

## Installation

[![Install in Kiosk Satellite](assets/badges/plugin-add.svg)](https://kiosksatellite.com/redirect/plugin/?repository=ahoy-tf/kiosk-satellite-bookorbit-shelf)

Requires Kiosk Satellite 2026.11.14 or newer and a kiosk with a screen.

## Settings

| Group | Setting | Meaning |
| --- | --- | --- |
| BookOrbit | Server address | The base address of your BookOrbit server, such as `https://books.example.com`. |
| BookOrbit | API key | A read-only API key starting with `bok_`. Stored as a secret. |
| Which books | Time frame | This calendar year, last 12 months, last 90 days, all time, or a custom range by finished date. |
| Which books | From / To | The custom range, as `YYYY-MM-DD` dates. An empty *To* means today. |
| Which books | Include abandoned books | Books marked read or skimmed always show; abandoned ones only with this on. |
| Which books | Maximum books | The newest books loaded, 1 to 500. |
| Which books | Shuffle order | Random order each refresh instead of newest first. |
| Slideshow | Seconds per book | How long each cover stays up, 3 to 120. |
| Slideshow | Show title and author | The text overlay on the slideshow. |
| Slideshow | Show finished date | Adds *Finished March 12, 2026* to the overlay. |
| Slideshow | Fill the screen | Crop covers to fill the screen, or letterbox whole covers. |
| Finished books shelf | Shelf size | The most covers the shelf draws at once, 4 to 60. |

The plugin refreshes from BookOrbit when it starts, when relevant settings change, and whenever you run its **Refresh from BookOrbit** command (from the plugin page, a dashboard link `ks://plugin/bookorbit-finished-books/refresh`, a gesture or an ESPHome button).

Books without a cover show their title on a dark card. Books without a finish date only appear under *All time*.

## Building from source

```sh
python3 tools/test.py
python3 tools/build.py
```

Install Python 3, JDK 17 or newer and an Android SDK with a platform and build-tools, and set `ANDROID_HOME` and `JAVA_HOME`. A release tag builds automatically through the included GitHub Actions workflow.

## License

[Apache-2.0](LICENSE). This plugin is not affiliated with BookOrbit or Kiosk Satellite.
