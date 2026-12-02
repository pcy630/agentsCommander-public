package dev.agentsmaster.web;

import dev.agentsmaster.web.workflow.WorkflowCommandController;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;
import dev.agentsmaster.persistence.release.SchemaReady;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.*;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.Session;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

@Configuration(proxyBeanMethods=false)
@EnableJdbcHttpSession(maxInactiveIntervalInSeconds=1800,cleanupCron="0 * * * * *")
public class SecurityConfiguration {
    public static final String ACTOR="console.actor",CSRF="console.csrf",EXPIRES="console.expires",GENERATION="console.credentialGeneration";
    /**
     * Container probes that carry no session and expose no business data (R6). Named here so the
     * exemption is a decision with a reason, not a side effect of the "not under /api/" bypass.
     */
    static final Set<String> HEALTH_PROBES=Set.of("/internal/health/live","/internal/health/ready");
    static boolean isHealthProbe(String path){return path!=null&&HEALTH_PROBES.contains(path);}
    @Bean Path authenticationKeyFile(JdbcTemplate jdbc,SchemaReady ready,@Value("${agentsmaster.auth.key-file}") String key){
        boolean exists=Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from console_administrator)",Boolean.class));
        return AuthenticationKeyFile.ensure(Path.of(key),exists);
    }
    @Bean TotpService totpService(@Qualifier("authenticationKeyFile") Path key){return new TotpService(key,Clock.systemUTC());}
    @Bean AuthenticationStore authenticationStore(JdbcTemplate jdbc,TransactionTemplate tx,TotpService totp,SchemaReady ready){return new AuthenticationStore(jdbc,tx,totp);}
    @Bean ConsoleSecretCipher consoleSecretCipher(@Qualifier("authenticationKeyFile") Path key){return new ConsoleSecretCipher(key);}
    @Bean ConsoleSetupService consoleSetupService(javax.sql.DataSource source,TotpService totp,ConsoleSecretCipher cipher,SchemaReady ready){return new ConsoleSetupService(source,totp,cipher,Clock.systemUTC());}
    @Bean ConsoleNetworkPolicy consoleNetworkPolicy(@Value("${agentsmaster.auth.origin}") String origin,@Value("${agentsmaster.auth.mode:remote}") String mode,@Value("${server.address:}") String bind,@Value("${agentsmaster.auth.container-network:false}") boolean containerNetwork){return new ConsoleNetworkPolicy(origin,mode,bind,containerNetwork);}
    @Bean DefaultCookieSerializer cookieSerializer(ConsoleNetworkPolicy policy){return serializer(policy.secureCookie());}
    DefaultCookieSerializer cookieSerializer(){return serializer(true);}
    private static DefaultCookieSerializer serializer(boolean secure){var cookie=new DefaultCookieSerializer();cookie.setCookieName("AM_SESSION");cookie.setUseSecureCookie(secure);cookie.setUseHttpOnlyCookie(true);cookie.setSameSite("Strict");cookie.setCookiePath("/");return cookie;}
    @Bean Boundary authenticationBoundary(JdbcIndexedSessionRepository sessions,AuthenticationStore accounts,ConsoleNetworkPolicy policy,ConsoleSetupService setup,JdbcTemplate jdbc){
        return new Boundary(sessions,accounts,policy,setup,new WorkflowQaAuthentication(jdbc));
    }
    @Bean FilterRegistrationBean<Boundary> boundaryRegistration(Boundary boundary){var registration=new FilterRegistrationBean<>(boundary);registration.setOrder(0);registration.setAsyncSupported(true);registration.setDispatcherTypes(DispatcherType.REQUEST,DispatcherType.ASYNC);return registration;}
    @Bean FilterRegistrationBean<CommandStorageErrors> commandStorageErrorsRegistration(){
        var registration=new FilterRegistrationBean<>(new CommandStorageErrors());
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER-1);
        registration.setDispatcherTypes(DispatcherType.REQUEST);
        return registration;
    }

    static final class CommandStorageErrors extends OncePerRequestFilter {
        private static final JsonMapper JSON=JsonMapper.builder().build();
        private static final String ACCESS_DENIED=CommandStorageErrors.class.getName()+".accessDenied";

        @Override protected boolean shouldNotFilter(HttpServletRequest request){
            String path=request.getRequestURI().substring(request.getContextPath().length());
            return !switch(request.getMethod()){
                case "POST" -> path.matches("/api/projects/[^/]+/workflows/[^/]+/commands");
                case "GET" -> path.matches("/api/projects/[^/]+/workflows/[^/]+/commands/[^/]+");
                default -> false;
            };
        }

        @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
            // Spring Session also saves on the way out. Hold the command response until that write finishes.
            var buffered=new ContentCachingResponseWrapper(response);
            try {
                chain.doFilter(request,buffered);
            } catch(DataAccessException | TransactionException failure) {
                if(response.isCommitted())throw failure;
                // An access denial already written by the boundary takes precedence over session bookkeeping.
                if(!Boolean.TRUE.equals(request.getAttribute(ACCESS_DENIED))){
                    response.resetBuffer();
                    writeUnavailable(response);
                    return;
                }
            }
            buffered.copyBodyToResponse();
        }

        static void writeUnavailable(HttpServletResponse response)throws IOException{
            var failure=WorkflowCommandController.storageUnavailable();
            byte[] body=JSON.writeValueAsBytes(failure.getBody());
            response.setStatus(failure.getStatusCode().value());
            response.setContentType("application/json");
            failure.getHeaders().forEach((header,values)->response.setHeader(header,values.getFirst()));
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        }
    }

    public static String csrf(HttpSession session){Object value=session.getAttribute(CSRF);if(value instanceof String token)return token;String token=Base64.getUrlEncoder().withoutPadding().encodeToString(TotpService.random(32));session.setAttribute(CSRF,token);return token;}
    public static long generation(Object value){return value==null?0:value instanceof Long generation&&generation>=0?generation:-1;}
    public static class Boundary extends OncePerRequestFilter {
        private final JdbcIndexedSessionRepository sessions;private final AuthenticationStore accounts;private final ConsoleNetworkPolicy policy;private final ConsoleSetupService setup;
        private final WorkflowQaAuthentication workflowQa;
        public Boundary(JdbcIndexedSessionRepository sessions,AuthenticationStore accounts,String origin){
            this(sessions,accounts,new ConsoleNetworkPolicy(origin,"remote","",false));
        }
        public Boundary(JdbcIndexedSessionRepository sessions,AuthenticationStore accounts,ConsoleNetworkPolicy policy){this(sessions,accounts,policy,null);}
        public Boundary(JdbcIndexedSessionRepository sessions,AuthenticationStore accounts,ConsoleNetworkPolicy policy,ConsoleSetupService setup){this(sessions,accounts,policy,setup,null);}
        Boundary(JdbcIndexedSessionRepository sessions,AuthenticationStore accounts,ConsoleNetworkPolicy policy,ConsoleSetupService setup,WorkflowQaAuthentication workflowQa){
            this.sessions=sessions;this.accounts=accounts;this.policy=policy;this.setup=setup;this.workflowQa=workflowQa;
        }
        @Override protected boolean shouldNotFilterAsyncDispatch(){return false;}
        @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
            response.setHeader("Cache-Control","no-store");response.setHeader("X-Content-Type-Options","nosniff");response.setHeader("Referrer-Policy","same-origin");
            response.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            String raw=request.getRequestURI();
            // MVC strips matrix parameters; reject them before deciding which paths are public.
            if(raw.indexOf(';')>=0||raw.toLowerCase(Locale.ROOT).contains("%3b")){deny(request,response,403,"FORBIDDEN");return;}
            String path=request.getServletPath();
            if(path==null||path.isEmpty())path=raw.substring(request.getContextPath().length());
            if(request.getHeader("Authorization")!=null){
                if(workflowQa==null){deny(request,response,401,"UNAUTHENTICATED");return;}
                workflowQa.filter(request,response,chain,policy,path);
                return;
            }
            // Container liveness/readiness is answered before authentication: a probe cannot carry a
            // console session, and these routes report process/DB/schema/volume state only.
            if(isHealthProbe(path)){chain.doFilter(request,response);return;}
            if(!path.startsWith("/api/")){chain.doFilter(request,response);return;}
            if(!policy.matchesHost(request)){deny(request,response,403,"FORBIDDEN");return;}
            boolean write=!Set.of("GET","HEAD","OPTIONS").contains(request.getMethod());
            HttpSession session=request.getSession(false);
            if(write){
                String supplied=request.getHeader("X-CSRF-Token");Object expected=session==null?null:session.getAttribute(CSRF);
                if(!policy.matchesOrigin(request.getHeader("Origin"))||!(expected instanceof String token)||supplied==null||supplied.length()>512||!MessageDigest.isEqual(token.getBytes(java.nio.charset.StandardCharsets.UTF_8),supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8))){deny(request,response,403,"FORBIDDEN");return;}
            }
            // /api/health is a deployment liveness probe: it carries no session and reports no business data.
            String method=request.getMethod();
            if(method.equals("GET")&&(path.equals("/api/auth/session")||path.equals("/api/health")||path.equals("/api/setup/status"))
                    ||method.equals("POST")&&(path.equals("/api/auth/login")||path.equals("/api/setup/authorize"))){chain.doFilter(request,response);return;}
            boolean setupRead=method.equals("GET")&&(path.equals("/api/setup/enrollment")||path.equals("/api/setup/result"));
            boolean setupWrite=method.equals("POST")&&(path.equals("/api/setup/complete")||path.equals("/api/setup/acknowledge"));
            if(setupRead||setupWrite){
                if(setup==null||session==null||!setup.permitted(ConsoleSetupController.id(session),ConsoleSetupController.binding(session),!path.equals("/api/setup/enrollment"))){deny(request,response,401,"UNAUTHENTICATED");return;}
                chain.doFilter(request,response);return;
            }
            if(session==null||!(session.getAttribute(ACTOR) instanceof UUID actor)||!(session.getAttribute(EXPIRES) instanceof Long expiry)||expiry<=System.currentTimeMillis()||!accounts.enabled(actor,generation(session.getAttribute(GENERATION)))){deny(request,response,401,"UNAUTHENTICATED");return;}
            request.setAttribute(TrustedActor.ACTOR_ATTRIBUTE,actor);request.setAttribute(TrustedActor.ADMIN_ATTRIBUTE,true);
            String id=session.getId();
            long generation=generation(session.getAttribute(GENERATION));
            request.setAttribute(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE,generation);
            request.setAttribute(TrustedActor.AUTH_SESSION_ATTRIBUTE,id);
            request.setAttribute(TrustedActor.AUTH_EXPIRY_ATTRIBUTE,expiry);
            request.setAttribute(TrustedActor.STREAM_SESSION_ATTRIBUTE,new TrustedActor.StreamSession(actor,()->valid(id,actor,expiry,generation)));
            chain.doFilter(request,response);
        }
        private boolean valid(String id,UUID actor,long expires,long generation){if(System.currentTimeMillis()>=expires||!accounts.enabled(actor,generation))return false;Session persisted=sessions.findById(id);return persisted!=null&&!persisted.isExpired()&&actor.equals(persisted.getAttribute(ACTOR))&&generation(persisted.getAttribute(GENERATION))==generation;}
        static void deny(HttpServletRequest request,HttpServletResponse response,int status,String code)throws IOException{
            response.setStatus(status);response.setContentType("application/json");
            String path=request.getRequestURI().substring(request.getContextPath().length());
            if(status==503 && "STORAGE_UNAVAILABLE".equals(code) && path.matches("/api/projects/[^/]+/workflows/[^/]+/commands(?:/[^/]+)?")){
                CommandStorageErrors.writeUnavailable(response);
                return;
            }
            if(path.matches("/api/projects/[^/]+/workflows(?:/[^/]+(?:/(?:pin|restore|commands(?:/[^/]+)?))?)?"))
                response.getWriter().write("{\"schemaVersion\":1,\"code\":\""+code+"\",\"reasonCode\":\""+code+"\",\"message\":\""+code+"\",\"currentEntityRevision\":null,\"currentFacts\":null,\"allowedActions\":[],\"receiptUrl\":null,\"retryable\":false,\"requestId\":null}");
            else response.getWriter().write("{\"code\":\""+code+"\",\"message\":\""+code+"\"}");
            if(status==401 || status==403)request.setAttribute(CommandStorageErrors.ACCESS_DENIED,true);
        }
    }
}
