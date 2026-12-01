package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import jakarta.servlet.http.*;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/setup")
public final class ConsoleSetupController {
    public static final String SETUP_ID="console.setupId", SETUP_BINDING="console.setupBinding";
    public record SetupStatus(boolean initialized) {}
    public record AuthorizeRequest(String code) {}
    public record SetupSession(boolean authorized,String csrfToken,String expiresAt) {}
    public record CompleteRequest(String password,String passwordConfirmation,String totp) {}
    public record AcknowledgeRequest(JsonNode saved) {}
    private final ConsoleSetupService setup;
    public ConsoleSetupController(ConsoleSetupService setup){this.setup=setup;}

    @GetMapping("/status") public SetupStatus status(){return new SetupStatus(setup.initialized());}
    @PostMapping("/authorize") public SetupSession authorize(HttpServletRequest request,@RequestBody AuthorizeRequest body){
        String binding=Base64.getUrlEncoder().withoutPadding().encodeToString(TotpService.random(32));
        var authorization=setup.authorize(body.code(),binding,request.getRemoteAddr());
        HttpSession old=request.getSession(false);if(old!=null)old.invalidate();
        HttpSession session=request.getSession(true);session.setMaxInactiveInterval((int)ConsoleSetupService.TTL_SECONDS);
        session.setAttribute(SETUP_ID,authorization.id());session.setAttribute(SETUP_BINDING,binding);
        return new SetupSession(true,SecurityConfiguration.csrf(session),authorization.expiresAt());
    }
    @GetMapping("/enrollment") public ConsoleSetupService.Enrollment enrollment(HttpServletRequest request){
        HttpSession session=required(request);return setup.enrollment(id(session),binding(session));
    }
    @PostMapping("/complete") public ConsoleSetupService.Result complete(HttpServletRequest request,@RequestBody CompleteRequest body){
        HttpSession session=required(request);return setup.complete(id(session),binding(session),body.password(),body.passwordConfirmation(),body.totp(),request.getRemoteAddr());
    }
    @GetMapping("/result") public ConsoleSetupService.Result result(HttpServletRequest request){
        HttpSession session=required(request);return setup.result(id(session),binding(session));
    }
    @PostMapping("/acknowledge") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledge(HttpServletRequest request,@RequestBody AcknowledgeRequest body){
        if(body.saved()==null||!body.saved().isBoolean())throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        HttpSession session=required(request);setup.acknowledge(id(session),binding(session),body.saved().booleanValue(),request.getRemoteAddr());session.invalidate();
    }
    private static HttpSession required(HttpServletRequest request){HttpSession session=request.getSession(false);if(session==null)throw new RepositoryException(ErrorCode.UNAUTHENTICATED);return session;}
    static UUID id(HttpSession session){return session.getAttribute(SETUP_ID) instanceof UUID id?id:null;}
    static String binding(HttpSession session){return session.getAttribute(SETUP_BINDING) instanceof String binding?binding:null;}
}
