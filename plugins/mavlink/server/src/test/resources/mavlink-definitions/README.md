# MAVLink message definitions (test data)

`minimal.xml`, `standard.xml` and `common.xml` from https://github.com/mavlink/mavlink, folder `message_definitions/v1.0/`, commit `3c74ee39f7312995fab26d5ecbf9152c200788dc` (2026-12-07), unchanged. Downloaded with the owner's approval in PCA-mavlink's session, 2026-12-07.

`MessageDefTest` checks the plugin's hand-written codec (`codec/Messages.java`) against them: every field, its order, type, array length and extension mark, and `CRC_EXTRA`. They are test resources only and are not in the plugin's jar.

**Licence:** MIT. mavlink.io (the project's guide, section "License", read 2026-12-07) says the message definition XML files are made available under the MIT licence. The generator in the same repository is LGPL-3.0 and is not used (ADR-0069 point 6). The MIT text, as the repository's `COPYING` gives it for MAVLink's generated software:

> Permission is hereby granted, free of charge, to any person obtaining a copy of the generated software (the "Generated Software"), to deal in the Generated Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Generated Software, and to permit persons to whom the Generated Software is furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Generated Software.
>
> THE GENERATED SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE GENERATED SOFTWARE OR THE USE OR OTHER DEALINGS IN THE GENERATED SOFTWARE.

The shipped plugin carries the codec written from them, so the notice belongs in the third-party notices (ADR-0069 point 6; the MCA's, B1).
