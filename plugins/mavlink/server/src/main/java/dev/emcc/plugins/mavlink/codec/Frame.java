package dev.emcc.plugins.mavlink.codec;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * One MAVLink 2 frame, decoded. Lives only in the link's task, which checks its signature and passes
 * the message on; it holds bytes, so it never travels to a worker.
 *
 * @param sequence the sender's sequence number, 0 to 255
 * @param system the sender's system id
 * @param component the sender's component id
 * @param message the payload
 * @param signature the frame's signature, or {@code null} when it was not signed
 */
public record Frame(int sequence, int system, int component, MavMessage message, @Nullable Signature signature) {

  /**
   * MAVLink 2's signature block.
   *
   * @param linkId the signer's link id
   * @param timestamp 10 µs units since 2015-01-01 00:00:00 UTC, 48 bits
   * @param signature the first 6 bytes of the keyed SHA-256
   * @param signedPart the frame from its start marker through its CRC, then the link id and the
   *     timestamp: what the signature covers after the key
   */
  public record Signature(int linkId, long timestamp, byte[] signature, byte[] signedPart) {
    public Signature {
      signature = signature.clone();
      signedPart = signedPart.clone();
    }

    @Override
    public byte[] signature() {
      return signature.clone();
    }

    @Override
    public byte[] signedPart() {
      return signedPart.clone();
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof Signature s && s.linkId == linkId && s.timestamp == timestamp && Arrays.equals(s.signature, signature)
          && Arrays.equals(s.signedPart, signedPart);
    }

    @Override
    public int hashCode() {
      return Long.hashCode(timestamp) * 31 + Arrays.hashCode(signature);
    }

    @Override
    public String toString() {
      return "Signature[link " + linkId + ", timestamp " + timestamp + "]";
    }
  }
}
