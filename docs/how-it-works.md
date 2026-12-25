# How it works

A transmitter (`19f7:0056`) or the charge case (`19f7:005e`, Charge Case+ `19f7:007c`) is a read-only
USB disk with a bare FAT32 volume. The app reads it itself through Android's USB host API, so it does
not depend on Android mounting it:

    UsbLink (bulk transfers) → ScsiDisk (SCSI, read commands only) → Fat32 → Engine → MediaStore or folder

- Recordings are 48 kHz, 32-bit float WAV. A file of size 0 is still being recorded.
- The FAT volume serial equals the USB serial of the transmitter, which tells two of them apart.
- Directory order is not chronological, so recordings are sorted by date.

## Charge case

- The case has one slot (LUN) per transmitter. They start out empty; a card shows up about 3 s after
  its transmitter is docked, without a USB event, so the app asks every second.
- The receiver has its own slot. A transmitter in that slot, or the receiver in a transmitter's slot,
  shows no recordings.
- Once, a transmitter docked before the case was connected only appeared after docking it again.
- With a SuperSpeed cable, the storage connects over the SuperSpeed lanes, apart from everything else
  in the case, and asks for 896 mA. With a USB 2 cable it sits behind the hub in the case.
- A docked transmitter can offer its own storage too. Reading it runs into timeouts or finds no file
  system, because the case has taken over the card. The app ignores it whenever a case is connected.

## Erasing

The storage is write-protected. Report `01 4A 01` to the HID interface of a transmitter deletes
everything on it; it answers `02 4A 41 <percent>`, or `02 4A 4E` if it refuses. The app sends this only
after confirmation, only if the card still holds the list that was shown, and only to the transmitter
whose serial number matches the card.

## Testing without hardware

`./gradlew test` runs the USB and FAT32 code against a fake device. For the whole app, a rooted AOSP
emulator can imitate the hardware with `dummy_hcd` and USB gadgets (`mass_storage` with
`removable=1 ro=1`, `hid` with `report_length=64`), once the `android.hardware.usb.host` feature is added.

## Releasing

Set `version` in `app/build.gradle`, add a section to `CHANGELOG.md`, then push a tag such as `v0.2.0`.

## Sources

- [krode](https://github.com/LinuxRenaissance/krode): the erase command
- [rode-raconteur](https://github.com/lgnap/rode-raconteur): measurements of the Wireless PRO
