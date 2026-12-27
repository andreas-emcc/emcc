package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UpgradePropertiesTest {

  private static final String TEMPLATE = """
      # ----------------------------------------------------------------------------------------------------------------
      # Network
      # ----------------------------------------------------------------------------------------------------------------

      # The HTTP port.
      # server.port=8080

      # A new setting of the new release,
      # with two lines of comment.
      # emc2.new.setting=7
      # emc2.new.other=x
      emc2.login.oidc.client-id=emc2

      # Which groups give each permission: emc2.login.oidc.permissions[<permission>]=<group>,<group>.
      emc2.login.oidc.permissions[objects.edit]=drawers,editors,admins
      emc2.login.oidc.permissions[plugin.new.view]=*
      """;

  @Test
  void findsTheKeysAFileSetsOrCommentsButNotTheProse() {
    assertThat(UpgradeProperties.keys(TEMPLATE)).containsExactly("server.port", "emc2.new.setting", "emc2.new.other",
        "emc2.login.oidc.client-id", "emc2.login.oidc.permissions[objects.edit]", "emc2.login.oidc.permissions[plugin.new.view]");
  }

  @Test
  void keepsTheAdminsFileAndAddsTheMissingKeysCommentedUnderTheirComments() {
    String admin = "server.port=9090\r\nemc2.login.oidc.client-id=mine\r\nemc2.login.oidc.permissions[objects.edit]=ops\r\n";

    UpgradeProperties.Merged merged = UpgradeProperties.merge(admin, TEMPLATE, "M12", "2026-12-12");

    assertThat(merged.text()).startsWith(admin); // nothing the admin wrote changes or moves
    assertThat(merged.added()).containsExactly("emc2.new.setting", "emc2.new.other", "emc2.login.oidc.permissions[plugin.new.view]");
    assertThat(merged.setInTemplate()).containsExactly("emc2.login.oidc.permissions[plugin.new.view]");
    String added = merged.text().substring(admin.length());
    assertThat(added).contains("# Added by the upgrade to M12 (2026-12-12)")
        .contains("# A new setting of the new release,\r\n# with two lines of comment.\r\n# emc2.new.setting=7\r\n# emc2.new.other=x")
        .contains("# Which groups give each permission")
        .contains("# emc2.login.oidc.permissions[plugin.new.view]=*")
        .doesNotContain("server.port").doesNotContain("client-id").doesNotContain("Network")
        .doesNotContain("\n\n\n"); // CRLF kept: no bare line feed
    assertThat(added.replace("\r\n", "")).doesNotContain("\n");
    // every added line is a comment: nothing changes until the admin removes a #
    assertThat(added.lines().filter(l -> !l.isBlank())).allMatch(l -> l.startsWith("#"));
  }

  @Test
  void leavesAFileThatNamesEveryKeyAsItIs() {
    String admin = "# server.port=8080\nemc2.new.setting=1\n# emc2.new.other=x\nemc2.login.oidc.client-id=emc2\n"
        + "emc2.login.oidc.permissions[objects.edit]=a\nemc2.login.oidc.permissions[plugin.new.view]=b";

    UpgradeProperties.Merged merged = UpgradeProperties.merge(admin, TEMPLATE, "M12", "2026-12-12");

    assertThat(merged.text()).isEqualTo(admin);
    assertThat(merged.added()).isEmpty();
  }

  @Test
  void endsAnAdminsFileWithoutALastLineBreakBeforeTheBlock() {
    UpgradeProperties.Merged merged = UpgradeProperties.merge("server.port=1", TEMPLATE, "M12", "2026-12-12");

    assertThat(merged.text()).startsWith("server.port=1\n\n# ----");
  }
}
