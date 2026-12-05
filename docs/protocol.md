# Protocol

The authoritative wire format. Change this file first, then both sides.

Packets are short plain-text lines on UDP `9000`. The first word is the kind. No length prefix.

| First word | Rate | Direction | Purpose |
|---|---|---|---|
| `DS4P` | 30–60 Hz | Android → iPad | Controller frame |
| `NAME` | 2 s | Android → iPad | Controller name for the UI |
| `ID` | 2 s, same round as `NAME` | Android → iPad | Device identity, the card key |
| `MOVED` | on change | Android → iPad | Slot changed, drop the stale card |
| `PING` / `PONG` | 0.5 s | iPad → Android → iPad | Round-trip latency |
| `WHOAMI` / `HERE` | on scan | Android → iPad → Android | Find iPads on the subnet |

`FORGET <id>` also travels on this port. The iPad sends it when "Forget" is tapped; Android drops
that device's binding and mapping and does not reply.

## Controller frame

```
DS4P <port> <seq> <bits_hex> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY> [K|V]\n
```

| Field | Type | Meaning |
|---|---|---|
| `port` | 0..3 | 0 is P1, 3 is P4. The iPad creates the fake controller on the first packet for that port |
| `seq` | int, increasing | Frame counter. Also proves the phone is still sending |
| `bits_hex` | `%03x` | 12-bit button bitmap |
| `lx ly rx ry` | -1.000..1.000 | Sticks, three decimals |
| `l2 r2` | 0.000..1.000 | Analog triggers |
| `hatX hatY` | -1 / 0 / 1 | D-pad |
| `K\|V` | optional | `K` physical pad (default), `V` on-screen pad |

```
DS4P 1 10596 000 0.000 0.000 0.000 0.000 0.000 0.000 0 0
DS4P 1 10597 001 0.412 -0.334 0.000 0.000 1.000 0.000 0 0
```

### Bitmap

| bit | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| RetroPad | ✕ (B) | ○ (A) | △ (Y) | □ (X) | L1 | R1 | L2 | R2 | L3 | R3 | START | SELECT |

### Companion packets

```
NAME  <port> <K|V> <controller name>
ID    <port> <K|V> <device id>
MOVED <old port> <new port> <K|V> <device id>
```

- `NAME` is sent every 2 s while hot-plug monitoring runs. The virtual pad sends
  `NAME <port> V 屏幕手柄` (the literal UI label for "on-screen pad") every 5 s.
- `ID` carries the device identity below. The UI uses it as the card key.
- `MOVED` is sent when a slot changes, with the new slot and the same id. `-1` means "nowhere".
  The UI deletes the old card on receipt instead of waiting for a timeout.
- All three are low rate and stay out of the frame loop.

### Device identity

Identity comes from the hardware, never from the port.

| Device | Source | Result |
|---|---|---|
| DS4 | `EVIOCGUNIQ` reads the Bluetooth MAC | `B8:54:BB:6B:51:4F` |
| Xbox 360 | no `uniq` in the kernel | device name, `Microsoft X-Box 360 pad` |
| Two pads, same name | number in discovery order | second one gets `#2` |

The id is the primary key on both sides: `K:<id>` / `V:virtV` for iPad cards, the binding table and
the blocklist on Android. A port only says which slot it points at now, so unplugging and replugging
keeps mappings and cards in place.

`FORGET <id>` deletes the record on Android and the card on the iPad. It is irreversible: the next
appearance counts as a new pad with a default mapping.

### Sweep: WHOAMI / HERE

Android builds a /24 from its own address, sends a 7-byte `WHOAMI` to port `9000` of hosts 1–254, and
lists every host that answers `HERE <model · OS version>` within 1.2 s. Picking one fills the address
field and pushes the configuration. The list shows the identity string, never the IP.

```
WHOAMI
HERE iPad mini 2 · iOS 12.5.8
```

Model comes from `uname()` (`iPad4,4` and friends are translated; unknown values are shown as-is).
Version comes from `ProductVersion` in `/System/Library/CoreServices/SystemVersion.plist`. Hostname is
not used — a screen of "iPad" tells you nothing.

Only hosts running `dsipadd` answer. The full sweep is under 2 KB.

### Mapping

`MAPn` is a 12-entry table meaning "target bit ← source bit", default `0,1,2,…,11`. Swapping ○ and △
is `0,2,1,3,4,5,6,7,8,9,10,11`. Mapping happens on the phone, so a remap never re-installs the dylib.

## Sequence

```
Android (PadBus + accessibility)            iPad (rdmfi)
  DS4P 60 Hz ─────────────────────────────▶ first packet for port N
                                            fake GCController created
  PING <n> every 0.5 s ───────────────────▶
  ◀───────────────────────────── PONG <n>
```

Cards come from slots in the local PadBus. The iPad only builds cards by port number. Phone-side
configuration lives in SharedPreferences and survives restarts.

## iPad side

A launchd daemon handles the data plane; the app only displays, because apps are suspended in the
background and daemons are not.

```
Android / virtual pad
   │ DS4P ... K|V        UDP → iPad:9000
   ▼
dsipadd (LaunchDaemon)
   ├── raw packet ───────────────▶ 127.0.0.1:9003  rdmfi (virtual MFi in RetroArch)
   └── @<source ip># + packet ───▶ 127.0.0.1:9009  DsiPad UI (strips the prefix)
```

- `9003` gets raw packets. Only the mirror path carries the `@ip#` prefix, which the UI uses for latency.
- Four kinds pass through: `DS4P `, `NAME `, `ID `, `MOVED `. `PING` and status chatter are not
  forwarded, so the UI cannot mistake them for a controller.
- `FORGET ` bypasses `dsipadd` and goes straight to Android `9000`.
- The UI never forwards. Two forwarders would deliver packets twice and stale ones would overwrite
  button state.
- Card key: `K:<id>` or `V:virtV`.

### Latency

`dsipadd` runs `rtt_thread` next to the receive loop; a loop blocked in `recvfrom` would let packets
pile up in the socket buffer.

- Every 0.5 s it sends one `PING <port>` for each port active in the last 3 s, with a 40 ms timeout
  and at most two receives. Only a matching `PONG <number>` counts, so a late reply from the previous
  round is never used.
- Each port is smoothed on its own: `new = old × 0.7 + sample × 0.3`, converged in about 2 s.
- The value goes to `127.0.0.1:9003` as `RTT <port> <ms>`. rdmfi draws it over the game: under 20 ms
  green, 20–40 ms yellow, over 40 ms red.
- Three seconds without a packet resets the port and removes the overlay entry.

## Ports

| Port | Owner | Purpose |
|---|---|---|
| 9000 | dsipadd (iPad) | Receives `DS4P`, `NAME`, `ID`, `MOVED`, `FORGET`; answers `PING` |
| 9003 | rdmfi (iPad local) | Virtual MFi input, plus `RTT` |
| 9009 | DsiPad (iPad local) | UI mirror, `@ip#` prefixed |
