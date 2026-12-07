# WinTAK symbol fixtures (T-129, criterion 38): as recorded

S1 to S5 are copies of the ITA's recordings of WinTAK-CIV 4.1 (M10 L5, `tests/integration/fixtures/wintak/S1.xml` to `S5.xml`, with their own README), made on 2026-11-24 through the ESA's TAK Server. Each file is one event exactly as a raw client received it: the XML declaration, WinTAK's own times and attribute order, `hae`, `ce` and `le` as `9999999`, and TAK Server's `_flow-tags_`. The positions are in Sundsvall (latitude differs from longitude). The `stale` time is 2026-12-01; the tests parse the events without a clock.

They replace the set PCA-cot reconstructed on 2026-11-05 from the handover's values (the owner's first send was not kept). The types, `<mil2525c SIDC>`, `<amp>` and `<remarks>` are the same as in that set. File names keep the `wintak-S<n>.xml` form that `SymbolCodesTest` reads.

| File | CoT type | `mil2525c/@SIDC` | Setting |
|---|---|---|---|
| `wintak-S1` | `a-f-G-U-C-I` | `SFGPUCI--------` | baseline infantry |
| `wintak-S2` | `a-f-G-U-C-I-B` | `SFGPUCI----G---` | "battalion" (the code says `G`, regiment) |
| `wintak-S3` | `a-f-G-U-C-I-B` | `SFGPUCI--A-G---` | "HQ" (`A` sits at the 10th character, part of the function) |
| `wintak-S4` | `a-f-G-U-C-I-C` | `SFGPUCI----F---` | amplifiers: `<amp>` and the same as `<remarks>` text |
| `wintak-S5` | `a-f-S-S-C-L` | `SFSSCL---------` | sea surface combatant |

Do not edit the XML files: a change of the recording goes through the ITA's folder.
