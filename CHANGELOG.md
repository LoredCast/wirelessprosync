# Changelog

## 0.1.1

- With the charge case, only the storage of the case is read. Before, the app could hang for minutes on
  a docked transmitter and then report a missing FAT32 file system.
- A device that does not answer no longer blocks the app after the connection changes
- The USB report lists what connected and disconnected, and when

Known limit: some phones do not detect the storage of the charge case. Connect the transmitters directly then.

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
