package dev.cyr1en.promptpaper.hook.hooks;

import dev.cyr1en.promptpaper.hook.capability.BedrockFormProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * Shared Cumulus CustomForm construction and delivery for Bedrock form providers.
 *
 * <p>Geyser-Spigot and Floodgate each bundle their own unrelocated {@code org.geysermc.cumulus.*}
 * classes in separate plugin classloaders, so CommandPrompter must never bind to one plugin's copy
 * at compile time. Everything here is reflective: the {@code sendForm} method is resolved on the
 * public API interface ({@code GeyserConnection} / {@code FloodgateApi}), and the form is built
 * from the Cumulus interfaces loaded by <em>that method's {@code Form} parameter classloader</em> —
 * the exact copy the target plugin expects.
 */
final class CumulusForms {

  private CumulusForms() {}

  /** Resolved {@code sendForm} method plus the form factory for one API interface class. */
  private record FormApi(Method sendForm, FormFactory forms) {}

  /** Reflective handles onto one classloader's Cumulus form API (all public interfaces). */
  private record FormFactory(
      Method builder,
      Method title,
      Method input,
      Method validResultHandler,
      Method closedOrInvalidResultHandler,
      Method build,
      Method asInput) {}

  private static final ClassValue<FormApi> FORM_API =
      new ClassValue<>() {
        @Override
        protected FormApi computeValue(Class<?> apiInterface) {
          var sendForm = findSendForm(apiInterface);
          var formParam = sendForm.getParameterTypes()[sendForm.getParameterTypes().length - 1];
          return new FormApi(sendForm, FORM_FACTORY.get(formParam));
        }
      };

  private static final ClassValue<FormFactory> FORM_FACTORY =
      new ClassValue<>() {
        @Override
        protected FormFactory computeValue(Class<?> formParamClass) {
          var loader = formParamClass.getClassLoader();
          try {
            var customForm = Class.forName("org.geysermc.cumulus.form.CustomForm", true, loader);
            var builder =
                Class.forName("org.geysermc.cumulus.form.CustomForm$Builder", true, loader);
            var response =
                Class.forName("org.geysermc.cumulus.response.CustomFormResponse", true, loader);
            return new FormFactory(
                customForm.getMethod("builder"),
                builder.getMethod("title", String.class),
                builder.getMethod("input", String.class, String.class, String.class),
                builder.getMethod("validResultHandler", Consumer.class),
                builder.getMethod("closedOrInvalidResultHandler", Consumer.class),
                builder.getMethod("build"),
                response.getMethod("asInput", int.class));
          } catch (ClassNotFoundException | NoSuchMethodException e) {
            throw new IllegalStateException("Cumulus form API unavailable", e);
          }
        }
      };

  /**
   * Finds the unique {@code sendForm(..., org.geysermc.cumulus.form.Form)} method on {@code
   * apiInterface}. Matching on the last parameter's name (rather than the {@code Class} object)
   * keeps the lookup correct even though each plugin classloader has its own {@code Form} copy.
   */
  private static Method findSendForm(Class<?> apiInterface) {
    for (var method : apiInterface.getMethods()) {
      if (!method.getName().equals("sendForm")) continue;
      var params = method.getParameterTypes();
      if (params.length == 0) continue;
      if (params[params.length - 1].getName().equals("org.geysermc.cumulus.form.Form")) {
        return method;
      }
    }
    throw new IllegalStateException("No sendForm(..., Form) method on " + apiInterface.getName());
  }

  /** Sends {@code spec} to {@code target} through its zero-leading-parameter {@code sendForm}. */
  static boolean send(
      Object target,
      Class<?> apiInterface,
      BedrockFormProvider.TextInputForm spec,
      Consumer<String> onSubmit,
      Runnable onClose) {
    return send(target, apiInterface, new Object[0], spec, onSubmit, onClose);
  }

  /** Sends {@code spec} to {@code target} through {@code sendForm(leadingArg, Form)}. */
  static boolean send(
      Object target,
      Class<?> apiInterface,
      Object leadingArg,
      BedrockFormProvider.TextInputForm spec,
      Consumer<String> onSubmit,
      Runnable onClose) {
    return send(target, apiInterface, new Object[] {leadingArg}, spec, onSubmit, onClose);
  }

  private static boolean send(
      Object target,
      Class<?> apiInterface,
      Object[] leadingArgs,
      BedrockFormProvider.TextInputForm spec,
      Consumer<String> onSubmit,
      Runnable onClose) {
    var api = FORM_API.get(apiInterface);
    var sendForm = api.sendForm();
    var params = sendForm.getParameterTypes();
    if (params.length != leadingArgs.length + 1) {
      throw new IllegalStateException("sendForm signature mismatch on " + apiInterface.getName());
    }
    for (int i = 0; i < leadingArgs.length; i++) {
      if (!params[i].isInstance(leadingArgs[i])) {
        throw new IllegalStateException(
            "sendForm leading parameter mismatch on " + apiInterface.getName());
      }
    }
    var form = buildForm(api.forms(), spec, onSubmit, onClose);
    var args = new Object[leadingArgs.length + 1];
    System.arraycopy(leadingArgs, 0, args, 0, leadingArgs.length);
    args[args.length - 1] = form;
    try {
      return (Boolean) sendForm.invoke(target, args);
    } catch (InvocationTargetException e) {
      throw propagate(e);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Cannot invoke " + sendForm, e);
    }
  }

  /**
   * Verifies that {@code apiInterface} exposes {@code sendForm(leadingParams..., Form)} and that
   * Cumulus forms are loadable from the classloader owning that {@code Form} parameter. Throws
   * {@link ClassNotFoundException} or {@link LinkageError} when the integration is unusable.
   */
  static void verifyAvailable(Class<?> apiInterface, Class<?>... leadingParams)
      throws ClassNotFoundException {
    Method sendForm;
    try {
      sendForm = findSendForm(apiInterface);
    } catch (IllegalStateException e) {
      throw new ClassNotFoundException(e.getMessage(), e);
    }
    var params = sendForm.getParameterTypes();
    if (params.length != leadingParams.length + 1) {
      throw new ClassNotFoundException("sendForm signature mismatch on " + apiInterface.getName());
    }
    for (int i = 0; i < leadingParams.length; i++) {
      if (!params[i].isAssignableFrom(leadingParams[i])) {
        throw new ClassNotFoundException(
            "sendForm leading parameter mismatch on " + apiInterface.getName());
      }
    }
    var formParam = params[params.length - 1];
    Class.forName("org.geysermc.cumulus.form.CustomForm", false, formParam.getClassLoader());
    try {
      FORM_FACTORY.get(formParam);
    } catch (RuntimeException e) {
      throw new ClassNotFoundException("Cumulus form API incomplete", e);
    }
  }

  private static Object buildForm(
      FormFactory forms,
      BedrockFormProvider.TextInputForm spec,
      Consumer<String> onSubmit,
      Runnable onClose) {
    try {
      Object builder = forms.builder().invoke(null);
      builder = forms.title().invoke(builder, spec.title());
      builder = forms.input().invoke(builder, spec.label(), spec.placeholder(), spec.defaultText());
      Consumer<Object> validHandler =
          response -> {
            try {
              var value = forms.asInput().invoke(response, 0);
              onSubmit.accept(value != null ? (String) value : "");
            } catch (InvocationTargetException e) {
              throw propagate(e);
            } catch (IllegalAccessException e) {
              throw new IllegalStateException("Cannot read form response", e);
            }
          };
      // The Consumer overload fires for both closed and invalid results; the Runnable overload
      // only fires for closed ones.
      Consumer<Object> closedHandler = result -> onClose.run();
      builder = forms.validResultHandler().invoke(builder, validHandler);
      builder = forms.closedOrInvalidResultHandler().invoke(builder, closedHandler);
      return forms.build().invoke(builder);
    } catch (InvocationTargetException e) {
      throw propagate(e);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Cannot build Bedrock form", e);
    }
  }

  /** Unwraps {@link InvocationTargetException}: runtime causes and errors propagate directly. */
  private static RuntimeException propagate(InvocationTargetException e) {
    var cause = e.getCause() != null ? e.getCause() : e;
    if (cause instanceof RuntimeException runtime) return runtime;
    if (cause instanceof Error error) throw error;
    return new IllegalStateException("Bedrock form call failed", cause);
  }
}
