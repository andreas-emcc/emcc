package dev.emcc.app;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The release's user manual at {@code /manual/} (M9 RC2, owner ACQ): static files from the release's {@code manual/}
 * folder ({@link ReleaseInfo}), GET and HEAD only, open without login ({@link SecurityConfiguration}), under the same
 * headers and CSP as the shell, revalidated on every load. Without the folder (a developer run) {@code /manual/} answers
 * 404, and {@code GET /api/health}'s {@code manual} is false.
 */
@Configuration
class ManualConfiguration implements WebMvcConfigurer {

  static final String PATH = "/manual/";
  /** M10 (owner AMH A): the Administrators Manual, under the manual's path (and its security rule). */
  static final String ADMIN_PATH = PATH + ReleaseInfo.ADMIN_MANUAL + "/";

  private final ReleaseInfo release;

  ManualConfiguration(ReleaseInfo release) {
    this.release = release;
  }

  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    String location = release.manualFolder().toUri().toString();
    registry.addResourceHandler(PATH + "**").addResourceLocations(location.endsWith("/") ? location : location + "/")
        // Revalidated by its content's tag, not its date (ContentTags): a new release's manual shows on a reload.
        .setCacheControl(CacheControl.noCache()).setUseLastModified(false).setEtagGenerator(new ContentTags());
  }

  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    registry.addViewController(PATH).setViewName("forward:" + PATH + "index.html");
    registry.addRedirectViewController("/manual", PATH);
    // M10 (owner AMH A): the Administrators Manual, a book of its own in manual/admin/; its folder needs its index too.
    registry.addViewController(ADMIN_PATH).setViewName("forward:" + ADMIN_PATH + "index.html");
    registry.addRedirectViewController(PATH + ReleaseInfo.ADMIN_MANUAL, ADMIN_PATH);
  }
}
