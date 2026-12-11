package io.github.gennady73.castle.schema;

import java.util.List;

/**
 * Read-only access to a schema registry for the {@code schema-compatible} control: would this
 * schema be accepted as the subject's next version under the subject's compatibility rule?
 */
public interface SchemaRegistry {

    enum Result {
        /** The registry would accept it. */
        COMPATIBLE,
        /** The registry would refuse it; {@link Answer#messages()} says why. */
        INCOMPATIBLE,
        /** The subject has no versions yet, so there is nothing to be compatible with. */
        NEW_SUBJECT,
        /** No answer: the registry could not be reached or answered with an error. */
        UNAVAILABLE
    }

    /**
     * @param messages the registry's reasons, for INCOMPATIBLE and UNAVAILABLE
     */
    record Answer(Result result, List<String> messages) {

        public static Answer of(Result result, String... messages) {
            return new Answer(result, List.of(messages));
        }
    }

    /** Where the answers come from, for the verdict's evidence, without credentials. */
    String describe();

    Answer test(Subjects.Subject subject);
}
