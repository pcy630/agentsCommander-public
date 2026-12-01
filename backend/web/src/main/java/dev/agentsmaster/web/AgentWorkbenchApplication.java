package dev.agentsmaster.web;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The only application entry (refactor card T1.1): one JVM serves the console API/SSE and runs the task
 * manager loop. The second, non-web runner application is gone; its wiring lives in
 * {@link WorkbenchConfiguration} and its maintenance subcommands in
 * {@code dev.agentsmaster.runner.RunnerApplication}.
 *
 * <p>The web application type is pinned to {@link WebApplicationType#SERVLET}: the console is the reason
 * this process exists, and a silently non-web context would accept tasks that nothing would serve.
 */
@SpringBootApplication(scanBasePackages = {"dev.agentsmaster.web", "dev.agentsmaster.runner"})
public class AgentWorkbenchApplication {
    public static void main(String[] args) {
        int code = dispatchMaintenance(args);
        if (code < 0) application().run(args);
        else if (code != 0) System.exit(code);
    }

    /**
     * One-shot operator commands, dispatched before any Spring, queue or deployment-lock work.
     *
     * <p>Returns the process exit code when the arguments were such a command, or {@code -1} when the
     * application itself has to start. Kept separate from {@link #main} so the split is testable without
     * a database, a context or a second JVM: a container control command must never boot the console.
     */
    static int dispatchMaintenance(String[] args) {
        if (args.length > 0 && java.util.Set.of("--container-control", "--container-install-init").contains(args[0]))
            return ContainerControlMaintenance.run(args);
        if (args.length > 0 && args[0].equals("--workflow-format-control"))
            return WorkflowFormatControlCommand.run(args);
        if (args.length > 0 && args[0].equals("--migrate")) {
            dev.agentsmaster.persistence.release.MigrationMaintenance.run(args);
            return 0;
        }
        if (args.length > 0 && java.util.Set.of("--bootstrap-admin", "--issue-setup-code", "--recover-admin").contains(args[0])) {
            try {
                AdministratorMaintenance.run(args);
            } catch (IllegalArgumentException | IllegalStateException rejected) {
                System.err.println("Administrator maintenance rejected: " + rejected.getMessage());
                return 2;
            } catch (dev.agentsmaster.persistence.RepositoryException rejected) {
                System.err.println("Administrator maintenance rejected: " + rejected.code().name());
                return 2;
            }
            return 0;
        }
        return -1;
    }

    static SpringApplication application() {
        var application = new SpringApplication(AgentWorkbenchApplication.class);
        application.setWebApplicationType(WebApplicationType.SERVLET);
        return application;
    }
}
