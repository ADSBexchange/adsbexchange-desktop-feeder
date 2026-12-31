# ADS-B Exchange Desktop Feeder

[![CI](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/actions/workflows/ci.yml/badge.svg?branch=dev)](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/actions/workflows/ci.yml?query=branch%3Adev)
[![Security scan](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/actions/workflows/security.yml/badge.svg?branch=dev)](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/actions/workflows/security.yml?query=branch%3Adev)
[![CodeQL](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/actions/workflows/codeql.yml/badge.svg?branch=dev)](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/actions/workflows/codeql.yml?query=branch%3Adev)
[![Latest release](https://img.shields.io/github/v/release/ADSBexchange/adsbexchange-desktop-feeder)](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/ADSBexchange/adsbexchange-desktop-feeder/total)](https://github.com/ADSBexchange/adsbexchange-desktop-feeder/releases)
[![License](https://img.shields.io/github/license/ADSBexchange/adsbexchange-desktop-feeder)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Windows%2010%20%7C%2011%20x64-0078D6)

A Windows app that turns a PC and an RTL-SDR USB stick into an [ADS-B Exchange](https://www.adsbexchange.com)
feeder. Install it, plug in the stick, and it starts feeding.

**Beta.** It works, and it's being tested before a full release. For help, ask on ADS-B Exchange's
Discord server (Settings > Help in the app).

## What it does

- **Feeds ADS-B Exchange** with what the stick hears, decoded by [readsb](https://github.com/wiedehopf/readsb).
- **Takes part in MLAT**, which works out the positions of aircraft that don't broadcast them, once
  you've entered the antenna's position.
- **Sends the stats behind your feeder's stats page** on ADS-B Exchange.
- **Sets up the stick's driver itself.** No Zadig step: the first time a stick is plugged in,
  Windows asks for permission to install its driver, and feeding starts.
- **Shows what you're receiving:** a live feed and MLAT status, a radar of the aircraft around you
  with nearby airports (from above or in 3D, and it can replay the last 17 minutes), the aircraft
  list, and your lifetime history, milestones and reception range.
- **Runs quietly in the background**, from the notification area. It starts with Windows (Settings
  can turn that off), uses about 0.5% of the CPU, and on a laptop pauses on battery and holds back
  its stats on metered connections (both can be changed in Settings).

Windows 10 and 11, 64-bit.

## Install

1. Download the installer (`ADS-B-Exchange-Feeder.msi`) from this repository's
   [latest release](../../releases/latest) and run it. It's signed by JETNET, L.L.C. While the
   publisher is new, SmartScreen may still warn: choose **More info**, check the publisher is
   JETNET, L.L.C., then choose **Run anyway**. The app installs for everyone on the PC, so
   Windows asks for administrator permission. It asks again the first time a new stick is plugged
   in (to install its driver) and when you install an update; on a PC where you're not an
   administrator, an administrator needs to approve these.
2. Leave **Open ADS-B Exchange Feeder** ticked on the last page and click **Finish**.
3. Plug in the RTL-SDR stick. The first time, Windows asks for permission to install its driver:
   choose **Yes**. Feeding starts by itself.
4. For MLAT: in **Settings**, enter the antenna's position and its altitude, in metres or feet.

**Which stick?** Any RTL2832U-based RTL-SDR works. One built for aircraft, with a 1090 MHz filter
and amplifier inside (such as ADS-B Exchange's), receives far more than a general-purpose stick on
the same antenna. A stick with a Fitipower FC0012 or FCI FC2580 tuner can't tune to 1090 MHz at all,
and the app stops and says so; one with an FC0013 barely reaches it, and the app warns. If you use
an amplifier at the antenna that's powered through the cable, turn on
**Power an amplifier through the antenna cable (bias tee)** under Settings > Receiver.

**More than one RTL-SDR plugged in?** The feeder keeps to the stick it used last, as long as that
one is plugged in. To say which one it uses, choose it under Settings > Receiver, where an
**RTL-SDR** list appears when there's more than one: the feeder then uses only that stick, and
waits for it when it isn't there. Sticks are told apart by their serial numbers, so two with the
same one (many come as `00000001`) can't be: give one of them another with `rtl_eeprom -s`.

**Already have a receiver on your network?** A Raspberry Pi running dump1090-fa or readsb (or a
feeder image built on them) can feed ADS-B Exchange through the app instead, with no second antenna
or stick. In Settings > Receiver, choose **Another receiver on the network** and enter its address;
the app reads its Beast output, on port 30005 as standard. Enter that receiver's antenna position
for MLAT. Only use this for a receiver that doesn't already feed ADS-B Exchange itself: otherwise
ADS-B Exchange gets its aircraft twice, and two MLAT stations at one spot can upset MLAT.

**Using another program on the same PC?** A viewer such as PlanePlotter or Virtual Radar Server can
read what the feeder receives while it feeds: connect it to `127.0.0.1`, port 30005 (Beast format).
That port only answers on this PC, so use `127.0.0.1` and not the PC's network address. If another
program already has port 30005 when the feeder starts, the feeder uses a different port and names
it in `readsb.log` and under Settings > Sharing. Only one program can use the stick itself, so
start the other program as a reader, not on the stick.

**Using a program on another PC?** Other devices can't connect unless you turn on **Settings >
Sharing > Let other devices on my network read it too**, which is off as installed. With it on,
connect the other program to the address Settings then shows, port 30005 (Beast format). Beast has
no password, so any device on your network can then read the aircraft messages your receiver
hears; see [Privacy](#privacy). It's shared only while Windows has your network set to Private.
Windows sets every network to Public until it's told otherwise, so on your own network you may
need to change that first: Windows Settings > Network & internet, your Wi-Fi's or Ethernet's
properties, Network profile type. Away from home, on a network Windows has as Public, sharing
stops by itself. The installer adds the Windows Firewall rule this needs; with another firewall
product, allow TCP port 30005 to the feeder from your own network there.

Uninstalling (Settings > Apps) removes the app and its shortcuts. Your settings, history and
graphs stay in `%LOCALAPPDATA%\ADS-B Exchange Feeder`.

## Privacy

- **The receiver's position stays on the PC**, except that MLAT sends it to ADS-B Exchange, as
  every ADS-B Exchange feeder does. With MLAT privacy off, ADS-B Exchange's Leaderboard and public
  MLAT map list the feeder by name, and the map shows an approximate location (rounded to about
  1 km), never the precise one. With it on, the feeder is left off both. MLAT privacy is off to
  start with, as on ADS-B Exchange's own feeders.
- **It never appears on readsb's command line or in the log.** readsb gets it over a local gpsd
  connection that only readsb itself may open: any other program that connects is dropped first.
- **The stats** list the aircraft this PC hears, every 5 seconds. Each aircraft's distance and
  direction from the receiver are only included while MLAT is on.
- **The graphs and the record of when it was feeding stay on the PC.** They hold what the receiver
  heard (how many aircraft, how far, how strongly) and when, never where the receiver is.
- **The feeder ID** marks the feed as coming from this app. Share `readsb.log` only privately,
  since it contains the ID.
- The app checks GitHub for a newer release twice a day (Settings > About can turn that off).
  Apart from that, the feed, MLAT, the stats and a receiver on the network you choose to read, it
  makes no connections of its own.
- **Nothing on your network can connect to the feeder**, unless you turn on Settings > Sharing.
  Then any device on your network can read the aircraft messages the receiver hears, as they
  arrive: the Beast format has no password. The messages don't include the receiver's position,
  the feeder ID or any setting, but someone who reads them for a while could work out roughly
  where the receiver is, from which aircraft it hears and how strongly. The Overview page says
  while it's shared, and how many devices are connected.

## How it works

```
 Tray icon + window (Compose Desktop)          one JVM process, one copy per Windows user
        │ watches FeederEngine.status
        ▼
 FeederEngine (one thread) ── stats uploads ──► https://adsbexchange.com/api/receive/ (every 5 s)
   │                       ── MLAT client ──► ADS-B Exchange MLAT (feed1/feed2)
   │  gpsd server 127.0.0.1:<port> ──TPV──┐        ▲ Beast 127.0.0.1:30005
   │  stdin pipe + kill-on-close job      ▼        │
   ├──────────────────────────────► readsb.exe ────┘──► feed1.adsbexchange.com:30004
   │                                   │ writes json/, readsb.log
   └── rtlsdr-driver.exe list (every 3 s until a stick is ready) / install (elevated, on request)
```

| Piece | Where |
|---|---|
| Entry point: tray, window, single-instance lock, `--background` | `app/src/main/kotlin/.../Main.kt` |
| Runs readsb, gpsd, MLAT, stats and history; starts readsb once a stick with WinUSB is plugged in (or at once, reading another receiver on the network), restarts it after it exits, recovers from unexpected errors, and keeps the PC awake while feeding | `service/FeederEngine.kt` |
| readsb as a child process: stdin pipe for a clean stop, a kill-on-close job so it can't outlive the app | `service/ReadsbProcess.kt` |
| The MLAT client (a Kotlin port of mlat-client) | `mlat/` |
| Stats uploads, as ADS-B Exchange's stats package sends them | `service/StatsUploader.kt` |
| When it wasn't feeding, and whether that was a fault or the PC being off, asleep or paused (`feed-log.json`) | `data/FeedLog.kt` |
| The figures behind the Graphs page: a line every 5 minutes, a file a month (`graphs/`), kept for two years | `data/ReceptionLog.kt` |
| Where every aircraft was over the last 17 minutes, for the replay and the 3D paths: in memory only | `data/FlightPaths.kt` |
| The radar from above, in 3D (with its small aircraft models), and the replay | `ui/RadarScreen.kt`, `ui/TiltedRadar.kt`, `ui/AircraftModels.kt`, `ui/Replay.kt` |
| Sharing with the network (Settings > Sharing): a one-way copy of readsb's Beast output on the PC's network address | `service/BeastRelay.kt` |
| Finding sticks and installing WinUSB | `service/SdrDriver.kt`, `native/rtlsdr-driver/` |
| Which stick readsb opens when there's more than one | `service/StickChoice.kt` |
| Windows calls through JNA: connection owners, job object, keep awake, power and metered status, whether the network is private | `service/Win32.kt`, `service/PowerConditions.kt` |
| Checking GitHub for a newer release | `service/UpdateChecker.kt` |
| Settings, paths and lifetime history | `data/` |
| Screens | `ui/` |

Settings and paths: `%LOCALAPPDATA%\ADS-B Exchange Feeder`. The feeder ID is a random UUID ending
in `ad5bde5c`, which marks desktop feeders.

### The stick's driver (no Zadig)

Windows binds RTL2832U sticks to a TV-tuner driver, or to none. librtlsdr needs Windows' own WinUSB
driver on the stick's interface 0, which users normally install by hand with Zadig.
`rtlsdr-driver.exe` (`native/rtlsdr-driver/`) does it for them, using
[libwdi](https://github.com/pbatard/libwdi), the library behind Zadig:

- `rtlsdr-driver list` reports RTL-SDR sticks (librtlsdr's table of USB IDs), their current
  driver and their serial numbers, as JSON, without admin rights.
- `rtlsdr-driver install` runs elevated, through Windows' permission prompt, when a stick without
  WinUSB is plugged in. With a stick chosen in Settings, it's `install --serial <serial>`: only
  that stick's driver is changed.

**What the install changes on the PC** (your IT people may want to know, since it touches the
machine's certificate stores):

- libwdi writes a driver package beside `rtlsdr-driver.exe`, in Program Files, where only
  administrators can write: an INF for `USB\VID_xxxx&PID_xxxx&MI_00` that uses the WinUSB driver
  built into Windows, plus a catalog file. The helper deletes it afterwards.
- To sign the catalog, libwdi creates a self-signed certificate named after the device
  (`CN=USB\VID_0BDA&PID_2838&MI_00 (libwdi autogenerated)`). It adds the certificate to the
  machine's Trusted Root and Trusted Publisher stores, signs the catalog, and deletes the
  certificate's private key, so it can't sign anything else.
- Windows then installs the package for that interface only. Other interfaces and devices are left
  alone. Programs that used the stick as a TV tuner won't work with it afterwards, as with Zadig.

`native/patches/libwdi-inbox-winusb.patch` drops libwdi's Windows 7 co-installers and uses the INF
form Microsoft documents for Windows 8 and later.

### readsb on Windows

readsb is written for Linux: it uses epoll, eventfd, POSIX signals, `fcntl`, `mmap` and BSD
sockets as plain ints. The Windows build keeps upstream readsb nearly unchanged, with shims for the
rest:

| Piece | Where |
|---|---|
| Pinned sources: readsb, librtlsdr, libusb, zstd, zlib, wepoll, libwdi | `native/cmake/deps.cmake` |
| Build: readsb and its dependencies, statically linked into one `readsb.exe` | `native/CMakeLists.txt` |
| POSIX layer, force-included into every readsb file | `native/compat/win_compat.h`, `win_compat.c` |
| Stand-ins for `<sys/socket.h>`, `<sys/epoll.h>`, `<termios.h>`, … | `native/compat/include/` |
| The few source changes the shims can't make (each explained in its header) | `native/patches/readsb-windows.patch` |
| librtlsdr with WinUSB's RAW_IO on for the sample stream (see MLAT timing below) | `native/patches/rtlsdr-winusb-raw-io.patch` |
| zlib with upstream's unreleased gzwrite overflow fix | `native/patches/zlib-gzwrite-overflow.patch` |

How the shims work:

- **File descriptors.** The shims give out ints in separate ranges (C runtime fds, wepoll handles,
  sockets) and route each `read`, `write` and `close` by range.
- **epoll** is [wepoll](https://github.com/piscisaureus/wepoll). Without eventfd, readsb takes the
  same route as its macOS build (`NO_EVENT_FD`).
- **errno.** Winsock errors are translated to errno values.
- **Windows differences that would fail quietly:** `rename()` replaces an existing target as in
  POSIX; files open in binary mode; invalid fds return `EBADF` instead of aborting; `SO_REUSEADDR`
  is dropped, since on Windows it would let a second process take a listening port; absolute-time
  sleeps use a high-resolution waitable timer.
- **Stopping.** readsb shuts down cleanly when its stdin closes, which is how the app stops it.
- **Not supported:** serial Beast devices, globe-history symlinks and the interactive console mode.
  The feeder needs none of them.

### MLAT timing on Windows

MLAT compares when the same message reached different receivers, using readsb's timestamps, which
count the stick's samples. Losing samples between the stick and readsb shifts the count, and the
MLAT server sees a clock jump. Without WinUSB's RAW_IO policy, Windows passes queued USB reads on
one at a time, and in the gap between two the RTL2832U's small FIFO can overflow. librtlsdr doesn't
ask for RAW_IO, so `native/patches/rtlsdr-winusb-raw-io.patch` turns it on (readsb's log says
"WinUSB RAW_IO on for the sample stream"). With it, a desktop feeder's bad-sync score stays at 0
over long runs.

To check a feeder: the 10-minute `mlat:` lines in `readsb.log` give the MLAT server's figures
(nearby feeders in sync, outliers, and a bad-sync timeout, where anything above 0 means the server
isn't using it for positions).

## Building

Needs JDK 17, Docker Desktop and PowerShell 7 (`tools\spike-test.ps1` uses an API Windows
PowerShell 5.1 lacks). Nothing else is installed: the C compiler is the
`mstorsjo/llvm-mingw` image, pinned by digest.

```powershell
$env:JAVA_HOME = '<path to a JDK 17>'
tools\build-native.ps1          # -> native\build\readsb.exe and rtlsdr-driver.exe
.\gradlew.bat :app:test         # the tests
.\gradlew.bat :app:run          # the app (uses your real settings folder)
.\gradlew.bat :app:buildMsi     # the installer, into Releases\
```

- **Without a stick or reaching ADS-B Exchange:** point `FEEDER_HOME` at a scratch folder whose
  `settings.json` has `"feedAdsbx": false`.
- **The screens with live data and no stick:** make a capture with
  `java tools/adsb-sim/AdsbSim.java tools/testdata/preview.iq tools/testdata/preview.json 120`, then
  run `.\gradlew.bat :app:runPreview`. The feed and MLAT go to stand-ins on 127.0.0.1.
- **The engine tests** need `tools\testdata\spike.iq`, which `tools\spike-test.ps1` creates; they're
  skipped without it. `tools\spike-test.ps1` also checks readsb end to end against local stand-ins.
  Tests never reach ADS-B Exchange: test runs accept only 127.0.0.1 targets.
- **Dependencies are locked:** `app/gradle.lockfile` and `buildscript-gradle.lockfile` hold every
  version, and `gradle/verification-metadata.xml` every artifact's SHA-256. To change one, edit
  `gradle/libs.versions.toml` and build with `--write-locks --write-verification-metadata sha256`.
- **The installer** is WiX 3 (`installer/Product.wxs`), which the build downloads and checks
  against a pinned SHA-256. It installs per machine to `C:\Program Files\ADS-B Exchange Feeder`.
- **Release builds are signed** (maintainers): `.\gradlew.bat :app:buildMsi -Psign` signs the
  launcher, `readsb.exe` and `rtlsdr-driver.exe`, then the MSI, through Azure Artifact Signing, and
  verifies each signature. It needs the Artifact Signing client tools, an `az login` with signing
  rights, and the signing account's `metadata.json` (default `C:\ArtifactSigning\metadata.json`).

## Security

- Every source is pinned: C libraries by commit, JVM libraries by version and SHA-256, the build
  image by digest, WiX by SHA-256.
- `tools/security-scan.ps1` runs gitleaks, osv-scanner, semgrep and syft in containers, and writes
  `security/scan-summary.md` and a CycloneDX SBOM (`security/sbom.cdx.json`).
- The app listens on the network only while Settings > Sharing is on (off as installed), and
  readsb never does: it's bound to 127.0.0.1. While sharing is on, the app itself listens on the
  PC's network address and copies readsb's Beast output to each device that connects; what a
  device sends is discarded and never reaches readsb. Who may connect is limited four ways: only
  while Windows has the network set to Private (checked every 10 seconds; sharing stops when it
  isn't), only on that network's address, only from addresses on its subnet, and at most 8 devices.
  The installer adds one Windows Firewall rule for it: TCP port 30005, to the app alone, on
  Private networks, from the local subnet. With sharing off the rule lets nothing in, as nothing
  listens.
- To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Licensing

GPL-3.0-or-later ([LICENSE](LICENSE)): readsb and the MLAT client are GPL-3, and librtlsdr is
GPL-2.0-or-later. `readsb.exe` also contains wepoll (BSD-2-Clause), zlib (zlib licence), libusb
(LGPL-2.1+) and zstd (BSD). `rtlsdr-driver.exe` contains libwdi (LGPL-3.0+), modified as described
above. The installer also contains the Java libraries (Compose Multiplatform, Kotlin, AndroidX and
others: Apache-2.0), JNA (used under Apache-2.0), org.json (public domain), Skiko with Skia
(BSD-3-Clause) and ICU data (Unicode), a Java runtime (Eclipse Temurin 17, GPL-2.0 with the
Classpath Exception), DM Sans (SIL OFL) and airport data from [OurAirports](https://ourairports.com/data/)
(public domain).

In the app, Settings > About shows the copyright, the no-warranty notice and a **Source code**
button that opens this repository at the exact commit the build came from. **Open-source
licences** lists every component with its full licence text.
