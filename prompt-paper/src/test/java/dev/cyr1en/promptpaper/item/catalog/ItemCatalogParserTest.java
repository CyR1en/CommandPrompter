package dev.cyr1en.promptpaper.item.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.cyr1en.promptpaper.MockBukkitTest;
import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ItemCatalogParserTest extends MockBukkitTest {

  private static final String VALID_YAML =
      """
            categories:
              all:
                - minecraft:stone
                - diamond_sword
                - iron_ingot
              blocks:
                - minecraft:stone
              tools:
                - diamond_sword
            """;

  @Test
  @DisplayName("Valid YAML with categories section parses successfully")
  void testValidYaml() {
    CatalogSnapshot snapshot = ItemCatalogParser.parse(VALID_YAML, "test.yml");
    assertEquals(3, snapshot.categoryCount());
    assertEquals(List.of("all", "blocks", "tools"), snapshot.getCategoryNames());
    assertEquals(3, snapshot.all().size());
    assertEquals(1, snapshot.getEntries("blocks").size());
    assertEquals(1, snapshot.getEntries("tools").size());
    assertEquals(Material.STONE, snapshot.getEntries("blocks").getFirst().material());
  }

  @Test
  @DisplayName("Valid YAML with top-level categories without categories key parses successfully")
  void testTopLevelCategoriesYaml() {
    String yaml =
        """
                all:
                  - stone
                  - diamond
                building_blocks:
                  - stone
                """;
    CatalogSnapshot snapshot = ItemCatalogParser.parse(yaml, "top_level.yml");
    assertEquals(2, snapshot.categoryCount());
    assertTrue(snapshot.hasCategory("all"));
    assertTrue(snapshot.hasCategory("building_blocks"));
    assertEquals(2, snapshot.all().size());
  }

  @Test
  @DisplayName("Map style entry with item/material key parses correctly")
  void testMapStyleEntry() {
    String yaml =
        """
                categories:
                  all:
                    - item: diamond_sword
                    - material: stone
                """;
    CatalogSnapshot snapshot = ItemCatalogParser.parse(yaml, "map_entry.yml");
    assertEquals(2, snapshot.all().size());
    assertEquals(Material.DIAMOND_SWORD, snapshot.all().get(0).material());
    assertEquals(Material.STONE, snapshot.all().get(1).material());
  }

  @Test
  @DisplayName("Enforces 1 MiB size cap")
  void testSizeCapLimit() {
    // Create a string larger than 1 MiB (1,048,576 bytes)
    StringBuilder sb = new StringBuilder();
    sb.append("categories:\n  all:\n");
    while (sb.length() < 1024 * 1024 + 100) {
      sb.append("    # ").append("a".repeat(100)).append("\n");
    }
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class,
            () -> ItemCatalogParser.parse(sb.toString(), "oversized.yml"));
    assertTrue(ex.getMessage().contains("1 MiB"));
  }

  @Test
  void oversizedStreamIsRejectedWithoutReadingPastTheLimit() {
    int limit = (int) ItemCatalogParser.MAX_FILE_SIZE_BYTES;
    var input = new java.io.ByteArrayInputStream(new byte[limit + 100]);
    assertThrows(
        ItemCatalogException.class, () -> ItemCatalogParser.parse(input, "oversized stream"));
    assertEquals(99, input.available());
  }

  @Test
  @DisplayName("Missing required 'all' category throws ItemCatalogException")
  void testMissingAllCategory() {
    String yaml =
        """
                categories:
                  blocks:
                    - stone
                """;
    ItemCatalogException ex =
        assertThrows(ItemCatalogException.class, () -> ItemCatalogParser.parse(yaml, "no_all.yml"));
    assertTrue(ex.getMessage().contains("Missing required 'all' category"));
  }

  @Test
  @DisplayName("Empty YAML content throws ItemCatalogException")
  void testEmptyYaml() {
    assertThrows(ItemCatalogException.class, () -> ItemCatalogParser.parse("", "empty.yml"));
    assertThrows(ItemCatalogException.class, () -> ItemCatalogParser.parse("   ", "blank.yml"));
    assertThrows(ItemCatalogException.class, () -> ItemCatalogParser.parse("{}", "empty_map.yml"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"all", "building_blocks", "food.drinks", "combat-gear", "group_123.test-abc"})
  @DisplayName("Valid category names matching ^[a-z0-9_.-]{1,64}$ are accepted")
  void testValidCategoryNames(String category) {
    // Category keys must be unique, so "all" is only written once.
    String extra = category.equals("all") ? "" : "  " + category + ":\n    - stone\n";
    String yaml = "categories:\n  all:\n    - stone\n" + extra;
    CatalogSnapshot snapshot = ItemCatalogParser.parse(yaml, "valid_names.yml");
    assertTrue(snapshot.hasCategory(category));
  }

  @ParameterizedTest
  @ValueSource(strings = {"on", "off", "yes", "no", "true", "010", "123", "1.5", "2024-01-01"})
  @DisplayName("Category names YAML 1.1 would read as booleans, numbers or dates keep their text")
  void testScalarLookingCategoryNamesKeepTheirText(String category) {
    String yaml = "categories:\n  all:\n    - stone\n  " + category + ":\n    - bow\n";
    CatalogSnapshot snapshot = ItemCatalogParser.parse(yaml, "scalar_names.yml");
    assertTrue(snapshot.hasCategory(category), () -> "categories: " + snapshot.categories());
    assertEquals(2, snapshot.categoryCount());
  }

  @Test
  @DisplayName("An empty category value is still reported as null")
  void testEmptyCategoryValueStillNull() {
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class,
            () -> ItemCatalogParser.parse("categories:\n  all:\n", "null_cat.yml"));
    assertTrue(ex.getMessage().contains("must not be null"), ex.getMessage());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "All",
        "BUILDING_BLOCKS",
        "building blocks",
        "food/drinks",
        "category@1",
        "cat!",
        "cat#name"
      })
  @DisplayName("Invalid category names violating regex ^[a-z0-9_.-]{1,64}$ are rejected")
  void testInvalidCategoryNames(String category) {
    String yaml = "categories:\n  all:\n    - stone\n  \"" + category + "\":\n    - stone\n";
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class, () -> ItemCatalogParser.parse(yaml, "invalid_name.yml"));
    assertTrue(
        ex.getMessage().contains("Invalid category name") || ex.getMessage().contains("regex"));
  }

  @Test
  @DisplayName("Category name exceeding 64 characters is rejected")
  void testOversizedCategoryName() {
    String longName = "a".repeat(65);
    String yaml = "categories:\n  all:\n    - stone\n  " + longName + ":\n    - stone\n";
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class, () -> ItemCatalogParser.parse(yaml, "long_name.yml"));
    assertTrue(
        ex.getMessage().contains("Invalid category name") || ex.getMessage().contains("regex"));
  }

  @Test
  @DisplayName("Enforces maximum 256 categories limit")
  void testMaxCategoriesLimit() {
    StringBuilder sb = new StringBuilder();
    sb.append("categories:\n  all:\n    - stone\n");
    for (int i = 1; i <= 257; i++) {
      sb.append("  cat_").append(i).append(":\n    - stone\n");
    }
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class,
            () -> ItemCatalogParser.parse(sb.toString(), "too_many_cats.yml"));
    assertTrue(ex.getMessage().contains("256"));
  }

  @Test
  @DisplayName("Enforces maximum 1024 entries per category limit")
  void testMaxEntriesPerCategoryLimit() {
    StringBuilder sb = new StringBuilder();
    sb.append("categories:\n  all:\n");
    // Add 1025 entries to "all" (even with duplicate or unique materials, size check happens
    // before/during parse)
    for (int i = 0; i < 1025; i++) {
      sb.append("    - stone\n");
    }
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class,
            () -> ItemCatalogParser.parse(sb.toString(), "too_many_entries.yml"));
    assertTrue(ex.getMessage().contains("1024"));
  }

  @Test
  @DisplayName("Duplicate entry in same category is rejected")
  void testDuplicateEntryRejection() {
    String yaml =
        """
                categories:
                  all:
                    - stone
                    - minecraft:stone
                """;
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class, () -> ItemCatalogParser.parse(yaml, "duplicate.yml"));
    assertTrue(ex.getMessage().contains("Duplicate entry"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"combat", "all"})
  @DisplayName("Duplicate category key is rejected instead of keeping the last one")
  void testDuplicateCategoryRejection(String category) {
    String yaml =
        """
                categories:
                  all:
                    - stone
                  combat:
                    - bow
                  %1$s:
                    - shield
                """
            .formatted(category);
    ItemCatalogException ex =
        assertThrows(ItemCatalogException.class, () -> ItemCatalogParser.parse(yaml, "dupcat.yml"));
    assertTrue(ex.getMessage().contains("Duplicate key"), ex.getMessage());
    assertTrue(ex.getMessage().contains(category), ex.getMessage());
    assertTrue(ex.getMessage().contains("dupcat.yml"), ex.getMessage());
  }

  @Test
  @DisplayName("Same item in different categories is permitted")
  void testSameItemAcrossCategories() {
    String yaml =
        """
                categories:
                  all:
                    - stone
                    - diamond_sword
                  blocks:
                    - stone
                  combat:
                    - diamond_sword
                """;
    CatalogSnapshot snapshot = ItemCatalogParser.parse(yaml, "multi_cat.yml");
    assertEquals(3, snapshot.categoryCount());
    assertEquals(1, snapshot.getEntries("blocks").size());
    assertEquals(1, snapshot.getEntries("combat").size());
  }

  @Test
  @DisplayName("Invalid material or non-item throws ItemCatalogException")
  void testInvalidMaterialThrows() {
    String invalidMatYaml =
        """
                categories:
                  all:
                    - not_a_real_minecraft_item_xyz
                """;
    assertThrows(
        ItemCatalogException.class, () -> ItemCatalogParser.parse(invalidMatYaml, "bad_mat.yml"));

    String nonItemYaml =
        """
                categories:
                  all:
                    - water
                """;
    ItemCatalogException ex =
        assertThrows(
            ItemCatalogException.class, () -> ItemCatalogParser.parse(nonItemYaml, "water.yml"));
    assertTrue(ex.getMessage().contains("not a valid item"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"legacy_stone", "minecraft:legacy_stone", "LEGACY_DIAMOND"})
  @DisplayName("A legacy material names the entry, category and file")
  void testLegacyMaterialRejectedWithContext(String material) {
    String yaml = "categories:\n  all:\n    - stone\n  blocks:\n    - " + material + "\n";
    ItemCatalogException ex =
        assertThrows(ItemCatalogException.class, () -> ItemCatalogParser.parse(yaml, "legacy.yml"));
    assertTrue(ex.getMessage().contains(material), ex.getMessage());
    assertTrue(ex.getMessage().contains("index 0"), ex.getMessage());
    assertTrue(ex.getMessage().contains("'blocks'"), ex.getMessage());
    assertTrue(ex.getMessage().contains("legacy.yml"), ex.getMessage());
    assertThrows(ItemCatalogException.class, () -> CatalogEntry.resolve(material));
  }

  @Test
  @DisplayName("Preserves category and entry order exactly as in YAML")
  void testOrderPreservation() {
    String yaml =
        """
                categories:
                  all:
                    - iron_sword
                    - stone
                    - golden_apple
                    - bow
                  tools:
                    - compass
                    - clock
                  alpha:
                    - bread
                """;
    CatalogSnapshot snapshot = ItemCatalogParser.parse(yaml, "ordered.yml");
    assertEquals(List.of("all", "tools", "alpha"), snapshot.getCategoryNames());
    assertEquals(
        List.of(Material.IRON_SWORD, Material.STONE, Material.GOLDEN_APPLE, Material.BOW),
        snapshot.all().stream().map(CatalogEntry::material).toList());
    assertEquals(
        List.of(Material.COMPASS, Material.CLOCK),
        snapshot.getEntries("tools").stream().map(CatalogEntry::material).toList());
  }

  @Test
  @DisplayName(
      "Mapping entries accept optional item_model, trim whitespace, and fail closed on bad keys")
  void testCatalogMappingItemModel() {
    String validYaml =
        """
        categories:
          all:
            - item: minecraft:diamond_sword
              item_model: mypack:weapons/epic_blade
            - material: paper
              item-model: "  mypack:icons/ticket  "
            - item: oak_log
              item_model: "   "
            - stone
        """;
    CatalogSnapshot snapshot = ItemCatalogParser.parse(validYaml, "models.yml");
    var entries = snapshot.all();
    assertEquals(4, entries.size());
    assertEquals(
        new org.bukkit.NamespacedKey("mypack", "weapons/epic_blade"), entries.get(0).itemModel());
    assertEquals(
        new org.bukkit.NamespacedKey("mypack", "icons/ticket"), entries.get(1).itemModel());
    assertNull(entries.get(2).itemModel());
    assertNull(entries.get(3).itemModel());

    String invalidModelYaml =
        """
        categories:
          all:
            - item: minecraft:paper
              item_model: Bad:UpperCase
        """;
    ItemCatalogException badEx =
        assertThrows(
            ItemCatalogException.class,
            () -> ItemCatalogParser.parse(invalidModelYaml, "bad_model.yml"));
    assertTrue(badEx.getMessage().contains("Invalid item_model"));

    String nonStringModelYaml =
        """
        categories:
          all:
            - item: minecraft:paper
              item_model:
                - mypack:icons/a
        """;
    ItemCatalogException typeEx =
        assertThrows(
            ItemCatalogException.class,
            () -> ItemCatalogParser.parse(nonStringModelYaml, "bad_type.yml"));
    assertTrue(typeEx.getMessage().contains("Invalid item_model type"));

    // Conflicting aliases fail closed (even when one is null).
    for (String conflictingYaml :
        List.of(
            """
            categories:
              all:
                - item: minecraft:paper
                  item_model: mypack:a
                  item-model: mypack:b
            """,
            """
            categories:
              all:
                - item: minecraft:paper
                  item_model: ~
                  item-model: mypack:b
            """)) {
      ItemCatalogException conflictEx =
          assertThrows(
              ItemCatalogException.class,
              () -> ItemCatalogParser.parse(conflictingYaml, "conflict.yml"));
      assertTrue(conflictEx.getMessage().contains("Conflicting"));
    }

    // Unrelated metadata keys in existing catalog entries remain backwards compatible.
    String metadataYaml =
        """
        categories:
          all:
            - item: minecraft:paper
              note: Trade ticket
            - material: diamond_sword
              label: Starter blade
              item_model: mypack:weapons/starter
        """;
    CatalogSnapshot metadataSnapshot = ItemCatalogParser.parse(metadataYaml, "metadata.yml");
    assertEquals(2, metadataSnapshot.all().size());
    assertNull(metadataSnapshot.all().get(0).itemModel());
    assertEquals(
        new org.bukkit.NamespacedKey("mypack", "weapons/starter"),
        metadataSnapshot.all().get(1).itemModel());

    // Misspelled item_model keys (like prompt-config spelling Item-Model:) fail closed.
    for (String misspelledKey : List.of("Item-Model", "itemModel", "ITEM_MODEL")) {
      String misspelledYaml =
          "categories:\n  all:\n    - item: minecraft:paper\n      "
              + misspelledKey
              + ": mypack:icons/x\n";
      ItemCatalogException misspelledEx =
          assertThrows(
              ItemCatalogException.class,
              () -> ItemCatalogParser.parse(misspelledYaml, "misspelled.yml"));
      assertTrue(misspelledEx.getMessage().contains("Unsupported item_model key"));
    }
  }
}
