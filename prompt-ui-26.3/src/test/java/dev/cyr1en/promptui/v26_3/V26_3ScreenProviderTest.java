package dev.cyr1en.promptui.v26_3;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class V26_3ScreenProviderTest {

  @Test
  void servesTheNextVersionToo() {
    var provider = new V26_3ScreenProvider();

    assertEquals("26.3", provider.getTargetVersion());
    assertEquals(List.of("26.3", "26.4"), provider.getSupportedVersions());
  }
}
