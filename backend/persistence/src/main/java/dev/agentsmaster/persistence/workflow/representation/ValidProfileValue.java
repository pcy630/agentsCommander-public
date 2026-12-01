package dev.agentsmaster.persistence.workflow.representation;

/**
 * Internal success classification for a Profile decode. Implementations carry a constant
 * representation value; it is not re-parsed from stored content after the fact.
 */
public sealed interface ValidProfileValue permits ValidJsonbProfile, ValidUtf8Profile {
    DecodedProfileSnapshot value();

    String representation();
}
