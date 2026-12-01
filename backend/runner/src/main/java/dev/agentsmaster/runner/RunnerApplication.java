package dev.agentsmaster.runner;

import dev.agentsmaster.persistence.release.MigrationMaintenance;

/**
 * Server-local maintenance CLI. It is no longer an application: since refactor card T1.1 the execution
 * side runs inside the single console process ({@code dev.agentsmaster.web.AgentWorkbenchApplication}),
 * so this class must not create a Spring context, a data source or a manager loop.
 *
 * <p>The packaged {@code runner-0.1.0-exec.jar} stays the reviewed operator entry for migrations and
 * archive import. Starting it with no subcommand prints why and exits 0, so a leftover service
 * definition cannot turn into a restart loop.
 *
 * <p>Two operator commands were retired with the console rewrite: {@code --operator-login} ran a
 * vendor-specific login helper outside the application, and {@code --register-agent} wrote the identity
 * rows the console now owns through {@code --bootstrap-admin}. Both are answered like any other unknown
 * option — exit 2, nothing written — instead of lingering as reachable write paths (A14/D06-A).
 *
 * <p>Since T1.10 there is no {@code --maintenance-guard}: it existed to prove that no second runner held
 * the dispatch lock before maintenance. One process per deployment directory is now enforced by the
 * deployment file lock, and the only way to enter maintenance is to stop that process.
 */
public final class RunnerApplication {
    private RunnerApplication() {}

    public static void main(String[] args) {
        if (args.length > 0) {
            switch (args[0]) {
                case "--migrate" -> { MigrationMaintenance.run(args); return; }
                case "--import-archive" -> { ArchiveImportMaintenance.run(args); return; }
                default -> {
                    System.err.println("agentsmaster runner: unknown option " + args[0]
                        + "; expected --migrate or --import-archive");
                    System.exit(2);
                }
            }
        }
        System.out.println("agentsmaster runner: no runner process exists any more."
            + " The execution side runs inside the single console application; this jar only provides"
            + " --migrate and --import-archive.");
    }
}
