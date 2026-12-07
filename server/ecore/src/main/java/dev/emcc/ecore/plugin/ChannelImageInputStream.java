package dev.emcc.ecore.plugin;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.util.Objects;
import javax.imageio.stream.ImageInputStreamImpl;

/**
 * SDK 1.10.0 (CR-0056 part 3; owner, in the CDA's session): the {@link javax.imageio.stream.ImageInputStream} ECore
 * gives the SDK's {@code GeoTiffReader}, over a file channel that {@link PluginLocalFolders} opened on the resolved real
 * path without following links, as its {@code read} does. Like a {@code FileImageInputStream} it makes no cache file
 * and sets no global ImageIO flag; unlike one, an interrupt from the call's timeout stops a read that hangs (the
 * channel closes with {@code ClosedByInterruptException}). Reads go through one small buffer, so the reader's many
 * short reads of tags cost no system call each. Used by one folder thread at a time; it closes the channel.
 */
final class ChannelImageInputStream extends ImageInputStreamImpl {

  private static final int BUFFER = 8192;

  private final SeekableByteChannel channel;
  private final ByteBuffer buffer = ByteBuffer.allocate(BUFFER).limit(0);
  /** The file position of the buffer's first byte; -1 while it holds none. */
  private long bufferAt = -1;

  ChannelImageInputStream(SeekableByteChannel channel) {
    this.channel = Objects.requireNonNull(channel, "channel");
  }

  /** How many buffered bytes follow {@code streamPos}. */
  private int buffered() {
    if (bufferAt < 0 || streamPos < bufferAt || streamPos >= bufferAt + buffer.limit()) {
      return 0;
    }
    return (int) (bufferAt + buffer.limit() - streamPos);
  }

  /** Fills the buffer from {@code streamPos}; false at the file's end. */
  private boolean fill() throws IOException {
    buffer.clear();
    channel.position(streamPos);
    int n;
    do {
      n = channel.read(buffer);
    } while (n == 0);
    buffer.flip();
    if (n < 0) {
      bufferAt = -1;
      return false;
    }
    bufferAt = streamPos;
    return true;
  }

  @Override
  public int read() throws IOException {
    checkClosed();
    bitOffset = 0;
    if (buffered() == 0 && !fill()) {
      return -1;
    }
    int value = buffer.get((int) (streamPos - bufferAt)) & 0xff;
    streamPos++;
    return value;
  }

  @Override
  public int read(byte[] b, int off, int len) throws IOException {
    checkClosed();
    Objects.checkFromIndexSize(off, len, b.length);
    bitOffset = 0;
    if (len == 0) {
      return 0;
    }
    if (buffered() == 0) {
      if (len >= BUFFER) { // a strip or a tile: straight into the caller's array
        channel.position(streamPos);
        int n = channel.read(ByteBuffer.wrap(b, off, len));
        if (n > 0) {
          streamPos += n;
        }
        return n;
      }
      if (!fill()) {
        return -1;
      }
    }
    int n = Math.min(buffered(), len);
    buffer.get((int) (streamPos - bufferAt), b, off, n);
    streamPos += n;
    return n;
  }

  @Override
  public long length() {
    try {
      return channel.size();
    } catch (IOException e) {
      return -1;
    }
  }

  @Override
  public void close() throws IOException {
    try {
      super.close();
    } finally {
      channel.close(); // also when the stream was closed before
    }
  }
}
