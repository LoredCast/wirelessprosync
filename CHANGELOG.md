# Changelog

## 0.1.0

First release.

- Lists the recordings on a Wireless PRO transmitter and copies them to the phone, unchanged
- Plays recordings straight from the transmitter, with a waveform to scrub through
- Copies to any folder, optionally one per transmitter and with the date in the file name
- Erases a transmitter after asking, and warns about recordings that are not on the phone

Known limits

- Connecting a transmitter directly is reliable. The charge case is experimental: it has been
  tested on a simulated case, but not yet confirmed with a real one on a phone.
- Erasing uses a command found by other open-source projects, and has only been tested on a simulated
  transmitter so far. Check your copies first.
