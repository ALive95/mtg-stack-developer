package stackresolver.core.scenario;

import java.util.List;

/**
 * Stops a run with a status other than {@code resolved}. Carries one or more problems, each tied
 * to a JSON path in the scenario ({@code actions[1].targets[0]}), so the UI can point at the field.
 */
public final class ScenarioException extends RuntimeException {

    /** One problem: where in the scenario, and what is wrong or missing. */
    public record Problem(String path, String message) {
        @Override
        public String toString() {
            return (path == null || path.isEmpty() ? "" : path + ": ") + message;
        }
    }

    public final Status status;
    public final List<Problem> problems;

    public ScenarioException(final Status status, final List<Problem> problems) {
        super(status.json + ": " + problems);
        this.status = status;
        this.problems = List.copyOf(problems);
    }

    public ScenarioException(final Status status, final String path, final String message) {
        this(status, List.of(new Problem(path, message)));
    }

    public static ScenarioException invalid(final String path, final String message) {
        return new ScenarioException(Status.INVALID_SCENARIO, path, message);
    }

    public static ScenarioException needsInput(final String path, final String message) {
        return new ScenarioException(Status.NEEDS_INPUT, path, message);
    }

    public static ScenarioException unsupported(final String path, final String message) {
        return new ScenarioException(Status.UNSUPPORTED, path, message);
    }
}
