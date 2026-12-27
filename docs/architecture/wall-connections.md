# More than four videos on the wall: a proposal for M13

- **Status:** proposal (ACA, 2026-12-12), for M13's plan. Nothing is decided.
- **Asked by:** the owner, AUI B (2026-12-12, through the MCA): cap the wall in M12, and propose how to lift the cap later.
- **Reads:** ADR-0072 point 7 (as amended), ADR-0057 (the stream channel, an endless `GET`), ADR-0061 (HTTPS), PCA-fmv's measurement F4 (`plugins/fmv/README.md`, "Decoding several streams at once").

## 1. The problem

- **The browser's six connections:** emcc serves HTTP/1.1. A browser keeps at most six connections to one host and port, shared by all its windows and tabs. Each live video is an endless `GET` (ADR-0057), so it holds one connection for as long as it plays.
- **What F4 saw:** with 9 or 16 players on one address, the 7th and later never started, and in Chrome and Edge the page's own requests waited behind them.
- **M12's cap** (ADR-0072 point 7, amended): `wallMaxVideos` is 4 by default and at most 4 (owner AWS B, 2026-12-20; it was 5), so that a full wall and a pop-out leave the main window one connection.
- **The live picture's WebSocket** is taken not to count against the six: browsers keep a separate limit for WebSockets. F4 saw the videos and the page's ordinary requests compete.
- **What the browser can decode** is not the limit: 9 videos played in Chrome, Edge and Firefox on the reference PC, spread over four loopback addresses to get past the six. At 16, Chrome and Edge dropped about 11 % of the frames: mpegts.js repackages every stream on the page's one thread. A lifted cap should stop at 9, the largest count measured to play.

## 2. Ways

| | A. HTTP/2 when emcc serves HTTPS (recommended) | B. One connection for a window's videos | C. A WebSocket for each video |
|---|---|---|---|
| **How** | The HTTPS connector also speaks HTTP/2. All of a browser's requests to emcc share one connection, with up to 100 streams on it (Tomcat's default) | ECore serves one endless `GET` per window that carries all of its videos, each in frames of its own; the web part splits them and feeds each player | Each video comes over its own WebSocket, which browsers count apart from the six |
| **Works without HTTPS** | No: browsers speak HTTP/2 only over TLS. The cap stays 4 on plain HTTP (loopback, a test) | Yes | Yes |
| **Behind a reverse proxy** | Yes, if the proxy speaks HTTP/2 to the browser, even when it speaks HTTP/1.1 to emcc | Yes | Yes, if the proxy passes WebSockets |
| **Contract** | None. The wall reads the protocol the page was loaded over (`nextHopProtocol` in the browser's navigation timing) | The web SDK's stream call changes: a PDA CR | The web SDK's stream call changes: a PDA CR. A second protocol beside the endless `GET`, which ADR-0057 chose against |
| **Risks** | HTTP/2's own attacks (e.g. rapid reset) in Tomcat's version; streaming responses under HTTP/2's flow control | One slow video can hold up the others on the same connection, unless ECore drops each stream to its next keyframe on its own, as it does for a single viewer | The browsers' WebSocket limits are larger but differ; a spike confirms them |
| **Effort** | **CDA 1.5 days**; PDA 0.25 (the `fmv` brief), PCA-fmv 0.5, ITA 0.5, SRA 0.25, UDA 0.25: **about 3.25** | **CDA 3 days**; PDA 1 (CR and SDK), PCA-fmv 1.5, ITA 0.5, SRA 0.5, UDA 0.25: **about 6.75** | **CDA 2.5 days**; PDA 1, PCA-fmv 1, ITA 0.5, SRA 0.5, UDA 0.25, and a spike: **about 6** |

**Not proposed:**
- **Several host names for one emcc,** as F4's measurement did on 127.0.0.1 to 127.0.0.4: a login cookie and a certificate for each name, and a real wall has one address.
- **The server mixing the wall into one video:** an ffmpeg and about a core for each wall, and no pop-out of a single video.

## 3. The recommendation: A in M13

- **Why:** the smallest change, no contract change, and HTTPS is what emcc should use anywhere but on the server's own computer (ADR-0061). It also frees the main window's requests from waiting behind the videos.
- **The CDA's 1.5 days:**
  - HTTP/2 on the HTTPS connector, with Tomcat's limits for streams and headers set;
  - the stream endpoint checked under HTTP/2: no buffering of the endless response, a viewer that leaves closes its stream only, and the 503 with `Retry-After` still works;
  - the live picture's WebSocket stays on its own HTTP/1.1 connection, which the browser opens beside it (Tomcat is not known to carry WebSockets over HTTP/2; the CDA checks the bundled version);
  - a test with Java's own HTTP client over HTTP/2 that plays 8 streams on one connection.
- **The others:**
  - **The top of 9 rests on the ITA's test below:** 9 streams on one HTTP/2 connection have not been measured.
  - **PCA-fmv:** the setting's top goes back to 9. The wall plays up to `wallMaxVideos` when the page came over HTTP/2, and at most 4 otherwise, and says why;
  - **SRA:** Tomcat's version against HTTP/2's known attacks, and the limits;
  - **ITA:** a wall of 9 and a pop-out over HTTPS, with the main window still answering; a wall over plain HTTP capped at 4;
  - **UDA:** the Administrators Manual: more than four videos need HTTPS, or a reverse proxy that speaks HTTP/2.
- **B later, if needed:** only if walls of more than four are needed without HTTPS.

## 4. For the owner, at M13's planning

1. A, B or C (A recommended).
2. With A: the wall's top over HTTP/2 is 9, the largest count measured to play. A PC with a GPU decoder may do more, but none has been measured.
