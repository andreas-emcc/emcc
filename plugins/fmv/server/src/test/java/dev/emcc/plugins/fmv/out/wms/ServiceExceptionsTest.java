package dev.emcc.plugins.fmv.out.wms;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Bytes;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Reading a WMS service exception (brief section 11 function 33, criterion 50), without DTDs or external entities (S1's check). */
class ServiceExceptionsTest {

  @Test
  void aWms130ReportGivesItsCodeAndItsTextCleaned() {
    String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ServiceExceptionReport version=\"1.3.0\" xmlns=\"http://www.opengis.net/ogc\">\n"
        + "  <ServiceException code=\"LayerNotDefined\" locator=\"layers\">\n    Could not find\tlayer ortho\n  </ServiceException>\n</ServiceExceptionReport>";
    assertThat(ServiceExceptions.read(Bytes.utf8(xml))).isEqualTo(new ServiceExceptions.Read.Report("LayerNotDefined", "Could not find layer ortho"));
  }

  @Test
  void aWms111ReportWithoutANamespaceOrACodeIsReadToo() {
    String xml = "<ServiceExceptionReport version=\"1.1.1\"><ServiceException>Something went wrong</ServiceException></ServiceExceptionReport>";
    assertThat(ServiceExceptions.read(Bytes.utf8(xml))).isEqualTo(new ServiceExceptions.Read.Report(null, "Something went wrong"));
  }

  @Test
  void theTextIsCutTo200Characters() {
    String xml = "<ServiceExceptionReport><ServiceException code=\"X\">" + "y".repeat(500) + "</ServiceException></ServiceExceptionReport>";
    ServiceExceptions.Read.Report r = (ServiceExceptions.Read.Report) ServiceExceptions.read(Bytes.utf8(xml));
    assertThat(r.text()).hasSize(ServiceExceptions.MAX_TEXT).endsWith("…");
  }

  @Test
  void criterion50ADtdOrAnExternalEntityIsRefusedAndNothingIsResolved() {
    String external = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"http://evil.example/x\">]>"
        + "<ServiceExceptionReport><ServiceException>&x;</ServiceException></ServiceExceptionReport>";
    assertThat(ServiceExceptions.read(Bytes.utf8(external))).isInstanceOf(ServiceExceptions.Read.Refused.class);
    String file = "<?xml version=\"1.0\"?><!DOCTYPE r SYSTEM \"file:///etc/passwd\"><ServiceExceptionReport/>";
    assertThat(ServiceExceptions.read(Bytes.utf8(file))).isInstanceOf(ServiceExceptions.Read.Refused.class);
    // the same in UTF-16, which a text search for "<!DOCTYPE" does not see: the parser refuses it
    assertThat(ServiceExceptions.read(Bytes.of(external.replace("<?xml version=\"1.0\"?>", "").getBytes(StandardCharsets.UTF_16))))
        .isInstanceOf(ServiceExceptions.Read.Refused.class);
  }

  @Test
  void anythingElseIsNoReport() {
    assertThat(ServiceExceptions.read(Bytes.utf8("<html><body>Not found</body></html>"))).isInstanceOf(ServiceExceptions.Read.Other.class);
    assertThat(ServiceExceptions.read(Bytes.utf8("not xml at all"))).isInstanceOf(ServiceExceptions.Read.Other.class);
    assertThat(ServiceExceptions.read(Bytes.of(new byte[ServiceExceptions.MAX_BYTES + 1]))).isInstanceOf(ServiceExceptions.Read.Other.class);
  }
}
