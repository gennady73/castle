package io.github.gennady73.castle.catalog.build;

import java.util.List;

/** Subjects listed in the configuration, for sites without a reachable registry. */
public final class StaticSubjectsSource implements CatalogSource {

    private final List<String> subjects;

    public StaticSubjectsSource(List<String> subjects) {
        this.subjects = List.copyOf(subjects);
    }

    @Override
    public String name() {
        return "subjects:static";
    }

    @Override
    public void contribute(CatalogBuilder builder) {
        subjects.forEach(builder::addSubject);
    }
}
