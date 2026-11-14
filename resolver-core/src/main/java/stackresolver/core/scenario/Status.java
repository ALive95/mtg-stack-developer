/*
 * Status.java: the possible outcomes of a run.
 *
 * Written into the result JSON's "status" field (Resolver) and read back by the CLI, the golden
 * tests (ExpectChecker) and the app.
 */
package stackresolver.core.scenario;

/** Outcome of a run, as written in the result's {@code status} field. */
public enum Status {
    /** Everything was put on the stack and resolved. */
    RESOLVED("resolved"),
    /** A choice or detail is missing (X, modes, a target, an answer to a question). */
    NEEDS_INPUT("needs_input"),
    /** The scenario is malformed: unknown card, bad reference, wrong structure. */
    INVALID_SCENARIO("invalid_scenario"),
    /** Valid, but uses something the engine cannot do yet. */
    UNSUPPORTED("unsupported"),
    /** An unknown (hidden) card would have to act (be cast, enter the board, ...). */
    INCOMPLETE_INFORMATION("incomplete_information"),
    /** Forge threw an unexpected exception: a bug on our side or Forge's. */
    ENGINE_ERROR("engine_error");

    /** The text used in the JSON ("needs_input"). */
    public final String json;

    Status(final String json) {
        this.json = json;
    }

    /** Reverse of {@link #json}: the status with that JSON text, or null if there is none. */
    public static Status fromJson(final String s) {
        for (final Status st : values()) {
            if (st.json.equals(s)) {
                return st;
            }
        }
        return null;
    }
}
