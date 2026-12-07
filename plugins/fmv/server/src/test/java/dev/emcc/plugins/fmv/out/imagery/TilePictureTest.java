package dev.emcc.plugins.fmv.out.imagery;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** A tile of one colour (M10's F3, "no imagery for the area"; brief section 11 function 33). */
class TilePictureTest {

  static byte[] picture(String format, int type, Consumer<java.awt.Graphics2D> draw) throws Exception {
    BufferedImage im = new BufferedImage(256, 256, type);
    var g = im.createGraphics();
    draw.accept(g);
    g.dispose();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(im, format, out);
    return out.toByteArray();
  }

  static TilePicture decode(byte[] file) throws Exception {
    return TilePicture.decode(file, 256, 256);
  }

  @Test
  void blankTilesAreOneColour() throws Exception {
    assertThat(decode(picture("jpeg", BufferedImage.TYPE_INT_RGB, g -> {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, 256, 256);
    })).oneColour()).isTrue();
    assertThat(decode(picture("png", BufferedImage.TYPE_INT_ARGB, g -> { })).oneColour()).isTrue(); // transparent
    assertThat(decode(picture("png", BufferedImage.TYPE_INT_RGB, g -> {
      g.setColor(new Color(170, 211, 223)); // the sea of a map server
      g.fillRect(0, 0, 256, 256);
    })).oneColour()).isTrue();
  }

  @Test
  void tilesWithImageryAreNot() throws Exception {
    assertThat(decode(picture("png", BufferedImage.TYPE_INT_RGB, g -> {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, 256, 256);
      g.setColor(Color.BLACK);
      g.drawLine(0, 128, 255, 128); // one road
    })).oneColour()).isFalse();
    assertThat(decode(picture("png", BufferedImage.TYPE_INT_RGB, g -> {
      g.setColor(new Color(100, 100, 100));
      g.fillRect(0, 0, 256, 256);
      g.setColor(new Color(255, 64, 0)); // the grey's luma (0.2126 × 255 + 0.7152 × 64 = 100): only the chroma differs
      g.fillRect(0, 0, 40, 40);
    })).oneColour()).isFalse();
  }
}
