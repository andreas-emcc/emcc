package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.runtime.ReplyHandle;
import dev.emcc.ecore.store.PictureSnapshot;
import dev.emcc.ecore.store.StoreMsg;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** ADR-0074 (M12 C4): the layer files' endpoints over HTTP, in the no-login mode (its local user has every right). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles(LoginConfiguration.DEV_PROFILE)
@DirtiesContext
class LayerFilesControllerTest {

  /** Small, so that a too large upload is cheap to send. */
  private static final int MAX = 64 * 1024;

  @TempDir static Path folder;

  private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @Autowired private Environment environment;
  @Autowired private ECoreLifecycle ecore;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("emc2.data.directory", () -> folder.resolve("data").toString());
    registry.add("emc2.layer-files.max-size", () -> MAX + "B");
  }

  private URI uri(String path) {
    return URI.create("http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + path);
  }

  private HttpResponse<String> get(String path) throws Exception {
    return HTTP.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> post(String path, HttpRequest.BodyPublisher body) throws Exception {
    return HTTP.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
        .POST(body).build(), HttpResponse.BodyHandlers.ofString());
  }

  /** The seeded "Drawing" layer of View. */
  private UUID drawing() throws Exception {
    CompletableFuture<PictureSnapshot> answer = new CompletableFuture<>();
    ecore.core().objectStore().send(new StoreMsg.GetSnapshot(new ReplyHandle<>() {
      @Override
      public String id() {
        return "test";
      }

      @Override
      public void reply(PictureSnapshot value) {
        answer.complete(value);
      }

      @Override
      public void fail(String reason) {
        answer.completeExceptionally(new IllegalStateException(reason));
      }
    }));
    return answer.get(5, TimeUnit.SECONDS).layers().getFirst().id();
  }

  @Test
  void aLayerIsExportedAndImportedAsACopyThroughItsJob() throws Exception {
    UUID layer = drawing();

    HttpResponse<String> summary = get("/api/layers/" + layer + "/export/summary");
    assertThat(summary.statusCode()).isEqualTo(200);
    assertThat(summary.body()).contains("\"name\":\"Drawing\"").contains("\"fileName\":\"Drawing.emcc-layer.json\"")
        .contains("\"objects\":0");

    HttpResponse<String> file = get("/api/layers/" + layer + "/export");
    assertThat(file.statusCode()).isEqualTo(200);
    assertThat(file.headers().firstValue("Content-Disposition")).hasValueSatisfying(d -> assertThat(d).contains("Drawing.emcc-layer.json"));
    assertThat(file.headers().firstValue("Cache-Control")).hasValue("no-store");
    assertThat(file.body()).startsWith("{\"format\":\"emcc-layer\",\"formatVersion\":1,");

    HttpResponse<String> preview = post("/api/layers/import/check?workspace=core.view", HttpRequest.BodyPublishers.ofString(file.body()));
    assertThat(preview.statusCode()).isEqualTo(200);
    assertThat(preview.body()).contains("\"layerName\":\"Drawing\"").contains("\"copy\":{\"refusal\":null");

    HttpResponse<String> started = post("/api/layers/import?workspace=core.view&mode=copy", HttpRequest.BodyPublishers.ofString(file.body()));
    assertThat(started.statusCode()).isEqualTo(202);
    String job = started.body().replaceAll(".*\"job\":\"([^\"]+)\".*", "$1");
    HttpResponse<String> status = get("/api/layers/import/" + job);
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (status.body().contains("\"state\":\"running\"") && System.nanoTime() < until) {
      Thread.sleep(20);
      status = get("/api/layers/import/" + job);
    }
    assertThat(status.statusCode()).isEqualTo(200);
    assertThat(status.body()).contains("\"state\":\"done\"").contains("\"mode\":\"copy\"").contains("\"applied\":1");
  }

  @Test
  void whatIsNotThereIsNotFound() throws Exception {
    assertThat(get("/api/layers/" + UUID.randomUUID() + "/export/summary").statusCode()).isEqualTo(404);
    assertThat(get("/api/layers/" + UUID.randomUUID() + "/export").statusCode()).isEqualTo(404);
    assertThat(get("/api/layers/not-an-id/export").statusCode()).isEqualTo(404);
    assertThat(get("/api/layers/import/" + UUID.randomUUID()).statusCode()).isEqualTo(404);
  }

  @Test
  void aFileIsRefusedWholeWithItsProblems() throws Exception {
    HttpResponse<String> refused = post("/api/layers/import/check?workspace=core.view",
        HttpRequest.BodyPublishers.ofString("{\"format\":\"emcc-layer\",\"formatVersion\":2}"));

    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(refused.body()).contains("newer than this emcc reads").contains("\"count\":1");
    assertThat(post("/api/layers/import?workspace=core.view&mode=sideways", HttpRequest.BodyPublishers.ofString("{}")).statusCode())
        .isEqualTo(400);
    HttpResponse<String> notUtf8 = post("/api/layers/import/check?workspace=core.view",
        HttpRequest.BodyPublishers.ofByteArray(new byte[] {'{', (byte) 0xC3, '}'}));
    assertThat(notUtf8.statusCode()).isEqualTo(400);
    assertThat(notUtf8.body()).contains("not UTF-8");
  }

  @Test
  void aFileLargerThanTheLimitIsRefusedByItsLength() throws Exception {
    HttpResponse<String> refused = post("/api/layers/import/check?workspace=core.view",
        HttpRequest.BodyPublishers.ofByteArray(new byte[MAX + 1]));

    assertThat(refused.statusCode()).isEqualTo(413);
    assertThat(refused.body()).contains("more than " + MAX + " bytes");
  }

  /** SEC-062: the rights come before the file is read: a refused user gets 403, not the file's 413. */
  @Test
  void aUserWhoMayNotImportThereIsRefusedBeforeTheFileIsRead() throws Exception {
    for (String path : List.of("/api/layers/import/check?workspace=nowhere", "/api/layers/import?workspace=nowhere&mode=copy")) {
      HttpResponse<String> refused = post(path, HttpRequest.BodyPublishers.ofByteArray(new byte[MAX + 1]));

      assertThat(refused.statusCode()).as(path).isEqualTo(403);
      assertThat(refused.body()).as(path).contains("there is no workspace nowhere");
    }
  }

  /** SEC-062: a check counts as an import, from before the file is read: 429 while the user's place is taken. */
  @Test
  void aCheckWhileTheUsersPlaceIsTakenIsRefusedWith429() throws Exception {
    var held = ecore.core().layerFiles().enter(dev.emcc.ecore.store.Requester.withAllPermissions(dev.emcc.sdk.User.NO_LOGIN_ID));
    try {
      for (String path : List.of("/api/layers/import/check?workspace=core.view", "/api/layers/import?workspace=core.view&mode=copy")) {
        HttpResponse<String> busy = post(path, HttpRequest.BodyPublishers.ofByteArray(new byte[MAX + 1]));

        assertThat(busy.statusCode()).as(path).isEqualTo(429);
        assertThat(busy.body()).as(path).contains("a check or an import of yours is running");
      }
    } finally {
      held.release();
    }
    assertThat(post("/api/layers/import/check?workspace=core.view", HttpRequest.BodyPublishers.ofString("{}")).statusCode())
        .as("the place is given back after a check").isEqualTo(400);
    assertThat(post("/api/layers/import/check?workspace=core.view", HttpRequest.BodyPublishers.ofString("{}")).statusCode())
        .isEqualTo(400);
  }

  /** SEC-062: a check that stopped at its limit says so. */
  @Test
  void aCheckThatStoppedAtItsLimitSaysThereMayBeMore() throws Exception {
    String object = "{\"id\":\"x\",\"meta\":{},\"content\":{}}";
    String example = java.nio.file.Files.readString(Path.of("../../model/examples/valid/layer-file.json"));
    String file = example.substring(0, example.indexOf("\"objects\"")) + "\"objects\": [" + (object + ",").repeat(199) + object + "]}";

    HttpResponse<String> refused = post("/api/layers/import/check?workspace=core.view", HttpRequest.BodyPublishers.ofString(file));

    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(refused.body()).contains("\"count\":100").contains("\"more\":true");
  }

  @Test
  void anImportFromAnotherSitesPageIsRefused() throws Exception {
    HttpResponse<String> refused = HTTP.send(HttpRequest.newBuilder(uri("/api/layers/import/check?workspace=core.view"))
        .header("Origin", "http://evil.example").POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(refused.statusCode()).isEqualTo(403);
  }
}
