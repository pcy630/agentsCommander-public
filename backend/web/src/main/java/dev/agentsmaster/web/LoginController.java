package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public final class LoginController {
    public record LoginRequest(String password,String totp,String recoveryCode){}
    public record AuthSession(boolean authenticated,UUID actorId,String csrfToken,String expiresAt){}
    private final AuthenticationStore accounts;
    public LoginController(AuthenticationStore accounts){this.accounts=accounts;}
    @GetMapping("/session") public AuthSession session(HttpServletRequest request){
        HttpSession session=request.getSession();UUID actor=session.getAttribute(SecurityConfiguration.ACTOR) instanceof UUID id?id:null;
        Long expiry=session.getAttribute(SecurityConfiguration.EXPIRES) instanceof Long value?value:null;
        if(actor!=null&&(expiry==null||expiry<=System.currentTimeMillis()||!accounts.enabled(actor,SecurityConfiguration.generation(session.getAttribute(SecurityConfiguration.GENERATION))))){session.invalidate();session=request.getSession();actor=null;expiry=null;}
        return new AuthSession(actor!=null,actor,SecurityConfiguration.csrf(session),expiry==null?null:Instant.ofEpochMilli(expiry).toString());
    }
    @PostMapping("/login") public AuthSession login(HttpServletRequest request,@RequestBody LoginRequest body){
        var authenticated=accounts.authenticateWithGeneration(body.password(),body.totp(),body.recoveryCode(),request.getRemoteAddr());
        if(authenticated==null)throw new RepositoryException(ErrorCode.UNAUTHENTICATED);
        HttpSession old=request.getSession(false);if(old!=null)old.invalidate();HttpSession session=request.getSession(true);
        session.setAttribute(SecurityConfiguration.ACTOR,authenticated.actorId());session.setAttribute(SecurityConfiguration.GENERATION,authenticated.generation());session.setAttribute(SecurityConfiguration.EXPIRES,System.currentTimeMillis()+8*60*60*1000L);
        return session(request);
    }
    @PostMapping("/logout") public Map<String,Boolean> logout(HttpServletRequest request){HttpSession session=request.getSession(false);if(session!=null)session.invalidate();return Map.of("authenticated",false);}
}
