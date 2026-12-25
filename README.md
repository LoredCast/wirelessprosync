# Wireless PRO Sync

Copy the on-board recordings of a RØDE Wireless PRO to your Android phone over USB-C. No computer needed.

<img src="docs/screenshot.png" width="300" alt="List of recordings on two transmitters, with a player">

- Copy recordings unchanged, as 32-bit float WAV
- Listen and scrub before copying
- Choose the folder, erase transmitters
- Under 100 kB, no ads, no internet access

## Install

Download the APK from [Releases](https://github.com/LoredCast/wirelessprosync/releases/latest). To get updates
automatically, add this repository to [Obtainium](https://github.com/ImranR98/Obtainium). Needs Android 10 or newer.

## Use

Plug a transmitter into the phone, allow USB access, and tap **Copy**.

The charge case is experimental: some phones do not detect its storage at all, and then only a direct
connection works. Check that the receiver is in its own slot; if the transmitters do not appear, take them
out and put them back in while the case is connected.

## Build

`./gradlew assembleRelease`, with JDK 21 and the Android SDK. See [how it works](docs/how-it-works.md).

## License

[GPL-3.0](LICENSE). Not affiliated with RØDE.
