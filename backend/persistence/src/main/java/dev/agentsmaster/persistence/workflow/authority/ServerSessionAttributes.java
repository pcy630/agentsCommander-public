package dev.agentsmaster.persistence.workflow.authority;

/** The real attributes written by the server authentication filter; never bound from client input. */
public final class ServerSessionAttributes {
    public static final String ACTOR = "console.actor";
    public static final String CSRF = "console.csrf";
    public static final String EXPIRES = "console.expires";
    public static final String GENERATION = "console.credentialGeneration";

    private ServerSessionAttributes() {
    }
}
