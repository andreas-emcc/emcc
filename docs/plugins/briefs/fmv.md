# Brief: fmv

- Status: **Approved by the owner (2026-11-14, VP A and VR A)**; its draft was merged as `4fed80e2` (VS A) · Milestone: M8 · Task: T-207 (brief), T-209 (plugin) · Agent: PCA-fmv (new; its browser-check port from the MCA)
- **The owner's decisions:**
  - VJ C (2026-11-14): FMV in M8, MPEG-2 too;
  - ADR-0057's points as the owner gave them on 2026-11-14: the APP-6 camera, the open arc, an endless `GET`, ECore's conversion, never converting H.265;
  - in the PDA's session, 2026-11-14: the camera symbol a **UAV with photographic reconnaissance** (A), the video in a **floating window** (A), and an MPEG-2 stream that **waits for a free conversion slot** (A).
  - **Assumptions F1 to F8** (end of this brief), the PDA's, **accepted by the owner** (VR A, 2026-11-14); the three answers above confirmed (VP A).
- **Updated 2026-11-15 after PCA-fmv's first build** (`integration/sdk-v1.8` `d723fb75`; the owner's WA on its departures):
  - **Accepted (WA A):** the arc's data type is `fmv.field-of-view` (the data model refuses `fmv.fieldOfView`), and a link's data source is its key, its name in lower case with other characters turned into hyphens (section 3).
  - **Not accepted (WA B):** a renamed link keeps its camera and its arc. It needs a stable link id: **CR-0047** (SDK 1.8.0 part F, approved by the owner 2026-11-15, WF A) gives `x-emc2` `item.id`, filled in by ECore. Sections 3 to 5 and criteria 10 and 11 key by it (F5, built by PCA-fmv).
  - **A rename keeps the data source (WW A, 2026-11-15):** a renamed link's objects keep the `dataSource` they were made with, since the data model fixes it at creation (rule 14); their names follow the new name. An arc made after the rename takes its camera's data source, so the pair keeps one; a camera made after it takes the new key. Criterion 10. (CR-0047's F5 said the data source changes too; WW A overrides it.) The link's id is CR-0047's part F (approved, WF A and WE A).
  - **The tags checked against the MISB texts** by the PDA: ST 0601.14 (1 November 2018) and ST 0102.12 (22 June 2017), the editions MISP-2019.1 names. They are the Internet Archive's copies of `gwg.nga.mil/misb/docs/standards/`, read in the PDA's scratchpad and never copied into git. Every tag, length and scale of section 2 and of PCA-fmv's build agrees with them. Section 2 now gives their exact formats and special values; the build needs no change (section 2, "Checked against the texts"; criterion 21).
- **Updated 2026-11-16 for M9 (D6u; ADR-0058 points 2, 5, 6; ADR-0059 points 3, 7, 8 with CR-0049 part A; CR-0048 points 4 and 5; part U, CR-0050): section 10, the output link, approved by the owner with assumptions O1 to O12 (2026-11-17, in the PDA's session; O5's 0 m accepted; the tile cache's keys under the prefix `wms-tile-cache.`).** A simulated camera's poses (`fmv.camera-pose`, which `fmv` declares) come in from `uav-simulation`, are rendered and muxed on compute tasks, encoded by ECore and sent out as STANAG 4609 over paced UDP. Sections 1 to 9, the input link, do not change.
- **Updated 2026-11-17 after PCA-fmv's F1 phase 2** (`pca-fmv/output-link` `04c53e18`): the output channel's link name is `out-<the link's id>` (10.2 point 5, criterion 23); `highestClassification` defaults to the server's default label's classification (ADR-0037 point 8; 10.2 point 4, criterion 26); an admin-set destination is a declared connection, and `internet` comes with F2's WMS fetch (10.2 point 8; owner AAA A).
- **Updated 2026-11-17 after PCA-fmv's F2** (`pca-fmv/wms-cache` `132892a6`; the owner's three answers in PCA-fmv's session): the WMS fetches within 2 km of where the camera looks; WMS 1.3.0 only; a kept tile of another server, layer or format is used and fetched again, and the cache survives a settings change; the tile size is not in the key; the index document `wms-cache-index` (10.5 point 17, criterion 33, O6).
- **Updated 2026-11-17 after PCA-fmv's part U build** (`pca-fmv/wms-cache` `fe64c96b`; the owner's answers in PCA-fmv's session, numbered by the MCA): **ABT A**, an encoder's failure (10.4 point 13; points 7 and 22 gain "Encoder failed, started again after 60 s"); **ABU A**, criterion 34's playing within 2 s of the first pose (the first datagram measured at 2.52 s) and criterion 35's busy share below 90 % (10.8) are known limits of M9 and move to M10.
- **Updated 2026-11-23 for M9.2 (CR-0055, approved by the owner ADC A, 2026-11-19; pulled ahead from M10, owner AFH A and AFI, 2026-11-23): the data overlay burned into the frames.** The pose gets an optional `overlay` (10.1 point 1); when it is `true`, the compute task draws the camera's data into each frame before encoding (10.5, function 27); the status names it (10.7 point 22); criteria 37 to 42. ADR-0058 point 5 gets the overlay in the ACA's wording (CR-0055 point 7). **Recorded as built** (F6: `pca-fmv/m9.2-camera` `3db4ee95`, in `main` with `integration/m9.2-overlay` `8975c672`; owner AGC A): function 27's layout, look and cost.
- **Updated 2026-11-23 for M9.2 (F4, F5; ADR-0066 points 1 and 2, accepted by the owner, AFL A; M10's plan point 17, the owner's three points of 2026-11-23; pulled ahead, AFH A and AFI): the degraded camera and bit errors, two output link settings, both off by default** (10.2 point 4, functions 28 and 29, 10.7 points 22 and 23, criteria 43 to 46). **Recorded as built** (`pca-fmv/m9.2-camera` `8aba99ad`, in `main` `9e855e8b`; its README): `degraded` and `bitErrors` with their fields, defaults and limits; contrast, colour and the half-size drawing fixed (owner AFW); **bit errors drawn into the picture, the stream never damaged** (owner AFV, 2026-11-23, amending ADR-0066 point 2; `84e5da34`); a look change from the next frame, and the folders read again after a pause (F1, AFW). M10's presets (F10) set the degraded camera's strengths later.
- **Updated 2026-11-23 for M10 (D3; M10's plan, approved by the owner, AFJ A; SDK 1.10.0, CR-0056, AFS A, with its build notes, AGF A): section 11**, F2, F3 and F7 to F10: an output link without an address sends to 127.0.0.1; a WMS source without a source or licence; **9 000 tiles packed into the plugin's documents** (owner, 2026-11-23, in the PDA's session); a WMS source that does not work says why; the video pop-out (Q10 A); GeoTIFF orthophotos through the SDK's reader (Q3 A); the WMS source's drawn fields (Q4 A's sibling, plan point 5); **the presets, on the link's own fields in a new Quality group; frame size and rate stay the camera's** (owner, 2026-11-23, in the PDA's session). Sections 1 to 10 change only where section 11 says so (O1, O12, 10.2 point 4, 10.5 point 17).
- **Updated 2026-11-25 for M10 (owner AJG A, 2026-11-25; the 60 s idle hold, the owner in PCA-fmv's session; `pca-fmv/restart-imagery`, merged into `integration/sdk-v1.10` as `0e484bda`): what is loaded stays, as built.** 2 s after a camera's last pose the encoder and the sender stop and free the conversion slot; the task waits idle 60 s with its imagery and gives its thread up to a link that needs one (10.3 point 9, O2, criterion 27). A new `bitrate` or `keyframeSeconds` gives the running task a new encoder (10.2 point 4, section 11's function 38). The folders looked at again after a pause keep what the task holds and read only changed files.
- **Updated 2026-11-24 for M10 (ADR-0067, accepted by the owner, AHK A; CR-0059 parts 3 to 5, approved, AHQ A, with TQ1 AHR A, TQ2 AHS A, TQ3 AHT A, TQ4 AHU A and TQ5 AHV A): section 12**, the simulated tracks as 3D models: the pose's `objects` (10.1 point 1), the release limit per track in the worker, the models drawn after the ground with the ground's haze and the degraded camera, ST 0102's classification raised to the highest drawn (the overlay's too), and ST 0601's corner tags (26 to 33, else 82 to 89, "N/A (Off-Earth)" for a corner off the earth; changes O11); functions 39 to 45, criteria 57 to 65. On SDK 1.11.0, after 1.10.0's freeze. **Only the models go into the video, no text** (owner, AHT A).
- **Updated 2026-12-07 for M11 F2 (D1; M11's plan row F2, point 18; the owner's three items of 2026-11-19, ADF A for the fetch): section 13**, functions 46 to 49 and criteria 67 to 75: the requests at a time as a setting (default 8), EPSG:3857 as a WMS source's CRS with `fmv`'s own conversion and the Web Mercator levels, and the cache's size (default 250 MB, **no upper limit**, in a field `fmv` draws with MB or GB) in place of the 9 000 tiles. **Approved by the owner (2026-12-07): W1 to W6 as drafted (APJ A), and WQ1 answered B with no upper limit (APK B).** No SDK change for F2 itself; the tiles' move to the plugin cache (CR-0062, approved later the same day, APP A) needs SDK 1.13.0 (function 50).
- **Updated 2026-12-07 for CR-0062 (approved by the owner: APP A, the tiles move to the plugin cache in M11; APQ A, a fixed 1 GiB reserve): function 50, criteria 76 and 77, W7; function 48's last bullet.** The WMS tiles move from plugin documents to `fmv`'s plugin cache (SDK 1.13.0): the same block keys, `limit` from `wms.cacheMegabytes`, ECore's order of use per block, no index document and no 950-document bound. `sdkVersion` `^1.13.0`.
- **Updated 2026-12-07 for M11 F1 (owner AOZ, in PCA-fmv's session; `pca-fmv/no-imagery-count` `5a10dddb`, merged into `integration/sdk-v1.12` as `0326a281`): the `no imagery` count** (function 15, point 23). Any grey ground pixel counted a frame, so an oblique view reaching past the WMS's 2 km round counted most frames while the picture showed imagery (the ITA's RC1, `docs/test-reports/2026-11-28-m10-rc1.md`). Now `no imagery` counts a frame whose ground has no imagery at all, the new `part without imagery` the rest, and the detail `ground without imagery (last frame)` gives the share; the sky is not ground. Criterion 29 holds as it is. Totals from before `5a10dddb` are not comparable with new ones.
- **Updated 2026-11-24 for M10 (the owner's "state per link" in PCA-fmv's session; `PluginStatus.MAX_DETAIL` kept at 512, in the CDA's session; `pca-fmv/m10-short-status` `5e6375fe`, merged into `integration/sdk-v1.10` as `c0a143aa`): 10.7 points 22 to 24, the short status, as built.** The plugin's status shows each link's state, `<name>: <state>`, and a short WMS part, faults first, within 512 characters, the rest counted `… and N more`; the full output line (with ` to <host>:<port>`), its counters and the WMS line are the compute task's details `status` and `wms`. Section 6, function 30 and criterion 47 follow; criterion 66 is new.
- **Updated 2026-12-12 for M12 (D3; M12's plan points 4, 5 and 7; ADR-0070 points 9 and 10, accepted by the owner, ASB A, with ARU A and ARW A; ADR-0059 point 8 amended; ADR-0071 and CR-0067, approved, AUG A; ADR-0072 point 7 amended, the owner's AUI B and AUK): section 14**, functions 51 to 54, criteria 78 to 88, assumptions G7 to G10 and question GQ1. The camera's ground comes from `terrain`'s server service `terrain.heights`, and `terrainFolder` and the DTED reader go; a ground track's model stands on the slope, turned to a plane fitted to the ground, with its shadow on that plane; the wall's limit `wallMaxVideos`, 4 by default, from 1 to 5 (the wall itself comes with D6). `sdkVersion` `^1.14.0`. Sections 1 to 13 change only where section 14 says so. **Approved by the owner (2026-12-12, AUO A), with G7 to G10, and GQ1 answered B:** besides ADR-0070's 2 km, a coarse ring of 128 posts 80 m apart out to 10 km round the camera (function 51, criterion 88; the ACA notes it in ADR-0070 point 9). **Updated the same day for the owner's AUS:** function 53's roll is atan(b / √(1 + c²)) (forward along the plane, up its normal), atan(b) where the ground does not rise along the heading; criterion 85's north-east case. **Updated the same day for M12's D6 (plan point 7; ADR-0072, ASF A to ASI A, point 7 amended AUI B; CR-0068 part 1, approved AUM A): section 15**, functions 55 to 61, criteria 89 to 100, assumptions V1 to V7: the views `video` and `wall` in the shell's windows; the video window replaces function 34's pop-out; the wall with its popover, Grid and Teams, kept per user; the right and the limit. **For the owner's approval.** **Updated 2026-12-13 for M12's D11 (plan point 14; ADR-0058 point 2 amended, the owner's AUH A): section 16**, functions 62 to 67, criteria 101 to 107, assumptions L1 to L4: the kind `fmv.vehicle-video`, vehicle links made from its items (loopback only, at most 8, in memory), their status and panel group. **And for the owner's AVN:** a PCR datagram is one 188-byte packet (10.6 point 21, criterion 32). **For the owner's approval.** **Updated 2026-12-19 for the owner's AWB:** the coarse ring is every 80 m tile meeting the 10 km circle round the camera, about 15 at 62.4 N, not at most 9 (function 51, criterion 88, GQ1). **Updated 2026-12-20 for the owner's AWS B and PCA-fmv's ring tests:** `wallMaxVideos` is 1 to 4 (default 4), not 1 to 5, since a wall of 5 and a pop-out starved the main window in a real Chrome (function 54, function 57's layouts, criteria 78, 87, 94 and 100, V2); the coarse ring is 10 to 16 tiles at 62.4 N by where the camera sits in its tile, 13 at 17.3 E, 62.4 N (function 51, criterion 88, GQ1). **Updated 2026-12-21 for the owner's AXM A:** section 6's status when the converter is unavailable is `Converter unavailable: <ECore's reason>`, or `Converter unavailable: no converter installed` when ECore gives none.
- **Built by the playbook** `docs/plugins/in-out/playbook.md` (v3), work packages 1 to 5, input only in M8 (from M9 also the output links of section 10). It has the playbook's nine sections; section 6 also holds the web part (the panel and the window).
- **Read first:**
  - ADR-0057 (FMV in, and the stream channel; the ACA; accepted by the owner, VL A, as CR-0045 records; the ADR's own status line, still Proposed, is the ACA's to update);
  - spike S9 `spikes/s9-fmv/README.md`, with its `KlvDump.java` and relay `web/server.mjs`;
  - CR-0044 (SDK 1.8.0 part E: the stream channel, the conversion call, `FloatingWindow`, the `Video` icon; **approved by the owner as CR-0043's part E**, VQ A, 2026-11-14);
  - CR-0045 (ffmpeg in shipped code; **approved by the owner**, VN A, 2026-11-14, with Windows' own encoder `h264_mf`: MPEG-2 converts on Windows x64 in M8, and the Linux release chooses again).
- **Read also:** ADR-0036 (connection tasks), ADR-0037 (links), ADR-0051 (relations), ADR-0050 (field sets), ADR-0023 (data types), ADR-0030 (offline).
- **Built against SDK 1.8.0 with part E** (`sdkVersion` `^1.8.0`; from `integration/sdk-v1.8`).
  - **It waits for:** CR-0044's build (PDA, on `pda/sdk-1.8-partE`), and ECore's channel (CDA, T-208).
  - **MPEG-2 also waits for:** the MCA's ffmpeg build (CR-0045) and ECore's conversion service (CDA, T-211).
  - **Until then:** H.264 and the map objects can be built and tested with the test kit's `FakeStreams`.

## 1. Purpose

Shows **full motion video** (STANAG 4609) from a camera, usually on a UAV, and where that camera is and looks.
- **The link:** an admin adds an incoming UDP link in Settings › FMV.
- **On the map**, per stream:
  - **the camera:** an APP-6 symbol at the sensor's position;
  - **the field of view:** an open arc from the camera towards the frame centre.
- **The FMV panel** in View lists the streams. An icon at the end of a row opens the live video in a floating window.

**Input only in M8:** it sends nothing. **From M9** an output link sends a simulated camera's video (section 10). It has a server part (the links, the transport stream, KLV, the objects, the stream channel) and a web part (the panel and the window). Task T-209 builds it, by PCA-fmv.

## 2. Specification

- **The standards:**
  - **STANAG 4609 Ed. 5**, which adopts the **MISB Motion Imagery Standards Profile 2019.1** (MISP). Both are public documents in a local folder, read there and never copied.
  - **Class 1 motion imagery:** an MPEG-2 transport stream (ISO/IEC 13818-1) to **MISB ST 1402**.
  - **KLV** to SMPTE ST 336, with BER lengths.
  - **Metadata:** **MISB ST 0601** (the UAS Datalink Local Set) and **MISB ST 0102** (security metadata, embedded as ST 0601 tag 48).
  - **Where to read them:** the MISB documents are public in the NSG Standards Registry (`nsgreg.nga.mil`), and the Internet Archive keeps the editions below from `gwg.nga.mil/misb/docs/standards/` (`ST0601.14.pdf`, `ST0102.12.pdf`). Where a text and this brief differ, the text wins, and the PCA tells the PDA.
  - **Checked against the texts** (the PDA, 2026-11-15): **ST 0601.14** (section 8) and **ST 0102.12** (Table 2). The tables below are theirs.
- **The ST 0601 set:** its 16-byte key is `06 0E 2B 34 02 0B 01 01 0E 01 03 01 01 00 00 00` (ST 0601.14 section 6). It ends with **tag 1, the checksum** (section 8.1): the lower 16 bits of a sum over the set from the key's first byte up to and including the checksum's own length byte, each even-placed byte (the first, the third, ...) shifted 8 bits up, as its `bcc_16` example does (S9: every checksum in the sample checks). Tags are BER-OID and lengths BER (section 6).
- **Tags used**, as ST 0601.14 section 8 gives them (KLV format and length; the value in the units of the last column):

  | Tag | Name | Conversion |
  |---|---|---|
  | 2 | Precision Time Stamp | uint64, 8 bytes: µs since 1970-01-01T00:00:00Z **without leap seconds** (ST 0603), so not strictly UTC; read as an epoch count, as Java's `Instant` counts |
  | 3 | Mission ID | UTF-8, 1 to 127 bytes |
  | 5 | Platform Heading Angle | uint16, 2 bytes → × 360 / 65 535, 0 to 360° |
  | 10 | Platform Designation | UTF-8, 1 to 127 bytes |
  | 11 | Image Source Sensor | UTF-8, 1 to 127 bytes |
  | 13, 14 | Sensor Latitude, Longitude | int32, 4 bytes → × 180 / 4 294 967 294 (±90°) and × 360 / 4 294 967 294 (±180°); `0x80000000` "Reserved" |
  | 15 | Sensor True Altitude | uint16, 2 bytes → × 19 900 / 65 535 − 900, −900 to 19 000 m |
  | 16, 17 | Sensor Horizontal, Vertical Field of View | uint16, 2 bytes → × 180 / 65 535, 0 to 180° |
  | 18 | Sensor Relative Azimuth Angle | uint32, 4 bytes → × 360 / 4 294 967 295, 0 to 360°, **relative to the platform's longitudinal axis** as seen from above (so heading + tag 18 is the bearing; S9's sample wrote a true bearing, hence the frame centre first, section 3) |
  | 19 | Sensor Relative Elevation Angle | int32, 4 bytes → × 360 / 4 294 967 294, ±180°; `0x80000000` "Reserved" |
  | 21 | Slant Range | uint32, 4 bytes → × 5 000 000 / 4 294 967 295, 0 to 5 000 000 m |
  | 23, 24 | Frame Center Latitude, Longitude | int32, 4 bytes, as tags 13 and 14, on WGS84; `0x80000000` "N/A (Off-Earth)": no frame centre |
  | 25 | Frame Center Elevation | uint16, 2 bytes, as tag 15 |
  | 48 | Security Local Set | ST 0102, below |
  | 65 | UAS Datalink LS Version Number | uint8, 1 byte; every version is read the same way |

  A value the standard reserves (`0x80000000` above) is absent, as is a value of another length than the table's or out of its range (the playbook's EM); the latter two are counted, but `0x80000000` in tags 23 and 24 is a valid statement (no frame centre on the earth) and is not counted. The rest of the set is used. PCA-fmv's first build reads all of these as the texts say; it also takes a 2-byte tag 65 and ST 0102 tag 22 of 1 byte, which is lenient and harmless.
- **ST 0102 tags used:**
  - 1, the security classification: 1 UNCLASSIFIED, 2 RESTRICTED, 3 CONFIDENTIAL, 4 SECRET, 5 TOP SECRET;
  - 2, the coding method of the classifying country and the releasing instructions, uint8: 0x01 ISO-3166 two letter, 0x02 ISO-3166 three letter, 0x03 FIPS 10-4 two letter, 0x04 FIPS 10-4 four letter, 0x05 ISO-3166 numeric, 0x06 STANAG 1059 two letter, 0x07 STANAG 1059 three letter, 0x08 and 0x09 omitted values, 0x0A FIPS 10-4 mixed, 0x0B ISO 3166 mixed, 0x0C STANAG 1059 mixed, 0x0D to 0x0F GENC two letter, three letter and numeric, 0x10 GENC mixed (ST 0102.12 Table 2; **not** tag 12's list, whose numbers differ);
  - 3, the classifying country, ISO/IEC 646 text preceded by `//`, e.g. `//SWE`;
  - 6, releasing instructions;
  - 22, the version, uint16, 2 bytes (12 for ST 0102.12).

  In tag 48 the ST 0102 local set's items come without its own key (ST 0601.14 section 8.48).

  Only tag 1 sets the label (section 3). The others are kept in the extension.
- **Ignored:**
  - every other ST 0601 tag, including the corner offsets (26 to 33), VMTI (74) and other nested sets;
  - KLV sets with other keys;
  - ST 0603/0604 time stamps in the video;
  - audio;
  - every program but the first with video.

  Each is counted where section 6 says, never an error.

## 3. Mapping

**One stream per link** (ADR-0057 point 1): the first program in the PAT whose PMT has video. Per stream there are two objects, linked by a relation, both with the link's **key** as `dataSource`: its name in lower case, every other character than `a`–`z`, `0`–`9` and `-` turned into `-` (WA A). The key is taken when the camera is made, and the arc takes its camera's; a rename does not change it (rule 14, WW A).

- **The camera:**
  - **the object:** a `core.symbol`, data type **`fmv.camera`** ("FMV camera"), external identity `{fmv, <the link's id>/camera}`;
  - **where:** `geometry` is `Point` [tag 14, tag 13], **longitude first**. The altitude goes to `extensions.fmv.sensorAltitude`;
  - **the symbol:** the link's `cameraSymbol`, APP-6D, by default **`10030100001103002000`**: air, military unmanned aircraft (`110300`) with sector 1 modifier 20, "Photographic (Reconnaissance)" (owner, 2026-11-14, A). The standard identity is the link's `cameraIdentity`;
  - **modifiers:** `symbol.modifiers.direction` from tag 5; `uniqueDesignation` the name.
  - **A check:** the PCA checks that `10030100001103002000` draws through `symbology` and matches the APP-6D tables (mil-sym-ts's), and tells the PDA if modifier 20's name differs.
- **The field of view:**
  - **the object:** a `core.shape` `ArcBand`, data type **`fmv.field-of-view`** ("FMV field of view"; the data model's pattern refuses capitals, WA A), external identity `{fmv, <the link's id>/fov}`;
  - **its relation:** `{ kind: 'fmv.view', objectId: <the camera's id> }`.
  - **The centre:** the camera's position. **The inner radius:** 0.
  - **Direction and length** (ADR-0057 point 3; S9 result 2):
    - **with the frame centre** (tags 23 and 24): the geodesic bearing and ground distance from the sensor to it;
    - **without it:** (tag 5 + tag 18) mod 360° and the slant range (tag 21).
  - **Width:** tag 16. The start bearing is the centre bearing − tag 16 / 2, the end + tag 16 / 2, both taken modulo 360°. The arc runs clockwise from start to end, so a start greater than the end crosses north. A very narrow arc shows as a line in its direction (ADR-0057; the map view draws it).
  - **Its style** (owner: an open arc): `strokeColor` the link's `fovColour`, `strokeWidth` 2, `fillOpacity` 0.
  - **When it is not written:** without a direction, a length above 0, or tag 16, the field of view is not written and keeps its last state. Counted as `no field of view`.
- **The name** of both objects (`properties.name`): tag 10, else tag 3, else the link's name.
- **The relation kind `fmv.view`** ("FMV camera and view"): declared with a dotted 1 px line in `#FFD400` and `defaultOn` false. The line joins two objects at one place, so it shows nothing until a user turns it on.
- **The label** (ADR-0057 point 4; as `gmti`'s `P4`):
  - **the setting:** the link's `classification`:
    - `map` turns ST 0102 tag 1 (1 to 5) into the link policy's names through `classificationNames` (NATO's by default);
    - `link label` gives the link's label to everything.
  - **The fallback:** a set without ST 0102, or with a value the mapping cannot place, gets the link's label, counted as `unmapped classification`.
  - **Above the layer:** an object above the target layer's label is written with its own label, counted as `above layer label`.
  - **The stream's label:** each new label is also set on the stream with `StreamRef.label` (CR-0044).
- **Time** (`time.observed`), by the link's `time` setting:
  - `received` (the default) uses the server's clock when the set arrived;
  - `stream` uses tag 2.

  `received` is the default because replayed recordings carry old times (F4).
- **Writes:**
  - through the `ObjectWriter`, **at most twice a second per stream** (ADR-0057 point 3); within each 500 ms the newest set wins;
  - a set that changes nothing writes nothing;
  - the camera is written first, so that the field of view's relation names an object that exists.
- **When the metadata stops**, both objects keep their last state (ADR-0057 point 3), and the panel marks the stream **stale** after the link's `staleSeconds`.
- **How the objects end:**
  - both data types have no expiry by default (F2). An admin may set one in Settings › Data types;
  - **removing a link deletes its two objects** (F3);
  - stopping or disabling a link keeps them.
- **The extension `fmv`**, on the camera only, through the field set **`fmv.camera`** ("FMV camera", not editable by others; ADR-0050), so Symbol properties shows it read-only:
  - the link;
  - the mission and the platform designation;
  - the image source sensor;
  - the sensor's altitude (m), its vertical field of view and its relative azimuth and elevation (degrees);
  - the slant range (m);
  - the frame centre's latitude, longitude and elevation;
  - the video format;
  - the classifying country and the releasing instructions;
  - the ST 0601 version;
  - the time of the last set.

  The data type `fmv.camera` names the set (CR-0038), with `manual: false`, as does `fmv.field-of-view`.

## 4. Transport

- **Modes:**
  - UDP unicast, in a connection task, at `ListenAddress.from(link)` (loopback unless an admin names an address);
  - **UDP multicast**, joined on the interface an admin names (`ListenAddress.multicast`; without one the link stays stopped and says so, ADR-0036 R4).
- **Framing:**
  - **the datagram:** a whole number of 188-byte packets, each starting with `0x47`, up to 65 507 bytes. Usually 1 316 bytes (7 packets).
  - **Not a transport stream:** any other datagram is dropped whole, counted as `not transport stream`.
- **What the task reads** (ADR-0057 point 2):
  - **the tables:** the PAT and the PMT, which choose the program and its PIDs. A PMT with a new version chooses again.
  - **Video stream types:**
    - `0x1B` H.264 and `0x24` H.265 are played;
    - `0x02` MPEG-2 video is converted;
    - anything else (e.g. `0x21` JPEG 2000, `0x01` MPEG-1) is listed and mapped, but not played (ADR-0057 point 7).
  - **The KLV stream:** stream type `0x06` with a `KLVA` registration descriptor (asynchronous), or `0x15` (synchronous); the first such stream.
  - **Random access:** the video packets' random access indicator.
  - **The size** (for the panel): the width and height from an MPEG-2 sequence header or an H.264 sequence parameter set, when the task meets one (F6).
- **KLV:**
  - **The PES:** assembled from its packets, at most 64 KiB, else dropped (counted as `KLV too long`). A continuity counter gap drops the PES being assembled (`continuity gap`).
  - **The items:** they are walked by their BER lengths, and only the ST 0601 key is read.
  - **The checksum:** a wrong one drops the set (`checksum`).
- **The video**, from the first video PID (CR-0044 E1):
  - **Opening the stream:** the worker opens it when it learns the stream's format: `StreamSpec(<the stream's name>, "video/mp2t", "plugin.fmv.view", <the label>)`. **The stream's name** is the link's id (CR-0047: a lower-case UUID v7, which fits CR-0044's pattern). Until part F is built, it is the link's key, cut to 64 characters, as the first build has it. It hands the `StreamRef` to the task in a message.
  - **H.264 and H.265:** every datagram goes to `StreamRef.write(datagram, startPoint)` unchanged. `startPoint` is true when the datagram holds the start of a video payload unit with the random access indicator. The latest PAT and PMT packets are the stream's `header`. (S9: the sample sets the indicator on all 782 keyframes, so no video parsing is needed.)
  - **MPEG-2** (CR-0044 E2; ADR-0057 point 8): the worker starts `Conversions.start(ConversionSpec.mpeg2ToH264(ref), …)`. Every datagram then goes to `ConversionRef.write`, and the plugin writes nothing to the stream itself.
    - `Waiting` (owner, A): the panel says "Waiting for a conversion slot". The stream converts once a slot frees.
    - `Failed`: the panel says why. The worker starts the conversion again after a minute, while the link runs.
  - **A changed video format:** a new PMT that changes the video stream type closes the stream (and stops any conversion) and opens it again.
- **Limits:**
  - **the rate:** CR-0044's `MAX_RATE` per stream; a `DROPPED` write is counted (`stream dropped`);
  - **the task's state:** the tables, the PIDs, the KLV being assembled, the latest set and the time of the last write. It is dropped when the link stops.
- **Links change** without a reconnect when only the layer, the label, the symbol, the identity, the colour, the classification, the time or `staleSeconds` changed (the playbook's work package 3).

## 5. Links and settings

**Manifest:**
- `icon` `Video` (CR-0044 E4);
- `connections`: kinds `udp` and `multicast`, direction `in` (from M9 `both`, section 10.2), `settings` `/links`;
- the permission **`plugin.fmv.view`** ("Watch FMV");
- the two data types, the field set and the relation kind of section 3.

The plugin's settings:

| Setting | Default | Meaning |
|---|---|---|
| `links[].id` | filled in by ECore | the link's stable id (CR-0047, SDK 1.8.0 part F: `x-emc2` `item.id`); not shown in the form, never changed by a rename |
| `links[].name`, `links[].enabled` | "FMV link N"; `true` | as for every link (ADR-0037); the key from the name is a new camera's data source (WW A) |
| `links[].mode` | `udp` | `udp` or `multicast` |
| `links[].address`, `links[].port` | absent (loopback); required | `udp`: where to listen |
| `links[].group`, `links[].interface`, `links[].port` | –; –; required | `multicast`: the group, the interface an admin names, the port |
| `links[].targetLayer`, `links[].label` | required; the layer's | the layer for both objects, and the link's label |
| `links[].classification`, `links[].classificationNames` | `map`; NATO's | section 3 |
| `links[].cameraSymbol` | `10030100001103002000` | the camera's APP-6D SIDC |
| `links[].cameraIdentity` | `friend` | its standard identity (F1) |
| `links[].fovColour` | `#FFD400` | the arc's line (F5) |
| `links[].time` | `received` | `received` or `stream` (F4) |
| `links[].staleSeconds` | 10 | 2 to 300: after this long without a set, the panel says "Stale" |

**The form** (SDK 1.8.0 part D):
- `links` has `item` `{ name: "name", noun: "link", state: "enabled", id: "id", columns: ["name", "mode", "port"] }` (`id` from CR-0047);
- the item's groups:
  - Connection: `mode`, `address`, `group`, `interface`, `port`;
  - Picture: `targetLayer`, `cameraSymbol`, `cameraIdentity`, `fovColour`;
  - Classification: `label`, `classification`, `classificationNames`;
  - Advanced, folded: `time`, `staleSeconds`;
- `visibleWhen` on `mode` for `address`, `group` and `interface`;
- a hint on `cameraSymbol`: "A 20-digit APP-6D code".

## 6. Status, counters and the web part

**Status per link** (from M10 the plugin's status shows each link's state only, `<name>: <state>`, and an input link's full line is its connection task's detail `status`: 10.7 point 22):
- `Stopped`, `Listening` (no datagram yet), or `Receiving <format>` (e.g. "Receiving H.264");
- "No video in the stream", when the PMT has none;
- `Waiting for a conversion slot`;
- `Converter unavailable: <ECore's reason>` (`Failed` `unavailable`), or `Converter unavailable: no converter installed` when ECore gives no reason (the owner's AXM A, 2026-12-21; `No converter installed` before);
- "Not playable: <format>".

**Counters** (`task.count`: totals since the task started, as the SDK's counters are; the rates a minute, the playbook's, are the status line's datagrams and sets a minute; from M10 in the connection task's detail `status` and its counters, 10.7 point 23):
- datagrams and bytes;
- `not transport stream`;
- KLV sets read, `checksum`, `continuity gap`, `KLV too long`;
- `unmapped classification`, `above layer label`, `no field of view`;
- `stream dropped`, and conversion input dropped.

**The FMV panel** (ADR-0057 point 6): a `ControlPanel` "FMV" in View (`workspaces: ['core.view']`), with its icon.
- **The rows:** a `List` with one row per link that has received a stream:
  - the stream's name and the link's name;
  - the format ("H.264", "H.265", "MPEG-2 → H.264", or the other format's name);
  - the size, where known;
  - the bit rate over the last 5 s;
  - the age of the last set ("3 s ago");
  - a state chip: Live, Stale, Waiting, Not playable or Stopped.
- **Watch:** an icon button at the row's end ("Watch", the `Video` icon) opens the window.
  - Without `plugin.fmv.view` it is not shown (the server checks it too).
  - It is disabled when the format cannot be played.
- **Where the rows come from:** `GET /streams`, needing only a login. Its JSON gives per link: the name, the stream's name, the format, the size, the bit rate, the time of the last set, the state and the stream's label. The panel reads it every 2 s while it is shown.
- **An empty list** says "No FMV streams. An admin adds links in Settings › FMV."

**The video window** (CR-0044 E3; owner, A): a `FloatingWindow` titled with the stream's name, one per stream, several at once.
- **Its label:** a line at its top shows the stream's classification, from the panel's data, so the label is seen beside the picture.
- **The player:** **mpegts.js 1.8.2** (Apache-2.0; es6-promise 4.2.8 and events 3.3.0, MIT), pinned exactly and bundled with the web part (ADR-0030; listed in the third-party notices by the MCA).
  - It plays `streamUrl(ctx, <the stream's name>)` live, the name from the panel's JSON, with the stash buffer off and latency chasing on (S9: about 0.1 s ahead).
  - It hands over the KLV PES too, which the window does not use in M8.
- **H.265:** where `MediaSource.isTypeSupported` says no, the window shows "This browser cannot play H.265." instead of the player (ADR-0057 point 7).
- **When the response ends** (the link restarted, or the stream closed), the window tries again every 2 s while it is open, with its own browser timer:
  - `503`: "Too many viewers. Trying again.";
  - `403`: "You may not watch this stream.", with no more tries;
  - `404`: "The stream has stopped.", and it keeps trying.
- **Closing the window** stops the player and frees the viewer.
- **The footer:** the format, the size and the delay behind live.

## 7. Reference data

- **The replay:** the ESA's FMV replay (T-210) sends a transport stream file over UDP, paced by its PCR, as the GMTI replay does.
- **The file:** the public sample **`Day Flight.mpg`** (S9), kept outside the repository in a local folder. **It has no licence, so it never enters git or a release.**
- **What a live check expects of it:**
  - **the layout:** PMT on PID 480, H.264 on 481, KLV on 497 (`0x06`, `KLVA`);
  - **the sets:** 6 ST 0601 sets in 200 s, every checksum right;
  - **the field of view:** a horizontal field of view of about 0.37°, a slant range that matches the ground distance and height within 5 % in 5 of 6 sets, and tag 18 matching the bearing to the frame centre within 0.1°;
  - **the start:** a first frame within about 0.2 s of opening the window.
- **MPEG-2:** the ESA makes a 60 s MPEG-2 version of the sample with ffmpeg, as S9 part 2 did, kept beside it and also outside git.

## 8. Acceptance criteria

1. **Link and transport:** a `udp` link on a port receives the replay. A `multicast` link without an interface stays stopped and says so. A link may be added, changed and removed at runtime. A datagram that is not 188-byte packets is dropped and counted.
2. **Tables:** the first program with video is chosen. A PMT with a new version and another video type closes the stream and opens it again.
3. **KLV:** asynchronous (`KLVA`) and synchronous (`0x15`) KLV both read. A wrong checksum drops the set, counted. A continuity gap drops the PES being assembled. Unknown keys and tags are skipped.
4. **Tags:** each tag of section 2 converts as its table says, tested with a set where latitude ≠ longitude. An error indicator or a value out of range leaves out that value only.
5. **The camera:** a `core.symbol` `fmv.camera` at [lon, lat] with the default SIDC `10030100001103002000`, the link's identity, the heading as `direction`, and the name from tag 10, else 3, else the link.
6. **The field of view, with the frame centre:** the sample's sets give an `ArcBand` from the camera, inner radius 0, centred on the bearing to the frame centre, its outer radius the ground distance, its width tag 16, `fillOpacity` 0, `strokeWidth` 2 in `fovColour`, and the relation `fmv.view` to the camera.
7. **The field of view, without the frame centre:** a set without tags 23 and 24 uses heading + relative azimuth and the slant range. A set without a direction, a length or tag 16 writes no arc and is counted. A bearing range across north (e.g. 359.9° ± 0.5°) is one arc across north.
8. **Label:** with `map`, ST 0102 1 is UNCLASSIFIED under the NATO names and 4 SECRET. `link label` gives the link's label. A set without ST 0102 gets the link's label, counted. The stream's label follows (`StreamRef.label`).
9. **Writes:** 30 sets a second give at most 2 writes per object a second, the newest set's. An unchanged set writes nothing.
10. **Stale and end:** with no set for `staleSeconds` the panel shows Stale and the objects stay. Removing the link deletes both objects. Disabling it keeps them. **Renaming it keeps both objects** (the same ids) and **their `dataSource` as first made** (data model rule 14), and changes their names where they came from the link's name (WA B, WW A; CR-0047). An arc made after the rename takes its camera's data source; a camera made after it, the new key.
11. **The stream, H.264:** with the test kit's `FakeStreams`:
    - the stream opens with the link's id as its name (section 4), `video/mp2t`, `plugin.fmv.view`;
    - every datagram is written unchanged;
    - the start points are exactly the datagrams with a random access video start, and the header is the latest PAT and PMT;
    - a `FakeStream.join()` after a few keyframes starts at the last one.
12. **The stream, H.265:** written as H.264 is, never converted.
13. **MPEG-2:** a conversion starts with the stream as its target, and the datagrams go to it, none to the stream. While `Waiting`, the panel says "Waiting for a conversion slot" and the stream converts once `Running`. After `Failed`, it starts again after a minute. With ECore's service, the converted stream plays and keeps its KLV (S9 part 2).
14. **Other formats:** a JPEG 2000 stream is listed "Not playable", and its camera and field of view are mapped.
15. **The panel:** it lists each stream with its format, size, bit rate, metadata age and state. Watch is hidden without `plugin.fmv.view` and disabled for a format that cannot be played. The empty list shows its text.
16. **The window:**
    - it opens per stream, several at once, moves and resizes, and stays open while the user pans the map;
    - it shows the classification line;
    - closing it ends the viewer (`StreamRef.viewers()` drops).
17. **The window's errors:** H.265 in a browser that cannot decode it shows the message. `503`, `403` and `404` show their texts. After the link restarts, the window plays again within 5 s.
18. **Permissions, on the server:** a user without `plugin.fmv.view` gets `403` from the stream, whatever the browser shows.
19. **Offline:** nothing is loaded from the internet. mpegts.js is in the web part's bundle.
20. **Live check (work package 5):**
    - in a live emcc with the ESA's replay, section 7 holds: the arc's direction, the first frame within about 0.2 s, no errors for 60 s;
    - checked in a **visible** browser window (S9: a hidden pane drops frames), in installed Edge or Chrome;
    - the MPEG-2 version plays when ECore's conversion exists.
21. **Checked against the texts:** a test set built from ST 0601.14's own examples (its section 8 example values for tags 2, 5, 13, 15, 16, 18, 21 and 23, and the section 8.1 checksum sample) decodes to their software values; `0x80000000` in tags 23 and 24 gives no frame centre; ST 0102 tag 2 0x0D is GENC two letter.

## 9. Out of scope

- **Transport:** RTP and RTSP, files, recording and playing back the past (ADR-0057 point 1).
- **More than one stream per link;** sending FMV or KLV out (in M8; from M9 a simulated camera's, section 10).
- **On the map:** the image footprint from the corner points (tags 26 to 33), VMTI targets (tag 74), and the frame centre as an object of its own.
- **Media:** converting H.265 (never, ADR-0057); audio.
- **In the window:** KLV shown over the video, snapshots, and pausing live video.

## Assumptions F1 to F8 (accepted by the owner, VR A, 2026-11-14)

- **F1:** the camera's standard identity is `friend` by default, since a feed an admin adds is usually one's own. (`gmti`'s platform is `unknown` by default.)
- **F2:** both data types have **no expiry** by default, so a camera whose feed stops stays where it was, marked stale in the panel (ADR-0057 point 3).
- **F3:** **removing a link deletes its camera and field of view.** Stopping or disabling it keeps them.
- **F4:** `time.observed` is the **server's receive time** by default, since recordings carry old times. `stream` uses tag 2.
- **F5:** the arc is `#FFD400` (yellow), 2 px, by default, settable per link.
- **F6:** the size in the panel comes from MPEG-2 sequence headers and H.264 sequence parameter sets. H.265's size is left blank in M8.
- **F7:** the panel's list (`GET /streams`) needs only a login, as the map objects do. Watching needs `plugin.fmv.view`.
- **F8:** the window does not use the KLV that mpegts.js hands over in M8; the map shows the metadata.

## 10. The output link: a simulated camera out as STANAG 4609 (M9, D6u)

**Approved by the owner (2026-11-17, in the PDA's session)**, with assumptions O1 to O12 (end of this section); O5 accepted as written; the WMS cache's documents under the key prefix `wms-tile-cache.` (from M11 plugin cache entries under the same keys, section 13 function 50) (the owner's "a folder named wms_tile_cache", as the documents' key rule allows). Milestone M9, the UAV track (may be cut to M10, owner XQ A) · Task: D6u (brief), F1 and F2 (PCA-fmv).
- **The owner's decisions:** ADR-0058 points 2, 5 and 6 (the output over UDP, what the video shows, the ffmpeg CR) and ADR-0059 points 3, 7 and 8 (the pose as `fmv`'s kind, the rendering and muxing on compute tasks, the imagery and the terrain); CR-0048 (approved, ZB A): the declared kind (point 4; ADR-0059 point 3 as CR-0049 part A amends it, owner ZH A), compute tasks (point 5), PQ1 A (the threads in the plugin's Settings entry), PQ2 A (ECore checks the pose), PQ4 A (pictures as `Bytes`); YM B (the WMS fetch and the cache stay in M9).
- **Read first:** ADR-0058, ADR-0059, ADR-0064, CR-0048, **the SDK 1.9.0 part U CR** (CR-0050: the encoder and a channel's state), spike S10 (`spikes/s10-uav-fmv/README.md`, its `java/RenderBench.java` and `java/LiveSender.java`), the `uav-simulation` brief (approved, YR A; its section 4 is this section's pose).
- **Built against SDK 1.9.0 parts P and U** (`sdkVersion` `^1.9.0`). **It waits for:** C7 (compute tasks) and C8 (declared kinds) for the pipeline, C10 and the MCA's B4 (the encoder) for H.264. **Until then** the renderer, the KLV and the muxer are plain Java with tests, after S10, and the test kit's fakes run the rest.
- **The numbering continues:** functions 1 to 26 run through 10.1 to 10.7, and the criteria (10.8) continue section 8's 1 to 21 as 22 to 36. **From M9.2** new functions take the next numbers (27 on) in the subsection they belong to, and new criteria 37 on.
- **The input link of sections 1 to 9 does not change.** emcc's own FMV panel sees a simulated camera only through an input link listening to this output (ADR-0058 point 2: one way in).

### 10.1 The pose: the channel kind `fmv` declares

1. **The manifest's `channelKinds`** gets `camera-pose` ("Camera pose": "One simulated camera's pose for one frame: where it is, where it looks, how wide, and the frame."), so its id is **`fmv.camera-pose`**. Its `payload` schema is the `uav-simulation` brief's section 4, field by field:
   - `camera` (string, a UUID), `time` (string, ISO 8601 UTC with milliseconds);
   - `platform`: `position` (`[longitude, latitude, height]`, −180 to 180, −90 to 90, −1 000 to 20 000 m HAE), `heading` (0 to below 360), `pitch` (−90 to 90), `roll` (−180 to 180), `name` (1 to 256 characters, optional);
   - `pointing`: `azimuth` (0 to below 360, relative to the heading, clockwise), **`depression` (−90 to 90, positive down)**, `roll` (−180 to 180);
   - `fieldOfView`: `horizontal` (0.1 to 120), `vertical` (above 0 to 120);
   - `frame`: `width` and `height` (640 × 360, 1280 × 720 or 1920 × 1080), `rate` (1 to 30, an integer);
   - `mission` (1 to 64 characters, optional);
   - **`overlay`** (a boolean, optional, absent meaning `false`; CR-0055, M9.2): whether `fmv` burns the camera's data into the frames (function 27);
   - **`objects`** (an array, optional; CR-0059 part 3, M10): the simulated tracks to draw as 3D models (section 12 function 39).

   `required`: everything but `platform.name`, `mission`, `overlay` and `objects`; `additionalProperties: false` at every level. The item's `label` is the platform's (CR-0048 point 4).
2. **The sign of the pointing** (PCA-uav-simulation's finding 7): the pose says **`depression`, positive down**, as the brief does. ST 0601's tag 19, the sensor relative elevation, is **positive up**, so `fmv` writes **tag 19 = −depression**; tag 18, the relative azimuth, is `azimuth` as it is. A camera looking 30° down sends `depression` 30 and tag 19 −30°.
3. **A change of the shape** is compatible only (an optional member); an incompatible one is a new kind (CR-0048 point 4). `uav-simulation`'s brief and this section change together.
   - **`overlay` is such a change** (CR-0055 point 2): a pose without it stays valid, so **`fmv`'s manifest gains it first**, since ECore refuses a pose with an unknown member at `send` (CR-0048 point 4.4); `uav-simulation` sends it after `fmv`, or in the same set.

### 10.2 Output links

4. **An output link** is a `links[]` entry with `direction` `out` (the input links of section 5 are `in`, the default, so existing settings keep their meaning). It has the playbook's common fields (`id`, `name`, `enabled`) and:
   - **the destination** (ADR-0058 point 2, ADR-0036 points 3 and 4): `mode` `udp` (an `address` and a `port`) or `multicast` (a `group`, a `port`, an `interface` an admin names, and a `ttl`, 1 to 32, default 1). **A new output link has no destination and sends nothing until an admin sets one** (O1); **from M10, a `udp` link without an address sends to 127.0.0.1** (section 11 function 30). The host comes only from these settings, never from a pose;
   - **`highestClassification`**, the release limit (ADR-0037 point 8, ADR-0058 point 2): a pose whose label is above it is not rendered, and is counted. **Its default is the classification of the server's default label** (ADR-0037 point 8);
   - **the video:** `bitrate` (0.5 to 20 Mbit/s, default 4), `keyframeSeconds` (0.5 to 10, default 1), `metadataEvery` (ST 0601 every Nth frame, 1 to 25, default 1, ADR-0058 point 2), `maxRate` (the pacing, 1 to 50 Mbit/s, default 20, S10);
   - **the picture:** `sampling` (`bilinear` or `nearest`, default `bilinear`), `haze` (default on), `imagerySet` (a set's name from the imagery folder, or empty for the first that covers the camera);
   - **ST 0102:** `classificationNames` (as an input link's, the policy's names for ST 0102's 1 to 5; NATO's by default) and `classifyingCountry` (`//` and 1 to 4 letters, default `//NATO`, O8);
   - **the degraded camera** (M9.2, F4; ADR-0066 point 1), the object `degraded` in the Picture group: `enabled` (**default off**), `haze` (the grey haze, 0 to 100 %, default 50 %) and `noise` (the sensor noise, 0 to 100 %, default 30 %) (function 28). **Only haze and noise are settings** (owner AFW): the contrast, the colour and the half-size drawing are fixed;
   - **bit errors** (M9.2, F5; ADR-0066 point 2 as amended, AFV), the object `bitErrors` in the Video group: `enabled` (**default off**), `every` (the mean time between events, 2 to 600 s, default 15 s), `jitter` (give or take, 0 to 60 s and less than `every`, default 3 s), `blocks` (runs of blocks per event, 1 to 20, default 3) and `seed` (0 to 2 147 483 647, default 1) (function 29);
   - **a look change applies from the next frame** (owner AFW): a running link takes a change of its name, `sampling`, `haze`, `degraded` or `bitErrors` from the next frame, and the stream, the encoder and the players go on; a changed `bitErrors` starts its seed again. **A new `bitrate` or `keyframeSeconds`** stops the encoder and gives the running task a new one at once (owner AJG A): the task keeps its terrain and imagery, the sender and the stream go on, and the old encoder's last pictures are not muxed (`old encoder's pictures dropped`). A change of any other field restarts the link's pipeline.
5. **Each enabled output link offers a channel** (ADR-0037): `ChannelSpec.of("out-" + <the link's id>, <its name>, "stanag-4609").declaredKinds(Set.of("fmv.camera-pose")).kinds(Set.of())`, offered with a `toDeclared` mapper (CR-0048 point 4). A disabled or removed link withdraws it. A rename keeps the channel (its link name comes from the link's id, CR-0047). **The link name is `out-<the link's id>`, not the id itself:** `ChannelSpec` takes a link name that starts with a letter, and a UUID v7 may start with a digit (PCA-fmv's F1 phase 2, 2026-11-17); `out-` and 36 characters fit its 64.
6. **One camera per link** (ADR-0059 point 7; the `uav-simulation` brief's U10): the first camera whose pose arrives holds the link until no pose of it has come for 2 s (O2). Poses of another camera meanwhile are dropped and counted (`other camera`).
7. **The link's state for its senders** (part U, CR-0050): `READY` while it can render; `NOT_SENDING` with a detail when it cannot: "No destination", "No render thread", "Waiting for a conversion slot", "No encoder installed", "Encoder failed, started again after 60 s", "Disabled". `uav-simulation`'s panel shows the detail.
8. **The manifest's `connections`** gets `direction` `both` (kinds `udp` and `multicast`, `settings` `/links`); **`compute`** declares `"threads": 8, "reason": "Renders and muxes one simulated camera per thread for the output links."` (O3; an admin lowers it in Settings, PQ1 A); **`internet`** is declared with no default hosts (CR-0022) for the WMS (10.5), with F2's WMS fetch. **An output link's UDP or multicast destination is a declared connection** (`connections`, set by an admin; ADR-0036 point 7 as CR-0052 amends it; owner, 2026-11-17, AAA A and AAH A), whatever host an admin names.

### 10.3 The pipeline: compute tasks render and mux, ECore encodes

9. **When a link's first pose arrives**, its worker starts **one compute task for the link** (ADR-0059 point 7): `ComputeSpec.of("render-<the link's id>", …)` (the id is a lower-case UUID, so the name fits the pattern, 43 characters), `Restart.onFailure` with a back-off from 1 s to 1 min. **The worker**, not the task, also starts the link's encoder (10.4) and a connection task that sends (10.6), and hands both refs to the task in a message.
   - **The task's inbox** (capacity 1 000, `coalesceByKey`) takes three kinds of item, which never replace each other: **poses**, keyed by the camera, so only the newest waits; **encoded pictures**, keyed by their own sequence number, so none is ever replaced (the encoder lets at most 2 pictures wait, CR-0050, so a handful are in the inbox at once); **tiles and terrain cells**, keyed by the tile or cell, posted by the worker in batches of at most 200. So the inbox never fills in use; if it does, the oldest item goes and is counted (`inbox dropped`), and a lost access unit shows as a short glitch until the next keyframe.
   - **A refused start** (`ComputeEvent.Refused`): the link is `NOT_SENDING` "No render thread" with the reason, and the worker tries again every 10 s while poses arrive (ECore does not retry, CR-0048 point 5.3).
   - **When the camera's poses stop** (2 s, O2), the worker stops the encoder and the sender, which frees the conversion slot, and the task **waits idle for 60 s** with its terrain and imagery (owner AJG A, 2026-11-25; the 60 s, the owner in PCA-fmv's session); then it stops too, which frees the thread. A camera back within the 60 s gets a new encoder and sender for the same task, with the link's current `bitrate` and `keyframeSeconds`, and its first picture has the imagery; a later one starts all three again. **An idle task never keeps a thread from another link:** a link released while another link's camera waits for a thread stops its task at once, and a refused start stops the other links' idle tasks before its next try (criterion 27). The pipeline's failure is cleared when the camera is released, so an idle link says "Waiting for a pose".
10. **The worker** maps each `DeclaredItem` to a pose and posts it to the task. A pose above `highestClassification` is not posted (`above release limit`). The worker also posts the imagery tiles the task needs (10.5) and the terrain cells it has read, as immutable messages.
11. **The compute task's loop**, for each pose it takes:
    - **items** are handled by kind: a pose is rendered (below), an encoded picture muxed, a tile or cell stored in the task's own state;
    - **late:** a pose older than one frame period (`1 / rate`) on ECore's clock is skipped (`late`); the newest one replaces it in the inbox anyway (ADR-0059 point 7: a late pose is never waited for);
    - **renders** the frame after S10's `RenderBench.java` (10.5), to a YUV 4:2:0 picture (part U's input format), **draws the overlay into it when the pose's `overlay` is `true`** (function 27), and writes it to the encoder; a `DROPPED` write is counted (`encoder dropped`);
    - **keeps the pose** by its time in a small ring (the last 2 s), for the KLV of its encoded picture;
    - **takes the encoded pictures** back in the same inbox (part U: the encoder's output goes to the compute task), each with its input's time and whether it is a keyframe;
    - **muxes** each into the transport stream (10.6) with ST 0601 from the pose of the same time and ST 0102 from its label, and posts the datagrams to the sender (`ConnectionRef.post`);
    - **counts** `rendered`, `late`, `encoder dropped`, `encoded`, `muxed`, and the render time's median over the last 10 s as a detail.

    It reads the imagery and the terrain only from the messages its worker posts, and the declared folders (ADR-0064 point 3). It makes no HTTP call and does not use the store.
12. **Its state is its own:** the tiles and the terrain it was given, the pose ring, the mux state (continuity counters, the last PAT and PMT time). A restart starts clean, and the worker posts the tiles again.

### 10.4 The encoder (ECore's conversion service; part U)

13. **The worker starts the link's encoder** through ECore's conversion service (part U, CR-0050; ADR-0059 point 7): the frame's width, height and rate, the link's `bitrate` and `keyframeSeconds`, no B-frames; the output into the compute task's inbox. It holds one conversion slot (`emc2.conversions.max`), shared with the MPEG-2 conversions of section 4.
    - `Waiting`: `NOT_SENDING` "Waiting for a conversion slot"; the task's pictures are dropped until `Running`;
    - `Failed` `UNAVAILABLE`: "No encoder installed"; **the link stops its compute task and its sender until its own settings change or the plugin restarts** (owner ABT A, 2026-11-17);
    - **any other failure** keeps the task and the sender: the link is `NOT_SENDING` "Encoder failed, started again after 60 s", and the worker starts a new encoder after `RETRY_AFTER` (60 s), as section 4 does for MPEG-2 (ABT A);
    - **a new frame size or rate** in the poses stops the encoder and starts one for the new size.
14. **Only ECore starts ffmpeg** (CR-0045; ADR-0058 point 6). Raw-video input needs the MCA's ffmpeg CR (B4) before the encoder runs.

### 10.5 The picture: imagery, terrain, renderer

15. **The renderer** (ADR-0058 point 5; S10's method): rays through a grid of every 8th pixel, edge to edge, meet the terrain by a fixed-point search on the distance along each ray (bilinear heights); the ground points are upsampled to every pixel and sampled from the imagery, `bilinear` or `nearest`; haze grows with distance (`haze`); the sky lies above the horizon. **No occlusion test, a static scene** (ADR-0058 point 5). Where no imagery covers a ground point, it is a neutral grey (`#808080`). **What is counted** (M11 F1, owner AOZ): a frame whose ground has no imagery at all counts `no imagery` (criterion 29's grey frame); one with imagery on part of its ground and grey on the rest counts `part without imagery`; the sky is not ground, so a frame of sky only counts neither. The degraded camera (function 28) scales its ground to the frame as it does its missing pixels. One compute thread per link, no threads of its own (`PluginRules`).
16. **The two folders** (ADR-0059 point 8, ADR-0049), declared in the manifest, read-only and confined:
    - **`imagery`**, setting `imageryFolder`, default `%emcc%/settings/imagery`: one subfolder per **imagery set**, each with an `imagery.json` (its name, its `source`, its `licence`, its CRS `EPSG:4326` or `EPSG:3006`, and its tiles: a file, its corner coordinates and its pixel size) and the tiles as JPEG or PNG (O4). A set without a source or a licence is refused and named in the Monitor (ADR-0058 point 4);
    - **`terrain`** (**until M12**; from M12 the ground comes from `terrain.heights` and this folder goes, section 14 function 51), setting `terrainFolder`, default `%emcc%/settings/terrain`: the same DTED files the `terrain` plugin reads by default (levels 0 to 2, `e<lon>/n<lat>.dt<n>`), read by `fmv`'s own DTED reader after S10's (plugins share no code). **Where no height data covers a point, the ground is flat at 0 m HAE** (O5).
    - **Reading** is the worker's, at a link's start and as the camera moves (the 10 km round it, O6); it posts the tiles and cells to the task.
    - **After a pause, the folders are looked at again** (F1, owner AFW; the UDA's finding, ACW A): a camera whose poses stop for more than two frame periods and at least 0.5 s, and come back within the 2 s the link holds it (O2), or to an idle task (10.3 point 9), has the imagery and terrain folders looked at again, so files copied in meanwhile are used; counted as `folders read again`. The encoder and the stream go on. **The task keeps what it holds** (owner AJG A): the folders and the chosen set's folders are listed again and each file's size and time compared with what was read; only a changed file is read again, a gone one dropped, and new files, a new set or a changed `imagery.json` taken as at a start. Nothing is planned until the listings are back.
17. **The WMS fetch and `fmv`'s own tile cache** (F2; ADR-0058 point 4, ADR-0059 point 8; owner YM B):

    **From M11, superseded where it keeps tiles in documents** (CR-0062, approved, APP A; section 13 function 50): the tiles are kept in `fmv`'s **plugin cache**, as blocks under section 11 function 32's keys, with no bound but `wms.cacheMegabytes`. The cache bullets below (one document per tile, `wms-cache-index`, the 900 tiles) describe M9's version and are not built any more. The fetch rules (what, where, when, the request) still hold, with section 13's changes.
    - **The settings, plugin-wide** (`wms`): `enabled` (default off), `url` (the admin's; the host never from a pose or a request, ADR-0030), `layer`, `crs` (`EPSG:4326` or `EPSG:3006`; **from M11 also `EPSG:3857`**, section 13 function 47), `format` (`image/jpeg` or `image/png`), `tilePixels` (256 or 512), `metresPerPixel` (0.25 to 10, default 1), `source` and `licence` (both required to fetch; **from M10 either may be empty**, section 11 function 31), `token` (the name of an HTTP credential, `emc2.http.credentials.<name>`, never the token itself; ADR-0060). **No version setting: WMS 1.3.0 only** (owner, 2026-11-17, in PCA-fmv's F2), GetMap with `BBOX` in the CRS's axis order: latitude first in EPSG:4326, northing first in EPSG:3006.
    - **What it fetches** (owner, 2026-11-17, in PCA-fmv's F2; not O6's 10 km round the camera, about 4 800 tiles at 1 m against the 900-tile cache): **the grid tiles within 2 km of where the camera looks**, its line of sight on flat ground at 0 m, or, where that meets nothing within 10 km, the point 2 km ahead; nearest first; planned again when that point has moved 500 m. Tiles the imagery folder covers are skipped. Through the SDK's outbound HTTP, at most 4 requests at a time and 20 a second (O7; **from M11 the requests at a time are a setting**, section 13 function 46), each timed out by the SDK.
    - **The cache:** in `fmv`'s own **plugin documents**, one per tile, keyed **`wms-tile-cache.<crs number>-<metres per pixel>-<x>-<y>`**, e.g. `wms-tile-cache.3006-1.0-1234-5678`: the prefix works as the owner's folder `wms_tile_cache` (2026-11-17), with `-` for `_` (the documents' rule: lowercase words, digits, `-` and `.`, at most 128 characters; `sdk-v1.md`, Documents), the image as base64, **a tile fetched up to 1 MiB** (the owner, 2026-11-24, in PCA-fmv's session; 512 KiB before, so from M10 a large tile may not fit a block, section 11 function 32), **at most 900 tiles**, the least recently used one removed first (part U's answer on storage, CR-0050 point 3). **From M10: 9 000 tiles, several to a document** (section 11 function 32). So the camera works offline once an area has been flown.
      - **A tile is looked up in the cache before it is fetched.** A kept tile from **another server, layer or format** is used, and fetched again when the server answers; **the cache is not emptied when the settings change** (owner, 2026-11-17, in PCA-fmv's F2).
      - The key holds no tile size, so a kept tile of **another `tilePixels`** is never used (its ground differs) and is overwritten when its key is fetched again.
      - **The order of use** is one more document, **`wms-cache-index`**, outside the prefix, since documents cannot be listed; a tile whose document outlived a lost index is taken in when it is next used.
    - **The licence:** cached tiles keep the set's `source` and `licence`; the Monitor names them. The video carries the imagery onward, so its terms decide where the video may go (ADR-0058 point 4).

**From M9.2** (numbered after function 26):

27. **The data overlay** (CR-0055, approved by the owner ADC A; M9.2): when the pose's `overlay` is `true`, the compute task draws the camera's data as text into the YUV 4:2:0 picture, **after the renderer and the degraded camera (function 28), before the bit errors (function 29) and the encoder** (function 11), so a bit error damages the burned-in text as it would on a real downlink.
    - **What it shows,** from that frame's pose and from what `fmv` already computes for its ST 0601 (function 19):
      - **top centre:** the classification, from the pose's label as ST 0102's tag 1 gets it (`classificationNames`, function 20; **from M10 the frame's raised classification**, section 12 function 42); **always drawn while the overlay is on** (CR-0055 point 6);
      - **top left:** the frame's time (UTC, to a tenth of a second), the platform's name and the mission, each cut to 32 characters, and below the classification when a long name would meet it (the classification is never cut);
      - **bottom left:** the camera's position (latitude, then longitude, each with N/S or E/W), `HGT … m HAE` and `HDG …°`;
      - **bottom right:** `AZ …° REL / …° TRUE` (the true bearing is the heading plus the azimuth, wrapped below 360), `DEP` (°, positive down), `FOV h°×v°`, and `CTR` with `SLANT … m`, or `no frame centre` when the centre ray meets no ground.
    - **How it looks:** `fmv`'s own 5 × 7 bitmap font (`Glyphs`) for printable ASCII plus ° and ×; white glyphs (luma 235) with a one-pixel black outline (16), the chroma neutral under each line, a margin of 6 font pixels; a font pixel is 1, 2 or 3 picture pixels at 640 × 360, 1280 × 720 or 1920 × 1080.
    - **The glyphs are `fmv`'s own code** (CR-0055 point 4): a fixed bitmap font for printable ASCII, under the project's licence. **Not AWT or Java2D text:** the release's `jlink` runtime may lack fonts, on Linux in particular, and it costs more a frame. An existing bitmap font only under a licence allowed for shipped code (MIT, BSD-2-Clause, BSD-3-Clause, Apache-2.0, ISC, Zlib or CC0-1.0), with its text in the third-party notices; OFL-1.1 is for marketing only. No new dependency.
    - **The cost** (CR-0055 point 5): at most 1 ms a frame at 1280 × 720; **as built, a median of 0.18 ms** (PCA-fmv's `OverlayTest`, in its README), and the compute task's details show the mean.
    - **Off, or `overlay` absent:** the frame is today's, byte for byte. **The metadata does not change:** ST 0601 and ST 0102 are written as today; the overlay repeats what they say, under the same label and release limit.

28. **The degraded camera** (M9.2, F4; ADR-0066 point 1): with the link's checkbox on, the compute task applies to each rendered picture, **before the overlay** (function 27, so its text stays readable) and the encoder:
    - **drawn at half the frame's size** in whole grid cells (1280 × 720 → 640 × 360; 1920 × 1080 → 960 × 536) and scaled back up, bilinear;
    - **a grey haze** of `degraded.haze` × (1 − e^(−d / 4 km)), d the pixel's distance from the camera, the sky going the same share toward the grey; it **replaces** the link's `haze`;
    - **contrast cut to 80 % and colour to 60 %**, fixed (owner AFW);
    - **sensor noise:** triangular, up to ±24 luma levels at `degraded.noise` 100 % and half that on the chroma, new every frame.
    - **The status** says `Rendering … , degraded` (10.7 point 22). With the link's `bitrate` the settings give a low-bitrate downlink's look; M10's presets (F10) set them together with the frame size, rate and bitrate.
    - **Off:** the picture is today's, byte for byte. **The metadata is untouched** either way: ST 0601 and ST 0102 describe the pose.
    - **The cost** a frame is measured as the renderer's, on the link's one compute thread (ADR-0064): on the test image at 1280 × 720 a median of 19.5 ms against the plain renderer's 27.4 ms (PCA-fmv's `DegraderTest`, in its handover).

### 10.6 The transport stream out

18. **The mux** (ST 1402; after S10's `LiveSender.java`):
    - **the program:** PAT; PMT on PID `0x0100`; H.264 (stream type `0x1B`) on PID `0x0101`, which carries the PCR; KLV on PID `0x0102`, stream type `0x06` with a `KLVA` registration descriptor (asynchronous);
    - **PAT and PMT every 3 frames**, padded with `0xFF` bytes, never with an adaptation field (S10's "what went wrong" 2);
    - **H.264 PES** with a PTS from the frame's time (90 kHz); a PCR 100 ms ahead; **the random access indicator on each keyframe's first packet**;
    - **the access units** as ECore's encoder gives them, one per picture; `fmv` adds no access unit delimiters (S10's "what went wrong" 1);
    - **KLV PES** with a PTS, an ST 0601 set every `metadataEvery` frames.
19. **ST 0601** (ST 0601.14, section 2's table, written the way section 2 reads it): tags 2 (the frame's time, µs), 3 (`mission`, cut to 127 bytes; absent without one), 5 (`platform.heading`), 6 and 7 (the platform's pitch and roll), 10 (`platform.name`, else the link's name), 11 ("emcc simulated camera"), 13 to 15 (the camera's position and height), 16 and 17 (the fields of view), 18 (`pointing.azimuth`), **19 (−`pointing.depression`)**, 20 (`pointing.roll`), 21 (the slant range to the frame centre), 23 to 25 (the frame centre, from an exact ray through the frame's centre; `0x80000000` when it does not meet the ground), **from M10 the corners** (tags 26 to 33, or 82 to 89; section 12 function 43), 48 (ST 0102, **from M10 with the raised classification**, section 12 function 42), 65 (14), and 1, the checksum, last.
20. **ST 0102** (tag 48, ST 0102.12): tag 1 from the pose's label through `classificationNames` (the name to 1 to 5; a name not in the list: the link's `highestClassification`'s, counted `unmapped classification`), tag 2 `0x07` (STANAG 1059 three letter, O8), tag 3 `classifyingCountry`, tag 22 12.
21. **The sender** is the link's connection task: UDP to the destination, datagrams of 7 × 188 bytes, **except a PCR datagram: a packet that carries a PCR goes in a datagram of its own, one 188-byte packet** (as built; the owner's AVN, 2026-12-13), **paced at `maxRate`** (it waits with `poll(timeout)` until the next datagram's time, never sleeps), a send buffer of 4 MiB. Its inbox holds 2 s of datagrams at `maxRate`; beyond it the oldest are dropped and counted (`send dropped`).

**From M9.2** (numbered after function 28):

29. **Bit errors** (M9.2, F5; ADR-0066 point 2 **as amended by the owner, AFV, 2026-11-23**): with `bitErrors.enabled` on, the compute task **draws the damage into the rendered picture before it goes to the encoder**, as a decoder shows damaged macroblocks. **The stream is never damaged:** the transport stream, the H.264 with its SPS and PPS, the KLV, ST 0102 and the time stamps are exactly as without errors. (Live, emcc's own player blacked out on every damaged frame of a damaged stream instead of showing blocks; the owner chose "drawn only".)
    - **When:** each event `every` ± `jitter` seconds of picture time after the last, from a generator seeded with `seed`, so **the same seed and pictures give the same damage**. No event begins on a keyframe; a new encoder starts clean.
    - **What:** `blocks` runs of 16 × 16 blocks over 1 to 3 pictures in a row. A run starts at a random block and goes 2 to a row's width of blocks along its row and into the next, like a lost slice. Most runs show the last picture sent from the wrong place (4 to 24 pixels off), so they drift and smear; about a third are flat green.
    - **Until the next keyframe:** the damage lasts until the encoder's next keyframe, which the task predicts from ECore's forced keyframes (the first picture at or past each multiple of `keyframeSeconds`, counted from the encoder's first picture).
    - **Every receiver of the link sees the same,** emcc's own input link included (ADR-0058 point 2): every player decodes a healthy stream and shows the damaged pictures.
    - **Counted** (10.7 point 23): `bit error events` and `bit error blocks`, in the compute task's detail `status` and its counters (10.7 point 23).

### 10.7 Status, the Monitor and the web part

22. **The plugin's status: each link's state only** (M10; the owner's choice "state per link" in PCA-fmv's session, 2026-11-24, with `PluginStatus.MAX_DETAIL` kept at 512 in the CDA's session; `pca-fmv/m10-short-status` `5e6375fe`, merged into `integration/sdk-v1.10` as `c0a143aa`):
    - **`<name>: <state>` per link**, joined by "; ", then a short WMS part: `WMS: fetching from <host>, <n> tiles kept` (**from M11** `<size> MB of <limit> kept (<n> blocks)`, section 13 function 50), `WMS: not fetching (<why>)` or `WMS: not fetching from <host> (<reason>)`;
    - **faults first:** the settings' problems, the links that are down or cannot render (input: down, streams not available, conversion failed; output: cannot render or failed) and a WMS that does not work come before the others, in the links' order;
    - **within `PluginStatus.MAX_DETAIL`** (512 characters), never cut inside a part: the parts that do not fit are counted, `… and N more`; when all that is left fits, it is shown whole;
    - **an output link's states:** `No destination`, `Waiting for a pose`, `Rendering <the platform's name> <width>×<height> <rate>` (with `, overlay` at the end while the overlay is drawn, e.g. `Rendering Hawk 1 1280×720 25, overlay`, function 27, and `, degraded` while the degraded camera is on, function 28), `Above release limit`, `No render thread (<the refusal>)`, `Waiting for a conversion slot`, `No encoder installed`, `Encoder failed, started again after 60 s`, `Disabled`. **DEGRADED** while a link has poses but cannot render them.
23. **The full lines are the tasks' details in the Monitor**, sent by the worker twice a second:
    - **an output link's compute task** has the detail **`status`**: its state with ` to <host>:<port>` (and ` (no address set)` for the loopback default, function 30), its poses, frames and datagrams a minute, the counters below that are not 0, and the imagery set in use with its source and licence; the detail **`ground without imagery (last frame)`** (M11 F1, owner AOZ): the last frame's grey share of its ground, e.g. `34 %`, `under 1 %` for a few pixels, `no ground` for sky only; and the detail **`wms`**: the WMS line (point 24), or `off` without a WMS;
    - **an input link's connection task** has the detail `status`: its address, state, sets and datagrams a minute (section 6);
    - **a link without a running task** shows its state only, in the plugin's status: an output link with no destination, disabled, above its release limit, refused a render thread, without an encoder, or stopped 2 s after its last pose (its task's details then stay as last sent, until the task is gone); an input link that is stopped or down;
    - **the counters** (totals since the link started, as the SDK's counters are; poses, frames and datagrams also as rates a minute in the line, the playbook's rates): poses in, `other camera`, `above release limit`, frames rendered, `late`, `encoder dropped`, encoded, datagrams and bytes sent, `send dropped`, `no imagery`, `part without imagery` (M11 F1, function 15), `unmapped classification`; `wms fetched`, `wms from cache`, `wms failed`, `wms over cap`; **`bit error events` and `bit error blocks`** (M9.2, function 29); **`folders read again`** (F1, 10.5 point 16); **from M10, section 12 function 44's** (the tracks left out, the models drawn). The compute task's own counters, busy share and CPU time are ECore's Monitor entry (ADR-0064 point 5).
24. **The WMS line** (each output link's task detail `wms`; short in the plugin's status, point 22), while the WMS is on or tiles are kept: `fetching from <host>`, `not fetching (<why>)` when it is off or has no server or layer, or `not fetching from <host> (<reason>, since <time>)` while the source does not work (section 11 function 33); the tiles kept and their size, the source and licence (or "source not given", "licence not given"), fetched, from cache, failed, not kept, too large to keep, waiting, and the last failure (the raw text, e.g. the exception's). The same state goes to the channel for its senders (point 7): while a link renders with the WMS and the source does not work, its channel stays `READY` with the detail "WMS: <reason>". **The Monitor** also shows the two folders, the imagery sets with their source and licence, and the cache's tiles and size (ADR-0059 point 8).
25. **The web part:** only the Settings form changes (the output link's fields, `visibleWhen` on `direction` and `mode`; groups Destination, Video, Picture, Classification; the plugin-wide `wms` group). The FMV panel lists input links only, as now.
26. **Permissions:** no new one. Output links and the WMS are settings (`settings.admin`); poses come from another plugin's server part, which ECore checks (PQ2 A).

### 10.8 Acceptance criteria (output)

Criteria 22 to 33 run with the test kit (`FakePluginContext` with `compute(8)`, `FakeChannels.declare("fmv.camera-pose", …)`, `FakeConversions`, the fake folders and HTTP); 34 to 36 live. CR-0055's 37 to 41 run with the test kit, 42 live. M9.2's 43 to 45 run with the test kit, 46 live.

22. **The kind:** the manifest declares `camera-pose` with section 10.1's schema; the `uav-simulation` brief's example pose passes it; a pose with `depression` 91, a `frame.width` of 1000 or an unknown member does not.
23. **The channel:** an enabled output link offers `fmv` / `out-<its id>` with `declaredKinds` `fmv.camera-pose` and no `ChannelKind`; disabling it withdraws the channel; a rename keeps its id.
24. **No destination:** a new output link sends nothing and is `NOT_SENDING` "No destination"; with an address and a port it renders on the first pose.
25. **One camera:** two cameras' poses on one link: the first is rendered, the second counted `other camera`; 2 s after the first stops, the second takes the link.
26. **The release limit:** with `highestClassification` RESTRICTED, a SECRET pose is not rendered and is counted; an UNCLASSIFIED one is. A new output link's limit is the server's default label's classification.
27. **Compute tasks:** the first pose starts one compute task per link; at `allowed()` 1 a second link's start is refused, its state says "No render thread (PLUGIN_LIMIT)", and it starts within 10 s of the first link freeing its thread; 2 s without poses stops the encoder and the sender, and the task 60 s later, or at once while another link's camera waits for a thread (AJG A).
28. **Late poses:** a pose older than one frame period is skipped and counted; with 25 poses a second and a renderer slowed to 60 ms, about every second pose is rendered, always the newest.
29. **The renderer:** a camera at 700 m over S10's synthetic test image, tracking its crossing, renders the red and blue lines crossing at the frame's centre (±2 pixels at 1280 × 720); with no imagery the frame is grey and counted; with no terrain the ground is flat at 0 m.
30. **ST 0601:** a pose with heading 45°, azimuth 90°, depression 30° gives tag 5 45°, tag 18 90° and **tag 19 −30°** (±0.01°); the frame centre (tags 23, 24) lies on the line of sight within 10 m over the test image's flat ground; the checksum checks; S9's `KlvDump` reads every set.
31. **ST 0102:** an UNCLASSIFIED label gives tag 1 = 1, SECRET 4, with `//NATO` in tag 3; an unknown name is counted.
32. **The mux:** PAT and PMT every 3 frames without an adaptation field, the RAI on every keyframe's first packet and on no other, a PCR ahead of the PTS, continuity counters without a gap; 7 × 188-byte datagrams, and each PCR datagram one 188-byte packet (AVN); the sender keeps to `maxRate` (±5 % over 10 s).
33. **The WMS and the cache:** with the WMS on, a camera over an area the folder does not cover fetches its tiles once, then renders them from the cache with the HTTP fake failing; the 901st tile removes the least recently used one; each tile's document key is `wms-tile-cache.<crs number>-<metres per pixel>-<x>-<y>` and passes the documents' key rule, and no other document of `fmv` starts with that prefix (the index is `wms-cache-index`; **from M10 the documents are blocks**, criterion 49); only tiles within 2 km of where the camera looks are fetched, nearest first; a kept tile from another layer is used and fetched again; the GetMap request is WMS 1.3.0 with `BBOX` latitude first in EPSG:4326; without `source` or `licence` nothing is fetched and the Monitor says why. *(From M11 the tiles are in the plugin cache: the 901st tile, the document keys and `wms-cache-index` give way to criteria 76 and 77; the fetch's parts of this criterion still hold.)*
34. **Live, end to end (with the ITA's T2):** a `uav-simulation` camera on a simulator track over the Sundsvall data, through an output link to `127.0.0.1:<port>`, an input link on that port: View shows the camera symbol moving with the track and its field of view in the pose's direction, and the FMV window plays, for 60 s, without errors (**playing within 2 s of the first pose is M10:** owner ABU A, 2026-11-17; M9 measured the first datagram at 2.52 s, 1.16 s in `fmv` and 1.36 s in `h264_mf`'s start-up, a known limit of M9); S9's `KlvDump` on a recording finds every checksum right and no continuity error.
35. **Live, the cost:** one 720p camera at 25 frames a second, bilinear, with the 1 m imagery, uses about one compute thread and one conversion slot; the Monitor shows both. **A busy share below 90 % is M10** (owner ABU A, 2026-11-17): M9 measured about 99 %, a known limit of M9.
36. **Offline:** with the network off, the cached area still renders; nothing is loaded from the internet in the browser.
37. **The overlay in the schema** (CR-0055): a pose with `overlay` `true`, one with `false` and one without it pass the `camera-pose` schema; `overlay` `"yes"` is refused.
38. **The overlay drawn:** a pose with `overlay` `true` gives a frame that differs from the same pose without it in the overlay's areas only; with `false`, or without `overlay`, the frame is byte for byte the one without the overlay; ST 0601 and ST 0102 are the same either way.
39. **The overlay's text:** for a test pose with latitude ≠ longitude, each coordinate is named with its own hemisphere (N or S, E or W); the true bearing is the heading plus the azimuth, wrapped below 360 (heading 300°, azimuth 90°: 30°); a pose whose centre ray meets no ground says "no frame centre"; the classification is drawn.
40. **The glyphs:** a glyph is drawn at its position and scale for each frame size (1, 2 and 3 pixels a font pixel at 640 × 360, 1280 × 720 and 1920 × 1080), white with a black outline, the chroma neutral under it.
41. **The overlay's cost and status:** at most 1 ms a frame at 1280 × 720, measured as the renderer was (recorded in the README: a median of 0.18 ms); the status ends in `, overlay` while it is drawn, and not otherwise.
42. **Live (the PCAs' browser checks, then the ITA's T2):** a `uav-simulation` camera with Overlay on shows the overlay in emcc's FMV window and in an outside player; switched off and on in the Cameras panel while the camera runs, the next frames follow without a restart (the ITA's check, as the MCA relayed it, 2026-11-23: the overlay came and went about 1.8 s after Save).
43. **The degraded camera** (F4): off, the frame is byte for byte today's; on, a test scene's far pixels are greyer than with `haze` alone, the luma's spread and the chroma's distance from neutral are lower (80 % and 60 %), two frames of a still pose differ (the noise) while their means agree, and ST 0601 and ST 0102 are the same as off; the status ends in `, degraded`; changed on a running link, the next frame follows without a restart; its cost a frame at 1280 × 720 is recorded in PCA-fmv's handover.
44. **Bit errors, the events** (F5): with the defaults, events come 12 to 18 s of picture time apart; the same seed and pictures damage the same blocks in the same way, and another seed others; off, the pictures are byte for byte the ones without; no event begins on a keyframe; each setting just outside its limits is refused.
45. **Bit errors, the stream stays healthy:** with bit errors on, the transport stream is valid throughout (continuity counters without a gap, PAT, PMT, PES headers, SPS, PPS and time stamps as without errors) and the KLV is whole; each event damages `blocks` runs of 16 × 16 blocks, displaced copies or flat green, until the predicted next keyframe; the counters agree.
46. **Bit errors, live (with the ITA's T4):** emcc's FMV window plays on without a restart, shows the damaged blocks at an event and a clean picture again at the next keyframe, while the camera and its field of view keep moving from the KLV; a third-party player shows the same pictures.
47. **The folders read again after a pause** (F1, AFW): a camera whose poses stop for 1 s and come back has the imagery and terrain folders (**from M12 the imagery folder only**, section 14 function 52) read again, so a tile set copied in meanwhile is used; the stream goes on and `folders read again` counts it; a gap of up to two frame periods, or under 0.5 s, does not.

### Assumptions O1 to O12 (the PDA's, for the owner's approval)

- **O1:** a new output link has no destination (ADR-0058 point 2), and its `mode` is `udp`. **M10 changes it:** without an address it sends to 127.0.0.1 (section 11 function 30; M10's plan F2).
- **O2:** a link frees its camera **2 s** after that camera's last pose, so a stopped camera frees the conversion slot quickly, while a paused simulation (still poses) keeps it. **The thread** is freed 60 s later, when the idle task stops, or at once when another link's camera waits for one (10.3 point 9; owner AJG A, the 60 s in PCA-fmv's session, 2026-11-25).
- **O3:** `fmv` declares **8 compute threads**: more cameras than a 12-core machine runs well; the admin lowers it.
- **O4:** imagery sets come as **JPEG or PNG tiles with an `imagery.json`**, in `EPSG:4326` or `EPSG:3006` (SWEREF 99 TM, Lantmäteriet's, as S10). No GeoTIFF in M9 (the M9 plan's L4). Decoding JPEG and PNG needs the JDK's `java.desktop` module in the release's runtime (the plugin gap analysis's G20, the MCA's list).
- **O5, a deviation from the ADRs' words, accepted by the owner (2026-11-17):** where no height data covers a point, the ground is **flat at 0 m HAE**. ADR-0058 point 4 and ADR-0059 point 8 say "flat at the frame's height", which the pose does not give (it carries the camera's height, not the ground's); 0 m is the PDA's reading. If the owner keeps the ADRs' words, the brief takes the frame centre's height from the last frame that met height data instead.
- **O6:** the worker reads imagery and terrain for **10 km round the camera**, and again when the camera has moved 5 km. **Not for the WMS:** it fetches within 2 km of where the camera looks (10.5 point 17; owner, 2026-11-17).
- **O7:** the WMS is fetched **at most 4 requests at a time and 20 a second**, as a fair default for a public service. **M11 changes it:** the requests at a time are the setting `wms.requestsAtOnce`, default 8 (section 13 function 46).
- **O8:** ST 0102's tag 2 is `0x07` (STANAG 1059 three letter) and tag 3 `//NATO` by default, settable per link.
- **O9:** `metadataEvery` is **1** by default: ST 0601 with every frame, as ADR-0058 point 2's first choice.
- **O10:** a pose whose frame size or rate changes **restarts the encoder**, so the stream has a short gap there.
- **O11:** ST 0601's tags 26 to 33 (the corners) are **not written in M9**; the input link ignores them too (section 9). **M10 changes it:** the output link writes the corners (section 12 function 43); the input link still ignores them.
- **O12:** the WMS cache is **900 tiles** in `fmv`'s plugin documents (of the 1 000 a plugin may keep), about 7.7 km square at 1 m and 256 pixels a tile. **M10 changes it:** 9 000 tiles, several to a document (section 11 function 32), about 24 km square at 1 m. **M11 changes it:** a size in MB, default 250 (section 13 function 48), with no bound but the setting, in the plugin cache (section 13 function 50, CR-0062).

## 11. M10: the output link's small changes, the WMS source's reasons and field, the pop-out, GeoTIFF imagery and the presets

M10's plan F2, F3 and F7 to F10 (owner AFJ A), with SDK 1.10.0 (CR-0056, AFS A). Built against **SDK 1.10.0** (`sdkVersion` `^1.10.0` from the first of functions 35 to 38, since they use its presets, drawn fields and GeoTIFF calls), from `integration/sdk-v1.10`. The settings, names and limits below are starting values; PCA-fmv's build records what it chose in its README, and the PDA records it here after the build, as for M9.2.

### 11.1 Functions

**The output link (F2):**

30. **No address, loopback** (M10's plan F2; changes O1): a `udp` output link whose `address` is empty sends to **127.0.0.1** at its `port` (the owner's decision through the plan's F2, AFJ A; ADR-0058 point 2's "sends nothing until an admin sets one" is the ACA's to bring in line). The field's hint says "Empty: this machine (127.0.0.1)", and the compute task's detail `status` names the destination, e.g. `Rendering Hawk 1 1280×720 25 to 127.0.0.1:15000 (no address set)` (10.7 point 23; the plugin's status shows the state without it, point 22). A link without a port, and a `multicast` link without a group or an interface, stays `No destination` as before. Loopback leaves the machine never, so it needs no declared host beyond the link (ADR-0036 point 7).

**The WMS (F2, F3):**

31. **A WMS source without a source or a licence** (F2): `wms.source` and `wms.licence` may be empty strings, and the WMS fetches without them. The Monitor and the WMS status line say "source not given" and "licence not given", and the cached tiles keep the empty values. **The imagery folder's sets keep their rule** (ADR-0058 point 4): an `imagery.json` without a source or a licence is still refused.
32. **9 000 tiles, several to a document** (F2; **owner, 2026-11-23, in the PDA's session: pack the tiles**). The SDK keeps at most `Documents.MAX_DOCUMENTS` (1 000) documents of at most `MAX_DOCUMENT_BYTES` (1 MiB) each, so one tile per document cannot hold 9 000:
   - **From M11, superseded by section 13 function 50** (CR-0062, approved, APP A): the blocks and their keys below still hold, but each block is a **plugin cache entry** of at most 4 MiB, not a document of 1 MiB. **No longer built:** the 9 000 tiles, the 950 documents, the index `wms-cache-index` (ECore keeps the order of use per block), the 1 MiB block and its 760 KiB tile, and the move from one-tile documents (function 50 has its own move, from these block documents).
   - **a block document** holds the tiles of one block of 4 × 4 grid tiles: **`wms-tile-cache.<crs number>-<metres per pixel>-<tile pixels>-b<block x>-<block y>`** (the owner's choice in PCA-fmv's session, 2026-11-24), e.g. `wms-tile-cache.3006-1.0-256-b308-1419`, the block being the tile's column and row divided by 4, rounded down. **The key holds the tile size** (`tilePixels`, 256 or 512), so blocks of the two sizes never mix, unlike M9's one-tile key (10.5 point 17), and the `b` keeps a block's key apart from an M9 tile's; each tile with its image as base64 and its server, layer, format, source, licence and fetch time, as today;
   - **at most 9 000 tiles and at most 950 documents** (the rest of the 1 000 stays free for the index and `fmv`'s others), **whichever is reached first** (**from M11 a size in MB replaces the 9 000 tiles**, section 13 function 48): to keep a new tile, the least recently used tiles go, one by one, until both limits hold; a block emptied so is deleted. Sparse blocks (a flight along a line) may reach 950 documents before 9 000 tiles; large tiles (PNG, 512 pixels) mean fewer tiles to a block;
   - **a block is written whole when a tile is added**; when a new tile does not fit its block's 1 MiB (counted with a margin: every non-ASCII or control character as an escape), the block's own least recently used tiles go until it fits. **A removed tile leaves the index at once and its block at the block's next write**, so a removal costs no write of its own (PCA-fmv's, in its approved M10 plan, as built in `pca-fmv/m10-wms-blocks` `0b146d32`: the index decides what is kept, and a block's stale tiles are never delivered). **M11's F2 as built** (`2f90f52c`) is stricter: a block that loses tiles is rewritten at once; criterion 73 holds either way;
   - **a tile that does not fit an empty block** (over about 760 KiB of image, which is 1 MiB with its base64 and fields; a 512-pixel PNG can be, now that tiles are fetched up to 1 MiB, 10.5 point 17) is drawn, not cached, and counted (`too large to keep` on the WMS line);
   - **the order of use** stays in `wms-cache-index`, now by tile; it must stay within 1 MiB at 9 000 tiles;
   - **the old one-tile documents are dropped** at the first start of the new version, and the index rebuilt (owner, in the PDA's session); a first flight fetches them again;
   - the packing is PCA-fmv's in detail (its README); these points are the brief's.
33. **A WMS source that does not work says why** (F3): one reason at a time, the newest, with the time it began:
   - `server not reached` (no connection, a timeout, a name that does not resolve);
   - `HTTP <status>` (e.g. `HTTP 404`, `HTTP 401` with the token named, never shown);
   - `service exception: <code> <text>` from an OGC `ServiceExceptionReport` (WMS 1.3.0), the text cut to 200 characters; **`LayerNotDefined`** gives `unknown layer <layer>`, **`InvalidFormat`** `unknown format <format>`, **`InvalidCRS`** `the server does not offer <crs>`;
   - `no imagery for the area`: every tile of a planned area came back as a valid image of one colour, or the server answered with an empty image;
   - **where it goes:** the WMS status line ("not fetching (<why>)"), the server log (once when a reason begins and once when it ends, not per tile), the Monitor, and **each output link's channel state detail** while that link renders with the WMS, cut to `ChannelInfo.MAX_STATE_DETAIL` (128 characters, no control characters), e.g. `READY` with "WMS: unknown layer ortho_2024" (the state stays `READY`: the camera still renders, grey where it has no imagery). `uav-simulation`'s camera shows the detail (its brief, SDK 1.9.0's channel state);
   - **XML is read without DTDs and external entities**, with the JDK's parser set so (S1's check): a service exception at most 1 MiB, the capabilities at most 16 MiB (function 37);
   - a reason ends when a tile of that source arrives.

**The video pop-out (F7; Q10 A):**

34. **The FMV window's Pop out button** (section 6's window, every input stream; **replaced in M12 by the video window, function 56**, which plays its own stream): opens a browser window of **the same origin** (`window.open`, without `noopener`, so the main window can render into it) and moves the video into it as a React portal, with the shell's style sheets copied in so it keeps the theme:
   - **the stream stays the main window's:** the main window keeps its `GET /api/plugins/fmv/stream/<name>` and feeds the data on (how, e.g. a player in the pop-out fed from the main window, is PCA-fmv's, in its README), so popping out opens no second stream request;
   - **the title** is the stream's name, "emcc FMV: <name>";
   - **closing the pop-out** puts the video back into the floating window; **closing or reloading the main window closes the pop-out** (`pagehide`);
   - **a blocked pop-up** leaves the video where it was and says "The browser blocked the pop-out window; allow pop-ups for emcc";
   - no shell or SDK change; nothing is loaded from outside the origin (ADR-0030).

**GeoTIFF orthophotos (F8; Q3 A):**

35. **A GeoTIFF in an imagery set**, beside its JPEG and PNG tiles: an `imagery.json` tile entry may name a `.tif` or `.tiff` file **without** corners or a pixel size, which then come from the file:
   - the worker asks `LocalFolder.geoTiffInfo` once per file and `readGeoTiff` for **windows**: the part of the file within O6's 10 km round the camera, through `GeoReference.window`, with a `step` that keeps the answer near the set's own metres per pixel and within `MAX_RASTER_BYTES`; read again as the camera moves 5 km (O6), as for tiles;
   - **EPSG:4326 or EPSG:3006** only, 8-bit with 1 band (grey), 3 (RGB) or 4 (RGB and a mask, the fourth band ignored); for anything else `fmv` refuses the file with its own message (or the reader's `Reason` and message where the reader fails it), named in the Monitor and the status as for a set without a licence; **a file the reader answers `TOO_LARGE` for** (a window that needs over `MAX_DECODE_BYTES` decoded, a file of large strips) is skipped with that reason;
   - **the raster's own georeference** places its pixels (each sampled pixel's centre, CR-0056's build note, AGF A); the task turns the samples into its luma and half-size chroma as for a tile (BT.709 limited range), and the 256-million luma pixel cap (owner, Q4) counts them;
   - **`fmv` decodes no file itself** (ADR-0049): ECore reads it on its folder threads (SDK 1.10.0 part 3). Until ECore has the calls, they throw; the test kit's `FakeFolders` and `GeoTiffTestFiles` serve tests now;
   - `imagery.json`'s source and licence rule stays (ADR-0058 point 4).

**The WMS source's fields (F9; plan point 5, SDK 1.10.0 part 2):**

36. **Two drawn fields** in the plugin-wide `wms` group, so the rest of the form stays generated: `wms.layer` marked `"x-emc2": { "field": "wms-layer" }` and `wms.format` marked `"x-emc2": { "field": "wms-format" }`. Without `fmv`'s web part they fall back to the text fields of today. Neither carries `enabledWhen` (the SDK refuses it on a drawn field); `visibleWhen` is allowed. Each component, registered with `ctx.ui.addSettingsField(…)`:
   - **`wms-layer`:** a **Get layers** button, the layer drop-down from the last capabilities (each layer's title and name; the layers that offer `wms.crs` first, the others marked "not in <crs>"), and below it **the tile count**: "<n> tiles kept (<size> MB), <m> fetched since start" (**from M11 with the plugin cache:** "<size> MB of <limit> kept (<n> blocks)", section 13 function 50), and F3's reason when there is one;
   - **`wms-format`:** a drop-down of the formats the capabilities offer that `fmv` reads (`image/jpeg`, `image/png`); others are shown greyed;
   - before the first Get layers, and when the capabilities fail, each field shows its value as text, editable, with the reason.
37. **The server part's endpoints** (`ctx.serverBase`, both `.requires("settings.admin")`):
   - `POST /wms/capabilities`: a **WMS 1.3.0 `GetCapabilities`** to the **saved** `wms.url` with the saved `wms.token` credential (ADR-0030: **never a host from the request**, CR-0056 part 2 point 5), through the SDK's outbound HTTP with `maxResponseBytes` 16 MiB (`HttpCall.MAX_RESPONSE_BYTES`, the SDK's highest; a larger answer gives the reason "capabilities over 16 MiB") and the SDK's timeout, XML read as function 33 says; it answers the layers (name, title, CRSs) and the formats, and keeps the answer for the two fields. So an admin saves a new address first, then presses Get layers, and the field says so;
   - `GET /wms/source`: the last capabilities' layers and formats, the tile counts, and F3's reason.
   - Plugin-wide, so a list item's id is not needed (CR-0056 part 2 point 5).

**The presets (F10; plan point 4, SDK 1.10.0 part 1; owner, 2026-11-23, in the PDA's session):**

38. **A new group "Quality"** in the output link's side form, before Video and Picture, holding **`bitrate`, `keyframeSeconds`, `sampling`, `haze` and `degraded`** (moved from Video and Picture; the settings themselves and their stored values do not change). Its **presets** (`x-emc2` `groups[].presets`), starting values PCA-fmv tunes on the owner's look:
   - **`low-bandwidth`, "Low-bandwidth downlink":** `bitrate` 0.5, `keyframeSeconds` 2, `sampling` `nearest`, `haze` on, `degraded` `{ "enabled": true, "haze": 60, "noise": 40 }`;
   - **`standard`, "Standard":** `bitrate` 2, `keyframeSeconds` 1, `sampling` `bilinear`, `haze` on, `degraded` `{ "enabled": true, "haze": 50, "noise": 30 }`;
   - **`hd`, "HD":** `bitrate` 8, `keyframeSeconds` 1, `sampling` `bilinear`, `haze` on, `degraded` `{ "enabled": false, "haze": 50, "noise": 30 }`;
   - **Custom** shows the five fields. A new link's defaults (4 Mbit/s, 1 s, bilinear, haze on, degraded off) match no preset, so it shows Custom unless PCA-fmv makes one preset equal them.
   - **Frame size and rate stay the camera's** (`uav-simulation`'s camera form, carried in the pose; owner, in the PDA's session), so no `fmv` preset sets them; the group's description says so.
   - A preset changes only settings a running link takes from the next frame (`sampling`, `haze`, `degraded`), except `bitrate` and `keyframeSeconds`, which give the running task a new encoder (AJG A; before it, they restarted the pipeline).

### 11.2 Acceptance criteria (M10)

Criteria 47 to 50 and 52 to 55 run with the test kits (`FakePluginContext`, the fake HTTP, `FakeFolders` with `GeoTiffTestFiles`, the web test kit's `settingsFieldProps`); 51 and 56 in the browser.

47. **Loopback:** a `udp` output link with a port and no address sends its datagrams to 127.0.0.1 at that port, and its compute task's detail `status` names it; without a port it is `No destination`.
48. **No source or licence:** with `wms.source` and `wms.licence` empty the WMS fetches, and the Monitor says "source not given"; an `imagery.json` without them is still refused.
49. **9 000 tiles:** 9 001 small JPEG tiles (about 20 KB) fetched over a square area leave 9 000 kept, the least recently used gone, in at most 950 documents of at most 1 MiB each, each keyed `wms-tile-cache.<crs number>-<metres per pixel>-<tile pixels>-b<block x>-<block y>` (e.g. `wms-tile-cache.3006-1.0-256-b308-1419` for the tile at column 1 234, row 5 678) and passing the documents' key rule; a 512-pixel tile of the same place goes into another block than a 256-pixel one; tiles along a line fill no more than 950 documents, the least recently used going; a block full of large tiles drops its own least recently used one for a new one; a restart keeps them; a tile too large for an empty block (a 900 KiB PNG) is drawn, counted and not kept; a removed tile is gone from the index at once and from its block at the block's next write, and is never delivered from it; the old one-tile documents of a 1.9.0 cache are dropped at the first start. *(From M11 only the block layout and its keys hold, as cache entries; the 9 000 tiles, the 950 documents, the index and the 1 MiB block give way to criteria 76 and 77, and a restart keeps the tiles only as long as ECore keeps the cache.)*
50. **The reasons:** the fake HTTP answering no connection, `HTTP 404`, a `ServiceExceptionReport` with `LayerNotDefined`, `InvalidFormat` and `InvalidCRS`, and one-colour tiles gives each reason in the status, once in the log, and in each rendering link's channel detail with the state `READY`; a tile arriving ends it; an XML answer with a DTD or an external entity is refused and fetches nothing.
51. **The pop-out (browser):** Pop out moves the playing video into a new window of the same origin with the theme kept and no second stream request (the network log); closing it brings the video back; reloading the main window closes it; a blocked pop-up leaves the video and says so.
52. **GeoTIFF imagery:** a set with `GeoTiffTestFiles.ORTHO_3006_RGB` and one with `ORTHO_4326_RGB` render over their areas as the same pictures as JPEG tiles do (a test point where latitude ≠ longitude in the right place, ±1 pixel); a window is read, not the whole file, with a step for the set's resolution; `ROTATED` and `PLAIN` are refused with the reader's reason, a 16-bit file with `fmv`'s own message, each named in the status.
53. **The drawn fields:** with `settingsFieldProps`, `wms-layer` shows the layers of a fake capabilities answer, sets `wms.layer` by `onChange`, shows the tile count and the reason; `wms-format` offers only JPEG and PNG; without a registration the generated text fields remain (the shell's fallback).
54. **The endpoints:** `POST /wms/capabilities` without `settings.admin` is 403; with it, the request goes to the **saved** `wms.url` only, whatever the request carries; `GET /wms/source` gives the counts.
55. **The presets:** `settingsHintsProblem` passes the manifest; each preset's values pass their properties' schemas; `matchingPreset` gives `hd` for its values and `null` for a new link's defaults (unless one preset equals them); the server part reads the fields as before.
56. **Live (the PCA's browser check, then the ITA's T1):** in Settings the Quality group's drop-down sets the five fields and shows Custom after one is changed; Get layers against the ESA's WMS lists its layers, and a wrong layer shows "unknown layer" in the field and on the camera.

## 12. M10: the simulated tracks as 3D models, the raised classification and the corner tags (ADR-0067, CR-0059)

ADR-0067 (accepted, owner AHK A) and CR-0059 (approved, AHQ A, with TQ1 AHR A, TQ2 AHS A, TQ3 AHT A, TQ4 AHU A and TQ5 AHV A), parts 3 to 5. Built against **SDK 1.11.0** (`sdkVersion` `^1.11.0`: `ComputeContext.models()`, CR-0059 part 1), from `integration/sdk-v1.11`, **which opens after 1.10.0's freeze** (owner AHG): until then nothing of this section is built. **Only the 3D models go into the video, no text** (the owner with TQ3, AHT A): no names or labels are drawn beside them; labels in the stream may come in a later milestone. The values below are starting values; PCA-fmv's build records what it chose in its README, and the PDA records it here after the build.

### 12.1 Functions

39. **The pose's `objects`** (CR-0059 part 3): the `camera-pose` schema (10.1 point 1) gains the optional array `objects`, 0 to 32 items, each with `additionalProperties: false`:
    - `id` (a UUID string, the pattern of `camera`), `symbol` (`standard` `APP-6D` or `APP-6E`, and `sidc`, 20 or 30 digits: `^[0-9]{20}([0-9]{10})?$`), `position` (`[longitude, latitude]` for a ground track, `[longitude, latitude, height]` for an air track, metres HAE), `heading` (0 to below 360) and `label` (`policy` and `classification`, each 1 to 64 characters), all required;
    - **`fmv`'s manifest gains it first** (10.1 point 3): `uav-simulation` sends it after `fmv`, or in the same set. A pose without `objects` renders as before, byte for byte;
    - **the switch is the camera's, not `fmv`'s** (CR-0059 part 3 point 7; owner AIK A and AIL A): `uav-simulation` sends `objects` only while the camera's 3D models checkbox is on, off by default; off, the member is absent, so `fmv` draws no models and its frame's classification stays the camera's (function 42). `fmv` has no setting for it;
    - **`modelSoftness`** (AKT A, 2026-11-30): the schema also gains the optional integer `modelSoftness`, 0 to 3, the camera's "Model softness" (Off, Light, Medium, Strong); **absent means 0**, so an older pose draws as before. `fmv`'s manifest gains it first, as for `objects`; `uav-simulation` sends it in every pose that carries `objects`. It is the camera's, and `fmv` has no setting for it either.
40. **The worker's check of each track** (CR-0059 part 3 points 4 and 5; ADR-0067 point 6), before it posts the pose to the task (function 10):
    - **the camera first, as today:** a pose whose own label is above `highestClassification` is not posted (`above release limit`);
    - **then each track:** `SecurityLabel.of(policy, classification)` against the link's `ClassificationLimit` with `context.classifications().compare`. **`HIGHER` removes it** (`tracks above release limit`); **`OUTSIDE` removes it** (`tracks outside the order`): another policy than the limit's, which is the camera's, or a classification the order lacks;
    - **a track whose symbol has no model** (`context.models().forSymbol` gives `null`; `uav-simulation` sends none such, as it asks the same library) is removed and counted (`tracks without a model`);
    - **so no track above the limit reaches the compute task.** This per-track check is the only guard for the tracks' labels: neither ECore nor the item's label looks at them (CR-0059 part 3 point 4).
41. **The models drawn** (ADR-0067 point 5, with AKF A and AKG A, and the cheaper drawing, AKO, 2026-11-29), by the compute task, from the same pose and geometry as the ground (S12's `ModelRaster`):
    - **the meshes:** the task takes them from `ComputeContext.models()` and **copies each model's full and coarse arrays once, when it starts**, never per frame (CR-0059 part 1 point 5). The frame is x right, y forward, z up: at heading h, east = x · cos h + y · sin h, north = −x · sin h + y · cos h;
    - **the order in a frame:** the ground, then the ground tracks' shadows, then the models, then the degraded camera's cut, the overlay (function 27), the bit errors (function 29) and the encoder. **With the degraded camera** (function 28) the shadows and the models go into its half-size picture right after the ground, before the contrast and colour cut, the scale-up and the noise, so they degrade as the ground does;
    - **where a model stands:** at its track's position and heading, in the local east, north and up at the track, found exactly through ECEF. **An air track** (a height in `position`) flies at that height. **A ground track** (no height) stands at the terrain's height at its position, `fmv`'s own look-up (10.5 points 15 and 16), else at 0 m HAE (O5);
    - **hiding:** each triangle is clipped at a **near plane 0.5 m** in front of the lens and filled by spans; **a model or a shadow wholly in view** (its box past the near plane by 1 m and inside the picture) skips the clipping of its triangles one by one, each still checked past the near plane, and gives the same picture (AKO); a **depth buffer** on 1/z between the models makes them hide each other in the right order. The ground needs no depth test (S12, finding B), and **the terrain does not hide a model** (ADR-0067 point 9);
    - **the light** (AKG A): one direction, **fixed relative to the camera**, used both to light the faces and to cast the shadows, so the lit side and the shadow always agree. It replaces the south-west sun. In the local east, north and up at the track it comes from **45° up**, and on the ground from **45° to the right of the camera's forward direction**: the horizontal part of the optical axis plus the picture's up axis, which is defined also when the camera looks straight down. So it shines from above, from the right of the model and from beyond it as seen in the picture, whatever the camera's heading. The faces' shading is today's: the ambient 0.45 plus the rest times the cosine to the light, the normal turned to face the camera;
    - **the colour:** one colour per triangle (the library's linear RGB), lit by the light above, then **the ground's haze at the triangle's distance**, or the degraded camera's grey haze, with the renderer's formula and constants; turned into the picture's luma and chroma as the ground's tiles are;
    - **smooth edges** (AKF A): **`SAMPLES` samples per pixel**, a constant, starting value **4** (PCA-fmv may take 16 if criterion 64's cost allows, and records it), at fixed positions within the pixel, the same in every frame; each sample has its own depth. A pixel's **cover** is the share of its samples that a model covers. Its luma is the covering samples' colour blended with what lies behind it (the ground, a shadow or a farther model) by the cover: cover · model + (1 − cover) · behind. The chroma of each 2 × 2 block is blended the same way, by the cover over its four pixels' samples;
    - **the models' softness** (AKT A, AKU A, with AKZ A and ALA, 2026-11-30): with the pose's `modelSoftness` s above 0, the **models' layer**, each pixel's covering samples' colour times its cover and the cover itself, as the edge samples leave them, is **blurred by a box 3, 3.5 and 5 px wide at 1280 × 720** for softness 1, 2 and 3 (`ModelRaster.softnessBox`; AKZ A, 2026-11-30, the steps made stronger, and ALA, the owner's choice from PCA-fmv's measured sweep: they replace AKX's s + 1 px, 2, 3 and 4 px, which looked too little after H.264), scaled with the picture's width: **1.5, 1.75 and 2.5 px** in 640 × 360 and in the degraded camera's half-size picture at 1280 × 720, and 1.5 times as wide at 1920 × 1080. **A scaled box 1 px wide or less draws as 0**: that leaves only the degraded camera's picture of a 640 × 360 frame (drawn at 320; 0.75, 0.875 and 1.25 px), where Light and Medium draw as 0. It is the shadow's soft edge's kind of box (each pixel weighs as much as the box covers of it), along the rows and down the columns, and the layer is blurred **before it is blended** with what lies behind: blurred colour + (1 − blurred cover) · behind, for the luma and, over each 2 × 2 block, the chroma. **The models only:** the shadows keep their own soft edge, and the ground is not blurred. **s = 0, or absent,** blurs nothing: the picture is byte for byte that without the setting. The softness changes no drawn track (function 42) and no count;
    - **the coarse version, with a margin** (AKF A): a model is drawn coarse under 64 px long in the picture, **with a margin of 8 px either side** (a constant, starting value): one drawn coarse in the last frame changes to the full version only at 72 px or more, and one drawn full changes to coarse only under 56 px; a track not drawn in the last frame takes the plain 64 px rule. The task keeps each track's last version by the object's `id`, as data it owns (ADR-0064 point 3), and forgets a track that is not in the frame's pose. **A coarse model leaves out the faces turned away from the camera** (AKO): they lie behind its front faces, and where a model is open the hole is under a pixel at that size; a full model draws them, lit as their other side;
    - **the shadow** (AKF A), **for ground tracks only** (no height in `position`); an air track casts none:
      - **the shape** (AKO): **the model's coarse version**, or **its box's twelve triangles while the model is under `BOX_SHADOW_PIXELS` = 16 px long** in the picture (a constant; no margin at 16 px, where the change is a pixel or two of shadow), projected along the light onto **the ground plane at the track**: the horizontal plane through the track's ground point (its terrain height, else 0 m HAE). So it falls to the model's left and towards the camera;
      - **the darkening:** where the shadow lies, the ground's luma and its chroma's distance from neutral are both multiplied by **0.6** (a constant, starting value), which darkens it without changing its hue; overlapping triangles darken once;
      - **the luma's floor** (AKM A, 2026-11-29): the darkened luma is no lower than 16, video black;
      - **the soft edge:** the shadow's cover, from the same samples as the models, is blurred over **3 px at 1280 × 720** (a constant, scaled with the frame's width), and the darkening is blended by it: 1 − (1 − 0.6) · cover;
      - **drawn after the ground and before the models**, clipped at the near plane as the models are; **not hidden by the terrain** (ADR-0067 point 9) and not depth-tested; the models are drawn over it;
      - **not a drawn model:** it is not counted in `models drawn`, and a track whose shadow alone lies in the picture is not drawn (function 42);
    - **the collision rule:** no model is drawn whose box, grown by 0.5 m, holds the camera (S12, finding C), and it casts no shadow;
    - **at most 32 models a frame**, as the pose carries: ECore refuses a pose with more at `send` (the schema's `maxItems`), so the task never sees one; it draws what the worker left of them.
42. **The frame's classification** (CR-0059 part 4; Q5 B, AHC):
    - **ST 0102's tag 1** (function 20) is the highest of the camera track's and **the drawn tracks'** classifications, in the camera's policy's order (`Classifications.order(policy)`, lowest first), which the worker gives the task with the link's limit. A track is **drawn** when part of its box lies in the full-size picture after clipping at the near plane, and the collision rule has not left it out; one hidden behind another counts, and so does one drawn into the degraded camera's half-size picture. Its shadow does not count (function 41). So the classification can change from frame to frame;
    - **the render step gives back** the drawn tracks' highest classification with the picture. **The pose ring** (function 11) keeps it with that frame's pose, so the overlay (drawn before the encoder) and, once the encoded picture comes back, that frame's ST 0601 set with its ST 0102 and its corners (function 43) all read it from there;
    - **only the classification is raised:** tag 3 (`classifyingCountry`) and the other items stay as today;
    - **the overlay's classification** (function 27, the top centre) shows the same raised classification;
    - **the input side and emcc's FMV window** need no change: they follow a label that changes from set to set (section 3, "The label": the objects at most twice a second, `StreamRef.label` at each new label). **The window's label line can lag the picture by up to 2 s** (section 6: the panel's data, read every 2 s), after a raise and after a fall alike; the manual says so (UDA).
43. **ST 0601's corner tags** (CR-0059 part 5; Q6 A, AHD; TQ1 AHR A, TQ2 AHS A; changes O11): `fmv` writes the frame's four corners where the corner rays meet the ground, with **the same search as the frame centre** (function 19), on the terrain where there is one, else on the ellipsoid. The corners are 1 upper left, 2 upper right, 3 lower right and 4 lower left (ST 0601.14):
    - **all four on the ground and within ±0.075°** of the frame centre in latitude and longitude: the **offset corners, tags 26 to 33** (int16 over ±0.075°, added to tags 23 and 24);
    - **any corner on the ground beyond ±0.075°**, or **the frame centre off the earth** (tags 23 and 24 `0x80000000`): the **full corners, tags 82 to 89** instead, for all four (int32 over ±90° and ±180°), and no offsets (ST 0601.14 section 8.26.1). At 62° N, ±0.075° of longitude is only about ±3.9 km, so an oblique view often needs them;
    - **a corner off the earth** (its ray at or above the horizon, or meeting no ground) is sent as **"N/A (Off-Earth)"**: `0x8000` in the offsets, `0x80000000` in the full corners (ST 0601.13-28; TQ2 AHS A, amending ADR-0067 point 7's "left out", the ACA's to bring in line). It does not count as beyond the range;
    - written in every ST 0601 set. **The order of the tags does not matter** except that tag 2 comes first and the checksum (tag 1) last (ST 0601.14 section 6.1); `fmv` writes 26 to 33 after 25, and 82 to 89 after 65, before tag 1. The corners come from the pose ring's frame (function 42), as the frame centre does;
    - **the input side** still ignores tags 26 to 33 and 82 to 89 (section 9's footprint stays out of scope).
44. **Status, counters and the Monitor** (ADR-0067 point 5; 10.7 points 22 and 23):
    - **the worker's counters,** per output link, totals since the link started, as `above release limit` (10.7 point 23): `tracks above release limit`, `tracks outside the order` and `tracks without a model` (function 40);
    - **the compute task's,** in its own Monitor entry: the counter `models drawn` (shadows not counted), and the details **the models' drawing time** (median over the last 10 s, next to the render time) and the models drawn in the last frame;
    - the plugin's status (10.7 point 22) does not change.
45. **Not in this section** (ADR-0067 point 9): an admin's models folder (M11), the browser's models (with the 3D map view), the terrain hiding a model, moving parts and lights, a shadow for an air track, a shadow that follows the terrain's relief or is hidden by it (function 41's lies on a flat plane at the track), real (non-simulated) tracks, and any text in the video beside the models.

### 12.2 Acceptance criteria (models)

Criteria 57 to 64 run with the test kit (`FakePluginContext` with `compute(8)`, its `FakeModelLibrary` of boxes of the shipped sizes, `FakeChannels.declare("fmv.camera-pose", …)`, `FakeConversions`, the fake folders); 65 live.

57. **The schema:** a pose with `objects` of one ground and one air track passes; 33 tracks, an unknown member, a `standard` of `APP-6B`, a `sidc` of 15 or 21 digits, an `id` that is not a UUID, or a `position` of four numbers does not; `modelSoftness` 0 to 3 passes, and 4, −1, 1.5 or `"light"` does not; a pose without `objects` gives **the picture** byte for byte as before (its ST 0601 set now carries the corners, function 43), and ST 0102's tag 1 stays the camera track's, as a camera with its 3D models checkbox off sends it (function 39).
58. **The release limit per track:** with `highestClassification` RESTRICTED, a SECRET track is left out and counted `tracks above release limit`, a track of another policy `tracks outside the order`, and neither is in the pose the task takes; an UNCLASSIFIED track is drawn; a SECRET camera is not rendered, as criterion 26.
59. **The place:** a model whose track stands at the KLV's frame centre (a test point where latitude ≠ longitude) lands at the frame's centre within 1 px; models at points spread over the frame land on their ground points within 1 px (S12's method); at heading 90 the model's front points east; a ground track over a test terrain stands at its height, without terrain at 0 m HAE; an air track at 300 m stands 300 m up.
    - **The light and the shadow** (AKF A, AKG A): a ground model's shadow falls to its left in the picture and towards the camera, on the side opposite its lit faces, at camera headings 0, 90, 180 and 270 and looking straight down; the ground under it is darkened by 0.6 inside and blends to the ground over the soft edge; an air track has none; a model over a shadow is drawn over it; a track whose shadow alone lies in the picture neither raises the classification (criterion 61) nor counts in `models drawn`.
60. **Depth, near plane, collision, edges and the version:** a helicopter between the camera and the tank hides it where they overlap; a model crossing the near plane gives a valid frame with no torn triangles; a camera inside a model's box grown by 0.5 m draws no model and no shadow, and the ground shows. **An edge pixel** half covered by a model is the blend of the model's and the ground's luma by the share of its samples covered (a half for 2 of 4); a still pose gives the same picture in every frame. **A model whose length moves** between 58 and 70 px keeps its version from frame to frame; it changes to coarse under 56 px and back at 72 px. **The softness** (AKT A): a model's straight edge across flat ground, at 1280 × 720, with a contrast of 119 between the ground's luma and the model's (AKZ A, ALA), has 1, 3, 5 and 5 pixels between them at `modelSoftness` 0, 1, 2 and 3, and its steepest step between neighbouring pixels is 60, 40, 34 and 24 (Medium's 3.5 px box and Strong's 5 px both reach two pixels either side of the edge, so they differ in the slope only; after H.264 the sharpest step on a model is 47, 23, 20 and 16, PCA-fmv's offline check in its README, not a test); at 640 × 360 Light softens too (1.5 px), and only the degraded camera's picture of a 640 × 360 frame draws Light and Medium as 0; with 0, or with the member absent, the picture is byte for byte that of the same pose before the setting; the shadows are the same at every softness.
61. **The classification:** a camera UNCLASSIFIED and a drawn RESTRICTED track give ST 0102 tag 1 = 2 (RESTRICTED) and the overlay's top centre RESTRICTED, tag 3 unchanged; the same track just outside the picture gives tag 1 = 1; a track hidden behind another still raises it.
62. **The corner tags:** a camera looking down gives tags 26 to 33 whose corners lie within 1 m of the exact ray–ellipsoid points (latitude ≠ longitude); an oblique view at 62° N with a far corner beyond ±0.075° gives tags 82 to 89 for all four and no 26 to 33; a view with its upper corners above the horizon gives `0x8000` for them; a frame centre off the earth gives tags 82 to 89 with the corners that meet the ground; a view wholly above the horizon gives all four corners as "N/A (Off-Earth)"; tag 2 is first and tag 1 last in every set, and the checksum checks; a reader that walks the set by its BER lengths (S9's `KlvDump` does, skipping tags it does not know) reads every set, and `fmv`'s own test decodes the corners.
63. **The degraded camera with models:** with `degraded` on, the models and their shadows are greyer, softer and noisier as the ground is, both drawn before the cut; with no `objects` the picture is byte for byte that of criterion 43's degraded case (not its ST 0601 set, which now carries the corners).
64. **The cost:** with 32 coarse ground models at 2 to 5 km and with one model filling the frame, with their shadows and `SAMPLES` samples per pixel, drawn as function 41 says, at `modelSoftness` 3 as well as 0 (AKT A; AKO's coarse and box shadows, the coarse models' faces turned away left out, no clipping one by one when wholly in view), the frame at 1280 × 720 stays within the frame period at 25 frames a second on the test machine. **The bound's test** (owner, in PCA-fmv's session, 2026-12-08; `15acc84f`): the normal test run fails past **80 ms** a frame (two frame periods), so a loaded build machine does not fail it; the **40 ms** bound runs with `-Dfmv.benchmark=true` on a quiet machine, with the drawing time recorded in PCA-fmv's README (S12: about 2 ms for nine coarse models, about 9 ms for one filling the frame); a model wholly in view gives the same picture with and without the clipping one by one.
65. **Live (the PCA's browser check, then the ITA's):** a simulator track in View, with the camera tracking that object, shows its model in emcc's FMV window at the frame's centre, where the KLV's frame centre is; a RESTRICTED track entering the view of an UNCLASSIFIED camera raises the frame's classification, and the window's label line follows within 2 s; a SECRET track with the link's limit RESTRICTED never shows.

**M10, the short status** (10.7 points 22 to 24; the owner's "state per link", 2026-11-24, in PCA-fmv's session), with the test kit:

66. **The short status:** with 12 links, several of them down, the plugin's status lists the faulty links first, then the others, then the WMS part, each as `<name>: <state>` joined by "; ", within 512 characters and never cut inside a part, the rest as `… and N more`; each output link's compute task has the details `status` (with ` to <host>:<port>`) and `wms`; a link with no running task shows its state only.

## 13. M11: the faster WMS fetch, EPSG:3857 and the cache's size (F2)

M11's plan row F2 (point 18; the owner's three items of 2026-11-19 on the board, moved from M10, owner 2026-11-23, and kept for M11, Q17 A, ANS). **No SDK change for the fetch, the CRS and the setting:** the SDK's outbound HTTP, the settings' hints and drawn fields as in section 10. **The tiles' move to the plugin cache** (function 50; CR-0062, approved later the same day, APP A) needs SDK 1.13.0. The rest is as in section 10.5 and section 11. **Approved by the owner (2026-12-07):** assumptions W1 to W6 as drafted (APJ A); WQ1 answered B, with no upper limit for the cache (APK B; end of this section). The imagery folder's sets are unchanged (EPSG:4326 and EPSG:3006 only). Each item changes 10.5 point 17 and section 11 function 32 where it says so.

### 13.1 Functions

46. **More requests at a time** (the owner's ADF A, 2026-11-19): a new plugin-wide setting **`wms.requestsAtOnce`**, "Requests at a time", **1 to 12, default 8**, in place of O7's fixed 4. The SDK allows a plugin 16 outbound calls at a time (`OutboundHttp.MAX_CONCURRENT_CALLS`), so 12 leaves 4 for GetCapabilities (function 37) and `fmv`'s other calls. The rest of O7 stays: **at most 20 requests a second** (W1). The queue stays **nearest the camera first:** ordered by the distance to the lead point ahead of the camera, as built with T5's finding 3 (`pca-fmv/wms-4326`, the owner's "fetch ahead of the camera", 2026-11-26). The queue is still shared by the links. A change applies to the next request, without a restart. The `wms` group's description says how many at a time and that a public server may ask for fewer.
47. **EPSG:3857 (Web Mercator) as a WMS source's CRS** (the owner, 2026-11-19): `wms.crs` gains **`EPSG:3857`**, beside `EPSG:4326` and `EPSG:3006`. It is offered by most ArcGIS and web map servers (for example USGS The National Map). **`fmv`'s own conversion, no new library:**
    - **the formulas** (EPSG's Popular Visualisation Pseudo-Mercator, on WGS84's semi-major axis R = 6 378 137 m): x = R · λ and y = R · ln(tan(π/4 + φ/2)), with λ and φ in radians; and back, λ = x / R and φ = 2 · atan(exp(y / R)) − π/2. emcc's longitude and latitude go in as they are (no datum shift);
    - **the grid follows the Web Mercator zoom levels,** so its tiles line up with the servers' own tile caches: a pixel at level z is 2πR / (256 · 2^z) metres of the projection, the same for both tile sizes (a 512-pixel tile covers 2 × 2 of the 256-pixel ones). **The level is the one whose ground size per pixel at the planned point's latitude, (2πR / (256 · 2^z)) · cos φ, is nearest `metresPerPixel`** (nearest by ratio, levels 0 to 22). At 62.4° N and 1 m that is level 16 (about 1.11 m); at the equator, level 17 (about 1.19 m). The level is chosen once per planned round (10.5 point 17), so one round never mixes levels;
    - **columns and rows** count from the projection's top left corner (x = −πR, y = +πR), rows downwards: column = ⌊(x + πR) / w⌋, row = ⌊(πR − y) / w⌋, with w the tile's width in projection metres. They are the usual XYZ tile numbers;
    - **GetMap's `BBOX`** is `minx,miny,maxx,maxy` in metres, **easting first** (EPSG:3857's axis order in WMS 1.3.0), unlike EPSG:4326's latitude first;
    - **the cache's key** names the level in place of the metres per pixel: **`wms-tile-cache.3857-z<level>-<tile pixels>-b<block x>-<block y>`**, e.g. `wms-tile-cache.3857-z16-256-b8979-4531`, the block as function 32 says (the column and row divided by 4, rounded down);
    - **beyond 85.05112878° north or south** (the projection's edge) nothing is fetched, and the WMS line says `not fetching (outside EPSG:3857)` while a camera looks there (section 11 function 33's reasons);
    - **a server that names Web Mercator otherwise** (`EPSG:900913`, `EPSG:102100`) is not asked for it: its layers show "not in EPSG:3857" in the layer list (function 36; W3).
48. **The cache's size as a setting** (the owner, 2026-11-19; **APK B**, 2026-12-07; in place of the fixed 9 000 tiles of function 32): a new plugin-wide setting **`wms.cacheMegabytes`**, "Cache size", a whole number of MB, **at least 10 and with no upper limit, default 250 MB** (W4: about today's 9 000 small JPEG tiles). **The administrator keeps it small enough for the drive** (APK B); `fmv` checks no free space:
    - **the schema:** `"type": "integer"`, `"minimum": 10`, `"default": 250`, **no `maximum`**;
    - **the field is `fmv`'s own** (APK B; SDK 1.10.0's drawn field, as `wms-layer`): `wms.cacheMegabytes` marked `"x-emc2": { "field": "wms-cache-size", "unit": "MB" }`. It draws **a number and a selector of MB or GB**, and stores whole MB, **1 GB = 1 024 MB**:
      - in MB it takes a whole number; in GB up to two decimals, stored rounded to the nearest MB (1.5 GB is stored as 1 536);
      - it opens in GB when the stored value is at least 1 024 and two decimals of GB give it back exactly (2 048 opens as 2 GB, 1 536 as 1.5 GB); otherwise in MB (1 500 opens as 1 500 MB);
      - switching the selector converts the shown number, so the size stays the same;
      - under 10 MB, or not a number, it shows the field's error ("At least 10 MB") and stores nothing;
      - without `fmv`'s web part it falls back to the generated whole-number field with the unit `MB` (function 36's rule for drawn fields);
    - **where the tiles are kept:** in `fmv`'s plugin cache (function 50, CR-0062): what counts is the cache's bytes as ECore counts them, 1 MB = 1 048 576 bytes, and past the size ECore removes the least recently used blocks;
    - **a lower value applies at once** (`limit`), without a restart, and the tile count in the `wms-layer` field (function 36) reads as function 50 says, the limit as the field shows it (`250 MB`, `2 GB`);
    - *(Superseded by function 50, CR-0062 approved, APP A: this function first kept the tiles in plugin documents, bounded by 950 block documents with the tile count ending "the plugin's storage is full", and an index document. None of that is built: `fmv` keeps its tiles only in the plugin cache, and never in documents.)*
49. **The texts:** the `wms` group's description and the new fields' titles and descriptions say the requests at a time, the CRSs and the cache's size (the texts rule). The README's "The WMS imagery" and "The tile cache" say the same. The user manual is the UDA's (the board names it for all three items).
50. **The tiles in the plugin cache** (CR-0062 part 1, approved by the owner: APP A, in M11; APQ A; SDK 1.13.0, `sdkVersion` `^1.13.0`; `reference/objects.md`, "The plugin cache"). In place of function 48's documents, **the WMS tiles go into `fmv`'s plugin cache** (`context.cache()`), so the cache has no upper limit but the setting:
    - **the entries are the blocks** of function 32, under the same keys (`wms-tile-cache.<crs>-…-b<x>-<y>`, and function 47's `3857-z…`): each entry holds one block's tiles with their fields, in PCA-fmv's format (e.g. the block's JSON as UTF-8, or a packed binary), **at most 4 MiB** (`PluginCache.MAX_ENTRY_BYTES`). A new tile that does not fit its block's 4 MiB makes the block's own least recently used tiles go, as function 32 does at 1 MiB; a tile that does not fit an empty block is drawn, not kept, and counted (`too large to keep`);
    - **the size:** `limit(wms.cacheMegabytes × 1 048 576)` at the start and at once on a settings change. ECore removes the least recently used **blocks** past it (W7); `fmv` removes nothing for the size itself;
    - **the order of use is ECore's,** per block: reading a block (`get`) is a use. **The index document `wms-cache-index` goes,** and with it the 9 000-tile and 950-document bounds and the "the plugin's storage is full" ending of function 48;
    - **the tile count** in the `wms-layer` field reads **"<size> MB of <limit> kept (<n> blocks)"** from the cache's `usage()` (at most once a minute and after a change of the setting), the limit as the field shows it (W7);
    - **the drive's reserve** (APQ A): a put refused with `DRIVE_RESERVE` keeps nothing more until a put succeeds; the tile is drawn, and the WMS line says **`not keeping tiles (the drive is nearly full)`** while it lasts; the plugin's status stays as it is (the administrator lowers the size or frees the drive);
    - **a lost block** (`Missing`) is fetched again, as a block never kept;
    - **the move:** at the first start on 1.13.0, `fmv` deletes the block documents its `wms-cache-index` names, then the index, and fetches the tiles again (a cache: nothing is copied across). A block document the index did not name (a lost index) stays as an unused document;
    - **no fallback is needed:** every ECore that loads a `^1.13.0` plugin gives the cache (the CDA's C8; `cache()` is abstract since then), and an older ECore does not load `fmv` at all. `fmv` never falls back to documents. Code written for the earlier `not keeping tiles (no plugin cache in this ECore)` line may stay, but no test needs it.

### 13.2 Acceptance criteria (M11)

With the test kit (its outbound HTTP fake and documents), except 75.

67. **Requests at a time:** with the HTTP fake holding its answers and 40 tiles wanted, `requestsAtOnce` 8 gives 8 requests in flight and never a ninth; 12 gives 12; 0 and 13 are refused by the settings' schema. At most 20 requests start in any second. With 12 tile requests in flight, a GetCapabilities still goes out.
68. **Nearest first:** of 40 wanted tiles round a moving camera, the first 8 asked are the 8 nearest the lead point, and a re-plan puts the new nearest ones first.
69. **EPSG:3857, the conversion (latitude ≠ longitude):** longitude 17.3, latitude 62.4 gives x = 1 925 827.191 m and y = 8 954 618.386 m (within 1 mm), and back again within 10⁻⁹ degrees; the swapped point (longitude 62.4, latitude 17.3) gives x = 6 946 336.226 m and y = 1 955 774.944 m, so swapped axes fail the test.
70. **EPSG:3857, the grid and the request:** at `metresPerPixel` 1 the level is 16 at 62.4° N and 17 at the equator, 13 for 10 m and 18 for 0.25 m at 62.4° N. At level 16 with 256-pixel tiles the point of criterion 69 is in column 35 917, row 18 124, block `b8979-4531`; its GetMap has `CRS=EPSG:3857` and `BBOX=1925601.617,8954139.241,1926213.113,8954750.738` (easting first, within 1 mm); its key is `wms-tile-cache.3857-z16-256-b8979-4531`.
71. **EPSG:3857, the picture:** a fake server's tile in four colours, one per quarter, at the test pose of `WmsTest`'s finding 3 test (17.3 E, 62.4 N): the picture's centre shows the quarter where the camera looks, as that test shows for EPSG:4326.
72. **EPSG:3857, the edge:** a camera looking at 86° N asks for no tile, and the WMS line says `not fetching (outside EPSG:3857)`.
73. **The cache's size:** with `cacheMegabytes` 10 and tiles of about 20 KB, the cache's bytes stay within 10 MB, the least recently used blocks going first (function 50); lowered from 250 to 10 with more kept, `limit(10 485 760)` is called at once without a restart and the cache is within 10 MB; raised again, nothing goes. **No upper limit:** 9 is refused by the schema, and 102 400 (100 GB) is accepted (criterion 76).
74. **The texts and the fields:** the form shows "Requests at a time" (8), "CRS" with EPSG:3857, and "Cache size" as 250 with MB chosen; the `wms-layer` field shows "<size> MB of 250 MB kept (<n> blocks)" (function 50). **The drawn `wms-cache-size`** (with `settingsFieldProps`): 1.5 with GB stores 1 536; a stored 2 048 opens as 2 GB, 1 536 as 1.5 GB and 1 500 as 1 500 MB; switching 2 GB to MB shows 2 048; 9 MB and an empty or non-numeric entry show "At least 10 MB" and store nothing; without a registration the generated field shows 250 with `MB`.
75. **Live (PCA-fmv's browser check):** the ESA's GeoServer (its layers are offered in EPSG:3857 too), `wms.crs` EPSG:3857 and an empty scratch imagery folder: a camera flying over Sundsvall shows the WMS imagery in its place. *(Drafted "under the DTED hills": F2's check, `2f90f52c`, did not see the imagery on the hills, so that part is an open point for PCA-fmv, not a pass mark.)* The time to fill the view with 4 and with 8 requests at a time is measured and reported (no pass mark).
76. **(CR-0062) The tiles in the plugin cache** (function 50; with the test kit's `FakeCache`): `cacheMegabytes` 10 gives `limit(10 485 760)` at the start, and a change to 20 gives `limit(20 971 520)` without a restart; tiles fetched over an area are kept as block entries under function 32's keys, and the cache's bytes stay within the limit, the least recently used blocks going; with 102 400 (100 GB) set, 2 000 blocks are kept with no "storage is full"; `FakeCache.driveReserve(true)` makes a new tile drawn and not kept, and the WMS line says `not keeping tiles (the drive is nearly full)`; `FakeCache.lose` of a block makes its tiles fetched again; the tile count reads "<size> MB of 10 MB kept (<n> blocks)".
77. **(CR-0062) The move:** with block documents and `wms-cache-index` seeded as M11's documents version left them, the first start on 1.13.0 deletes the blocks the index names and then the index, and fetches the tiles again; no document with the prefix `wms-tile-cache.` that the index named is left.

### Assumptions W1 to W6 and question WQ1 (approved by the owner, 2026-12-07: APJ A and APK B)

- **W1:** the 20 requests a second of O7 stay fixed; only the requests at a time become a setting, as the owner's item names one limit.
- **W2:** 12 at most, not 16, so that GetCapabilities and `fmv`'s other calls are never refused by the SDK's 16.
- **W3:** only the code `EPSG:3857` is asked for; servers that name Web Mercator `EPSG:900913` or `EPSG:102100` only are not used for it.
- **W4:** the default cache is 250 MB, about today's 9 000 small JPEG tiles. *(Drafted with 900 MB at most; APK B removes the upper limit, and with CR-0062 (APP A) the cache has no bound but the setting, function 50.)*
- **W5:** *(superseded by function 50, CR-0062: there is no index document; ECore keeps the order of use per block.)* As drafted: the tiles' index stays one document within 1 MiB, and PCA-fmv measures how many tiles it holds.
- **W6:** EPSG:3857's level follows the latitude of each planned round, so a long flight north or south may change the level and fetch the same ground again at the new level.
- **WQ1: the cache size's field.** The owner's item asks for a number and a selector of MB or GB. The PDA drafted A (a whole number in MB, the generated field), B (`fmv` draws the field: a number and an MB or GB selector, stored as MB, GB up to 0.9) and C (a larger cache now, through a change request). **The owner's answer, APK B (2026-12-07):** B, **with no upper limit**: the administrator keeps the cache small enough for the drive. The plugin documents' 1 000 MiB stand in the way, so the PDA works out how the cache can go past them, with a change request if the SDK or ECore must change (**CR-0062**); until the owner decides, F2 goes ahead with the field and with no limit in `fmv`'s own settings (function 48).
- **W7 (with CR-0062, the PDA's):** in the plugin cache, the order of use is ECore's, per block of up to 16 tiles, not per tile, and the tile count shows the blocks and the size, not the tiles, since the index document that counted them goes.

## 14. M12: the ground from `terrain`, models on the slope, and the wall's limit

M12's plan points 4, 5 and 7 (owner, 2026-12-09 to 2026-12-12). Built against **SDK 1.14.0** (`sdkVersion` `^1.14.0`: `services()`, CR-0067), from `integration/sdk-v1.14`. **The order** (the plan's lanes): function 53 first (PCA-fmv's F1), on today's DTED surface, since it needs neither the service nor `terrain`; then functions 51 and 52 together (F2), once `terrain` serves (PCA-terrain's R2). Function 54 is a setting the wall (F3, from the brief's D6 part) reads. The values below are starting values; PCA-fmv's build records what it chose in its README, and the PDA records it here after the build.

### 14.1 Functions

51. **The ground from `terrain.heights`** (ADR-0070 point 9; ARO A, ARU A; ADR-0059 point 8 amended):
    - **The manifest:** `serverServices: { "uses": [ { "service": "terrain.heights", "version": "^1.0.0", "reason": "The ground the output links' cameras drape the imagery over, and place the ground tracks' models on" } ] }`. **Not in `dependsOn`:** `fmv` works without `terrain`, on flat ground (ADR-0071 point 4; ECore names an unmet use in `fmv`'s status).
    - **The grid** (G7): `fmv`'s own, fixed, in WGS84: tiles of **128 × 128 posts**, posts **10 m apart in latitude and the same angle in longitude** (1° = 111 320 m), so a tile spans 127 intervals; neighbouring tiles share their edge posts, and a tile's corners are posts on the grid from longitude −180 and latitude −90. A tile is asked as one request: its box (`west`, `south`, `east`, `north`) and `columns` = `rows` = 128.
    - **Which tiles:** those within **2 km of where a camera looks**, the point 10.5 point 17 plans the WMS round (the line of sight on flat ground, else the point 2 km ahead), **those ahead of the camera first**, nearest first; planned again when that point has moved 500 m, as the WMS round is.
    - **The coarse ring** (the owner's GQ1 B, 2026-12-12): besides the fine tiles, tiles of the same **128 × 128 posts, 80 m apart** (a second fixed grid, built as the first; a tile spans 10 160 m), covering **10 km round the camera**, as O6's DTED reading did, so an oblique view keeps its far hills and horizon. **Every coarse tile that meets the circle of 10 km round the camera** (the owner's AWB, 2026-12-19): a tile spans 10 160 m north to south but only 10 160 m × cos(latitude) east to west, so the ring is more tiles than the 9 square ones would be: **10 to 16 at 62.4 N**, by where the camera sits in its tile (fewest near a tile's north or south edge, where the circle meets two rows of tiles, not three), **13 at 17.3 E, 62.4 N** (PCA-fmv's tests, worked out from the grid), more nearer the poles; planned again when the camera has moved 5 km (O6). **Asked after the fine ones**, within the same 4 outstanding asks per link, with the same timeout, `incomplete` and failure rules. **`terrain` fetches no WMS tiles finer than 80 m for them** (its function 15).
    - **Which tile a point takes:** a held fine tile where there is one, else a held coarse tile, else flat at 0 m (O5). The renderer, the frame centre and corners, and the models (function 53) read that one surface; where a fine tile arrives, it replaces the coarse ground there from the next frame. At the edge between fine and coarse ground the heights may step by what the coarse spacing smooths away; no blending (the far ground is small in the picture).
    - **Asking:** the link's worker asks with `services().ask("terrain.heights", request, timeout, self, …)`, a **timeout of 5 s** (G8), **at most 4 asks outstanding per link**. Its records are `fmv`'s own, mapped to and from the JSON (plugins share no code).
    - **An answer:** its bytes must be exactly `columns` × `rows` × 4, else it counts as a failure (`bad answer`). The worker posts the grid to the link's compute task as an immutable message (the heights as `Bytes` or an immutable array, never shared; ADR-0064 point 3), as it now posts DTED cells. **NaN** is a point without height data, as a DTED void is today (O5). **The heights are taken as above the ellipsoid**, as `fmv` takes DTED's today (`Terrain.height`; ADR-0070 point 9): nothing in the picture, the placing or ST 0601 changes.
    - **`incomplete`:** the grid is used at once and asked for again after 1 s, until an answer is complete or the tile is no longer wanted.
    - **The tiles held:** at most **256 tiles per link** (16 MiB at 64 KiB a tile; G9), fine and coarse together, the least recently used going first, except that the coarse ring's current tiles are never dropped for fine ones; a link's tiles are dropped when its task stops (10.3 point 9's idle hold keeps them for its 60 s).
    - **The failures** (ADR-0071; CR-0067's reasons):
      - **`NO_PROVIDER` or `STOPPED`:** the ground is flat at 0 m where no tile is held, and the status says `Ground: no height service`. `fmv` **watches** the service from its start (`services().watch`); on `Up` it asks again for the tiles it wants. No polling;
      - **`TIMEOUT` or `BUSY`:** the tile is asked again after 1 s, within the 4 outstanding (G8);
      - **`REFUSED`:** the tile is not asked again until the next plan (G8), and the status shows `terrain`'s reason (at most 120 characters);
      - **`INVALID_REQUEST`, `INVALID_ANSWER`, `NOT_DECLARED` or `VERSION`:** a fault of a build, not of the moment: the status names it and the tile is not asked again until `watch` reports the service again, or the settings change.
    - **The status:** a short part **`Ground: <state>`** in the plugin's status after the WMS part (10.7 point 22), plugin-wide: `from terrain`, `waiting for heights` (asks outstanding and no tile held yet for a rendering link), `no height service`, or `<reason>`; faults first, as the WMS part. Each output link's compute task gets the detail **`ground`**: the state, the finest `spacingMetres` in use, the tiles held, asks a minute, incomplete answers and the failures by reason. **The level does not change:** flat ground is a working camera, so `fmv` stays OK (G10).
    - **The Monitor** (ADR-0059 point 8 amended) shows the imagery folder, the cache and the height service's state (`Ground: …`); not a terrain folder.
    - **What uses the ground** is unchanged: the renderer (10.5 point 15), the frame centre and corners (functions 19 and 43), and the models (function 53) all read the same surface.
52. **`terrainFolder` and the DTED reader go** (ADR-0070 point 9; ARU A):
    - **The manifest:** the setting `terrainFolder` leaves the settings' schema, and the declared folder `terrain` leaves `folders`. Only `imagery` stays.
    - **The code:** `fmv`'s DTED reader and its folder listing go, with their tests; the folders looked at again after a pause (10.5 point 16) are the imagery folders only.
    - **A stored `terrainFolder`:** the settings' root has no `additionalProperties: false`, so an M11 value **still passes the new manifest** and is never read; it stays in the stored values until an admin's save leaves it out. **No settings hook is needed** (ADR-0076 point 4: the stored shape is not tightened). `fmv` writes no settings itself.
    - **The texts:** the settings' description, the README and the Monitor no longer name a terrain folder; the README says the ground comes from `terrain`, and is flat without it.
53. **The models placed and turned on the ground** (ADR-0070 point 10; ARW A; PCA-fmv, owner 2026-12-09; changes function 41's "where a model stands" for ground tracks and its shadow's plane):
    - **The surface:** a ground track's model stands on **the same surface the picture is draped over**: today `fmv`'s DTED surface, from function 51 the grids from `terrain`, through the same bilinear look-up the renderer uses.
    - **The nine heights:** at 3 × 3 points over the model's box, in the track's local east, north and up: along the heading at −L/2, 0 and +L/2 and across it at −W/2, 0 and +W/2, with L and W the length and width of the model's full version's bounds.
    - **The plane:** fitted to the nine heights by least squares, z = a + b · x + c · y in the track's frame (x right, y forward, z up, as function 41). **The model's centre stands on the plane**, at height a.
    - **The attitude:** the heading is kept; **pitch** is atan(c), the slope along the heading, nose up where the ground rises ahead; **roll** is atan(b / √(1 + c²)), the right side up where the ground rises to the right (the owner's AUS, 2026-12-12): the model's forward axis is (0, 1, c) along the plane, its up axis the plane's normal, and its right axis their cross product, so on a slope that also rises along the heading the roll is a little less than atan(b); where the ground does not rise along the heading (c = 0) it is atan(b). The model's points are turned by the roll about its y axis and the pitch about its x axis, then by the heading, as function 41's frame; the box used for the view checks and the collision rule is turned with it.
    - **Where any of the nine points has no data** (outside every tile or a NaN post), the model stands **level at its centre's height**, as today (else 0 m, O5), so a data edge or a void never tips it.
    - **The shadow** (ARW A): projected along the light **onto the fitted plane**, in place of function 41's horizontal plane through the track; a level model's shadow keeps the horizontal plane at its centre's height. The rest of function 41's shadow (shape, darkening, floor, soft edge, order) is unchanged.
    - **Unchanged:** air tracks (their own height, level, with their heading); the terrain still does not hide a model (ADR-0067 point 9); the pose; the SDK; function 42's classification.
    - **The cost:** nine look-ups and a 3 × 3 fit per ground track and frame, within function 41's cost; the compute task's details show the models' drawing time as now.
    - **If criterion 85 fails** with the ray grid's every 8th pixel, PCA-fmv refines the grid around the models (its choice, wms-heights.md section 8) and records it.
54. **The wall's limit** (ADR-0072 point 7, amended; the owner's AUI B and AUK, 2026-12-12; M12's plan point 7): a plugin-wide setting **`wallMaxVideos`**, "Videos on a wall", an integer, **default 4, from 1 to 4** (`"minimum": 1`, `"maximum": 4`; the owner's AWS B, 2026-12-20; 1 to 5 before).
    - **Why:** emcc serves HTTP/1.1, and a browser keeps at most six connections to one host and port, shared by all its windows and tabs; each playing video holds one. A wall of 4 leaves two free: one for a pop-out and one for the main window's requests. **A wall of 5 and a pop-out starved the main window** in PCA-fmv's check in a real Chrome (2026-12-20), so 5 is no longer allowed (AWS B). F4's measurement is in `fmv`'s README (4 and 9 streams played; 16 dropped frames in Chrome and Edge).
    - **Its description** says so in one sentence, and that pop-outs share the same six connections.
    - **The wall, its popover and the video window** that read it are section 15 (D6; ADR-0072; SDK 1.14.0's window API, CR-0068 part 1). Until they are built the setting is declared and read by nothing. It is new and optional, so M11's stored settings stay valid.

### 14.2 Acceptance criteria (M12)

With the test kit (`FakeServices`, `ServiceContract`, the outbound HTTP fake), except 86 and 87. Every position has latitude ≠ longitude (ADR-0007).

78. **The manifest:** it validates (data model 1.14.0, rule 25) with the `uses` entry and `sdkVersion` `^1.14.0`; it has no `terrainFolder` and no `terrain` folder, and `wallMaxVideos` with default 4, minimum 1 and maximum 4 (AWS B). **M11's settings:** a stored M11 value with `terrainFolder` set passes the manifest's settings schema, and `fmv` starts with its links and never reads the folder.
79. **The requests:** with a fake provider registered from `plugins/terrain/plugin.json`'s `provides` entry, a camera at 17.3 E, 62.4 N looking north-east asks first for the fine tiles: 128 × 128 posts 10 m apart, their corners on function 51's fine grid, all within 2 km of the planned point, the one ahead first, never more than 4 outstanding (the coarse ring is criterion 88); every request passes `ServiceContract.requestProblem`.
80. **The ground:** the fake answers grids of a known surface (e.g. h = 100 + 0.002 · metres east + 0.004 · metres north); the frame centre's ground point (function 19) lies on that surface within 0.5 m, and a mirrored test with the axes swapped fails, so longitude and latitude are not swapped.
81. **`incomplete`:** an answer marked `incomplete` is drawn at once, the tile is asked again after 1 s (with `advance`), and the complete answer replaces it.
82. **No provider:** with no provider registered, the ground is flat at 0 m, the status says `Ground: no height service`, and nothing is asked again; when the fake provider is registered and `watch` says `Up`, the wanted tiles are asked and the status says `Ground: from terrain`. Stopping the provider with asks outstanding gives `STOPPED` and the same flat ground for tiles not held.
83. **The other failures:** `TIMEOUT` (an unanswered ask past 5 s) and `BUSY` are asked again after 1 s; `REFUSED` shows its reason in the status and is not asked again until the next plan; an answer with too few bytes counts `bad answer` and is not drawn; `INVALID_ANSWER` is named in the status.
84. **The tiles held:** a long flight keeps at most 256 tiles per link, the least recently used going first, and they are passed to the compute task as immutable messages (`PluginRules` passes).
85. **The models on the slope** (on a synthetic surface given to the task, first as DTED-like cells, from F2 as grids): on a plane rising 20° to the north, a ground track heading north is pitched 20° nose up, one heading east is rolled 20° with its left side up, and one heading north-east has both: pitch atan(tan 20° / √2) ≈ 14.43° and roll atan(b / √(1 + c²)) ≈ 14.00° (AUS), not atan(b) ≈ 14.43°; on a ridge, a track astride it takes the fitted plane. **At 1280 × 720 the model's lowest corners lie within 2 px of the drawn ground.** Its shadow lies on the plane. A track whose box reaches past the data's edge stands level at its centre's height. An air track is unchanged, byte for byte.
86. **Live (PCA-fmv's browser check, recorded in the handover):** with `terrain` running on the Sundsvall DTED, a camera over Sundsvall's hills shows the same ground as on M11 (by eye, the hills in their places) and the status `Ground: from terrain`; with `terrain` stopped from the Monitor, the ground goes flat and the status says `Ground: no height service`; started again, the hills come back without touching `fmv`. With the ESA's WMS heights on in `terrain`, the ground is the WMS's where it covers. A ground track's model on a slope stands on it, turned, with its shadow under it.
87. **Live, the wall's limit:** the settings form shows "Videos on a wall" with 4, takes 1 and 4, and refuses 0 and 5 (AWS B).
88. **The coarse ring** (GQ1 B; with `FakeServices`): a camera at 17.3 E, 62.4 N asks, after its fine tiles, for every tile of 128 × 128 posts 80 m apart that meets the circle of 10 km round it and for no other (13 tiles there, 10 to 16 elsewhere at 62.4 N; AWB; the test works the set out from the grid), within the 4 outstanding; a ground point 6 km away takes the coarse grid's height, and one within the fine tiles the fine grid's; a camera moved 5 km plans the ring again. A camera looking at the horizon over a known surface draws the far ground on it, not at 0 m.

### Assumptions G7 to G10 and question GQ1 (approved by the owner, 2026-12-12: AUO A, and GQ1 B)

- **G7:** the grid is `fmv`'s own, fixed at 10 m posts in WGS84, whatever the sources' spacing: at 10 m it matches `terrain`'s default WMS level, and it oversamples DTED level 2 (about 30 m) harmlessly. A finer grid would need more tiles for the same 2 km.
- **G8:** an ask's timeout is 5 s: `terrain` answers at once from what it holds, so a slower answer is a fault of the moment. **The failures' rules** beyond ADR-0070 point 9's (which gives the 1 s for an incomplete tile and `watch` for no provider): `TIMEOUT` and `BUSY` asked again after 1 s, `REFUSED` not until the next plan, and the build faults (`INVALID_REQUEST`, `INVALID_ANSWER`, `NOT_DECLARED`, `VERSION`) not until `watch` reports the service again or the settings change.
- **G9:** at most 256 tiles held per link (about 16 MiB), so a flight's earlier ground stays while it flies on.
- **G10:** `fmv`'s level stays OK on flat ground: the camera still renders and sends; the status says why the ground is flat.
- **GQ1: the ground beyond 2 km.** ADR-0070 point 9 asks for tiles within 2 km of where the camera looks, as the WMS imagery is fetched. Today `fmv` reads DTED for **10 km round the camera** (O6), so an oblique view shows the far hills and its horizon; with 2 km only, the far ground is flat at 0 m until it has been flown and held. **A:** as the ADR says: tiles within 2 km only (the brief as written). **B:** also a coarse ring: tiles of 128 × 128 posts **80 m** apart out to 10 km round the camera, asked after the fine ones and drawn where no fine tile is held (about 16 more asks per round; the ACA notes it in ADR-0070 point 9). **Recommended: B**, so the M12 camera loses nothing it shows on M11. **The owner's answer: B** (2026-12-12, through the MCA); function 51's coarse ring. A coarse tile spans 10 160 m north to south and 10 160 m × cos(latitude) east to west, so the ring is every coarse tile meeting the 10 km circle: 10 to 16 asks at 62.4 N, by where the camera sits in its tile (the owner's AWB, 2026-12-19; PCA-fmv's tests), not the 9 written after the answer.

## 15. M12: the wall and the video window (ADR-0072; D6)

M12's plan point 7 (ADR-0072, accepted: ASF A to ASI A; point 7 amended, AUI B and AUK). Built against **web SDK 1.14.0's window API** (CR-0068 part 1, approved AUM A: `ctx.windows`, `addView`, `open`, `current`, `post`, `onMessage`). `sdkVersion` `^1.14.0` (section 14). PCA-fmv's F3, after the CDA's window page (C3) and the PDA's window API (D5). The server part does not change: the wall and the video window read `GET /streams` and `GET /stream/<name>` as the panel and the floating window do (section 6). Sections 6 and 11 change only where this section says so.

### 15.1 Functions

55. **Two window views** (ADR-0072 points 1 to 3), added with `ctx.windows.addView` while the web part activates, in the main page and in a window page alike:
    - **`video`**, title "FMV video": one stream (function 56);
    - **`wall`**, title "FMV wall": the wall (function 57).

    **In a window page** (`ctx.windows.current !== null`) `fmv` registers nothing that draws in the main page (the panel, its overlays) and starts no panel reading; the shell ignores them anyway (CR-0068 part 1). The views read `GET /streams` themselves.

    **Their parameters are untrusted input** (ADR-0072 point 2): a view checks them, and takes **no host, path, stream name or user** from them. A view's parameter names a link id only; the stream's name comes from `GET /streams`' row for that link, as the panel takes it now. A link id that is not in the list shows "This stream is not in the FMV list." and keeps reading the list (a link that comes back plays).
56. **The video window** (view `video`; ADR-0072 point 3), **in place of function 34's pop-out** (its `captureStream` portal, `PopOut.tsx`, goes):
    - **Opened by Pop out** (the floating window's button, section 11's function 34) and by each wall tile's Pop out (function 57): `ctx.windows.open('video', { key: 'video-' + <link id>, params: { link: <link id> }, title: <stream's title> })`. A link id that does not fit a window key's characters (1 to 64 of letters, digits, `.`, `_`, `-`) is put in the key as its first 48 such characters, `-` and 8 hexadecimal digits of a hash of the whole id, so the key stays within 64 characters (`video-` included: 6 + 48 + 1 + 8 = 63); the parameter keeps the whole id.
    - **The results:**
      - `'opened'` or `'focused'`: from the floating window, the floating window closes (its player stops and frees its viewer); from the wall, the tile stays (function 57);
      - `'blocked'`: nothing moves, and the floating window or the wall says "The browser blocked the window; allow pop-ups for emcc." (as function 34 said).
    - **What it shows:** section 6's video window's content, filling the window: the classification line at the top, the player (mpegts.js as now, its own `GET /stream/<name>`, so **one viewer of ECore's stream hub** of its own), H.265 where the browser cannot play it, the retries, and the footer. Its title is the stream's title, set with `setTitle` when the list gives it.
    - **No second window per stream:** the key makes a second Pop out of the same link bring the open window to the front (`'focused'`), from the main page or from the wall.
    - **Closing it** stops the player and frees the viewer. **Reloading the main page leaves it open** (it has its own live connection, ADR-0072 point 1), unlike function 34's pop-out.
    - **Logging out:** the shell says "Logged out" and stops the view (CR-0068 part 1); the player stops with it.
57. **The wall** (view `wall`; ADR-0072 point 4):
    - **Opened** from the FMV panel's toolbar, a button **"Wall"** (Lucide `LayoutGrid`): `ctx.windows.open('wall', { key: 'wall', title: 'FMV wall', width: 1280, height: 720 })`. One key, so **a browser has one wall**: a second press brings it to the front. `'blocked'` shows function 56's words in the panel.
    - **The toolbar** at the wall's top:
      - **"Videos"**, a button with the count, e.g. "Videos (3 of 4)", that opens a `Popover` listing `GET /streams`' rows (title, link name, state chip), each with a checkbox, in the list's order. **At most `wallMaxVideos`** (function 54) are on: at the limit the unchecked boxes are disabled, titled "At most <n> videos on a wall (Settings › FMV)". A row that is not playable can be checked; its tile says why.
      - **The mode:** "Grid" or "Teams", two toggle buttons.
      - **The layout** (Grid only): a `Select` "Layout" with **"Auto"** and each columns × rows that holds the n videos on the wall **with no column or row to spare**: c × r ≥ n, (c − 1) × r < n and c × (r − 1) < n (V2). For n = 1: 1 × 1; 2: 2 × 1, 1 × 2; 3: 3 × 1, 2 × 2, 1 × 3; 4: 4 × 1, 2 × 2, 1 × 4 (the wall holds at most 4, function 54; AWS B). **"Auto"** takes columns = ⌈√n⌉ and rows = ⌈n / columns⌉ (1 × 1, 2 × 1, 2 × 2, 2 × 2). A chosen layout that no longer fits after the count changes falls back to "Auto" (V7). The tiles fill the layout row by row.
    - **Grid:** every tile the same size, filling the window in the chosen layout, keeping each video's aspect inside its tile (letterboxed). The tiles follow the order of the checked videos in the list.
    - **Teams:** one **focus video** large, and the others as **miniatures in a strip**: at the right when the window is wider than tall, else at the bottom. A click on a miniature, or Enter or Space on it, makes it the focus, and the focus becomes a miniature. The focus is the first checked video until the user picks one.
    - **Each tile** shows:
      - its title (the stream's title) and a state chip, as the panel's row;
      - **the classification line**, as the video window's (the label seen beside the picture; ADR-0072 point 4);
      - an icon button **"Pop out"** (Lucide `ExternalLink`) that opens the view `video` for that link (function 56). The tile **stays on the wall and keeps playing**, so the pop-out is a second viewer (V3).
    - **The players:** one mpegts.js player per tile, each its own `GET /stream/<name>` and viewer, as the video window's, with the same retries: a stream that stops **keeps its place** and shows its state ("The stream has stopped.", tried every 2 s); **`503`** shows "Server busy" and is tried again after its **`Retry-After`** seconds (ADR-0072 point 4): a whole number of seconds, capped at 60; a missing, malformed or HTTP-date value gives 2 s; `403` shows "You may not watch this stream." with no more tries. A miniature plays at its own size; nothing is paused.
    - **The connections** (ADR-0072 point 7): each playing tile holds one of the browser's six connections to emcc. The wall says nothing of them itself; the limit keeps two free (V4).
    - **An empty wall** says "No videos on the wall. Choose them under Videos." A video whose link leaves the list keeps its tile with "This stream is not in the FMV list." until it is unchecked or comes back.
58. **What is kept** (ADR-0072 point 5; ASG A):
    - **Per user,** in `fmv`'s user documents (`ctx.userDocuments`, ADR-0027), the document **`wall`**: `{ "videos": [ { "link": <link id>, "name": <link name> } ], "mode": "grid" | "teams", "layout": "auto" | { "columns": n, "rows": n }, "focus": <link id> | null }`, written about 1 s after the last change (debounced), and read when the wall opens. **A link id not in the list** is matched by its `name` (a link removed and added again under the same name), else kept as "not in the list" (function 57). **More videos than `wallMaxVideos`** (the limit lowered since): the first `wallMaxVideos` are shown and the rest unchecked, and the document is written so. A document that does not parse, or of another shape, is ignored and replaced at the next change (V5).
    - **Per browser:** the windows' sizes and positions, kept by the shell by key (CR-0068 part 1); `fmv` keeps none.
59. **The right** (ADR-0072 point 6; ASH A): `plugin.fmv.view`, as section 6.
    - **Without it** the panel's "Wall" button is hidden, as "Watch" is.
    - **A window opened without it** (a user whose right was taken away, or a reload after it): the view shows "You may not watch FMV streams." and opens no stream. ECore checks every stream request, as now.
60. **The channel** (`ctx.windows.post`, `onMessage`): **not used in M12** (V6). Each window reads `GET /streams` itself, every 2 s while it is shown.
61. **Function 54's setting is read** by the wall's popover (the limit) and by function 58 (the trim). A change of `wallMaxVideos` reaches an open wall through `ctx.onSettingsChange`, at once.

### 15.2 Acceptance criteria (the wall)

With the web SDK's test kit (`createFakeContext`: `windows`, `windowPage`, the user documents, `onSettingsChange`), except 99 and 100.

89. **The views:** after activation `ctx.windows` holds the views `video` and `wall` with their titles; in a fake window page (`windowPage: { viewId: 'wall', key: 'wall', params: {} }`) no panel is added and the wall renders.
90. **Pop out from the floating window:** opens `video` with the key `video-<link id>` and the parameter `{ link }`; with the result `'opened'` the floating window closes; with `'blocked'` it stays and says "The browser blocked the window; allow pop-ups for emcc."; a second Pop out of the same link gets `'focused'` from the fake and opens nothing more. A link id of 80 characters gives a key of at most 64 allowed characters, and two such ids give two keys.
91. **The video view's parameters:** `{ link }` of a link in the list plays that link's stream by the list's stream name; a parameter with a `stream`, a `url` or a host is ignored; an unknown link shows "This stream is not in the FMV list."; `{}` and `{ link: 42 }` show the same, with no request.
92. **The Wall button:** opens `wall` with the key `wall`; hidden without `plugin.fmv.view`; `'blocked'` says so in the panel.
93. **The popover and the limit:** with `wallMaxVideos` 4 and six streams, four can be checked and the other two are disabled with their title; with the setting changed to 2 through `onSettingsChange` while four are on, the wall shows the first two and the document is written with two.
94. **The layouts:** for 1 to 4 videos the "Layout" list holds "Auto" and exactly function 57's sets (1: 1 × 1; 2: 2 × 1, 1 × 2; 3: 3 × 1, 2 × 2, 1 × 3; 4: 4 × 1, 2 × 2, 1 × 4), so 3 × 2 is never offered; "Auto" lays 4 videos as 2 × 2 and 3 as 2 × 2; a 4 × 1 chosen for 4 falls back to "Auto" when one is unchecked.
95. **Teams:** the first checked video is the focus; a click, Enter or Space on a miniature makes it the focus; the strip is at the right in a wide window and at the bottom in a tall one.
96. **Each tile:** shows the title, the state chip and the classification; Pop out opens `video` for its link and the tile keeps playing; a stopped stream keeps its tile and its place; a `503` with `Retry-After: 7` is tried again after 7 s, not before (fake timers).
97. **What is kept:** a change of the videos, the mode, the layout or the focus writes the document `wall` once, about 1 s after the last change; opening the wall again restores all four; a video whose link id is gone but whose name is in the list is matched by name; a broken document is ignored.
98. **Without the right:** a wall or video window page with a user without `plugin.fmv.view` shows "You may not watch FMV streams." and makes no stream request.
99. **Live (PCA-fmv's browser check, recorded in the handover; the ITA's T3 covers it too):** with four simulated cameras (`uav-simulation` and `fmv`'s output links looped back), the wall shows them in Grid "Auto" (2 × 2) and in 4 × 1, then in Teams with a changed focus; a tile's Pop out opens its own window while the tile keeps playing; reloading the main window leaves the wall and the pop-out playing; with the main window minimised the wall keeps playing; logging out stops both with "Logged out"; reopening the wall restores the choices; a second browser profile's wall is its own.
100. **Live, the six connections** (AWS B): with `wallMaxVideos` 4, a full wall of 4 and one pop-out playing leave the main window one connection, and it still answers on it (the map moves, the panel updates), as the Administrators Manual says.

### Assumptions V1 to V7 (the PDA's, for the owner's approval)

- **V1:** the video window's key is `video-<link id>` (ADR-0072 point 3, "keyed by its link"), so a link has one video window per browser, from the panel or the wall.
- **V2:** the layouts offered are those that hold the wall's n videos with no column or row to spare (c × r ≥ n, (c − 1) × r < n, c × (r − 1) < n), so the user's choice is the shape, not a count (ADR-0072 point 4: "within the limit"; the limit caps the count, the layout chooses the axes). With 4 (the most, AWS B) that is 4 × 1, 2 × 2 and 1 × 4; 3 × 2 for 4 would leave a column to spare.
- **V3:** a popped-out tile stays on the wall and keeps playing, as two viewers of the stream: the limit leaves room for one pop-out (ADR-0072 point 7), and pausing the tile would need the windows to report their closing over the channel.
- **V4:** the wall shows no count of the browser's connections: the browser does not say how many are free, and the limit keeps two (the Administrators Manual explains the six, U2).
- **V5:** the user document `wall` is checked when read; one of another shape is dropped, not repaired, since it is the user's own view state.
- **V6:** no channel messages in M12: every window reads the list itself, so a window works after the main page has gone (ADR-0072 point 1).
- **V7: the small choices** the ADR leaves open: the wall opens at 1280 × 720 the first time; Teams' strip is at the right in a wide window and at the bottom in a tall one; the focus is the first checked video until the user picks one; a layout that no longer fits falls back to "Auto"; the user document is written about 1 s after the last change; a Pop out from the floating window closes it on `'opened'` or `'focused'`, as function 34's pop-out moved the video; `Retry-After` is capped at 60 s.

## 16. M12: a vehicle's video link (ADR-0058 point 2, amended; D11)

M12's plan point 14 (the owner's AUH A, 2026-12-12; ADR-0058 point 2 amended the same day). A `mavlink` vehicle's camera gets its output link without an admin making one. **No SDK or data model change:** a declared channel kind (SDK 1.9.0) and output links as section 10 has them. `sdkVersion` stays `^1.14.0` (section 14). PCA-fmv's F5; `mavlink`'s side is its brief's section 10 (PCA-mavlink's M2).

### 16.1 Functions

62. **The channel kind `fmv.vehicle-video`,** declared in the manifest's `channelKinds`:
    ```json
    { "name": "vehicle-video", "title": "Vehicle video",
      "description": "A vehicle whose camera's video a controller shows on this machine: fmv runs an output link to 127.0.0.1 at the port while it is announced at least every 10 s. on false withdraws it. The item's id is the vehicle's settings id, its label the vehicle's label.",
      "payload": { "type": "object", "additionalProperties": false,
        "required": ["source", "name", "port", "on"],
        "properties": {
          "source": { "type": "string", "pattern": "^[a-z][a-z0-9]*(-[a-z0-9]+)*$", "maxLength": 64 },
          "name": { "type": "string", "minLength": 1, "maxLength": 128 },
          "port": { "type": "integer", "minimum": 1024, "maximum": 65535 },
          "on": { "type": "boolean" } } } }
    ```
    - **The item** (`DeclaredItem`): its **`id` is the vehicle's settings id** (a `mavlink` vehicle's stable item id, a UUID), so ECore's channel inbox keeps the newest item per vehicle; its **`label` is the vehicle's security label**; the payload **`source`**, the sending plugin's id (e.g. `mavlink`; a delivered item does not name its sender, and plugins are trusted, ADR-0003), the vehicle's name, the port, and **`on`**: `true` announces, `false` withdraws (a declared kind has no removal of its own, L1). ECore checks the schema and the size at `send`.
    - **The port** comes only from the item, 1024 to 65535 by the schema; **the host is never in it** (ADR-0030 point 2).
63. **The channel that takes it:** `fmv` offers one channel at its start, `ChannelSpec.of("vehicle-video", "Vehicle video", "fmv-vehicle-video").declaredKinds(Set.of("fmv.vehicle-video")).kinds(Set.of())`, with the worker that keeps the output links as its target. It belongs to no output link and sends nothing out of emcc, so it has no release limit (ADR-0058 point 2 amended; ADR-0037 point 8 does not apply). It takes no other kind, so no other plugin's sender lists it for objects or sensor reports.
64. **A vehicle link** (an output link `fmv` makes itself, in memory only):
    - **made** on the first item with `on` true for a vehicle id; **kept** while items with `on` true come; **its port follows** the newest item (a changed port restarts the link's task, as an admin's change of port does);
    - **stopped** by an item with `on` false, or **30 s after the last item** for that id (e.g. `mavlink` stopped), checked once a second with an ECore timer;
    - **what it is:** an admin's `udp` link with a port and no address, with that link's defaults (section 10.2; section 11's presets at their defaults): it sends to **127.0.0.1** at the port, never elsewhere (ADR-0058 point 2; section 11 function 30's loopback). **Its release limit** is the server's default label's classification, as a new link's (ADR-0037 point 8): a camera whose track's label is above it is not sent and is counted (`above release limit`);
    - **its name** in the status and the Monitor: `<vehicle name> (vehicle)`; **its link name** for the pose channel: `vehicle-<vehicle id>` (lowercase, so the channel keeps its name across restarts while the vehicle keeps its id; 44 characters);
    - **its pose channel:** offered as an admin's link's is (section 10.1 point 5), so a `uav-simulation` camera chosen as Controlled on the vehicle, with this link as its output, sends its poses here. **That camera is still set by hand** (AUH A);
    - **not in the settings:** not in `fmv`'s settings, their export or an upgrade; after a restart it is made again from the next item (within 10 s);
    - **renders within the limit** of cameras rendering at once (section 10.3 point 9), as an admin's links do.
65. **Refused**, with the reason in the plugin's status (the item is kept, and the link made as soon as the reason goes):
    - **a port in use on loopback:** a port that an **enabled admin's `udp` link** sends to on this machine (a port with no address, or the address `127.0.0.1` or `localhost`), or that **another vehicle link** sends to: `<vehicle name> (vehicle): port <port> in use by <the other link's name>`. The first link keeps it;
    - **beyond the limit** of **8 vehicle links** (L2): `<vehicle name> (vehicle): more than 8 vehicle links`; the links are taken in the order their first items came;
    - an item whose label `fmv` cannot read is refused by ECore at `send` (the schema and the label are checked there).
66. **Status, Monitor and panel:**
    - **the plugin's status:** each vehicle link's state after the admin's links, as `<vehicle name> (vehicle): <state>` with section 10.7 point 22's states and `refused (<reason>)`; faults first, as there;
    - **the Monitor:** each vehicle link's compute task has section 10.7 point 23's details, with ` to 127.0.0.1:<port>` and `announced by <source>` (the item's `source`, L3);
    - **the FMV panel:** below its streams, a group **"Vehicle video"** while there is a vehicle link, one row per link: the vehicle's name, `127.0.0.1:<port>`, the state chip (Rendering, Waiting for a pose, Refused, Stopped) and the plugin that announced it; read from a new **`GET /vehicle-links`** (a login only, as `GET /streams`), every 2 s while the panel is shown.
67. **What does not change:** admin's output links (section 10), the input links and the panel's streams; ADR-0030 point 2 (no host from a message: the destination is fixed at loopback); ADR-0036 point 7 (no host declared beyond the links); no new permission.

### 16.2 Acceptance criteria (vehicle links)

With the test kit (`FakeChannels`' `deliver(id, declaredItem)`, `FakeConnections`, `advance`), except 107.

101. **The kind:** the manifest validates (data model 1.14.0) with `channelKinds` `vehicle-video` and its payload schema; `PayloadCheck` passes `{ "source": "mavlink", "name": "Hawk 1", "port": 5600, "on": true }` and refuses port 80, port 70000, a missing `on` or `source` and an extra `host`.
102. **Made and kept:** an item with `on` true for a vehicle id makes one vehicle link to 127.0.0.1:5600 (the connection task's destination), named `Hawk 1 (vehicle)`, with the pose channel `vehicle-<id>`; items every 5 s keep it; a new port in an item moves it.
103. **Stopped:** an item with `on` false stops the link and withdraws its pose channel; with no item for 30 s (`advance`) the link stops; 29 s keeps it.
104. **Refused:** an enabled admin's `udp` link with port 5600 and no address makes a vehicle item with port 5600 refused with `port 5600 in use by <the link's name>`; disabling the admin's link makes the vehicle link at once. A second vehicle on the same port is refused; a ninth vehicle is refused with `more than 8 vehicle links`.
105. **Release limit:** a camera whose track's label is above the server's default classification is not sent on a vehicle link and is counted.
106. **Not stored:** after the plugin is restarted (a fresh `FakePluginContext` with the same settings), there is no vehicle link until the next item; the settings never hold one; `GET /vehicle-links` lists the links with name, port, state and announcer, and a user with a login only may read it.
107. **Live** (PCA-fmv's browser check with `mavlink` and QGroundControl, recorded in the handover; the ITA's T8 covers it): a vehicle with its camera on and `videoUri` `5600` gets a vehicle link; with `uav-simulation`'s camera Controlled on the vehicle and the vehicle link as its output, QGroundControl shows the video; the camera off stops the link within a second; `mavlink` stopped stops it within 30 s.

### Assumptions L1 to L4 (the PDA's, for the owner's approval)

- **L1:** a withdrawal is an item with `on` false, since a declared kind has no removal item and the inbox keeps the newest item per id, so a withdrawal replaces a pending announcement.
- **L2:** at most 8 vehicle links (ADR-0058 point 2 amended leaves "`fmv`'s limit for vehicle links" to this brief): `mavlink` allows 8 vehicles per link, and each vehicle link may render a camera (about 1.5 cores, ADR-0058 point 3); the limit of cameras rendering at once still applies on top.
- **L3:** the item names its sender in `source`, since a delivered `DeclaredItem` carries no sender (SDK 1.9.0) and ADR-0058 point 2 asks the status and the Monitor to name "the plugin that announced it"; plugins are trusted (ADR-0003), and `source` is only shown, never used to decide anything.
- **L4: the small choices** the ADR leaves open: the panel reads a new **`GET /vehicle-links`** (a login only, as `GET /streams`; no host or user in it), every 2 s while shown; a vehicle link's display name is `<vehicle name> (vehicle)` and its link name `vehicle-<vehicle id>`; the 30 s silence is checked by a 1 s ECore timer.
