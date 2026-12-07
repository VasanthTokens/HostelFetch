# HostelFetch

An Android app that watches YouTube channels and downloads their NEW videos
by itself when your phone connects to Wi-Fi. No clicking needed.

Built for college hostels where Wi-Fi is weak or only works at some hours.

## What it does
- Watch many channels at once
- Checks for new uploads every hour in the background
- Downloads only on Wi-Fi (college modem or a friend's hotspot). It never uses mobile data.
- Shows a notification when a video is saved
- Saves videos in Movies/YTWatcher on your phone
- Keeps a history of downloaded videos
- Adds a channel as "start from now": old videos are not downloaded

## Download
Go to the [Releases](../../releases) page and install `HostelFetch.apk`.
You may need to allow "Install unknown apps" and tap "Install anyway" on the Play Protect warning.

## How it works
| Part | Job |
|---|---|
| WorkManager | Runs the check every hour in the background |
| ConnectivityManager | Checks that the phone is on Wi-Fi with working internet |
| youtubedl-android (yt-dlp) | Finds and downloads the videos |
| MediaStore | Saves videos to the phone's gallery folder |
| SharedPreferences (JSON) | Stores channels, seen videos and history |
| Notification | Tells the user what was downloaded |

## Problems I solved
- A phone hotspot counts as "metered", so the usual Wi-Fi-only rule blocked it. I used my own Wi-Fi check instead.
- YouTube sometimes says "Sign in to confirm you're not a bot". The app now waits 2 hours, tries another method, and shows a clear message.
- yt-dlp gets old quickly. The app updates it by itself when on Wi-Fi.

## Tech
Kotlin, Android Studio, WorkManager, yt-dlp (youtubedl-android), FFmpeg

## Run it yourself
1. Clone this repo and open it in Android Studio
2. Connect an Android phone (arm64) with USB debugging on
3. Click Run

## Note
This is a student learning project for personal use. Download only videos
you are allowed to save, and follow YouTube's terms.

## Author
Ponvasanth S (Vaxx), M.Sc. Data Science student, Chennai
