<div align=center><img src="https://user-images.githubusercontent.com/38007519/39290477-e1bac174-4959-11e8-9229-836355a74a7c.png"/></div>

# <div align=center>Android radio streaming app based on <a href="http://www.radio-browser.info" target="_blank">Radio Browser</a> (morckx version)</div>

<div align=center><a href="https://f-droid.org/repository/browse/?fdid=net.programmierecke.radiodroid2" target="_blank">
<img src="https://f-droid.org/badge/get-it-on.png" alt="Get it on F-Droid" height="80"/></a>
<a href="https://play.google.com/store/apps/details?id=net.programmierecke.radiodroid2" target="_blank">
<img src="https://play.google.com/intl/en_us/badges/images/generic/en-play-badge.png" alt="Get it on Google Play" height="80"/></a></div>



### <div align=center>Please add issues or feature requests on github under issues.</div>
### <div align=center>Download releases here https://github.com/morckx/RadioDroid/releases</div>

<div align=center><a href="http://www.gnu.org/licenses/gpl-3.0.html" target="_blank">
<img src="http://www.gnu.org/graphics/gplv3-with-text-84x42.png" alt="GPLv3 Logo"/></a></div>

---

## TV screensaver fork

This is a fork of [morckx/RadioDroid](https://github.com/morckx/RadioDroid) that adds a
music-visualiser screensaver, aimed at Android TV / Google TV:

- While a station is playing and the remote is left alone, the app switches to a full-screen
  visualiser with the station, track and a clock. Any ordinary button closes it.
- **Settings → Screensaver**: on/off, the idle time before it starts (15 seconds to 10 minutes),
  whether it holds the screen on so the TV's own screensaver and sleep timer wait, and the look:
  spectrum bars, ring, waveform, a rotation of those three, or MilkDrop presets.
- With the MilkDrop look, left and right on the remote step through presets.
- The audio is taken from inside the player, so no microphone permission is needed.

The application id is `net.programmierecke.radiodroid2.tv`, so it installs alongside the
original app. No builds are published here; build it with `./gradlew :app:assembleFreeDebug`.
The F-Droid, Google Play and release links above belong to the original app, not this fork.

### Third-party components added by this fork

The MilkDrop look embeds the `projectM-TV-core` library published by
[ProjectM-Android](https://github.com/johnneerdael/ProjectM-Android). The library is not stored
in this repository: the build downloads version 2.3.57 from that project's releases and checks it
against a pinned SHA-256 (see `app/build.gradle`). It contains:

| Component | Licence |
|---|---|
| [projectM](https://github.com/projectM-visualizer/projectm) visualisation engine, with ProjectM-Android's patches | LGPL 2.1 |
| "Cream of the Crop" MilkDrop presets and the MilkDrop texture pack, as distributed by ProjectM-Android | CC0 1.0 |
| [xCrash](https://github.com/iqiyi/xCrash) local native crash capture (no upload) | MIT and BSD components |

The source for the library, its patches and its full third-party notices are in the
ProjectM-Android repository (`docs/THIRD_PARTY.md`). An APK built from this fork contains that
library, so anyone distributing such an APK must follow the LGPL 2.1 for it.
