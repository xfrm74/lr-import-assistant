# Samsung support ticket (draft): USB 3 link on Galaxy S26 Ultra resets intermittently, USB storage volume stays mounted but unreadable

## Summary
A USB 3 SD card reader (Lexar RW470) connected to the S26 Ultra USB-C port with only its original cable (no hub or adapter) is **intermittently** reset by the kernel.
All link resets so far happened with the phone on **battery**, 33 s – 41 min after plugging in
(8 of 8 attempts on 21–22 December, all with only light periodic reads). Battery power alone does not explain it: on 24 December
the same setup copied 535 GB on battery for 3 h 17 min without a single error, down to an empty battery. Under continuous load on battery the reads
also returned **corrupted data without any error** (23 December; two such reads were later seen on a wireless charger too). After the reset the SCSI disk goes offline, the exFAT volume is set read-only and every read returns EIO, while Android
keeps the volume "mounted" and shows no disconnect. Only unplugging and re-plugging the reader recovers it.
No error was seen with the same reader and card on a MacBook or on a Galaxy Tab S10, but those were limited tests; since the fault is intermittent, they do not rule out the reader or card.

## Device
- Samsung Galaxy S26 Ultra, SM-S948B (m3q), SoC QTI SM8850
- One UI 9.0, Android 17 (API 37), security patch 2026-12-05
- Build CP2A.260605.016.S948BXXS7BZL3, kernel 6.12.69-android16-6-p84ec37b-abogkiS948BXXS7BZL3-4k
- Battery 47–100 % (Lexar failures), temperature 22–33 °C, thermal state normal; power saving off on 21–22 December, on during the 23 December tests

## Accessories
- Lexar RW470 USB 3 card reader (VID:PID 21c4:0253, mass storage, bMaxPower 112 = declares up to 896 mA on a SuperSpeed link), connected with its original USB-C cable (about 10 cm): **no adapter, no hub, nothing else in between**, the same way on the phone and on the tablets
- Camera SD card, exFAT, about 380 GB of data (the test app only reads it, never writes)
- Controls: same reader + card on a MacBook (348 GB read, no error) and on a Galaxy Tab S10 (no error); both are limited tests, not repeated over many plug-ins or on comparable battery conditions. A Sony A7C II camera in USB mass-storage mode also works on the S26 (73 MB/s) without a drop.

## Steps to reproduce
1. Phone on battery, **not** charging. Plug in the Lexar RW470 with the card.
2. Read a file from the card every 16 s (4 KB random reads through the Storage Access Framework).
3. Within about 30 s – 4 minutes the read fails with `EIO` and does not recover.

## Observations
Failures on battery (time from plugging the reader in to the first EIO):

| Plugged in | First EIO | After |
|---|---|---|
| (charger removed 08:11) | 08:29:13 | 18 min after charger removed |
| 10:18:15 | 10:59:04 | 41 min |
| 11:10:16 | 11:12:52 | 2 min 36 s |
| 11:29:20 | 11:32:26 | 3 min 6 s |
| 13:01:46 | 13:05:15 | 3 min 29 s |
| 14:57:43 | 14:58:16 | 33 s |
| 22 Dec 15:55:12 | 22 Dec 16:10:26 | 15 min 14 s (screen off, phone idle, 120–330 mA) |
| 22 Dec 16:16:32 | 22 Dec 16:17:25 | 53 s (about 18 s after a 3–4.4 A load on the phone) |

On the **charger**, the same setup ran from 02:13 to 08:11 (about 6 h, including a 2 h continuous copy/verify test of 374 GB, 14 rounds, 5 996 files,
0 read errors, 0 differences, about 136 MB/s) with no failure.

Kernel log (bug report taken 11 s after the failure, kernel seconds since boot; wall-clock 14:57:43 = plug-in, EIO at 14:58:16):

    [104891.41] usb usb2-port1: warm reset change                          (plug-in)
    [104913.21] usb usb2-port1: do warm reset, full device                  (about 21 s after plug-in)
    [104913.78] usb 2-1: device not accepting address 2, error -71
    [104913.96] usb 2-1: reset SuperSpeed USB device number 2 using xhci-hcd
    [104925.28] sd 1:0:0:0: [sdf] tag#0 ASC=0x28 ASCQ=0x0                   (Unit Attention)
    [104925.28] sd 1:0:0:0: [sdf] tag#0 device offline or changed
    [104925.28] I/O error, dev sdf, sector 361240 op 0x0:(READ)
    [104925.32] exFAT-fs (sdf1[8:81]): Filesystem has been set read-only
    Android: StorageNotification "USB MEMORY Mounted as Read-Only UEVENT" at 14:58:16.775

Third capture (bug report taken within a minute of the failure, battery 45 %): the reset was `do warm reset, full device` followed by
`reset SuperSpeed USB device number 2 using xhci-hcd` **without** `error -71` and **without** a disconnect, i.e. the link reset itself succeeded and the
device kept its address. The first SCSI command after the reset (our 16 s read) returned Unit Attention `ASC=0x28` and the disk went offline
(12 s, 12 s and 15 s after the reset in the three captures, which equals the delay to the next read):

    [108366.88] usb usb2-port1: do warm reset, full device
    [108367.05] usb 2-1: reset SuperSpeed USB device number 2 using xhci-hcd
    [108381.99] sd 1:0:0:0: [sdf] tag#0 ASC=0x28 ASCQ=0x0
    [108381.99] sd 1:0:0:0: [sdf] tag#0 device offline or changed
    [108381.99] I/O error, dev sdf, sector 456664 op 0x0:(READ)

So the trigger is the warm reset of the SuperSpeed link; after it the Unit Attention is not retried and the SCSI device stays offline for good.
exFAT then reports `error, failed to access to FAT (err:-5)` and sets the file system read-only.

Further facts:
- `dumpsys usb`: `source_power=true`, `sink_power=false`, `host_connected=true`, `mIsUsbPortWet=false`; `dumpsys battery`: AC/USB/wireless powered all false. The system notification "Charging the connected device via USB" is shown at plug-in. The phone is the VBUS source for the reader.
- After the fault the reader still answers a standard USB `GET_STATUS` control request on endpoint 0 within 0 ms (checked at the failure and 20 s later), so the device is alive on the bus; the failure is at the SCSI/storage level after the link reset.
- Android does not report a removal: the volume stays `mounted` (later `mounted_ro`), apps get `EIO` on every read until the reader is replugged.
- Temperature during all failures was 22–33 °C (thermal state normal). The reader declares up to 896 mA (bMaxPower 112 × 8 mA on SuperSpeed; Android's API shows it as 224 mA), close to the 900 mA USB 3 limit; its real current draw was not measured.

## Silent data corruption under load on battery (23 December)
110 min continuous copy/verify test with the Lexar on battery (92 → 71 %, about 27 °C, power saving **on**, USB 3): 4 918 files, 314 GB copied and
read back. No `EIO` and no disconnect, but **26 reads returned wrong data while reporting success** (2 at 17:04, 3 at 17:06, 21 at 17:30).
The app detected them by reading every file twice from the card (page cache dropped in between); a re-read returned correct data.

- In 25 of the 26 cases the wrong data was the file's own content **shifted by 1024 or 2048 bytes** (21 × −1024, 2 × +1024, 2 × +2048),
  in spans from 2 KB to 1 MB. 1024 bytes is the SuperSpeed bulk packet size, so lost or repeated packets are a likely explanation (not proven).
- A comparable 2 h test on the charger (power saving off, 374 GB) had 0 bad reads.
- An application that copies without verifying would have stored damaged photos without noticing.

## Failures during continuous reading (23 December, evening)
Same setup, phone on battery (60 %, 24-27 °C, power saving on). The copy/verify test was started right after plugging the reader in.

| Plugged in | First failure | Read before it |
|---|---|---|
| 22:55:48 | 22:56:37, about 49 s | 11 files, 768 MB at about 147 MB/s |
| 22:58:30 | kernel reset about 42 s after the device appeared; the app's blocked read returned an error at 23:00:30 | 63 files, 4 GB at about 144 MB/s |
| 23:01:09 | 23:05:38, about 4 min 28 s | no test running, screen off, phone in Doze |

Kernel log of the second one (same signature as above, no `error -71` among the reset/disconnect lines of the app's summary):

    [26300.51] usb 2-1: new SuperSpeed USB device number 2 using xhci-hcd   (plug-in)
    [26342.63] usb 2-1: reset SuperSpeed USB device number 2 using xhci-hcd
    [26342.64] I/O error, dev sdf, sector 1563264 op 0x0:(READ)
    [26343.04] sd 1:0:0:0: [sdf] tag#0 ASC=0x28 ASCQ=0x0
    [26343.04] sd 1:0:0:0: [sdf] tag#0 device offline or changed

The day's earlier 110 min test under the same nominal conditions had no `EIO`, so how quickly the fault appears varies widely.

Control right after it (23:07:49-23:32, same reader and card re-plugged, phone on a **wireless charger**, power saving still on):
24 min of copy/verify, 1 278 files, 81.5 GB, **no `EIO`**, but **2 reads returned wrong data with a successful status** (23:20:30 and 23:20:34):
each a 1023-byte span starting on a 512-byte boundary, holding data that belongs 3072 or 1024 bytes further in the same file.
So silent corruption does not require battery power.

Then back on **battery** (23:34-23:57, reader re-plugged, power saving on): 22 min of copy/verify, 1 000 files, 64 GB,
**no `EIO` and 0 wrong reads**, about half an hour after several failures under the same nominal settings. The fault is intermittent,
and short comparisons of about 20 minutes cannot separate battery from charger.

## Long clean run on battery (24 December, night)
Same phone, reader and card, reader plugged in at 02:18:26, phone on battery from 42 % **down to 0 %** (3.81 V to 3.26 V), power saving on,
battery temperature 27 °C falling to 17 °C. Continuous copy/verify from 02:19 to 05:36 (3 h 17 min): at least 8 388 files, 535 GB, 19 full rounds,
**0 failed, 0 differences, 0 wrong reads**, about 139 MB/s copy and 91 MB/s check throughout. It ended at 05:39 when the battery was empty.

- A low battery, low battery voltage or power saving is therefore not sufficient to cause the fault.
- The run was a single plug-in, about 3 hours after several failures within minutes of plugging in.
- The battery was cooler (17–20 °C for most of the run) than in all recorded failures (22–33 °C). One run cannot show whether that matters.

Same morning (24 December, plug in the same orientation as before, logo and LED up): plugged in at 09:17:51, continuous copy/verify from
09:20:21, `EIO` at 09:28:21, **10 min 31 s** after plugging in (414 files, 26 GB, 0 wrong reads; battery 63 %, 28.5 °C, power saving off, USB 3).
The reader still answered `GET_STATUS` in 0 ms. This capture differs in timing: 30 s pass between the warm reset and the next reset
(30 s is the usual SCSI command timeout, so the link was probably dead for that time; not proven).

    [3718.486] usb usb2-port1: do warm reset, full device
    [3748.907] usb usb2-port1: not warm reset yet, waiting 60ms
    [3749.019] usb 2-1: reset SuperSpeed USB device number 2 using xhci-hcd
    [3749.170] I/O error, dev sdf, sector 54356704 op 0x0:(READ)
    [3749.564] sd 1:0:0:0: [sdf] tag#0 ASC=0x28 ASCQ=0x0   then "device offline or changed"

A later plug-in the same morning, again logo up (10:36:45, 30 min copy/verify, 1 343 files, 86 GB, battery 53 to 47 %, power saving off):
no `EIO`, but **2 reads returned wrong data with a successful status** (10:55:13 and 10:57:12), each showing data that belongs 3072 or
2048 bytes further in the same file. Silent corruption therefore also occurs with power saving off.
Another logo-up plug-in at 11:52 (30 min, 1 307 files, 83 GB, battery 39 to 33 %) again had no `EIO` but 2 wrong reads
(shifted by 1024 and 2048 bytes).

**USB-C plug turned over** (logo down): two 30 min runs were clean, but the third failed. Plugged in at 12:24:22, copy/verify from 12:24:45,
link reset at about 12:35:15, **10 min 53 s** after plugging in (464 files, 29 GB, 0 wrong reads; battery 30 %, 30.1 °C, power saving off, USB 3).
The reader again answered `GET_STATUS` in 0 ms and the volume stayed mounted. Here the hot reset itself failed first:

    [14964.551] usb usb2-port1: hot reset failed, warm reset
    [14964.551] usb usb2-port1: not enabled, trying warm reset again...
    [14964.802] usb 2-1: reset SuperSpeed USB device number 2 using xhci-hcd
    [14964.816] I/O error, dev sdf, sector 4066016 op 0x0:(READ)
    [14965.229] sd 1:0:0:0: [sdf] tag#0 ASC=0x28 ASCQ=0x0   then "device offline or changed"

Link resets therefore occur in both plug orientations (1 of 3 plug-ins each on that day). Wrong reads were seen only with the logo up
(2 of 3 plug-ins, against 0 of 3), which is too few to draw a conclusion.

## Control on a Galaxy Tab S10 Ultra, on battery (24 December)
SM-X920, SoC Mediatek MT6989, Android 17 / One UI 9.0, security patch 2026-11-05, kernel 6.1.162-android14-11-abX920XXSBEZK3.
Same Lexar reader and card on USB 3, tablet on battery (99 to 91 %), power saving off, same test app: 64 min of copy/verify,
8 rounds, 3 219 files, 205 GB, **0 failed, 0 differences, 0 wrong reads**. Then the reader was unplugged and plugged in again
for another 30 min run (1 494 files, 95 GB), also without any error. Two plug-ins are still few for a fault that often appears
shortly after plugging in.

## Longer control on the same tablet, on battery (27–28 December)
SM-X920 again, same Lexar reader with the same original cable, USB 3, tablet on battery, power saving off (card volume 5B2E-A632).
Continuous read test (every file read twice from the card and compared, nothing written to the device) for 240 min, battery from
about 90 % to 53 %: 11 793 files, 739.7 GB, **0 failed, 0 differences, 0 wrong reads**, about 106 MB/s. The reader then stayed readable
with a small probe read every 5 min until at least 02:17 (battery 35 %), 10 h 22 min after it was plugged in.
The app's total for this tablet: 12 h 17 min monitored on battery, 0 failures; it also recorded 2 removals of the reader or card
(not counted as failures, cause not confirmed).

For comparison, the S26 Ultra with a Lexar RW470 on battery had 20 failures in 6 h 08 min of monitoring (25–26 December).

## Second reader (USB 2.0, no-name): a different failure mode
Generic USB 2.0 reader, VID:PID 14cd:1212, declares 100 mA, same card, plugged into the same phone. Unlike the Lexar, the **whole device
disappears from the bus** and enumerates again, usually within 1–2 s. It is an inexpensive no-name reader, so take it as supporting data only.

| 22–23 Dec 2026 | Power | Result |
|---|---|---|
| 16:24–18:25, phone partly in use | battery 28–49 % | 14 disappearances; 13 returned within 1–2 s, the last one was not mounted again until 19:50 (phone locked) |
| 19:54–19:57 | battery 28 % | further disappearances / read errors |
| 20:15–22:23 (without a 15 min stretch on battery) | wireless charger | 1 h 53 min, none |
| 22:23–23:54 | battery | one, at 23:37:07 (1 h 13 min after the charger was removed, phone in use) |
| 23:59–07:10, phone lying untouched | battery 38 → 1 % | 7 h 11 min, none (until the phone ran out of power) |

- Kernel messages seen with these drops: `device descriptor read/64, error -71`, `device not accepting address`, `reset high-speed USB device`.
- Android shows "USB storage device was not removed safely"; every re-enumeration drops the app's USB permission.
- Many of the drops happened while the phone was being handled, so a marginal contact in the connector or in this reader is not excluded.
  The same reader works without errors on a MacBook.

## Expected behaviour
1. The SuperSpeed link stays up when the phone is on battery, as it does on the charger and on other hosts.
2. If the link is reset, the SCSI device is revalidated after the reset (Unit Attention is handled) and the volume keeps working, or at least Android unmounts/removes the volume so apps and the user can recover without physically replugging.

## Questions for Samsung
0. Why can the USB 3 host path return shifted data (by one or two 1024-byte packets) with a successful status?
1. Does the USB-C port supply VBUS differently on battery than on a charger (boost regulator, current limit, overcurrent protection / "hiccup" threshold, ripple)? Could the overcurrent or voltage-droop protection trigger the link reset?
2. Is there a known issue with SuperSpeed link training or U1/U2 link power management on kernel 6.12.69 / build ZL3 (the reset is `do warm reset, full device`; in two captures it is followed by `device not accepting address, error -71`, in the third the reset itself succeeds)?
3. Why does the SCSI disk go permanently offline after a successful warm reset (first command returns ASC 0x28, not retried) instead of being revalidated, and why does Android keep the volume mounted?
4. `dumpsys usb` reports `CurrentScrLckStateValue :STORMY_RESTRICT_MODE`: does this Samsung USB restriction mode affect host-mode storage?
5. Is a fix or a recommended workaround planned (software update, setting)?

## Attachments (available on request)
- Android bug reports taken right after failures (11 s after the last one; they contain personal data, please provide a secure upload channel)
- Timeline log of the test app (USB device events, battery, `pwr=` power state, probe reads)
- Short list of the kernel lines above (this document)

## Already tried / ruled out
- Different host: no error on a MacBook or a Galaxy Tab S10 with the same reader and card (limited testing, not conclusive)
- Low battery (one clean run from 42 % to 0 %), battery optimisation (app is exempt). Temperature: no correlation seen within 22–33 °C; the one long run at 17–20 °C was clean. Power saving: failures seen both off and on
- Charging the phone during the test: no failure in 6 h
- Turning the USB-C plug over: the link reset happens in both orientations
- Not yet tried: powered USB-C hub, other USB 3 reader, the same reader and card in another phone
