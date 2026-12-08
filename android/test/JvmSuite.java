import org.junit.jupiter.api.DisplayName;

/**
 * Kept as a no-op so the six module suites keep their one-line call.
 *
 * The suite label used to be stamped through the report framework's lifecycle. The result model
 * now takes `layer` from the case's {@code @Epic} and leaves grouping to the page, so there is no
 * second label to write. The method stays because a test should not have to change when the
 * reporting layer does.
 */
final class JvmSuite {

    private JvmSuite() {
    }

    static void label(String end, Class<?> module) {
        // Intentionally empty: layer and module are derived from annotations by JvmResults.
    }
}
