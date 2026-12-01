package dev.agentsmaster.web;

import dev.agentsmaster.runner.RunnerApplication;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RestController;
import static org.junit.jupiter.api.Assertions.*;

/**
 * T1.1: one process serves HTTP and executes tasks. These assertions are the locally runnable half of the
 * card (no PostgreSQL needed): the entry scans both sides, the old second application is gone, the runner
 * entry declares no beans, and no two configuration classes claim the same bean or the same singleton
 * infrastructure (the duplicate-bean failure the merge risks).
 */
class SingleApplicationAssemblyTest {
    @Test void theSingleEntryServesHttpAndScansBothSides() {
        var annotation = AgentWorkbenchApplication.class.getAnnotation(SpringBootApplication.class);
        assertNotNull(annotation, "the merged entry must be a Spring Boot application");
        assertEquals(List.of("dev.agentsmaster.web", "dev.agentsmaster.runner"), List.of(annotation.scanBasePackages()));
        assertEquals(WebApplicationType.SERVLET, AgentWorkbenchApplication.application().getWebApplicationType(),
            "the console is the reason this process exists; it must never boot as a non-web context");
        assertThrows(ClassNotFoundException.class, () -> Class.forName("dev.agentsmaster.web.WebApplication"),
            "the retired web entry must not survive the merge");
    }

    @Test void theRunnerEntryIsAMaintenanceCliNotASecondApplication() {
        assertNull(RunnerApplication.class.getAnnotation(SpringBootApplication.class));
        assertTrue(beanNames(RunnerApplication.class).isEmpty(), "a maintenance CLI must not declare beans");
        assertTrue(beanTypes(RunnerApplication.class).stream().noneMatch(type -> type.equals(Flyway.class)),
            "the app never migrates; only the explicit --migrate subcommand does");
    }

    @Test void theExecutionSideKeepsItsBeanNames() {
        var names = beanNames(WorkbenchConfiguration.class);
        assertTrue(names.containsAll(List.of("serverStatusService",
            "deploymentLock", "processSupervisor", "runQueue", "runDispatcher", "runStopService",
            "projectQueueExecutor", "queueRecoveryScanner", "startupReaper", "providerRegistry",
            "liveDrivers", "decisionService", "workbenchLifecycle")), names.toString());
    }

    /**
     * T1.10: the coordination chain is gone, not renamed.
     *
     * <p>Each name below was a bean of the old chain. A refactor that kept one of them under a new
     * spelling would pass every behavioural test and still leave the second state machine in place, so the
     * absence is asserted directly.
     */
    @Test void theOldCoordinationChainIsNotWiredAnyMore() {
        var names = new LinkedHashSet<>(beanNames(WorkbenchConfiguration.class));
        names.addAll(beanNames(PersistenceConfiguration.class));
        for (var retired : List.of("dispatchJournal", "slotScheduler", "codexAdapterProvider",
            "codeBuddyAdapterProvider", "manager", "commandService", "workbenchAdmissionService",
            "runtimeSupervisor", "workspaceInspectionService", "workspaceAvailabilityService",
            "projectOperationService", "projectSourceProvider", "workbenchAuxiliaryPolling")) {
            assertFalse(names.contains(retired), "the old chain must not keep a bean named " + retired);
        }
        for (var type : List.of("dev.agentsmaster.runner.SlotScheduler",
            "dev.agentsmaster.runner.CommandDispatcher", "dev.agentsmaster.runner.DispatchJournal")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(type),
                "the retired coordination class must not survive: " + type);
        }
    }

    @Test void noConfigurationDeclaresTheSameBeanTwice() {
        var owners = new LinkedHashMap<String, Class<?>>();
        for (var configuration : List.of(WorkbenchConfiguration.class, PersistenceConfiguration.class, ReleaseConfiguration.class, SecurityConfiguration.class)) {
            for (var name : beanNames(configuration)) {
                var previous = owners.put(name, configuration);
                assertNull(previous, () -> "bean '" + name + "' is declared by both " + previous.getSimpleName() + " and " + configuration.getSimpleName());
            }
        }
    }

    @Test void theSharedInfrastructureIsDeclaredExactlyOnce() {
        var configurations = List.of(WorkbenchConfiguration.class, PersistenceConfiguration.class, ReleaseConfiguration.class, SecurityConfiguration.class);
        assertEquals(1, declaredCount(configurations, org.springframework.transaction.support.TransactionTemplate.class),
            "one TransactionTemplate: two by-type candidates would fail every by-type injection");
        assertEquals(1, declaredCount(configurations, dev.agentsmaster.persistence.release.SchemaReady.class),
            "one schema gate: the runner copy must not survive the merge");
        assertEquals(0, declaredCount(configurations, Flyway.class), "no configuration may own a migration");
    }

    @Test void theApplicationItselfNeverMigrates() throws IOException {
        try (InputStream properties = getClass().getResourceAsStream("/application.properties")) {
            assertNotNull(properties, "the single application must ship its own properties");
            var text = new String(properties.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(text.contains("spring.flyway.enabled=false"), "migrations stay an explicit --migrate step");
        }
    }

    /**
     * R03: the lock stopped being optional. Without a stable deployment root there is nothing that says
     * "one process per deployment", and a versioned directory is replaced by the next release — a lock
     * there would silently stop protecting the deployment exactly when it changes.
     */
    @Test void theDeploymentRootIsRequiredAndVersionedDirectoriesAreRefused() throws Exception {
        var method = WorkbenchConfiguration.class.getDeclaredMethod("deploymentLock", String.class);
        assertNull(method.getAnnotation(
            org.springframework.boot.autoconfigure.condition.ConditionalOnProperty.class),
            "the lock is not optional: a missing directory is a configuration error, not 'no lock'");
        var runner = WorkbenchConfiguration.class.getDeclaredMethod("workbenchLifecycle",
            dev.agentsmaster.runner.queue.ProjectQueueExecutor.class,
            dev.agentsmaster.runner.queue.QueueRecoveryScanner.class,
            dev.agentsmaster.runtime.process.StartupReaper.class,
            dev.agentsmaster.runner.run.RunCleanupService.class,
            dev.agentsmaster.runner.ServerStatusService.class,
            dev.agentsmaster.web.imports.ProjectImportService.class,
            dev.agentsmaster.runner.queue.DeploymentLock.class,
            dev.agentsmaster.persistence.release.SchemaReady.class,
            boolean.class);
        assertTrue(java.util.Arrays.asList(runner.getParameterTypes())
                .contains(dev.agentsmaster.runner.queue.DeploymentLock.class),
            "the lifecycle runner declares the lock, so the lock is taken before the sweep runs");

        assertEquals(java.nio.file.Path.of("/srv/agentsmaster").toAbsolutePath().normalize(),
            WorkbenchConfiguration.deploymentRoot("/srv/agentsmaster"));
        for (String refused : List.of("", "  ", "/srv/agentsmaster/current",
            "/srv/agentsmaster/releases/20261021-abc")) {
            assertThrows(IllegalStateException.class, () -> WorkbenchConfiguration.deploymentRoot(refused),
                () -> "must be refused as a deployment root: '" + refused + "'");
        }
    }

    /**
     * Every repository a controller takes must be a declared bean.
     *
     * <p>This is the guard for the defect that stopped the 27 -> 28 release from starting: batch E added
     * {@code ProviderCatalogRepository} to two controller constructors and to {@code RunJournal}, but not a
     * {@code @Bean} to {@link PersistenceConfiguration}. No unit test loads the Spring context, so nothing
     * failed until the packaged jar was activated on the host and context refresh aborted with
     * "required a bean ... that could not be found". The check is deliberately narrow — types in the
     * {@code dev.agentsmaster.persistence} package only — because everything else a controller injects
     * (registries, transaction templates) is declared by a different configuration on purpose.
     */
    @Test void everyRepositoryAControllerInjectsIsADeclaredBean() {
        var declared = new LinkedHashSet<Class<?>>(beanTypes(PersistenceConfiguration.class));
        declared.addAll(beanTypes(WorkbenchConfiguration.class));
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        var missing = new TreeSet<String>();
        for (var candidate : scanner.findCandidateComponents("dev.agentsmaster.web")) {
            Class<?> controller;
            try {
                controller = Class.forName(candidate.getBeanClassName());
            } catch (ClassNotFoundException absent) {
                throw new AssertionError(absent);
            }
            for (var constructor : controller.getDeclaredConstructors()) {
                for (var type : constructor.getParameterTypes()) {
                    if (type.getPackageName().equals("dev.agentsmaster.persistence") && !declared.contains(type)) {
                        missing.add(controller.getSimpleName() + " needs " + type.getSimpleName());
                    }
                }
            }
        }
        assertEquals(Set.of(), missing,
            "a controller asks for a repository missing from both persistence and workbench configurations, so the console"
                + " cannot start: " + missing);
    }

    private static int declaredCount(List<Class<?>> configurations, Class<?> type) {
        int count = 0;
        for (var configuration : configurations) count += beanTypes(configuration).stream().filter(type::equals).count();
        return count;
    }

    static Set<String> beanNames(Class<?> configuration) {
        var names = new LinkedHashSet<String>();
        for (Method method : configuration.getDeclaredMethods()) {
            var bean = method.getAnnotation(Bean.class);
            if (bean == null) continue;
            names.add(bean.name().length == 0 || bean.name()[0].isEmpty() ? method.getName() : bean.name()[0]);
        }
        return names;
    }

    static List<Class<?>> beanTypes(Class<?> configuration) {
        var types = new ArrayList<Class<?>>();
        for (Method method : configuration.getDeclaredMethods()) if (method.isAnnotationPresent(Bean.class)) types.add(method.getReturnType());
        return types;
    }
}
