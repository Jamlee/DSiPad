# dsipadd

The iPad data-plane daemon. `launchd` keeps it resident.

## What it does

It binds `9000` and receives packets from the phone. Each data packet goes to the loopback ports whose
target is alive: raw to `127.0.0.1:9003` (`rdmfi`, RetroArch) and `127.0.0.1:9004` (`rdmfi`, PPSSPP), and
with an `@<source ip>#` prefix to `127.0.0.1:9009` (the DsiPad UI).

A port counts as alive for three seconds after the last `UP <port>` heartbeat that names it, so a closed
game stops receiving packets instead of collecting them.

Seven kinds are forwarded: `DS4P `, `NAME `, `ID `, `MOVED `, `FORGET `, `GONE ` and `MTRIG `.

| Packet | Rate | Handling |
|---|---|---|
| `DS4P ` | 30–60 Hz | Marks the port as seen; forwarded to every live target, then mirrored |
| `NAME ` | every 5 s | Forwards the real controller name; the UI replaces the IP line |
| `ID ` | every 5 s, same round as `NAME` | Forwards the device id, which is the UI card key |
| `MOVED ` | on change | Forwards the slot change; the UI deletes the old card |
| `FORGET ` | on demand | Forwards the forget; `rdmfi` drops the card |
| `GONE ` | on close | Forwards the close |
| `MTRIG ` | on a macro | Forwards to `rdmfi` for replay |

Three kinds are handled here and go no further:

| Packet | Handling |
|---|---|
| `OPEN ` | `OPEN retroarch` brings RetroArch to the front through `LSApplicationWorkspace`. Consumed, never forwarded |
| `MODE ` | With a game in front, the guide key opens the board; with the board in front, it is mirrored so the chooser toggles |
| `WHOAMI` | Answers `HERE <device name>`, which is how the phone's scan identifies this iPad |

Everything else, `PING` and `STATUS` included, is neither forwarded nor mirrored.

## Latency probe

`rtt_thread` runs beside the receive loop. Every 0.5 s it sends one `PING <port>` to Android `9000` for
each port seen in the last 3 s, with a 40 ms timeout, and accepts only `PONG <same number>`.

Each round runs twice: the first pass merely wakes the phone's Wi-Fi out of power save, which always
costs about 10 ms more, and only the second pass is measured. Without that, the first port of a round
carried the wake-up cost and the readout said `P1 17 ms, P2 7 ms`, as if two pads had different links.

Each port is smoothed exponentially (α=0.3) and published as `RTT <port> <ms>` to both `rdmfi` ports,
where the overlay draws it. The thread is separate, so a blocked probe never backs up controller
packets.

## Build

On a Mac, cross-compiled for the device. Nothing compiles on the iPad. The command is in
`docs/build.md`.

`devices.h` holds the identifier to market name table (`iPad4,4` becomes `iPad mini 2`), generated from
`devices.json` by `test/gen_devices.py`. The app's title line reads the same table, so the two cannot
disagree.

## Install as a LaunchDaemon

```sh
cp dsipadd /chimera/demo/dsipadd
ldid -S -S/chimera/demo/ent3.plist /chimera/demo/dsipadd     # sign at the final path
cp com.jamlee.dsipadd.plist /Library/LaunchDaemons/
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist 2>/dev/null
launchctl load -w /Library/LaunchDaemons/com.jamlee.dsipadd.plist
launchctl list | grep dsipadd      # expect <pid> 0 com.jamlee.dsipadd
```

## Troubleshooting

- `launchctl list` shows `-  -9` and no process: the signature is not on the final file. Run `ldid`
  again and reload.
- Log says `bind 0.0.0.0:9000 failed errno=48`: an old DsiPad instance still holds the port. Run
  `killall -9 DsiPad`.
- Runtime log: `/chimera/demo/dsipadd.log`, one line every 500 packets.
- `error: use of undeclared identifier 'TOK_OPEN'`: a stale staging copy of `proto.h` was compiled
  instead of the repo's. Copy `ios/proto.h` next to `dsipadd.c` and build again.
- The `OPEN retroarch` toggle never fires, and `dsipadd.log` shows a fresh start line right after each
  press: the daemon died on that packet. Never call `SBFrontmostApplicationDisplayIdentifier` from this
  root daemon. It faults with `EXC_BAD_ACCESS` (0x10000003) on iOS 12 and takes the process down, so the
  packet is lost. The toggle keeps its own `gFront` bundle id instead, updated only after an open
  succeeds.
