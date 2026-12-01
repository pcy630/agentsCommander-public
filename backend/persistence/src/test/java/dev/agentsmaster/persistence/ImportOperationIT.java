package dev.agentsmaster.persistence;

import java.util.UUID;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImportOperationIT extends CompatibilityDatabaseFixture {
    ImportOperationRepository repo(){return new ImportOperationRepository(jdbc);}
    ImportOperationRepository.ImportOperation accepted(ImportOperationRepository repo){
        UUID p=UUID.randomUUID();return tx.execute(s->{var scope=repo.beginRequest(current(),p,verifier,ref);
            var row=repo.insert(scope,UUID.randomUUID(),"import-"+p,p,"https://example.invalid/repo.git",null,"fixture","codex","/r6/"+p,"/r6/attempt-"+p);
            return repo.issueOrReplaceRegistrationDelegation(scope,row);});
    }
    ImportOperationRepository.ImportOperation cloned(ImportOperationRepository repo,ImportOperationRepository.ImportOperation row){
        var cloning=tx.execute(s->repo.advance(repo.beginBackground(current(),row),row,ImportOperationRepository.CLONING));
        return tx.execute(s->repo.advance(repo.beginBackground(current(),cloning),cloning,ImportOperationRepository.CLONED));
    }
    ImportOperationRepository.PreparedRegistration prepared(ImportOperationRepository.ImportOperation row){return new ImportOperationRepository.PreparedRegistration(row.operationId(),row.operationRevision(),row.attemptDirectory(),row.targetDirectory(),row.targetDirectory(),"fixture");}
    @Test void consumesOnceAfterLogoutWithMatchingRegisteredNoOp(){
        var repo=repo();var row=cloned(repo,accepted(repo));assertTrue(row.hasCloneFact());
        jdbc.update("delete from spring_session");
        var result=tx.execute(s->repo.consumeImportRegistration(repo.beginBackground(current(),row),row,prepared(row)));
        assertEquals(ImportOperationRepository.REGISTERED,result.stage());assertNotNull(result.conversationId());
        assertEquals(1,count("project"));assertEquals(1,count("conversation"));assertEquals(1,count("wf_conversation_guard"));
        assertEquals(result,tx.execute(s->repo.consumeImportRegistration(repo.beginBackground(current(),row),row,prepared(row))));
        assertEquals(1,jdbc.queryForObject("select count(*) from wf_import_registration_delegation where consumed_at is not null",Integer.class));
    }
    @Test void wholeRegistrationRollbackKeepsCloneAndUnspentDelegation(){
        var repo=repo();var row=cloned(repo,accepted(repo));
        assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(s->{repo.consumeImportRegistration(repo.beginBackground(current(),row),row,prepared(row));throw new IllegalStateException("after aggregate");}));
        assertEquals(0,count("project"));assertEquals(0,count("conversation"));assertEquals(0,count("wf_conversation_guard"));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_import_registration_delegation where consumed_at is not null",Integer.class));
        assertEquals(row,repo.find(row.operationId()).orElseThrow());
        tx.execute(s->repo.consumeImportRegistration(repo.beginBackground(current(),row),row,prepared(row)));
        assertEquals(1,count("project"));
    }
    @Test void rotationRequiresRealRenewAndLateFailureCannotOverwriteNewRevision(){
        var repo=repo();var row=cloned(repo,accepted(repo));
        jdbc.update("update console_administrator set credential_generation=1 where singleton");
        var denied=assertThrows(ImportOperationRepository.RegistrationFailure.class,()->tx.execute(s->repo.consumeImportRegistration(repo.beginBackground(current(),row),row,prepared(row))));
        assertEquals("AUTH_REQUIRED",denied.failureCode());assertEquals(0,count("project"));
        tx.execute(s->repo.fail(repo.beginBackground(current(),row),row,"AUTH_REQUIRED","rotation"));
        var failed=repo.find(row.operationId()).orElseThrow();assertTrue(failed.hasCloneFact());session(1);
        var renewed=tx.execute(s->{var scope=repo.beginRequest(current(),failed.projectId(),verifier,ref);var grant=repo.issueOrReplaceRegistrationDelegation(scope,failed);return repo.resumeRegistration(scope,grant);});
        boolean late=tx.execute(s->repo.fail(repo.beginBackground(current(),row),row,"REGISTRATION_FAILED","late"));
        assertFalse(late);
        assertEquals(renewed,repo.find(row.operationId()).orElseThrow());
        tx.execute(s->repo.consumeImportRegistration(repo.beginBackground(current(),renewed),renewed,prepared(renewed)));
        assertEquals(2,count("wf_import_registration_delegation"));
    }
    @Test void failedCloneDoesNotGuessCompletionOrIssueFromBackground(){
        var repo=repo();var requested=accepted(repo);
        var old=tx.execute(s->repo.advance(repo.beginBackground(current(),requested),requested,ImportOperationRepository.CLONING));
        tx.execute(s->repo.fail(repo.beginBackground(current(),old),old,"IMPORT_INTERRUPTED","no persisted success"));
        var failed=repo.find(old.operationId()).orElseThrow();assertFalse(failed.hasCloneFact());
        assertThrows(dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure.TransactionIntegrityFailure.class,
            ()->tx.execute(s->repo.issueOrReplaceRegistrationDelegation(repo.beginBackground(current(),failed),failed)));
        assertEquals(1,count("wf_import_registration_delegation"));
    }
}
