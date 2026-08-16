package io.hookproof.suite;

/** One question the suite asks of a delivery engine. */
public interface Check {

    /** Stable id, used in reports and to select single checks from the command line. */
    String id();

    /** The question in plain words, printed as the report row. */
    String question();

    /** Why the answer matters. Printed under the finding so a report stands on its own. */
    String rationale();

    CheckResult run(ProbeContext ctx) throws Exception;
}
