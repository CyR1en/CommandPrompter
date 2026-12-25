package dev.cyr1en.promptpaper.hook;

/**
 * Lazy activation entrypoint for an external plugin integration. Invoked only after target plugin
 * presence, exclusion rules, and config preconditions have passed.
 */
@FunctionalInterface
public interface HookActivator {

  /**
   * Attempts to initialize the integration and register capabilities/resources on {@code ctx}.
   *
   * @return {@code true} to publish all registered capabilities, or {@code false} to decline
   *     cleanly and roll back any resources acquired on {@code ctx}
   */
  boolean activate(HookContext ctx) throws Exception;
}
