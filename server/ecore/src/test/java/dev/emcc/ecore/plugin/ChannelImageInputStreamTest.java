package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stream ECore gives the GeoTIFF reader (SDK 1.10.0, CR-0056 part 3): its buffer at its edges, read alone. */
class ChannelImageInputStreamTest {

  @TempDir Path temp;

  /** 20 000 bytes, each its position modulo 251, so a wrong offset shows. */
  private ChannelImageInputStream stream() throws IOException {
    byte[] data = new byte[20_000];
    for (int i = 0; i < data.length; i++) {
      data[i] = (byte) (i % 251);
    }
    Path file = Files.write(temp.resolve("data.bin"), data);
    return new ChannelImageInputStream(Files.newByteChannel(file, StandardOpenOption.READ));
  }

  private static int at(long position) {
    return (int) (position % 251);
  }

  @Test
  void readsSingleBytesAcrossTheBufferAndSeeksBackIntoIt() throws IOException {
    try (var in = stream()) {
      assertThat(in.length()).isEqualTo(20_000);
      in.seek(8190);
      assertThat(new int[] {in.read(), in.read(), in.read(), in.read()}).as("across the 8 KiB edge")
          .containsExactly(at(8190), at(8191), at(8192), at(8193));
      in.seek(8191);
      assertThat(in.read()).as("back into the buffer").isEqualTo(at(8191));
      in.seek(3);
      assertThat(in.readUnsignedShort()).as("big-endian by default").isEqualTo(at(3) << 8 | at(4));
    }
  }

  @Test
  void readsAnArrayFromTheBufferAndALargeOneStraightThenNothingAtTheEnd() throws IOException {
    try (var in = stream()) {
      byte[] small = new byte[10];
      assertThat(in.read(small, 0, 0)).as("len 0").isZero();
      in.seek(100);
      assertThat(in.read(small, 2, 8)).isEqualTo(8);
      assertThat(small[2]).isEqualTo((byte) at(100));
      assertThat(small[9]).isEqualTo((byte) at(107));

      byte[] large = new byte[9000];
      in.seek(10_000);
      in.readFully(large);
      assertThat(large[0]).isEqualTo((byte) at(10_000));
      assertThat(large[8999]).isEqualTo((byte) at(18_999));
      in.seek(18_999);
      assertThat(in.read()).as("after a straight read, the buffer is filled anew").isEqualTo(at(18_999));

      in.seek(19_998);
      assertThat(in.read(small, 0, 10)).as("the last two bytes").isEqualTo(2);
      assertThat(in.read(small, 0, 10)).isEqualTo(-1);
      assertThat(in.read()).isEqualTo(-1);
      assertThat(Arrays.copyOf(small, 2)).containsExactly((byte) at(19_998), (byte) at(19_999));
    }
  }

  @Test
  void closingClosesTheChannelAlsoWhenClosedBefore() throws IOException {
    Path file = Files.write(temp.resolve("x.bin"), new byte[] {1});
    SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ);
    var in = new ChannelImageInputStream(channel);
    in.close();
    assertThat(channel.isOpen()).isFalse();
  }
}
