package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;

class ConsoleNetworkPolicyTest {
    @Test void remoteDefaultsToHttpsAndSecureCookies() {
        var policy=new ConsoleNetworkPolicy("https://console.example", "remote", "", false);
        assertTrue(policy.secureCookie());
        assertTrue(policy.matchesOrigin("https://console.example"));
        assertFalse(policy.matchesOrigin("https://console.example:443"));
        assertThrows(IllegalArgumentException.class,()->new ConsoleNetworkPolicy("http://localhost:8080","remote","",false));
        assertThrows(IllegalArgumentException.class,()->new ConsoleNetworkPolicy("https://console.example","unknown","",false));
    }

    @Test void localHttpAcceptsOnlyExplicitLoopbackOriginsAndExactPorts() {
        for(String origin:List.of("http://localhost:8080","http://127.0.0.1:8080","http://[::1]:8080")) {
            var policy=new ConsoleNetworkPolicy(origin,"local","127.0.0.1",false);
            assertFalse(policy.secureCookie());assertTrue(policy.matchesOrigin(origin));
            assertFalse(policy.matchesOrigin(origin.replace(":8080",":8081")));
        }
        for(String origin:List.of("http://example.test:8080","http://127.0.0.1.evil:8080","http://127.1:8080",
                "http://localhost:8080/","http://user@localhost:8080","http://localhost:8080?x=1",
                "http://localhost:8080#x","http://localhost:0","http://localhost:65536"))
            assertThrows(IllegalArgumentException.class,()->new ConsoleNetworkPolicy(origin,"local","127.0.0.1",false),origin);
        assertTrue(new ConsoleNetworkPolicy("https://localhost:8443","local","::1",false).secureCookie());
    }

    @Test void localBindingMustBeLoopbackUnlessContainerWildcardIsExplicitlyEnabled() {
        for(String bind:List.of("","0.0.0.0","::","192.168.1.2","localhost.evil"))
            assertThrows(IllegalArgumentException.class,()->new ConsoleNetworkPolicy("http://localhost:8080","local",bind,false),bind);
        assertDoesNotThrow(()->new ConsoleNetworkPolicy("http://localhost:8080","local","0.0.0.0",true));
        assertDoesNotThrow(()->new ConsoleNetworkPolicy("http://localhost:8080","local","::",true));
        assertThrows(IllegalArgumentException.class,()->new ConsoleNetworkPolicy("http://localhost:8080","local","192.168.1.2",true));
    }

    @Test void authorityNormalizesDefaultPortButRejectsOtherHostsPortsAndMalformedHeaders() {
        var policy=new ConsoleNetworkPolicy("https://console.example","remote","",false);
        for(String host:List.of("console.example","console.example:443","CONSOLE.EXAMPLE"))assertTrue(policy.matchesHost(request(host)),host);
        for(String host:List.of("localhost","console.example:80","evil.example","console.example.evil",
                "console.example:","console.example:443/path","user@console.example","console.example,evil.example"))
            assertFalse(policy.matchesHost(request(host)),host);
        assertFalse(policy.matchesHost(new MockHttpServletRequest()));
        var duplicate=request("console.example");duplicate.addHeader("Host","evil.example");assertFalse(policy.matchesHost(duplicate));
        var local=new ConsoleNetworkPolicy("http://[::1]:8080","local","::1",false);
        assertTrue(local.matchesHost(request("[::1]:8080")));assertFalse(local.matchesHost(request("[::1]:8081")));
    }

    @Test void forgedForwardingHeadersCannotRepairAWrongHostOrWeakenRemoteMode() throws Exception {
        var policy=new ConsoleNetworkPolicy("https://console.example:8443","remote","",false);
        var wrong=request("evil.example");wrong.setRequestURI("/api/health");wrong.setMethod("GET");
        wrong.addHeader("Forwarded","host=console.example:8443;proto=https");
        wrong.addHeader("X-Forwarded-Host","console.example:8443");wrong.addHeader("X-Forwarded-Proto","https");
        var response=new MockHttpServletResponse();
        new SecurityConfiguration.Boundary(null,null,policy).doFilter(wrong,response,(req,res)->fail("Wrong Host reached API"));
        assertEquals(403,response.getStatus());
        var valid=request("console.example:8443");valid.setMethod("GET");valid.setRequestURI("/api/health");
        valid.addHeader("Forwarded","host=evil.example;proto=http");valid.addHeader("X-Forwarded-Proto","http");
        var accepted=new MockHttpServletResponse();
        new SecurityConfiguration.Boundary(null,null,policy).doFilter(valid,accepted,(req,res)->((jakarta.servlet.http.HttpServletResponse)res).setStatus(204));
        assertEquals(204,accepted.getStatus());assertTrue(policy.secureCookie());
    }

    @Test void cookieSecurityFollowsConfiguredOriginAndPreservesHttpOnlyAndSameSite() {
        var serializer=new SecurityConfiguration().cookieSerializer(new ConsoleNetworkPolicy("http://localhost:8080","local","127.0.0.1",false));
        var response=new MockHttpServletResponse();
        serializer.writeCookieValue(new org.springframework.session.web.http.CookieSerializer.CookieValue(request("localhost:8080"),response,"session-value"));
        String cookie=response.getHeader("Set-Cookie");
        assertNotNull(cookie);assertFalse(cookie.contains("Secure"));assertTrue(cookie.contains("HttpOnly"));assertTrue(cookie.contains("SameSite=Strict"));
    }

    static MockHttpServletRequest request(String host){var request=new MockHttpServletRequest();request.addHeader("Host",host);return request;}
}
