package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.DatabaseConfig;
import dev.agentsmaster.persistence.workflow.WorkflowFormatMaintenance;
import java.nio.file.Path;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** One-shot installation command; never starts the application, workers or HTTP. */
final class WorkflowFormatControlCommand {
    private WorkflowFormatControlCommand() {}
    static int run(String[] args) {
        try {
            if (args.length!=6) throw new IllegalArgumentException("FORMAT_CONTROL_ARGUMENTS");
            if (java.util.Set.of("cancel-pending","fence-restore","checkpoint").contains(args[1]) && !"-".equals(args[5]))
                throw new IllegalArgumentException("FORMAT_CONTROL_ARGUMENTS");
            var config=WorkflowFormatMaintenance.Config.load(Path.of(args[2]));
            Path dbFile=Path.of(args[3]);
            WorkflowFormatMaintenance.requireOperatorFile(dbFile);
            var db=DatabaseConfig.load(dbFile);
            if (!db.schema().equals(config.schema()) || !db.user().equals(config.maintenanceRole())
                || !db.url().matches(java.util.regex.Pattern.quote("jdbc:postgresql://127.0.0.1:"+config.port()+"/"+config.database())
                    + "\\?currentSchema=" + config.schema() + "(&[a-zA-Z][a-zA-Z0-9]*=[a-zA-Z0-9_.-]+)*"))
                throw new IllegalArgumentException("FORMAT_CONTROL_DATABASE_SCOPE");
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(db.url(),db.user(),db.password()));
            jdbc.setQueryTimeout(10);
            System.out.println(WorkflowFormatMaintenance.run(jdbc,config,Path.of(args[4]),args[1],args[5]));
            return 0;
        } catch (dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository.AuditFailure audit) {
            System.err.println("FORMAT_ELIGIBILITY_AUDIT_FAILED scanned="+audit.scanned()+" valid="+audit.valid());
            return 2;
        } catch (Exception refused) {
            String reason=refused.getMessage();
            System.err.println(reason!=null && reason.matches("FORMAT_[A-Z_]+") ? reason : "FORMAT_CONTROL_REFUSED");
            return 2;
        }
    }
}
