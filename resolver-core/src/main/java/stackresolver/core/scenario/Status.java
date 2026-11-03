package stackresolver.core.scenario;

/** Outcome of a run, as written in the result's {@code status} field. */
public enum Status {
    RESOLVED("resolved"),
    NEEDS_INPUT("needs_input"),
    INVALID_SCENARIO("invalid_scenario"),
    UNSUPPORTED("unsupported"),
    INCOMPLETE_INFORMATION("incomplete_information"),
    ENGINE_ERROR("engine_error");

    public final String json;

    Status(final String json) {
        this.json = json;
    }

    public static Status fromJson(final String s) {
        for (final Status st : values()) {
            if (st.json.equals(s)) {
                return st;
            }
        }
        return null;
    }
}
