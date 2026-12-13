# LurkTV

A Twitch client for Android TV, built for the remote: 7TV, BetterTTV and FrankerFaceZ emotes in chat,
ad breaks swapped out of the stream, and channel points collected while you watch.

Plain Java, no Google TV or Leanback library, and small enough for a 2 GB TV.

## Features

**Watching**
- Live streams with a sticky Auto quality that settles on what your connection holds, or a fixed quality.
- Past broadcasts (VODs), resuming where you stopped, with a seek bar that shows preview frames.
- Ad breaks swapped for the same moment from an ad-free copy of the stream, without restarting playback
  ([how](#how-ad-breaks-are-handled)).

**Chat**
- Live chat with Twitch, 7TV, BetterTTV and FrankerFaceZ emotes, animated ones included.
- VODs replay the broadcast's own chat in step with the video.
- Three layouts: off, an overlay on the video, or a side panel that shrinks the video. Width, overlay
  height, opacity and text size are adjustable.

**Your account**
- Sign in with a code at twitch.tv/activate; no password is typed on the TV.
- Following shows who is live, then your offline channels for their past broadcasts.
- Channel points: your balance under chat, and bonus chests claimed automatically.

**Browsing**
- Sidebar with Following, Live, Games, Search and Settings, in a dark theme with Twitch purple.

## Remote controls

| In the player | Live | VOD |
|---|---|---|
| OK | Show the info bar | Show the info bar |
| Hold OK, or Menu | Menu: chat layout and size, quality, past broadcasts, reload | Menu: chat, quality, restart |
| Left / Right | Info bar | Seek, 10 s a press; hold for 30 s, 1 min, then 5 min steps |
| Up / Down | Info bar | Info bar |
| Play/Pause | Pause | Pause |
| Back | Close the menu or info bar, then leave | Same, and remember the position |

In the grids, **hold OK on a stream** to open that channel's page and past broadcasts.

## Requirements

- An Android TV or Google TV device running Android 8.0 (API 26) or newer.
- Tested on a Xiaomi Mi TV running Android 11 (Amlogic, 2 GB RAM).

## Download and install

Get `LurkTV-<version>.apk` from the [Releases](../../releases) page, then install it on the TV in
one of two ways:

- **Over ADB:** turn on Developer options and USB or network debugging on the TV, then run
  `adb connect <tv ip>:5555` and `adb install -r LurkTV-<version>.apk`.
- **From a USB stick or the cloud:** use a file manager app on the TV and allow it to install unknown apps.

Updates install over the previous version and keep your sign-in and settings.

## Build from source

You need JDK 17 and the Android SDK (platform 34, build-tools 34.0.0).

```sh
git clone https://github.com/rajat-soni07/lurktv.git
cd lurktv
echo "sdk.dir=/path/to/Android/Sdk" > local.properties   # or set ANDROID_HOME
./gradlew assembleDebug                                 # gradlew.bat on Windows
```

Install it on the TV over ADB:

```sh
adb connect <tv ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

LurkTV then shows up on the TV's home screen.

`./gradlew assembleRelease` gives the smaller, minified build that goes on the Releases page. It is
signed with the key named in `keystore.properties` (next to `settings.gradle`, never committed), or
with the debug key when that file is missing:

```properties
storeFile=/path/to/lurktv-release.jks
storePassword=...
keyAlias=lurktv
keyPassword=...
```

## How it works

The app talks to the same endpoints Twitch's own players use: its GraphQL API, the usher playlist
service and the chat servers. Video plays through Media3 ExoPlayer.

### How ad breaks are handled

Twitch splices ads into the HLS playlist itself and labels them (`stitched-ad` date ranges and segment
titles). The app reads every playlist before the player gets it:

1. When the playlist for your copy of the stream contains an ad, the app fetches the playlist for the same
   quality from an anonymous backup copy (embed, popout, iOS, then the 360p-only autoplay copies).
2. All copies number their segments the same way, so the backup's playlist goes to the player in place
   of the ad-break one and playback carries on without restarting.
3. If every copy has the ad, the break plays hidden and muted behind a cover instead.

This follows the approach of the [VAFT](https://github.com/pixeltris/TwitchAdSolutions) script and
[Xtra](https://github.com/crackededed/Xtra). Twitch changes its ad delivery from time to time, so it can
stop working until the detection is updated. You can turn it off under Settings → Ad handling, and set
an optional playlist proxy there.

### Channel points

While a live stream is open and you are signed in, the app does three things every minute:
- It reports a minute watched, the same signal the website sends, so Twitch credits your watch time.
- It reads your balance.
- It claims the bonus chest when one is available.

Nothing is sent when the player is closed.

### Your login

The sign-in token is kept in the app's private storage on the TV and is sent only to Twitch. Sign out
under Settings to remove it.

## Project layout

```
app/src/main/java/tv/lurk/
  MainActivity.java        sidebar, grids, search, settings, sign-in dialog
  ChannelActivity.java     a channel's live stream and past broadcasts
  PlayerActivity.java      player, info bar, seek bar and previews, menu, quality
  Twitch.java, Auth.java   GraphQL client, device-code sign-in
  Playback.java            playback tokens and playlist URLs
  AdSwapper.java           ad-break playlist swap
  AdWatchDataSource.java   reads playlists on their way to the player
  ChatClient.java          live chat over IRC WebSocket
  VodChat.java             chat replay for past broadcasts
  ChatAdapter.java, EmoteSpan.java, Emotes.java, Images.java   chat rendering and emotes
  Points.java              channel points: watch minutes, balance, bonus claims
  Diagnostics.java         playback logs (logcat tag LurkDiag)
```

### Debugging

- `adb logcat -s LurkDiag LurkAds LurkPoints LurkTime` shows stalls, dropped frames, ad swaps, points
  activity and stream start timing.
- To test the ad swap without waiting for a real ad, make the app treat your copy as having an ad
  20 seconds in. Create the marker file:

  ```sh
  adb shell run-as tv.lurk mkdir -p files
  adb shell run-as tv.lurk touch files/fakeads
  ```

  Delete it again with `adb shell run-as tv.lurk rm files/fakeads`.
- The TV's screenshot command can't capture video drawn through SurfaceView. To screenshot the player,
  build once with `app:surface_type="texture_view"` in `activity_player.xml`, and don't commit that
  change.

## Credits

- [SmartTwitchTV](https://github.com/fgl27/SmartTwitchTV) and [Xtra](https://github.com/crackededed/Xtra)
  (and its forks) for showing what a better Twitch client can be.
- [7TV](https://7tv.app), [BetterTTV](https://betterttv.com) and [FrankerFaceZ](https://www.frankerfacez.com)
  for their public emote APIs.
- [Media3 ExoPlayer](https://developer.android.com/media/media3), [OkHttp](https://square.github.io/okhttp/).

## License

[MIT](LICENSE)
