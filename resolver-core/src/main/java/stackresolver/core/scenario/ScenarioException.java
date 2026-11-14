/*
 * ScenarioException.java: the one exception type used to stop a run early with a reason.
 *
 * Thrown by ScenarioParser (bad JSON structure), ScenarioLoader, RefResolver, ActionPlayer and
 * PutPlayer (unknown card, bad reference, missing X, ...); caught in Resolver.run, which turns it
 * into a result whose status and problems come from this exception.
 */
package stackresolver.core.scenario;

import java.util.List;

/**
 * Stops a run with a status other than {@code resolved}. Carries one or more problems, each tied
 * to a JSON path in the scenario ({@code actions[1].targets[0]}), so the UI can point at the field.
 * It is a RuntimeException ("unchecked"), so methods do not have to declare it.
 */
public final class ScenarioException extends RuntimeException {

    /** One problem: where in the scenario, and what is wrong or missing. */
    public record Problem(String path, String message) {
        @Override
        public String toString() {
            return (path == null || path.isEmpty() ? "" : path + ": ") + message;
        }
    }

    /** How the run ends: invalid_scenario, needs_input or unsupported. */
    public final Status status;
    /** What is wrong, with paths. Never empty. */
    public final List<Problem> problems;

    /** Several problems at once (the parser collects all of them before stopping). */
    public ScenarioException(final Status status, final List<Problem> problems) {
        super(status.json + ": " + problems);
        this.status = status;
        this.problems = List.copyOf(problems);
    }

    /** A single problem. */
    public ScenarioException(final Status status, final String path, final String message) {
        this(status, List.of(new Problem(path, message)));
    }

    /** A mistake in the scenario: the user must fix it. */
    public static ScenarioException invalid(final String path, final String message) {
        return new ScenarioException(Status.INVALID_SCENARIO, path, message);
    }

    /** The scenario is fine but incomplete: the user must supply a choice (X, modes, targets, ...). */
    public static ScenarioException needsInput(final String path, final String message) {
        return new ScenarioException(Status.NEEDS_INPUT, path, message);
    }

    /** The scenario is fine but asks for something the engine does not support yet. */
    public static ScenarioException unsupported(final String path, final String message) {
        return new ScenarioException(Status.UNSUPPORTED, path, message);
    }
}
