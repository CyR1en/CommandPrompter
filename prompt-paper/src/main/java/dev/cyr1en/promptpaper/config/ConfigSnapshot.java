package dev.cyr1en.promptpaper.config;

import dev.cyr1en.promptpaper.i18n.PaperI18n;
import dev.cyr1en.promptpaper.validation.ValidatorSet;

/**
 * One published configuration generation. Its parts were read from disk together, so a caller that
 * needs more than one of them takes them from one snapshot.
 */
public record ConfigSnapshot(
    CommandPrompterConfig config,
    PromptConfig promptConfig,
    PaperI18n i18n,
    ValidatorSet validators) {}
