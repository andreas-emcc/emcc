# WinTAK's S1 to S5, as recorded (M10 T2, L5)

The five units of cot's criterion 38 (`docs/plugins/briefs/cot.md`), sent by the owner from WinTAK-CIV 4.1 through the ESA's TAK Server on 2026-11-24 and recorded by a raw TCP client on its CoT port. Each file is one event exactly as the client received it, the XML declaration included.

The owner imported a TAK data package the ITA made (the same type, `<mil2525c SIDC>`, `<amp>` and `<remarks>` as the owner's units of 2026-11-05, at test positions in Sundsvall, latitude ≠ longitude) and sent each unit with WinTAK's Send. WinTAK wrote the events itself: new `time` and `start`, `stale` 7 days on, `hae`, `ce` and `le` as `9999999` (the package had `9999999.0`) and its own attribute order. TAK Server added `_flow-tags_`, which every TAK client receives.

Left out: WinTAK's own position reports and its connection events of the same session, which carry the machine's account id, callsign and device.

| File | CoT type | `mil2525c/@SIDC` | Setting |
|---|---|---|---|
| `S1.xml` | `a-f-G-U-C-I` | `SFGPUCI--------` | baseline infantry |
| `S2.xml` | `a-f-G-U-C-I-B` | `SFGPUCI----G---` | "battalion" (the code says `G`, regiment) |
| `S3.xml` | `a-f-G-U-C-I-B` | `SFGPUCI--A-G---` | "HQ" (`A` at the 10th character, part of the function) |
| `S4.xml` | `a-f-G-U-C-I-C` | `SFGPUCI----F---` | `<amp>` and the same as `<remarks>` text |
| `S5.xml` | `a-f-S-S-C-L` | `SFSSCL---------` | sea surface combatant |

Used by `specs/criteria/cot-wintak.spec.ts`, which sends them with fresh times (their `stale` is 2026-12-01).
