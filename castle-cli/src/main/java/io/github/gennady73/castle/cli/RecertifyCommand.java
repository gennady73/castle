package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.catalog.build.StrimziGrants;
import io.github.gennady73.castle.recertify.Recertification;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "recertify", mixinStandardHelpOptions = true,
        description = {"Print what each owning team is asked to confirm in the access-recertified control:",
                "every grant on its topics, from the KafkaUser resources in the GitOps folders.",
                "'castle gitlab recertify' opens the issues. Report only: nothing is revoked."})
final class RecertifyCommand implements Callable<Integer> {

    @Option(names = "--gitops", required = true, split = ",", description = "GitOps folders with KafkaUser resources.")
    List<Path> gitops;

    @Option(names = "--catalog", required = true, description = "Catalog snapshot (JSON), for topic owners.")
    Path catalog;

    @Option(names = "--profile", description = "Organization profile, for the recertify periods. Default: 90 days.")
    Path profile;

    @Spec
    CommandSpec spec;

    static List<Recertification.TeamReview> reviews(List<Path> gitops, Path catalog, Path profile) throws Exception {
        return Recertification.reviews(StrimziGrants.read(gitops, null), Inputs.catalog(catalog), Inputs.profile(profile));
    }

    @Override
    public Integer call() throws Exception {
        PrintWriter w = spec.commandLine().getOut();
        List<Recertification.TeamReview> reviews = reviews(gitops, catalog, profile);
        for (int i = 0; i < reviews.size(); i++) {
            if (i > 0) {
                w.println();
            }
            w.print(Recertification.markdown(reviews.get(i)));
        }
        w.flush();
        return CastleCli.EXIT_PASS;
    }
}
