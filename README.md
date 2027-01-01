<div align="center">

<img src="docs/icon.png" height="96" alt="">

# Insane NotifSync

Your phone's messages on your headunit. Listen to them and reply by voice, without picking up the phone.<br />
Works between any two Android devices, directly over Wi-Fi or a hotspot.

[![Latest release](https://img.shields.io/github/v/release/MrEAlderson/Insane-NotifSync?label=release)](https://github.com/MrEAlderson/Insane-NotifSync/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/MrEAlderson/Insane-NotifSync/total)](https://github.com/MrEAlderson/Insane-NotifSync/releases)
[![Android 7 or newer](https://img.shields.io/badge/Android-7%2B-3DDC84?logo=android&logoColor=white)](#requirements)

[Download](https://github.com/MrEAlderson/Insane-NotifSync/releases) · [Features](#features) · [Setup](#setup)

<a href="https://cdn.jsdelivr.net/gh/MrEAlderson/Insane-NotifSync@master/docs/video.mp4"><img src="docs/screenshots/video.webp" alt="Play the video: the overlay next to a running navigation, showing a message with a Navigate button and a group chat" /></a>

</div>

<table>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/pop-up.webp"><img alt="Pop-up of a new message with Play and Reply" src="docs/screenshots/preview/pop-up.webp" /></a><br />Pop-up for new messages</td>
    <td width="50%" align="center"><a href="docs/screenshots/voice-reply.webp"><img alt="The overlay asking whether to reply to Emma" src="docs/screenshots/preview/voice-reply.webp" /></a><br />Reply by voice</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/recent-places.webp"><img alt="List of places that were sent to the headunit" src="docs/screenshots/preview/recent-places.webp" /></a><br />Places you sent to the car</td>
    <td width="50%" align="center"><a href="docs/screenshots/timers.webp"><img alt="A running timer above a message" src="docs/screenshots/preview/timers.webp" /></a><br />Timers and alarms</td>
  </tr>
</table>

<p align="center"><sub>Click an image to see the whole screen</sub></p>

## Features

### Overlay
* A small floating button opens your messages on top of any app
* Reads messages out loud, then asks whether you want to reply. Just say it, no typing needed
* Pop-up for new messages with big Play and Reply buttons. Swipe it away if it's not important
* Group chats, pictures, stickers and emojis
* Somebody sent you a Google Maps link? Tap Navigate
* Shows running timers and stopwatches, and lets you stop a ringing alarm
* Size, position, colors, sounds and a lot more can be changed in the settings

### Voice
* Messages are read in the language they are written in
* Pick between Google's speech recognition, or Whisper and Parakeet, which run offline on the device
* Music gets quieter or pauses while a message is read

### Destination sharing
* Look up a place on your phone, share it with this app, and it opens on your headunit. Then just tap Start
* Not in the car yet? It waits until both devices are connected (20 minutes by default)
* Optionally keeps a list of recent places, so that you can go there again
* Works with Google Maps (more can be added on request)

### Notifications without the overlay
<a href="docs/screenshots/android-notification.webp"><img width="480" alt="A message from the phone as a regular Android notification" src="docs/screenshots/preview/android-notification.webp" /></a>

* Shows them as regular Android notifications instead, as close to the original as possible
* Swipe one away and it's gone on the other device too
* You choose which apps get synced

### Connection
* Connects by itself: always, only in certain Wi-Fi networks, or only while your hotspot is on
* No account and no server in between. Devices are paired with a code and the connection is encrypted

## Requirements
* Two devices with Android 7 or newer
* Both in the same Wi-Fi, or one connected to the other's hotspot

## Setup
1. Install the [latest release](https://github.com/MrEAlderson/Insane-NotifSync/releases/latest) on both devices. **FYT / DUDU headunit? Always take the `arm` file**
2. Tap **Pair Device** on both, and check that they show the same code
3. On the headunit, turn on **Settings > Notifications Overlay**
4. Optional: turn on **Settings > Destination Sharing** on both

### Which file?
| File | For |
| --- | --- |
| `arm` | **FYT / DUDU headunits**, and every other phone or headunit. Take this one if you're not sure |
| `arm64` | Only 64-bit devices, such as phones from the last few years. Smaller download |
| `x86` | Only emulators on a PC |

Your two devices can use different files.

### Updates
The app tells you about new versions when you open it, and installs them for you. It picks the right file by itself. You can turn this off under **Settings > Updates**.
