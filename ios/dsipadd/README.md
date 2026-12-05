# dsipadd

The iPad data-plane daemon. `launchd` keeps it resident. It binds `9000`, receives packets from the
phone and fans them out two ways: raw to `127.0.0.1:9003` (`rdmfi`), and with an `@<source ip>#`
prefix to `127.0.0.1:9009` (the DsiPad UI).

Four packet kinds pass through. Anything else, `PING` and `STATUS` included, is neither forwarded
nor mirrored.

| Packet | Rate | Handling |
|---|---|---|
| `DS4P ` | 30–60 Hz | Marks the port as seen, forwards both ways |
| `NAME ` | 2 s | Forwards the real controller name; the UI replaces the IP line |
| `ID ` | 2 s, same round as `NAME` | Forwards the device id, the UI card key |
| `MOVED ` | on change | Forwards the slot change; the UI deletes the old card |
| `OPEN ` | on demand | `OPEN retroarch` brings RetroArch to the front via LSApplicationWorkspace; consumed, never forwarded |

`FORGET ` also arrives on `9000`. When "Forget" is tapped, the UI sends it straight to Android;
`dsipadd` is not involved.

## Latency probe

`rtt_thread` runs beside the receive loop. Every 0.5 s it sends one `PING <port>` to Android `9000`
for each port active in the last 3 s, with a 40 ms timeout, accepting only `PONG <same number>`. Each
port is smoothed exponentially (α=0.3) and published as `RTT <port> <ms>` to `9003`, where `rdmfi`
draws the overlay. Because the thread is separate, a blocked probe never backs up controller packets.

## Build

```sh
cp ../proto.h ../devices.h .          # generated headers, both are needed
clang -O2 -o dsipadd dsipadd.c -framework CoreFoundation
```

`devices.h` holds the identifier → market name table (`iPad4,4` → `iPad mini 2`) generated from
`devices.json` by `test/gen_devices.py`. The App's title line reads the same table, so the two
never disagree.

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
- Log says `bind 9000 failed errno=48`: an old DsiPad instance still holds the port. Run
  `killall -9 DsiPad`.
- Runtime log: `/chimera/demo/dsipadd.log`, one line every 200 packets.
- `error: use of undeclared identifier 'TOK_OPEN'`: the copy of `proto.h` beside `dsipadd.c` is
  older than the repo. Re-run the `cp` in Build; a stale staging directory silently compiles the
  old protocol.
- The `OPEN retroarch` toggle never fires and `dsipadd.log` shows a fresh `启动` line right after
  each press: the daemon died on that packet. Do not call
  `SBFrontmostApplicationDisplayIdentifier` from this root daemon — it faults with
  `EXC_BAD_ACCESS` (0x10000003) on iOS 12 and takes the process down, so the packet is lost.
  The toggle keeps its own `ra_front` flag instead, updated only after an open succeeds.
