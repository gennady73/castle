package io.github.gennady73.castle.catalog.build;

import java.io.IOException;

/**
 * One source of catalog facts: topics from Git, teams from a file, members from a forge,
 * subjects from a registry. New sources (Backstage, LDAP, other forges) implement this.
 */
public interface CatalogSource {

    /** A short name for messages, such as {@code strimzi:gitops/prod}. */
    String name();

    /** Adds what this source knows to the builder. */
    void contribute(CatalogBuilder builder) throws IOException, InterruptedException;
}
