package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M9 C5: reading a converter's listings (as ffmpeg 9.0.2 prints them). */
class ConverterCheckTest {

  static final String ENCODERS = """
      Encoders:
       V..... = Video
       ------
       V....D h264_mf              H264 via MediaFoundation (codec h264)
      """;
  static final String FORMATS = """
      Formats:
       D.. = Demuxing supported
       .E. = Muxing supported
       ---
        E  adts            ADTS AAC (Advanced Audio Coding)
       DE  mpegts          MPEG-TS (MPEG-2 Transport Stream)
      """;

  @Test
  void findsANameInTheSecondColumnAfterTheRule() {
    assertThat(ConverterCheck.listed(ENCODERS, "h264_mf", null)).isTrue();
    assertThat(ConverterCheck.listed(ENCODERS, "h264", null)).as("a word of a description").isFalse();
    assertThat(ConverterCheck.listed(" V....D h264_mf  x", "h264_mf", null)).as("before the rule: the legend").isFalse();
    assertThat(ConverterCheck.listed(FORMATS, "mpegts", 'D')).isTrue();
    assertThat(ConverterCheck.listed(FORMATS, "mpegts", 'E')).isTrue();
    assertThat(ConverterCheck.listed(FORMATS, "adts", 'D')).isFalse();
  }

  /** SDK 1.9.0 (the MCA's B4): an encoder's parts apart from a conversion's, so an M8 converter still converts MPEG-2. */
  @Test
  void anEncodersPartsAreCheckedApartFromAConversions() {
    Path ffmpeg = Path.of("ffmpeg.exe");
    ConverterCheck.Runner m8 = c -> switch (c.getLast()) {
      case "-version" -> "ffmpeg version 9.0.2";
      case "-encoders" -> ENCODERS;
      case "-decoders" -> " ------\n V.S.BD mpeg2video  MPEG-2 video";
      case "-formats" -> FORMATS;
      default -> "Bitstream filters:\nh264_mp4toannexb\n";
    };
    ConverterCheck.Result old = ConverterCheck.check(ffmpeg, m8);
    assertThat(old.problem()).isNull();
    assertThat(old.encoderProblem()).isEqualTo("the converter " + ffmpeg.toAbsolutePath() + " has no the rawvideo decoder, no the "
        + "rawvideo demuxer, no the h264 muxer, no the h264_metadata bitstream filter");

    ConverterCheck.Runner b4 = c -> switch (c.getLast()) {
      case "-version" -> "ffmpeg version 9.0.2";
      case "-encoders" -> ENCODERS;
      case "-decoders" -> " ------\n V.S.BD mpeg2video  MPEG-2 video\n V..... rawvideo  raw video";
      case "-formats" -> FORMATS + "  E  h264            raw H.264 video\n D   rawvideo        raw video\n";
      default -> "Bitstream filters:\naac_adtstoasc\nh264_metadata\n";
    };
    ConverterCheck.Result full = ConverterCheck.check(ffmpeg, b4);
    assertThat(List.of(String.valueOf(full.problem()), String.valueOf(full.encoderProblem()))).containsExactly("null", "null");
    assertThat(ConverterCheck.named("Bitstream filters:\nh264_metadata", "Bitstream filters:")).as("not the heading").isFalse();
  }

  @Test
  void aProgramThatDoesNotAnswerOrIsNoFfmpegIsAProblem() {
    Path ffmpeg = Path.of("ffmpeg.exe");
    assertThat(ConverterCheck.check(ffmpeg, c -> {
      throw new IOException("no answer within 10 s");
    }).problem()).contains("did not answer").contains("no answer within 10 s");
    assertThat(ConverterCheck.check(ffmpeg, c -> "Usage: something else").problem()).contains("not ffmpeg");
  }

  /** A converter with every part and these encoders, as ffmpeg 9.0.3 lists them. */
  private static ConverterCheck.Runner with(String... encoders) {
    StringBuilder listing = new StringBuilder("Encoders:\n ------\n");
    for (String e : encoders) {
      listing.append(" V....D ").append(e).append("  an encoder\n");
    }
    return c -> switch (c.getLast()) {
      case "-version" -> "ffmpeg version 9.0.3";
      case "-encoders" -> listing.toString();
      case "-decoders" -> " ------\n V.S.BD mpeg2video  MPEG-2 video\n V..... rawvideo  raw video";
      case "-formats" -> FORMATS + "  E  h264            raw H.264 video\n D   rawvideo        raw video\n";
      default -> "Bitstream filters:\nh264_metadata\n";
    };
  }

  @Test
  void theH264EncoderIsTheFirstOfH264MfOpenH264AndX264ThatTheConverterHas() {
    Path ffmpeg = Path.of("ffmpeg");
    assertThat(ConverterCheck.check(ffmpeg, with("libx264", "libopenh264", "h264_mf")).encoder()).isEqualTo(ConverterCheck.Encoder.H264_MF);
    ConverterCheck.Result linux = ConverterCheck.check(ffmpeg, with("libx264", "libopenh264"));
    assertThat(linux.encoder()).isEqualTo(ConverterCheck.Encoder.LIBOPENH264);
    assertThat(linux.problem()).isNull();
    assertThat(linux.credit()).as("CR-0066 point 4c").isEqualTo("OpenH264 Video Codec provided by Cisco Systems, Inc.");
    ConverterCheck.Result own = ConverterCheck.check(ffmpeg, with("libx264"));
    assertThat(own.encoder()).isEqualTo(ConverterCheck.Encoder.LIBX264);
    assertThat(own.credit()).isNull();

    ConverterCheck.Result off = ConverterCheck.check(ffmpeg, false, with("libx264", "libopenh264"));
    assertThat(off.encoder()).as("the setting off: Cisco's library not used").isEqualTo(ConverterCheck.Encoder.LIBX264);
    ConverterCheck.Result none = ConverterCheck.check(ffmpeg, false, with("libopenh264", "mpeg4"));
    assertThat(none.encoder()).isNull();
    assertThat(none.problem()).contains("has no H.264 encoder (h264_mf, libopenh264, which emc2.conversions.openh264=false turns off, or libx264)");
    assertThat(none.encoderProblem()).isEqualTo(none.problem());
  }

  /** The Linux release's BUILD.txt, as the MCA's B3 writes it. */
  private static void buildTxt(Path folder, String sha256) throws IOException {
    Files.writeString(folder.resolve("BUILD.txt"), String.join("\n",
        "ffmpeg 9.0.3, built for emcc on Linux (CR-0045, CR-0066): unmodified source ffmpeg-9.0.3.tar.xz.",
        "",
        "H.264 encoder: ffmpeg's libopenh264 wrapper, built against OpenH264 2.7.0's API headers (BSD-2-Clause).",
        "It needs Cisco's OpenH264 binary, which emcc does not ship. ffmpeg loads it from its own folder as:",
        "  libopenh264.so.8",
        "Cisco's file: https://ciscobinary.openh264.org/libopenh264-2.7.0-linux64.8.so.bz2",
        "SHA-256 of the unpacked library (Cisco's published value): " + sha256,
        "Install it with ../../install-openh264.sh. OpenH264 Video Codec provided by Cisco Systems, Inc.",
        ""), StandardCharsets.UTF_8);
  }

  @Test
  void theReleasesConverterRunsOnlyWithCiscosLibraryAsBuildTxtNamesItAndTheSettingOn(@TempDir Path folder) throws IOException {
    Path ffmpeg = folder.resolve("ffmpeg");
    Files.writeString(ffmpeg, "a converter");
    Path library = folder.resolve("libopenh264.so.8");
    Files.writeString(library, "Cisco's library");
    List<String> ran = new ArrayList<>();
    ConverterCheck.Runner runner = c -> {
      ran.add(c.getLast());
      return with("libopenh264").run(c);
    };
    buildTxt(folder, ConverterCheck.sha256(library).toUpperCase(java.util.Locale.ROOT)); // either case

    ConverterCheck.Result ok = ConverterCheck.check(ffmpeg, true, runner);
    assertThat(ok.problem()).isNull();
    assertThat(ok.encoder()).isEqualTo(ConverterCheck.Encoder.LIBOPENH264);
    assertThat(ran).contains("-version");

    ran.clear();
    ConverterCheck.Result off = ConverterCheck.check(ffmpeg, false, runner);
    assertThat(off.problem()).isEqualTo("Cisco's OpenH264 is turned off (emc2.conversions.openh264=false), and the converter needs it");
    assertThat(off.encoderProblem()).isEqualTo(off.problem());
    assertThat(ran).as("not run at all").isEmpty();

    Files.writeString(library, "another library");
    ConverterCheck.Result wrong = ConverterCheck.check(ffmpeg, true, runner);
    assertThat(wrong.problem()).isEqualTo("Cisco's OpenH264 library " + library.toAbsolutePath()
        + " is not the one BUILD.txt names (its SHA-256 differs): install it again with install-openh264.sh");
    assertThat(ran).as("never loads another library").isEmpty();

    Files.delete(library);
    ConverterCheck.Result missing = ConverterCheck.check(ffmpeg, true, runner);
    assertThat(missing.problem()).startsWith("Cisco's OpenH264 library " + library.toAbsolutePath() + " is not installed: "
        + "run install-openh264.sh in emcc's folder, then restart emcc");
    assertThat(missing.encoder()).isNull();
    assertThat(ran).isEmpty();
  }

  @Test
  void aBuildTxtThatNamesNoLibraryIsAnOwnConverterNotCheckedByHash(@TempDir Path folder) throws IOException {
    Path ffmpeg = folder.resolve("ffmpeg.exe");
    Files.writeString(folder.resolve("BUILD.txt"), "ffmpeg 9.0.3, built for emcc on Windows: h264_mf.\n");
    assertThat(ConverterCheck.library(ffmpeg)).as("the Windows release's").isNull();
    assertThat(ConverterCheck.check(ffmpeg, true, with("h264_mf")).problem()).isNull();
    assertThat(ConverterCheck.library(folder.resolve("other").resolve("ffmpeg"))).as("no BUILD.txt").isNull();
  }

  @Test
  void aConverterWhoseLibraryTheSystemCannotLoadCannotStart() {
    // Linux's loader answers before ffmpeg runs: exit 127 and this line on stderr (the MCA's B3, without Cisco's library)
    String loader = "./ffmpeg: error while loading shared libraries: libopenh264.so.8: cannot open shared object file: "
        + "No such file or directory";
    ConverterCheck.Result r = ConverterCheck.check(Path.of("ffmpeg"), c -> loader + "\n");
    assertThat(r.problem()).isEqualTo("the converter " + Path.of("ffmpeg").toAbsolutePath() + " cannot start: " + loader);
    assertThat(r.encoderProblem()).isEqualTo(r.problem());
  }
}
